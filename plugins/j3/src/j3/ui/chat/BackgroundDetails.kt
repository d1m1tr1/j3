package j3.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import j3.sessions.TailRead
import j3.threads.BackgroundState
import j3.ui.J3Palette
import j3.ui.shadeColor
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text

/** The title of the dialog of the background work. */
const val DETAILS_TITLE = "Background work"

/**
 * One task in the dialog: its [state] words, and whether it runs, which gives it a `Stop`. A command that runs gets
 * a fresh output too. A subagent ([kind]) has its description as [command], and no output.
 */
data class BackgroundBlock(val taskId: String, val command: String, val state: String, val running: Boolean, val kind: j3.threads.BackgroundKind = j3.threads.BackgroundKind.COMMAND)

/** What the block of a subagent says in the place of an output. */
const val SUBAGENT_STEPS = "Its steps are in the conversation, under its row."

/** The head of a block of the dialog, for its [kind]. */
fun blockHead(kind: j3.threads.BackgroundKind): String = when (kind) {
  j3.threads.BackgroundKind.COMMAND -> "Command"
  j3.threads.BackgroundKind.SUBAGENT -> "Subagent"
}

/**
 * The blocks of the dialog. [shown] holds the ids of the tasks that the dialog showed until now, in order. The
 * first of the pair is the new list: [shown], and at its end each task that runs now ([backgroundRunning]) and is
 * not in it, in the order they started. The second has a block for each id of that list that [rows] has. A task
 * that ended keeps its block, with its end in the state words. A task that ended before the dialog showed it gets
 * no block. A running task that no live session follows reads as ended with its session.
 */
fun detailsBlocks(shown: List<String>, rows: List<BackgroundRow>, followed: Set<String>, now: Long): Pair<List<String>, List<BackgroundBlock>> {
  val running = backgroundRunning(rows, followed).map { it.taskId }
  val all = shown + running.filter { it !in shown }.distinct()
  val blocks = all.mapNotNull { id ->
    // The last row of an id: the task that the live session can follow.
    val row = rows.lastOrNull { it.taskId == id } ?: return@mapNotNull null
    val runs = id in running && row.state == BackgroundState.RUNNING
    val read = if (row.state == BackgroundState.RUNNING && !runs) row.copy(state = BackgroundState.GONE) else row
    BackgroundBlock(id, row.command, detailsState(read, now), runs, row.kind)
  }
  return all to blocks
}

/**
 * The state of [row] for the dialog, at the time [now]: `Running · 12m 04s`, `Finished (exit 0) · 16m 40s`,
 * `Failed (exit 1) · 41s`, `Stopped · 2h 05m`, `Ended with its session`. An exit code that is not known is left
 * out. An end with no time has no time.
 */
fun detailsState(row: BackgroundRow, now: Long): String {
  if (row.state == BackgroundState.RUNNING) return "Running · ${turnTime((now - row.startedAt) / 1000)}"
  // A subagent has no exit code to say.
  val exit = row.exit?.takeIf { row.kind == j3.threads.BackgroundKind.COMMAND }?.let { " (exit $it)" }.orEmpty()
  val words = when (row.state) {
    BackgroundState.FINISHED -> "Finished$exit"
    BackgroundState.FAILED -> "Failed$exit"
    BackgroundState.STOPPED -> "Stopped"
    else -> "Ended with its session"
  }
  return row.endedAt?.let { "$words · ${turnTime((it - row.startedAt) / 1000)}" } ?: words
}

/** What the dialog says in the place of the output. Null when [read] has text: the text is shown. */
fun tailWords(read: TailRead): String? = when (read) {
  is TailRead.Text -> null
  TailRead.Empty -> "No output yet."
  TailRead.Unreadable -> "The output cannot be read."
}

/** For a dev run: the thread whose dialog of the background work is open; null closes it. */
internal object BackgroundDev {
  val open = MutableStateFlow<String?>(null)
}

/** How often the dialog reads the output of a running command, and counts its time, in milliseconds. */
private const val DETAILS_TICK_MS = 1_000L

/**
 * The dialog `Background work`, as the board `Background` draws it in frame 4: a veil over the chat pane, which is
 * [pane] pixels large, and a card in its middle. The card has a block for each command of [detailsBlocks]: a head
 * with the state and `Stop`, the command on the code ground, and the end of the output in a box of at most 240 dp.
 *
 * The output of a running command is read each second for as long as the dialog is open ([ChatViewModel.outputTail],
 * off the UI thread). The output of a command that ended is read once more. The focus goes to the cross when the
 * dialog opens. Escape, the cross and a press on the veil run [onClose]: the caller gives the focus back.
 * [stopOf] and [onStop] are for the `Stop` of one task.
 */
