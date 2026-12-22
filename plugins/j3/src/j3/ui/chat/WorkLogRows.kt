package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import j3.agents.FileDiff
import j3.threads.TranscriptItem
import j3.ui.LocalShown
import j3.ui.RowFact
import j3.ui.Shown
import j3.ui.kit.Kit
import j3.ui.kit.KitRadius
import j3.ui.kit.KitRing
import j3.ui.kit.KitRow
import j3.ui.kit.KitSizes
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.KitTooltip
import j3.ui.kit.RING_STEP
import j3.ui.kit.ROW_ACTION_GAP
import j3.ui.kit.RingKind
import j3.ui.kit.rememberRowShown
import j3.ui.kit.rowSelected
import j3.ui.kit.rowText
import j3.ui.kit.shown
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.ui.component.Text

/**
 * Whether a group, a subagent or a step is open. [toggled] is what the user opened and closed by hand. A row that
 * holds something running or waiting for the user is open whatever was clicked.
 */
fun rowOpen(toggled: Map<String, Boolean>, key: String, forcedOpen: Boolean = false): Boolean = forcedOpen || toggled[key] == true

/**
 * Whether a group of steps is open. It is [rowOpen], and for a group that the user did not touch also when one of its
 * steps is open: an open step stays in sight when the next one makes a group of them.
 */
fun groupOpen(toggled: Map<String, Boolean>, row: WorkRow.Group): Boolean =
  rowOpen(toggled, row.key, row.forcedOpen) || (row.key !in toggled && row.steps.any { toggled[it.key] == true })

/** [path] with at most [chars] characters: its middle gives way to `…`, between whole characters. At least the `…` stays. */
fun cutPath(path: String, chars: Int): String {
  if (path.length <= chars) return path
  val room = (chars - 1).coerceAtLeast(0)
  val head = path.take((room + 1) / 2).trimEnd { it.isHighSurrogate() }
  return head + "…" + path.takeLast(room / 2).trimStart { it.isLowSurrogate() }
}

/**
 * Whether the note of a step goes on a line of its own under the step. A short one (`needs you`, `rejected by you`)
 * stands at the right of the line; a long one would take the room of what the step was done to.
 */
fun noteOnOwnLine(note: String?): Boolean = note != null && note.length > NOTE_IN_LINE

private const val NOTE_IN_LINE = 16

/**
 * The rows to open so that the item [itemKey] is on show: every group and subagent it is in, and the step itself,
 * whose one line may have cut off what was looked for. Empty when the item is on show already, or is not in [rows].
 */
fun keysToOpen(rows: List<WorkRow>, itemKey: String): List<String> = path(rows, itemKey).orEmpty()

private fun path(rows: List<WorkRow>, itemKey: String): List<String>? {
  for (row in rows) {
    when (row) {
      is WorkRow.Say -> if (row.item.key == itemKey) return emptyList()
      is WorkRow.Ask -> if (row.item.key == itemKey) return emptyList()
      is WorkRow.Plan -> if (row.item.key == itemKey) return emptyList()
      is WorkRow.Step -> if (row.line.key == itemKey) return listOf(itemKey)
      is WorkRow.Group -> if (row.steps.any { it.key == itemKey }) return listOf(row.key, itemKey)
      is WorkRow.Agent -> {
        if (row.line.key == itemKey) return listOf(itemKey)
        path(row.children, itemKey)?.let { return listOf(row.line.key) + it }
      }
      is WorkRow.Agents -> path(row.agents, itemKey)?.let { return listOf(row.key) + it }
    }
  }
  return null
}

/**
 * What is drawn under a subagent's line: all it did when it is open. Closed, still what a fold never hides: its
 * steps that failed or were rejected.
 */
fun childrenShown(row: WorkRow.Agent, open: Boolean): List<WorkRow> = if (open) row.children else outsideFold(row.children)

/** A step opened in place, and what its Copy links put on the clipboard: the whole text, not the piece that is drawn. */
data class OpenedStep(
  val detail: StepDetail, val copyLabel: String, val command: String, val output: String?, val note: String? = null,
  /** For a command: what the agent says that it is for. */
  val description: String? = null,
  /** For a read and a change of files: the files, at most [OPENED_FILES], and how many [moreFiles] there are. */
  val files: List<OpenedFile> = emptyList(), val moreFiles: Int = 0,
  /** Whether the title says something that the lines of the files do not. */
  val titled: Boolean = true,
  /** Whether the title begins with what the step does to its files, as `Delete` does. */
  val acts: Boolean = false,
  /** Whether the end of the step has the words of a choice of the user. Its row has only [ALLOWED_ALWAYS]. */
  val choice: Boolean = false,
)

/**
 * A file of an opened step: its whole [path] from the top of the folder. The file of the step's [diff] has the lines that
 * it [added] and [removed]. [whole] is the path as the agent gave it, for Copy.
 */
data class OpenedFile(val path: String, val added: Int?, val removed: Int?, val diff: Boolean, val whole: String = path)

/**
 * The box of an opened step. [title] is the command, the thought or the name of the step. It is null when the lines of the
 * files say it. [copy] is the name of the button that copies it, and null with no title. [description] is what a command is for.
 */
data class StepBox(val title: String?, val copy: String?, val description: String? = null)

/**
 * The box of [opened]. It is null when the box has nothing to say: the lines of the files and the row say it all. With
 * [said] the line over the box has said what the command is for, and the box begins with the command. With [named] false
 * the row does not say what was done ([namesAct]), so a title that says it stays.
 */
