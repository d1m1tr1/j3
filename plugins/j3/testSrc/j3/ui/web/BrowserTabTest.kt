package j3.ui.web

import j3.browser.WebEdit
import j3.browser.WebSpot
import j3.threads.ThreadState
import j3.ui.RowAct
import j3.ui.rowMenu
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import javax.swing.JButton
import javax.swing.JPanel
import javax.swing.SwingUtilities

class BrowserTabTest {
  @TempDir lateinit var folder: Path

  @Test
  fun tabsKeepSeparateIdsAndNeverPutTheAddressInAFileName() {
    val address = "https://example.org/a?token=SECRET"
    val first = BrowserTabFile("t", false, address)
    val second = BrowserTabFile("t", true, address, segment = 2)
    assertEquals(0 to 2, first.segment to second.segment)
    assertFalse(first.tabId == second.tabId)
    assertFalse(first.name.contains("SECRET"))
    assertFalse(first.caption.contains("SECRET"))
    assertTrue(second.agentCreated)
  }

  private fun withPanel(ofFile: Boolean = true, test: (BrowserPanel, MutableStateFlow<BrowserState>, List<String>) -> Unit) = SwingUtilities.invokeAndWait {
    val scope = CoroutineScope(Dispatchers.Unconfined)
    val events = mutableListOf<String>()
    val view = object : BrowserView {
      override val component = JPanel()
      override val state = MutableStateFlow(BrowserState())
      override fun navigate(url: String) { events += url }
      override fun reload() { events += "reload" }
      override fun stop() { events += "stop" }
      override fun takeOver() { events += "take" }
      override suspend fun resume() {
        events += "resume"
        answer?.await()
      }
      override fun back() { events += "back" }
      override fun forward() { events += "forward" }
      override fun developerTools() { events += "tools" }
      override var onMenu: ((WebSpot) -> Unit)? = null
      override var onLeave: ((Boolean) -> Unit)? = null
      override fun still(spot: WebSpot) = (spot.document == 1L).also { if (!it) events += "changed" }
      override fun openInTab(url: String, spot: WebSpot) = still(spot).also { if (it) events += "tab $url" }
      override fun edit(edit: WebEdit, spot: WebSpot) = still(spot).also { if (it) events += "$edit" }
      override fun savePicture(spot: WebSpot) = still(spot).also { if (it) events += "save ${spot.picture}" }
      override var document = 1L
      override suspend fun screenshot(document: Long) = shot.takeIf { document == this.document }.also { shots = { this.document++ } }
      override suspend fun picture(spot: WebSpot) = shot?.plus(4)
      override fun newTab() { events += "new" }
      override fun close() { events += "close" }
      override fun zoom(delta: Int) { state.value = state.value.copy(zoom = zoomAfter(state.value.zoom, delta)) }
      override fun find(text: String, forward: Boolean) {}
      override fun dispose() {}
    }
    try {
      test(BrowserPanel(view, ofFile, scope, showFile = { events += "file $it" }, motion = { null },
                        showCard = { card, _ -> cards += card; { events += "close" } }, say = { _, words -> said += words }, ofFile = ofFile, home = { folder }, messages = messages, copyPicture = { copied += it.size }, agentName = { "Claude Code" }, openThread = { events += "thread" }), view.state, events)
    }
    finally {
      scope.cancel()
    }
  }

  /** The answer that Resume waits for; null when nothing is asked. */
  private var answer: kotlinx.coroutines.CompletableDeferred<Unit>? = null
  /** Gives the page of the view another number. */
  private var shots: () -> Unit = {}
  private var shot: ByteArray? = byteArrayOf(1, 2, 3)
  private val copied = mutableListOf<Int>()
  private var thread: j3.threads.J3Thread? = j3.threads.J3Thread("t", "Hello", "/x", "codex", null, ThreadState.IDLE, null, 0, 0)
  private val added = mutableListOf<String>()
  private val messages = PageToMessage({ thread }, { added += "quote ${it.title}: ${it.text}"; true }, { added += "link $it" }, { added += "file ${it.fileName}" }) { added += "open" }
  private val cards = mutableListOf<PageCardView>()
  private val said = mutableListOf<String>()

  @Test
  fun `a tab on its way to its first address shows it, and Stop ends the ring`() {
    val waiting = wanted(BrowserState(), "https://tern.example/")
    assertEquals(BrowserState("https://tern.example/", loading = true, loaded = false), waiting)
    assertEquals(PageMark.LOADING, pageMark(waiting, file = false, edited = false))
    val stopped = wanted(BrowserState(stopped = true), "https://tern.example/")
    assertFalse(stopped.loading)
    assertEquals(PageMark.NEW, pageMark(stopped, file = false, edited = false))
    assertFalse(wanted(BrowserState(notice = "x"), "https://tern.example/").loading)
    val there = BrowserState("https://tern.example/a")
    assertEquals(there, wanted(there, "https://tern.example/"))
    assertEquals(BrowserState(), wanted(BrowserState(), ""))
  }

  private fun parts(root: java.awt.Container): List<java.awt.Component> =
    root.components.flatMap { listOf(it) + if (it is java.awt.Container) parts(it) else emptyList() }

  @Test
  fun toolbarCanInvalidateWhileSwingMeasuresItsChildren() = withPanel { panel, _, _ ->
    val header = (panel.layout as java.awt.BorderLayout).getLayoutComponent(java.awt.BorderLayout.NORTH) as JPanel
    header.add(object : JPanel() {
      override fun getPreferredSize(): java.awt.Dimension {
        header.invalidate()
        return java.awt.Dimension(10, 20)
      }
    })
    panel.setSize(664, 450)
    panel.doLayout()
    assertTrue(header.height >= 20)
  }

  private fun px(n: Int) = com.intellij.util.ui.JBUI.scale(n)

  private fun BrowserPanel.sized(width: Int) {
    fun layout(root: java.awt.Container) {
      root.doLayout()
      root.components.filterIsInstance<java.awt.Container>().forEach(::layout)
    }
    setSize(px(width), px(570))
    repeat(3) { layout(this) }
  }

  private fun BrowserPanel.field() = parts(this).filterIsInstance<AddressField>().single()
  private fun BrowserPanel.box() = parts(this).filterIsInstance<AddressBox>().single()
  private fun BrowserPanel.button(name: String) = parts(this).filterIsInstance<JButton>().single { it.toolTipText == name }

  /** A test has no window that can have the focus: the field hears what it would hear from one. */
  private fun AddressField.focus(on: Boolean, temporary: Boolean = false, cause: java.awt.event.FocusEvent.Cause = java.awt.event.FocusEvent.Cause.ACTIVATION) {
    val event = java.awt.event.FocusEvent(this, if (on) java.awt.event.FocusEvent.FOCUS_GAINED else java.awt.event.FocusEvent.FOCUS_LOST, temporary, null, cause)
    for (listener in focusListeners) if (on) listener.focusGained(event) else listener.focusLost(event)
  }

  private val longAddress = "http://127.0.0.1:8765/2026-12-23-message-suggestions/MessageSuggestions.html"

