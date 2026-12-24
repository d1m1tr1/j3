package j3.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.intellij.openapi.diagnostic.Logger
import j3.ui.kit.IconButton
import j3.ui.kit.IconButtonSize
import j3.ui.kit.Kit
import j3.ui.kit.KitDropMark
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
import j3.ui.kit.glideToItem
import j3.ui.kit.kitFocusRing
import j3.ui.kit.kitListRowBehaviour
import j3.ui.kit.kitRowBehaviour
import j3.ui.kit.rememberRowShown
import j3.ui.kit.shown
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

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
  /** Approve once or Deny in a selected row: [choiceId] for the request [key] of [threadId] as drawn at [seenRevision]. */
  val answer: (threadId: String, key: String, choiceId: String, seenRevision: Int) -> Unit = { _, _, _, _ -> },
  /** The shortcut of New Thread as the keymap has it, for the tooltip of `+`; empty for none. */
  val newThreadKey: () -> String = { "" },
  /** Files were dropped on the row of a thread: it opens with them in its message box. Nothing is sent. */
  val drop: (threadId: String, files: List<java.nio.file.Path>) -> Unit = { _, _ -> },
  /** Files of another app were dropped beside the rows: a folder becomes a project. */
  val dropProjects: (files: List<java.nio.file.Path>) -> Unit = {},
  val filters: (javax.swing.JComponent?, androidx.compose.ui.geometry.Rect?) -> Unit = { _, _ -> },
  /** The name typed in the field of a row, and the end of that field with nothing changed. */
  val keepName: (Renaming, String) -> Unit = { _, _ -> },
  val leaveName: (Renaming) -> Unit = {},
  /** The thread whose row has the focus of the list; null when none has. */
  val focusedRow: (String?) -> Unit = {},
)

private val threadFilters by lazy { java.util.ResourceBundle.getBundle("messages.J3ThreadFilters") }

/** The test tag of the thread list. */
const val THREAD_LIST = "thread-list"

