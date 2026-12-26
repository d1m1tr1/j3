package j3.ui.web

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.ui.JBColor
import j3.browser.BrowserDiagnostics
import j3.browser.PageSize
import j3.browser.SizeOwner
import j3.browser.SizePreset
import j3.browser.WebCommand
import j3.browser.WebEdit
import j3.browser.WebEngine
import j3.browser.WebEvents
import j3.browser.WebPage
import j3.browser.WebReply
import j3.browser.WebSpot
import j3.talk.BrowserGate
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.ui.kit.KitColor
import j3.ui.kit.KitSwing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.Dimension
import java.awt.image.BufferedImage
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities

/** #130: page size bar, menu, ownership (user holds until Reset; agent ends with turn or Take over), and Light/Dark captures. */
class PageSizeUiTest {
  private class FakePage(private val events: WebEvents) : WebPage {
    override val component: JComponent = JPanel()
    var appliedSize: PageSize? = null
    override suspend fun startAgentVisit(url: String, allowed: () -> Boolean) = true
    override fun navigate(url: String) {
      events.moved(url, 1L, fresh = true)
      events.state(url, "Coats", false, false, false, 1L)
    }
    override fun back() {}
    override fun forward() {}
    override fun reload() {}
    override fun stop() {}
    override fun find(text: String, forward: Boolean) {}
    override fun zoomTo(percent: Int) {}
    override fun developerTools() {}
    override fun holds(spot: Long) = true
    override fun edit(edit: WebEdit, spot: Long) = false
    override suspend fun screenshot(document: Long): ByteArray? = null
    override suspend fun picture(spot: Long): ByteArray? = null
    override fun download(url: String, document: Long) {}
    override fun pageSize(size: PageSize?) { appliedSize = size }
    override suspend fun perform(command: WebCommand, document: Long, allowed: () -> Boolean): WebReply = when (command) {
      is WebCommand.Resize -> {
        appliedSize = command.size
        val w = command.size?.width ?: 900
        val h = command.size?.height ?: 700
        WebReply("Page size ${if (command.size == null) "reset" else "set"} to $w × $h.")
      }
      else -> WebReply("ok")
    }
    override fun dispose() {}
  }

  private fun fakeProject(): Project = Proxy.newProxyInstance(
    Project::class.java.classLoader, arrayOf(Project::class.java),
  ) { _, method, _ ->
    when (method.name) {
      "isDisposed" -> false
      "toString" -> "FakeProject"
      "hashCode" -> 1
      "equals" -> false
      else -> null
    }
  } as Project

