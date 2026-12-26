package j3.projects

import j3.form
import j3.repos.RepoKind
import j3.repos.ScanResult
import j3.setup.AgentSetup
import j3.setup.SetupGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** One thing j3 looks for in a folder just added: still being looked for, found, or not known because the read failed. */
sealed interface Found<out T> {
  data object Looking : Found<Nothing>
  data class Value<T>(val value: T) : Found<T>
  /** The read failed or was refused: j3 does not know, and never says "none" for it. */
  data object NotChecked : Found<Nothing>
}

/** Files changed in the repositories of a folder: how many, and the names of the repositories that have any. */
data class Changed(val files: Int, val repos: List<String>)

/** The commands of a folder: whether it has a `j3.json`, and what the usual files declare ([j3.actions.suggestScripts]), with the files they are in. */
data class Commands(val j3Json: Boolean, val found: List<String>, val sources: List<String>)

/** How many files a folder holds, up to a limit ([capped] when the count stopped there), and the kind most of them are. */
data class FileCount(val count: Int, val capped: Boolean, val mostly: String?, val broad: Boolean = false)

/**
 * What j3 saw in a folder just added. Names and counts only: no file's contents and no value of a setting.
 * [repos] are the initialised repositories by their names, [notReady] the submodules that are not initialised,
 * [setup] the agent setup of the folder itself (not the user's own) by kind, [worktrees] whether worktrees can be
 * made (the folder is the top of a checkout).
 */
data class FirstLook(
  val repos: Found<List<String>> = Found.Looking,
  val notReady: Found<List<String>> = Found.Looking,
  val changed: Found<Changed> = Found.Looking,
  val setup: Found<Map<SetupGroup, Int>> = Found.Looking,
  val commands: Found<Commands> = Found.Looking,
  val worktrees: Found<Boolean> = Found.Looking,
  val files: Found<FileCount> = Found.Looking,
)

/** Where the file count stops: `10 000+`. */
const val FIRST_LOOK_FILE_LIMIT = 10_000

/** How many folders the file count looks into at most: a count that stops there says `10 000+` too. */
const val FIRST_LOOK_FOLDER_LIMIT = 2_000

/** The files and folders of the folder's own agent setup: one that is there and cannot be read makes the setup not checked. */
private val SETUP_FILES = listOf("CLAUDE.md", "CLAUDE.local.md", "AGENTS.md", ".mcp.json", ".claude", ".claude/CLAUDE.md", ".claude/skills", ".claude/commands", ".claude/agents", ".codex")

/** Whether one of [names] is in [folder] (not as a link) and cannot be read. */
private fun unreadable(folder: Path, names: List<String>): Boolean = names.any { name ->
  val path = folder.resolve(name)
  Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(path) && !Files.isReadable(path)
}

/**
 * Reads the setup of [folder] alone, with an empty home folder made for this one reading: the user's own setup
 * applies to every folder and is shown in Details. The empty folder is new each time, so nobody can have put anything in it.
 */
private fun folderSetup(agentId: String, folder: Path): AgentSetup? {
  val reader = j3.setup.setupReaderFor(agentId) ?: return null
  val home = Files.createTempDirectory("j3-first-look-home")
  try {
    return reader.read(home, folder)
  }
  finally {
    Files.deleteIfExists(home)
  }
}

/**
 * Where [firstLook] reads from. Each reads files or asks git with read-only commands that run nothing the
 * repository or the user's configuration names; none runs anything from the folder. Not for the UI thread.
 */
class FirstLookSources(
  val list: (Path) -> Boolean = { folder -> Files.newDirectoryStream(folder).use { true } },
  val scan: (String) -> ScanResult = { j3.repos.scanProject(it) },
  /** The number of changed files of the repository at the path, in the added folder given; null when git could not say. */
  val changed: (root: String, project: String) -> Int? = { root, project -> changedFiles(root, project) },
  val setup: (agentId: String, folder: Path) -> AgentSetup? = ::folderSetup,
  val suggestions: (String) -> Map<String, String> = { j3.actions.readSuggestionFiles(it) },
  val files: (Path, Int) -> FileCount = ::countFiles,
)

/**
 * What j3 sees in [folder], for the block of a project just added. The first value has every part [Found.Looking];
 * the parts fill in one after another. A part whose read fails is [Found.NotChecked]. Runs on IO.
 */
