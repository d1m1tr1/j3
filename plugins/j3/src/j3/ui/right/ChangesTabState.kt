package j3.ui.right

import j3.changes.ChangeKind
import j3.changes.FileChange
import j3.changes.ThreadChanges
import j3.changes.TurnSnapshot

/** Which changes the Changes tab lists. */
enum class ChangeScope(val label: String) { SINCE_START("Since start"), THIS_TURN("This turn"), UNCOMMITTED("Uncommitted") }

/** The scopes the tab offers. "This turn" only for a thread whose last turn has a snapshot from before it, taken or on its way. */
fun scopesFor(turn: TurnSnapshot): List<ChangeScope> = if (turn == TurnSnapshot.None) ChangeScope.entries - ChangeScope.THIS_TURN else ChangeScope.entries

/** The scope the tab shows for the scope [picked]: "This turn" gives way to since start while the last turn has no snapshot. */
fun scopeShown(picked: ChangeScope, turn: TurnSnapshot): ChangeScope = if (picked in scopesFor(turn)) picked else ChangeScope.SINCE_START

/** The scope drop-down beside the title of Changes: the scope that is shown, and the scopes it offers. */
data class ScopeMenu(val label: String, val entries: List<ChangeScope>)

fun scopeMenu(picked: ChangeScope, turn: TurnSnapshot): ScopeMenu = ScopeMenu(scopeShown(picked, turn).label, scopesFor(turn))

/**
 * The line under the header of Changes: `2 files  +102  −2` at the left, `branch: 18 files` at the right. [added]
 * and [removed] are null when nothing changed, for a list that is cut, and when the lines of a file could not be
 * counted: such totals are not those of the changes.
 */
data class ChangesSummary(val files: String, val added: String?, val removed: String?, val branch: String?)

private fun filesText(count: Int): String = if (count == 1) "1 file" else "$count files"

/** Every changed file of [changes], listed or not. */
private fun fileCount(changes: ThreadChanges): Int = changes.files.size + changes.notListed + changes.unnamed

/**
 * The line for [changes] read in [scope]. [sinceStart] is what the thread's branch changed since the thread started.
 * It is not said for the scope Since start, which is that list, or while it is not read. Null while [changes] are
 * not read, and when they cannot be read.
 */
fun changesSummary(scope: ChangeScope, changes: ThreadChanges?, sinceStart: ThreadChanges?): ChangesSummary? {
  if (changes == null || changes.problem != null) return null
  // A new file whose lines could not be counted makes the totals too small.
  val whole = changes.files.isNotEmpty() && changes.notListed == 0 && changes.unnamed == 0 && changes.uncounted == 0
  val branch = sinceStart?.takeIf { scope != ChangeScope.SINCE_START && it.problem == null }?.let { "branch: ${filesText(fileCount(it))}" }
  return ChangesSummary(filesText(fileCount(changes)), if (whole) "+${changes.added}" else null, if (whole) "−${changes.removed}" else null, branch)
}

/**
 * What the user picked in a thread's Changes tab. [selected] is a path relative to the thread's folder. [notice] is a
 * line about a file that was asked for and cannot be shown.
 */
data class ChangesChoice(val scope: ChangeScope = ChangeScope.SINCE_START, val selected: String? = null, val notice: String? = null)

/**
 * What the Changes tab shows. [selected] is one of [files], or null. [note] is a line above the list: a problem
 * when [problem] is true.
 */
data class ChangesTabState(
  val scope: ChangeScope, val files: List<FileChange>, val totals: String, val selected: String?, val note: String?, val problem: Boolean = false,
)

/**
 * The tab's state for [changes] read in [scope]; null [changes] are not read yet. A [selected] file that is not
 * among the changes gives way to the first file, and the note says so. [notice] comes first in the note.
 */
fun changesTabState(scope: ChangeScope, changes: ThreadChanges?, selected: String?, notice: String? = null): ChangesTabState {
  if (changes == null) return ChangesTabState(scope, emptyList(), "", null, notice)
  if (changes.problem != null) return ChangesTabState(scope, emptyList(), "", null, listOfNotNull(notice, changes.problem).joinToString(" "), problem = true)
  val files = changes.files
  val shown = selected?.takeIf { path -> files.any { it.path == path } } ?: files.firstOrNull()?.path
  val notes = listOfNotNull(
    notice,
    selected?.takeIf { it != shown }?.let { "$it is not among the changes." },
    if (files.isEmpty() && changes.unnamed == 0) when (scope) {
      ChangeScope.UNCOMMITTED -> "Nothing is uncommitted."
      ChangeScope.THIS_TURN -> "Nothing changed in this turn."
      ChangeScope.SINCE_START -> "No changes yet."
    } else null,
    changes.notListed.takeIf { it > 0 }?.let { "Only the first ${files.size} files are listed: $it more are not shown." },
    changes.unnamed.takeIf { it > 0 }?.let { if (it == 1) "1 file with a name j3 cannot show is left out." else "$it files with names j3 cannot show are left out." },
  )
  // The totals of a list that was cut off, or that leaves files out, are not the totals of the changes.
  val totals = if (files.isEmpty() || changes.notListed > 0 || changes.unnamed > 0) "" else "+${changes.added} −${changes.removed}"
  return ChangesTabState(scope, files, totals, shown, notes.joinToString(" ").ifEmpty { null })
}

/** The counts of one changed file, as its row shows them. */
fun changeTag(change: FileChange): String = when {
  change.binary -> "binary"
  change.kind == ChangeKind.ADDED -> "new +${change.added}"
  change.kind == ChangeKind.DELETED -> "deleted"
  else -> "+${change.added} −${change.removed}"
}

/** The text of the button that comments on lines [startLine] to [endLine], counted from 1. */
fun commentRange(startLine: Int, endLine: Int): String {
  val first = minOf(startLine, endLine)
  val last = maxOf(startLine, endLine)
  return if (first == last) "Comment on line $first" else "Comment on lines $first–$last"
}

/** The lines a comment is about, counted from 0: of the file as it is now when [now] is true, else of the file as it was. */
data class CommentLines(val now: Boolean, val first: Int, val last: Int)

/**
 * The lines of the file that a selection in the one-column diff covers. [selected] has, for each selected line of the
 * diff, its line in the file as it was and its line in the file as it is now, -1 where the line is not on that side.
 * The comment is about the file as it is now when any selected line is in it; a selection of removed lines only is
 * about the file as it was. Null when no selected line is on either side.
 */
fun commentLines(selected: List<Pair<Int, Int>>): CommentLines? {
  val now = selected.map { it.second }.filter { it >= 0 }
  if (now.isNotEmpty()) return CommentLines(true, now.min(), now.max())
  val before = selected.map { it.first }.filter { it >= 0 }
  if (before.isNotEmpty()) return CommentLines(false, before.min(), before.max())
  return null
}
