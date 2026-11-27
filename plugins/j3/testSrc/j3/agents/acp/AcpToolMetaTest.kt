package j3.agents.acp

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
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
}
