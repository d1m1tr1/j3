package j3.ui.web

import com.intellij.openapi.util.Disposer
import j3.browser.WebCommand
import j3.talk.BrowserGate
import j3.talk.Level
import j3.talk.TalkService
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.ui.FocusKind
import j3.ui.J3Key
import j3.ui.chat.threadOfTab
import j3.ui.promote
import j3.palette.isPaletteCommand
import j3.withHome
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID
import kotlin.coroutines.EmptyCoroutineContext

/** #124: a browser tab opened by hand starts in the user's hands, works without a thread, and has `+` and ⌘T. */
class BrowserTabByHandTest {
  @TempDir lateinit var home: Path
  private val engine = TestEngine(live = true)
  private val open = mutableListOf<LiveTab>()
  private val page: TestPage get() = engine.pages.last()

  @AfterEach
  fun close() = open.forEach { if (it.isLive) Disposer.dispose(it) }

  private fun withTabs(test: suspend (ThreadStore, String, TalkService, MutableList<NewTab>) -> Unit) = withHome(home.toString()) {
    val store = ThreadStore()
    val thread = store.create("/p", "claude", null, "Round the cart totals").id
    val opened = mutableListOf<NewTab>()
    TalkService(
      store, home, agentName = { "Claude Code" }, deliverer = { _, _, _, _, _ -> error("message") }, levels = { Level.OFF },
      browserEnabled = { true }, browserTurn = { 1L }, browserConfirm = { _, _, _ -> true },
    ).use { talk ->
      runBlocking { test(store, thread, talk, opened) }
    }
  }

  private fun openTab(
    owner: String, talk: TalkService, opened: MutableList<NewTab>,
    takenOver: Boolean = true, userOnly: Boolean = true, agentCreated: Boolean = false,
  ): LiveTab {
    val host = TabHost(talk = { talk }, open = { opened += it; true }, ui = { EmptyCoroutineContext }, workDir = { home.toString() })
    return createBrowserView(
      testProject(), owner, UUID.randomUUID().toString(), "", agentCreated = agentCreated,
      takenOver = takenOver, userOnly = userOnly, engine = engine, segment = 0, segmentNow = { 0 }, host = host,
    ).also(open::add)
  }

  @Test
  fun `a new user-opened tab is hidden from agents and refuses actions until shared`() = withTabs { _, thread, talk, opened ->
    val tab = openTab(thread, talk, opened, takenOver = true, userOnly = true)
    assertTrue(tab.state.value.userOnly)
    assertEquals(BrowserControl.USER, tab.state.value.control)
    page.arrives("https://tern.example/coats/winter")
    assertFalse(tab.available(thread), "absent from browser_list before Share")
    val gate = BrowserGate { _, _ -> true }
    assertTrue(tab.act(thread, WebCommand.Read, gate) { true }.error)
    assertTrue(tab.act(thread, WebCommand.Click("a"), gate) { true }.error)

    // After Share (resume), the tab is shared and available to the agent.
    tab.resume()
    assertEquals(BrowserControl.NONE, tab.state.value.control)
    assertFalse(tab.state.value.userOnly)
    assertTrue(tab.available(thread))
    assertFalse(tab.act(thread, WebCommand.Read, gate) { true }.error)
  }

  @Test
  fun `new tab from a shared tab starts in the user's hands`() = withTabs { _, thread, talk, opened ->
    val shared = openTab(thread, talk, opened, takenOver = false, userOnly = false)
    shared.newTab()
    assertEquals(listOf(NewTab("", agentCreated = false, takenOver = true, segment = 0, offered = false, userOnly = true)), opened)
  }

  @Test
  fun `a tab without a thread never becomes available to any agent and cannot be shared`() = withTabs { _, thread, talk, opened ->
    val tab = openTab(NO_THREAD_OWNER, talk, opened, takenOver = true, userOnly = true)
    page.arrives("https://tern.example/coats/winter")
    assertFalse(hasThread(NO_THREAD_OWNER))
    assertFalse(tab.available(thread))
    assertFalse(tab.available(NO_THREAD_OWNER))
    tab.resume()
    assertEquals(BrowserControl.USER, tab.state.value.control)
    assertFalse(tab.available(thread))
    assertFalse(tab.available(NO_THREAD_OWNER))
  }

