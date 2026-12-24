package j3.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import j3.talk.ThreadWait
import j3.talk.WaitOutcome
import j3.talk.waitEndWords
import j3.talk.waitWord
import j3.ui.kit.Kit
import j3.ui.kit.KitRing
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.RING_STEP
import j3.ui.kit.RingKind
import j3.ui.kit.kitFocusRing
import j3.ui.kit.kitRowBehaviour
import j3.ui.kit.rememberRowShown
import j3.ui.kit.shown
import kotlinx.coroutines.delay

/*
 * What a thread waits for on GitHub, in the chat (#92; board FluentTools, F3): a line for each wait that goes on, and one for each that ended.
 */

/** How often the time of a line is made anew. */
private const val TICK_MS = 5_000L

/** The size of the dot of a line. */
private const val DOT = 8

/** The room of a mark, whatever it is. */
private const val MARK = 16

private val CHECK_ICON = listOf("M3.5 8.5l3 3 6-7")
private val CROSS_ICON = listOf("M4 4l8 8M12 4l-8 8")

/** The lines of the [waits] that go on. */
@Composable
internal fun WaitLines(waits: List<ThreadWait>, onStop: (id: String) -> Unit) {
  val now by produceState(System.currentTimeMillis(), waits) {
    while (true) {
      value = System.currentTimeMillis()
      delay(TICK_MS)
    }
  }
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(S.s2)) {
    for (row in WaitsPanelState.from(waits, now).rows) androidx.compose.runtime.key(row.id) { WaitLiveLine(row, onStop) }
  }
}

/** One wait that goes on. */
@Composable
internal fun WaitLiveLine(row: WaitRowState, onStop: (id: String) -> Unit) = WaitLine(
  mark = { if (row.offline) Dot(Kit.colors.warning) else KitRing(RingKind.Live, Kit.colors.inkMuted, RING_STEP, turning = true, identity = row.id) },
  words = row.label, said = false, url = row.url, stop = { onStop(row.id) },
)

/** The end of a wait. It is read out once. */
@Composable
internal fun WaitEndLine(wait: ThreadWait) = WaitLine(
  mark = {
    when (wait.outcome) {
      WaitOutcome.PASSED -> LineIcon(CHECK_ICON, Kit.colors.success)
      WaitOutcome.FAILED -> LineIcon(CROSS_ICON, Kit.colors.danger)
      else -> Dot(Kit.colors.inkMuted)
    }
  },
  words = waitEndWords(wait), said = true, url = githubLink(wait.url).takeIf { wait.outcome != WaitOutcome.STOPPED }, stop = null,
)

@Composable
private fun Dot(ink: androidx.compose.ui.graphics.Color) = androidx.compose.foundation.Canvas(Modifier.size(DOT.dp)) { drawCircle(ink) }

/** What stands before the line of something that ended on GitHub. */
internal enum class GitHubMark { GOOD, BAD, WARN, QUIET }

/** The line of a change on GitHub that ended (F5): it is read out once. [link] is pressed with [onLink]. */
@Composable
internal fun GitHubLine(mark: GitHubMark, words: String, link: String?, onLink: () -> Unit) = MarkedLine(
  { when (mark) { GitHubMark.GOOD -> LineIcon(CHECK_ICON, Kit.colors.success); GitHubMark.BAD -> LineIcon(CROSS_ICON, Kit.colors.danger); GitHubMark.WARN -> Dot(Kit.colors.warning); GitHubMark.QUIET -> Dot(Kit.colors.inkMuted) } },
  words, said = true, listOfNotNull(link?.let { it to onLink }),
)

@Composable
private fun WaitLine(mark: @Composable () -> Unit, words: String, said: Boolean, url: String?, stop: (() -> Unit)?) = MarkedLine(
  mark, words, said, listOfNotNull(url?.let { page -> waitWord("link.open") to { com.intellij.ide.BrowserUtil.browse(page) } }, stop?.let { waitWord("link.stop") to it }),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MarkedLine(mark: @Composable () -> Unit, words: String, said: Boolean, links: List<Pair<String, () -> Unit>>) {
  Row(horizontalArrangement = Arrangement.spacedBy(S.s2)) {
    // Beside the first line of the words.
    Box(Modifier.size(MARK.dp, Kit.type.body.lineHeight.value.dp), contentAlignment = Alignment.Center) { mark() }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalArrangement = Arrangement.spacedBy(S.s0_5)) {
      BasicText(words, if (said) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier, style = Kit.type.body.copy(color = Kit.colors.inkMuted))
      for ((text, press) in links) DisableSelection { WordLink(text, press) }
    }
  }
}

/** A link that is a word: a Tab stop, and Enter and Space press it. */
@Composable
internal fun WordLink(text: String, onClick: () -> Unit) {
  val state = rememberRowShown()
  BasicText(
    text, Modifier.kitFocusRing(state.shown().ring, androidx.compose.foundation.shape.RoundedCornerShape(j3.ui.kit.KitRadius.dp.control)).kitRowBehaviour(state, text, null, onClick),
    style = Kit.type.body.copy(color = Kit.colors.link), maxLines = 1, softWrap = false,
  )
}
