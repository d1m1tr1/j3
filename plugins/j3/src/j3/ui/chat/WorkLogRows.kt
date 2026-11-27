package j3.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
data class OpenedStep(val detail: StepDetail, val copyLabel: String, val command: String, val output: String?)

/** What the step [key] of [items] shows when opened; null when it is neither a tool call nor a thought. */
fun openedStep(items: List<TranscriptItem>, key: String): OpenedStep? = when (val item = items.firstOrNull { it.key == key }) {
  is TranscriptItem.ToolCall -> {
    val permission = items.lastOrNull { it is TranscriptItem.Permission && it.resolved && it.toolCallKey == key } as? TranscriptItem.Permission
    OpenedStep(stepDetail(item, permission), "Copy command", item.title, item.output?.takeIf { it.isNotEmpty() })
  }
  is TranscriptItem.Thought -> OpenedStep(StepDetail(plain(item.text, 8_000, oneLine = false), null, 0, ""), "Copy", item.text, null)
  else -> null
}

/** Line counts of the diffs already seen, so a diff is compared once and not with every look at the transcript. */
internal class LineCounts {
  private val known = java.util.IdentityHashMap<FileDiff, Pair<Int, Int>?>()

  fun of(diff: FileDiff): Pair<Int, Int>? {
    if (known.containsKey(diff)) return known[diff]
    if (known.size > 2_000) known.clear()
    return lineCounts(diff).also { known[diff] = it }
  }
}

private class LogContext(
  val block: ChatBlock.Activity, val toggled: MutableMap<String, Boolean>, val onOpenDiff: (FileDiff) -> Unit,
  val item: @Composable (TranscriptItem) -> Unit,
)

