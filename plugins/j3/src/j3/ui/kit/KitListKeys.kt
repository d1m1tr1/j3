package j3.ui.kit

/** The keys a kit list or tree reacts to, as the platform's lists do. */
enum class ListKey { Up, Down, Home, End, PageUp, PageDown, Left, Right, Open, Menu }

/**
 * The next focused index in a list of `enabled.size` rows ([enabled] by index), [page] rows to a page, from
 * [current] (-1: none yet). No wrap, as the platform's lists: at an end the focus stays. A disabled row is passed
 * over. Keys that do not move ([ListKey.Left], [ListKey.Right], [ListKey.Open], [ListKey.Menu]) keep [current].
 */
fun listMove(current: Int, enabled: List<Boolean>, key: ListKey, page: Int): Int {
  val rows = enabled.indices
  val first = rows.firstOrNull { enabled[it] } ?: return current
  val last = rows.last { enabled[it] }
  if (current !in rows) {
    return when (key) {
      ListKey.Down, ListKey.Home, ListKey.PageDown -> first
      ListKey.Up, ListKey.End, ListKey.PageUp -> last
      else -> current
    }
  }
  val step = maxOf(1, page)
  return when (key) {
    ListKey.Up -> (current - 1 downTo 0).firstOrNull { enabled[it] } ?: current
    ListKey.Down -> (current + 1..rows.last).firstOrNull { enabled[it] } ?: current
    ListKey.Home -> first
    ListKey.End -> last
    // A page back: the first enabled row at or after the row a page up, not past the current one; when the page
    // holds only disabled rows, the first enabled row before it.
    ListKey.PageUp -> {
      val target = maxOf(0, current - step)
      (target until current).firstOrNull { enabled[it] } ?: (target - 1 downTo 0).firstOrNull { enabled[it] } ?: current
    }
    ListKey.PageDown -> {
      val target = minOf(rows.last, current + step)
      (target downTo current + 1).firstOrNull { enabled[it] } ?: (target + 1..rows.last).firstOrNull { enabled[it] } ?: current
    }
    else -> current
  }
}

/**
 * Typing jumps: the first [enabled] row at or after [from] whose label starts with [typed] (case-insensitive),
 * wrapping round to the top; null when none does. A list passes its focused row while the typed word grows, and the row after it
 * when the same letter is typed again.
 */
fun typeJump(labels: List<String>, typed: String, from: Int, enabled: (Int) -> Boolean = { true }): Int? {
  if (typed.isEmpty() || labels.isEmpty()) return null
  // Past the last row is round to the top.
  val start = Math.floorMod(from, labels.size)
  return (labels.indices).map { (start + it) % labels.size }.firstOrNull { enabled(it) && labels[it].startsWith(typed, ignoreCase = true) }
}

/** How long typed letters are kept as one word before a new one starts, in ms. */
const val TYPE_JUMP_RESET_MS = 1000L

/** The word typed so far: [now] in ms after the last letter at [lastAt] starts a new word when the pause was too long. */
fun typedWord(word: String, letter: Char, lastAt: Long, now: Long): String =
  if (now - lastAt > TYPE_JUMP_RESET_MS) letter.toString() else word + letter

/** One node of a tree as its keys see it: its [index] in the shown rows, whether it can open ([expandable]) and is open, its [parent] and [firstChild] in the shown rows. */
data class TreeNodeView(val index: Int, val depth: Int, val expandable: Boolean, val expanded: Boolean, val parent: Int?, val firstChild: Int?)

/** What a key does in a tree. */
sealed interface TreeAction {
  data class Fold(val index: Int) : TreeAction
  data class Unfold(val index: Int) : TreeAction
  data class Focus(val index: Int) : TreeAction
  data object None : TreeAction
}

/**
 * A tree's Left and Right, as the platform's trees: Left folds an open node, else goes to the parent; Right unfolds a
 * closed node, else goes to the first child of an open one. A leaf has no Right; a root has no parent to go to.
 */
fun treeKey(node: TreeNodeView, key: ListKey): TreeAction = when (key) {
  ListKey.Left -> when {
    node.expandable && node.expanded -> TreeAction.Fold(node.index)
    node.parent != null -> TreeAction.Focus(node.parent)
    else -> TreeAction.None
  }
  ListKey.Right -> when {
    node.expandable && !node.expanded -> TreeAction.Unfold(node.index)
    node.expandable && node.firstChild != null -> TreeAction.Focus(node.firstChild)
    else -> TreeAction.None
  }
  else -> TreeAction.None
}

/**
 * The focused index after the items of a list changed to [keys]. The focus was on [oldIndex], the item [focusedKey].
 * It stays on that item where it now is. When the item is gone, or can not take the focus, it goes to the nearest
 * [enabled] item: the one now at [oldIndex], then the ones before and after it, nearest first. With no key (a list
 * without keys) the index stays, and past the end it goes to the last enabled item. -1 when no item can take it.
 */
fun refocus(keys: List<Any>, focusedKey: Any?, oldIndex: Int, enabled: (Int) -> Boolean): Int {
  if (focusedKey == null) {
    if (oldIndex < keys.size) return oldIndex
    return keys.indices.lastOrNull(enabled) ?: -1
  }
  val now = keys.indexOf(focusedKey)
  if (now >= 0 && enabled(now)) return now
  if (keys.isEmpty()) return -1
  val from = (if (now >= 0) now else oldIndex).coerceIn(0, keys.size - 1)
  for (step in 0 until keys.size) {
    if (from - step < 0 && from + step >= keys.size) break
    if (step == 0) {
      if (enabled(from)) return from
      continue
    }
    if (from - step >= 0 && enabled(from - step)) return from - step
    if (from + step < keys.size && enabled(from + step)) return from + step
  }
  return -1
}
