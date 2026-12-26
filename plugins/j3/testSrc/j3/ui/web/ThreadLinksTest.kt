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
import kotlinx.coroutines.async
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
  fun `mend 2 3 and 9 - LiveTab startup fallback fires only on startupFailed, never on blocked or tab limit, and cancels on navigate Stop or load`() = withHome(home.toString()) {
    val store = ThreadStore()
    val thread = store.create("/p", "claude", null, "Round the cart totals").id
    val urlA = "https://docs.pay.example/rounding"
    val urlB = "https://other.example/page"
    TalkService(
      store, home, agentName = { "Claude Code" }, deliverer = { _, _, _, _, _ -> error("message") }, levels = { Level.OFF },
      browserEnabled = { true }, browserTurn = { 1L }, browserConfirm = { _, _, _ -> true },
    ).use { talk ->
      val host = TabHost(talk = { talk }, open = { true }, ui = { EmptyCoroutineContext }, workDir = { home.toString() })

      // 1. startupFailed before page loads fires fallback once and clears it.
      var fallbacks = 0
      val tab1 = createBrowserView(
        testProject(), thread, UUID.randomUUID().toString(), urlA, agentCreated = false,
        takenOver = true, userOnly = true, engine = engine, segment = 0, segmentNow = { 0 }, host = host,
        onStartupFailure = { fallbacks++ },
      ).also(open::add)
      tab1.startupFailed("The browser could not start.")
      tab1.startupFailed("The browser could not start.")
      assertEquals(1, fallbacks, "startupFailed must fire fallback exactly once")

      // 2. blocked() warnings (refused popup, changed control, stale page, 16-tab limit) NEVER close the tab or fire fallback.
      var fallbacks2 = 0
      val tab2 = createBrowserView(
        testProject(), thread, UUID.randomUUID().toString(), urlA, agentCreated = false,
        takenOver = true, userOnly = true, engine = engine, segment = 0, segmentNow = { 0 }, host = host,
        onStartupFailure = { fallbacks2++ },
      ).also(open::add)
      tab2.blocked("Popup blocked.")
      tab2.blocked("The tab changed control. Open the link again.")
      tab2.blocked("The page changed.")
      // Open 15 sibling tabs so tab2.newTab() hits the 16-tab limit while tab2 has not loaded yet!
      val siblings = (1 until TABS_PER_THREAD).map {
        createBrowserView(
          testProject(), thread, UUID.randomUUID().toString(), "", agentCreated = false,
          takenOver = true, userOnly = true, engine = engine, segment = 0, segmentNow = { 0 }, host = host,
        ).also(open::add)
      }
      tab2.newTab()
      assertEquals("This thread has too many tabs. Close one first.", tab2.state.value.notice)
      assertEquals(0, fallbacks2, "tab-limit blocked() must never fire startup fallback")
      siblings.forEach { Disposer.dispose(it) }

      // 3. loadFailed and certificateProblem clear fallback and keep their notice in the tab.
      var fallbacks3 = 0
      val tab3 = createBrowserView(
        testProject(), thread, UUID.randomUUID().toString(), urlA, agentCreated = false,
        takenOver = true, userOnly = true, engine = engine, segment = 0, segmentNow = { 0 }, host = host,
        onStartupFailure = { fallbacks3++ },
      ).also(open::add)
      tab3.loadFailed(urlA)
      tab3.startupFailed("late failure")
      assertEquals(0, fallbacks3, "loadFailed must cancel startup fallback")

      var fallbacks4 = 0
      val tab4 = createBrowserView(
        testProject(), thread, UUID.randomUUID().toString(), urlA, agentCreated = false,
        takenOver = true, userOnly = true, engine = engine, segment = 0, segmentNow = { 0 }, host = host,
        onStartupFailure = { fallbacks4++ },
      ).also(open::add)
      tab4.certificateProblem(urlA)
      tab4.startupFailed("late failure")
      assertEquals(0, fallbacks4, "certificateProblem must cancel startup fallback")

      // 4. User navigating to a new address B cancels fallback bound to A, ends loading, shows notice, and names B.
      var fallbacks5 = 0
      val tab5 = createBrowserView(
        testProject(), thread, UUID.randomUUID().toString(), urlA, agentCreated = false,
        takenOver = true, userOnly = true, engine = engine, segment = 0, segmentNow = { 0 }, host = host,
        onStartupFailure = { fallbacks5++ },
      ).also(open::add)
      tab5.navigate(urlB)
      tab5.startupFailed("late engine failure")
      assertEquals(0, fallbacks5, "navigate(urlB) must cancel initial fallback for urlA")
      assertEquals("late engine failure", tab5.state.value.notice)
      assertFalse(tab5.state.value.loading, "startupFailed after navigate(B) must end loading")
      assertEquals(urlB, tab5.state.value.address, "startupFailed after navigate(B) must name B, the address asked for last")

      // 5. User pressing Stop cancels fallback bound to A.
      var fallbacks6 = 0
      val tab6 = createBrowserView(
        testProject(), thread, UUID.randomUUID().toString(), urlA, agentCreated = false,
        takenOver = true, userOnly = true, engine = engine, segment = 0, segmentNow = { 0 }, host = host,
        onStartupFailure = { fallbacks6++ },
      ).also(open::add)
      tab6.stop()
      tab6.startupFailed("late engine failure")
      assertEquals(0, fallbacks6, "stop() must cancel initial fallback")

      // 6. Once a page loads, startupFailed never fires fallback.
      var fallbacks7 = 0
      val tab7 = createBrowserView(
        testProject(), thread, UUID.randomUUID().toString(), urlA, agentCreated = false,
        takenOver = true, userOnly = true, engine = engine, segment = 0, segmentNow = { 0 }, host = host,
        onStartupFailure = { fallbacks7++ },
      ).also(open::add)
      engine.pages.last().arrives(urlA)
      tab7.startupFailed("late engine failure")
      assertEquals(0, fallbacks7, "loaded page must cancel startup fallback")

      // 7. Synchronous openUserLinkWith fallback when engine yields no live page still closes empty tab once.
      val closed = mutableListOf<BrowserTabFile>()
      val browsed = mutableListOf<String>()
      val emptyTab = BrowserTabFile(thread, agentCreated = false, address = urlA, tabId = "dead-1", takenOver = true, userOnly = true)
      openUserLinkWith(
        url = urlA, enabled = true, existing = null, openExisting = {},
        openTab = { emptyTab }, isLive = { false }, closeTab = { closed += it }, browse = { browsed += it },
      )
      assertEquals(listOf(emptyTab), closed)
      assertEquals(listOf(urlA), browsed)
    }
  }

  @Test
  fun `mend 1 and 6 - tooltip cache expires, never caches failures, shares one in-flight lookup, and clicks always recheck afresh`() = runBlocking {
    clearLocalPreviewCache()
    val url = "http://dev-rebind.internal:5173/cart"
    var clock = 10_000L
    var calls = 0
    var nextAnswer = LocalLookupState.LOCAL

    // 1. Tooltip lookup caches LOCAL for 60s.
    assertEquals(true, resolveLocalPreviewForTooltip(url, nowMs = { clock }) { calls++; nextAnswer })
    assertEquals(1, calls)
    clock += LOCAL_CACHE_TTL_MS - 1_000L
    assertEquals(true, resolveLocalPreviewForTooltip(url, nowMs = { clock }) { calls++; nextAnswer })
    assertEquals(1, calls, "tooltip should reuse cached answer within TTL")

    // 2. Click ALWAYS asks afresh even while tooltip cache still holds true!
    nextAnswer = LocalLookupState.REMOTE
    assertEquals(LocalLookupState.REMOTE, resolveLocalPreviewFresh(url, nowMs = { clock }) { calls++; nextAnswer })
    assertEquals(2, calls, "click must bypass tooltip cache and check DNS afresh")

    // 3. TTL expiry forces tooltip to re-resolve.
    clock += LOCAL_CACHE_TTL_MS + 1L
    assertEquals(null, knownLocalPreview(url, clock), "expired cache entry must return null")
    nextAnswer = LocalLookupState.FAILED
    assertEquals(null, resolveLocalPreviewForTooltip(url, nowMs = { clock }) { calls++; nextAnswer })
    assertEquals(3, calls)
    assertEquals(null, knownLocalPreview(url, clock), "FAILED lookup must never be cached")
    nextAnswer = LocalLookupState.LOCAL
    assertEquals(true, resolveLocalPreviewForTooltip(url, nowMs = { clock }) { calls++; nextAnswer })
    assertEquals(4, calls, "subsequent lookup after FAILED must retry")

    // 4. Fresh FAILED evicts any stale cached LOCAL entry.
    nextAnswer = LocalLookupState.FAILED
    assertEquals(LocalLookupState.FAILED, resolveLocalPreviewFresh(url, nowMs = { clock }) { calls++; nextAnswer })
    assertEquals(null, knownLocalPreview(url, clock), "fresh FAILED must evict stale cache entry")

    // 5. Concurrent tooltip + click share ONE in-flight lookup.
    clearLocalPreviewCache()
    var sharedCalls = 0
    val gate = kotlinx.coroutines.CompletableDeferred<LocalLookupState>()
    val first = async {
      resolveLocalPreviewForTooltip(url, nowMs = { clock }) {
        sharedCalls++
        gate.await()
      }
    }
    val second = async {
      resolveLocalPreviewFresh(url, nowMs = { clock }) {
        sharedCalls++
        gate.await()
      }
    }
    kotlinx.coroutines.yield()
    gate.complete(LocalLookupState.LOCAL)
    assertEquals(true, first.await())
    assertEquals(LocalLookupState.LOCAL, second.await())
    assertEquals(1, sharedCalls, "concurrent tooltip and click must share one in-flight DNS lookup")

    // 6. Disagreement between tooltip and fresh check ALWAYS takes the safe way (never J3_PREVIEW!).
    for (setting in LinkOpen.entries) {
      // Tooltip showed local preview, fresh DNS says REMOTE or FAILED -> SYSTEM (never J3_PREVIEW, and honors Cmd -> system).
      for (fresh in listOf(LocalLookupState.REMOTE, LocalLookupState.FAILED)) {
        assertEquals(LinkTarget.SYSTEM, decideLinkAfterFreshCheck(url, tooltipSawLocal = true, fresh, LinkButton.PRIMARY, false, setting, browser = true))
        assertEquals(LinkTarget.SYSTEM, decideLinkAfterFreshCheck(url, tooltipSawLocal = true, fresh, LinkButton.PRIMARY, true, setting, browser = true))
        assertEquals(LinkTarget.SYSTEM, decideLinkAfterFreshCheck(url, tooltipSawLocal = true, fresh, LinkButton.MIDDLE, false, setting, browser = true))
      }
      // Tooltip showed non-local (false), fresh DNS now says LOCAL -> never J3_PREVIEW!
      assertTrue(
        decideLinkAfterFreshCheck(url, tooltipSawLocal = false, LocalLookupState.LOCAL, LinkButton.PRIMARY, false, setting, browser = true) != LinkTarget.J3_PREVIEW,
      )
      assertTrue(
        decideLinkAfterFreshCheck(url, tooltipSawLocal = false, LocalLookupState.LOCAL, LinkButton.PRIMARY, true, setting, browser = true) != LinkTarget.J3_PREVIEW,
      )
    }
    // Agreement (or no tooltip shown) with fresh LOCAL still opens J3_PREVIEW on plain click and SYSTEM on modified click.
    assertEquals(LinkTarget.J3_PREVIEW, decideLinkAfterFreshCheck(url, tooltipSawLocal = true, LocalLookupState.LOCAL, LinkButton.PRIMARY, false, LinkOpen.SYSTEM, browser = true))
    assertEquals(LinkTarget.J3_PREVIEW, decideLinkAfterFreshCheck(url, tooltipSawLocal = null, LocalLookupState.LOCAL, LinkButton.PRIMARY, false, LinkOpen.SYSTEM, browser = true))
    assertEquals(LinkTarget.SYSTEM, decideLinkAfterFreshCheck(url, tooltipSawLocal = true, LocalLookupState.LOCAL, LinkButton.PRIMARY, true, LinkOpen.SYSTEM, browser = true))

    clearLocalPreviewCache()
  }

  @Test
  fun `mend 8 - threadLinkMenu uses quiet Kit MenuLine separator and showThreadLinkMenu respects captured MenuAnchor`() {
    val menu = threadLinkMenu(linkMenuEntries(local = false, LinkOpen.SYSTEM, browser = true, mac = true)) {}
    val components = menu.components.toList()
    assertTrue(components.none { it is javax.swing.JPopupMenu.Separator }, "must not use bright default JSeparator")
    assertTrue(components.any { it is MenuLine }, "must use quiet Kit MenuLine separator")
    // Verify MenuAnchor holds the captured click coordinates even if pointer moves elsewhere.
    val panel = javax.swing.JPanel()
    val anchor = MenuAnchor(panel, 123, 45)
    assertEquals(123, anchor.x)
    assertEquals(45, anchor.y)
    // Calling showThreadLinkMenu on a non-showing component is a safe no-op (never falls back to current pointer).
    showThreadLinkMenu(linkMenuEntries(local = false, LinkOpen.SYSTEM, browser = true, mac = true), anchor) {}
  }
}
