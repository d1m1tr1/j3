package j3.talk

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TurnHunksTest {
  private fun page(before: String, after: String, offset: Int = 0): JsonObject = checkNotNull(turnHunks(before, after, offset) { it })

  private fun JsonObject.parts() = getValue("hunks").jsonArray.map { it.jsonObject }

  private fun JsonObject.text(side: String) = getValue(side).jsonArray.joinToString("") { it.jsonPrimitive.content }

  @Test
  fun rangesKeepLineEndingsAndCountFromOne() {
    val changes = page("a\nold\r\nb\nend", "a\nnew\nb\nend\n").parts()
    assertEquals(2, changes.size)
    assertEquals(JsonPrimitive(2), changes[0]["oldStart"])
    assertEquals(JsonPrimitive(4), changes[1]["newStart"])
    assertEquals("old\r\n", changes[0].text("removed"))
    assertEquals("new\n", changes[0].text("added"))
    assertEquals("end", changes[1].text("removed"))
    assertEquals("end\n", changes[1].text("added"))
    assertTrue(page("", "").parts().isEmpty())
    assertEquals("\n", page("\n", "").parts().single().text("removed"))
  }

  @Test
  fun resumeInsideBothSidesOfAReplacement() {
    val old = (1..135).joinToString("") { "old $it\n" }
    val new = (1..120).joinToString("") { "new $it\n" }
    val removed = StringBuilder()
    val added = StringBuilder()
    var offset = 0
    while (true) {
      val result = page(old, new, offset)
      for (part in result.parts()) {
        removed.append(part.text("removed"))
        added.append(part.text("added"))
      }
      val next = result["nextOffset"]?.jsonPrimitive?.int ?: break
      assertTrue(next in (offset + 1)..(offset + 80))
      offset = next
    }
    assertEquals(old, removed.toString())
    assertEquals(new, added.toString())
  }

  @Test
  fun maskCredentialsBeforePagingAndKeepTheEditWhenMaskedLinesMatch() {
    val old = "Bearer abc\n"
    val new = "Bearer def\n"
    val result = page(old, new)
    assertEquals(JsonPrimitive(true), result["redacted"])
    assertFalse("abc" in result.toString() || "def" in result.toString())
    val part = result.parts().single()
    assertEquals(part.text("added"), part.text("removed"))
    val text = "ok\n".repeat(80) + "Bearer\ncredential-value\nprivate-id"
    val tail = checkNotNull(turnHunks("", text, 80) { it.replace("private-id", "…") })
    assertFalse("credential-value" in tail.toString() || "private-id" in tail.toString())
    assertEquals(JsonPrimitive(true), tail["redacted"])
  }

  @Test
  fun capThePageAndOmitAnOversizedLine() {
    val text = "hidden ".repeat(50_000) + "\n" + ("ab ".repeat(300) + "\n").repeat(30)
    val result = page("", text)
    assertEquals(JsonPrimitive(true), result["redacted"])
    assertTrue(result.getValue("nextOffset").jsonPrimitive.int in 2..20)
    assertTrue(result.parts().single().text("added").length <= 12_000)
    assertFalse("hidden" in result.toString())
  }

  @Test
  fun rejectInvalidCursorsBinaryInputAndExcessiveLineCounts() {
    assertNull(turnHunks("a", "b", -1) { it })
    assertNull(turnHunks("a", "b", 2) { it })
    assertNull(turnHunks("", "", Int.MAX_VALUE) { it })
    assertNull(turnHunks("", "a\u0000b", 0) { it })
    assertNull(turnHunks("", "\n".repeat(50_001), 0) { it })
  }

  @Test
  fun keysAuthorizationAndTokenShapesAreMaskedLineByLine() {
    val before = "a\nb\n"
    val after = "a\nAPI_KEY=leak-one\nAuthorization: Basic leak-two\nx = \"backup_ghp_leakthree0123456789abcdefghij\"\nAKIALEAKFIVE01234567\nb\n"
    val result = page(before, after)
    assertFalse("leak" in result.toString() || "LEAK" in result.toString(), result.toString())
    assertTrue(result.getValue("redacted").jsonPrimitive.content.toBoolean())
    assertEquals(4, result.parts().single().getValue("added").jsonArray.size)
  }
}