/** The line icons of the panel (Kit.png frame 3 `I`, ThreadListA.png). */
internal object ThreadListIcons {
  val filter = listOf("M2 3h12L9 8.5V12l-2 1V8.5z")
  val search = listOf("M7 3a4 4 0 1 0 0 8a4 4 0 1 0 0-8", "M10 10l3.5 3.5")
  val sort = listOf("M3 4.5h10M5 8h6M7 11.5h2")
  val plus = listOf("M8 3.5v9M3.5 8h9")
  val settle = listOf("M3.5 8.5l3 3 6-7")
  val pin = listOf("M9.5 2.5l4 4-1.7.6-2.3 2.3.3 2.6-1.2 1.2-6-6 1.2-1.2 2.6.3 2.3-2.3z", "M5.5 10.5L2.5 13.5")
  val more = listOf("M3.4 8a.6 .6 0 1 0 1.2 0a.6 .6 0 1 0-1.2 0", "M7.4 8a.6 .6 0 1 0 1.2 0a.6 .6 0 1 0-1.2 0", "M11.4 8a.6 .6 0 1 0 1.2 0a.6 .6 0 1 0-1.2 0")
  val starter = listOf("M11.5 11.5L4.5 4.5", "M4.5 9.5v-5h5")
  val reopen = listOf("M7 4L3 8l4 4", "M3.5 8h9")
  val back = reopen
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

@Composable
fun ThreadsPanel(state: ThreadsPanelState, actions: ThreadsPanelActions = ThreadsPanelActions(), bar: SettleBar? = null, hits: MessageHits = MessageHits(), typeQuery: String? = null,
  clone: j3.projects.CloneNotice? = null,
  /** The thread whose row the list opens its section for and scrolls to; null for none. */
  locate: LocateRequest? = null,
  /** The archived list, shown in place of the thread list while it is open; null for the thread list. */
  archived: ArchivedList? = null,
  /** The thread whose row menu is open; null for none. Its row keeps its place while the menu is open. */
  menuFor: String? = null,
  sections: androidx.compose.runtime.MutableState<Set<String>> = remember { mutableStateOf(INITIALLY_COLLAPSED) },
  /** The name that is edited in its row; null for none. That row keeps its place. */
  renaming: Renaming? = null,
) {
  LaunchedEffect(Unit) { LOG.info("j3 threads panel composed") }
  var typed by remember { mutableStateOf("") }
  // A query asked for from outside the field is typed into it.
  LaunchedEffect(typeQuery) { if (typeQuery != null) typed = typeQuery }
  LaunchedEffect(typed) { actions.search(typed) }
  // Only what was found for the query as it is now: hits for an earlier query would be rows that do not match.
  val messageHits = hits.forQuery(typed)
  // The threads whose rows the pointer or the focus is on, and the one whose menu is open: each keeps its place, with
  // its new words, until they leave it (spec 7, [holdRows]).
  var pointed by remember { mutableStateOf(emptySet<String>()) }
  val held = pointed + listOfNotNull(menuFor, renaming?.threadId)
  // The list as it was last drawn, where a held row is taken from.
  val drawn = remember { arrayOfNulls<ThreadsPanelState>(1) }
  val view = remember(state, held) { holdRows(drawn[0] ?: state, state, held).also { drawn[0] = it } }
  // Worked out once for what it depends on, not on every recomposition, and the ids below come from the same result.
  val shown = remember(view, typed, messageHits) { view.search(typed, messageHits) }
  var collapsed by sections
  // The threads whose subagents the user closed with the row's chevron.
  var closedKids by remember { mutableStateOf(emptySet<String>()) }
  val items = remember(shown, typed, collapsed, closedKids) { threadListItems(shown, typed, collapsed, closedKids) }
  // Next and Previous go through the rows that are on show, in the order drawn.
  val shownIds = remember(items) { idsOfShown(items) }
  LaunchedEffect(shownIds) { actions.shown(shownIds) }
  val list = remember { KitListState() }
  // The list as it is when the row is looked for, not as it was when the request came.
  // The list as it is drawn, held rows where they are drawn.
  val latest by androidx.compose.runtime.rememberUpdatedState(view)
  // Off, a System stop and a window behind: the list jumps to the row (#74, Ruling 3).
  val glides by androidx.compose.runtime.rememberUpdatedState(j3.ui.kit.motionRuns())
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
      listIndex(threadListItems(latest, "", collapsed, latestKids), request.threadId)?.let { list.scroll.glideToItem(it) { glides } }
    }
    finally {
      // Also when the user scrolled meanwhile, which ends the scrolling here: the request is over.
      actions.located(request)
    }
  }
  // The requests answered from a row: their buttons stay off; a new request or revision has live ones.
  var pressed by remember { mutableStateOf(emptySet<Pressed>()) }
  fun press(row: ThreadRow, choiceId: String) {
    val request = pressedOf(row) ?: return
    pressed = pressOnce(pressed, request) ?: return
    actions.answer(request.threadId, request.key, choiceId, request.revision)
  }
  fun fold(group: String, close: Boolean) {
    collapsed = if (close) collapsed + group else collapsed - group
  }
  fun foldKids(threadId: String, close: Boolean) {
    closedKids = if (close) closedKids + threadId else closedKids - threadId
  }
  var overPanel by remember { mutableStateOf(false) }
  val dropDrawn by DropDev.shown.collectAsState()
  Box(
    // A folder dragged out of Files is no project: a drop that misses its row must not make it one.
    Modifier.fillMaxSize().dropTarget(DROP_FILES, enabled = archived == null, over = { overPanel = it }, takes = { !ownDrag(it) }) { (it as? Dropped.Files)?.let { files -> actions.dropProjects(files.paths) } },
  ) {
  Column(Modifier.fillMaxSize()) {
    if (archived != null) ArchivedPanel(archived, actions, Modifier.weight(1f))
    else {
      ThreadsHeader(typed, { typed = it }, actions, state.filtered)
      if (state.groups.isEmpty() && state.filtered) {
        // The filter by label or unread leaves nothing: said, and the filter's button is where it is taken off.
        PageLine("No thread passes the filter.")
        // The archived threads are not filtered: they stay in reach.
        state.archivedLink?.let { Box(Modifier.padding(horizontal = KitSpace.dp.s2)) { ArchivedLink(it, null, actions.openArchived) } }
      }
      else if (!state.built) {
        // The first build of the list is not there yet: no page for a moment, not the page of a j3 without threads.
      }
      else if (state.groups.isEmpty()) EmptyPage(state.archivedLink, actions, Modifier.weight(1f))
      else if (hits.searching(typed)) PageLine(threadFilters.getString("searching"))
      else if (shown.groups.isEmpty()) PageLine("No thread matches.")
      if (state.groups.isNotEmpty()) {
        // Keep the notice at the foot of the panel without a keyboard stop for an empty list.
        if (items.isEmpty()) Spacer(Modifier.weight(1f))
        else KitList(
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
          settle = resorting(shown, items),
          hasField = { renaming != null && (items.getOrNull(it) as? ThreadListItem.Row)?.row?.threadId == renaming.threadId },
        ) { index, rowShown ->
          when (val item = items[index]) {
            is ThreadListItem.Head -> ThreadHead(item, rowShown) { fold(item.group.id, !item.closed) }
            is ThreadListItem.Row -> ThreadListRow(
              item.row, rowShown, actions, kidsOpen = item.row.threadId !in closedKids,
              onToggleKids = { foldKids(item.row.threadId, item.row.threadId !in closedKids) },
              onAnswer = { choice -> press(item.row, choice) }, answerPressed = pressedOf(item.row) in pressed,
              onHeld = { on -> val id = item.row.threadId; pointed = if (on) pointed + id else pointed - id }, menuOpen = menuFor != null, menuOwn = menuFor == item.row.threadId,
              renaming = renaming?.takeIf { it.threadId == item.row.threadId },
            )
            is ThreadListItem.Child -> KitThreadChild(item.child, onOpen = { actions.openAt(item.threadId, item.child.key) }, inList = rowShown)
            ThreadListItem.Archived -> state.archivedLink?.let { ArchivedLink(it, rowShown, actions.openArchived) }
          }
        }
      }
      if (clone != null) BarCard(
        clone.text, clone.button, { actions.cancelClone() }, maxLines = CLONE_LINES, danger = clone.problem != null,
      )
    }
    if (bar != null) {
      val act = bar.act
      val word = act?.words ?: "Undo".takeIf { bar.canUndo }
      BarCard(bar.text, word, { if (act != null) actions.barAct(act) else actions.undoSettle(bar.threadId) }, maxLines = barMaxLines(bar), full = bar.full)
    }
  }
  if (overPanel || dropDrawn == "projects") KitDropMark(dropWord("project"), RoundedCornerShape(KitRadius.dp.card))
  }
}