  @Test
  fun `agent resize sets size, ends with turn and Take over, while user size holds and blocks agent`() = runBlocking {
    var fakePage: FakePage? = null
    val engine = object : WebEngine {
      override fun open(ownerThread: String, privateProfile: Boolean, events: WebEvents): WebPage =
        FakePage(events).also { fakePage = it }
      override fun closeThread(ownerThread: String) {}
    }
    val host = TabHost(
      talk = { error("not needed") },
      open = { false },
      ui = { Dispatchers.Unconfined },
      turn = { 100L },
    )
    val tab = createBrowserView(
      fakeProject(), "t-size", "tab-size-1", "https://tern.example/coats/winter",
      agentCreated = false, engine = engine, segment = 0, segmentNow = { 0 }, offered = "https://tern.example", host = host,
    )
    try {
      val gate = BrowserGate { _, _ -> true }
      // Agent resizes to Phone (390x844); turnStartedAt is stamped from host.turn() = 100L.
      val phone = PageSize(390, 844, SizePreset.PHONE, SizeOwner.AGENT)
      val reply = tab.act("t-size", WebCommand.Resize(phone), gate) { true }
      assertFalse(reply.error, reply.text)
      assertTrue("390 × 844" in reply.text, reply.text)
      assertEquals(phone.copy(turnStartedAt = 100L), tab.state.value.pageSize)
      assertEquals(phone.copy(turnStartedAt = 100L), fakePage!!.appliedSize)

      // Queued-turn protection (#130 Finding 6): a delayed cleanup for an earlier turn (50L) does NOT clear turn 100L's size!
      browserTurnEnded("t-size", turnStartedAt = 50L)
      assertEquals(phone.copy(turnStartedAt = 100L), tab.state.value.pageSize)

      // Turn 100L ends -> agent size is cleared automatically!
      browserTurnEnded("t-size", turnStartedAt = 100L)
      assertNull(tab.state.value.pageSize)
      assertNull(fakePage!!.appliedSize)

      // Agent resizes again, then user presses Take over -> agent size is cleared!
      val desktop = PageSize(1280, 800, SizePreset.DESKTOP, SizeOwner.AGENT)
      assertFalse(tab.act("t-size", WebCommand.Resize(desktop), gate) { true }.error)
      assertEquals(desktop.copy(turnStartedAt = 100L), tab.state.value.pageSize)
      tab.takeOver()
      assertNull(tab.state.value.pageSize)

      // Resume control, then user sets Tablet (768x1024): user size holds and refuses agent resize!
      tab.resume()
      val userTablet = PageSize(768, 1024, SizePreset.TABLET, SizeOwner.USER)
      tab.setPageSize(userTablet)
      assertEquals(userTablet, tab.state.value.pageSize)
      val blocked = tab.act("t-size", WebCommand.Resize(phone), gate) { true }
      assertTrue(blocked.error)
      assertTrue("Reset" in blocked.text, blocked.text)
      assertEquals(userTablet, tab.state.value.pageSize)

      // Turn end does NOT clear user's size!
      browserTurnEnded("t-size")
      assertEquals(userTablet, tab.state.value.pageSize)

      // User resets -> size is null and agent can resize again.
      tab.setPageSize(null)
      assertNull(tab.state.value.pageSize)
      assertFalse(tab.act("t-size", WebCommand.Resize(phone), gate) { true }.error)
      assertEquals(phone.copy(turnStartedAt = 100L), tab.state.value.pageSize)
    }
    finally {
      Disposer.dispose(tab)
    }
  }

