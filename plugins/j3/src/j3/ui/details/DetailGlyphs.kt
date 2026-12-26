package j3.ui.details

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke

/** The pictures of the Details window, j3's own, each drawn on the field the boards draw it on. */
internal typealias Glyph = DrawScope.(Color) -> Unit

private fun DrawScope.line(ink: Color, box: Float, width: Float, vararg points: Float) {
  val unit = size.width / box
  val path = Path()
  for (at in points.indices step 2) if (at == 0) path.moveTo(points[0] * unit, points[1] * unit) else path.lineTo(points[at] * unit, points[at + 1] * unit)
  drawPath(path, ink, style = Stroke(width * unit, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** The mark of a block that is open, on a field of 12. */
internal val chevronDown: Glyph = { ink -> line(ink, 12f, 1.4f, 3f, 4.5f, 6f, 7.5f, 9f, 4.5f) }

/** The mark of a block that is folded. */
internal val chevronRight: Glyph = { ink -> line(ink, 12f, 1.4f, 4.5f, 3f, 7.5f, 6f, 4.5f, 9f) }

/** A terminal: a frame with a prompt. */
internal val terminalGlyph: Glyph = { ink ->
  val unit = size.width / 16f
  drawRoundRect(ink, Offset(2 * unit, 3 * unit), Size(12 * unit, 10 * unit), CornerRadius(2 * unit), style = Stroke(1.3f * unit))
  line(ink, 16f, 1.3f, 5f, 6.5f, 7f, 8f, 5f, 9.5f)
  line(ink, 16f, 1.3f, 8.5f, 10f, 11f, 10f)
}

/** A folder. */
internal val folderGlyph: Glyph = { ink ->
  val u = size.width / 16f
  val path = Path().apply {
    moveTo(2 * u, 5.2f * u); lineTo(2 * u, 12 * u); quadraticTo(2 * u, 13 * u, 3 * u, 13 * u); lineTo(13 * u, 13 * u); quadraticTo(14 * u, 13 * u, 14 * u, 12 * u)
    lineTo(14 * u, 6.5f * u); quadraticTo(14 * u, 5.5f * u, 13 * u, 5.5f * u); lineTo(8 * u, 5.5f * u); lineTo(6.5f * u, 4 * u); lineTo(3 * u, 4 * u); quadraticTo(2 * u, 4 * u, 2 * u, 5.2f * u)
    close()
  }
  drawPath(path, ink, style = Stroke(1.3f * u, join = StrokeJoin.Round))
}

/** Two sheets: copy. */
internal val copyGlyph: Glyph = { ink ->
  val u = size.width / 16f
  drawRoundRect(ink, Offset(5.5f * u, 5.5f * u), Size(8 * u, 8 * u), CornerRadius(1.5f * u), style = Stroke(1.3f * u))
  val path = Path().apply {
    moveTo(10.5f * u, 5.5f * u); lineTo(10.5f * u, 4 * u); quadraticTo(10.5f * u, 2.5f * u, 9 * u, 2.5f * u); lineTo(4 * u, 2.5f * u); quadraticTo(2.5f * u, 2.5f * u, 2.5f * u, 4 * u)
    lineTo(2.5f * u, 9 * u); quadraticTo(2.5f * u, 10.5f * u, 4 * u, 10.5f * u); lineTo(5.5f * u, 10.5f * u)
  }
  drawPath(path, ink, style = Stroke(1.3f * u, cap = StrokeCap.Round))
}

/** A filled square: stop. On a field of 14. */
internal val stopSquare: Glyph = { ink ->
  val u = size.width / 14f
  drawRoundRect(ink, Offset(3.5f * u, 3.5f * u), Size(7 * u, 7 * u), CornerRadius(1.5f * u))
}

/** A filled triangle: run. On a field of 14. */
internal val runTriangle: Glyph = { ink ->
  val u = size.width / 14f
  drawPath(Path().apply { moveTo(4.5f * u, 3.2f * u); lineTo(4.5f * u, 10.8f * u); lineTo(11 * u, 7 * u); close() }, ink)
}

/** An arrow that turns back: restore. */
internal val restoreGlyph: Glyph = { ink ->
  val u = size.width / 16f
  val path = Path().apply {
    moveTo(3 * u, 8 * u)
    arcTo(Rect(3 * u, 3 * u, 13 * u, 13 * u), 180f, -270f, false)
    lineTo(4.5f * u, 3 * u)
  }
  drawPath(path, ink, style = Stroke(1.4f * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
  line(ink, 16f, 1.4f, 4.5f, 3f, 2.5f, 5f, 4.5f, 7f)
}

/** An arrow round: read again. */
internal val againGlyph: Glyph = { ink ->
  val u = size.width / 16f
  val path = Path().apply {
    moveTo(13 * u, 8 * u)
    arcTo(Rect(3 * u, 3 * u, 13 * u, 13 * u), 0f, 315f, false)
  }
  drawPath(path, ink, style = Stroke(1.4f * u, cap = StrokeCap.Round))
  line(ink, 16f, 1.4f, 13f, 3f, 13f, 5.5f, 10.5f, 5.5f)
}

/** Three layers: a workspace. As the board draws it on a field of 16. */
internal val stackGlyph: Glyph = { ink ->
  val u = size.width / 16f
  drawPath(Path().apply { moveTo(8 * u, 2 * u); lineTo(14 * u, 5 * u); lineTo(8 * u, 8 * u); lineTo(2 * u, 5 * u); close() }, ink, style = Stroke(1.3f * u, join = StrokeJoin.Round))
  line(ink, 16f, 1.3f, 2f, 8f, 8f, 11f, 14f, 8f)
  line(ink, 16f, 1.3f, 2f, 11f, 8f, 14f, 14f, 11f)
}

/** A plus: add. */
internal val plusGlyph: Glyph = { ink ->
  line(ink, 16f, 1.3f, 8f, 3f, 8f, 13f)
  line(ink, 16f, 1.3f, 3f, 8f, 13f, 8f)
}

/** An arrow to the right: send to a thread. As board `Panels` draws it. */
internal val sendGlyph: Glyph = { ink ->
  line(ink, 16f, 1.3f, 2.67f, 8f, 12f, 8f)
  line(ink, 16f, 1.3f, 8.67f, 4f, 12.67f, 8f, 8.67f, 12f)
}

/** A speech bubble: ask another thread. As board `Panels` draws it. */
internal val askGlyph: Glyph = { ink -> line(ink, 16f, 1.3f, 3.33f, 3.33f, 12.67f, 3.33f, 12.67f, 10f, 6.67f, 10f, 3.33f, 12.67f, 3.33f, 3.33f) }

/** Four squares: all workspaces. */
internal val gridGlyph: Glyph = { ink ->
  val u = size.width / 16f
  for ((x, y) in listOf(2.5f to 2.5f, 9f to 2.5f, 2.5f to 9f, 9f to 9f)) drawRoundRect(ink, Offset(x * u, y * u), Size(4.5f * u, 4.5f * u), CornerRadius(1 * u), style = Stroke(1.3f * u))
}

/** Three horizontal dots: overflow menu (`...`). */
internal val moreDotsGlyph: Glyph = { ink ->
  val u = size.width / 16f
  val r = 1.25f * u
  for (x in listOf(3.5f, 8f, 12.5f)) drawCircle(ink, radius = r, center = Offset(x * u, 8f * u))
}
