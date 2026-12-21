package j3.agents.acp

import j3.threads.BackgroundKind
import j3.threads.BackgroundStart
import j3.threads.TRIAL_AGENT
import j3.threads.TRIAL_AGENT_PATH
import j3.threads.TRIAL_RECEIPT
import j3.threads.TRIAL_OUTPUT
import j3.threads.TRIAL_PATH
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The ACP updates of the one real session of #79 Gate 0b (2026-12-21), cleaned: a background `sleep`, a subagent's background `sleep`, and a TaskStop. */
internal fun liveWorkTrial(): List<kotlinx.serialization.json.JsonObject> =
  checkNotNull(AcpToolMetaTest::class.java.getResourceAsStream("live-work-wire.jsonl")).bufferedReader().useLines { lines ->
    lines.map { Json.parseToJsonElement(it) as kotlinx.serialization.json.JsonObject }.toList()
  }

class AcpToolMetaTest {
  private fun json(text: String) = Json.parseToJsonElement(text)

  @Test
  fun `KillShell and TaskStop give the task id they stop, from shell_id or task_id`() {
    assertEquals("bwe79mgqk", stopTarget("TaskStop", json("""{"task_id":"bwe79mgqk"}""")))
    assertEquals("b1", stopTarget("KillShell", json("""{"shell_id":"b1"}""")))
    assertEquals("b1", stopTarget("KillBash", json("""{"shell_id":"b1"}""")))
    // The recorded session: the start has no input, a later update of the call has it.
    val stops = liveWorkTrial().filter { claudeMeta(it["_meta"], "toolName") == "TaskStop" }
    assertEquals(listOf(null, "bwe79mgqk", null, null), stops.map { stopTarget(claudeMeta(it["_meta"], "toolName"), it["rawInput"]) })
  }

  @Test
  fun `an update that brings only the input still names the task, and the session asks the tool's name of the start`() {
    // Codex on eb6755601837: the name and the input can come in different updates.
    assertEquals("b1", stopInputId(json("""{"task_id":"b1"}""")))
    assertEquals("b1", stopInputId(json("""{"shell_id":"b1"}""")))
    assertNull(stopInputId(json("""{"task_id":"a/b"}""")))
    assertNull(stopInputId(json("""{"command":"x"}""")))
  }

  @Test
  fun `another tool or a failed call gives none`() {
    assertNull(stopTarget("Bash", json("""{"task_id":"b1"}""")))
    assertNull(stopTarget(null, json("""{"task_id":"b1"}""")))
    assertNull(stopTarget("TaskStop", json("""{"shell_id":"b1"}""")))
    assertNull(stopTarget("KillShell", json("""{"task_id":"b1"}""")))
    for (bad in listOf("\"\"", "7", "\"a/b\"", "\"${"x".repeat(65)}\"", "\"a b\"", "null")) assertNull(stopTarget("TaskStop", json("""{"task_id":$bad}""")), bad)
    assertNull(stopTarget("TaskStop", json("[]")))
  }

  @Test
  fun `a subagent's background command in the recorded session names its parent, the ask and its start`() {
    val steps = liveWorkTrial().filter { claudeMeta(it["_meta"], "parentToolUseId") != null }
    assertEquals(setOf("toolu_01GkoW3ZryWkfoXeUPJ3hToy"), steps.mapTo(HashSet()) { claudeMeta(it["_meta"], "parentToolUseId") })
    assertTrue(steps.any { backgroundAsked(it["rawInput"], it["_meta"]) })
    val output = steps.last()["rawOutput"]
    assertEquals("b1vhqoqdy", j3.threads.parseBackgroundStart((output as JsonPrimitive).content)?.taskId)
  }

  @Test
  fun `the tool name and the parent are read from the Claude part of the meta`() {
    val meta = json("""{"claudeCode":{"toolName":"Bash","parentToolUseId":"toolu_1"},"other":1}""")
    assertEquals("Bash", claudeMeta(meta, "toolName"))
    assertEquals("toolu_1", claudeMeta(meta, "parentToolUseId"))
  }

  @Test
  fun `meta of any other shape gives nothing`() {
    for (text in listOf("null", "7", "[]", "{}", """{"claudeCode":"x"}""", """{"claudeCode":{"toolName":7}}""", """{"claudeCode":{"toolName":""}}""",
                        """{"claudeCode":{"toolName":null}}""", """{"claudeCode":{"toolName":{"a":1}}}""")) {
      assertNull(claudeMeta(json(text), "toolName"), text)
    }
    assertNull(claudeMeta(null, "toolName"))
  }

  @Test
  fun `a very long name is not taken as one`() {
    assertNull(claudeMeta(json("""{"claudeCode":{"parentToolUseId":"${"x".repeat(5000)}"}}"""), "parentToolUseId"))
  }