  @Test
  fun `no-thread tab says No thread everywhere, never was deleted, and disables thread actions`() {
    assertEquals("No thread", threadMarkTip(null, "Claude Code", noThread = true))
    assertEquals("No thread", threadMarkSaid(null, "Claude Code", noThread = true))
    assertEquals("Winter coats, No thread", tabSaid("Winter coats", null, noThread = true))
    assertEquals("The thread of this tab was deleted", threadMarkTip(null, "Claude Code", noThread = false))

    val tip = browserTabTip(TabSeen("Winter coats", "https://tern.example/coats", null, null, "Claude Code", user = true, noThread = true), dark = false).toString()
    assertTrue("No thread" in tip, tip)
    assertFalse("control" in tip || "Only you" in tip, tip)

    val noThreadFile = BrowserTabFile(NO_THREAD_OWNER, false, "https://tern.example/coats", "tab-1", takenOver = true, userOnly = true)
    assertNull(threadOfTab(noThreadFile))

    val host = BrowserTabHost(
      thread = { null }, live = { true }, reload = {}, newTab = {}, openThread = {},
      files = { listOf(noThreadFile) }, close = {}, copy = {},
    )
    val threadRow = TabRow.THREAD.look(noThreadFile, host)!!
    assertFalse(threadRow.enabled)
    assertEquals("No thread", threadRow.tip)
    val closeAllRow = TabRow.CLOSE_ALL.look(noThreadFile, host)!!
    assertFalse(closeAllRow.enabled)
  }

  @Test
  fun `action owner, plus menu entries, palette visibility and Cmd-T focus rules`() {
    assertEquals("t-1", newTabOwner("t-1"))
    assertEquals(NO_THREAD_OWNER, newTabOwner(null))
    assertEquals(NO_THREAD_OWNER, newTabOwner(""))
    assertEquals(NO_THREAD_OWNER, newTabOwner(NO_THREAD_OWNER))

    assertEquals(listOf(TabsAddKind.THREAD, TabsAddKind.BROWSER), tabsAddEntries(browserEnabled = true))
    assertEquals(listOf(TabsAddKind.THREAD), tabsAddEntries(browserEnabled = false))

    assertEquals(J3Key.NEW_BROWSER_TAB, J3Key.of("j3.NewBrowserTab"))
    assertTrue(promote(true, J3Key.NEW_BROWSER_TAB, FocusKind.CHAT))
    assertTrue(promote(true, J3Key.NEW_BROWSER_TAB, FocusKind.OTHER))
    assertFalse(promote(true, J3Key.NEW_BROWSER_TAB, FocusKind.TERMINAL))
    assertFalse(promote(true, J3Key.NEW_BROWSER_TAB, FocusKind.TEXT_EDITOR))
    assertFalse(promote(true, J3Key.NEW_BROWSER_TAB, FocusKind.DIFF))

    assertTrue(isPaletteCommand("j3.NewBrowserTab", "New Browser Tab"))
    assertFalse(isPaletteCommand("j3.EditorTabsAdd", "New Tab"))
  }

  @Test
  fun `control bar stays hidden while empty, shows Only you use this tab with Share once loaded, and hides for no thread`() {
    val empty = controlStripLook(BrowserState(address = "", control = BrowserControl.USER, userOnly = true), "Claude Code", noThread = false, gone = false, works = false)
    assertNull(empty)

    val loaded = controlStripLook(BrowserState(address = "https://tern.example/coats", control = BrowserControl.USER, userOnly = true), "Claude Code", noThread = false, gone = false, works = false)
    assertEquals("Only you use this tab", loaded!!.text)
    assertEquals("Share with Claude Code", loaded.button)

    val noThreadLoaded = controlStripLook(BrowserState(address = "https://tern.example/coats", control = BrowserControl.USER, userOnly = true), "Claude Code", noThread = true, gone = false, works = false)
    assertNull(noThreadLoaded)

    val takenOver = controlStripLook(BrowserState(address = "https://tern.example/coats", control = BrowserControl.USER, userOnly = false), "Claude Code", noThread = false, gone = false, works = false)
    assertEquals("You control this tab · tern.example", takenOver!!.text)
    assertEquals("Resume", takenOver.button)
  }

