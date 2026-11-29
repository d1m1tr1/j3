package j3.ui.diff

import j3.changes.ChangeKind
import j3.ui.right.ChangeRow
import j3.ui.right.ChangeScope

/** How the two sides of a diff are laid out. [label] is what its button says. */
enum class DiffLayout(val label: String) { SIDE_BY_SIDE("Side by side"), UNIFIED("Unified") }

/** The layout kept under [saved]: side by side when nothing is kept, and for a word that is no layout. */
fun diffLayout(saved: String?): DiffLayout = DiffLayout.entries.firstOrNull { it.name == saved } ?: DiffLayout.SIDE_BY_SIDE

/** The title of the diff tab of a thread: `Branch diff · Composer.kt`. With no file it is the kind of diff alone. */
fun diffTabTitle(scope: ChangeScope, path: String?): String {
  val kind = when (scope) {
    ChangeScope.BRANCH -> "Branch diff"
    ChangeScope.THIS_TURN -> "Turn diff"
    ChangeScope.SINCE_START -> "Thread diff"
    ChangeScope.UNCOMMITTED -> "Uncommitted diff"
  }
  val name = path?.substringAfterLast('/')?.takeIf { it.isNotEmpty() } ?: return kind
  return "$kind · $name"
}

/**
 * Where the user is in the diff: `change 1 of 2 · file 1 of 18`. [change] and [file] count from 1. With no change
 * to step through it is `file 1 of 18`. Empty when the file is not in the list ([file] is null).
 */
fun positionText(change: Int?, changes: Int, file: Int?, files: Int): String {
  if (file == null || files <= 0) return ""
  val where = "file $file of $files"
  return if (change == null || changes <= 0) where else "change ${change.coerceIn(1, changes)} of $changes · $where"
}

/**
 * The change the caret stands at, counted from 1: the last of the changes that begin at or above the caret, and the
 * first when the caret is above them all. [starts] are the first lines of the changes, in order. Null with no change.
 */
fun changeAt(starts: List<Int>, caretLine: Int): Int? = if (starts.isEmpty()) null else starts.indexOfLast { it <= caretLine }.coerceAtLeast(0) + 1

/** The characters of a commit id that a label shows. */
private const val SHORT = 7

/**
 * What stands over the two sides of the diff of a file changed as [kind] says, in [scope]. [base] is the branch the
 * scope Branch compares with and [baseId] the commit the left side is read from. [branch] is the branch of the
 * folder and [head] the commit it is at. [uncommitted] says the file has work that is not committed.
 * An added file has `New file` at the left, and a deleted file `Deleted` at the right.
 */
fun revisionLabels(scope: ChangeScope, kind: ChangeKind, base: String?, baseId: String?, branch: String?, head: String?, uncommitted: Boolean): Pair<String, String> {
  fun named(name: String, id: String?) = listOfNotNull(name, id?.take(SHORT)?.takeIf { it.isNotEmpty() }).joinToString(" · ")
  val here = named(branch ?: "HEAD", head) + if (uncommitted) " + uncommitted" else ""
  val (left, right) = when (scope) {
    ChangeScope.BRANCH -> named(base ?: "base", baseId) to here
    ChangeScope.SINCE_START -> named("thread start", baseId) to here
    ChangeScope.THIS_TURN -> "before this turn" to "now"
    ChangeScope.UNCOMMITTED -> named("last commit", baseId) to "uncommitted"
  }
  return (if (kind == ChangeKind.ADDED) "New file" else left) to (if (kind == ChangeKind.DELETED) "Deleted" else right)
}

/** The two labels as the one line of a diff in one column: `main · 608e29d → j3/paste-fix · 74145a5`. */
fun unifiedLabel(labels: Pair<String, String>): String = "${labels.first} → ${labels.second}"

/**
 * The file after [current] in the order Changes draws its files, or before it when not [forward]. [rows] are the
 * rows with every group open. Null at the end of the list. A [current] that is not in the list goes to the first
 * file, or to the last when not [forward].
 */
