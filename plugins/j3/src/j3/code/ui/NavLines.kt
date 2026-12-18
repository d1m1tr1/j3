package j3.code.ui

import j3.code.CAP_NOTICE_BODY
import j3.code.IndexStatus
import j3.ui.kit.KitColor
import j3.ui.kit.KitSpace
import j3.ui.kit.METER_CORNER
import j3.ui.kit.METER_H
import j3.ui.kit.swingColor
import java.awt.Dimension
import java.awt.Graphics
import javax.swing.JComponent

/** One line of [parts] in a rounded box that floats: a one-line answer (padding 3 and 10) and the hover line (6 and 10). */
private class FloatingLine(private val look: NavLook, private val parts: List<Part>, private val padY: Int, private val maxWidth: Int) : NavPart() {
  init {
    isOpaque = false
    getAccessibleContext().accessibleName = parts.joinToString("") { it.text }
  }

  override fun getPreferredSize(): Dimension =
    Dimension(minOf(look.px(maxWidth), partsWidth(look, parts) + 2 * look.px(10) + 2), 2 * look.px(padY) + look.px(18) + 2)

  override fun paintComponent(graphics: Graphics) {
    val g = graphics.smooth()
    try {
      g.fillRound(look.color(NavShades.popupGround), 0, 0, width, height, look.px(6))
      g.lineRound(look.color(NavShades.popupLine), 0, 0, width, height, look.px(6))
      g.clipRect(1 + look.px(10), 0, width - 2 - 2 * look.px(10), height)
      drawParts(g, look, parts, 1 + look.px(10), baseline(look, 1 + look.px(padY)))
    }
    finally {
      g.dispose()
    }
  }
}

/** A one-line answer at the caret (board `Definition`, 3): `fmt is defined outside the project`. It is shown for [ANSWER_SHOWN_MILLIS] by whoever shows it. */
fun answerContent(parts: List<Part>, look: NavLook): JComponent = FloatingLine(look, parts, 3, 640)

/** The hover line under ⌘ (board `Structure`, 3): the declaration as written and its place. */
fun hoverContent(parts: List<Part>, look: NavLook): JComponent = FloatingLine(look, parts, 6, 900)

/** Show the index count and its progress on the same baseline as the file facts. */
private class IndexBarView(private val look: NavLook, private val bar: IndexBar) : NavPart() {
  init {
    isOpaque = false
    getAccessibleContext().accessibleName = bar.text
    bar.percent?.let { getAccessibleContext().accessibleDescription = indexBarSaid(it) }
  }

  private val face = look.secondary
  private val textWidth = look.width(face, bar.text)
  private val meterWidth = look.px(KitSpace.s4 * 4)
  private val start = textWidth + look.px(KitSpace.s4)

  override fun getPreferredSize() = Dimension(if (bar.percent == null) textWidth else start + meterWidth, getFontMetrics(face).height)

  override fun paintComponent(graphics: Graphics) {
    val g = graphics.smooth()
    try {
      g.font = face
      g.color = swingColor(if (bar.warn) KitColor.Warning else KitColor.InkMuted, look.dark)
      g.drawString(bar.text, 0, (height - g.fontMetrics.height) / 2 + g.fontMetrics.ascent)
      val percent = bar.percent ?: return
      val high = look.px(METER_H)
      val top = (height - high) / 2
      val radius = look.px(METER_CORNER)
      g.fillRound(swingColor(KitColor.SurfaceControl, look.dark), start, top, meterWidth, high, radius)
      val filled = meterWidth * percent.coerceIn(0, 100) / 100
      if (filled > 0) {
        g.clipRect(start, top, filled, high)
        g.fillRound(swingColor(KitColor.Accent, look.dark), start, top, meterWidth, high, radius)
      }
    }
    finally {
      g.dispose()
    }
  }
}

/** What the status bar shows of a root's index, or null when it shows nothing ([indexBar]). */
fun indexBarContent(status: IndexStatus, look: NavLook): JComponent? = indexBar(status)?.let { IndexBarView(look, it) }

