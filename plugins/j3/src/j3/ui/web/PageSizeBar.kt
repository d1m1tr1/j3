package j3.ui.web

import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import j3.browser.PAGE_SIZE_MAX
import j3.browser.PAGE_SIZE_MIN
import j3.browser.PageSize
import j3.browser.SizeOwner
import j3.browser.SizePreset
import j3.browser.fitViewport
import j3.browser.validPageSize
import j3.ui.kit.KitColor
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing
import j3.ui.kit.kitType
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.geom.RoundRectangle2D
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JTextField
import javax.swing.SwingConstants

private const val NARROW_SIZE_BAR = 420

private fun sizeIconName(preset: SizePreset?): String = when (preset) {
  SizePreset.PHONE -> "phone"
  SizePreset.TABLET -> "tablet"
  SizePreset.DESKTOP -> "computer"
  null -> "phone"
}

/** Builds the submenu rows for `Page size` (board S1 & S2). */
internal fun pageSizeMenuItems(
  current: PageSize?,
  onPick: (PageSize?) -> Unit,
  onOwn: () -> Unit,
): List<JMenuItem> {
  val items = ArrayList<JMenuItem>()
  val tabLabel = if (current == null) "${browserWord("size.tab")}  ✓" else browserWord("size.tab")
  items += menuRow(tabLabel, null) { onPick(null) }
  for (preset in SizePreset.entries) {
    val chosen = current?.preset == preset
    val mark = if (chosen) "✓ " else ""
    val key = "$mark${preset.width} × ${preset.height}"
    items += menuRow(preset.label, sizeIconName(preset), key) {
      onPick(PageSize(preset.width, preset.height, preset, SizeOwner.USER))
    }
  }
  val ownLabel = if (current != null && current.preset == null) "${browserWord("size.own")}  ✓" else browserWord("size.own")
  items += menuRow(ownLabel, null) { onOwn() }
  return items
}

private const val BAR_STROKE_PX = 1
private const val NUM_BOX_MIN_W = 48
private const val NUM_BOX_MIN_H = 22
private const val NUM_BOX_PAD_X = 14
private const val NUM_BOX_PAD_Y = 6

/**
 * The line under the address while a page size is set (#130, board S2).
 * Shows preset selector (icon-only when narrow), editable width × height (240–3840), Turn (swap),
 * live scale percentage, optional "Set by <Agent>", and Reset.
 */
