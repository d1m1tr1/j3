package j3.ui.web

import com.intellij.openapi.util.IconLoader
import com.intellij.util.ui.JBUI
import j3.ui.kit.KitColor
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing
import j3.ui.kit.SwingMotion
import j3.ui.kit.liveRing
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.Font
import java.awt.FontMetrics
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.RoundRectangle2D
import javax.swing.AbstractAction
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTextField
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import javax.swing.plaf.basic.BasicTextFieldUI

/** The height of the field and of the buttons of the bar, and of the bar itself, in px at 100 %. */
internal const val BAR_CONTROL = 28
internal const val BAR_HEIGHT = 40

/**
 * The address on one line. Its text is always the whole address, or the path of a file: copying, the screen reader and the
 * keys have it. Only the drawing is shorter while the field has no focus ([fitAddress]).
 */
internal class AddressField(font: Font) : JTextField() {
  /** The path of the file that the page is from; null for a page of the web. */
  var localFile: String? = null

  /** Whether the user is in the field. A window behind keeps what they typed, and draws it as an address that is not edited. */
  var active = false
    private set
  private var pressed = false

  init {
    isOpaque = false
    // Not null: a change of the theme would give the field the frame of that theme, inside the one of the box.
    border = JBUI.Borders.empty()
    this.font = font
    foreground = KitSwing.color(KitColor.Ink)
    caretColor = foreground
    selectionColor = KitSwing.color(KitColor.Selection)
    selectedTextColor = foreground
    getAccessibleContext().accessibleName = browserWord("address")
    addFocusListener(object : FocusAdapter() {
      override fun focusGained(event: FocusEvent) {
        active = true
        if (event.cause == FocusEvent.Cause.TRAVERSAL_FORWARD || event.cause == FocusEvent.Cause.TRAVERSAL_BACKWARD) selectWhole()
        repaint()
      }

      override fun focusLost(event: FocusEvent) {
        active = false
        pressed = false
        repaint()
      }
    })
    addMouseListener(object : MouseAdapter() {
      override fun mouseReleased(event: MouseEvent) {
        // The press that brought the focus selects all; a drag selected what it covers.
        if (pressed && selectionStart == selectionEnd) selectWhole()
        pressed = false
      }
    })
  }

  override fun processMouseEvent(event: MouseEvent) {
    if (event.id == MouseEvent.MOUSE_PRESSED) pressed = !active && SwingUtilities.isLeftMouseButton(event)
    super.processMouseEvent(event)
  }

  /** Selects the whole address, with its start in sight. */
  fun selectWhole() {
    caretPosition = document.length
    moveCaretPosition(0)
    scrollOffset = 0
  }

  /** The plain field: the look of the bar is that of [AddressBox]. */
  override fun updateUI() = setUI(BasicTextFieldUI())

  override fun getMinimumSize() = Dimension(0, preferredSize.height)

  /** What is drawn without the focus in [room], measured as it is drawn: by the [metrics] of the picture, which follow the scale of the screen. */
  fun drawn(room: Int = width, metrics: FontMetrics = getFontMetrics(font)): AddressText = fitAddress(addressText(text, localFile), room, metrics::stringWidth)

  /** Where the text stands. */
  fun line(metrics: FontMetrics): Int = (height - metrics.height) / 2 + metrics.ascent

  override fun paintComponent(g: Graphics) {
    if (active && text.isNotEmpty()) {
      super.paintComponent(g)
      return
    }
    // The caret of an empty field is drawn too.
    if (active) super.paintComponent(g)
    val copy = g.create() as Graphics2D
    try {
      com.intellij.util.ui.GraphicsUtil.setupAntialiasing(copy)
      val metrics = copy.getFontMetrics(font)
      copy.font = font
      val line = line(metrics)
      if (text.isEmpty()) {
        copy.color = KitSwing.color(KitColor.InkMuted)
        copy.drawString(browserWord("address.empty"), 0, line)
        return
      }
      val parts = drawn(width, metrics)
      var x = 0
      // Each part by itself: a text that runs from right to left stays in its place.
      for ((part, color) in listOf(parts.before to KitColor.InkMuted, parts.strong to KitColor.Ink, parts.after to KitColor.InkMuted)) {
        if (part.isEmpty()) continue
        copy.color = KitSwing.color(color)
        copy.drawString(part, x, line)
        x += metrics.stringWidth(part)
      }
    }
    finally {
      copy.dispose()
    }
  }
}

/** j3's line icons of the browser, by the names of `icons/j3/browser`. */
internal object BrowserIcons {
  private val loaded = java.util.concurrent.ConcurrentHashMap<String, Icon>()

  fun of(name: String): Icon = loaded.computeIfAbsent(name) { IconLoader.getIcon("/icons/j3/browser/$it.svg", BrowserIcons::class.java) }

  /** The icon of [mark]; null while a page loads: the ring stands there. */
  fun of(mark: PageMark): Icon? = when (mark) {
    PageMark.NEW -> "search"
    PageMark.FILE -> "file"
    PageMark.CERTIFICATE -> "certificate"
    PageMark.LOADING -> null
    PageMark.NO_ANSWER -> "no-answer"
    PageMark.THIS_COMPUTER -> "computer"
    PageMark.SECURE -> "lock"
    PageMark.NOT_SECURE -> "open-lock"
  }?.let(::of)
}

/** What the page is: the icon, a button that opens its card, and the words of a warning beside it. */
internal class MarkButton(small: Font, private val motion: () -> SwingMotion?, press: () -> Unit) : JPanel(BorderLayout()) {
  val button = object : JButton() {
    override fun getPreferredSize() = Dimension(KitSwing.space(24), KitSwing.space(22))
    override fun getMinimumSize() = preferredSize
  }
  val words = JLabel().apply {
    putClientProperty("html.disable", true)
    font = small
    border = JBUI.Borders.emptyRight(KitSpace.s1)
  }
  var mark: PageMark? = null
    private set

