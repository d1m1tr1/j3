package j3.ui

import j3.agents.AgentDefinitions
import j3.threads.J3Thread
import j3.threads.Scratch
import j3.threads.ThreadState

private const val SCRATCH = "Scratch"

data class ThreadRow(val threadId: String, val title: String, val subtitle: String, val state: String)

data class ThreadGroup(val title: String, val rows: List<ThreadRow>)

data class ThreadsPanelState(val groups: List<ThreadGroup>)

/**
 * How the thread list is laid out: what is running comes first whatever project it belongs to, then each project's
 * idle threads under the project's folder name, then everything the user has settled. Empty groups are left out.
 */
fun threadsPanelState(threads: List<J3Thread>): ThreadsPanelState {
  fun project(thread: J3Thread) =
    if (Scratch.isScratch(thread.projectPath)) SCRATCH else thread.projectPath.trimEnd('/').substringAfterLast('/').ifEmpty { thread.projectPath }
  fun agent(thread: J3Thread) = AgentDefinitions.byId(thread.agentId)?.name ?: thread.agentId
  fun row(thread: J3Thread, withProject: Boolean) = ThreadRow(
    threadId = thread.id,
    title = thread.title,
    subtitle = if (withProject) "${project(thread)} · ${agent(thread)}" else agent(thread),
    state = when (thread.state) {
      ThreadState.WORKING -> "Working"
      ThreadState.WAITING -> "Waiting"
      ThreadState.SETTLED -> "Settled"
      ThreadState.IDLE -> ""
    },
  )

  val groups = ArrayList<ThreadGroup>()
  val working = threads.filter { it.state == ThreadState.WORKING || it.state == ThreadState.WAITING }
  if (working.isNotEmpty()) groups += ThreadGroup("Working", working.map { row(it, withProject = true) })
  val idle = threads.filter { it.state == ThreadState.IDLE }
  val (scratch, inProjects) = idle.partition { Scratch.isScratch(it.projectPath) }
  for ((name, ofProject) in inProjects.groupBy(::project).toSortedMap()) groups += ThreadGroup(name, ofProject.map { row(it, withProject = false) })
  // Threads with no project have nothing to be grouped by, so they share one group after the projects.
  if (scratch.isNotEmpty()) groups += ThreadGroup(SCRATCH, scratch.map { row(it, withProject = false) })
  val settled = threads.filter { it.state == ThreadState.SETTLED }
  if (settled.isNotEmpty()) groups += ThreadGroup("Settled", settled.map { row(it, withProject = true) })
  return ThreadsPanelState(groups)
}
