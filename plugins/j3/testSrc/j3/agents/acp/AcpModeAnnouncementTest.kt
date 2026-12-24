package j3.agents.acp

import com.agentclientprotocol.annotations.UnstableApi
import com.agentclientprotocol.model.PermissionOption
import com.agentclientprotocol.model.PermissionOptionId
import com.agentclientprotocol.model.PermissionOptionKind
import com.agentclientprotocol.model.SessionConfigId
import com.agentclientprotocol.model.SessionConfigOption
import com.agentclientprotocol.model.SessionConfigOptionCategory
import com.agentclientprotocol.model.SessionConfigSelectOption
import com.agentclientprotocol.model.SessionConfigSelectOptions
import com.agentclientprotocol.model.SessionConfigValueId
import com.agentclientprotocol.model.SessionModeId
import com.agentclientprotocol.model.SessionUpdate
import com.agentclientprotocol.model.ToolCallId
import j3.agents.AgentEvent
import j3.agents.agentTest
import j3.agents.replay.ReplayAgent
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** What the connection passes on about the agent's mode, and what it says about an answer nobody waits for. */
@OptIn(UnstableApi::class)
class AcpModeAnnouncementTest {
  private fun modeOption(value: String) = SessionUpdate.ConfigOptionUpdate(listOf(
    SessionConfigOption.Select(
      id = SessionConfigId("mode"), name = "Mode", category = SessionConfigOptionCategory.MODE, currentValue = SessionConfigValueId(value),
      options = SessionConfigSelectOptions.Flat(listOf("auto", "ask", "edits").map { SessionConfigSelectOption(SessionConfigValueId(it), it) }),
    ),
  ))

  private fun connected(test: suspend kotlinx.coroutines.CoroutineScope.(AcpAgentConnection) -> Unit) = agentTest { background ->
    val c = ReplayAgent.connect(background) as AcpAgentConnection
    // One that does not say itself which mode it was put in.
    val sessionId = c.start(Path.of("/tmp")).sessionId
    ReplayAgent.modeProbes[sessionId] = ReplayAgent.ModeProbe().also { it.release.complete(Unit) }
    try { test(c) } finally {
      ReplayAgent.modeProbes.remove(sessionId)
      c.close()
    }
  }

  @Test
  fun `the word of a session that did not come to be is no word of the one after it`() = connected { c ->
    val failed = c.newOperations()
    failed.notify(SessionUpdate.CurrentModeUpdate(SessionModeId("plan")), null)
    assertEquals(true, c.isInMode("plan"))
    val next = c.newOperations()
    assertEquals(false, c.isInMode("plan"))
    failed.notify(SessionUpdate.CurrentModeUpdate(SessionModeId("plan")), null)
    assertEquals(false, c.confirmsMode("plan"), "it speaks for a session that nobody has")
    next.notify(modeOption("plan"), null)
    assertEquals(true, c.confirmsMode("plan"))
  }

  @Test
  fun `the agent's own word is told apart from what j3 asked for`() = agentTest { background ->
    val c = ReplayAgent.connect(background) as AcpAgentConnection
    val sessionId = c.start(Path.of("/tmp")).sessionId
    try {
      // What it named at the start of the session is its word.
      assertEquals(true, c.confirmsMode("auto"))
      assertEquals(true, c.selectMode("plan") && c.confirmsMode("plan"))
      // It takes the next one and says nothing: that is no word, and its last one stands.
      ReplayAgent.modeProbes[sessionId] = ReplayAgent.ModeProbe().also { it.release.complete(Unit) }
      assertEquals(true, c.selectMode("ask"))
      assertEquals(false, c.confirmsMode("ask"))
      // By its option, as Claude Code and Codex say it.
      c.notified(modeOption("ask"))
      assertEquals(listOf(true, false), listOf(c.confirmsMode("ask"), c.confirmsMode("plan")))
    }
    finally {
      ReplayAgent.modeProbes.remove(sessionId)
      c.close()
    }
  }

  @Test
  fun `a mode update between turns is passed on`() = connected { c ->
    c.notified(SessionUpdate.CurrentModeUpdate(SessionModeId("edits")))
    assertEquals(AgentEvent.ModeChanged("edits"), withTimeout(10_000) { c.modeAnnouncements.first() })
  }

