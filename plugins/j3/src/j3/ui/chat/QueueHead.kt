package j3.ui.chat

import j3.sessions.QueueHold
import j3.sessions.chatWord

/** The state of the queue as its head says it, also when the queue is folded. */
internal enum class QueueStatus(private val key: String?) {
  /** Nothing is promised: a message is on its way, or the agent is being changed. */
  PLAIN(null),
  AFTER_TURN("queue.status.afterTurn"),
  PAUSED("queue.status.paused"),
  REVIEW("queue.status.review");

  val words: String? get() = key?.let(::chatWord)
}

/** The [status] of the queue and the [reason] for it; no reason when it stands elsewhere, or when there is none to give. */
internal class QueueHead(val status: QueueStatus, val reason: String? = null)

internal fun queueTitle(count: Int): String = chatWord("queue.title", count)

/**
 * What the head of the queue says while the session has it held by [hold], with the gate's [reason]. [forOther]: the messages
 * that were approved for another agent. They need the user whatever else is so. [strip]: the line over the box, which
 * gives the reason of a message that no program took, and says when a new agent starts; it is not given twice.
 */
internal fun queueHead(hold: QueueHold?, reason: String?, forOther: Map<String, String>, strip: SwitchLine?, agentName: String): QueueHead = when {
  forOther.isNotEmpty() -> QueueHead(QueueStatus.REVIEW)
  strip != null && strip.warns && strip.queued != null -> QueueHead(QueueStatus.PAUSED)
  else -> when (hold) {
    null -> QueueHead(QueueStatus.PLAIN)
    QueueHold.AFTER_TURN -> QueueHead(QueueStatus.AFTER_TURN)
    QueueHold.AGENT_TAKES_NONE -> QueueHead(QueueStatus.AFTER_TURN, chatWord("queue.hold.agent"))
    QueueHold.AFTER_ANSWER -> QueueHead(QueueStatus.PLAIN, chatWord("queue.hold.answer"))
    QueueHold.STOPPED -> QueueHead(QueueStatus.PAUSED, chatWord("queue.hold.stopped"))
    QueueHold.FAILED -> QueueHead(QueueStatus.PAUSED, chatWord("queue.hold.failed"))
    QueueHold.WAITS -> QueueHead(QueueStatus.PAUSED, chatWord("queue.hold.waits"))
    QueueHold.NEW_AGENT -> QueueHead(QueueStatus.PAUSED, chatWord("queue.hold.newAgent", agentName).takeIf { strip == null })
    QueueHold.AUTO -> QueueHead(QueueStatus.PAUSED, chatWord("queue.hold.auto"))
    QueueHold.UPDATE -> QueueHead(QueueStatus.PAUSED, reason)
  }
}
