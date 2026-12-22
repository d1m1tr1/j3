package j3.dev

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.intellij.openapi.application.EDT
import j3.ui.MotionService
import j3.ui.RowFact
import j3.ui.kit.CoroutineTickTimer
import j3.ui.kit.DotState
import j3.ui.kit.Kit
import j3.ui.kit.KitRadius
import j3.ui.kit.KitRing
import j3.ui.kit.KitSpace
import j3.ui.kit.LiveMotion
import j3.ui.kit.LocalMotion
import j3.ui.kit.MotionEnv
import j3.ui.kit.NowStep
import j3.ui.kit.RingKind
import j3.ui.kit.StatusDot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * For the dev command `motion-state` (dev home only): what the app reads of motion now, as
 * `reduce=<bool> simplified=<bool> setting=<System|On|Off> allowed=<bool> policy=<bool> ticker=<running> subscribers=<n>`. Run it again after a change of macOS
 * Reduce motion: the line follows within a second. `allowed` is of the one reading on the line; `policy` is what the
 * marks see, which follows it on the UI thread.
 */
internal suspend fun motionState(): String {
  val service = MotionService.getInstance()
  val now = service.system.now
  val setting = j3.settings.J3SettingsService.getInstance().values.value.motion
  return "reduce=${now.reduceMotion} simplified=${now.simplifiedUi} setting=$setting allowed=${j3.ui.kit.motionAllowed(setting, now)} policy=${service.system.allowed.value} " +
    withContext(Dispatchers.EDT) { "ticker=${service.motion.running} subscribers=${service.motion.subscribers}" }
}

/** The window of a picture: in front, so the marks of the picture may move. */
private object InFront : androidx.compose.ui.platform.WindowInfo {
  override val isWindowFocused: Boolean get() = true
}

/** The window of a picture that stands behind another one: its marks are still. */
private object Behind : androidx.compose.ui.platform.WindowInfo {
  override val isWindowFocused: Boolean get() = false
}

/** Draws [content] with every mark that may move at [phaseMs] of the shared phase, and not a frame on. */
@Composable
private fun AtPhase(phaseMs: Long, allowed: Boolean = true, window: androidx.compose.ui.platform.WindowInfo = InFront, content: @Composable () -> Unit) {
  val scope = androidx.compose.runtime.rememberCoroutineScope()
  val env = remember(phaseMs, allowed) {
    MotionEnv(LiveMotion(CoroutineTickTimer(scope), { 0L }, startAt = phaseMs), androidx.compose.runtime.mutableStateOf(allowed), { 0L }, startDelayMs = 0)
  }
  CompositionLocalProvider(LocalMotion provides env, androidx.compose.ui.platform.LocalWindowInfo provides window, content = content)
}

@Composable
private fun Line(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) =
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s4), verticalAlignment = Alignment.CenterVertically, content = content)

@Composable
private fun Words(text: String) = BasicText(text, style = Kit.type.secondary.copy(color = Kit.colors.inkMuted))

@Composable
private fun Sheet(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) =
  Column(Modifier.fillMaxWidth().background(Kit.colors.surfaceIsland).padding(KitSpace.dp.s4), verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s3), content = content)

/** The mid-turn moment of the board's `After`: the rings at 135 degrees, the dots at their low. */
private const val MID = 1_375L
private const val SHOT_W = 440

private fun shotCall(status: j3.agents.ToolStatus, title: String) =
  j3.threads.TranscriptItem.ToolCall("shot-$title", title, "execute", status, output = "12 tests")