fun stepBox(opened: OpenedStep, said: Boolean = false, named: Boolean = true): StepBox? {
  val title = opened.detail.command.takeIf { opened.titled || (opened.acts && !named) }
  if (title == null && opened.detail.output == null && opened.note == null && !opened.choice) return null
  return StepBox(title, opened.copyLabel.takeIf { title != null }, opened.description.takeIf { !said })
}

/** The most files that an opened step lists. */
private const val OPENED_FILES = 50

/** Of a call that names more paths than this, the paths after them are counted and not looked at. */
private const val OPENED_PATHS = 1_000

/** The most characters of a path that an opened step draws. */
private const val OPENED_PATH = 4_096

/**
 * The files of [tool], each one once, and how many more there are. The file of its diff stands in its place among
 * them. It is the first one when its place is after the files that are listed.
 */
private fun openedFiles(tool: TranscriptItem.ToolCall, workDir: String?, home: String, counts: (FileDiff) -> Pair<Int, Int>?): Pair<List<OpenedFile>, Int> {
  val changed = tool.diff?.let { shownPath(it.path, workDir, home) }
  val given = LinkedHashMap<String, String>()
  for (path in tool.paths.take(OPENED_PATHS) + listOfNotNull(tool.diff?.path)) given.putIfAbsent(shownPath(path, workDir, home), path)
  val paths = given.keys
  val late = changed != null && paths.indexOf(changed) >= OPENED_FILES
  val listed = (if (late) listOf(changed!!) + (paths - changed) else paths.toList()).take(OPENED_FILES)
  val lines = tool.diff?.let(counts)
  val files = listed.map { path ->
    val own = path == changed
    OpenedFile(plain(visible(path.take(OPENED_PATH)), OPENED_PATH, oneLine = true), lines?.first?.takeIf { own && it > 0 }, lines?.second?.takeIf { own && it > 0 }, own, given.getValue(path))
  }
  return files to paths.size - listed.size + (tool.paths.size - OPENED_PATHS).coerceAtLeast(0)
}

/** [title] of a file step without the word for what is done to the file. A title with no such word is itself. */
private fun withoutAct(title: String): String = title.trim().trim('`').let { bare -> dropWord("$bare ", "Read", "Edit", "Write", "Delete", "Move").trim() }

/**
 * Whether the lines of [files] say all of [title]: after its first word it has only their paths or names, as in
 * `Write docs/a.md`. A title with more, such as the lines that were read, is not said by them.
 */
private fun saidByFiles(title: String, files: List<OpenedFile>, workDir: String?, home: String): Boolean {
  if (files.isEmpty() || title.length > OPENED_PATH) return false
  val rest = withoutAct(title)
  if (rest.isEmpty() || rest.equals("file", ignoreCase = true)) return true
  val paths = files.mapTo(HashSet()) { shownPath(it.whole, workDir, home) }
  val names = paths.mapTo(HashSet()) { fileName(it) }
  return rest.split(", ").all { part -> part.trim('`').let { it in names || shownPath(it, workDir, home) in paths } }
}

/**
 * What the step [key] of [items] shows when opened; null when it is neither a tool call nor a thought. The files are
 * said from [workDir] and [home], as [shownPath] says them, and [counts] gives the lines of a diff.
 */
fun openedStep(
  items: List<TranscriptItem>, key: String, workDir: String? = null, home: String = "", counts: (FileDiff) -> Pair<Int, Int>? = ::lineCounts,
): OpenedStep? = when (val item = items.firstOrNull { it.key == key }) {
  is TranscriptItem.ToolCall -> {
    val permission = items.lastOrNull { it is TranscriptItem.Permission && it.resolved && it.toolCallKey == key } as? TranscriptItem.Permission
    val kind = stepKind(item.kind)
    val (files, more) = if (kind == StepKind.READ || kind == StepKind.EDIT) openedFiles(item, workDir, home, counts) else emptyList<OpenedFile>() to 0
    OpenedStep(stepDetail(item, permission), if (kind == StepKind.COMMAND) "Copy command" else "Copy", item.title, item.output?.takeIf { it.isNotEmpty() }, item.diff?.takeIf { it.tooLarge }?.let { TOO_LARGE_TEXT },
               description = item.description?.takeIf { kind == StepKind.COMMAND }?.let { shownDescription(it) }, files = files, moreFiles = more,
               titled = !saidByFiles(item.title, files, workDir, home), acts = files.isNotEmpty() && item.title.length <= OPENED_PATH && withoutAct(item.title) != item.title.trim().trim('`'),
               choice = permission?.let { permissionNote(it) } == ALLOWED_ALWAYS)
  }
  is TranscriptItem.Thought -> OpenedStep(StepDetail(plain(item.text, 8_000, oneLine = false), null, 0, ""), "Copy", item.text, null)
  else -> null
}

/** The skill the step [key] of [items] loaded, as the agent names it; null when the step loaded none. */
fun skillOfStep(items: List<TranscriptItem>, key: String): String? =
  (items.firstOrNull { it.key == key } as? TranscriptItem.ToolCall)?.let { j3.threads.skillName(it) }

/**
 * Line counts of the diffs already seen, so a diff is compared once and not with every look at the transcript.
 * A diff is known by identity and held weakly: when its chat lets it go, its entry goes too.
 */
internal class LineCounts {
  private class Entry(diff: FileDiff, queue: java.lang.ref.ReferenceQueue<FileDiff>, val counts: Pair<Int, Int>?) : java.lang.ref.WeakReference<FileDiff>(diff, queue) {
    val hash = System.identityHashCode(diff)
  }

  private val known = HashMap<Int, MutableList<Entry>>()
  private val gone = java.lang.ref.ReferenceQueue<FileDiff>()

