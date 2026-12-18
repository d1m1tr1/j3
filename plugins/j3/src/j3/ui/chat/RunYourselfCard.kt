package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import j3.threads.RunYourself
import j3.threads.TranscriptItem
import j3.threads.exitWords
import j3.threads.runState
import j3.ui.kit.ButtonKind
import j3.ui.kit.Kit
import j3.ui.kit.KitButton
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import org.jetbrains.jewel.ui.component.Text

/** How a card "Run this yourself" reaches the terminals of its thread. Both run on any thread. */
class RunTerminal(
  /**
   * Runs [command] in a new terminal of the thread, in [folder], where it is seen. [started] gets null once the
   * terminal is there, or why none was started. [ended] gets the exit code, null when it is not known, and what
   * the terminal holds then.
   * [stopping] is called when the terminal is closed while the process is not known to be gone: [ended] comes when it is.
   */
  val run: (threadId: String, key: String, command: String, folder: String, started: (String?) -> Unit, stopping: () -> Unit, ended: (Int?, String) -> Unit) -> Unit,
  /** Brings the terminal of the card forward. */
  val show: (threadId: String, key: String) -> Unit,
)

/** What the user does with a card. */
class RunYourselfActions(val run: () -> Unit = {}, val copy: () -> Unit = {}, val dismiss: () -> Unit = {}, val send: () -> Unit = {}, val showTerminal: () -> Unit = {})

const val RUN_TITLE = "Run this yourself?"
const val RUN_STOPPING = "Stopping…"
const val RUN_HINT = "Nothing runs until you press"
const val SEND_HINT = "Sends the exit code and these last lines as your next message"

/** What the head of a card says after its first words: `· 0:04`, or `· exit 0` and `· 0:07`. */
fun runTime(seconds: Long?): String? = seconds?.let { "· ${clock(it)}" }

/** Whether `Run again` is offered: the command ended, and not well. */
fun runAgainOffered(state: RunYourself): Boolean = state is RunYourself.Ended && state.exit != 0

/** Whether the buttons of a card stand in its head row, as the board draws a run that failed: there the head is all there is to say before them. */
fun runButtonsInHead(state: RunYourself): Boolean = runAgainOffered(state)

/** The one line that is left of a card whose result was sent: `Result sent · exit 0 · ` and the command. */
fun sentLine(exit: Int?): String = "Result sent · ${exitWords(exit)} · "

@Composable
private fun CardButton(text: String, main: Boolean = false, onClick: () -> Unit) {
  KitButton(text, onClick, kind = if (main) ButtonKind.Primary else ButtonKind.Default)
}

/** Move a button to the next line before it takes space from an earlier action or its label. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatCardActions(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
  FlowRow(
    modifier, horizontalArrangement = Arrangement.spacedBy(S.s2), verticalArrangement = Arrangement.spacedBy(S.s1_5),
    itemVerticalAlignment = Alignment.CenterVertically,
  ) { content() }
}

@Composable
private fun Code(text: String, ink: Color, lines: Int = Int.MAX_VALUE) {
  Text(text, color = ink, style = Kit.type.code, maxLines = lines, overflow = TextOverflow.Ellipsis,
       modifier = Modifier.fillMaxWidth().background(Kit.colors.surfaceFrame, RoundedCornerShape(KitRadius.dp.card)).padding(horizontal = S.s2, vertical = S.s1_5))
}

/**
 * The card "Run this yourself" as its board draws it: offered, with the command, its folder and one line of why;
 * running in a terminal of the thread; ended, with the exit code and the last lines, which go to the agent only
 * with `Send result`; and one dim line once the result was sent. A card that was dismissed draws nothing.
 * [nowMs] is the time, for the clock of a run. [folderShown] is the folder as it is said.
 */
