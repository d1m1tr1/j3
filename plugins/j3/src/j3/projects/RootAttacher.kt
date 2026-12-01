package j3.projects

import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vcs.VcsDirectoryMapping
import j3.sessions.ThreadSessions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean

private val LOG = logger<RootAttacher>()

/**
 * Keeps the workspace window's git roots equal to the repositories of its workspace's projects and the worktrees of the threads whose tabs are open. The user's repositories are not opened as
 * projects; they are attached to the one workspace project as version-control roots, which is what lets the diff
 * viewer, commit and git log work on all of them in one window.
 */
@Service(Service.Level.PROJECT)
class RootAttacher(private val project: Project, private val scope: CoroutineScope) {
  private val started = AtomicBoolean(false)

  /** Syncs now and then every few seconds, so a folder deleted outside j3 is dropped soon after. */
  fun start() {
    if (!started.compareAndSet(false, true)) return
    scope.launch {
      while (true) {
        try {
          sync()
        }
        catch (e: Exception) {
          LOG.warn("j3 roots: sync failed: ${e.message}", e)
        }
        delay(SYNC_EVERY_MS)
      }
    }
  }

  @Synchronized
  fun sync() {
    val manager = ProjectLevelVcsManager.getInstance(project)
    val mappings = manager.getDirectoryMappings()
    // The projects of this window's workspace, and the threads it shows.
    val id = j3.workspace.J3Workspace.workspaceIdOf(project) ?: return
    val workspaces = j3.workspaces.WorkspacesService.getInstance()
    val projects = workspaces.projectsOf(id)
    val threads = workspaces.threadsOf(id, ThreadSessions.getInstance().store.list())
    val repos = j3.repos.RepoService.getInstance()
    // A project that is new is scanned once, off this thread: its repositories are attached at a later sync. The
    // scan is the app's, for every window: it is asked about every project of j3, not only this window's.
    repos.ensure((J3Projects().list() + projects).distinct())
    val open = openThreads()
    // Also the worktrees of the threads open in other windows: what one window forgets, another would read again.
    val openAnywhere = com.intellij.openapi.project.ProjectManager.getInstance().openProjects
      .filter { !it.isDisposed && j3.workspace.J3Workspace.isWorkspace(it) }.flatMapTo(HashSet(open)) { openThreadsOf(it) }
    repos.readWorktrees(ThreadSessions.getInstance().store.list().filter { it.id in openAnywhere && it.state != j3.threads.ThreadState.SETTLED }.mapNotNull { thread -> thread.worktreePath?.let { Triple(thread.id, it, thread.projectPath) } })
    val wanted = wantedRoots(projects, threads, repos.lists(), open, repos.worktreeRepos.value)
    // The workspace project is j3's own, so every git root in it is j3's to manage, including ones the platform
    // remembered from an earlier run. Leaving those alone left roots behind whose folders no longer existed.
    val attached = mappings.map { it.directory }.filter { it.isNotEmpty() }.map(J3Projects::normalise)
    val plan = rootPlan(wanted, attached, exists = { Files.isDirectory(Path.of(it)) }, isGitRepo = { Files.exists(Path.of(it, ".git")) })
    val detach = plan.detach.toSet()
    // The same folders are what navigation may read: told at every look, also when nothing changed here, since a
    // thread's tab may have opened or closed. A folder that is detached is forgotten there, and its reading ended.
    val standing = (attached.filter { it !in detach } + plan.attach).toSet()
    j3.nav.CodeNav.of(project).attached(j3.nav.codeRoots(projects, threads, repos.lists(), open, repos.worktreeRepos.value, standing))
    if (plan.attach.isEmpty() && plan.detach.isEmpty()) return
    val kept = mappings.filter { it.directory.isEmpty() || J3Projects.normalise(it.directory) !in detach }
    manager.setDirectoryMappings(kept + plan.attach.map { VcsDirectoryMapping(it, "Git") })
    LOG.info("j3 roots: attached ${plan.attach.size}, detached ${plan.detach.size}")
  }

  /** The ids of the threads whose tabs are open. */
  private fun openThreads(): Set<String> = openThreadsOf(project)

  private fun openThreadsOf(window: Project): Set<String> =
    com.intellij.openapi.fileEditor.FileEditorManager.getInstance(window).openFiles.mapNotNull { (it as? j3.ui.chat.ThreadVirtualFile)?.threadId }.toSet()

  /** The folders that are attached as git roots now. */
  fun attached(): Set<String> =
    ProjectLevelVcsManager.getInstance(project).getDirectoryMappings().map { it.directory }.filter { it.isNotEmpty() }.map(J3Projects::normalise).toSet()

  private companion object {
    const val SYNC_EVERY_MS = 5_000L
  }
}
