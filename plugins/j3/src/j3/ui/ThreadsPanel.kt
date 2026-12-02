package j3.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.intellij.openapi.diagnostic.Logger
import org.jetbrains.jewel.foundation.theme.JewelTheme
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.em
import androidx.compose.ui.focus.focusRequester
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.TextField
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import org.jetbrains.jewel.ui.component.Text

private val LOG = Logger.getInstance("j3.ui.ThreadsPanel")

/** What the thread list can ask for. */
class ThreadsPanelActions(
  val newThread: () -> Unit = {},
  val open: (threadId: String) -> Unit = {},
  /** Opens the thread at the line of its subagent [itemKey]. */
  val openAt: (threadId: String, itemKey: String) -> Unit = { _, _ -> },
  val settle: (threadId: String, settled: Boolean) -> Unit = { _, _ -> },
  val delete: (threadId: String) -> Unit = {},
  val undoSettle: (threadId: String) -> Unit = {},
  val menu: (threadId: String) -> Unit = {},
  /** The list says which threads it shows, in its order, each time that changes. */
  val shown: (threadIds: List<String>) -> Unit = {},
  /** The search field changed. */
  val search: (query: String) -> Unit = {},
  /** The list has shown the row it was asked to find. */
  val located: (request: LocateRequest) -> Unit = {},
  val addProject: () -> Unit = {},
  /** Cancel on a running clone, Dismiss on a failed one. */
  val cancelClone: () -> Unit = {},
  val startWithoutProject: () -> Unit = {},
  /** The link under Settled: the archived list, in place of the thread list. */
  val openArchived: () -> Unit = {},
  /** `All projects` (true) or `This project` (false) of the archived list. */
  val archivedScope: (all: Boolean) -> Unit = {},
  /** Back from the archived list to the thread list. */
  val closeArchived: () -> Unit = {},
  /** `Restore` of a row of the archived list: the thread is back in the list, as Settled. */
  val restore: (threadId: String) -> Unit = {},
)

/** A small upper-case label over a group of rows or a section, with something short at its right. */
@Composable
fun SectionLabel(text: String, trailing: String = "", modifier: Modifier = Modifier) {
  val dim = JewelTheme.globalColors.text.info
  Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Text(text.uppercase(), color = dim, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
    if (trailing.isNotEmpty()) Text(trailing, color = dim, fontSize = 11.sp)
  }
}

