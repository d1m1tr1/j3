package j3.dev

import com.intellij.openapi.application.EDT
import com.intellij.util.ui.UIUtil
import j3.J3Paths
import j3.browser.WebEdit
import j3.browser.WebSpot
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.ui.kit.KitColor
import j3.ui.kit.KitSwing
import j3.ui.web.AddressField
import j3.ui.web.BrowserControl
import j3.ui.web.BrowserIcons
import j3.ui.web.BrowserPanel
import j3.ui.web.BrowserState
import j3.ui.web.BrowserView
import j3.ui.web.MarkButton
import j3.ui.web.MenuFacts
import j3.ui.web.PageCardView
import j3.ui.web.TabSeen
import j3.ui.web.WebTabIcon
import j3.ui.web.barParts
import j3.ui.web.browserMenu
import j3.ui.web.browserMenuView
import j3.ui.web.browserTabTip
import j3.ui.web.pageMenu
import j3.ui.web.threadMark
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import java.awt.Container
import java.awt.Graphics2D
import java.awt.event.FocusEvent
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JMenuItem
import javax.swing.JPanel

/** A picture of parts at their places, [SCALE] times as large as on the board, in the theme that is on. */
internal class Sheet(private val width: Int, height: Int) {
  val image = BufferedImage(width * SCALE, height * SCALE, BufferedImage.TYPE_INT_RGB)
  private val g: Graphics2D = image.createGraphics().apply {
    scale(SCALE.toDouble(), SCALE.toDouble())
    color = KitSwing.color(KitColor.SurfaceFrame)
    fillRect(0, 0, width, height)
  }

  fun put(part: Container, x: Int, y: Int, width: Int, height: Int) {
    part.setSize(width, height)
    repeat(3) { UIUtil.uiTraverser(part).forEach { it.doLayout() } }
    val own = g.create(x, y, width, height)
    try {
      part.printAll(own)
    }
    finally {
      own.dispose()
    }
  }

  companion object {
    const val SCALE = 2
  }
}

/** Draws each of [sheets] in j3 Light and j3 Dark to `dev-<prefix>-<name>-<theme>.png` in the dev home. Gives the number of pictures. */
internal suspend fun drawSheets(prefix: String, sheets: List<Triple<String, Int, (Sheet) -> Unit>>): Int {
  var pictures = 0
  inBothThemes { theme ->
    for ((name, high, draw) in sheets) {
      val image = withContext(Dispatchers.EDT) { Sheet(720, high).also(draw).image }
      withContext(Dispatchers.IO) { ImageIO.write(image, "png", J3Paths.home().resolve("dev-$prefix-$name-$theme.png").toFile()) }
      pictures++
    }
  }
  return pictures
}

/** A view that opens nothing: only its state is shown. */
private class StillView(initial: BrowserState) : BrowserView {
  override val component = JPanel().apply { background = java.awt.Color.WHITE }
  override val state = MutableStateFlow(initial)
  override fun navigate(url: String) {}
  override fun back() {}
  override fun forward() {}
  override fun reload() {}
  override fun stop() {}
  override fun find(text: String, forward: Boolean) {}
  override fun zoom(delta: Int) {}
  override var onMenu: ((WebSpot) -> Unit)? = null
  override var onLeave: ((Boolean) -> Unit)? = null
  override fun still(spot: WebSpot) = true
  override fun openInTab(url: String, spot: WebSpot) = true
  override fun edit(edit: WebEdit, spot: WebSpot) = true
  override val document = 0L
  override suspend fun screenshot(document: Long): ByteArray? = null
  override suspend fun picture(spot: WebSpot): ByteArray? = null
  override fun savePicture(spot: WebSpot) = true
  override fun newTab() {}
  override fun close() {}
  override fun developerTools() {}
  override fun takeOver() {}
  override suspend fun resume() {}
  override fun dispose() {}
}