internal class PageSizeBar(
  private val onPick: (PageSize?) -> Unit,
  private val onOwn: () -> Unit,
  private val isFocused: (NumberBox) -> Boolean = { it.isFocusOwner },
) : JPanel(BorderLayout(JBUI.scale(KitSpace.s2), 0)) {
  private val smallFont: Font = UIUtil.getLabelFont().let { it.deriveFont(kitType(it.size).secondary.size.toFloat()) }
  private var current: PageSize? = null
  private var updating = false
  private var narrow = false

  internal val presetButton = JButton().apply {
    font = smallFont
    foreground = KitSwing.color(KitColor.Ink)
    isOpaque = false
    isContentAreaFilled = false
    isFocusPainted = false
    isRolloverEnabled = true
    border = JBUI.Borders.empty(KitSpace.s0_5, KitSpace.s1)
    putClientProperty("JButton.buttonType", "toolBarButton")
    addActionListener { showPresetPopup() }
  }

  internal val widthField = NumberBox(smallFont, { updating }) { applyNumbers() }.apply {
    getAccessibleContext().accessibleName = "Page width"
  }
  internal val heightField = NumberBox(smallFont, { updating }) { applyNumbers() }.apply {
    getAccessibleContext().accessibleName = "Page height"
  }
  private val timesLabel = JLabel("×").apply {
    font = smallFont
    foreground = KitSwing.color(KitColor.InkMuted)
  }
  internal val turnButton = JButton().apply {
    icon = BrowserIcons.of("turn")
    toolTipText = browserWord("size.turn")
    getAccessibleContext().accessibleName = browserWord("size.turn")
    isOpaque = false
    isContentAreaFilled = false
    isFocusPainted = false
    isRolloverEnabled = true
    border = JBUI.Borders.empty(KitSpace.s0_5, KitSpace.s1)
    putClientProperty("JButton.buttonType", "toolBarButton")
    addActionListener {
      val ps = current ?: return@addActionListener
      onPick(ps.turned().copy(owner = SizeOwner.USER))
    }
  }
  internal val scaleLabel = JLabel().apply {
    font = smallFont
    foreground = KitSwing.color(KitColor.InkMuted)
    border = JBUI.Borders.emptyLeft(KitSpace.s1)
  }
  internal val setByLabel = JLabel().apply {
    font = smallFont
    foreground = KitSwing.color(KitColor.InkMuted)
    isVisible = false
  }
  internal val resetButton = LineButton(smallFont) { onPick(null) }.apply {
    text = browserWord("size.reset")
    getAccessibleContext().accessibleName = browserWord("size.reset")
    toolTipText = browserWord("size.reset")
  }

  init {
    background = JBColor(KitColor.SurfaceSunken.light, KitColor.SurfaceSunken.dark)
    border = BorderFactory.createCompoundBorder(
      BorderFactory.createMatteBorder(0, 0, JBUI.scale(BAR_STROKE_PX), 0, JBColor(KitColor.Border.light, KitColor.Border.dark)),
      JBUI.Borders.empty(KitSpace.s1, KitSpace.s3, KitSpace.s1, KitSpace.s2),
    )
    isVisible = false

    val left = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(KitSpace.s1_5), 0)).apply {
      isOpaque = false
      add(presetButton)
      add(widthField)
      add(timesLabel)
      add(heightField)
      add(turnButton)
      add(scaleLabel)
    }
    val right = JPanel(FlowLayout(FlowLayout.RIGHT, JBUI.scale(KitSpace.s2), 0)).apply {
      isOpaque = false
      add(setByLabel)
      add(resetButton)
    }
    add(left, BorderLayout.WEST)
    add(right, BorderLayout.EAST)
  }

  fun show(size: PageSize?, agentName: String, tabWidth: Int, tabHeight: Int) {
    current = size
    isVisible = size != null
    if (size == null) return
    narrow = tabWidth in 1 until NARROW_SIZE_BAR
    presetButton.icon = BrowserIcons.of(sizeIconName(size.preset))
    presetButton.text = if (narrow) "" else "${size.label} ▾"
    presetButton.toolTipText = size.label
    presetButton.getAccessibleContext().accessibleName = browserWord("menu.size") + ": " + size.label
    updating = true
    try {
      // Only preserve a focused field's text if the user actually edited it; an untouched focused field tracks newer sizes.
      if (!isFocused(widthField) || !widthField.dirty) {
        widthField.text = size.width.toString()
        widthField.dirty = false
      }
      if (!isFocused(heightField) || !heightField.dirty) {
        heightField.text = size.height.toString()
        heightField.dirty = false
      }
      widthField.invalid = false
      heightField.invalid = false
    }
    finally {
      updating = false
    }
    updateScale(tabWidth, tabHeight)
    val showOwner = size.byAgent && !narrow
    setByLabel.isVisible = showOwner
    if (showOwner) setByLabel.text = browserWord("size.setBy", agentName)
    getAccessibleContext().accessibleName = browserWord("size.said", size.width.toString(), size.height.toString())
  }

  fun updateScale(tabWidth: Int, tabHeight: Int) {
    val ps = current ?: return
    val w = tabWidth.coerceAtLeast(1)
    val h = tabHeight.coerceAtLeast(1)
    val fit = fitViewport(w, h, ps.width, ps.height)
    scaleLabel.text = "${fit.percent} %"
    val nextNarrow = tabWidth in 1 until NARROW_SIZE_BAR
    if (nextNarrow != narrow) {
      narrow = nextNarrow
      presetButton.text = if (narrow) "" else "${ps.label} ▾"
      setByLabel.isVisible = ps.byAgent && !narrow
    }
  }

  fun focusWidth() {
    widthField.requestFocusInWindow()
    widthField.selectAll()
  }

  private fun showPresetPopup() {
    val popup = JPopupMenu().apply {
      background = KitSwing.color(KitColor.SurfaceIsland)
      for (item in pageSizeMenuItems(current, onPick, onOwn)) add(item)
    }
    popup.show(presetButton, 0, presetButton.height)
  }

  private fun applyNumbers() {
    if (updating) return
    // Ignore untouched fields on focus-lost/Enter so a focused field never overwrites a newer agent size with stale text (#130).
    if (!widthField.dirty && !heightField.dirty) {
      val ps = current ?: return
      updating = true
      try {
        widthField.text = ps.width.toString()
        heightField.text = ps.height.toString()
      }
      finally {
        updating = false
      }
      return
    }
    val w = widthField.text.trim().toIntOrNull()
    val h = heightField.text.trim().toIntOrNull()
    val okW = w != null && w in PAGE_SIZE_MIN..PAGE_SIZE_MAX
    val okH = h != null && h in PAGE_SIZE_MIN..PAGE_SIZE_MAX
    widthField.invalid = !okW
    heightField.invalid = !okH
    val tip = browserWord("size.range")
    widthField.toolTipText = if (okW) null else tip
    heightField.toolTipText = if (okH) null else tip
    widthField.repaint()
    heightField.repaint()
    if (!okW || !okH || w == null || h == null || !validPageSize(w, h)) return
    widthField.dirty = false
    heightField.dirty = false
    val ps = current
    if (ps != null && ps.width == w && ps.height == h) return
    val matchedPreset = SizePreset.entries.firstOrNull { (it.width == w && it.height == h) || (it.height == w && it.width == h) }
    onPick(PageSize(w, h, matchedPreset, SizeOwner.USER))
  }
}

