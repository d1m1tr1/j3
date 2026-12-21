package j3.agents.acp

import com.agentclientprotocol.annotations.UnstableApi
import com.agentclientprotocol.model.SessionConfigId
import com.agentclientprotocol.model.SessionConfigOption
import com.agentclientprotocol.model.SessionConfigOptionCategory
import com.agentclientprotocol.model.SessionConfigSelectOption
import com.agentclientprotocol.model.SessionConfigSelectOptions
import com.agentclientprotocol.model.SessionConfigValueId
import com.agentclientprotocol.model.SessionModeId
import com.agentclientprotocol.model.SessionUpdate
import j3.agents.ModelChoice
import j3.agents.ModelsListed
import j3.agents.agentTest
import j3.agents.replay.ReplayAgent
import j3.agents.replay.ReplayShape
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.nio.file.Path

/** Part 46: the list of models that an agent settles on after `session/new`, in a later config update. */
@OptIn(UnstableApi::class)
class AcpModelListTest {
  private fun select(id: String, category: SessionConfigOptionCategory, current: String, vararg values: String) = SessionConfigOption.Select(
    id = SessionConfigId(id), name = id, category = category, currentValue = SessionConfigValueId(current),
    options = SessionConfigSelectOptions.Flat(values.map { SessionConfigSelectOption(SessionConfigValueId(it), it.uppercase()) }),
  )

  /** The agent sends [update]: read from the frame, as the connection reads each one. */
  private fun AcpAgentConnection.told(session: String, update: SessionUpdate) = models.received(com.agentclientprotocol.rpc.JsonRpcNotification(
    com.agentclientprotocol.rpc.MethodName("session/update"),
    com.agentclientprotocol.rpc.ACPJson.encodeToJsonElement(com.agentclientprotocol.model.SessionNotification.serializer(),
                                                            com.agentclientprotocol.model.SessionNotification(com.agentclientprotocol.model.SessionId(session), update)),
  ))

  private fun connected(modelsAsConfigOption: Boolean, test: suspend kotlinx.coroutines.CoroutineScope.(AcpAgentConnection, String) -> Unit) = agentTest { background ->
    val c = ReplayAgent.connect(background, modelsAsConfigOption) as AcpAgentConnection
    val id = c.start(Path.of("/tmp")).sessionId
    try { test(c, id) } finally { c.close() }
  }

  @Test
  fun `a later update of the model option is passed on as the newest list, with the efforts`() = connected(modelsAsConfigOption = true) { c, id ->
    c.told(id, SessionUpdate.ConfigOptionUpdate(listOf(
      select("model", SessionConfigOptionCategory.MODEL, "b", "a", "b", "c"),
      select("effort", SessionConfigOptionCategory.THOUGHT_LEVEL, "high", "low", "high"),
    )))
    val listed = withTimeout(10_000) { c.modelAnnouncements.first() }
    assertEquals(ModelsListed(listOf(ModelChoice("a", "A"), ModelChoice("b", "B"), ModelChoice("c", "C")), "b",
                              listOf(ModelChoice("low", "LOW"), ModelChoice("high", "HIGH")), "high"), listed)
  }

  @Test
  fun `an update that repeats the list of the start, or names only the mode, is no news`() = connected(modelsAsConfigOption = true) { c, id ->
    // Replay's own list at the start, as Claude and Codex repeat it after each switch.
    c.told(id, SessionUpdate.ConfigOptionUpdate(listOf(
      select("model", SessionConfigOptionCategory.MODEL, ReplayAgent.FAST, ReplayAgent.FAST, ReplayAgent.SLOW).let {
        it.copy(options = SessionConfigSelectOptions.Flat(listOf(SessionConfigSelectOption(SessionConfigValueId(ReplayAgent.FAST), "Replay Fast"),
                                                                 SessionConfigSelectOption(SessionConfigValueId(ReplayAgent.SLOW), "Replay Slow"))))
      },
      select("effort", SessionConfigOptionCategory.THOUGHT_LEVEL, "low", "low", "high").let {
        it.copy(options = SessionConfigSelectOptions.Flat(listOf(SessionConfigSelectOption(SessionConfigValueId("low"), "Low"),
                                                                 SessionConfigSelectOption(SessionConfigValueId("high"), "High"))))
      },
    )))
    c.notified(SessionUpdate.CurrentModeUpdate(SessionModeId("ask")))
    c.told(id, SessionUpdate.ConfigOptionUpdate(listOf(select("mode", SessionConfigOptionCategory.MODE, "ask", "auto", "ask"))))
    assertNull(withTimeoutOrNull(300) { c.modelAnnouncements.first() })
  }

  @Test
  fun `a model option that comes later takes the place of a model list of the start`() = connected(modelsAsConfigOption = false) { c, id ->
    c.told(id, SessionUpdate.ConfigOptionUpdate(listOf(select("model", SessionConfigOptionCategory.MODEL, "replay-b", "replay-a", "replay-b"))))
    assertEquals(listOf("replay-a", "replay-b"), withTimeout(10_000) { c.modelAnnouncements.first() }.models?.map { it.id })
    // A session that announced no options at its start takes no option later: the pick still goes the way of the model list.
    c.selectModel("replay-b")
    assertEquals("replay-b", c.prompt("model").toList().filterIsInstance<j3.agents.AgentEvent.MessageChunk>().joinToString("") { it.text })
  }

  @Test
  fun `an agent that lists one model at the start and its list a moment later is heard`() = agentTest { background ->
    val c = ReplayAgent.connect(background, shape = ReplayShape.ONE_MODEL_THEN_LIST) as AcpAgentConnection
    val info = c.start(Path.of("/tmp"))
    try {
      assertEquals(listOf(ReplayAgent.FAST), info.models.map { it.id })
      val listed = withTimeout(10_000) { c.modelAnnouncements.first() }
      assertEquals(listOf(ReplayAgent.FAST, ReplayAgent.SLOW), listed.models?.map { it.id })
    }
    finally {
      c.close()
    }
  }

  @Test
  fun `Codex on fca080e - an effort that the agent has no way to take is refused, not kept`() = connected(modelsAsConfigOption = false) { c, _ ->
    val e = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException::class.java) { kotlinx.coroutines.runBlocking { c.selectEffort("high") } }
    assertEquals("The agent gives no way to change its effort.", e.message)
  }
}