/**
 * One turn's work: a line over it, and under it the rows. Folded, only what must not be hidden stays: a request
 * that waits, and steps that failed or were rejected.
 *
 * The rows are worked out here and remembered until the block changes. That is cheap enough for the UI thread: the
 * model looks at a bounded piece of each text, and reads no file. While the turn runs they are worked out once a
 * second as well, for the clocks.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WorkLogView(
  block: ChatBlock.Activity, open: Boolean, onToggle: () -> Unit, elapsed: Long?, workDir: String?,
  toggled: MutableMap<String, Boolean>, onOpenDiff: (FileDiff) -> Unit, item: @Composable (TranscriptItem) -> Unit,
) {
  val counts = remember { LineCounts() }
  val log = remember(block.steps, block.running, if (block.running) elapsed else null, workDir) {
    workLog(block.steps, workDir, System.getProperty("user.home").orEmpty(), System.currentTimeMillis(), block.running, counts::of)
  }
  val dim = JewelTheme.globalColors.text.info
  val context = LogContext(block, toggled, onOpenDiff, item)
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
    // The counts go to a second line when the column is too narrow for them: none is cut off at the right.
    FlowRow(Modifier.heightIn(min = 26.dp).clickable(onClick = onToggle), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.Center) {
      Row(Modifier.height(26.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(if (open) "▾" else "▸", color = dim)
        Text(activityLabel(block, elapsed), color = dim, maxLines = 1)
      }
      for ((kind, count) in log.first.counts) {
        Row(Modifier.height(26.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          Mark(kind, StepEnd.DONE)
          Text("$count", color = dim, fontSize = 12.sp, maxLines = 1)
        }
      }
    }
    for (row in if (open) log.second else outsideFold(log.second)) WorkRowView(row, context)
  }
}

@Composable
private fun WorkRowView(row: WorkRow, context: LogContext) {
  val toggled = context.toggled
  when (row) {
    is WorkRow.Say -> Box(Modifier.padding(vertical = 6.dp)) { context.item(row.item) }
    is WorkRow.Ask -> Box(Modifier.padding(vertical = 6.dp)) { context.item(row.item) }
    is WorkRow.Plan -> Box(Modifier.padding(start = 30.dp, top = 4.dp, bottom = 4.dp)) { context.item(row.item) }
    is WorkRow.Step -> StepView(row.line, context)
    is WorkRow.Group -> {
      val open = rowOpen(toggled, row.key, row.forcedOpen)
      val dim = JewelTheme.globalColors.text.info
      LineRow(faded = context.block.running, onClick = { toggled[row.key] = !open }) {
        Mark(row.kind, StepEnd.DONE)
        Text(row.title, fontWeight = FontWeight.Medium, maxLines = 1)
        Text(row.summary, color = dim, fontFamily = FontFamily.Monospace, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (row.meta.isNotEmpty()) Text(row.meta, color = dim, fontSize = 12.sp, maxLines = 1)
        Text(if (open) "▾" else "▸", color = dim, fontSize = 11.sp)
      }
      if (open) Column(Modifier.padding(start = 22.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for (line in row.steps) StepView(line, context)
      }
    }
    is WorkRow.Agent -> {
      val open = rowOpen(toggled, row.line.key, row.forcedOpen)
      val steps = if (row.steps == 1) "1 step" else "${row.steps} steps"
      StepRow(row.line, faded = context.block.running && row.line.end == StepEnd.DONE, open = open, extra = steps.takeIf { row.steps > 0 }, onOpenDiff = null) {
        toggled[row.line.key] = !open
      }
      val children = childrenShown(row, open)
      if (children.isNotEmpty()) {
        val rail = JewelTheme.globalColors.borders.normal
        Column(
          Modifier.padding(start = 12.dp).drawBehind { drawLine(rail, Offset(0f, 0f), Offset(0f, size.height), 1.dp.toPx()) }.padding(start = 10.dp),
          verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
          for (child in children) WorkRowView(child, context)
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
  StepRow(line, faded = context.block.running && line.end == StepEnd.DONE, open = open, extra = null, onOpenDiff = diff?.let { { context.onOpenDiff(it) } }) {
    context.toggled[line.key] = !open
  }
  if (!open) return
  val opened = remember(context.block.steps, line.key) { openedStep(context.block.steps, line.key) } ?: return
  val colors = JewelTheme.globalColors
  val dim = colors.text.info
  Column(
    Modifier.padding(start = 30.dp, bottom = 4.dp).fillMaxWidth().background(colors.panelBackground, RoundedCornerShape(6.dp))
      .border(1.dp, colors.borders.normal, RoundedCornerShape(6.dp)).padding(10.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    Text(opened.detail.command, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
    opened.detail.output?.let { output ->
      // The lines shown are the last ones: what is left out is above them.
      if (opened.detail.moreLines > 0) Text("… ${opened.detail.moreLines} more lines", color = dim, fontSize = 12.sp)
      if (opened.detail.moreLines < 0) Text("… more lines above", color = dim, fontSize = 12.sp)
      Text(output, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = dim)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(opened.detail.footer, color = dim, fontSize = 12.sp, modifier = Modifier.weight(1f))
      DisableSelection {
        Text(opened.copyLabel, color = dim, fontSize = 12.sp, modifier = Modifier.clickable { copyToClipboard(opened.command) })
        opened.output?.let { output -> Text("Copy output", color = dim, fontSize = 12.sp, modifier = Modifier.clickable { copyToClipboard(output) }) }
      }
    }
  }
}

@Composable
private fun StepRow(line: StepLine, faded: Boolean, open: Boolean, extra: String?, onOpenDiff: (() -> Unit)?, onToggle: () -> Unit) {
  val colors = JewelTheme.globalColors
  val dim = colors.text.info
  val red = statusColor(ThreadStatus.FAILED)
  val bad = line.end == StepEnd.FAILED || line.end == StepEnd.REJECTED
  LineRow(faded, onToggle) {
    Mark(line.kind, line.end)
    if (line.target.isEmpty()) {
      Text(line.verb, fontWeight = FontWeight.Medium, color = if (bad) red else colors.text.normal, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    }
    else {
      Text(line.verb, fontWeight = FontWeight.Medium, color = if (bad) red else colors.text.normal, maxLines = 1)
      Text(line.target, color = dim, fontFamily = FontFamily.Monospace, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    }
    line.note?.let { note ->
      val tint = when {
        note.startsWith("rejected") || note.endsWith("failed") -> red
        note == "needs you" -> statusColor(ThreadStatus.APPROVAL)
        else -> dim
      }
      Text(note, color = tint, fontSize = 11.sp, maxLines = 1,
           modifier = Modifier.border(1.dp, tint.copy(alpha = 0.4f), RoundedCornerShape(8.dp)).padding(horizontal = 6.dp, vertical = 1.dp))
    }
    if (onOpenDiff != null) DisableSelection {
      Text("Open diff", color = colors.outlines.focused, fontSize = 12.sp, maxLines = 1, modifier = Modifier.clickable(onClick = onOpenDiff))
    }
    line.added?.takeIf { it > 0 }?.let { Text("+$it", color = statusColor(ThreadStatus.WORKING), fontSize = 12.sp, maxLines = 1) }
    line.removed?.takeIf { it > 0 }?.let { Text("−$it", color = red, fontSize = 12.sp, maxLines = 1) }
    if (extra != null) Text(extra, color = dim, fontSize = 12.sp, maxLines = 1)
    if (line.meta.isNotEmpty()) Text(line.meta, color = if (bad) red else dim, fontSize = 12.sp, maxLines = 1)
    Text(if (open) "▾" else "▸", color = dim, fontSize = 11.sp)
  }
}

/** One line of the log, 26dp high: lighter under the pointer, and a click opens or closes it. */
@Composable
private fun LineRow(faded: Boolean, onClick: () -> Unit, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
  val source = remember { MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  Row(
    Modifier.fillMaxWidth().height(26.dp).alpha(if (faded) 0.62f else 1f)
      .background(if (hovered) JewelTheme.globalColors.borders.normal.copy(alpha = 0.3f) else Color.Transparent, RoundedCornerShape(5.dp))
      .hoverable(source).clickable(onClick = onClick).padding(horizontal = 4.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), content = content,
  )
}

/** The mark of a kind: j3's own glyph in a tinted square. A step that runs has a dot; one that went wrong, `!` in red. */
@Composable
private fun Mark(kind: StepKind, end: StepEnd) {
  val bad = end == StepEnd.FAILED || end == StepEnd.REJECTED
  val blue = statusColor(ThreadStatus.DONE_UNREAD)
  val tint = when {
    bad -> statusColor(ThreadStatus.FAILED)
    end == StepEnd.RUNNING -> blue
    kind == StepKind.COMMAND -> statusColor(ThreadStatus.WORKING)
    kind == StepKind.READ || kind == StepKind.AGENT -> blue
    kind == StepKind.EDIT -> statusColor(ThreadStatus.APPROVAL)
    else -> JewelTheme.globalColors.text.info
  }
  val glyph = when {
    bad -> "!"
    kind == StepKind.COMMAND -> "$"
    kind == StepKind.READ -> "◎"
    kind == StepKind.EDIT -> "✎"
    kind == StepKind.SEARCH -> "⌕"
    kind == StepKind.AGENT -> "⑂"
    else -> "✳"
  }
  // One square for every kind. The fonts at hand draw `⌕` and `⑂` at half the size of the others, so these two are drawn as shapes.
  Box(Modifier.size(18.dp).background(tint.copy(alpha = 0.16f), RoundedCornerShape(5.dp)), contentAlignment = Alignment.Center) {
    when {
      end == StepEnd.RUNNING -> Box(Modifier.size(7.dp).background(tint, CircleShape))
      !bad && kind == StepKind.SEARCH -> Canvas(Modifier.size(12.dp)) {
        val w = size.width
        drawCircle(tint, radius = w * 0.30f, center = Offset(w * 0.42f, w * 0.42f), style = Stroke(width = w * 0.13f))
        drawLine(tint, Offset(w * 0.65f, w * 0.65f), Offset(w * 0.92f, w * 0.92f), strokeWidth = w * 0.15f)
      }
      !bad && kind == StepKind.AGENT -> Canvas(Modifier.size(12.dp)) {
        val w = size.width
        val line = w * 0.12f
        drawLine(tint, Offset(w * 0.5f, w * 0.92f), Offset(w * 0.5f, w * 0.55f), strokeWidth = line)
        drawLine(tint, Offset(w * 0.5f, w * 0.55f), Offset(w * 0.2f, w * 0.2f), strokeWidth = line)
        drawLine(tint, Offset(w * 0.5f, w * 0.55f), Offset(w * 0.8f, w * 0.2f), strokeWidth = line)
        for (tip in listOf(Offset(w * 0.2f, w * 0.16f), Offset(w * 0.8f, w * 0.16f), Offset(w * 0.5f, w * 0.9f))) drawCircle(tint, radius = w * 0.11f, center = tip)
      }
      else -> Text(glyph, color = tint, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
    }
  }
}
