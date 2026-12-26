package j3.ui.web

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.ui.JBColor
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import j3.J3Paths
import j3.browser.PAGE_SIZE_MAX
import j3.browser.PAGE_SIZE_MIN
import j3.browser.PageSize
import j3.browser.SizeOwner
import j3.browser.WebEdit
import j3.browser.WebSpot
import j3.ui.chat.ThreadTabIcon
import j3.ui.kit.KitSizes
import j3.ui.kit.KitSpace
import j3.ui.kit.KitColor
import j3.ui.kit.KitSwing
import j3.ui.kit.kitType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.awt.AlphaComposite
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyEvent
import java.io.IOException
import javax.swing.AbstractAction
import javax.swing.BorderFactory
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JTextField
import javax.swing.JTextPane
import javax.swing.KeyStroke
import javax.swing.LayoutFocusTraversalPolicy
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.text.SimpleAttributeSet
import javax.swing.text.StyleConstants

private fun KitColor.swing() = JBColor(light, dark)
private fun px(value: Int) = JBUI.scale(value)
private fun smallFont() = UIUtil.getLabelFont().let { it.deriveFont(kitType(it.size).secondary.size.toFloat()) }

private fun label(words: String) = JLabel().apply {
  putClientProperty("html.disable", true)
  text = words
  foreground = KitColor.InkMuted.swing()
  font = smallFont()
}

/** How much of a button that is off is seen, as the board has it. */
private const val OFF = 0.55f

/** The native button UI reserves a dialog button's width even for an icon alone. */
private class BarButton : JButton() {
  /** The theme draws the icon of a button that is off as any other. */
  override fun paintComponent(g: Graphics) {
    if (isEnabled) return super.paintComponent(g)
    val copy = g.create() as Graphics2D
    try {
      copy.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, OFF)
      super.paintComponent(copy)
    }
    finally {
      copy.dispose()
    }
  }

  fun widthFor(words: String?): Int {
    if (words.isNullOrEmpty()) return px(BAR_CONTROL)
    val image = icon?.let { it.iconWidth + iconTextGap } ?: 0
    return getFontMetrics(font).stringWidth(words) + image + px(14)
  }

  override fun getPreferredSize(): Dimension {
    val least = if (text.isNullOrEmpty()) BAR_CONTROL else 26
    return Dimension(widthFor(text), maxOf(px(least), getFontMetrics(font).height + px(6)))
  }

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

private fun row() = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply { isOpaque = false }

/** [part] in the middle of the height that it gets, and with [fill] as wide as it can be. */
private fun middle(part: JComponent, fill: Boolean = false) = JPanel(GridBagLayout()).apply {
  isOpaque = false
  add(part, GridBagConstraints().apply {
    weightx = if (fill) 1.0 else 0.0
    this.fill = if (fill) GridBagConstraints.HORIZONTAL else GridBagConstraints.NONE
  })
}

private fun JComponent.bind(code: Int, modifiers: Int = 0, action: () -> Unit) {
  val key = KeyStroke.getKeyStroke(code, modifiers)
  getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(key, key)
  getInputMap(JComponent.WHEN_FOCUSED).put(key, key)
  actionMap.put(key, object : AbstractAction() {
    override fun actionPerformed(event: java.awt.event.ActionEvent) = action()
  })
}

/** The path in the thread's folder of the page at [url], when the tab is one [ofFile]; null for any other address. */
internal fun localPagePath(url: String, ofFile: Boolean): String? =
  url.takeIf { ofFile }?.let(::browserUrl)?.let { java.net.URI(it) }?.takeIf { localHtmlHost(it.host) }?.let { it.path.orEmpty().removePrefix("/").ifEmpty { "/" } }

/** What the control strip under the address shows; null when the strip is hidden. */
internal data class ControlStripLook(val text: String, val button: String, val tip: String)

