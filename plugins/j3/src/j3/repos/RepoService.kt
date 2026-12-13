package j3.repos

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.logger
import j3.git.GitUnavailable
import j3.git.showGit
import j3.projects.J3Projects
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

private val LOG = logger<RepoService>()

/**
 * The text of [file], which is opened without following a link and read to [maxBytes] at most; null for a link,
 * for a file that is larger, also when it grew after it was opened, and for a file that cannot be read.
 */
internal fun readBounded(file: Path, maxBytes: Long): String? = try {
  // A plain file alone: to open a pipe waits for whoever writes to it.
  if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) null
  else Files.newByteChannel(file, setOf(java.nio.file.StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)).use { channel ->
    val buffer = java.nio.ByteBuffer.allocate((maxBytes + 1).toInt())
    while (buffer.hasRemaining() && channel.read(buffer) >= 0) Unit
    if (buffer.position() > maxBytes) null else String(buffer.array(), 0, buffer.position(), Charsets.UTF_8)
  }
}
catch (_: Exception) {
  null
}

/** The most entries of one folder that are kept. */
private const val FOLDER_MAX_ENTRIES = 20_000

/**
 * The entries of the folder [path] that a scan needs: its folders, and its `.git` whatever it is. No more than
 * [maxEntries] are kept, however many the folder has. Null when it cannot be read. Nothing is followed.
 */