  /** The number of diffs held now. */
  val size: Int get() {
    purge()
    return known.values.sumOf { it.size }
  }

  private fun purge() {
    while (true) {
      val entry = gone.poll() as? Entry ?: return
      known[entry.hash]?.let { list ->
        list.remove(entry)
        if (list.isEmpty()) known.remove(entry.hash)
      }
    }
  }

  fun of(diff: FileDiff): Pair<Int, Int>? {
    purge()
    val hash = System.identityHashCode(diff)
    known[hash]?.firstOrNull { it.get() === diff }?.let { return it.counts }
    val counts = lineCounts(diff)
    known.getOrPut(hash) { ArrayList(1) } += Entry(diff, gone, counts)
    return counts
  }
}

/**
 * What a dev run does with the work log of a thread. [open] is the id of the thread and the keys of the rows to open:
 * the rows of the value before are closed again. [shown] are the keys of the rows that are drawn as under the pointer.
 */
internal object WorkLogDev {
  val open = kotlinx.coroutines.flow.MutableStateFlow<Pair<String, Set<String>>?>(null)
  val shown = kotlinx.coroutines.flow.MutableStateFlow(emptySet<String>())
}

internal class StepRequest(val key: String) {
  var shown = false
}

internal val LocalStepRequest = androidx.compose.runtime.compositionLocalOf<StepRequest?> { null }

@Composable
private fun Modifier.showStep(key: String?): Modifier {
  val request = LocalStepRequest.current?.takeIf { it.key == key } ?: return this
  val requester = remember { BringIntoViewRequester() }
  androidx.compose.runtime.LaunchedEffect(request) {
    if (!request.shown) {
      request.shown = true
      requester.bringIntoView()
    }
  }
  return bringIntoViewRequester(requester)
}

private class LogContext(
  val block: ChatBlock.Activity, val toggled: MutableMap<String, Boolean>, val onOpenDiff: (FileDiff) -> Unit,
  val item: @Composable (TranscriptItem) -> Unit,
  val workDir: String?, val onOpenFile: ((java.nio.file.Path) -> Unit)?, val counts: (FileDiff) -> Pair<Int, Int>?,
  /** How wide the rows are, in dp, and what measures their texts. */
  val width: Int, val measurer: TextMeasurer,
  /** The calls whose ring is in Running now. */
  val pinned: Set<String> = emptySet(),
) {
  /** A narrow row has no room for a note beside its time. */
  val narrow: Boolean get() = width < NARROW

  /** The same for the rows that stand [WORDS_EDGE] further in. */
  fun inset(): LogContext = LogContext(block, toggled, onOpenDiff, item, workDir, onOpenFile, counts, width - WORDS_EDGE, measurer, pinned)
}

/** A row narrower than this, in dp, is narrow. */
private const val NARROW = 480

/** How far the words of a row stand from the left edge of the column, in dp. What a row opens stands there too. */
private const val WORDS_EDGE = KitSizes.ICON + KitSpace.s2

/** The side of the mark at the right of a row that opens, in dp. */
private const val MARK = KitSpace.s3

private const val THOUGHT_DRAWN = 20_000

/**
 * How the step [key] of the turn's work [steps] stands for the card of its result; null when it has none to show:
 * it is no tool call, or was refused. [running] is whether the turn of these steps runs.
 */
fun evidenceEnd(steps: List<TranscriptItem>, key: String, running: Boolean): Pair<TranscriptItem.ToolCall, j3.actions.RunEnd>? {
  val tool = steps.firstOrNull { it.key == key } as? TranscriptItem.ToolCall ?: return null
  val permission = steps.lastOrNull { it is TranscriptItem.Permission && it.resolved && it.toolCallKey == key } as? TranscriptItem.Permission
  return runEndOf(tool, permission, running)?.let { tool to it }
}

/**
 * One turn's work: a line over it, and under it the rows. Folded, only what must not be hidden stays: a request
 * that waits, and steps that failed or were rejected.
 *
 * The rows are worked out here and remembered until the block changes. That is cheap enough for the UI thread: the
 * model looks at a bounded piece of each text, and reads no file. While the turn runs they are worked out once a
 * second as well, for the clocks.
 */