/** What the thread list takes: files, and no pixels of a picture. */
private val DROP_FILES = setOf(DropKind.FILES)

/** The last list that was drawn, how many re-sorts it has seen, and the keys of the items that the last one made. Kept outside the snapshot. */
private class Resorts(var drawn: ThreadsPanelState) {
  var seen = 0
  var keys: List<String> = emptyList()

  /** The last re-sort whose settle something ended before its time. */
  var cut = 0
}

/**
 * Whether the list of [items], drawn from [shown], settles now: from a re-sort ([resorted]) until its
 * [j3.ui.kit.KitMotion.SETTLE_MS] are over, and only where motion may run (board #79 L1). Another change of the items on
 * the way ends it: a fold, a filter and a new row stand at once.
 */
@Composable
private fun resorting(shown: ThreadsPanelState, items: List<ThreadListItem>): Boolean {
  val runs = j3.ui.kit.motionRuns()
  val sorts = remember { Resorts(shown) }
  val keys = remember(items) { items.map { it.key } }
  if (sorts.drawn !== shown) {
    if (resorted(sorts.drawn, shown)) {
      sorts.seen++
      sorts.keys = keys
    }
    sorts.drawn = shown
  }
  var ended by remember { androidx.compose.runtime.mutableIntStateOf(0) }
  val seen = sorts.seen
  LaunchedEffect(seen) {
    if (seen == ended) return@LaunchedEffect
    kotlinx.coroutines.delay(j3.ui.kit.KitMotion.SETTLE_MS + SETTLE_SPARE_MS)
    ended = seen
  }
  // Cut for good: the same rows a moment later, as after a quick fold and unfold, are no settle.
  if (!runs || keys != sorts.keys) sorts.cut = seen
  return seen != ended && seen != sorts.cut
}