/** M1: every place that Run 2 moves, drawn by its own part, at one moment ([phase]) or still. */
@Composable
private fun Places(phase: Long, allowed: Boolean = true) = AtPhase(phase, allowed) {
  Sheet {
    Words("Details")
    Column(verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s0_5)) {
      NowStep("Build #10 remove project", "1h 12m", live = true)
      NowStep("git push origin j3/main", "2m", live = false, command = true, tone = RowFact.ASK)
      NowStep("Codex check", "4m", live = false)
      NowStep("Run the release checks", "12s", live = false, tone = RowFact.FAILED)
    }
    Words("Background, and a subagent's fold")
    val min = 60_000L
    val owner = j3.sessions.Owner(1, "s-1")
    val live = remember {
      fun entry(key: String, kind: j3.sessions.LiveKind, what: String) = j3.sessions.LiveEntry(key, key, kind, j3.sessions.LiveProvider.CLAUDE, owner, what, what, 0)
      var s = j3.sessions.apply(j3.sessions.LiveWorkState(), j3.sessions.LiveSignal.TurnStarted(1, 0))
      s = j3.sessions.apply(s, j3.sessions.LiveSignal.Started(entry("dev", j3.sessions.LiveKind.COMMAND, "npm run dev -- --port 5173")))
      s = j3.sessions.apply(s, j3.sessions.LiveSignal.Started(entry("ag", j3.sessions.LiveKind.SUBAGENT, "Check the changelog against the tags")))
      j3.sessions.apply(s, j3.sessions.LiveSignal.TurnEnded(1, min))
    }
    val steps = j3.ui.details.StepsView(listOf(
      j3.ui.details.StepView(false, "Read CHANGELOG.md", "1s"), j3.ui.details.StepView(true, "Compare 0.1.6 and 0.1.7", "2m 10s")), 9)
    j3.ui.details.LiveGroupsView(j3.ui.details.liveGroups(live, false, false, true, false, 14 * min), j3.ui.details.LiveActions(itemOpen = { it == "ag" }, steps = { steps })) {}
    Words("Chat")
    Column {
      j3.ui.chat.ToolCallView(shotCall(j3.agents.ToolStatus.DONE, "Read src/cart/totals.go")) {}
      j3.ui.chat.ToolCallView(shotCall(j3.agents.ToolStatus.RUNNING, "Run npm test")) {}
    }
    Words("Threads")
    val clock = remember { System.currentTimeMillis() }
    val state = remember {
      val thread = j3.threads.J3Thread("rel", "Release 0.1.7", "/dev/null/j3", "claude", null, j3.threads.ThreadState.WORKING, "s-rel", 0, 0, turnStartedAt = clock - 14 * min,
        subagents = listOf(j3.threads.SubagentInfo("kid", "Check the changelog against the tags", startedAt = clock - 6 * min)))
      j3.ui.threadsPanelState(listOf(thread, thread.copy(id = "img", title = "Audit image sizes on product pages", agentId = "gemini", subagents = emptyList())), clock)
    }
    DevList(state, SHOT_W - 2 * KitSpace.s4)
  }
}

/** One line of each kind of call, [running] or ended, as the chat's work log draws them. */
private fun logCalls(running: Boolean): List<j3.threads.TranscriptItem> {
  val now = System.currentTimeMillis()
  fun call(key: String, title: String, kind: String, path: String? = null) = j3.threads.TranscriptItem.ToolCall(
    "shot-$key", title, kind, if (running) j3.agents.ToolStatus.RUNNING else j3.agents.ToolStatus.DONE, paths = listOfNotNull(path), startedAt = now - 4_000, endedAt = if (running) null else now)
  return listOf(call("read", "Read totals.go", "read", "/w/src/cart/totals.go"), call("run", "npm test", "execute"), call("search", "Search cart totals", "search"),
                call("edit", "Edit totals.go", "edit", "/w/src/cart/totals.go"), call("tool", "Ask the design server", "other"))
}

/** The lines of the work log at rest, then the same lines while their calls run, at [MID] and with motion stopped. */
@Composable
private fun WorkLogLines() = Sheet {
  @Composable
  fun log(running: Boolean) = j3.ui.chat.WorkLogView(
    j3.ui.chat.ChatBlock.Activity("shot", logCalls(running), running = running, seconds = if (running) null else 24, turn = 4, continued = false), open = true, onToggle = {},
    elapsed = if (running) 24 else null, workDir = "/w", toggled = remember { androidx.compose.runtime.mutableStateMapOf() }, onOpenDiff = {}) {}
  Words("At rest")
  AtPhase(MID) { log(false) }
  Words("While each call runs")
  AtPhase(MID) { log(true) }
  Words("While each call runs, motion stopped")
  AtPhase(MID, allowed = false) { log(true) }
}

/** M2: the ring at four quarters and stopped, at its sizes and in its inks, and a step that ends. */
@Composable
private fun Rings() = Sheet {
  val c = Kit.colors
  for ((what, kind, size, ink) in listOf(
    Ring("Running step · 16", RingKind.Live, 16, c.success), Ring("Tool call · 12", RingKind.Live, 12, c.inkMuted),
    Ring("Pinned · Files · 16", RingKind.Live, 16, c.inkMuted), Ring("Subagent · dashed 16", RingKind.Dashed, 16, c.inkMuted),
  )) Line {
    for (ms in listOf(0L, 250L, 500L, 750L)) AtPhase(ms) { KitRing(kind, ink, size, turning = true) }
    AtPhase(250, allowed = false) { KitRing(kind, ink, size, turning = true) }
    Words("$what: 0, 90, 180, 270, stopped")
  }
}

