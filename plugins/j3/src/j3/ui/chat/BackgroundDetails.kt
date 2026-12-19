package j3.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import j3.sessions.TailRead
import j3.threads.BackgroundState
import j3.ui.kit.ChatPanelSize
import j3.ui.kit.Kit
import j3.ui.kit.KitRadius
import j3.ui.kit.KitRow
import j3.ui.kit.KitSizes
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.chatVeil
import j3.ui.kit.kitPopupFrame
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.jewel.ui.component.Text

/** The title of the dialog of the background work. */
const val DETAILS_TITLE = "Background work"

internal data class CodexDetailsWords(val body: String?, val foot: String?)

internal fun codexDetailsWords(kind: j3.threads.BackgroundKind, running: Boolean, hasAnswer: Boolean, hasOutput: Boolean): CodexDetailsWords =
  when (kind) {
    j3.threads.BackgroundKind.SUBAGENT -> CodexDetailsWords(
      "Codex hasn’t reported any steps for this subagent.",
      if (running && !hasAnswer) "If Codex sends an answer, it appears here." else null,
    )
    j3.threads.BackgroundKind.COMMAND -> when {
      hasOutput -> CodexDetailsWords(null, null)
      running -> CodexDetailsWords("No output yet.", "The output shows here when Codex sends it.")
      else -> CodexDetailsWords("No output received.", null)
    }
  }

/**
 * One task in the dialog: its [state] words, and whether it runs, which gives it a `Stop`. A command that runs gets
 * a fresh output too. A subagent ([kind]) has its description as [command], and no output.
 */
data class BackgroundBlock(
  val taskId: String, val command: String, val state: String, val running: Boolean,
  val kind: j3.threads.BackgroundKind = j3.threads.BackgroundKind.COMMAND, val displayKey: String = taskId,
)

/** Codex can reuse a task id. Only the transcript key identifies the same block across turns. */
private val BackgroundRow.displayKey: String get() = if (codex && itemKey.isNotEmpty()) itemKey else taskId

/** The head of a block of the dialog, for its [kind]. */
fun blockHead(kind: j3.threads.BackgroundKind): String = when (kind) {
  j3.threads.BackgroundKind.COMMAND -> "Command"
  j3.threads.BackgroundKind.SUBAGENT -> "Subagent"
}

/**
 * The blocks of the dialog. [shown] holds the keys of the tasks that the dialog showed until now, in order. The
 * first of the pair is the new list: [shown], and at its end each task that runs now ([backgroundRunning]) and is
 * not in it, in the order they started. The second has a block for each key of that list that [rows] has. A task
 * that ended keeps its block, with its end in the state words. A task that ended before the dialog showed it gets
 * no block. A running task that no live session follows reads as ended with its session.
 */
