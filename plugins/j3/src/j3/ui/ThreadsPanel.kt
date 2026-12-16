package j3.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.ui.focus.onFocusChanged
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
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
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
  /** The word at the end of a bar that is not the Undo of a settling: Add project, the Undo of a removal (issue #10). */
  val barAct: (BarAct) -> Unit = {},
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
  /**
   * The button "Group and sort" asks for its menu. It gives the panel that holds the button, and the button's bounds.
   * The bounds are in pixels of the Compose root.
   */
  val listMenu: (host: javax.swing.JComponent?, bounds: androidx.compose.ui.geometry.Rect?) -> Unit = { _, _ -> },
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
      // Today's list draws a row's subagents in the row's own item: the items are counted without them.
      listIndex(threadListItems(latest, "", collapsed - now.first, closedKids = latest.threadIds), request.threadId)?.let { list.animateScrollToItem(it) }
    }
    finally {
      // Also when the user scrolled meanwhile, which ends the scrolling here: the request is over.
      actions.located(request)
    }
  }
  Column(Modifier.fillMaxSize()) {
    if (archived != null) ArchivedPanel(archived, actions, Modifier.weight(1f))
    else {
      FilterField(query, actions.listMenu, state.filtered, Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 2.dp))
      if (state.groups.isEmpty() && state.filtered) {
        // The filter by label or unread leaves nothing: said, and the filter's button is where it is taken off.
        Text("No thread passes the filter.", color = dim, modifier = Modifier.padding(horizontal = 12.dp))
        // The archived threads are not filtered: they stay in reach.
        state.archivedLink?.let { Box(Modifier.padding(horizontal = 4.dp)) { ArchivedLink(it, actions.openArchived) } }
      }
      else if (!state.built) {
        // The first build of the list is not there yet: no page for a moment, not the page of a j3 without threads.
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
          Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp).fillMaxWidth().background(JewelTheme.globalColors.borders.normal, RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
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
        Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp).fillMaxWidth().background(JewelTheme.globalColors.borders.normal, RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        // A settled thread's line cuts a long text short, the whole of it in the tooltip; a line about a project wraps.
        Box(Modifier.weight(1f)) {
          org.jetbrains.jewel.ui.component.Tooltip(tooltip = { Text(bar.full) }) { Text(bar.text, maxLines = barMaxLines(bar), overflow = TextOverflow.Ellipsis) }
        }
        val act = bar.act
        val word = Modifier.padding(start = 12.dp)
        if (act != null) Text(act.words, color = JewelTheme.globalColors.outlines.focused, maxLines = 1, softWrap = false, modifier = word.clickable { actions.barAct(act) })
        else if (bar.canUndo) Text("Undo", color = JewelTheme.globalColors.outlines.focused, maxLines = 1, softWrap = false, modifier = word.clickable { actions.undoSettle(bar.threadId) })
      }
    }
  }
}

/** The size and the line of the title of a row, and of the smaller words of it, as the boards have them. */
private val TITLE = 13.sp
private val TITLE_LINE = 19.5.sp
private val SMALL = 12.sp
private val SMALL_LINE = 18.sp

/** The size and the line of the title of a thread's row. */
private val ROW_TITLE = 14.sp
private val ROW_TITLE_LINE = 21.sp

/** The head of a section of the list: the title in sentence case. A closed head adds the count and a `›` at the right. A click closes and opens the section. */
@Composable
private fun SectionHead(group: ThreadGroup, first: Boolean, closed: Boolean, onClick: () -> Unit) {
  val ink = JewelTheme.globalColors.text.info
  Row(
    Modifier.fillMaxWidth().semantics { contentDescription = "${group.title}, ${group.rows.size}"; role = Role.Button }.clickable(onClick = onClick)
      .padding(start = 6.dp, end = 6.dp, top = if (first) 8.dp else 10.dp, bottom = 2.dp).heightIn(min = 18.dp),
    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(sectionHeadText(group.title, group.rows.size, closed), color = ink, fontSize = 12.sp, lineHeight = 18.sp, maxLines = 1)
    if (closed) Text("›", color = ink, fontSize = 12.sp, lineHeight = 18.sp, maxLines = 1)
  }
}

