package j3.browser

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BrowserDiagnosticsTest {
  private val log = BrowserDiagnostics()
  private fun report() = Json.parseToJsonElement(checkNotNull(log.snapshot(log.generation, 1024, 664))).jsonObject

  @Test
  fun missingSharedStylesheetAndScriptErrorsAreGroupedWithoutRawData() {
    repeat(2) {
      log.resource(0, "https://alice:pass@site.example/shared/missing.css?token=secret#private", 404, "http")
      log.console(0, "Uncaught TypeError: private Cookie: token=secret")
    }
    log.resource(0, "https://site.example/loaded.js", 200, "http")
    val result = report()
    val style = result.getValue("resources").jsonArray.single().jsonObject
    assertEquals("/shared/missing.css", style.getValue("path").jsonPrimitive.content)
    assertEquals(404, style.getValue("status").jsonPrimitive.int)
    assertEquals(2, style.getValue("count").jsonPrimitive.int)
    val error = result.getValue("console").jsonArray.single().jsonObject
    assertEquals("type_error", error.getValue("category").jsonPrimitive.content)
    assertEquals(2, error.getValue("count").jsonPrimitive.int)
    assertEquals(1024, result.getValue("viewport").jsonObject.getValue("width").jsonPrimitive.int)
    for (word in listOf("private", "alice", "pass", "site.example", "token", "secret", "Cookie")) assertFalse(word in result.toString())
  }

  @Test
  fun dynamicRoutesEncodedPathsAndNonWebPayloadsStayPrivate() {
    for (path in listOf("https://host/api/person/alice", "https://host/private/key%40alice.css", "data:text/plain,alice",
                        "https://host/auth/alice-token.js", "file:///Users/alice/page.css", "https://host/" + "a".repeat(40) + ".js")) {
      log.resource(0, path, null, "network")
    }
    log.resource(0, "https://host/alice.css", 400, "untrusted")
    log.console(0, "arbitrary text alice")
    val result = report().toString()
    for (word in listOf("alice", "private", "token", "host", "%40", "aaaa", "arbitrary", "untrusted")) assertFalse(word in result)
  }

  @Test
  fun navigationRejectsAnInFlightSnapshotAndLateCallbacks() {
    val old = log.generation
    log.console(old, "TypeError")
    log.reset()
    log.resource(old, "https://host/old.css", 404, "http")
    log.console(old, "TypeError")
    assertNull(log.snapshot(old, 1200, 800))
    assertTrue(report().getValue("resources").jsonArray.isEmpty())
    assertTrue(report().getValue("console").jsonArray.isEmpty())
  }

  @Test
  fun takeoverDropsOldAndManualDataEvenAfterResume() {
    log.resource(0, "https://host/old.css", 500, "http")
    log.setEnabled(false)
    val manual = log.generation
    log.console(manual, "TypeError")
    assertNull(log.snapshot(manual, 1200, 800))
    log.reset()
    assertNull(log.snapshot(log.generation, 1200, 800))
    log.setEnabled(true)
    log.resource(manual, "https://host/hidden.css", 403, "http")
    assertTrue(report().getValue("resources").jsonArray.isEmpty())
    assertTrue(report().getValue("console").jsonArray.isEmpty())
    log.console(log.generation, "ReferenceError")
    assertTrue("reference_error" in report().toString())
  }

  @Test
  fun boundFailuresAndKeepTabsIndependent() {
    repeat(100) { log.resource(0, "https://host/assets/test$it.css", 404, "http") }
    val result = report()
    assertEquals(40, result.getValue("resources").jsonArray.size)
    assertTrue(result.getValue("partial").jsonPrimitive.boolean)
    assertTrue(result.toString().length < 32768)
    assertFalse("test0.css" in BrowserDiagnostics().snapshot(0, 1024, 664).orEmpty())
    assertNull(log.snapshot(0, 0, 800))
  }
}
