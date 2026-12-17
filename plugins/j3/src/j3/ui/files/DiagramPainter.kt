package j3.ui.files

import com.intellij.ui.JBColor
import j3.diagram.Anchor
import j3.diagram.DiagramInk
import j3.diagram.DrawItem
import j3.diagram.Drawing
import j3.diagram.Head
import j3.diagram.PathStep
import j3.diagram.Tone
import j3.diagram.headShape
import j3.diagram.roundedPath
import j3.ui.chat.toneShade
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.Shape
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import kotlin.math.ceil

/** A drawing at the label font's scale. Resolve the kit shades on each paint so a theme change reaches an open tab. */
internal class DiagramContent(val drawing: Drawing, private val family: String, base: Double) : PaneContent {
  override val width = ceil(drawing.width * base).toInt()
  override val height = ceil(drawing.height * base).toInt()
  override val checkered = false

  override fun draw(g: Graphics2D, x: Int, y: Int, w: Int, h: Int) {
    if (drawing.width <= 0 || drawing.height <= 0 || w <= 0 || h <= 0) return
    val copy = g.create() as Graphics2D
    try {
      copy.translate(x, y)
      val dark = !JBColor.isBright()
      val colors = Tone.entries.associateWith { Color(toneShade(it).argb(dark).toInt()) }
      // The pane rounds each axis independently. A rounded-up width can otherwise push the bottom out of view.
      val unit = minOf(w.toDouble() / drawing.width, h.toDouble() / drawing.height)
      paintDrawing(copy, drawing, unit, family, colors::getValue)
    }
    finally {
      copy.dispose()
    }
  }
}

/** Scale in one transform so paths, fractional text metrics, stroke widths and dashes share the same units. */
internal fun paintDrawing(g: Graphics2D, drawing: Drawing, unit: Double, family: String, color: (Tone) -> Color) {
  val copy = g.create() as Graphics2D
  try {
    copy.scale(unit, unit)
    copy.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    copy.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    copy.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
    val painter = DiagramPainter(copy, family, color)
    for (item in drawing.items) painter.paint(item)
  }
  finally {
    copy.dispose()
  }
}

private class DiagramPainter(private val g: Graphics2D, private val family: String, private val color: (Tone) -> Color) {
  private val fonts = mutableMapOf<Int, Font>()
  private val outline = stroke(1f)

  private fun stroke(width: Float, dash: FloatArray? = null) =
    BasicStroke(width, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 10f, dash, 0f)

  fun paint(item: DrawItem) {
    when (item) {
      is DrawItem.Box -> {
        val arc = item.corner * 2
        shape(RoundRectangle2D.Float(item.x, item.y, item.w, item.h, arc, arc), item.fill, item.line)
      }
      is DrawItem.Circle -> shape(circle(item.cx, item.cy, item.r), item.fill, item.line)
      is DrawItem.Diamond -> {
        val path = Path2D.Float().apply {
          moveTo(item.cx, item.cy - item.h / 2)
          lineTo(item.cx + item.w / 2, item.cy)
          lineTo(item.cx, item.cy + item.h / 2)
          lineTo(item.cx - item.w / 2, item.cy)
          closePath()
        }
        shape(path, item.fill, item.line)
      }
      is DrawItem.Line -> line(item)
      is DrawItem.Words -> words(item)
      is DrawItem.Figure -> figure(item)
    }
  }

  private fun circle(x: Float, y: Float, r: Float) = Ellipse2D.Float(x - r, y - r, 2 * r, 2 * r)

  private fun shape(shape: Shape, fill: DiagramInk?, line: DiagramInk?, stroke: BasicStroke = outline) {
    if (fill != null) {
      g.color = color(fill as Tone)
      g.fill(shape)
    }
    if (line != null) {
      g.color = color(line as Tone)
      g.stroke = stroke
      g.draw(shape)
    }
  }

  private fun words(item: DrawItem.Words) {
    val font = fonts.getOrPut(item.size) { Font(family, Font.PLAIN, item.size) }
    g.font = font
    g.color = color(item.tone as Tone)
    val metrics = font.getLineMetrics(item.text, g.fontRenderContext)
    val width = if (item.anchor == Anchor.MIDDLE) font.getStringBounds(item.text, g.fontRenderContext).width.toFloat() else 0f
    g.drawString(item.text, item.x - width / 2, item.y + (metrics.ascent - metrics.descent) / 2)
  }

  private fun line(item: DrawItem.Line) {
    val path = Path2D.Float()
    for (step in roundedPath(item.points, item.corner)) {
      when (step) {
        is PathStep.Move -> path.moveTo(step.x, step.y)
        is PathStep.To -> path.lineTo(step.x, step.y)
        is PathStep.Curve -> path.quadTo(step.cx, step.cy, step.x, step.y)
      }
    }
    val dash = if (item.dash > 0) floatArrayOf(item.dash, item.gap) else null
    shape(path, null, item.tone, stroke(item.width, dash))
    head(item, item.head, item.points.size - 2, -2)
    head(item, item.tail, 0, 2)
  }

  private fun head(item: DrawItem.Line, head: Head, tip: Int, step: Int) {
    if (head == Head.NONE) return
    val p = item.points
    var from = tip + step
    while (from >= 0 && from + 1 < p.size && p[from] == p[tip] && p[from + 1] == p[tip + 1]) from += step
    if (from < 0 || from + 1 >= p.size) return
    val points = headShape(head, p[tip], p[tip + 1], p[from], p[from + 1])
    if (head == Head.CIRCLE) {
      shape(circle(points[0], points[1], points[2]), Tone.GROUND, item.tone, stroke(item.width))
      return
    }
    val path = Path2D.Float()
    for (i in points.indices step 2) {
      if (i == 0 || head == Head.CROSS && i == 4) path.moveTo(points[i], points[i + 1])
      else path.lineTo(points[i], points[i + 1])
    }
    if (head == Head.ARROW) {
      path.closePath()
      shape(path, item.tone, null)
    }
    else shape(path, null, item.tone, stroke(item.width))
  }

  private fun figure(item: DrawItem.Figure) {
    val x = item.cx
    val y = item.cy
    val path = Path2D.Float().apply {
      append(circle(x, y - 5, 3f), false)
      moveTo(x, y - 2)
      lineTo(x, y + 3)
      for (side in listOf(-1, 1)) {
        moveTo(x, y)
        lineTo(x + side * 6, y + 2)
        moveTo(x, y + 3)
        lineTo(x + side * 4, y + 8)
      }
    }
    shape(path, null, item.tone, stroke(1.3f))
  }
}
