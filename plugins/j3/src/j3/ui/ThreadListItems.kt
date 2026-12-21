package j3.ui

/**
 * One item of the thread list as it is drawn from the top: a section head, a thread's row, a subagent row under its
 * thread, or the link to the archived list. [key] stays the same for the same item while items before it come or go.
 */
sealed interface ThreadListItem {
  val key: String

  /** The head of [group]; [closed] while its rows are not drawn. */
  data class Head(val group: ThreadGroup, val closed: Boolean) : ThreadListItem {
    override val key: String get() = "group:${group.id}"
  }

  /** The row of a thread in the section [groupId]. */
  data class Row(val groupId: String, val row: ThreadRow) : ThreadListItem {
    override val key: String get() = "$groupId:${row.threadId}"
  }

  /** A subagent of the thread [threadId], under its row. */
  data class Child(val threadId: String, val child: SubagentRow) : ThreadListItem {
    override val key: String get() = "child:$threadId:${child.key}"
  }

  /** The link under every section to the archived list. */
  data object Archived : ThreadListItem {
    override val key: String get() = "archived-link"
  }
}

/**
 * The items of [state], which is what a search for [query] gave, in the order they are drawn: each section's head
 * (the drafts have none), and unless the section is in [collapsed] its rows, each with its subagents unless the
 * thread is in [closedKids]; then the archived link. While searching, every section is open and the link is not drawn:
 * the archived threads are not searched. A section with no row and nothing to count is not drawn.
 */
fun threadListItems(state: ThreadsPanelState, query: String, collapsed: Set<String>, closedKids: Set<String>): List<ThreadListItem> = buildList {
  for (group in state.groups) {
    if (group.rows.isEmpty() && group.count == 0) continue
    val closed = isCollapsed(group.id, query, collapsed)
    if (group.headed) add(ThreadListItem.Head(group, closed))
    if (closed) continue
    for (row in group.rows) {
      add(ThreadListItem.Row(group.id, row))
      for (child in childrenShown(row, closedKids)) add(ThreadListItem.Child(row.threadId, child))
    }
  }
  if (query.isBlank() && state.archivedLink != null) add(ThreadListItem.Archived)
}

/**
 * Whether [now] is a re-sort of [before]: a thread drawn in both stands in another section, or two of them have
 * changed their order. A fold, a filter, a new row and a new time are none. Under motion the list settles then (#74).
 */
fun resorted(before: List<ThreadListItem>, now: List<ThreadListItem>): Boolean {
  val was = before.filterIsInstance<ThreadListItem.Row>().associateBy { it.row.threadId }
  val rows = now.filterIsInstance<ThreadListItem.Row>()
  val here = rows.mapTo(HashSet()) { it.row.threadId }
  val kept = rows.filter { it.row.threadId in was }
  return kept.any { was.getValue(it.row.threadId).groupId != it.groupId } || kept.map { it.row.threadId } != was.keys.filter { it in here }
}

/** The threads of [items], in the order they are drawn: what Next and Previous go through. */
fun idsOfShown(items: List<ThreadListItem>): List<String> = items.mapNotNull { (it as? ThreadListItem.Row)?.row?.threadId }

/** The place of the row of [threadId] among [items], for scrolling to it. Null when no row of it is drawn. */
fun listIndex(items: List<ThreadListItem>, threadId: String): Int? =
  items.indexOfFirst { it is ThreadListItem.Row && it.row.threadId == threadId }.takeIf { it >= 0 }

/**
 * The list [next] with each thread of [held] at its place in [drawn]: the pointer, its menu or the focus is on its row.
 * A held row has its new words (it is taken from [next]) and moves to its new section only when it is held no more. A
 * held thread that [next] does not have is dropped. A section that [next] does not have stays while it draws a held
 * row; a section that only held rows would start is not drawn until they are let go. Each head counts its section as [next] has it, so the row is counted in its new section; the bottom bar is
 * [next]'s.
 */
fun holdRows(drawn: ThreadsPanelState, next: ThreadsPanelState, held: Set<String>): ThreadsPanelState {
  if (held.isEmpty()) return next
  val nextRows = HashMap<String, ThreadRow>()
  for (group in next.groups) for (row in group.rows) nextRows.putIfAbsent(row.threadId, row)
  // The section each held row is drawn in.
  val places = HashMap<String, String>()
  for (group in drawn.groups) for (row in group.rows) if (row.threadId in held && row.threadId in nextRows) places.putIfAbsent(row.threadId, group.id)
  if (places.isEmpty()) return next
  val counts = next.groups.associate { it.id to it.count }
  val groups = next.groups.map { group -> group.copy(rows = group.rows.filter { it.threadId !in places }) }.toMutableList()
  // A section that only the held rows keep stands where it was drawn: before the first section that came after it.
  for ((at, group) in drawn.groups.withIndex()) {
    if (group.id !in places.values || groups.any { it.id == group.id }) continue
    val after = drawn.groups.drop(at + 1).mapTo(HashSet()) { it.id }
    val before = groups.indexOfFirst { it.id in after }.takeIf { it >= 0 } ?: groups.size
    groups.add(before, group.copy(rows = emptyList()))
  }
  for (group in drawn.groups) {
    for ((at, row) in group.rows.withIndex()) {
      if (places[row.threadId] != group.id) continue
      val into = groups.indexOfFirst { it.id == group.id }
      val rows = groups[into].rows.toMutableList()
      // At its place in the section as it was drawn, whatever moved around it; at the end of a section that got shorter.
      rows.add(at.coerceAtMost(rows.size), nextRows.getValue(row.threadId))
      groups[into] = groups[into].copy(rows = rows)
    }
  }
  // A section that only the held rows would start, and that was not drawn, waits for them to be let go: its head over
  // a held row would move that row under the pointer.
  val drawnIds = drawn.groups.mapTo(HashSet()) { it.id }
  return next.copy(groups = groups.filter { it.rows.isNotEmpty() || it.id in drawnIds }.map { it.copy(heldCount = counts[it.id] ?: 0) })
}
