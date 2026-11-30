package j3.actions

import j3.worktrees.copyNames
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/** One row of the tab "Files for worktrees": a [path] from the top of the project, its tick, and what is said beside it ([warns]: in amber). */
data class FileRow(val path: String, val ticked: Boolean, val note: String?, val warns: Boolean)

/** The rows of the tab: the files the `j3.json` lists ([copied]), and those that were [found] in the project and are not listed. */
data class FilesTab(val copied: List<FileRow> = emptyList(), val found: List<FileRow> = emptyList())

const val SECRETS_NOTE = "may contain secrets; copied as is"

/** Whether [path] names an environment file: `.env`, `.env.local`, in any folder. */
fun isEnvFile(path: String): Boolean = path.substringAfterLast('/').startsWith(".env")

/** What is said beside [path], and whether it is a warning. The note of an environment file stays when the file is ticked. Only the name is looked at. */
fun fileNote(path: String): Pair<String?, Boolean> = when {
  copyNames(path) == null -> (if (isEnvFile(path)) "${j3.worktrees.NOT_A_PATH} · $SECRETS_NOTE" else j3.worktrees.NOT_A_PATH) to true
  isEnvFile(path) -> SECRETS_NOTE to true
  path == "CLAUDE.local.md" -> "your own instructions" to false
  path == ".claude/settings.local.json" -> "agent settings, yours" to false
  path == ".mcp.json" -> "MCP servers" to false
  path.startsWith(".codex/") -> "agent settings" to false
  else -> null to false
}

private fun row(path: String, ticked: Boolean): FileRow = fileNote(path).let { (note, warns) -> FileRow(path, ticked, note, warns) }

/**
 * The tab as it opens: every path the file [listed] is ticked, and every file that was [found] and is not listed is
 * a suggestion without a tick. j3 ticks no suggestion, and never an environment file.
 */
fun filesTab(listed: List<String>, found: List<String>): FilesTab {
  val copied = listed.distinct()
  return FilesTab(copied.map { row(it, ticked = true) }, found.distinct().filter { it !in copied }.map { row(it, ticked = false) })
}

/** The tab after a click on the row of [path]: its tick is the other way. The row stays where it is. */
fun toggled(tab: FilesTab, path: String): FilesTab {
  fun turn(rows: List<FileRow>) = rows.map { if (it.path == path) it.copy(ticked = !it.ticked) else it }
  return FilesTab(turn(tab.copied), turn(tab.found))
}

/** The paths that are ticked, in the order of the rows: what the list of the file is after a save. */
fun tickedPaths(tab: FilesTab): List<String> = (tab.copied + tab.found).filter { it.ticked }.map { it.path }

/** The name of the tab and the number beside it: how many files are ticked, nothing for none. */
fun filesTabTitle(tab: FilesTab): Pair<String, String?> = "Files for worktrees" to tickedPaths(tab).size.takeIf { it > 0 }?.toString()

/** The list to write for [tab], or null when it is the list the file has ([listed]): then nothing is written. */
fun copyListToSave(tab: FilesTab, listed: List<String>): List<String>? = tickedPaths(tab).takeIf { it != listed.distinct() }

/** What came of `Add path`. */
sealed interface AddPath {
  data class Added(val tab: FilesTab) : AddPath
  data class No(val reason: String) : AddPath
}

const val ADD_PATH_EMPTY = "Type the path of a file, from the top of the project."
const val ADD_PATH_REFUSED = "Not a file inside this project: a path from its top, without \"..\" and not in a .git."

/**
 * `Add path` with what was [typed]: a new ticked row at the end of the files that are copied. A path that has a
 * row is ticked there. The text is looked at first ([copyNames]). A path it lets through is given to [inside],
 * which says whether the path stays in the project as the disk has it ([staysInside]). A file that is not there
 * when a worktree is made is skipped then.
 */
fun addPath(tab: FilesTab, typed: String, inside: (String) -> Boolean = { true }): AddPath {
  val path = typed.trim()
  if (path.isEmpty()) return AddPath.No(ADD_PATH_EMPTY)
  if (copyNames(path) == null || !inside(path)) return AddPath.No(ADD_PATH_REFUSED)
  fun tick(rows: List<FileRow>) = rows.map { if (it.path == path) it.copy(ticked = true) else it }
  if ((tab.copied + tab.found).any { it.path == path }) return AddPath.Added(FilesTab(tick(tab.copied), tick(tab.found)))
  return AddPath.Added(tab.copy(copied = tab.copied + row(path, ticked = true)))
}

/**
 * Whether [path], from the top of the [project] folder, stays in that folder as the disk has it: as far as the path
 * is there, with every link resolved, it lies in the project folder as it really is. A file that is not there yet
 * is asked by the folders that are. A path through a link that leads out is no path of the project, however it is
 * spelled. Only what stands at the names is asked: no file is opened. Asks the disk: not for the UI thread.
 */