@Composable
fun ThreadsPanel(state: ThreadsPanelState, actions: ThreadsPanelActions = ThreadsPanelActions(), bar: SettleBar? = null, hits: MessageHits = MessageHits(), typeQuery: String? = null,
  clone: j3.projects.CloneNotice? = null,
  /** The thread whose row the list opens its section for and scrolls to; null for none. */
  locate: LocateRequest? = null,
  /** The archived list, shown in place of the thread list while it is open; null for the thread list. */
  archived: ArchivedList? = null,
) {
  LaunchedEffect(Unit) { LOG.info("j3 threads panel composed") }
  val dim = JewelTheme.globalColors.text.info
  val query = rememberTextFieldState()
  // A query asked for from outside the field is typed into it.
  LaunchedEffect(typeQuery) { if (typeQuery != null) query.setTextAndPlaceCursorAtEnd(typeQuery) }
  val typed = query.text.toString()
  LaunchedEffect(typed) { actions.search(typed) }
  // Only what was found for the query as it is now: hits for an earlier query would be rows that do not match.
  val messageHits = hits.forQuery(typed)
  // Worked out once for what it depends on, not on every recomposition, and the ids below come from the same result.
  val shown = remember(state, typed, messageHits) { state.search(typed, messageHits) }
  var collapsed by remember { mutableStateOf(INITIALLY_COLLAPSED) }
  // The threads whose subagents the user closed with the row's mark.
  var closedThreads by remember { mutableStateOf(emptySet<String>()) }
  // Next and Previous go through the rows that are on show, so the list says which those are.
  val shownIds = remember(shown, typed, collapsed) { idsOfShown(shown, typed, collapsed) }
  LaunchedEffect(shownIds) { actions.shown(shownIds) }
  val list = androidx.compose.foundation.lazy.rememberLazyListState()
  // The list as it is when the row is looked for, not as it was when the request came.
  val latest by androidx.compose.runtime.rememberUpdatedState(state)
  LaunchedEffect(locate) {
    val request = locate ?: return@LaunchedEffect
    try {
      // A filter that hid the thread is being taken off: until the list has the row.
      val target = androidx.compose.runtime.snapshotFlow { locateTarget(latest, request.threadId) }.filterNotNull().first()
      // Nothing hides the row: the field is emptied and the row's section opened.
      if (query.text.isNotEmpty()) query.setTextAndPlaceCursorAtEnd("")
      collapsed = collapsed - target.first
      // Once the list has been drawn with the row in it. Its place is taken from the list as it is then.
      androidx.compose.runtime.withFrameNanos { }
      val now = locateTarget(latest, request.threadId) ?: return@LaunchedEffect
      collapsed = collapsed - now.first
      listIndex(latest, collapsed - now.first, now)?.let { list.animateScrollToItem(it) }
    }
    finally {
      // Also when the user scrolled meanwhile, which ends the scrolling here: the request is over.
      actions.located(request)
    }
  }
  Column(Modifier.fillMaxSize()) {
    if (archived != null) ArchivedPanel(archived, actions, Modifier.weight(1f))
    else {
      FilterField(query, Modifier.padding(start = 10.dp, end = 10.dp, bottom = 6.dp))
      if (state.groups.isEmpty() && state.filtered) {
        // The filter by label or unread leaves nothing: said, and the filter's button is where it is taken off.
        Text("No thread passes the filter.", color = dim, modifier = Modifier.padding(horizontal = 12.dp))
        // The archived threads are not filtered: they stay in reach.
        state.archivedLink?.let { Box(Modifier.padding(horizontal = 4.dp)) { ArchivedLink(it, actions.openArchived) } }
      }
      else if (state.groups.isEmpty()) {
        // Nothing to list: the two ways to begin, in the middle of the panel.
        // Everything is inside the width there is, with a margin at the sides: the window can be narrow.
        Column(
          // In a window too low for the page, the page scrolls: the buttons are reached.
          Modifier.weight(1f).fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = START_PADDING),
          verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          StartText("What should we work on?", fontSize = 15.sp, fontWeight = FontWeight.Medium)
          StartText("A thread works in a project folder, or in a folder of its own.", color = dim, fontSize = 12.sp)
          StartButtons("Add project", actions.addProject, actions.startWithoutProject)
          // Everything is archived: the archived threads are still in reach.
          state.archivedLink?.let { ArchivedLink(it, actions.openArchived) }
        }
      }
      else if (shown.groups.isEmpty()) {
        Text("No thread matches.", color = dim, modifier = Modifier.padding(horizontal = 12.dp))
      }
      if (state.groups.isNotEmpty()) LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 6.dp), state = list, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for ((at, group) in shown.groups.withIndex()) {
          // While searching, everything found is shown: a match hidden in a closed group would look like no match.
          val isCollapsed = isCollapsed(group.id, query.text.toString(), collapsed)
          // The drafts have no head: they are above the sections.
          if (group.headed) item(key = "group:${group.id}") {
            SectionHead(group, first = at == 0, closed = isCollapsed) { collapsed = if (group.id in collapsed) collapsed - group.id else collapsed + group.id }
          }
          if (!isCollapsed) {
            items(group.rows, key = { "${group.id}:${it.threadId}" }) { row ->
              ThreadRowView(row, actions, closed = row.threadId in closedThreads) {
                closedThreads = if (row.threadId in closedThreads) closedThreads - row.threadId else closedThreads + row.threadId
              }
            }
          }
        }
        // Under Settled, after every section: the archived threads, by their count. Not while searching: they are not searched.
        if (typed.isBlank()) state.archivedLink?.let { link -> item(key = "archived-link") { ArchivedLink(link, actions.openArchived) } }
      }
      if (clone != null) {
        Row(
          Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp).fillMaxWidth().background(JewelTheme.globalColors.borders.normal, RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            clone.text, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            color = if (clone.problem != null) statusColor(ThreadStatus.FAILED) else JewelTheme.globalColors.text.normal,
          )
          Text(clone.button, color = JewelTheme.globalColors.outlines.focused, modifier = Modifier.clickable { actions.cancelClone() })
        }
      }
    }
    if (bar != null) {
      Row(
        Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp).fillMaxWidth().background(JewelTheme.globalColors.borders.normal, RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        // The line cuts a long text short: the whole of it is in the tooltip.
        Box(Modifier.weight(1f)) {
          org.jetbrains.jewel.ui.component.Tooltip(tooltip = { Text(bar.full) }) { Text(bar.text, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        if (bar.canUndo) Text("Undo", color = JewelTheme.globalColors.outlines.focused, modifier = Modifier.clickable { actions.undoSettle(bar.threadId) })
      }
    }
  }
}

/** The size and the line of the title of a row, and of the smaller words of it, as the boards have them. */
private val TITLE = 13.sp
private val TITLE_LINE = 19.5.sp
private val SMALL = 12.sp
private val SMALL_LINE = 18.sp

/** The head of a section of the list: small capitals with the count at the right. Needs you is amber. A click closes and opens the section. */
@Composable
private fun SectionHead(group: ThreadGroup, first: Boolean, closed: Boolean, onClick: () -> Unit) {
  val ink = if (group.id == NEEDS_YOU_ID) statusColor(ThreadStatus.APPROVAL) else JewelTheme.globalColors.text.info
  Row(
    Modifier.fillMaxWidth().semantics { contentDescription = "${group.title}, ${group.rows.size}"; role = Role.Button }.clickable(onClick = onClick)
      .padding(start = 6.dp, end = 6.dp, top = if (first) 8.dp else 10.dp, bottom = 2.dp).heightIn(min = 16.5.dp),
    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
  ) {
    for (words in listOf(group.title.uppercase(), "${group.rows.size}" + if (closed) " ▸" else "")) {
      Text(words, color = ink, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.04.em, lineHeight = 16.5.sp, maxLines = 1)
    }
  }
}

/**
 * The field that filters the list, as the boards draw it: a thin outline, the search glyph, and `Filter` while it is
 * empty. It takes the whole width.
 */
@Composable
private fun FilterField(query: androidx.compose.foundation.text.input.TextFieldState, modifier: Modifier = Modifier) {
  val dim = JewelTheme.globalColors.text.info
  val source = remember { MutableInteractionSource() }
  val focused by source.collectIsFocusedAsState()
  val shape = RoundedCornerShape(6.dp)
  val focus = remember { androidx.compose.ui.focus.FocusRequester() }
  val line = if (focused) JewelTheme.globalColors.outlines.focused else themeColor(ThemeKeys.LINE, J3Palette.line)
  Row(
    // A click on the glyph or beside the text puts the caret into the field.
    modifier.fillMaxWidth().border(1.dp, line, shape).clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { focus.requestFocus() }
      .padding(horizontal = 8.dp, vertical = 3.dp),
    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
  ) {
    Canvas(Modifier.size(14.dp)) {
      val w = size.width
      drawCircle(dim, radius = w * 7f / 24f, center = Offset(w * 11f / 24f, w * 11f / 24f), style = Stroke(width = w * 1.8f / 24f))
      drawLine(dim, Offset(w * 16.5f / 24f, w * 16.5f / 24f), Offset(w * 20f / 24f, w * 20f / 24f), strokeWidth = w * 1.8f / 24f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
    }
    Box(Modifier.weight(1f).heightIn(min = 19.5.dp), contentAlignment = Alignment.CenterStart) {
      if (query.text.isEmpty()) Text("Filter", color = dim, fontSize = TITLE, maxLines = 1)
      androidx.compose.foundation.text.BasicTextField(
        state = query, modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Filter threads" }, interactionSource = source,
        lineLimits = androidx.compose.foundation.text.input.TextFieldLineLimits.SingleLine,
        textStyle = JewelTheme.defaultTextStyle.copy(color = JewelTheme.globalColors.text.normal, fontSize = TITLE),
        cursorBrush = androidx.compose.ui.graphics.SolidColor(JewelTheme.globalColors.text.normal),
      )
    }
  }
}

/** The mark of a thread that needs the user: the cause, on a ground of its colour. */
@Composable
private fun Chip(text: String, red: Boolean) {
  Text(
    text, color = shadeColor(if (red) J3Palette.red else J3Palette.amber), fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1,
    modifier = Modifier.background(shadeColor(if (red) J3Palette.redGround else J3Palette.amberGround), RoundedCornerShape(9.dp)).padding(horizontal = 7.dp),
  )
}

/** A small square button with a drawn glyph: the row's controls are buttons, not words. */
@Composable
private fun RowButton(label: String, onClick: () -> Unit, glyph: androidx.compose.ui.graphics.drawscope.DrawScope.(Color) -> Unit) {
  val colors = JewelTheme.globalColors
  val source = remember { MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  val shape = RoundedCornerShape(5.dp)
  Box(
    Modifier.size(width = 22.dp, height = 18.dp)
      .background(if (hovered) colors.borders.normal else colors.panelBackground, shape)
      .border(1.dp, colors.borders.normal, shape)
      .hoverable(source)
      .semantics { contentDescription = label; role = Role.Button }
      .clickable(onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    val ink = colors.text.normal
    Canvas(Modifier.size(12.dp)) { glyph(ink) }
  }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.check(ink: Color) {
  val w = size.width
  val path = Path().apply { moveTo(w * 0.18f, w * 0.54f); lineTo(w * 0.40f, w * 0.75f); lineTo(w * 0.83f, w * 0.30f) }
  drawPath(path, ink, style = Stroke(width = w * 0.11f))
}

/** A pin: a head, a body that widens to a bar, and the point under it. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.pin(ink: Color) {
  val w = size.width
  val body = Path().apply {
    moveTo(w * 0.34f, w * 0.06f); lineTo(w * 0.66f, w * 0.06f); lineTo(w * 0.62f, w * 0.42f)
    lineTo(w * 0.82f, w * 0.60f); lineTo(w * 0.18f, w * 0.60f); lineTo(w * 0.38f, w * 0.42f); close()
  }
  drawPath(body, ink)
  drawLine(ink, Offset(w * 0.5f, w * 0.60f), Offset(w * 0.5f, w * 0.98f), strokeWidth = w * 0.10f)
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.dots(ink: Color) {
  val w = size.width
  for (x in listOf(0.22f, 0.5f, 0.78f)) drawCircle(ink, radius = w * 0.085f, center = Offset(w * x, w * 0.5f))
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.back(ink: Color) {
  val w = size.width
  val arrow = Path().apply { moveTo(w * 0.34f, w * 0.22f); lineTo(w * 0.16f, w * 0.40f); lineTo(w * 0.34f, w * 0.58f) }
  drawPath(arrow, ink, style = Stroke(width = w * 0.11f))
  val shaft = Path().apply { moveTo(w * 0.18f, w * 0.40f); lineTo(w * 0.58f, w * 0.40f); cubicTo(w * 0.92f, w * 0.40f, w * 0.92f, w * 0.84f, w * 0.58f, w * 0.84f); lineTo(w * 0.36f, w * 0.84f) }
  drawPath(shaft, ink, style = Stroke(width = w * 0.11f))
}

/** A subagent under its thread: what it was given to do, how it stands in the colour of that, and its clock. A click leads to its line. */
@Composable
private fun SubagentRowView(threadId: String, child: SubagentRow, actions: ThreadsPanelActions) {
  val dim = JewelTheme.globalColors.text.info
  val source = remember { MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  Row(
    Modifier.fillMaxWidth().padding(start = 18.dp).height(22.dp)
      .background(if (hovered) JewelTheme.globalColors.borders.normal.copy(alpha = 0.35f) else Color.Transparent, RoundedCornerShape(5.dp))
      .hoverable(source).clickable { actions.openAt(threadId, child.key) }.padding(horizontal = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(child.task, color = dim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    Text(child.word, color = statusColor(child.status), fontSize = 12.sp, maxLines = 1)
    if (child.time.isNotEmpty()) Text(child.time, color = dim, fontSize = 12.sp, maxLines = 1)
  }
}

@Composable
private fun ThreadRowView(row: ThreadRow, actions: ThreadsPanelActions, closed: Boolean, onToggleChildren: () -> Unit) {
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(1.dp)) {
    // A review sits under the thread it reviews, 18 in, with the link mark in violet, as the board `ReviewButton` draws it.
    if (row.reviews) Row(Modifier.fillMaxWidth().padding(start = 18.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
      org.jetbrains.jewel.ui.component.Tooltip(tooltip = { Text(REVIEWS_ABOVE) }) {
        Text("↳", color = shadeColor(J3Palette.markVioletText), modifier = Modifier.padding(top = 8.dp).semantics { contentDescription = REVIEWS_ABOVE })
      }
      Box(Modifier.weight(1f)) { ThreadRowOwn(row, actions, closed, onToggleChildren) }
    }
    else ThreadRowOwn(row, actions, closed, onToggleChildren)
    for (child in childrenShown(row, if (closed) setOf(row.threadId) else emptySet())) SubagentRowView(row.threadId, child, actions)
  }
}

/** What the link mark of a review row says. */
const val REVIEWS_ABOVE = "Reviews the thread above"

@Composable
private fun ThreadRowOwn(row: ThreadRow, actions: ThreadsPanelActions, closed: Boolean, onToggleChildren: () -> Unit) {
  // A row with something to say under the pointer says it over the whole row. The row keeps its place in either
  // case: a tip that comes or goes does not take a press of the pointer away.
  org.jetbrains.jewel.ui.component.Tooltip(tooltip = { Text(row.tip) }, enabled = row.tip.isNotEmpty()) { ThreadRowDrawn(row, actions, closed, onToggleChildren) }
}

@Composable
private fun ThreadRowDrawn(row: ThreadRow, actions: ThreadsPanelActions, closed: Boolean, onToggleChildren: () -> Unit) {
  val dim = JewelTheme.globalColors.text.info
  // The second line, and the title of a settled thread: quieter than a title.
  val soft = shadeColor(if (row.selected) J3Palette.onSelection else J3Palette.soft)
  val shape = RoundedCornerShape(6.dp)
  val source = remember { MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  // The thread in front has the ground of what is picked; the row under the pointer a fainter one.
  val fill = when {
    row.selected -> themeColor(ThemeKeys.SELECTION, J3Palette.selection)
    hovered -> JewelTheme.globalColors.borders.normal.copy(alpha = 0.35f)
    else -> Color.Transparent
  }
  val oneLine = row.kind == RowKind.SETTLED
  val controls = rowControls(row.kind, hovered, row.selected)
  // Three lines that read as one block: the project and the status, the title alone, then the branch or what is more urgent.
  // The colour label: a thin bar at the row's left edge, in the padding beside the words.
  val bar = labelColour(row.label, JewelTheme.isDark)
  Column(
    Modifier.fillMaxWidth().background(fill, shape).hoverable(source)
      // Unread has no mark of its own to describe: the row says it, with its label.
      .then(rowStateSaid(row.label.takeIf { bar != null }, row.unread)?.let { said -> Modifier.semantics { stateDescription = said } } ?: Modifier)
      .then(if (bar == null) Modifier else Modifier.drawBehind {
        val inset = (if (oneLine) 4.dp else 6.dp).toPx()
        drawRoundRect(bar, topLeft = Offset(2.dp.toPx(), inset), size = androidx.compose.ui.geometry.Size(3.dp.toPx(), size.height - 2 * inset), cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()))
      })
      .clickable { actions.open(row.threadId) }.padding(horizontal = 8.dp, vertical = if (oneLine) 5.dp else 8.dp),
    verticalArrangement = Arrangement.spacedBy(2.dp),
  ) {
    // The time of an unread row is drawn as text, not dim: with the heavier title it is how the row says so.
    val timeColour = if (unreadLook(row.unread).timeAsText) JewelTheme.globalColors.text.normal else soft
    if (!oneLine) Row(Modifier.heightIn(min = 18.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
      // The name gives way to the status: it is cut where the status begins.
      Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        ProjectDot(row.projectDot, soft)
        Text(row.projectLabel, color = soft, fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (row.pinMark) Canvas(Modifier.size(10.dp).semantics { contentDescription = "Pinned" }) { pin(dim) }
      }
      // The pull request of the thread's branch, as the board draws it at the row's right: `#41 merged`.
      row.pull?.let { PullChip(it, row.pullTone) }
      when (row.kind) {
        RowKind.NEEDS_YOU -> {
          Chip(row.chip, red = row.status == ThreadStatus.FAILED || row.status == ThreadStatus.LIMITED)
          if (row.time.isNotEmpty()) Text(row.time, color = timeColour, fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1)
        }
        RowKind.WORKING -> Text(if (row.time.isEmpty()) "●" else "● ${row.time}", color = statusColor(ThreadStatus.WORKING), fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1)
        RowKind.DONE -> {
          // An unread row says here what a read one says, its time ([rowStateWord]): its title and the time's colour say that it is unread.
          rowStateWord(row.status).takeIf { it.isNotEmpty() }?.let { Text(it, color = statusColor(row.status), fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1) }
          if (row.time.isNotEmpty()) Text(row.time, color = timeColour, fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1)
        }
        RowKind.DRAFT -> Text(row.chip, color = soft, fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1)
        RowKind.FOUND -> {
          // A thread that works keeps its clock here too.
          if (row.status == ThreadStatus.WORKING) Text(if (row.time.isEmpty()) "●" else "● ${row.time}", color = statusColor(ThreadStatus.WORKING), fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1)
          else if (rowStateWord(row.status).isNotEmpty()) Text(rowStateWord(row.status), color = statusColor(row.status), fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1)
          else if (row.time.isNotEmpty()) Text(row.time, color = timeColour, fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1)
        }
        RowKind.SETTLED -> {}
      }
    }
    // The title alone, so it has the whole width. In a settled row it shares its one line with the controls.
    Row(Modifier.heightIn(min = 19.5.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
      // The mark that closes and opens the subagents under the row.
      if (row.children.isNotEmpty()) Text(
        if (closed) "▸" else "▾", color = dim,
        modifier = Modifier.semantics { contentDescription = if (closed) "Show subagents" else "Hide subagents"; role = Role.Button }.clickable(onClick = onToggleChildren),
      )
      // Unread: the title heavier, and the time above as text. No dot: the row's one dot is the project's.
      Text(
        row.title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f), fontSize = TITLE, lineHeight = TITLE_LINE,
        color = if (oneLine) soft else JewelTheme.globalColors.text.normal, fontWeight = if (row.unread) FontWeight(unreadLook(true).titleWeight) else if (oneLine) null else FontWeight.Medium,
      )
      if (oneLine) {
        // A settled row is one line, as on the board: its pull request's chip at the right of the title.
        row.pull?.let { PullChip(it, row.pullTone) }
        if (row.pinMark) Canvas(Modifier.size(11.dp).semantics { contentDescription = "Pinned" }) { pin(dim) }
        for (control in controls) when (control) {
          RowControl.REOPEN -> RowButton("Reopen thread", { actions.settle(row.threadId, false) }) { back(it) }
          RowControl.MENU -> RowButton("More actions", { actions.menu(row.threadId) }) { dots(it) }
        }
      }
    }
    // What a thread that works runs or waits for, on a line of its own: the branch keeps its line under it.
    if (!oneLine && row.waiting.isNotEmpty()) Text(row.waiting, color = soft, fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (!oneLine) Row(Modifier.heightIn(min = 18.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
      // The words give way to what is at the right: they are cut, and the counts, Settle and the agent's mark stay.
      Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (row.worktree) Canvas(Modifier.size(12.dp).semantics { contentDescription = "Worktree" }) { worktreeGlyph(soft) }
        if (row.subtitle.isNotEmpty()) Text(row.subtitle, color = soft, fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (row.kind == RowKind.DONE) row.lines?.let { lines ->
          val (added, removed) = linesText(lines)
          if (row.subtitle.isNotEmpty()) Text("·", color = soft, fontSize = SMALL, lineHeight = SMALL_LINE)
          Text(added, color = statusColor(ThreadStatus.WORKING), fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1)
          Text(removed, color = statusColor(ThreadStatus.FAILED), fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1)
        }
      }
      // Everything else a thread can do is in its menu.
      if (RowControl.MENU in controls) RowButton("More actions", { actions.menu(row.threadId) }) { dots(it) }
      // Always there, not only under the pointer: settling is what a done thread waits for.
      if (row.kind == RowKind.DONE) org.jetbrains.jewel.ui.component.Tooltip(tooltip = { Text("Mark as dealt with; moves to Settled") }) {
        Text(
          "Settle", color = shadeColor(J3Palette.blue), fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1,
          modifier = Modifier.semantics { contentDescription = "Settle thread"; role = Role.Button }.clickable { actions.settle(row.threadId, true) },
        )
      }
      if (row.agentMark.isNotEmpty()) AgentMark(row.agentMark, row.agentTip, soft)
      // A thread that another agent has checked carries that agent's mark beside its own.
      for ((mark, tip) in row.checkMarks) AgentMark(mark, tip, soft)
      // A thread whose agent messaged another thread carries the link mark: with whom, under the pointer.
      if (row.talked.isNotEmpty()) org.jetbrains.jewel.ui.component.Tooltip(tooltip = { Text(row.talked) }) {
        Text("⇄", color = shadeColor(J3Palette.talkMark), fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1, modifier = Modifier.semantics { contentDescription = row.talked })
      }
    }
  }
}

/** The dot of a project in its colour; an outline of dashes for a thread with no project. */
@Composable
private fun ProjectDot(place: Int?, ink: Color) {
  val color = place?.let { J3Palette.projects.getOrNull(it) }?.let { shadeColor(it) }
  Canvas(Modifier.size(8.dp)) {
    if (color != null) drawCircle(color)
    else drawCircle(ink, radius = size.width / 2 - 0.75f, style = Stroke(width = 1.5f, pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(2.5f, 2f))))
  }
}

/** The mark of the agent of a thread: two letters in a thin outline. Its tooltip says the agent and the model. */
@Composable
private fun AgentMark(mark: String, tip: String, ink: Color) {
  org.jetbrains.jewel.ui.component.Tooltip(tooltip = { Text(tip) }) {
    Text(
      mark, color = ink, fontSize = 10.sp, lineHeight = 14.sp, maxLines = 1, fontWeight = FontWeight.Medium,
      modifier = Modifier.semantics { contentDescription = tip }.border(1.dp, ink.copy(alpha = 0.45f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp),
    )
  }
}

/** A branch that leaves a line and comes to a point of its own: the mark of a worktree. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.worktreeGlyph(ink: Color) {
  val w = size.width
  val stroke = Stroke(width = w * 1.8f / 24f)
  for ((x, y) in listOf(6f to 5f, 6f to 19f, 18f to 7f)) drawCircle(ink, radius = w * 2f / 24f, center = Offset(w * x / 24f, w * y / 24f), style = stroke)
  drawLine(ink, Offset(w * 6f / 24f, w * 7f / 24f), Offset(w * 6f / 24f, w * 17f / 24f), strokeWidth = stroke.width)
  val path = Path().apply { moveTo(w * 18f / 24f, w * 9f / 24f); cubicTo(w * 18f / 24f, w * 14f / 24f, w * 12f / 24f, w * 13f / 24f, w * 6f / 24f, w * 17f / 24f) }
  drawPath(path, ink, style = stroke)
}

/** The link under Settled to the archived list (board `Archive`, 1): `Archived · 14`. */
@Composable
private fun ArchivedLink(text: String, open: () -> Unit) {
  Text(
    text, color = shadeColor(J3Palette.blue), fontSize = TITLE, lineHeight = TITLE_LINE, maxLines = 1,
    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp).semantics { role = Role.Button }.clickable(onClick = open),
  )
}

/** The second line of the buttons of the archived list and of its segments. */
private val ARCHIVE_EDGE = Shade(0xB4B8C4, 0x4E5157)

/**
 * The archived list (board `Archive`, 2 and 3), in place of the thread list: back, its title, `All projects` /
 * `This project`, and a row for each archived thread with `Restore` and `Delete…`; or the words of an empty list.
 */
@Composable
private fun ArchivedPanel(list: ArchivedList, actions: ThreadsPanelActions, modifier: Modifier = Modifier) {
  val dim = JewelTheme.globalColors.text.info
  androidx.compose.foundation.layout.BoxWithConstraints(modifier.fillMaxWidth()) {
    // As the board where it fits; narrower, the choice and the buttons go under the words, which are then not cut.
    val oneLine = archivedOnOneLine(maxWidth.value.toInt())
    Column(Modifier.fillMaxSize()) {
      Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
          "‹", color = dim, fontSize = 16.sp, lineHeight = TITLE_LINE,
          modifier = Modifier.semantics { contentDescription = "Back to threads"; role = Role.Button }.clickable { actions.closeArchived() }.padding(horizontal = 4.dp),
        )
        Text(list.title, fontSize = TITLE, lineHeight = TITLE_LINE, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (list.scopes && oneLine) Segments(listOf("All projects", "This project"), if (list.all) 0 else 1) { actions.archivedScope(it == 0) }
      }
      if (list.scopes && !oneLine) Box(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 6.dp)) {
        Segments(listOf("All projects", "This project"), if (list.all) 0 else 1) { actions.archivedScope(it == 0) }
      }
      Box(Modifier.fillMaxWidth().height(1.dp).background(themeColor(ThemeKeys.LINE, J3Palette.line)))
      if (list.rows.isEmpty()) Text(list.empty.orEmpty(), color = dim, fontSize = TITLE, modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp))
      else LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
        items(list.rows, key = { it.id }) { row -> ArchivedRowView(row, actions, oneLine) }
      }
    }
  }
}

@Composable
private fun ArchivedRowView(row: j3.threads.ArchivedRow, actions: ThreadsPanelActions, oneLine: Boolean) {
  @Composable
  fun Words(modifier: Modifier) = Column(modifier) {
    Text(row.title, fontSize = TITLE, lineHeight = TITLE_LINE, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text("${row.project} · archived ${row.ago}", color = JewelTheme.globalColors.text.info, fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
  Column(Modifier.fillMaxWidth()) {
    if (oneLine) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
      Words(Modifier.weight(1f))
      EdgeButton("Restore") { actions.restore(row.id) }
      EdgeButton("Delete…") { actions.delete(row.id) }
    }
    else Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Words(Modifier.fillMaxWidth())
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        EdgeButton("Restore") { actions.restore(row.id) }
        EdgeButton("Delete…") { actions.delete(row.id) }
      }
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(shadeColor(J3Palette.hover)))
  }
}

/** A small button with a thin edge, as the boards draw `Restore` and `Delete…`. */
@Composable
private fun EdgeButton(text: String, onClick: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  val shape = RoundedCornerShape(6.dp)
  Text(
    text, fontSize = TITLE, lineHeight = TITLE_LINE, maxLines = 1,
    modifier = Modifier.background(if (hovered) shadeColor(J3Palette.hover) else Color.Transparent, shape).border(1.dp, shadeColor(ARCHIVE_EDGE), shape)
      .hoverable(source).semantics { role = Role.Button }.clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 2.dp),
  )
}

/** Choices side by side in one edge, the one that is on filled: `All projects` / `This project`. */
@Composable
private fun Segments(choices: List<String>, on: Int, pick: (Int) -> Unit) {
  val shape = RoundedCornerShape(6.dp)
  val edge = shadeColor(ARCHIVE_EDGE)
  Row(Modifier.border(1.dp, edge, shape).clip(shape), verticalAlignment = Alignment.CenterVertically) {
    for ((at, choice) in choices.withIndex()) {
      if (at > 0) Box(Modifier.size(width = 1.dp, height = TITLE_LINE.value.dp + 4.dp).background(edge))
      Text(
        choice, fontSize = TITLE, lineHeight = TITLE_LINE, maxLines = 1,
        modifier = Modifier.background(if (at == on) shadeColor(J3Palette.selection) else Color.Transparent)
          .semantics { role = Role.RadioButton; stateDescription = if (at == on) "selected" else "not selected" }
          .clickable { if (at != on) pick(at) }.padding(horizontal = 10.dp, vertical = 2.dp),
      )
    }
  }
}

/** The chip of a thread's pull request (board `Main`): purple when merged, green when open, red when closed, dim when a draft. */
@Composable
private fun PullChip(text: String, tone: j3.pulls.PullTone?) {
  val (ink, ground) = when (tone) {
    j3.pulls.PullTone.MERGED -> PULL_MERGED to PULL_MERGED_GROUND
    j3.pulls.PullTone.OPEN -> J3Palette.green to PULL_OPEN_GROUND
    j3.pulls.PullTone.CLOSED -> J3Palette.red to J3Palette.redGround
    else -> J3Palette.dim to null
  }
  Text(
    text, color = shadeColor(ink), fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1,
    modifier = Modifier.semantics { contentDescription = "Pull request $text" }
      .then(if (ground != null) Modifier.background(shadeColor(ground), RoundedCornerShape(9.dp)) else Modifier).padding(horizontal = 7.dp),
  )
}

private val PULL_MERGED = Shade(0x6B3FC0, 0xC7B0FA)
private val PULL_MERGED_GROUND = Shade(0xEDE3FD, 0x352A4D)
private val PULL_OPEN_GROUND = Shade(0xE3F2E5, 0x1F3326)
