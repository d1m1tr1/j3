package j3.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import j3.sessions.CodexTails
import j3.threads.BackgroundKind
import j3.threads.BackgroundState
import j3.threads.TranscriptItem
import j3.threads.backgroundKind
import j3.threads.backgroundState
import j3.threads.shownCommand
import j3.ui.kit.ChatPanelSize
import j3.ui.kit.Kit
import org.jetbrains.jewel.ui.component.Text

/** The most characters of a command in the notice of its end. */
private const val NOTICE_COMMAND_MAX = 80

/**
 * The words of the notice that background work ended: [before], the [command], and [after]. [failed] is true for
 * work that failed: its notice is red. With [code] the command is drawn as code. It is false for a subagent: its
 * description is no command, and is drawn in the font of the notice.
 */
data class NoticeWords(val before: String, val command: String, val after: String, val failed: Boolean, val code: Boolean = true)

/** The whole notice as one text, as a screen reader says it and as the search finds it. */
val NoticeWords.text: String get() = before + command + after

/**
 * The words of the notice [item]: `Command <command> finished (exit 0) · 16m 40s`, `… failed (exit 1) · 41s`,
 * `… was stopped · 2h 05m`, `… ended with its session · 3m 00s`. The command is its first line, cut at 80
 * characters with `…` at its end. An exit code and a time that are not known are left out. A state word that this
 * build does not know reads as ended with its session.
 *
 * For a subagent: `Subagent <description> finished · 35m 00s`, with the same four ends. No exit code is said, also
 * when the item has one.
 */
fun commandEndedWords(item: TranscriptItem.CommandEnded): NoticeWords {
  // The notice is one line of plain text, and the words of j3 after the command read in their own direction.
  val line = j3.threads.plainLine(shownCommand(item.command, "")).trim()
  val command = if (line.length > NOTICE_COMMAND_MAX) line.take(NOTICE_COMMAND_MAX - 1) + "…" else line
  val state = backgroundState(item.state)
  val subagent = backgroundKind(item.kind) == BackgroundKind.SUBAGENT
  val exit = item.exit?.takeIf { !subagent }?.let { " (exit $it)" }.orEmpty()
  val ended = when (state) {
    BackgroundState.FINISHED -> " finished$exit"
    BackgroundState.FAILED -> " failed$exit"
    BackgroundState.STOPPED -> " was stopped"
    // A notice is written only for an end: the word of a running command is no end that this build knows.
    BackgroundState.GONE, BackgroundState.RUNNING -> " ended with its session"
  }
  val time = item.seconds?.let { " · ${turnTime(it)}" }.orEmpty()
  return NoticeWords(if (subagent) "Subagent " else "Command ", command, ended + time, failed = state == BackgroundState.FAILED, code = !subagent)
}

/**
 * The notice in the conversation that a background command ended, as the board `Background` draws it in frame 5:
 * one text of 13 sp in the dim colour, with the command as code of 12 sp. A command that failed has the red of the
 * palette. The text wraps in a narrow column. The description of a subagent is drawn in the font of the notice.
 */
@Composable
internal fun CommandEndedLine(item: TranscriptItem.CommandEnded, tails: CodexTails) {
  val words = commandEndedWords(item)
  val text = buildAnnotatedString {
    append(words.before)
    if (words.code) withStyle(Kit.type.code.toSpanStyle()) { append(words.command) } else append(words.command)
    append(words.after)
  }
  Column {
    Text(text, color = if (words.failed) Kit.colors.danger else Kit.colors.inkMuted, style = Kit.type.body)
    if (words.code && item.key.startsWith("bg-end-bg-codex-")) {
      CommandOutput(tails, item.key.removePrefix("bg-end-"), words.command)
    }
  }
}

@Composable
private fun CommandOutput(tails: CodexTails, itemKey: String, command: String) {
  val available by tails.available.collectAsState()
  val tail = available[itemKey] ?: return
  var expanded by remember(tails, itemKey) { mutableStateOf(false) }
  val action = if (expanded) "Hide output" else "Show output"
  WordButton(action, "$action for $command", { expanded = !expanded })
  if (expanded) {
    SelectionContainer {
      Text(tail.text, modifier = Modifier.heightIn(max = ChatPanelSize.outputHeight).verticalScroll(rememberScrollState()), style = Kit.type.code)
    }
  }
}