@Composable
internal fun WorkLogView(
  block: ChatBlock.Activity, open: Boolean, onToggle: () -> Unit, elapsed: Long?, workDir: String?,
  toggled: MutableMap<String, Boolean>, onOpenDiff: (FileDiff) -> Unit, onOpenFile: ((java.nio.file.Path) -> Unit)? = null,
  /** The commands the project declares: a step that ran one with a kind has j3's card of its result under it. */
  declared: List<j3.actions.ProjectScript> = emptyList(),
  /** The end time at the right of the head: see [turnEndTime]. */
  endTime: String? = null,
  /** The background subagents of the thread, by the key of the call that started each: see [subagentsBehind]. */
  behind: Map<String, BackgroundRow> = emptyMap(),
  /** The calls that Running now shows: their mark turns there, so a line of one, brought back by Show in chat, keeps its icon. */
  pinned: Set<String> = emptySet(),
  item: @Composable (TranscriptItem) -> Unit,
) {
  val counts = remember { LineCounts() }
  // The seconds of a step of a background subagent that is at work when no turn runs: [elapsed] does not count then.
  val ticks = remember { androidx.compose.runtime.mutableLongStateOf(0) }
  val log = remember(block.steps, block.running, if (block.running) elapsed else null, workDir, declared, behind, ticks.longValue) {
    workLog(block.steps, workDir, System.getProperty("user.home").orEmpty(), System.currentTimeMillis(), block.running, counts::of, declared, behind)
  }
  val ticking = !block.running && clockShown(log.second, open)
  androidx.compose.runtime.LaunchedEffect(ticking) {
    while (ticking) {
      kotlinx.coroutines.delay(1_000)
      ticks.longValue++
    }
  }
  val dim = Kit.colors.inkMuted
  val rule = Kit.colors.border
  val measurer = rememberTextMeasurer()
  Column(Modifier.fillMaxWidth()) {
    val steps = stepCount(log.second)
    val head = turnHead(block.turn, block.continued, steps, block.running, elapsed, block.seconds, log.first.said, open)
    val tip = turnHeadTip(block.turn, block.continued, steps, block.running, elapsed, block.seconds, log.first.said, open)
    val spoken = listOfNotNull(block.agent?.name, turnHeadSpoken(head, tip)).joinToString(". ")
    // The line stands for all the work under it, and is ruled off from the rows, or from what the agent said after it.
    Row(
      Modifier.fillMaxWidth().clickable(onClick = onToggle)
        .semantics(mergeDescendants = true) { contentDescription = spoken; role = Role.Button }
        .drawBehind { drawLine(rule, Offset(0f, size.height - KitSpace.stroke.toPx() / 2), Offset(size.width, size.height - KitSpace.stroke.toPx() / 2), KitSpace.stroke.toPx()) }
        .padding(vertical = S.s1),
      horizontalArrangement = Arrangement.spacedBy(S.s2),
    ) {
      // A long line goes on a second line when the column is too narrow for it: nothing is cut off at the right.
      val line: @Composable () -> Unit = {
        Row(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
          LineIcon(if (open) WorkIcons.DOWN else WorkIcons.RIGHT, dim)
          val agent = block.agent
          if (agent == null) Text(head, color = dim, style = Kit.type.secondary)
          else {
            j3.ui.kit.AgentBadge(agent.id, agent.name, size = j3.ui.kit.BadgeSize.Inline)
            Text(androidx.compose.ui.text.buildAnnotatedString {
              pushStyle(androidx.compose.ui.text.SpanStyle(color = Kit.colors.ink))
              append(agent.name)
              pop()
              append(" · $head")
            }, color = dim, style = Kit.type.secondary)
          }
        }
      }
      Box(Modifier.weight(1f)) { if (tip == null) line() else KitTooltip(tip) { line() } }
      if (endTime != null) Text(endTime, color = dim, style = Kit.type.secondary, maxLines = 1)
    }
    val rows = if (open) log.second else outsideFold(log.second)
    if (rows.isNotEmpty()) BoxWithConstraints(Modifier.fillMaxWidth().padding(top = S.s1_5)) {
      Rows(rows, LogContext(block, toggled, onOpenDiff, item, workDir, onOpenFile, counts::of, maxWidth.value.toInt(), measurer, pinned))
    }
  }
}

/** The [rows], one under the other. Each has its key, so it keeps its state when a running turn adds rows. */
@Composable
private fun Rows(rows: List<WorkRow>, context: LogContext, modifier: Modifier = Modifier) {
  Column(modifier.fillMaxWidth()) {
    for (row in rows) key(workRowKey(row)) { WorkRowView(row, context) }
  }
}

@Composable
private fun WorkRowView(row: WorkRow, context: LogContext) {
  DevShown(workRowKey(row)) { WorkRowDrawn(row, context) }
}

/** Draws [content] as under the pointer when a dev run asks for it by its [key] ([WorkLogDev.shown]). */
@Composable
private fun DevShown(key: String, content: @Composable () -> Unit) {
  val shown by WorkLogDev.shown.collectAsState()
  if (key in shown) CompositionLocalProvider(LocalShown provides Shown(hovered = true), content = content) else content()
}

@Composable
private fun WorkRowDrawn(row: WorkRow, context: LogContext) {
  val toggled = context.toggled
  when (row) {
    is WorkRow.Say -> SayRow(row.item)
    is WorkRow.Ask -> Box(Modifier.padding(vertical = S.s1_5)) { context.item(row.item) }
    is WorkRow.Plan -> Box(Modifier.padding(start = WORDS_EDGE.dp, top = S.s1, bottom = S.s1)) { context.item(row.item) }
    is WorkRow.Step -> StepView(row.line, context)
    is WorkRow.Group -> {
      val open = groupOpen(toggled, row)
      WorkLine(groupWords(row), open, context) { toggled[row.key] = !open }
      if (open) Column(Modifier.padding(start = WORDS_EDGE.dp)) {
        val inset = context.inset()
        val lines = remember(row) { openedLines(row) }
        for ((at, line) in lines.withIndex()) key(line.key) { GroupLine(line, row.steps[at], inset) }
      }
    }
    is WorkRow.Agents -> {
      val open = agentsOpen(toggled, row)
      // One line for them all: thirty subagents are thirty rows only when it is opened.
      WorkLine(agentsWords(row), open, context) { toggled[row.key] = !open }
      // Closed, the ones that failed or hold a failed step still stand under the line.
      val shown = agentsShown(row, open)
      if (shown.isNotEmpty()) Rows(shown, context.inset(), Modifier.padding(start = WORDS_EDGE.dp))
    }
    is WorkRow.Agent -> {
      val open = rowOpen(toggled, row.line.key, row.forcedOpen)
      WorkLine(agentWords(row, context.narrow), open, context, callKey = row.line.key) { toggled[row.line.key] = !open }
      val allKey = answerKey(row)
      val all = toggled[allKey] == true
      val opened = if (open) remember(row, all) { openedAgent(row, all) } else null
      val children = opened?.children ?: childrenShown(row, open = false)
      if (children.isNotEmpty()) Rows(children, context.inset(), Modifier.padding(start = WORDS_EDGE.dp))
      if (opened?.answer != null) DevShown(allKey) { AgentAnswer(opened, all, row.line.key) { toggled[allKey] = !all } }
    }
  }
}

