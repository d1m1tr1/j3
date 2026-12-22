package j3.dev

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import j3.ui.kit.Kit
import j3.ui.kit.KitRing
import j3.ui.kit.KitSpace
import j3.ui.kit.LiveMotion
import j3.ui.kit.LocalMotion
import j3.ui.kit.MotionEnv
import j3.ui.kit.NowStep
import j3.ui.kit.RingKind
import j3.ui.kit.StatusDot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** One case of [motionParts]: what stands in the window and how often it moves. */
private data class Part(val name: String, val tickMs: Int = 33, val compose: String = "", val swing: String = "")

/**
 * For the dev command `motion-parts` (dev home only): what each part of a frame costs, in percent of one core of the whole
 * process, in one window of 420 by 700 with twenty still rows. `frames` is how often Swing painted the window's
 * content in a second. The window stands on top without the keyboard. [only] picks cases by their names; empty for all.
 * `warm=60` and `sample=20` are the seconds of the warm-up and of each of the three samples.
 */
internal suspend fun motionParts(only: List<String>, said: (String) -> Unit): String {
  fun number(name: String, default: Long) = only.firstOrNull { it.startsWith("$name=") }?.substringAfter('=')?.toLongOrNull() ?: default
  val parts = listOf(
    // Thrown away: the code of every case is compiled before the first number.
    Part("warm-up", compose = "ring", swing = "ring"), Part("none"),
    // The ticker alone: a coroutine that writes the phase, read by nothing.
    Part("ticker", compose = "hold"),
    // The surface is asked to draw again, and nothing in it moves or is drawn anew: a layer of an empty box.
    Part("invalidate", compose = "empty"),
    Part("ring-30", compose = "ring"), Part("ring-15", 66, "ring"), Part("ring-16", 62, "ring"), Part("ring-12", 83, "ring"), Part("ring-10", 100, "ring"), Part("ring-8", 125, "ring"),
    Part("dots-30", compose = "dots"),
    // The same ring by Java 2D in a label over the surface, and beside it.
    Part("swing-empty-30", swing = "empty"), Part("swing-ring-30", swing = "ring"), Part("swing-ring-15", 66, swing = "ring"),
    Part("swing-over-ring-30", swing = "over"), Part("swing-over-ring-16", 62, swing = "over"), Part("swing-over-ring-12", 83, swing = "over"),
    Part("small-surface-30", swing = "surface"),
    // A surface with a Metal layer of its own, which does not go through Java 2D: it stands over all Swing in its place.
    Part("heavy-surface-30", swing = "heavy"),
    // A Core Animation layer on the window's view: the window server turns it, the app draws nothing.
    Part("ca-layer", swing = "ca"),
    // A tick on a Swing timer in place of a coroutine, read by nothing.
    Part("swing-timer-30", swing = "timer"),
    // The pulse as steps: ten a second while it eases, none while it holds.
    Part("stepped-dots", swing = "steps"),
    Part("ring-20", 50, "ring"), Part("ring-24", 42, "ring"), Part("ring-6", 167, "ring"),
    Part("platform-spinner", swing = "platform"), Part("jewel-spinner", compose = "jewel"),
    Part("none-again"),
  ).let { all -> all.take(1) + (1..number("rounds", 1)).flatMap { all.drop(1) } }.filter { only.none { '=' !in it } || it.name in only || it.name == "warm-up" }
  val warm = number("warm", 15) * 1_000
  val sample = number("sample", 5) * 1_000
  val scope = CoroutineScope(Dispatchers.EDT + ModalityState.any().asContextElement() + Job())
  var frames = 0
  // The window server draws what the app presents: its CPU time belongs to the price.
  fun serverMs(): Long = runCatching {
    val ps = ProcessBuilder("/bin/sh", "-c", "ps -o time= -p $(pgrep -x WindowServer)").start()
    val time = ps.inputStream.bufferedReader().readText().trim()
    val (min, sec) = time.split(':').takeLast(2)
    val hours = time.split(':').let { if (it.size > 2) it[0].substringAfterLast('-').toLong() else 0L }
    hours * 3_600_000 + min.toLong() * 60_000 + (sec.toDouble() * 1000).toLong()
  }.getOrDefault(-1)
  val system = java.lang.management.ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean
  val content = object : javax.swing.JPanel(java.awt.BorderLayout()) {
    override fun paint(g: java.awt.Graphics) {
      frames++
      super.paint(g)
    }
  }
  val window = withContext(Dispatchers.EDT) {
    org.jetbrains.jewel.foundation.enableNewSwingCompositing()
    javax.swing.JFrame("j3 motion parts").apply {
      focusableWindowState = false
      isAlwaysOnTop = true
      contentPane = content
      setSize(420, 700)
      setLocation(40, 40)
      isVisible = true
    }
  }
  try {
    for (part in parts) {
      val motion = withContext(Dispatchers.EDT) {
        val motion = LiveMotion(j3.ui.kit.SwingTickTimer, spinSteps = 1000 / part.tickMs)
        content.removeAll()
        val layers = javax.swing.JLayeredPane()
        val page = j3.ui.j3ComposePanel { PartPage(part, motion) }
        val overlay = overlayOf(part, motion)
        val strip = if (part.swing == "over") null else overlay
        content.add(page, java.awt.BorderLayout.CENTER)
        if (strip != null) content.add(javax.swing.JPanel(java.awt.FlowLayout()).apply { isOpaque = true; add(strip) }, java.awt.BorderLayout.SOUTH)
        if (part.swing == "over" && overlay != null) {
          content.removeAll()
          layers.layout = object : java.awt.LayoutManager {
            override fun addLayoutComponent(name: String?, comp: java.awt.Component?) {}
            override fun removeLayoutComponent(comp: java.awt.Component?) {}
            override fun preferredLayoutSize(parent: java.awt.Container) = java.awt.Dimension(400, 600)
            override fun minimumLayoutSize(parent: java.awt.Container) = java.awt.Dimension(0, 0)
            override fun layoutContainer(parent: java.awt.Container) {
              page.setBounds(0, 0, parent.width, parent.height)
              overlay.setBounds(300, 40, 16, 16)
            }
          }
          layers.add(page, Integer.valueOf(0))
          layers.add(overlay, Integer.valueOf(100))
          content.add(layers, java.awt.BorderLayout.CENTER)
        }
        // Nothing between the marks and the window's content is opaque: each paint goes through [content], which counts it.
        com.intellij.util.ui.UIUtil.uiTraverser(content).filter(javax.swing.JComponent::class.java).forEach { if (it !== content) it.isOpaque = false }
        content.revalidate()
        content.repaint()
        if (part.swing == "ca") CaRing.show(window)
        motion
      }
      delay(if (part.name == "warm-up") warm else 4_000)
      val framesBefore = withContext(Dispatchers.EDT) { frames }
      val ticksBefore = motion.ticks
      val serverBefore = withContext(Dispatchers.IO) { serverMs() }
      val started = System.nanoTime()
      val samples = (1..3).map {
        val cpu = system.processCpuTime
        val wall = System.nanoTime()
        delay(sample)
        (system.processCpuTime - cpu) * 100.0 / (System.nanoTime() - wall)
      }
      val seconds = (System.nanoTime() - started) / 1e9
      val painted = withContext(Dispatchers.EDT) { frames } - framesBefore
      fun one(value: Double) = "%.1f".format(java.util.Locale.US, value)
      val server = (withContext(Dispatchers.IO) { serverMs() } - serverBefore) / 10.0 / seconds
      val turned = if (part.swing == "ca") CaRing.angles() else ""
      if (part.swing == "ca") withContext(Dispatchers.EDT) { CaRing.hide() }
      said("${part.name}: cpu=${samples.joinToString("/") { one(it) }} ticks=${one((motion.ticks - ticksBefore) / seconds)}/s frames=${one(painted / seconds)}/s windowServer=${one(server)} $turned")
    }
  }
  finally {
    withContext(kotlinx.coroutines.NonCancellable + Dispatchers.EDT) { window.dispose(); scope.cancel() }
  }
  return "parts=${parts.size} gpu=${window.graphicsConfiguration?.javaClass?.name}"
}

