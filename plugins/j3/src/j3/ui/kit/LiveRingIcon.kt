package j3.ui.kit

import com.intellij.util.ui.JBUI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.awt.BasicStroke
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.Window
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.HierarchyBoundsListener
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.WindowEvent
import java.awt.event.WindowFocusListener
import java.awt.geom.Arc2D
import java.lang.ref.WeakReference
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.SwingUtilities

/** What a label's accessible description adds while its ring shows (board #74 M1). */
const val LOADING_SAID = "loading"

/** Where a component is: whether its window is in front, a way to hear that change, and whether the pointer is over it now. A seam for tests. */
interface SwingPlace {
  fun focused(component: Component): Boolean

  /** Whether the pointer rests over [component]: it may have come there before anybody listened. */
  fun pointerOver(component: Component): Boolean

  /** Calls [onChange] when the focus of the window that holds [component] now changes, until it is closed. */
  fun watch(component: Component, onChange: () -> Unit): AutoCloseable

  object Real : SwingPlace {
    override fun focused(component: Component): Boolean = SwingUtilities.getWindowAncestor(component)?.isFocused == true

    override fun pointerOver(component: Component): Boolean = component.mousePosition != null

    override fun watch(component: Component, onChange: () -> Unit): AutoCloseable {
      val window: Window = SwingUtilities.getWindowAncestor(component) ?: return AutoCloseable {}
      val listener = object : WindowFocusListener {
        override fun windowGainedFocus(e: WindowEvent) = onChange()
        override fun windowLostFocus(e: WindowEvent) = onChange()
      }
      window.addWindowFocusListener(listener)
      return AutoCloseable { window.removeWindowFocusListener(listener) }
    }
  }
}

/** What a Swing mark moves by: the app's one ticker, its policy, and a [scope] on the UI thread for the start delay. */
class SwingMotion(
  val motion: LiveMotion, val allowed: StateFlow<Boolean>, val scope: CoroutineScope,
  val clock: MotionClock = SystemMotionClock, val place: SwingPlace = SwingPlace.Real,
)

/**
 * The kit's live ring as a Swing icon: 16 square, stroke 1.5, a gap of 70 degrees, in `inkMuted` ([KitRing] drawn by
 * Java 2D). It stands with its gap at the top until its attachment turns it.
 */
class LiveRingIcon internal constructor() : Icon {
  /** The angle it is drawn at. */
  internal var angle: Float = 0f

  /** Where it was last painted: only this part of the label is painted again on a tick. */
  internal var x: Int = 0
  internal var y: Int = 0

  override fun getIconWidth(): Int = KitSwing.space(KitSizes.ICON)
  override fun getIconHeight(): Int = KitSwing.space(KitSizes.ICON)

  override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
    this.x = x
    this.y = y
    val g2 = g.create() as Graphics2D
    try {
      g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
      val side = iconWidth.toDouble()
      val stroke = JBUI.scale(RING_STROKE)
      g2.translate(x, y)
      g2.rotate(Math.toRadians(angle.toDouble()), side / 2, side / 2)
      g2.color = KitSwing.color(KitColor.InkMuted)
      g2.stroke = BasicStroke(stroke, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER)
      // Java's angles go against the clock from the right: the arc begins half a gap past the top and goes with the clock.
      g2.draw(Arc2D.Double(stroke / 2.0, stroke / 2.0, side - stroke, side - stroke, 90.0 - RING_GAP / 2, -(360.0 - RING_GAP), Arc2D.OPEN))
    }
    finally {
      g2.dispose()
    }
  }
}

private val RING_KEY = Any()

/**
 * The ring for [label] while it is [on], to be set as the label's icon; null when it is off. The label has one ring and
 * one attachment, however often this is asked: an asked again ring goes on as it was, and off ends it. [work] is what
 * the ring is for: other work gets a new ring, which waits its start delay again. [ranMs] is how long the work ran
 * before the ring came. With no [motion] (tests, pictures) the ring is still. Called on the UI thread.
 */
fun liveRing(label: JComponent, on: Boolean, motion: SwingMotion?, work: Any? = null, ranMs: Long = 0): Icon? {
  val now = label.getClientProperty(RING_KEY) as? RingAttachment
  if (on && now != null && now.work == work) return now.icon
  now?.close()
  label.putClientProperty(RING_KEY, null)
  if (!on) return null
  val made = RingAttachment(label, LiveRingIcon(), motion, work, ranMs)
  label.putClientProperty(RING_KEY, made)
  return made.icon
}