fun nextFile(rows: List<ChangeRow>, current: String?, forward: Boolean): String? {
  val files = rows.filterIsInstance<ChangeRow.File>().map { it.change.path }
  val at = files.indexOf(current)
  if (at < 0) return if (forward) files.firstOrNull() else files.lastOrNull()
  return files.getOrNull(if (forward) at + 1 else at - 1)
}

/** The place of [path] among the files of [rows], counted from 1; null when it is not there. */
fun fileNumber(rows: List<ChangeRow>, path: String?): Int? =
  rows.filterIsInstance<ChangeRow.File>().indexOfFirst { it.change.path == path }.takeIf { it >= 0 }?.let { it + 1 }

/**
 * What the diff tab of a thread says in place of a diff; null when it shows the diff of [path]. [thread] is false
 * when the thread is gone, [settled] says it is settled, [read] that its list of changes is read, [listed] that the
 * file is in that list, and [problem] is what the list says is wrong.
 */
fun diffTabSentence(thread: Boolean, settled: Boolean, path: String?, read: Boolean, problem: String?, listed: Boolean): String? = when {
  !thread -> "The thread of this diff is gone."
  settled -> "This thread is settled, so its changes are not shown here."
  path == null -> "No file is chosen. Choose a file in Changes."
  !read -> ""
  problem != null -> problem
  !listed -> "${path.substringAfterLast('/')} is not among these changes now."
  else -> null
}

/**
 * Whether the key of the next and the previous thread goes to the next and the previous changed file: only while a
 * diff tab has the focus. Everywhere else it stays the key of the threads.
 */
fun keyGoesToFile(focusInDiffTab: Boolean): Boolean = focusInDiffTab

/**
 * Whether the diff on screen stays while the tab goes on with [path] in [scope], measured from the commit [base]:
 * only when it is the diff of that file, in that scope, from that commit. [base] is null while the list is read
 * again. For anything else the diff of before is taken off the screen at once, so it is never seen under the
 * name of another file or another scope.
 */
fun diffStays(
  shownPath: String?, shownScope: ChangeScope?, shownBase: String?, path: String?, scope: ChangeScope, base: String?,
  /** The repository of the diff on screen, and the repository the tab goes on with: null while that is not known. */
  shownRoot: String? = null, root: String? = null,
): Boolean = shownPath != null && shownPath == path && shownScope == scope && (base == null || base == shownBase) && (root == null || root == shownRoot)

/**
 * The thread's [own] list without the files that another repository of the place lists under the same path in
 * [folder]: such a path is shown once, as the file of that repository ([diffSource]).
 */
fun withoutShadowed(own: j3.changes.ThreadChanges?, folder: String, others: List<j3.changes.RepoChanges>): j3.changes.ThreadChanges? {
  if (own == null || others.isEmpty()) return own
  val kept = own.files.filter { diffSource(it.path, folder, ChangeScope.UNCOMMITTED, null, others) == null }
  return if (kept.size == own.files.size) own else own.copy(files = kept)
}

/** How the toolbar of a diff tab says where the user is: in words, in numbers alone, or not at all. */
enum class PositionShown { FULL, SHORT, NONE }

/** What a toolbar of a diff tab draws at its width: [whitespace] says `Ignore whitespace` is a button of it, not an entry of Diff options. */
data class ToolbarFit(val whitespace: Boolean, val position: PositionShown)

/**
 * What the toolbar draws when it is [width] wide, so that it stays one line. [full] is the room everything takes,
 * [whitespace] the room of the button `Ignore whitespace`, and [shortSaves] what the short words of the position
 * save. The button goes first, into Diff options. Then the position is said in numbers, and then not at all.
 * A [width] of zero is a tab that is not laid out yet, and says nothing.
 */
fun toolbarFit(width: Int, full: Int, whitespace: Int, shortSaves: Int): ToolbarFit = when {
  width <= 0 || width >= full -> ToolbarFit(true, PositionShown.FULL)
  width >= full - whitespace -> ToolbarFit(false, PositionShown.FULL)
  width >= full - whitespace - shortSaves -> ToolbarFit(false, PositionShown.SHORT)
  else -> ToolbarFit(false, PositionShown.NONE)
}

