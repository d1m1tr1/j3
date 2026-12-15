package j3.agents.acp

import j3.agents.ModelChoice
import j3.agents.OPTIONS_NO_MODELS
import j3.agents.OPTIONS_UNSUPPORTED
import j3.agents.SessionOptions
import j3.agents.agentTest
import j3.agents.replay.ReplayAgent
import j3.agents.replay.ReplayShape
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

/** Issue #51, task 1: the connection asks an agent for its session options, and opens no session for that. */
class AcpSessionOptionsTest {
  private fun json(text: String) = Json.parseToJsonElement(text)

  private val hooksOff = json("""{"claudeCode":{"options":{"settings":{"disableAllHooks":true}}}}""").jsonObject

  private fun connected(shape: ReplayShape?, test: suspend CoroutineScope.(AcpAgentConnection) -> Unit) = agentTest { background ->
    ReplayAgent.lastRequests.clear()
    val c = ReplayAgent.connect(background, shape = shape) as AcpAgentConnection
    try { test(c) } finally { c.close() }
  }

  /**
   * A copy of codex-acp's `isJetBrains2026_1Client` (`/tmp/j3r51-dl/x/package/dist/index.js:49794`). For such a
   * client, Codex answers `session/options` with no `configOptions`.
   */
  private fun codexTurnsOffOptions(initialize: JsonObject): Boolean {
    val clientInfo = initialize["clientInfo"] as? JsonObject ?: return false
    val platform = ((clientInfo["_meta"] as? JsonObject)?.get("platform") as? JsonPrimitive)?.takeIf { it.isString }?.content
    val name = (clientInfo["name"] as? JsonPrimitive)?.content.orEmpty()
    val version = (clientInfo["version"] as? JsonPrimitive)?.content.orEmpty()
    return (platform == "intellij" || name.startsWith("JetBrains")) && version.startsWith("2026.1")
  }

  @Test
  fun `the options answer gives the model and effort selects by category`() {
    val answer = json("""{"configOptions":[
      {"type":"select","id":"reasoning_effort","name":"Effort","category":"thought_level","currentValue":"high",
       "options":[{"value":"low","name":"Low"},{"value":"high","name":"High"}]},
      {"type":"select","id":"m","name":"Model","category":"model","currentValue":"b",
       "options":[{"value":"a","name":"A"},{"value":"b","name":"B"}]}
    ]}""")
    assertEquals(SessionOptions.Listed(listOf(ModelChoice("a", "A"), ModelChoice("b", "B")), listOf(ModelChoice("low", "Low"), ModelChoice("high", "High")), "b"),
                 sessionOptionsOf(answer))
  }

  @Test
  fun `without a category the generic ids model and effort are taken`() {
    val answer = json("""{"configOptions":[
      {"type":"select","id":"effort","name":"Effort","currentValue":"low","options":[{"value":"low","name":"Low"}]},
      {"type":"select","id":"model","name":"Model","currentValue":"a","options":[{"value":"a","name":"A"}]}
    ]}""")
    assertEquals(SessionOptions.Listed(listOf(ModelChoice("a", "A")), listOf(ModelChoice("low", "Low")), "a"), sessionOptionsOf(answer))
    val codexIdNoCategory = json("""{"configOptions":[
      {"type":"select","id":"reasoning_effort","name":"Effort","currentValue":"low","options":[{"value":"low","name":"Low"}]},
      {"type":"select","id":"model","name":"Model","currentValue":"a","options":[{"value":"a","name":"A"}]}
    ]}""")
    assertEquals(SessionOptions.Listed(listOf(ModelChoice("a", "A")), emptyList(), "a"), sessionOptionsOf(codexIdNoCategory))
  }

  @Test
  fun `grouped options are flattened`() {
    val answer = json("""{"configOptions":[
      {"type":"select","id":"model","name":"Model","category":"model","currentValue":"b","options":[
        {"group":"g1","name":"One","options":[{"value":"a","name":"A"}]},
        {"group":"g2","name":"Two","options":[{"value":"b","name":"B"},{"value":"c","name":"C"}]}
      ]}
    ]}""")
    assertEquals(SessionOptions.Listed(listOf(ModelChoice("a", "A"), ModelChoice("b", "B"), ModelChoice("c", "C")), emptyList(), "b"), sessionOptionsOf(answer))
  }

  @Test
  fun `an answer without model options is not learned`() {
    val notLearned = SessionOptions.NotLearned(OPTIONS_NO_MODELS)
    assertEquals(notLearned, sessionOptionsOf(json("""{"modes":{"currentModeId":"auto","availableModes":[{"id":"auto","name":"Auto"}]}}""")))
    assertEquals(notLearned, sessionOptionsOf(json("""{"configOptions":[]}""")))
    assertEquals(notLearned, sessionOptionsOf(json("""{"configOptions":[
      {"type":"select","id":"reasoning_effort","name":"Effort","category":"thought_level","currentValue":"low","options":[{"value":"low","name":"Low"}]}
    ]}""")))
    assertEquals(notLearned, sessionOptionsOf(json("""{"configOptions":[
      {"type":"select","id":"model","name":"Model","category":"model","currentValue":"a","options":[]}
    ]}""")))
    assertEquals(notLearned, sessionOptionsOf(null))
    assertEquals(notLearned, sessionOptionsOf(JsonNull))
  }

