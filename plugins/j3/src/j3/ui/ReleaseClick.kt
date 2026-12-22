package j3.ui

import java.awt.Point
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import kotlin.math.abs

/**
 * A click that acts on the release of the left button, not on AWT's `mouseClicked`: AWT drops that when the pointer
 * moves between press and release, even by 1 px, as it often does on a trackpad. The target is what [at] finds under
 * the press (null: nothing there); the release acts on it when it lands on the same target, within [slop] px of the
 * press in each direction. [act] gets the target and the click count of the release (2 for a double click). A target
 * is compared by equality, so a list built again between press and release still finds it by its key. A release that
 * [takes] refuses, as one with a key that picks several rows, is not for the target.
 */
class ReleaseClick<T : Any>(private val slop: Int, private val at: (Point) -> T?, private val takes: (MouseEvent) -> Boolean = { true }, private val act: (T, Int) -> Unit) : MouseAdapter() {
  private var pressed: Pair<Point, T>? = null

  override fun mousePressed(e: MouseEvent) {
    pressed = if (e.button == MouseEvent.BUTTON1 && !e.isPopupTrigger) at(e.point)?.let { e.point to it } else null
  }

  /** A drag past the slop is no click, also when it comes back near the press. Needs the listener as a motion listener too. */
  override fun mouseDragged(e: MouseEvent) {
    val where = pressed?.first ?: return
    if (abs(e.x - where.x) > slop || abs(e.y - where.y) > slop) pressed = null
  }

  override fun mouseReleased(e: MouseEvent) {
    val (where, target) = pressed ?: return
    pressed = null
    if (e.button != MouseEvent.BUTTON1 || e.isPopupTrigger) return
    if (abs(e.x - where.x) > slop || abs(e.y - where.y) > slop) return
    if (!takes(e)) return
    if (at(e.point) != target) return
    act(target, e.clickCount)
  }

  companion object {
    /** How far a click may move and still be one, in px at the screen's scale. */
    fun slop(): Int = j3.ui.kit.KitSwing.space(j3.ui.kit.KitSpace.s1)
  }
}

/**
 * Whether a press at [x] on a row is the row's: every row along its whole width, but a folder's handle, the
 * [handle] px just left of its label ([labelLeft]), which opens or closes the folder itself.
 */
fun rowTakesClick(folder: Boolean, x: Int, labelLeft: Int, handle: Int = 0): Boolean = !folder || x >= labelLeft || x < labelLeft - handle

/**
 * For a dev run: a move of the pointer to [x], [y] of [component], posted to the event queue as the window would
 * post it, so that what follows the queue (the platform's hover service) sees it. A move sent to the component
 * itself reaches only its own listeners.
 */
internal fun postPointerMoveForDev(component: java.awt.Component, x: Int, y: Int) {
  val move = java.awt.event.MouseEvent(component, java.awt.event.MouseEvent.MOUSE_MOVED, System.currentTimeMillis(), 0, x, y, 0, false, java.awt.event.MouseEvent.NOBUTTON)
  java.awt.Toolkit.getDefaultToolkit().systemEventQueue.postEvent(move)
}
