package j3.ui.chat

import j3.git.GitUnavailable
import j3.git.gitFields
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** How many folders a walk of a folder without git looks into at most. A walk that stops there is cut. */
const val WALK_FOLDER_LIMIT = 5_000

/** What was found of the names in a folder: the paths, and whether there are more than were asked for; or git failed. */
sealed interface Names {
  /** [untracked]: the paths that git tagged as other (`?`); null when the names were walked or not tagged, so nothing is known. */
  data class Found(val paths: List<String>, val cut: Boolean, val untracked: Set<String>? = null) : Names

  /** The folder is a checkout and git did not answer, or not in time. Nothing is known of its files. */
  data object Failed : Names
}

/**
 * Relative paths of the files in [folder], at most [limit] of them, in the order of the paths: git's view when the
 * folder is the top of a checkout (tracked and untracked files, ignored ones left out). A folder that is no checkout
 * is walked, and so is each folder on a computer without git; a walk stops after [maxFolders] folders, as cut. Links
 * are never followed and `.git` is skipped. Git lists a tracked file also when it is gone from the disk. A
 * [j3.projects.broadFolder] of [home] has no names at all. With [tagged], git also says which files it does not
 * track ([Names.Found.untracked]); the chat's index keeps its call. Reads the disk and may start git: not for the UI thread.
 */
fun folderNames(folder: Path, limit: Int, maxFolders: Int = WALK_FOLDER_LIMIT, home: String = j3.userHome(), tagged: Boolean = false): Names {
  // A folder that the disk does not speak of is not an empty one.
  if (!Files.isDirectory(folder)) return if (Files.exists(folder) || Files.notExists(folder)) Names.Found(emptyList(), cut = false) else Names.Failed
  // A folder at or above the home folder, or a whole disk, has no index: git and a walk would go through all of it.
  if (j3.projects.broadFolder(folder.toString(), home) != null) return Names.Found(emptyList(), cut = false)
  // Only the top of a checkout is asked: git would answer for whatever repository surrounds any other folder.
  if (Files.exists(folder.resolve(".git"))) {
    try {
      // One more than the cap tells that there are more. No further: a checkout can hold far more files than a menu can use.
      if (tagged) return taggedNames(folder, limit)
      val listed = gitFields(folder.toString(), limit + 1, "ls-files", "--cached", "--others", "--exclude-standard", "-z") ?: return Names.Failed
      val all = listed.distinct()
      return Names.Found(all.take(limit).sorted(), cut = listed.size > limit)
    }
    catch (_: GitUnavailable) {
    }
  }
  return walkedNames(folder, limit, maxFolders, home)
}

/**
 * The names of the checkout at [folder] with git's tag of each (`ls-files -t`): `?` is a file that git does not track,
 * every other tag one in the index. A path listed twice (the stages of a conflict) is one path, in the index. A field
 * of another shape makes the read fail: it is not taken as "not tracked". Starts git: not for the UI thread.
 */
private fun taggedNames(folder: Path, limit: Int): Names {
  val listed = gitFields(folder.toString(), limit + 1, "ls-files", "--cached", "--others", "--exclude-standard", "-t", "-z") ?: return Names.Failed
  val cached = HashSet<String>()
  val others = HashSet<String>()
  for (field in listed) {
    if (field.length < 3 || field[1] != ' ') return Names.Failed
    val path = field.substring(2)
    if (field[0] == '?') others += path else cached += path
  }
  val all = (cached + others).sorted()
  val kept = all.take(limit)
  return Names.Found(kept, cut = listed.size > limit || all.size > limit, untracked = kept.filterTo(HashSet()) { it in others && it !in cached })
}

/** The files that a walk finds. A folder on the way that cannot be read is passed over, as git does it; when [folder] itself cannot, nothing is known. */
private fun walkedNames(folder: Path, limit: Int, maxFolders: Int = WALK_FOLDER_LIMIT, home: String = j3.userHome()): Names {
  val found = ArrayList<String>()
  var failed = false
  var folders = 0
  var stopped = false
  try {
    // Without the option to follow links, a link is visited as a file and never entered.
    Files.walkFileTree(folder, object : SimpleFileVisitor<Path>() {
      override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
        // A junction of Windows: for the JDK it is a folder, and something else too.
        if (dir != folder && attrs.isOther) return FileVisitResult.SKIP_SUBTREE
        if (dir.fileName?.toString() == ".git") return FileVisitResult.SKIP_SUBTREE
        // `~/Library`, a guarded folder or a volume that the walk enters from outside: macOS would ask.
        if (dir != folder && j3.projects.passedOver(dir.toString(), folder.toString(), home)) return FileVisitResult.SKIP_SUBTREE
        if (++folders > maxFolders) {
          stopped = true
          return FileVisitResult.TERMINATE
        }
        return FileVisitResult.CONTINUE
      }

      override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
        // A submodule has a file where a repository has its folder: it is git's, like the folder.
        if (attrs.isRegularFile && file.fileName?.toString() != ".git") found += folder.relativize(file).joinToString("/")
        return if (found.size > limit) FileVisitResult.TERMINATE else FileVisitResult.CONTINUE
      }

      override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
        if (file == folder) failed = true
        return FileVisitResult.CONTINUE
      }
    })
  }
  catch (_: IOException) {
    failed = true
  }
  return if (failed) Names.Failed else Names.Found(found.take(limit).sorted(), cut = stopped || found.size > limit)
}

/**
 * The paths of [folderNames] for a menu or a search, [limit] at most. A checkout whose git fails is walked here: what
 * git ignores is then among the files, which is better than nothing to choose from. Not for the UI thread.
 */
fun listFiles(folder: Path, limit: Int = 20_000, home: String = j3.userHome()): List<String> = when (val names = folderNames(folder, limit, home = home)) {
  is Names.Found -> names.paths
  Names.Failed -> if (j3.projects.broadFolder(folder.toString(), home) != null) emptyList() else (walkedNames(folder, limit, home = home) as? Names.Found)?.paths.orEmpty()
}

/**
 * What git ignores in [folder], at most [limit] entries, in the order of the paths: a file by its path, a folder
 * once, ending in `/`, whatever it holds. Nothing when the folder is not the top of a checkout, or there is no git.
 * Starts git: not for the UI thread.
 */
fun ignoredNames(folder: Path, limit: Int, home: String = j3.userHome()): Names {
  if (!Files.isDirectory(folder) || !Files.exists(folder.resolve(".git")) || j3.projects.broadFolder(folder.toString(), home) != null) return Names.Found(emptyList(), cut = false)
  val listed = try {
    gitFields(folder.toString(), limit, "ls-files", "--others", "--ignored", "--exclude-standard", "--directory", "-z") ?: return Names.Failed
  }
  catch (_: GitUnavailable) {
    emptyList()
  }
  val kept = ArrayList<String>()
  // Sorted, a folder comes right before what it holds: git can name both, and the folder says it all.
  for (entry in listed.distinct().sorted()) {
    val folder = kept.lastOrNull()?.takeIf { it.endsWith("/") }
    if (folder == null || !entry.startsWith(folder)) kept += entry
  }
  return Names.Found(kept, cut = listed.size >= limit)
}

/** The entries of [ignoredNames]; none when git failed. */
fun ignoredEntries(folder: Path, limit: Int = 2_000): List<String> = (ignoredNames(folder, limit) as? Names.Found)?.paths.orEmpty()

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