/** Lines one under the other in a box: the hover on the breadcrumb, and the notice of the cap. */
private class LinesBox(
  private val look: NavLook, private val lines: List<List<Part>>, private val padX: Int, private val padY: Int, private val gap: Int, private val fixedWidth: Int?,
  private val floats: Boolean,
) : NavPart() {
  init {
    isOpaque = false
    getAccessibleContext().accessibleName = lines.joinToString("\n") { line -> line.joinToString("") { it.text } }
  }

  override fun getPreferredSize(): Dimension {
    // A width that is given is that of what is inside: the padding and the line stand round it.
    val width = (fixedWidth?.let { look.px(it) } ?: (lines.maxOfOrNull { partsWidth(look, it) } ?: 0)) + 2 * look.px(padX) + 2
    return Dimension(width, 2 * look.px(padY) + lines.size * look.px(18) + (lines.size - 1).coerceAtLeast(0) * look.px(gap) + 2)
  }

  override fun paintComponent(graphics: Graphics) {
    val g = graphics.smooth()
    try {
      if (floats) g.fillRound(look.color(NavShades.popupGround), 0, 0, width, height, look.px(8))
      g.lineRound(look.color(if (floats) NavShades.popupLine else NavShades.warnLine), 0, 0, width, height, look.px(8))
      g.clipRect(1 + look.px(padX), 0, width - 2 - 2 * look.px(padX), height)
      var y = 1 + look.px(padY)
      for ((index, line) in lines.withIndex()) {
        drawParts(g, look, line, 1 + look.px(padX), baseline(look, y), if (index == 0) NavShades.text else NavShades.dim)
        y += look.px(18) + look.px(gap)
      }
    }
    finally {
      g.dispose()
    }
  }
}

/** The hover on the breadcrumb once a root is indexed (board `IndexStatus`, 2): three lines in a box 380 wide; null while there is no index to speak of. */
fun indexHoverContent(status: IndexStatus, look: NavLook): JComponent? =
  indexHoverLines(status)?.let { lines -> LinesBox(look, lines.map { listOf(Part(it)) }, 12, 8, 0, 380, floats = true) }

/** The notice shown once for a root whose index stopped at the cap (board `IndexStatus`, 3). */
fun capNoticeContent(status: IndexStatus, look: NavLook): JComponent =
  LinesBox(look, listOf(capNoticeParts(status), listOf(Part(CAP_NOTICE_BODY))), 12, 10, 4, null, floats = false)

/** The strip at the top of a file's tab that says the file is not indexed (board `IndexStatus`, 4): as wide as the tab. */
private class Strip(private val look: NavLook, private val text: String) : NavPart() {
  init {
    isOpaque = true
    getAccessibleContext().accessibleName = text
  }

  override fun getPreferredSize(): Dimension = Dimension(look.width(look.words(), text) + 2 * look.px(12), 2 * look.px(5) + look.px(18) + 1)

  override fun paintComponent(graphics: Graphics) {
    val g = graphics.smooth()
    try {
      g.color = look.color(NavShades.stripGround)
      g.fillRect(0, 0, width, height)
      g.color = look.color(NavShades.line)
      g.fillRect(0, height - 1, width, 1)
      g.font = look.words()
      g.color = look.color(NavShades.dim)
      g.drawString(fitted(look, g.font, text, width - 2 * look.px(12)), look.px(12), baseline(look, look.px(5)))
    }
    finally {
      g.dispose()
    }
  }
}

/** The strip of a file that is not indexed, with the line [j3.code.fileNotIndexedLine] or [j3.code.FILE_UNREADABLE_LINE] gives. */
fun notIndexedStrip(text: String, look: NavLook): JComponent = Strip(look, text)

/** The `vendored` mark beside the name of a tab whose file lies in a vendored or installed package (board `Definition`, 4). */
private class Mark(private val look: NavLook, private val text: String) : NavPart() {
  init {
    isOpaque = false
    getAccessibleContext().accessibleName = text
  }

  override fun getPreferredSize(): Dimension = Dimension(look.width(look.words(11), text) + 2 * look.px(5) + 2, look.px(15) + 2)

  override fun paintComponent(graphics: Graphics) {
    val g = graphics.smooth()
    try {
      g.lineRound(look.color(NavShades.buttonLine), 0, 0, width, height, look.px(4))
      g.font = look.words(11)
      g.color = look.color(NavShades.dim)
      val metrics = g.fontMetrics
      g.drawString(text, 1 + look.px(5), 1 + (look.px(15) + metrics.ascent - metrics.descent) / 2)
    }
    finally {
      g.dispose()
    }
  }
}

fun vendoredMarkContent(look: NavLook): JComponent = Mark(look, VENDORED_MARK)
