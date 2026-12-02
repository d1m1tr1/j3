package j3.sessions

import j3.agents.AGENT_UPDATES
import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class ThreadSessionUpdateWaitTest {
  @Test
  fun `P15D - a thread started while its agent updates waits with Updating, then starts the agent`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", AgentDefinitions.replay.id, null, "New thread").id
      val session = ThreadSession(id, store, AgentDefinitions.replay, background)
      AGENT_UPDATES.begin(AgentDefinitions.replay.id)
      try {
        val turn = async { session.send("count") }
        delay(1_000)
        assertFalse(turn.isCompleted, "the turn waits for the update")
        assertEquals(listOf("Updating Replay…"), store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text })
        assertEquals(emptyList<String>(), store.transcript(id).filterIsInstance<TranscriptItem.AgentMessage>().map { it.text })
        AGENT_UPDATES.end(AgentDefinitions.replay.id)
        turn.await()
        assertEquals(listOf("1"), store.transcript(id).filterIsInstance<TranscriptItem.AgentMessage>().map { it.text })
      }
      finally {
        AGENT_UPDATES.end(AgentDefinitions.replay.id)
      }
    }
  }
}