  @Test
  fun `concurrent Take over, failure, and user size pick during agent resize never leave stale agent size or overwrite user size`() = runBlocking {
    var onPerform: (suspend (WebCommand.Resize) -> WebReply)? = null
    var applied: PageSize? = null
    val engine = object : WebEngine {
      override fun open(ownerThread: String, privateProfile: Boolean, events: WebEvents): WebPage = object : WebPage {
        override val component: JComponent = JPanel()
        override suspend fun startAgentVisit(url: String, allowed: () -> Boolean) = true
        override fun navigate(url: String) {
          events.moved(url, 1L, fresh = true)
          events.state(url, "Test", false, false, false, 1L)
        }
        override fun back() {}
        override fun forward() {}
        override fun reload() {}
        override fun stop() {}
        override fun find(text: String, forward: Boolean) {}
        override fun zoomTo(percent: Int) {}
        override fun developerTools() {}
        override fun holds(spot: Long) = true
        override fun edit(edit: WebEdit, spot: Long) = false
        override suspend fun screenshot(document: Long): ByteArray? = null
        override suspend fun picture(spot: Long): ByteArray? = null
        override fun download(url: String, document: Long) {}
        override fun pageSize(size: PageSize?) { applied = size }
        override suspend fun perform(command: WebCommand, document: Long, allowed: () -> Boolean): WebReply = when (command) {
          is WebCommand.Resize -> {
            applied = command.size
            onPerform?.invoke(command) ?: WebReply("ok")
          }
          else -> WebReply("ok")
        }
        override fun dispose() {}
      }
      override fun closeThread(ownerThread: String) {}
    }
    val host = TabHost(talk = { error("not needed") }, open = { false }, ui = { Dispatchers.Unconfined }, turn = { 200L })
    val tab = createBrowserView(
      fakeProject(), "t-race", "tab-race-1", "https://tern.example/coats",
      agentCreated = false, engine = engine, segment = 0, segmentNow = { 0 }, offered = "https://tern.example", host = host,
    )
    try {
      val gate = BrowserGate { _, _ -> true }
      val phone = PageSize(390, 844, SizePreset.PHONE, SizeOwner.AGENT)
      val userTablet = PageSize(768, 1024, SizePreset.TABLET, SizeOwner.USER)

      // Finding 2a: Take over fires AFTER host changed size, BEFORE perform returns -> page is reset cleanly!
      onPerform = {
        tab.takeOver()
        WebReply("revoked", error = true)
      }
      val r1 = tab.act("t-race", WebCommand.Resize(phone), gate) { true }
      assertTrue(r1.error)
      assertNull(tab.state.value.pageSize)
      assertNull(applied)

      // Finding 2b: perform fails without Take over -> provisional ownership rolls back previousSize (null)!
      tab.resume()
      onPerform = { WebReply("CDP error", error = true) }
      val r2 = tab.act("t-race", WebCommand.Resize(phone), gate) { true }
      assertTrue(r2.error)
      assertNull(tab.state.value.pageSize)
      assertNull(applied)

      // Finding 3: user picks Tablet while agent's Phone resize is in flight -> user's Tablet is NOT overwritten!
      onPerform = {
        tab.setPageSize(userTablet)
        WebReply("Page size set to 390 × 844.")
      }
      val r3 = tab.act("t-race", WebCommand.Resize(phone), gate) { true }
      assertTrue(r3.error)
      assertEquals(userTablet, tab.state.value.pageSize)
      assertEquals(userTablet, applied)
      // Turn end keeps userTablet!
      browserTurnEnded("t-race", turnStartedAt = 200L)
      assertEquals(userTablet, tab.state.value.pageSize)
    }
    finally {
      Disposer.dispose(tab)
    }
  }