/** The room after a settle for its first frames, in ms. */
private const val SETTLE_SPARE_MS = 100L

/** The lines of the clone notice. */
private const val CLONE_LINES = 3

/** A line of a page with no rows (ThreadListA.png A8): `body` in `inkMuted`, `s1` over, `s4` at the sides, `s3` under. */
@Composable
private fun PageLine(text: String) {
  BasicText(
    text, Modifier.padding(start = KitSpace.dp.s4, end = KitSpace.dp.s4, top = KitSpace.dp.s1, bottom = KitSpace.dp.s2),
    style = Kit.type.body.copy(color = Kit.colors.inkMuted),
  )
}

/**
 * The page of a j3 with no thread (ThreadListA.png A8 Empty): in the middle, `What should we work on?` in `heading`, its
 * sentence in `secondary` `inkMuted`, `Add project` primary and `Start without a project` default (side by side, or one
 * under the other where they do not fit), then the archived link. In a window too low for the page, the page scrolls.
 */
@Composable
private fun EmptyPage(archivedLink: String?, actions: ThreadsPanelActions, modifier: Modifier) {
  val colors = Kit.colors
  Column(
    modifier.fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = KitSpace.dp.s4),
    verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s2, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    val centred = androidx.compose.ui.text.style.TextAlign.Center
    BasicText("What should we work on?", style = Kit.type.heading.copy(color = colors.ink, textAlign = centred))
    BasicText("A thread works in a project folder, or in a folder of its own.", style = Kit.type.secondary.copy(color = colors.inkMuted, textAlign = centred))
    RowOrStack(Modifier.padding(top = KitSpace.dp.s1), gap = KitSpace.dp.s2) {
      j3.ui.kit.KitButton("Add project", actions.addProject, kind = j3.ui.kit.ButtonKind.Primary)
      j3.ui.kit.KitButton("Start without a project", actions.startWithoutProject)
    }
    // Everything is archived: the archived threads are still in reach.
    archivedLink?.let { ArchivedLink(it, null, actions.openArchived, Modifier) }
  }
}

/**
 * A card at the panel's foot (ThreadListA.png A8): `surfaceSunken`, `radius-card`, padding `s2` × `s3`, `s2` from the
 * panel's sides and foot. [text] in `body` (in `danger` for a [danger] notice), at most [maxLines], cut; when it is cut
 * the whole of it, [full], is its tooltip, and the words are a Tab stop that shows them whole while it has the focus. [act] is a ghost button at its right that does [onAct].
 */
