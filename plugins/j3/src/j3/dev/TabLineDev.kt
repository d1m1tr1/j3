package j3.dev

import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.IdeGlassPaneUtil
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.WindowManager
import com.intellij.openapi.wm.ex.ToolWindowEx
import j3.J3Paths
import j3.ui.chat.ThreadTabLines
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.awt.Rectangle
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.math.abs

/*
 * The dev command `tab-line`: where the colour line of a thread's tab stands on the real screen, while a tool window
 * at the left opens, closes and changes its width.
 */

/** The rectangles of [image] that have the colour [rgb], each at least 40 wide and 2 to 6 high, in units of the window ([scale] pixels each). */
internal fun colourRuns(image: BufferedImage, rgb: Int, scale: Double, tolerance: Int = 40): List<Rectangle> {
  fun like(p: Int) = abs((p shr 16 and 255) - (rgb shr 16 and 255)) <= tolerance && abs((p shr 8 and 255) - (rgb shr 8 and 255)) <= tolerance && abs((p and 255) - (rgb and 255)) <= tolerance
  val open = HashMap<Pair<Int, Int>, Rectangle>()
  val out = ArrayList<Rectangle>()
  for (y in 0 until image.height) {
    val row = HashSet<Pair<Int, Int>>()
    var x = 0
    while (x < image.width) {
      if (!like(image.getRGB(x, y))) { x++; continue }
      val from = x
      while (x < image.width && like(image.getRGB(x, y))) x++
      if (x - from >= 12 * scale) row += from to x
    }
    for (key in open.keys.toList()) if (key !in row) out += open.remove(key)!!
    for (key in row) open.getOrPut(key) { Rectangle(key.first, y, key.second - key.first, 0) }.height++
  }
  out += open.values
  return out.map { Rectangle((it.x / scale).toInt(), (it.y / scale).toInt(), Math.round(it.width / scale).toInt(), Math.round(it.height / scale).toInt()) }
    .filter { it.height in 2..6 && it.width >= 40 }.sortedWith(compareBy({ it.x }, { it.y }))
}

/**
 * Whether [screen], a capture of the place of the window at [scale] pixels a unit, shows the window that [painted]
 * is a paint of: at least 7 of 10 points of a grid have a like colour. A window of another app over it gives fewer.
 */
internal fun sameWindow(painted: BufferedImage, screen: BufferedImage, scale: Double, tolerance: Int = 48): Boolean {
  var points = 0
  var alike = 0
  for (gx in 1..40) for (gy in 1..30) {
    val x = painted.width * gx / 41
    val y = painted.height * gy / 31
    val sx = (x * scale).toInt()
    val sy = (y * scale).toInt()
    if (sx >= screen.width || sy >= screen.height) continue
    val a = painted.getRGB(x, y)
    val b = screen.getRGB(sx, sy)
    points++
    if (abs((a shr 16 and 255) - (b shr 16 and 255)) <= tolerance && abs((a shr 8 and 255) - (b shr 8 and 255)) <= tolerance && abs((a and 255) - (b and 255)) <= tolerance) alike++
  }
  return points > 0 && alike * 10 >= points * 7
}

private fun Rectangle.words() = "$x,$y ${width}x$height"

/**
 * Plays the steps on a thread whose tab is open and has a colour label of the colour [rgb]. [relabel] takes the label off and puts it back. After each step it says where
 * the line must stand, where a full paint of the window draws it, and where the real screen has it. A rectangle of
 * the screen that is not expected is a stale copy or a misplaced one.
 */