@Composable
internal fun BackgroundDetails(state: ChatState, model: ChatViewModel, pane: IntSize, stopOf: (String) -> StopLook, onStop: (String) -> Unit, onClose: () -> Unit) {
  // The ids that the dialog showed, for as long as it is open.
  val shown = remember { arrayOf(emptyList<String>()) }
  var now by remember { mutableStateOf(System.currentTimeMillis()) }
  LaunchedEffect(Unit) {
    while (true) {
      now = System.currentTimeMillis()
      delay(DETAILS_TICK_MS)
    }
  }
  val (all, blocks) = detailsBlocks(shown[0], state.background, state.followed, now)
  shown[0] = all
  val tails = remember { mutableStateMapOf<String, TailRead>() }
  val (paneWidth, paneHeight) = with(LocalDensity.current) { pane.width.toDp() to pane.height.toDp() }
  Popup(
    alignment = Alignment.TopStart, onDismissRequest = onClose, properties = PopupProperties(focusable = true),
    onPreviewKeyEvent = { event -> if (event.key == Key.Escape) { if (event.type == KeyEventType.KeyDown) onClose(); true } else false },
  ) {
    j3.ui.CloseWhenAppLeft(onClose)
    val dim = JewelTheme.globalColors.text.info
    val cross = remember { FocusRequester() }
    LaunchedEffect(Unit) { cross.requestFocus() }
    Box(
      Modifier.size(paneWidth, paneHeight).background(Color.Black.copy(alpha = if (JewelTheme.isDark) 0.45f else 0.25f))
        .pointerInput(Unit) { detectTapGestures { onClose() } },
      contentAlignment = Alignment.Center,
    ) {
      val shape = RoundedCornerShape(14.dp)
      Column(
        Modifier.width(minOf(560.dp, (paneWidth - 32.dp).coerceAtLeast(0.dp))).heightIn(max = (paneHeight - 32.dp).coerceAtLeast(0.dp))
          .shadow(24.dp, shape).background(JewelTheme.globalColors.panelBackground, shape).border(1.dp, shadeColor(J3Palette.strongLine), shape)
          // A press on the card is not a press on the veil.
          .pointerInput(Unit) { detectTapGestures { } }
          .semantics { paneTitle = DETAILS_TITLE }
          .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Text(DETAILS_TITLE, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
          IconBox("Close", onClick = onClose, modifier = Modifier.focusRequester(cross), ink = dim) { ink -> crossGlyph(ink) }
        }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
          for (block in blocks) {
            androidx.compose.runtime.key(block.taskId) {
              // Only a command has an output to read. The output file of a subagent is its whole record.
              if (block.kind == j3.threads.BackgroundKind.COMMAND) LaunchedEffect(block.running) {
                // A command that ended is read once more: its last lines are there now.
                do {
                  tails[block.taskId] = model.outputTail(block.taskId)
                  delay(DETAILS_TICK_MS)
                } while (block.running)
              }
              BlockView(block, tails[block.taskId], stopOf(block.taskId)) { onStop(block.taskId) }
            }
          }
        }
      }
    }
  }
}

/**
 * One task of the dialog: the head, the command, and the output or the words in its place. Null [tail]: not read
 * yet. A subagent has the dashed circle, its description in the text font, and [SUBAGENT_STEPS] with no output box.
 */
@Composable
private fun BlockView(block: BackgroundBlock, tail: TailRead?, stop: StopLook, onStop: () -> Unit) {
  val dim = JewelTheme.globalColors.text.info
  val small = RoundedCornerShape(8.dp)
  val subagent = block.kind == j3.threads.BackgroundKind.SUBAGENT
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
    Canvas(Modifier.size(14.dp)) { if (subagent) dashedCircleGlyph(dim) else terminalGlyph(dim) }
    Text(blockHead(block.kind), fontSize = 14.sp, maxLines = 1, softWrap = false)
    Spacer(Modifier.weight(1f))
    Text(block.state, color = dim, fontSize = 12.sp, maxLines = 1, softWrap = false)
    if (block.running) WordButton(stop.text, if (subagent) stopName(0, 1) else stopName(1, 0), onStop, enabled = stop.enabled, tip = stop.tip)
  }
  Box(Modifier.fillMaxWidth().background(shadeColor(J3Palette.inlineCode), small).horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 8.dp)) {
    SelectionContainer {
      // A command is code. The description of a subagent is text.
      if (subagent) Text(block.command, fontSize = 13.sp, maxLines = 1, softWrap = false)
      else Text(block.command, fontSize = 12.sp, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
    }
  }
  if (subagent) {
    Text(SUBAGENT_STEPS, color = dim, fontSize = 12.sp)
    return
  }
  val scroll = rememberScrollState()
  val text = (tail as? TailRead.Text)?.text
  // The newest lines are in view after each read.
  LaunchedEffect(text, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
  Box(Modifier.fillMaxWidth().border(1.dp, shadeColor(J3Palette.line), small).heightIn(max = 240.dp).verticalScroll(scroll).padding(horizontal = 10.dp, vertical = 8.dp)) {
    if (text != null) SelectionContainer { Text(text, color = dim, fontSize = 12.sp, fontFamily = FontFamily.Monospace) }
    else Text(tail?.let { tailWords(it) }.orEmpty(), color = dim, fontSize = 12.sp)
  }
}