  @Test
  fun `the bar has the same height for a short and a long address at every width`() = withPanel { panel, _, _ ->
    val more = panel.button("More browser actions")
    for (url in listOf("http://localhost:5173", longAddress, "https://example.org/" + "x".repeat(4000))) {
      panel.showState(BrowserState(address = url))
      for (width in listOf(664, 480, 400, 256)) {
        panel.sized(width)
        assertEquals(px(28), panel.box().height, "$width")
        assertEquals(px(40), panel.box().parent.parent.height, "$width")
        assertTrue(panel.field().height <= px(28) && panel.field().width > 0)
        val edge = SwingUtilities.convertPoint(more, more.width, 0, panel).x
        assertTrue(more.isVisible && more.width == px(28) && more.height == px(28) && edge <= panel.width)
      }
    }
  }

  @Test
  fun `each part leaves the bar at its width, and what left is in the menu`() = withPanel { panel, _, _ ->
    panel.showState(BrowserState(address = longAddress))
    val all = listOf("Back", "Forward", "Reload", "Open in system browser", "Developer tools")
    for ((width, names) in listOf(560 to all, 439 to all.take(3), 339 to listOf("Reload"), 299 to emptyList())) {
      panel.sized(width)
      assertEquals(names, all.filter { panel.button(it).isVisible }, "$width")
      val rows = panel.menu(null).rows().map { it.text }
      assertTrue(rows.containsAll(all - names.toSet()), "$width")
      assertEquals(width < 340, "Back" in rows, "$width")
    }
  }

  private fun java.awt.Container.rows() = components.filterIsInstance<javax.swing.JMenuItem>()
  private fun BrowserPanel.row(words: String, saved: BrowserEntries? = null) = menu(saved).rows().single { it.text == words }

  @Test
  fun `the rows of the menu do what they say in this tab`() = withPanel(ofFile = false) { panel, _, events ->
    panel.showState(BrowserState(shop, back = true))
    panel.sized(256)
    for (words in listOf("Back", "New tab", "Reload", "Developer tools", "Close tab")) panel.row(words).doClick(0)
    assertEquals(listOf("back", "new", "reload", "tools", "close"), events)
    assertFalse(panel.row("Forward").isEnabled)
  }

