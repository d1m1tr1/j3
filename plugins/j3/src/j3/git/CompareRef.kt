package j3.git

import java.io.IOException
import java.nio.file.Path

/**
 * A branch or tag of a repository: its short [name], its [full] name, what it names ([commit]: a branch's commit, a
 * tag's object peeled once) and its [kind]. [readLeft] reads the commit of the ref again, to the end of its peeling.
 */
data class Ref(val name: String, val full: String, val commit: String, val kind: RefKind)

enum class RefKind { LOCAL, REMOTE, TAG }

/** One row of the picker: [group] is the head above it (`Branches`, `Tags`) or null, [note] what stands at its end. */
data class PickerRow(val ref: Ref, val group: String?, val note: String?)

/** The real top of [repository], named with no link; null when it is not so. */
private fun realTop(repository: String): Path? {
  val given = Path.of(repository).toAbsolutePath().normalize()
  val top = try { given.toRealPath() } catch (_: IOException) { return null }
  return top.takeIf { it == given }
}

private fun env(top: Path, environment: Map<String, String>): Map<String, String> =
  environment + mapOf("GIT_LITERAL_PATHSPECS" to "1") + (top.parent?.let { mapOf("GIT_CEILING_DIRECTORIES" to it.toString()) } ?: emptyMap())

/**
 * The refs of the repository at its real top [repository]: local branches, the branches of remotes and tags, with
 * the commit each names (a tag peeled). Tags come newest first. Null when git did not answer, never an empty list
 * then. [environment] is for a test. Runs git: not for the UI thread.
 */
internal fun readRefs(repository: String, environment: Map<String, String> = emptyMap()): List<Ref>? {
  val top = realTop(repository) ?: return null
  val dir = top.toString()
  return try {
    oneGitAtATime(dir) {
      val listed = showGit(
        dir, "for-each-ref", "--sort=-creatordate", "--format=%(refname)%00%(objectname)%00%(*objectname)", "refs/heads", "refs/remotes", "refs/tags",
        extraEnvironment = env(top, environment),
      )
      if (!listed.ok || listed.cut) return@oneGitAtATime null
      val refs = ArrayList<Ref>()
      // A ref name holds no line break and no NUL: one ref a line, its fields apart by NUL. A name that is not text is
      // left out: read loosely, it would be another name, or two refs one.
      for (raw in rawLines(listed.stdout)) {
        val line = textOrNull(raw) ?: continue
        if (line.isEmpty()) continue
        val fields = line.split('\u0000')
        if (fields.size != 3) return@oneGitAtATime null
        val (full, objectName, peeled) = fields
        val (kind, name) = when {
          full.startsWith("refs/heads/") -> RefKind.LOCAL to full.removePrefix("refs/heads/")
          full.startsWith("refs/remotes/") -> RefKind.REMOTE to full.removePrefix("refs/remotes/")
          full.startsWith("refs/tags/") -> RefKind.TAG to full.removePrefix("refs/tags/")
          else -> continue
        }
        refs += Ref(name, full, peeled.ifEmpty { objectName }, kind)
      }
      refs
    }
  }
  catch (_: GitUnavailable) {
    null
  }
}

/** [bytes] cut at each line break. */
private fun rawLines(bytes: ByteArray): List<ByteArray> {
  val lines = ArrayList<ByteArray>()
  var from = 0
  for (at in 0..bytes.size) {
    if (at < bytes.size && bytes[at] != '\n'.code.toByte()) continue
    lines += bytes.copyOfRange(from, at)
    from = at + 1
  }
  return lines
}

/**
 * The rows of the picker in order: the local branches, then the branches of remotes without the HEAD of a remote, each by name;
 * then the tags, newest first as [refs] has them. The branch [current] of the folder says `this folder's`.
 */
