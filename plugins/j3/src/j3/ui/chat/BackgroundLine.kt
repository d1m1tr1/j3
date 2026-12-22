package j3.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import j3.threads.TranscriptItem
import j3.ui.kit.ButtonKind
import j3.ui.kit.ChatLooks
import j3.ui.kit.Kit
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.KitTooltip
import j3.ui.kit.buttonLook
import j3.ui.kit.kitFocusRing
import j3.ui.kit.partFrame
import kotlinx.coroutines.delay
import org.jetbrains.jewel.ui.component.Text

/**
 * What the line of the background work says. [command] and [since] are null for more than one task: the line then
 * has no command and no time. [since] is the start of the task, in epoch milliseconds. With [dashed] the line has
 * the dashed circle of the board in place of the terminal: a subagent runs. With [code] the middle text is a
 * command and is drawn as code. It is false for the description of a subagent.
 */
data class LineWords(val words: String, val command: String?, val since: Long?, val dashed: Boolean = false, val code: Boolean = true)

/** `1 command`, `2 commands`: [count] with [one] or [many]. */
private fun counted(count: Int, one: String, many: String): String = "$count ${if (count == 1) one else many}"

/**
 * The line for the work that runs now ([backgroundRunning]). Null for none: there is no line then. One command:
 * `Running`, the command and its start. One subagent: `Running`, its description and its start. More: the count of
 * each kind, as `Running 2 commands`, `Running 2 subagents`, `Running 1 command and 1 subagent`.
 */
fun backgroundLine(running: List<BackgroundRow>): LineWords? = backgroundLine(running, "Running", " ")

internal fun backgroundLine(running: List<BackgroundRow>, label: String, separator: String): LineWords? {
  val agents = running.count { it.kind == j3.threads.BackgroundKind.SUBAGENT }
  val commands = running.size - agents
  return when {
    running.isEmpty() -> null
    running.size == 1 -> LineWords(label, running[0].command, running[0].startedAt, dashed = agents == 1, code = agents == 0)
    agents == 0 -> LineWords("$label$separator${counted(commands, "command", "commands")}", null, null)
    commands == 0 -> LineWords("$label$separator${counted(agents, "subagent", "subagents")}", null, null, dashed = true)
    else -> LineWords("$label$separator${counted(commands, "command", "commands")} and ${counted(agents, "subagent", "subagents")}", null, null, dashed = true)
  }
}

/** What a screen reader says when the line appears. It does not have the time: the time changes each second. */
fun backgroundSpoken(line: LineWords): String = if (line.command == null) line.words else "${line.words}, ${line.command}"

/** The name of the button `Details` for a screen reader. */
const val DETAILS_NAME = "Details of the background work"

/** The name of the button `Stop` for a screen reader: what it stops, for [commands] commands and [subagents] subagents. */
fun stopName(commands: Int, subagents: Int): String = when {
  subagents == 0 -> if (commands == 1) "Stop the background command" else "Stop the background commands"
  commands == 0 -> if (subagents == 1) "Stop the background agent" else "Stop the background agents"
  else -> "Stop the background work"
}

/** The least width of the row, in dp, at which the line shows the command. */
const val COMMAND_MIN_DP = 360

/** Whether a row that is [rowDp] wide shows the command. In a narrower row the word, the time and the buttons stay. */
fun commandShown(rowDp: Int): Boolean = rowDp >= COMMAND_MIN_DP

/**
 * A button that is a word, as the line of the background work has it: 13 sp, a ground under the
 * pointer, a ring with the keyboard focus. The Tab key reaches it. Enter and Space press it. [name] is what a screen
 * reader says. A button that is not [enabled] keeps the focus and its [tip], and a press does nothing.
 */
@Composable
internal fun WordButton(text: String, name: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, tip: String? = null) {
  val source = remember { MutableInteractionSource() }
  val focused by source.collectIsFocusedAsState()
  val hovered by source.collectIsHoveredAsState()
  val focus = remember { FocusRequester() }
  val keys = remember { CopyKeys() }
  val press by rememberUpdatedState { if (enabled) onClick() }
  val shape = RoundedCornerShape(KitRadius.dp.control)
  val look = buttonLook(ButtonKind.Ghost, hovered, false, enabled, Kit.colors)
  val button: @Composable () -> Unit = {
    Text(
      text, color = look.ink, style = Kit.type.body, maxLines = 1, softWrap = false,
      modifier = modifier.kitFocusRing(focused, shape).partFrame(look, shape)
        .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
        .hoverable(source)
        .onKeyEvent { event ->
          val key = copyKeyName(event.key)
          if (keys.key(event.type == KeyEventType.KeyDown, key)) press()
          key != null
        }
        .focusRequester(focus)
        .onFocusChanged { if (!it.isFocused) keys.letGo() }
        .focusable(interactionSource = source)
        // After the focus: this clears only the text below it, and the node keeps what the focus says of itself.
        .clearAndSetSemantics {
          role = Role.Button
          contentDescription = name
          if (!enabled) disabled()
          onClick { press(); true }
        }
        .pointerInput(Unit) { detectTapGestures(onTap = { focus.requestFocus(); press() }) }
        .padding(horizontal = S.s1_5, vertical = S.s0_5),
    )
  }
  if (tip == null) button() else KitTooltip(tip) { button() }
}

