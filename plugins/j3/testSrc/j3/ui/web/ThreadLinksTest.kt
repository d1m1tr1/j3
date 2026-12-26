package j3.ui.web

import com.intellij.openapi.util.Disposer
import j3.browser.WebCommand
import j3.settings.J3Settings
import j3.settings.LINK_OPEN_SETTING
import j3.settings.LinkOpen
import j3.settings.SettingsPage
import j3.settings.SettingsValues
import j3.settings.settingItems
import j3.talk.BrowserGate
import j3.talk.Level
import j3.talk.TalkService
import j3.threads.ThreadStore
import j3.withHome
import j3.withTempHome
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

/** #129: links in a thread open in system browser on click, j3 browser on Cmd/Ctrl or middle click, with setting to flip. */
class ThreadLinksTest {
  @TempDir lateinit var home: Path
  private val engine = TestEngine(live = true)
  private val open = mutableListOf<LiveTab>()

  @AfterEach
  fun close() = open.forEach { if (it.isLive) Disposer.dispose(it) }

  @Test
  fun `decision table covers every button, modifier, setting, local address, scheme and browser state`() {
    val web = "https://docs.pay.example/rounding"
    val local = "http://localhost:5173/cart"

    // Default beta setting (LinkOpen.SYSTEM) with browser enabled:
    // Web link: plain click -> SYSTEM; Cmd/Ctrl or middle -> J3_USER.
    assertEquals(LinkTarget.SYSTEM, decideLink(web, local = false, LinkButton.PRIMARY, modifier = false, LinkOpen.SYSTEM, browser = true))
    assertEquals(LinkTarget.J3_USER, decideLink(web, local = false, LinkButton.PRIMARY, modifier = true, LinkOpen.SYSTEM, browser = true))
    assertEquals(LinkTarget.J3_USER, decideLink(web, local = false, LinkButton.MIDDLE, modifier = false, LinkOpen.SYSTEM, browser = true))
    assertEquals(LinkTarget.J3_USER, decideLink(web, local = false, LinkButton.MIDDLE, modifier = true, LinkOpen.SYSTEM, browser = true))

    // Flipped setting (LinkOpen.J3) with browser enabled:
    // Web link: plain click -> J3_USER; Cmd/Ctrl or middle -> SYSTEM.
    assertEquals(LinkTarget.J3_USER, decideLink(web, local = false, LinkButton.PRIMARY, modifier = false, LinkOpen.J3, browser = true))
    assertEquals(LinkTarget.SYSTEM, decideLink(web, local = false, LinkButton.PRIMARY, modifier = true, LinkOpen.J3, browser = true))
    assertEquals(LinkTarget.SYSTEM, decideLink(web, local = false, LinkButton.MIDDLE, modifier = false, LinkOpen.J3, browser = true))

    // Local address keeps today's way regardless of setting: plain click -> J3_PREVIEW, Cmd/Ctrl or middle -> SYSTEM.
    for (setting in LinkOpen.entries) {
      assertEquals(LinkTarget.J3_PREVIEW, decideLink(local, local = true, LinkButton.PRIMARY, modifier = false, setting, browser = true), "$setting plain")
      assertEquals(LinkTarget.SYSTEM, decideLink(local, local = true, LinkButton.PRIMARY, modifier = true, setting, browser = true), "$setting mod")
      assertEquals(LinkTarget.SYSTEM, decideLink(local, local = true, LinkButton.MIDDLE, modifier = false, setting, browser = true), "$setting mid")
    }

    // Browser off or unavailable: always SYSTEM for http/https (even with Cmd/Ctrl or middle click).
    for (setting in LinkOpen.entries) for (isLocal in listOf(false, true)) for (mod in listOf(false, true)) for (btn in listOf(LinkButton.PRIMARY, LinkButton.MIDDLE)) {
      assertEquals(LinkTarget.SYSTEM, decideLink(if (isLocal) local else web, isLocal, btn, mod, setting, browser = false))
    }

    // Other mouse buttons and non-http(s) schemes -> NOTHING.
    assertEquals(LinkTarget.NOTHING, decideLink(web, local = false, LinkButton.OTHER, modifier = false, LinkOpen.SYSTEM, browser = true))
    for (other in listOf("mailto:a@b.example", "j3://thread/t1", "ftp://files.example/a", "file:///tmp/a", "javascript:alert(1)", "")) {
      assertEquals(LinkTarget.NOTHING, decideLink(other, local = false, LinkButton.PRIMARY, modifier = false, LinkOpen.SYSTEM, browser = true), other)
      assertEquals(LinkTarget.NOTHING, decideLink(other, local = false, LinkButton.PRIMARY, modifier = true, LinkOpen.SYSTEM, browser = true), other)
    }
  }