fun staysInside(project: Path, path: String): Boolean {
  val names = copyNames(path) ?: return false
  return try {
    val top = project.toRealPath()
    var there = top
    var at = top
    for (name in names) {
      at = at.resolve(name)
      if (!Files.exists(at, LinkOption.NOFOLLOW_LINKS)) break
      there = at
    }
    there.toRealPath().startsWith(top)
  }
  catch (_: IOException) {
    false
  }
  catch (_: SecurityException) {
    false
  }
}

/** The files that were found for the tab, by name, and why none could be found ([problem]; null when the look worked). */
data class FoundFiles(val names: List<String> = emptyList(), val problem: String? = null)

/** The most files of one folder that are offered. */
const val SUGGESTIONS_MAX = 24

const val SCAN_FAILED = "The project folder could not be read, so no file is suggested."
const val GIT_NOT_ASKED = "git could not be asked which files it tracks, so no file is suggested."

/**
 * The files of [folder] that a new worktree would lack: of `.claude/settings.local.json`, `CLAUDE.local.md`,
 * `.mcp.json`, the files in `.codex` and the `.env` files at the top, those that are there as regular files and
 * that git does not track. [tracked] says which of the given paths git tracks, null when it could not say: then
 * none is offered, and the reason is given.
 *
 * Only names are read: a folder is listed and a file is asked what it is, without following a link. No file is
 * opened. The project folder itself is taken as it really is, as everywhere in j3. Asks the disk and git: not for
 * the UI thread. [afterLook] is a seam for tests: it runs after a folder was looked at and before it is listed.
 */
fun findWorktreeFiles(folder: Path, afterLook: (String) -> Unit = {}, tracked: (List<String>) -> Set<String>?): FoundFiles {
  val candidates = ArrayList<String>()
  try {
    val top = folder.toRealPath()
    fun kind(path: Path): BasicFileAttributes? = try { Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS) } catch (_: java.nio.file.NoSuchFileException) { null }
    fun isFile(path: Path) = kind(path)?.isRegularFile == true
    fun isFolder(path: Path) = kind(path)?.let { it.isDirectory && !it.isSymbolicLink } == true
    /** The names of the regular files of [dir] that [wanted] says yes to, sorted, a few of them. */
    /**
     * The folder is looked at before and after: one that is a link, or another folder, by the time it was listed
     * gives no name. What stood at [name] of the top when the listing began is what the names are of.
     */
    fun filesOf(dir: Path, name: String, wanted: (String) -> Boolean): List<String> {
      val before = kind(dir)?.takeIf { it.isDirectory && !it.isSymbolicLink } ?: return emptyList()
      afterLook(name)
      val names = Files.newDirectoryStream(dir) { entry -> wanted(entry.fileName.toString()) }.use { entries ->
        entries.asSequence().take(10 * SUGGESTIONS_MAX).filter { isFile(it) }.map { it.fileName.toString() }.toList().sorted().take(SUGGESTIONS_MAX)
      }
      val after = kind(dir)
      val same = after != null && after.isDirectory && !after.isSymbolicLink && after.fileKey() == before.fileKey() && dir.toRealPath() == dir
      return if (same) names else emptyList()
    }
    if (isFolder(top.resolve(".claude")) && isFile(top.resolve(".claude").resolve("settings.local.json"))) candidates += ".claude/settings.local.json"
    if (isFile(top.resolve("CLAUDE.local.md"))) candidates += "CLAUDE.local.md"
    if (isFile(top.resolve(".mcp.json"))) candidates += ".mcp.json"
    candidates += filesOf(top.resolve(".codex"), ".codex") { true }.map { ".codex/$it" }
    candidates += filesOf(top, "") { it.startsWith(".env") }
  }
  catch (_: IOException) {
    return FoundFiles(problem = SCAN_FAILED)
  }
  catch (_: java.nio.file.DirectoryIteratorException) {
    // A folder that could not be listed to its end.
    return FoundFiles(problem = SCAN_FAILED)
  }
  catch (_: SecurityException) {
    return FoundFiles(problem = SCAN_FAILED)
  }
  // A name that could not stand in the list is not offered for it.
  val named = candidates.filter { copyNames(it) != null }.distinct()
  if (named.isEmpty()) return FoundFiles()
  val known = try { tracked(named) } catch (_: Exception) { null } ?: return FoundFiles(problem = GIT_NOT_ASKED)
  return FoundFiles(named.filter { it !in known })
}

/** Which of [paths] git tracks in the checkout at [folder]; null when git could not be asked. Each path is taken as it is written. Runs git: not for the UI thread. */
internal fun trackedByGit(folder: String, paths: List<String>): Set<String>? =
  // A path that is in a merge has up to three entries.
  j3.git.gitFields(folder, 3 * paths.size + 1, "--literal-pathspecs", "ls-files", "-z", "--", *paths.toTypedArray())?.toSet()