internal fun controlStripLook(
  state: BrowserState, agentName: String, noThread: Boolean, gone: Boolean, works: Boolean, showSite: Boolean = true,
): ControlStripLook? {
  if (noThread || gone || state.control == BrowserControl.NONE) return null
  if (state.control == BrowserControl.USER && state.userOnly) {
    if (state.address.isBlank()) return null
    return ControlStripLook(
      text = browserWord("control.onlyYou"),
      button = browserWord("control.share", agentName),
      tip = browserWord("control.share.tip", agentName),
    )
  }
  val agent = state.control == BrowserControl.AGENT
  val site = browserSite(state.address)?.takeIf { showSite }?.let { " · $it" }.orEmpty()
  val text = (if (agent) browserWord(if (works) "control.works" else "control.agent", agentName) else browserWord("control.user")) + site
  val button = if (agent) "Take over" else "Resume"
  val tip = if (agent) button else browserWord("control.resume.tip", agentName)
  return ControlStripLook(text, button, tip)
}

internal class BrowserPanel(
  private val view: BrowserView,
  private val privateTab: Boolean,
  private val scope: CoroutineScope,
  private val project: Project? = null,
  private val agentName: () -> String = { "Agent" },
  /** Shows the file at a path of the page's origin in the Files window. */
  private val showFile: (String) -> Unit = {},
  motion: () -> j3.ui.kit.SwingMotion? = j3.ui.MotionService::swingOrNull,
  /** Shows a card under the icon, and gives back what closes it. A seam for tests, as is [say]. */
  private val showCard: (PageCardView, JComponent) -> (() -> Unit) = ::showPageCard,
  private val say: (JPanel, String) -> Unit = { from, words -> com.intellij.util.ui.accessibility.AccessibleAnnouncerUtil.announce(from, words, false) },
  /** The tab is of a file of the thread. An address of the web can look like one and is none. */
  private val ofFile: Boolean = false,
  /** What takes something of the page for the next message of the tab's thread. */
  private val messages: PageToMessage? = null,
  /** Brings the thread of the tab to the front. */
  private val openThread: () -> Unit = {},
  private val copyPicture: suspend (ByteArray) -> Unit = ::copyPicture,
  /** The folder of the bookmarks and the history. */
  home: () -> java.nio.file.Path = J3Paths::home,
  /** True when this tab belongs to no thread (#124). */
  private val noThread: Boolean = false,
) : JPanel(BorderLayout()) {
  private var state = view.state.value
  private var dismissed: String? = null
  private var lastVisit: String? = null
  /** From the moment that the address has the focus only the user changes its text, until they leave it, press Enter or Esc. */
  private var editing = false
  private var retryWaits = false
  /** The page that the open card tells of, and what closes the card. */
  private var cardOf: Pair<PageMark, String>? = null
  private var closeCard: () -> Unit = {}
  private val address = AddressField(UIUtil.getLabelFont())
  private val mark = MarkButton(smallFont(), motion, ::pressMark)
  private val addressBox = AddressBox(address, mark)
  private val back = button("Back", BrowserIcons.of("back")) { view.back() }
  private val forward = button("Forward", BrowserIcons.of("forward")) { view.forward() }
  private val reload = button("Reload", BrowserIcons.of("reload")) { if (state.loading) view.stop() else view.reload() }
  private val external = button(browserWord("open.system"), BrowserIcons.of("system")) { openInSystem() }
  private val tools = button(browserWord("tools"), BrowserIcons.of("tools")) { view.developerTools() }
  /** Hidden until [showThread] says whose tab it is. */
  private val thread = ThreadButton(UIUtil.getLabelFont()) { openThread() }.apply { isVisible = false }
  private var threadMark: ThreadMark? = null
  private val more = button("More browser actions", BrowserIcons.of("more")) { showMenu() }
  /** What stands before the address: with nothing in it, it takes no room. */
  private val ways = middle(row().apply { add(back); add(forward); add(reload) })
  private val noticeText = label("")
  private val notice = strip().apply {
    add(JLabel(AllIcons.General.Error), BorderLayout.WEST)
    add(noticeText, BorderLayout.CENTER)
    add(button("Dismiss", AllIcons.General.Close) { dismissed = state.notice; isVisible = false }, BorderLayout.EAST)
  }
  private val controlText = label("").apply {
    foreground = KitColor.Ink.swing()
    // As high as the button: the line has one height also without it.
    border = JBUI.Borders.empty(KitSpace.s1, 0)
  }
  private val controlBadge = JLabel()
  private val controlButton = LineButton(smallFont()) {
    when (view.state.value.control) {
      BrowserControl.AGENT -> view.takeOver()
      BrowserControl.USER -> giveBack()
      BrowserControl.NONE -> Unit
    }
  }
  /** Resume was pressed, and its question is open. */
  private var resuming = false
  private val control = strip().apply {
    border = BorderFactory.createCompoundBorder(
      BorderFactory.createMatteBorder(0, 0, px(1), 0, KitColor.Border.swing()), JBUI.Borders.empty(KitSpace.s1, KitSpace.s3, KitSpace.s1, KitSpace.s2),
    )
    add(controlBadge, BorderLayout.WEST)
    add(controlText, BorderLayout.CENTER)
    add(controlButton, BorderLayout.EAST)
  }
  internal val sizeBar = PageSizeBar(
    onPick = { size -> view.setPageSize(size) },
    onOwn = { openOwnPageSize() },
  )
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
  /** The sentence behind the bar, over as many lines as the tab needs. */
  private val downText = object : JTextPane() {
    override fun getPreferredSize(): Dimension {
      val words = getFontMetrics(font).stringWidth(text) + px(2)
      val room = minOf(words, px(360), this@BrowserPanel.width - px(2 * KitSpace.s4)).coerceAtLeast(px(80))
      setSize(room, Short.MAX_VALUE.toInt())
      return Dimension(room, super.getPreferredSize().height)
    }
  }.apply {
    isEditable = false
    isFocusable = false
    isOpaque = false
    border = null
    font = UIUtil.getLabelFont()
    foreground = KitColor.Ink.swing()
    styledDocument.setParagraphAttributes(0, 1, SimpleAttributeSet().apply { StyleConstants.setAlignment(this, StyleConstants.ALIGN_CENTER) }, false)
  }
  private val retryHint = label("j3 will try again when this thread’s server returns.").apply { isVisible = false }
  private val cards = CardLayout()
  private val pages = JPanel(cards)
  private val retry = JButton(browserWord("down.retry")).apply { addActionListener { view.reload() } }
  private val system = JButton(browserWord("open.system")).apply { addActionListener { openInSystem() } }
  private val downMark = JLabel()
  private val placesLock = Mutex()
  private val places by lazy { BrowserPlaces(home()) }

  init {
    // A tab that is not shown still counts toward the least width of its editor window: a long label of a card that
    // is not shown would keep a split from giving this window less (#78).
    minimumSize = java.awt.Dimension(0, 0)
    // The editor area sends each Tab to the page. Here it goes on from part to part, as they stand.
    isFocusCycleRoot = true
    // It must be able to have the focus, or Java passes over this round. But it is no stop: its keys are for the parts in it.
    focusTraversalPolicy = object : LayoutFocusTraversalPolicy() {
      override fun accept(part: Component) = part !== this@BrowserPanel && super.accept(part)
    }
    val bar = object : JPanel(BorderLayout(px(KitSpace.s2), 0)) {
      // The middle of the line for each part; the border is a part of the height.
      override fun getPreferredSize() = Dimension(super.getPreferredSize().width, maxOf(px(BAR_HEIGHT), super.getPreferredSize().height))
    }.apply {
      background = KitColor.SurfaceIsland.swing()
      border = BorderFactory.createCompoundBorder(
        BorderFactory.createMatteBorder(0, 0, px(1), 0, KitColor.Border.swing()), KitSwing.horizontalInsets(KitSpace.s2),
      )
      add(ways, BorderLayout.WEST)
      add(middle(addressBox, fill = true), BorderLayout.CENTER)
      add(JPanel(BorderLayout(px(KitSpace.s2), 0)).apply {
        isOpaque = false
        add(thread, BorderLayout.WEST)
        add(middle(row().apply { add(external); add(tools); add(more) }), BorderLayout.CENTER)
      }, BorderLayout.EAST)
    }
    add(JPanel(VerticalLayout(0)).apply {
      add(bar)
      add(notice)
      add(control)
      add(sizeBar)
      add(findBar)
    }, BorderLayout.NORTH)
    val unavailable = JPanel(GridBagLayout()).apply {
      background = KitColor.SurfaceSunken.swing()
      val stack = JPanel(VerticalLayout(px(10), SwingConstants.CENTER)).apply { isOpaque = false }
      for (part in listOf(downMark, downText, retryHint, retry, system)) stack.add(part)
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
        if (address.active) editing = true
        showControl()
        updateMark()
      }
    })
    address.addFocusListener(object : FocusAdapter() {
      override fun focusGained(event: FocusEvent) {
        editing = true
      }

      override fun focusLost(event: FocusEvent) {
        if (event.isTemporary) return
        restoreAddress()
        updateMark()
        showControl()
      }
    })
    address.bind(KeyEvent.VK_ENTER) {
      val path = localPath(state.address)
      when (enterDoes(address.text, path ?: state.address, path != null)) {
        EnterDoes.REFUSE -> message("Enter a web address or search words.")
        EnterDoes.RELOAD -> {
          leaveAddress()
          view.reload()
        }
        EnterDoes.GO, EnterDoes.NEW_TAB -> browserAddress(address.text)?.let(::navigate)
      }
    }
    address.bind(KeyEvent.VK_ESCAPE) { leaveAddress() }
    for (modifier in listOf(KeyEvent.META_DOWN_MASK, KeyEvent.CTRL_DOWN_MASK)) {
      bind(KeyEvent.VK_L, modifier) { address.requestFocusInWindow(); address.selectWhole() }
      bind(KeyEvent.VK_F, modifier) { showFind() }
      bind(KeyEvent.VK_R, modifier) { view.reload() }
      bind(KeyEvent.VK_MINUS, modifier) { view.zoom(-1) }
      bind(KeyEvent.VK_EQUALS, modifier) { view.zoom(1) }
      bind(KeyEvent.VK_0, modifier) { view.zoom(0) }
    }
    view.onMenu = ::showPageMenu
    view.onLeave = { next -> stopAfterPage(next)?.requestFocusInWindow() }
    showState(state)
  }

  override fun doLayout() {
    val parts = parts()
    back.isVisible = BarPart.BACK in parts
    forward.isVisible = BarPart.FORWARD in parts
    reload.isVisible = BarPart.RELOAD in parts
    ways.isVisible = reload.isVisible
    external.isVisible = BarPart.OPEN in parts
    tools.isVisible = BarPart.TOOLS in parts
    thread.short = BarPart.THREAD_NAME !in parts
    mark.words.isVisible = BarPart.MARK_WORDS in parts && !mark.words.text.isNullOrEmpty()
    super.doLayout()
    sizeBar.updateScale(pages.width.takeIf { it > 0 } ?: width, pages.height.takeIf { it > 0 } ?: height)
  }

  private fun openOwnPageSize() {
    val cur = state.pageSize
    val w = (cur?.width ?: pages.width.takeIf { it > 0 } ?: 412).coerceIn(PAGE_SIZE_MIN, PAGE_SIZE_MAX)
    val h = (cur?.height ?: pages.height.takeIf { it > 0 } ?: 915).coerceIn(PAGE_SIZE_MIN, PAGE_SIZE_MAX)
    view.setPageSize(PageSize(w, h, preset = null, owner = SizeOwner.USER))
    sizeBar.focusWidth()
  }

  fun canRetry() = !editing

  /** The parts above the page that a Tab goes to, in its order. */
  internal fun barStops(): List<Component> {
    val policy = focusTraversalPolicy
    val first = policy.getFirstComponent(this) ?: return emptyList()
    // The page has a round of its own in the real engine: what comes after it is not asked for.
    return generateSequence(first) { policy.getComponentAfter(this, it) }.takeWhile { !SwingUtilities.isDescendingFrom(it, pages) }
      .let { all -> val seen = HashSet<Component>(); all.takeWhile(seen::add).toList() }
  }

  /** Where the focus goes from the page: to the start of the bar after its last part, or back to the part before it. */
  internal fun stopAfterPage(next: Boolean): Component? = barStops().let { if (next) it.firstOrNull() else it.lastOrNull() }

  /** The thread of the tab, for the bar and the line under it; null when it was deleted or has none. */
  fun showThread(next: ThreadMark?) {
    threadMark = next
    thread.isVisible = true
    thread.show(next, agentName(), noThread)
    showControl()
    revalidate()
  }

  fun showRetry(waiting: Boolean) {
    retryWaits = waiting
    retryHint.isVisible = waiting && !state.certificate
  }

  fun focusTarget(): JComponent = when {
    state.certificate -> system
    state.unavailable -> retry
    state.address.isBlank() -> address
    else -> view.component
  }

  private fun giveBack() {
    if (resuming) return
    resuming = true
    showControl()
    scope.launch {
      try {
        view.resume()
      }
      finally {
        resuming = false
        showControl()
      }
    }
  }

  /** The line of who has the tab, or what Enter does while the user changes the address of a page from a file. */
  private fun showControl() {
    val path = localPath(state.address)
    val beside = editing && path != null && address.text != path
    // A thread that was deleted or a no-thread tab controls nothing, and gets nothing back.
    val gone = thread.isVisible && threadMark == null
    val look = if (beside) null else controlStripLook(state, agentName(), noThread, gone, threadMark?.works == true, showSite = external.isEnabled)
    control.isVisible = beside || look != null
    controlButton.isVisible = !beside
    val badge = threadMark?.tab?.takeIf { !beside && state.control == BrowserControl.AGENT }
    controlBadge.icon = badge?.let(::ThreadTabIcon)
    controlBadge.isVisible = badge != null
    if (beside) {
      controlText.text = browserWord("file.enter")
      return
    }
    if (look == null) return
    val agent = state.control == BrowserControl.AGENT
    controlText.text = look.text
    controlButton.text = look.button
    controlButton.getAccessibleContext().accessibleName = look.button
    controlButton.toolTipText = look.tip
    controlButton.isEnabled = agent || !state.moving && !resuming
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

  /** The path in the thread's folder of the page of a file; null for any other. Its private host is never shown. */
  private fun localPath(url: String): String? = localPagePath(url, ofFile)

  /** [state] with the path of a file in place of its address, for what is said of it. */
  private fun named(state: BrowserState) = localPath(state.address)?.let { state.copy(address = it) } ?: state

  /** The address as it is copied: the page that is shown, or the one on its way to an empty tab; the path of a file. */
  internal fun shownAddress(state: BrowserState = this.state): String? = browserUrl(state.address)?.let { localPath(it) ?: it }

  private fun openInSystem(address: String = state.address) {
    browserUrl(address)?.takeUnless { localPath(it) != null }?.let { BrowserUtil.browse(it) }
  }

  /** What the page is, for the icon before the address. */
  private fun updateMark() {
    val path = localPath(state.address)
    mark.show(pageMark(state, path != null, edited = editing && address.text != (path ?: state.address)))
    mark.words.isVisible = BarPart.MARK_WORDS in parts() && !mark.words.text.isNullOrEmpty()
  }

  private fun pressMark() {
    val shown = mark.mark ?: return
    val card = pageCard(shown, state.address, localPath(state.address), privateTab) ?: return
    val address = state.address
    cardOf = shown to address
    closeCard = showCard(PageCardView(card, BrowserIcons.of(shown), UIUtil.getLabelFont(), smallFont()) { link ->
      cardOf = null
      closeCard()
      when (link) {
        CardLink.SYSTEM_BROWSER -> openInSystem(address)
        CardLink.SHOW_IN_FILES -> localPath(address)?.let(showFile)
        CardLink.TRY_AGAIN -> view.reload()
      }
    }, mark.button)
  }

  private fun parts() = barParts((width / JBUIScale.scale(1f)).toInt())

  private fun leaveAddress() {
    restoreAddress()
    updateMark()
    showControl()
    view.component.requestFocusInWindow()
  }

  /** Puts the address of the page back. */
  private fun restoreAddress() {
    editing = false
    val path = localPath(state.address)
    val shown = path ?: state.address
    address.localFile = path
    if (address.text != shown) address.text = shown
    else if (address.active) return
    // The text of the page is no text of the user.
    editing = false
    address.caretPosition = 0
    address.scrollOffset = 0
    address.repaint()
  }

  private fun navigate(url: String) {
    val safe = browserUrl(url) ?: return
    leaveAddress()
    view.navigate(safe)
  }

  private fun message(text: String) {
    noticeText.text = text
    notice.isVisible = true
    revalidate()
  }

  fun showState(next: BrowserState) {
    if (next.notice != state.notice) dismissed = null
    browserSaid(named(state), named(next))?.let { say(this, it) }
    state = next
    if (!editing) restoreAddress()
    updateMark()
    // A card speaks for the page that it was opened on.
    if (cardOf != null && cardOf != mark.mark to next.address) {
      cardOf = null
      closeCard()
    }
    back.isEnabled = next.back
    forward.isEnabled = next.forward
    external.isEnabled = browserUrl(next.address)?.let { !localHtmlHost(java.net.URI(it).host) } == true
    reload.icon = BrowserIcons.of(if (next.loading) "stop" else "reload")
    reload.toolTipText = if (next.loading) "Stop loading" else "Reload"
    reload.getAccessibleContext().accessibleName = reload.toolTipText
    reload.isEnabled = next.address.isNotBlank() || next.loading
    notice.isVisible = !next.notice.isNullOrBlank() && next.notice != dismissed
    noticeText.text = next.notice.orEmpty()
    showControl()
    sizeBar.show(next.pageSize, agentName(), pages.width.takeIf { it > 0 } ?: width, pages.height.takeIf { it > 0 } ?: height)
    downText.text = if (next.certificate) pageCard(PageMark.CERTIFICATE, next.address, null, privateTab)?.text else downWords(named(next).address)
    downMark.icon = BrowserIcons.of(if (next.certificate) "certificate" else "no-answer-quiet")
    retry.isVisible = !next.certificate
    system.isVisible = next.certificate
    retryHint.isVisible = retryWaits && !next.certificate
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
      if (more.isShowing) menu(saved).show(more, 0, more.height)
    }
  }

  /** The rows of the three dots. [saved]: null when the tab keeps nothing, or when it could not be read. */
  internal fun menu(saved: BrowserEntries?): JPopupMenu {
    val kept = saved ?: BrowserEntries()
    val url = savedAddress(state.address)
    val facts = facts().copy(
      bookmarked = if (url == null || saved == null) null else url in kept.bookmarks, hasBookmarks = kept.bookmarks.isNotEmpty(), hasHistory = kept.history.isNotEmpty())
    return browserMenuView(browserMenu(facts), { view.state.value.zoom }, view::zoom, lists = { act ->
      when (act) {
        BrowserAct.PAGE_SIZE -> pageSizeMenuItems(state.pageSize, view::setPageSize, ::openOwnPageSize)
        BrowserAct.BOOKMARKS -> grouped(kept.bookmarks.map { address ->
          menuList(address, null, listOf(
            menuRow(browserWord("menu.open")) { navigate(address) }, menuRow(browserWord("menu.unbookmark")) { changePlaces { removeBookmark(address) } }))
        })
        BrowserAct.HISTORY -> grouped(kept.history.map { address -> menuRow(address) { navigate(address) } }) + menuRow(browserWord("menu.history.clear")) { changePlaces { clearHistory() } }
        else -> null
      }
    }, run = At(state, view.document).let { at -> { act -> run(act, at) } })
  }

  /** The rows of a right click on [spot]. */
  internal fun pageMenu(spot: WebSpot): JPopupMenu = browserMenuView(pageMenu(spot, facts())) { act ->
    if (view.still(spot)) run(act, spot) else pageChanged()
  }

  private fun facts() = MenuFacts(state, localPath(state.address) != null, privateTab, parts(), bookmarked = null, messages?.takes() == true, shots = true)

  private fun showPageMenu(spot: WebSpot) {
    if (view.component.isShowing) pageMenu(spot).show(view.component, spot.x, spot.y)
  }

  /** Said again for each press, also after it was dismissed. */
  private fun pageChanged() {
    dismissed = null
    message(browserWord("page.changed"))
  }

  /** The page on which a menu was opened: its rows are about that one. */
  private class At(val state: BrowserState, val document: Long)

  private fun run(act: BrowserAct, spot: WebSpot) {
    when (act) {
      BrowserAct.LINK_TAB -> spot.link?.let { view.openInTab(it, spot) }
      BrowserAct.LINK_SYSTEM -> spot.link?.let(::openInSystem)
      BrowserAct.COPY_LINK -> spot.link?.let(::copy)
      BrowserAct.PICTURE_TAB -> spot.picture?.let { view.openInTab(it, spot) }
      BrowserAct.SAVE_PICTURE -> view.savePicture(spot)
      BrowserAct.COPY_PICTURE -> shoot(spot.document, { view.picture(spot) }, copyPicture)
      BrowserAct.ADD_PICTURE -> addPicture(At(state, spot.document)) { view.picture(spot) }
      BrowserAct.COPY_PICTURE_ADDRESS -> spot.picture?.let(::copy)
      BrowserAct.SEARCH_WEB -> view.openInTab(browserSearch(spot.selection), spot)
      BrowserAct.ADD_LINK -> spot.link?.let { said(messages?.link(it)) }
      BrowserAct.ADD_TEXT -> said(messages?.text(state.title, named(state).address, spot.selection))
      BrowserAct.CUT -> view.edit(WebEdit.CUT, spot)
      BrowserAct.COPY -> view.edit(WebEdit.COPY, spot)
      BrowserAct.PASTE -> view.edit(WebEdit.PASTE, spot)
      BrowserAct.SELECT_ALL -> view.edit(WebEdit.SELECT_ALL, spot)
      else -> run(act, At(state, spot.document))
    }
  }

  /** [added]: false when the thread of the tab was settled or deleted since the menu opened. */
  private fun said(added: Boolean?) {
    if (added == false && messages?.takes() == false) message(browserWord("messages.none"))
  }

  /** Makes a picture of the page [document] and hands it to [use]. */
  private fun shoot(document: Long, take: suspend () -> ByteArray?, use: suspend (ByteArray) -> Unit) {
    scope.launch {
      val png = take()
      if (png == null) if (view.document != document) pageChanged() else message(browserWord("shot.failed"))
      else try {
        use(png)
      }
      catch (_: IOException) {
        message(browserWord("shot.failed"))
      }
    }
  }

  private fun addPicture(at: At, take: suspend () -> ByteArray?) {
    val address = named(at.state).address
    shoot(at.document, take) { said(messages?.picture(it, address)) }
  }

  private fun copy(text: String) = CopyPasteManager.getInstance().setContents(java.awt.datatransfer.StringSelection(text))

  /** At most twelve rows at once; the rest stands under "More". */
  private fun grouped(rows: List<JMenuItem>): List<JMenuItem> =
    if (rows.size <= 12) rows else rows.take(12) + menuList(browserWord("menu.more"), null, grouped(rows.drop(12)))

  private fun run(act: BrowserAct, at: At) {
    when (act) {
      BrowserAct.BACK -> view.back()
      BrowserAct.FORWARD -> view.forward()
      BrowserAct.NEW_TAB -> view.newTab()
      BrowserAct.RELOAD -> view.reload()
      BrowserAct.COPY_ADDRESS, BrowserAct.COPY_PATH -> shownAddress(at.state)?.let(::copy)
      BrowserAct.SYSTEM_BROWSER -> openInSystem(at.state.address)
      BrowserAct.BOOKMARK -> at.state.address.let { url -> changePlaces { bookmark(url, false) } }
      BrowserAct.UNBOOKMARK -> savedAddress(at.state.address)?.let { url -> changePlaces { removeBookmark(url) } }
      BrowserAct.FIND -> showFind()
      BrowserAct.COPY_SHOT -> shoot(at.document, { view.screenshot(at.document) }, copyPicture)
      BrowserAct.ADD_SHOT -> addPicture(at) { view.screenshot(at.document) }
      BrowserAct.TOOLS -> view.developerTools()
      BrowserAct.CLEAR_DATA -> clearData()
      BrowserAct.CLOSE -> view.close()
      else -> Unit
    }
  }
}