private const val SHOP = "http://localhost:5173/shop"
private const val ORDERS = "http://localhost:3000/orders"
private const val LOCAL = "http://127.0.0.1:8765/2026-12-23-message-suggestions/MessageSuggestions.html"
private const val REPORT = "https://0f0f.j3-local.invalid/docs/reports/2026-12-23/cart-report.html"
private const val COATS = "https://tern.example/coats/winter"

private val cart = J3Thread("t", "Round the cart totals", "/x", "claude", null, ThreadState.IDLE, null, 0, 0)
private val turn = cart.copy(state = ThreadState.WORKING, turnStartedAt = 1)
private val release = cart.copy(id = "u", title = "Plan the release", agentId = "codex")

private class Shots {
  private val cards = ArrayList<PageCardView>()

  /** A panel that shows [state] and the mark of [thread]. Nothing of it is kept as a visit. */
  private fun panel(state: BrowserState, file: Boolean = false, thread: J3Thread? = cart, works: Boolean = false): BrowserPanel =
    BrowserPanel(StillView(state), file, CoroutineScope(Dispatchers.EDT).apply { cancel() }, agentName = { "Claude Code" }, ofFile = file, showCard = { card, _ -> cards += card; {} }).apply {
      showState(state)
      showThread(threadMark(thread, "t", works))
    }

  private inline fun <reified T> JComponent.part(): T = UIUtil.uiTraverser(this).filterIsInstance<T>().first()

  /** The field hears what it would hear with the focus: a picture has no window that can have it. */
  private fun AddressField.focus(text: String? = null) {
    for (listener in focusListeners) listener.focusGained(FocusEvent(this, FocusEvent.FOCUS_GAINED, false, null, FocusEvent.Cause.ACTIVATION))
    if (text == null) {
      selectWhole()
      caret.isSelectionVisible = true
    }
    else {
      this.text = text
      caret.isVisible = true
    }
  }

  fun bar(sheet: Sheet) {
    var y = 16
    fun row(width: Int, state: BrowserState, high: Int = 40, file: Boolean = false, change: BrowserPanel.() -> Unit = {}) {
      sheet.put(panel(state, file).apply(change), 24, y, width, high)
      y += high + 8
    }
    row(672, BrowserState(LOCAL))
    row(672, BrowserState(LOCAL)) { part<AddressField>().focus() }
    for (width in listOf(480, 400, 256)) row(width, BrowserState(LOCAL))
    row(672, BrowserState("$COATS?size=m&colour=sand", loading = true))
    row(672, BrowserState(LOCAL, unavailable = true), high = 180) { showRetry(true) }
  }

  fun icons(sheet: Sheet) {
    var y = 16
    val certificate = BrowserState("https://shop.tern.example/", unavailable = true, certificate = true)
    for ((state, file) in listOf(BrowserState(COATS) to false, BrowserState("http://old.tern.example/stock") to false, certificate to false, BrowserState("http://localhost:5173/shop") to false,
                                 BrowserState(REPORT) to true, BrowserState("http://localhost:5173/shop", unavailable = true) to false, BrowserState() to false)) {
      sheet.put(panel(state, file), 24, y, 480, 40)
      y += 46
    }
    var x = 24
    for ((state, file) in listOf(BrowserState(COATS) to false, BrowserState("http://127.0.0.1:5173/") to false, certificate to false, BrowserState(REPORT) to true)) {
      panel(state, file).part<MarkButton>().button.doClick(0)
      val card = cards.last()
      sheet.put(card, x, y, card.preferredSize.width, card.preferredSize.height)
      if (x == 24) x = 368 else {
        x = 24
        y += 150
      }
    }
  }

  fun lines(sheet: Sheet) {
    var y = 16
    fun row(state: BrowserState, works: Boolean, change: BrowserPanel.() -> Unit = {}) {
      sheet.put(panel(state, thread = turn, works = works).apply(change), 24, y, 672, 74)
      y += 86
    }
    row(BrowserState(SHOP, control = BrowserControl.AGENT), true)
    row(BrowserState(SHOP, control = BrowserControl.AGENT), true) { part<AddressField>().focus("localhost:3000/orders") }
    row(BrowserState(ORDERS, control = BrowserControl.AGENT), true)
    row(BrowserState(SHOP, control = BrowserControl.AGENT), false)
    row(BrowserState(ORDERS, control = BrowserControl.USER), false)
    sheet.put(panel(BrowserState(REPORT), file = true), 24, y, 328, 40)
    sheet.put(panel(BrowserState(REPORT), file = true).apply { part<AddressField>().focus("tern.example/coats") }, 368, y, 328, 74)
  }

