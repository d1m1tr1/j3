package j3.ui.web

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.ui.JBColor
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import j3.J3Paths
import j3.ui.kit.KitSizes
import j3.ui.kit.KitSpace
import j3.ui.kit.KitColor
import j3.ui.kit.kitType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridBagLayout
import java.awt.RenderingHints
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyEvent
import java.io.IOException
import javax.swing.AbstractAction
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JMenu
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.KeyStroke
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

private fun KitColor.swing() = JBColor(light, dark)
private fun px(value: Int) = JBUI.scale(value)
private fun smallFont() = UIUtil.getLabelFont().let { it.deriveFont(kitType(it.size).secondary.size.toFloat()) }

private fun label(words: String) = JLabel().apply {
  putClientProperty("html.disable", true)
  text = words
  foreground = KitColor.InkMuted.swing()
  font = smallFont()
}

/** The native button UI reserves a dialog button's width even for an icon alone. */
private class BarButton : JButton() {
  fun widthFor(words: String?): Int {
    if (words.isNullOrEmpty()) return px(28)
    val image = icon?.let { it.iconWidth + iconTextGap } ?: 0
    return getFontMetrics(font).stringWidth(words) + image + px(14)
  }

  override fun getPreferredSize() = Dimension(widthFor(text), maxOf(px(26), getFontMetrics(font).height + px(6)))
  override fun getMinimumSize() = preferredSize
}

private fun button(words: String, mark: Icon?, showText: Boolean = false, run: () -> Unit) = BarButton().apply {
  icon = mark
  if (showText) text = words
  toolTipText = words
  getAccessibleContext().accessibleName = words
  font = smallFont()
  foreground = KitColor.InkMuted.swing()
  isOpaque = false
  isContentAreaFilled = false
  isRolloverEnabled = true
  border = JBUI.Borders.empty(KitSizes.ROW_ROOM / 2, KitSizes.CONTROL_ROOM / 2)
  putClientProperty("JButton.buttonType", "toolBarButton")
  addActionListener { run() }
}

private fun strip() = JPanel(BorderLayout(px(8), 0)).apply {
  background = KitColor.SurfaceSunken.swing()
  border = BorderFactory.createCompoundBorder(
    BorderFactory.createMatteBorder(0, 0, px(1), 0, KitColor.Border.swing()), JBUI.Borders.empty(KitSpace.s1, KitSpace.s3),
  )
}

private fun row() = JPanel(FlowLayout(FlowLayout.LEFT, px(2), 0)).apply { isOpaque = false }

private class AddressField : JTextArea() {
  init {
    isOpaque = false
    lineWrap = true
    wrapStyleWord = false
    border = null
    font = Font(Font.MONOSPACED, Font.PLAIN, smallFont().size)
    foreground = KitColor.Ink.swing()
    caretColor = foreground
    getAccessibleContext().accessibleName = "Search or enter a web address"
    focusTraversalKeysEnabled = true
  }

  override fun paintComponent(g: Graphics) {
    super.paintComponent(g)
    if (text.isEmpty()) {
      g.color = KitColor.InkSubtle.swing()
      g.drawString("Search or enter a web address", px(2), getFontMetrics(font).ascent)
    }
  }
}

private class Location(private val field: AddressField) : JPanel(BorderLayout(px(7), 0)) {
  val lock = JLabel(AllIcons.Nodes.Locked)
  val dot = object : JComponent() {
    override fun getPreferredSize() = Dimension(px(7), px(16))
    override fun paintComponent(g: Graphics) {
      g.color = foreground
      g.fillOval(0, px(5), px(7), px(7))
    }
  }
  private val scroll = JScrollPane(field, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER)