/** Compact numeric field (4 digits) with rounded Kit border and danger edge on out-of-range input. */
internal class NumberBox(small: Font, private val isUpdating: () -> Boolean, onCommit: () -> Unit) : JTextField(4) {
  var invalid: Boolean = false
  var dirty: Boolean = false

  init {
    font = small
    foreground = KitSwing.color(KitColor.Ink)
    background = KitSwing.color(KitColor.SurfaceIsland)
    horizontalAlignment = SwingConstants.CENTER
    isOpaque = false
    border = JBUI.Borders.empty(KitSpace.s0_5, KitSpace.s1)
    document.addDocumentListener(object : javax.swing.event.DocumentListener {
      override fun insertUpdate(e: javax.swing.event.DocumentEvent) { if (!isUpdating()) dirty = true }
      override fun removeUpdate(e: javax.swing.event.DocumentEvent) { if (!isUpdating()) dirty = true }
      override fun changedUpdate(e: javax.swing.event.DocumentEvent) { if (!isUpdating()) dirty = true }
    })
    addActionListener { onCommit() }
    addFocusListener(object : FocusAdapter() {
      override fun focusLost(e: FocusEvent) {
        if (!e.isTemporary) onCommit()
      }
    })
  }

  override fun getPreferredSize(): Dimension {
    val fm = getFontMetrics(font)
    return Dimension(maxOf(JBUI.scale(NUM_BOX_MIN_W), fm.stringWidth("3840") + JBUI.scale(NUM_BOX_PAD_X)), maxOf(JBUI.scale(NUM_BOX_MIN_H), fm.height + JBUI.scale(NUM_BOX_PAD_Y)))
  }

  override fun paintComponent(g: Graphics) {
    val g2 = g.create() as Graphics2D
    try {
      g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      val arc = JBUI.scale(KitRadius.control) * 2.0
      val stroke = JBUI.scale(BAR_STROKE_PX).toFloat()
      val rect = RoundRectangle2D.Double(stroke / 2.0, stroke / 2.0, width - stroke.toDouble(), height - stroke.toDouble(), arc, arc)
      g2.color = KitSwing.color(KitColor.SurfaceIsland)
      g2.fill(rect)
      g2.color = KitSwing.color(
        when {
          invalid -> KitColor.Danger
          isFocusOwner -> KitColor.FocusRing
          else -> KitColor.BorderStrong
        }
      )
      g2.stroke = BasicStroke(stroke)
      g2.draw(rect)
    }
    finally {
      g2.dispose()
    }
    super.paintComponent(g)
  }
}