  @Test
  fun `tooltip and menu follow the setting, local addresses, OS key and browser availability`() {
    val url = "https://docs.pay.example/rounding"
    val macSys = linkTooltip(url, local = false, LinkOpen.SYSTEM, browser = true, mac = true)
    assertEquals("docs.pay.example/rounding", macSys.address)
    assertEquals("Click: system browser · ⌘ click: a tab of j3", macSys.ways)

    val macJ3 = linkTooltip(url, local = false, LinkOpen.J3, browser = true, mac = true)
    assertEquals("Click: a tab of j3 · ⌘ click: system browser", macJ3.ways)

    val localTip = linkTooltip("http://localhost:5173/cart", local = true, LinkOpen.SYSTEM, browser = true, mac = true, agentName = "Claude Code")
    assertEquals("http://localhost:5173/cart", localTip.address)
    assertEquals("Click: a preview that Claude Code can use · ⌘ click: system browser", localTip.ways)

    val linuxMod = linkTooltip(url, local = false, LinkOpen.SYSTEM, browser = true, mac = false)
    assertEquals("Click: system browser · Ctrl+click: a tab of j3", linuxMod.ways)

    val noBrowser = linkTooltip(url, local = false, LinkOpen.SYSTEM, browser = false, mac = true)
    assertEquals("Click: system browser", noBrowser.ways)

    // Context menu order follows plain click first, then modified click, then Copy address.
    assertEquals(
      listOf(LinkMenuEntry(LinkMenuAct.SYSTEM, "Open in system browser", "Click"), LinkMenuEntry(LinkMenuAct.J3, "Open in j3", "⌘ click"), LinkMenuEntry(LinkMenuAct.COPY, "Copy address", "")),
      linkMenuEntries(local = false, LinkOpen.SYSTEM, browser = true, mac = true),
    )
    assertEquals(
      listOf(LinkMenuEntry(LinkMenuAct.J3, "Open in j3", "Click"), LinkMenuEntry(LinkMenuAct.SYSTEM, "Open in system browser", "⌘ click"), LinkMenuEntry(LinkMenuAct.COPY, "Copy address", "")),
      linkMenuEntries(local = false, LinkOpen.J3, browser = true, mac = true),
    )
    assertEquals(
      listOf(LinkMenuEntry(LinkMenuAct.SYSTEM, "Open in system browser", "Click"), LinkMenuEntry(LinkMenuAct.COPY, "Copy address", "")),
      linkMenuEntries(local = false, LinkOpen.SYSTEM, browser = false, mac = true),
    )
  }

  @Test
  fun `a link opened in j3 reuses an existing user tab for the same address and starts user-only`() = withHome(home.toString()) {
    val store = ThreadStore()
    val thread = store.create("/p", "claude", null, "Round the cart totals").id
    val url = "https://docs.pay.example/rounding"
    val existing = BrowserTabFile(thread, agentCreated = false, address = url, tabId = "tab-1", takenOver = true, userOnly = true)
    val otherThread = BrowserTabFile("other", agentCreated = false, address = url, tabId = "tab-2", takenOver = true, userOnly = true)
    val agentTab = BrowserTabFile(thread, agentCreated = true, address = url, tabId = "tab-3")

    assertEquals(existing, findExistingUserTab(listOf(otherThread, agentTab, existing), thread, url))
    assertEquals(null, findExistingUserTab(listOf(otherThread, agentTab), thread, url))

    // Verify a user-opened link tab is hidden from browser_list and refuses agent calls until shared.
    TalkService(
      store, home, agentName = { "Claude Code" }, deliverer = { _, _, _, _, _ -> error("message") }, levels = { Level.OFF },
      browserEnabled = { true }, browserTurn = { 1L }, browserConfirm = { _, _, _ -> true },
    ).use { talk ->
      val host = TabHost(talk = { talk }, open = { true }, ui = { EmptyCoroutineContext }, workDir = { home.toString() })
      val tab = createBrowserView(
        testProject(), thread, UUID.randomUUID().toString(), url, agentCreated = false,
        takenOver = true, userOnly = true, engine = engine, segment = 0, segmentNow = { 0 }, host = host,
      ).also(open::add)
      engine.pages.last().arrives(url)
      assertFalse(tab.available(thread))
      runBlocking {
        assertTrue(tab.act(thread, WebCommand.Read, BrowserGate { _, _ -> true }) { true }.error)
        tab.resume()
        assertTrue(tab.available(thread))
      }
    }
  }

