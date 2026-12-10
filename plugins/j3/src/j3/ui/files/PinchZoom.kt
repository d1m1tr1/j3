package j3.ui.files

import com.intellij.ui.ClientProperty
import com.intellij.ui.components.Magnificator
import java.awt.Point
import javax.swing.JComponent
import javax.swing.JViewport
import javax.swing.SwingUtilities
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The zoom after a pinch or a turn of the wheel: [percent] times [scale], as a whole number between [min] and
 * [max]. A scale that changes the zoom by less than one moves it by one, so a small pinch is never lost. A scale
 * that is no number, or is not above zero, changes nothing.
 */
fun pinchPercent(percent: Int, scale: Double, min: Int, max: Int): Int {
  if (scale.isNaN() || scale.isInfinite() || scale <= 0.0 || scale == 1.0) return percent.coerceIn(min, max)
  val next = (percent * scale).roundToInt()
  val moved = if (next == percent) percent + (if (scale > 1.0) 1 else -1) else next
  return moved.coerceIn(min, max)
}

/**
 * Where a point of the content stands after a zoom, on one axis. [at] is the point before the zoom. The content
 * begins at [originBefore] and then at [originAfter], and is drawn at [before] and then at [after] percent.
 */
fun pinchPoint(at: Int, originBefore: Int, originAfter: Int, before: Int, after: Int): Int =
  if (before <= 0) at else originAfter + ((at - originBefore) * (after.toDouble() / before)).roundToInt()

/**
 * Where a point stands after a zoom when its box moved and grew, on one axis: the box began at [startBefore] and
 * was [sizeBefore] long, and begins at [startAfter] and is [sizeAfter] long. For a page of a PDF: the pads between
 * pages do not grow with the zoom, so a point is followed through the box of its own page.
 */
fun boxPoint(at: Int, startBefore: Int, sizeBefore: Int, startAfter: Int, sizeAfter: Int): Int =
  if (sizeBefore <= 0) at else startAfter + ((at - startBefore) * (sizeAfter.toDouble() / sizeBefore)).roundToInt()

/** Where a picture [drawn] wide begins in a pane [pane] wide: in the middle, and not before [pad]. */
fun pictureOrigin(pane: Int, drawn: Int, pad: Int): Int = ((pane - drawn) / 2).coerceAtLeast(pad)

private const val WHEEL_NOTCHES_MAX = 4.0

/** The scale of one turn of the wheel by [rotation] notches: a tenth for each notch. Away from the user is in. At most four notches count. */
fun wheelScale(rotation: Double): Double = if (rotation.isNaN()) 1.0 else 1.1.pow(-rotation.coerceIn(-WHEEL_NOTCHES_MAX, WHEEL_NOTCHES_MAX))

/**
 * Whether a turn of the wheel zooms: with Ctrl, and on a Mac with Command too. A pinch on a touchpad of Windows or
 * Linux comes as a turn of the wheel with Ctrl.
 */
fun wheelZooms(control: Boolean, meta: Boolean, mac: Boolean): Boolean = control || (mac && meta)

/**
 * Gives [pane], the view of a scroll pane, a zoom by a pinch and by the wheel with the zoom key ([wheelZooms]).
 * [zoomAt] changes the zoom by a scale about a point of the pane, and gives where that point stands afterwards.
 *
 * The pinch of a Mac trackpad comes through the platform: it looks for a [Magnificator] on the view under the
 * pointer, draws the view scaled while the fingers move, and calls it once at the end. The wheel is heard here. A
 * turn that does not zoom goes on to the scroll pane.
 */
internal fun installZoom(pane: JComponent, zoomAt: (scale: Double, at: Point) -> Point) {
  ClientProperty.put(pane, Magnificator.CLIENT_PROPERTY_KEY, Magnificator { scale, at -> zoomAt(scale, at) })
  pane.addMouseWheelListener { turn ->
    val viewport = pane.parent as? JViewport
    if (viewport == null || !wheelZooms(turn.isControlDown, turn.isMetaDown, com.intellij.openapi.util.SystemInfo.isMac)) {
      val parent = pane.parent ?: return@addMouseWheelListener
      val passed = SwingUtilities.convertMouseEvent(pane, turn, parent)
      parent.dispatchEvent(passed)
      // As when the event goes up by itself: what the scroll pane took is taken here too.
      if (passed.isConsumed) turn.consume()
      return@addMouseWheelListener
    }
    turn.consume()
    val inView = SwingUtilities.convertPoint(pane, turn.point, viewport)
    val after = zoomAt(wheelScale(turn.preciseWheelRotation), turn.point)
    viewport.validate()
    // The point under the pointer stays under it, as far as the pane can be scrolled.
    val size = viewport.viewSize
    val extent = viewport.extentSize
    viewport.viewPosition = Point(
      (after.x - inView.x).coerceIn(0, (size.width - extent.width).coerceAtLeast(0)),
      (after.y - inView.y).coerceIn(0, (size.height - extent.height).coerceAtLeast(0)),
    )
  }
}