/**
 * The top of the list, as the boards draw it. It has the search glyph, and `Filter threads` while the field is empty, in 14 sp
 * with no outline. At its right is the icon button "Group and sort", which asks for the menu of [listMenu].
 * The button has a dot while a filter is [filtering]. The field takes the width that the button leaves.
 */
@Composable
private fun FilterField(query: androidx.compose.foundation.text.input.TextFieldState, openMenu: (host: javax.swing.JComponent?, bounds: androidx.compose.ui.geometry.Rect?) -> Unit, filtering: Boolean, modifier: Modifier = Modifier) {
  val dim = JewelTheme.globalColors.text.info
  val source = remember { MutableInteractionSource() }
  val focus = remember { androidx.compose.ui.focus.FocusRequester() }
  var bounds by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
  val host = LocalHostPanel.current
  Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
    Row(
      // A click on the glyph or beside the text puts the caret into the field.
      Modifier.weight(1f).clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { focus.requestFocus() },
      horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
      Canvas(Modifier.size(15.dp)) {
        val w = size.width
        drawCircle(dim, radius = w * 7f / 24f, center = Offset(w * 11f / 24f, w * 11f / 24f), style = Stroke(width = w * 1.8f / 24f))
        drawLine(dim, Offset(w * 16.5f / 24f, w * 16.5f / 24f), Offset(w * 20f / 24f, w * 20f / 24f), strokeWidth = w * 1.8f / 24f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
      }
      Box(Modifier.weight(1f).heightIn(min = 21.dp), contentAlignment = Alignment.CenterStart) {
        if (query.text.isEmpty()) Text("Filter threads", color = dim, fontSize = FIELD, maxLines = 1)
        androidx.compose.foundation.text.BasicTextField(
          state = query, modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Filter threads" }, interactionSource = source,
          lineLimits = androidx.compose.foundation.text.input.TextFieldLineLimits.SingleLine,
          textStyle = JewelTheme.defaultTextStyle.copy(color = JewelTheme.globalColors.text.normal, fontSize = FIELD),
          cursorBrush = androidx.compose.ui.graphics.SolidColor(JewelTheme.globalColors.text.normal),
        )
      }
    }
    // Where the button is in its panel: the menu opens under it, for a press with the keyboard too.
    val dot = JewelTheme.globalColors.outlines.focused
    j3.ui.chat.IconBox(groupAndSortName(filtering), onClick = { openMenu(host(), bounds) }, modifier = Modifier.onGloballyPositioned { bounds = it.boundsInRoot() }, size = 28.dp) { ink ->
      val w = size.width
      val stroke = w * 1.7f / 24f
      for ((y, from, to) in listOf(Triple(6f, 4f, 20f), Triple(12f, 7f, 17f), Triple(18f, 10f, 14f))) {
        drawLine(ink, Offset(w * from / 24f, w * y / 24f), Offset(w * to / 24f, w * y / 24f), strokeWidth = stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round)
      }
      if (filtering) drawCircle(dot, radius = w * 3.2f / 24f, center = Offset(w * 20.5f / 24f, w * 2.5f / 24f))
    }
  }
}

/** The size of the words in the filter field. */
private val FIELD = 14.sp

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
    Text(child.word, color = subagentWordShade(child.status)?.let { shadeColor(it) } ?: dim, fontSize = 12.sp, maxLines = 1)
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

/**
 * The tooltip of a row says why a settled thread keeps its worktree, and the marks of the row as words.
 * The row keeps its place with or without a tip. A tip that comes or goes does not take a press away.
 */
@Composable
private fun ThreadRowOwn(row: ThreadRow, actions: ThreadsPanelActions, closed: Boolean, onToggleChildren: () -> Unit) {
  val words = listOfNotNull(row.tip.takeIf { it.isNotEmpty() }) + rowTipWords(row)
  org.jetbrains.jewel.ui.component.Tooltip(
    tooltip = { Column { for (word in words) Text(word) } }, enabled = words.isNotEmpty(),
  ) { ThreadRowDrawn(row, actions, closed, onToggleChildren) }
}

