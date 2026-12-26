package j3.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import j3.threads.TranscriptItem
import j3.ui.kit.Kit
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import kotlinx.coroutines.delay

/** What is open in the conversation, by the key of its item. */
internal val LocalFolds = androidx.compose.runtime.staticCompositionLocalOf<MutableMap<String, Boolean>?> { null }

/** Shows the folder before and after a stay in the terminal; null where that cannot be shown. */
internal val LocalShowVisit = androidx.compose.runtime.staticCompositionLocalOf<((TranscriptItem.Visit) -> Unit)?> { null }

/** The terminal mark of the board, on its grid of 16. */
private const val TERMINAL_MARK = "M3.5 3h9a1.5 1.5 0 0 1 1.5 1.5v7a1.5 1.5 0 0 1-1.5 1.5h-9a1.5 1.5 0 0 1-1.5-1.5v-7a1.5 1.5 0 0 1 1.5-1.5zM5 6.5l2 1.5-2 1.5M8.5 10h2.5"

@Composable
private fun TerminalMark(side: Int) {
  val path = remember { PathParser().parsePathString(TERMINAL_MARK).toPath() }
  val ink = Kit.colors.inkMuted
  Canvas(Modifier.size(side.dp)) {
    scale(size.width / 16f, Offset.Zero) { drawPath(path, ink, style = Stroke(1.2f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
  }
}

/** The line over the box while the thread is in the terminal, and when it could not go or come back (board `ContinueInTerminal`, C2 and C4). */
@Composable
internal fun VisitStrip(state: VisitStripState, now: () -> Long = System::currentTimeMillis, onLink: (VisitLinkWord) -> Unit) {
  var at by remember(state.since) { mutableLongStateOf(now()) }
  if (state.since != null) LaunchedEffect(state.since) {
    while (true) {
      at = now()
      // To the next whole minute: the words change then, and at no other time.
      delay(60_000 - (at - state.since).coerceAtLeast(0) % 60_000)
    }
  }
  BoxStrip(
    mark = { if (state.warns) StripWarnDot() else TerminalMark(Kit.size.icon) }, text = state.textAt(at), textTip = state.tip,
    links = state.links.map { link -> StripLinkOf(link.words) { onLink(link) } },
  )
}

/** What stands in the place of the box while it takes no words. What was in the box is there again after. */
@Composable
internal fun ShutBox() {
  val line = Kit.colors.border
  val radius = KitRadius.dp.card
  BasicText(
    visitWord("box.shut"),
    Modifier.fillMaxWidth().drawBehind {
      val stroke = KitSpace.stroke.toPx()
      drawRoundRect(line, Offset(stroke / 2, stroke / 2), Size(size.width - stroke, size.height - stroke), CornerRadius(radius.toPx()), style = Stroke(stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3 * stroke, 3 * stroke))))
    }.padding(horizontal = S.s4, vertical = S.s3),
    style = Kit.type.chat.copy(color = Kit.colors.inkMuted),
  )
}

/** The line of a stay in the terminal in the conversation, which opens what was said there. */
@Composable
internal fun VisitLineRow(
  visit: TranscriptItem.Visit, onChanges: ((TranscriptItem.Visit) -> Unit)?, said: @Composable (String) -> Unit = { MarkdownMessage(it, card = false) },
) {
  // Kept with the other folds of the conversation, so that a search can open it.
  val folds = LocalFolds.current ?: remember { mutableStateMapOf() }
  val open = folds[visit.key] == true
  VisitLineView(visit, open, { folds[visit.key] = !open }, onChanges, said)
}

/** How wide the bar beside the messages of the terminal is (board `ContinueInTerminal`, C3). */
private const val BAR = 2

/** The line (board `ContinueInTerminal`, C3 B), and with [open] what was said there, drawn as the conversation is and set in behind a bar. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VisitLineView(
  visit: TranscriptItem.Visit, open: Boolean, onToggle: () -> Unit, onChanges: ((TranscriptItem.Visit) -> Unit)?,
  /** Draws a message of the agent. */
  said: @Composable (String) -> Unit,
) {
  val style = Kit.type.secondary
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(S.s3)) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s2), itemVerticalAlignment = Alignment.CenterVertically) {
      Row(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
        TerminalMark(LINE_MARK)
        BasicText(visitLine(visit), style = style.copy(color = Kit.colors.inkMuted))
      }
      DisableSelection {
        if (onChanges != null && showsChanges(visit)) {
          BasicText(visitWord("line.changes"), Modifier.clickable(role = Role.Button) { onChanges(visit) }, style = style.copy(color = Kit.colors.link), maxLines = 1, softWrap = false)
        }
        if (visit.messages.isNotEmpty()) {
          val said = visitWord(if (open) "line.open" else "line.closed")
          BasicText(
            visitWord(if (open) "line.hide" else "line.show", visit.messages.size), Modifier.semantics { stateDescription = said }.clickable(role = Role.Button, onClick = onToggle),
            style = style.copy(color = Kit.colors.link), maxLines = 1, softWrap = false,
          )
        }
      }
    }
    if (open && visit.messages.isNotEmpty()) {
      val bar = Kit.colors.borderStrong
      BoxWithConstraints(Modifier.fillMaxWidth().drawBehind { drawRect(bar, size = Size(BAR.dp.toPx(), size.height)) }.padding(start = BAR.dp + S.s4)) {
        val bubble = bubbleMaxWidth(maxWidth.value.toInt())
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(S.s3)) {
          for (message in visit.messages) {
            if (message.user) Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) { UserBubble(message.text, bubble, Color.Transparent) }
            else said(message.text)
          }
        }
      }
    }
  }
}

private const val LINE_MARK = 12
