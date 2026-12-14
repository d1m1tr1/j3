package j3.git

import j3.changes.GitignoreWrite
import java.io.IOException
import java.nio.file.Path

/** [text] with a `\` before each `\`, `*`, `?` and `[`: letters that git reads as a pattern. */
private fun escapeLetters(text: String): String = buildString {
  for (c in text) {
    if (c == '\\' || c == '*' || c == '?' || c == '[') append('\\')
    append(c)
  }
}

/** [text] escaped as [escapeLetters] does, and a leading `#` or `!`, which would make a comment or a negation of a line. */
internal fun escapeIgnore(text: String): String = (if (text.startsWith("#") || text.startsWith("!")) "\\" else "") + escapeLetters(text)

/**
 * The line of `.gitignore` for the row at [path] from the repository's top: `/docs/plan.md`, `/docs/` for a [folder].
 * The `/` before it ties it to the top, so it names that row alone and a leading `#` or `!` is a letter like another;
 * git's pattern letters are escaped, and each space at the end of the line, which git would drop. Null for a name with
 * a line break: no line can hold it.
 */
fun ignoreLine(path: String, folder: Boolean): String? {
  if (path.isEmpty() || path.any { it == '\n' || it == '\r' }) return null
  val body = escapeLetters(path.trimEnd('/'))
  if (folder) return "/$body/"
  val spaces = body.length - body.trimEnd(' ').length
  return "/" + body.trimEnd(' ') + "\\ ".repeat(spaces)
}

/** The Files line after the write [write] of [line] and `check-ignore` ([checkExit]; null: it did not run). */
fun ignoredLine(line: String, write: GitignoreWrite, checkExit: Int?): String = when {
  write !is GitignoreWrite.Added -> j3.changes.gitignoreNote(write)
  checkExit == 0 -> "Added $line to .gitignore."
  checkExit == 1 -> "Added $line to .gitignore, but a later line lets it in."
  else -> "Added $line to .gitignore. j3 could not check that Git ignores it now."
}

/**
 * Add to .gitignore for the row at [path] (a [folder] or a file) of the repository whose real top is [repository]:
 * the checks (no link on the way, the top proved, the row still untracked), the write of [ignoreLine] at the end of
 * the top `.gitignore`, and `check-ignore` of the row. [environment] is for a test. Gives the Files line. Runs git and
 * writes a file: not for the UI thread.
 */
internal fun addToIgnore(repository: String, path: String, folder: Boolean, environment: Map<String, String> = emptyMap()): String {
  val name = lineOf(path.trimEnd('/').substringAfterLast('/').ifEmpty { path }, 120)
  val couldNot = "j3 could not read $name in Git: nothing was done."
  if (j3.ui.right.touchesGit(path)) return j3.ui.right.WHY_GIT
  val line = ignoreLine(path, folder) ?: return "A name with a line break cannot go into .gitignore."
  val given = Path.of(repository).toAbsolutePath().normalize()
  val top = try { given.toRealPath() } catch (_: IOException) { return couldNot }
  if (top != given) return couldNot
  placed(top, path.trimEnd('/')) ?: return "$name is behind a link now, so j3 does not add it to .gitignore."
  val dir = top.toString()
  val env = environment + mapOf("GIT_LITERAL_PATHSPECS" to "1") + (top.parent?.let { mapOf("GIT_CEILING_DIRECTORIES" to it.toString()) } ?: emptyMap())
  return try {
    oneGitAtATime(dir) {
      val shown = showGit(dir, "rev-parse", "--show-toplevel", extraEnvironment = env)
      if (shown.output.takeIf { shown.ok }?.let { runCatching { Path.of(it).toRealPath() }.getOrNull() } != top) return@oneGitAtATime couldNot
      // Untracked first, then the index: a row that Git tracks by the second read gets the words of ruling 3.
      if (!folder) {
        val others = showGit(dir, "ls-files", "-z", "--others", "--exclude-standard", "--", path, extraEnvironment = env)
        if (!others.ok) return@oneGitAtATime couldNot
        val cached = showGit(dir, "ls-files", "-z", "--cached", "--", path, extraEnvironment = env)
        if (!cached.ok) return@oneGitAtATime couldNot
        if (cached.fields().isNotEmpty()) return@oneGitAtATime "$name is in Git now, so it was not added to .gitignore."
        if (others.fields().isEmpty()) {
          val ignored = showGit(dir, "check-ignore", "-q", "--no-index", "--", path, extraEnvironment = checkIgnoreEnvironment(env))
          return@oneGitAtATime when (ignored.exit) {
            0 -> "Git ignores $name already."
            1 -> "$name is gone: nothing was added to .gitignore."
            else -> couldNot
          }
        }
      }
      else {
        // A tracked file is not hidden by a line: nothing is written (ruling 3).
        val cached = showGit(dir, "ls-files", "-z", "--cached", "--", path, extraEnvironment = env)
        if (!cached.ok) return@oneGitAtATime couldNot
        if (cached.fields().isNotEmpty()) return@oneGitAtATime "$name is in Git now, so it was not added to .gitignore."
      }
      afterIgnoreRead?.invoke()
      val write = j3.changes.addToGitignore(top, listOf(line))
      if (write !is GitignoreWrite.Added) return@oneGitAtATime ignoredLine(line, write, null)
      // Another program can have staged the row meanwhile: a line does not hide a tracked file, and the line says so.
      val now = showGit(dir, "ls-files", "-z", "--cached", "--", path, extraEnvironment = env)
      if (now.ok && now.fields().isNotEmpty()) return@oneGitAtATime "Added $line to .gitignore, but $name is in Git now: the line does not hide it."
      val check = showGit(dir, "check-ignore", "-q", "--no-index", "--", path, extraEnvironment = checkIgnoreEnvironment(env)).exit
      ignoredLine(line, write, if (now.ok) check else null)
    }
  }
  catch (_: GitUnavailable) {
    couldNot
  }
}

/** For a test: runs between the checks and the write. */
internal var afterIgnoreRead: (() -> Unit)? = null

/**
 * The settings for `check-ignore`: it takes paths, not patterns, and stops on the literal setting. The setting is
 * turned off by its value, so that one that j3 itself was started with is off too.
 */
internal fun checkIgnoreEnvironment(env: Map<String, String>): Map<String, String> = env + ("GIT_LITERAL_PATHSPECS" to "0")
