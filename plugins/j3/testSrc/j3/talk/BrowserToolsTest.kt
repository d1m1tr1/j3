package j3.talk

import j3.browser.WebCommand
import j3.browser.WebReply
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.withHome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

@OptIn(ExperimentalPathApi::class)
class BrowserToolsTest {
  private val home = Files.createTempDirectory(Path.of("/tmp"), "j3b")
  private val tab = "ffeeaabb-1243-4556-8abc-0123456789ab"
  private val url = "https://example.test/a"
  private val ref = "abc123de-123-42"
  private val png = Base64.getDecoder().decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=",
  )

  @AfterEach
  fun after() = home.deleteRecursively()

  private fun request(operation: String, arguments: String) =
    browserRequest("browser_$operation", Json.parseToJsonElement(arguments).jsonObject)

  @Test
  fun `all ten tools have closed schemas and produce typed commands`() {
    assertEquals(10, browserSchemas.size)
    for (schema in browserSchemas) {
      val input = schema.getValue("inputSchema").jsonObject
      assertFalse(input.getValue("additionalProperties").jsonPrimitive.boolean)
      val required = input.getValue("required").jsonArray.map { it.jsonPrimitive.content }.toSet()
      assertEquals(input.getValue("properties").jsonObject.keys, required)
    }
    assertEquals("list", request("list", "{}")?.operation)
    assertEquals(WebCommand.Navigate(url), request("open", """{"url":"$url"}""")?.command)
    assertEquals(WebCommand.Navigate(url), request("navigate", """{"tab":"$tab","url":"$url"}""")?.command)
    assertEquals(WebCommand.Diagnostics, request("diagnostics", """{"tab":"$tab"}""")?.command)
    assertEquals(WebCommand.Read, request("read", """{"tab":"$tab"}""")?.command)
    assertEquals(WebCommand.Screenshot, request("screenshot", """{"tab":"$tab"}""")?.command)
    assertEquals(WebCommand.Click(ref), request("click", """{"tab":"$tab","ref":"$ref"}""")?.command)
    assertEquals(WebCommand.Type("abc"), request("type", """{"tab":"$tab","text":"abc"}""")?.command)
    assertEquals(WebCommand.Press("Enter"), request("press", """{"tab":"$tab","key":"Enter"}""")?.command)
    assertEquals(WebCommand.Scroll(-4096), request("scroll", """{"tab":"$tab","down":-4096}""")?.command)
  }

  @Test
  fun `the agent cannot supply an owner a profile or code`() {
    for (args in listOf("{}", """{"tab":null}""", """{"tab":"invalid"}""", """{"tab":"$tab","thread":"other"}""",
                        """{"tab":"$tab","includeCookies":true}""", """{"tab":"$tab","script":"x"}""")) {
      assertNull(request("diagnostics", args), args)
    }
    assertNull(request("list", """{"thread":"other"}"""))
    assertNull(request("open", """{"url":"$url","private":false}"""))
    assertNull(request("read", """{"tab":"$tab","script":"x"}"""))
    assertNull(request("evaluate", """{"tab":"$tab"}"""))
    assertNull(request("click", """{"tab":"$tab","ref":"34"}"""))
    assertNull(request("read", """{"tab":42}"""))
    assertNull(request("read", """{"tab":"../x"}"""))
    assertNull(request("press", """{"tab":"$tab","key":"Meta"}"""))
    assertNull(request("type", """{"tab":"$tab","text":"${"a".repeat(8193)}"}"""))
    for (value in listOf("null", "false", "[]", "{}", "1.5", "4097", "-4097", "\"2\"")) {
      assertNull(request("scroll", """{"tab":"$tab","down":$value}"""))
    }
    for (bad in listOf("javascript:alert(1)", "file:///tmp/x", "https://x@example.test", "data:,x")) {
      assertNull(request("open", """{"url":"$bad"}"""))
    }
  }

  @Test
  fun `only a bounded screenshot produces MCP image content`() {
    val capture = request("screenshot", """{"tab":"$tab"}""")!!
    val image = browserResult(capture, WebReply("Page", png)).getValue("content").jsonArray[1].jsonObject
    assertEquals("image", image.getValue("type").jsonPrimitive.content)
    assertEquals("image/png", image.getValue("mimeType").jsonPrimitive.content)
    assertEquals(Base64.getEncoder().encodeToString(png), image.getValue("data").jsonPrimitive.content)
    for (data in listOf(ByteArray(12), png.copyOf(3_000_001))) {
      assertTrue(browserResult(capture, WebReply("Page", data)).getValue("isError").jsonPrimitive.boolean)
    }
    for (operation in listOf("read", "diagnostics")) {
      val read = request(operation, """{"tab":"$tab"}""")!!
      assertTrue(browserResult(read, WebReply("Page", png)).getValue("isError").jsonPrimitive.boolean)
    }
  }

  private class Fixture(val store: ThreadStore) {
    val thread = store.create("/p", "replay", null, "A")
    var enabled = true
    var turn: Long? = 1L
    var removed = emptySet<String>()
    var operation = "screenshot"
    var calls = 0
    var during: () -> Unit = {}
    var stale = false
  }

  private fun scenario(block: Fixture.(TalkService, CallGate) -> Unit) = withHome(home.toString()) {
    val f = Fixture(ThreadStore())
    val id = f.thread.id
    f.store.update(id) { it.copy(state = ThreadState.WORKING, turnStartedAt = 100L) }
    TalkService(f.store, home, agentName = { "Replay" }, deliverer = { _, _, _, _, _ -> error("message") }, levels = { Level.OFF },
                browserEnabled = { f.enabled }, browserTurn = { f.turn }, removed = { f.removed },
                browserCall = { caller, operation, tabId, command, valid ->
                  assertEquals(id, caller)
                  assertEquals(f.operation, operation)
                  assertEquals(tab, tabId)
                  assertEquals(if (operation == "diagnostics") WebCommand.Diagnostics else WebCommand.Screenshot, command)
                  assertTrue(valid())
                  f.calls++
                  f.during()
                  f.stale = !valid()
                  if (operation == "diagnostics") WebReply("Private diagnostics") else WebReply("Private page", png)
                }).use { talk ->
      val tools = requireNotNull(talk.toolsFor(f.thread))
      val gate = object : CallGate {
        override val generation = requireNotNull(talk.generationOf(id))
        override fun enter() = true
        override fun leave() {}
      }
      try { f.block(talk, gate) }
      finally { tools.release() }
    }
  }

  private fun Fixture.call(talk: TalkService, gate: CallGate, args: String = """{"tab":"$tab"}"""): JsonObject {
    val line = """{"id":1,"method":"tools/call","params":{"name":"browser_$operation","arguments":$args}}"""
    return Json.parseToJsonElement(answerLine(line, thread.id, talk, gate)!!).jsonObject
  }

  @Test
  fun `browser access is independent of messaging and needs a live socket and prompt`() = scenario { talk, gate ->
    val list = answerLine("""{"id":1,"method":"tools/list"}""", thread.id, talk, gate)!!
    val names = Json.parseToJsonElement(list).jsonObject.getValue("result").jsonObject.getValue("tools").jsonArray
    assertEquals(browserToolNames, names.map { it.jsonObject.getValue("name").jsonPrimitive.content }.toSet())
    assertTrue("image/png" in call(talk, gate).toString())
    assertTrue("Invalid params" in call(talk, gate, "[]").toString())
    assertTrue("Invalid browser arguments" in call(talk, gate, """{"tab":"$tab","thread":"other"}""").toString())
    assertTrue(BROWSER_REFUSED in call(talk, CallGate.OPEN).toString())
    turn = null
    assertTrue(BROWSER_REFUSED in call(talk, gate).toString())
    turn = 2
    enabled = false
    assertNull(talk.toolsFor(thread))
    assertTrue(BROWSER_REFUSED in call(talk, gate).toString())
    assertEquals(1, calls)
  }

  @Test
  fun diagnosticsUseTheAuthenticatedTabAndExpireWithTheSession() = scenario { talk, gate ->
    operation = "diagnostics"
    assertTrue("Private diagnostics" in call(talk, gate).toString())
    assertTrue("Invalid browser arguments" in call(talk, gate, """{"tab":"$tab","owner":"other"}""").toString())
    talk.toolsFor(thread)
    assertTrue(BROWSER_REFUSED in call(talk, gate).toString())
    assertEquals(1, calls)
  }

  @Test
  fun `revocation before output drops screenshots and diagnostics`() {
    val changes = listOf<Fixture.(TalkService) -> Unit>(
      { it.stopped(thread.id) },
      { turn = 2L },
      { enabled = false },
      { removed = setOf("/p") },
      {
        store.update(thread.id) { it.copy(state = ThreadState.SETTLED) }
        assertEquals(100L, store.setArchived(thread.id, archive = true, now = 100L)?.archivedAt)
      },
      { store.update(thread.id) { it.copy(turnStartedAt = null, state = ThreadState.IDLE) } },
      { store.delete(thread.id) },
      { it.toolsFor(thread) },
    )
    for (op in listOf("screenshot", "diagnostics")) {
      for ((index, change) in changes.withIndex()) scenario { talk, gate ->
        operation = op
        during = { change(talk) }
        val reply = call(talk, gate).toString()
        assertTrue(stale, "Revocation case ${index + 1} did not invalidate $op")
        assertTrue(BROWSER_REFUSED in reply)
        assertFalse("Private page" in reply || "image/png" in reply || "Private diagnostics" in reply)
      }
    }
  }
}