/**
 * What the agent says between two steps: small Markdown at the edge of the words of the rows. Its actions are those of
 * an answer ([agentRowOffer]). They stand at the right of its first line, in room that the text keeps free
 * ([noteGutter]). They are always composed, so the Tab key reaches them, and are clear until the pointer or the keyboard is on the note.
 */
@Composable
private fun SayRow(item: TranscriptItem.AgentMessage) {
  val source = remember { MutableInteractionSource() }
  val under by source.collectIsHoveredAsState()
  val hovered = LocalShown.current?.hovered ?: under
  var focused by remember { mutableStateOf(false) }
  val sendTo = LocalSendTo.current != null && item.text.isNotBlank()
  val all = agentRowOffer(hovered = true, focused = true, sendTo = sendTo)
  val shown = agentRowOffer(hovered, focused, sendTo).isNotEmpty()
  Row(Modifier.fillMaxWidth().hoverable(source).onFocusChanged { focused = it.hasFocus }.padding(start = WORDS_EDGE.dp, top = S.s1_5, bottom = S.s1_5)) {
    MarkdownMessage(item.text, Modifier.weight(1f), note = true)
    Row(
      Modifier.width(noteGutter(all.size).dp).height(NOTE_ACTION.dp).alpha(if (shown) 1f else 0f),
      horizontalArrangement = Arrangement.spacedBy(NOTE_ACTION_GAP.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
      DisableSelection {
        if (RowAction.COPY in all) CopyButton({ item.text }, iconOnly = true, size = NOTE_ACTION.dp)
        if (RowAction.SEND in all) SendButtons(item.text, item.key, size = NOTE_ACTION.dp)
      }
    }
  }
}

@Composable
private fun StepRow(tip: String?, content: @Composable () -> Unit) {
  if (tip == null) content() else KitTooltip(tip) { content() }
}

/**
 * One row of the log: [words] in a [KitRow]. [open] is whether it is open, null for a row that opens nothing in place.
 * The row goes [KitSpace.s2] past the column at each side, so its icon begins at the x of the head. A note that has
 * no room in the row and `no output for 5m` are lines under it. [link] draws the rest as a link, and [onOpenDiff] is
 * what its action `Diff` does.
 *
 * While the call of the row runs ([RowWords.live]), the kit's ring of 12 stands in the slot of the icon, in the same ink
 * (board #74 M1). It turns, and holds still under the pointer, with the focus in the row and while a word of the row is
 * selected. A call that Running now shows has its ring there and its icon here. The icon comes back when the call ends; the slot is the same, so no word moves. [callKey] is the call.
 */
@Composable
private fun WorkLine(words: RowWords, open: Boolean?, context: LogContext, link: Boolean = false, stepKey: String? = null, callKey: String? = stepKey, onOpenDiff: (() -> Unit)? = null, onClick: (() -> Unit)?) {
  val quiet = Kit.colors.inkMuted
  val (name, tail) = fittedWords(words, context, link, hasDiff = onOpenDiff != null)
  val state = rememberRowShown()
  // Only a row that runs reads what is selected.
  val ring = callKey?.takeIf { words.live && words.mark == null && it !in context.pinned }
  StepRow(words.tip) {
    KitRow(
      name = name, modifier = Modifier.pastColumn().showStep(stepKey), tail = tail, state = state, leadSaid = liveSaid(words), textKey = ring, fact = words.fact, factTone = words.tone, strong = words.strong,
      actions = onOpenDiff?.let { { DiffLink(it) } },
      trailing = {
        if (open == null) Spacer(Modifier.size(MARK.dp))
        else LineIcon(if (open) WorkIcons.DOWN else WorkIcons.RIGHT, quiet, size = MARK.toFloat())
      },
      lead = {
        if (words.mark != null) PluginMark(words.mark)
        else if (ring != null) {
          val shown = state.shown()
          KitRing(RingKind.Live, quiet, RING_STEP, turning = true, frozen = shown.over || shown.ring || shown.inside || rowSelected(ring), identity = ring)
        }
        else LineIcon(rowIcon(words.icon), quiet)
      },
      expanded = open, onClick = onClick,
    )
  }
  // `needs you` has the colour of a wait also where it has no room in the row.
  words.under?.let { UnderRow(it, if (words.underBad) Kit.colors.danger else if (words.tone == RowFact.ASK) Kit.colors.warning else quiet, textKey = ring) }
  // One quiet mark for a command that has said nothing for five minutes, as the board `Waiting` draws it. j3 does nothing else about it.
  words.quiet?.let { UnderRow(it, Kit.colors.warning, textKey = ring) }
}

/** The row stands [KitSpace.s2] out of the column at each side. The room that it takes stays that of the column. */
private fun Modifier.pastColumn(): Modifier = layout { measurable, constraints ->
  val out = S.s2.roundToPx()
  val row = measurable.measure(constraints.offset(horizontal = 2 * out))
  layout(row.width - 2 * out, row.height) { row.place(-out, 0) }
}

/** A line of small text under a row, [start] from the edge of the row: where its words are. */
@Composable
private fun UnderRow(text: String, color: Color, start: Int = WORDS_EDGE, textKey: String? = null) {
  Text(if (textKey == null) AnnotatedString(text) else rowText(textKey, text), color = color, style = Kit.type.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = start.dp, bottom = S.s1))
}