fun detailsBlocks(shown: List<String>, rows: List<BackgroundRow>, followed: Set<String>, now: Long): Pair<List<String>, List<BackgroundBlock>> {
  val latest = rows.associateBy { it.taskId }
  val running = backgroundRunning(rows, followed).filter { !it.codex || latest[it.taskId] === it }.map { it.displayKey }
  val all = shown + running.filter { it !in shown }.distinct()
  val blocks = all.mapNotNull { id ->
    val row = rows.lastOrNull { it.displayKey == id } ?: return@mapNotNull null
    val runs = id in running && row.state == BackgroundState.RUNNING
    val read = if (row.state == BackgroundState.RUNNING && !runs) row.copy(state = BackgroundState.GONE) else row
    BackgroundBlock(row.taskId, row.command, detailsState(read, now), runs, row.kind, id)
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

/** The link of the window that shows the subagent's row in the conversation. */
const val OPEN_IN_CONVERSATION = "Open in the conversation"

/** The link of the window that goes back from one subagent to the list of them. */
const val ALL_SUBAGENTS = "All subagents"

/** What the window says under the steps of a subagent while it follows the newest step. */
const val FOLLOWS_NEWEST = "Follows the newest step · scroll up to stop following"

/** The most height of the box of the steps of a subagent, in dp (board `SubagentView`). */
private val STEPS_BOX_MAX = ChatPanelSize.stepsHeight

/** How the work log draws the rows of a subagent: what a row needs from the chat. */
internal class StepsLook(
  val onOpenDiff: (j3.agents.FileDiff) -> Unit, val onOpenFile: ((java.nio.file.Path) -> Unit)?, val item: @Composable (j3.threads.TranscriptItem) -> Unit,
)

/**
 * The dialog `Background work`, as the board `Background` draws it in frame 4: a veil over the chat pane, which is
 * [pane] pixels large, and a card in its middle. The card has a block for each command of [detailsBlocks]: a head
 * with the state and `Stop`, the command on the code ground, and the end of the output in a box of at most 240 dp.
 * A subagent is drawn as the board `SubagentView` draws it: one alone with its steps, two or more as a list first
 * ([subagentPage]). [onReveal] shows the row of a call in the conversation. [look] draws the rows of the steps.
 *
 * The output of a running command is read each second for as long as the dialog is open ([ChatViewModel.outputTail],
 * off the UI thread). The output of a command that ended is read once more. The focus goes to the cross when the
 * dialog opens. Escape, the cross and a press on the veil run [onClose]: the caller gives the focus back.
 * [stopOf] and [onStop] are for the `Stop` of one task.
 */
@Composable
internal fun BackgroundDetails(
  state: ChatState, model: ChatViewModel, pane: IntSize, stopOf: (String) -> StopLook, onStop: (String) -> Unit,
  onReveal: (String) -> Unit = {}, look: StepsLook? = null, onClose: () -> Unit,
) {
  // The keys that the dialog showed, for as long as it is open.
  val shown = remember(model) { arrayOf(emptyList<String>()) }
  var now by remember { mutableStateOf(System.currentTimeMillis()) }
  LaunchedEffect(Unit) {
    while (true) {
      now = System.currentTimeMillis()
      delay(DETAILS_TICK_MS)
    }
  }
  val (all, blocks) = detailsBlocks(shown[0], state.background, state.followed, now)
  shown[0] = all
  // Keep the subscription while looking at a subagent in this dialog, even when its commands are hidden.
  val codex = mutableMapOf<String, TailRead>()
  for (block in blocks) {
    if (block.kind != j3.threads.BackgroundKind.COMMAND) continue
    val row = state.background.lastOrNull { it.displayKey == block.displayKey } ?: continue
    if (!row.codex) continue
    codex[block.displayKey] = androidx.compose.runtime.key(model, row.itemKey) {
      val output by produceState<TailRead>(TailRead.Empty, model, row.itemKey) {
        val flow = model.codexTails.watch(row.itemKey)
        try {
          flow.collect { value = it }
        }
        finally {
          model.codexTails.release(row.itemKey)
        }
      }
      output
    }
  }
  val tails = remember { mutableStateMapOf<String, TailRead>() }
  // The subagent that the user opened from the list; it is of this thread, as the dialog is.
  var opened by remember(model) { mutableStateOf<String?>(null) }
  val agents = blocks.filter { it.kind == j3.threads.BackgroundKind.SUBAGENT }
  val page = subagentPage(agents.map { it.displayKey }, opened)
  val openedId = (page as? SubagentPage.Opened)?.taskId
  val openedRow = openedId?.let { id -> state.background.lastOrNull { it.displayKey == id } }
  // The work of the turns, with what a cut hides taken out: the steps of the subagents are in it.
  val work = remember(state.blocks) { state.blocks.filterIsInstance<ChatBlock.Activity>().flatMap { it.steps } }
  val (paneWidth, paneHeight) = with(LocalDensity.current) { pane.width.toDp() to pane.height.toDp() }
  Popup(
    alignment = Alignment.TopStart, onDismissRequest = onClose, properties = PopupProperties(focusable = true),
    onPreviewKeyEvent = { event -> if (event.key == Key.Escape) { if (event.type == KeyEventType.KeyDown) onClose(); true } else false },
  ) {
    j3.ui.CloseWhenAppLeft(onClose)
    val dim = Kit.colors.inkMuted
    val link = Kit.colors.link
    val cross = remember { FocusRequester() }
    LaunchedEffect(Unit) { cross.requestFocus() }
    Box(
      Modifier.size(paneWidth, paneHeight).background(chatVeil(Kit.mode))
        .pointerInput(Unit) { detectTapGestures { onClose() } },
      contentAlignment = Alignment.Center,
    ) {
      Column(
        Modifier.width(minOf(ChatPanelSize.backgroundWidth, (paneWidth - S.s8).coerceAtLeast(0.dp))).heightIn(max = (paneHeight - S.s8).coerceAtLeast(0.dp))
          .kitPopupFrame()
          // A press on the card is not a press on the veil.
          .pointerInput(Unit) { detectTapGestures { } }
          .semantics { paneTitle = DETAILS_TITLE }
          .padding(horizontal = S.s4, vertical = S.s3),
        verticalArrangement = Arrangement.spacedBy(S.s2),
      ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(S.s2)) {
          if (agents.size > 1 && openedId != null) LinkText("‹ $ALL_SUBAGENTS", link) { opened = null }
          Text(DETAILS_TITLE, style = Kit.type.heading, modifier = Modifier.weight(1f))
          if (openedRow != null) LinkText(OPEN_IN_CONVERSATION, link) {
            onReveal(openedRow.toolKey)
            onClose()
          }
          IconBox("Close", onClick = onClose, modifier = Modifier.focusRequester(cross), ink = dim) { ink -> crossGlyph(ink) }
        }
        // One subagent of several fills the card; with one alone the commands stand under it.
        val commandsShown = !(agents.size > 1 && openedId != null)
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(S.s3)) {
          when (page) {
            SubagentPage.None -> {}
            SubagentPage.List -> SubagentList(agents, state, work, now) { opened = it }
            is SubagentPage.Opened -> {
              val block = agents.first { it.displayKey == page.taskId }
              if (openedRow != null) androidx.compose.runtime.key(block.displayKey) {
                SubagentPanel(block, openedRow, state, work, now, look, stopOf(block.taskId)) { onStop(block.taskId) }
              }
            }
          }
          if (commandsShown) for (block in blocks) {
            if (block.kind != j3.threads.BackgroundKind.COMMAND) continue
            androidx.compose.runtime.key(block.displayKey) {
              val live = codex[block.displayKey]
              if (live == null) LaunchedEffect(block.running) {
                // A command that ended is read once more: its last lines are there now.
                do {
                  tails[block.displayKey] = model.outputTail(block.taskId)
                  delay(DETAILS_TICK_MS)
                } while (block.running)
              }
              BlockView(block, live ?: tails[block.displayKey], stopOf(block.taskId), live != null) { onStop(block.taskId) }
            }
          }
        }
      }
    }
  }
}