  init {
    isOpaque = false
    border = JBUI.Borders.empty(KitSizes.CONTROL_ROOM / 2, KitSizes.CONTROL_ROOM)
    val marks = JPanel(BorderLayout(px(6), 0)).apply {
      isOpaque = false
      add(dot, BorderLayout.WEST)
      add(lock, BorderLayout.CENTER)
    }
    add(JPanel(BorderLayout()).apply { isOpaque = false; add(marks, BorderLayout.NORTH) }, BorderLayout.WEST)
    scroll.border = null
    scroll.isOpaque = false
    scroll.viewport.isOpaque = false
    add(scroll, BorderLayout.CENTER)
    field.addFocusListener(object : FocusAdapter() {
      override fun focusGained(e: FocusEvent) = repaint()
      override fun focusLost(e: FocusEvent) = repaint()
    })
  }

  override fun getPreferredSize(): Dimension {
    val metrics = field.getFontMetrics(field.font)
    val line = maxOf(px(16), metrics.height)
    val width = field.width.coerceAtLeast(px(40))
    val rows = (metrics.stringWidth(field.text) + width - 1) / width
    val lines = if (rows <= 1) line else maxOf(rows * line, field.preferredSize.height).coerceAtMost(maxOf(line, px(96)))
    return Dimension(px(150), lines + insets.top + insets.bottom)
  }

  override fun paintComponent(g: Graphics) {
    val copy = g.create() as Graphics2D
    try {
      copy.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      copy.color = KitColor.SurfaceControl.swing()
      copy.fillRoundRect(0, 0, width, height, px(12), px(12))
      copy.color = (if (field.hasFocus()) KitColor.FocusRing else KitColor.Border).swing()
      copy.drawRoundRect(0, 0, width - 1, height - 1, px(12), px(12))
    }
    finally {
      copy.dispose()
    }
  }
}

private fun JComponent.bind(code: Int, modifiers: Int = 0, action: () -> Unit) {
  val key = KeyStroke.getKeyStroke(code, modifiers)
  getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(key, key)
  getInputMap(JComponent.WHEN_FOCUSED).put(key, key)
  actionMap.put(key, object : AbstractAction() {
    override fun actionPerformed(event: java.awt.event.ActionEvent) = action()
  })
}