/** [positionText] in numbers alone: `1/2 · 1/18`, the change and then the file. */
fun positionShort(change: Int?, changes: Int, file: Int?, files: Int): String {
  if (file == null || files <= 0) return ""
  val where = "$file/$files"
  return if (change == null || changes <= 0) where else "${change.coerceIn(1, changes)}/$changes · $where"
}

/** The narrowest box of a comment whose three buttons fit in one line at their full size, at a scale of one. */
const val COMMENT_ROW_FULL = 310

/** The narrowest box of a comment that has `Cancel` as a word, at a scale of one. */
const val COMMENT_ROW_CANCEL = 260

/** How the buttons of a comment are drawn: [compact] is smaller, and with [cancelInCorner] `Cancel` is an ✕ in the corner of the box. */
data class CommentRow(val compact: Boolean, val cancelInCorner: Boolean)

/**
 * The buttons of a comment in a box that is [boxWidth] wide, at a scale of one. They are always one line. A box
 * narrower than [COMMENT_ROW_FULL] has them smaller, and one narrower than [COMMENT_ROW_CANCEL] has `Cancel` in
 * its corner. A width of zero is a box that is not laid out yet.
 */
fun commentRow(boxWidth: Int): CommentRow = when {
  boxWidth <= 0 || boxWidth >= COMMENT_ROW_FULL -> CommentRow(compact = false, cancelInCorner = false)
  boxWidth >= COMMENT_ROW_CANCEL -> CommentRow(compact = true, cancelInCorner = false)
  else -> CommentRow(compact = true, cancelInCorner = true)
}

/**
 * Where the diff of a file is read. [root] is the repository of the file and [change] the file by its path in that
 * repository. [scope] is the scope it is compared in, and [base] the commit its left side is read from. [own] says
 * the repository is the one the thread works in.
 */
data class DiffSource(val root: String, val change: j3.changes.FileChange, val scope: ChangeScope, val base: String?, val own: Boolean)

/**
 * The diff of the file at [path], a path in [folder], the folder of the thread. A file of another repository of the
 * place ([others], each with what is uncommitted in it) is compared in that repository, in the scope Uncommitted:
 * the deepest repository that lists it has it. Any other file is a file of the thread's own list [own], which was
 * read in [scope]; a thread in a folder that is no repository has none. Null when no list has the file.
 */
fun diffSource(path: String?, folder: String, scope: ChangeScope, own: j3.changes.ThreadChanges?, others: List<j3.changes.RepoChanges>): DiffSource? {
  if (path == null) return null
  val top = folder.trimEnd('/') + "/"
  for (read in others.sortedByDescending { it.repo.root.length }) {
    if (!read.repo.root.startsWith(top)) continue
    val prefix = read.repo.root.removePrefix(top).trim('/') + "/"
    if (!path.startsWith(prefix)) continue
    val changes = read.changes?.takeIf { it.problem == null } ?: continue
    val found = changes.files.firstOrNull { it.path == path.removePrefix(prefix) } ?: continue
    return DiffSource(read.repo.root, found, ChangeScope.UNCOMMITTED, changes.base, own = false)
  }
  val found = own?.takeIf { it.problem == null }?.files?.firstOrNull { it.path == path } ?: return null
  return DiffSource(folder, found, scope, own.base, own = true)
}

/**
 * How wide the parts of the footer of a diff tab are, each in its whole form and in its shorter ones: the chip of
 * the comments that wait and its count alone, `Comment on lines`, the sentence of what just happened,
 * `Ask about this file` and `Ask`, `Next file` with its key, without it, and as an arrow. Zero for a part that is not there.
 */
data class FooterWidths(
  val chip: Int, val chipShort: Int, val comment: Int, val status: Int, val ask: Int, val askShort: Int, val next: Int, val nextNoKey: Int, val nextIcon: Int,
)

/** How `Next file` is drawn. */
enum class NextShown { FULL, NO_KEY, ICON }

/**
 * What the footer draws at its width. [status] is the room of the sentence, zero when it is not drawn; less than
 * the sentence is wide when it is cut. With [twoRows] the chip and `Comment on lines` are above the two buttons.
 */
data class FooterFit(val status: Int, val next: NextShown, val askShort: Boolean, val chipShort: Boolean, val twoRows: Boolean)

