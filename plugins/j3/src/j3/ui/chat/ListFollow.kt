package j3.ui.chat

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Whether the conversation in [list] follows its end. Only a scroll of the user changes it, never one of j3's own. On the UI thread. */
internal class ListFollow(private val list: LazyListState) {
  var on: Boolean by mutableStateOf(true)
    private set

  /** For the modifier of the list: after each scroll of the user, and after a fling, [on] is whether the end is in sight. */
  val scrolls: NestedScrollConnection = object : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
      // A scroll to the side, of a wide table or of code, is not one of the conversation.
      if (source == NestedScrollSource.UserInput && (consumed.y != 0f || available.y != 0f)) look()
      return Offset.Zero
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
      if (consumed.y != 0f || available.y != 0f) look()
      return Velocity.Zero
    }
  }

  private fun look() {
    on = !list.canScrollForward
  }

  /** Another place is shown (a match, a step): the conversation stays there. */
  fun leave() {
    on = false
  }

  /** Follows from now on and goes to the end. [last] is the index of the last block; below 0: nothing to show yet, and it follows. */
  suspend fun toEnd(last: Int) {
    // A wheel that still turns was before the press: it would refuse the way to the end.
    list.scroll(MutatePriority.PreventUserInput) {}
    on = true
    if (last >= 0) list.scrollToItem(last, Int.MAX_VALUE / 2)
  }
}

/**
 * Keeps the end of the conversation in sight when [list] gets less room: the queue over the box grows, or a question comes. Nothing new came
 * then, so nothing else would scroll. Only while it follows: a user who scrolled up stays where they read. [last] is the index of the last block.
 */
@Composable
internal fun KeepsEnd(list: LazyListState, follow: ListFollow, last: () -> Int) {
  LaunchedEffect(list, follow) {
    var before = 0
    var way: Job? = null
    snapshotFlow { list.layoutInfo.viewportSize.height }.collect { height ->
      val lower = height < before
      before = height
      if (!lower) return@collect
      way?.cancel()
      // On its own: a wheel that still turns refuses it, and that must not end the look at the height.
      way = launch {
        while (follow.on && last() >= 0) {
          try {
            list.scrollToItem(last(), Int.MAX_VALUE / 2)
            break
          }
          catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            snapshotFlow { list.isScrollInProgress }.first { !it }
          }
        }
      }
    }
  }
}

/**
 * The user sent something from the box, for the time number [sends]: the conversation goes to its end and follows it.
 * [last] is asked at that moment for the index of the last block, and [drop] forgets what was asked to be shown.
 */
@Composable
internal fun SentShowsEnd(sends: Int, follow: ListFollow, last: () -> Int, drop: () -> Unit) {
  LaunchedEffect(sends) {
    if (sends == 0) return@LaunchedEffect
    drop()
    follow.toEnd(last())
  }
}