internal fun listFolder(path: String, maxEntries: Int = FOLDER_MAX_ENTRIES): List<Entry>? = try {
  Files.newDirectoryStream(Path.of(path)).use { stream ->
    val kept = ArrayList<Entry>()
    // Asked by its name, and not met in the listing: a folder with more entries than are kept is a repository all the same.
    val git = Path.of(path, ".git")
    if (Files.exists(git, LinkOption.NOFOLLOW_LINKS)) kept += Entry(".git", Files.isDirectory(git, LinkOption.NOFOLLOW_LINKS), Files.isSymbolicLink(git))
    for (entry in stream) {
      if (kept.size >= maxEntries) break
      val name = entry.fileName.toString()
      if (name != ".git" && Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) kept += Entry(name, true, false)
    }
    kept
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
 * Reading only: the command runs nothing that the repository names, nothing is fetched, and the git that runs is
 * never a file of [project], the folder that was scanned. Each is null when it cannot be read.
 */
internal fun readSubmodules(root: String, project: String, environment: Map<String, String> = emptyMap()): Pair<String?, String?> {
  val text = readBounded(Path.of(root, ".gitmodules"), GITMODULES_MAX_BYTES) ?: return null to null
  val paths = submodulePaths(text)
  if (paths.isEmpty()) return text to null
  val status = try {
    // git answers for whatever repository surrounds a folder: asked only at the top of a checkout.
    val top = showGit(root, "rev-parse", "--show-toplevel", extraEnvironment = environment, folder = project).takeIf { it.ok }?.output
    val isTop = top != null && try { Path.of(top).toRealPath() == Path.of(root).toRealPath() } catch (_: Exception) { false }
    if (!isTop) null
    else showGit(root, "ls-files", "--stage", "-z", "--", *paths.toTypedArray(), extraEnvironment = environment, folder = project).takeIf { it.ok }?.fields()?.let { entries ->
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

/**
 * Scans the folder [project] on the disk: the repositories in it, and the submodules of each. A [j3.projects.broadFolder]
 * of [home] is scanned at its top only, without its submodules. Not for the UI thread.
 */
internal fun scanProject(project: String, environment: Map<String, String> = emptyMap(), home: String = System.getProperty("user.home")): ScanResult {
  // A project at or above the home folder, or a whole disk, is looked at at its top only.
  val depth = if (j3.projects.broadFolder(project, home) != null) 0 else 2
  val found = scanFolder(project, ::listFolder, maxDepth = depth, passOver = { j3.projects.passedOver(it, project, home) })
  // Its submodules are below its top: they are not read either.
  if (depth == 0) return found
  return found.copy(repos = withSubmodules(found.repos, ::reachedWithoutLink) { readSubmodules(it, project, environment) })
}

/** The worktree at [worktree] of a thread of [project] as a repository, with its submodules. Not for the UI thread. */
internal fun worktreeReposOf(worktree: String, project: String, environment: Map<String, String> = emptyMap()): List<Repo> =
  withSubmodules(listOf(Repo(worktree, worktree, folderName(project), RepoKind.SELF)), ::reachedWithoutLink) { readSubmodules(it, worktree, environment) }
    // Named by its path in the worktree, and of the project of the thread.
    .map { it.copy(project = project) }

/**
 * The repositories of every project. A project is scanned when it is first seen, and again only when the user asks
 * ([rescan]): what a scan found is remembered in [RepoStore]. Scans run off the UI thread, one at a time.
 */
@Service(Service.Level.APP)
class RepoService(private val scope: CoroutineScope) {
  private val store = RepoStore()
  private val _repos = MutableStateFlow<Map<String, ScanResult>>(emptyMap())
  private val lock = Any()

  /** The projects as [ensure] last heard them; null before it heard any. A scan of a folder that is no project any more is dropped. */
  private var current: Set<String>? = null

  /** The projects whose scan is asked for and has not ended. */
  private val scanning = HashSet<String>()
  private var loaded = false

  /** What the last scan of each project found. */
  val repos: StateFlow<Map<String, ScanResult>> = _repos

  init {
    scope.launch(Dispatchers.IO) { ensure(J3Projects().list()) }
  }

  private val _worktreeRepos = MutableStateFlow<Map<String, List<Repo>>>(emptyMap())

  /** The worktrees whose reading is asked for and has not ended, by the id of the thread. */
  private val readingWorktrees = HashSet<String>()

  /**
   * The repositories of the worktree of each thread whose tab is open, by the id of the thread: the worktree
   * itself, and its submodules. Read once when the tab opens, and kept in memory.
   */
  val worktreeRepos: StateFlow<Map<String, List<Repo>>> = _worktreeRepos

  /**
   * Makes [worktreeRepos] fit the [open] threads, each as its id, its worktree and its project: a worktree that is
   * not known is read once, off the calling thread, and a thread that is not open any more is forgotten.
   */
  fun readWorktrees(open: List<Triple<String, String, String>>) {
    val unknown = synchronized(lock) {
      val ids = open.map { it.first }.toSet()
      if (_worktreeRepos.value.keys.any { it !in ids }) _worktreeRepos.value = _worktreeRepos.value.filterKeys { it in ids }
      // A thread whose worktree is another folder by now is read again.
      open.filter { (id, worktree, _) -> _worktreeRepos.value[id]?.firstOrNull()?.root != worktree && readingWorktrees.add(id) }
    }
    for ((id, worktree, project) in unknown) scope.launch(Dispatchers.IO) { readWorktree(id, worktree, project) }
  }

  /** Reads the submodules of the worktree of the thread [threadId] again, off the calling thread: after they were initialised. */
  fun rereadWorktree(threadId: String, worktree: String, project: String) {
    val free = synchronized(lock) {
      // A reading that goes on may have looked before the change: it is followed by one more.
      if (readingWorktrees.add(threadId)) true else { readAgain[threadId] = worktree to project; false }
    }
    if (free) scope.launch(Dispatchers.IO) { readWorktree(threadId, worktree, project) }
  }

  private fun readWorktree(threadId: String, worktree: String, project: String) {
    try {
      val found = worktreeReposOf(worktree, project)
      synchronized(lock) { _worktreeRepos.value += threadId to found }
    }
    catch (e: Exception) {
      LOG.warn("j3 repos: the worktree of a thread could not be read: ${e.javaClass.simpleName}")
    }
    finally {
      val again = synchronized(lock) {
        readingWorktrees.remove(threadId)
        readAgain.remove(threadId)
      }
      if (again != null) rereadWorktree(threadId, again.first, again.second)
    }
  }

  /** The runs of `git submodule update --init`, one per thread at a time. */
  val inits = SubmoduleInits { folder -> initSubmodules(folder) }

  /** The worktrees that are to be read once more when the reading that goes on ends, by the id of the thread, each with its folder and its project. */
  private val readAgain = HashMap<String, Pair<String, String>>()

  /** The line of the tab of the thread [threadId] about the submodules of its worktree, as it changes. */
  fun submoduleLine(threadId: String): StateFlow<SubmoduleLine?> =
    kotlinx.coroutines.flow.combine(_worktreeRepos, inits.states) { _, _ -> submoduleLineNow(threadId) }
      .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(), submoduleLineNow(threadId))

  /** That line as it is now. */
  fun submoduleLineNow(threadId: String): SubmoduleLine? = submoduleLine(_worktreeRepos.value[threadId], worktree = true, inits.stateOf(threadId))

  /**
   * Initialises the submodules of the worktree of the thread [threadId], off the calling thread, and reads the
   * worktree again. Only for a thread in a worktree that was read: its folder and its project are those of that reading.
   */
  fun initialise(threadId: String) = initialise(threadId, emptyMap())

  /** For the dev commands: [environment] is given to this one run of git besides the user's own, and to no other. */
  internal fun initialise(threadId: String, environment: Map<String, String>) {
    val tree = _worktreeRepos.value[threadId]?.firstOrNull() ?: return
    scope.launch(Dispatchers.IO) {
      // A press while a run goes on starts nothing, and reads nothing: the run that goes on reads when it ends.
      if (inits.start(threadId, tree.root) { folder -> initSubmodules(folder, environment) } == ALREADY_RUNNING) return@launch
      // Also a run that failed or was stopped can have written files.
      j3.changes.FolderAsks.getInstance().ask(tree.root, j3.changes.AskWhy.J3_WROTE)
      rereadWorktree(threadId, tree.root, tree.project)
    }
  }

  /** The repositories of each project, as lists. */
  fun lists(): Map<String, List<Repo>> = _repos.value.mapValues { it.value.repos }

  /**
   * Makes what is known fit [projects]: a project that the store has nothing for is scanned, off the UI thread, and
   * a project that is no longer one is forgotten. A project that was scanned is not scanned again here. The file is
   * read and written off the calling thread.
   */
  fun ensure(projects: List<String>) {
    // Nothing to read and nothing to forget: the usual case, and no work for another thread.
    val fits = synchronized(lock) {
      current = projects.toSet()
      loaded && _repos.value.keys == current
    }
    if (fits) return
    scope.launch(Dispatchers.IO) { fit() }
  }

  /** Fits what is known to the projects as [ensure] last heard them: a call that was asked for earlier never brings an older list back. */
  private fun fit() {
    // The file is read and written outside [lock]: a caller on the UI thread that takes the lock never waits for the disk.
    val stored = if (synchronized(lock) { loaded }) null else store.all()
    val gone = ArrayList<String>()
    val unknown = synchronized(lock) {
      val projects = current?.toList() ?: return
      if (!loaded) {
        _repos.value = stored.orEmpty() + _repos.value
        loaded = true
      }
      for (project in _repos.value.keys - projects.toSet()) {
        gone += project
        _repos.value -= project
      }
      projects.filter { it !in _repos.value && scanning.add(it) }
    }
    for (project in gone) store.forget(project)
    for (project in unknown) scan(project)
    // At the first look after a start: a project whose scan is older than a day is scanned again, here in the background.
    if (stored != null) {
      val now = System.currentTimeMillis()
      // The times are read from the file outside the lock, as the scans were.
      val old = stored.keys.filter { rescanDue(store.scannedAt(it), now) }.toSet()
      val due = synchronized(lock) { current.orEmpty().filter { it in old && it !in unknown && scanning.add(it) } }
      for (project in due) scan(project)
    }
  }

  /** Scans [project] again, off the UI thread. Does nothing while a scan of it runs. */
  fun rescan(project: String) {
    if (!synchronized(lock) { scanning.add(project) }) return
    scope.launch(Dispatchers.IO) { scan(project) }
  }

  private fun scan(project: String) {
    try {
      val found = scanProject(project)
      val kept = synchronized(lock) {
        // The project was removed while its folder was scanned: what was found is not kept.
        if (current?.contains(project) == false) false else { _repos.value += project to found; true }
      }
      if (!kept) return
      store.put(project, found)
      // The project was removed between the two: its entry of the file, written a moment ago, goes again.
      if (synchronized(lock) { current?.contains(project) == false }) store.forget(project)
      LOG.info("j3 repos: ${found.repos.size} in ${folderName(project)}, looked at ${found.looked} folders${if (found.capped) ", capped" else ""}")
    }
    catch (e: Exception) {
      LOG.warn("j3 repos: the scan of a project failed: ${e.javaClass.simpleName}")
      // Known as a project with nothing found, until the user asks for a scan: it is not scanned again at every look.
      synchronized(lock) { if (current?.contains(project) != false && project !in _repos.value) _repos.value += project to ScanResult(emptyList(), 0, capped = false) }
    }
    finally {
      synchronized(lock) { scanning.remove(project) }
    }
  }

  companion object {
    fun getInstance(): RepoService = ApplicationManager.getApplication().getService(RepoService::class.java)
  }
}
