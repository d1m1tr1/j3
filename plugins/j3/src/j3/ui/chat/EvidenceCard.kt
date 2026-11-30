package j3.ui.chat

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import j3.actions.Counted
import j3.actions.Evidence
import j3.actions.EvidenceRow
import j3.actions.EvidenceState
import j3.actions.ProjectCommand
import j3.actions.ProjectScript
import j3.actions.RunEnd
import j3.actions.countedLine
import j3.actions.declaredCommand
import j3.actions.declaredKinds
import j3.actions.evidenceOf
import j3.actions.evidenceTime
import j3.threads.CallEnd
import j3.threads.TranscriptItem
import j3.threads.callEnd
import j3.ui.J3Palette
import j3.ui.shadeColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.ui.component.Text

/** A command longer than this is not looked for among the declared ones: no file declares such a command. */
private const val COMMAND_MAX = 4_000

/**
 * The declared command of [scripts] that the agent's call [tool] ran; null for a call that is no command, and for
 * a command the project did not declare with a kind. The command is what the agent handed to its own tool
 * ([TranscriptItem.ToolCall.command]), and only that when it said it: a title that names another command is no
 * evidence of it. For an agent that says no command, it is the title of the call: as it is, or without the
 * backticks agents put round a command. j3 starts none of this itself: the card says what the agent reported.
 */
fun declaredFor(tool: TranscriptItem.ToolCall, scripts: List<ProjectScript>): ProjectCommand? {
  if (tool.kind != "execute" || tool.title.length > COMMAND_MAX || scripts.none { it.kind != null }) return null
  tool.command?.let { return declaredCommand(scripts, it) }
  val title = tool.title.trim()
  val bare = if (title.length >= 2 && title.first() == '`' && title.last() == '`') title.substring(1, title.length - 1) else title
  return declaredCommand(scripts, bare)
}

/** How much of the end of an output is cut into lines for the counted line. */
private const val TAIL_CHARS = 262_144

/** The last lines of [output], as [countedLine] looks at them: those of its last [TAIL_CHARS] characters. */
fun tailLines(output: String?): Sequence<String> {
  if (output.isNullOrEmpty()) return emptySequence()
  if (output.length <= TAIL_CHARS) return output.lineSequence()
  val from = output.length - TAIL_CHARS
  // Cut in the middle of a line: what is left of that line is no line, and is not looked at.
  val whole = if (output[from - 1] == '\n') from else output.indexOf('\n', from).let { if (it < 0) output.length else it + 1 }
  return output.substring(whole).lineSequence()
}

/**
 * The counted lines of the outputs already looked through, so that an output is matched once and not with every
 * look at the thread. The outputs themselves are the keys, with the pattern; what is kept is a few numbers each.
 */
class EvidenceCounts {
  // Held weakly: an output is let go with its conversation, and what is kept for it is a few numbers.
  private val known = java.util.WeakHashMap<String, Pair<String, Counted?>>()

  /** The counted line of [output] by [pattern]. Can take a second the first time: not for the UI thread. */
  fun of(pattern: String, output: String): Counted? {
    synchronized(this) { known[output]?.takeIf { it.first == pattern }?.let { return it.second } }
    val counted = countedLine(pattern, tailLines(output))
    synchronized(this) { known[output] = pattern to counted }
    return counted
  }

  /** How many outputs have their counted line kept. */
  val size: Int get() = synchronized(this) { known.size }

  companion object {
    val shared = EvidenceCounts()
  }
}

/** Whether the request for a call ended with no answer: the turn was stopped while it waited, and the call never began. */
fun neverAllowed(permission: TranscriptItem.Permission?): Boolean {
  return permission != null && permission.resolved && permission.chosenId == null
}

