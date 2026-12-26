package j3.git

import j3.changes.FileChange
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.PosixFileAttributes
import java.security.MessageDigest

const val ROLL_BACK_NOT_IN_GIT = "This file is not in Git."
const val ROLL_BACK_SAME = "This file is as it is in the last commit."

/**
 * Why Roll Back is dim for a file with [change], its change since the start of the thread, from memory alone; null
 * when it can be tried and the read of `HEAD` decides. The colours are about the start of the thread, not the last
 * commit: a green file can be in Git, and a file with no change since the start can differ from a commit made since.
 */
fun rollBackOffer(change: FileChange?): String? = when {
  change == null -> null
  // An added file can have been committed since and changed again: only one that no commit has is known to be not in Git.
  change.untracked -> ROLL_BACK_NOT_IN_GIT
  change.committed -> ROLL_BACK_SAME
  else -> null
}

/**
 * What the file at [path] of the repository [repository] (its real top) was when the question was asked: whether the
 * last commit has it as a file ([inCommit]), whether it differs from it in the index or on the disk ([differs]), and
 * [seen]: the last commit, the entry of the index, and the kind, key, mode, size, time and bytes of what lies on the
 * disk. Roll Back acts only when [seen] is still so.
 */
internal data class RollBackFacts(val repository: String, val path: String, val inCommit: Boolean, val differs: Boolean, val seen: String)

/**
 * The paths are taken as they are, not as patterns. And git looks for no repository above [top]: a folder that is no
 * repository any more is not acted on by the repository around it.
 */
private fun environment(top: Path): Map<String, String> =
  mapOf("GIT_LITERAL_PATHSPECS" to "1") + (top.parent?.let { mapOf("GIT_CEILING_DIRECTORIES" to it.toString()) } ?: emptyMap())

