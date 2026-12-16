package j3.ui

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
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.intellij.openapi.diagnostic.Logger
import j3.ui.kit.IconButton
import j3.ui.kit.IconButtonSize
import j3.ui.kit.Kit
import j3.ui.kit.KitField
import j3.ui.kit.KitList
import j3.ui.kit.KitListState
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitThreadChild
import j3.ui.kit.KitThreadRow
import j3.ui.kit.ListKey
import j3.ui.kit.RowShown
import j3.ui.kit.SectionLabel
import j3.ui.kit.SectionTone
import j3.ui.kit.kitFocusRing
import j3.ui.kit.kitListRowBehaviour
import j3.ui.kit.rememberRowShown
import j3.ui.kit.shown
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text

private val LOG = Logger.getInstance("j3.ui.ThreadsPanel")

/** What the thread list can ask for. */
class ThreadsPanelActions(
  val newThread: () -> Unit = {},
  val open: (threadId: String) -> Unit = {},
  /** Opens the thread at the line of its subagent [itemKey]. */
  val openAt: (threadId: String, itemKey: String) -> Unit = { _, _ -> },
  val settle: (threadId: String, settled: Boolean) -> Unit = { _, _ -> },
  /** Pins the thread ([on]) or takes its pin off. */
  val pin: (threadId: String, on: Boolean) -> Unit = { _, _ -> },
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
  /** The shortcut of New Thread as the keymap has it, for the tooltip of `+`; empty for none. */
  val newThreadKey: () -> String = { "" },
)

/** The test tag of the thread list. */
const val THREAD_LIST = "thread-list"

/** The line icons of the panel (Kit.png frame 3 `I`, ThreadListA.png). */
internal object ThreadListIcons {
  val search = listOf("M7 3a4 4 0 1 0 0 8a4 4 0 1 0 0-8", "M10 10l3.5 3.5")
  val sort = listOf("M3 4.5h10M5 8h6M7 11.5h2")
  val plus = listOf("M8 3.5v9M3.5 8h9")
  val settle = listOf("M3.5 8.5l3 3 6-7")
  val pin = listOf("M9.5 2.5l4 4-1.7.6-2.3 2.3.3 2.6-1.2 1.2-6-6 1.2-1.2 2.6.3 2.3-2.3z", "M5.5 10.5L2.5 13.5")
  val more = listOf("M3.4 8a.6 .6 0 1 0 1.2 0a.6 .6 0 1 0-1.2 0", "M7.4 8a.6 .6 0 1 0 1.2 0a.6 .6 0 1 0-1.2 0", "M11.4 8a.6 .6 0 1 0 1.2 0a.6 .6 0 1 0-1.2 0")
  val starter = listOf("M11.5 11.5L4.5 4.5", "M4.5 9.5v-5h5")
  val reopen = listOf("M7 4L3 8l4 4", "M3.5 8h9")
}

/** The icon and the tooltip of a row's [button]; [starter] is the title of the thread that started it. */
internal fun rowButtonLook(button: HoverButton, starter: String?): Pair<List<String>, String> = when (button) {
  HoverButton.Settle -> ThreadListIcons.settle to "Settle — moves to Settled"
  HoverButton.Pin -> ThreadListIcons.pin to "Pin"
  HoverButton.Unpin -> ThreadListIcons.pin to "Unpin"
  HoverButton.OpenStarter -> ThreadListIcons.starter to "Open ${starter.orEmpty()}"
  HoverButton.More -> ThreadListIcons.more to "More actions"
  HoverButton.Reopen -> ThreadListIcons.reopen to "Reopen thread"
}

/** What [button] of [row] does. */
private fun rowButtonAct(button: HoverButton, row: ThreadRow, actions: ThreadsPanelActions): () -> Unit = when (button) {
  HoverButton.Settle -> { { actions.settle(row.threadId, true) } }
  HoverButton.Pin -> { { actions.pin(row.threadId, true) } }
  HoverButton.Unpin -> { { actions.pin(row.threadId, false) } }
  HoverButton.OpenStarter -> { { row.startedBy?.threadId?.let(actions.open) } }
  HoverButton.More -> { { actions.menu(row.threadId) } }
  HoverButton.Reopen -> { { actions.settle(row.threadId, false) } }
}

/**
 * The buttons of [row] ([hoverButtons]) as icon buttons. [onHover]: the row is under the pointer. [source] follows the
 * pointer over the buttons.
 */
