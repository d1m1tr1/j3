package j3.ui.chat

import j3.sessions.QueueHold
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** What the head of the queue says (#103): `Review needed` before all, and a time only when it is kept. */
class QueueHeadTest {
  private val warns = SwitchLine("claude", "Claude Code", true, "Claude Code did not start.", listOf(SwitchLink.TRY_AGAIN), queued = "m1")
  private val answers = SwitchLine("codex", "Codex", false, "Codex answers from your next message.", emptyList())

  private fun head(hold: QueueHold?, reason: String? = null, forOther: Map<String, String> = emptyMap(), strip: SwitchLine? = null) =
    queueHead(hold, reason, forOther, strip, "Codex").let { it.status to it.reason }

  @Test
  fun `each thing that holds the queue has its state and its reason`() {
    val other = mapOf("m4" to "Approved for Claude Code.")
    val table = listOf(
      head(null) to (QueueStatus.PLAIN to null),
      head(QueueHold.AFTER_TURN) to (QueueStatus.AFTER_TURN to null),
      head(QueueHold.AGENT_TAKES_NONE) to (QueueStatus.AFTER_TURN to "This agent can’t take messages until the turn ends."),
      head(QueueHold.AFTER_ANSWER) to (QueueStatus.PLAIN to "Goes to the agent after you answer."),
      head(QueueHold.STOPPED) to (QueueStatus.PAUSED to "You stopped the turn. Send a message or select Send now to go on."),
      head(QueueHold.FAILED) to (QueueStatus.PAUSED to "The last turn did not end normally. Send a message or select Send now to go on."),
      head(QueueHold.WAITS) to (QueueStatus.PAUSED to "These messages wait for you. Send a message or select Send now to go on."),
      head(QueueHold.NEW_AGENT) to (QueueStatus.PAUSED to "Codex starts with your next message. These messages go after it."),
      head(QueueHold.AUTO) to (QueueStatus.PAUSED to "This automatic message goes after your next message."),
      head(QueueHold.UPDATE, "Updating Codex…") to (QueueStatus.PAUSED to "Updating Codex…"),
      // A message for another agent: said before the time and before a pause, wherever it stands in the queue.
      head(QueueHold.AFTER_TURN, forOther = other) to (QueueStatus.REVIEW to null),
      head(QueueHold.STOPPED, forOther = other, strip = warns) to (QueueStatus.REVIEW to null),
      // The line over the box has the reason already, with its links.
      head(QueueHold.FAILED, strip = warns) to (QueueStatus.PAUSED to null),
      head(QueueHold.NEW_AGENT, strip = answers) to (QueueStatus.PAUSED to null),
      // A failed start whose message went back into the box says nothing of the queue.
      head(QueueHold.STOPPED, strip = warns.copy(queued = null)) to (QueueStatus.PAUSED to "You stopped the turn. Send a message or select Send now to go on."),
    )
    for ((said, expected) in table) assertEquals(expected, said)
  }

  @Test
  fun `the words of each state`() {
    assertEquals(listOf(null, "After this turn", "Paused", "Review needed"), QueueStatus.entries.map { it.words })
    assertEquals("Queued · 5", queueTitle(5))
  }
}
