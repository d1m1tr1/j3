package j3.ui.web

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
import javax.swing.JTextArea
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

  private fun withPanel(test: (BrowserPanel, MutableStateFlow<BrowserState>, List<String>) -> Unit) = SwingUtilities.invokeAndWait {
    val scope = CoroutineScope(Dispatchers.Unconfined)
    val events = mutableListOf<String>()
    val view = object : BrowserView {
      override val component = JPanel()
      override val state = MutableStateFlow(BrowserState())
      override fun navigate(url: String) { events += url }
      override fun reload() { events += "reload" }
      override fun stop() { events += "stop" }
      override fun takeOver() { events += "take" }
      override fun resume() { events += "resume" }
      override fun back() {}
      override fun forward() {}
      override fun developerTools() {}
      override fun zoom(delta: Int) {}
      override fun find(text: String, forward: Boolean) {}
      override fun dispose() {}
    }
    try {
      test(BrowserPanel(view, true, scope), view.state, events)
    }
    finally {
      scope.cancel()
    }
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

  @Test
  fun compactBarKeepsRoomForTheAddressAndMoreAtEveryWidth() = withPanel { panel, _, _ ->
    fun px(n: Int) = com.intellij.util.ui.JBUI.scale(n)
    fun layout(root: java.awt.Container) {
      root.doLayout()
      root.components.filterIsInstance<java.awt.Container>().forEach(::layout)
    }
    fun size(width: Int) {
      panel.setSize(px(width), px(570))
      repeat(3) { layout(panel) }
    }
    val controls = parts(panel)
    fun button(name: String) = controls.filterIsInstance<JButton>().single { it.toolTipText == name }
    val address = controls.filterIsInstance<JTextArea>().single()
    val field = SwingUtilities.getAncestorOfClass(javax.swing.JScrollPane::class.java, address).parent
    val more = button("More browser actions")
    panel.showState(BrowserState(address = "http://127.0.0.1:57078", control = BrowserControl.AGENT))
    size(664)
    assertEquals(px(37), field.parent.height)
    assertEquals(px(26), field.height)
    for (name in listOf("Back", "Forward", "Reload")) assertEquals(px(28), button(name).width)
    assertTrue(field.width >= px(200), "Address width " + field.width)
    assertTrue(address.width >= address.getFontMetrics(address.font).stringWidth(address.text))
    panel.showState(BrowserState(address = "http://localhost:5173/shop/summer/new"))
    size(360)
    assertTrue(field.height > px(26), "Show the second line of the address")
    for (width in listOf(370, 270, 210, 180, 664)) {
      size(width)
      val edge = SwingUtilities.convertPoint(more, more.width, 0, panel).x
      assertTrue(more.isVisible && more.width == px(28) && edge <= panel.width)
      assertTrue(field.width >= px(100), "Address width " + field.width + " at " + width)
      assertTrue(address.width > 0)
    }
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
      assertEquals(url, components.filterIsInstance<JTextArea>().single().text)
      press("Stop loading")
      press("Take over")
      show(BrowserState(address = url, control = BrowserControl.USER, unavailable = true))
      press("Resume")
      press("Try Again")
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
