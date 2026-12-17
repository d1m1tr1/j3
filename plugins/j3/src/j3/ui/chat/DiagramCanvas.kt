package j3.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import j3.diagram.Anchor
import j3.diagram.DiagramInk
import j3.diagram.DrawItem
import j3.diagram.Drawing
import j3.diagram.Head
import j3.diagram.PathStep
import j3.diagram.Tone
import j3.diagram.headShape
import j3.diagram.lineHeight
import j3.diagram.roundedPath
import j3.ui.kit.LocalKit
import org.jetbrains.jewel.foundation.theme.JewelTheme

/** Compose packs the two dimensions together. Stay below 15 bits on both axes, leaving room for the card. */
internal fun diagramFitsCanvas(drawing: Drawing, unit: Float): Boolean {
  fun fits(px: Float) = px > 0f && px <= 32_000f
  return unit > 0f && fits(drawing.width * unit) && fits(drawing.height * unit)
}

@Composable
internal fun DiagramCanvas(drawing: Drawing, description: String, scale: Float, modifier: Modifier = Modifier) {
  val density = LocalDensity.current
  val unit = with(density) { scale.sp.toPx() }
  if (!diagramFitsCanvas(drawing, unit)) return
  val style = LocalKit.current.text.body
  val measurer = rememberTextMeasurer(cacheSize = 0)
  val dark = JewelTheme.isDark
  val paints = remember(drawing, unit, scale, style, measurer, dark) {
    DiagramPainter(unit, scale, style, measurer, dark).prepare(drawing)
  }
  val width = with(density) { (drawing.width * unit).toDp() }
  val height = with(density) { (drawing.height * unit).toDp() }
  Canvas(modifier.size(width, height).semantics {
    contentDescription = description
    role = Role.Image
  }) {
    for (paint in paints) paint()
  }
}

internal fun composeSteps(steps: List<PathStep>, unit: Float): Path = Path().apply {
  for (step in steps) {
    when (step) {
      is PathStep.Move -> moveTo(step.x * unit, step.y * unit)
      is PathStep.To -> lineTo(step.x * unit, step.y * unit)
      is PathStep.Curve -> quadraticTo(step.cx * unit, step.cy * unit, step.x * unit, step.y * unit)
    }
  }
}

private typealias PaintItem = DrawScope.() -> Unit

/** Build the paths and lay out each line of text once, preserving the drawing's paint order. */
private class DiagramPainter(
  private val unit: Float,
  private val scale: Float,
  private val style: TextStyle,
  private val measurer: TextMeasurer,
  dark: Boolean,
) {
  private val colors = Tone.entries.associateWith { Color(toneShade(it).argb(dark)) }
  private val paints = mutableListOf<PaintItem>()
  private val outline = Stroke(unit, join = StrokeJoin.Round)

  private fun color(ink: DiagramInk): Color = colors.getValue(ink as Tone)

  fun prepare(drawing: Drawing): List<PaintItem> {
    val ground = color(Tone.GROUND)
    paints.add { drawRect(ground) }
    for (item in drawing.items) {
      when (item) {
        is DrawItem.Box -> {
          val rect = Rect(item.x * unit, item.y * unit, (item.x + item.w) * unit, (item.y + item.h) * unit)
          shape(Path().apply { addRoundRect(RoundRect(rect, CornerRadius(item.corner * unit))) }, item.fill, item.line)
        }
        is DrawItem.Circle -> {
          val rect = Rect(Offset(item.cx * unit, item.cy * unit), item.r * unit)
          shape(Path().apply { addOval(rect) }, item.fill, item.line)
        }
        is DrawItem.Diamond -> {
          val path = Path().apply {
            moveTo(item.cx * unit, (item.cy - item.h / 2) * unit)
            lineTo((item.cx + item.w / 2) * unit, item.cy * unit)
            lineTo(item.cx * unit, (item.cy + item.h / 2) * unit)
            lineTo((item.cx - item.w / 2) * unit, item.cy * unit)
            close()
          }
          shape(path, item.fill, item.line)
        }
        is DrawItem.Words -> words(item)
        is DrawItem.Line -> line(item)
        is DrawItem.Figure -> figure(item)
      }
    }
    return paints
  }

  private fun shape(path: Path, fill: DiagramInk?, line: DiagramInk?, stroke: Stroke = outline) {
    val inside = fill?.let(::color)
    val edge = line?.let(::color)
    paints.add {
      if (inside != null) drawPath(path, inside)
      if (edge != null) drawPath(path, edge, style = stroke)
    }
  }

  private fun words(item: DrawItem.Words) {
    val layout = measurer.measure(
      text = item.text,
      style = style.copy(fontSize = (item.size * scale).sp, lineHeight = (lineHeight(item.size) * scale).sp),
      overflow = TextOverflow.Visible,
      softWrap = false,
      maxLines = 1,
    )
    val x = item.x * unit - if (item.anchor == Anchor.MIDDLE) layout.size.width / 2f else 0f
    val topLeft = Offset(x, item.y * unit - layout.size.height / 2f)
    val ink = color(item.tone)
    paints.add { drawText(layout, color = ink, topLeft = topLeft) }
  }

  private fun line(item: DrawItem.Line) {
    val path = composeSteps(roundedPath(item.points, item.corner), unit)
    val dash = if (item.dash > 0f) PathEffect.dashPathEffect(floatArrayOf(item.dash * unit, item.gap * unit)) else null
    val stroke = Stroke(item.width * unit, join = StrokeJoin.Round, pathEffect = dash)
    shape(path, null, item.tone, stroke)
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
    val stroke = Stroke(item.width * unit, join = StrokeJoin.Round)
    val path = Path()
    if (head == Head.CIRCLE) {
      path.addOval(Rect(Offset(points[0] * unit, points[1] * unit), points[2] * unit))
      shape(path, Tone.GROUND, item.tone, stroke)
      return
    }
    for (i in points.indices step 2) {
      val x = points[i] * unit
      val y = points[i + 1] * unit
      if (i == 0 || head == Head.CROSS && i == 4) path.moveTo(x, y) else path.lineTo(x, y)
    }
    if (head == Head.ARROW) {
      path.close()
      shape(path, item.tone, null)
    }
    else shape(path, null, item.tone, stroke)
  }

  private fun figure(item: DrawItem.Figure) {
    fun x(offset: Int) = (item.cx + offset) * unit
    fun y(offset: Int) = (item.cy + offset) * unit
    val path = Path().apply {
      addOval(Rect(Offset(x(0), y(-5)), 3 * unit))
      moveTo(x(0), y(-2))
      lineTo(x(0), y(3))
      for (side in listOf(-1, 1)) {
        moveTo(x(0), y(0))
        lineTo(x(side * 6), y(2))
        moveTo(x(0), y(3))
        lineTo(x(side * 4), y(8))
      }
    }
    shape(path, null, item.tone, Stroke(1.3f * unit, join = StrokeJoin.Round))
  }
}
