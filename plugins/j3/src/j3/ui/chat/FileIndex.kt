package j3.ui.chat

import j3.git.GitUnavailable
import j3.git.gitFields
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * Relative paths of the files in [folder], at most [limit] of them, in the order of the paths: git's view when the
 * folder is the top of a checkout (tracked and untracked files, ignored ones left out), a walk otherwise. Links are
 * never followed and `.git` is skipped. Reads the disk and may start git: not for the UI thread.
 */
fun listFiles(folder: Path, limit: Int = 20_000): List<String> {
  if (!Files.isDirectory(folder)) return emptyList()
  // Only the top of a checkout is asked: git would answer for whatever repository surrounds any other folder.
  if (Files.exists(folder.resolve(".git"))) {
    val listed = try {
      // Read up to the cap and no further: a checkout can hold far more files than a menu can use.
      gitFields(folder.toString(), limit, "ls-files", "--cached", "--others", "--exclude-standard", "-z")
    }
    catch (_: GitUnavailable) {
      null
    }
    if (listed != null) return listed.distinct().sorted()
  }
  val found = ArrayList<String>()
  try {
    // Without the option to follow links, a link is visited as a file and never entered.
    Files.walkFileTree(folder, object : SimpleFileVisitor<Path>() {
      override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult =
        if (dir.fileName?.toString() == ".git") FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE

      override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
        // A submodule has a file where a repository has its folder: it is git's, like the folder.
        if (attrs.isRegularFile && file.fileName?.toString() != ".git") found += folder.relativize(file).joinToString("/")
        return if (found.size >= limit) FileVisitResult.TERMINATE else FileVisitResult.CONTINUE
      }

      override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE
    })
  }
  catch (_: IOException) {
  }
  return found.take(limit).sorted()
}

/**
 * What git ignores in [folder], at most [limit] entries, in the order of the paths: a file by its path, a folder
 * once, ending in `/`, whatever it holds. Empty when the folder is not the top of a checkout. Starts git: not for
 * the UI thread.
 */
fun ignoredEntries(folder: Path, limit: Int = 2_000): List<String> {
  if (!Files.isDirectory(folder) || !Files.exists(folder.resolve(".git"))) return emptyList()
  val listed = try {
    gitFields(folder.toString(), limit, "ls-files", "--others", "--ignored", "--exclude-standard", "--directory", "-z")
  }
  catch (_: GitUnavailable) {
    null
  }
  val kept = ArrayList<String>()
  // Sorted, a folder comes right before what it holds: git can name both, and the folder says it all.
  for (entry in listed.orEmpty().distinct().sorted()) {
    val folder = kept.lastOrNull()?.takeIf { it.endsWith("/") }
    if (folder == null || !entry.startsWith(folder)) kept += entry
  }
  return kept
}

/** Whether every character of [query] occurs in [text] in order. Both in lower case. */
private fun inOrder(query: String, text: String): Boolean {
  var at = 0
  for (c in text) {
    if (at < query.length && c == query[at]) at++
  }
  return at == query.length
}

/**
 * Best matches of [query] among [paths]: every character of the query must occur in the path in order, case aside.
 * A hit in the file name comes before a hit that needs the folder, and characters side by side come before scattered
 * ones; within that, shorter paths first. An empty query gives the first [limit] paths as they are.
 */
fun matchFiles(paths: List<String>, query: String, limit: Int = 20): List<String> {
  if (query.isEmpty()) return paths.take(limit)
  val wanted = query.lowercase()
  val ranked = ArrayList<Pair<Int, String>>()
  for (path in paths) {
    val lower = path.lowercase()
    val name = lower.substringAfterLast('/')
    val rank = when {
      name.startsWith(wanted) -> 0
      wanted in name -> 1
      inOrder(wanted, name) -> 2
      wanted in lower -> 3
      inOrder(wanted, lower) -> 4
      else -> continue
    }
    ranked += rank to path
  }
  return ranked.sortedWith(compareBy<Pair<Int, String>> { it.first }.thenBy { it.second.length }.thenBy { it.second }).take(limit).map { it.second }
}

/** How a path is written into a message: `@src/a.kt`, or with backticks when it contains whitespace. */
fun mention(path: String): String = if (path.any { it.isWhitespace() }) "@`$path`" else "@$path"

/** A file as a menu row: its name, and the folder it is in. */
fun fileRow(path: String): MenuRow = MenuRow(path.substringAfterLast('/'), path.substringBeforeLast('/', ""))

/** The rows of a menu of [count] that are drawn, [size] at most, so that the [selected] one is among them. */
fun menuWindow(selected: Int, count: Int, size: Int = 8): IntRange {
  if (count <= 0) return IntRange.EMPTY
  val start = (selected.coerceIn(0, count - 1) - size + 1).coerceAtLeast(0)
  return start..(minOf(start + size, count) - 1)
}
