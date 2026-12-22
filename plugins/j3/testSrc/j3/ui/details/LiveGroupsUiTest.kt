package j3.ui.details

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import j3.sessions.LiveEntry
import j3.sessions.LiveKind
import j3.sessions.LiveProvider
import j3.sessions.LiveSignal
import j3.sessions.LiveWorkState
import j3.sessions.Owner
import j3.sessions.ProcIdentity
import j3.sessions.StopAttempt
import j3.sessions.StopFailure
import j3.sessions.StopStep
import j3.sessions.apply
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.MotionRig
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.kitValues
import j3.ui.kit.motionFrames
import j3.ui.kit.motionSurface
import j3.ui.kit.passMs
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.time.Instant

/** The Background and Ended groups of Details › Now (#79 Task 11, board L2 to L4). */
@OptIn(ExperimentalTestApi::class)
class LiveGroupsUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      androidx.compose.ui.graphics.ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun timers() = awaitSwingTimers()

  private val owner = Owner(1, "s-1")
  private val dev = "npm run dev -- --port 5173 --host 127.0.0.1"
  private val agent = "Check the changelog against the tags"
  private val min = 60_000L
  private val devOut = listOf("  VITE v5.4.2  ready in 412 ms", "", "  ➜  Local:   http://127.0.0.1:5173/", "  ➜  press h + enter to show help", "page reload src/App.tsx", "hmr update /src/App.tsx")

  private fun state(stopping: Boolean = false, failure: StopFailure? = null): LiveWorkState {
    var s = apply(LiveWorkState(), LiveSignal.TurnStarted(1, 0))
    s = apply(s, LiveSignal.Started(LiveEntry("bg-a", "a", LiveKind.COMMAND, LiveProvider.CLAUDE, owner, dev, dev, 0, identity = ProcIdentity(48211, Instant.EPOCH))))
    s = apply(s, LiveSignal.Started(LiveEntry("bg-b", "b", LiveKind.SUBAGENT, LiveProvider.CLAUDE, owner, agent, agent, 0)))
    s = apply(s, LiveSignal.TurnEnded(1, min))
    if (stopping || failure != null) s = apply(s, LiveSignal.StopAsked("bg-a", owner, StopAttempt(1, StopStep.ASKED), 2 * min))
    if (failure != null) s = apply(s, LiveSignal.StopFailed("bg-a", owner, 1, failure, 3 * min))
    return s
  }

  private class Calls {
    val stopped = ArrayList<String>()
    val shown = ArrayList<String>()
    val all = ArrayList<String>()
    val groups = mutableStateMapOf<LiveGroup, Boolean>()
    val open = mutableStateMapOf<String, Boolean>()
  }

  private fun act(c: Calls) = LiveActions(
    groupFolded = { c.groups[it] ?: (it != LiveGroup.Background) }, toggleGroup = { c.groups[it] = !(c.groups[it] ?: (it != LiveGroup.Background)) },
    itemOpen = { c.open[it] == true }, toggleItem = { c.open[it] = c.open[it] != true },
    showInChat = { c.shown += it.key }, stop = { c.stopped += it.key }, showAll = { c.all += it.key },
    output = { OutputView(devOut, 1204) },
    steps = { StepsView(listOf(StepView(false, "Read CHANGELOG.md", "1s"), StepView(false, "git tag --list 'v0.1.*'", "0.4s"), StepView(true, "Compare 0.1.6 and 0.1.7", "2m 10s")), 9) },
  )

  private fun androidx.compose.ui.test.ComposeUiTest.show(s: LiveWorkState, c: Calls, turnRuns: Boolean = false, width: Int = 440) {
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light)) {
        androidx.compose.foundation.layout.Box(Modifier.width(width.dp)) {
          LiveGroupsView(liveGroups(s, turnRuns, false, true, false, 14 * min + 2_000), act(c)) { androidx.compose.foundation.text.BasicText("Released 0.1.7.") }
        }
      }
    }
  }

  @Test
  fun `a group head folds by click, Enter and Space and says expanded or collapsed`() = runComposeUiTest {
    val c = Calls()
    show(state(), c)
    onNodeWithText("Background").performClick()
    waitForIdle()
    assertEquals(true, c.groups[LiveGroup.Background])
    onNodeWithText("Background").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "collapsed"))
    onNodeWithText("Background").requestFocus()
    onNodeWithText("Background").performKeyInput { pressKey(Key.Enter) }
    waitForIdle()
    assertEquals(false, c.groups[LiveGroup.Background])
    onNodeWithText("Background").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "expanded"))
    onNodeWithText("Background").performKeyInput { pressKey(Key.Spacebar) }
    waitForIdle()
    assertEquals(true, c.groups[LiveGroup.Background])
  }

  @Test
  fun `an item is one Tab stop - right opens, left shuts, Enter toggles`() = runComposeUiTest {
    val c = Calls()
    show(state(), c)
    onNodeWithTag("live-bg-a").requestFocus()
    onNodeWithTag("live-bg-a").assertIsFocused()
    onNodeWithTag("live-bg-a").performKeyInput { pressKey(Key.DirectionRight) }
    waitForIdle()
    assertEquals(true, c.open["bg-a"])
    onNodeWithTag("live-bg-a").performKeyInput { pressKey(Key.DirectionLeft) }
    waitForIdle()
    assertEquals(false, c.open["bg-a"])
    onNodeWithTag("live-bg-a").performKeyInput { pressKey(Key.Enter) }
    waitForIdle()
    assertEquals(true, c.open["bg-a"])
    onNodeWithTag("live-bg-a").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "expanded"))
  }

  @Test
  fun `at rest the end shows - with focus inside, the buttons show instead, named after the item`() = runComposeUiTest {
    val c = Calls()
    show(state(), c)
    onNodeWithTag("live-bg-a").assert(androidx.compose.ui.test.hasText("14m 02s"))
    onNodeWithTag("live-bg-a").requestFocus()
    waitForIdle()
    onNode(hasContentDescription("Show in chat: $dev")).assertExists()
    onNode(hasContentDescription("Stop: $dev")).assertExists()
  }

  @Test
  fun `Stop on a running item stops it, and Show in chat shows its call`() = runComposeUiTest {
    val c = Calls()
    show(state(), c)
    onNodeWithTag("live-bg-a").requestFocus()
    waitForIdle()
    onNode(hasContentDescription("Stop: $dev")).performClick()
    onNode(hasContentDescription("Show in chat: $dev")).performClick()
    waitForIdle()
    assertEquals(listOf("bg-a"), c.stopped)
    assertEquals(listOf("bg-a"), c.shown)
  }

  @Test
  fun `a disabled Stop keeps focus and shows Stop the turn first`() = runComposeUiTest {
    val c = Calls()
    show(state(), c, turnRuns = true)
    onNodeWithTag("live-bg-a").requestFocus()
    waitForIdle()
    val stop = onNode(hasContentDescription("Stop: $dev, Stop the turn first"))
    stop.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Disabled))
    stop.requestFocus()
    stop.assertIsFocused()
    onNodeWithText("Stop the turn first").assertExists()
    stop.performKeyInput { pressKey(Key.Enter) }
    waitForIdle()
    assertEquals(emptyList<String>(), c.stopped)
  }

  @Test
  fun `an open command fold shows the whole command, 6 lines with the last in ink, Last 6 of 1,204 lines and Show all`() = runComposeUiTest {
    val c = Calls()
    c.open["bg-a"] = true
    show(state(), c)
    onNodeWithText("Last 6 of 1,204 lines").assertExists()
    onNodeWithText("hmr update /src/App.tsx").assertExists()
    onNodeWithText("Show all").performClick()
    waitForIdle()
    assertEquals(listOf("bg-a"), c.all)
  }

  @Test
  fun `an open subagent fold shows its last 3 steps and Show in chat`() = runComposeUiTest {
    val c = Calls()
    c.open["bg-b"] = true
    show(state(), c)
    onNode(hasContentDescription("Compare 0.1.6 and 0.1.7", substring = true)).assertExists()
    onNodeWithText("Last 3 of 9 steps").assertExists()
    onNodeWithText("Show in chat").performClick()
    waitForIdle()
    assertEquals(listOf("bg-b"), c.shown)
  }

  @Test
  fun `the stop notices show under the item`() = runComposeUiTest {
    val c = Calls()
    show(state(failure = StopFailure.OUTLIVED), c)
    onNodeWithText("Could not stop it: the process (pid 48211) still runs. Stop tries again.").assertExists()
  }

  @Test
  fun `Enter on a button presses it once and does not fold the row`() = runComposeUiTest {
    val c = Calls()
    show(state(), c)
    onNodeWithTag("live-bg-a").requestFocus()
    waitForIdle()
    val jump = onNode(hasContentDescription("Show in chat: $dev"))
    jump.requestFocus()
    jump.performKeyInput { pressKey(Key.Enter) }
    waitForIdle()
    assertEquals(listOf("bg-a"), c.shown)
    assertEquals(null, c.open["bg-a"])
  }

  @Test
  fun `after the reply the steps fold to Reply · done, and the Background and Ended groups follow`() = runComposeUiTest {
    val c = Calls()
    show(state(), c)
    onNodeWithText("Reply").assertExists()
    onNodeWithText("· done").assertExists()
    onNodeWithText("· 2").assertExists()
    onNodeWithText("Released 0.1.7.").assertDoesNotExist()
  }

  @Test
  fun `an output that started again says so above its count`() = runComposeUiTest {
    val c = Calls()
    val restarted = LiveActions(itemOpen = { true }, output = { OutputView(devOut, 2, restarted = true) })
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light)) {
        androidx.compose.foundation.layout.Box(Modifier.width(440.dp)) { LiveGroupsView(liveGroups(state(), false, false, true, false, 14 * min), restarted) {} }
      }
    }
    onNodeWithText("Output restarted", substring = true).assertExists()
  }

  @Test
  fun `a stop notice is a polite live region`() = runComposeUiTest {
    val c = Calls()
    show(state(failure = StopFailure.OUTLIVED), c)
    onNodeWithText("Could not stop it", substring = true).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
  }

  @Test
  fun `a step under a second says tenths`() {
    assertEquals("0.4s", stepDuration(400))
    assertEquals("1s", stepDuration(1_000))
  }

  @Test
  fun `a background command and a subagent turn, and hold still under the pointer and with the focus`() = runComposeUiTest {
    val rig = MotionRig()
    val c = Calls()
    motionSurface(rig) {
      androidx.compose.foundation.layout.Box(Modifier.width(440.dp)) { LiveGroupsView(liveGroups(state(), false, false, true, false, 14 * min), act(c)) {} }
    }
    passMs(rig, 400)
    motionFrames()
    assertEquals(2, rig.motion.subscribers, "the command's ring and the subagent's dashed circle")
    onNodeWithTag("live-bg-a").performMouseInput { moveTo(center) }
    motionFrames()
    assertEquals(1, rig.motion.subscribers, "only the row under the pointer holds still")
    onNodeWithTag("live-bg-b").requestFocus()
    motionFrames()
    assertEquals(0, rig.motion.subscribers)
  }

  @Test
  fun `the running step of a subagent's fold turns, its ended steps do not, and a folded one lets go`() = runComposeUiTest {
    val rig = MotionRig()
    val c = Calls()
    motionSurface(rig) {
      androidx.compose.foundation.layout.Box(Modifier.width(440.dp)) { LiveGroupsView(liveGroups(state(), false, false, true, false, 14 * min), act(c)) {} }
    }
    c.open["bg-b"] = true
    motionFrames()
    passMs(rig, 400)
    motionFrames()
    assertEquals(3, rig.motion.subscribers)
    c.open["bg-b"] = false
    motionFrames()
    assertEquals(2, rig.motion.subscribers)
    c.groups[LiveGroup.Background] = true
    motionFrames()
    assertEquals(0, rig.motion.subscribers)
    org.junit.jupiter.api.Assertions.assertFalse(rig.motion.running)
  }

  @Test
  fun `a step of a subagent runs by the one rule - open, not refused, and not while it waits for the user`() {
    fun step(key: String, status: j3.agents.ToolStatus = j3.agents.ToolStatus.PENDING, ended: Long? = null) =
      j3.threads.TranscriptItem.ToolCall(key, "Step $key", "execute", status, parent = "agent", startedAt = 0, endedAt = ended)
    val ask = j3.threads.TranscriptItem.Permission("p", "b", "?", emptyList())
    val steps = subagentSteps(listOf(step("a", j3.agents.ToolStatus.DONE, 500), step("b"), ask, step("c")), setOf("agent"), 1_000).getValue("agent").steps
    assertEquals(listOf(false to false, false to true, true to false), steps.map { it.live to it.asks })
  }

  @Test
  fun `a step says whether it runs or needs the user`() = runComposeUiTest {
    val c = Calls().apply { open["bg-b"] = true }
    val steps = listOf(StepView(false, "Read a", "1s"), StepView(false, "Push", "2s", asks = true), StepView(true, "Compare", "3s"))
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light)) {
        LiveGroupsView(liveGroups(state(), false, false, true, false, 14 * min), LiveActions(itemOpen = { c.open[it] == true }, steps = { StepsView(steps, 3) })) {}
      }
    }
    for (said in listOf("Read a, 1s", "Push, 2s, needs you", "Compare, 3s, Running")) onNode(hasContentDescription(said)).assertExists()
    // Once: the words that a step draws are not said again.
    for (drawn in listOf("Push", "2s")) onNode(androidx.compose.ui.test.hasText(drawn), useUnmergedTree = true).assertDoesNotExist()
  }
}