private data class Ring(val what: String, val kind: RingKind, val size: Int, val ink: androidx.compose.ui.graphics.Color)

/** M3: the pulse at the board's six moments, and at its low on the three grounds. */
@Composable
private fun Pulses() = Sheet {
  Line {
    for (ms in listOf(0L, 800L, 1000L, 1200L, 1600L, 1800L)) Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s1)) {
      AtPhase(ms) { StatusDot(DotState.Working, pulse = true) }
      Words("$ms ms")
    }
  }
  Line {
    val c = Kit.colors
    for ((name, ground) in listOf("island" to c.surfaceIsland, "control" to c.surfaceControl, "selection" to c.selection)) Row(
      Modifier.background(ground, androidx.compose.foundation.shape.RoundedCornerShape(KitRadius.dp.control)).padding(KitSpace.dp.s2),
      horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s1_5), verticalAlignment = Alignment.CenterVertically,
    ) {
      AtPhase(1_400) { StatusDot(DotState.Working, pulse = true) }
      BasicText(name, style = Kit.type.secondary.copy(color = c.ink))
    }
  }
}

/** M4: what stops: everything under a stop, and one row under the pointer or with the focus. */
@Composable
private fun Stops() = Sheet {
  @Composable
  fun marks(allowed: Boolean, window: androidx.compose.ui.platform.WindowInfo = InFront) = AtPhase(MID, allowed, window) {
    KitRing(RingKind.Live, Kit.colors.success, 16, turning = true)
    KitRing(RingKind.Ask, Kit.colors.warning, 16)
    StatusDot(DotState.Working, pulse = true)
  }
  Line { marks(false); Words("Reduce motion, Power Save, a remote session, Off") }
  Line { marks(true, Behind); Words("A window behind") }
  Line { marks(true); Words("On") }
  for (shown in listOf(j3.ui.Shown(hovered = true), j3.ui.Shown(focused = true))) CompositionLocalProvider(j3.ui.LocalShown provides shown) {
    AtPhase(MID) { NowStep("Build #10", "12s", live = true) }
  }
}

/** M5: the Motion card. */
@Composable
private fun Setting() = Sheet { j3.settings.MotionContent(j3.ui.kit.MotionSetting.SYSTEM) {} }

/** A state of the Running now block on board M6: where the pointer is, and how many Tab stops the focus went in. */
private data class Block(val name: String, val command: Boolean = true, val stopping: Boolean = false, val pointer: ((Int) -> androidx.compose.ui.geometry.Offset)? = null, val tabs: Int = 0, val folded: Boolean = false)

/** Room over the block for a tooltip, as the board leaves it. */
private const val BLOCK_TOP = 32

private val BLOCKS = listOf(
  Block("At rest"),
  Block("The pointer on Show in chat", pointer = { w -> androidx.compose.ui.geometry.Offset(w - 40f, BLOCK_TOP + 42f) }),
  Block("The pointer on Stop of the command", pointer = { w -> androidx.compose.ui.geometry.Offset(w - 18f, BLOCK_TOP + 42f) }),
  Block("Focus on the command line", tabs = 2),
  Block("Focus on the background line", tabs = 5),
  Block("The pointer on a Stop that cannot stop yet", pointer = { w -> androidx.compose.ui.geometry.Offset(w - 18f, BLOCK_TOP + 68f) }),
  Block("Focus on a Stop that cannot stop yet", tabs = 7),
  Block("Focus on Stop, no turn runs", command = false, tabs = 4),
  Block("Stopping", command = false, stopping = true),
  Block("Folded", folded = true),
  Block("Folded, focus on the heading", tabs = 1, folded = true),
)