/** How the call [tool] stands: [live] says a turn of its thread runs, and a call left open by a turn that is over was stopped. */
fun runEndOf(tool: TranscriptItem.ToolCall, permission: TranscriptItem.Permission?, live: Boolean): RunEnd? = when (if (neverAllowed(permission)) CallEnd.REJECTED else callEnd(tool, permission)) {
  CallEnd.REJECTED -> null
  CallEnd.DONE -> RunEnd.ENDED
  CallEnd.FAILED -> RunEnd.FAILED
  CallEnd.INTERRUPTED -> RunEnd.STOPPED
  CallEnd.OPEN -> if (live) RunEnd.RUNNING else RunEnd.STOPPED
}

/**
 * What j3 saw of [command] in the call [tool], which stands as [end], at [nowMs]: the time from the call itself,
 * the exit code the agent said, and the counted line of its output by the project's pattern ([counts]). Can take
 * a second the first time an output is looked through: not for the UI thread.
 */
fun toolEvidence(tool: TranscriptItem.ToolCall, command: ProjectCommand, end: RunEnd, nowMs: Long, counts: EvidenceCounts = EvidenceCounts.shared): Evidence {
  val started = tool.startedAt
  val took = when {
    started == null -> -1
    end == RunEnd.RUNNING -> (nowMs - started).coerceAtLeast(0)
    tool.endedAt != null && tool.endedAt >= started -> tool.endedAt - started
    else -> -1
  }
  val output = tool.output
  val counted = if (end == RunEnd.RUNNING || end == RunEnd.STOPPED || command.summary == null || output.isNullOrEmpty()) null else counts.of(command.summary, output)
  return evidenceOf(command, tool.exitCode, took, end, counted)
}

/**
 * The last result of each kind the project declares ([scripts]) in the thread whose transcript as shown is
 * [items], for Details › Now: in the order test, build, lint. A kind the thread never ran says so. [live] is
 * whether a turn of the thread runs. Not for the UI thread ([toolEvidence]).
 */
fun evidenceRows(items: List<TranscriptItem>, scripts: List<ProjectScript>, nowMs: Long, live: Boolean, counts: EvidenceCounts = EvidenceCounts.shared): List<EvidenceRow> {
  val kinds = declaredKinds(scripts)
  if (kinds.isEmpty()) return emptyList()
  val answered = HashMap<String, TranscriptItem.Permission>()
  val asking = HashSet<String>()
  for (item in items) if (item is TranscriptItem.Permission) { if (item.resolved) answered[item.toolCallKey] = item else asking += item.toolCallKey }
  // The newest run of each kind is found first, and only those are counted: an old output is never looked through.
  class Ran(val turn: Int, val tool: TranscriptItem.ToolCall, val command: ProjectCommand, val end: RunEnd)
  val newest = HashMap<j3.actions.CommandKind, Ran>()
  var turn = 0
  val turns = turnOf(items)
  for (item in items) {
    if (item is TranscriptItem.UserMessage && !item.steer) turn++
    if (item !is TranscriptItem.ToolCall || item.key in asking) continue
    val command = declaredFor(item, scripts) ?: continue
    // A call left open by a turn that is over was stopped with it.
    val end = runEndOf(item, answered[item.key], live && turn == turns) ?: continue
    newest[command.kind] = Ran(turn, item, command, end)
  }
  val last = newest.mapValues { (_, ran) -> ran.turn to toolEvidence(ran.tool, ran.command, ran.end, nowMs, counts) }
  return kinds.map { kind -> last[kind]?.let { EvidenceRow(kind, it.second, it.first) } ?: EvidenceRow(kind, null, 0) }
}

/** What j3 saw of a run, in one line of words, as it goes to another thread: `Test run of “make test”: 12 passing · 0 failing (exit 0), as j3 saw it.` */
fun evidenceWords(evidence: Evidence): String =
  "${evidence.kind.label} run of “${evidence.command}”: ${evidence.result}" + (if (evidence.exit != null && !evidence.result.startsWith("exit ")) " (exit ${evidence.exit})" else "") + ", as j3 saw it."

