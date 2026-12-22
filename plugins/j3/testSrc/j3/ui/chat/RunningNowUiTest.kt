package j3.ui.chat

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import j3.sessions.LiveEntry
import j3.sessions.LiveKind
import j3.sessions.LiveProvider
import j3.sessions.LiveState
import j3.sessions.Owner
import j3.ui.kit.KitMode
import j3.ui.kit.MotionRig
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.framesAsked
import j3.ui.kit.kitColors
import j3.ui.kit.kitValues
import j3.ui.kit.motionFrames
import j3.ui.kit.motionSurface
import j3.ui.kit.passMs
import j3.ui.kit.pixelsOf
import j3.ui.kit.apart
import j3.ui.kit.testTheme
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/** The Running now block (#74 Task 12, board M6). */
@OptIn(ExperimentalTestApi::class)
class RunningNowUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      androidx.compose.ui.graphics.ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun timers() = awaitSwingTimers()

  private val command = "npm run build -- --watch"
  private val build = ForegroundProcess("tool-1", command, 0)
  private fun entry(key: String, what: String, kind: LiveKind, state: LiveState = LiveState.RUNNING) =
    LiveEntry(key, "task-$key", kind, LiveProvider.CLAUDE, Owner(1, "s"), what, what, 0, state, toolKey = "tool-$key")
  private val three = listOf("a", "b", "c").map { entry(it, "Check $it", LiveKind.SUBAGENT) }

  private inner class Rig {
    val motion = MotionRig()
    val said = ArrayList<String>()
    val pressed = ArrayList<String>()
    var asked = 0
    var foreground by mutableStateOf(listOf(build))
    var live by mutableStateOf(three)
    var turnRuns by mutableStateOf(true)
    var width by mutableStateOf(440)
    /** The wall clock of the times: 1m 04s after the start. */
    var wall = 64_000L
  }

  private fun ComposeUiTest.block(rig: Rig, mode: KitMode = KitMode.Dark) {
    motionSurface(rig.motion, mode) {
      JewelTheme(testTheme(kitValues(mode)), swingCompatMode = false) {
        CompositionLocalProvider(LocalAnnounce provides { rig.said += it }) {
          Column(Modifier.width(rig.width.dp)) {
            Box(Modifier.size(4.dp).testTag("before").focusable())
            Column(Modifier.testTag("block")) {
              RunningPanel(
                runningLines(rig.foreground, rig.live, rig.turnRuns, queued = false),
                RunningActions({ rig.pressed += "show $it" }, { rig.pressed += "details" }, { rig.pressed += "stop turn" }, { keys -> rig.pressed += "stop $keys" }),
                wallMs = { rig.asked++; rig.wall },
              )
            }
            Box(Modifier.size(4.dp).testTag("after").focusable())
          }
        }
      }
    }
    motionFrames()
  }

  private fun ComposeUiTest.said(words: String): SemanticsNodeInteraction = onNodeWithContentDescription(words)
  private fun ComposeUiTest.shows(words: String): Boolean = onAllNodes(hasContentDescription(words)).fetchSemanticsNodes().isNotEmpty()
  private fun ComposeUiTest.draws(words: String): Boolean =
    onAllNodes(SemanticsMatcher.expectValue(DrawnWords, words), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

  /** Whether the button of this name is drawn: at rest it is there for the Tab key and a screen reader, and not in sight. */
  private fun ComposeUiTest.showsButton(name: String): Boolean =
    onAllNodes(hasContentDescription(name)).fetchSemanticsNodes().single().let { node -> generateSequence(node) { it.parent }.none { ButtonsAtRest in it.config } }
  private val commandLine = "Current turn, $command, 1m 04s, running"
  private val backgroundLine = "Background, 3 subagents, running"
  private val show = "Show in chat: current turn, $command"
  private val stopTurn = "Stop: current turn, $command"
  private val details = "Details: background, 3 subagents"
  private val stopBackground = "Stop: background, 3 subagents, Stop the turn first"

  private fun ComposeUiTest.tab(from: SemanticsNodeInteraction, back: Boolean = false) {
    from.performKeyInput { if (back) withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } else pressKey(Key.Tab) }
    motionFrames()
  }

  @Test
  fun `the heading folds and opens by click, Enter and Space, and says expanded or collapsed`() = runComposeUiTest {
    val rig = Rig()
    block(rig)
    val head = onNode(hasContentDescription("Running now · 4", substring = true))
    val acts = listOf<() -> Unit>({ head.performMouseInput { click() } }, { head.requestFocus(); head.performKeyInput { pressKey(Key.Enter) } }, { head.performKeyInput { pressKey(Key.Spacebar) } })
    for (act in acts) {
      assertTrue(shows("Running now · 4, expanded") && shows(commandLine))
      act()
      motionFrames()
      assertTrue(shows("Running now · 4, collapsed"))
      assertFalse(shows(commandLine) || shows(backgroundLine))
      act()
      motionFrames()
    }
  }

  @Test
  fun `the sizes are the board's - 24 rows, 4 round and 2 between, and 24 when folded`() = runComposeUiTest {
    val rig = Rig()
    block(rig)
    fun height() = onNodeWithTag("block").fetchSemanticsNode().size.height
    assertEquals(4 + 24 + 2 + 24 + 2 + 24 + 4, height())
    val head = onNode(hasContentDescription("Running now", substring = true)).fetchSemanticsNode().boundsInRoot
    val line = said(commandLine).fetchSemanticsNode().boundsInRoot
    assertEquals(24f to 26f, head.height to line.top - head.top)
    head.let { onNode(hasContentDescription("Running now", substring = true)).performMouseInput { click() } }
    motionFrames()
    assertEquals(4 + 24 + 4, height())
  }

  @Test
  fun `folded, only the heading's dot holds the ticker, and frozen nothing does`() = runComposeUiTest {
    val rig = Rig()
    block(rig)
    passMs(rig.motion, 400)
    motionFrames()
    assertEquals(3, rig.motion.motion.subscribers, "the dot, the ring and the dashed circle")
    val head = onNode(hasContentDescription("Running now", substring = true))
    head.performMouseInput { click() }
    motionFrames()
    assertEquals(0, rig.motion.motion.subscribers, "the pointer and the focus are on the heading")
    onNodeWithTag("after").performMouseInput { moveTo(center) }
    motionFrames()
    assertEquals(0, rig.motion.motion.subscribers, "the focus is on it still")
    onNodeWithTag("after").requestFocus()
    motionFrames()
    assertEquals(1, rig.motion.motion.subscribers)
    val ticks = rig.motion.motion.ticks
    repeat(125) { passMs(rig.motion, 16) }
    assertTrue(rig.motion.motion.ticks - ticks in 5..7, "the six steps of a pulse, none of a ring: ${rig.motion.motion.ticks - ticks}")
  }

  @Test
  fun `the marks turn, and hold still under the pointer and with the focus in their line`() = runComposeUiTest {
    val rig = Rig()
    block(rig)
    // The command ran before its line came: its ring does not wait 300 ms again.
    motionFrames()
    assertTrue(rig.motion.motion.subscribers >= 1)
    passMs(rig.motion, 400)
    motionFrames()
    said(commandLine).performMouseInput { moveTo(center) }
    motionFrames()
    assertEquals(2, rig.motion.motion.subscribers)
    said(backgroundLine).requestFocus()
    motionFrames()
    assertEquals(1, rig.motion.motion.subscribers)
  }

  @Test
  fun `at rest a command shows its time and no buttons, and grouped work no time`() = runComposeUiTest {
    val rig = Rig()
    block(rig)
    assertTrue(draws("1m 04s"))
    assertEquals(1, onAllNodes(SemanticsMatcher.expectValue(DrawnWords, "1m 04s"), useUnmergedTree = true).fetchSemanticsNodes().size)
    // They take no room and draw nothing: a block without its buttons looks the same.
    for (button in listOf(show, stopTurn, details, stopBackground)) assertFalse(showsButton(button), button)
    val line = pixelsOf("block")
    val ground = line[300, 4 + 26 + 26 + 3]
    for (x in 380..430) for (y in 60..76) assertTrue(line[x, y].apart(ground) < 0.03f, "nothing where the button would be: $x, $y")
  }

  @Test
  fun `a line says its words once - what it draws is not said again, and its buttons are nodes of their own`() = runComposeUiTest {
    val rig = Rig()
    block(rig)
    for (line in listOf(commandLine, backgroundLine)) {
      val node = said(line).fetchSemanticsNode()
      assertFalse(androidx.compose.ui.semantics.SemanticsProperties.Text in node.config, line)
      assertEquals(2, node.children.size, "$line: its two buttons")
    }
    assertEquals(emptyList<Any>(), onAllNodes(androidx.compose.ui.test.hasText("3 subagents"), useUnmergedTree = true).fetchSemanticsNodes())
  }

  @Test
  fun `new background work in place of other work waits its start delay, and a change of the group does not stop the mark`() = runComposeUiTest {
    val rig = Rig().apply { foreground = emptyList() }
    block(rig)
    passMs(rig.motion, 400)
    motionFrames()
    assertEquals(2, rig.motion.motion.subscribers, "the dot and the dashed circle")
    rig.live = three.drop(1)
    motionFrames()
    assertEquals(2, rig.motion.motion.subscribers, "the oldest ended, and the others ran before")
    rig.live = listOf(entry("d", "Check d", LiveKind.SUBAGENT).copy(startedAt = System.currentTimeMillis()))
    motionFrames()
    assertEquals(1, rig.motion.motion.subscribers, "the dot alone")
    passMs(rig.motion, 400)
    motionFrames()
    assertEquals(2, rig.motion.motion.subscribers)
  }

  @Test
  fun `the time that a line says is the time at which the focus came, also when the pointer was there before`() = runComposeUiTest {
    val rig = Rig()
    block(rig)
    said(commandLine).performMouseInput { moveTo(center) }
    motionFrames()
    rig.wall += 30_000
    said(commandLine).requestFocus()
    motionFrames()
    assertTrue(shows("Current turn, $command, 1m 34s, running"))
  }

  @Test
  fun `under the pointer the time gives way to Show in chat and Stop`() = runComposeUiTest {
    val rig = Rig()
    block(rig)
    said(commandLine).performMouseInput { moveTo(center) }
    motionFrames()
    assertFalse(draws("1m 04s"))
    said(show).performMouseInput { click() }
    motionFrames()
    said(stopTurn).performMouseInput { click() }
    motionFrames()
    assertEquals(listOf("show tool-1", "stop turn"), rig.pressed)
    assertFalse(showsButton(details), "only the line under the pointer")
  }

  @Test
  fun `Tab goes from the heading through each line and its buttons, commands first, and back`() = runComposeUiTest {
    val rig = Rig().apply { turnRuns = true }
    block(rig)
    onNodeWithTag("before").requestFocus()
    tab(onNodeWithTag("before"))
    val head = onNode(hasContentDescription("Running now", substring = true)).assertIsFocused()
    tab(head)
    val stops = listOf(commandLine, show, stopTurn, backgroundLine, details, stopBackground)
    var at: SemanticsNodeInteraction? = null
    for (stop in stops) {
      at?.let { tab(it) }
      at = said(stop).assertIsFocused()
    }
    tab(at!!)
    onNodeWithTag("after").assertIsFocused()
    // Back in the same order: a button that the focus comes to is in sight again.
    at = onNodeWithTag("after")
    for (stop in stops.reversed()) {
      tab(at!!, back = true)
      at = said(stop).assertIsFocused()
      if (stop != commandLine && stop != backgroundLine) assertTrue(showsButton(stop), stop)
    }
    tab(at!!, back = true)
    onNode(hasContentDescription("Running now", substring = true)).assertIsFocused()
  }

  @Test
  fun `Enter on a line presses its first button once, and Space and a click on the line do nothing`() = runComposeUiTest {
    val rig = Rig()
    block(rig)
    for ((line, does) in listOf(commandLine to "show tool-1", backgroundLine to "details")) {
      rig.pressed.clear()
      said(line).requestFocus()
      motionFrames()
      said(line).performKeyInput { pressKey(Key.Enter) }
      motionFrames()
      assertEquals(listOf(does), rig.pressed)
      said(line).performKeyInput { pressKey(Key.Spacebar) }
      said(line).performMouseInput { click(centerLeft) }
      motionFrames()
      assertEquals(listOf(does), rig.pressed)
    }
    // Enter on a button is the button's.
    rig.pressed.clear()
    said(details).requestFocus()
    said(details).performKeyInput { pressKey(Key.Enter) }
    motionFrames()
    assertEquals(listOf("details"), rig.pressed)
  }

  @Test
  fun `while a turn runs the background Stop keeps its focus, says why and does nothing, and after it Stop stops the entries`() = runComposeUiTest {
    val rig = Rig()
    block(rig)
    said(backgroundLine).requestFocus()
    motionFrames()
    said(stopBackground).requestFocus()
    motionFrames()
    said(stopBackground).assertIsFocused()
    onNodeWithText("Stop the turn first").assertExists()
    said(stopBackground).performKeyInput { pressKey(Key.Enter) }
    motionFrames()
    assertEquals(emptyList<String>(), rig.pressed)
    rig.turnRuns = false
    motionFrames()
    val on = said("Stop: background, 3 subagents").assertIsFocused()
    on.performKeyInput { pressKey(Key.Enter) }
    motionFrames()
    assertEquals(listOf("stop [a, b, c]"), rig.pressed)
    // As #79: the entries are stopping, at rest the line says so, and Stop takes no press.
    rig.live = three.map { it.copy(state = LiveState.STOPPING) }
    motionFrames()
    said("Stop: background, 3 subagents, Stopping…").assertIsFocused().performKeyInput { pressKey(Key.Enter) }
    onNodeWithTag("after").requestFocus()
    motionFrames()
    assertTrue(draws("Stopping…") && shows("Background, 3 subagents, stopping"))
    assertEquals(1, rig.pressed.size)
    // Alone with the heading's dot: its mark turns until the work ends.
    rig.foreground = emptyList()
    passMs(rig.motion, 400)
    motionFrames()
    assertEquals(2, rig.motion.motion.subscribers)
  }

  @Test
  fun `under 360 the command is not drawn and the line still says it, and the background keeps its count`() = runComposeUiTest {
    val rig = Rig()
    block(rig)
    for ((width, drawn) in listOf(361 to true, 360 to true, 359 to false, 320 to false)) {
      rig.width = width
      motionFrames()
      assertEquals(drawn, draws(command), "$width")
      assertTrue(draws("3 subagents") && draws("1m 04s"), "$width")
      assertTrue(shows(commandLine), "$width")
    }
  }

  @Test
  fun `a start, an end and stopping are each announced once, and the time and a fold announce nothing`() = runComposeUiTest {
    val rig = Rig()
    block(rig)
    assertEquals(listOf("Current turn, $command, running", "Background, Check a, running", "Background, Check b, running", "Background, Check c, running"), rig.said)
    rig.said.clear()
    rig.wall += 5_000
    mainClock.advanceTimeBy(5_000)
    val head = onNode(hasContentDescription("Running now", substring = true))
    repeat(2) { head.performMouseInput { click() }; motionFrames() }
    assertEquals(emptyList<String>(), rig.said)
    rig.live = listOf(three[0].copy(state = LiveState.STOPPING), three[1])
    motionFrames()
    assertEquals(listOf("Background, Check c, ended", "Background, Check a, stopping"), rig.said)
    rig.said.clear()
    rig.foreground = emptyList()
    rig.live = emptyList()
    motionFrames()
    assertEquals(3, rig.said.count { it.endsWith("ended") }, "also when the block goes: ${rig.said}")
  }

  @Test
  fun `the clock runs only while a time is drawn`() = runComposeUiTest {
    val rig = Rig()
    block(rig)
    rig.wall = 70_000
    mainClock.advanceTimeBy(2_000)
    assertTrue(draws("1m 10s"))
    fun still(why: String) {
      motionFrames()
      val asked = rig.asked
      mainClock.advanceTimeBy(5_000)
      assertEquals(asked, rig.asked, why)
      assertFalse(framesAsked(), why)
    }
    said("Current turn, $command, 1m 10s, running").requestFocus()
    still("the buttons are in place of the time")
    onNodeWithTag("after").requestFocus()
    motionFrames()
    rig.motion.panel.value = false
    still("the panel is not showing")
    rig.motion.panel.value = true
    onNode(hasContentDescription("Running now", substring = true)).performMouseInput { click() }
    still("folded")
    onNode(hasContentDescription("Running now", substring = true)).performMouseInput { click() }
    rig.foreground = emptyList()
    still("grouped work has no time")
  }

  @Test
  fun `the focus goes to the heading when its line ends or the block folds, and nowhere when the block goes`() = runComposeUiTest {
    val rig = Rig()
    block(rig)
    said(commandLine).requestFocus()
    motionFrames()
    said(show).requestFocus()
    motionFrames()
    rig.foreground = emptyList()
    motionFrames()
    val head = onNode(hasContentDescription("Running now", substring = true)).assertIsFocused()
    said(backgroundLine).requestFocus()
    motionFrames()
    // One fewer subagent: the same line keeps the focus.
    rig.live = three.take(2)
    motionFrames()
    said("Background, 2 subagents, running").assertIsFocused()
    head.performMouseInput { click() }
    motionFrames()
    onNode(hasContentDescription("Running now", substring = true)).assertIsFocused()
    rig.live = emptyList()
    motionFrames()
    assertFalse(onAllNodes(hasContentDescription("Running now", substring = true)).fetchSemanticsNodes().isNotEmpty())
  }

  @Test
  fun `the block is on the sunken ground with its edge, and a line under the pointer on the control's`() = runComposeUiTest {
    val rig = Rig()
    block(rig, KitMode.Light)
    val colors = kitColors(dark = false)
    fun at(x: Int, y: Int) = pixelsOf("block")[x, y]
    assertTrue(at(220, 0).apart(colors.border) < 0.03f, "the edge")
    assertTrue(at(220, 6).apart(colors.surfaceSunken) < 0.03f, "the heading at rest")
    said(commandLine).performMouseInput { moveTo(center) }
    motionFrames()
    assertTrue(at(300, 4 + 26 + 3).apart(colors.surfaceControl) < 0.03f, "the line under the pointer")
  }

  @Test
  fun `the tooltip of a button stands over it under the pointer as with the focus, so it hides no line below`() = runComposeUiTest {
    val rig = Rig()
    block(rig)
    said(commandLine).performMouseInput { moveTo(center) }
    motionFrames()
    said(show).performMouseInput { moveTo(center) }
    mainClock.advanceTimeBy(1_500)
    val button = said(show).fetchSemanticsNode().boundsInWindow
    fun tip(words: String) = onNodeWithText(words).fetchSemanticsNode().let { it.positionInWindow to it.size }
    val (at, size) = tip("Show in chat")
    assertTrue(at.y + size.height < button.top, "$at $size over $button")
    assertTrue(at.x + size.width <= button.right + 4, "$at $size at $button")
  }

  @Test
  fun `the focus ring of a button is whole on the first and the last line`() = runComposeUiTest {
    val rig = Rig()
    block(rig, KitMode.Light)
    val ring = kitColors(dark = false).focusRing
    for ((line, button, top) in listOf(Triple(commandLine, stopTurn, 4 + 26), Triple(backgroundLine, stopBackground, 4 + 26 + 26))) {
      said(line).requestFocus()
      motionFrames()
      said(button).requestFocus()
      motionFrames()
      // 20 high in a row of 24, the ring 2 wide and 2 off the button: it goes 2 past the row on both sides.
      val picture = pixelsOf("block")
      val x = 440 - 4 - 4 - 10
      assertTrue(picture[x, top - 1].apart(ring) < 0.1f, "$button above: ${picture[x, top - 1]}")
      assertTrue(picture[x, top + 24].apart(ring) < 0.1f, "$button below: ${picture[x, top + 24]}")
    }
  }

  @Test
  fun `a press of Stop that began on work that went stops nothing that came in its place`() = runComposeUiTest {
    val rig = Rig().apply { turnRuns = false; foreground = emptyList(); live = three.take(1) }
    block(rig)
    val stop = { onNode(hasContentDescription("Stop: background", substring = true)) }
    onNode(hasContentDescription("Background, ", substring = true)).performMouseInput { moveTo(center) }
    motionFrames()
    stop().performMouseInput { moveTo(center); press() }
    rig.live = three.drop(1).take(1)
    motionFrames()
    stop().performMouseInput { release() }
    motionFrames()
    assertEquals(listOf("stop [a]"), rig.pressed, "what the user pressed on, which the model knows is gone")
    rig.pressed.clear()
    stop().requestFocus()
    stop().performKeyInput { keyDown(Key.Enter) }
    rig.live = three.drop(2)
    motionFrames()
    stop().performKeyInput { keyUp(Key.Enter) }
    motionFrames()
    assertEquals(listOf("stop [b]"), rig.pressed)
  }

  @Test
  fun `a group that becomes one task under the focus says the time of now`() = runComposeUiTest {
    val rig = Rig().apply { foreground = emptyList() }
    block(rig)
    said(backgroundLine).requestFocus()
    motionFrames()
    rig.wall += 30_000
    rig.live = three.take(1)
    motionFrames()
    assertTrue(shows("Background, Check a, 1m 34s, running"))
  }
}