/** M6: the Running now block in each of [BLOCKS], [width] wide, one under the other. The pointer and the focus are real. */
private fun runningShot(width: Int): java.awt.image.BufferedImage {
  val command = "npm run build -- --watch"
  val pictures = BLOCKS.map { block ->
    val foreground = if (block.command) listOf(j3.ui.chat.ForegroundProcess("cmd", command, 0)) else emptyList()
    val live = (1..3).map {
      j3.sessions.LiveEntry("a$it", "a$it", j3.sessions.LiveKind.SUBAGENT, j3.sessions.LiveProvider.CLAUDE, j3.sessions.Owner(1, "s"), "Check $it", "Check $it", 0,
                            if (block.stopping) j3.sessions.LiveState.STOPPING else j3.sessions.LiveState.RUNNING)
    }
    StatesSheet.compose(width + 2 * KitSpace.s4, 200, act = { scene ->
      block.pointer?.let { at ->
        scene.sendPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Move, at(width) + androidx.compose.ui.geometry.Offset(KitSpace.s4.toFloat(), 0f))
        scene.render(16_000_000L)
        // The line's buttons came under the pointer: it moves on them, and the tooltip comes after its real delay.
        scene.sendPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Move, at(width) + androidx.compose.ui.geometry.Offset(KitSpace.s4 + 1f, 0f))
        Thread.sleep(900)
      }
    }, frames = 20) {
      AtPhase(MID) {
        val focus = androidx.compose.ui.platform.LocalFocusManager.current
        androidx.compose.runtime.LaunchedEffect(Unit) {
          // The page is laid out in the first frames: before that there is nothing to go to.
          repeat(4) { androidx.compose.runtime.withFrameNanos {} }
          repeat(block.tabs) { focus.moveFocus(androidx.compose.ui.focus.FocusDirection.Next); androidx.compose.runtime.withFrameNanos {} }
        }
        Column(Modifier.fillMaxWidth().background(Kit.colors.surfaceIsland).padding(start = KitSpace.dp.s4, end = KitSpace.dp.s4, top = BLOCK_TOP.dp, bottom = KitSpace.dp.s6)) {
          j3.ui.chat.RunningPanel(j3.ui.chat.runningLines(foreground, live, turnRuns = block.command, queued = false), j3.ui.chat.RunningActions(), wallMs = { 64_000 }, open = !block.folded)
        }
      }
    }
  }
  return StatesSheet.stack(pictures, BLOCKS.map { it.name })
}

/**
 * For the dev command `motion-shots` (dev home only): the frames M1 to M6 of board #74 from made-up states, in j3 Light
 * and j3 Dark: `dev-frame-motion-<m1|m1-still|m2|m3|m4|m5|m5-narrow|m6|m6-narrow|worklog|files>-<light|dark>.png`. Each is drawn at a chosen moment of the
 * shared phase. No thread, no process. `files` is the reading line of Files and Changes and its ring at four quarters.
 * `m6` is Running now at 440 and `m6-narrow` at 320, each state under its name.
 */
internal suspend fun motionShots(): String {
  val frames = listOf<Triple<String, Int, @Composable () -> Unit>>(
    Triple("m1", SHOT_W, { Places(MID) }), Triple("m1-still", SHOT_W, { Places(MID, allowed = false) }), Triple("m2", SHOT_W, { Rings() }),
    Triple("m3", SHOT_W, { Pulses() }), Triple("m4", SHOT_W, { Stops() }), Triple("m5", 560, { Setting() }), Triple("worklog", 560, { WorkLogLines() }), Triple("m5-narrow", 360, { Setting() }),
  )
  val laf = com.intellij.ide.ui.LafManager.getInstance()
  val before = withContext(Dispatchers.EDT) { laf.currentUIThemeLookAndFeel }
  val pictures = ArrayList<String>()
  suspend fun save(image: java.awt.image.BufferedImage, name: String) {
    withContext(Dispatchers.IO) { javax.imageio.ImageIO.write(image, "png", j3.J3Paths.home().resolve(name).toFile()) }
    pictures += name
  }
  try {
    for ((theme, name) in listOf(j3.ui.J3_LIGHT to "light", j3.ui.J3_DARK to "dark")) {
      withContext(Dispatchers.EDT) { laf.installedThemes.firstOrNull { it.id == theme }?.let { laf.setCurrentLookAndFeel(it, false); laf.updateUI() } }
      kotlinx.coroutines.delay(3500)
      for ((frame, width, content) in frames) save(withContext(Dispatchers.EDT) { StatesSheet.compose(width, 1200, frames = 10, content = content) }, "dev-frame-motion-$frame-$name.png")
      for ((frame, width) in listOf("m6" to SHOT_W, "m6-narrow" to 320)) save(withContext(Dispatchers.EDT) { runningShot(width) }, "dev-frame-motion-$frame-$name.png")
      save(withContext(Dispatchers.EDT) { readingShot() }, "dev-frame-motion-files-$name.png")
    }
  }
  finally {
    withContext(kotlinx.coroutines.NonCancellable + Dispatchers.EDT) { if (before != null) { laf.setCurrentLookAndFeel(before, false); laf.updateUI() } }
  }
  return "pictures=${pictures.size} $pictures"
}