  init {
    isOpaque = false
    button.apply {
      isOpaque = false
      isContentAreaFilled = false
      isRolloverEnabled = true
      border = JBUI.Borders.empty()
      putClientProperty("JButton.buttonType", "toolBarButton")
      addActionListener { press() }
      bindKey(KeyEvent.VK_ENTER, press)
      bindKey(KeyEvent.VK_SPACE, press)
    }
    add(button, BorderLayout.WEST)
    add(words, BorderLayout.CENTER)
    show(PageMark.NEW)
  }

  private fun JButton.bindKey(code: Int, press: () -> Unit) {
    val key = KeyStroke.getKeyStroke(code, 0)
    getInputMap(WHEN_FOCUSED).put(key, key)
    actionMap.put(key, object : AbstractAction() {
      override fun actionPerformed(event: java.awt.event.ActionEvent) = press()
    })
  }

  fun show(next: PageMark) {
    if (next == mark) return
    mark = next
    // The ring takes the place of the icon; any other mark ends it.
    val ring = liveRing(button, next == PageMark.LOADING, motion())
    button.icon = ring ?: BrowserIcons.of(next)
    button.toolTipText = markSaid(next)
    button.accessibleContext.accessibleName = markSaid(next)
    words.text = markWords(next).orEmpty()
    words.foreground = KitSwing.color(if (next == PageMark.NOT_SECURE) KitColor.Warning else KitColor.Danger)
    // The button beside the words has the name of both.
    words.accessibleContext.accessibleName = ""
    revalidate()
    repaint()
  }
}

/** The edge around the [field], with [mark] before it. */
internal class AddressBox(private val field: AddressField, mark: JComponent) : JPanel(BorderLayout(KitSwing.space(KitSpace.s1), 0)) {
  init {
    isOpaque = false
    border = JBUI.Borders.empty(KitSpace.s0_5, KitSpace.s0_5, KitSpace.s0_5, KitSpace.s2)
    add(mark, BorderLayout.WEST)
    add(field, BorderLayout.CENTER)
    field.addFocusListener(object : FocusAdapter() {
      override fun focusGained(e: FocusEvent) = repaint()
      override fun focusLost(e: FocusEvent) = repaint()
    })
  }

  /** The same height for every address. A larger font of the interface gets the room that its line needs. */
  override fun getPreferredSize() = Dimension(KitSwing.space(150), maxOf(KitSwing.space(BAR_CONTROL), field.getFontMetrics(field.font).height + KitSwing.space(KitSpace.s1_5)))

  override fun paintComponent(g: Graphics) {
    val copy = g.create() as Graphics2D
    try {
      copy.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      copy.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
      val stroke = KitSwing.space(if (field.active) 2 else 1).toDouble()
      val arc = KitSwing.space(KitRadius.control) * 2.0
      copy.color = KitSwing.color(if (field.active) KitColor.FocusRing else KitColor.BorderStrong)
      copy.stroke = BasicStroke(stroke.toFloat())
      copy.draw(RoundRectangle2D.Double(stroke / 2, stroke / 2, width - stroke, height - stroke, arc, arc))
    }
    finally {
      copy.dispose()
    }
  }
}

/** The button at the end of a line under the bar: its words in an edge, 24 high. */
internal class LineButton(small: Font, press: () -> Unit) : JButton() {
  init {
    font = small
    foreground = KitSwing.color(KitColor.Ink)
    isOpaque = false
    isContentAreaFilled = false
    isFocusPainted = false
    isRolloverEnabled = true
    border = KitSwing.horizontalInsets(KitSpace.s2)
    addActionListener { press() }
  }

  /** The look is drawn here: a button of the theme is higher than the line. */
  override fun updateUI() = setUI(javax.swing.plaf.basic.BasicButtonUI())

  override fun getPreferredSize() = getFontMetrics(font).let { metrics ->
    Dimension(metrics.stringWidth(text.orEmpty()) + KitSwing.space(2 * KitSpace.s2 + 2), maxOf(KitSwing.space(KitSpace.s6), metrics.height + KitSwing.space(KitSpace.s1)))
  }

  override fun paintComponent(g: Graphics) {
    val copy = g.create() as Graphics2D
    try {
      com.intellij.util.ui.GraphicsUtil.setupAntialiasing(copy)
      copy.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      copy.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
      val stroke = KitSwing.space(if (isFocusOwner) 2 else 1).toDouble()
      val arc = KitSwing.space(KitRadius.control) * 2.0
      val edge = RoundRectangle2D.Double(stroke / 2, stroke / 2, width - stroke, height - stroke, arc, arc)
      copy.color = KitSwing.color(if (isEnabled && (model.isRollover || model.isPressed)) KitColor.SurfaceControl else KitColor.SurfaceIsland)
      copy.fill(edge)
      copy.color = KitSwing.color(if (isFocusOwner) KitColor.FocusRing else KitColor.BorderStrong)
      copy.stroke = BasicStroke(stroke.toFloat())
      copy.draw(edge)
      copy.font = font
      copy.color = KitSwing.color(if (isEnabled) KitColor.Ink else KitColor.InkSubtle)
      val metrics = copy.fontMetrics
      copy.drawString(text.orEmpty(), (width - metrics.stringWidth(text.orEmpty())) / 2, (height - metrics.height) / 2 + metrics.ascent)
    }
    finally {
      copy.dispose()
    }
  }
}
