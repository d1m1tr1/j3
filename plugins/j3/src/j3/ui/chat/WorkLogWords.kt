package j3.ui.chat

import j3.ui.RowFact

/** The icon of a row of the work log. [DOT] is for a step that has no picture of its own. */
enum class RowIcon { TERMINAL, FILE, EYE, AGENT, DOT }

/**
 * What one row of the work log says. After the [icon] stand the [words], then the dim tail: [mono] in a monospace
 * font, [rest], and the lines [added] and [removed]. [fact] stands at the right, in the colour of [tone].
 */
data class RowWords(
  val icon: RowIcon, val words: String, val mono: String = "", val rest: String = "", val added: Int? = null, val removed: Int? = null,
  /** How a subagent stands. It is in the tail after [rest], in the normal colour of the text. It is red when [stateBad]. */
  val state: String = "", val stateBad: Boolean = false,
  val fact: String = "", val tone: RowFact = RowFact.QUIET,
  /** The words have the normal colour of the text: the row runs. */
  val strong: Boolean = false,
  /** The tooltip of the row. */
  val tip: String? = null,
  /** A line under the row: a note that has no room in it, or the reason of a failure. It is red when [underBad]. */
  val under: String? = null, val underBad: Boolean = false,
  /** A line under the row of a command that says nothing for long: `no output for 5m`. */
  val quiet: String? = null,
  /** The row offers the diff of its step. */
  val diff: Boolean = false,
  /** A click on the row opens something. */
  val opens: Boolean = true,
  /** The mark of a known plugin, which can stand in place of the icon. */
  val mark: String? = null,
  /** The call of the row runs now, and waits for nobody: the row has the turning ring in place of its [icon]. */
  val live: Boolean = false,
)

/** What a row whose call runs says after its words: `running`, unless its verb or the state of its subagent says it. */
fun liveSaid(words: RowWords): String =
  if (words.live && words.words != "Running" && !words.state.startsWith("running")) "running" else ""

/**
 * Whether the call of [line] runs, as its verb and its clock say. One that waits for the user's answer does not. The
 * agent's own word is not asked for: Claude Code announces a call as pending and says nothing more until it has ended.
 */
private fun callRuns(line: StepLine): Boolean = line.end == StepEnd.RUNNING && line.note != "needs you"

/** The last part of [path]. A `/` at its end is not looked at. The folder `/` is itself. */
fun fileName(path: String): String = path.trimEnd('/').substringAfterLast('/').ifEmpty { path }

private fun iconOf(kind: StepKind): RowIcon = when (kind) {
  StepKind.COMMAND -> RowIcon.TERMINAL
  StepKind.EDIT -> RowIcon.FILE
  StepKind.READ, StepKind.SEARCH -> RowIcon.EYE
  StepKind.AGENT -> RowIcon.AGENT
  StepKind.THOUGHT, StepKind.SKILL, StepKind.OTHER -> RowIcon.DOT
}

/** The paths of [icon] for [LineIcon]. */
fun rowIcon(icon: RowIcon): List<String> = when (icon) {
  RowIcon.TERMINAL -> WorkIcons.TERMINAL
  RowIcon.FILE -> WorkIcons.FILE
  RowIcon.EYE -> WorkIcons.EYE
  RowIcon.AGENT -> WorkIcons.AGENT
  RowIcon.DOT -> WorkIcons.DOT
}

/**
 * The key of [row] in its list: that of its item, of its line or of its group. No two rows of a turn have the same one,
 * and it stays while the turn gets more items. A step that becomes the first one of a group has the key of the group then.
 */
fun workRowKey(row: WorkRow): String = when (row) {
  is WorkRow.Say -> row.item.key
  is WorkRow.Ask -> row.item.key
  is WorkRow.Plan -> row.item.key
  is WorkRow.Step -> row.line.key
  is WorkRow.Agent -> row.line.key
  is WorkRow.Group -> row.key
  is WorkRow.Agents -> row.key
}

/** The parts of a fact that are not empty, with ` · ` between them. */
private fun factOf(vararg parts: String?): String = parts.filterNot { it.isNullOrEmpty() }.joinToString(" · ")

/** `exit 1` for an exit code that is not 0. Null for 0, and when no code is known. */
private fun exitSaid(line: StepLine): String? = line.exitCode?.takeIf { it != 0 }?.let { "exit $it" }

/** Whether [note] says that something went wrong. */
private fun badNote(note: String): Boolean = note.startsWith("rejected") || note.endsWith("failed")

/** The note in the fact and the note under the row: one of the two, or none. A [narrow] row has no room for it in the fact. */
private fun placed(note: String?, narrow: Boolean): Pair<String?, String?> = if (narrow || noteOnOwnLine(note)) null to note else note to null

