package j3.ui.web

import com.intellij.openapi.util.Disposer
import j3.browser.WebCommand
import j3.talk.BrowserGate
import j3.talk.Level
import j3.talk.TalkService
import j3.threads.ThreadStore
import j3.withHome
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID
import kotlin.coroutines.EmptyCoroutineContext

/** A tab that the user and the agent share (#94), with an engine that only tells what the real one tells. */
class LiveTabTest {
  @TempDir lateinit var home: Path
  private val shop = "http://localhost:5173/"
  private val orders = "http://localhost:3000/"
  private val engine = TestEngine(live = true)
  private val open = mutableListOf<LiveTab>()
  private val page: TestPage get() = engine.pages.last()

  private class Tabs(val store: ThreadStore, val thread: String, val talk: TalkService) {
    val asked = mutableListOf<String>()
    var answer: suspend () -> Boolean = { true }
    val opened = mutableListOf<NewTab>()
  }

  private fun tabs(test: suspend Tabs.() -> Unit) = withHome(home.toString()) {
    val store = ThreadStore()
    val thread = store.create("/p", "replay", null, "A").id
    lateinit var tabs: Tabs
    TalkService(store, home, agentName = { "Replay" }, deliverer = { _, _, _, _, _ -> error("message") }, levels = { Level.OFF },
                browserEnabled = { true }, browserTurn = { 1L },
                browserConfirm = { _, site, private -> tabs.asked += if (private) site else "public $site"; tabs.answer() }).use { talk ->
      tabs = Tabs(store, thread, talk)
      runBlocking { tabs.test() }
    }
  }

  private fun Tabs.tab(agentCreated: Boolean = true, control: BrowserControl = BrowserControl.NONE, address: String = "https://tern.example/"): LiveTab {
    val host = TabHost(talk = { talk }, open = { opened += it; true }, ui = { EmptyCoroutineContext })
    val tab = createBrowserView(testProject(), thread, UUID.randomUUID().toString(), "", agentCreated, takenOver = control == BrowserControl.USER,
                                engine = engine, segment = store.get(thread)!!.segment, segmentNow = { store.get(thread)!!.segment }, host = host).also(open::add)
    page.arrives(address)
    if (control == BrowserControl.AGENT) runBlocking { assertFalse(tab.acts(WebCommand.Click("x")).error) }
    return tab
  }

  private suspend fun LiveTab.acts(command: WebCommand, gate: BrowserGate = BrowserGate { address, mine -> mine || !privateAddress(address) }) = act(owner, command, gate) { true }

  @AfterEach
  fun close() = open.forEach { if (it.isLive) Disposer.dispose(it) }

  @Test
  fun `Enter changes no control, and the page of the engine stays the same one`() = tabs {
    for (control in BrowserControl.entries) for (agentCreated in listOf(true, false)) {
      val tab = tab(agentCreated, control)
      val before = engine.pages.size
      tab.navigate(shop)
      assertEquals(control, tab.state.value.control)
      page.arrives(shop)
      assertEquals(control, tab.state.value.control)
      assertEquals(before, engine.pages.size)
      assertEquals(listOf(shop), page.went)
      assertTrue(tab.isPreview(shop))
    }
  }

  @Test
  fun `in a tab of the agent only the typed address passes until it is there, then its origin does`() = tabs {
    for (control in BrowserControl.entries) {
      val tab = tab(control = control)
      assertFalse(tab.allowsAddress(shop, navigation = true, mainPage = true, get = true), "nobody typed it")
      tab.navigate(shop)
      assertTrue(tab.allowsAddress(shop, navigation = true, mainPage = true, get = true))
      assertFalse(tab.allowsAddress(shop, navigation = true, mainPage = false, get = true), "a frame of the old page")
      assertFalse(tab.allowsAddress(shop, navigation = false, mainPage = false, get = true), "a request of its script")
      assertFalse(tab.allowsAddress(shop, navigation = true, mainPage = true, get = false), "a form of it")
      assertFalse(tab.allowsAddress(shop + "admin", navigation = true, mainPage = true, get = true))
      page.arrives(shop, whole = false)
      assertTrue(tab.allowsAddress(shop + "app.js", navigation = false, mainPage = false, get = true))
      assertTrue(tab.allowsAddress(shop + "admin", navigation = true, mainPage = true, get = true))
      assertTrue(tab.allowsAddress(orders + "api", navigation = false, mainPage = false, get = true), "as a private page that was allowed today")
      assertFalse(tab.allowsAddress(orders, navigation = true, mainPage = true, get = true), "a link to another private address")
      // Another tab of the thread would count for this address too.
      Disposer.dispose(tab)
    }
  }