internal suspend fun tabLine(project: Project, rgb: Int, relabel: (Boolean) -> Unit): List<String> {
  val said = ArrayList<String>()
  val service = project.service<ThreadTabLines>()
  val paints = java.util.concurrent.CopyOnWriteArrayList<String>()
  val manager = ToolWindowManager.getInstance(project)
  val frame = WindowManager.getInstance().getFrame(project) ?: return listOf("no window")
  val artifacts = manager.getToolWindow("Artifacts") ?: return listOf("no Artifacts window")
  val splitters = withContext(Dispatchers.EDT) { FileEditorManagerEx.getInstanceEx(project).splitters }
  val size = frame.size
  val watch = { drawn: List<Rectangle>, clip: Rectangle? ->
    val at = SwingUtilities.convertPoint(splitters, 0, 0, frame)
    fun Rectangle.inFrame() = Rectangle(x + at.x, y + at.y, width, height)
    val outside = drawn.count { !Rectangle(0, 0, splitters.width, splitters.height).contains(it) }
    paints += "clip=${clip?.inFrame()?.words()} drew=${drawn.map { it.inFrame().words() }} outside=$outside"
    Unit
  }
  suspend fun look(step: String) {
    delay(1500)
    withContext(Dispatchers.EDT) {
      val at = SwingUtilities.convertPoint(splitters, 0, 0, frame)
      val expected = service.lines(splitters).map { Rectangle(it.first.x + at.x, it.first.y + at.y, it.first.width, it.first.height) }
      val painted = BufferedImage(frame.width, frame.height, BufferedImage.TYPE_INT_RGB).also { val g = it.createGraphics(); frame.paint(g); g.dispose() }
      val screen = runCatching {
        val shot = java.awt.Robot(frame.graphicsConfiguration.device).createMultiResolutionScreenCapture(frame.bounds)
        shot.resolutionVariants.last() as BufferedImage
      }
      val taken = screen.getOrNull()
      val scale = taken?.let { it.width.toDouble() / frame.width } ?: 1.0
      // A window of another app over this one: the screen then says nothing of the line, and no part of it is kept.
      val covered = taken != null && !sameWindow(painted, taken, scale)
      val real = taken?.takeUnless { covered }
      val onScreen = real?.let { colourRuns(it, rgb, scale) }
      val onPaint = colourRuns(painted, rgb, 1.0)
      val band = expected.firstOrNull()?.let { Rectangle(0, (it.y - 44).coerceAtLeast(0), frame.width, 64) }
      if (band != null) {
        if (real != null) {
          val crop = real.getSubimage(0, (band.y * scale).toInt(), real.width, (band.height * scale).toInt().coerceAtMost(real.height - (band.y * scale).toInt()))
          ImageIO.write(crop, "png", J3Paths.home().resolve("dev-tab-line-$step-screen.png").toFile())
        }
        ImageIO.write(painted.getSubimage(0, band.y, painted.width, band.height.coerceAtMost(painted.height - band.y)), "png", J3Paths.home().resolve("dev-tab-line-$step-painted.png").toFile())
      }
      fun near(a: Rectangle, b: Rectangle) = abs(a.x - b.x) <= 2 && abs(a.y - b.y) <= 2 && abs(a.width - b.width) <= 3
      val extra = onScreen?.filter { run -> expected.none { near(it, run) } }
      val glass = runCatching {
        val pane = IdeGlassPaneUtil.find(splitters)
        val helper = pane.javaClass.getMethod("getNamedPainters", String::class.java).invoke(pane, "glass")
        val field = helper.javaClass.getDeclaredField("painterToComponent").also { it.isAccessible = true }
        (field.get(helper) as Map<*, *>).values.map { (it as? java.awt.Component)?.let { c -> c.javaClass.simpleName + (if (c.parent == null) "(no parent)" else "") } }
      }.getOrElse { listOf("unknown: ${it.javaClass.simpleName}") }
      val windows = listOf("Threads", "Artifacts").map { id -> manager.getToolWindow(id)?.let { "$id=${if (it.isVisible) it.component.width else 0}" } }
      said += "j3 dev tab-line $step: editors=${at.x},${at.y} ${splitters.width}x${splitters.height} $windows expected=${expected.map { it.words() }} painted=${onPaint.map { it.words() }} " +
              "screen=${onScreen?.map { it.words() } ?: if (covered) "covered by another window" else "no capture (${screen.exceptionOrNull()?.javaClass?.simpleName})"} notExpected=${extra?.map { it.words() }} " +
              "paints=${paints.size} distinct=${paints.distinct().takeLast(4)} glassPainters=$glass"
      paints.clear()
    }
  }
  suspend fun act(step: String, action: () -> Unit) {
    withContext(Dispatchers.EDT) { action() }
    look(step)
  }
  try {
    // Set inside the guarded part: a command that is cancelled at any point leaves no watch.
    service.watch = watch
    withContext(Dispatchers.EDT) { frame.toFront() }
    look("start")
    act("artifacts-shown") { artifacts.show() }
    act("artifacts-wider") { (artifacts as? ToolWindowEx)?.stretchWidth(90) }
    act("artifacts-narrower") { (artifacts as? ToolWindowEx)?.stretchWidth(-140) }
    act("artifacts-hidden") { artifacts.hide() }
    act("artifacts-shown-again") { artifacts.show() }
    repeat(5) {
      withContext(Dispatchers.EDT) { artifacts.hide() }
      delay(40)
      withContext(Dispatchers.EDT) { artifacts.show() }
      delay(40)
    }
    look("artifacts-fast")
    // As a drag of the edge does: many small steps, one after the other.
    repeat(30) { n ->
      withContext(Dispatchers.EDT) { (artifacts as? ToolWindowEx)?.stretchWidth(if (n < 15) 6 else -4) }
      delay(16)
    }
    look("artifacts-dragged")
    act("label-off") { relabel(false) }
    act("label-on") { relabel(true) }
    act("window-narrower") { frame.setSize(frame.width - 120, frame.height) }
    act("window-as-before") { frame.setSize(frame.width + 120, frame.height) }
    act("threads-shown") { manager.getToolWindow("Threads")?.show() }
    act("left-hidden") { manager.getToolWindow("Threads")?.hide(); artifacts.hide() }
    act("threads-back") { manager.getToolWindow("Threads")?.show() }
  }
  finally {
    service.watch = null
    // Also for a command that was cancelled: the window has its size again.
    withContext(kotlinx.coroutines.NonCancellable + Dispatchers.EDT) { if (frame.size != size) frame.size = size }
  }
  return said
}