/** The Swing part of [part], or null. */
private fun overlayOf(part: Part, motion: LiveMotion): javax.swing.JComponent? = when (part.swing) {
  "empty", "ring", "over" -> object : javax.swing.JComponent() {
    val icon = j3.ui.kit.LiveRingIcon()
    var hold: AutoCloseable? = null
    override fun getPreferredSize() = java.awt.Dimension(16, 16)
    override fun addNotify() {
      super.addNotify()
      hold = motion.onTick { icon.angle = j3.ui.kit.spinAngle(motion.phaseMs.value, 1000 / part.tickMs); repaint() }
    }
    override fun removeNotify() { hold?.close(); super.removeNotify() }
    override fun paintComponent(g: java.awt.Graphics) { if (part.swing != "empty") icon.paintIcon(this, g, 0, 0) }
  }
  "surface" -> j3.ui.j3ComposePanel {
    Provided(motion) { KitRing(RingKind.Live, Kit.colors.success, 16, turning = true) }
  }.also { it.preferredSize = java.awt.Dimension(16, 16) }
  "heavy" -> {
    val was = System.getProperty("compose.swing.render.on.graphics")
    System.setProperty("compose.swing.render.on.graphics", "false")
    try {
      j3.ui.j3ComposePanel { Provided(motion) { Box(Modifier.background(Kit.colors.surfaceIsland)) { KitRing(RingKind.Live, Kit.colors.success, 16, turning = true) } } }.also { it.preferredSize = java.awt.Dimension(16, 16) }
    }
    finally { if (was == null) System.clearProperty("compose.swing.render.on.graphics") else System.setProperty("compose.swing.render.on.graphics", was) }
  }
  "timer" -> object : javax.swing.JComponent() {
    val timer = javax.swing.Timer(33) {}
    override fun getPreferredSize() = java.awt.Dimension(16, 16)
    override fun addNotify() { super.addNotify(); timer.start() }
    override fun removeNotify() { timer.stop(); super.removeNotify() }
  }
  "steps" -> object : javax.swing.JComponent() {
    // 4 steps down, 4 steps up, in 2000 ms: at 800, 900, 1000, 1100 and 1600, 1700, 1800, 1900.
    var at = 0
    val waits = intArrayOf(100, 100, 100, 500, 100, 100, 100, 900)
    lateinit var timer: javax.swing.Timer
    override fun getPreferredSize() = java.awt.Dimension(16, 16)
    override fun addNotify() {
      super.addNotify()
      timer = javax.swing.Timer(100) { repaint(); at = (at + 1) % waits.size; timer.initialDelay = waits[at]; timer.restart() }.apply { isRepeats = false; start() }
    }
    override fun removeNotify() { timer.stop(); super.removeNotify() }
    override fun paintComponent(g: java.awt.Graphics) { g.color = j3.ui.kit.KitSwing.color(if (at % 2 == 0) j3.ui.kit.KitColor.Success else j3.ui.kit.KitColor.InkMuted); g.fillOval(4, 4, 8, 8) }
  }
  "platform" -> javax.swing.JLabel(platformSpinner())
  else -> null
}