@Composable
private fun BarCard(text: String, act: String?, onAct: () -> Unit, maxLines: Int, danger: Boolean = false, full: String = text) {
  val colors = Kit.colors
  Row(
    Modifier.padding(start = KitSpace.dp.s2, end = KitSpace.dp.s2, bottom = KitSpace.dp.s2).fillMaxWidth()
      .background(colors.surfaceSunken, RoundedCornerShape(KitRadius.dp.card)).padding(horizontal = KitSpace.dp.s3, vertical = KitSpace.dp.s2),
    horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s3), verticalAlignment = Alignment.Top,
  ) {
    var cut by remember(text) { mutableStateOf(false) }
    // The keyboard's route to words that are cut: Tab stops on them, and while they have the focus they are whole.
    var open by remember(text) { mutableStateOf(false) }
    val more = cut || full != text
    val ringShape = RoundedCornerShape(KitRadius.dp.control)
    Box(
      Modifier.weight(1f).heightIn(min = Kit.size.controlH.dp).kitFocusRing(open, ringShape)
        .onFocusChanged { open = it.isFocused }.focusable(enabled = more || open)
        .semantics { contentDescription = full },
      contentAlignment = Alignment.CenterStart,
    ) {
      j3.ui.kit.KitTooltip(full, enabled = more && !open) {
        BasicText(
          if (open) full else text, style = Kit.type.body.copy(color = if (danger) colors.danger else colors.ink),
          maxLines = if (open) Int.MAX_VALUE else maxLines, overflow = TextOverflow.Ellipsis,
          softWrap = open || maxLines > 1, onTextLayout = { if (!open) cut = it.hasVisualOverflow },
        )
      }
    }
    if (act != null) j3.ui.kit.KitButton(act, onAct, kind = j3.ui.kit.ButtonKind.Ghost)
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
 * threads; `Group and sort` opens its menu under itself and says in its name when a filter is [filtering]; `+` starts
 * a new thread.
 */
@Composable
private fun ThreadsHeader(query: String, onQuery: (String) -> Unit, actions: ThreadsPanelActions, filtering: Boolean) {
  var bounds by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
  var filterBounds by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
  val host = LocalHostPanel.current
  val key = remember { actions.newThreadKey() }
  Row(
    Modifier.fillMaxWidth().height(Kit.size.headerH.dp).padding(horizontal = KitSpace.dp.s2),
    horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s1), verticalAlignment = Alignment.CenterVertically,
  ) {
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f)) {
      KitField(query, onQuery, placeholder = threadFilters.getString("search"), said = "Filter threads",
               icon = ThreadListIcons.search.takeIf { maxWidth >= (Kit.px.body.size * 8).dp })
    }
    Box(Modifier.onGloballyPositioned { filterBounds = it.boundsInRoot() }) {
      val label = threadFilters.getString(if (filtering) "filter.active" else "filter")
      IconButton(ThreadListIcons.filter, label, onClick = { actions.filters(host(), filterBounds) })
    }
    // Where the button is in its panel: the menu opens under it, for a press with the keyboard too.
    Box(Modifier.onGloballyPositioned { bounds = it.boundsInRoot() }) {
      // No dot while filtering: ThreadListA.png A8 draws none. The name says the filter is on.
      IconButton(ThreadListIcons.sort, groupAndSortName(filtering), onClick = { actions.listMenu(host(), bounds) })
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
  val hint = when (group.id) {
    DONE_ID -> threadFilters.getString("done")
    SETTLED_ID -> threadFilters.getString("settled")
    else -> null
  }
  j3.ui.kit.KitTooltip(hint.orEmpty(), enabled = hint != null) {
    SectionLabel(
      group.title, tone = if (group.id == NEEDS_YOU_ID) SectionTone.Warning else SectionTone.Quiet, count = count,
      expanded = !item.closed, onToggle = onToggle, inList = shown, chevron = group.id == SETTLED_ID || item.closed,
      modifier = if (hint == null) Modifier else Modifier.semantics { stateDescription = hint },
    )
  }
}

/**
 * A thread's row in the list: the kit's row with its buttons ([hoverButtons]), each also a custom action. The right
 * press opens its menu, and on macOS so does Control with the left button ([opensRowMenu]).
 */
