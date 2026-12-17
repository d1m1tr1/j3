package j3.agents.acp

import j3.threads.LAUNCH_RECEIPT
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** The fields from the trial with substitute ids, names and activity values. */
internal fun codexTrial(): List<JsonObject> =
  checkNotNull(CodexCollabTest::class.java.getResourceAsStream("codex-background-lines.jsonl")).bufferedReader().useLines { lines ->
    lines.map { Json.parseToJsonElement(it).jsonObject }.toList()
  }

class CodexCollabTest {
  @Test
  fun theTrialUsesTwoCallsForOneChild() {
    val activities = codexTrial().mapNotNull { codexActivity(it["title"]?.jsonPrimitive?.content, it["rawInput"]) }
    assertEquals(listOf(
      ChildActivity("child-1", "Worker", "start", null),
      ChildActivity("child-1", "Worker", "complete", ChildState.COMPLETED),
    ), activities)
  }

  @Test
  fun activityNeedsACodexTitleAndFields() {
    val input = codexTrial().first().getValue("rawInput").jsonObject
    for (title in listOf("Start subagents", "Complete subagentX", "Task", null)) assertNull(codexActivity(title, input))
    for (key in listOf("agentThreadId", "activityKind")) assertNull(codexActivity("Start subagent", JsonObject(input - key)))
    assertNull(codexActivity("Start subagent", Json.parseToJsonElement("[]")))
    assertNull(codexActivity("Start subagent", Json.parseToJsonElement("""{"activityKind":"started","agentThreadId":"bad/id"}""")))
    fun kind(value: String) = JsonObject(input + ("activityKind" to JsonPrimitive(value)))
    assertNull(codexActivity("Complete subagent A", input))
    assertNull(codexActivity("Start subagent A", kind("unknown")))
    assertEquals("interact", codexActivity("Interact with subagent A", kind("interacted"))?.kind)
    assertEquals(ChildActivity("child-1", "A", "interrupt", null), codexActivity("Interrupt subagent A", kind("interrupted")))
  }

  @Test
  fun requireTextForTheActivityAndCutWholeCharacters() {
    for (value in listOf("null", "true", "[]", "{}", "\"\"", "\" \"")) {
      val input = Json.parseToJsonElement("""{"activityKind":$value,"agentThreadId":"child"}""")
      assertNull(codexActivity("Start subagent A", input))
    }
    val words = "a".repeat(79)
    assertEquals(words, childWords(words + "🚀", null))
    val answer = "x".repeat(99_999)
    val input = Json.parseToJsonElement("""{"receiverThreadIds":["a"],"agentsStates":{"a":{"status":"completed","message":"${answer}🚀"}}}""")
    assertEquals(answer, codexCollab("wait", "other", input)?.children?.single()?.message)
  }

  @Test
  fun collaborationCallsUseTheNamedReceiversAndTheSevenStates() {
    val states = listOf("pendingInit", "running", "completed", "interrupted", "errored", "shutdown", "notFound")
    for ((index, word) in states.withIndex()) {
      val input = Json.parseToJsonElement("""{"receiverThreadIds":["a","b","a"],"agentsStates":{"a":{"status":"$word","message":"answer"},
        "b":"running","other":"completed"},"prompt":"check\nmore","model":"model"}""")
      for (title in listOf("spawnAgent", "wait", "sendInput", "resumeAgent", "closeAgent")) {
        val state = ChildState.entries[index]
        val call = checkNotNull(codexCollab(title, "other", input))
        assertEquals(title == "spawnAgent", call.spawn)
        assertEquals(listOf(ChildSeen("a", state, if (index >= 2) "answer" else null), ChildSeen("b", ChildState.RUNNING, null)), call.children)
        assertEquals("model", call.model)
        assertEquals("check", call.prompt)
      }
    }
  }

  @Test
  fun discardUntrustedFields() {
    for (model in listOf("x".repeat(101), "a\\tb", "a\\u202eb")) {
      val input = Json.parseToJsonElement("""{"receiverThreadIds":["a/b","a b","${"x".repeat(65)}","",1,"ok"],"model":"$model"}""")
      val call = checkNotNull(codexCollab("spawnAgent", "other", input))
      assertNull(call.model)
      assertEquals(listOf(ChildSeen("ok", null, null)), call.children)
    }
    assertEquals("**a** b", childWords(null, "**a**\u202eb\nother"))
    assertEquals("x".repeat(80), childWords("x".repeat(81), "prompt"))
    val input = Json.parseToJsonElement("""{"receiverThreadIds":["ok"]}""")
    assertNull(codexCollab("spawnAgent", "execute", input))
    assertNull(codexCollab("Task", "other", input))
    for (text in listOf("[]", "null", """{"receiverThreadIds":"ok"}""", """"$LAUNCH_RECEIPT"""")) {
      assertNull(codexCollab("spawnAgent", "other", Json.parseToJsonElement(text)))
    }
  }
}