/** The platform's grey spinner of eight steps a second, read by its name: the plugin's own code does not use it. */
private fun platformSpinner(): javax.swing.Icon =
  Class.forName("com.intellij.ui.Animated" + "Icon\$Default").getField("INSTANCE").get(null) as javax.swing.Icon

@Composable
private fun Provided(motion: LiveMotion, content: @Composable () -> Unit) {
  val focus = remember { object : androidx.compose.ui.platform.WindowInfo { override val isWindowFocused: Boolean = true } }
  val env = remember(motion) { MotionEnv(motion, mutableStateOf(true)) }
  CompositionLocalProvider(LocalMotion provides env, androidx.compose.ui.platform.LocalWindowInfo provides focus, content = content)
}

@Composable
private fun PartPage(part: Part, motion: LiveMotion) = Provided(motion) {
  Column(Modifier.fillMaxSize().background(Kit.colors.surfaceIsland).padding(KitSpace.dp.s2)) {
    when (part.compose) {
      "hold" -> androidx.compose.runtime.DisposableEffect(motion) { val held = motion.subscribe(); onDispose { held.close() } }
      "empty" -> {
        androidx.compose.runtime.DisposableEffect(motion) { val held = motion.subscribe(); onDispose { held.close() } }
        Box(Modifier.graphicsLayer { translationX = motion.phaseMs.value % 7f }.size(Kit.size.icon.dp))
      }
      "ring" -> KitRing(RingKind.Live, Kit.colors.success, 16, turning = true)
      "dots" -> for (row in 0 until 20) StatusDot(j3.ui.kit.DotState.Working, pulse = true)
      "jewel" -> org.jetbrains.jewel.ui.component.CircularProgressIndicator()
    }
    if (part.compose != "dots") for (row in 0 until 16) NowStep("Step $row", "12s", live = false, modifier = Modifier.fillMaxWidth())
  }
}

