package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.text.font.FontStyle
import j3.ui.J3Palette
import j3.ui.LocalShown
import j3.ui.Shown
import j3.ui.ThemeKeys
import j3.ui.shadeColor
import j3.ui.themeColor
import j3.agents.FileDiff
import j3.threads.TranscriptItem
import j3.ui.ThreadStatus
import j3.ui.statusColor
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text

/**
 * Whether a group, a subagent or a step is open. [toggled] is what the user opened and closed by hand. A row that
 * holds something running or waiting for the user is open whatever was clicked.
 */
fun rowOpen(toggled: Map<String, Boolean>, key: String, forcedOpen: Boolean = false): Boolean = forcedOpen || toggled[key] == true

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
)

/** A file of an opened step: its whole [path] from the top of the folder. The file of the step's [diff] has the lines that it [added] and [removed]. */
data class OpenedFile(val path: String, val added: Int?, val removed: Int?, val diff: Boolean)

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
  val paths = tool.paths.take(OPENED_PATHS).mapTo(LinkedHashSet()) { shownPath(it, workDir, home) }
  if (changed != null) paths += changed
  val late = changed != null && paths.indexOf(changed) >= OPENED_FILES
  val listed = (if (late) listOf(changed!!) + (paths - changed) else paths.toList()).take(OPENED_FILES)
  val lines = tool.diff?.let(counts)
  val files = listed.map { path ->
    val own = path == changed
    OpenedFile(plain(visible(path.take(OPENED_PATH)), OPENED_PATH, oneLine = true), lines?.first?.takeIf { own && it > 0 }, lines?.second?.takeIf { own && it > 0 }, own)
  }
  return files to paths.size - listed.size + (tool.paths.size - OPENED_PATHS).coerceAtLeast(0)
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
    OpenedStep(stepDetail(item, permission), "Copy command", item.title, item.output?.takeIf { it.isNotEmpty() }, item.diff?.takeIf { it.tooLarge }?.let { TOO_LARGE_TEXT },
               description = item.description?.takeIf { kind == StepKind.COMMAND }?.let { shownDescription(it) }, files = files, moreFiles = more)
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

/** The key by which a dev run names [row]: that of its item, its line or its group. */
internal fun devRowKey(row: WorkRow): String = when (row) {
  is WorkRow.Say -> row.item.key
  is WorkRow.Ask -> row.item.key
  is WorkRow.Plan -> row.item.key
  is WorkRow.Step -> row.line.key
  is WorkRow.Agent -> row.line.key
  is WorkRow.Group -> row.key
  is WorkRow.Agents -> row.key
}

private class LogContext(
  val block: ChatBlock.Activity, val toggled: MutableMap<String, Boolean>, val onOpenDiff: (FileDiff) -> Unit,
  val item: @Composable (TranscriptItem) -> Unit,
  val workDir: String? = null, val onOpenFile: ((java.nio.file.Path) -> Unit)? = null, val counts: (FileDiff) -> Pair<Int, Int>? = ::lineCounts,
)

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
  val dim = JewelTheme.globalColors.text.info
  val rule = themeColor(ThemeKeys.HOVER, J3Palette.hover)
  val context = LogContext(block, toggled, onOpenDiff, item, workDir, onOpenFile, counts::of)
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
    val steps = stepCount(log.second)
    val head = turnHead(block.turn, block.continued, steps, block.running, elapsed, block.seconds, log.first.said, open)
    val tip = turnHeadTip(block.turn, block.continued, steps, block.running, elapsed, block.seconds, log.first.said, open)
    val spoken = turnHeadSpoken(head, tip)
    // Folded, the line stands for all the work under it, and is ruled off from what the agent said after it.
    Row(
      Modifier.fillMaxWidth().clickable(onClick = onToggle)
        .semantics(mergeDescendants = true) { contentDescription = spoken; role = Role.Button }
        .then(if (open) Modifier else Modifier.drawBehind { drawLine(rule, Offset(0f, size.height - 0.5.dp.toPx()), Offset(size.width, size.height - 0.5.dp.toPx()), 1.dp.toPx()) })
        .padding(vertical = 4.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      // A long line goes on a second line when the column is too narrow for it: nothing is cut off at the right.
      val line: @Composable () -> Unit = {
        Text("$head ${if (open) "⌄" else "›"}", color = dim, fontSize = 14.sp)
      }
      Box(Modifier.weight(1f)) { if (tip == null) line() else org.jetbrains.jewel.ui.component.Tooltip(tooltip = { Text(tip) }) { line() } }
      if (endTime != null) Text(endTime, color = dim, fontSize = 12.sp, maxLines = 1)
    }
    for (row in if (open) log.second else outsideFold(log.second)) WorkRowView(row, context)
  }
}