  @Test
  fun `the exit code is a whole number in the raw output, under either spelling`() {
    assertEquals(0, exitCode(json("""{"exitCode":0,"stdout":"ok"}""")))
    assertEquals(2, exitCode(json("""{"exit_code":2}""")))
    assertEquals(-1, exitCode(json("""{"exit_code":-1}""")))
    for (text in listOf("null", "3", "\"1\"", "{}", """{"exitCode":"1"}""", """{"exitCode":1.5}""", """{"exitCode":null}""", """{"exitCode":99999999999}""")) {
      assertNull(exitCode(json(text)), text)
    }
    assertNull(exitCode(null))
  }

  @Test
  fun `the description of a command is the first line of the text in its input, cut to 200 characters`() {
    assertEquals("Look for a local copy", toolDescription(json("""{"command":"ls","description":"Look for a local copy"}""")))
    assertEquals("a", toolDescription(json("""{"description":"  a\nb "}""")))
    assertEquals("a", toolDescription(json("""{"description":"a \r\nb"}""")))
    assertEquals("x".repeat(200), toolDescription(json("""{"description":"${"x".repeat(300)}"}""")))
    // Not cut in the middle of one character.
    assertEquals("x".repeat(199), toolDescription(json("""{"description":"${"x".repeat(199)}\uD83D\uDE00"}""")))
    for (text in listOf("""{"description":7}""", """{"description":""}""", """{"description":"   "}""", """{"description":null}""", """{"description":["a"]}""", "{}", "null", "[]", "\"a\"")) {
      assertNull(toolDescription(json(text)), text)
    }
    assertNull(toolDescription(null))
  }

  @Test
  fun `a call is asked to run in the background by its input or by the answer of the tool`() {
    assertTrue(backgroundAsked(json("""{"command":"x","run_in_background":true}"""), null))
    // The meta of the trial of 2026-12-10, with an empty input.
    val meta = json("""{"claudeCode":{"toolResponse":{"stdout":"","stderr":"","interrupted":false,"isImage":false,"noOutputExpected":false,"backgroundTaskId":"bii5195wh"},"toolName":"Bash"}}""")
    assertTrue(backgroundAsked(json("{}"), meta))
    assertTrue(backgroundAsked(null, meta))
  }

  @Test
  fun `a call of any other shape is not asked to run in the background`() {
    for (input in listOf("""{"run_in_background":"true"}""", """{"run_in_background":false}""", """{"run_in_background":1}""", """{"command":"x"}""", "null", "[]")) {
      assertFalse(backgroundAsked(json(input), null), input)
    }
    for (response in listOf("""{"backgroundTaskId":""}""", """{"backgroundTaskId":" "}""", """{"backgroundTaskId":7}""", "null", "[]", "{}")) {
      assertFalse(backgroundAsked(null, json("""{"claudeCode":{"toolResponse":$response}}""")), response)
    }
    for (meta in listOf("null", "[]", "{}", """{"claudeCode":[]}""")) assertFalse(backgroundAsked(json("{}"), json(meta)), meta)
    assertFalse(backgroundAsked(null, null))
  }

  @Test
  fun `the start of a background command is read from the raw output, else from the content text`() {
    val start = BackgroundStart("bii5195wh", TRIAL_PATH)
    assertEquals(start, backgroundStart(JsonPrimitive(TRIAL_OUTPUT), null))
    assertEquals(start, backgroundStart(json("""{"stdout":""}"""), "```console\n$TRIAL_OUTPUT\n```"))
    assertEquals(start, backgroundStart(null, TRIAL_OUTPUT))
    assertNull(backgroundStart(json("""{"stdout":""}"""), null))
    assertNull(backgroundStart(null, null))
  }

  /** The meta of the update that tells the start of the subagent in the trial of 2026-12-10 (`subagent.jsonl` line 22), without the prompt. */
  private val launched = json(
    """{"claudeCode":{"toolResponse":{"isAsync":true,"status":"async_launched","agentId":"$TRIAL_AGENT","description":"Wait and say ok",""" +
    """"outputFile":"$TRIAL_AGENT_PATH","canReadOutputFile":true,"canContinueAgent":true},"toolName":"Agent"}}"""
  )

  private fun response(fields: String, tool: String = "Agent") = json("""{"claudeCode":{"toolResponse":{$fields},"toolName":"$tool"}}""")

  private val subagent = BackgroundStart(TRIAL_AGENT, TRIAL_AGENT_PATH, BackgroundKind.SUBAGENT)