/** A square with a border and one round corner side as a Core Animation layer that turns once a second, for [motionParts] only. */
private object CaRing {
  private var layer: com.intellij.ui.mac.foundation.ID? = null

  private fun number(value: String) = com.intellij.ui.mac.foundation.Foundation.invoke("NSDecimalNumber", "decimalNumberWithString:", com.intellij.ui.mac.foundation.Foundation.nsString(value))

  fun show(window: java.awt.Window) {
    val f = com.intellij.ui.mac.foundation.Foundation::class
    check(f.java.name.isNotEmpty())
    val native = com.intellij.ui.mac.foundation.MacUtil.getWindowFromJavaWindow(window)
    com.intellij.ui.mac.foundation.Foundation.executeOnMainThread(true, false) {
      fun call(id: com.intellij.ui.mac.foundation.ID, name: String, vararg args: Any?) = com.intellij.ui.mac.foundation.Foundation.invoke(id, name, *args)
      fun string(text: String) = com.intellij.ui.mac.foundation.Foundation.nsString(text)
      val root = call(call(native, "contentView"), "layer")
      val ring = com.intellij.ui.mac.foundation.Foundation.invoke("CALayer", "layer")
      fun set(key: String, value: String) = call(ring, "setValue:forKeyPath:", number(value), string(key))
      set("bounds.size.width", "16"); set("bounds.size.height", "16"); set("position.x", "200"); set("position.y", "20"); set("borderWidth", "1.5"); set("zPosition", "1000")
      val green = com.intellij.ui.mac.foundation.Foundation.invoke("NSColor", "systemGreenColor")
      call(ring, "setBorderColor:", call(green, "CGColor"))
      val turn = com.intellij.ui.mac.foundation.Foundation.invoke("CABasicAnimation", "animationWithKeyPath:", string("transform.rotation.z"))
      call(turn, "setToValue:", number("6.283185"))
      call(turn, "setValue:forKey:", number("1"), string("duration"))
      call(turn, "setValue:forKey:", number("1000000"), string("repeatCount"))
      call(ring, "addAnimation:forKey:", turn, string("turn"))
      call(root, "addSublayer:", ring)
      layer = ring
    }
  }

  /** The angle the layer is shown at, three times 100 ms apart: it says that the server turns it. */
  suspend fun angles(): String {
    val seen = java.util.Collections.synchronizedList(ArrayList<String>())
    repeat(3) {
      com.intellij.ui.mac.foundation.Foundation.executeOnMainThread(true, true) {
        val shown = com.intellij.ui.mac.foundation.Foundation.invoke(layer, "presentationLayer")
        val angle = com.intellij.ui.mac.foundation.Foundation.invoke(shown, "valueForKeyPath:", com.intellij.ui.mac.foundation.Foundation.nsString("transform.rotation.z"))
        seen += com.intellij.ui.mac.foundation.Foundation.toStringViaUTF8(com.intellij.ui.mac.foundation.Foundation.invoke(angle, "stringValue")).orEmpty().take(5)
      }
      delay(100)
    }
    return "angles=$seen"
  }

  fun hide() {
    com.intellij.ui.mac.foundation.Foundation.executeOnMainThread(true, false) {
      layer?.let { com.intellij.ui.mac.foundation.Foundation.invoke(it, "removeFromSuperlayer") }
      layer = null
    }
  }
}
