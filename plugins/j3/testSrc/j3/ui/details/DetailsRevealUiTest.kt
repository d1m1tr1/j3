package j3.ui.details

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import j3.sessions.LiveEntry
import j3.sessions.LiveKind
import j3.sessions.LiveProvider
import j3.sessions.LiveSignal
import j3.sessions.LiveState
import j3.sessions.LiveWorkState
import j3.sessions.Owner
import j3.sessions.apply
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.kitValues
import j3.ui.windows.RevealRequests
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/** Running now's Details opens the Background group of Details (#79 Call 14, Ruling 7). */
@OptIn(ExperimentalTestApi::class)
class DetailsRevealUiTest {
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

  private fun state(vararg keys: String): LiveWorkState {
    var s = apply(LiveWorkState(), LiveSignal.TurnStarted(1, 0))
    for (k in keys) s = apply(s, LiveSignal.Started(LiveEntry(k, k, LiveKind.COMMAND, LiveProvider.CLAUDE, owner, "sleep $k", "sleep $k", 0)))
    return apply(s, LiveSignal.TurnEnded(1, 60_000))
  }

  @Test
  fun `the request is taken once, also after a thread switch, by the window that shows its thread`() {
    val requests = RevealRequests()
    val asked = requests.ask("A", at = 0)
    // Another thread is shown: the request waits.
    assertNull(requests.take("B", 100))
    assertNull(requests.take(null, 100))
    assertEquals(asked, requests.take("A", 200))
    // Taken once.
    assertNull(requests.take("A", 300))
    // The newest request wins.
    requests.ask("A", at = 1_000)
    val newer = requests.ask("B", at = 1_000)
    assertNull(requests.take("A", 1_100))
    assertEquals(newer, requests.take("B", 1_100))
  }

  @Test
  fun `a request that the window could not take soon is let go, and reveals nothing later`() {
    val requests = RevealRequests()
    requests.ask("A", at = 0)
    // The user went to B: the request waits, then goes.
    assertNull(requests.take("B", 1_000))
    assertNull(requests.take("A", j3.ui.windows.REVEAL_WAIT_MS + 1))
    assertNull(requests.pending.value)
  }

  @Test
  fun `while a turn runs, a group opened onto keeps its head and says that nothing runs`() {
    val ended = apply(apply(state("bg-a"), LiveSignal.TurnStarted(2, 70_000)), LiveSignal.RecordEnded("bg-a", owner, LiveState.ENDED, 0, 90_000))
    val g = liveGroups(ended, true, false, true, true, 120_000)
    assertEquals(emptyList<LiveItem>(), g.background)
    assertEquals(true, g.emptyLine)
  }

  private fun androidx.compose.ui.test.ComposeUiTest.reveal(s: LiveWorkState, openedOnto: Boolean) {
    setContent {
      val focus = remember { FocusRequester() }
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light)) {
        androidx.compose.foundation.layout.Box(Modifier.width(440.dp)) {
          LiveGroupsView(liveGroups(s, false, false, true, openedOnto, 120_000), LiveActions(focusFirst = focus)) {}
        }
      }
      LaunchedEffect(Unit) {
        androidx.compose.runtime.withFrameNanos {}
        focus.requestFocus()
      }
    }
    waitForIdle()
  }

  @Test
  fun `Details focuses the first item of the Background group`() = runComposeUiTest {
    reveal(state("bg-a", "bg-b"), openedOnto = true)
    onNodeWithTag("live-bg-a").assertIsFocused()
  }

  @Test
  fun `a target that ended meanwhile moves the focus to the group head`() = runComposeUiTest {
    val ended = state("bg-a").let { apply(it, LiveSignal.RecordEnded("bg-a", owner, LiveState.ENDED, 0, 90_000)) }
    reveal(ended, openedOnto = true)
    onNodeWithText("Background").assertIsFocused()
    onNodeWithText(LIVE_EMPTY_LINE).assertExists()
  }
}