/**
 * The line of the background work, between the conversation and the message box, as the board `Background` draws
 * it: `[terminal] Running · <command> · 12m 04s`, and at the right `Details` and `Stop`. With a subagent the
 * picture is the dashed circle, and the description of one subagent is drawn in the text font. [stopName] is the
 * name of `Stop` for a screen reader. The time counts each second
 * while the row is drawn. The picture, the word and the command are one live region: a screen reader says
 * [backgroundSpoken] when the line appears, and says nothing for the time. In a row narrower than [COMMAND_MIN_DP]
 * the command is left out. `Details` opens the Background group of the Details window.
 */
@Composable
internal fun BackgroundLineRow(line: LineWords, stop: StopLook, stopName: String, onDetails: () -> Unit, onStop: () -> Unit) {
  ProcessLine(line) {
    WordButton("Details", DETAILS_NAME, onDetails)
    WordButton(stop.text, stopName, onStop, enabled = stop.enabled, tip = stop.tip)
  }
}

internal data class ForegroundProcess(val key: String, val line: LineWords)

internal const val PIN_DELAY_MS = 2_000L

/**
 * The commands that the current turn of [items] runs ([j3.threads.callRuns]), the newest first: what Running now lists
 * as the turn's, and the first of them is what the thread's row and Details say that the thread does. A command that
 * went to the background has a line of its own there, and so has the subagent in the background whose commands these are.
 */
internal fun runningCommands(items: List<TranscriptItem>): List<TranscriptItem.ToolCall> {
  val from = items.indexOfLast(::startsTurn)
  if (from < 0) return emptyList()
  val current = items.subList(from + 1, items.size)
  val requests = current.filterIsInstance<TranscriptItem.Permission>().associateBy { it.toolCallKey }
  val calls = current.filterIsInstance<TranscriptItem.ToolCall>()
  val parents = calls.associate { it.key to it.parent }
  val promoted = current.filterIsInstance<TranscriptItem.Background>().mapTo(hashSetOf()) { it.toolKey }
  fun behind(key: String): Boolean {
    var at: String? = key
    // A ring of parents ends the way up.
    val seen = HashSet<String>()
    while (at != null && seen.add(at)) {
      if (at in promoted) return true
      at = parents[at]
    }
    return false
  }
  return calls.asReversed().filter { call ->
    val request = requests[call.key]
    call.kind == "execute" && !behind(call.key) &&
      j3.threads.callRuns(call, request?.takeIf { it.resolved }, asking = request?.resolved == false, within = true)
  }
}

/**
 * What the [call] of [runningCommands] runs, in one line with what looks like a secret masked: the command that the call
 * gave, else its title without the quotes and the `Run` that agents put round one.
 */
internal fun commandOf(call: TranscriptItem.ToolCall): String {
  val text = call.command ?: call.title.trim().removeSurrounding("`").removePrefix("Run ")
  return j3.threads.wholeCommand(text)?.lineSequence()?.first() ?: text
}

/** [runningCommands] as lines. */
internal fun foregroundProcesses(items: List<TranscriptItem>): List<ForegroundProcess> = runningCommands(items).map { call ->
  val command = commandOf(call)
  val target = j3.talk.runSummary(command, null, null, call.status, false) { it }?.target
  val shown = target ?: j3.ui.line2OfNow(j3.ui.ThreadNow.Running(command, call.startedAt), 0)?.code
  ForegroundProcess(call.key, LineWords("Running", shown, call.startedAt))
}

internal fun pinnedProcesses(processes: List<ForegroundProcess>, now: Long): List<ForegroundProcess> =
  processes.filter { it.line.since == null || now - it.line.since >= PIN_DELAY_MS }

@Composable
internal fun liveProcesses(items: List<TranscriptItem>, running: Boolean): List<ForegroundProcess> {
  if (!running) return emptyList()
  val processes = remember(items) { foregroundProcesses(items) }
  if (processes.isEmpty()) return emptyList()
  var now by remember(processes) { mutableStateOf(System.currentTimeMillis()) }
  LaunchedEffect(processes) {
    for (since in processes.mapNotNull { it.line.since }.distinct().sorted()) {
      val remaining = PIN_DELAY_MS - (System.currentTimeMillis() - since)
      if (remaining > 0) delay(remaining)
      now = System.currentTimeMillis()
    }
  }
  return remember(processes, now) { pinnedProcesses(processes, now) }
}

