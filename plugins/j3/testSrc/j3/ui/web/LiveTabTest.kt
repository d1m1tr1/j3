package j3.ui.web

import com.intellij.openapi.util.Disposer
import j3.browser.WebCommand
import j3.browser.WebEdit
import j3.browser.WebSpot
import j3.talk.BrowserGate
import j3.talk.Level
import j3.talk.TalkService
import j3.threads.ThreadStore
import j3.withHome
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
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
    lateinit var scope: kotlinx.coroutines.CoroutineScope
    fun launch(start: CoroutineStart, block: suspend () -> Unit) = scope.launch(start = start) { block() }
    var answer: suspend () -> Boolean = { true }
    val opened = mutableListOf<NewTab>()
    val closed = mutableListOf<String>()
  }

  private fun tabs(test: suspend Tabs.() -> Unit) = withHome(home.toString()) {
    val store = ThreadStore()
    val thread = store.create("/p", "replay", null, "A").id
    lateinit var tabs: Tabs
    TalkService(store, home, agentName = { "Replay" }, deliverer = { _, _, _, _, _ -> error("message") }, levels = { Level.OFF },
                browserEnabled = { true }, browserTurn = { 1L },
                browserConfirm = { _, site, private -> tabs.asked += if (private) site else "public $site"; tabs.answer() }).use { talk ->
      tabs = Tabs(store, thread, talk)
      runBlocking { tabs.scope = this; tabs.test() }
    }
  }

  private fun Tabs.tab(agentCreated: Boolean = true, control: BrowserControl = BrowserControl.NONE, address: String = "https://tern.example/"): LiveTab {
    val host = TabHost(talk = { talk }, open = { opened += it; true }, ui = { EmptyCoroutineContext }, close = { closed += it },
                       turn = { store.get(thread)!!.turnStartedAt }, workDir = { home.toString() })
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

  private fun LiveTab.readable() = available(owner)
  private val changed = "The page changed. Press Resume again."

  @Test
  fun `Resume asks nothing for a page of the web, a typed address and an allowed one`() = tabs {
    val tab = tab(control = BrowserControl.USER)
    tab.resume()
    assertEquals(BrowserControl.NONE, tab.state.value.control)
    assertTrue(tab.readable())
    tab.takeOver()
    tab.navigate(shop)
    page.arrives(shop)
    tab.resume()
    assertTrue(tab.readable())
    // The server of a typed address that does not answer is still the user's.
    tab.takeOver()
    tab.navigate(orders)
    tab.loadFailed(orders)
    tab.resume()
    assertTrue(tab.readable())
    talk.allowBrowserSite(thread, "http://localhost:9000/")
    tab.takeOver()
    page.arrives("http://localhost:9000/x")
    tab.resume()
    assertTrue(tab.readable())
    assertTrue(asked.isEmpty())
  }

  @Test
  fun `Resume asks where a page went by itself, and the agent reads only after a yes`() = tabs {
    val tab = tab(agentCreated = false, control = BrowserControl.USER)
    page.arrives(orders)
    answer = {
      assertFalse(tab.readable())
      assertTrue(tab.acts(WebCommand.Read).error)
      false
    }
    tab.resume()
    assertEquals(listOf("http://localhost:3000"), asked)
    assertEquals(BrowserControl.USER, tab.state.value.control)
    assertFalse(tab.readable())
    assertEquals(null, tab.state.value.notice, "a no needs no words")
    answer = { true }
    tab.resume()
    assertTrue(tab.readable())
    assertFalse(tab.acts(WebCommand.Read).error)
    assertEquals(2, asked.size)
    // The yes is kept as each permission is.
    tab.takeOver()
    tab.resume()
    assertEquals(2, asked.size)
    // A page that did not load there: the agent would have the tab when it comes back.
    tab.takeOver()
    tab.loadFailed("http://localhost:9000/")
    answer = { false }
    tab.resume()
    assertEquals("http://localhost:9000", asked.last())
    assertFalse(tab.readable())
  }

  @Test
  fun `Resume asks for a typed address that the tab left and to which the page came back`() = tabs {
    val tab = tab(agentCreated = false, control = BrowserControl.USER)
    tab.navigate(shop)
    page.arrives(shop)
    page.arrives("https://other.example/")
    page.arrives(shop)
    tab.resume()
    assertEquals(listOf("http://localhost:5173"), asked)
  }

  @Test
  fun `Resume waits for the page that is on its way`() = tabs {
    val tab = tab(control = BrowserControl.USER)
    fun begin() = launch(start = CoroutineStart.UNDISPATCHED) { tab.resume() }
    tab.navigate(shop)
    var press = begin()
    assertFalse(tab.readable())
    page.arrives(shop)
    press.join()
    assertTrue(tab.readable())
    assertTrue(asked.isEmpty(), "it arrived where the user typed")
    tab.takeOver()
    tab.navigate("https://tern.example/away")
    press = begin()
    page.arrives(orders)
    press.join()
    assertEquals(listOf("http://localhost:3000"), asked, "the question names the place where it arrived")
    assertTrue(tab.readable())
  }

  @Test
  fun `when something changes while the question is open nothing is given, and the line says so`() = tabs {
    val changes = mapOf<String, suspend (LiveTab) -> Unit>(
      "another path" to { page.changes(orders + "b") },
      "a reload" to { page.arrives(orders) },
      "away and back" to { page.arrives("https://tern.example/"); page.arrives(orders) },
      "on its way" to { page.begins() },
      "the control" to { it.takeOver() },
      "another agent" to { store.update(thread) { t -> t.copy(segment = t.segment + 1) }; talk.agentChanged(thread) },
      "another program" to { talk.programChanged(thread) },
    )
    for ((name, change) in changes) {
      val tab = tab(agentCreated = false, control = BrowserControl.USER, address = orders)
      asked.clear()
      answer = { change(tab); true }
      tab.resume()
      assertEquals(1, asked.size, name)
      assertFalse(tab.readable(), name)
      assertEquals(BrowserControl.USER, tab.state.value.control, name)
      assertEquals(changed, tab.state.value.notice, name)
      assertFalse(talk.browserMayLoad(thread, orders, userPreview = false), name)
      page.arrives(orders)
      answer = { true }
      tab.resume()
      assertEquals(2, asked.size, name)
      assertTrue(tab.readable(), name)
      assertEquals(null, tab.state.value.notice, "$name: the line goes with the next press")
      talk.programChanged(thread)
      Disposer.dispose(tab)
    }
  }

  @Test
  fun `a closed tab gives nothing, and a second press while the question is open asks nothing`() = tabs {
    val tab = tab(agentCreated = false, control = BrowserControl.USER, address = orders)
    answer = {
      tab.resume()
      Disposer.dispose(tab)
      true
    }
    tab.resume()
    assertEquals(1, asked.size)
    assertFalse(tab.readable())
    assertFalse(talk.browserMayLoad(thread, orders, userPreview = false))
  }

  private fun Tabs.fileTab(control: BrowserControl): LiveTab {
    val file = java.nio.file.Files.writeString(home.resolve("cart.html"), "<p>x")
    val local = checkNotNull(LocalHtml.from(file, home.toString()))
    val host = TabHost(talk = { talk }, open = { opened += it; true }, ui = { EmptyCoroutineContext })
    return createBrowserView(testProject(), thread, UUID.randomUUID().toString(), local.url, false, local, takenOver = control == BrowserControl.USER,
                             engine = engine, segment = 0, segmentNow = { 0 }, host = host).also(open::add).also { page.arrives(local.url) }
  }

  @Test
  fun `a new address over a page from a file opens beside it as a user-only tab with offered true`() = tabs {
    for (control in listOf(BrowserControl.NONE, BrowserControl.USER)) {
      val tab = fileTab(control)
      val file = page
      opened.clear()
      tab.navigate(shop)
      assertEquals(listOf(NewTab(shop, agentCreated = false, takenOver = true, segment = 0, offered = true, userOnly = true)), opened)
      assertEquals(1, file.went.size, "the first keeps its file")
      assertFalse(tab.state.value.moving)
      assertEquals(control, tab.state.value.control)
      tab.navigate("nothing")
      assertEquals(1, opened.size)
      Disposer.dispose(tab)
    }
    // What the new one is made with: the address counts as typed.
    val beside = createBrowserView(testProject(), thread, UUID.randomUUID().toString(), shop, false, takenOver = true, offered = browserOrigin(shop), engine = engine,
                                   segment = 0, segmentNow = { 0 }, host = TabHost({ talk }, { true }, { EmptyCoroutineContext })).also(open::add)
    page.arrives(shop)
    beside.resume()
    assertTrue(beside.readable() && asked.isEmpty())
  }

  @Test
  fun `with as many tabs as a thread can have a page from a file opens none`() = tabs {
    val tab = fileTab(BrowserControl.NONE)
    repeat(TABS_PER_THREAD - 1) { tab() }
    tab.navigate(shop)
    assertTrue(opened.isEmpty())
    assertEquals("This thread has too many tabs. Close one first.", tab.state.value.notice)
  }

  @Test
  fun `an allowed private page of the agent gets nothing of the address that the user typed before it is there`() = tabs {
    talk.allowBrowserSite(thread, orders)
    val tab = tab(address = orders)
    assertTrue(tab.allowsAddress(shop + "api", navigation = false, mainPage = false, get = true), "as today")
    tab.navigate(shop)
    assertFalse(tab.allowsAddress(shop + "api", navigation = false, mainPage = false, get = true))
    assertTrue(tab.allowsAddress("http://localhost:9000/api", navigation = false, mainPage = false, get = true))
    page.arrives(shop, whole = false)
    assertTrue(tab.allowsAddress(shop + "api", navigation = false, mainPage = false, get = true))
  }

  @Test
  fun `another path of the same origin is on its way until it is there`() = tabs {
    val tab = tab(address = shop)
    tab.navigate(shop + "b")
    assertTrue(tab.state.value.moving)
    page.changes(shop + "#old")
    assertTrue(tab.state.value.moving, "the old page moved by itself")
    page.arrives(shop + "b", whole = false)
    assertFalse(tab.state.value.moving)
    assertTrue(tab.isPreview(shop))
    // Another part of the page that is there: the engine begins no new one.
    tab.navigate(shop + "b#part")
    page.changes(shop + "b#part")
    assertFalse(tab.state.value.moving)
  }

  @Test
  fun `a typed path that was stopped gives nothing to the page of that origin which moved meanwhile`() = tabs {
    val tab = tab(agentCreated = false, control = BrowserControl.USER, address = shop)
    tab.navigate(shop + "b")
    page.changes(shop + "#old")
    // The old page writes the address of the asked one over its own.
    page.changes(shop + "b")
    assertTrue(tab.state.value.moving)
    tab.stop()
    assertFalse(tab.isPreview(shop))
    answer = { false }
    tab.resume()
    assertEquals(listOf("http://localhost:5173"), asked)
  }

  @Test
  fun `the page of a typed server that came back loads its parts at once`() = tabs {
    val tab = tab()
    tab.navigate(shop)
    tab.loadFailed(shop)
    page.tells(loading = false)
    // The engine's own try, before the event thread hears of it.
    page.begins()
    tab.moved(shop, page.document + 1, fresh = true)
    assertTrue(tab.state.value.unavailable)
    assertTrue(tab.allowsAddress(shop + "app.js", navigation = false, mainPage = false, get = true))
  }

  @Test
  fun `a typed server that did not answer opens in a tab of the agent when it is there`() = tabs {
    fun LiveTab.opens() = allowsAddress(shop, navigation = true, mainPage = true, get = true)
    val tab = tab()
    tab.navigate(shop)
    tab.loadFailed(shop)
    page.tells(loading = false)
    assertFalse(tab.state.value.moving)
    assertTrue(tab.opens(), "the engine tries again by itself")
    tab.reload()
    page.tells(loading = true)
    assertTrue(tab.opens(), "Try again")
    assertTrue(tab.state.value.moving)
    page.arrives(shop)
    assertTrue(tab.isPreview(shop))
    page.arrives("https://tern.example/")
    assertFalse(tab.opens())
    // Where a page went by itself, a new try gives nothing.
    tab.loadFailed(shop)
    tab.reload()
    assertFalse(tab.opens())
  }

  @Test
  fun `a first address that brings no page ends its way`() = tabs {
    val host = TabHost(talk = { talk }, open = { true }, ui = { EmptyCoroutineContext })
    val tab = createBrowserView(testProject(), thread, UUID.randomUUID().toString(), "", false, takenOver = true, engine = engine, segment = 0, segmentNow = { 0 }, host = host).also(open::add)
    tab.navigate("https://tern.example/file.zip")
    assertTrue(tab.state.value.moving)
    page.tells(loading = false)
    assertFalse(tab.state.value.moving)
    assertFalse(wanted(tab.state.value, "https://tern.example/file.zip").loading)
  }

  @Test
  fun `New tab is one of the user in the same thread, Close closes this one only, and zoom goes in steps`() = tabs {
    val tab = tab(control = BrowserControl.USER)
    tab.newTab()
    assertEquals(listOf(NewTab("", agentCreated = false, takenOver = true, segment = 0, offered = false, userOnly = true)), opened)
    tab.close()
    assertEquals(listOf(tab.id), closed)
    tab.zoom(1)
    tab.zoom(1)
    assertEquals(125, tab.state.value.zoom)
    assertEquals(125, page.zoomed)
    tab.zoom(0)
    assertEquals(100, page.zoomed)
  }

  private fun spot(link: String? = null, picture: String? = null) = WebSpot(5, 5, link, picture, picture != null, "", false, WebEdit.entries.toSet(), page.document, id = 7)

  @Test
  fun `a link opens beside the tab with its profile, and private unless an agent actively controls it`() = tabs {
    // Independent truth table for every (agentCreated, control, initialUserOnly) -> (expectedTakenOver, expectedUserOnly).
    data class Case(
      val agentCreated: Boolean,
      val control: BrowserControl,
      val userOnly: Boolean,
      val expectedTakenOver: Boolean,
      val expectedUserOnly: Boolean,
    )
    val cases = listOf(
      Case(agentCreated = true, control = BrowserControl.AGENT, userOnly = false, expectedTakenOver = false, expectedUserOnly = false),
      Case(agentCreated = true, control = BrowserControl.NONE, userOnly = false, expectedTakenOver = false, expectedUserOnly = false),
      Case(agentCreated = true, control = BrowserControl.USER, userOnly = false, expectedTakenOver = true, expectedUserOnly = false),
      Case(agentCreated = false, control = BrowserControl.AGENT, userOnly = false, expectedTakenOver = false, expectedUserOnly = false),
      Case(agentCreated = false, control = BrowserControl.NONE, userOnly = false, expectedTakenOver = true, expectedUserOnly = true),
      Case(agentCreated = false, control = BrowserControl.USER, userOnly = false, expectedTakenOver = true, expectedUserOnly = true),
      Case(agentCreated = false, control = BrowserControl.USER, userOnly = true, expectedTakenOver = true, expectedUserOnly = true),
    )
    for (c in cases) {
      val host = TabHost(talk = { talk }, open = { opened += it; true }, ui = { EmptyCoroutineContext }, close = { closed += it })
      val tab = createBrowserView(
        testProject(), thread, UUID.randomUUID().toString(), "", c.agentCreated,
        takenOver = c.control == BrowserControl.USER, userOnly = c.userOnly,
        engine = engine, segment = 0, segmentNow = { 0 }, host = host,
      ).also(open::add)
      page.arrives("https://tern.example/a")
      if (c.control == BrowserControl.AGENT) {
        assertFalse(tab.act(thread, WebCommand.Read, BrowserGate { _, _ -> true }) { true }.error)
        assertEquals(BrowserControl.AGENT, tab.state.value.control)
      }
      opened.clear()
      tab.openInTab("https://tern.example/b", spot())
      assertEquals(
        listOf(NewTab("https://tern.example/b", c.agentCreated, takenOver = c.expectedTakenOver, segment = 0, offered = false, userOnly = c.expectedUserOnly)),
        opened,
        "case $c",
      )
      Disposer.dispose(tab)
    }
  }

  @Test
  fun `a link of a page from a file opens with a private profile too`() = tabs {
    val tab = fileTab(BrowserControl.USER)
    tab.openInTab("https://tern.example/b", spot())
    assertEquals(listOf(NewTab("https://tern.example/b", agentCreated = true, takenOver = true, segment = 0, offered = false, userOnly = true)), opened)
  }

  @Test
  fun `a row does nothing after the page changed, and says so`() = tabs {
    val tab = tab()
    val spot = spot(link = "https://tern.example/b", picture = "https://tern.example/p.png")
    assertTrue(tab.edit(WebEdit.PASTE, spot))
    assertTrue(tab.savePicture(spot))
    assertEquals(listOf("PASTE 7", "https://tern.example/p.png"), page.edits)
    page.frameGone = true
    assertFalse(tab.edit(WebEdit.PASTE, spot), "the frame of the click went")
    assertFalse(tab.openInTab("https://tern.example/b", spot) || tab.still(spot))
    assertEquals("The page changed.", tab.state.value.notice)
    page.frameGone = false
    page.arrives("https://tern.example/c")
    for (row in listOf<() -> Boolean>({ tab.edit(WebEdit.CUT, spot) }, { tab.savePicture(spot) }, { tab.openInTab("https://tern.example/b", spot) }, { tab.still(spot) })) assertFalse(row())
    assertEquals(2, page.edits.size)
    assertTrue(opened.isEmpty())
  }

  @Test
  fun `the private host of a file is no link and no picture of the menu`() = tabs {
    val tab = fileTab(BrowserControl.NONE)
    var seen: WebSpot? = null
    tab.onMenu = { seen = it }
    val inside = page.address
    tab.menu(spot(link = inside, picture = inside))
    assertEquals(null to null, seen?.link to seen?.picture)
    assertTrue(seen?.hasPicture == true)
    tab.menu(spot(link = "https://tern.example/b"))
    assertEquals("https://tern.example/b", seen?.link)
    val old = spot()
    page.arrives(inside)
    seen = null
    tab.menu(old)
    assertEquals(null, seen, "the page went before the menu was there")
  }

  @Test
  fun `a screenshot works while the user has the tab, and a page that changed gives none`() = tabs {
    val tab = tab(control = BrowserControl.USER)
    assertArrayEquals(byteArrayOf(1, 2), tab.screenshot(tab.document))
    assertEquals(null, tab.screenshot(tab.document - 1), "of the page on which the menu was opened")
    assertArrayEquals(byteArrayOf(7), tab.picture(spot(picture = "https://tern.example/p.png")))
    assertEquals(null, tab.picture(spot().copy(id = 8)), "it was taken out of the page")
    val old = spot(picture = "https://tern.example/p.png")
    page.onShot = { page.changes("https://tern.example/b") }
    assertEquals(null, tab.picture(old))
    assertEquals(null, tab.picture(old), "of the page before")
    assertEquals(null, tab.screenshot(tab.document))
    page.onShot = { Disposer.dispose(tab) }
    assertEquals(null, tab.screenshot(tab.document))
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

  @Test
  fun `a tab knows the turn in which the agent used it last, also when it only read`() = tabs {
    val tab = tab()
    assertEquals(null, tab.state.value.actedIn)
    store.update(thread) { it.copy(turnStartedAt = 5) }
    assertFalse(tab.acts(WebCommand.Read).error)
    assertEquals(5L, tab.state.value.actedIn)
    tab.takeOver()
    assertEquals(null, tab.state.value.actedIn, "it is the user's now")
    tab.resume()
    assertEquals(null, tab.state.value.actedIn, "and nobody used it since")
    store.update(thread) { it.copy(turnStartedAt = 6) }
    assertFalse(tab.firstVisit(owner(tab), "https://tern.example/b", preview = false) { true }.error)
    assertEquals(6L, tab.state.value.actedIn)
  }

  @Test
  fun `local pages are read-only for agents and Take over ends reading too`() = tabs {
    val html = java.nio.file.Files.writeString(home.resolve("index.html"), "<h1>Local</h1>")
    val local = LocalHtml.from(html, home.toString())!!
    val host = TabHost(talk = { talk }, open = { opened += it; true }, ui = { EmptyCoroutineContext }, close = { closed += it },
                       turn = { store.get(thread)!!.turnStartedAt }, workDir = { home.toString() })
    val tab = createBrowserView(testProject(), thread, UUID.randomUUID().toString(), "", agentCreated = false, local = local,
                                engine = engine, segment = store.get(thread)!!.segment, segmentNow = { store.get(thread)!!.segment }, host = host).also(open::add)
    page.arrives("https://${local.host}/index.html")
    // Read commands succeed
    assertFalse(tab.acts(WebCommand.Read).error)
    assertFalse(tab.acts(WebCommand.Diagnostics).error)
    assertFalse(tab.acts(WebCommand.Screenshot).error)
    // Every mutating command is refused on local pages
    for (cmd in listOf(
      WebCommand.Click("00000000-000-1"),
      WebCommand.Type("hello"),
      WebCommand.Press("Enter"),
      WebCommand.Scroll(100),
      WebCommand.Navigate("https://${local.host}/other.html"),
      WebCommand.Navigate("https://example.com/"),
    )) {
      val reply = tab.acts(cmd)
      assertTrue(reply.error, "Expected refusal for $cmd")
      assertTrue("read-only" in reply.text, reply.text)
    }
    // Take over ends reading too
    tab.takeOver()
    assertTrue(tab.acts(WebCommand.Read).error)
    assertTrue(tab.acts(WebCommand.Diagnostics).error)
    assertTrue(tab.acts(WebCommand.Screenshot).error)
  }

  private fun owner(tab: LiveTab) = tab.owner
}