@Composable
private fun WorkRowView(row: WorkRow, context: LogContext) {
  val shown by WorkLogDev.shown.collectAsState()
  if (devRowKey(row) in shown) CompositionLocalProvider(LocalShown provides Shown(hovered = true)) { WorkRowDrawn(row, context) } else WorkRowDrawn(row, context)
}

@Composable
private fun WorkRowDrawn(row: WorkRow, context: LogContext) {
  val toggled = context.toggled
  when (row) {
    is WorkRow.Say -> Box(Modifier.padding(vertical = 6.dp)) { context.item(row.item) }
    is WorkRow.Ask -> Box(Modifier.padding(vertical = 6.dp)) { context.item(row.item) }
    is WorkRow.Plan -> Box(Modifier.padding(start = LOG_INDENT + LABEL_WIDTH + LOG_GAP, top = 4.dp, bottom = 4.dp)) { context.item(row.item) }
    is WorkRow.Step -> StepView(row.line, context)
    is WorkRow.Group -> {
      val open = rowOpen(toggled, row.key, row.forcedOpen)
      val dim = JewelTheme.globalColors.text.info
      // `Ran 3 commands`: the word is the label, as for one step, and the count starts what follows it.
      val label = row.title.substringBefore(' ')
      LineRow(label, dim, onClick = { toggled[row.key] = !open }) {
        Text(row.title.substringAfter(' ', ""), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (row.meta.isNotEmpty()) Text(row.meta, color = dim, fontSize = 12.sp, maxLines = 1)
        Text(if (open) "▾" else "▸", color = dim, fontSize = 11.sp)
      }
      if (open) Column(Modifier.padding(start = LOG_INDENT), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        for (line in row.steps) StepView(line, context)
      }
    }
    is WorkRow.Agents -> {
      val open = agentsOpen(toggled, row)
      val dim = JewelTheme.globalColors.text.info
      // One line for them all: thirty subagents are thirty rows only when it is opened.
      LineRow("Subagents", dim, onClick = { toggled[row.key] = !open }) {
        Text(row.title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(if (open) "▾" else "▸", color = dim, fontSize = 11.sp)
      }
      // Closed, the ones that failed or hold a failed step still stand under the line.
      val shown = agentsShown(row, open)
      if (shown.isNotEmpty()) Column(Modifier.padding(start = LOG_INDENT), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        for (agent in shown) WorkRowView(agent, context)
      }
    }
    is WorkRow.Agent -> {
      val open = rowOpen(toggled, row.line.key, row.forcedOpen)
      val steps = if (row.steps == 1) "1 step" else "${row.steps} steps"
      val card = row.card
      if (card != null) AgentCardView(row, card, open, steps.takeIf { row.steps > 0 }, toggled)
      else StepRow(row.line, fold = open, extra = steps.takeIf { row.steps > 0 }, onOpenDiff = null) {
        toggled[row.line.key] = !open
      }
      val children = childrenShown(row, open)
      if (children.isNotEmpty()) {
        val rail = JewelTheme.globalColors.borders.normal
        Column(
          Modifier.padding(start = LOG_INDENT + 4.dp).drawBehind { drawLine(rail, Offset(0f, 0f), Offset(0f, size.height), 1.dp.toPx()) },
          verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
          for (child in children) WorkRowView(child, context)
        }
      }
    }
  }
}

/**
 * The card of a subagent with a kind: who it is and how it stands, what it was asked in one line, why it failed,
 * and what it answered, drawn as markdown and folded to its first lines. A click on its head opens and closes the
 * steps under it.
 */
@Composable
private fun AgentCardView(row: WorkRow.Agent, card: AgentCard, open: Boolean, steps: String?, toggled: MutableMap<String, Boolean>) {
  val colors = JewelTheme.globalColors
  val dim = colors.text.info
  val red = statusColor(ThreadStatus.FAILED)
  val bad = row.line.end == StepEnd.FAILED || row.line.end == StepEnd.REJECTED
  val shape = RoundedCornerShape(8.dp)
  val source = remember { MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  Column(
    Modifier.padding(start = LOG_INDENT).fillMaxWidth().border(1.dp, themeColor(ThemeKeys.LINE, J3Palette.line), shape)
      .background(if (hovered) themeColor(ThemeKeys.HOVER, J3Palette.hover).copy(alpha = 0.35f) else Color.Transparent, shape).padding(horizontal = 10.dp, vertical = 7.dp),
    verticalArrangement = Arrangement.spacedBy(5.dp),
  ) {
    Row(
      Modifier.fillMaxWidth().hoverable(source).clickable { toggled[row.line.key] = !open },
      horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
      card.mark?.let { mark ->
        Text(mark, color = shadeColor(J3Palette.soft), fontSize = 10.sp, maxLines = 1, softWrap = false,
             modifier = Modifier.border(1.dp, shadeColor(J3Palette.soft).copy(alpha = 0.45f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp))
      }
      // The name and how it stands take what they need; a long name is cut. What is at the right keeps its place there.
      Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(card.title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        Text("·", color = shadeColor(J3Palette.faint))
        Text(listOf(row.state, row.time).filter { it.isNotEmpty() }.joinToString(" · "), color = if (bad) red else if (row.line.end == StepEnd.RUNNING) statusColor(ThreadStatus.WORKING) else dim, maxLines = 1, softWrap = false)
      }
      Row(horizontalArrangement = Arrangement.End) {
        row.line.note?.let { note -> Text(note, color = if (note == "needs you") statusColor(ThreadStatus.APPROVAL) else red, fontSize = 12.sp, maxLines = 1, softWrap = false) }
      }
      if (steps != null) Text(steps, color = dim, fontSize = 12.sp, maxLines = 1, softWrap = false)
      Text(if (open) "▾" else "▸", color = dim, fontSize = 11.sp)
    }
    // What it was asked, in one line.
    if (row.line.target.isNotEmpty()) Text(row.line.target, color = shadeColor(J3Palette.soft), maxLines = 1, overflow = TextOverflow.Ellipsis)
    card.failure?.let { Text(it, color = red, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    card.result?.let { result ->
      val all = toggled["result:${row.line.key}"] == true
      val folded = remember(result) { foldedResult(result) }
      val whole = remember(result) { drawnResult(result, RESULT_DRAWN) }
      MarkdownMessage(if (all || !folded.more) whole.first else folded.text)
      if ((all || !folded.more) && whole.second) Text("The rest is not drawn here. Copy has all of it.", color = dim, fontSize = 12.sp)
      DisableSelection {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          if (folded.more) Text(if (all) "Show less" else "Show all", color = shadeColor(J3Palette.link), fontSize = 12.sp, modifier = Modifier.clickable { toggled["result:${row.line.key}"] = !all })
          CopyButton({ result })
          // What a check or a subagent answered can go to another thread, through the user's own send there.
          SendLinks(result, row.line.key)
        }
      }
    }
  }
}

/** A step's line, and under it, when it is open, the whole of it. */
@Composable
private fun StepView(line: StepLine, context: LogContext) {
  val open = rowOpen(context.toggled, line.key)
  val diff = if (line.canOpenDiff) (context.block.steps.firstOrNull { it.key == line.key } as? TranscriptItem.ToolCall)?.diff else null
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
  StepRow(line, fold = null, extra = null, onOpenDiff = diff?.let { { context.onOpenDiff(it) } }, link = found != null) {
    if (found != null) context.onOpenFile?.invoke(found) else context.toggled[line.key] = !open
  }
  // j3's own card of the result of a command the project declared, under the step: `Output` opens the step.
  line.evidence?.let { command ->
    val stands = remember(context.block.steps, line.key, context.block.running) { evidenceEnd(context.block.steps, line.key, context.block.running) }
    if (stands != null) EvidenceCardView(stands.first, command, stands.second, Modifier.padding(start = LOG_INDENT, top = 2.dp, bottom = 2.dp)) { context.toggled[line.key] = true }
  }
  if (!open) return
  val opened = remember(context.block.steps, line.key, context.workDir) {
    openedStep(context.block.steps, line.key, context.workDir, System.getProperty("user.home").orEmpty(), context.counts)
  } ?: return
  val colors = JewelTheme.globalColors
  val dim = colors.text.info
  Column(
    Modifier.padding(start = LOG_INDENT, bottom = 4.dp).fillMaxWidth().background(shadeColor(J3Palette.window), RoundedCornerShape(6.dp))
      .border(1.dp, themeColor(ThemeKeys.HOVER, J3Palette.hover), RoundedCornerShape(6.dp)).padding(10.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    // A thought is the agent's own text: drawn as markdown. A command is a command.
    if (line.kind == StepKind.THOUGHT) MarkdownMessage(opened.command.take(THOUGHT_DRAWN)) else Text(opened.detail.command, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
    opened.note?.let { Text(it, color = dim, fontSize = 12.sp) }
    opened.detail.output?.let { output ->
      // The lines shown are the last ones: what is left out is above them.
      if (opened.detail.moreLines > 0) Text("… ${opened.detail.moreLines} more lines", color = dim, fontSize = 12.sp)
      if (opened.detail.moreLines < 0) Text("… more lines above", color = dim, fontSize = 12.sp)
      Text(output, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = dim)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(opened.detail.footer, color = dim, fontSize = 12.sp, modifier = Modifier.weight(1f))
      DisableSelection {
        CopyButton({ opened.command }, label = opened.copyLabel)
        opened.output?.let { output -> CopyButton({ output }, label = "Copy output") }
      }
    }
  }
}

/**
 * The line of a step: its word, then what it was done to, then how it ended. An edit says the lines it added and
 * removed and has the link to its diff; a command is in the type of code. [fold] is whether the row is open, for a
 * row with rows under it; null for a row that has none.
 */
@Composable
private fun StepRow(line: StepLine, fold: Boolean?, extra: String?, onOpenDiff: (() -> Unit)?, link: Boolean = false, onToggle: () -> Unit) {
  val colors = JewelTheme.globalColors
  val dim = colors.text.info
  val red = statusColor(ThreadStatus.FAILED)
  val green = statusColor(ThreadStatus.WORKING)
  val bad = line.end == StepEnd.FAILED || line.end == StepEnd.REJECTED
  // A tool j3 has no word for is named by the agent, and that name is all the line says.
  val label = if (line.target.isEmpty()) "" else line.verb
  val below = noteOnOwnLine(line.note)
  val note: @Composable () -> Unit = {
    line.note?.let { note ->
      val tint = when {
        note.startsWith("rejected") || note.endsWith("failed") -> red
        note == "needs you" -> statusColor(ThreadStatus.APPROVAL)
        else -> dim
      }
      Text(note, color = tint, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
           modifier = Modifier.border(1.dp, tint.copy(alpha = 0.4f), RoundedCornerShape(8.dp)).padding(horizontal = 6.dp, vertical = 1.dp))
    }
  }
  LineRow(label, if (bad) red else dim, onToggle) {
    val target = line.target.ifEmpty { line.verb }
    // What the step was done to takes the room that is left, and is cut with `…`. What follows it keeps its width.
    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
      val room = Modifier.weight(1f, fill = false)
      when (line.kind) {
        StepKind.THOUGHT -> Text(target, color = shadeColor(J3Palette.soft), fontStyle = FontStyle.Italic, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = room)
        StepKind.COMMAND -> Text(target, fontFamily = FontFamily.Monospace, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = room)
        else -> Text(target, color = if (bad && label.isEmpty()) red else if (link) shadeColor(J3Palette.link) else colors.text.normal, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = room)
      }
      line.added?.takeIf { it > 0 }?.let { Text("+$it", color = green, maxLines = 1, softWrap = false) }
      line.removed?.takeIf { it > 0 }?.let { Text("−$it", color = red, maxLines = 1, softWrap = false) }
      // Whatever kind of step carries a diff: an agent can send one with a command too.
      if (onOpenDiff != null) DisableSelection {
        Text("Diff", color = shadeColor(J3Palette.link), fontSize = 12.sp, maxLines = 1, softWrap = false, modifier = Modifier.clickable(onClick = onOpenDiff))
      }
    }
    if (!below) note()
    // One quiet mark for a command that has said nothing for five minutes, as the board `Waiting` draws it. j3 does nothing else about it.
    line.quiet?.let { Text(it, color = shadeColor(J3Palette.ranRunning), fontSize = 12.sp, maxLines = 1, softWrap = false) }
    if (extra != null) Text(extra, color = dim, fontSize = 12.sp, maxLines = 1, softWrap = false)
    if (line.meta.isNotEmpty()) Text(line.meta, color = if (bad) red else if (line.exitCode == 0 && line.end == StepEnd.DONE) green else dim, fontSize = 12.sp, maxLines = 1, softWrap = false)
    if (fold != null) Text(if (fold) "▾" else "▸", color = dim, fontSize = 11.sp)
  }
  if (below) Row(Modifier.padding(start = LOG_INDENT + LABEL_WIDTH + LOG_GAP)) { note() }
}

/** How far the rows of a log stand in from its head, how wide the column of their words is, and the space after it. */
private const val THOUGHT_DRAWN = 20_000
private const val RESULT_DRAWN = 40_000
private val LOG_INDENT = 18.dp
private val LABEL_WIDTH = 54.dp
private val LOG_GAP = 10.dp

/**
 * One line of the log: its word in a column of its own, which a longer word makes wider, then [content]. Lighter
 * under the pointer, and a click opens or closes it. A line with no word starts where the words do.
 */
@Composable
private fun LineRow(label: String, labelColor: Color, onClick: () -> Unit, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
  val source = remember { MutableInteractionSource() }
  val under by source.collectIsHoveredAsState()
  val hovered = LocalShown.current?.hovered ?: under
  Row(
    Modifier.fillMaxWidth().heightIn(min = 20.dp)
      .background(if (hovered) themeColor(ThemeKeys.HOVER, J3Palette.hover).copy(alpha = 0.6f) else Color.Transparent, RoundedCornerShape(5.dp))
      .hoverable(source).clickable(onClick = onClick).padding(start = LOG_INDENT),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LOG_GAP),
  ) {
    if (label.isNotEmpty()) Text(label, color = labelColor, fontSize = 12.sp, maxLines = 1, softWrap = false, modifier = Modifier.widthIn(min = LABEL_WIDTH))
    content()
  }
}