/** A quiet link of the window. */
@Composable
private fun LinkText(text: String, color: Color, onClick: () -> Unit) {
  Text(text, color = color, style = Kit.type.body, maxLines = 1, softWrap = false, modifier = Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick))
}

/** The mark of a subagent: the dashed circle while it runs, a check when it finished, a cross when it failed or stopped. */
@Composable
private fun SubagentMark(row: BackgroundRow, running: Boolean, size: Int = KitSizes.ICON) {
  val faint = Kit.colors.inkMuted
  Canvas(Modifier.size(size.dp)) {
    when {
      running -> dashedCircleGlyph(faint)
      row.state == BackgroundState.FINISHED -> checkGlyph(faint)
      else -> crossGlyph(faint)
    }
  }
}

/**
 * The list of the subagents of the window (board `SubagentView`, frame 3): each with its mark, its description and,
 * at the right, how it stands and its newest step. A press opens one ([onOpen]).
 */
@Composable
private fun SubagentList(agents: List<BackgroundBlock>, state: ChatState, work: List<j3.threads.TranscriptItem>, now: Long, onOpen: (String) -> Unit) {
  val home = remember { System.getProperty("user.home").orEmpty() }
  val behind = subagentsBehind(state.background, state.followed)
  Column(Modifier.fillMaxWidth().border(KitSpace.stroke, Kit.colors.border, RoundedCornerShape(KitRadius.dp.card)).padding(horizontal = S.s1_5, vertical = S.s1_5)) {
    for (block in agents) {
      val row = state.background.lastOrNull { it.displayKey == block.displayKey } ?: continue
      androidx.compose.runtime.key(block.displayKey) { SubagentListRow(block, row, state, work, now, home, behind) { onOpen(block.displayKey) } }
    }
  }
}