  @Test
  fun `the zoom row stays open, and its keys and those of the bar change one number`() = withPanel(ofFile = false) { panel, flow, _ ->
    fun show() = panel.showState(flow.value)
    flow.value = BrowserState(shop)
    show()
    val row = panel.row("Zoom") as ZoomRow
    fun key(code: Int) = java.awt.event.KeyEvent(row, java.awt.event.KeyEvent.KEY_PRESSED, 0, 0, code, java.awt.event.KeyEvent.CHAR_UNDEFINED)
    val manager = javax.swing.MenuSelectionManager.defaultManager()
    fun press(code: Int) = key(code).also { row.processKeyEvent(it, arrayOf(row), manager) }.isConsumed
    assertFalse(press(java.awt.event.KeyEvent.VK_RIGHT), "another row is chosen")
    row.isArmed = true
    assertTrue(press(java.awt.event.KeyEvent.VK_RIGHT))
    assertEquals(110, flow.value.zoom)
    assertEquals("Zoom 110 percent", row.accessibleContext.accessibleName)
    val plus = javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_EQUALS, java.awt.event.InputEvent.META_DOWN_MASK)
    panel.actionMap.get(panel.getInputMap(javax.swing.JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).get(plus)).actionPerformed(java.awt.event.ActionEvent(panel, 0, ""))
    assertEquals(125, flow.value.zoom)
    press(java.awt.event.KeyEvent.VK_LEFT)
    assertEquals(110, flow.value.zoom)
    assertTrue(press(java.awt.event.KeyEvent.VK_ENTER))
    assertEquals(100, flow.value.zoom)
    assertFalse(press(java.awt.event.KeyEvent.VK_DOWN), "the arrows still leave the row")
    row.setSize(px(328), row.preferredSize.height)
    fun click(x: Int, y: Int = 8) = row.dispatchEvent(java.awt.event.MouseEvent(row, java.awt.event.MouseEvent.MOUSE_RELEASED, 0, 0, x, y, 1, false, java.awt.event.MouseEvent.BUTTON1))
    click(row.width - px(16))
    assertEquals(110, flow.value.zoom)
    click(row.width - px(44))
    assertEquals(100, flow.value.zoom, "a press on the number")
    click(px(20))
    assertEquals(100, flow.value.zoom, "its name does nothing")
    for (y in listOf(-1, row.height)) click(row.width - px(16), y)
    assertEquals(100, flow.value.zoom, "the pointer left the row before it was released")
  }

  private fun spot(document: Long = 1) =
    WebSpot(10, 10, "https://tern.example/b", "https://tern.example/p.png", true, "example.com", false, WebEdit.entries.toSet(), document, 7)

  @Test
  fun `the rows of a right click act on what was under it`() = withPanel(ofFile = false) { panel, _, events ->
    panel.showState(BrowserState(shop, back = true))
    fun press(spot: WebSpot, words: String) = panel.pageMenu(spot).rows().single { it.text == words }.doClick(0)
    press(spot(), "Open link in new tab")
    press(spot(), "Open picture in new tab")
    press(spot(), "Save picture…")
    val text = spot().copy(link = null, picture = null, hasPicture = false)
    press(text, "Copy")
    press(text, "Search the web for “example.com”")
    press(text.copy(field = true), "Select all")
    press(text.copy(selection = ""), "Back")
    assertEquals(listOf("tab https://tern.example/b", "tab https://tern.example/p.png", "save https://tern.example/p.png", "COPY", "tab https://www.google.com/search?q=example.com", "SELECT_ALL", "back"), events)
    events.size.let { before ->
      press(spot(document = 0), "Copy link address")
      press(text.copy(selection = "", document = 0), "Back")
      assertEquals(listOf("changed", "changed"), events.drop(before))
    }
  }

  @Test
  fun `text, a link and a screenshot go into the message, from the page and from the three dots`() = withPanel(ofFile = false) { panel, _, _ ->
    panel.showState(BrowserState(shop, title = "Shop"))
    fun press(spot: WebSpot, words: String) = panel.pageMenu(spot).rows().single { it.text == words }.doClick(0)
    val none = spot().copy(link = null, picture = null, hasPicture = false, selection = "")
    press(none.copy(selection = "Free repairs."), "Add to message")
    press(spot(), "Add link to message")
    assertEquals(listOf("quote Shop · localhost:5173: Free repairs.", "open", "link https://tern.example/b", "open"), added)
    added.clear()
    panel.row("Copy screenshot").doClick(0)
    assertEquals(listOf(3), copied)
    fun lines() = parts(panel).filterIsInstance<javax.swing.JLabel>().filter { it.parent.isVisible }.mapNotNull { it.text }
    press(spot(), "Copy picture")
    assertEquals(listOf(3, 4), copied)
    copied.clear()
    copied += 0
    shot = null
    panel.row("Copy screenshot").doClick(0)
    assertTrue("j3 could not take the picture. Try again." in lines())
    // The page goes while the menu is open.
    shot = byteArrayOf(1)
    val open = panel.menu(BrowserEntries(bookmarks = listOf(shop))).rows()
    shots()
    panel.showState(BrowserState(orders))
    open.single { it.text == "Add screenshot to message" }.doClick(0)
    assertTrue("The page changed." in lines())
    open.single { it.text == "Remove bookmark" }.doClick(0)
    press(spot(document = 0).copy(selection = "x"), "Add link to message")
    assertTrue(added.isEmpty() && copied.size == 1)
    thread = null
    assertFalse(panel.row("Add screenshot to message").isEnabled)
    assertTrue(panel.row("Copy screenshot").isEnabled)
  }

  @Test
  fun `bookmarks and history open lists, in groups of twelve`() = withPanel(ofFile = false) { panel, _, events ->
    panel.showState(BrowserState(shop))
    panel.sized(672)
    val saved = BrowserEntries(history = (1..14).map { "https://tern.example/$it" }, bookmarks = listOf(shop))
    assertEquals("Remove bookmark", panel.menu(saved).rows()[5].text)
    val history = panel.row("History", saved) as javax.swing.JMenu
    val rows = history.popupMenu.rows()
    assertEquals(12, rows.count { it.text.startsWith("https://") })
    assertEquals(listOf("More", "Clear history"), rows.drop(12).map { it.text })
    assertEquals(2, (rows[12] as javax.swing.JMenu).popupMenu.rows().size)
    rows[2].doClick(0)
    assertEquals(listOf("https://tern.example/3"), events)
    val bookmark = (panel.row("Bookmarks", saved) as javax.swing.JMenu).popupMenu.rows().single() as javax.swing.JMenu
    assertEquals(listOf("Open", "Remove bookmark"), bookmark.popupMenu.rows().map { it.text })
    assertFalse(panel.row("Bookmarks", BrowserEntries()).isEnabled || panel.row("History", BrowserEntries()).isEnabled)
  }

  @Test
  fun `a change of theme gives the address no frame of its own`() = withPanel { panel, _, _ ->
    val field = panel.field()
    javax.swing.UIManager.getDefaults().let { ui ->
      val was = ui["TextField.border"]
      ui["TextField.border"] = javax.swing.plaf.BorderUIResource(javax.swing.border.LineBorder(java.awt.Color.RED, 5))
      try { field.updateUI() } finally { ui["TextField.border"] = was }
    }
    assertEquals(java.awt.Insets(0, 0, 0, 0), field.insets)
  }

  @Test
  fun `a download asks whether, then where, and no more once its page is gone`() {
    val file = java.nio.file.Path.of("/tmp/four.png")
    fun ask(yes: Boolean = true, picks: java.nio.file.Path? = file, goneAfter: Int = 9): Pair<java.nio.file.Path?, List<String>> {
      val asked = ArrayList<String>()
      return placeOfDownload({ asked.size < goneAfter }, { asked += "whether"; yes }, { asked += "where"; picks }) to asked
    }
    assertEquals(file to listOf("whether", "where"), ask())
    assertEquals(null to listOf("whether"), ask(yes = false))
    assertEquals(null to listOf("whether", "where"), ask(picks = null))
    assertEquals(null to emptyList<String>(), ask(goneAfter = 0))
    assertEquals(null to listOf("whether"), ask(goneAfter = 1))
    assertEquals(null to listOf("whether", "where"), ask(goneAfter = 2))
  }

  @Test
  fun `the address begins at the edge of the bar when no button is before it`() = withPanel { panel, _, _ ->
    panel.sized(256)
    assertEquals(px(8), SwingUtilities.convertPoint(panel.box(), 0, 0, panel).x)
  }

  @Test
  fun `a host with its port is whole at 256`() = withPanel { panel, _, _ ->
    panel.showState(BrowserState(address = longAddress))
    panel.sized(256)
    // The badge of the thread comes into the bar later: its 24 and the gap are not used up.
    val drawn = panel.field().drawn(panel.field().width - px(32))
    assertEquals("127.0.0.1:8765", drawn.strong)
  }

  @Test
  fun `the field has the whole address while it draws less, also for the screen reader`() = withPanel { panel, _, _ ->
    panel.showState(BrowserState(address = longAddress))
    panel.sized(400)
    val field = panel.field()
    assertEquals(longAddress, field.text)
    assertTrue(field.drawn().after.endsWith("…"))
    val spoken = field.accessibleContext
    assertEquals("Address", spoken.accessibleName)
    val words = checkNotNull(spoken.accessibleText)
    assertEquals(longAddress, (0 until words.charCount).joinToString("") { words.getAtIndex(javax.accessibility.AccessibleText.CHARACTER, it) })
  }

  @Test
  fun `the address key selects all and shows the start`() = withPanel { panel, _, _ ->
    panel.showState(BrowserState(address = longAddress))
    panel.sized(400)
    val field = panel.field()
    val key = javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_L, java.awt.event.InputEvent.META_DOWN_MASK)
    val action = panel.getInputMap(javax.swing.JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).get(key)
    panel.actionMap.get(action).actionPerformed(java.awt.event.ActionEvent(field, 0, ""))
    assertEquals(longAddress, field.selectedText)
    assertEquals(0, field.caretPosition)
    assertEquals(0, field.scrollOffset)
  }

  @Test
  fun `a click selects all, a drag does not`() = withPanel { panel, _, _ ->
    panel.showState(BrowserState(address = longAddress))
    panel.sized(664)
    val field = panel.field()
    fun mouse(id: Int, x: Int) = field.dispatchEvent(java.awt.event.MouseEvent(
      field, id, 0, java.awt.event.InputEvent.BUTTON1_DOWN_MASK, x, 8, 1, false, java.awt.event.MouseEvent.BUTTON1))
    fun click(from: Int, to: Int = from) {
      mouse(java.awt.event.MouseEvent.MOUSE_PRESSED, from)
      // The press brings the focus.
      if (!field.active) field.focus(true, cause = java.awt.event.FocusEvent.Cause.MOUSE_EVENT)
      if (to != from) mouse(java.awt.event.MouseEvent.MOUSE_DRAGGED, to)
      mouse(java.awt.event.MouseEvent.MOUSE_RELEASED, to)
    }
    click(px(40))
    assertEquals(longAddress, field.selectedText)
    assertEquals(0, field.caretPosition)
    // With the focus already there, a click puts the caret.
    click(px(40))
    assertNull(field.selectedText)
    field.focus(false)
    click(px(10), px(60))
    val some = checkNotNull(field.selectedText)
    assertTrue(some.length < longAddress.length && some in longAddress)
    field.focus(false)
  }

  @Test
  fun `an address of the web that looks like a page from a file is none`() = withPanel(ofFile = false) { panel, _, _ ->
    panel.showState(BrowserState(address = "https://x.j3-local.invalid/report.html"))
    assertEquals("https://x.j3-local.invalid/report.html", panel.field().text)
    assertTrue(panel.field().isEditable)
    assertEquals(PageMark.NEW, panel.mark().mark)
  }

  @Test
  fun `the menu copies the address that is shown while the first page is on its way`() = withPanel { panel, _, _ ->
    panel.showState(wanted(BrowserState(), "https://tern.example/a"))
    assertEquals("https://tern.example/a", panel.shownAddress())
  }

  private fun BrowserPanel.mark() = parts(this).filterIsInstance<MarkButton>().single()

  @Test
  fun `the words before the host are there from 340 on, the icon always`() = withPanel { panel, _, _ ->
    val marks = mapOf(
      BrowserState("http://old.tern.example/stock") to "Not secure", BrowserState("https://shop.tern.example/", unavailable = true, certificate = true) to "Certificate problem",
      BrowserState("http://localhost:5173/shop", unavailable = true) to "No answer",
    )
    for ((state, words) in marks) {
      panel.showState(state)
      for ((width, there) in listOf(664 to true, 340 to true, 339 to false, 256 to false)) {
        panel.sized(width)
        assertEquals(there, panel.mark().words.isVisible, "$words at $width")
        assertEquals(words, panel.mark().words.text)
        assertTrue(panel.mark().button.isVisible && panel.mark().button.width == px(24) && panel.mark().button.icon != null)
      }
    }
    panel.showState(BrowserState("https://tern.example/"))
    panel.sized(664)
    assertFalse(panel.mark().words.isVisible)
  }

  @Test
  fun `the icon is a button with a name, and Enter and Space open the card`() = withPanel { panel, _, events ->
    fun name(state: BrowserState): String {
      panel.showState(state)
      return panel.mark().button.accessibleContext.accessibleName
    }
    assertEquals("Search or enter an address", name(BrowserState()))
    assertEquals("Loading", name(BrowserState("https://tern.example/", loading = true)))
    fun press(code: Int) = panel.mark().button.let { button ->
      button.actionMap.get(button.getInputMap(javax.swing.JComponent.WHEN_FOCUSED).get(javax.swing.KeyStroke.getKeyStroke(code, 0)))
        .actionPerformed(java.awt.event.ActionEvent(button, 0, ""))
    }
    press(java.awt.event.KeyEvent.VK_ENTER)
    assertTrue(cards.isEmpty(), "nothing to tell while a page loads")
    assertEquals("Secure", name(BrowserState("https://tern.example/")))
    press(java.awt.event.KeyEvent.VK_ENTER)
    press(java.awt.event.KeyEvent.VK_SPACE)
    panel.mark().button.doClick(0)
    assertEquals(listOf("Secure", "Secure", "Secure"), cards.map { it.accessibleContext.accessibleName })
    assertNull(cards.last().link)
    name(BrowserState("https://0f0f.j3-local.invalid/a/b.html"))
    press(java.awt.event.KeyEvent.VK_SPACE)
    assertTrue(cards.last().link != null)
    cards.last().follow()
    name(BrowserState("http://localhost:5173/", unavailable = true))
    press(java.awt.event.KeyEvent.VK_SPACE)
    assertTrue(cards.last().link != null)
    cards.last().follow()
    assertEquals(listOf("close", "close", "file a/b.html", "close", "reload"), events)
  }

  @Test
  fun `a card closes when its page is not there any more`() = withPanel { panel, _, events ->
    val bad = BrowserState("https://shop.tern.example/", unavailable = true, certificate = true)
    panel.showState(bad)
    panel.mark().button.doClick(0)
    panel.showState(bad.copy(back = true))
    assertTrue(events.isEmpty())
    panel.showState(BrowserState("https://other.example/"))
    assertEquals(listOf("close"), events)
    panel.showState(BrowserState("https://other.example/b"))
    assertEquals(listOf("close"), events)
  }

  @Test
  fun `a certificate problem has its sentence and no new try, and each problem is said once`() = withPanel { panel, _, _ ->
    fun shown(name: String) = parts(panel).filterIsInstance<JButton>().single { it.text == name }.isVisible
    val bad = BrowserState("https://shop.tern.example/", unavailable = true, certificate = true)
    panel.showState(bad)
    panel.showState(bad.copy(back = true))
    panel.showRetry(true)
    val words = parts(panel).filter { it.isVisible }.mapNotNull { (it as? javax.swing.JLabel)?.text ?: (it as? javax.swing.JTextPane)?.text }
    assertTrue("The certificate of shop.tern.example could not be verified, so j3 did not open the page." in words, "$words")
    assertTrue(words.none { "try again" in it })
    assertTrue(shown("Open in system browser") && !shown("Try again"))
    panel.showState(BrowserState("http://localhost:5173/", unavailable = true))
    assertTrue(shown("Try again") && !shown("Open in system browser"))
    assertEquals(listOf("Certificate problem, the page was not opened", "The server at localhost:5173 does not answer"), said)
  }

  @Test
  fun `an edited text has the search mark, and the address of the page brings its own back`() = withPanel { panel, _, _ ->
    panel.showState(BrowserState("https://tern.example/"))
    val field = panel.field()
    field.focus(true)
    assertEquals(PageMark.SECURE, panel.mark().mark)
    field.text = "tern.example/coats"
    assertEquals(PageMark.NEW, panel.mark().mark)
    panel.showState(BrowserState("https://tern.example/", title = "Tern"))
    assertEquals("tern.example/coats", field.text)
    assertEquals(PageMark.NEW, panel.mark().mark)
    field.focus(false)
    assertEquals("https://tern.example/", field.text)
    assertEquals(PageMark.SECURE, panel.mark().mark)
  }

  private fun AddressField.press(code: Int) {
    val key = getInputMap(javax.swing.JComponent.WHEN_FOCUSED).get(javax.swing.KeyStroke.getKeyStroke(code, 0))
    actionMap.get(key).actionPerformed(java.awt.event.ActionEvent(this, 0, ""))
  }

  @Test
  fun `a page change keeps the text of a focused address, and Esc or leaving the field shows the new page's`() = withPanel(ofFile = false) { panel, _, _ ->
    val field = panel.field()
    panel.showState(BrowserState(shop))
    field.focus(true)
    // Before the first letter too: it is selected, and the next letter would fall into another address.
    panel.showState(BrowserState(orders))
    assertEquals(shop, field.text)
    assertEquals(PageMark.NEW, panel.mark().mark, "the mark of the page would speak for the old text")
    field.text = "tern.example"
    // A switch to another window is no leaving.
    field.focus(false, temporary = true)
    panel.showState(BrowserState(orders, title = "Orders"))
    assertEquals("tern.example", field.text)
    field.focus(true)
    field.press(java.awt.event.KeyEvent.VK_ESCAPE)
    assertEquals(orders, field.text)
    assertEquals(PageMark.THIS_COMPUTER, panel.mark().mark)
    field.focus(false)
    field.focus(true)
    panel.showState(BrowserState(shop))
    field.focus(false)
    assertEquals(shop, field.text)
  }

  @Test
  fun `Enter in an agent's tab goes there and never takes it over`() = withPanel(ofFile = false) { panel, _, events ->
    panel.showState(BrowserState(shop, control = BrowserControl.AGENT))
    val field = panel.field()
    fun line() = parts(panel).filterIsInstance<javax.swing.JLabel>().any { it.text == "Claude Code controls this tab · localhost:5173" && it.parent.isVisible }
    field.focus(true)
    assertTrue(line())
    field.text = "localhost:3000/orders"
    assertTrue(line(), "the line stays while the user types")
    assertEquals(PageMark.NEW, panel.mark().mark)
    field.press(java.awt.event.KeyEvent.VK_ENTER)
    assertEquals(listOf("http://localhost:3000/orders"), events)
    // The address of the page itself loads it again, also when nothing was typed.
    field.press(java.awt.event.KeyEvent.VK_ENTER)
    assertEquals(listOf("http://localhost:3000/orders", "reload"), events)
    field.focus(true)
    for (text in listOf("file:///x", "", "javascript:alert(1)")) {
      field.text = text
      field.press(java.awt.event.KeyEvent.VK_ENTER)
      assertEquals(text, field.text, "it can be mended")
    }
    assertEquals(2, events.size, "an address that is not valid goes nowhere")
    assertTrue(parts(panel).filterIsInstance<javax.swing.JLabel>().any { it.text == "Enter a web address or search words." && it.parent.isVisible })
    field.focus(false)
  }

  @Test
  fun `Resume is dim while a page is on its way and while its question is open, and a no leaves it`() = withPanel(ofFile = false) { panel, flow, events ->
    val mine = BrowserState(shop, control = BrowserControl.USER)
    fun resume() = parts(panel).filterIsInstance<JButton>().single { it.text == "Resume" }
    flow.value = mine
    panel.showState(mine.copy(moving = true))
    assertFalse(resume().isEnabled)
    panel.showState(mine)
    assertTrue(resume().isEnabled)
    assertEquals("Give the tab back. Claude Code can then read and use this page, also where you signed in.", resume().toolTipText)
    answer = kotlinx.coroutines.CompletableDeferred()
    resume().doClick(0)
    assertFalse(resume().isEnabled)
    panel.showState(mine.copy(title = "Shop"))
    assertFalse(resume().isEnabled)
    resume().doClick(0)
    assertEquals(listOf("resume"), events)
    answer?.complete(Unit)
    assertTrue(resume().isEnabled && resume().parent.isVisible)
    panel.showState(mine.copy(control = BrowserControl.AGENT, moving = true))
    assertTrue(parts(panel).filterIsInstance<JButton>().single { it.text == "Take over" }.isEnabled, "the user can always stop the agent")
  }

  @Test
  fun `the path of a file can be edited, and Enter on another address goes there from it`() = withPanel { panel, _, events ->
    val file = BrowserState(host + "docs/my%20reports/cart.html", control = BrowserControl.USER)
    panel.showState(file)
    val field = panel.field()
    val path = "docs/my reports/cart.html"
    val beside = "↵ opens a new tab. This one keeps the file."
    fun lines() = parts(panel).filterIsInstance<javax.swing.JLabel>().filter { it.parent.isVisible }.mapNotNull { it.text }
    fun resume() = parts(panel).filterIsInstance<JButton>().single { it.text == "Resume" }
    assertTrue(field.isEditable)
    field.focus(true)
    assertTrue("You control this tab" in lines() && beside !in lines())
    field.text = "localhost:3000/orders"
    assertTrue(beside in lines() && "You control this tab" !in lines() && !resume().isVisible)
    field.text = path
    assertTrue(beside !in lines() && resume().isVisible)
    field.press(java.awt.event.KeyEvent.VK_ENTER)
    field.focus(true)
    field.text = "localhost:3000/orders"
    field.press(java.awt.event.KeyEvent.VK_ENTER)
    assertEquals(listOf("reload", "http://localhost:3000/orders"), events)
    assertEquals(path, field.text, "the first tab has its path back")
    assertEquals(path, panel.shownAddress())
    assertTrue(beside !in lines() && "You control this tab" in lines())
    field.focus(false)
    // An agent's file tab, and one that nobody drives.
    panel.showState(file.copy(control = BrowserControl.NONE))
    field.focus(true)
    field.text = "tern.example/coats"
    assertTrue(beside in lines())
    field.focus(false)
    assertTrue(beside !in lines())
  }

  @Test
  fun `the private host of a file is in no text, title or tooltip`() = withPanel { panel, _, _ ->
    val file = Files.writeString(folder.resolve("cart.html"), "<p>x")
    val local = checkNotNull(LocalHtml.from(file, folder.toString()))
    assertEquals("cart.html", tabTitle("", local.url, local))
    assertEquals("other.html", tabTitle("", "https://${local.host}/sub/other.html", local))
    assertEquals("Cart", tabTitle("Cart", local.url, local))
    assertEquals("tern.example", tabTitle("", "https://tern.example/a", null))
    for (state in listOf(BrowserState(local.url, control = BrowserControl.USER), BrowserState(local.url, unavailable = true))) {
      panel.showState(state)
      val words = parts(panel).flatMap { listOf((it as? javax.swing.JLabel)?.text, (it as? javax.swing.text.JTextComponent)?.text, (it as? javax.swing.JComponent)?.toolTipText, it.accessibleContext?.accessibleName) }
      assertTrue((words + said).filterNotNull().none { "j3-local" in it }, "$words $said")
    }
  }

  private val host = "https://0f0f.j3-local.invalid/"

  @Test
  fun `taking over is said once for each change`() = withPanel(ofFile = false) { panel, _, _ ->
    val page = BrowserState(shop)
    for (control in listOf(BrowserControl.AGENT, BrowserControl.USER, BrowserControl.USER, BrowserControl.NONE, BrowserControl.USER)) panel.showState(page.copy(control = control, loading = !page.loading))
    assertEquals(listOf("You control this tab", "You control this tab"), said)
  }

  private val shop = "http://localhost:5173/shop"
  private val orders = "http://localhost:3000/orders"

  private val ownThread = j3.threads.J3Thread("t", "Round the cart totals", "/x", "claude", null, ThreadState.IDLE, null, 0, 0)
  private val otherThread = ownThread.copy(id = "u", title = "Plan the release", agentId = "codex")
  private fun BrowserPanel.threadButton() = parts(this).filterIsInstance<ThreadButton>().single()
  private fun BrowserPanel.line() = parts(this).filterIsInstance<javax.swing.JLabel>().filter { it.parent.isVisible && it.isVisible }

  @Test
  fun `the mark of the thread stands after the address, under 560 as its badge alone`() = withPanel(ofFile = false) { panel, _, _ ->
    panel.showState(BrowserState(longAddress))
    panel.showThread(threadMark(ownThread, "t", works = false))
    val mark = panel.threadButton()
    for ((width, whole) in listOf(672 to true, 560 to true, 559 to false, 400 to false, 256 to false)) {
      panel.sized(width)
      fun left(part: java.awt.Component) = SwingUtilities.convertPoint(part, 0, 0, panel).x
      assertEquals(!whole, mark.short, "$width")
      if (!whole) assertEquals(px(30), mark.width, "$width")
      assertTrue(left(panel.box()) + panel.box().width + px(8) == left(mark), "$width")
      assertTrue(left(mark) + mark.width <= left(panel.button("More browser actions")) && mark.isShowingIn(panel), "$width")
      assertEquals(px(40), panel.box().parent.parent.height, "$width")
      assertEquals("Thread Round the cart totals", mark.accessibleContext.accessibleName, "$width")
    }
    panel.showThread(threadMark(ownThread.copy(title = "x".repeat(200)), "t", false))
    panel.sized(672)
    assertEquals(px(168), mark.width)
    panel.showState(BrowserState("http://127.0.0.1:8765/a"))
    panel.sized(256)
    assertEquals("127.0.0.1:8765", panel.field().drawn().strong)
  }

  private fun java.awt.Component.isShowingIn(root: java.awt.Container): Boolean = generateSequence(this) { it.parent.takeIf { p -> p !== root } }.all { it.isVisible }

  @Test
  fun `a press opens the thread and does not take the tab over, a deleted thread cannot be pressed`() = withPanel(ofFile = false) { panel, _, events ->
    panel.showState(BrowserState(shop, control = BrowserControl.AGENT))
    panel.showThread(threadMark(otherThread, "t", works = false))
    val mark = panel.threadButton()
    assertEquals("Another thread. Go to Plan the release", mark.tip)
    mark.doClick(0)
    assertEquals(listOf("thread"), events)
    panel.showThread(null)
    assertEquals("The thread of this tab was deleted", mark.tip)
    assertFalse(mark.isEnabled || mark.isFocusable)
    mark.doClick(0)
    assertEquals(listOf("thread"), events)
    panel.showThread(threadMark(ownThread.copy(title = "<html><b>x"), "t", false))
    assertFalse("<b>" in mark.toolTipText, "a title is no markup")
  }

  @Test
  fun `the line says works while the agent uses the tab in the turn that runs, else controls`() = withPanel(ofFile = false) { panel, _, _ ->
    val turn = ownThread.copy(state = ThreadState.WORKING, turnStartedAt = 1)
    panel.showThread(threadMark(turn, "t", works = true))
    panel.showState(BrowserState(shop, control = BrowserControl.AGENT))
    fun words() = panel.line().mapNotNull { it.text }.filter { "this tab" in it }
    fun badge() = panel.line().singleOrNull { it.icon is j3.ui.chat.ThreadTabIcon }?.icon
    assertEquals(listOf("Claude Code works in this tab · localhost:5173"), words())
    assertEquals(j3.ui.chat.ThreadTabIcon(threadMark(turn, "t", true)!!.tab!!), badge())
    panel.showThread(threadMark(ownThread, "t", works = false))
    assertEquals(listOf("Claude Code controls this tab · localhost:5173"), words())
    assertEquals(j3.ui.chat.ThreadTabIcon(threadMark(ownThread, "t", false)!!.tab!!), badge())
    panel.showState(BrowserState(shop, control = BrowserControl.USER))
    assertEquals(listOf("You control this tab · localhost:5173"), words())
    assertEquals(null, badge())
  }

  @Test
  fun `a deleted thread controls no tab, and nothing can be given back to it`() = withPanel(ofFile = false) { panel, _, _ ->
    for (control in listOf(BrowserControl.AGENT, BrowserControl.USER)) {
      panel.showThread(threadMark(ownThread, "t", false))
      panel.showState(BrowserState(shop, control = control))
      val button = parts(panel).filterIsInstance<LineButton>().first { it.text != browserWord("size.reset") }
      assertTrue(button.parent.isVisible)
      panel.showThread(null)
      assertFalse(button.parent.isVisible, "$control")
    }
  }

  @Test
  fun `Tab goes from part to part of the panel, and not back to the page each time as the editor area has it`() = withPanel(ofFile = false) { panel, _, _ ->
    // The parts are followed in the app only (`browser-pass`, and with real keys `browser-hand`): a policy asks for a window.
    // Java passes over a round whose root cannot have the focus. The panel can, and still is no stop.
    assertTrue(panel.isFocusable && panel.isFocusCycleRoot && panel.focusTraversalPolicy is javax.swing.LayoutFocusTraversalPolicy)
    assertFalse(panel in panel.barStops())
  }

  /** [part] in the size that it has, drawn [scale] times as large, on the ground of the bar. */
  private fun drawn(part: java.awt.Component, scale: Int): java.awt.image.BufferedImage {
    val image = java.awt.image.BufferedImage(part.width * scale, part.height * scale, java.awt.image.BufferedImage.TYPE_INT_RGB)
    val g = image.createGraphics()
    g.color = j3.ui.kit.KitSwing.color(j3.ui.kit.KitColor.SurfaceIsland)
    g.fillRect(0, 0, image.width, image.height)
    g.scale(scale.toDouble(), scale.toDouble())
    part.printAll(g)
    g.dispose()
    return image
  }

  @Test
  fun `a button of the bar that is off is dim`() = withPanel(ofFile = false) { panel, _, _ ->
    com.intellij.openapi.util.IconLoader.activate()
    try {
      fun strongest(): Int {
        panel.sized(672)
        val image = drawn(panel.button("Back"), 2)
        val ground = java.awt.Color(image.getRGB(0, 0)).let { it.red + it.green + it.blue }
        return (0 until image.width).maxOf { x -> (0 until image.height).maxOf { y -> kotlin.math.abs(java.awt.Color(image.getRGB(x, y)).let { it.red + it.green + it.blue } - ground) } }
      }
      panel.showState(BrowserState(shop, back = true))
      val on = strongest()
      panel.showState(BrowserState(shop, back = false))
      val off = strongest()
      assertTrue(on > 200 && off in 60..on * 4 / 5, "on $on, off $off")
    }
    finally {
      com.intellij.openapi.util.IconLoader.deactivate()
    }
  }

  @Test
  fun `what has the room for all of its words shows all of them, on every screen`() = withPanel(ofFile = false) { panel, _, _ ->
    val mark = panel.threadButton()
    val font = mark.font
    for (scale in listOf(1.0, 1.25, 1.5, 2.0)) {
      val metrics = java.awt.image.BufferedImage(1, 1, java.awt.image.BufferedImage.TYPE_INT_RGB).createGraphics().run { this.scale(scale, scale); getFontMetrics(font) }
      for (name in listOf("Plan the release", "Round the totals", "No thread", "il il il il il")) {
        panel.showThread(threadMark(ownThread.copy(title = name), "t", false))
        mark.short = false
        mark.size = mark.preferredSize
        assertEquals(name, mark.drawn(metrics), "$scale")
      }
      panel.showState(BrowserState("https://tern.example/coats/winter"))
      val field = panel.field()
      val whole = metrics.stringWidth("tern.example") + metrics.stringWidth("/coats/winter")
      field.setSize(whole, 20)
      assertEquals("/coats/winter", field.drawn(whole, metrics).after, "$scale")
      field.setSize(whole - 3, 20)
      assertTrue(field.drawn(whole - 3, metrics).let { metrics.stringWidth(it.strong) + metrics.stringWidth(it.after) } <= whole - 3, "nothing is cut at the edge: $scale")
    }
    panel.showThread(threadMark(ownThread.copy(title = "x".repeat(200)), "t", false))
    mark.size = mark.preferredSize
    assertTrue(mark.drawn(mark.getFontMetrics(font)).endsWith("..."))
  }

  @Test
  fun `the name of the thread stands on the line of the address`() = withPanel(ofFile = false) { panel, _, _ ->
    panel.showState(BrowserState(shop))
    panel.showThread(threadMark(ownThread, "t", false))
    for (size in 12..17) {
      val font = panel.field().font.deriveFont(size.toFloat())
      panel.field().font = font
      panel.threadButton().font = font
      panel.sized(672)
      fun line(part: java.awt.Component, inside: Int) = SwingUtilities.convertPoint(part, 0, inside, panel).y
      assertEquals(line(panel.field(), panel.field().line(panel.field().getFontMetrics(font))), line(panel.threadButton(), panel.threadButton().line(panel.threadButton().getFontMetrics(font))), "$size")
    }
  }

  /** The frame B6 as it is built. */
  @Test
  fun `pictures of the thread of a tab`() = withPanel(ofFile = false) { panel, _, _ ->
    val turn = ownThread.copy(state = ThreadState.WORKING, turnStartedAt = 1)
    pictures("thread", 560) { draw ->
      panel.showState(BrowserState(shop, control = BrowserControl.AGENT))
      panel.showThread(threadMark(turn, "t", works = true))
      panel.threadButton().model.isRollover = true
      draw(panel, 24, 8, 672, 78)
      panel.threadButton().model.isRollover = false
      panel.showState(BrowserState(shop, control = BrowserControl.USER))
      panel.showThread(threadMark(turn, "t", works = false))
      draw(panel, 24, 94, 672, 78)
      panel.showState(BrowserState("https://tern.example/coats/winter"))
      var y = 180
      for (mark in listOf(threadMark(ownThread, "t", false), threadMark(otherThread, "t", false), threadMark(turn, "t", true), null)) {
        panel.showThread(mark)
        draw(panel, 24, y, 672, 40)
        y += 46
      }
      panel.showThread(threadMark(otherThread, "t", false))
      draw(panel, 24, y, 328, 40)
      draw(panel, 368, y, 256, 40)
      y += 56
      for ((x, works) in listOf(24 to false, 64 to true)) draw(JPanel(java.awt.BorderLayout()).apply { isOpaque = false; add(javax.swing.JLabel(WebTabIcon(works))) }, x, y, 24, 24)
      val tip = javax.swing.JLabel("<html>" + browserTabTip(TabSeen("Winter coats, made to last", shop, null, threadMark(turn, "t", true), "Claude Code", false), dark = !com.intellij.ui.JBColor.isBright()) + "</html>")
      draw(JPanel(java.awt.BorderLayout()).apply { isOpaque = false; tip.foreground = j3.ui.kit.KitSwing.color(j3.ui.kit.KitColor.Ink); add(tip) }, 120, y, 300, 90)
    }
  }

  /** Draws parts one below the other in both themes, for the eye: [name]-light.png and [name]-dark.png in the outputs of the test. */
  private fun pictures(name: String, high: Int, draw: ((java.awt.Container, x: Int, y: Int, width: Int, height: Int) -> Unit) -> Unit) {
    val out = System.getenv("TEST_UNDECLARED_OUTPUTS_DIR") ?: return
    val before = com.intellij.ui.JBColor.isBright()
    com.intellij.openapi.util.IconLoader.activate()
    try {
      for (dark in listOf(false, true)) {
        com.intellij.ui.JBColor.setDark(dark)
        com.intellij.openapi.util.IconLoader.setUseDarkIcons(dark)
        val image = java.awt.image.BufferedImage(720, high, java.awt.image.BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.color = java.awt.Color(if (dark) 0x131416 else 0xF2F3F5)
        g.fillRect(0, 0, 720, high)
        draw { part, x, y, width, height ->
          part.setSize(width, height)
          fun layout(root: java.awt.Container) {
            root.doLayout()
            root.components.filterIsInstance<java.awt.Container>().forEach(::layout)
          }
          repeat(3) { layout(part) }
          val own = g.create(x, y, width, height) as java.awt.Graphics2D
          part.printAll(own)
          own.dispose()
        }
        g.dispose()
        javax.imageio.ImageIO.write(image, "png", Path.of(out).resolve("$name-${if (dark) "dark" else "light"}.png").toFile())
      }
    }
    finally {
      com.intellij.openapi.util.IconLoader.setUseDarkIcons(!before)
      com.intellij.openapi.util.IconLoader.deactivate()
      com.intellij.ui.JBColor.setDark(!before)
    }
  }

  private val local = "http://127.0.0.1:8765/2026-12-23-message-suggestions/MessageSuggestions.html"
  private val report = host + "docs/reports/2026-12-23/cart-report.html"

  /** The frames B1 and B2 as they are built. */
  @Test
  fun `pictures of the bar and the cards`() = withPanel { panel, _, _ ->
    pictures("bar", 850) { draw ->
      var y = 8
      for ((width, state) in listOf(
        672 to BrowserState(local), 480 to BrowserState(local, back = true), 400 to BrowserState(local), 256 to BrowserState(local),
        672 to BrowserState("https://tern.example/coats/winter?size=m&colour=sand", loading = true), 480 to BrowserState("http://old.tern.example/stock"),
        480 to BrowserState(report), 480 to BrowserState(),
      )) {
        panel.showState(state)
        draw(panel, 24, y, width, 40)
        y += 46
      }
      for (state in listOf(BrowserState(local, unavailable = true), BrowserState("https://shop.tern.example/", unavailable = true, certificate = true))) {
        panel.showState(state)
        panel.showRetry(true)
        draw(panel, 24, y, 480, 150)
        y += 156
      }
      for (state in listOf(BrowserState("https://shop.tern.example/", unavailable = true, certificate = true), BrowserState(report))) {
        panel.showState(state)
        panel.mark().button.doClick(0)
        val card = cards.last()
        draw(card, if (state.certificate) 24 else 368, y, card.preferredSize.width, card.preferredSize.height)
      }
    }
  }

  /** The frame B4 as it is built. */
  @Test
  fun `pictures of the menus`() = pictures("menus", 480) { draw ->
    fun menu(facts: MenuFacts) = browserMenuView(browserMenu(facts), lists = { if (it == BrowserAct.BOOKMARKS || it == BrowserAct.HISTORY) emptyList() else null }) {}
    val own = menu(MenuFacts(BrowserState(shop), false, false, barParts(672), false, true, true, true, true))
    (own.components[4] as javax.swing.JMenuItem).isArmed = true
    draw(own, 24, 16, 328, own.preferredSize.height)
    val narrow = menu(MenuFacts(BrowserState(shop, back = true), false, true, barParts(256), null, true, true))
    (narrow.components.last() as javax.swing.JMenuItem).isArmed = true
    draw(narrow, 368, 16, 328, narrow.preferredSize.height)
  }

  /** The frame B5 as it is built. */
  @Test
  fun `pictures of a right click`() = pictures("click", 700) { draw ->
    val facts = MenuFacts(BrowserState(shop, back = true), false, false, barParts(672), false, true, true)
    val none = spot().copy(link = null, picture = null, hasPicture = false, selection = "")
    var y = 16
    for ((left, right) in listOf(none to spot().copy(picture = null, hasPicture = false), none.copy(field = true, can = setOf(WebEdit.PASTE, WebEdit.SELECT_ALL)) to none.copy(selection = "winter coats"),
                                 spot().copy(link = null) to spot())) {
      val high = listOf(left to 24, right to 368).maxOf { (spot, x) ->
        browserMenuView(pageMenu(spot, facts)) {}.let { menu -> menu.preferredSize.height.also { draw(menu, x, y, 328, it) } }
      }
      y += high + 16
    }
  }

  /** The frame B3 as it is built. */
  @Test
  fun `pictures of the lines under the bar`() = withPanel { panel, _, _ ->
    pictures("lines", 420) { draw ->
      val field = panel.field()
      panel.showState(BrowserState(shop, control = BrowserControl.AGENT))
      draw(panel, 24, 8, 672, 78)
      field.focus(true)
      field.text = "localhost:3000/orders"
      field.caret.isVisible = true
      draw(panel, 24, 94, 672, 78)
      field.focus(false)
      panel.showState(BrowserState(orders, control = BrowserControl.USER))
      draw(panel, 24, 180, 672, 78)
      panel.showState(BrowserState(orders, control = BrowserControl.USER, moving = true))
      draw(panel, 24, 266, 672, 78)
      panel.showState(BrowserState(report))
      draw(panel, 24, 352, 328, 40)
      field.focus(true)
      field.text = "tern.example/coats"
      draw(panel, 368, 340, 328, 78)
      field.focus(false)
    }
  }

  @Test
  fun `a page from a file shows its path and never its private host`() = withPanel { panel, _, _ ->
    panel.showState(BrowserState(address = "https://0f0f.j3-local.invalid/docs/my%20reports/cart.html"))
    panel.sized(664)
    val field = panel.field()
    assertEquals("docs/my reports/cart.html", field.text)
    assertEquals(AddressText("docs/my reports/", "cart.html", ""), field.drawn())
    // The page wrote its own address over: it is still a file, and no page of the web.
    panel.showState(BrowserState(address = "https://0f0f.j3-local.invalid/"))
    assertEquals("/", field.text)
    assertEquals(PageMark.FILE, panel.mark().mark)
  }

  @Test
  fun theBarTracksTheWholeAddressAndRoutesActionsToItsOwnView() = withPanel { panel, stateFlow, events ->
      val components = parts(panel)
      fun press(text: String) = components.filterIsInstance<JButton>().single { it.toolTipText == text || it.text == text }.doClick(0)
      val url = "https://example.org/path?d=" + "x".repeat(400)
      fun show(state: BrowserState) {
        stateFlow.value = state
        panel.showState(state)
      }
      show(BrowserState(address = url, loading = true, control = BrowserControl.AGENT))
      assertEquals(url, components.filterIsInstance<javax.swing.JTextField>().single { it.accessibleContext.accessibleName == "Address" }.text)
      press("Stop loading")
      press("Take over")
      show(BrowserState(address = url, control = BrowserControl.USER, unavailable = true))
      press("Resume")
      press("Try again")
      assertEquals(listOf("stop", "take", "resume", "reload"), events)
  }

  @Test
  fun theMenuOnlyOffersTheBrowserWhenEnabled() {
    val thread = j3.threads.J3Thread("t", "Hello", "/x", "codex", null, ThreadState.IDLE, null, 0, 0)
    assertFalse(rowMenu(thread, false, false).any { it.act == RowAct.BROWSER })
    assertEquals("Open Browser…", rowMenu(thread, false, false, browser = true).single { it.act == RowAct.BROWSER }.text)
  }

  @Test
  fun userInputCanSearchButNavigationMustAlreadyBeAnHttpAddress() {
    assertEquals("https://example.org/shop", browserAddress("example.org/shop"))
    assertEquals("http://localhost:5173", browserAddress("localhost:5173"))
    assertEquals("http://[::1]:8080/", browserAddress("[::1]:8080/"))
    assertEquals("http://127.0.0.1:3000", browserAddress("127.0.0.1:3000"))
    assertEquals("https://www.google.com/search?q=two+%26+three", browserAddress("two & three"))
    assertEquals("https://example.org/?a=b#here", browserAddress("  https://example.org/?a=b#here  "))
    assertNull(browserUrl("two words"))
    assertNull(browserUrl("localhost"))
    for (value in listOf("", "file:///private", "/etc/test", "//example.org", "javascript:alert(1)", "javascript: alert(1)",
                         "data:text/html,x", "chrome://settings", "j3://thread/1", "mailto:abc", "C:\\abc", "http://",
                         "https://user:pass@example.org", "https://example.org:70000", "https://example.org\\@other",
                         "https://example.org/\nword", "https://abc.org/\u202Ehost")) {
      assertNull(browserAddress(value), value)
      assertNull(browserUrl(value), value)
    }
  }

  @Test
  fun tabNamesUseTheSiteOrAPlainShortTitleAndNeverTheQuery() {
    assertEquals("New Tab", browserTitle("", ""))
    assertEquals("localhost:5173", browserTitle("", "http://localhost:5173/app?secret"))
    assertEquals("Two lines", browserTitle("Two\nlines", ""))
    assertTrue(browserTitle("a".repeat(300), "").length <= 64)
    assertFalse(browserTitle("<html><img src=x>", "").contains('<'))
  }

  @Test
  fun aPrivateTabNeverAddsHistoryAndNewVisitsMoveToTheFront() {
    val places = BrowserPlaces(folder)
    places.visit("https://example.org/a?token=SECRET#SECRET", false)
    places.visit("https://example.org/b", false)
    places.visit("https://private.org/", true)
    places.visit("https://example.org/a", false)
    places.bookmark("https://example.org/a#SECRET", false)
    places.bookmark("https://private.org/", true)
    places.visit("https://user:SECRET@example.org/", false)
    places.visit("https://example.org/reset/SECRET", false)
    val saved = BrowserPlaces(folder).read()
    assertEquals(listOf("https://example.org/a"), saved.bookmarks)
    assertEquals(listOf("https://example.org/", "https://example.org/a", "https://example.org/b"), saved.history)
    val path = folder.resolve("browser-places.txt")
    val text = Files.readString(path)
    assertFalse("SECRET" in text || "private.org" in text)
    if ("posix" in folder.fileSystem.supportedFileAttributeViews()) {
      assertTrue(Files.getPosixFilePermissions(path).all { it == PosixFilePermission.OWNER_READ || it == PosixFilePermission.OWNER_WRITE })
    }
    places.removeBookmark(saved.bookmarks.single())
    places.clearHistory()
    assertEquals(BrowserEntries(), places.read())
  }

  @Test
  fun aLinkCannotExposeOrOverwriteAnotherFile() {
    if (System.getProperty("os.name").startsWith("Windows")) return
    val destination = Files.writeString(folder.resolve("other"), "not a history file")
    Files.createSymbolicLink(folder.resolve("browser-places.txt"), destination)
    val places = BrowserPlaces(folder)
    org.junit.jupiter.api.assertThrows<java.io.IOException> { places.read() }
    org.junit.jupiter.api.assertThrows<java.io.IOException> { places.visit("https://example.org/", false) }
    assertEquals("not a history file", Files.readString(destination))
  }
}
