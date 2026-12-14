package j3.projects

import j3.workspaces.DEFAULT_ID
import j3.workspaces.WorkspaceStore
import java.io.IOException

/**
 * Why a project cannot go now (issue #10, frame 3): the titles of its [threads] at work, first first, the id of the
 * first, and whether a [command] of j3 or a terminal runs in its folder or a worktree of its threads.
 */
data class ProjectBusy(val threads: List<String>, val firstThreadId: String?, val command: Boolean)

/**
 * Where [path] was before its removal: its index in `projects.json` ([inProjects], null when it was not there) and in
 * each workspace that had it, by id. For Undo; kept in memory only.
 */
data class RemovedPlaces(val path: String, val inProjects: Int?, val inWorkspaces: Map<String, Int>)

sealed interface RemovalResult {
  data class Removed(val places: RemovedPlaces) : RemovalResult
  data class Busy(val busy: ProjectBusy) : RemovalResult
  /** Nothing was changed, or, when [partly], a take-back failed too. [words] are for the threads window's bar. */
  data class Failed(val words: String, val partly: Boolean) : RemovalResult
}

/**
 * The removal of a project from j3 (issue #10) in one step, and its undo. The three files are written in a fixed order:
 * the list of removed folders (from then on its threads are hidden), each workspace record that has the folder (Default
 * first, then by id), `projects.json`. When a step fails, the steps done are taken back in the other order. Each step
 * takes out or puts in one path at one place, so a change that another window made meanwhile is not written over.
 *
 * The whole of [remove] and of [undo] runs under the lock of the workspace store and, inside it, the lock of
 * [J3Projects]: the order in which [WorkspaceStore] already takes them. Off the UI thread.
 */
class ProjectRemoval(
  private val removed: RemovedProjects,
  private val projects: J3Projects,
  private val workspaces: WorkspaceStore,
  /** Asked inside the removal, before the first write: what works in the folder now, or null. */
  private val busy: (String) -> ProjectBusy?,
  /** Runs before each write with the name of its step; a test makes a step fail here. */
  private val beforeWrite: (String) -> Unit = {},
) {
  /** A step done, and how to take it back. */
  private class Done(val name: String, val undo: () -> Unit)

  private class StepFailed(val reason: String) : Exception(reason)

  fun remove(path: String, name: String): RemovalResult = workspaces.locked {
    synchronized(J3Projects.LOCK) {
      busy(path)?.let { return@locked RemovalResult.Busy(it) }
      val folder = J3Projects.normalise(path)
      val done = ArrayList<Done>()
      try {
        step("list", "the list of removed projects could not be written") {
          if (removed.add(folder)) done += Done("back list") { removed.drop(folder) }
        }
        val places = LinkedHashMap<String, Int>()
        for (workspace in ordered()) {
          step("workspace ${workspace.id}", "the workspace ${workspace.name} could not be written") {
            val at = workspaces.removeProjectAt(workspace.id, folder)
            if (at != null) {
              places[workspace.id] = at
              done += Done("back workspace ${workspace.id}") { workspaces.insertProjectAt(workspace.id, folder, at) }
            }
          }
        }
        var inProjects: Int? = null
        step("projects", "projects.json could not be written") { inProjects = projects.removeAt(folder) }
        RemovalResult.Removed(RemovedPlaces(folder, inProjects, places))
      }
      catch (e: StepFailed) {
        // Taken back in the other order. The list goes last, and only when all else is back: until then the threads stay hidden.
        var back = true
        for (step in done.asReversed()) {
          if (step.name == "back list" && !back) continue
          back = runCatching { beforeWrite(step.name); step.undo() }.isSuccess && back
        }
        if (back) RemovalResult.Failed("j3 could not remove $name: ${e.reason}. Nothing was changed.", partly = false)
        else RemovalResult.Failed("j3 could not remove $name completely: ${e.reason}. It may still be in some workspaces.", partly = true)
      }
    }
  }

  /**
   * Puts the project back where [places] says, in the order `projects.json`, the records, the list. A workspace deleted
   * meanwhile is left out. A project added again meanwhile only leaves the list. Null when all is back; else the words
   * of what failed, and the folder stays in the list, so its threads stay hidden until it is added again.
   */
  fun undo(places: RemovedPlaces, name: String): String? = workspaces.locked {
    synchronized(J3Projects.LOCK) {
      val folder = places.path
      try {
        val addedAgain = step(null, "projects.json could not be read") { projects.has(folder) }
        if (!addedAgain) {
          places.inProjects?.let { at ->
            step("back projects", "projects.json could not be written") { projects.insertAt(folder, at) }
          }
          val names = workspaces.list().associate { it.id to it.name }
          for ((id, at) in places.inWorkspaces) {
            val workspace = names[id] ?: continue
            step("back workspace $id", "the workspace $workspace could not be written") { workspaces.insertProjectAt(id, folder, at) }
          }
        }
        step("back list", "the list of removed projects could not be written") { removed.drop(folder) }
        null
      }
      catch (e: StepFailed) {
        "j3 could not put $name back: ${e.reason}."
      }
    }
  }

  /** Default first, then the others by id. */
  private fun ordered() = workspaces.list().sortedWith(compareBy({ it.id != DEFAULT_ID }, { it.id }))

  /** Runs [write] as the step [name] (null: a read, not told to [beforeWrite]); a throw is a [StepFailed] with [reason]. */
  private fun <T> step(name: String?, reason: String, write: () -> T): T {
    try {
      name?.let(beforeWrite)
      return write()
    }
    catch (_: J3Projects.Unreadable) {
      throw StepFailed("projects.json could not be read")
    }
    catch (_: IOException) {
      throw StepFailed(reason)
    }
    catch (e: RuntimeException) {
      com.intellij.diagnostic.rethrowControlFlowException(e)
      throw StepFailed(reason)
    }
  }
}