internal class BrowserPanel(
  private val view: BrowserView,
  private val privateTab: Boolean,
  private val scope: CoroutineScope,
  private val project: Project? = null,
  private val agentName: () -> String = { "Agent" },
) : JPanel(BorderLayout()) {
  private var state = view.state.value
  private var dismissed: String? = null
  private var lastVisit: String? = null
  private var typing = false
  private val address = AddressField()
  private val addressBox = Location(address)
  private val back = button("Back", AllIcons.General.ArrowLeft) { view.back() }
  private val forward = button("Forward", AllIcons.General.ArrowRight) { view.forward() }
  private val reload = button("Reload", AllIcons.General.Refresh) { if (state.loading) view.stop() else view.reload() }
  private val external = button("Open in Browser", j3.ui.MenuIcons.of("open"), true) {
    browserUrl(view.state.value.address)?.let { BrowserUtil.browse(it) }
  }
  private val tools = button("Developer Tools", AllIcons.Actions.ShowCode, true) { view.developerTools() }
  private val more = button("More browser actions", AllIcons.Actions.More) { showMenu() }
  private val noticeText = label("")
  private val notice = strip().apply {
    add(JLabel(AllIcons.General.Error), BorderLayout.WEST)
    add(noticeText, BorderLayout.CENTER)
    add(button("Dismiss", AllIcons.General.Close) { dismissed = state.notice; isVisible = false }, BorderLayout.EAST)
  }
  private val controlText = label("")
  private val controlButton = button("Take over", null, true) {
    when (view.state.value.control) {
      BrowserControl.AGENT -> view.takeOver()
      BrowserControl.USER -> view.resume()
      BrowserControl.NONE -> Unit
    }
  }
  private val control = strip().apply {
    add(controlText, BorderLayout.CENTER)
    add(controlButton, BorderLayout.EAST)
  }
  private val findText = JTextField(14).apply {
    getAccessibleContext().accessibleName = "Find on page"
    addActionListener { view.find(text) }
    bind(KeyEvent.VK_ENTER, KeyEvent.SHIFT_DOWN_MASK) { view.find(text, false) }
    bind(KeyEvent.VK_ESCAPE) { hideFind() }
  }
  private val findBar = strip().apply {
    isVisible = false
    add(label("Find on page"), BorderLayout.WEST)
    add(findText, BorderLayout.CENTER)
    add(row().apply {
      add(button("Previous match", AllIcons.General.ArrowLeft) { view.find(findText.text, false) })
      add(button("Next match", AllIcons.General.ArrowRight) { view.find(findText.text) })
      add(button("Close find", AllIcons.General.Close) { hideFind() })
    }, BorderLayout.EAST)
  }
  private val downText = label("").apply { foreground = KitColor.Ink.swing() }
  private val retryHint = label("j3 will try again when this thread’s server returns.").apply { isVisible = false }
  private val cards = CardLayout()
  private val pages = JPanel(cards)
  private val retry = JButton("Try Again").apply { addActionListener { view.reload() } }
  private val placesLock = Mutex()
  private val places by lazy { BrowserPlaces(J3Paths.home()) }

  init {
    // A tab that is not shown still counts toward the least width of its editor window: a long label of a card that
    // is not shown would keep a split from giving this window less (#78).
    minimumSize = java.awt.Dimension(0, 0)
    val bar = strip().apply {
      background = KitColor.SurfaceIsland.swing()
      border = BorderFactory.createCompoundBorder(
        BorderFactory.createMatteBorder(0, 0, px(1), 0, KitColor.Border.swing()), JBUI.Borders.empty(KitSizes.CONTROL_ROOM / 2, KitSpace.s2),
      )
      add(row().apply { add(back); add(forward); add(reload) }, BorderLayout.WEST)
      add(addressBox, BorderLayout.CENTER)
      add(row().apply { add(external); add(tools); add(more) }, BorderLayout.EAST)
    }
    add(JPanel(VerticalLayout(0)).apply {
      add(bar)
      add(notice)
      add(control)
      add(findBar)
    }, BorderLayout.NORTH)
    val unavailable = JPanel(GridBagLayout()).apply {
      background = KitColor.SurfaceSunken.swing()
      val stack = Box.createVerticalBox()
      for (part in listOf(JLabel(AllIcons.Webreferences.Server), downText, retryHint, retry)) {
        part.alignmentX = CENTER_ALIGNMENT
        stack.add(part)
        stack.add(Box.createVerticalStrut(px(10)))
      }
      add(stack)
    }
    pages.add(view.component, "page")
    pages.add(unavailable, "down")
    add(pages, BorderLayout.CENTER)
    address.document.addDocumentListener(object : DocumentListener {
      override fun insertUpdate(event: DocumentEvent) = edited()
      override fun removeUpdate(event: DocumentEvent) = edited()
      override fun changedUpdate(event: DocumentEvent) = edited()
      private fun edited() {
        typing = address.hasFocus()
        revalidate()
      }
    })
    address.addFocusListener(object : FocusAdapter() {
      override fun focusLost(event: FocusEvent) {
        if (!event.isTemporary) restoreAddress()
      }
    })
    address.bind(KeyEvent.VK_ENTER) {
      if (!address.isEditable) return@bind
      val url = browserAddress(address.text)
      if (url == null) message("Enter a web address or search words.")
      else navigate(url)
    }
    address.bind(KeyEvent.VK_ESCAPE) { restoreAddress(); view.component.requestFocusInWindow() }
    for (modifier in listOf(KeyEvent.META_DOWN_MASK, KeyEvent.CTRL_DOWN_MASK)) {
      bind(KeyEvent.VK_L, modifier) { address.requestFocusInWindow(); address.selectAll() }
      bind(KeyEvent.VK_F, modifier) { showFind() }
      bind(KeyEvent.VK_R, modifier) { view.reload() }
      bind(KeyEvent.VK_MINUS, modifier) { view.zoom(-1) }
      bind(KeyEvent.VK_EQUALS, modifier) { view.zoom(1) }
      bind(KeyEvent.VK_0, modifier) { view.zoom(0) }
    }
    showState(state)
  }

  override fun doLayout() {
    // Reserve the address and More first. Move the other actions to the menu as space runs out.
    val words = width >= px(330) + external.widthFor(external.toolTipText) + tools.widthFor(tools.toolTipText)
    external.text = external.toolTipText.takeIf { words }
    tools.text = tools.toolTipText.takeIf { words }
    external.isVisible = width >= px(370)
    tools.isVisible = width >= px(370)
    forward.isVisible = width >= px(270)
    back.isVisible = width >= px(235)
    reload.isVisible = width >= px(200)
    super.doLayout()
  }

  fun canRetry() = !typing && !address.hasFocus()

  fun showRetry(waiting: Boolean) {
    retryHint.isVisible = waiting
  }

  fun focusTarget(): JComponent = when {
    state.unavailable -> retry
    state.address.isBlank() -> address
    else -> view.component
  }

  private fun showFind() {
    findBar.isVisible = true
    findText.requestFocusInWindow()
    findText.selectAll()
  }

  private fun hideFind() {
    findBar.isVisible = false
    view.find("")
    view.component.requestFocusInWindow()
  }

  private fun displayAddress(url: String): String {
    val uri = browserUrl(url)?.let { java.net.URI(it) } ?: return url
    return if (localHtmlHost(uri.host)) "local:" + uri.path else url
  }

  private fun restoreAddress() {
    val shown = displayAddress(state.address)
    address.isEditable = shown == state.address
    if (address.text != shown) {
      address.text = shown
      address.caretPosition = 0
    }
    typing = false
  }

  private fun navigate(url: String) {
    val safe = browserUrl(url) ?: return
    typing = false
    view.navigate(safe)
    view.component.requestFocusInWindow()
  }

  private fun message(text: String) {
    noticeText.text = text
    notice.isVisible = true
    revalidate()
  }

  fun showState(next: BrowserState) {
    if (next.notice != state.notice) dismissed = null
    state = next
    if (!typing) restoreAddress()
    back.isEnabled = next.back
    forward.isEnabled = next.forward
    external.isEnabled = browserUrl(next.address)?.let { !localHtmlHost(java.net.URI(it).host) } == true
    reload.icon = if (next.loading) AllIcons.General.Close else AllIcons.General.Refresh
    reload.toolTipText = if (next.loading) "Stop loading" else "Reload"
    reload.getAccessibleContext().accessibleName = reload.toolTipText
    reload.isEnabled = next.address.isNotBlank() || next.loading
    addressBox.lock.isVisible = external.isEnabled && next.address.startsWith("https://", true)
    val (color, status) = when {
      next.unavailable -> KitColor.Danger to "Unavailable"
      next.loading -> KitColor.Warning to "Loading"
      next.address.isBlank() -> KitColor.InkSubtle to "New tab"
      else -> KitColor.Success to "Loaded"
    }
    addressBox.dot.foreground = color.swing()
    addressBox.dot.toolTipText = status
    address.getAccessibleContext().accessibleDescription = status
    notice.isVisible = !next.notice.isNullOrBlank() && next.notice != dismissed
    noticeText.text = next.notice.orEmpty()
    control.isVisible = next.control != BrowserControl.NONE
    val agent = next.control == BrowserControl.AGENT
    val site = browserSite(next.address)?.takeIf { external.isEnabled }?.let { " · $it" }.orEmpty()
    controlText.text = (if (agent) "${agentName()} controls this tab" else "You control this tab") + site
    controlButton.text = if (agent) "Take over" else "Resume"
    controlButton.getAccessibleContext().accessibleName = controlButton.text
    controlButton.toolTipText = controlButton.text
    downText.text = "The server at " + (browserSite(next.address) ?: "this address") + " does not answer"
    cards.show(pages, if (next.unavailable) "down" else "page")
    revalidate()
    if (!privateTab && !next.loading && !next.unavailable) {
      val saved = savedAddress(next.address)
      if (saved != null && saved != lastVisit) {
        lastVisit = saved
        changePlaces { visit(saved, false) }
      }
    }
  }

  private fun changePlaces(action: BrowserPlaces.() -> Unit) {
    scope.launch {
      try {
        placesLock.withLock { withContext(Dispatchers.IO) { places.action() } }
      }
      catch (_: IOException) {
        message("Could not save browser history or bookmarks.")
      }
    }
  }

  private fun clearData() {
    val owner = project ?: return
    val question = "Clear history, cookies and site data? You’ll be signed out of websites when you restart j3. Bookmarks stay."
    if (Messages.showYesNoDialog(owner, question, "Clear Browsing Data", "Clear", "Cancel", null) != Messages.YES) return
    scope.launch {
      try {
        placesLock.withLock { withContext(Dispatchers.IO) { places.clearHistory() } }
      }
      catch (_: IOException) {
        message("Could not clear browser history.")
        return@launch
      }
      if (!owner.isDisposed) {
        message(if (clearBrowserData(owner)) "Restart j3 to clear cookies and site data." else "Couldn’t schedule clearing site data.")
      }
    }
  }

  private fun showMenu() {
    scope.launch {
      val saved = if (privateTab) null else try {
        placesLock.withLock { withContext(Dispatchers.IO) { places.read() } }
      }
      catch (_: IOException) {
        message("Could not read browser history or bookmarks.")
        null
      }
      if (!more.isShowing) return@launch
      val menu = JPopupMenu()
      fun item(words: String, action: () -> Unit) = JMenuItem(words).apply { addActionListener { action() } }
      for (button in listOf(back, forward, reload, external, tools)) {
        if (!button.isVisible) menu.add(item(button.toolTipText) { button.doClick(0) }.apply { isEnabled = button.isEnabled })
      }
      menu.add(item("Copy Address") {
        browserUrl(view.state.value.address)?.let { CopyPasteManager.getInstance().setContents(java.awt.datatransfer.StringSelection(displayAddress(it))) }
      }.apply { isEnabled = browserUrl(this@BrowserPanel.state.address) != null })
      menu.add(item("Find on Page…") { showFind() })
      menu.add(item("Zoom In") { view.zoom(1) })
      menu.add(item("Zoom Out") { view.zoom(-1) })
      menu.add(item("Actual Size") { view.zoom(0) })
      if (saved != null) {
        menu.addSeparator()
        savedAddress(state.address)?.let { url ->
          if (url in saved.bookmarks) menu.add(item("Remove Bookmark") { changePlaces { removeBookmark(url) } })
          else menu.add(item("Bookmark This Page") { changePlaces { bookmark(url, false) } })
        }
        fun list(words: String, urls: List<String>, bookmarks: Boolean) {
          val entry = JMenu(words)
          var group = entry
          for ((index, url) in urls.withIndex()) {
            if (index > 0 && index % 12 == 0) {
              val next = JMenu("More")
              group.add(next)
              group = next
            }
            if (!bookmarks) group.add(item(url) { navigate(url) })
            else group.add(JMenu(url).apply {
              add(item("Open") { navigate(url) })
              add(item("Remove Bookmark") { changePlaces { removeBookmark(url) } })
            })
          }
          if (urls.isEmpty()) entry.isEnabled = false
          else if (!bookmarks) {
            entry.addSeparator()
            entry.add(item("Clear History") { changePlaces { clearHistory() } })
          }
          menu.add(entry)
        }
        list("Bookmarks", saved.bookmarks, true)
        list("History", saved.history, false)
      }
      if (!privateTab) menu.add(item("Clear Browsing Data…") { clearData() })
      menu.show(more, 0, more.height)
    }
  }
}