/** The reading line of Files and Changes, still, and its ring at four quarters. */
private fun readingShot(): java.awt.image.BufferedImage {
  val view = j3.ui.right.ReadingView(KitSpace.s6, { null }) {}
  view.show(j3.ui.right.listShown(false, 200, 0, null, j3.ui.right.Reading.CHANGES, "j3"), j3.ui.right.rootRow("j3", "/work/j3", "/work"))
  view.isOpaque = true
  view.background = j3.ui.kit.KitSwing.color(j3.ui.kit.KitColor.SurfaceIsland)
  val line = StatesSheet.swing(view, 320)
  val rings = java.awt.image.BufferedImage(320, 32, java.awt.image.BufferedImage.TYPE_INT_RGB)
  val g = rings.createGraphics()
  g.color = view.background
  g.fillRect(0, 0, rings.width, rings.height)
  for (quarter in 0..3) j3.ui.kit.LiveRingIcon().also { it.angle = quarter * 90f }.paintIcon(null, g, 24 + quarter * 32, 8)
  g.dispose()
  return StatesSheet.stack(listOf(line, rings))
}

/** One moment of [motionLoad]: how many marks its window has, and what holds them. */
private data class Load(val name: String, val rings: Int, val dots: Int, val allowed: Boolean = true, val inFront: Boolean = true, val height: Int = LOAD_H, val block: LoadBlock? = null)

/** The Running now block of a [Load], over its rows. */
private enum class LoadBlock { Open, Folded }

private const val LOAD_H = 1060

/**
 * For the dev command `motion-load` (dev home only): what live marks cost. A window of twenty rows stands on top, without
 * the keyboard, and the marks in it turn on the app's own ticker. The first moment, `warm-up`, runs 90 s so that the
 * app's code is compiled, and counts for nothing. For each other moment it waits 5 s and then says, three
 * times over 8 s, the CPU time of the whole process in percent of one core, with what the ticker did. `none` is the
 * same window with no live mark, and `twenty-off` is the window of `twenty` with motion stopped. `one-ring-small` is one ring
 * in a window of a fifth of the height: it says whether the cost is the mark's or the drawn surface's. `running-open` is the Running now block
 * with a command and three subagents (a dot, a ring, a dashed circle and a time), and `running-folded` its heading alone. `changes` counts every
 * change of every composition of the app, and `threads` names the three Java threads that worked most.
 */