@Composable
private fun ThreadListRow(
  row: ThreadRow, shown: RowShown, actions: ThreadsPanelActions, kidsOpen: Boolean, onToggleKids: () -> Unit, onAnswer: (String) -> Unit, answerPressed: Boolean,
  onHeld: (Boolean) -> Unit = {},
  /** A row menu is open: no card shows. */
  menuOpen: Boolean = false,
  /** This row's menu is open: the row keeps its height as it keeps its place. */
  menuOwn: Boolean = false,
  /** The name of this row is edited in it. */
  renaming: Renaming? = null,
) {
  // Rename by its key takes the row that has the focus.
  val focused = shown.listFocused && shown.actionsFocus != null
  val tellFocused by androidx.compose.runtime.rememberUpdatedState(actions.focusedRow)
  androidx.compose.runtime.DisposableEffect(focused, row.threadId) {
    if (focused) tellFocused(row.threadId)
    onDispose { if (focused) tellFocused(null) }
  }
  val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
  var fieldAt by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
  var rowAt by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
  val state = rememberRowShown()
  val over = state.shown().over
  // The row is held while the pointer is on it, the list's focus is on it, or the focus is inside it (its buttons).
  var within by remember { mutableStateOf(false) }
  // While held the row does not get lower either: a row whose answer goes after Approve once keeps its height, so
  // the pointer stays on it until it leaves (spec 7).
  var tallest by remember { mutableStateOf(0) }
  // The pointer over the row's whole place, the height it keeps included.
  val place = remember { MutableInteractionSource() }
  val overPlace by place.collectIsHoveredAsState()
  // The list's focus on the row, with its ring or after a press (inside), holds it too.
  val holds = over || overPlace || shown.ring || shown.inside || within || menuOwn || renaming != null
  val latestHeld by androidx.compose.runtime.rememberUpdatedState(onHeld)
  LaunchedEffect(holds) {
    latestHeld(holds)
    if (!holds) tallest = 0
  }
  androidx.compose.runtime.DisposableEffect(Unit) { onDispose { latestHeld(false) } }
  // The row's card gives way to the tooltip of a button under the pointer.
  val buttonsSource = remember { MutableInteractionSource() }
  val overButtons by buttonsSource.collectIsHoveredAsState()
  // A row whose state word gave way on line 1 says it on its card.
  var wordDropped by remember { mutableStateOf(false) }
  val card = remember(row, wordDropped) { cardLines(row, wordDropped) }
  val custom = hoverButtons(row).map { button ->
    val act = rowButtonAct(button, row, actions)
    CustomAccessibilityAction(rowButtonLook(button, row.startedBy?.title).second) { act(); true }
  }
  var overRow by remember { mutableStateOf(false) }
  val dropDrawn by DropDev.shown.collectAsState()
  val takesDrop = overRow || dropDrawn == "row:" + row.threadId
  Box(
    Modifier.dropTarget(DROP_FILES, enabled = true, over = { overRow = it }) { (it as? Dropped.Files)?.let { files -> actions.drop(row.threadId, files.paths) } }
      .onFocusChanged { within = it.hasFocus }
      .hoverable(place)
      .onGloballyPositioned { rowAt = it.boundsInRoot().topLeft }
      // A press on the row beside its field is one elsewhere: it leaves the field, and does nothing else.
      .pointerInput(renaming) {
        if (renaming != null) awaitPointerEventScope {
          while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.type != PointerEventType.Press) continue
            val at = event.changes.first().position + rowAt
            if (fieldAt?.contains(at) == true) continue
            event.changes.forEach { it.consume() }
            focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Exit)
          }
        }
      }
      .onSizeChanged { if (holds && it.height > tallest) tallest = it.height }
      .pointerInput(row.threadId) {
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
    j3.ui.kit.KitThreadCardArea(card, over = over && !overButtons && !menuOpen && renaming == null) {
      KitThreadRow(
        row, Modifier.heightIn(min = with(androidx.compose.ui.platform.LocalDensity.current) { tallest.toDp() }), inList = shown, kidsOpen = kidsOpen, onToggleKids = onToggleKids, buttons = { ThreadRowButtons(row, actions, over, buttonsSource) },
        onStarter = actions.open, onOpen = { actions.open(row.threadId) }, onMenu = { actions.menu(row.threadId) }, customActions = custom, state = state,
        onAnswer = onAnswer, answerPressed = answerPressed, onWordDropped = { wordDropped = it },
        dropWords = if (takesDrop) dropWord("thread") else null,
        nameField = renaming?.let { { Box(Modifier.onGloballyPositioned { at -> fieldAt = at.boundsInRoot().inflate(KitSpace.s1.toFloat()) }) { androidx.compose.runtime.key(it) { RowNameField(it, { name -> actions.keepName(it, name) }) { actions.leaveName(it) } } } } },
      )
    }
    if (takesDrop) KitDropMark(null, RoundedCornerShape(KitRadius.dp.card))
  }
}

/**
 * The link to the archived list (ThreadListA.png A2, A8): `body` in `link`, underlined. Under the sections it is an
 * item of the list ([shown]); on a page it is a Tab stop of its own.
 */
