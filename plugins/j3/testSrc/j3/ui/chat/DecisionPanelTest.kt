package j3.ui.chat

import j3.agents.AgentDefinitions
import j3.agents.ToolStatus
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.sessions.ThreadSession
import j3.threads.DecisionReply
import j3.threads.ThreadDecision
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DecisionPanelTest {
  private val decision = ThreadDecision("q", "Which colour?", listOf("Cyan", "Blue"), "For links", 1L, 1)
  private val ask = TranscriptItem.Notice("ask", "asked", false, decision = decision)

  @Test
  fun onlyAnApprovalFromTheRunningTurnHidesTheDecision() {
    val old = listOf(TranscriptItem.UserMessage("t1-u", "Start"), TranscriptItem.Permission("p", "tool", "Run", emptyList()))
    assertTrue(liveApproval(old, true))
    assertFalse(liveApproval(old, false))
    assertFalse(liveApproval(old + TranscriptItem.UserMessage("t2-u", "Continue"), true))
  }

  @Test
  fun decisionsStaySearchableAndLeaveTheWorkRunning() {
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "Change the theme"),
      TranscriptItem.ToolCall("t1-tool-1", "Test", "execute", ToolStatus.RUNNING),
      ask,
      TranscriptItem.Notice("answer", "answered", false, decisionReply = DecisionReply("q", "Use orange", 2L)),
    )
    val blocks = chatBlocks(items, turnRunning = true)
    assertTrue(blocks.filterIsInstance<ChatBlock.Activity>().single().running)
    assertEquals(listOf("ask", "answer"), blocks.takeLast(2).map { it.key })
    assertEquals(listOf(FindMatch("ask", 1), FindMatch("answer", 1)), findInThread(items, "colour"))
    assertEquals(listOf(FindMatch("ask", 1)), findInThread(items, "links"))
    val dismissal = TranscriptItem.Notice("dismiss", "", false, decisionReply = DecisionReply("q", null, 3L))
    assertTrue(decisionText(dismissal, mapOf("q" to decision.question)).orEmpty().contains(decision.question))
    assertEquals(listOf(FindMatch("answer", 1)), findInThread(items, "orange"))
  }

  @Test
  fun saveOnlyTheShownChoiceWithoutSendingMessagesOrLeavingPlanMode() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val agent = AgentDefinitions.replay
      val id = store.create("/tmp", agent.id, null, "Theme").id
      store.update(id) { it.copy(permissionMode = PermissionMode.PLAN, state = ThreadState.IDLE) }
      store.append(id, TranscriptItem.UserMessage("t1-u", "Change the theme"))
      store.append(id, ask)
      val session = ThreadSession(id, store, agent, background)
      val model = ChatViewModel(id, store, session, agent.name, agent.modes, background).loaded()
      assertEquals(listOf(decision), model.state.value.pendingDecisions)
      assertFalse(model.answerDecision(decision.copy(question = "Do something else?"), "No"))
      assertTrue(model.answerDecision(decision, "Cyan"))
      val answered = withTimeout(5000) { model.state.first { it.pendingDecisions.isEmpty() } }
      assertFalse(answered.running)
      assertTrue(answered.queued.isEmpty())
      assertEquals(PermissionMode.PLAN, answered.permissionMode)
      assertEquals(1, answered.items.filterIsInstance<TranscriptItem.UserMessage>().size)
      assertFalse(model.answerDecision(decision, "Blue"))
      store.append(id, TranscriptItem.Cut("cut", answered.items.last().key, 4L))
      withTimeout(5000) { model.state.first { it.pendingDecisions == listOf(decision) } }
      assertTrue(model.answerDecision(decision, null))
      withTimeout(5000) { model.state.first { it.pendingDecisions.isEmpty() } }
    }
  }

  @Test
  fun everyDecisionCardSaysItIsNotAPermission() {
    assertEquals("Decision · Not a permission", decisionTitle(1))
    assertEquals("Decision · 3 open · Not a permission", decisionTitle(3))
    assertTrue(decisionText(ask, emptyMap())!!.startsWith("Decision · Not a permission\n"))
  }
}