/** Keep the original transcript for search, permissions and replay. Only the visible work log changes. */
internal fun historyActivity(block: ChatBlock.Activity, live: Set<String>, revealed: String?): ChatBlock.Activity {
  if (live.isEmpty()) return block
  // A command moved to the background is DONE as a call while its task still runs: [live] says what runs.
  val hidden = block.steps.filterIsInstance<TranscriptItem.ToolCall>().filter {
    it.key in live && it.key != revealed && it.kind == "execute"
  }.mapTo(hashSetOf()) { it.key }
  if (hidden.isEmpty()) return block
  for (item in block.steps) {
    if (item is TranscriptItem.ToolCall) hidden.remove(item.parent)
    if (item is TranscriptItem.Permission && !item.resolved) hidden.remove(item.toolCallKey)
  }
  return block.copy(steps = block.steps.filterNot {
    it.key in hidden || (it is TranscriptItem.Permission && it.toolCallKey in hidden)
  })
}

private val processWords by lazy { java.util.ResourceBundle.getBundle("messages.J3Chat") }

/** Keep the heading fixed when several active processes need their own scroll area. */
@Composable
internal fun RunningPanel(
  foreground: List<ForegroundProcess>, backgroundCount: Int, onShow: (String) -> Unit,
  background: @Composable () -> Unit,
) {
  val count = foreground.size + backgroundCount
  if (count == 0) return
  var expanded by remember { mutableStateOf(true) }
  val shape = RoundedCornerShape(KitRadius.dp.card)
  val title = java.text.MessageFormat.format(processWords.getString("process.now"), count)
  val toggle = processWords.getString(if (expanded) "process.hide" else "process.expand")
  val show = processWords.getString("process.show")
  Column(
    Modifier.fillMaxWidth().background(Kit.colors.surfaceSunken, shape).border(KitSpace.stroke, Kit.colors.border, shape)
      .padding(horizontal = S.s3, vertical = S.s1),
  ) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(S.s2)) {
      val accent = Kit.colors.accentText
      Canvas(Modifier.size(ChatLooks.runningDot)) { drawCircle(accent) }
      Text(title, style = Kit.type.bodyStrong, maxLines = 1, modifier = Modifier.weight(1f).semantics { heading() })
      WordButton(toggle, toggle, { expanded = !expanded })
    }
    if (expanded) {
      if (backgroundCount > 0) background()
      if (foreground.isNotEmpty()) {
        val scroll = rememberLazyListState()
        val overflow = scroll.canScrollBackward || scroll.canScrollForward
        Box(Modifier.fillMaxWidth()) {
          val inset = if (overflow) S.s3 else 0.dp
          LazyColumn(Modifier.fillMaxWidth().heightIn(max = ChatLooks.runningListMax).padding(end = inset).testTag("running-processes"), state = scroll) {
            items(foreground, key = { it.key }) { process ->
              ProcessLine(process.line.copy(words = processWords.getString("process.current"))) {
                WordButton(show, show, { onShow(process.key) })
              }
            }
          }
          if (overflow) Box(Modifier.matchParentSize(), contentAlignment = Alignment.CenterEnd) {
            VerticalScrollbar(rememberScrollbarAdapter(scroll), Modifier.fillMaxHeight())
          }
        }
      }
    }
  }
}

@Composable
private fun ProcessLine(line: LineWords, controls: @Composable () -> Unit) {
  val dim = Kit.colors.inkMuted
  var now by remember { mutableStateOf(System.currentTimeMillis()) }
  LaunchedEffect(line.since) {
    while (line.since != null) {
      now = System.currentTimeMillis()
      delay(1_000)
    }
  }
  DisableSelection {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
      val command = line.command?.takeIf { commandShown(maxWidth.value.toInt()) }
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
        // The words and the time take what the buttons leave. The command shrinks first.
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
          Row(
            Modifier.weight(1f, fill = false).clearAndSetSemantics {
              liveRegion = LiveRegionMode.Polite
              contentDescription = backgroundSpoken(line)
            },
            horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically,
          ) {
            Canvas(Modifier.size(Kit.size.icon.dp)) { if (line.dashed) dashedCircleGlyph(dim) else terminalGlyph(dim) }
            Text(line.words, color = dim, style = Kit.type.body, maxLines = 1, softWrap = false)
            if (command != null) {
              Text("·", color = dim, style = Kit.type.body, maxLines = 1, softWrap = false)
              // A command is code. The description of a subagent is text.
              if (line.code) Text(command, color = dim, style = Kit.type.code, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
              else Text(command, color = dim, style = Kit.type.body, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            }
          }
          line.since?.let { since ->
            Row(Modifier.clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
              Text("·", color = dim, style = Kit.type.body, maxLines = 1, softWrap = false)
              Text(turnTime(((now - since) / 1000).coerceAtLeast(0)), color = dim, style = Kit.type.body, maxLines = 1, softWrap = false)
            }
          }
        }
        controls()
      }
    }
  }
}