  @Test
  fun `link open setting defaults to System browser, persists and hides from palette when browser is off`() = withTempHome {
    val file = j3.J3Paths.home().resolve("settings.json")
    val settings = J3Settings(file)
    settings.load()
    assertEquals(LinkOpen.SYSTEM, settings.values.value.linkOpen)
    settings.change { it.copy(linkOpen = LinkOpen.J3) }
    settings.save()
    val reloaded = J3Settings(file).also { it.load() }
    assertEquals(LinkOpen.J3, reloaded.values.value.linkOpen)

    assertEquals("Open links of a thread in", LINK_OPEN_SETTING)
    assertTrue(settingItems(SettingsValues(), "links", 20, browser = true).any { it.pageId == SettingsPage.BROWSER.id })
    assertFalse(settingItems(SettingsValues(), "links", 20, browser = false).any { it.pageId == SettingsPage.BROWSER.id })
  }

  @Test
  fun `mend 1 - findExistingUserTab ignores tabs that were shared since`() {
    val url = "https://docs.pay.example/rounding"
    val shared = BrowserTabFile("t1", agentCreated = false, address = url, tabId = "tab-shared", takenOver = false, userOnly = false)
    val takenOverNotUserOnly = BrowserTabFile("t1", agentCreated = false, address = url, tabId = "tab-to", takenOver = true, userOnly = false)
    val priv = BrowserTabFile("t1", agentCreated = false, address = url, tabId = "tab-priv", takenOver = true, userOnly = true)
    assertEquals(null, findExistingUserTab(listOf(shared, takenOverNotUserOnly), "t1", url))
    assertEquals(priv, findExistingUserTab(listOf(shared, takenOverNotUserOnly, priv), "t1", url))
  }

  @Test
  fun `mend 5 6 10 - tooltip keeps full address without cutting, hides ways until local is known, names shared preview, and menu uses globe`() {
    // Mend 6: keep www., show http://, strip https:// only, never truncate > 160 chars.
    assertEquals("www.example.com/account", linkDisplayAddress("https://www.example.com/account"))
    assertEquals("http://www.example.com/account", linkDisplayAddress("http://www.example.com/account"))
    val longUrl = "https://docs.pay.example/" + "segment/".repeat(30) + "end"
    assertEquals(longUrl.removePrefix("https://"), linkDisplayAddress(longUrl))

    // Mend 5: unknown local status shows address alone; local=true says "a preview that <agent> can use".
    val unknown = linkTooltip("https://dev.internal/app", local = null, LinkOpen.SYSTEM, browser = true, mac = true, agentName = "Claude Code")
    assertEquals("dev.internal/app", unknown.address)
    assertEquals("", unknown.ways)

    val localTip = linkTooltip("http://localhost:5173/cart", local = true, LinkOpen.SYSTEM, browser = true, mac = true, agentName = "Claude Code")
    assertEquals("http://localhost:5173/cart", localTip.address)
    assertEquals("Click: a preview that Claude Code can use · ⌘ click: system browser", localTip.ways)

    // Mend 10: globe icon for Open in j3.
    assertEquals("globe", linkMenuIcon(LinkMenuAct.J3))
    assertTrue(javaClass.getResource("/icons/j3/browser/globe.svg") != null)
    assertTrue(javaClass.getResource("/icons/j3/browser/globe_dark.svg") != null)
  }

  @Test
  fun `mend 9 - openUserLinkWith closes empty tab and opens system browser once when engine fails synchronously or asynchronously`() {
    val url = "https://docs.pay.example/rounding"
    val closed = mutableListOf<BrowserTabFile>()
    val browsed = mutableListOf<String>()
    val emptyTab = BrowserTabFile("t1", agentCreated = false, address = url, tabId = "dead-1", takenOver = true, userOnly = true)

    // Synchronous engine failure (page is never registered in live tabs).
    openUserLinkWith(
      url = url, enabled = true, existing = null, openExisting = {},
      openTab = { emptyTab }, isLive = { false }, closeTab = { closed += it }, browse = { browsed += it },
    )
    assertEquals(listOf(emptyTab), closed)
    assertEquals(listOf(url), browsed)

    // Asynchronous startup failure fires fallback once even if invoked twice.
    closed.clear()
    browsed.clear()
    var failCb: (() -> Unit)? = null
    val asyncTab = BrowserTabFile("t1", agentCreated = false, address = url, tabId = "async-1", takenOver = true, userOnly = true)
    openUserLinkWith(
      url = url, enabled = true, existing = null, openExisting = {},
      openTab = { cb -> failCb = cb; asyncTab }, isLive = { true }, closeTab = { closed += it }, browse = { browsed += it },
    )
    assertTrue(browsed.isEmpty())
    failCb!!.invoke()
    failCb!!.invoke()
    assertEquals(listOf(asyncTab), closed)
    assertEquals(listOf(url), browsed)
  }
}
