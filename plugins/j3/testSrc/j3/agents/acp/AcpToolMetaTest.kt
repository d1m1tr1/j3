package j3.agents.acp

import j3.threads.BackgroundStart
import j3.threads.TRIAL_OUTPUT
import j3.threads.TRIAL_PATH
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AcpToolMetaTest {
  private fun json(text: String) = Json.parseToJsonElement(text)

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

  @Test
  fun `a raw output longer than 4000 characters is not read, and the content text is`() {
    val long = JsonPrimitive(TRIAL_OUTPUT + " ".repeat(4_000))
    assertNull(backgroundStart(long, null))
    assertEquals(BackgroundStart("bii5195wh", TRIAL_PATH), backgroundStart(long, TRIAL_OUTPUT))
    // A number is no text.
    assertNull(backgroundStart(JsonPrimitive(7), null))
  }
}