/** What lies at [file], no link followed: kind, file key, mode, size, time to the nanosecond and the bytes; "gone" for nothing there. */
private fun stamp(file: Path): String {
  val seen = try {
    try {
      Files.readAttributes(file, PosixFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    }
    catch (_: UnsupportedOperationException) {
      j3.disk.attributesOf(file, LinkOption.NOFOLLOW_LINKS)
    }
  }
  catch (_: NoSuchFileException) {
    return "gone"
  }
  val kind = when {
    seen.isSymbolicLink -> "link"
    seen.isDirectory -> return "folder"
    seen.isRegularFile -> "file"
    else -> return "other"
  }
  val mode = (seen as? PosixFileAttributes)?.permissions()?.sorted()?.joinToString(",") ?: ""
  val digest = MessageDigest.getInstance("SHA-256")
  if (kind == "link") digest.update(Files.readSymbolicLink(file).toString().toByteArray())
  else Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { input ->
    val buffer = ByteArray(64 * 1024)
    while (true) {
      val read = input.read(buffer)
      if (read < 0) break
      digest.update(buffer, 0, read)
    }
  }
  val bytes = digest.digest().joinToString("") { "%02x".format(it) }
  return "$kind ${seen.fileKey()} $mode ${seen.size()} ${seen.lastModifiedTime().toInstant()} $bytes"
}

/** The file of [path] below [top], when each folder on the way is a folder and no link; null when one is not, the path leaves [top] or names `.git`, or [windows] cannot hold a name of it. */
internal fun placed(top: Path, path: String, windows: Boolean = j3.agents.ON_WINDOWS): Path? {
  val names = path.split('/')
  if (names.any { it.isEmpty() || it == "." || it == ".." || j3.disk.isGitName(it, windows) || windows && j3.disk.windowsNameProblem(it) != null }) return null
  var at = top
  for (name in names.dropLast(1)) {
    at = at.resolve(name)
    val seen = try { j3.disk.attributesOf(at, LinkOption.NOFOLLOW_LINKS) } catch (_: IOException) { return null }
    if (!seen.isDirectory) return null
  }
  return at.resolve(names.last())
}

/**
 * Reads [RollBackFacts]. [repository] must be the real top of a checkout, named with no link. Null when it is not,
 * when the path is not that of a file inside it, when the last commit has a folder or a submodule there, or when git
 * did not answer. Runs git: not for the UI thread.
 */
internal fun readRollBack(repository: String, path: String): RollBackFacts? {
  val given = Path.of(repository).toAbsolutePath().normalize()
  val top = try { given.toRealPath() } catch (_: IOException) { return null }
  if (top != given) return null
  return oneGitAtATime(top.toString()) { readIn(top, path) }
}

private fun readIn(top: Path, path: String): RollBackFacts? {
  val dir = top.toString()
  val env = environment(top)
  val file = placed(top, path) ?: return null
  val onDisk = try { stamp(file) } catch (_: IOException) { return null }
  if (onDisk == "folder" || onDisk == "other") return null
  afterStamp?.invoke()
  val shown = showGit(dir, "rev-parse", "--show-toplevel", extraEnvironment = env)
  if (!shown.ok || shown.output.isEmpty()) return null
  val shownTop = try { Path.of(shown.output).toRealPath() } catch (_: IOException) { return null }
  if (shownTop != top) return null
  val head = showGit(dir, "rev-parse", "-q", "--verify", "HEAD^{commit}", extraEnvironment = env)
  // Exit 1 with nothing said: the repository has no commit yet.
  if (head.exit == 1 && head.output.isEmpty()) return RollBackFacts(dir, path, inCommit = false, differs = true, seen = "no commit")
  if (!head.ok) return null
  val commit = head.output
  val tree = showGit(dir, "ls-tree", "-z", commit, "--", path, extraEnvironment = env)
  if (!tree.ok) return null
  val entry = tree.fields().firstOrNull()
  // "<mode> <type> <name>\t<path>": a folder (tree) or a submodule (commit) there would put back more than this file.
  if (entry != null && entry.split(' ').getOrNull(1) != "blob") return null
  val inCommit = entry != null
  val index = showGit(dir, "ls-files", "-s", "-z", "--", path, extraEnvironment = env)
  if (!index.ok) return null
  // Entries below the path ("<mode> <name> <stage>\t<path>") are other files: the command would put them back too.
  if (index.fields().any { it.substringAfter('\t') != path }) return null
  if (!inCommit) return RollBackFacts(dir, path, inCommit = false, differs = true, seen = "not in $commit")
  // Exit 1: the index or the disk differs from the last commit; 0: neither does.
  val staged = showGit(dir, "diff", "--no-ext-diff", "--no-textconv", "--quiet", "--cached", commit, "--", path, extraEnvironment = env)
  val disk = showGit(dir, "diff", "--no-ext-diff", "--no-textconv", "--quiet", commit, "--", path, extraEnvironment = env)
  if (staged.exit !in setOf(0, 1) || disk.exit !in setOf(0, 1)) return null
  val differs = staged.exit == 1 || disk.exit == 1 || index.stdout.isEmpty() || onDisk == "gone"
  // A write while git read: the answers may be about another text than the one seen. The file and its entry are looked at last again.
  val indexAfter = showGit(dir, "ls-files", "-s", "-z", "--", path, extraEnvironment = env)
  if (!indexAfter.ok || !indexAfter.stdout.contentEquals(index.stdout)) return null
  if ((try { stamp(file) } catch (_: IOException) { return null }) != onDisk) return null
  return RollBackFacts(dir, path, inCommit = true, differs = differs, seen = "$commit\n${index.stdout.decodeToString()}\n$onDisk")
}

/** A seam for tests: runs right after the file was first looked at in a read. */
@Volatile
internal var afterStamp: (() -> Unit)? = null

/** The commit that [facts] saw; null for none. */
private fun commitOf(facts: RollBackFacts): String? = facts.seen.lineSequence().first().takeIf { it.length >= 40 && it.all { c -> c.isLetterOrDigit() } }

/**
 * Puts the file of [facts] back to the commit that the question was about, in the index and on the disk, when the
 * repository, that commit, the entry of the index and the file are still what the question saw. Null when done,
 * else the reason. Before the restore, a copy of the entries of the index and of the file is kept ([keepCopy]); with
 * no copy there is no restore. [kept] gets the copy when the restore was done, for [undoRollBack]. The look, the
 * copy and the command run in one turn of the repository, so no other git command of j3 comes between them.
 * `git restore` runs no hook. Runs git: not for the UI thread.
 */
internal fun rollBack(facts: RollBackFacts, kept: (RollBackCopy) -> Unit = {}): String? {
  val name = facts.path.substringAfterLast('/')
  if (!facts.inCommit) return ROLL_BACK_NOT_IN_GIT
  if (!facts.differs) return ROLL_BACK_SAME
  val commit = commitOf(facts) ?: return "j3 could not tell the last commit of $name: nothing was done."
  val given = Path.of(facts.repository)
  val top = try { given.toRealPath() } catch (_: IOException) { return "The repository of $name is gone: nothing was done." }
  if (top != given) return "The repository of $name is not where it was: nothing was done."
  return oneGitAtATime(top.toString()) {
    val now = readIn(top, facts.path) ?: return@oneGitAtATime "$name is not what it was in Git: nothing was done."
    if (now.seen != facts.seen) return@oneGitAtATime "$name changed while the question was open: nothing was done."
    val copy = keepCopy(top, now, commit) ?: return@oneGitAtATime "j3 could not keep a copy of $name: nothing was done."
    afterCopy?.invoke()
    // Looked at once more right before the restore: what changed while the copy was made is in no copy.
    if (readIn(top, facts.path)?.seen != facts.seen) return@oneGitAtATime "$name changed while j3 kept a copy: nothing was done."
    val run = runGit(
      top.toString(), "restore", "--source=$commit", "--staged", "--worktree", "--", facts.path, extraEnvironment = environment(top), gentleStopMs = 3_000,
    )
    if (!run.ok) return@oneGitAtATime run.reason()
    // What the roll back left, to the bytes and the mode: Undo acts only on that. Not known: no Undo.
    readIn(top, facts.path)?.seen?.let { kept(copy.copy(after = it)) }
    null
  }
}

/**
 * A copy of a file and of its entries in the index, kept right before a roll back: the commit [commit] that the ref
 * [ref] of j3 holds in [repository]. [path] is the file in it. [entries] are the entries of the index, each as
 * `<mode> <blob> <stage>`; none when the index had none. [file] is the mode and the blob of what lay on the disk;
 * null when nothing did. [head] is the last commit that the roll back went back to.
 */
data class RollBackCopy(
  val repository: String, val path: String, val ref: String, val commit: String, val entries: List<String>, val file: Pair<String, String>?, val head: String,
  /** What the roll back left ([RollBackFacts.seen]): the commit, the entries of the index, and the file to its bytes and mode. */
  val after: String? = null,
)

/**
 * Whether the [count] entries of [path] in the index are plain: none is held in a special way ([SPECIAL_ENTRY]).
 * Null when git did not say. The flags are read from the lines of `ls-files --debug` that git writes for each entry,
 * not from a name.
 */
private fun plainEntries(top: Path, path: String, count: Int): Boolean? {
  val debug = runGit(top.toString(), "ls-files", "--debug", "--", path, extraEnvironment = environment(top))
  if (!debug.ok) return null
  val flags = debug.stdout.decodeToString().lines().mapNotNull { FLAGS_LINE.matchEntire(it)?.groupValues?.get(1)?.toLongOrNull(16) }
  return flags.size == count && flags.none { it and SPECIAL_ENTRY != 0L }
}

private val FLAGS_LINE = Regex("""^  size: \d+\tflags: ([0-9a-f]{1,8})$""")

/** A seam for tests: runs in a roll back after the copy was kept and before the last look. */
@Volatile
internal var afterCopy: (() -> Unit)? = null

/** A seam for tests: the copy before a roll back fails. */
@Volatile
internal var keepFails = false

/** How many copies of roll backs a repository keeps; the oldest go. */
const val ROLL_BACK_COPIES = 50

/** A seam for tests: how many copies are kept ([ROLL_BACK_COPIES]). */
@Volatile
internal var rollBackCopies = ROLL_BACK_COPIES

/** The bits of an entry of the index that a copy of mode, blob and stage does not keep: assume-unchanged, intent to add, skip-worktree. */
private const val SPECIAL_ENTRY = 0x8000L or 0x20000000L or 0x40000000L

/** The settings of the commands that write the copy: no hooks, no file-system monitor, and j3 as who made it. */
private fun copySettings(top: Path): Map<String, String> {
  val seconds = System.currentTimeMillis() / 1000
  return environment(top) + mapOf(
    "GIT_CONFIG_COUNT" to "2", "GIT_CONFIG_KEY_0" to "core.hooksPath", "GIT_CONFIG_VALUE_0" to "/dev/null",
    "GIT_CONFIG_KEY_1" to "core.fsmonitor", "GIT_CONFIG_VALUE_1" to "false",
    "GIT_AUTHOR_NAME" to "j3", "GIT_AUTHOR_EMAIL" to "j3@localhost", "GIT_AUTHOR_DATE" to "$seconds +0000",
    "GIT_COMMITTER_NAME" to "j3", "GIT_COMMITTER_EMAIL" to "j3@localhost", "GIT_COMMITTER_DATE" to "$seconds +0000",
  )
}

private val OBJECT = Regex("[0-9a-f]{40}|[0-9a-f]{64}")

/**
 * Keeps what [now] saw of its file before a roll back to [head]: the entries of the index (their blobs are in the
 * repository already) and the bytes of the file, as a commit of a tree with `index-<stage>` and `file` in it, held by
 * a ref under `refs/j3/rollback/`. The file is hashed as its bytes, with no filter, and looked at again afterwards:
 * a file that changed meanwhile has no copy. Null when no copy was kept. In the turn of the repository.
 */
private fun keepCopy(top: Path, now: RollBackFacts, head: String): RollBackCopy? {
  if (keepFails) return null
  val dir = top.toString()
  val settings = copySettings(top)
  // "<commit>\n<entries>\n<file>": a path in the entries can hold a line break, the commit and the file cannot.
  val onDisk = now.seen.substringAfterLast('\n')
  val listed = now.seen.substringAfter('\n').substringBeforeLast('\n', "")
  // "<mode> <blob> <stage>\t<path>", each ended by a NUL.
  val entries = listed.split('\u0000').filter { it.isNotEmpty() }.map { it.substringBefore('\t') }
  // An entry that git holds in a special way would come back as an ordinary one: no copy, so no roll back.
  if (entries.isNotEmpty() && plainEntries(top, now.path, entries.size) != true) return null
  if (entries.any { entry -> entry.split(' ').let { it.size != 3 || !OBJECT.matches(it[1]) } }) return null
  val file = placed(top, now.path) ?: return null
  val kept: Pair<String, String>? = when {
    onDisk == "gone" -> null
    onDisk.startsWith("link ") -> {
      val target = try { Files.readSymbolicLink(file).toString() } catch (_: IOException) { return null }
      val run = runGit(dir, "hash-object", "-w", "--stdin", extraEnvironment = settings, stdin = target.toByteArray())
      "120000" to (run.output.takeIf { run.ok && OBJECT.matches(it) } ?: return null)
    }
    onDisk.startsWith("file ") -> {
      val mode = if (Files.isExecutable(file)) "100755" else "100644"
      val run = runGit(dir, "hash-object", "-w", "--no-filters", "--", file.toString(), extraEnvironment = settings)
      mode to (run.output.takeIf { run.ok && OBJECT.matches(it) } ?: return null)
    }
    else -> return null
  }
  // A write while git read the file: the copy may be of another text than the one seen.
  if ((try { stamp(file) } catch (_: IOException) { return null }) != onDisk) return null
  val lines = entries.map { entry -> entry.split(' ').let { (mode, blob, stage) -> "$mode blob $blob\tindex-$stage\n" } } +
              listOfNotNull(kept?.let { (mode, blob) -> "$mode blob $blob\tfile\n" })
  val tree = runGit(dir, "mktree", extraEnvironment = settings, stdin = lines.joinToString("").toByteArray()).takeIf { it.ok }?.output?.takeIf { OBJECT.matches(it) } ?: return null
  val commit = runGit(dir, "commit-tree", tree, "-p", head, "-m", "j3: before the roll back of ${now.path}", extraEnvironment = settings)
    .takeIf { it.ok }?.output?.takeIf { OBJECT.matches(it) } ?: return null
  val ref = "refs/j3/rollback/" + java.util.UUID.randomUUID()
  // The empty old value: the ref must not exist yet.
  if (!runGit(dir, "update-ref", ref, commit, "", extraEnvironment = settings).ok) return null
  if (runGit(dir, "rev-parse", "--verify", "--quiet", "$ref^{commit}", extraEnvironment = settings).output != commit) return null
  dropOldCopies(dir, settings, keep = ref)
  return RollBackCopy(dir, now.path, ref, commit, entries, kept, head)
}

/** Lets the oldest copies go when there are more than [rollBackCopies]; never [keep], the copy just made. A copy that cannot be let go stays. */
private fun dropOldCopies(dir: String, settings: Map<String, String>, keep: String) {
  val listed = runGit(dir, "for-each-ref", "--sort=committerdate", "--format=%(refname)", "refs/j3/rollback/", extraEnvironment = settings)
  if (!listed.ok) return
  val refs = listed.output.lines().filter { it.startsWith("refs/j3/rollback/") && it != keep }
  for (old in refs.take((refs.size - (rollBackCopies - 1)).coerceAtLeast(0))) runGit(dir, "update-ref", "-d", old, extraEnvironment = settings)
}

/**
 * Puts back what [copy] kept: the entries of the index, and the file, or no file. Only when the index and the file are
 * still as the roll back left them ([RollBackCopy.after]), to the bytes and the mode. Null when done, else the reason.
 * The file is written next to its place first and looked at again; the index then changes in one step, and the file
 * is moved into its place last. A file that cannot be moved puts the index back. The copy stays kept. Runs git and
 * writes the file: not for the UI thread.
 */
internal fun undoRollBack(copy: RollBackCopy): String? {
  val name = copy.path.substringAfterLast('/')
  val given = Path.of(copy.repository)
  val top = try { given.toRealPath() } catch (_: IOException) { return "The repository of $name is gone: Undo did nothing." }
  if (top != given) return "The repository of $name is not where it was: Undo did nothing."
  val after = copy.after ?: return "j3 does not know what the roll back of $name left: Undo did nothing."
  return oneGitAtATime(top.toString()) {
    val changed = "$name changed since the roll back: Undo did nothing."
    if (readIn(top, copy.path)?.seen != after) return@oneGitAtATime changed
    // A flag that git set on the entry since then would be lost with it.
    val leftEntries = after.substringAfter('\n').substringBeforeLast('\n', "").split('\u0000').count { it.isNotEmpty() }
    if (leftEntries > 0 && plainEntries(top, copy.path, leftEntries) != true) return@oneGitAtATime changed
    val file = placed(top, copy.path) ?: return@oneGitAtATime changed
    val dir = top.toString()
    val settings = copySettings(top)
    // The file, or the link, is made next to its place first: a failure leaves the file as the roll back left it.
    val temp = copy.file?.let { (mode, blob) ->
      val temp = file.resolveSibling(".j3-undo-" + java.util.UUID.randomUUID())
      val read = file.resolveSibling(".j3-undo-" + java.util.UUID.randomUUID())
      try {
        if (!runGit(dir, "cat-file", "blob", blob, extraEnvironment = settings, stdoutTo = read).ok) return@oneGitAtATime "j3 could not read the copy of $name: Undo did nothing."
        if (mode == "120000") Files.createSymbolicLink(temp, Path.of(Files.readString(read)))
        else {
          Files.move(read, temp)
          if (mode == "100755") temp.toFile().setExecutable(true, false)
        }
      }
      catch (_: IOException) {
        Files.deleteIfExists(temp)
        return@oneGitAtATime "j3 could not write the copy of $name: Undo did nothing."
      }
      finally {
        Files.deleteIfExists(read)
      }
      temp
    }
    fun drop() { temp?.let { runCatching { Files.deleteIfExists(it) } } }
    try {
      // Looked at once more: a change while the copy was written is not written over.
      if (readIn(top, copy.path)?.seen != after) return@oneGitAtATime changed.also { drop() }
      // In one step: the entries of the path go, and those of the copy come. A path of no entries: a line of mode 0.
      val none = "0 " + "0".repeat(copy.head.length) + "\t" + copy.path + "\u0000"
      fun index(entries: List<String>) = runGit(
        dir, "update-index", "-z", "--index-info", extraEnvironment = settings,
        stdin = (none + entries.joinToString("") { "$it\t${copy.path}\u0000" }).toByteArray(),
      ).ok
      if (!index(copy.entries)) return@oneGitAtATime "j3 could not put back the index of $name: Undo did nothing.".also { drop() }
      try {
        if (temp == null) Files.deleteIfExists(file)
        else Files.move(temp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        null
      }
      catch (_: IOException) {
        drop()
        // The entries that the roll back left: "<mode> <blob> <stage>\t<path>", each ended by a NUL.
        val left = after.substringAfter('\n').substringBeforeLast('\n', "").split('\u0000').filter { it.isNotEmpty() }.map { it.substringBefore('\t') }
        if (index(left)) "j3 could not write $name back: Undo did nothing."
        else "j3 could not write $name back, and its entry in the index is as it was before the roll back."
      }
    }
    finally {
      // Whatever ended the Undo: no copy is left beside the file.
      drop()
    }
  }
}
