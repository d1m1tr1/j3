package j3.git

import java.io.IOException
import java.nio.file.Path

/** How Add to Git ended. */
sealed interface AddEnd {
  data class Added(val count: Int) : AddEnd
  data class Refused(val reason: String) : AddEnd
}

/** For a test: runs between the read of the new files and the add. */
internal var afterAddRead: (() -> Unit)? = null

/** For a test: runs after the check for folders, right before the index is read and the add runs. */
internal var afterFolderCheck: (() -> Unit)? = null

/**
 * Adds the untracked paths under [path] (a file, or a folder with [folder]) of the repository whose real top is
 * [repository], named with no link. In one [oneGitAtATime] turn: the top proved (`rev-parse --show-toplevel`), the
 * untracked paths read (`ls-files --others --exclude-standard`, by [showGit]), then `git add` of those paths alone,
 * on its input with NUL ends: a file that came meanwhile is not staged. More than [max] new files are not added.
 * [environment] is for a test. Runs git: not for the UI thread.
 */
internal fun addToGit(repository: String, path: String, folder: Boolean, max: Int = 5_000, environment: Map<String, String> = emptyMap()): AddEnd {
  val name = lineOf(path.trimEnd('/').substringAfterLast('/').ifEmpty { path }, 120)
  val couldNot = AddEnd.Refused("j3 could not read $name in Git: nothing was done.")
  if (j3.ui.right.touchesGit(path)) return AddEnd.Refused(j3.ui.right.WHY_GIT)
  if (path.isEmpty()) return couldNot
  val given = Path.of(repository).toAbsolutePath().normalize()
  val top = try { given.toRealPath() } catch (_: IOException) { return couldNot }
  if (top != given) return couldNot
  // Each folder on the way is a folder and no link: git would add what lies behind it.
  val at = placed(top, path.trimEnd('/')) ?: return AddEnd.Refused("$name is behind a link now, so j3 does not add it.")
  if (java.nio.file.Files.isSymbolicLink(at) && folder) return AddEnd.Refused("$name is behind a link now, so j3 does not add it.")
  val dir = top.toString()
  val env = environment + mapOf("GIT_LITERAL_PATHSPECS" to "1") + (top.parent?.let { mapOf("GIT_CEILING_DIRECTORIES" to it.toString()) } ?: emptyMap())
  return try {
    oneGitAtATime(dir) {
      val shown = showGit(dir, "rev-parse", "--show-toplevel", extraEnvironment = env)
      val shownTop = shown.output.takeIf { shown.ok }?.let { runCatching { Path.of(it).toRealPath() }.getOrNull() }
      if (shownTop != top) return@oneGitAtATime couldNot
      val others = showGit(dir, "ls-files", "-z", "--others", "--exclude-standard", "--", path, extraEnvironment = env)
      if (!others.ok || others.cut) return@oneGitAtATime couldNot
      val paths = namesAsText(others.rawFields()) ?: return@oneGitAtATime AddEnd.Refused("A name in $name is not valid text, so j3 does not add it. Add it in a terminal.")
      if (paths.size > max) return@oneGitAtATime AddEnd.Refused("$name holds more than ${"%,d".format(java.util.Locale.ENGLISH, max)} new files. Add them in a terminal.")
      if (paths.isEmpty()) {
        val cached = showGit(dir, "ls-files", "-z", "--cached", "--", path, extraEnvironment = env)
        if (!cached.ok) return@oneGitAtATime couldNot
        if (cached.fields().isNotEmpty()) return@oneGitAtATime AddEnd.Refused("$name is in Git already.")
        // check-ignore takes paths, not patterns, and stops on the literal setting: it runs without it.
        val ignored = showGit(dir, "check-ignore", "-q", "--no-index", "--", path, extraEnvironment = checkIgnoreEnvironment(env))
        return@oneGitAtATime when (ignored.exit) {
          0 -> AddEnd.Refused("Git ignores $name now: nothing was added.")
          1 -> AddEnd.Refused("$name is gone: nothing was added.")
          else -> couldNot
        }
      }
      afterAddRead?.invoke()
      // A new file that is a folder now: git would add all it holds, which j3 did not read.
      paths.firstOrNull { java.nio.file.Files.isDirectory(top.resolve(it), java.nio.file.LinkOption.NOFOLLOW_LINKS) }
        ?.let { return@oneGitAtATime AddEnd.Refused("${lineOf(it.substringAfterLast('/'), 120)} is a folder now, so j3 does not add it.") }
      afterFolderCheck?.invoke()
      val before = showGit(dir, "ls-files", "-z", "--cached", "--", path, extraEnvironment = env)
      // What the index held before, by the names git wrote: what was staged then is not j3's to take back.
      val held = (if (before.ok) namesAsText(before.rawFields()) else null)?.toSet() ?: return@oneGitAtATime couldNot
      // Only what the index did not hold: a file that another program staged meanwhile keeps what it staged.
      val toAdd = paths.filter { it !in held }
      if (toAdd.isEmpty()) return@oneGitAtATime AddEnd.Refused("$name is in Git already.")
      val add = runGit(
        dir, "add", "--pathspec-from-file=-", "--pathspec-file-nul", extraEnvironment = env,
        stdin = toAdd.joinToString("") { "$it\u0000" }.toByteArray(),
      )
      if (!add.ok) return@oneGitAtATime AddEnd.Refused(lastLines(add.output + "\n" + add.errors).joinToString(" ").ifEmpty { "Git did not add $name." })
      // What the index has under the row now: one that became a folder after the look took what is in it. That goes back out.
      val stuck = AddEnd.Refused("j3 added more than it read under $name and could not take it back. Look in Changes.")
      val after = showGit(dir, "ls-files", "-z", "--cached", "--", path, extraEnvironment = env)
      val now = (if (after.ok) namesAsText(after.rawFields()) else null) ?: return@oneGitAtATime stuck
      val more = now - held - toAdd.toSet()
      if (more.isEmpty()) return@oneGitAtATime AddEnd.Added(toAdd.size)
      val back = runGit(
        dir, "rm", "--cached", "-q", "--pathspec-from-file=-", "--pathspec-file-nul", extraEnvironment = env,
        stdin = stagedAfterAdd(toAdd, more).joinToString("") { "$it\u0000" }.toByteArray(),
      )
      if (!back.ok) return@oneGitAtATime stuck
      val folderNow = toAdd.firstOrNull { path -> more.any { it.startsWith("$path/") } } ?: toAdd.first()
      AddEnd.Refused("${lineOf(folderNow.substringAfterLast('/'), 120)} is a folder now, so j3 does not add it.")
    }
  }
  catch (_: GitUnavailable) {
    couldNot
  }
}

/** The Files line after Add to Git: `Added plan.md to Git.` / `Added 12 files of docs to Git.` */
fun addedLine(name: String, folder: Boolean, count: Int): String =
  if (!folder) "Added ${lineOf(name, 120)} to Git." else "Added $count ${if (count == 1) "file" else "files"} of ${lineOf(name, 120)} to Git."

/** The names git listed, each as text; null when one is not valid text, so that no other name would go back to git. */
internal fun namesAsText(raw: List<ByteArray>): List<String>? = raw.map { textOrNull(it) ?: return null }
