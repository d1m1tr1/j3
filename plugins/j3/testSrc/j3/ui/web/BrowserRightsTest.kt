package j3.ui.web

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import j3.browser.WebCommand
import j3.browser.WebEngine
import j3.browser.WebEvents
import j3.browser.WebPage
import j3.browser.WebReply
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID
import javax.swing.JPanel

/** A private address counts for the agents of a thread where the user typed or pressed it, while the tab stays there; where a page or an agent went it never does (#94). */
class BrowserRightsTest {
  private val shop = "http://localhost:5173"

  private fun counts(address: String, shown: Shown, web: Boolean = true, unavailable: Boolean = false) = isPreviewOf(address, shown, web, unavailable)

  @Test
  fun `a typed and a pressed address count, on that origin only`() {
    val typed = Shown().goesBy("$shop/a").goesTo(1, "$shop/a")
    val pressed = Shown(offered = shop).goesTo(1, "$shop/a")
    for (shown in listOf(typed, pressed, Shown().goesTo(1, "$shop/a").offeredAt("$shop/a"))) {
      assertTrue(counts("$shop/a", shown) && counts("$shop/b", shown))
      for (other in listOf("http://localhost:3000/", "https://localhost:5173/a", "http://127.0.0.1:5173/a", "https://example.test/")) {
        assertFalse(counts(other, shown), other)
      }
    }
    val waiting = Shown(offered = shop).goesTo(1, "")
    assertFalse(counts("$shop/", waiting), "nothing is shown yet")
    assertTrue(counts("$shop/", waiting.goesTo(2, "$shop/")))
  }

  @Test
  fun `a typed address of the local network counts, a public one is no preview`() {
    fun typed(address: String) = counts(address, Shown().goesBy(address).goesTo(1, address))
    assertTrue(typed("http://192.168.1.1/"))
    assertTrue(typed("http://nas.lan/"))
    assertFalse(typed("https://example.test/"))
  }

  @Test
  fun `it counts in a tab that an agent made, and while the user has the tab`() {
    val tab = tab(agentCreated = true)
    tab.navigate("$shop/")
    assertEquals(listOf("$shop/"), engine.pages.last().went)
    assertFalse(tab.isPreview("$shop/"), "it is on its way")
    tab.moved("$shop/", 1)
    assertTrue(tab.isPreview("$shop/"))
    tab.takeOver()
    assertTrue(tab.isPreview("$shop/"))
    assertFalse(tab.available(owner), "the tab itself is the user's")
    tab.resume()
    assertTrue(tab.isPreview("$shop/"))
  }

  @Test
  fun `a link, a redirect, a script and an agent that go to another private origin give nothing there, and end the one before`() {
    val first = Shown().goesBy("$shop/").goesTo(1, "$shop/")
    val gone = first.goesTo(2, "http://localhost:3000/")
    assertFalse(counts("http://localhost:3000/", gone) || counts("$shop/", gone))
    assertFalse(counts("$shop/", gone.goesTo(3, "$shop/")), "Back does not bring it back")
    assertTrue(counts("$shop/", gone.goesBy("$shop/").goesTo(3, "$shop/")), "typing it again does")
    assertTrue(counts("$shop/", gone.goesTo(3, "$shop/").goesBy("$shop/").goesTo(4, "$shop/")), "also when it is shown already")
  }

  @Test
  fun `a typed address that leads elsewhere does not count, one that leads on within its origin does`() {
    val away = Shown().goesBy("https://example.test/").goesTo(1, "http://192.168.1.1/")
    assertFalse(counts("http://192.168.1.1/", away))
    // The server leads back to a page of the site before, and that one goes there by itself.
    val back = Shown(address = "https://example.test/").goesBy("$shop/").goesTo(1, "https://example.test/landing", fresh = true)
    assertFalse(counts("$shop/admin", back.goesTo(2, "$shop/admin", fresh = true)))
    val same = Shown(address = "https://example.test/").goesBy("$shop/").goesTo(1, "https://example.test/", fresh = true)
    assertNull(same.asked, "also when it is the same page")
    val on = Shown().goesBy("$shop/").goesTo(1, "$shop/login")
    assertTrue(counts("$shop/", on))
  }

  @Test
  fun `there and back faster than the event thread ends it`() {
    val tab = tab(offered = shop)
    val events = checkNotNull(engine.events)
    events.moved("$shop/", 1)
    events.moved("http://localhost:3000/", 2)
    events.moved("$shop/", 3)
    assertFalse(tab.isPreview("$shop/"))
    assertNull(kept?.offered)
    assertEquals("$shop/", tab.state.value.address, "nothing else was drawn meanwhile")
  }

  @Test
  fun `what is drawn late changes no right`() {
    val tab = tab(offered = shop)
    tab.moved("http://localhost:3000/", 2)
    tab.state("$shop/", "Shop", false, false, false, 1)
    assertFalse(tab.isPreview("$shop/"))
    assertEquals(Shown(2, "http://localhost:3000/", null), tab.shown)
  }

  /** As the engine does: a new document begins at the address that is still shown. */
  private fun begins(tab: LiveTab): Long = (tab.shown.document + 1).also { tab.moved(tab.shown.address, it) }

