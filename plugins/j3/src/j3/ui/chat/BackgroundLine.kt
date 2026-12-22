package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.dp
import j3.threads.TranscriptItem
import j3.ui.kit.ButtonKind
import j3.ui.kit.Kit
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.KitTooltip
import j3.ui.kit.buttonLook
import j3.ui.kit.kitFocusRing
import j3.ui.kit.partFrame
import kotlinx.coroutines.delay
import org.jetbrains.jewel.ui.component.Text

/** The least width of Running now, in dp, at which a line draws its command. */
const val COMMAND_MIN_DP = 360

/** Whether a block that is [rowDp] wide draws the command of a line. In a narrower one the words, the time and the buttons stay, and the line still says it. */
fun commandShown(rowDp: Int): Boolean = rowDp >= COMMAND_MIN_DP

/**
 * A button that is a word, as a notice of the background work has it: 13 sp, a ground under the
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

/** A command that the current turn runs: the [key] of its call, its [command] in one line, null while it is not known, and its start in ms. */
internal data class ForegroundProcess(val key: String, val command: String?, val since: Long?)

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

/** [runningCommands] as lines, each with its whole command, in the words of the thread's row ([j3.ui.line2OfNow]). */
internal fun foregroundProcesses(items: List<TranscriptItem>): List<ForegroundProcess> = runningCommands(items).map { call ->
  ForegroundProcess(call.key, j3.ui.line2OfNow(j3.ui.ThreadNow.Running(commandOf(call), call.startedAt), 0)?.code, call.startedAt)
}

internal fun pinnedProcesses(processes: List<ForegroundProcess>, now: Long): List<ForegroundProcess> =
  processes.filter { it.since == null || now - it.since >= PIN_DELAY_MS }

@Composable
internal fun liveProcesses(items: List<TranscriptItem>, running: Boolean): List<ForegroundProcess> {
  if (!running) return emptyList()
  val processes = remember(items) { foregroundProcesses(items) }
  if (processes.isEmpty()) return emptyList()
  var now by remember(processes) { mutableStateOf(System.currentTimeMillis()) }
  LaunchedEffect(processes) {
    for (since in processes.mapNotNull { it.since }.distinct().sorted()) {
      // Asked again after each wait: a wall clock that was set back would else leave the command out of the block for good.
      while (true) {
        val remaining = PIN_DELAY_MS - (System.currentTimeMillis() - since)
        if (remaining <= 0) break
        delay(remaining)
      }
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