fun pickerRows(refs: List<Ref>, current: String?): List<PickerRow> {
  val branches = refs.filter { it.kind == RefKind.LOCAL }.sortedBy { it.name } +
                 refs.filter { it.kind == RefKind.REMOTE && !it.name.endsWith("/HEAD") }.sortedBy { it.name }
  val tags = refs.filter { it.kind == RefKind.TAG }
  return branches.mapIndexed { at, ref -> PickerRow(ref, "Branches".takeIf { at == 0 }, "this folder's".takeIf { ref.kind == RefKind.LOCAL && ref.name == current }) } +
         tags.mapIndexed { at, ref -> PickerRow(ref, "Tags".takeIf { at == 0 }, null) }
}

/** The left side of a diff: the text of the file on a ref, with the [commit] it was read from; or why there is none. */
sealed interface LeftSide {
  data class Text(val text: String, val commit: String) : LeftSide
  data class Refused(val reason: String) : LeftSide
}

/** A whole commit id, as `rev-parse --verify` prints it. */
private val COMMIT_ID = Regex("[0-9a-fA-F]{40,64}")

/** How many bytes from the start are looked at for a NUL, as git does it to tell text. */
private const val TEXT_PROBE = 8_000

/**
 * The file at [path] (from the repository's top) on the ref [full] of the repository at its real top [repository],
 * [shown] as the ref's name. The ref is read again now (`rev-parse --verify` of `<full>^{commit}`, after
 * `--end-of-options`), then `ls-tree` and `cat-file blob` by the ids read: no filter and no textconv runs. A read that
 * failed says so, never that the file is not there. [environment] is for a test. Runs git: not for the UI thread.
 */
internal fun readLeft(repository: String, full: String, path: String, shown: String, environment: Map<String, String> = emptyMap()): LeftSide {
  val name = lineOf(path.substringAfterLast('/'), 120)
  val ref = lineOf(shown, 120)
  val couldNot = LeftSide.Refused("j3 could not read $name on $ref.")
  val top = realTop(repository) ?: return couldNot
  val dir = top.toString()
  val env = env(top, environment)
  return try {
    oneGitAtATime(dir) {
      val rev = showGit(dir, "rev-parse", "-q", "--verify", "--end-of-options", "$full^{commit}", extraEnvironment = env)
      val commit = rev.output.takeIf { rev.ok && COMMIT_ID.matches(it) } ?: return@oneGitAtATime couldNot
      val listed = showGit(dir, "ls-tree", "-z", commit, "--", path, extraEnvironment = env)
      if (!listed.ok) return@oneGitAtATime couldNot
      val entry = listed.fields().firstOrNull() ?: return@oneGitAtATime LeftSide.Refused("$name is not on $ref.")
      // `<mode> <type> <id>\t<path>`
      val head = entry.substringBefore('\t').split(' ')
      if (head.size != 3) return@oneGitAtATime couldNot
      val (_, type, id) = head
      if (type != "blob") return@oneGitAtATime LeftSide.Refused("$ref has a folder where $name is.")
      val size = showGit(dir, "cat-file", "-s", id, extraEnvironment = env).takeIf { it.ok }?.output?.toLongOrNull() ?: return@oneGitAtATime couldNot
      if (size > GIT_MAX_OUTPUT_BYTES) return@oneGitAtATime LeftSide.Refused("$name is too large to compare.")
      val blob = showGit(dir, "cat-file", "blob", id, extraEnvironment = env)
      if (!blob.ok || blob.cut) return@oneGitAtATime couldNot
      val bytes = blob.stdout
      if ((0 until minOf(bytes.size, TEXT_PROBE)).any { bytes[it] == 0.toByte() }) return@oneGitAtATime LeftSide.Refused("$name is not text, so j3 shows no diff.")
      LeftSide.Text(bytes.decodeToString(), commit)
    }
  }
  catch (_: GitUnavailable) {
    couldNot
  }
}

/** The branch that the repository at its real top [repository] is on; null for none, or when git did not answer. Runs git: not for the UI thread. */
internal fun readCurrentBranch(repository: String, environment: Map<String, String> = emptyMap()): String? = try {
  showGit(repository, "symbolic-ref", "--short", "-q", "HEAD", extraEnvironment = environment).takeIf { it.ok }?.output?.takeIf { it.isNotEmpty() }
}
catch (_: GitUnavailable) {
  null
}