  @Test
  fun `the old page moves on its own origin while the typed one is on its way, it still counts on arrival`() {
    val tab = tab()
    tab.moved("https://example.test/", 1)
    engine.pages.last().onNavigate = { begins(tab) }
    tab.navigate("$shop/a")
    // Told late, of the load that was cut off by this one.
    tab.state("https://example.test/", "", false, false, false, 1)
    tab.moved("https://example.test/#x", 3)
    tab.moved("$shop/a", 4)
    assertTrue(tab.isPreview("$shop/b"))
    assertEquals(shop, kept?.offered)
  }

  @Test
  fun `Stop, a cancelled load and a redirect away end what was on its way`() {
    val ends = mapOf<String, (LiveTab) -> Unit>(
      "Stop" to { it.stop() },
      "a cancelled load" to { it.state("https://example.test/", "", false, false, false, it.shown.document) },
      "a refusal" to { it.blocked("This address cannot open in the browser.", "$shop/") },
      "a redirect away" to { it.moved("https://other.test/", it.shown.document + 1) },
    )
    for ((name, end) in ends) {
      val tab = tab()
      tab.moved("https://example.test/", 1)
      engine.pages.last().onNavigate = { begins(tab) }
      tab.navigate("$shop/")
      end(tab)
      tab.moved("$shop/", tab.shown.document + 1)
      assertFalse(tab.isPreview("$shop/"), name)
    }
  }

  @Test
  fun `a press that was stopped before the first page gives nothing to a page that goes there later`() {
    val tab = tab(offered = shop)
    assertEquals(shop, kept?.offered, "a new editor of the tab goes on where the user went")
    tab.stop()
    assertNull(kept?.offered, "nor does a new editor of the tab")
    tab.navigate("https://example.test/")
    tab.moved("$shop/", 1)
    assertFalse(tab.isPreview("$shop/"))
  }

  @Test
  fun `a notice of the page before does not end what is on its way, a refusal of that address does`() {
    fun counts(end: (LiveTab) -> Unit): Boolean {
      val tab = tab()
      tab.moved("https://example.test/", 1)
      tab.navigate("$shop/")
      end(tab)
      tab.moved("$shop/", 2)
      return tab.isPreview("$shop/")
    }
    assertTrue(counts { it.blocked("Only HTTP and HTTPS links can open a new tab.") })
    assertTrue(counts { it.blocked("This address cannot open in the browser.", "http://localhost:3000/") })
    assertFalse(counts { it.blocked("This address cannot open in the browser.", "$shop/") })
  }

  @Test
  fun `the engine writes a number of this computer its own way, and it still counts`() {
    for ((typed, shown) in listOf(
      "http://[0:0:0:0:0:0:0:1]:5173/" to "http://[::1]:5173/", "http://[fd00:0:0:1:0:0:0:1]/" to "http://[fd00:0:0:1::1]/",
      "http://[::ffff:127.0.0.1]/" to "http://[::ffff:7f00:1]/",
    )) {
      assertTrue(counts(shown, Shown().goesBy(typed).goesTo(1, shown)), typed)
    }
  }

  @Test
  fun `a server that did not answer and came back still counts`() {
    val tab = tab()
    tab.moved("https://example.test/", 1)
    engine.pages.last().onNavigate = { begins(tab) }
    tab.navigate("$shop/")
    tab.loadFailed("$shop/")
    tab.state("https://example.test/", "", false, false, false, tab.shown.document)
    assertFalse(tab.isPreview("$shop/"))
    tab.reload()
    tab.state("https://example.test/", "", true, false, false, tab.shown.document)
    tab.moved("$shop/", tab.shown.document + 1)
    assertTrue(tab.isPreview("$shop/"))
    tab.loadFailed("http://localhost:3000/")
    assertNull(tab.shown.offered, "a page of another origin that failed ends it")
  }

  @Test
  fun `the first address of an empty tab is shown while it is on its way, and Stop is kept until the next one`() {
    val tab = tab()
    tab.navigate("https://tern.example/")
    assertEquals(BrowserState("https://tern.example/", loading = true, loaded = false), tab.state.value)
    tab.stop()
    assertFalse(tab.state.value.loading, "the engine may not have begun: it says nothing then")
    tab.state("", "", true, false, false, 1)
    tab.state("", "", false, false, false, 1)
    assertTrue(tab.state.value.stopped)
    // Nothing is there that the engine could load again: Reload goes where the tab was going.
    tab.reload()
    assertEquals(listOf("https://tern.example/", "https://tern.example/"), engine.pages.last().went)
    tab.navigate("https://tern.example/b")
    assertFalse(tab.state.value.stopped)
    // A page that is there keeps its address until the next one comes.
    tab.moved("https://tern.example/b", 2)
    tab.state("https://tern.example/b", "", false, false, false, 2)
    tab.navigate("https://other.example/")
    assertEquals("https://tern.example/b", tab.state.value.address)
    assertTrue(tab.state.value.loaded)
  }

