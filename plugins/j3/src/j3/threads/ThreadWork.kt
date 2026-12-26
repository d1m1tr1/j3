package j3.threads

/**
 * What a thread does and what came of it, the same for each agent: made from the conversation, the live work and the
 * queue. Details reads only this. A part that the agent does not report is null or empty, and is not shown. Times are in
 * epoch milliseconds.
 */
data class ThreadWork(
  val step: WorkStep? = null,
  val tasks: WorkTasks? = null,
  /** What runs now, and how earlier work ended. */
  val background: List<WorkBackground> = emptyList(),
  val ended: List<WorkBackground> = emptyList(),
  val waiting: List<WorkMessage> = emptyList(),
  val checks: WorkCheck? = null,
  val files: WorkFiles? = null,
  val threads: List<WorkThread> = emptyList(),
  val reviewer: WorkReviewer? = null,
  /** When the active turn started writing its reply; null when not live or unknown. */
  val replySince: Long? = null,
) {
  companion object {
    val NONE: ThreadWork = ThreadWork()
  }
}

/** The step of now: the words of the agent or a [command]. [key] is its row in the conversation. */
data class WorkStep(val key: String, val text: String, val command: Boolean, val since: Long?)

/** One task of the agent's list. */
data class WorkTask(val text: String, val done: Boolean, val running: Boolean = false, val since: Long? = null)

/** The newest list of tasks, and the open ones of the lists before it. */
data class WorkTasks(
  val now: List<WorkTask>,
  val leftOpen: List<WorkTask> = emptyList(),
  val leftOpenOverflow: Int = 0,
)

/**
 * A command or a subagent in the background. A [state] of [BackgroundState.GONE] reads "end not known". [run] is the
 * [RunRecord.id] of a command that j3 runs itself; null for the agent's own.
 */
data class WorkBackground(
  val key: String, val kind: BackgroundKind, val label: String, val command: String? = null, val startedAt: Long? = null,
  val state: BackgroundState = BackgroundState.RUNNING, val endedAt: Long? = null, val exitCode: Int? = null, val run: String? = null,
)

/** When the agent reads a message that waits. */
enum class WorkRead { AFTER_STEP, AFTER_TURN, AFTER_ANSWER, HELD }

/** A message that waits. [from] is the title of the thread that sent it, null for the user. [since] is 0 when not known. */
data class WorkMessage(val id: String, val from: String?, val fromAgent: String?, val firstLine: String, val since: Long, val read: WorkRead)

/** The newest check of the project's: a test or a build. [key] is its tool call in the transcript. */
data class WorkCheck(val name: String, val passed: Boolean, val exitCode: Int?, val at: Long?, val key: String? = null)

/** What the thread changed. [totalsKnown] is false when omitted or uncounted files make line sums incomplete. */
data class WorkFiles(val count: Int, val added: Int, val removed: Int, val totalsKnown: Boolean = true)

/** Another thread with which this one talked. */
data class WorkThread(val id: String, val title: String, val sent: Int, val received: Int)

enum class WorkReview { NONE, CHOSEN, RUNS, ENDED, CANNOT }

/** The reviewer of the thread. [findings] is null when its answer gave no list. [reason] says why it cannot review now. */
data class WorkReviewer(
  val state: WorkReview, val agentId: String? = null, val since: Long? = null, val findings: Int? = null, val reason: String? = null,
)