/**
 * What the row of one step says. The fact is a short note, the exit code when it is not 0, and the time. In a
 * [narrow] row each note is a line under the row.
 */
fun stepWords(line: StepLine, narrow: Boolean = false): RowWords {
  val (beside, under) = placed(line.note, narrow)
  return RowWords(
    icon = iconOf(line.kind),
    words = line.verb,
    mono = when (line.kind) {
      StepKind.READ, StepKind.EDIT -> line.path?.let { fileName(it) } ?: line.target
      StepKind.COMMAND, StepKind.SEARCH -> line.target
      StepKind.THOUGHT, StepKind.AGENT, StepKind.SKILL, StepKind.OTHER -> ""
    },
    rest = when (line.kind) {
      StepKind.READ, StepKind.EDIT -> othersSaid(line)
      StepKind.COMMAND, StepKind.SEARCH -> ""
      // A tool that j3 does not know is named by the agent. That name is in the words, and the target is empty.
      StepKind.THOUGHT, StepKind.AGENT, StepKind.SKILL, StepKind.OTHER -> line.target
    },
    added = line.added?.takeIf { it > 0 }, removed = line.removed?.takeIf { it > 0 },
    fact = factOf(
      beside,
      // The words of a plan review do not say how it ended.
      "interrupted".takeIf { line.end == StepEnd.INTERRUPTED && !line.verb.endsWith("interrupted", ignoreCase = true) },
      exitSaid(line),
      line.time,
    ),
    tone = when {
      line.note == "needs you" -> RowFact.ASK
      line.end == StepEnd.FAILED || line.end == StepEnd.REJECTED -> RowFact.FAILED
      else -> RowFact.QUIET
    },
    strong = line.end == StepEnd.RUNNING,
    tip = line.path,
    under = under, underBad = under != null && badNote(under),
    quiet = line.quiet, diff = line.canOpenDiff, opens = line.opens, live = callRuns(line),
  )
}

/** Whether the words of [line] say what was done, as `Deleted` does. `Failed`, `Rejected`, `Interrupted` and `Waiting` do not. */
fun namesAct(line: StepLine): Boolean = line.verb !in setOf("Failed", "Rejected", "Interrupted", "Waiting")

/** `and 2 more, 1 outside` for the files that [line] names after its first one. Empty when there is none. */
private fun othersSaid(line: StepLine): String =
  if (line.others == 0) "" else "and ${line.others} more" + if (line.outside > 0) ", ${line.outside} outside" else ""

/** What the row of a group of steps says: how many there are, and the sum of their times when each time is known. */
fun groupWords(row: WorkRow.Group): RowWords = RowWords(iconOf(row.kind), row.title, fact = row.meta)

/**
 * One step of an opened group. [said] is what a command is for, empty when the agent says nothing. [mono] is the
 * command, the path from the top of the folder, or what was searched. [rest] is the count of more files, or the line
 * of a thought. [key] is the key of the step. [tip] is the tooltip: the path, or all of what a command is for.
 */
data class OpenedLine(val key: String, val said: String, val mono: String, val rest: String, val time: String, val tip: String?)

/** The lines that stand under the row of the group [row] when it is open, one for each step. */
fun openedLines(row: WorkRow.Group): List<OpenedLine> = row.steps.map { line ->
  // A file has its whole path here: the row of one step has the name only.
  val words = stepWords(line)
  OpenedLine(line.key, line.description.orEmpty(), line.path ?: words.mono, words.rest, line.time, line.path ?: line.description)
}

/**
 * What the row of a subagent or of a check says: who it is, what it does, how it stands, and at the right a short
 * note, the exit code when it is not 0, and its time. Why it failed is a line under the row. So is a long note, and in a [narrow] row each note. The
 * tooltip has what it does and the count of its steps.
 */
fun agentWords(row: WorkRow.Agent, narrow: Boolean = false): RowWords {
  val note = row.line.note
  val (beside, below) = placed(note, narrow)
  val failure = row.card?.failure
  val steps = if (row.steps == 1) "1 step" else "${row.steps} steps"
  return RowWords(
    icon = RowIcon.AGENT, words = row.card?.title ?: "Subagent", rest = row.line.target,
    state = row.state, stateBad = row.state == "failed" || row.state == "rejected",
    fact = factOf(beside, exitSaid(row.line), row.time),
    tone = if (note == "needs you") RowFact.ASK else if (note != null && badNote(note)) RowFact.FAILED else RowFact.QUIET,
    strong = runs(row),
    tip = factOf(row.line.target, steps.takeIf { row.steps > 0 }).ifEmpty { null },
    under = factOf(failure, below).ifEmpty { null }, underBad = failure != null || (below != null && badNote(below)),
    mark = row.card?.mark, live = callRuns(row.line),
  )
}

