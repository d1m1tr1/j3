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

/** An address that the user types gives an agent no right; one that they pressed open does, while the tab stays there (#94). */
class BrowserRightsTest {
  private val shop = "http://localhost:5173"

  private fun counts(
    address: String, shown: Shown, control: BrowserControl = BrowserControl.NONE, agentCreated: Boolean = false, web: Boolean = true, unavailable: Boolean = false,
  ) = isPreviewOf(address, shown, control, agentCreated, web, unavailable)

  @Test
  fun `a pressed preview counts, on its origin only`() {
    val shown = Shown(offered = shop).goesTo(1, "$shop/a")
    assertTrue(counts("$shop/a", shown) && counts("$shop/b", shown))
    assertTrue(counts("$shop/b", shown, BrowserControl.AGENT))
    for (other in listOf("http://localhost:3000/", "https://localhost:5173/a", "http://127.0.0.1:5173/a", "https://example.test/")) {
      assertFalse(counts(other, shown), other)
    }
    val public = Shown(offered = "https://example.test").goesTo(1, "https://example.test/")
    assertFalse(counts("https://example.test/", public), "only a server of this computer is a preview")
  }

  @Test
  fun `a typed address never counts`() {
    val shown = Shown().goesTo(1, "http://localhost:3000/")
    for (control in BrowserControl.entries) assertFalse(counts("http://localhost:3000/", shown, control), control.name)
  }

  @Test
  fun `an address typed over a preview ends it, and typing the first one again does not bring it back`() {
    val first = Shown(offered = shop).goesTo(1, "$shop/")
    assertTrue(counts("$shop/", first.goesTo(2, "$shop/cart")), "on its origin the tab stays the preview")
    val typed = first.goesTo(2, "http://localhost:3000/")
    assertFalse(counts("http://localhost:3000/", typed))
    val back = typed.goesTo(3, "$shop/")
    assertFalse(counts("$shop/", back))
  }

  @Test
  fun `a link, a redirect and an agent that leave the origin end it too`() {
    val first = Shown(offered = shop).goesTo(1, "$shop/")
    for (elsewhere in listOf("https://example.test/", "http://127.0.0.1:5173/", "https://localhost:5173/")) {
      assertNull(first.goesTo(2, elsewhere).offered, elsewhere)
    }
    // A redirect of the first page: the preview never was where the user pressed.
    assertNull(Shown(offered = shop).goesTo(1, "http://localhost:9000/").offered)
  }

  @Test
  fun `the first page of a tab that has no address yet keeps it`() {
    val waiting = Shown(offered = shop).goesTo(1, "")
    assertEquals(shop, waiting.offered)
    assertFalse(counts("$shop/", waiting), "nothing is shown yet")
    assertTrue(counts("$shop/", waiting.goesTo(2, "$shop/")))
  }

  @Test
  fun `taken over it does not count, after Resume on the same origin it does`() {
    val tab = tab(offered = shop)
    tab.moved("$shop/", 1)
    assertTrue(tab.isPreview("$shop/"))
    tab.takeOver()
    assertFalse(tab.isPreview("$shop/"))
    tab.resume()
    assertTrue(tab.isPreview("$shop/"))
    tab.takeOver()
    tab.moved("http://localhost:3000/", 2)
    tab.moved("$shop/", 3)
    tab.resume()
    assertFalse(tab.isPreview("$shop/"))
  }

  @Test
  fun `an agent's tab, a page from a file and one that does not answer never count`() {
    val shown = Shown(offered = shop).goesTo(1, "$shop/")
    assertFalse(counts("$shop/", shown, agentCreated = true))
    assertFalse(counts("$shop/", shown, web = false))
    assertFalse(counts("$shop/", shown, unavailable = true))
  }

  @Test
  fun `pressing the offer of an address that was typed before makes it count`() {
    val tab = tab()
    tab.moved("$shop/", 1)
    assertFalse(tab.isPreview("$shop/"))
    assertTrue(offerPreview(tab.id, "$shop/"))
    assertTrue(tab.isPreview("$shop/"))
    assertEquals(shop, kept?.offered)
    // The tab went on before the press was heard: that place was not offered.
    assertNull(Shown().goesTo(1, "http://localhost:3000/").offeredAt("$shop/").offered)
    // It is on its way there.
    assertEquals(shop, Shown().offeredAt("$shop/").offered)
    assertFalse(offerPreview("no such tab", "$shop/"))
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
    assertEquals("", tab.state.value.address, "nothing was drawn meanwhile")
  }

  @Test
  fun `what is drawn late changes no right`() {
    val tab = tab(offered = shop)
    tab.moved("http://localhost:3000/", 2)
    tab.state("$shop/", "Shop", false, false, false, 1)
    assertFalse(tab.isPreview("$shop/"))
    assertEquals(Shown(2, "http://localhost:3000/", null), tab.shown)
  }

  @Test
  fun `a page of another origin that failed ends it, the same origin that failed and came back keeps it`() {
    val tab = tab(offered = shop)
    tab.moved("$shop/", 1)
    tab.loadFailed("$shop/cart")
    assertFalse(tab.isPreview("$shop/"))
    tab.moved("$shop/cart", 2)
    tab.state("$shop/cart", "", true, false, false, 2)
    assertTrue(tab.isPreview("$shop/"))
    tab.loadFailed("http://localhost:3000/")
    tab.state("$shop/", "", true, false, false, 3)
    assertFalse(tab.isPreview("$shop/"))
  }

  @Test
  fun `the offer of a page that did not load counts once it answers`() {
    val tab = tab()
    tab.moved("https://example.test/", 1)
    tab.loadFailed("$shop/")
    offerPreview(tab.id, "$shop/")
    // A new try begins while the address is the one before.
    tab.moved("https://example.test/", 2)
    tab.moved("$shop/", 3)
    tab.state("$shop/", "", true, false, false, 3)
    assertTrue(tab.isPreview("$shop/"))
  }

  @Test
  fun `browser_open is refused when the preview closed, left or was taken over while the engine started`() {
    fun open(preview: Boolean, meanwhile: (LiveTab) -> Unit): Boolean = runBlocking {
      val seen = tab(offered = shop)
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
    assertTrue(open(preview = true) {})
    assertFalse(open(preview = true) { Disposer.dispose(it) })
    assertFalse(open(preview = true) { it.moved("http://localhost:3000/", 2) })
    assertFalse(open(preview = true) { it.takeOver() })
    assertTrue(open(preview = false) { Disposer.dispose(it) }, "the user was asked and said yes")
  }

  private val owner = UUID.randomUUID().toString()
  private val engine = TestEngine()
  private var kept: BrowserKept? = null
  private val open = mutableListOf<LiveTab>()

  private fun tab(offered: String? = null, agentCreated: Boolean = false): LiveTab {
    val project = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Project::class.java)) { _, method, _ ->
      if (method.name == "isDisposed") false else null
    } as Project
    return createBrowserView(project, owner, UUID.randomUUID().toString(), "", agentCreated, offered = offered, engine = engine, segment = 0, segmentNow = { 0 }) { kept = it }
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

    override fun navigate(url: String) { went += url }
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
