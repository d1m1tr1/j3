package j3.agents.acp

import com.agentclientprotocol.model.SessionConfigId
import com.agentclientprotocol.rpc.JsonRpcError
import com.agentclientprotocol.rpc.JsonRpcErrorResponse
import com.agentclientprotocol.rpc.JsonRpcNotification
import com.agentclientprotocol.rpc.JsonRpcRequest
import com.agentclientprotocol.rpc.JsonRpcSuccessResponse
import com.agentclientprotocol.rpc.MethodName
import com.agentclientprotocol.rpc.RequestId
import j3.agents.ModelChoice
import j3.agents.ModelsListed
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #81: the model and the effort that the agent runs, read in the order of the wire. */
class ModelWireTest {
  private fun options(model: String, effort: String? = "low", models: List<String> = listOf("a", "b")): String {
    val rows = models.joinToString(",") { """{"value":"$it","name":"${it.uppercase()}"}""" }
    val levels = if (effort == null) "" else
      """,{"id":"effort","name":"Effort","category":"thought_level","type":"select","currentValue":"$effort","options":[{"value":"low","name":"Low"},{"value":"high","name":"High"}]}"""
    return """[{"id":"model","name":"Model","category":"model","type":"select","currentValue":"$model","options":[$rows]}$levels]"""
  }

  private fun update(options: String, session: String = "s") = JsonRpcNotification(
    MethodName("session/update"), Json.parseToJsonElement("""{"sessionId":"$session","update":{"sessionUpdate":"config_option_update","configOptions":$options}}"""))

  private fun pick(id: Int, model: String) = JsonRpcRequest(
    RequestId.create(id), MethodName("session/set_config_option"), Json.parseToJsonElement("""{"sessionId":"s","configId":"model","type":"id","value":"$model"}"""))

  private fun taken(id: Int, options: String) = JsonRpcSuccessResponse(RequestId.create(id), Json.parseToJsonElement("""{"configOptions":$options}""").jsonObject)

  private fun refused(id: Int) = JsonRpcErrorResponse(RequestId.create(id), JsonRpcError(-32602, "no"))

  private val levels = listOf(ModelChoice("low", "Low"), ModelChoice("high", "High"))
  private val start = ModelsListed(listOf(ModelChoice("a", "A"), ModelChoice("b", "B")), "a", levels, "low")

  private fun wire() = ModelWire { false }.also { it.started("s", start, SessionConfigId("model"), SessionConfigId("effort"), takesOptions = true, withList = false) }

  private fun next(wire: ModelWire): ModelsListed? = runBlocking { withTimeoutOrNull(200) { wire.news.first() } }

  @Test
  fun `an update in which only the current choice changed is news`() {
    val wire = wire()
    wire.received(update(options("b", "high")))
    assertEquals(start.copy(currentModelId = "b", currentEffortId = "high"), next(wire))
    wire.received(update(options("b", "high")))
    assertNull(next(wire))
  }

  @Test
  fun `a report from before a pick is outdated once the pick went out, and the answer brings the state`() {
    val wire = wire()
    wire.received(update(options("b")))
    val old = next(wire)!!
    assertFalse(old.outdated())
    wire.sent(pick(1, "a"))
    assertTrue(old.outdated())
    // A report while the pick is on its way waits: the answer is newer.
    wire.received(update(options("b", "high")))
    assertNull(next(wire))
    wire.received(taken(1, options("a")))
    val now = next(wire)!!
    assertEquals("a" to "low", now.currentModelId to now.currentEffortId)
    assertFalse(now.outdated())
  }

  @Test
  fun `after a refused pick the agent's last report counts`() {
    val wire = wire()
    wire.sent(pick(1, "x"))
    wire.received(update(options("b")))
    wire.received(refused(1))
    assertEquals("b", next(wire)?.currentModelId)
  }

  @Test
  fun `with two picks on their way only the last answer is told`() {
    val wire = wire()
    wire.sent(pick(1, "b"))
    wire.sent(pick(2, "a"))
    wire.received(taken(1, options("b")))
    assertNull(next(wire))
    wire.received(taken(2, options("a")))
    assertEquals("a", next(wire)?.currentModelId)
  }

  @Test
  fun `an update of another session is not of this one`() {
    val wire = wire()
    wire.received(update(options("b"), session = "child"))
    assertNull(next(wire))
  }

  @Test
  fun `an update before the session is known counts, unless the answer that opened the session came after it`() {
    val wire = ModelWire { false }
    wire.sent(JsonRpcRequest(RequestId.create(1), MethodName("session/new"), null))
    wire.received(update(options("b", "high")))
    wire.received(JsonRpcSuccessResponse(RequestId.create(1), Json.parseToJsonElement("{}")))
    wire.received(update(options("b")))
    wire.started("s", start, SessionConfigId("model"), SessionConfigId("effort"), takesOptions = true, withList = false)
    assertEquals(start.copy(currentModelId = "b"), next(wire))
  }

  @Test
  fun `a model with no effort levels leaves none`() {
    val wire = wire()
    wire.received(update(options("b", effort = null)))
    assertEquals(start.copy(currentModelId = "b", efforts = emptyList(), currentEffortId = null), next(wire))
  }

  @Test
  fun `Codex on fca080e - an answer that does not name the option of the pick is still the pick`() {
    val wire = wire()
    wire.sent(pick(1, "b"))
    wire.received(taken(1, """[{"id":"effort","name":"Effort","category":"thought_level","type":"select","currentValue":"high","options":[{"value":"low","name":"Low"},{"value":"high","name":"High"}]}]"""))
    assertEquals(start.copy(currentModelId = "b", currentEffortId = "high"), next(wire))
  }

  @Test
  fun `Codex on fca080e - an update that names only the same model leaves the effort as it was`() {
    val wire = wire()
    wire.received(update(options("a", effort = null, models = listOf("a", "b", "c"))))
    val now = next(wire)!!
    assertEquals(levels to "low", now.efforts to now.currentEffortId)
  }

  @Test
  fun `Codex on fca080e - early updates of subagents do not push out the one of the session`() {
    val wire = ModelWire { false }
    wire.received(update(options("b")))
    repeat(8) { wire.received(update(options("a"), session = "child-$it")) }
    wire.started("s", start, SessionConfigId("model"), SessionConfigId("effort"), takesOptions = true, withList = false)
    assertEquals("b", next(wire)?.currentModelId)
  }
}