/** What the one line of several subagents says. [WorkRow.Agents.title] counts them. */
fun agentsWords(row: WorkRow.Agents): RowWords = RowWords(RowIcon.AGENT, row.title, strong = row.agents.any { runs(it) })

/**
 * What an opened subagent shows: its steps ([children]), and then its [answer]. [more] says that the answer is longer
 * than its folded form. [cut] says that the unfolded answer is too long to draw, and that [answer] is the start of it.
 * [whole] is the whole text, for Copy. [answer] and [whole] are null with no answer, and for a subagent with no kind.
 */
data class OpenedAgent(val children: List<WorkRow>, val answer: String?, val more: Boolean, val cut: Boolean, val whole: String?)

/** The key under which all of the answer of the subagent [row] is shown. It is the key of no row ([workRowKey]). */
fun answerKey(row: WorkRow.Agent): String = "result:${row.line.key}"

/** What the subagent [row] shows when it is open, with [all] of its answer or the first lines of it. */
fun openedAgent(row: WorkRow.Agent, all: Boolean): OpenedAgent {
  val whole = row.card?.result ?: return OpenedAgent(row.children, null, more = false, cut = false, whole = null)
  val folded = foldedResult(whole)
  if (folded.more && !all) return OpenedAgent(row.children, folded.text, more = true, cut = false, whole = whole)
  val (drawn, cut) = drawnResult(whole, RESULT_DRAWN)
  return OpenedAgent(row.children, drawn, folded.more, cut, whole)
}

/**
 * What a row says of itself to a screen reader: whether it is [open]. Null for a row that opens nothing in place: one that
 * does not open ([opens]), and one that opens something [elsewhere], such as the file of a skill.
 */
fun rowExpanded(opens: Boolean, elsewhere: Boolean, open: Boolean): Boolean? = if (opens && !elsewhere) open else null

/** Room in the tail that is not used, in pixels: a text can be a little wider than it was measured. */
private const val TAIL_SPARE = 4

/**
 * The room for the tail of a quiet row that is [row] wide, when its words are [name] wide and its end is [end] wide. All
 * are in pixels. It is what [j3.ui.quietRowWidths] leaves for the tail, less [TAIL_SPARE].
 */
fun tailRoom(row: Int, name: Int, end: Int, pad: Int, icon: Int, gap: Int): Int =
  (j3.ui.quietRowWidths(row - 2 * pad, icon, gap, name, tail = Int.MAX_VALUE, end = end, tailMin = 0).tail - TAIL_SPARE).coerceAtLeast(0)

/**
 * The tail of a subagent: what it does ([rest]) and how it stands ([state]), each after a ` · `. When it does not fit,
 * [rest] is cut at its end, and then it goes. The state is never cut here. A tail with no state is cut by the row.
 */
fun fittedRest(rest: String, state: String, fits: (String) -> Boolean): String {
  if (state.isEmpty()) return if (rest.isEmpty()) "" else "· $rest"
  fun tail(rest: String) = if (rest.isEmpty() || rest == "…") "· $state" else "· $rest · $state"
  return tail(j3.ui.right.cutEnd(rest) { fits(tail(it)) })
}

/** The tail of a file row as it fits: the [name] of the file, and the [rest], which counts the other files. */
data class FittedFile(val name: String, val rest: String)

/**
 * The tail of a file row: [name], [rest] and the line [counts]. When they do not fit, [rest] goes. Then [name] is cut in
 * its middle. The counts stay whole.
 */
fun fittedFile(name: String, rest: String, counts: String, fits: (String) -> Boolean): FittedFile {
  fun said(name: String, rest: String) = listOf(name, rest, counts).filter { it.isNotEmpty() }.joinToString(" ")
  if (fits(said(name, rest))) return FittedFile(name, rest)
  return FittedFile(j3.ui.details.middleCut(name, 0) { if (fits(said(it, ""))) 0 else 1 }, "")
}

/** The side of the button of an action at the right of a note, in dp. */
internal const val NOTE_ACTION = 22

/** The room between two of these buttons, in dp. */
internal const val NOTE_ACTION_GAP = 2

/**
 * The room that a note keeps free at its right for [actions] buttons of [size] with [gap] between them. It is there
 * whether they show or not, so the note has one height.
 */
fun noteGutter(actions: Int, size: Int = NOTE_ACTION, gap: Int = NOTE_ACTION_GAP): Int = if (actions <= 0) 0 else actions * size + (actions - 1) * gap
