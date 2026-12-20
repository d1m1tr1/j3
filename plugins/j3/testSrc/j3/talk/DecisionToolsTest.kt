package j3.talk

import j3.threads.TranscriptItem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class DecisionToolsTest {
  private val items = listOf(TranscriptItem.UserMessage("u", "Pick a layout"))

  private fun ask(vararg options: String) = decisionRequest(
    Json.parseToJsonElement("""{"question":"Which way?","options":[${options.joinToString(",") { "\"$it\"" }}]}""").jsonObject,
    items, 1L, { it },
  )

  @Test
  fun `options that read as an approval are refused`() {
    for (option in listOf("Allow once", "Allow", "allow always", "Always allow", "Deny", "Don't allow", "Do not allow", "Approve",
                          "Approve and run", "Reject", "Grant access", "Yes, allow", "Permit", "Authorize", "Send once", "Don’t allow",
                          "Always deny", "Never allow", "Okay, approve", "Run", "Skip.")) {
      assertNull(ask(option, "Something else"), option)
      assertNull(ask("Something else", option), option)
    }
  }

  @Test
  fun `ordinary choices still work, also with the words inside a sentence`() {
    assertEquals(listOf("Use a grid", "Use flex", "Keep the allowlist as is"), ask("Use a grid", "Use flex", "Keep the allowlist as is")!!.options)
    assertNotNull(decisionRequest(Json.parseToJsonElement("""{"question":"Allow tabs in names?"}""").jsonObject, items, 1L, { it }))
  }
}
