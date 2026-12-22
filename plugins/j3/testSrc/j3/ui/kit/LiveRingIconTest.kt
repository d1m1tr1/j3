package j3.ui.kit

import j3.ui.right.ListShown
import j3.ui.right.ReadingView
import j3.ui.windows.TotalsAction
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Component
import java.awt.Rectangle
import java.awt.event.HierarchyEvent
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JLabel

/** The kit's ring in a Swing label: the Files and Changes headers (#74 Task 8, board M1 and M4). */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveRingIconTest {
  /** A label that is on the screen when the test says so, and tells what it was asked to paint again. */
  private class Label : JLabel() {
    var onScreen = true
    var seen: Rectangle = Rectangle(0, 0, 100, 40)
    override fun getVisibleRect(): Rectangle = seen
    val painted = ArrayList<Rectangle>()
    override fun isShowing(): Boolean = onScreen
    override fun repaint(x: Int, y: Int, width: Int, height: Int) { painted += Rectangle(x, y, width, height) }
  }

  private class Focus : SwingPlace {
    var inFront = true
    var over = false
    override fun pointerOver(component: Component) = over
    val heard = ArrayList<() -> Unit>()
    override fun focused(component: Component) = inFront
    override fun watch(component: Component, onChange: () -> Unit): AutoCloseable {
      heard += onChange
      return AutoCloseable { heard.remove(onChange) }
    }
    fun set(value: Boolean) { inFront = value; heard.toList().forEach { it() } }
  }

  private inner class Rig {
    val scope = TestScope(StandardTestDispatcher())
    val clock = MotionClock { scope.testScheduler.currentTime }
    val motion = LiveMotion(CoroutineTickTimer(scope.backgroundScope), clock)
    val allowed = MutableStateFlow(true)
    val focus = Focus()
    val env = SwingMotion(motion, allowed, scope.backgroundScope, clock, focus)
    fun pass(ms: Long) { scope.advanceTimeBy(ms); scope.runCurrent() }
  }

  private fun shown(label: Label, on: Boolean) {
    label.onScreen = on
    label.dispatchEvent(HierarchyEvent(label, HierarchyEvent.HIERARCHY_CHANGED, label, null, HierarchyEvent.SHOWING_CHANGED.toLong()))
  }

  private fun mouse(label: JComponent, id: Int) =
    label.dispatchEvent(MouseEvent(label, id, 0, 0, 2, 2, 0, false))

  private fun picture(icon: Icon): BufferedImage {
    val image = BufferedImage(icon.iconWidth, icon.iconHeight, BufferedImage.TYPE_INT_ARGB)
    image.createGraphics().let { g -> icon.paintIcon(null, g, 0, 0); g.dispose() }
    return image
  }

  /** Where the ring has its gap: the side of the picture with no ink in its middle. */
  private fun gap(icon: Icon): String {
    val image = picture(icon)
    val w = image.width
    fun inked(x: Int, y: Int) = (image.getRGB(x, y) ushr 24) > 100
    return listOf("top" to inked(w / 2, 0), "right" to inked(w - 1, w / 2), "bottom" to inked(w / 2, w - 1), "left" to inked(0, w / 2)).filter { !it.second }.joinToString("+") { it.first }
  }

  @Test
  fun `the icon is the kit's still ring of 16 in inkMuted when it does not turn`() {
    val icon = liveRing(Label(), true, null)!!
    assertEquals(KitSwing.space(16), icon.iconWidth)
    assertEquals("top", gap(icon))
    val image = picture(icon)
    val ink = KitSwing.color(KitColor.InkMuted).rgb and 0xFFFFFF
    assertEquals(ink, image.getRGB(image.width / 2, image.width - 1) and 0xFFFFFF)
    // 290 of 360 degrees of a line of 1.5 round a circle of 14.5, in px of coverage.
    var ink255 = 0L
    for (y in 0 until image.height) for (x in 0 until image.width) ink255 += image.getRGB(x, y) ushr 24
    val scale = KitSwing.space(16) / 16.0
    assertEquals(Math.PI * 14.5 * 1.5 * 290 / 360 * scale * scale, ink255 / 255.0, 1.5 * scale * scale)
  }

  @Test
  fun `it starts after 300 ms, turns once a second, and paints only its own part of the label again`() {
    val rig = Rig()
    val label = Label()
    val icon = liveRing(label, true, rig.env)!!
    rig.pass(299)
    assertEquals(0, rig.motion.subscribers)
    rig.pass(2)
    assertEquals(1, rig.motion.subscribers)
    label.painted.clear()
    val image = BufferedImage(100, 40, BufferedImage.TYPE_INT_ARGB)
    image.createGraphics().let { g -> icon.paintIcon(label, g, 7, 5); g.dispose() }
    // The first tick was at 300 ms. Each quarter of a second is a quarter turn with the clock, at most one step behind.
    val quarters = listOf("right", "bottom", "left", "top")
    for (quarter in 1..8) {
      val due = 300 + quarter * 250L
      rig.pass(due + KitMotion.SPIN_MS / KitMotion.SPIN_STEPS - 1 - rig.clock.nowMs())
      val past = ((icon as LiveRingIcon).angle - quarter * 90 + 1080) % 360
      assertTrue(past < 360f / KitMotion.SPIN_STEPS, "quarter $quarter: ${icon.angle}")
      assertEquals(quarters[(quarter - 1) % 4], gap(LiveRingIcon().also { it.angle = icon.angle }), "quarter $quarter")
    }
    assertEquals(setOf(Rectangle(7, 5, icon.iconWidth, icon.iconHeight)), label.painted.toSet())
    liveRing(label, false, rig.env)
  }

  @Test
  fun `it turns only while its label is showing in a window in front, with no pointer over it and motion allowed`() {
    val rig = Rig()
    val label = Label()
    val icon = liveRing(label, true, rig.env) as LiveRingIcon
    rig.pass(400)
    val gates = listOf<Pair<String, (Boolean) -> Unit>>(
      "showing" to { on -> shown(label, on) },
      "window" to { on -> rig.focus.set(on) },
      "pointer" to { on -> mouse(label, if (on) MouseEvent.MOUSE_EXITED else MouseEvent.MOUSE_ENTERED) },
      "moved under a pointer that rests" to { on ->
        rig.focus.over = !on
        label.dispatchEvent(java.awt.event.ComponentEvent(label, java.awt.event.ComponentEvent.COMPONENT_MOVED))
      },
      "policy" to { on -> rig.allowed.value = on; rig.scope.runCurrent() },
      "sight" to { on ->
        label.seen = if (on) Rectangle(0, 0, 100, 40) else Rectangle(40, 0, 60, 40)
        label.dispatchEvent(HierarchyEvent(label, HierarchyEvent.ANCESTOR_MOVED, label, null))
      },
    )
    for ((name, gate) in gates) {
      rig.pass(250)
      assertEquals(1, rig.motion.subscribers, name)
      label.painted.clear()
      gate(false)
      assertEquals(0, rig.motion.subscribers, name)
      assertFalse(rig.motion.running, name)
      assertEquals(0f, icon.angle, name)
      assertTrue(label.painted.isNotEmpty(), "$name: the still ring is drawn")
      gate(true)
      rig.scope.runCurrent()
      assertEquals(1, rig.motion.subscribers, "$name: it had started, it goes on at once")
    }
    liveRing(label, false, rig.env)
  }

  @Test
  fun `under Off it never holds the ticker`() {
    val rig = Rig().apply { allowed.value = false }
    val label = Label()
    liveRing(label, true, rig.env)
    rig.pass(5_000)
    assertEquals(0, rig.motion.subscribers)
    assertEquals(0L, rig.motion.ticks)
    liveRing(label, false, rig.env)
  }

  @Test
  fun `one ring and one attachment per label however often it is asked, and off or a hidden label leaves nothing behind`() {
    val rig = Rig()
    val label = Label()
    val mice = label.mouseListeners.size
    val icon = liveRing(label, true, rig.env)
    rig.pass(400)
    repeat(5) { assertSame(icon, liveRing(label, true, rig.env)) }
    assertEquals(1, rig.motion.subscribers)
    assertEquals(1, rig.focus.heard.size)
    shown(label, false)
    assertEquals(0, rig.focus.heard.size, "off the screen nothing outside the label knows it")
    rig.scope.runCurrent()
    assertEquals(0, rig.allowed.subscriptionCount.value, "nor does it listen to the policy")
    shown(label, true)
    rig.scope.runCurrent()
    assertEquals(1, rig.motion.subscribers)
    assertNull(liveRing(label, false, rig.env))
    assertEquals(0, rig.motion.subscribers)
    assertEquals(0, rig.focus.heard.size)
    assertEquals(0, label.hierarchyListeners.size + label.hierarchyBoundsListeners.size + label.componentListeners.size)
    assertEquals(mice, label.mouseListeners.size)
    rig.scope.runCurrent()
    assertEquals(0, rig.allowed.subscriptionCount.value)
    // It is off while it waits for its start: the start is cancelled.
    liveRing(label, true, rig.env)
    rig.pass(100)
    liveRing(label, false, rig.env)
    rig.pass(1_000)
    assertEquals(0, rig.motion.subscribers)
  }

  @Test
  fun `Codex on 40ed94cb461d - the start delay counts from the start of the work, and other work gets a ring of its own`() {
    val rig = Rig()
    val label = Label()
    // The reading line comes 150 ms after its read began.
    val first = liveRing(label, true, rig.env, work = 1L, ranMs = 150)
    rig.pass(149)
    assertEquals(0, rig.motion.subscribers)
    rig.pass(2)
    assertEquals(1, rig.motion.subscribers)
    // The rows came and the label was hidden, not told; then another read.
    shown(label, false)
    rig.pass(5_000)
    val second = liveRing(label, true, rig.env, work = 2L, ranMs = 150)
    shown(label, true)
    rig.scope.runCurrent()
    assertTrue(first !== second)
    assertEquals(0, rig.motion.subscribers, "the new read waits its own delay")
    rig.pass(151)
    assertEquals(1, rig.motion.subscribers)
    assertEquals(1, label.hierarchyListeners.size, "the first attachment is gone")
    liveRing(label, false, rig.env)
  }

  @Test
  fun `Codex on 40ed94cb461d - a pointer that rests over the label before its ring came holds the ring still`() {
    val rig = Rig()
    rig.focus.over = true
    val label = Label()
    liveRing(label, true, rig.env)
    rig.pass(1_000)
    assertEquals(0, rig.motion.subscribers)
    mouse(label, MouseEvent.MOUSE_EXITED)
    assertEquals(1, rig.motion.subscribers)
    liveRing(label, false, rig.env)
  }

  @Test
  fun `the reading line has the ring only while it reads, and says loading then`() {
    val rig = Rig()
    val view = ReadingView(8, { rig.env }) {}
    fun line(): JLabel = generateSequence(listOf<Component>(view)) { at -> at.flatMap { (it as? java.awt.Container)?.components?.toList().orEmpty() }.ifEmpty { null } }
      .flatten().filterIsInstance<JLabel>().first { it.text == "Reading" || it.text == "No changes" || it.text == "It broke" }
    for (next in listOf(ListShown.Empty("No changes"), ListShown.Failed("It broke"))) {
      view.show(ListShown.Reading("Reading", 3))
      val icon = line().icon
      assertTrue(icon is LiveRingIcon)
      assertEquals("loading", line().accessibleContext.accessibleDescription)
      view.show(ListShown.Reading("Reading", 3))
      assertSame(icon, line().icon, "read again: the same ring")
      view.show(next)
      assertNull(line().icon)
      assertNull(line().accessibleContext.accessibleDescription)
      assertEquals(0, line().hierarchyListeners.size)
    }
  }

  @Test
  fun `the platform's spinner is nowhere in the plugin`() {
    val sources = checkNotNull(j3PluginFolder()).resolve("src/j3").toRealPath()
    val found = java.nio.file.Files.walk(sources).use { files -> files.filter { it.toString().endsWith(".kt") }.toList() }
      .filter { "AnimatedIcon" in stripCommentsAndStrings(java.nio.file.Files.readString(it)) }
    assertEquals(emptyList<Any>(), found)
  }

  @Test
  fun `the ring of the totals goes with the refresh`() {
    val rig = Rig()
    var turning = true
    val action = TotalsAction({ null }, { rig.env }) { turning }
    val label = action.createCustomComponent(com.intellij.openapi.actionSystem.Presentation(), "test")
    assertEquals(1, label.hierarchyListeners.size)
    action.refresh()
    assertEquals(1, label.hierarchyListeners.size, "a refresh adds no second attachment")
    turning = false
    action.refresh()
    assertEquals(0, label.hierarchyListeners.size)
  }
}
