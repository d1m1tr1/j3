package j3.artifacts

/** One line of the Artifacts window: a turn's head, a row, or a line that stands for a run of clean checks. */
sealed interface ArtifactLine {
  /** The words over the rows of one turn: `TURN 36`, or with threads named `Fix paste · TURN 6`. */
  data class Head(val words: String) : ArtifactLine

  data class Item(val row: ArtifactRow, val pinned: Boolean) : ArtifactLine

  /** [id] is `<threadId>:<first turn>-<last turn>`. [open] says its rows follow as Items with their Heads. */
  data class Fold(val id: String, val words: String, val open: Boolean) : ArtifactLine
}

/** The rows of one thread in one turn, next to each other in the list. */
private class TurnRows(val threadId: String, val turn: Int, val rows: MutableList<ArtifactRow> = ArrayList())

/** A check that can fold: one that found nothing, or whose findings were not counted. One with a finding never folds. */
private fun ArtifactRow.cleanCheck(): Boolean = check && (findings == null || findings == 0)

private fun TurnRows.cleanOnly(): Boolean = turn > 0 && rows.all { it.cleanCheck() }

/** The thread of a row as a head names it: its title, or `Thread` for one with none, as the thread's tab says. */
private fun ArtifactRow.threadNamed(): String = threadTitle.ifBlank { "Thread" }

/**
 * The lines of [shown], the list [artifactRows] returns. A [pinned] row stands first, under no head. Every other
 * row stands under the head of its turn; a row of turn 0 has none. [named] puts the thread in the head and in the fold line.
 * With [fold], two or more checks with no findings in turns of one thread that follow each other, with no other row
 * between, are one [ArtifactLine.Fold]. A check whose findings were not counted folds too. The line says
 * `no findings` only when every check of the run was counted. Its id in [open] shows its rows after it.
 */
fun artifactLines(shown: List<ArtifactRow>, pinned: Set<String>, named: Boolean, fold: Boolean, open: Set<String>): List<ArtifactLine> {
  val out = ArrayList<ArtifactLine>()
  val turns = ArrayList<TurnRows>()
  for (row in shown) {
    if (row.id in pinned) {
      out += ArtifactLine.Item(row, true)
      continue
    }
    val last = turns.lastOrNull()
    if (last != null && row.turn > 0 && last.turn == row.turn && last.threadId == row.threadId) last.rows += row
    else turns += TurnRows(row.threadId, row.turn).also { it.rows += row }
  }
  fun show(group: TurnRows) {
    val first = group.rows.first()
    if (group.turn > 0) out += ArtifactLine.Head(if (named) "${first.threadNamed()} · TURN ${group.turn}" else "TURN ${group.turn}")
    for (row in group.rows) out += ArtifactLine.Item(row, false)
  }
  var at = 0
  while (at < turns.size) {
    var end = at
    if (fold && turns[at].cleanOnly()) {
      while (end < turns.size && turns[end].cleanOnly() && turns[end].threadId == turns[at].threadId) end++
    }
    val run = turns.subList(at, end)
    val checks = run.sumOf { it.rows.size }
    if (checks < 2) {
      show(turns[at])
      at++
      continue
    }
    // The newest turn stands first, so the run reads from its last turn to its first.
    val newest = run.first().turn
    val oldest = run.last().turn
    val id = "${run.first().threadId}:$oldest-$newest"
    val thread = if (named) "${run.first().rows.first().threadNamed()} · " else ""
    val words = thread + (if (oldest == newest) "Turn $newest" else "Turns $oldest to $newest") + " · $checks checks" + if (run.all { turn -> turn.rows.all { it.findings == 0 } }) ", no findings" else ""
    val isOpen = id in open
    out += ArtifactLine.Fold(id, words, isOpen)
    if (isOpen) run.forEach(::show)
    at = end
  }
  return out
}