/**
 * Turns the [icon] of one label on the shared ticker while every gate is open: motion is allowed, the label is showing
 * in a window in front, no parent cuts the icon away, the pointer is not over the label, and it has been on for [KitMotion.START_DELAY_MS]. When a gate
 * closes it lets the ticker go and the ring is drawn still. Out of the screen it holds nothing but its listeners on the
 * label itself, and it knows the label weakly, so a label that is dropped can go.
 */
private class RingAttachment(
  label: JComponent, val icon: LiveRingIcon, private val env: SwingMotion?, val work: Any?, ranMs: Long,
) : AutoCloseable {
  private val label = WeakReference(label)
  private val since = (env?.clock?.nowMs() ?: 0L) - ranMs
  private var over = false
  private var closed = false
  private var held: Subscription? = null
  private var start: Job? = null

  // Only while the label is showing.
  private var policy: Job? = null
  private var focus: AutoCloseable? = null

  private val hierarchy = HierarchyListener { event ->
    val moved = HierarchyEvent.SHOWING_CHANGED or HierarchyEvent.PARENT_CHANGED
    if (event.changeFlags and moved.toLong() != 0L) shownChanged()
  }
  private val pointer = object : MouseAdapter() {
    override fun mouseEntered(e: MouseEvent) { over = true; check() }
    override fun mouseExited(e: MouseEvent) { over = false; check() }
  }

  // A parent that scrolls, shrinks or grows, and the label itself: the icon may come into sight or leave it.
  private val parents = object : HierarchyBoundsListener {
    override fun ancestorMoved(e: HierarchyEvent) = moved()
    override fun ancestorResized(e: HierarchyEvent) = moved()
  }
  private val bounds = object : ComponentAdapter() {
    override fun componentResized(e: ComponentEvent) = moved()
    override fun componentMoved(e: ComponentEvent) = moved()
  }

  /** The label may have moved under a pointer that rests, or away from it: no mouse event says so. */
  private fun moved() {
    val label = label.get() ?: return
    if (env != null) over = label.isShowing && env.place.pointerOver(label)
    check()
  }

  init {
    if (env != null) {
      label.addHierarchyListener(hierarchy)
      label.addMouseListener(pointer)
      label.addHierarchyBoundsListener(parents)
      label.addComponentListener(bounds)
      shownChanged()
    }
  }

  /** The label came on the screen, left it, or stands in another window: its listeners outside of itself are made again. */
  private fun shownChanged() {
    leave()
    val label = label.get()
    if (env != null && !closed && label != null && label.isShowing) {
      over = env.place.pointerOver(label)
      focus = env.place.watch(label, ::check)
      policy = env.scope.launch { env.allowed.collect { check() } }
    }
    else over = false
    check()
  }

  private fun leave() {
    focus?.close()
    focus = null
    policy?.cancel()
    policy = null
  }

  private fun check() {
    val env = env ?: return
    val label = label.get()
    val eligible = !closed && !over && label != null && label.isShowing && inSight(label) && env.allowed.value && env.place.focused(label)
    if (!eligible) {
      start?.cancel()
      start = null
      stop()
      return
    }
    if (held != null || start != null) return
    val wait = KitMotion.START_DELAY_MS - (env.clock.nowMs() - since)
    if (wait <= 0) turn(env)
    else start = env.scope.launch {
      delay(wait)
      start = null
      check()
    }
  }

  /** Whether the parents of [label] leave some of the icon in sight. */
  private fun inSight(label: JComponent): Boolean = label.visibleRect.intersects(Rectangle(icon.x, icon.y, icon.iconWidth, icon.iconHeight))

  private fun turn(env: SwingMotion) {
    held = env.motion.onTick {
      icon.angle = spinAngle(env.motion.phaseMs.value, env.motion.spinSteps)
      repaint()
    }
  }

  private fun stop() {
    val held = held ?: return
    this.held = null
    held.close()
    icon.angle = 0f
    repaint()
  }

  private fun repaint() {
    label.get()?.repaint(icon.x, icon.y, icon.iconWidth, icon.iconHeight)
  }

  override fun close() {
    if (closed) return
    closed = true
    leave()
    check()
    label.get()?.let {
      it.removeHierarchyListener(hierarchy)
      it.removeMouseListener(pointer)
      it.removeHierarchyBoundsListener(parents)
      it.removeComponentListener(bounds)
    }
  }
}
