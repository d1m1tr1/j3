package j3.code

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class JsonTest {
  @Test
  fun `an object of JSON as maps and lists`() {
    val found = jsonObject("""{"a": {"b\\": ["x", 1, true, null, "\u0041\n"]}, "n": -1.5e2, "e": {}, "l": []} """)
    assertEquals(mapOf("a" to mapOf("b\\" to listOf("x", 1.0, true, null, "A\n")), "n" to -150.0, "e" to emptyMap<String, Any?>(), "l" to emptyList<Any?>()), found)
    assertEquals(listOf("x", "A\n"), jsonStrings(jsonMap(found, "a")["b\\"]))
    assertEquals(listOf("one"), jsonStrings("one"))
    assertEquals(emptyMap<String, Any?>(), jsonMap(found, "n"))
  }

  @Test
  fun `what is not an object of JSON is none, however it is broken`() {
    for (text in listOf("", "[1]", "{", "{\"a\"", "{\"a\":", "{\"a\":1,", "{\"a\":1}}", "{\"a\":\"x", "{\"a\":\"\\u12\"}", "{a:1}", "{\"a\":tru}", "nul", "{\"a\":-}", "{\"a\":\"s\\qrc\"}", "{\"a\":\"line\nbreak\"}")) {
      assertNull(jsonObject(text), text)
    }
    assertNull(jsonObject("[".repeat(100_000)))
    assertNull(jsonObject("{\"a\":".repeat(100_000)))
  }
}