/** The link that opens the diff of a step. */
@Composable
private fun DiffLink(onOpen: () -> Unit) {
  DisableSelection {
    Text(DIFF, color = Kit.colors.link, style = Kit.type.secondary, maxLines = 1, softWrap = false, modifier = Modifier.clickable(role = Role.Button, onClick = onOpen))
  }
}

private const val DIFF = "Diff"

/** The mark of a plugin that j3 knows, such as `Cx`, in the box of the icon. */
@Composable
private fun PluginMark(mark: String) {
  Box(Modifier.size(maxOf(KitSizes.ICON, Kit.px.badge.size * 2).dp).border(KitSpace.stroke, Kit.colors.borderStrong, RoundedCornerShape(KitRadius.dp.control)), contentAlignment = Alignment.Center) {
    Text(mark, color = Kit.colors.inkMuted, style = Kit.type.badge, maxLines = 1, softWrap = false)
  }
}

/**
 * The name and the tail of the row of [words], cut as [fittedRest] and [fittedFile] cut them for the room of the row. Only
 * the tail of a subagent and that of a file are measured. A step in a list of hundreds has no cost here.
 */
@Composable
private fun fittedWords(words: RowWords, context: LogContext, link: Boolean, hasDiff: Boolean): Pair<AnnotatedString, AnnotatedString> {
  val colors = TailColors(Kit.colors.ink, Kit.colors.inkMuted, Kit.colors.link, Kit.colors.success, Kit.colors.danger, Kit.colors.danger)
  val type = Kit.type
  val density = LocalDensity.current
  return remember(words, context.width, link, hasDiff, colors, type, density) {
    fun wide(text: String, style: TextStyle = type.secondary): Int =
      if (text.isEmpty()) 0 else context.measurer.measure(text, style, maxLines = 1, softWrap = false).size.width
    fun px(dp: Int) = with(density) { dp.dp.roundToPx() }
    val file = words.mono.isNotEmpty() && words.tip != null
    if (!file && words.state.isEmpty()) return@remember AnnotatedString(words.words) to tailOf(words, words.mono, words.rest, colors, link, type.code.toSpanStyle())
    // `Diff` can stand in place of the fact: the wider of the two is the end of the row.
    val fact = maxOf(wide(words.fact, type.secondaryTnum), if (hasDiff) wide(DIFF) else 0)
    val end = px(MARK) + if (fact > 0) fact + px(QUIET_ROW_END_GAP) else 0
    fun room(name: String) = tailRoom(px(context.width + 2 * KitSpace.s2), wide(name, type.body), end, px(KitSpace.s2), px(KitSizes.ICON), px(KitSpace.s2))
    if (file) {
      val room = room(words.words)
      val counts = countsSaid(words)
      val fitted = fittedFile(words.mono, words.rest, counts, fits = { text ->
        // The name is in a monospace font, and what follows it is not.
        val after = listOf(words.rest, counts).filter { it.isNotEmpty() }.joinToString(" ").takeIf { it.isNotEmpty() && text.endsWith(" $it") } ?: counts.takeIf { it.isNotEmpty() && text.endsWith(" $it") }
        val name = if (after == null) text else text.removeSuffix(" $after")
        wide(name, type.code) + (if (after == null) 0 else wide(" $after")) <= room
      })
      return@remember AnnotatedString(words.words) to tailOf(words, fitted.name, fitted.rest, colors, link, type.code.toSpanStyle())
    }
    // A long name of a plugin gives way to the state: how a check stands is never cut.
    val state = fittedRest("", words.state) { true }
    val name = j3.ui.right.cutEnd(words.words) { wide(state) <= room(it) }.ifEmpty { words.words }
    val room = room(name)
    val tail = fittedRest(words.rest, words.state) { wide(it) <= room }
    val before = tail.removeSuffix(words.state)
    AnnotatedString(name) to buildAnnotatedString {
      withStyle(SpanStyle(color = colors.dim)) { append(before) }
      withStyle(SpanStyle(color = if (words.stateBad) colors.bad else colors.text)) { append(words.state) }
    }
  }
}

/** The room between the fact of a quiet row and the mark after it, in dp. */
private const val QUIET_ROW_END_GAP = ROW_ACTION_GAP

private data class TailColors(val text: Color, val dim: Color, val link: Color, val added: Color, val removed: Color, val bad: Color)

/** `+150 −2`: the lines that the step of [words] added and removed. Empty when it has none. */
private fun countsSaid(words: RowWords): String = listOfNotNull(words.added?.let { "+$it" }, words.removed?.let { "−$it" }).joinToString(" ")

/** The tail of a step: [mono] in a monospace font, [rest], and the lines that it added and removed. */
private fun tailOf(words: RowWords, mono: String, rest: String, colors: TailColors, link: Boolean, code: SpanStyle): AnnotatedString = buildAnnotatedString {
  fun part(text: String, style: SpanStyle) {
    if (text.isEmpty()) return
    if (length > 0) append(" ")
    withStyle(style) { append(text) }
  }
  part(mono, code.copy(color = colors.dim))
  part(rest, SpanStyle(color = if (link) colors.link else colors.dim))
  words.added?.let { part("+$it", SpanStyle(color = colors.added)) }
  words.removed?.let { part("−$it", SpanStyle(color = colors.removed)) }
}