/** One row of [SubagentList]. */
@Composable
private fun SubagentListRow(block: BackgroundBlock, row: BackgroundRow, state: ChatState, work: List<j3.threads.TranscriptItem>, now: Long, home: String,
                            behind: Map<String, BackgroundRow>, onOpen: () -> Unit) {
  // Its own work is taken out of the thread once per change of the thread, not on each tick of the clock.
  val own = remember(work, row.toolKey) { subagentWork(work, row.toolKey) }
  val newest = remember(own, row, behind, subagentClock(block.running, now)) {
    subagentOf(own, row.toolKey, state.workDir, home, now, behind, counts = { null }, childKey = row.itemKey.ifEmpty { row.toolKey })
      ?.let { newestStep(it.children) }
  }
  val read = if (row.state == BackgroundState.RUNNING && !block.running) row.copy(state = BackgroundState.GONE) else row
  KitRow(
    name = AnnotatedString(block.command), fact = subagentListState(read, now, newest),
    lead = { SubagentMark(row, block.running) }, onClick = onOpen,
  )
}

/**
 * One subagent (board `SubagentView`, frames 1 and 2): its head, and a box with its steps as the work log draws them.
 * While it runs the box follows the newest step until the user scrolls up ([followAfterScroll]). When it ended its
 * answer stands over the steps, and the actions of an answer under the box.
 */