/** The colour of a result, as the board draws it: green, red, amber while it runs, grey for one that was stopped. */
@Composable
internal fun evidenceColor(state: EvidenceState): Color = when (state) {
  EvidenceState.ENDED -> shadeColor(J3Palette.live)
  EvidenceState.FAILED -> shadeColor(J3Palette.ranFailed)
  EvidenceState.RUNNING -> shadeColor(J3Palette.ranRunning)
  EvidenceState.STOPPED -> shadeColor(J3Palette.dim)
}

/**
 * j3's own card of a declared command the agent ran, under its step, as the board `Evidence` draws it: 10 by 12
 * around, a line of 1 px with corners of 8; the kind in a tag, the command, the result in its colour, the time and
 * `Output`; under them, for a counted result, the exit code and where the numbers come from. The line is counted off
 * the UI thread; until it is, the card says the exit code.
 */
@Composable
internal fun EvidenceCardView(tool: TranscriptItem.ToolCall, command: ProjectCommand, end: RunEnd, modifier: Modifier = Modifier, onOutput: () -> Unit) {
  val now by produceState(System.currentTimeMillis(), end) {
    while (end == RunEnd.RUNNING) {
      value = System.currentTimeMillis()
      kotlinx.coroutines.delay(1_000)
    }
  }
  val quick = evidenceOf(command, tool.exitCode, tookOf(tool, end, now), end, null)
  val evidence by produceState(quick, tool.output, tool.exitCode, tool.endedAt, end, command) {
    value = quick
    if (end == RunEnd.ENDED || end == RunEnd.FAILED) value = withContext(Dispatchers.Default) { toolEvidence(tool, command, end, System.currentTimeMillis()) }
  }
  EvidenceCard(if (end == RunEnd.RUNNING) quick else evidence, modifier, tool.key, onOutput)
}

private fun tookOf(tool: TranscriptItem.ToolCall, end: RunEnd, nowMs: Long): Long {
  val started = tool.startedAt ?: return -1
  return when {
    end == RunEnd.RUNNING -> (nowMs - started).coerceAtLeast(0)
    tool.endedAt != null && tool.endedAt >= started -> tool.endedAt - started
    else -> -1
  }
}

/** The card of [evidence]; [onOutput] opens the output of its step. */
@Composable
internal fun EvidenceCard(evidence: Evidence, modifier: Modifier = Modifier, itemKey: String? = null, onOutput: (() -> Unit)?) {
  val tint = evidenceColor(evidence.state)
  val dim = shadeColor(J3Palette.dim)
  val time = evidenceTime(evidence)
  Column(
    modifier.fillMaxWidth().border(1.dp, shadeColor(J3Palette.line), RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(evidence.kind.label, color = tint, fontSize = 11.sp, lineHeight = 16.sp, maxLines = 1, softWrap = false,
           modifier = Modifier.border(1.dp, tint, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp))
      Text(evidence.command, fontFamily = FontFamily.Monospace, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
      Text(evidence.result, color = tint, maxLines = 1, softWrap = false)
      if (time.isNotEmpty()) Text("· $time", color = dim, maxLines = 1, softWrap = false)
      if (onOutput != null) DisableSelection { Text("Output", color = shadeColor(J3Palette.link), maxLines = 1, softWrap = false, modifier = Modifier.clickable(onClick = onOutput)) }
    }
    // What j3 saw of the run, in words, for another thread: the kind, the command, the result. Never the output.
    if (itemKey != null && evidence.state != EvidenceState.RUNNING) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { SendLinks(evidenceWords(evidence), itemKey) }
    evidence.note?.let { note ->
      // The kind as the file writes it, in the letters of code, as the board draws it.
      val id = evidence.kind.id
      val words = if (!note.endsWith(" $id")) buildAnnotatedString { append(note) } else buildAnnotatedString {
        append(note.removeSuffix(id))
        withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(id) }
      }
      Text(words, color = dim, fontSize = 12.sp)
    }
  }
}