@Composable
internal fun ThreadRowButtons(row: ThreadRow, actions: ThreadsPanelActions, onHover: Boolean, source: MutableInteractionSource = remember { MutableInteractionSource() }) {
  Row(Modifier.hoverable(source), horizontalArrangement = Arrangement.spacedBy(j3.ui.kit.ROW_ACTION_GAP.dp), verticalAlignment = Alignment.CenterVertically) {
    for (button in hoverButtons(row)) {
      val (icon, tip) = rowButtonLook(button, row.startedBy?.title)
      IconButton(icon, tip, onClick = rowButtonAct(button, row, actions), size = IconButtonSize.Row, onSelection = row.selected, onHoverGround = onHover && !row.selected)
    }
  }
}

/**
 * What the tooltip of [row] says until the row has its card (#47, Task 16): why a settled thread keeps its worktree,
 * then the card's lines ([tipLines]), one a line.
 */
internal fun rowTipText(row: ThreadRow): String =
  (listOfNotNull(row.tip.takeIf { it.isNotEmpty() }) + tipLines(row).map { line -> listOf(line.text, line.muted).filter { it.isNotEmpty() }.joinToString(" · ") })
    .filter { it.isNotEmpty() }.joinToString("\n")

@Composable
fun ThreadsPanel(state: ThreadsPanelState, actions: ThreadsPanelActions = ThreadsPanelActions(), bar: SettleBar? = null, hits: MessageHits = MessageHits(), typeQuery: String? = null,
  clone: j3.projects.CloneNotice? = null,
  /** The thread whose row the list opens its section for and scrolls to; null for none. */
  locate: LocateRequest? = null,
  /** The archived list, shown in place of the thread list while it is open; null for the thread list. */
  archived: ArchivedList? = null,
) {
  LaunchedEffect(Unit) { LOG.info("j3 threads panel composed") }
  var typed by remember { mutableStateOf("") }
  // A query asked for from outside the field is typed into it.
  LaunchedEffect(typeQuery) { if (typeQuery != null) typed = typeQuery }
  LaunchedEffect(typed) { actions.search(typed) }
  // Only what was found for the query as it is now: hits for an earlier query would be rows that do not match.
  val messageHits = hits.forQuery(typed)
  // Worked out once for what it depends on, not on every recomposition, and the ids below come from the same result.
  val shown = remember(state, typed, messageHits) { state.search(typed, messageHits) }
  var collapsed by remember { mutableStateOf(INITIALLY_COLLAPSED) }
  // The threads whose subagents the user closed with the row's chevron.
  var closedKids by remember { mutableStateOf(emptySet<String>()) }
  val items = remember(shown, typed, collapsed, closedKids) { threadListItems(shown, typed, collapsed, closedKids) }
  // Next and Previous go through the rows that are on show, in the order drawn.
  val shownIds = remember(items) { idsOfShown(items) }
  LaunchedEffect(shownIds) { actions.shown(shownIds) }
  val list = remember { KitListState() }
  // The list as it is when the row is looked for, not as it was when the request came.
  val latest by androidx.compose.runtime.rememberUpdatedState(state)
  val latestKids by androidx.compose.runtime.rememberUpdatedState(closedKids)
  LaunchedEffect(locate) {
    val request = locate ?: return@LaunchedEffect
    try {
      // A filter that hid the thread is being taken off: until the list has the row.
      val target = androidx.compose.runtime.snapshotFlow { locateTarget(latest, request.threadId) }.filterNotNull().first()
      // Nothing hides the row: the field is emptied and the row's section opened.
      typed = ""
      collapsed = collapsed - target.first
      // Once the list has been drawn with the row in it. Its place is taken from the list as it is then.
      androidx.compose.runtime.withFrameNanos { }
      val now = locateTarget(latest, request.threadId) ?: return@LaunchedEffect
      collapsed = collapsed - now.first
      listIndex(threadListItems(latest, "", collapsed, latestKids), request.threadId)?.let { list.scroll.animateScrollToItem(it) }
    }
    finally {
      // Also when the user scrolled meanwhile, which ends the scrolling here: the request is over.
      actions.located(request)
    }
  }
  fun fold(group: String, close: Boolean) {
    collapsed = if (close) collapsed + group else collapsed - group
  }
  fun foldKids(threadId: String, close: Boolean) {
    closedKids = if (close) closedKids + threadId else closedKids - threadId
  }
  Column(Modifier.fillMaxSize()) {
    if (archived != null) ArchivedPanel(archived, actions, Modifier.weight(1f))
    else {
      ThreadsHeader(typed, { typed = it }, actions, state.filtered)
      if (state.groups.isEmpty() && state.filtered) {
        // The filter by label or unread leaves nothing: said, and the filter's button is where it is taken off.
        Text("No thread passes the filter.", color = JewelTheme.globalColors.text.info, modifier = Modifier.padding(horizontal = 12.dp))
        // The archived threads are not filtered: they stay in reach.
        state.archivedLink?.let { Box(Modifier.padding(horizontal = 4.dp)) { OldArchivedLink(it, actions.openArchived) } }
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
          StartText("A thread works in a project folder, or in a folder of its own.", color = JewelTheme.globalColors.text.info, fontSize = 12.sp)
          StartButtons("Add project", actions.addProject, actions.startWithoutProject)
          // Everything is archived: the archived threads are still in reach.
          state.archivedLink?.let { OldArchivedLink(it, actions.openArchived) }
        }
      }
      else if (shown.groups.isEmpty()) {
        Text("No thread matches.", color = JewelTheme.globalColors.text.info, modifier = Modifier.padding(horizontal = 12.dp))
      }
      if (state.groups.isNotEmpty()) {
        KitList(
          items.size, list, Modifier.weight(1f).fillMaxWidth().padding(start = KitSpace.dp.s2, end = KitSpace.dp.s2, bottom = KitSpace.dp.s2).testTag(THREAD_LIST),
          label = { itemLabel(items[it], state.archivedLink) },
          onOpen = { index ->
            when (val item = items.getOrNull(index)) {
              is ThreadListItem.Head -> fold(item.group.id, !item.closed)
              is ThreadListItem.Row -> actions.open(item.row.threadId)
              is ThreadListItem.Child -> actions.openAt(item.threadId, item.child.key)
              ThreadListItem.Archived -> actions.openArchived()
              null -> {}
            }
          },
          onMenu = { index -> (items.getOrNull(index) as? ThreadListItem.Row)?.let { actions.menu(it.row.threadId) } },
          // Left closes a head or a row's subagents, Right opens them.
          onKey = { index, key ->
            val close = key == ListKey.Left
            if (key != ListKey.Left && key != ListKey.Right) false
            else when (val item = items.getOrNull(index)) {
              is ThreadListItem.Head -> { fold(item.group.id, close); true }
              is ThreadListItem.Row -> item.row.children.isNotEmpty().also { if (it) foldKids(item.row.threadId, close) }
              else -> false
            }
          },
          key = { items[it].key },
          gap = KitSpace.s0_5,
        ) { index, rowShown ->
          when (val item = items[index]) {
            is ThreadListItem.Head -> ThreadHead(item, rowShown) { fold(item.group.id, !item.closed) }
            is ThreadListItem.Row -> ThreadListRow(item.row, rowShown, actions, kidsOpen = item.row.threadId !in closedKids) {
              foldKids(item.row.threadId, item.row.threadId !in closedKids)
            }
            is ThreadListItem.Child -> KitThreadChild(item.child, onOpen = { actions.openAt(item.threadId, item.child.key) }, inList = rowShown)
            ThreadListItem.Archived -> state.archivedLink?.let { ArchivedLink(it, rowShown, actions.openArchived) }
          }
        }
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

/** What an item of the list is called when typing jumps to it. */
private fun itemLabel(item: ThreadListItem, archivedLink: String?): String = when (item) {
  is ThreadListItem.Head -> item.group.title
  is ThreadListItem.Row -> item.row.title
  is ThreadListItem.Child -> item.child.task
  ThreadListItem.Archived -> archivedLink.orEmpty()
}

/**
 * The header of the list (Kit.png frame 3 `panel()`): `headerH` high, padding 0 × `s2`, gap `s1`. The field filters
 * threads; `Group and sort` opens its menu under itself and has an accent dot while a filter is [filtering]; `+` starts
 * a new thread.
 */
@Composable
private fun ThreadsHeader(query: String, onQuery: (String) -> Unit, actions: ThreadsPanelActions, filtering: Boolean) {
  var bounds by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
  val host = LocalHostPanel.current
  val key = remember { actions.newThreadKey() }
  Row(
    Modifier.fillMaxWidth().height(Kit.size.headerH.dp).padding(horizontal = KitSpace.dp.s2),
    horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s1), verticalAlignment = Alignment.CenterVertically,
  ) {
    KitField(query, onQuery, Modifier.weight(1f), placeholder = "Filter threads", icon = ThreadListIcons.search)
    // Where the button is in its panel: the menu opens under it, for a press with the keyboard too.
    Box(Modifier.onGloballyPositioned { bounds = it.boundsInRoot() }) {
      IconButton(ThreadListIcons.sort, groupAndSortName(filtering), onClick = { actions.listMenu(host(), bounds) })
      if (filtering) Box(Modifier.align(Alignment.TopEnd).size(Kit.size.dot.dp).clip(CircleShape).background(Kit.colors.accent, CircleShape))
    }
    IconButton(ThreadListIcons.plus, if (key.isEmpty()) "New Thread" else "New Thread $key", onClick = actions.newThread)
  }
}

/**
 * The head of a section: Needs you in `warning`, the others quiet. Pinned has no count, an open Settled neither (its
 * count shows while closed). Every head folds; the chevron shows on Settled, which starts closed, and on a closed head.
 */
@Composable
private fun ThreadHead(item: ThreadListItem.Head, shown: RowShown, onToggle: () -> Unit) {
  val group = item.group
  val count = when (group.id) {
    PINNED_ID -> null
    SETTLED_ID -> group.count.takeIf { item.closed }
    else -> group.count
  }
  SectionLabel(
    group.title, tone = if (group.id == NEEDS_YOU_ID) SectionTone.Warning else SectionTone.Quiet, count = count,
    expanded = !item.closed, onToggle = onToggle, inList = shown, chevron = group.id == SETTLED_ID || item.closed,
  )
}

/**
 * A thread's row in the list: the kit's row with its buttons ([hoverButtons]), each also a custom action. The right
 * press opens its menu, and on macOS so does Control with the left button ([opensRowMenu]).
 */
@Composable
private fun ThreadListRow(row: ThreadRow, shown: RowShown, actions: ThreadsPanelActions, kidsOpen: Boolean, onToggleKids: () -> Unit) {
  val state = rememberRowShown()
  val over = state.shown().over
  // The row's tooltip gives way to the tooltip of a button under the pointer.
  val buttonsSource = remember { MutableInteractionSource() }
  val overButtons by buttonsSource.collectIsHoveredAsState()
  val tip = remember(row) { rowTipText(row) }
  val custom = hoverButtons(row).map { button ->
    val act = rowButtonAct(button, row, actions)
    CustomAccessibilityAction(rowButtonLook(button, row.startedBy?.title).second) { act(); true }
  }
  Box(
    Modifier.pointerInput(row.threadId) {
      awaitPointerEventScope {
        while (true) {
          val event = awaitPointerEvent(PointerEventPass.Initial)
          // The right press is the kit row's; Control with the left button is taken here, before the row opens the thread.
          if (event.type == PointerEventType.Press &&
              opensRowMenu(false, event.buttons.isPrimaryPressed, event.keyboardModifiers.isCtrlPressed, com.intellij.openapi.util.SystemInfo.isMac)) {
            event.changes.forEach { it.consume() }
            actions.menu(row.threadId)
          }
        }
      }
    },
  ) {
    j3.ui.kit.KitTooltip(tip, enabled = tip.isNotEmpty() && !overButtons) {
      KitThreadRow(
        row, inList = shown, kidsOpen = kidsOpen, onToggleKids = onToggleKids, buttons = { ThreadRowButtons(row, actions, over, buttonsSource) },
        onStarter = actions.open, onOpen = { actions.open(row.threadId) }, onMenu = { actions.menu(row.threadId) }, customActions = custom, state = state,
      )
    }
  }
}

/** The link under every section to the archived list (ThreadListA.png A2): `body` in `link`, underlined. */
@Composable
private fun ArchivedLink(text: String, shown: RowShown, open: () -> Unit) {
  val state = rememberRowShown()
  val shape = RoundedCornerShape(KitRadius.dp.card)
  BasicText(
    text,
    Modifier.fillMaxWidth().kitFocusRing(shown.ring, shape).kitListRowBehaviour(state, text, null, open)
      .padding(horizontal = KitSpace.dp.s2, vertical = KitSpace.dp.s1_5),
    style = Kit.type.body.copy(color = Kit.colors.link, textDecoration = TextDecoration.Underline), maxLines = 1,
  )
}

/** The size and the line of the words of the archived list and the pages, until they are the kit's (#47, Tasks 12, 13). */
private val TITLE = 13.sp
private val TITLE_LINE = 19.5.sp
private val SMALL = 12.sp
private val SMALL_LINE = 18.sp

/** The link to the archived list on the pages, until they are the kit's (#47, Task 13). */
@Composable
private fun OldArchivedLink(text: String, open: () -> Unit) {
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
