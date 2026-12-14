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
      val paths = others.fields()
      if (paths.size > max) return@oneGitAtATime AddEnd.Refused("$name holds more than ${"%,d".format(java.util.Locale.ENGLISH, max)} new files. Add them in a terminal.")
      if (paths.isEmpty()) {
        val cached = showGit(dir, "ls-files", "-z", "--cached", "--", path, extraEnvironment = env)
        if (!cached.ok) return@oneGitAtATime couldNot
        if (cached.fields().isNotEmpty()) return@oneGitAtATime AddEnd.Refused("$name is in Git already.")
        // check-ignore takes paths, not patterns, and stops on the literal setting: it runs without it.
        val ignored = showGit(dir, "check-ignore", "-q", "--no-index", "--", path, extraEnvironment = env - "GIT_LITERAL_PATHSPECS")
        return@oneGitAtATime when (ignored.exit) {
          0 -> AddEnd.Refused("Git ignores $name now: nothing was added.")
          1 -> AddEnd.Refused("$name is gone: nothing was added.")
          else -> couldNot
        }
      }
      afterAddRead?.invoke()
      val add = runGit(
        dir, "add", "--pathspec-from-file=-", "--pathspec-file-nul", extraEnvironment = env,
        stdin = paths.joinToString("") { "$it\u0000" }.toByteArray(),
      )
      if (!add.ok) AddEnd.Refused(lastLines(add.output + "\n" + add.errors).joinToString(" ").ifEmpty { "Git did not add $name." })
      else AddEnd.Added(paths.size)
    }
  }
  catch (_: GitUnavailable) {
    couldNot
  }
}

/** The Files line after Add to Git: `Added plan.md to Git.` / `Added 12 files of docs to Git.` */
fun addedLine(name: String, folder: Boolean, count: Int): String =
  if (!folder) "Added ${lineOf(name, 120)} to Git." else "Added $count ${if (count == 1) "file" else "files"} of ${lineOf(name, 120)} to Git."