@Composable
fun RunYourselfCard(item: TranscriptItem.RunYourself, nowMs: Long, folderShown: String, actions: RunYourselfActions) {
  val state = runState(item)
  val words = Kit.colors.ink
  val dim = Kit.colors.inkMuted
  val quiet = Kit.colors.inkMuted
  val shape = RoundedCornerShape(KitRadius.dp.card)
  if (state == RunYourself.Dismissed) return
  if (state == RunYourself.Sent) {
    Text(buildAnnotatedString {
      append(sentLine(item.exit))
      withStyle(Kit.type.code.toSpanStyle()) { append(item.command.lineSequence().first()) }
    }, color = dim, style = Kit.type.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
    return
  }
  val line = if (state is RunYourself.Offered) Kit.colors.warning else Kit.colors.border
  DisableSelection {
    Column(Modifier.fillMaxWidth().border(KitSpace.stroke, line, shape).padding(horizontal = S.s4, vertical = S.s3), verticalArrangement = Arrangement.spacedBy(S.s1_5)) {
      when (state) {
        is RunYourself.Offered -> {
          ChatCardActions {
            val yours = Kit.colors.warning
            Text("Yours", color = yours, style = Kit.type.badge, maxLines = 1, modifier = Modifier.border(KitSpace.stroke, yours, RoundedCornerShape(KitRadius.dp.control)).padding(horizontal = S.s1_5))
            Text(RUN_TITLE, style = Kit.type.bodyStrong, maxLines = 1)
          }
          if (item.why.isNotBlank()) Text(item.why, style = Kit.type.body, color = Kit.colors.ink)
          Code(item.command, words)
          Text(buildAnnotatedString {
            append("in ")
            withStyle(Kit.type.code.toSpanStyle()) { append(folderShown) }
          }, color = dim, style = Kit.type.secondary, maxLines = 1, overflow = TextOverflow.StartEllipsis)
          ChatCardActions {
            CardButton("Run in terminal", main = true, onClick = actions.run)
            CardButton("Copy", onClick = actions.copy)
            CardButton("Dismiss", onClick = actions.dismiss)
            Text(RUN_HINT, color = quiet, style = Kit.type.secondary)
          }
        }
        is RunYourself.Running -> {
          ChatCardActions {
            Text(buildAnnotatedString {
              withStyle(SpanStyle(fontWeight = Kit.type.bodyStrong.fontWeight)) { append("Running in terminal") }
              withStyle(SpanStyle(color = dim)) { append(" " + runTime(((nowMs - state.since) / 1000).coerceAtLeast(0)).orEmpty()) }
            }, style = Kit.type.body)
            Text("Show terminal", color = Kit.colors.link, style = Kit.type.body, maxLines = 1, softWrap = false, modifier = Modifier.clickable(onClick = actions.showTerminal))
          }
          Code(item.command, words)
        }
        is RunYourself.Stopping -> {
          // The terminal was closed and the process is not known to be gone: nothing to press until it is.
          Text(RUN_STOPPING, style = Kit.type.bodyStrong, maxLines = 1)
          Code(item.command, words)
        }
        is RunYourself.Ended -> {
          ChatCardActions {
            val exitInk = if (state.exit == 0) Kit.colors.success else if (state.exit == null) dim else Kit.colors.danger
            Text(buildAnnotatedString {
              withStyle(SpanStyle(fontWeight = Kit.type.bodyStrong.fontWeight)) { append("Ended") }
              withStyle(SpanStyle(color = exitInk)) { append(" · ${exitWords(state.exit)}") }
              runTime(item.seconds)?.let { withStyle(SpanStyle(color = dim)) { append(" $it") } }
            }, style = Kit.type.body)
            if (runButtonsInHead(state)) {
              // A run that failed: its buttons in the head, as the board draws it.
              CardButton("Send result", main = true, onClick = actions.send)
              CardButton("Run again", onClick = actions.run)
              CardButton("Dismiss", onClick = actions.dismiss)
            }
            else Text("Show terminal", color = Kit.colors.link, style = Kit.type.body, maxLines = 1, softWrap = false, modifier = Modifier.clickable(onClick = actions.showTerminal))
          }
          if (state.tail.isNotEmpty()) Code(state.tail, Kit.colors.ink)
          if (!runButtonsInHead(state)) ChatCardActions {
            CardButton("Send result", main = true, onClick = actions.send)
            CardButton("Dismiss", onClick = actions.dismiss)
            Text(SEND_HINT, color = quiet, style = Kit.type.secondary)
          }
        }
        else -> {}
      }
    }
  }
}
