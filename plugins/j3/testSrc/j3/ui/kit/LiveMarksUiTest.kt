package j3.ui.kit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class LiveMarksUiTest {
  companion object {
    /** Skia's cleaner thread lives as long as the process: started before the tests, it is no test's leak. */
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      androidx.compose.ui.graphics.ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() {
    awaitSwingTimers()
  }

  private class Window(focused: Boolean) : WindowInfo {
    var focusedState by mutableStateOf(focused)
    override val isWindowFocused: Boolean get() = focusedState
  }

  /** What a test holds: the ticker, the policy, the window, the panel, and a clock the test moves. */
  private class Rig {
    var now = 0L
    val allowed = mutableStateOf(true)
    val window = Window(true)
    val panel = mutableStateOf(true)
    lateinit var motion: LiveMotion
  }

  /** The test's surface: its own ticker on the composition's clock, with the gates the test holds. */
  private fun ComposeUiTest.surface(rig: Rig, content: @Composable () -> Unit) {
    mainClock.autoAdvance = false
    setContent {
      val scope = rememberCoroutineScope()
      val motion = remember { LiveMotion(CoroutineTickTimer(scope), { rig.now }).also { rig.motion = it } }
      CompositionLocalProvider(
        LocalKit provides kitValues(KitMode.Dark),
        LocalMotion provides remember { MotionEnv(motion, rig.allowed, { rig.now }) },
        LocalWindowInfo provides rig.window,
        LocalPanelShowing provides rig.panel,
      ) { content() }
    }
  }

  /** Moves both the test's clock and the composition's by [ms]. */
  private fun ComposeUiTest.pass(rig: Rig, ms: Long) {
    rig.now += ms
    mainClock.advanceTimeBy(ms)
  }

  /** Moves the test's clock so that the next tick writes a phase of [ms] past a whole turn, and lets that tick come. */
  private fun ComposeUiTest.turnTo(rig: Rig, ms: Long, cycle: Int = KitMotion.SPIN_MS) {
    rig.now += Math.floorMod(ms - rig.motion.phaseNow(), cycle.toLong())
    nextTick(rig.motion)
  }

  /** Lets the gates settle: a start, then a subscription, each take a frame. */
  private fun ComposeUiTest.frames(n: Int = 4) {
    repeat(n) { mainClock.advanceTimeByFrame() }
  }

  /** A 40 dp box with a red tab at its top centre: turned, the tab moves round the box. */
  @Composable
  private fun Tab(modifier: Modifier) {
    Canvas(modifier.size(40.dp)) { drawRect(Color.Red, Offset(size.width / 2 - 4f, 0f), Size(8f, 8f)) }
  }

  /** Where the red tab is: top, right, bottom or left. */
  private fun ComposeUiTest.tabAt(tag: String): String {
    val map = onNodeWithTag(tag).captureToImage().toPixelMap()
    val w = map.width
    val h = map.height
    fun red(x: Int, y: Int) = map[x, y].let { it.red > 0.6f && it.green < 0.3f }
    return when {
      red(w / 2, 2) -> "top"
      red(w - 3, h / 2) -> "right"
      red(w / 2, h - 3) -> "bottom"
      red(2, h / 2) -> "left"
      else -> "none"
    }
  }

  @Test
  fun `a frame does not recompose the row`() = runComposeUiTest {
    val rig = Rig()
    var rows = 0
    var marks = 0
    @Composable
    fun Mark() {
      marks++
      Tab(Modifier.testTag("mark").liveSpin(live = true, frozen = false, liveSinceMs = -10_000))
    }
    surface(rig) {
      rows++
      Column { Mark() }
    }
    mainClock.advanceTimeByFrame()
    mainClock.advanceTimeByFrame()
    assertTrue(rig.motion.running, "the mark subscribed")
    val rowsBefore = rows
    val marksBefore = marks
    val seen = ArrayList<String>()
    for (quarter in 0..3) {
      // The tick that follows reads the phase of this quarter.
      turnTo(rig, quarter * 250L)
      seen += tabAt("mark")
    }
    assertEquals(4, seen.toSet().size, "the ring turned through four quarters: $seen")
    assertEquals(rowsBefore, rows, "the row did not recompose")
    assertEquals(marksBefore, marks, "the mark did not recompose")
  }

  @Test
  fun `a frame does not recompose a pulsing dot`() = runComposeUiTest {
    val rig = Rig()
    var marks = 0
    @Composable
    fun Dot() {
      marks++
      Box(Modifier.size(8.dp).testTag("dot").livePulse(live = true, frozen = false, liveSinceMs = -10_000))
    }
    surface(rig) { Dot() }
    mainClock.advanceTimeByFrame()
    mainClock.advanceTimeByFrame()
    val before = marks
    repeat(120) { pass(rig, 33) }
    assertTrue(rig.motion.ticks >= 10)
    assertEquals(before, marks)
  }

  @Test
  fun `a mark subscribes only after 300 ms`() = runComposeUiTest {
    val rig = Rig()
    surface(rig) { Tab(Modifier.liveSpin(live = true, frozen = false)) }
    mainClock.advanceTimeByFrame()
    pass(rig, 200)
    assertEquals(0, rig.motion.subscribers)
    pass(rig, 150)
    assertEquals(1, rig.motion.subscribers)
  }

  @Test
  fun `a step that ends in 200 ms never subscribes`() = runComposeUiTest {
    val rig = Rig()
    var live by mutableStateOf(true)
    var most = 0
    surface(rig) { Tab(Modifier.liveSpin(live = live, frozen = false)) }
    mainClock.advanceTimeByFrame()
    pass(rig, 200)
    most = maxOf(most, rig.motion.subscribers)
    live = false
    pass(rig, 500)
    most = maxOf(most, rig.motion.subscribers)
    assertEquals(0, most)
    assertFalse(rig.motion.running)
    assertEquals(0L, rig.motion.ticks, "the ticker never ran")
  }

  @Test
  fun `a mark started 5 s ago moves at once`() = runComposeUiTest {
    val rig = Rig().apply { now = 10_000 }
    surface(rig) { Tab(Modifier.liveSpin(live = true, frozen = false, liveSinceMs = 5_000)) }
    mainClock.advanceTimeByFrame()
    mainClock.advanceTimeByFrame()
    assertEquals(1, rig.motion.subscribers)
  }

  @Test
  fun `a frozen mark unsubscribes at once and the ring shows angle 0`() = runComposeUiTest {
    val rig = Rig()
    var frozen by mutableStateOf(false)
    surface(rig) { Tab(Modifier.testTag("mark").liveSpin(live = true, frozen = frozen, liveSinceMs = -10_000)) }
    mainClock.advanceTimeByFrame()
    mainClock.advanceTimeByFrame()
    turnTo(rig, 250)
    assertEquals("right", tabAt("mark"))
    frozen = true
    mainClock.advanceTimeByFrame()
    assertEquals(0, rig.motion.subscribers)
    assertFalse(rig.motion.running)
    assertEquals("top", tabAt("mark"))
    frozen = false
    mainClock.advanceTimeByFrame()
    assertEquals(1, rig.motion.subscribers, "it comes back at once: it had started")
  }

  @Test
  fun `a pulsing dot reads 1 on the hold and 0_8 on the low plateau`() = runComposeUiTest {
    val rig = Rig()
    surface(rig) { Box(Modifier.size(20.dp).testTag("dot").livePulse(live = true, frozen = false, liveSinceMs = -10_000).then(Modifier.fillRed())) }
    mainClock.advanceTimeByFrame()
    mainClock.advanceTimeByFrame()
    fun alpha(): Float = onNodeWithTag("dot").captureToImage().toPixelMap().let { it[it.width / 2, it.height / 2].alpha }
    rig.now = 2000 * 10 + 400
    nextTick(rig.motion)
    assertEquals(1f, alpha(), 0.02f)
    rig.now = 2000 * 11 + 1400
    nextTick(rig.motion)
    assertEquals(0.8f, alpha(), 0.02f)
  }

  @Test
  fun `a frozen dot settles to 1 in 150 ms, and at once when motion is not allowed`() = runComposeUiTest {
    val rig = Rig()
    var frozen by mutableStateOf(false)
    surface(rig) { Box(Modifier.size(20.dp).testTag("dot").livePulse(live = true, frozen = frozen, liveSinceMs = -10_000).then(Modifier.fillRed())) }
    mainClock.advanceTimeByFrame()
    mainClock.advanceTimeByFrame()
    fun alpha(): Float = onNodeWithTag("dot").captureToImage().toPixelMap().let { it[it.width / 2, it.height / 2].alpha }
    rig.now = 2000 * 10 + 1400
    nextTick(rig.motion)
    assertEquals(0.8f, alpha(), 0.02f)
    frozen = true
    mainClock.advanceTimeByFrame()
    val early = alpha()
    assertTrue(early < 0.97f, "it eases, it does not snap: $early")
    mainClock.advanceTimeBy(KitMotion.SETTLE_MS.toLong() + 32)
    assertEquals(1f, alpha(), 0.01f)
    // Again, and this time the policy stops it: full at once.
    frozen = false
    mainClock.advanceTimeByFrame()
    rig.now = 2000 * 12 + 1400
    nextTick(rig.motion)
    assertEquals(0.8f, alpha(), 0.02f)
    rig.allowed.value = false
    mainClock.advanceTimeByFrame()
    assertEquals(1f, alpha(), 0.01f)
    assertFalse(rig.motion.running)
  }

  @Test
  fun `a mark in a window that is not focused does not subscribe`() = runComposeUiTest {
    val rig = Rig()
    rig.window.focusedState = false
    surface(rig) { Tab(Modifier.liveSpin(live = true, frozen = false, liveSinceMs = -10_000)) }
    mainClock.advanceTimeBy(1000)
    assertEquals(0, rig.motion.subscribers)
    rig.window.focusedState = true
    mainClock.advanceTimeByFrame()
    mainClock.advanceTimeByFrame()
    assertEquals(1, rig.motion.subscribers)
    rig.window.focusedState = false
    mainClock.advanceTimeByFrame()
    assertEquals(0, rig.motion.subscribers)
  }

  @Test
  fun `a mark in a panel that is not showing does not subscribe`() = runComposeUiTest {
    val rig = Rig()
    rig.panel.value = false
    surface(rig) { Tab(Modifier.liveSpin(live = true, frozen = false, liveSinceMs = -10_000)) }
    mainClock.advanceTimeBy(1000)
    assertEquals(0, rig.motion.subscribers)
    rig.panel.value = true
    mainClock.advanceTimeByFrame()
    mainClock.advanceTimeByFrame()
    assertEquals(1, rig.motion.subscribers)
  }

  @Test
  fun `with motion not allowed no mark subscribes and the ticker never starts`() = runComposeUiTest {
    val rig = Rig()
    rig.allowed.value = false
    surface(rig) {
      Column {
        Tab(Modifier.liveSpin(live = true, frozen = false, liveSinceMs = -10_000))
        Box(Modifier.size(8.dp).livePulse(live = true, frozen = false, liveSinceMs = -10_000))
      }
    }
    mainClock.advanceTimeBy(2000)
    assertEquals(0, rig.motion.subscribers)
    assertEquals(0L, rig.motion.ticks)
  }

  @Test
  fun `leaving the composition unsubscribes`() = runComposeUiTest {
    val rig = Rig()
    var shown by mutableStateOf(true)
    surface(rig) { if (shown) Tab(Modifier.liveSpin(live = true, frozen = false, liveSinceMs = -10_000)) }
    mainClock.advanceTimeByFrame()
    mainClock.advanceTimeByFrame()
    assertEquals(1, rig.motion.subscribers)
    shown = false
    mainClock.advanceTimeByFrame()
    assertEquals(0, rig.motion.subscribers)
    assertFalse(rig.motion.running)
  }

  @Test
  fun `a row scrolled out of a lazy list unsubscribes`() = runComposeUiTest {
    val rig = Rig()
    lateinit var list: LazyListState
    surface(rig) {
      list = rememberLazyListState()
      LazyColumn(Modifier.height(100.dp), state = list) {
        item { Tab(Modifier.liveSpin(live = true, frozen = false, liveSinceMs = -10_000)) }
        items(20) { Box(Modifier.size(40.dp)) }
      }
    }
    mainClock.advanceTimeByFrame()
    mainClock.advanceTimeByFrame()
    assertEquals(1, rig.motion.subscribers)
    runBlocking { list.scrollToItem(10) }
    mainClock.advanceTimeByFrame()
    mainClock.advanceTimeByFrame()
    assertEquals(0, rig.motion.subscribers)
  }

  @Test
  fun `a row the list keeps composed off screen, a zero-size mark and a mark clipped by its parent do not subscribe`() = runComposeUiTest {
    val rig = Rig()
    lateinit var list: LazyListState
    surface(rig) {
      Column {
        list = rememberLazyListState()
        LazyColumn(Modifier.height(100.dp), state = list) {
          item {
            // Pinned, as a focused row is: the list keeps it composed when it scrolls away.
            val pin = LocalPinnableContainer.current
            androidx.compose.runtime.DisposableEffect(pin) {
              val handle = pin?.pin()
              onDispose { handle?.release() }
            }
            Tab(Modifier.liveSpin(live = true, frozen = false, liveSinceMs = -10_000))
          }
          items(20) { Box(Modifier.size(40.dp)) }
        }
        Tab(Modifier.size(0.dp).liveSpin(live = true, frozen = false, liveSinceMs = -10_000))
        Box(Modifier.size(10.dp).clipToBounds()) {
          Tab(Modifier.offset(x = 50.dp).liveSpin(live = true, frozen = false, liveSinceMs = -10_000))
        }
      }
    }
    mainClock.advanceTimeByFrame()
    mainClock.advanceTimeByFrame()
    assertEquals(1, rig.motion.subscribers, "only the list's first row, on screen")
    runBlocking { list.scrollToItem(10) }
    mainClock.advanceTimeByFrame()
    mainClock.advanceTimeByFrame()
    assertEquals(0, rig.motion.subscribers)
  }

  @Test
  fun `start and settle work stop when the policy, the window or the panel closes the gate, and the mark snaps`() = runComposeUiTest {
    val rig = Rig()
    surface(rig) { Tab(Modifier.testTag("mark").liveSpin(live = true, frozen = false)) }
    mainClock.advanceTimeByFrame()
    pass(rig, 200)
    rig.allowed.value = false
    pass(rig, 500)
    assertEquals(0, rig.motion.subscribers, "the start did not end while the policy held it")
    rig.allowed.value = true
    mainClock.advanceTimeByFrame()
    mainClock.advanceTimeByFrame()
    assertEquals(1, rig.motion.subscribers, "the mark was live long enough: it moves at once")
    turnTo(rig, 250)
    assertEquals("right", tabAt("mark"))
    rig.panel.value = false
    mainClock.advanceTimeByFrame()
    assertEquals(0, rig.motion.subscribers)
    assertEquals("top", tabAt("mark"))
  }

  @Test
  fun `a mark that comes back after it started moves at once, and a new item in its place waits 300 ms`() = runComposeUiTest {
    val rig = Rig()
    var item by mutableStateOf("a")
    surface(rig) { Tab(Modifier.liveSpin(live = true, frozen = false, identity = item)) }
    mainClock.advanceTimeByFrame()
    pass(rig, 400)
    assertEquals(1, rig.motion.subscribers)
    rig.window.focusedState = false
    mainClock.advanceTimeByFrame()
    assertEquals(0, rig.motion.subscribers)
    rig.window.focusedState = true
    mainClock.advanceTimeByFrame()
    mainClock.advanceTimeByFrame()
    assertEquals(1, rig.motion.subscribers, "it comes back at once")
    item = "b"
    mainClock.advanceTimeByFrame()
    assertEquals(0, rig.motion.subscribers, "a new item waits")
    pass(rig, 350)
    assertEquals(1, rig.motion.subscribers)
  }

  @Test
  fun `before the host is attached nothing subscribes, and a tab switch moves the gate`() = runComposeUiTest {
    val rig = Rig()
    val host = mutableStateOf<javax.swing.JComponent?>(null)
    mainClock.autoAdvance = false
    setContent {
      val scope = rememberCoroutineScope()
      val motion = remember { LiveMotion(CoroutineTickTimer(scope), { rig.now }).also { rig.motion = it } }
      CompositionLocalProvider(
        LocalKit provides kitValues(KitMode.Dark),
        LocalMotion provides remember { MotionEnv(motion, rig.allowed, { rig.now }) },
        LocalWindowInfo provides rig.window,
      ) {
        j3.ui.ProvideHostShowing(host) { Tab(Modifier.liveSpin(live = true, frozen = false, liveSinceMs = -10_000)) }
      }
    }
    mainClock.advanceTimeBy(500)
    assertEquals(0, rig.motion.subscribers, "no host: closed")
    // A tab's panel that the test shows and hides, as a tool window does when its tab is switched.
    val panel = object : javax.swing.JPanel() {
      var shown = true
      override fun isShowing(): Boolean = shown
    }
    panel.setSize(400, 400)
    fun showingChanged() = javax.swing.SwingUtilities.invokeAndWait {
      panel.dispatchEvent(java.awt.event.HierarchyEvent(panel, java.awt.event.HierarchyEvent.HIERARCHY_CHANGED, panel, null, java.awt.event.HierarchyEvent.SHOWING_CHANGED.toLong()))
    }
    host.value = panel
    frames()
    assertEquals(1, rig.motion.subscribers, "a showing host opens the gate")
    panel.shown = false
    showingChanged()
    frames()
    assertEquals(0, rig.motion.subscribers, "a hidden tab closes it")
    panel.shown = true
    showingChanged()
    frames()
    assertEquals(1, rig.motion.subscribers)
    host.value = null
    frames()
    assertEquals(0, rig.motion.subscribers, "no host again: closed")
    assertEquals(0, panel.hierarchyListeners.size, "the listener went with the host")
  }

  private fun Modifier.fillRed(): Modifier = this.drawBehind { drawRect(Color.Red) }

  /** A dot of 20 dp, red, that pulses with [identity] as its live item. */
  @Composable
  private fun RedDot(live: Boolean, frozen: Boolean, identity: Any? = null) {
    Box(Modifier.size(20.dp).testTag("dot").livePulse(live = live, frozen = frozen, liveSinceMs = if (identity == "b") null else -10_000, identity = identity).fillRed())
  }

  private fun ComposeUiTest.alpha(): Float = onNodeWithTag("dot").captureToImage().toPixelMap().let { it[it.width / 2, it.height / 2].alpha }

  @Test
  fun `Codex on 6392f87e40d8 - a settle stops at once and the dot is full when the window, the panel or the policy closes the gate`() = runComposeUiTest {
    val rig = Rig()
    var frozen by mutableStateOf(false)
    surface(rig) { RedDot(live = true, frozen = frozen) }
    frames()
    for (close in listOf<(Boolean) -> Unit>({ rig.window.focusedState = !it }, { rig.panel.value = !it }, { rig.allowed.value = !it })) {
      frozen = false
      frames()
      turnTo(rig, 1400, KitMotion.PULSE_MS)
      assertEquals(0.8f, alpha(), 0.02f)
      frozen = true
      mainClock.advanceTimeByFrame()
      assertTrue(alpha() < 0.97f, "the settle runs")
      close(true)
      mainClock.advanceTimeByFrame()
      assertEquals(1f, alpha(), 0.01f, "full at once")
      close(false)
      frames()
    }
  }

  @Test
  fun `Codex on 6392f87e40d8 - a new item in a dot's place does not take its opacity or settle`() = runComposeUiTest {
    val rig = Rig()
    var item by mutableStateOf("a")
    surface(rig) { RedDot(live = true, frozen = false, identity = item) }
    frames()
    turnTo(rig, 1400, KitMotion.PULSE_MS)
    assertEquals(0.8f, alpha(), 0.02f)
    item = "b"
    mainClock.advanceTimeByFrame()
    assertEquals(1f, alpha(), 0.01f, "the new dot is full while it waits")
    assertEquals(0, rig.motion.subscribers)
  }

  @Test
  fun `Codex on 6392f87e40d8 - a mark the host's viewport cuts away does not subscribe`() = runComposeUiTest {
    val rig = Rig()
    val viewport = mutableStateOf<androidx.compose.ui.geometry.Rect?>(androidx.compose.ui.geometry.Rect(0f, 500f, 400f, 900f))
    mainClock.autoAdvance = false
    setContent {
      val scope = rememberCoroutineScope()
      val motion = remember { LiveMotion(CoroutineTickTimer(scope), { rig.now }).also { rig.motion = it } }
      CompositionLocalProvider(
        LocalKit provides kitValues(KitMode.Dark),
        LocalMotion provides remember { MotionEnv(motion, rig.allowed, { rig.now }) },
        LocalWindowInfo provides rig.window,
        LocalPanelShowing provides rig.panel,
        LocalHostViewport provides viewport,
      ) { Tab(Modifier.liveSpin(live = true, frozen = false, liveSinceMs = -10_000)) }
    }
    frames()
    assertEquals(0, rig.motion.subscribers, "the panel shows, but not this part of it")
    viewport.value = androidx.compose.ui.geometry.Rect(0f, 0f, 400f, 400f)
    frames()
    assertEquals(1, rig.motion.subscribers)
    viewport.value = null
    frames()
    assertEquals(1, rig.motion.subscribers, "no viewport: the whole surface")
    // Cut away again: the hold ends in the next frame and the ticker writes no more.
    viewport.value = androidx.compose.ui.geometry.Rect(0f, 500f, 400f, 900f)
    mainClock.advanceTimeByFrame()
    assertEquals(0, rig.motion.subscribers)
    val ticks = rig.motion.ticks
    pass(rig, 500)
    assertEquals(ticks, rig.motion.ticks)
    // A viewport of no width or no height shows nothing, even where it lies on the mark.
    for (empty in listOf(androidx.compose.ui.geometry.Rect(10f, 0f, 10f, 400f), androidx.compose.ui.geometry.Rect(0f, 10f, 400f, 10f))) {
      viewport.value = empty
      frames()
      assertEquals(0, rig.motion.subscribers, "$empty")
    }
  }

  @Test
  fun `Codex on the whole of 74 - a mark that the viewport came to and that then moves out of it lets the ticker go`() = runComposeUiTest {
    val rig = Rig()
    val viewport = mutableStateOf<androidx.compose.ui.geometry.Rect?>(androidx.compose.ui.geometry.Rect(0f, 500f, 400f, 900f))
    var down by mutableStateOf(0)
    mainClock.autoAdvance = false
    setContent {
      val scope = rememberCoroutineScope()
      val motion = remember { LiveMotion(CoroutineTickTimer(scope), { rig.now }).also { rig.motion = it } }
      CompositionLocalProvider(
        LocalKit provides kitValues(KitMode.Dark),
        LocalMotion provides remember { MotionEnv(motion, rig.allowed, { rig.now }) },
        LocalWindowInfo provides rig.window,
        LocalPanelShowing provides rig.panel,
        LocalHostViewport provides viewport,
      ) {
        // Moved in the layout alone: nothing composes again for it.
        androidx.compose.foundation.layout.Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(0, down) }) { Tab(Modifier.liveSpin(live = true, frozen = false, liveSinceMs = -10_000)) }
      }
    }
    frames()
    viewport.value = androidx.compose.ui.geometry.Rect(0f, 0f, 400f, 100f)
    frames()
    assertEquals(1, rig.motion.subscribers)
    down = 300
    frames()
    assertEquals(0, rig.motion.subscribers)
    down = 0
    frames()
    assertEquals(1, rig.motion.subscribers)
  }

  @Test
  fun `Codex on 6392f87e40d8 - the host's visible part follows its parents, and its listeners go with it`() = runComposeUiTest {
    val rig = Rig()
    val host = mutableStateOf<javax.swing.JComponent?>(null)
    val panel = object : javax.swing.JPanel() {
      var seen = java.awt.Rectangle(0, 0, 400, 400)
      override fun isShowing(): Boolean = true
      override fun getVisibleRect(): java.awt.Rectangle = java.awt.Rectangle(seen)
    }
    mainClock.autoAdvance = false
    setContent {
      val scope = rememberCoroutineScope()
      val motion = remember { LiveMotion(CoroutineTickTimer(scope), { rig.now }).also { rig.motion = it } }
      CompositionLocalProvider(
        LocalKit provides kitValues(KitMode.Dark),
        LocalMotion provides remember { MotionEnv(motion, rig.allowed, { rig.now }) },
        LocalWindowInfo provides rig.window,
      ) {
        j3.ui.ProvideHostShowing(host) { Tab(Modifier.liveSpin(live = true, frozen = false, liveSinceMs = -10_000)) }
      }
    }
    host.value = panel
    frames()
    assertEquals(1, rig.motion.subscribers)
    // A scroll pane above moves the panel so that its top is out of sight.
    panel.seen = java.awt.Rectangle(0, 300, 400, 100)
    javax.swing.SwingUtilities.invokeAndWait {
      panel.dispatchEvent(java.awt.event.HierarchyEvent(panel, java.awt.event.HierarchyEvent.ANCESTOR_MOVED, panel, panel))
    }
    frames()
    assertEquals(0, rig.motion.subscribers)
    host.value = null
    frames()
    assertEquals(0, panel.hierarchyBoundsListeners.size)
    assertEquals(0, panel.componentListeners.size)
  }

  @Test
  fun `a list glides where motion may run and stands at once where it may not`() {
    for (glides in listOf(true, false)) runComposeUiTest {
      lateinit var list: LazyListState
      lateinit var scope: kotlinx.coroutines.CoroutineScope
      mainClock.autoAdvance = false
      setContent {
        list = rememberLazyListState()
        scope = rememberCoroutineScope()
        LazyColumn(Modifier.height(100.dp), state = list) { items(200) { Box(Modifier.height(20.dp)) } }
      }
      motionFrames()
      scope.launch { list.glideToItem(100) { glides } }
      motionFrames(3)
      if (glides) assertTrue(list.firstVisibleItemIndex != 100, "on its way: ${list.firstVisibleItemIndex}") else assertEquals(100, list.firstVisibleItemIndex)
      mainClock.advanceTimeBy(5_000)
      assertEquals(100, list.firstVisibleItemIndex)
    }
  }

  @Test
  fun `Codex on 1bf47b3b73e7 - a list that glides stands at its place at once when motion stops, and lets the user scroll`() = runComposeUiTest {
    val runs = mutableStateOf(true)
    lateinit var list: LazyListState
    lateinit var scope: kotlinx.coroutines.CoroutineScope
    mainClock.autoAdvance = false
    setContent {
      list = rememberLazyListState()
      scope = rememberCoroutineScope()
      LazyColumn(Modifier.height(100.dp), state = list) { items(200) { Box(Modifier.height(20.dp)) } }
    }
    frames()
    val glide = scope.launch { list.glideToItem(100) { runs.value } }
    frames(3)
    assertTrue(list.firstVisibleItemIndex != 100)
    runs.value = false
    frames(2)
    assertEquals(100, list.firstVisibleItemIndex)
    assertTrue(glide.isCompleted && !glide.isCancelled)
    // Another scroll takes the list on the way: the glide ends and does not pull it back.
    runs.value = true
    val second = scope.launch { list.glideToItem(0) { runs.value } }
    frames(3)
    scope.launch { list.scrollToItem(150) }
    frames(3)
    assertTrue(second.isCancelled)
    mainClock.advanceTimeBy(2_000)
    assertEquals(150, list.firstVisibleItemIndex)
  }
}
