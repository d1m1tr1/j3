package j3.workspaces

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import j3.J3Paths
import j3.threads.J3Thread
import j3.threads.Scratch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.file.Files

/**
 * The workspaces of the app, as every window reads them: [all] is what the store held when it was read last. Every
 * change goes through here and reads the store again. The store is made at the first use, once the home exists.
 */
@Service(Service.Level.APP)
class WorkspacesService {
  val store: WorkspaceStore by lazy {
    j3.threads.HomeGuard.ensureOwned()
    Files.createDirectories(J3Paths.home())
    WorkspaceStore(J3Paths.home(), owned = j3.threads.HomeGuard::ensureOwned)
  }

  private val _all = MutableStateFlow<List<Workspace>?>(null)

  /** The workspaces as read last; read now when they never were. Reads the disk the first time: not on the UI thread then. */
  fun all(): List<Workspace> = _all.value ?: reload()

  /** The workspaces as read last; empty before the first read. For the UI thread. */
  val changes: StateFlow<List<Workspace>?> = _all

  private val _removed = MutableStateFlow<Set<String>>(emptySet())

  /**
   * The folders the user took out of j3 ([j3.projects.RemovedProjects]) as read last with the workspaces: their threads
   * are shown nowhere. Empty before the first read. For the UI thread.
   */
  val removed: StateFlow<Set<String>> = _removed

  @Volatile
  private var removedRead = false

  /** [removed], read now when it never was: not on the UI thread then. */
  fun removedFolders(): Set<String> = if (removedRead) _removed.value else { reload(); _removed.value }

  /** Reads the store and the list of removed folders again. Off the UI thread. */
  @Synchronized
  fun reload(): List<Workspace> {
    _removed.value = j3.projects.RemovedProjects().list().toSet()
    removedRead = true
    return store.list().also { _all.value = it }
  }

  /** The workspace [id] as read last. */
  fun of(id: String): Workspace? = all().firstOrNull { it.id == id }

  /** Adds the project [path] to the workspace [id], and reads the store again. Off the UI thread. */
  fun addProject(id: String, path: String): Boolean = store.addProject(id, path).also { reload() }

  /**
   * Makes [folder] a project of j3 and of the workspace [id] in one step ([j3.projects.addProjectTo]), and reads the
   * store again. True when it was new to `projects.json`. Off the UI thread.
   */
  fun addAsProject(id: String, folder: String): Boolean = j3.projects.addProjectTo(store, id, folder).also { reload() }

  /** Takes the project [path] out of the workspace [id], and reads the store again. Off the UI thread. */
  fun removeProject(id: String, path: String): Boolean = store.removeProject(id, path).also { reload() }

  /**
   * Takes the project [path] (named [name] in the words) out of j3 in one step ([j3.projects.ProjectRemoval]), with
   * [busy] asked again inside it, and reads the store again. Off the UI thread.
   */
  fun remove(path: String, name: String, busy: (String) -> j3.projects.ProjectBusy?): j3.projects.RemovalResult =
    removal(busy).remove(path, name).also { reload() }

  /** Puts a removed project back where [places] says, and reads the store again. Null when all is back. Off the UI thread. */
  fun undo(places: j3.projects.RemovedPlaces, name: String): String? = removal { null }.undo(places, name).also { reload() }

  private fun removal(busy: (String) -> j3.projects.ProjectBusy?) =
    j3.projects.ProjectRemoval(j3.projects.RemovedProjects(), j3.projects.J3Projects(), store, busy)

  /**
   * The projects the window of the workspace [id] has ([projectsOf]): Default's also has the projects of j3 that are in
   * no workspace. Reads `projects.json`: off the UI thread.
   */
  fun projectsOf(id: String): List<String> {
    val all = all()
    val workspace = all.firstOrNull { it.id == id } ?: return emptyList()
    val registered = if (id == DEFAULT_ID) j3.projects.J3Projects().list() else emptyList()
    return projectsOf(workspace, all, registered, { folder: String -> noProject.computeIfAbsent(folder) { Scratch.isScratch(it) } }, _removed.value)
  }

  /** The threads of [threads] that the window of the workspace [id] shows. Asks the file system: off the UI thread. */
  fun threadsOf(id: String, threads: List<J3Thread>): List<J3Thread> {
    val all = all()
    val workspace = all.firstOrNull { it.id == id } ?: return emptyList()
    return threadsIn(threads, workspace, all, { folder: String -> noProject.computeIfAbsent(folder) { Scratch.isScratch(it) } }, _removed.value)
  }

  /** Whether a thread's folder is no project, as the file system said once for each folder. */
  private val noProject = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

  companion object {
    fun getInstance(): WorkspacesService = ApplicationManager.getApplication().getService(WorkspacesService::class.java)
  }
}