@Composable
private fun ThreadRowDrawn(row: ThreadRow, actions: ThreadsPanelActions, closed: Boolean, onToggleChildren: () -> Unit) {
  val dim = JewelTheme.globalColors.text.info
  // The first and the third line, and the title of a settled thread: quieter than a title.
  val soft = shadeColor(if (row.selected) J3Palette.onSelection else J3Palette.soft)
  val shape = RoundedCornerShape(9.dp)
  val source = remember { MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  var focusWithin by remember { mutableStateOf(false) }
  val line = themeColor(ThemeKeys.LINE, J3Palette.line)
  // The thread in front has the ground of what is picked and a thin outline; the row under the pointer a fainter ground.
  val fill = when {
    row.selected -> themeColor(ThemeKeys.SELECTION, J3Palette.selection)
    hovered -> JewelTheme.globalColors.borders.normal.copy(alpha = 0.35f)
    else -> Color.Transparent
  }
  val oneLine = row.kind == RowKind.SETTLED
  val controls = rowControls(row.kind, hovered, row.selected, focusWithin)
  // Three lines that read as one block: the project and the time, the title alone, then the branch and the state word.
  // The colour label: a thin bar at the row's left edge, in the padding beside the words.
  val bar = labelColour(row.label, JewelTheme.isDark)
  Column(
    Modifier.fillMaxWidth().background(fill, shape).then(if (row.selected) Modifier.border(1.dp, line, shape) else Modifier).hoverable(source)
      // Unread has no mark of its own to describe: the row says it, with its label.
      .then(rowSaid(row, row.label.takeIf { bar != null })?.let { said -> Modifier.semantics { stateDescription = said } } ?: Modifier)
      .then(if (bar == null) Modifier else Modifier.drawBehind {
        val inset = (if (oneLine) 4.dp else 6.dp).toPx()
        drawRoundRect(bar, topLeft = Offset(2.dp.toPx(), inset), size = androidx.compose.ui.geometry.Size(3.dp.toPx(), size.height - 2 * inset), cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()))
      })
      // The right button, and Control with the left one on macOS, open the row's menu, as its ⋮ button does. The press is
      // taken in the first pass, so the click below that opens the thread does not see it.
      .pointerInput(row.threadId) {
        awaitPointerEventScope {
          while (true) {
            val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
            if (event.type == androidx.compose.ui.input.pointer.PointerEventType.Press &&
                opensRowMenu(event.buttons.isSecondaryPressed, event.buttons.isPrimaryPressed, event.keyboardModifiers.isCtrlPressed, com.intellij.openapi.util.SystemInfo.isMac)) {
              event.changes.forEach { it.consume() }
              actions.menu(row.threadId)
            }
          }
        }
      }
      // Before the clickable: the row has the focus when it or a button in it has.
      .onFocusChanged { focusWithin = it.hasFocus }
      .clickable(interactionSource = source, indication = null) { actions.open(row.threadId) }.padding(horizontal = 10.dp, vertical = if (oneLine) 5.dp else 8.dp),
    verticalArrangement = Arrangement.spacedBy(2.dp),
  ) {
    // The time of an unread row is drawn as text, not dim: with the heavier title it is how the row says so.
    val timeColour = if (unreadLook(row.unread).timeAsText) JewelTheme.globalColors.text.normal else soft
    if (!oneLine) Row(Modifier.heightIn(min = 18.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
      // The name gives way to the time: it is cut where the time begins.
      Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        ProjectDot(row.projectMark, soft)
        Text(row.projectLabel, color = soft, fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (row.pinMark) Canvas(Modifier.size(10.dp).semantics { contentDescription = "Pinned" }) { pin(dim) }
      }
      if (settleShown(row.kind, hovered, row.selected, focusWithin)) {
        // Hidden until the pointer or the focus is on the row, and then in place of the time.
        org.jetbrains.jewel.ui.component.Tooltip(tooltip = { Text("Mark as dealt with; moves to Settled") }) {
          Text(
            "\u2713 Settle", color = shadeColor(J3Palette.blue), fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1, softWrap = false,
            modifier = Modifier.semantics { contentDescription = "Settle thread"; role = Role.Button }.clickable { actions.settle(row.threadId, true) },
          )
        }
      }
      else if (row.kind == RowKind.DRAFT) Text(row.chip, color = soft, fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1, softWrap = false)
      else if (row.time.isNotEmpty()) Text(row.time, color = timeColour, fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1, softWrap = false)
    }
    // The title alone, so it has the whole width. In a settled row it shares its one line with the controls.
    Row(Modifier.heightIn(min = 21.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
      // The mark that closes and opens the subagents under the row.
      if (row.children.isNotEmpty()) Text(
        if (closed) "\u25b8" else "\u25be", color = dim,
        modifier = Modifier.semantics { contentDescription = if (closed) "Show subagents" else "Hide subagents"; role = Role.Button }.clickable(onClick = onToggleChildren),
      )
      // Unread: the title heavier, and the time above as text. No dot: the row's one dot is the project's.
      Text(
        row.title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f), fontSize = ROW_TITLE, lineHeight = ROW_TITLE_LINE,
        color = if (oneLine) soft else JewelTheme.globalColors.text.normal, fontWeight = if (row.unread) FontWeight(unreadLook(true).titleWeight) else if (oneLine) null else FontWeight.Medium,
      )
      if (oneLine) {
        // A settled row is one line, as on the board: its pull request's chip at the right of the title.
        row.pull?.let { PullChip(it, row.pullTone, row.selected) }
        if (row.pinMark) Canvas(Modifier.size(11.dp).semantics { contentDescription = "Pinned" }) { pin(dim) }
        for (control in controls) when (control) {
          RowControl.REOPEN -> RowButton("Reopen thread", { actions.settle(row.threadId, false) }) { back(it) }
          RowControl.MENU -> RowButton("More actions", { actions.menu(row.threadId) }) { dots(it) }
        }
      }
      // A row with no third line has its state word and menu button here. The title is cut before them. The height is the same with or without the button.
      else {
        if (stateOnTitleLine(row)) rowState(row)?.let { RowStateWord(row, it, soft) }
        if (menuOnTitleLine(row) && RowControl.MENU in controls) RowButton("More actions", { actions.menu(row.threadId) }) { dots(it) }
      }
    }
    if (thirdLineShown(row)) Row(Modifier.heightIn(min = 18.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
      // The words give way to what is at the right: they are cut, and the state word and the menu stay.
      Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (worktreeMarkShown(row)) Canvas(Modifier.size(12.dp).semantics { contentDescription = "Worktree" }) { worktreeGlyph(soft) }
        // A started thread says who started it here (#25, frame 3); the tooltip then says what the line said.
        val starter = row.startedBy
        if (starter != null) StartedByLine(starter, soft, actions)
        // What a thread that works runs or waits for takes the place of the subtitle, which the tooltip then says.
        else rowThirdLine(row).takeIf { it.isNotEmpty() }?.let { Text(it, color = soft, fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)) }
      }
      rowState(row)?.let { RowStateWord(row, it, soft) }
      // Everything else a thread can do is in its menu.
      if (RowControl.MENU in controls && !menuOnTitleLine(row)) RowButton("More actions", { actions.menu(row.threadId) }) { dots(it) }
    }
  }
}

