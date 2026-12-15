package j3.ui.kit

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.dp

/** The width of the platform's focus ring, in px at 100 % (spec 4: kept from the platform, and the user's bundle.css says the same). */
const val FOCUS_RING = 2

/** How far the ring stands out of a part: buttons 1, toggles 2, a row 0 (the ring is inside the row's shape). */
const val FOCUS_OFFSET_BUTTON = 1
const val FOCUS_OFFSET_TOGGLE = 2
const val FOCUS_OFFSET_ROW = 0

/**
 * The 2 px focus ring in `focusRing`, as CSS `outline: 2px; outline-offset: [offset]`: with [offset] 0 it is drawn
 * inside [shape]; with more it stands [offset] px out of it. Drawn only while [show]: after a key, not after a press
 * of the pointer.
 */
@Composable
fun Modifier.kitFocusRing(show: Boolean, shape: Shape, offset: Int = FOCUS_OFFSET_ROW): Modifier {
  if (!show) return this
  val color = Kit.colors.focusRing
  return drawWithContent {
    drawContent()
    val width = FOCUS_RING.dp.toPx()
    // The middle of the stroke: half its width inside the edge for 0, else out of the edge by offset and half a width.
    val out = if (offset == 0) -width / 2 else offset.dp.toPx() + width / 2
    val ringSize = Size(size.width + 2 * out, size.height + 2 * out)
    translate(-out, -out) {
      drawOutline(shape.createOutline(ringSize, layoutDirection, this), color, style = Stroke(width))
    }
  }
}

/** Where the middle of the ring's stroke lies from the part's edge, in px: inside for a row, out of it for the others. */
fun focusRingInset(offset: Int, width: Int = FOCUS_RING): Double = if (offset == 0) -width / 2.0 else offset + width / 2.0