fun firstLook(
  folder: Path, agentId: String, sources: FirstLookSources = FirstLookSources(), fileLimit: Int = FIRST_LOOK_FILE_LIMIT, home: String = j3.userHome(),
): Flow<FirstLook> = flow {
  var look = FirstLook()
  emit(look)
  val readable = try { sources.list(folder) } catch (_: Exception) { false }
  if (!readable) {
    emit(FirstLook(Found.NotChecked, Found.NotChecked, Found.NotChecked, Found.NotChecked, Found.NotChecked, Found.NotChecked, Found.NotChecked))
    return@flow
  }
  val scan = try { sources.scan(folder.form()) } catch (_: Exception) { null }
  look = if (scan == null) look.copy(repos = Found.NotChecked, notReady = Found.NotChecked, changed = Found.NotChecked, worktrees = Found.NotChecked)
  else look.copy(
    repos = Found.Value(scan.repos.filter { it.initialised }.map { it.name }),
    notReady = Found.Value(scan.repos.filter { !it.initialised }.map { it.name }),
    worktrees = Found.Value(scan.repos.any { it.kind == RepoKind.SELF }),
  )
  emit(look)
  if (scan != null) {
    var files = 0
    val with = ArrayList<String>()
    var failed = false
    for (repo in scan.repos.filter { it.initialised }) {
      val count = try { sources.changed(repo.root, folder.form()) } catch (_: Exception) { null }
      if (count == null) { failed = true; break }
      files += count
      if (count > 0) with += repo.name
    }
    look = look.copy(changed = if (failed) Found.NotChecked else Found.Value(Changed(files, with)))
    emit(look)
  }
  // A setup file that is there and cannot be read: the reader would pass over it, and the count would say less than there is.
  val setup = if (unreadable(folder, SETUP_FILES)) null else try { sources.setup(agentId, folder) } catch (_: Exception) { null }
  look = look.copy(setup = if (setup == null) Found.NotChecked else Found.Value(setup.groups.mapValues { it.value.size }.filterValues { it > 0 }))
  emit(look)
  look = look.copy(commands = try {
    if (unreadable(folder, j3.actions.SUGGESTION_FILES)) throw java.io.IOException("a file of commands cannot be read")
    val read = sources.suggestions(folder.form())
    val found = j3.actions.suggestScripts(read).filter { !it.runOnWorktreeCreate }.map { it.command }
    // The files the commands come from: each file alone gives what it declares.
    val sources = read.keys.filter { name -> j3.actions.suggestScripts(mapOf(name to read.getValue(name))).any { !it.runOnWorktreeCreate } }
    Found.Value(Commands(Files.exists(folder.resolve("j3.json")), found, sources))
  }
  catch (_: Exception) {
    Found.NotChecked
  })
  emit(look)
  // A folder at or above the home folder, or a whole disk, is not counted: that would walk all of it.
  val broad = broadFolder(folder.form(), home) != null
  look = look.copy(files = if (broad) Found.Value(FileCount(0, capped = false, mostly = null, broad = true))
                           else try { Found.Value(sources.files(folder, fileLimit)) } catch (_: Exception) { Found.NotChecked })
  emit(look)
}.flowOn(Dispatchers.IO)

/**
 * How many files git counts as changed in the repository at [root]: uncommitted and untracked. A read-only command
 * that runs nothing the repository names ([j3.git.showGit]). Null when git could not say.
 */
fun changedFiles(root: String, project: String = root, home: String = j3.userHome()): Int? {
  // No git of the added folder is run, wherever in it the repository is: [project] is the folder git must not be a file of.
  val status = j3.git.showGit(root, "status", "--porcelain", "-z", "--no-renames", untrackedFlag(root, "--untracked-files=all", home), "--ignore-submodules=dirty", folder = project)
  if (!status.ok) return null
  return status.output.split('\u0000').count { it.isNotBlank() }
}

/** The kinds of file by extension, for `mostly Markdown`. */
private val KINDS = mapOf(
  "md" to "Markdown", "markdown" to "Markdown", "kt" to "Kotlin", "kts" to "Kotlin", "java" to "Java", "go" to "Go", "rs" to "Rust", "py" to "Python",
  "ts" to "TypeScript", "tsx" to "TypeScript", "js" to "JavaScript", "jsx" to "JavaScript", "swift" to "Swift", "c" to "C", "h" to "C", "cpp" to "C++",
  "cs" to "C#", "rb" to "Ruby", "php" to "PHP", "txt" to "text", "html" to "HTML", "css" to "CSS", "json" to "JSON", "yaml" to "YAML", "yml" to "YAML",
)

/**
 * Counts the files under [folder] up to [limit], without following a link and passing over the folders a scan passes
 * over ([j3.repos.skippedByName]: hidden ones, `node_modules`, …, and [passedOver] of [home]). It stops after
 * [maxFolders] folders too, as capped. [FileCount.mostly] is the kind more than half of the files are, by extension;
 * null when none is.
 */
fun countFiles(folder: Path, limit: Int = FIRST_LOOK_FILE_LIMIT, maxFolders: Int = FIRST_LOOK_FOLDER_LIMIT, home: String = j3.userHome()): FileCount {
  var count = 0
  var capped = false
  var folders = 0
  val kinds = HashMap<String, Int>()
  Files.walkFileTree(folder, object : SimpleFileVisitor<Path>() {
    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
      // With isOther a junction of Windows, which leads out as a link does.
      if (dir != folder && (attrs.isOther || j3.repos.skippedByName(dir.fileName.toString()) || passedOver(dir.toString(), folder.form(), home))) return FileVisitResult.SKIP_SUBTREE
      if (++folders > maxFolders) {
        capped = true
        return FileVisitResult.TERMINATE
      }
      return FileVisitResult.CONTINUE
    }

    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
      if (!attrs.isRegularFile) return FileVisitResult.CONTINUE
      if (count >= limit) {
        capped = true
        return FileVisitResult.TERMINATE
      }
      count++
      KINDS[file.fileName.toString().substringAfterLast('.', "").lowercase()]?.let { kinds.merge(it, 1, Int::plus) }
      return FileVisitResult.CONTINUE
    }

    // A folder or file that cannot be read: the count would be short, so there is none.
    override fun visitFileFailed(file: Path, exc: java.io.IOException): FileVisitResult = throw exc
  })
  val mostly = kinds.maxByOrNull { it.value }?.takeIf { it.value * 2 > count }?.key
  return FileCount(count, capped, mostly)
}