  @Test
  fun `a change of the mode option between turns is passed on as a mode change`() = connected { c ->
    c.notified(modeOption("edits"))
    assertEquals(AgentEvent.ModeChanged("edits"), withTimeout(10_000) { c.modeAnnouncements.first() })
  }

  @Test
  fun `a mode that is already known is not said again, in either form, in a turn or between turns`() = connected { c ->
    // Replay starts in "auto".
    c.notified(SessionUpdate.CurrentModeUpdate(SessionModeId("auto")))
    c.notified(modeOption("auto"))
    assertNull(c.modeAnnounced(modeOption("auto")))
    // In a turn the same updates go through here.
    assertEquals(AgentEvent.ModeChanged("ask"), c.modeAnnounced(modeOption("ask")))
    assertNull(c.modeAnnounced(SessionUpdate.CurrentModeUpdate(SessionModeId("ask"))))
    assertNull(c.modeAnnounced(SessionUpdate.AgentMessageChunk(com.agentclientprotocol.model.ContentBlock.Text("hello"))))
    // A mode j3 itself switched to is known, so the agent's confirmation of it is no news.
    c.selectMode("edits")
    c.notified(modeOption("edits"))
    assertNull(withTimeoutOrNull(300) { c.modeAnnouncements.first() })
  }

  @Test
  fun `a mode j3 left is switched back to, although the agent never sent a mode update`() = connected { c ->
    suspend fun mode() = c.prompt("mode").toList().filterIsInstance<AgentEvent.MessageChunk>().joinToString("") { it.text }
    assertEquals("auto", mode())
    c.selectMode("ask")
    assertEquals("ask", mode())
    // Replay confirms nothing, like an agent that reports its mode in another way: the switch back must still go out.
    c.selectMode("auto")
    assertEquals("auto", mode())
  }

  @Test
  fun `a mode the agent announces while a switch is on its way is not forgotten when the switch comes back - the switch is asked for again`() = agentTest { background ->
    val c = ReplayAgent.connect(background) as AcpAgentConnection
    val sessionId = c.start(Path.of("/tmp")).sessionId
    val probe = ReplayAgent.ModeProbe()
    ReplayAgent.modeProbes[sessionId] = probe
    try {
      val switching = async { c.selectMode("ask") }
      withTimeout(10_000) { probe.reached.await() }
      // The agent says it went somewhere else. Whether that was before or after the switch is not known here.
      c.notified(SessionUpdate.CurrentModeUpdate(SessionModeId("edits")))
      probe.release.complete(Unit)
      assertEquals(true, withTimeout(10_000) { switching.await() })
      assertEquals(AgentEvent.ModeChanged("edits"), withTimeout(10_000) { c.modeAnnouncements.first() })
      // What the session then does: it puts the agent back. That call must go out.
      assertEquals(true, c.selectMode("ask"))
      assertEquals(listOf("ask", "ask"), probe.asked.toList())
    }
    finally {
      probe.release.complete(Unit)
      ReplayAgent.modeProbes.remove(sessionId)
      c.close()
    }
  }

  @Test
  fun `a permission request whose handler was cut off can no longer be answered`() = agentTest { background ->
    val c = ReplayAgent.connect(background) as AcpAgentConnection
    c.start(Path.of("/tmp"))
    val events = CopyOnWriteArrayList<AgentEvent>()
    val turn = async { c.prompt("question").collect { events += it } }
    suspend fun await(wanted: (AgentEvent) -> Boolean): AgentEvent = withTimeout(10_000) {
      var found: AgentEvent?
      do { found = events.firstOrNull(wanted); if (found == null) delay(10) } while (found == null)
      found
    }
    val question = await { it is AgentEvent.QuestionAsked } as AgentEvent.QuestionAsked
    val handler = async {
      c.askPermission(SessionUpdate.ToolCallUpdate(ToolCallId("x1"), title = "Run make"), listOf(PermissionOption(PermissionOptionId("allow"), "Allow", PermissionOptionKind.ALLOW_ONCE)))
    }
    val asked = await { it is AgentEvent.PermissionAsked } as AgentEvent.PermissionAsked
    handler.cancelAndJoin()
    assertFalse(c.deliverPermission(asked.requestId, "allow"))
    c.answerQuestion(question.requestId, null)
    turn.await()
    c.close()
  }
}
