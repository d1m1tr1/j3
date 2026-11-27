package j3.sessions

import com.agentclientprotocol.model.PermissionOption
import com.agentclientprotocol.model.PermissionOptionId
import com.agentclientprotocol.model.PermissionOptionKind
import com.agentclientprotocol.model.SessionUpdate
import com.agentclientprotocol.model.ToolCallId
import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.SessionInfo
import j3.agents.acp.AcpAgentConnection
import j3.agents.agentTest
import j3.agents.replay.ReplayAgent
import j3.permissions.PermissionMode
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** What the agent says about its mode between turns, and an answer for a request nobody waits for any more. */
class ThreadSessionAnnouncementTest {
  private val modes = mapOf(PermissionMode.SUPERVISED to "ask", PermissionMode.AUTO_ACCEPT_EDITS to "edits", PermissionMode.FULL_ACCESS to "bypass")

  /** Answers every message at once, records the modes it is put in, and says what the test tells it to say between turns. */
  private class Announces : AgentConnection {
    val modes = CopyOnWriteArrayList<String>()
    val says = Channel<AgentEvent.ModeChanged>(Channel.UNLIMITED)
    override val modeAnnouncements: Flow<AgentEvent.ModeChanged> = says.receiveAsFlow()
    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
    override fun prompt(text: String): Flow<AgentEvent> = flow { emit(AgentEvent.MessageChunk("ok")); emit(AgentEvent.TurnEnded("end_turn")) }
    override suspend fun answerPermission(requestId: String, choiceId: String?) {}
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String): Boolean { modes += modeId; return true }
    override suspend fun cancel() {}
    override fun close() {}
  }

  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession) {
    fun notices() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text }
    fun mode() = store.get(id)!!.permissionMode
  }

  private fun fixture(background: CoroutineScope, agent: AgentDefinition): Fixture {
    val store = ThreadStore()
    val id = store.create("/repo", agent.id, null, "New thread").id
    return Fixture(store, id, ThreadSession(id, store, agent, background))
  }

  private suspend fun Announces.awaitSwitches(count: Int) = withTimeout(10_000) { while (modes.size < count) delay(5) }

  @Test
  fun `a looser mode the agent takes between turns is not followed - the agent is put back, and told so once`() = withTempHome {
    agentTest { background ->
      val connection = Announces()
      val f = fixture(background, AgentDefinition("announces", "Announces", modeIds = modes) { connection })
      f.session.send("go")
      assertEquals(listOf("ask"), connection.modes.toList())

      connection.says.send(AgentEvent.ModeChanged("bypass"))
      connection.awaitSwitches(2)
      val notice = "The agent says it is now in its Full access mode, which you did not pick. This thread stays in Supervised, and the agent was told to go back to it."
      withTimeout(10_000) { while (f.notices().isEmpty()) delay(5) }
      assertEquals(listOf(notice), f.notices())
      assertEquals(PermissionMode.SUPERVISED, f.mode())

      // Said again: put back again, and no second notice.
      connection.says.send(AgentEvent.ModeChanged("bypass"))
      connection.awaitSwitches(3)
      assertEquals(listOf("ask", "ask", "ask"), connection.modes.toList())
      assertEquals(listOf(notice), f.notices())

      // The thread's own mode is nothing to act on. After it, the looser mode is news again.
      connection.says.send(AgentEvent.ModeChanged("ask"))
      connection.says.send(AgentEvent.ModeChanged("mystery"))
      connection.awaitSwitches(4)
      withTimeout(10_000) { while (f.notices().size < 2) delay(5) }
      assertEquals(4, connection.modes.size)
      assertEquals("The agent says it is now in its own mode \"mystery\", which j3 has no name for. This thread stays in Supervised, and the agent was told to go back to it.", f.notices().last())
      assertEquals(PermissionMode.SUPERVISED, f.mode())
      assertEquals(ThreadState.IDLE, f.store.get(f.id)!!.state)
    }
  }

  @Test
  fun `an answer for a request whose handler was cut off is refused, and the card says dismissed`() = withTempHome {
    agentTest { background ->
      // The real connection, over the protocol: Replay's question keeps the turn open.
      val connection = ReplayAgent.connect(background) as AcpAgentConnection
      val f = fixture(background, AgentDefinition("replay-kept", "Replay", modeIds = mapOf(PermissionMode.SUPERVISED to "ask")) { connection })
      val turn = launch { f.session.send("question") }
      withTimeout(10_000) { while (f.store.transcript(f.id).none { it is TranscriptItem.Question }) delay(10) }
      // A request as the protocol library hands it over, by a handler that is then cut off.
      val handler = background.async {
        connection.askPermission(
          SessionUpdate.ToolCallUpdate(ToolCallId("x1"), title = "Run make"),
          listOf(PermissionOption(PermissionOptionId("allow"), "Allow", PermissionOptionKind.ALLOW_ONCE), PermissionOption(PermissionOptionId("reject"), "Reject", PermissionOptionKind.REJECT_ONCE)),
        )
      }
      val card = withTimeout(10_000) {
        var p: TranscriptItem.Permission?
        do { p = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Permission>().firstOrNull(); if (p == null) delay(10) } while (p == null)
        p
      }
      withTimeout(10_000) { handler.cancelAndJoin() }
      f.session.answer(card.key, "allow")
      val shown = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Permission>().single()
      assertEquals(listOf<Any?>(true, null), listOf(shown.resolved, shown.chosenId))
      f.session.stop()
      withTimeout(10_000) { turn.join() }
      assertTrue(handler.isCancelled)
    }
  }
}