internal suspend fun motionLoad(said: (String) -> Unit): String {
  val loads = listOf(
    Load("warm-up", 20, 0), Load("none", 0, 0), Load("one-ring", 1, 0), Load("none-again", 0, 0), Load("twenty", 0, 20), Load("twenty-off", 0, 20, allowed = false),
    Load("twenty-rings", 20, 0), Load("twenty-behind", 0, 20, inFront = false),
    Load("running-open", 0, 0, block = LoadBlock.Open), Load("running-folded", 0, 0, block = LoadBlock.Folded),
    Load("running-folded-off", 0, 0, allowed = false, block = LoadBlock.Folded), Load("running-folded-behind", 0, 0, inFront = false, block = LoadBlock.Folded),
    Load("none-small", 0, 0, height = LOAD_H / 5), Load("one-ring-small", 1, 0, height = LOAD_H / 5),
  )
  val service = MotionService.getInstance()
  val now = androidx.compose.runtime.mutableStateOf(loads.first())
  val window = withContext(Dispatchers.EDT) {
    org.jetbrains.jewel.foundation.enableNewSwingCompositing()
    javax.swing.JFrame("j3 motion load").apply {
      focusableWindowState = false
      isAlwaysOnTop = true
      contentPane.add(j3.ui.j3ComposePanel { LoadPage(now.value, service) })
      setSize(420, LOAD_H)
      setLocation(40, 40)
      isVisible = true
    }
  }
  val system = java.lang.management.ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean
  val results = ArrayList<String>()
  try {
    for (load in loads) {
      withContext(Dispatchers.EDT) { now.value = load; window.setSize(420, load.height); window.validate() }
      kotlinx.coroutines.delay(if (load.name == "warm-up") 90_000 else 5_000)
      val samples = ArrayList<String>()
      val ticksBefore = withContext(Dispatchers.EDT) { service.motion.ticks }
      fun changes() = androidx.compose.runtime.Recomposer.runningRecomposers.value.sumOf { it.changeCount }
      val changesBefore = changes()
      val threads = java.lang.management.ManagementFactory.getThreadMXBean()
      fun times() = threads.allThreadIds.associateWith { threads.getThreadCpuTime(it) }.filterValues { it >= 0 }
      val timesBefore = times()
      val started = System.nanoTime()
      repeat(3) {
        val cpu = system.processCpuTime
        val wall = System.nanoTime()
        kotlinx.coroutines.delay(8_000)
        samples += "%.2f".format(java.util.Locale.US, (system.processCpuTime - cpu) * 100.0 / (System.nanoTime() - wall))
      }
      val wall = System.nanoTime() - started
      val top = times().mapValues { (id, time) -> time - (timesBefore[id] ?: 0) }.entries.sortedByDescending { it.value }.take(3)
        .joinToString { (id, time) -> "${threads.getThreadInfo(id)?.threadName?.take(24)} ${"%.1f".format(java.util.Locale.US, time * 100.0 / wall)}%" }
      val line = withContext(Dispatchers.EDT) {
        "${load.name}: cpu=${samples.joinToString("/")}% ticker=${service.motion.running} subscribers=${service.motion.subscribers} ticks=${service.motion.ticks - ticksBefore} changes=${changes() - changesBefore} threads=[$top]"
      }
      said(line)
      results += line
    }
  }
  finally {
    withContext(kotlinx.coroutines.NonCancellable + Dispatchers.EDT) { window.dispose() }
  }
  return "phases=${results.size} after: " + withContext(Dispatchers.EDT) { "ticker=${service.motion.running} subscribers=${service.motion.subscribers}" }
}

/** Twenty rows for [motionLoad]: the first [Load.rings] are running steps, the first [Load.dots] working threads, the others ended steps. */
@Composable
private fun LoadPage(load: Load, service: MotionService) {
  val focus = remember(load) { object : androidx.compose.ui.platform.WindowInfo { override val isWindowFocused: Boolean = load.inFront } }
  val env = remember(load) { MotionEnv(service.motion, androidx.compose.runtime.mutableStateOf(load.allowed)) }
  CompositionLocalProvider(LocalMotion provides env, androidx.compose.ui.platform.LocalWindowInfo provides focus) {
    // A block of its own for each moment: the fold is the block's own state.
    androidx.compose.runtime.key(load.name) { Column(Modifier.fillMaxWidth().background(Kit.colors.surfaceIsland).padding(KitSpace.dp.s2), verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s0_5)) {
      load.block?.let { block ->
        val lines = remember {
          val now = System.currentTimeMillis()
          j3.ui.chat.runningLines(listOf(j3.ui.chat.ForegroundProcess("cmd", "npm run build -- --watch", now)), (1..3).map {
            j3.sessions.LiveEntry("a$it", "a$it", j3.sessions.LiveKind.SUBAGENT, j3.sessions.LiveProvider.CLAUDE, j3.sessions.Owner(1, "s"), "Check $it", "Check $it", now)
          }, turnRuns = true, queued = false)
        }
        // Nothing of this window is told to a screen reader.
        CompositionLocalProvider(j3.ui.chat.LocalAnnounce provides {}) { j3.ui.chat.RunningPanel(lines, j3.ui.chat.RunningActions(), open = block == LoadBlock.Open) }
      }
      for (index in 0 until 20) androidx.compose.runtime.key(index) {
        when {
          index < load.rings -> NowStep("Step $index", "12s", live = true)
          index < load.dots -> j3.ui.kit.KitThreadRow(j3.ui.ThreadRow("t$index", "Thread $index", "", j3.ui.ThreadStatus.WORKING, "3m", kind = j3.ui.RowKind.WORKING, projectLabel = "j3", agentId = "claude", agentName = "Claude Code"))
          else -> NowStep("Step $index", "12s", live = false)
        }
      }
    } }
  }
}