  @Test
  fun `loading, then a certificate problem, then a load error keeps the problem, and the next page clears it`() {
    val tab = tab()
    val bad = "https://shop.tern.example/"
    tab.state("https://tern.example/", "", true, false, false, 1)
    tab.certificateProblem(bad)
    tab.loadFailed(bad)
    tab.state("https://tern.example/", "", false, true, false, 1)
    val now = tab.state.value
    assertEquals(PageMark.CERTIFICATE, pageMark(now, file = false, edited = false))
    assertEquals(bad, now.address)
    assertTrue(now.unavailable && now.back && !now.loading && now.notice == null)
    // A part of a page only has the notice of today.
    tab.state("https://tern.example/", "", true, false, false, 2)
    tab.state("https://tern.example/", "", false, false, false, 2)
    tab.blocked("The site's certificate could not be verified.")
    assertEquals(PageMark.SECURE, pageMark(tab.state.value, file = false, edited = false))
    // Another load that fails is no problem of a certificate.
    tab.certificateProblem(bad)
    tab.loadFailed("http://localhost:5173/")
    assertEquals(PageMark.NO_ANSWER, pageMark(tab.state.value, file = false, edited = false))
  }

  @Test
  fun `Reload of an address where a page went does not make it count`() {
    val tab = tab()
    tab.moved("$shop/", 1)
    tab.loadFailed("$shop/")
    tab.reload()
    assertEquals(listOf("$shop/"), engine.pages.last().went)
    tab.state("$shop/", "", true, false, false, 2)
    tab.moved("$shop/", 2)
    assertFalse(tab.isPreview("$shop/"))
    // The offer of what the tab shows already is a press of the user.
    assertTrue(offerPreview(tab.id, "$shop/"))
    assertTrue(tab.isPreview("$shop/"))
    assertFalse(offerPreview("no such tab", "$shop/"))
  }

  @Test
  fun `a page from a file and one that does not answer never count`() {
    val shown = Shown(offered = shop).goesTo(1, "$shop/")
    assertFalse(counts("$shop/", shown, web = false))
    assertFalse(counts("$shop/", shown, unavailable = true))
  }

  @Test
  fun `browser_open is refused when the tab closed or left while the engine started, and another thread's tab gives nothing`() {
    fun open(preview: Boolean = true, of: String = owner, meanwhile: (LiveTab) -> Unit): Boolean = runBlocking {
      val seen = tab(offered = shop, of = of)
      seen.moved("$shop/", 1)
      val agents = tab(agentCreated = true)
      val page = engine.pages.last()
      page.gate = CompletableDeferred()
      val reply = async(start = CoroutineStart.UNDISPATCHED) { agents.firstVisit(owner, "$shop/", preview) { true } }
      meanwhile(seen)
      page.gate?.complete(Unit)
      val opened = !reply.await().error
      assertEquals(if (opened) listOf("$shop/") else emptyList(), page.went)
      close()
      opened
    }
    assertTrue(open {})
    assertFalse(open { Disposer.dispose(it) })
    assertFalse(open { it.moved("http://localhost:3000/", 2) })
    assertTrue(open { it.takeOver() }, "it counts while the user has the tab")
    assertFalse(open(of = "another thread") {})
    assertTrue(open(preview = false) { Disposer.dispose(it) }, "the user was asked and said yes")
  }

  private val owner = UUID.randomUUID().toString()
  private val engine = TestEngine()
  private var kept: BrowserKept? = null
  private val open = mutableListOf<LiveTab>()

  private fun tab(offered: String? = null, agentCreated: Boolean = false, of: String = owner): LiveTab {
    val project = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Project::class.java)) { _, method, _ ->
      if (method.name == "isDisposed") false else null
    } as Project
    return createBrowserView(project, of, UUID.randomUUID().toString(), if (offered == null) "" else "$offered/", agentCreated, offered = offered, engine = engine, segment = 0, segmentNow = { 0 }) { kept = it }
      .also(open::add)
  }

  @AfterEach
  fun close() {
    open.forEach { if (it.isLive) Disposer.dispose(it) }
    open.clear()
  }

  private class TestEngine : WebEngine {
    var events: WebEvents? = null
    val pages = mutableListOf<TestPage>()
    override fun open(ownerThread: String, privateProfile: Boolean, events: WebEvents): WebPage {
      this.events = events
      return TestPage().also(pages::add)
    }

    override fun closeThread(ownerThread: String) {}
  }

  private class TestPage : WebPage {
    override val component = JPanel()
    var gate: CompletableDeferred<Unit>? = null
    val went = mutableListOf<String>()
    override suspend fun startAgentVisit(url: String, allowed: () -> Boolean): Boolean {
      gate?.await()
      if (!allowed()) return false
      navigate(url)
      return true
    }

    var onNavigate: () -> Unit = {}
    override fun navigate(url: String) {
      went += url
      onNavigate()
    }
    override fun back() {}
    override fun forward() {}
    override fun reload() {}
    override fun stop() {}
    override fun find(text: String, forward: Boolean) {}
    override fun zoom(delta: Int) {}
    override fun developerTools() {}
    override suspend fun perform(command: WebCommand, document: Long, allowed: () -> Boolean) = WebReply("done")
    override fun dispose() {}
  }
}
