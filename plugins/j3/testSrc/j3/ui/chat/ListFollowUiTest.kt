package j3.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import j3.ui.kit.glideToItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.util.concurrent.ConcurrentHashMap

/** Whether the conversation follows its end, with the real wheel over a list that grows as a reply does (#95). */
@OptIn(ExperimentalTestApi::class)
class ListFollowUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      ImageBitmap(1, 1)
    }
  }

  private val state = LazyListState()
  private val follow = ListFollow(state)
  private var rows by mutableIntStateOf(60)
  private var height by mutableIntStateOf(200)
  private lateinit var scope: CoroutineScope

  private fun list(first: Int = 60, test: ComposeUiTest.() -> Unit) = runComposeUiTest(effectContext = StandardTestDispatcher()) {
    rows = first
    setContent {
      scope = rememberCoroutineScope()
      LaunchedEffect(rows) { if (follow.on && rows > 0) state.scrollToItem(rows - 1, Int.MAX_VALUE / 2) }
      KeepsEnd(state, follow) { rows - 1 }
      LazyColumn(Modifier.size(200.dp, height.dp).testTag("list").nestedScroll(follow.scrolls), state = state) {
        items(rows) { Box(Modifier.fillMaxWidth().height(30.dp)) }
      }
    }
    waitForIdle()
    test()
  }

  private fun ComposeUiTest.wheel(by: Float) {
    onNodeWithTag("list").performMouseInput { moveTo(center); scroll(by) }
    waitForIdle()
  }

  private fun ComposeUiTest.does(what: suspend () -> Unit) {
    runOnIdle { scope.launch { what() } }
    waitForIdle()
  }

  private fun ComposeUiTest.more(by: Int = 1) {
    runOnIdle { rows += by }
    waitForIdle()
  }

  private fun ComposeUiTest.atEnd(): Boolean = runOnIdle { !state.canScrollForward && state.layoutInfo.visibleItemsInfo.last().index == rows - 1 }

  @Test
  fun `scrolled up, toEnd shows the last row and follows the rows that come after`() = list {
    assertTrue(atEnd(), "a conversation opens at its end")
    wheel(-20f)
    assertFalse(atEnd())
    does { follow.toEnd(rows - 1) }
    assertTrue(atEnd())
    more()
    more(4)
    assertTrue(atEnd())
  }

  @Test
  fun `a row that comes while toEnd scrolls does not end the following`() = list {
    wheel(-20f)
    does {
      val last = rows - 1
      rows += 3
      follow.toEnd(last)
    }
    assertTrue(atEnd())
    more()
    assertTrue(atEnd())
  }

  /**
   * Compose ends a wheel turn by a real time limit, on a thread of its own. A dispatcher that goes on where it is woken lets the wheel
   * live there, and the next turn is measured on two threads: "performMeasureAndLayout called during measure layout".
   * The app's own dispatcher always goes to the UI thread.
   */
  @Test
  fun `the wheel ends on a thread of the test`() = list {
    val elsewhere = ConcurrentHashMap.newKeySet<String>()
    val own = setOf(Thread.currentThread(), runOnUiThread { Thread.currentThread() })
    val writes = Snapshot.registerGlobalWriteObserver { if (Thread.currentThread() !in own) elsewhere += Thread.currentThread().name }
    try {
      wheel(-3f)
      waitUntil(timeoutMillis = 10_000) { !state.isScrollInProgress }
    }
    finally {
      writes.dispose()
    }
    assertEquals(emptySet<String>(), elsewhere)
  }

  @Test
  fun `the wheel up ends it, the wheel back to the end begins it again`() = list {
    wheel(-3f)
    assertFalse(runOnIdle { follow.on })
    val before = runOnIdle { state.firstVisibleItemIndex }
    more(5)
    assertEquals(before, runOnIdle { state.firstVisibleItemIndex })
    repeat(4) { wheel(100f) }
    assertTrue(runOnIdle { follow.on })
    more(5)
    assertTrue(atEnd())
  }

  @Test
  fun `a wheel that still turns when the message leaves does not hold the end back`() = list {
    mainClock.autoAdvance = false
    onNodeWithTag("list").performMouseInput { moveTo(center); scroll(-10f) }
    mainClock.advanceTimeByFrame()
    mainClock.advanceTimeByFrame()
    runOnUiThread { scope.launch { follow.toEnd(rows - 1) } }
    mainClock.advanceTimeBy(1_000)
    mainClock.autoAdvance = true
    waitForIdle()
    assertTrue(atEnd())
    more()
    assertTrue(atEnd())
  }

  @Test
  fun `a glide to a row of j3's own changes nothing by itself, leave stays there when rows come`() = list {
    does { state.glideToItem(10) { true } }
    assertTrue(runOnIdle { follow.on }, "only the user's own scrolling ends the following")
    more()
    assertTrue(atEnd())
    runOnIdle { follow.leave() }
    does { state.glideToItem(10) { true } }
    more(5)
    assertEquals(10, runOnIdle { state.firstVisibleItemIndex })
  }

  @Test
  fun `toEnd with nothing to show follows the first row`() = list(first = 0) {
    runOnIdle { follow.leave() }
    does { follow.toEnd(-1) }
    more(40)
    assertTrue(atEnd())
  }

  @Test
  fun `a list that gets lower keeps its end in sight while it follows, and does not move for a user who scrolled up`() = list {
    // The queue over the box grows, or a question comes: the conversation has less room and no new row.
    for (each in listOf(120, 60, 180, 90)) {
      runOnIdle { height = each }
      waitForIdle()
      assertTrue(atEnd(), "$each")
    }
    runOnIdle { height = 200 }
    waitForIdle()
    wheel(-3f)
    val before = runOnIdle { state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset }
    runOnIdle { height = 100 }
    waitForIdle()
    assertEquals(before, runOnIdle { state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset })
    assertFalse(atEnd())
  }

  @Test
  fun `a wheel that still turns does not end the keeping of the end`() = list {
    // The user holds the list for a moment while the room gets less, and follows all the same.
    val holds = kotlinx.coroutines.CompletableDeferred<Unit>()
    runOnIdle { scope.launch { state.scroll(androidx.compose.foundation.MutatePriority.UserInput) { holds.await() } } }
    waitForIdle()
    runOnIdle { height = 120 }
    waitForIdle()
    holds.complete(Unit)
    waitForIdle()
    assertTrue(atEnd(), "after the wheel")
    runOnIdle { height = 60 }
    waitForIdle()
    assertTrue(atEnd(), "and the next time")
  }
}
