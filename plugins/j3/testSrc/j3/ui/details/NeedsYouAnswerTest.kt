package j3.ui.details

import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.sessions.ThreadSession
import j3.sessions.answerRequest
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.visibleItems
import j3.ui.chat.ChatViewModel
import j3.ui.chat.approvalCard
import j3.withTempHome
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** The card of the Details window and the row of the thread answer one and the same request, by one way. */
class NeedsYouAnswerTest {
  @Test
  fun `an answer given in Details clears the row of the thread, and one given in the thread clears the card`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", "replay", null, "New thread").id
      val session = ThreadSession(id, store, AgentDefinitions.replay, background)
      val model = ChatViewModel(id, store, session, AgentDefinitions.replay.name, AgentDefinitions.replay.modes, background)
      fun items() = visibleItems(store.transcript(id))
      fun card() = needsYou(store.get(id)!!, items(), System.currentTimeMillis())
      fun row(key: String) = (items().first { it.key == key } as TranscriptItem.Permission).let { asked ->
        approvalCard(asked, items().firstOrNull { it.key == asked.toolCallKey } as? TranscriptItem.ToolCall, store.get(id)!!.permissionMode)
      }
      suspend fun waitFor(what: () -> Boolean) = withTimeout(10_000) { while (!what()) delay(10) }
      model.send("two-asks")
      waitFor { store.get(id)?.state == ThreadState.WAITING && card() != null }
      // The first request: answered from the card of Details.
      val first = card()!!
      assertEquals("Edit src/notes.txt", first.lead)
      assertNotNull(first.allowId)
      assertNull(row(first.key).outcome)
      answerRequest(background, session, first.key, first.allowId, first.revision).join()
      assertEquals("Allowed", row(first.key).outcome)
      // The second request: answered from its row in the thread.
      waitFor { card()?.let { it.key != first.key } == true }
      val second = card()!!
      // Replay names no command: the words of the request, once.
      assertEquals("Run make test" to null, second.lead to second.code)
      model.answer(second.key, second.denyId, second.revision)
      waitFor { store.get(id)?.state == ThreadState.IDLE }
      assertNull(card())
      assertEquals("Rejected", row(second.key).outcome)
      // An answer that comes again for a request that has one changes nothing.
      answerRequest(background, session, second.key, second.allowId, second.revision).join()
      assertEquals("Rejected", row(second.key).outcome)
    }
  }
}
