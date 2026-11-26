package j3.ui.chat

import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.agents.replay.ReplayAgent
import j3.sessions.ThreadSession
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import j3.threads.ThreadState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChatViewModelTest {
  private class Fixture(val store: ThreadStore, val id: String, val model: ChatViewModel)

  private fun fixture(background: CoroutineScope): Fixture {
    val store = ThreadStore()
    val id = store.create("/tmp", "replay", null, "New thread").id
    val session = ThreadSession(id, store, AgentDefinitions.replay, background)
    return Fixture(store, id, ChatViewModel(id, store, session, AgentDefinitions.replay.name, background))
  }

  @Test
  fun `a turn keeps running when the tab that started it is closed`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", "replay", ReplayAgent.SLOW, "New thread").id
      val session = ThreadSession(id, store, AgentDefinitions.replay, background)
      val tab = CoroutineScope(background.coroutineContext + SupervisorJob())
      val model = ChatViewModel(id, store, session, "Replay", tab)
      model.send("long")
      model.await { s -> s.items.any { it is TranscriptItem.AgentMessage } }
      tab.cancel()
      withTimeout(20_000) { while (store.get(id)!!.state != ThreadState.IDLE) delay(50) }
      assertEquals(200 * 5, (store.transcript(id).last() as TranscriptItem.AgentMessage).text.length)
    }
  }

  private suspend fun ChatViewModel.await(what: (ChatState) -> Boolean): ChatState = withTimeout(10_000) { state.first(what) }

  @Test
  fun `state follows the store`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      assertEquals("New thread", f.model.state.value.title)
      assertEquals("Replay", f.model.state.value.agentName)
      f.store.append(f.id, TranscriptItem.Notice("n1", "hello", false))
      val state = f.model.await { it.items.isNotEmpty() }
      assertEquals(listOf(TranscriptItem.Notice("n1", "hello", false)), state.items)
    }
  }

  @Test
  fun `a full turn through the view model`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      assertTrue(f.model.state.value.canSend)
      f.model.send("showcase")
      val waiting = f.model.await { s -> s.items.any { it is TranscriptItem.Permission && !it.resolved } }
      assertTrue(waiting.running)
      assertFalse(waiting.canSend)
      val permission = waiting.items.filterIsInstance<TranscriptItem.Permission>().single()
      f.model.answer(permission.key, "allow")
      val done = f.model.await { !it.running && it.items.lastOrNull() is TranscriptItem.AgentMessage }
      assertTrue(done.canSend)
      assertEquals("showcase", done.title)
      assertEquals(listOf(ReplayAgent.FAST, ReplayAgent.SLOW), done.models.map { it.id })
      assertEquals(ReplayAgent.FAST, done.modelId)
    }
  }

  @Test
  fun `a blank message is not sent`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.model.send("   ")
      delay(200)
      assertTrue(f.store.transcript(f.id).isEmpty())
      assertFalse(f.model.state.value.running)
    }
  }

  @Test
  fun `the picked model is shown and stop ends a running turn`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.model.selectModel(ReplayAgent.SLOW)
      assertEquals(ReplayAgent.SLOW, f.model.await { it.modelId == ReplayAgent.SLOW }.modelId)
      f.model.send("long")
      f.model.await { s -> s.running && s.items.any { it is TranscriptItem.AgentMessage } }
      f.model.stop()
      val stopped = f.model.await { !it.running }
      assertEquals(TranscriptItem.Notice("t1-n1", "Stopped.", false), stopped.items.last())
    }
  }
}