  @Test
  fun `a subagent is asked to run in the background by its input or by the answer of the tool`() {
    // The raw input of `subagent.jsonl` line 19, with a prompt of the test.
    assertTrue(backgroundAsked(json("""{"description":"Wait and say ok","prompt":"x","run_in_background":true}"""), json("""{"claudeCode":{"toolName":"Agent"}}""")))
    assertTrue(backgroundAsked(json("{}"), launched))
    assertTrue(backgroundAsked(null, launched))
    for (flag in listOf("\"true\"", "false", "1", "null")) assertFalse(backgroundAsked(json("{}"), response(""""isAsync":$flag,"agentId":"a1"""")), flag)
  }

  @Test
  fun `the start of a background subagent is read from the answer of the tool`() {
    assertEquals(subagent, subagentStart(launched, null))
    // The answer of the tool counts for each tool, and before the content text.
    assertEquals(BackgroundStart("a1", "/tmp/a1.output", BackgroundKind.SUBAGENT), subagentStart(response(""""isAsync":true,"agentId":"a1","outputFile":"/tmp/a1.output"""", tool = "Other"), TRIAL_RECEIPT))
    assertEquals(BackgroundStart("a1", "", BackgroundKind.SUBAGENT), subagentStart(response(""""isAsync":true,"agentId":"a1","outputFile":"relative/x""""), null))
    assertEquals(BackgroundStart("a1", "", BackgroundKind.SUBAGENT), subagentStart(response(""""isAsync":true,"agentId":"a1""""), null))
    assertEquals(BackgroundStart("a1", "", BackgroundKind.SUBAGENT), subagentStart(response(""""isAsync":true,"agentId":"a1","outputFile":"/${"p".repeat(1024)}""""), null))
    assertEquals(BackgroundStart("a1", "", BackgroundKind.SUBAGENT), subagentStart(response(""""isAsync":true,"agentId":"a1","outputFile":7"""), null))
    assertEquals("x".repeat(64), subagentStart(response(""""isAsync":true,"agentId":"${"x".repeat(64)}""""), null)?.taskId)
  }

  @Test
  fun `#28 - the model of a background subagent is read from the answer of the tool, when it is a plain short text`() {
    // `subagent.jsonl` line 22 has `resolvedModel`.
    assertEquals("claude-fable-5-2", subagentStart(response(""""isAsync":true,"agentId":"a1","resolvedModel":"claude-fable-5-2""""), null)?.model)
    for (bad in listOf("7", "\"\"", "\"  \"", "\"${"m".repeat(101)}\"", "\"a\\u0007b\"", "null")) {
      assertNull(subagentStart(response(""""isAsync":true,"agentId":"a1","resolvedModel":$bad"""), null)?.model, bad)
    }
    assertNull(subagentStart(launched, null)?.model)
    // The receipt names no model.
    assertNull(subagentStart(json("""{"claudeCode":{"toolName":"Agent"}}"""), TRIAL_RECEIPT)?.model)
  }

  @Test
  fun `#28 - the answer of a subagent is the message of its hand-back, and nothing else`() {
    // `subagent.jsonl` line 31.
    assertEquals("ok", handbackReport("SubagentHandback", json("""{"message":"ok"}""")))
    assertNull(handbackReport("Bash", json("""{"message":"ok"}""")))
    assertNull(handbackReport(null, json("""{"message":"ok"}""")))
    assertNull(handbackReport("SubagentHandback", json("""{"message":7}""")))
    assertNull(handbackReport("SubagentHandback", json("""{"message":"  "}""")))
    assertNull(handbackReport("SubagentHandback", json("{}")))
    assertNull(handbackReport("SubagentHandback", null))
    assertEquals(100_000, handbackReport("SubagentHandback", json("""{"message":"${"x".repeat(100_001)}"}"""))?.length)
  }

  @Test
  fun `an answer of the tool that names no subagent gives no start`() {
    for (fields in listOf(""""isAsync":true""", """"isAsync":true,"agentId":7""", """"isAsync":true,"agentId":"${"x".repeat(65)}"""", """"isAsync":true,"agentId":"a b"""",
                          """"isAsync":true,"agentId":""""", """"isAsync":"true","agentId":"a1"""", """"isAsync":false,"agentId":"a1"""", """"agentId":"a1"""")) {
      assertNull(subagentStart(response(fields), null), fields)
    }
    // The meta of a background command (`plain.jsonl`): it has no subagent.
    val command = json("""{"claudeCode":{"toolResponse":{"stdout":"","stderr":"","interrupted":false,"isImage":false,"noOutputExpected":false,"backgroundTaskId":"bii5195wh"},"toolName":"Bash"}}""")
    assertNull(subagentStart(command, null))
    assertNull(subagentStart(command, TRIAL_OUTPUT))
    assertNull(subagentStart(null, null))
    for (meta in listOf("null", "[]", "{}", """{"claudeCode":[]}""", """{"claudeCode":{"toolResponse":[]}}""")) assertNull(subagentStart(json(meta), null), meta)
  }

  @Test
  fun `the receipt counts only for a call of the tool for subagents`() {
    // The meta of `subagent.jsonl` line 23: the name of the tool, and no answer of the tool.
    assertEquals(subagent, subagentStart(json("""{"claudeCode":{"toolName":"Agent"}}"""), TRIAL_RECEIPT))
    assertEquals(subagent, subagentStart(json("""{"claudeCode":{"toolName":"Task"}}"""), TRIAL_RECEIPT))
    assertNull(subagentStart(json("""{"claudeCode":{"toolName":"Bash"}}"""), TRIAL_RECEIPT))
    assertNull(subagentStart(json("""{"claudeCode":{}}"""), TRIAL_RECEIPT))
    assertNull(subagentStart(null, TRIAL_RECEIPT))
    assertNull(subagentStart(json("""{"claudeCode":{"toolName":"Agent"}}"""), "No findings."))
    assertNull(subagentStart(json("""{"claudeCode":{"toolName":"Agent"}}"""), null))
  }

  @Test
  fun `the hand-back mark names the subagent whose report the agent took`() {
    // The meta of `subagent.jsonl` line 37, with a body of the test in place of the report.
    val mark = json("""{"_claude/origin":{"kind":"peer","from":"$TRIAL_AGENT","senderTaskId":"$TRIAL_AGENT","name":"general-purpose","body":"x","handback":true,"handbackReportText":"x"},"_claude/model":"a-model"}""")
    assertEquals(TRIAL_AGENT, handBackOf(mark))
    assertEquals("x".repeat(64), handBackOf(json("""{"_claude/origin":{"kind":"peer","from":"${"x".repeat(64)}","handback":true}}""")))
  }

  @Test
  fun `Codex on 2e2ed1683275 - the limits are read from their own part of the meta, and the report is not made a text`() {
    val limit = """{"status":"allowed_warning","rateLimitType":"five_hour","resetsAt":1800000500,"utilization":0.91}"""
    val meta = json("""{"_claude/origin":{"kind":"peer","from":"a1","body":"THE-REPORT","handback":true,"handbackReportText":"THE-REPORT"},"_claude/rateLimit":$limit,"_claude/model":"a-model"}""")
    val text = limitsMeta(meta)!!
    assertFalse("THE-REPORT" in text, text)
    assertFalse("origin" in text, text)
    assertEquals(j3.usage.limitsFromMeta(meta.toString()), j3.usage.limitsFromMeta(text))
    assertEquals(1, j3.usage.limitsFromMeta(text).size)
    // A meta with no limits, and one that is no object, give nothing to read.
    assertNull(limitsMeta(json("""{"_claude/origin":{"kind":"human"}}""")))
    assertNull(limitsMeta(json("[]")))
    assertNull(limitsMeta(null))
  }

  @Test
  fun `a mark of any other shape names no subagent`() {
    for (origin in listOf(
      // Lines 27 and 39 of the record: the end of a turn of the user, and of a turn after a notification.
      """{"kind":"human"}""", """{"kind":"task-notification","producer":"session-task","runId":"r1"}""",
      """{"kind":"peer","from":"a1","handback":"true"}""", """{"kind":"peer","from":"a1","handback":false}""", """{"kind":"peer","from":"a1"}""",
      """{"kind":"peer","handback":true}""", """{"kind":"peer","from":7,"handback":true}""", """{"kind":"peer","from":"a b","handback":true}""",
      """{"kind":"peer","from":"${"x".repeat(65)}","handback":true}""", """{"kind":"human","from":"a1","handback":true}""", """{"from":"a1","handback":true}""",
      "\"peer\"", "[]", "null",
    )) {
      assertNull(handBackOf(json("""{"_claude/origin":$origin}""")), origin)
    }
    assertNull(handBackOf(null))
    assertNull(handBackOf(json("{}")))
    assertNull(handBackOf(json("[]")))
  }

  @Test
  fun `a raw output longer than 4000 characters is not read, and the content text is`() {
    val long = JsonPrimitive(TRIAL_OUTPUT + " ".repeat(4_000))
    assertNull(backgroundStart(long, null))
    assertEquals(BackgroundStart("bii5195wh", TRIAL_PATH), backgroundStart(long, TRIAL_OUTPUT))
    // A number is no text.
    assertNull(backgroundStart(JsonPrimitive(7), null))
  }

  @Test
  fun `the input of a stop call says which field named the task, and one that names two says none`() {
    assertEquals("task_id" to "b1", stopInput(json("""{"task_id":"b1"}""")))
    assertEquals("shell_id" to "b1", stopInput(json("""{"shell_id":"b1"}""")))
    assertNull(stopInput(json("""{"task_id":"b1","shell_id":"b2"}""")))
    assertEquals("task_id", stopField("TaskStop"))
    assertEquals("shell_id", stopField("KillShell"))
    assertNull(stopField("Bash"))
  }
}
