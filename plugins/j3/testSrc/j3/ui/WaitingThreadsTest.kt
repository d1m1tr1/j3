package j3.ui

import j3.attention.AttentionKind
import j3.attention.attentionEvents
import j3.talk.ThreadWait
import j3.talk.WaitKind
import j3.talk.WaitOutcome
import j3.threads.DurableKind
import j3.threads.DurableMessage
import j3.threads.DurableState
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import j3.threads.TurnOutcome
import j3.ui.chat.ChatBlock
import j3.ui.chat.chatBlocks
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A thread that waits for something on GitHub, in the list, in a notification and in the chat (#92; board FluentTools, F3). */
class WaitingThreadsTest {
  private val min = 60_000L
  private fun wait(id: String = "w", kind: WaitKind = WaitKind.RUN, outcome: WaitOutcome? = null, name: String? = "release.yml") =
    ThreadWait(id, kind, "45", "acme/shop", "1", 0, 60 * min, outcome, name = name, endedAt = 12 * min, messageId = outcome?.let { "wait-$id" })
  private fun thread(vararg waits: ThreadWait) = J3Thread(
    "t", "Round the cart totals", "/p/shop", "claude", null, sessionId = "s", createdAt = 1, updatedAt = 1, state = ThreadState.IDLE, outcome = TurnOutcome.DONE, finishedAt = 1, readAt = 5, waits = waits.toList(),
  )
  private fun row(thread: J3Thread) = threadsPanelState(listOf(thread), nowMs = 4 * min).groups.single().let { it.title to it.rows.single() }

  @Test
  fun `while it waits it stands under Working and says for what`() {
    val (group, row) = row(thread(wait()))
    assertEquals("Working", group)
    assertEquals(listOf("Working", "Waits for release.yml on GitHub", "4m"), listOf(stateWord(row)?.word, line2(row)?.text, row.time))
    assertEquals("Waits for the checks of PR #45", line2(row(thread(wait(kind = WaitKind.CHECKS, name = null))).second)?.text)
    assertEquals("Waits for release.yml and 1 more on GitHub", line2(row(thread(wait("a"), wait("b"))).second)?.text)
    assertEquals("Done", row(thread(wait(outcome = WaitOutcome.PASSED))).first)
  }

  @Test
  fun `when Continue is offered it needs the user, and says what ended`() {
    val held = thread(wait(outcome = WaitOutcome.PASSED)).copy(continueWaiting = true, durableMessages = listOf(DurableMessage("wait-w", "x", DurableKind.AUTO_CONTINUATION, DurableState.WAITING)))
    val (group, row) = row(held)
    assertEquals("Needs you", group)
    assertEquals(listOf("Waiting for you", "release.yml passed · press Continue"), listOf(stateWord(row)?.word, line2(row)?.text))
    val stopped = held.copy(waits = listOf(wait(outcome = WaitOutcome.TIMED_OUT)))
    assertEquals("release.yml has not ended after 1h · press Continue", line2(row(stopped).second)?.text)
  }

  @Test
  fun `a turn that ends while the thread waits is not said to be finished`() {
    fun kinds(vararg waits: ThreadWait) = attentionEvents(thread(*waits).copy(state = ThreadState.WORKING, finishedAt = null, outcome = null), thread(*waits)).map { it.kind }
    assertEquals(emptyList<AttentionKind>(), kinds(wait()))
    assertEquals(listOf(AttentionKind.FINISHED), kinds(wait(outcome = WaitOutcome.PASSED)))
  }

  @Test
  fun `in the chat the line of the end stands for j3's message, and the turn after it is a turn of its own`() {
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "Push it"), TranscriptItem.AgentMessage("a1", "Pushed."),
      TranscriptItem.Notice("wait-end-w", "release.yml passed · 12m", isError = false, waitEnd = wait(outcome = WaitOutcome.PASSED)),
      TranscriptItem.FromThread("t2-u", "t", "j3", "j3", "[j3: wait w]\nrelease.yml passed", note = true, j3 = true),
      TranscriptItem.AgentMessage("a2", "The build is ready."),
      TranscriptItem.FromThread("t2-s1", "t", "j3", "j3", "The user answered: B", note = true, j3 = true, steer = true),
      TranscriptItem.AgentMessage("a3", "B it is."),
    )
    assertEquals(2, j3.ui.chat.turnOf(items))
    val shown = chatBlocks(items, false).filterIsInstance<ChatBlock.Single>().map { it.item.key }
    assertEquals(listOf("t1-u", "a1", "wait-end-w", "a2", "a3"), shown)
    assertTrue(items.filterIsInstance<TranscriptItem.FromThread>().none { it.key in shown })
    assertEquals("release.yml passed", j3.threads.ownWordsLabel("[j3: wait w]\nrelease.yml passed"))
  }

  @Test
  fun `Codex on e2116001be64 - Continue comes before what runs in the background, and names the end that it gives`() {
    val held = thread(wait("a", outcome = WaitOutcome.PASSED), wait("b", name = "deploy.yml", outcome = WaitOutcome.STOPPED).copy(endedAt = 20 * min)).copy(
      continueWaiting = true, live = j3.threads.LiveCounts(commands = 1),
      durableMessages = listOf(DurableMessage("wait-a", "x", DurableKind.AUTO_CONTINUATION, DurableState.WAITING), DurableMessage("wait-b", "x", DurableKind.PASSIVE_NOTE, DurableState.WAITING)),
    )
    assertTrue(held.liveWork > 0)
    val (group, row) = row(held)
    assertEquals("Needs you", group)
    assertEquals("release.yml passed · press Continue", line2(row)?.text)
  }
}