@Composable
private fun SubagentPanel(
  block: BackgroundBlock, row: BackgroundRow, state: ChatState, work: List<j3.threads.TranscriptItem>, now: Long, look: StepsLook?,
  stop: StopLook, onStop: () -> Unit,
) {
  val dim = Kit.colors.inkMuted
  val link = Kit.colors.link
  val home = remember { System.getProperty("user.home").orEmpty() }
  val behind = subagentsBehind(state.background, state.followed)
  // Its own work is taken out of the thread once per change of the thread; the clock moves it only while it runs.
  val steps = remember(work, row.toolKey) { subagentWork(work, row.toolKey) }
  val counts = remember { LineCounts() }
  val agent = remember(steps, row, state.workDir, behind, subagentClock(block.running, now)) {
    subagentOf(steps, row.toolKey, state.workDir, home, now, behind, counts = counts::of, childKey = row.itemKey.ifEmpty { row.toolKey })
  }
  val answer = if (block.running) null else if (row.codex) row.answer else remember(work, row.toolKey) { subagentAnswer(work, row.toolKey) }
  val words = if (row.codex) codexDetailsWords(block.kind, block.running, answer != null, false) else null
  val toggled = remember { mutableStateMapOf<String, Boolean>() }
  Row(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
    SubagentMark(row, block.running)
    Column(Modifier.weight(1f)) {
      Text(block.command, style = Kit.type.bodyStrong, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
      Text(subagentLine(row.model, agent?.steps ?: 0) { id -> state.models.firstOrNull { it.id == id }?.label }, color = dim, style = Kit.type.secondary, maxLines = 1,
           overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
    Text(block.state, color = dim, style = Kit.type.secondary, maxLines = 1, softWrap = false)
    if (block.running) WordButton(stop.text, stopName(0, 1), onStop, enabled = stop.enabled, tip = stop.tip)
  }
  val scroll = rememberScrollState()
  var following by remember { mutableStateOf(true) }
  // A move by the user decides whether the box follows; a new step that moves the end does not.
  LaunchedEffect(scroll) {
    androidx.compose.runtime.snapshotFlow { Triple(scroll.value, scroll.maxValue, scroll.isScrollInProgress) }.collect { moved ->
      following = followAfterScroll(following, moved.first >= moved.second, moved.third)
    }
  }
  // While it runs the newest step is in view; when it ends its answer, at the top, is.
  var wasRunning by remember { mutableStateOf(block.running) }
  LaunchedEffect(scroll.maxValue, following, block.running) {
    when (boxMove(following, block.running, ended = wasRunning && !block.running)) {
      BoxMove.END -> scroll.scrollTo(scroll.maxValue)
      BoxMove.TOP -> scroll.scrollTo(0)
      BoxMove.STAY -> {}
    }
    wasRunning = block.running
  }
  val small = RoundedCornerShape(KitRadius.dp.card)
  Column(
    Modifier.fillMaxWidth().clip(small).background(Kit.colors.surfaceIsland, small).border(KitSpace.stroke, Kit.colors.border, small)
      .heightIn(max = STEPS_BOX_MAX).verticalScroll(scroll).padding(horizontal = S.s3, vertical = S.s1_5),
  ) {
    if (answer != null) {
      var all by remember { mutableStateOf(false) }
      val shownNow = remember(answer, all) { shownAnswer(answer, all) }
      Text("Its answer", style = Kit.type.bodyStrong, modifier = Modifier.padding(top = S.s1, bottom = S.s1))
      SelectionContainer { MarkdownMessage(shownNow.answer.orEmpty(), note = true) }
      if (shownNow.cut) Text("The rest is not drawn here. Copy has all of it.", color = Kit.colors.inkMuted, style = Kit.type.secondary, modifier = Modifier.padding(top = S.s1))
      if (shownNow.more) LinkText(if (all) "Show less" else "Show all", link) { all = !all }
      Box(Modifier.fillMaxWidth().padding(vertical = S.s1_5).height(KitSpace.stroke).background(Kit.colors.border))
    }
    val children = agent?.children.orEmpty()
    if (children.isEmpty()) Text(words?.body ?: "No steps yet.", color = dim, style = Kit.type.secondary, modifier = Modifier.padding(vertical = S.s1))
    else if (look != null) StepRows(children, steps, toggled, state.workDir, look.onOpenDiff, look.onOpenFile, look.item)
  }
  Row(horizontalArrangement = Arrangement.spacedBy(S.s3), verticalAlignment = Alignment.CenterVertically) {
    when {
      answer != null -> {
        DisableSelection { CopyButton({ answer }) }
        SendLinks(answer, row.toolKey)
      }
      !block.running -> {}
      words != null -> Text(words.foot.orEmpty(), color = dim, style = Kit.type.secondary)
      following -> Text(FOLLOWS_NEWEST, color = dim, style = Kit.type.secondary)
      else -> {
        Text("Scrolled up ·", color = dim, style = Kit.type.secondary)
        LinkText("Newest", link) { following = true }
      }
    }
  }
}

/**
 * One command of the dialog: the head, the command, and the output or the words in its place. Null [tail]: not
 * read yet.
 */
@Composable
private fun BlockView(block: BackgroundBlock, tail: TailRead?, stop: StopLook, codex: Boolean, onStop: () -> Unit) {
  val dim = Kit.colors.inkMuted
  val small = RoundedCornerShape(KitRadius.dp.card)
  Row(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
    Canvas(Modifier.size(Kit.size.icon.dp)) { terminalGlyph(dim) }
    Text(blockHead(block.kind), style = Kit.type.body, maxLines = 1, softWrap = false)
    Spacer(Modifier.weight(1f))
    Text(block.state, color = dim, style = Kit.type.secondary, maxLines = 1, softWrap = false)
    if (block.running) WordButton(stop.text, stopName(1, 0), onStop, enabled = stop.enabled, tip = stop.tip)
  }
  Box(Modifier.fillMaxWidth().background(Kit.colors.surfaceFrame, small).horizontalScroll(rememberScrollState()).padding(horizontal = S.s2, vertical = S.s2)) {
    SelectionContainer { Text(block.command, style = Kit.type.code, maxLines = 1, softWrap = false) }
  }
  val scroll = rememberScrollState()
  val text = (tail as? TailRead.Text)?.text
  val words = if (codex) codexDetailsWords(block.kind, block.running, false, text != null) else null
  // The newest lines are in view after each read.
  LaunchedEffect(text, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
  Box(Modifier.fillMaxWidth().border(KitSpace.stroke, Kit.colors.border, small).heightIn(max = ChatPanelSize.outputHeight).verticalScroll(scroll).padding(horizontal = S.s2, vertical = S.s2)) {
    if (text != null) SelectionContainer { Text(text, color = dim, style = Kit.type.code) }
    else Text(words?.body ?: tail?.let { tailWords(it) }.orEmpty(), color = dim, style = Kit.type.secondary)
  }
  words?.foot?.let { Text(it, color = dim, style = Kit.type.secondary) }
}