@Composable
private fun ArchivedLink(text: String, shown: RowShown?, open: () -> Unit, modifier: Modifier = Modifier.fillMaxWidth()) {
  val state = rememberRowShown()
  val shape = RoundedCornerShape(KitRadius.dp.card)
  val ring = shown?.ring ?: state.shown().ring
  BasicText(
    text,
    modifier.kitFocusRing(ring, shape)
      .let { if (shown != null) it.kitListRowBehaviour(state, text, null, open) else it.kitRowBehaviour(state, text, null, open) }
      .padding(horizontal = KitSpace.dp.s2, vertical = KitSpace.dp.s1_5),
    style = Kit.type.body.copy(color = Kit.colors.link, textDecoration = TextDecoration.Underline), maxLines = 1,
  )
}

/**
 * The archived list (ThreadListA.png A2), in place of the thread list: Back, its title in `bodyStrong`, `All projects` /
 * `This project` as a dense [j3.ui.kit.Segmented], and a row for each archived thread, its title and `<project> ·
 * archived <age>` (`3d`, not `3d ago`, as A2 says it), with `Restore` and `Delete…`; or the words of an empty list. Narrow ([archivedOnOneLine]), the
 * choice and the buttons go under the words.
 */
@Composable
private fun ArchivedPanel(list: ArchivedList, actions: ThreadsPanelActions, modifier: Modifier = Modifier) {
  val colors = Kit.colors
  androidx.compose.foundation.layout.BoxWithConstraints(modifier.fillMaxWidth()) {
    val oneLine = archivedOnOneLine(maxWidth.value.toInt(), Kit.px.body.size)
    @Composable
    fun Scope() = j3.ui.kit.Segmented(listOf("All projects", "This project"), if (list.all) 0 else 1, { actions.archivedScope(it == 0) }, dense = true)
    Column(Modifier.fillMaxSize()) {
      Row(
        Modifier.fillMaxWidth().height(Kit.size.headerH.dp).padding(horizontal = KitSpace.dp.s2),
        horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(ThreadListIcons.back, "Back to threads", onClick = actions.closeArchived)
        BasicText(list.title, Modifier.weight(1f), style = Kit.type.bodyStrong.copy(color = colors.ink), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        if (list.scopes && oneLine) Scope()
      }
      if (list.scopes && !oneLine) Box(Modifier.padding(start = KitSpace.dp.s2, end = KitSpace.dp.s2, bottom = KitSpace.dp.s1_5)) { Scope() }
      if (list.rows.isEmpty()) {
        BasicText(list.empty.orEmpty(), Modifier.padding(horizontal = KitSpace.dp.s3, vertical = KitSpace.dp.s2), style = Kit.type.body.copy(color = colors.inkMuted))
      }
      else LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(bottom = KitSpace.dp.s2), verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s0_5)) {
        items(list.rows, key = { it.id }) { row -> ArchivedRowView(row, actions, oneLine) }
      }
    }
  }
}

/** A row of the archived list: its words, then `Restore` and `Delete…` beside them or, narrow, under them. */
@Composable
private fun ArchivedRowView(row: j3.threads.ArchivedRow, actions: ThreadsPanelActions, oneLine: Boolean) {
  val colors = Kit.colors
  @Composable
  fun Words(modifier: Modifier) = Column(modifier) {
    BasicText(row.title, style = Kit.type.body.copy(color = colors.ink), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
    BasicText("${row.project} · archived ${row.ago.removeSuffix(" ago")}", style = Kit.type.secondary.copy(color = colors.inkMuted), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
  }
  @Composable
  fun Buttons() {
    j3.ui.kit.KitButton("Restore", { actions.restore(row.id) })
    j3.ui.kit.KitButton("Delete…", { actions.delete(row.id) })
  }
  if (oneLine) Row(
    Modifier.fillMaxWidth().padding(horizontal = KitSpace.dp.s2, vertical = KitSpace.dp.s1_5),
    horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically,
  ) {
    Words(Modifier.weight(1f))
    Buttons()
  }
  else Column(Modifier.fillMaxWidth().padding(horizontal = KitSpace.dp.s2, vertical = KitSpace.dp.s1_5), verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s1_5)) {
    Words(Modifier.fillMaxWidth())
    Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2)) { Buttons() }
  }
}