  @Test
  fun `diagnostics snapshot names pageSize when set`() {
    val diag = BrowserDiagnostics()
    val snap = diag.snapshot(diag.generation, 390, 844, PageSize(390, 844, SizePreset.PHONE, SizeOwner.AGENT))!!
    assertTrue(""""width":390""" in snap, snap)
    assertTrue(""""preset":"phone"""" in snap, snap)
    assertTrue(""""setBy":"agent"""" in snap, snap)
  }

  @Test
  fun `size bar updates controls, turns dimensions, validates 240 to 3840, and renders Light and Dark shots`() {
    SwingUtilities.invokeAndWait {
      val state = MutableStateFlow(BrowserState("https://tern.example/coats/winter"))
      val view = object : BrowserView {
        override val component: JComponent = JPanel()
        override val state = state
        override fun navigate(url: String) {}
        override fun back() {}
        override fun forward() {}
        override fun reload() {}
        override fun stop() {}
        override fun find(text: String, forward: Boolean) {}
        override fun zoom(delta: Int) {}
        override fun setPageSize(size: PageSize?) { state.value = state.value.copy(pageSize = size) }
        override fun newTab() {}
        override var onMenu: ((WebSpot) -> Unit)? = null
        override var onLeave: ((Boolean) -> Unit)? = null
        override fun still(spot: WebSpot) = true
        override fun openInTab(url: String, spot: WebSpot) = false
        override fun edit(edit: WebEdit, spot: WebSpot) = false
        override val document = 1L
        override suspend fun screenshot(document: Long): ByteArray? = null
        override suspend fun picture(spot: WebSpot): ByteArray? = null
        override fun savePicture(spot: WebSpot) = false
        override fun close() {}
        override fun developerTools() {}
        override fun takeOver() {}
        override suspend fun resume() {}
        override fun dispose() {}
      }
      val scope = CoroutineScope(Dispatchers.Unconfined)
      val panel = BrowserPanel(view, privateTab = false, scope = scope, agentName = { "Claude Code" })
      val thread = J3Thread("t1", "Round the cart totals", "/repo", "claude", null, ThreadState.WORKING, "s1", 0, 0, turnStartedAt = 1)
      panel.showThread(threadMark(thread, "t1", works = true))

      // Hidden when no page size is set.
      panel.showState(state.value)
      assertFalse(panel.sizeBar.isVisible)

      // Set Phone by user -> bar visible, Turn swaps to 844 x 390, Reset hides it.
      val phone = PageSize(390, 844, SizePreset.PHONE, SizeOwner.USER)
      view.setPageSize(phone)
      panel.showState(state.value)
      assertTrue(panel.sizeBar.isVisible)
      assertEquals("390", panel.sizeBar.widthField.text)
      assertEquals("844", panel.sizeBar.heightField.text)
      assertFalse(panel.sizeBar.setByLabel.isVisible)

      panel.sizeBar.turnButton.doClick()
      assertEquals(844 to 390, state.value.pageSize!!.width to state.value.pageSize!!.height)

      // Out-of-range number flags field invalid without overwriting valid page size.
      panel.showState(state.value)
      panel.sizeBar.widthField.text = "100"
      panel.sizeBar.widthField.postActionEvent()
      assertTrue(panel.sizeBar.widthField.invalid)
      assertEquals(844, state.value.pageSize!!.width)

      // Agent size shows "Set by Claude Code", and committing unchanged width/height keeps SizeOwner.AGENT (#130 Finding 7).
      val desktopAgent = PageSize(1280, 800, SizePreset.DESKTOP, SizeOwner.AGENT)
      view.setPageSize(desktopAgent)
      state.value = state.value.copy(control = BrowserControl.AGENT)
      panel.showState(state.value)
      panel.setSize(680, 140)
      panel.doLayout()
      assertTrue(panel.sizeBar.setByLabel.isVisible)
      assertEquals("Set by Claude Code", panel.sizeBar.setByLabel.text)
      panel.sizeBar.widthField.postActionEvent()
      assertEquals(SizeOwner.AGENT, state.value.pageSize!!.owner)

      // Narrow tab collapses preset text to icon-only.
      panel.sizeBar.show(PageSize(768, 1024, SizePreset.TABLET, SizeOwner.USER), "Claude Code", tabWidth = 340, tabHeight = 240)
      assertEquals("", panel.sizeBar.presetButton.text)
      assertEquals("Tablet", panel.sizeBar.presetButton.toolTipText)

      // Capture S1/S2 Light & Dark comparison shots when J3_SIZE_SHOTS=1.
      if (System.getenv("J3_SIZE_SHOTS") == "1") {
        val out = Path.of(System.getenv("TEST_UNDECLARED_OUTPUTS_DIR") ?: "/tmp/j3-size-shots").resolve("size")
        Files.createDirectories(out)
        val before = JBColor.isBright()
        com.intellij.openapi.util.IconLoader.activate()
        try {
          for (dark in listOf(false, true)) {
            JBColor.setDark(dark)
            val img = BufferedImage(740, 620, BufferedImage.TYPE_INT_ARGB)
            val g = img.createGraphics()
            g.color = KitSwing.color(KitColor.SurfaceFrame)
            g.fillRect(0, 0, img.width, img.height)

            fun paintPanel(y: Int, w: Int, showH: Int, pageH: Int, st: BrowserState) {
              panel.showState(st)
              panel.setSize(w, showH + pageH)
              fun layoutTree(c: java.awt.Container) {
                c.doLayout()
                for (child in c.components) if (child is java.awt.Container) layoutTree(child)
              }
              layoutTree(panel)
              val sub = g.create(24, y, w, showH)
              panel.paint(sub)
              sub.dispose()
            }

            paintPanel(16, 680, 74, 224, BrowserState("https://tern.example/coats/winter", pageSize = phone))
            paintPanel(104, 680, 108, 224, BrowserState("https://tern.example/coats/winter", control = BrowserControl.AGENT, pageSize = desktopAgent))
            paintPanel(226, 680, 74, 300, BrowserState("https://tern.example/coats/winter", pageSize = PageSize(412, 915, null, SizeOwner.USER)))
            paintPanel(314, 340, 74, 412, BrowserState("https://tern.example/coats/winter", pageSize = PageSize(768, 1024, SizePreset.TABLET, SizeOwner.USER)))

            // S1 Page size submenu alongside S2 bars.
            val submenu = javax.swing.JPopupMenu().apply {
              background = KitSwing.color(KitColor.SurfaceIsland)
              for (item in pageSizeMenuItems(phone, {}, {})) add(item)
            }
            val smSize = submenu.preferredSize
            submenu.setSize(240, smSize.height)
            submenu.doLayout()
            val smG = g.create(24, 404, 240, smSize.height)
            submenu.paint(smG)
            smG.dispose()

            g.dispose()
            val name = if (dark) "size-dark.png" else "size-light.png"
            assertTrue(ImageIO.write(img, "png", out.resolve(name).toFile()))
          }
        }
        finally {
          JBColor.setDark(!before)
        }
      }

      // Reset clears size.
      panel.sizeBar.resetButton.doClick()
      assertNull(state.value.pageSize)
      scope.cancel()
    }
  }

  @Test
  fun `B1 B2 B3 - Take over during agent Reset never restores old size, user pick revokes perform allowed, and cancel during prep rolls back`() = runBlocking {
    var onPerform: (suspend (WebCommand.Resize, () -> Boolean) -> WebReply)? = null
    var applied: PageSize? = null
    val engine = object : WebEngine {
      override fun open(ownerThread: String, privateProfile: Boolean, events: WebEvents): WebPage = object : WebPage {
        override val component: JComponent = JPanel()
        override suspend fun startAgentVisit(url: String, allowed: () -> Boolean) = true
        override fun navigate(url: String) {
          events.moved(url, 1L, fresh = true)
          events.state(url, "Test", false, false, false, 1L)
        }
        override fun back() {}
        override fun forward() {}
        override fun reload() {}
        override fun stop() {}
        override fun find(text: String, forward: Boolean) {}
        override fun zoomTo(percent: Int) {}
        override fun developerTools() {}
        override fun holds(spot: Long) = true
        override fun edit(edit: WebEdit, spot: Long) = false
        override suspend fun screenshot(document: Long): ByteArray? = null
        override suspend fun picture(spot: Long): ByteArray? = null
        override fun download(url: String, document: Long) {}
        override fun pageSize(size: PageSize?) { applied = size }
        override suspend fun perform(command: WebCommand, document: Long, allowed: () -> Boolean): WebReply = when (command) {
          is WebCommand.Resize -> onPerform?.invoke(command, allowed) ?: run { applied = command.size; WebReply("ok") }
          else -> WebReply("ok")
        }
        override fun dispose() {}
      }
      override fun closeThread(ownerThread: String) {}
    }
    val uiQueue = java.util.ArrayDeque<Runnable>()
    var deferUi = false
    val uiDispatcher = object : kotlinx.coroutines.CoroutineDispatcher() {
      override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
        if (deferUi) uiQueue.addLast(block) else block.run()
      }
    }
    val host = TabHost(talk = { error("not needed") }, open = { false }, ui = { uiDispatcher }, turn = { 300L })
    val tab = createBrowserView(
      fakeProject(), "t-b123", "tab-b123-1", "https://tern.example/coats",
      agentCreated = false, engine = engine, segment = 0, segmentNow = { 0 }, offered = "https://tern.example", host = host,
    )
    try {
      val gate = BrowserGate { _, _ -> true }
      val phone = PageSize(390, 844, SizePreset.PHONE, SizeOwner.AGENT)
      val userTablet = PageSize(768, 1024, SizePreset.TABLET, SizeOwner.USER)

      // B1a: Agent sets Phone, then starts Reset (size = null); user presses Take over while Reset runs -> must NOT restore Phone!
      onPerform = null
      assertFalse(tab.act("t-b123", WebCommand.Resize(phone), gate) { true }.error)
      assertEquals(phone.copy(turnStartedAt = 300L), tab.state.value.pageSize)
      onPerform = { _, _ ->
        tab.takeOver()
        WebReply("revoked", error = true)
      }
      val rTakeOverReset = tab.act("t-b123", WebCommand.Resize(null), gate) { true }
      assertTrue(rTakeOverReset.error)
      assertNull(tab.state.value.pageSize, "Take over during agent Reset must never restore previous Phone size")
      assertNull(applied)

      // B1b: Agent sets Phone, then starts Reset; turn ends while Reset runs -> must NOT restore Phone!
      tab.resume()
      onPerform = null
      assertFalse(tab.act("t-b123", WebCommand.Resize(phone), gate) { true }.error)
      onPerform = { _, _ ->
        browserTurnEnded("t-b123", turnStartedAt = 300L)
        WebReply("turn ended", error = true)
      }
      val rTurnEndReset = tab.act("t-b123", WebCommand.Resize(null), gate) { true }
      assertTrue(rTurnEndReset.error)
      assertNull(tab.state.value.pageSize, "turn end during agent Reset must never restore previous Phone size")
      assertNull(applied)

      // B2: User picks Tablet right after prep -> the allowed() passed to perform MUST immediately become false!
      var allowedAfterUserPick = true
      onPerform = { _, allowed ->
        tab.setPageSize(userTablet)
        allowedAfterUserPick = allowed()
        WebReply("would have applied", error = !allowedAfterUserPick)
      }
      val rUserPick = tab.act("t-b123", WebCommand.Resize(phone), gate) { true }
      assertFalse(allowedAfterUserPick, "user pick must immediately revoke resize allowed() before Chromium host/emulation runs")
      assertTrue(rUserPick.error)
      assertEquals(userTablet, tab.state.value.pageSize)

      // Reset user size, then B3: cancellation right as prep returns (after EDT set provisional Phone) must roll back!
      tab.setPageSize(null)
      onPerform = null
      deferUi = true
      val pendingResumes = java.util.ArrayDeque<Runnable>()
      val manualCaller = object : kotlinx.coroutines.CoroutineDispatcher() {
        override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { pendingResumes.addLast(block) }
      }
      val cancelScope = CoroutineScope(manualCaller)
      var cancelled = false
      val job = cancelScope.launch {
        try {
          tab.act("t-b123", WebCommand.Resize(phone), gate) { true }
        }
        catch (_: kotlinx.coroutines.CancellationException) {
          cancelled = true
        }
      }
      // Step 1: act() suspends at withContext(host.ui()), enqueuing the EDT prep block on uiQueue.
      pendingResumes.removeFirst().run()
      assertEquals(1, uiQueue.size, "prep must be queued on UI dispatcher")
      // Step 2: EDT prep runs, writing provisional Phone and enqueuing resume back onto manualCaller.
      uiQueue.removeFirst().run()
      assertEquals(phone.copy(turnStartedAt = 300L), tab.state.value.pageSize, "prep must have written provisional Phone before cancellation")
      // Step 3: caller is cancelled right as withContext(host.ui()) is returning!
      job.cancel(kotlinx.coroutines.CancellationException("timeout right after prep"))
      while (pendingResumes.isNotEmpty() || uiQueue.isNotEmpty()) {
        while (pendingResumes.isNotEmpty()) pendingResumes.removeFirst().run()
        while (uiQueue.isNotEmpty()) uiQueue.removeFirst().run()
      }
      deferUi = false
      cancelScope.cancel()
      assertTrue(cancelled, "act() must observe cancellation when cancelled right after prep")
      assertNull(tab.state.value.pageSize, "cancellation during prep must roll back provisional agent size")
      assertNull(applied)
    }
    finally {
      Disposer.dispose(tab)
    }
  }

  @Test
  fun `Gap 7 - focused untouched width field does not overwrite a newer agent size on focus lost`() {
    SwingUtilities.invokeAndWait {
      val picked = mutableListOf<PageSize?>()
      var focusedBox: NumberBox? = null
      val bar = PageSizeBar(onPick = { picked.add(it) }, onOwn = {}, isFocused = { it === focusedBox })
      val phone = PageSize(390, 844, SizePreset.PHONE, SizeOwner.AGENT)
      val desktop = PageSize(1280, 800, SizePreset.DESKTOP, SizeOwner.AGENT)
      bar.show(phone, "Claude Code", 680, 480)
      assertEquals("390", bar.widthField.text)

      // User focuses widthField WITHOUT editing it while agent changes size from Phone to Desktop!
      focusedBox = bar.widthField
      bar.show(desktop, "Claude Code", 680, 480)
      assertEquals("1280", bar.widthField.text, "untouched focused field must sync with newer agent size")
      focusedBox = null
      bar.widthField.dispatchEvent(java.awt.event.FocusEvent(bar.widthField, java.awt.event.FocusEvent.FOCUS_LOST))
      assertTrue(picked.isEmpty(), "untouched field on focusLost must not claim size for user")

      // If user DOES edit widthField while focused, a newer agent size preserves their draft and focusLost commits their edit.
      bar.show(phone, "Claude Code", 680, 480)
      focusedBox = bar.widthField
      bar.widthField.text = "500"
      bar.show(desktop, "Claude Code", 680, 480)
      assertEquals("500", bar.widthField.text, "edited focused field keeps user draft")
      focusedBox = null
      bar.widthField.postActionEvent()
      assertEquals(1, picked.size)
      assertEquals(500, picked.single()!!.width)
      assertEquals(SizeOwner.USER, picked.single()!!.owner)
    }
  }

  @Test
  fun `B7 - trial commands are restricted to dev home only`() {
    assertTrue(j3.dev.devOnlyProblem("page-size-trial", "/Users/tester/.j3", "/Users/tester") != null)
    assertTrue(j3.dev.devOnlyProblem("links-tabs-trial", "/Users/tester/.j3", "/Users/tester") != null)
    assertNull(j3.dev.devOnlyProblem("page-size-trial", "/Users/tester/.j3-dev-nav", "/Users/tester"))
  }

  @Test
  fun `Mend 4 - TalkService stopped with null turnStartedAt does not clear a newer turn page size`() = j3.withTempHome {
    val home = j3.J3Paths.home()
    val store = j3.threads.ThreadStore()
    val threadId = store.create("/repo", "claude", null, "Stop race").id
    val cleared = mutableListOf<Pair<String, Long?>>()
    j3.talk.TalkService(
      store, home, agentName = { "Claude Code" },
      deliverer = { _, _, _, _, _ -> error("not used") },
      levels = { j3.talk.Level.OFF },
      browserTurnEnded = { id, turnAt -> cleared += id to turnAt },
    ).use { talk ->
      // Turn A already ended before Stop read turnStartedAt -> started is null -> must NOT call browserTurnEnded!
      talk.stopped(threadId, null)
      assertTrue(cleared.isEmpty(), "stopped(threadId, null) must not clear page size of a newer turn: $cleared")

      // Turn A still running when Stop read turnStartedAt=100L -> passes 100L so only turn 100L is cleared!
      talk.stopped(threadId, 100L)
      assertEquals(listOf(threadId to 100L), cleared)
    }
  }
}
