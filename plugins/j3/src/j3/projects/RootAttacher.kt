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
 * Keeps the workspace window's git roots equal to the j3 project list. The user's repositories are not opened as
 * projects; they are attached to the one workspace project as version-control roots, which is what lets the diff
 * viewer, commit and git log work on all of them in one window.
 */
@Service(Service.Level.PROJECT)
class RootAttacher(private val project: Project, private val scope: CoroutineScope) {
  private val started = AtomicBoolean(false)

  /** Roots this class attached. Mappings made any other way are never touched. */
  private val managed = HashSet<String>()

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
    val wanted = wantedRoots(J3Projects().list(), ThreadSessions.getInstance().store.list())
    val wantedSet = wanted.toSet()
    val attached = mappings.map { it.directory }.filter { it.isNotEmpty() }.map(J3Projects::normalise).filter { it in managed || it in wantedSet }
    val plan = rootPlan(wanted, attached, exists = { Files.isDirectory(Path.of(it)) }, isGitRepo = { Files.exists(Path.of(it, ".git")) })
    if (plan.attach.isEmpty() && plan.detach.isEmpty()) return
    val detach = plan.detach.toSet()
    val kept = mappings.filter { it.directory.isEmpty() || J3Projects.normalise(it.directory) !in detach }
    manager.setDirectoryMappings(kept + plan.attach.map { VcsDirectoryMapping(it, "Git") })
    managed += plan.attach
    managed -= detach
    LOG.info("j3 roots: attached ${plan.attach.size}, detached ${plan.detach.size}")
  }

  private companion object {
    const val SYNC_EVERY_MS = 5_000L
  }
}
