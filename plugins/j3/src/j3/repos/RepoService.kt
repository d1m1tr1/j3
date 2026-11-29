package j3.repos

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.logger
import j3.git.GitUnavailable
import j3.git.showGit
import j3.projects.J3Projects
import j3.worktrees.WorktreeManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

private val LOG = logger<RepoService>()

/** The entries of the folder [path]; null when it cannot be read. Nothing is followed. */
internal fun listFolder(path: String): List<Entry>? = try {
  Files.newDirectoryStream(Path.of(path)).use { stream ->
    stream.map { Entry(it.fileName.toString(), Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS), Files.isSymbolicLink(it)) }
  }
}
catch (_: Exception) {
  null
}

/** The most of a `.gitmodules` file that is read. */
private const val GITMODULES_MAX_BYTES = 1024 * 1024L

/**
 * The text of the `.gitmodules` file of the repository at [root], and the state of its submodules in the form of
 * `git submodule status` ([statusFromIndex]), from one `git ls-files --stage`. Without the file git is not asked.
 * Reading only: the command runs nothing that the repository names, and nothing is fetched. Each is null when it
 * cannot be read.
 */
internal fun readSubmodules(root: String, environment: Map<String, String> = emptyMap()): Pair<String?, String?> {
  val file = Path.of(root, ".gitmodules")
  val text = try {
    if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.size(file) <= GITMODULES_MAX_BYTES) Files.readString(file) else null
  }
  catch (_: Exception) {
    null
  } ?: return null to null
  val paths = submodulePaths(text)
  if (paths.isEmpty()) return text to null
  val status = try {
    // git answers for whatever repository surrounds a folder: asked only at the top of a checkout.
    if (!WorktreeManager().isRepository(root)) null
    else showGit(root, "ls-files", "--stage", "-z", "--", *paths.toTypedArray(), extraEnvironment = environment).takeIf { it.ok }?.fields()?.let { entries ->
      statusFromIndex(entries) { path -> reachedWithoutLink(root, path) && Files.exists(Path.of(root, path, ".git"), LinkOption.NOFOLLOW_LINKS) }
    }
  }
  catch (_: GitUnavailable) {
    null
  }
  return text to status
}

/** Whether the folder at [path] in the repository [root] is reached through no link. */
internal fun reachedWithoutLink(root: String, path: String): Boolean {
  var at = Path.of(root)
  for (part in Path.of(path)) {
    at = at.resolve(part)
    if (Files.isSymbolicLink(at)) return false
  }
  return true
}

/** Scans the folder [project] on the disk: the repositories in it, and the submodules of each. Not for the UI thread. */
internal fun scanProject(project: String, environment: Map<String, String> = emptyMap()): ScanResult {
  val found = scanFolder(project, ::listFolder)
  return found.copy(repos = withSubmodules(found.repos, ::reachedWithoutLink) { readSubmodules(it, environment) })
}

/**
 * The repositories of every project. A project is scanned when it is first seen, and again only when the user asks
 * ([rescan]): what a scan found is remembered in [RepoStore]. Scans run off the UI thread, one at a time.
 */
@Service(Service.Level.APP)
class RepoService(private val scope: CoroutineScope) {
  private val store = RepoStore()
  private val _repos = MutableStateFlow<Map<String, ScanResult>>(emptyMap())
  private val lock = Any()

  /** The projects whose scan is asked for and has not ended. */
  private val scanning = HashSet<String>()
  private var loaded = false

  /** What the last scan of each project found. */
  val repos: StateFlow<Map<String, ScanResult>> = _repos

  init {
    scope.launch(Dispatchers.IO) { ensure(J3Projects().list()) }
  }

  /** The repositories of each project, as lists. */
  fun lists(): Map<String, List<Repo>> = _repos.value.mapValues { it.value.repos }

  /**
   * Makes what is known fit [projects]: a project that the store has nothing for is scanned, off the UI thread, and
   * a project that is no longer one is forgotten. A project that was scanned is not scanned again here. Not for the UI thread.
   */
  fun ensure(projects: List<String>) {
    val unknown = synchronized(lock) {
      if (!loaded) {
        _repos.value = store.all()
        loaded = true
      }
      for (gone in _repos.value.keys - projects.toSet()) {
        store.forget(gone)
        _repos.value -= gone
      }
      projects.filter { it !in _repos.value && scanning.add(it) }
    }
    for (project in unknown) scope.launch(Dispatchers.IO) { scan(project) }
  }

  /** Scans [project] again, off the UI thread. Does nothing while a scan of it runs. */
  fun rescan(project: String) {
    if (!synchronized(lock) { scanning.add(project) }) return
    scope.launch(Dispatchers.IO) { scan(project) }
  }

  private fun scan(project: String) {
    try {
      val found = scanProject(project)
      synchronized(lock) {
        store.put(project, found)
        _repos.value += project to found
      }
      LOG.info("j3 repos: ${found.repos.size} in ${folderName(project)}, looked at ${found.looked} folders${if (found.capped) ", capped" else ""}")
    }
    catch (e: Exception) {
      LOG.warn("j3 repos: the scan of a project failed: ${e.javaClass.simpleName}")
    }
    finally {
      synchronized(lock) { scanning.remove(project) }
    }
  }

  companion object {
    fun getInstance(): RepoService = ApplicationManager.getApplication().getService(RepoService::class.java)
  }
}