  @Test
  fun `the server of the typed address leads on within its origin, and not to another one`() = tabs {
    val tab = tab()
    tab.navigate(shop)
    assertFalse(tab.allowsRedirect("https://tern.example/x", shop + "login", navigation = true, mainPage = true, get = true), "another server leads there")
    assertFalse(tab.allowsRedirect(shop, shop + "login", navigation = true, mainPage = false, get = true))
    assertFalse(tab.allowsRedirect(shop, orders, navigation = true, mainPage = true, get = true))
    assertFalse(tab.allowsAddress(shop + "login", navigation = true, mainPage = true, get = true))
    assertTrue(tab.allowsRedirect(shop, shop + "login", navigation = true, mainPage = true, get = true))
    assertTrue(tab.allowsAddress(shop + "login", navigation = true, mainPage = true, get = true))
    assertTrue(tab.allowsRedirect(shop + "login", "https://sign.example/", navigation = true, mainPage = true, get = true), "a public one, as today")
    page.arrives(shop + "login")
    assertTrue(tab.isPreview(shop))
  }

  @Test
  fun `nothing is on its way after arrival, Stop, a failure or a redirect away`() = tabs {
    val ends = mapOf<String, (LiveTab) -> Unit>(
      "arrival elsewhere" to { page.arrives("https://other.example/") },
      "Stop" to { it.stop() },
      "a failure" to { it.loadFailed(shop) },
      "a certificate" to { it.certificateProblem(shop) },
      "a cancelled load" to { page.tells(loading = false) },
      "a refusal" to { it.blocked("no", shop) },
    )
    for ((name, end) in ends) {
      val tab = tab()
      tab.navigate(shop)
      assertTrue(tab.state.value.moving, name)
      end(tab)
      assertFalse(tab.state.value.moving, name)
      if (name != "a failure" && name != "a certificate") assertFalse(tab.allowsAddress(shop, navigation = true, mainPage = true, get = true), name)
    }
  }

  @Test
  fun `a late event of the page before and a move of the old page do not end moving`() = tabs {
    val tab = tab()
    val old = page.document
    tab.navigate(shop)
    page.tells(loading = false, document = old)
    assertTrue(tab.state.value.moving)
    page.changes("https://tern.example/#x")
    tab.blocked("Only HTTP and HTTPS links can open a new tab.")
    tab.blocked("This address cannot open in the browser.", orders)
    assertTrue(tab.state.value.moving)
    page.arrives(shop, whole = false)
    assertFalse(tab.state.value.moving, "the page is there, its pictures are not")
    // A link of the page, and a reload.
    page.begins()
    assertTrue(tab.state.value.moving)
    page.arrives(shop + "a")
    assertFalse(tab.state.value.moving)
    tab.reload()
    assertTrue(tab.state.value.moving)
    page.arrives(shop + "a")
    assertFalse(tab.state.value.moving)
  }

  @Test
  fun `the agent's queued click is refused after the user went, and it acts after a new read`() = tabs {
    val tab = tab(control = BrowserControl.AGENT)
    page.done.clear()
    // The user goes while the agent is asked for its right to the page before.
    val queued = tab.acts(WebCommand.Click("old"), BrowserGate { _, _ -> tab.navigate(shop); true })
    assertTrue(queued.error)
    page.arrives(shop)
    assertTrue(page.done.isEmpty())
    assertFalse(tab.acts(WebCommand.Read).error)
    assertFalse(tab.acts(WebCommand.Click("new")).error)
    assertEquals(BrowserControl.AGENT, tab.state.value.control)
  }

  @Test
  fun `the last one wins, and only what the user asked for and got counts`() = tabs {
    val tab = tab(control = BrowserControl.AGENT)
    tab.navigate(shop)
    assertFalse(tab.acts(WebCommand.Navigate("https://other.example/")).error)
    assertEquals(listOf(shop, "https://other.example/"), page.went)
    assertFalse(tab.allowsAddress(shop, navigation = true, mainPage = true, get = true), "it is not on its way any more")
    page.arrives("https://other.example/")
    page.arrives(shop)
    assertFalse(tab.isPreview(shop), "a page went there later")
    // The user right after the agent.
    assertFalse(tab.acts(WebCommand.Navigate("https://other.example/b")).error)
    tab.navigate(shop)
    page.arrives(shop)
    assertTrue(tab.isPreview(shop))
  }
}