  private fun menus(sheet: Sheet, left: Container, right: Container, y: Int, chosen: Int): Int {
    (left.components[chosen] as? JMenuItem)?.isArmed = true
    sheet.put(left, 24, y, 328, left.preferredSize.height)
    sheet.put(right, 368, y, 328, right.preferredSize.height)
    return maxOf(left.preferredSize.height, right.preferredSize.height)
  }

  fun menu(sheet: Sheet) {
    fun menu(facts: MenuFacts) = browserMenuView(browserMenu(facts), lists = { if (it.name == "BOOKMARKS" || it.name == "HISTORY") emptyList() else null }) {}
    menus(sheet, menu(MenuFacts(BrowserState(SHOP), false, false, barParts(672), false, true, true, true, true)),
          menu(MenuFacts(BrowserState(SHOP, back = true), false, true, barParts(256), null, true, true)), 16, chosen = 4)
  }

  fun rightClick(sheet: Sheet) {
    val facts = MenuFacts(BrowserState(SHOP, back = true), false, false, barParts(672), false, true, true)
    val page = WebSpot(5, 6, null, null, false, "", false, emptySet(), 1, 7)
    val link = page.copy(link = "https://tern.example/b")
    val picture = page.copy(picture = "https://tern.example/p.png", hasPicture = true)
    val field = page.copy(field = true, can = setOf(WebEdit.PASTE, WebEdit.SELECT_ALL))
    val text = page.copy(selection = "winter coats", can = setOf(WebEdit.COPY))
    var y = 16
    for ((left, right) in listOf(page to link, field to text, picture to link.copy(picture = picture.picture, hasPicture = true))) {
      y += menus(sheet, browserMenuView(pageMenu(left, facts)) {}, browserMenuView(pageMenu(right, facts)) {}, y, chosen = 0) + 16
    }
  }

  fun thread(sheet: Sheet, dark: Boolean) {
    var y = 16
    for ((thread, works) in listOf(cart to false, release to false, turn to true, null to false)) {
      sheet.put(panel(BrowserState(COATS), thread = thread, works = works), 24, y, 672, 40)
      y += 46
    }
    sheet.put(panel(BrowserState(COATS), thread = release), 24, y, 328, 40)
    y += 56
    for ((x, works) in listOf(24 to false, 64 to true)) sheet.put(holding(JLabel(WebTabIcon(works))), x, y, 24, 24)
    val tip = "<html>" + browserTabTip(TabSeen("Winter coats, made to last", SHOP, null, threadMark(turn, "t", true), "Claude Code", false), dark) + "</html>"
    sheet.put(holding(JLabel(tip).apply { foreground = KitSwing.color(KitColor.Ink) }), 120, y, 300, 90)
    sheet.put(holding(JLabel(BrowserIcons.of("thread"))), 440, y, 24, 24)
  }

  private fun holding(part: JComponent) = JPanel(BorderLayout()).apply {
    isOpaque = false
    add(part)
  }
}

/** browser-shots: the frames B1 to B6 of the board `2026-12-23-browser-bar`, from the panel and the menus of the app with made-up states. Opens no page. */
internal suspend fun browserShots(): String {
  val shots = Shots()
  return "pictures=" + drawSheets("browser", listOf<Triple<String, Int, (Sheet) -> Unit>>(
    Triple("b1", 540, shots::bar), Triple("b2", 660, shots::icons), Triple("b3", 540, shots::lines), Triple("b4", 480, shots::menu), Triple("b5", 760, shots::rightClick),
    Triple("b6", 390) { shots.thread(it, j3.ui.darkTheme()) },
  ))
}
