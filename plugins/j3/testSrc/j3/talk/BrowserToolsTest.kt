package j3.talk

import j3.browser.PageSize
import j3.browser.SizeOwner
import j3.browser.SizePreset
import j3.browser.WebCommand
import j3.browser.WebReply
import j3.permissions.PermissionMode
import j3.review.ReviewOf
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
  fun `all eleven tools have closed schemas and produce typed commands`() {
    assertEquals(11, browserSchemas.size)
    for (schema in browserSchemas) {
      val name = schema.getValue("name").jsonPrimitive.content
      val input = schema.getValue("inputSchema").jsonObject
      assertFalse(input.getValue("additionalProperties").jsonPrimitive.boolean)
      val required = input.getValue("required").jsonArray.map { it.jsonPrimitive.content }.toSet()
      if (name == "browser_resize") {
        assertEquals(setOf("tab"), required)
        assertTrue(schema.getValue("description").jsonPrimitive.content.contains("never resize the window"))
      }
      else {
        assertEquals(input.getValue("properties").jsonObject.keys, required)
      }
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
    assertEquals(WebCommand.Resize(PageSize(390, 844, SizePreset.PHONE, SizeOwner.AGENT)), request("resize", """{"tab":"$tab","preset":"phone"}""")?.command)
    assertEquals(WebCommand.Resize(PageSize(768, 1024, SizePreset.TABLET, SizeOwner.AGENT)), request("resize", """{"tab":"$tab","preset":"tablet"}""")?.command)
    assertEquals(WebCommand.Resize(PageSize(1280, 800, SizePreset.DESKTOP, SizeOwner.AGENT)), request("resize", """{"tab":"$tab","preset":"desktop"}""")?.command)
    assertEquals(WebCommand.Resize(PageSize(412, 915, null, SizeOwner.AGENT)), request("resize", """{"tab":"$tab","width":412,"height":915}""")?.command)
    assertEquals(WebCommand.Resize(null), request("resize", """{"tab":"$tab","reset":true}""")?.command)
    // Out of range reports a clear message to the agent.
    val outOfRange = request("resize", """{"tab":"$tab","width":100,"height":800}""")!!
    assertNull(outOfRange.command)
    assertTrue(outOfRange.error!!.contains("240") && outOfRange.error.contains("3840"))
    // Mixed or incomplete resize arguments are rejected.
    assertNull(request("resize", """{"tab":"$tab"}"""))
    assertNull(request("resize", """{"tab":"$tab","preset":"phone","reset":true}"""))
    assertNull(request("resize", """{"tab":"$tab","width":400}"""))
    assertNull(request("resize", """{"tab":"$tab","reset":false}"""))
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
                browserCall = { caller, operation, tabId, command, valid, _ ->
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

  private class Acts(val store: ThreadStore) {
    val thread = store.create("/p", "replay", null, "A")
    var address = "https://example.test/page"
    var preview = false
    var calls = 0
    val asked = mutableListOf<Pair<String, Boolean>>()
    var answer: suspend () -> Boolean = { true }
    var before: () -> Unit = {}
  }

  private fun acts(limitMs: Long = 30_000L, block: Acts.(TalkService, CallGate) -> Unit) = withHome(home.toString()) {
    val f = Acts(ThreadStore())
    val id = f.thread.id
    f.store.update(id) { it.copy(state = ThreadState.WORKING, turnStartedAt = 100L) }
    TalkService(f.store, home, agentName = { "Replay" }, deliverer = { _, _, _, _, _ -> error("message") }, levels = { Level.OFF },
                browserEnabled = { true }, browserTurn = { 1L }, browserLimitMs = limitMs,
                browserConfirm = { thread, site, private ->
                  assertEquals(id, thread)
                  f.asked += site to private
                  f.answer()
                },
                browserCall = call@{ _, operation, _, command, valid, gate ->
                  f.before()
                  if (!valid()) return@call WebReply("stale", error = true)
                  val target = (command as? WebCommand.Navigate)?.url ?: f.address
                  val acting = operation !in setOf("list", "read", "screenshot", "diagnostics")
                  if (acting && !gate.allows(target, f.preview)) return@call WebReply("site", error = true)
                  f.calls++
                  WebReply("done $operation")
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

  private fun Acts.call(talk: TalkService, gate: CallGate, operation: String, args: String = """{"tab":"$tab"}"""): String {
    val line = """{"id":1,"method":"tools/call","params":{"name":"browser_$operation","arguments":$args}}"""
    return answerLine(line, thread.id, talk, gate)!!
  }

  private val actions = listOf(
    "open" to """{"url":"$url"}""", "navigate" to """{"tab":"$tab","url":"$url"}""", "click" to """{"tab":"$tab","ref":"$ref"}""",
    "type" to """{"tab":"$tab","text":"x"}""", "press" to """{"tab":"$tab","key":"Enter"}""", "scroll" to """{"tab":"$tab","down":10}""",
  )

  @Test
  fun `Plan and review threads can only read a page`() {
    val changes = listOf<ThreadStore.(String) -> Unit>(
      { id -> update(id) { it.copy(permissionMode = PermissionMode.PLAN) } },
      { id -> update(id) { it.copy(permissionMode = PermissionMode.FULL_ACCESS, reviewOf = ReviewOf("x", "Fix", "")) } },
    )
    for (change in changes) acts { talk, gate ->
      change.invoke(store, thread.id)
      for (read in listOf("read", "screenshot", "diagnostics")) assertTrue("done $read" in call(talk, gate, read), read)
      assertTrue("done list" in call(talk, gate, "list", "{}"))
      for ((operation, args) in actions) {
        val reply = call(talk, gate, operation, args)
        // A review is refused before the browser is asked, by the rule for all of j3's tools.
        assertTrue((if (store.get(thread.id)!!.isReview) REFUSED_IN_REVIEW else BROWSER_READ_ONLY) in reply, reply)
      }
      assertEquals(4, calls)
      assertTrue(asked.isEmpty())
    }
  }

  @Test
  fun `a change to Plan during a call refuses the action`() = acts { talk, gate ->
    store.update(thread.id) { it.copy(permissionMode = PermissionMode.AUTO_ACCEPT_EDITS) }
    before = { store.update(thread.id) { it.copy(permissionMode = PermissionMode.PLAN) } }
    assertTrue(BROWSER_REFUSED in call(talk, gate, "click", actions[2].second))
    assertEquals(0, calls)
  }

  @Test
  fun `Supervised asks once per site in a thread`() = acts { talk, gate ->
    assertTrue("done click" in call(talk, gate, "click", actions[2].second))
    assertTrue("done type" in call(talk, gate, "type", actions[3].second))
    assertEquals(listOf("https://example.test" to false), asked)
    address = "https://other.test/x"
    answer = { false }
    assertTrue(BROWSER_SITE_DENIED in call(talk, gate, "press", actions[4].second))
    assertEquals(2, asked.size)
    answer = { true }
    assertTrue("done scroll" in call(talk, gate, "scroll", actions[5].second))
    assertEquals(3, asked.size)
    assertTrue("done read" in call(talk, gate, "read"))
    assertEquals(3, asked.size)
  }

  @Test
  fun `other modes ask only for private addresses that the user did not open as a preview`() = acts { talk, gate ->
    store.update(thread.id) { it.copy(permissionMode = PermissionMode.FULL_ACCESS) }
    assertTrue("done click" in call(talk, gate, "click", actions[2].second))
    assertTrue(asked.isEmpty())
    address = "http://localhost:3000/"
    preview = true
    assertTrue("done click" in call(talk, gate, "click", actions[2].second))
    assertTrue(asked.isEmpty())
    preview = false
    answer = { false }
    assertTrue(BROWSER_SITE_DENIED in call(talk, gate, "click", actions[2].second))
    assertEquals(listOf("http://localhost:3000" to true), asked)
    // Typed by the user in a tab of the thread, and where a page went by itself.
    address = "http://192.168.1.1/"
    preview = true
    assertTrue("done click" in call(talk, gate, "click", actions[2].second))
    assertEquals(1, asked.size)
    preview = false
    assertTrue(BROWSER_SITE_DENIED in call(talk, gate, "click", actions[2].second))
    assertEquals("http://192.168.1.1" to true, asked.last())
    assertTrue(BROWSER_SITE_DENIED in call(talk, gate, "open", """{"url":"http://169.254.169.254/latest"}"""))
    assertEquals("http://169.254.169.254" to true, asked.last())
  }

  @Test
  fun `Supervised asks once for a private address that the user typed`() = acts { talk, gate ->
    address = "http://192.168.1.1/"
    preview = true
    repeat(2) { assertTrue("done click" in call(talk, gate, "click", actions[2].second)) }
    assertEquals(listOf("http://192.168.1.1" to false), asked)
  }

  @Test
  fun `an ask without an answer is refused when the call time ends`() = acts(limitMs = 300L) { talk, gate ->
    answer = { kotlinx.coroutines.awaitCancellation() }
    val started = System.nanoTime()
    assertTrue(BROWSER_REFUSED in call(talk, gate, "click", actions[2].second))
    assertTrue(System.nanoTime() - started < 10_000_000_000L)
    assertEquals(0, calls)
    answer = { true }
    assertTrue("done click" in call(talk, gate, "click", actions[2].second))
  }

  @Test
  fun `the engine loads a private address only after the user allowed it`() = acts { talk, gate ->
    store.update(thread.id) { it.copy(permissionMode = PermissionMode.AUTO) }
    assertTrue(talk.browserMayLoad(thread.id, "https://example.test/", userPreview = false))
    assertFalse(talk.browserMayLoad(thread.id, "http://169.254.169.254/latest", userPreview = false))
    assertTrue(talk.browserMayLoad(thread.id, "http://localhost:3000/", userPreview = true))
    assertTrue(talk.browserMayLoad(thread.id, "http://192.168.1.1/", userPreview = true))
    assertFalse(talk.browserMayLoad(thread.id, "http://192.168.1.1/", userPreview = false))
    assertTrue("done open" in call(talk, gate, "open", """{"url":"http://192.168.1.1/a"}"""))
    assertTrue(talk.browserMayLoad(thread.id, "http://192.168.1.1/b", userPreview = false))
    assertFalse(talk.browserMayLoad("other", "http://192.168.1.1/b", userPreview = false))
  }

  /** The user changes the agent of the thread, and changes it back with [back]. */
  private fun Acts.changeAgent(talk: TalkService, back: Boolean = false) {
    store.update(thread.id) { it.copy(segment = it.segment + 1, agentId = if (back) "replay" else "codex") }
    talk.agentChanged(thread.id)
  }

  @Test
  fun `a site and a private address that the user allowed for one agent are asked again for the next one, and after a return`() = acts { talk, gate ->
    assertTrue("done click" in call(talk, gate, "click", actions[2].second))
    assertTrue("done open" in call(talk, gate, "open", """{"url":"http://192.168.1.1/a"}"""))
    assertEquals(2, asked.size)
    // A reconnect of the same agent keeps them, as today.
    store.update(thread.id) { it.copy(sessionId = "another") }
    assertTrue("done click" in call(talk, gate, "click", actions[2].second))
    assertEquals(2, asked.size)
    for (back in listOf(false, true)) {
      changeAgent(talk, back)
      asked.clear()
      assertFalse(talk.browserMayLoad(thread.id, "http://192.168.1.1/b", userPreview = false))
      answer = { false }
      assertTrue(BROWSER_SITE_DENIED in call(talk, gate, "click", actions[2].second))
      assertTrue(BROWSER_SITE_DENIED in call(talk, gate, "open", """{"url":"http://192.168.1.1/a"}"""))
      assertEquals(listOf("https://example.test" to false, "http://192.168.1.1" to true), asked)
    }
    // A page that the user took over goes on with what was allowed for it. That is no permission for the agent.
    assertTrue(talk.browserMayLoad(thread.id, "http://192.168.1.1/b", userPreview = false, segment = 0))
  }

  @Test
  fun `an answer that comes after the change of agent allows nothing for the new one`() = acts { talk, gate ->
    answer = { changeAgent(talk); true }
    val reply = call(talk, gate, "click", actions[2].second)
    assertTrue(BROWSER_REFUSED in reply || BROWSER_SITE_DENIED in reply, reply)
    assertEquals(0, calls)
    asked.clear()
    answer = { false }
    assertTrue(BROWSER_SITE_DENIED in call(talk, gate, "click", actions[2].second))
    assertEquals(1, asked.size)
  }

  @Test
  fun `an action that began for the agent before does nothing after the change`() = acts { talk, gate ->
    store.update(thread.id) { it.copy(permissionMode = PermissionMode.AUTO) }
    before = { changeAgent(talk) }
    assertTrue(BROWSER_REFUSED in call(talk, gate, "click", actions[2].second))
    assertEquals(0, calls)
  }

  @Test
  fun `a local preview that the user opened needs no new question after the change`() = acts { talk, gate ->
    store.update(thread.id) { it.copy(permissionMode = PermissionMode.AUTO) }
    address = "http://localhost:3000/"
    preview = true
    changeAgent(talk)
    assertTrue("done click" in call(talk, gate, "click", actions[2].second))
    assertTrue(asked.isEmpty())
  }

  private val shop = "http://localhost:3000/"

  private fun Acts.resume(talk: TalkService, give: () -> Boolean = { true }) = kotlinx.coroutines.runBlocking { talk.allowAtResume(thread.id, shop, store.get(thread.id)!!.segment, give) }

  @Test
  fun `Resume asks without a running turn, and a yes is not asked again by the agent`() = acts { talk, gate ->
    store.update(thread.id) { it.copy(state = ThreadState.IDLE, turnStartedAt = null, permissionMode = PermissionMode.AUTO) }
    assertEquals(AtResume.GIVEN, resume(talk))
    assertEquals(listOf("http://localhost:3000" to true), asked)
    assertEquals(AtResume.GIVEN, resume(talk))
    store.update(thread.id) { it.copy(state = ThreadState.WORKING, turnStartedAt = 100L) }
    address = shop
    assertTrue("done click" in call(talk, gate, "click", actions[2].second))
    assertEquals(1, asked.size)
  }

  @Test
  fun `a no at Resume keeps nothing, nor does a yes that gives nothing`() = acts { talk, _ ->
    answer = { false }
    assertEquals(AtResume.DENIED, resume(talk) { error("nothing is given") })
    assertFalse(talk.browserMayLoad(thread.id, shop, userPreview = false))
    answer = { true }
    assertEquals(AtResume.CHANGED, resume(talk) { false })
    assertFalse(talk.browserMayLoad(thread.id, shop, userPreview = false))
    assertEquals(2, asked.size)
  }

  @Test
  fun `a yes at Resume after another agent or another program took the thread keeps nothing`() = acts { talk, _ ->
    answer = { changeAgent(talk); true }
    assertEquals(AtResume.CHANGED, resume(talk) { error("nothing is given") })
    assertFalse(talk.browserMayLoad(thread.id, shop, userPreview = false))
    assertFalse(talk.browserMayLoad(thread.id, shop, userPreview = false, segment = 0))
    answer = { talk.programChanged(thread.id); true }
    assertEquals(AtResume.CHANGED, resume(talk) { error("nothing is given") })
    assertFalse(talk.browserMayLoad(thread.id, shop, userPreview = false))
    answer = { true }
    assertEquals(AtResume.GIVEN, resume(talk))
    changeAgent(talk)
    assertFalse(talk.browserMayLoad(thread.id, shop, userPreview = false), "what the agent before got")
  }

  @Test
  fun `a mode change closes an open ask`() = acts { talk, gate ->
    var cancelled = false
    answer = {
      store.update(thread.id) { it.copy(permissionMode = PermissionMode.PLAN) }
      try { kotlinx.coroutines.awaitCancellation() }
      finally { cancelled = true }
    }
    val started = System.nanoTime()
    assertTrue(BROWSER_REFUSED in call(talk, gate, "click", actions[2].second))
    assertTrue(cancelled)
    assertTrue(System.nanoTime() - started < 10_000_000_000L)
    assertEquals(0, calls)
  }
}