/**
 * The answer of an [opened] subagent, whose call is [key]: small Markdown at the edge of the words of its row. The line
 * under it is always one row high. When there is [OpenedAgent.more], it begins with a link. The link does
 * [onAll]: it shows all of the answer, or only its first lines. The actions of an answer ([agentRowOffer]) are after the
 * link. They are always composed, so the Tab key reaches them. They can be seen while the pointer or the keyboard is on
 * the answer.
 */
@Composable
private fun AgentAnswer(opened: OpenedAgent, all: Boolean, key: String, onAll: () -> Unit) {
  val answer = opened.answer ?: return
  val whole = opened.whole ?: return
  val source = remember { MutableInteractionSource() }
  val under by source.collectIsHoveredAsState()
  val hovered = LocalShown.current?.hovered ?: under
  var focused by remember { mutableStateOf(false) }
  val sendTo = LocalSendTo.current != null && whole.isNotBlank()
  val offer = agentRowOffer(hovered = true, focused = true, sendTo = sendTo)
  val shown = agentRowOffer(hovered, focused, sendTo).isNotEmpty()
  Column(Modifier.fillMaxWidth().hoverable(source).onFocusChanged { focused = it.hasFocus }.padding(start = WORDS_EDGE.dp, top = S.s1_5)) {
    MarkdownMessage(answer, note = true)
    if (opened.cut) Text("The rest is not drawn here. Copy has all of it.", color = Kit.colors.inkMuted, style = Kit.type.secondary, modifier = Modifier.padding(top = S.s1))
    DisableSelection {
      Row(Modifier.height(Kit.size.row1.dp), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
        if (opened.more) {
          Text(if (all) "Show less" else "Show all", color = Kit.colors.link, style = Kit.type.secondary, maxLines = 1, softWrap = false,
               modifier = Modifier.clickable(role = Role.Button, onClick = onAll))
        }
        Row(Modifier.alpha(if (shown) 1f else 0f), horizontalArrangement = Arrangement.spacedBy(S.s0_5), verticalAlignment = Alignment.CenterVertically) {
          if (RowAction.COPY in offer) CopyButton({ whole }, iconOnly = true)
          // What a check or a subagent answered can go to another thread, through the user's own send there.
          if (RowAction.SEND in offer) SendButtons(whole, key)
        }
      }
    }
  }
}

/**
 * One step of an opened group: what it is for and then the command, or the file, or what was searched. It has no icon, so
 * it begins at the words of the group. A click opens the step under it. The note of a request stands here as on a row.
 */
@Composable
private fun GroupLine(line: OpenedLine, step: StepLine, context: LogContext) {
  val open = rowOpen(context.toggled, line.key)
  val quiet = Kit.colors.inkMuted
  val dim = Kit.colors.inkMuted
  val mono = Kit.type.code.toSpanStyle()
  val words = stepWords(step, context.narrow)
  val diff = diffOf(step, context)
  StepRow(line.tip) {
    KitRow(
      modifier = Modifier.pastColumn().showStep(step.key),
      name = if (line.said.isNotEmpty()) AnnotatedString(line.said) else if (line.mono.isNotEmpty()) AnnotatedString(line.mono, mono) else AnnotatedString(line.rest),
      tail = if (line.said.isNotEmpty()) AnnotatedString(line.mono, mono.copy(color = dim)) else if (line.mono.isNotEmpty()) AnnotatedString(line.rest, SpanStyle(color = dim)) else AnnotatedString(""),
      fact = words.fact, factTone = words.tone, strong = line.said.isNotEmpty(),
      actions = diff?.let { { DiffLink { context.onOpenDiff(it) } } },
      trailing = { LineIcon(if (open) WorkIcons.DOWN else WorkIcons.RIGHT, quiet, size = MARK.toFloat()) }, expanded = open,
      onClick = { context.toggled[line.key] = !open },
    )
  }
  words.under?.let { UnderRow(it, quiet, start = 0) }
  if (open) StepBody(step, context, start = 0, said = line.said.isNotEmpty())
}

/** The diff that the step of [line] carries; null when it has none to open. */
private fun diffOf(line: StepLine, context: LogContext): FileDiff? =
  if (line.canOpenDiff) (context.block.steps.firstOrNull { it.key == line.key } as? TranscriptItem.ToolCall)?.diff else null

/** A step's line, and under it, when it is open, the whole of it. */
@Composable
private fun StepView(line: StepLine, context: LogContext) {
  val open = rowOpen(context.toggled, line.key)
  val diff = diffOf(line, context)
  // The file of a skill is looked for off the UI thread; the row is a link only when it was found.
  val skill = if (line.kind == StepKind.SKILL && context.onOpenFile != null) remember(context.block.steps, line.key) { skillOfStep(context.block.steps, line.key) } else null
  // The file is kept with the skill and the folder it was looked up for: after a change of either, the row is no
  // link until the new lookup is in, and never a link to the file of the name before.
  val asked = skill to context.workDir
  val looked by produceState<Pair<Pair<String?, String?>, java.nio.file.Path?>?>(null, skill, context.workDir) {
    value = null
    value = asked to if (skill == null) null else withContext(Dispatchers.IO) {
      runCatching { j3.threads.skillFile(skill, java.nio.file.Path.of(System.getProperty("user.home")), context.workDir?.let { java.nio.file.Path.of(it) }) }.getOrNull()
    }
  }
  val found = looked?.takeIf { it.first == asked }?.second
  // A skill whose file was found opens that file, and nothing under the row.
  WorkLine(
    stepWords(line, context.narrow), open = rowExpanded(line.opens, elsewhere = found != null, open), context, link = found != null, stepKey = line.key,
    onOpenDiff = diff?.let { { context.onOpenDiff(it) } },
    onClick = if (found != null) ({ context.onOpenFile?.invoke(found) }) else if (line.opens) ({ context.toggled[line.key] = !open }) else null,
  )
  // j3's own card of the result of a command the project declared, under the step: `Output` opens the step.
  line.evidence?.let { command ->
    val stands = remember(context.block.steps, line.key, context.block.running) { evidenceEnd(context.block.steps, line.key, context.block.running) }
    if (stands != null) EvidenceCardView(stands.first, command, stands.second, Modifier.padding(start = WORDS_EDGE.dp, top = S.s0_5, bottom = S.s1)) { context.toggled[line.key] = true }
  }
  if (open) StepBody(line, context, start = WORDS_EDGE)
}