  @Test
  fun `Codex on 35e6eb4 - an answer whose model rows cannot be kept is not learned`() {
    val long = "x".repeat(201)
    val answer = json("""{"configOptions":[
      {"type":"select","id":"model","name":"Model","category":"model","currentValue":"$long","options":[
        {"value":"$long","name":"Long"},{"value":"   ","name":"Blank"},{"value":"a\u0001b","name":"Control"}]},
      {"type":"select","id":"reasoning_effort","name":"Effort","category":"thought_level","currentValue":"low","options":[{"value":"low","name":"Low"}]}
    ]}""")
    assertEquals(SessionOptions.NotLearned(OPTIONS_NO_MODELS), sessionOptionsOf(answer))
    // One row that can be kept is enough: the answer is listed as the agent gave it.
    val oneGood = json("""{"configOptions":[
      {"type":"select","id":"model","name":"Model","category":"model","currentValue":"a","options":[{"value":"$long","name":"Long"},{"value":"a","name":"A"}]}
    ]}""")
    assertEquals(SessionOptions.Listed(listOf(ModelChoice(long, "Long"), ModelChoice("a", "A")), emptyList(), "a"), sessionOptionsOf(oneGood))
  }

  @Test
  fun `an option of an unknown kind is skipped, not fatal`() {
    val model = """{"type":"select","id":"model","name":"Model","category":"model","currentValue":"a","options":[{"value":"a","name":"A"}]}"""
    val listed = SessionOptions.Listed(listOf(ModelChoice("a", "A")), emptyList(), "a")
    assertEquals(listed, sessionOptionsOf(json("""{"configOptions":[{"type":"boolean","id":"fast","name":"Fast","currentValue":true}, $model]}""")))
    assertEquals(listed, sessionOptionsOf(json("""{"configOptions":[{"type":"weird"}, $model]}""")))
  }

  @Test
  fun `the check asks session options and opens no session`() = connected(ReplayShape.OPTIONS) { c ->
    val options = c.sessionOptions(Path.of("/tmp"), null)
    assertTrue(options is SessionOptions.Listed, "$options")
    assertEquals(listOf(ReplayAgent.FAST, ReplayAgent.SLOW), (options as SessionOptions.Listed).models.map { it.id })
    assertNull(ReplayAgent.lastParams("session/new"))
    assertEquals(json("""{"cwd":"/tmp"}"""), ReplayAgent.lastParams("session/options"))
  }

  @Test
  fun `the meta goes with session options`() = connected(ReplayShape.OPTIONS) { c ->
    c.sessionOptions(Path.of("/tmp"), hooksOff)
    assertEquals(hooksOff, ReplayAgent.lastParams("session/options")?.get("_meta"))
    assertNull(ReplayAgent.lastParams("session/options")?.get("sessionId"))
    assertNull(ReplayAgent.lastParams("session/options")?.get("mcpServers"))
  }

  @Test
  fun `an agent without session options is not learned`() {
    connected(null) { c ->
      assertEquals(SessionOptions.NotLearned(OPTIONS_UNSUPPORTED), c.sessionOptions(Path.of("/tmp"), null))
    }
    connected(ReplayShape.OPTIONS_NO_MODELS) { c ->
      assertEquals(SessionOptions.NotLearned(OPTIONS_NO_MODELS), c.sessionOptions(Path.of("/tmp"), null))
    }
  }

  @Test
  fun `a chat start sends no meta and the same greeting`() {
    var startGreeting: JsonObject? = null
    connected(ReplayShape.OPTIONS) { c ->
      c.start(Path.of("/tmp"))
      val sessionNew = ReplayAgent.lastParams("session/new")
      assertNotNull(sessionNew)
      assertFalse("_meta" in sessionNew!!, "$sessionNew")
      startGreeting = ReplayAgent.lastParams("initialize")
    }
    connected(ReplayShape.OPTIONS) { c ->
      c.sessionOptions(Path.of("/tmp"), hooksOff)
      assertNotNull(startGreeting)
      assertEquals(startGreeting, ReplayAgent.lastParams("initialize"))
    }
  }

  @Test
  fun `j3 never greets as a client for which Codex turns its options off`() {
    assertTrue(codexTurnsOffOptions(json("""{"clientInfo":{"name":"JetBrains Client","version":"2026.1.3"}}""").jsonObject))
    assertTrue(codexTurnsOffOptions(json("""{"clientInfo":{"name":"x","version":"2026.1","_meta":{"platform":"intellij"}}}""").jsonObject))
    assertFalse(codexTurnsOffOptions(json("""{"clientInfo":{"name":"JetBrains Client","version":"2026.3"}}""").jsonObject))
    connected(null) { c ->
      c.start(Path.of("/tmp"))
      assertFalse(codexTurnsOffOptions(ReplayAgent.lastParams("initialize") ?: error("no initialize")))
    }
    connected(ReplayShape.OPTIONS) { c ->
      c.sessionOptions(Path.of("/tmp"), null)
      assertFalse(codexTurnsOffOptions(ReplayAgent.lastParams("initialize") ?: error("no initialize")))
    }
  }

  @Test
  fun `Replay records that tool servers were sent, without their values`() = connected(null) { c ->
    c.start(Path.of("/tmp"), null, {}, j3.agents.AgentTools(listOf("/bin/true"), mapOf("J3_SECRET" to "s3cret-value")))
    val sessionNew = ReplayAgent.lastParams("session/new") ?: error("no session/new")
    assertEquals(JsonPrimitive(ReplayAgent.REDACTED), sessionNew["mcpServers"])
    assertFalse("s3cret-value" in sessionNew.toString(), "$sessionNew")
  }

  @Test
  fun `startForCheck sends the meta with session new`() = connected(null) { c ->
    val info = c.startForCheck(Path.of("/tmp"), hooksOff)
    assertEquals(hooksOff, ReplayAgent.lastParams("session/new")?.get("_meta"))
    assertEquals(listOf(ReplayAgent.FAST, ReplayAgent.SLOW), info.models.map { it.id })
  }
}