/** The least room in which the sentence of the footer is drawn at all: a few words and the dots. */
const val FOOTER_STATUS_MIN = 80

private fun row(gap: Int, vararg parts: Int): Int = parts.filter { it > 0 }.let { it.sum() + gap * (it.size - 1).coerceAtLeast(0) }

private fun nextWidth(shown: NextShown, widths: FooterWidths): Int = when (shown) {
  NextShown.FULL -> widths.next
  NextShown.NO_KEY -> widths.nextNoKey
  NextShown.ICON -> widths.nextIcon
}

/** How wide each row of the footer is as [fit] draws it. */
fun footerRows(fit: FooterFit, widths: FooterWidths, gap: Int): List<Int> {
  val chip = if (fit.chipShort) widths.chipShort else widths.chip
  val ask = if (fit.askShort) widths.askShort else widths.ask
  val next = nextWidth(fit.next, widths)
  return if (fit.twoRows) listOf(row(gap, chip, widths.comment), row(gap, ask, next)) else listOf(row(gap, chip, widths.comment, fit.status, ask, next))
}

/**
 * What the footer draws when it is [width] wide, so that nothing in it lies over anything else. As the width
 * shrinks: the sentence takes only the room that is left and is cut; then it is not drawn; then `Next file` loses
 * its key, and is an arrow; then `Ask about this file` is `Ask`; then the chip is its count; and below that the
 * footer is two rows, each as whole as its row lets it be. A [width] of zero is a footer that is not laid out yet.
 */
fun footerFit(width: Int, widths: FooterWidths, gap: Int): FooterFit {
  val whole = FooterFit(widths.status, NextShown.FULL, askShort = false, chipShort = false, twoRows = false)
  if (width <= 0) return whole
  val fixed = row(gap, widths.chip, widths.comment, widths.ask, widths.next)
  if (widths.status > 0) {
    val room = minOf(widths.status, width - fixed - (if (fixed > 0) gap else 0))
    if (room >= minOf(FOOTER_STATUS_MIN, widths.status)) return whole.copy(status = room)
  }
  // From here on the sentence is not drawn. Each step is taken only when the one before it is not enough.
  val steps = listOf(
    FooterFit(0, NextShown.FULL, askShort = false, chipShort = false, twoRows = false),
    FooterFit(0, NextShown.NO_KEY, askShort = false, chipShort = false, twoRows = false),
    FooterFit(0, NextShown.ICON, askShort = false, chipShort = false, twoRows = false),
    FooterFit(0, NextShown.ICON, askShort = true, chipShort = false, twoRows = false),
    FooterFit(0, NextShown.ICON, askShort = true, chipShort = true, twoRows = false),
  )
  steps.firstOrNull { footerRows(it, widths, gap).single() <= width }?.let { return it }
  // Two rows: the chip gives way in its row, the two buttons in theirs, in the same order.
  val chipShort = row(gap, widths.chip, widths.comment) > width
  val below = listOf(NextShown.FULL to false, NextShown.NO_KEY to false, NextShown.ICON to false, NextShown.ICON to true)
  val (next, askShort) = below.firstOrNull { (next, short) -> row(gap, if (short) widths.askShort else widths.ask, nextWidth(next, widths)) <= width } ?: below.last()
  return FooterFit(0, next, askShort, chipShort, twoRows = true)
}

/**
 * The widths of the parts of one row of the footer, so that the row with its gaps is not wider than [width]: the
 * last resort, for a footer narrower than its shortest forms. The widest parts are cut first, down to one width for
 * all that are cut; a part that is cut draws its words with dots. Zero stays zero: a part that is not there.
 */
fun fitRow(parts: List<Int>, gap: Int, width: Int): List<Int> {
  val room = width - gap * (parts.count { it > 0 } - 1).coerceAtLeast(0)
  if (room <= 0) return parts.map { 0 }
  if (parts.sum() <= room) return parts
  var low = 0
  var high = parts.max()
  while (low < high) {
    val cap = (low + high + 1) / 2
    if (parts.sumOf { minOf(it, cap) } <= room) low = cap else high = cap - 1
  }
  return parts.map { minOf(it, low) }
}