  @Test
  fun `mend 2 3 4 - user popups, openInTab, beside, and agent change keep tabs private and userOnly until Share`() = withTabs { _, thread, talk, opened ->
    // Mend 2: from a user-opened tab that was shared (control=NONE, !agentCreated), popup and openInTab open as userOnly!
    val shared = openTab(thread, talk, opened, takenOver = false, userOnly = false, agentCreated = false)
    page.arrives("https://tern.example/coats")
    val ticket = shared.popupTicket(gesture = true)!!
    shared.popup("https://tern.example/new", ticket)
    assertEquals(NewTab("https://tern.example/new", agentCreated = false, takenOver = true, segment = 0, offered = false, userOnly = true), opened.last())
    opened.clear()
    val spot = j3.browser.WebSpot(5, 5, "https://tern.example/b", null, false, "", false, emptySet(), page.document, id = 1)
    shared.openInTab("https://tern.example/b", spot)
    assertEquals(NewTab("https://tern.example/b", agentCreated = false, takenOver = true, segment = 0, offered = false, userOnly = true), opened.last())

    // Mend 4: agent change (takeOver) on a userOnly tab preserves userOnly = true!
    val priv = openTab(thread, talk, opened, takenOver = true, userOnly = true, agentCreated = false)
    page.arrives("https://tern.example/account")
    priv.takeOver()
    assertTrue(priv.state.value.userOnly, "takeOver must not clear userOnly")
    opened.clear()
    val privTicket = priv.popupTicket(gesture = true)!!
    priv.popup("https://tern.example/sub", privTicket)
    assertTrue(opened.last().userOnly, "popup from private tab must keep userOnly")

    // Mend 3: typing an address over a local HTML file opens as userOnly with offered = true!
    val file = java.nio.file.Files.writeString(home.resolve("note.html"), "<p>hi</p>")
    val local = LocalHtml.from(file, home.toString())!!
    val fileHost = TabHost(talk = { talk }, open = { opened += it; true }, ui = { EmptyCoroutineContext }, workDir = { home.toString() })
    val localTab = createBrowserView(
      testProject(), thread, UUID.randomUUID().toString(), local.url, agentCreated = false, local = local,
      takenOver = false, userOnly = false, engine = engine, segment = 0, segmentNow = { 0 }, host = fileHost,
    ).also(open::add)
    page.arrives(local.url)
    opened.clear()
    localTab.navigate("https://tern.example/public")
    assertEquals(
      listOf(NewTab("https://tern.example/public", agentCreated = false, takenOver = true, segment = 0, offered = true, userOnly = true)),
      opened,
    )
  }

  @Test
  fun `mend 11 - Cmd-T in j3 Terminal prefers WindowKeyAction over j3 NewBrowserTab`() {
    val order = j3.ui.keyOrder(
      actionIds = listOf("j3.NewBrowserTab", null),
      focus = FocusKind.TERMINAL,
      ofWindow = listOf(1),
    )!!
    assertEquals(listOf(1), order.first)
    // Even without a WindowKeyAction, NewBrowserTab is not promoted in TERMINAL focus.
    assertFalse(promote(true, J3Key.NEW_BROWSER_TAB, FocusKind.TERMINAL))
  }

  @Test
  fun `mend 12 - plugin xml registers NewBrowserTab first in EditorTabsEntryPoint with a separator`() {
    val xml = javaClass.classLoader.getResources("META-INF/plugin.xml").toList()
      .map { it.readText() }
      .first { "j3.NewBrowserTab" in it }
    assertTrue("""group-id="EditorTabsEntryPoint" anchor="first"""" in xml, "EditorTabsEntryPoint missing")
    assertTrue("""<reference ref="j3.NewBrowserTab"/>""" in xml, "j3.NewBrowserTab reference missing")
  }
}