/**
 * The whole of an open step, [start] in from the edge of its row: its files with their lines and the diff, and then the box
 * with what it is for, the command, its output, how it ended and what can be copied. A step whose files and row say it all
 * has no box. With [said] the line of the step has said what it is for ([stepBox]).
 */
@Composable
private fun StepBody(line: StepLine, context: LogContext, start: Int, said: Boolean = false) {
  val opened = remember(context.block.steps, line.key, context.workDir) {
    openedStep(context.block.steps, line.key, context.workDir, System.getProperty("user.home").orEmpty(), context.counts)
  } ?: return
  val dim = Kit.colors.inkMuted
  if (opened.files.isNotEmpty()) Column(Modifier.padding(start = start.dp, bottom = S.s1)) {
    for (file in opened.files) FileLine(file, context, context.width - start, if (file.diff) diffOf(line, context) else null)
    if (opened.moreFiles > 0) Text("and ${opened.moreFiles} more", color = dim, style = Kit.type.secondary)
  }
  val box = stepBox(opened, said, namesAct(line)) ?: return
  Column(
    Modifier.padding(start = start.dp, bottom = S.s1).fillMaxWidth().background(Kit.colors.surfaceFrame, RoundedCornerShape(KitRadius.dp.card))
      .border(KitSpace.stroke, Kit.colors.border, RoundedCornerShape(KitRadius.dp.card)).padding(S.s2),
    verticalArrangement = Arrangement.spacedBy(S.s1_5),
  ) {
    box.description?.let { Text(it, style = Kit.type.body) }
    // A thought is the agent's own text: drawn as markdown. A command is a command.
    if (line.kind == StepKind.THOUGHT) MarkdownMessage(opened.command.take(THOUGHT_DRAWN)) else box.title?.let { Text(it, style = Kit.type.code) }
    opened.note?.let { Text(it, color = dim, style = Kit.type.secondary) }
    opened.detail.output?.let { output ->
      // The lines shown are the last ones: what is left out is above them.
      if (opened.detail.moreLines > 0) Text("… ${opened.detail.moreLines} more lines", color = dim, style = Kit.type.secondary)
      if (opened.detail.moreLines < 0) Text("… more lines above", color = dim, style = Kit.type.secondary)
      Text(output, style = Kit.type.code, color = dim)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(S.s3), verticalAlignment = Alignment.CenterVertically) {
      Text(opened.detail.footer, color = dim, style = Kit.type.secondary, modifier = Modifier.weight(1f))
      DisableSelection {
        box.copy?.let { CopyButton({ opened.command }, label = it) }
        opened.output?.let { output -> CopyButton({ output }, label = "Copy output") }
      }
    }
  }
}

/**
 * A file of an open step in [width] dp: its path, whole in the tooltip, the lines that were added and removed, and `Diff`.
 * `Copy path` after them is clear until the pointer or the keyboard is on the line.
 */
@Composable
private fun FileLine(file: OpenedFile, context: LogContext, width: Int, diff: FileDiff?) {
  val style = Kit.type.code
  val density = LocalDensity.current
  val source = remember { MutableInteractionSource() }
  val under by source.collectIsHoveredAsState()
  val hovered = LocalShown.current?.hovered ?: under
  var focused by remember { mutableStateOf(false) }
  // Each letter of a monospace font is as wide as the next one, so the room is a count of letters.
  val shown = remember(file, width, style, density) {
    val letter = context.measurer.measure("0".repeat(10), style, maxLines = 1, softWrap = false).size.width / 10f
    val room = width - NOTE_ACTION - FILE_GAP - if (file.diff) FILE_FACTS else 0
    cutPath(file.path, ((with(density) { room.dp.toPx() }) / letter).toInt())
  }
  Row(
    Modifier.fillMaxWidth().hoverable(source).onFocusChanged { focused = it.hasFocus },
    horizontalArrangement = Arrangement.spacedBy(FILE_GAP.dp), verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.weight(1f, fill = false)) {
      KitTooltip(file.path) {
        Text(shown, style = style, color = Kit.colors.inkMuted, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
      }
    }
    file.added?.let { Text("+$it", color = Kit.colors.success, style = Kit.type.secondary, maxLines = 1, softWrap = false) }
    file.removed?.let { Text("−$it", color = Kit.colors.danger, style = Kit.type.secondary, maxLines = 1, softWrap = false) }
    if (diff != null) DiffLink { context.onOpenDiff(diff) }
    DisableSelection { CopyButton({ file.whole }, Modifier.alpha(if (hovered || focused) 1f else 0f), label = "Copy path", iconOnly = true, size = NOTE_ACTION.dp) }
  }
}

/** The room beside the path of a file for its lines and `Diff`, in dp. */
private const val FILE_FACTS = 110

/** The room between the parts of the line of a file, in dp. */
private const val FILE_GAP = KitSpace.s1_5
