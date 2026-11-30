package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import j3.threads.RunYourself
import j3.threads.TranscriptItem
import j3.threads.exitWords
import j3.threads.runState
import j3.ui.J3Palette
import j3.ui.Shade
import j3.ui.shadeColor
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

/** The ground of a command and of its output, as the board `RunYourself` draws it. */
private val CODE_GROUND = Shade(0xF2F3F5, 0x17181A)
private val YOURS = Shade(0x9A6700, 0xE0A84A)
private val CARD_ASK_LINE = Shade(0xE0C46C, 0x6B5A2E)
private val FAILED = Shade(0xC62828, 0xE06C6C)

@Composable
private fun CardButton(text: String, main: Boolean = false, onClick: () -> Unit) {
  val shape = RoundedCornerShape(6.dp)
  val look = if (main) Modifier.background(shadeColor(J3Palette.accent), shape) else Modifier.border(1.dp, shadeColor(J3Palette.strongLine), shape)
  Text(text, color = if (main) shadeColor(J3Palette.onAccent) else shadeColor(J3Palette.text), maxLines = 1, softWrap = false,
       modifier = Modifier.clip(shape).then(look).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 10.dp, vertical = 2.dp))
}

@Composable
private fun Code(text: String, ink: Color, lines: Int = Int.MAX_VALUE) {
  Text(text, color = ink, fontFamily = FontFamily.Monospace, fontSize = 12.sp, maxLines = lines, overflow = TextOverflow.Ellipsis,
       modifier = Modifier.fillMaxWidth().background(shadeColor(CODE_GROUND), RoundedCornerShape(6.dp)).padding(horizontal = 10.dp, vertical = 6.dp))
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
  val words = shadeColor(J3Palette.text)
  val dim = shadeColor(J3Palette.dim)
  val quiet = shadeColor(J3Palette.quiet)
  val shape = RoundedCornerShape(8.dp)
  if (state == RunYourself.Dismissed) return
  if (state == RunYourself.Sent) {
    Text(buildAnnotatedString {
      append(sentLine(item.exit))
      withStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp)) { append(item.command.lineSequence().first()) }
    }, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
    return
  }
  val line = if (state is RunYourself.Offered) shadeColor(CARD_ASK_LINE) else shadeColor(J3Palette.line)
  DisableSelection {
    Column(Modifier.fillMaxWidth().border(1.dp, line, shape).padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      when (state) {
        is RunYourself.Offered -> {
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val yours = shadeColor(YOURS)
            Text("Yours", color = yours, fontSize = 11.sp, maxLines = 1, modifier = Modifier.border(1.dp, yours, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp))
            Text(RUN_TITLE, fontWeight = FontWeight.SemiBold, maxLines = 1)
          }
          if (item.why.isNotBlank()) Text(item.why, color = shadeColor(J3Palette.soft))
          Code(item.command, words)
          Text(buildAnnotatedString {
            append("in ")
            withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(folderShown) }
          }, color = dim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.StartEllipsis)
          Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            CardButton("Run in terminal", main = true, onClick = actions.run)
            CardButton("Copy", onClick = actions.copy)
            CardButton("Dismiss", onClick = actions.dismiss)
            Spacer(Modifier.weight(1f))
            Text(RUN_HINT, color = quiet, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
        is RunYourself.Running -> {
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(buildAnnotatedString {
              withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append("Running in terminal") }
              withStyle(SpanStyle(color = dim)) { append(" " + runTime(((nowMs - state.since) / 1000).coerceAtLeast(0)).orEmpty()) }
            }, maxLines = 1, modifier = Modifier.weight(1f))
            Text("Show terminal", color = shadeColor(J3Palette.link), maxLines = 1, softWrap = false, modifier = Modifier.clickable(onClick = actions.showTerminal))
          }
          Code(item.command, words)
        }
        is RunYourself.Stopping -> {
          // The terminal was closed and the process is not known to be gone: nothing to press until it is.
          Text(RUN_STOPPING, fontWeight = FontWeight.SemiBold, maxLines = 1)
          Code(item.command, words)
        }
        is RunYourself.Ended -> {
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val exitInk = if (state.exit == 0) shadeColor(J3Palette.live) else if (state.exit == null) dim else shadeColor(FAILED)
            Text(buildAnnotatedString {
              withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append("Ended") }
              withStyle(SpanStyle(color = exitInk)) { append(" · ${exitWords(state.exit)}") }
              runTime(item.seconds)?.let { withStyle(SpanStyle(color = dim)) { append(" $it") } }
            }, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (runButtonsInHead(state)) {
              // A run that failed: its buttons in the head, as the board draws it.
              CardButton("Send result", main = true, onClick = actions.send)
              CardButton("Run again", onClick = actions.run)
              CardButton("Dismiss", onClick = actions.dismiss)
            }
            else Text("Show terminal", color = shadeColor(J3Palette.link), maxLines = 1, softWrap = false, modifier = Modifier.clickable(onClick = actions.showTerminal))
          }
          if (state.tail.isNotEmpty()) Code(state.tail, shadeColor(J3Palette.soft))
          if (!runButtonsInHead(state)) Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            CardButton("Send result", main = true, onClick = actions.send)
            CardButton("Dismiss", onClick = actions.dismiss)
            Spacer(Modifier.weight(1f))
            Text(SEND_HINT, color = quiet, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
        else -> {}
      }
    }
  }
}