/**
 * `Started by <title>` (#25, frame 3): the title in the colour of a link, cut at the end, and a press on it opens the
 * starter. A starter that is gone has its title in the words' own colour and no link.
 */
@Composable
private fun androidx.compose.foundation.layout.RowScope.StartedByLine(starter: StarterLink, soft: Color, actions: ThreadsPanelActions) {
  Text(STARTED_BY, color = soft, fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1, softWrap = false)
  val id = starter.threadId
  val title = Modifier.weight(1f, fill = false)
  if (id == null) Text(starter.title, color = soft, fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, modifier = title)
  else Text(
    starter.title, color = shadeColor(J3Palette.link), fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
    modifier = title.semantics { contentDescription = starterLinkSaid(starter) }.clickable(role = Role.Button) { actions.open(id) },
  )
}

/** The state word at the right of a row: a word, or its counts of lines in green and red. */
@Composable
private fun RowStateWord(row: ThreadRow, state: RowState, soft: Color) {
  when (state.tone) {
    StateTone.LINES -> row.lines?.let { lines ->
      val (added, removed) = linesText(lines)
      Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(added, color = shadeColor(J3Palette.stateGreen), fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1, softWrap = false)
        Text(removed, color = shadeColor(J3Palette.stateRed), fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1, softWrap = false)
      }
    }
    else -> Text(
      state.text, fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1, softWrap = false,
      color = when (state.tone) {
        StateTone.AMBER -> shadeColor(J3Palette.stateAmber)
        StateTone.RED -> shadeColor(J3Palette.stateRed)
        StateTone.GREEN -> shadeColor(J3Palette.stateGreen)
        else -> soft
      },
    )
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
private fun PullChip(text: String, tone: j3.pulls.PullTone?, selected: Boolean) {
  val (ink, ground) = pullChipLook(tone, selected)
  Text(
    text, color = shadeColor(ink), fontSize = SMALL, lineHeight = SMALL_LINE, maxLines = 1,
    modifier = Modifier.semantics { contentDescription = "Pull request $text" }
      .then(if (ground != null) Modifier.background(shadeColor(ground), RoundedCornerShape(9.dp)) else Modifier).padding(horizontal = 7.dp),
  )
}

// --- The rows of three lines, as the list draws them until it draws version A (#47). ---------------------------------
// These rules read the row as today's list draws it. The list on the kit (#47, Task 11) replaces them, and they go then.

/** A control on a row of the list. */
internal enum class RowControl { REOPEN, MENU }

/**
 * The controls drawn on a row of [kind]: under the pointer, and on the row of the thread in front, where the
 * keyboard reaches them after Next or Previous thread. A settled row has Reopen before its menu.
 */
internal fun rowControls(kind: RowKind, hovered: Boolean, selected: Boolean, focusWithin: Boolean = false): List<RowControl> = when {
  !hovered && !selected && !focusWithin -> emptyList()
  kind == RowKind.SETTLED -> listOf(RowControl.REOPEN, RowControl.MENU)
  else -> listOf(RowControl.MENU)
}

/** How a row says that it is unread: by no dot of its own ([dot] is never true), by the weight of its title, and by its time in the colour of the text instead of dim. */
internal data class UnreadLook(val dot: Boolean, val titleWeight: Int, val timeAsText: Boolean)

/**
 * A row has exactly one dot, the project's: a second one beside it read as nothing in particular. An unread row is
 * told by its heavier title (600) and by its time drawn as text; the colour label keeps its bar at the row's left edge.
 */
internal fun unreadLook(unread: Boolean): UnreadLook = UnreadLook(dot = false, titleWeight = if (unread) 600 else 500, timeAsText = unread)

/** What a row says in words of what it shows by a weight, a colour and a bar: that it is unread, and its colour label. Null for neither. */
internal fun rowStateSaid(label: String?, unread: Boolean): String? = when {
  unread && label != null -> "Unread, label $label"
  unread -> "Unread"
  else -> label?.let { "Label $it" }
}

/**
 * What a row says to a screen reader: its state ([rowStateSaid]), the words of its tooltip ([ThreadRow.tip] and
 * [rowTipWords]). Null when it has none. The tooltip answers the pointer only, so the same words go in the semantics.
 */
internal fun rowSaid(row: ThreadRow, label: String?): String? =
  (listOfNotNull(rowStateSaid(label, row.unread), row.tip.takeIf { it.isNotEmpty() }) + rowTipWords(row)).takeIf { it.isNotEmpty() }?.joinToString(". ")

/** The state word of a row: its [text] and its [tone]. With [StateTone.LINES] the text is `+a \u2212r`, drawn in green and red. */
internal data class RowState(val text: String, val tone: StateTone)

/**
 * The one state word at the right of the third line of [row].
 * A thread that needs the user says the cause, amber or red. A thread that works says `Working`.
 * A done thread says its pull request, else the lines it changed. Null means nothing to say.
 */
internal fun rowState(row: ThreadRow): RowState? {
  val needs = row.status == ThreadStatus.APPROVAL || row.status == ThreadStatus.QUESTION || row.status == ThreadStatus.FAILED || row.status == ThreadStatus.LIMITED
  val failed = row.status == ThreadStatus.FAILED || row.status == ThreadStatus.LIMITED
  fun done(): RowState? = row.pull?.let { RowState(it, StateTone.DIM) }
    ?: row.lines?.let { linesText(it).let { (added, removed) -> RowState("$added $removed", StateTone.LINES) } }
  return when (row.kind) {
    RowKind.NEEDS_YOU -> row.chip.takeIf { it.isNotEmpty() }?.let { RowState(it, if (failed) StateTone.RED else StateTone.AMBER) }
    RowKind.WORKING -> RowState("Working", StateTone.GREEN)
    RowKind.DONE -> done()
    // A found thread can be in any state: it says the same as the row of its section would.
    RowKind.FOUND -> when {
      row.status == ThreadStatus.WORKING -> RowState("Working", StateTone.GREEN)
      needs -> RowState(row.status.label, if (failed) StateTone.RED else StateTone.AMBER)
      else -> done()
    }
    RowKind.DRAFT, RowKind.SETTLED -> null
  }
}

/** The words of the third line of [row]: what a thread that works runs or waits for, else the subtitle. */
internal fun rowThirdLine(row: ThreadRow): String = row.waiting.ifEmpty { row.subtitle }

/**
 * Whether the mark of a worktree stands at the start of the third line of [row].
 * It gives way to the words of a thread that waits.
 */
internal fun worktreeMarkShown(row: ThreadRow): Boolean = row.worktree && row.waiting.isEmpty() && row.startedBy == null

/**
 * Whether [row] draws a third line. It has one when it has words or the mark of a worktree to put on it. Else the
 * row is two lines high. A state word alone does not make a line: it stands on the title line ([stateOnTitleLine]).
 * A settled row is always one line. The pointer, the selection and the focus do not change this.
 */
internal fun thirdLineShown(row: ThreadRow): Boolean = row.kind != RowKind.SETTLED && (row.startedBy != null || rowThirdLine(row).isNotEmpty() || worktreeMarkShown(row))

/** Whether the state word of [row] stands at the right end of its title line. That is so when it has a state word and no third line. */
internal fun stateOnTitleLine(row: ThreadRow): Boolean = row.kind != RowKind.SETTLED && !thirdLineShown(row) && rowState(row) != null

/**
 * Whether the menu button of [row] stands at the right of its title line.
 * A row with no third line has no other place for it.
 */
internal fun menuOnTitleLine(row: ThreadRow): Boolean = row.kind != RowKind.SETTLED && !thirdLineShown(row)

/**
 * The words of the tooltip of [row] that its marks and its third line cannot show. First, the words of the third line
 * when `Started by` ([ThreadRow.startedBy]) took their place, and the subtitle when [ThreadRow.waiting] took its place.
 * Then the agent in full, the checks, and the talk with the thread it was with.
 */
internal fun rowTipWords(row: ThreadRow): List<String> =
  listOfNotNull(rowThirdLine(row).takeIf { row.startedBy != null && it.isNotEmpty() }) +
    listOfNotNull(row.subtitle.takeIf { row.waiting.isNotEmpty() && it.isNotEmpty() }) +
    listOfNotNull(row.agentTip.takeIf { row.agentMark.isNotEmpty() && it.isNotEmpty() }) + row.checkMarks.map { it.second } +
    (if (row.talked.isNotEmpty()) listOf("talks to other threads", row.talked) else emptyList())

/**
 * Whether the row of a [kind] shows `Settle` in place of its time: a done row that is hovered, selected, or has the
 * keyboard focus on it or on a part of it. The focus on the button must keep the button.
 */
internal fun settleShown(kind: RowKind, hovered: Boolean, selected: Boolean, focusWithin: Boolean): Boolean =
  kind == RowKind.DONE && (hovered || selected || focusWithin)
