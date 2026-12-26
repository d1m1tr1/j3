package j3.ui.chat

import j3.agents.FileDiff
import j3.agents.ToolStatus
import j3.permissions.isPlanReview
import j3.permissions.label
import j3.threads.TranscriptItem
import java.util.Locale

enum class StepKind { COMMAND, READ, EDIT, SEARCH, THOUGHT, AGENT, SKILL, OTHER }

enum class StepEnd { RUNNING, DONE, FAILED, REJECTED, INTERRUPTED }

/**
 * One step of the agent's work as one line. [verb] says what was done and how it ended, [target] to what, in one
 * line of plain text. [meta] is how it ended: `ok` or the exit code of a command, and the time it took or a running
 * clock. [note] is what became of the request for permission. A part that is not known is empty or null.
 */
data class StepLine(
  val key: String, val kind: StepKind, val end: StepEnd, val verb: String, val target: String,
  val meta: String, val note: String?, val added: Int?, val removed: Int?, val canOpenDiff: Boolean,
  /** The exit code of a command, when the agent said one. */
  val exitCode: Int? = null,
  /** The command of `j3.json` that this step ran, when it is one with a kind: the step has a card of its result under it. */
  val evidence: j3.actions.ProjectCommand? = null,
  /** `no output for 5m`, for a command that runs and has said nothing for that long; null otherwise. */
  val quiet: String? = null,
  /** The call runs now ([j3.threads.callRuns]): the line has the ring. */
  val runs: Boolean = false,
  /** The time alone: how long an ended step took, or the clock of one that runs. Empty when it is not known, and while the call waits for the user. */
  val time: String = "",
  /** For a read and an edit: the first file, as [shownPath] gives it. Of a long path the end is kept, where the name is. Null when no file is named. */
  val path: String? = null,
  /** For a read and an edit: how many more files it names, and how many of them are not in the folder. */
  val others: Int = 0, val outside: Int = 0,
  /** For a command: what the agent says that it is for, in one line. Null when it says nothing. */
  val description: String? = null,
  /** Whether a click has something to show. False only for the answer of a request whose call is not in the turn. */
  val opens: Boolean = true,
)

/** A row of the work log. */
sealed interface WorkRow {
  /** What the agent said between steps, in full. */
  data class Say(val item: TranscriptItem.AgentMessage) : WorkRow

  data class Step(val line: StepLine) : WorkRow

  /** Two or more finished steps of one kind in a row. [forcedOpen] is true when one of them still runs. */
  data class Group(
    val key: String, val kind: StepKind, val title: String, val meta: String, val steps: List<StepLine>, val forcedOpen: Boolean,
  ) : WorkRow

  /**
   * A subagent: the call that launched it, and under it what it did. [steps] counts its tool calls. [forcedOpen] is
   * true while one of them runs or waits for the user.
   */
  data class Agent(
    val line: StepLine, val agentKind: String?, val steps: Int, val children: List<WorkRow>, val forcedOpen: Boolean,
    /** What its card says, for a subagent the agent gave a kind. Null for one without: that one is a plain row. */
    val card: AgentCard? = null,
    /** How it stands: `running`, `3 findings`, `done`, `failed`, `rejected`, `interrupted`, or the words of [backgroundCardState]. */
    val state: String = "",
    /** How long it ran, or runs: `1m 13s`. Empty when that is not known. */
    val time: String = "",
  ) : WorkRow

  /**
   * Two or more subagents in a row, as one line that counts them: `3 subagents · 1 running`. [agents] has the
   * running ones first. [forcedOpen] is true while one of them waits for the user; [openAtFirst] is whether the
   * group is open before the user has touched it, which a few are and many are not.
   */
  data class Agents(val key: String, val title: String, val agents: List<Agent>, val forcedOpen: Boolean, val openAtFirst: Boolean) : WorkRow

  /** A request that waits for the user: drawn as the full card, never folded away. */
  data class Ask(val item: TranscriptItem) : WorkRow

  /** The agent's list of what it will do. */
  data class Plan(val item: TranscriptItem.Plan) : WorkRow
}

/**
 * The card of a subagent with a kind. [title] says what it is (`Codex check`, `Superpowers · code reviewer`,
 * `Explore`), [mark] is j3's mark of a plugin it knows, [failure] why it failed in one line, and [result] what it
 * answered, as the agent wrote it.
 */
data class AgentCard(val title: String, val mark: String?, val failure: String?, val result: String?)

/** The first lines of a result, and whether there is [more] of it. */
data class Folded(val text: String, val more: Boolean)

private const val FOLD_LINES = 6
private const val FOLD_CHARS = 600

/** [text] folded to its first [FOLD_LINES] lines, and to [FOLD_CHARS] characters at most. */
fun foldedResult(text: String): Folded {
  var end = 0
  var lines = 0
  while (end < text.length && end < FOLD_CHARS) {
    if (text[end] == '\n' && ++lines == FOLD_LINES) break
    end++
  }
  if (end >= text.length) return Folded(text, more = false)
  // Cut in the middle of a line, it says so; cut at the end of one, the line is whole.
  return Folded(if (text[end] == '\n') text.substring(0, end) else text.substring(0, end) + "…", more = true)
}

/**
 * Whether a group of subagents is open: what the user did with it, else as it is at first. It is always open while it
 * must be. A group that the user did not touch is also open when one of its subagents is: a new subagent hides no open row.
 */
fun agentsOpen(toggled: Map<String, Boolean>, row: WorkRow.Agents): Boolean =
  row.forcedOpen || (toggled[row.key] ?: (row.openAtFirst || row.agents.any { toggled[it.line.key] == true }))

/** The subagents of a group that are drawn: all of them when it is [open]; closed, still those a fold never hides. */
fun agentsShown(row: WorkRow.Agents, open: Boolean): List<WorkRow.Agent> = if (open) row.agents else row.agents.filter { staysOut(it) }

/** The most characters of the answer of a subagent that are drawn. Its Copy has all of it. */
internal const val RESULT_DRAWN = 40_000

/** The piece of a result that is drawn, [limit] characters at most, and whether the result is longer. */
fun drawnResult(result: String, limit: Int): Pair<String, Boolean> = if (result.length <= limit) result to false else result.substring(0, limit) to true

/** Whether the start of [text] has anything in it: only a bounded piece is looked at. */
private fun hasText(text: String): Boolean {
  for (at in 0 until minOf(text.length, FAILURE_SCANNED)) if (!text[at].isWhitespace()) return true
  return false
}

/**
 * The findings of the results already counted, so a result is looked through once and not with every look at the
 * transcript. The results themselves are the keys, so what is kept is bounded by their text: over [maxChars] of it,
 * all is let go. A result too long to be counted has no count and is not kept.
 */
class FindingsCache(private val maxChars: Int) {
  private val known = java.util.IdentityHashMap<String, Int?>()

  /** The characters of the results that are kept. */
  var retained = 0
    private set

  @Synchronized
  fun of(result: String): Int? {
    if (known.containsKey(result)) return known[result]
    val count = j3.threads.findingsCount(result)
    if (result.length > j3.threads.FINDINGS_SCANNED || result.length > maxChars) return count
    if (retained + result.length > maxChars) {
      known.clear()
      retained = 0
    }
    known[result] = count
    retained += result.length
    return count
  }
}

private val FindingsCounts = FindingsCache(2_000_000)

/** A group of at most this many subagents is open at first. */
private const val AGENTS_OPEN = 5
private const val FAILURE_SHOWN = 200
private const val FAILURE_SCANNED = 4_000

/**
 * What the subagent that [tool] launched gave back, when the call ended as [end]. While it runs, the text of the call
 * is what it was asked: only a call that ended well has a result. The receipt of a start in the background is a note
 * for the agent. It is never the result, for a new call and for a call on the disk.
 */
private fun agentResult(tool: TranscriptItem.ToolCall, end: StepEnd): String? =
  tool.output?.takeIf { end == StepEnd.DONE && tool.answered != false && !j3.threads.isLaunchReceipt(it) && hasText(it) }

/**
 * The card of the subagent that [tool] launched, of the [kind] the agent gave it, which ended as [end]. The receipt
 * of a start in the background is never the reason of a failure.
 */
private fun agentCard(tool: TranscriptItem.ToolCall, kind: String, end: StepEnd): AgentCard? {
  val title = j3.threads.subagentTitle(kind) ?: return null
  val ref = j3.threads.pluginOf(kind.trim())
  val failure = if (end != StepEnd.FAILED) null
                else j3.threads.shownOutput(tool)?.takeIf { tool.answered != false && !j3.threads.isLaunchReceipt(it) }?.take(FAILURE_SCANNED)?.lineSequence()?.firstOrNull { it.isNotBlank() }
                       ?.let { plain(it.trim(), FAILURE_SHOWN, oneLine = true) } ?: "It did not say why."
  return AgentCard(title, ref?.takeIf { it.known }?.let { j3.ui.agentMark(it.name) }, failure, agentResult(tool, end))
}

/**
 * How the subagent that [tool] launched stands. [behind] is the background work that the call started, null when it
 * started none. The words then are those of that work: the call itself ended when the subagent started.
 */
private fun agentState(tool: TranscriptItem.ToolCall, end: StepEnd, behind: BackgroundRow?, waiting: Boolean): String =
  if (behind != null && waiting && behind.state == j3.threads.BackgroundState.RUNNING) "waiting"
  else if (behind != null) backgroundCardState(behind).substringBefore(" · ") else when (end) {
  // As the verb of any other call that waits for the user.
  StepEnd.RUNNING -> if (waiting) "waiting" else "running"
  // Counted only in a text known to be the answer: one saved before that was known may be what was asked.
  StepEnd.DONE -> agentResult(tool, end)?.takeIf { tool.answered == true }?.let { FindingsCounts.of(it) }?.let { j3.ui.details.findingsTail(it) } ?: "done"
  StepEnd.FAILED -> "failed"
  StepEnd.REJECTED -> "rejected"
  StepEnd.INTERRUPTED -> "interrupted"
}

/**
 * How long the subagent that [tool] launched ran, or runs at [now]. For background work [behind] it is the time of
 * that work. Empty when an end is not known, for one that the user refused, and while the call is [waiting] for the user.
 */
private fun agentTime(tool: TranscriptItem.ToolCall, end: StepEnd, now: Long, waiting: Boolean, behind: BackgroundRow?): String {
  val since: Long?
  val until: Long?
  if (behind != null) {
    since = behind.startedAt
    until = when (behind.state) {
      j3.threads.BackgroundState.RUNNING -> now.takeIf { !waiting }
      j3.threads.BackgroundState.GONE -> null
      j3.threads.BackgroundState.FINISHED, j3.threads.BackgroundState.FAILED, j3.threads.BackgroundState.STOPPED -> behind.endedAt
    }
  }
  else {
    since = tool.startedAt
    until = when (end) {
      StepEnd.RUNNING -> now.takeIf { !waiting }
      StepEnd.REJECTED -> null
      // A call with an end before its start has no time that can be said.
      StepEnd.DONE, StepEnd.FAILED, StepEnd.INTERRUPTED -> tool.endedAt?.takeIf { since != null && it >= since }
    }
  }
  return if (since == null || until == null) "" else j3.ui.elapsed((until - since) / 1000)
}

/** Whether the subagent of [row] is at work: its call runs, or it runs in the background. One that waits for the user is not. */
internal fun runs(row: WorkRow.Agent): Boolean = row.line.runs || row.state.startsWith("running")

/** Two or more subagents in a row become one group that counts them, the running ones first and those that wait for the user with them. One in the background runs too ([runs]). */
private fun groupedAgents(rows: List<WorkRow>): List<WorkRow> {
  if (rows.count { it is WorkRow.Agent } < 2) return rows
  val out = ArrayList<WorkRow>(rows.size)
  val run = ArrayList<WorkRow.Agent>()
  fun close() {
    if (run.size == 1) out += run[0]
    if (run.size > 1) {
      val agents = run.toTypedArray().asList()
      val running = agents.count { runs(it) }
      out += WorkRow.Agents(
        key = "group:${agents[0].line.key}",
        title = "${agents.size} subagents" + if (running > 0) " · $running running" else "",
        agents = agents.sortedBy { if (runs(it) || it.line.end == StepEnd.RUNNING) 0 else 1 },
        forcedOpen = agents.any { asks(it) }, openAtFirst = agents.size <= AGENTS_OPEN,
      )
    }
    run.clear()
  }
  for (row in rows) {
    if (row is WorkRow.Agent) run += row
    else {
      close()
      out += row
    }
  }
  close()
  return out
}

/** Whether a request that waits for the user is somewhere in [row]. */
private fun asks(row: WorkRow): Boolean = when (row) {
  is WorkRow.Ask -> true
  is WorkRow.Agent -> row.children.any { asks(it) }
  is WorkRow.Agents -> row.agents.any { asks(it) }
  else -> false
}

/** The line over a work log. [counts] are the tool calls by kind, subagents' calls included; kinds with none are left out. */
data class WorkHead(
  val title: String, val counts: List<Pair<StepKind, Int>>, val live: Boolean,
  /**
   * [counts] as the line over the log says them: for reading and editing, the files and not the calls. A file read
   * twice is one file, however its path was spelled; a call that names no file counts as one. A call counts as one
   * more file when it names more paths than are looked at (1,000), or a path too long to work on.
   */
  val said: List<Pair<StepKind, Int>> = counts,
)

/** What the chat says in place of the texts of a diff that was too large to keep. */
const val TOO_LARGE_TEXT = "This file is too large to show here."

/**
 * A step opened in place. [moreLines] is how many lines of output are above the ones in [output]; -1 when there are
 * some and the output is too long for them to be counted.
 */
data class StepDetail(val command: String, val output: String?, val moreLines: Int, val footer: String)

private const val TARGET_LIMIT = 160

/** How much of a tool title a row looks at: more than it shows, so the cut is made by [plain]. */
private const val TITLE_LOOKED_AT = 4 * TARGET_LIMIT
private const val DESCRIPTION_LIMIT = 200
private const val DETAIL_LIMIT = 8_000
private const val TAIL_LINES = 12
private const val TAIL_SCAN = 262_144
private const val HEAD = TARGET_LIMIT * 8
private const val OTHER_PATHS = 50
private const val PATH_LIMIT = 4_096
private const val COUNTED_PATHS = 1_000
private const val MAX_DEPTH = 16
private val GROUPED = setOf(StepKind.COMMAND, StepKind.READ, StepKind.SEARCH, StepKind.THOUGHT)
private val AGENT_TOOLS = j3.threads.SUBAGENT_TOOLS
private val HEAD_ORDER = listOf(StepKind.AGENT, StepKind.COMMAND, StepKind.READ, StepKind.EDIT, StepKind.SEARCH, StepKind.OTHER)

/**
 * The work of one turn as rows. [items] are that work in the order of the transcript, with what a cut hides already
 * taken out: thoughts, plans, tool calls, requests for permission, and what the agent said in between.
 *
 * A pure function of its arguments. Its cost is linear in the number of items: of each text it looks at a bounded
 * piece only, and line counts come from [counts].
 */
fun workLog(
  items: List<TranscriptItem>, workDir: String?, home: String, now: Long, running: Boolean,
  counts: (FileDiff) -> Pair<Int, Int>? = ::lineCounts,
  /** The commands the project declares: a step that ran one with a kind has a card of its result. */
  declared: List<j3.actions.ProjectScript> = emptyList(),
  /** The background subagents of the thread, by the key of the call that started each ([subagentsBehind]). */
  behind: Map<String, BackgroundRow> = emptyMap(),
): Pair<WorkHead, List<WorkRow>> {
  val tools = LinkedHashMap<String, TranscriptItem.ToolCall>()
  val answered = HashMap<String, TranscriptItem.Permission>()
  val asked = HashSet<String>()
  for (item in items) {
    when (item) {
      is TranscriptItem.ToolCall -> tools[item.key] = item
      is TranscriptItem.Permission -> if (item.resolved) answered[item.toolCallKey] = item else asked += item.toolCallKey
      else -> {}
    }
  }
  // As Details: a subagent waits while a call under it does.
  val waits = j3.threads.waitingCalls(asked) { tools[it]?.parent }
  // A call is under its parent only when the parent is here and the way up from it ends: otherwise it stands at the top.
  val parents = HashMap<String, String>()
  for (tool in tools.values) {
    val parent = tool.parent ?: continue
    var at: String? = parent
    var depth = 0
    while (at != null && at in tools && at != tool.key && depth < MAX_DEPTH) {
      at = tools[at]?.parent
      depth++
    }
    if (parent in tools && (at == null || at !in tools)) parents[tool.key] = parent
  }
  val agents = parents.values.toHashSet()
  // Codex can report the child without sending its steps or setting the launch call's tool name.
  val codexChildren = behind.values.filter { it.codex && it.toolKey in tools }.groupBy { it.toolKey }
  agents += codexChildren.keys
  val under = HashMap<String?, MutableList<TranscriptItem>>()
  for (item in items) {
    val container = when (item) {
      is TranscriptItem.ToolCall -> parents[item.key]
      is TranscriptItem.Permission -> parents[item.toolCallKey]
      else -> null
    }
    under.getOrPut(container) { ArrayList() } += item
  }
  val spent = HashMap<String, Long>()

  // Whether the way up from [tool] by its parent reaches a call that started a background subagent that still runs.
  fun underRunning(tool: TranscriptItem.ToolCall): Boolean {
    if (behind.isEmpty()) return false
    var at = tool.parent
    var depth = 0
    while (at != null && depth < MAX_DEPTH) {
      behind[at]?.let { return it.state == j3.threads.BackgroundState.RUNNING }
      at = tools[at]?.parent
      depth++
    }
    return false
  }

  fun line(tool: TranscriptItem.ToolCall): StepLine {
    val review = isPlanReview(tool.kind)
    val permission = answered[tool.key]
    val chosen = permission?.choices?.firstOrNull { it.id == permission.chosenId }
    val open = tool.key in waits
    val skill = j3.threads.skillName(tool)
    val kind = when {
      tool.key in agents || tool.toolName in AGENT_TOOLS -> StepKind.AGENT
      skill != null -> StepKind.SKILL
      else -> stepKind(tool.kind)
    }
    val end = if (review) {
      if (permission != null && !open) StepEnd.DONE else if (running || underRunning(tool)) StepEnd.RUNNING else StepEnd.INTERRUPTED
    }
    else when (j3.threads.callEnd(tool, permission)) {
      j3.threads.CallEnd.REJECTED -> StepEnd.REJECTED
      j3.threads.CallEnd.FAILED -> StepEnd.FAILED
      j3.threads.CallEnd.DONE -> StepEnd.DONE
      j3.threads.CallEnd.INTERRUPTED -> StepEnd.INTERRUPTED
      // A step of a background subagent that still runs is at work also when no turn runs.
      // A request that ended with no answer let nothing run ([j3.threads.callRuns]).
      j3.threads.CallEnd.OPEN -> if ((running || underRunning(tool)) && (open || permission == null || permission.chosenId != null)) StepEnd.RUNNING else StepEnd.INTERRUPTED
    }
    val waiting = open && end == StepEnd.RUNNING
    // A character that is not drawn is shown by its number, as the card shows it. Cut before: the cost stays small.
    // A line break of any kind is a line break here: the row shows it as one mark.
    val start = visible(unwrapped(tool.title).take(TITLE_LOOKED_AT).replace("\r\n", "\n").replace('\r', '\n'), tabs = true)
    val title = plain(start, TARGET_LIMIT, oneLine = true)
    val path = (tool.paths.firstOrNull() ?: tool.diff?.path).takeIf { kind == StepKind.READ || kind == StepKind.EDIT }
    // The other files are counted, and the ones that are not in the folder are said not to be.
    val others = if (path != null) (tool.paths.size - 1).coerceAtLeast(0) else 0
    val outside = if (path != null) tool.paths.drop(1).take(OTHER_PATHS).count { isOutside(shownPath(it, workDir, home)) } else 0
    val named = when (kind) {
      StepKind.COMMAND -> plain(homeShort(dropWord(start, "Run"), home), TARGET_LIMIT, oneLine = true)
      StepKind.READ, StepKind.EDIT ->
        if (path != null) {
          plain(visible(j3.shownFullPath(shownPath(path, workDir, home)).take(TITLE_LOOKED_AT)), TARGET_LIMIT, oneLine = true) + (if (others > 0) " +$others" else "") + (if (outside > 0) ", $outside outside" else "")
        }
        else plain(dropWord(start, "Read", "Edit", "Write", "Delete", "Move"), TARGET_LIMIT, oneLine = true)
      // The skill, and after it the plugin it is of: `brainstorming · Superpowers`.
      StepKind.SKILL -> plain(j3.threads.pluginOf(skill.orEmpty())?.let { "${it.role} · ${it.name}" } ?: skill.orEmpty(), TARGET_LIMIT, oneLine = true)
      else -> title
    }
    val doing = end == StepEnd.RUNNING
    val (verb, target) = when {
      kind == StepKind.AGENT -> when (end) {
        StepEnd.FAILED -> "Subagent failed"
        StepEnd.REJECTED -> "Subagent rejected"
        StepEnd.INTERRUPTED -> "Subagent interrupted"
        else -> "Subagent"
      } to named
      review -> "Plan" to named
      waiting -> "Waiting" to named
      end == StepEnd.FAILED -> "Failed" to named
      end == StepEnd.REJECTED -> "Rejected" to named
      end == StepEnd.INTERRUPTED -> "Interrupted" to named
      kind == StepKind.COMMAND -> (if (doing) "Running" else "Ran") to named
      kind == StepKind.READ -> (if (doing) "Reading" else "Read") to named
      kind == StepKind.EDIT -> when {
        tool.kind == "delete" -> if (doing) "Deleting" else "Deleted"
        tool.kind == "move" -> if (doing) "Moving" else "Moved"
        tool.diff != null && tool.diff.before == null && !tool.diff.tooLarge -> if (doing) "Writing" else "Wrote"
        else -> if (doing) "Editing" else "Edited"
      } to named
      kind == StepKind.SEARCH -> (if (doing) "Searching" else "Searched") to named
      kind == StepKind.THOUGHT -> (if (doing) "Thinking" else "Thought") to named
      // One quiet row for a skill being loaded, in place of the row of a tool j3 does not know.
      kind == StepKind.SKILL -> "Skill" to named
      // A tool j3 does not know: what the agent calls it is all there is to say.
      else -> title to ""
    }
    val took = if (tool.startedAt != null && tool.endedAt != null && tool.endedAt >= tool.startedAt) tool.endedAt - tool.startedAt else null
    if (took != null) spent[tool.key] = took
    val time = when (end) {
      StepEnd.DONE, StepEnd.FAILED, StepEnd.INTERRUPTED -> took?.let { span(it) }
      // The clock of a call that waits for the user would count the user's time, not the call's.
      StepEnd.RUNNING -> tool.startedAt?.takeIf { !waiting && !review }?.let { clock(((now - it) / 1000).coerceAtLeast(0)) }
      StepEnd.REJECTED -> null
    }
    val meta = listOfNotNull(
      // `ok` only for a command that ended: one that was cut off did not end well, whatever code it left.
      tool.exitCode?.let { code -> if (code != 0) "exit $code" else "ok".takeIf { end == StepEnd.DONE } },
      "interrupted".takeIf { end == StepEnd.INTERRUPTED && kind != StepKind.AGENT },
      time,
    ).joinToString(" · ")
    val note = when {
      waiting -> "needs you"
      permission == null -> null
      review -> chosen?.label?.let { plain(it, 60, oneLine = true) } ?: "dismissed"
      else -> permissionNote(permission)
    }
    val lines = tool.diff?.takeIf { kind == StepKind.EDIT }?.let(counts)
    // j3's own card of the result: for a command the project declared, once it ran or runs. One that was refused,
    // or still waits to be allowed, ran nothing.
    val evidence = if (kind != StepKind.COMMAND || declared.isEmpty() || end == StepEnd.REJECTED || waiting || neverAllowed(permission)) null else declaredFor(tool, declared)
    return StepLine(tool.key, kind, end, verb, target, meta, note, lines?.first, lines?.second, canOpenDiff = tool.diff != null, exitCode = tool.exitCode, evidence = evidence,
                    quiet = if (kind == StepKind.COMMAND && end == StepEnd.RUNNING && !waiting) j3.ui.quietNote(tool.startedAt, tool.outputAt, now) else null,
                    time = time.orEmpty(), path = path?.let { filePath(shownPath(it, workDir, home)) }, others = others, outside = outside,
                    description = tool.description?.takeIf { kind == StepKind.COMMAND }?.let { shownDescription(it) },
                    runs = j3.threads.callRuns(tool, permission, asking = open, within = running || underRunning(tool)))
  }

  fun rows(container: String?, depth: Int): List<WorkRow> {
    val out = ArrayList<WorkRow>()
    for (item in under[container].orEmpty()) {
      when (item) {
        is TranscriptItem.AgentMessage -> if (item.text.length > HEAD || item.text.isNotBlank()) out += WorkRow.Say(item)
        is TranscriptItem.Thought -> out += WorkRow.Step(StepLine(
          item.key, StepKind.THOUGHT, StepEnd.DONE, "Thought",
          // One line: the marks of markdown are taken off. Opened, the thought is drawn as markdown.
          plain(plainLine(item.text.take(TARGET_LIMIT * 4)), TARGET_LIMIT, oneLine = true),
          "", null, null, null, false,
        ))
        is TranscriptItem.Plan -> out += WorkRow.Plan(item)
        is TranscriptItem.ToolCall -> {
          val line = line(item)
          if (line.kind == StepKind.AGENT && depth < MAX_DEPTH) {
            val children = rows(item.key, depth + 1)
            // A subagent that ended well with steps that did not: said on its line, which is what a closed one shows.
            val failed = children.sumOf { failedIn(it) }
            val shown = if (failed > 0 && line.note == null && line.end != StepEnd.FAILED && line.end != StepEnd.REJECTED) line.copy(note = "$failed failed") else line
            // The kind is what the agent's own tool for subagents was given.
            val agentKind = item.subject?.takeIf { item.toolName in AGENT_TOOLS && it.isNotBlank() }
            val launched = codexChildren[item.key]
            if (launched != null) {
              for (child in launched) {
                val agentLine = shown.copy(key = child.itemKey.ifEmpty { item.key }, target = plain(child.command, TARGET_LIMIT, oneLine = true))
                val steps = if (launched.size == 1) children else emptyList()
                out += WorkRow.Agent(agentLine, null, steps.sumOf { stepsIn(it) }, steps, forcedOpen = steps.any { needsOpen(it) },
                                     card = AgentCard("Subagent", null, null, child.answer), state = agentState(item, shown.end, child, item.key in waits),
                                     time = agentTime(item, shown.end, now, item.key in waits, child))
              }
              // Shared steps cannot be attributed to an individual child.
              if (launched.size > 1) out += children
            }
            else {
              val work = behind[item.key]
              out += WorkRow.Agent(shown, agentKind, children.sumOf { stepsIn(it) }, children, forcedOpen = children.any { needsOpen(it) },
                                   card = agentKind?.let { agentCard(item, it, shown.end) }, state = agentState(item, shown.end, work, item.key in waits),
                                   time = agentTime(item, shown.end, now, item.key in waits, work))
            }
          }
          else out += WorkRow.Step(line)
        }
        is TranscriptItem.Permission -> when {
          !item.resolved -> out += WorkRow.Ask(item)
          // Answered, and the call it was about is not here: the answer is still said, on a line of its own.
          item.toolCallKey !in tools -> {
            val refused = item.choices.firstOrNull { it.id == item.chosenId }?.allows == false
            out += WorkRow.Step(StepLine(
              item.key, StepKind.OTHER, if (refused) StepEnd.REJECTED else StepEnd.DONE, if (refused) "Rejected" else "Asked",
              plain(item.title, TARGET_LIMIT, oneLine = true), "", permissionNote(item), null, null, false, opens = false,
            ))
          }
          else -> {}
        }
        else -> {}
      }
    }
    return groupedAgents(grouped(out, spent))
  }

  val rows = rows(null, 0)
  val byKind = HashMap<StepKind, Int>()
  val files = HashMap<StepKind, HashSet<String>>()
  val unnamed = HashMap<StepKind, Int>()
  for (tool in tools.values) {
    if (isPlanReview(tool.kind)) continue
    val kind = if (tool.key in agents || tool.toolName in AGENT_TOOLS) StepKind.AGENT else stepKind(tool.kind)
    byKind[kind] = (byKind[kind] ?: 0) + 1
    if (kind == StepKind.READ || kind == StepKind.EDIT) {
      // A file is told by its place, however the call spelled it. At most [COUNTED_PATHS] paths of a call are looked
      // at, and a path too long to work on at a small cost is not: a call with such paths counts as one more file.
      var named = 0
      var other = false
      val seen = files.getOrPut(kind) { HashSet() }
      for (path in tool.paths.asSequence().take(COUNTED_PATHS) + listOfNotNull(tool.diff?.path)) {
        named++
        if (path.length > PATH_LIMIT) other = true else seen += shownPath(path, workDir, home)
      }
      if (named == 0 || other || tool.paths.size > COUNTED_PATHS) unnamed[kind] = (unnamed[kind] ?: 0) + 1
    }
  }
  fun said(kind: StepKind, calls: Int) = if (kind == StepKind.READ || kind == StepKind.EDIT) (files[kind]?.size ?: 0) + (unnamed[kind] ?: 0) else calls
  val counts = HEAD_ORDER.mapNotNull { kind -> byKind[kind]?.let { kind to it } }
  val head = WorkHead(if (running) "Working" else "Worked", counts, live = running, said = counts.map { (kind, calls) -> kind to said(kind, calls) })
  return head to rows
}

internal fun stepKind(kind: String): StepKind = when (kind) {
  "execute" -> StepKind.COMMAND
  "read" -> StepKind.READ
  "edit", "delete", "move" -> StepKind.EDIT
  "search", "fetch" -> StepKind.SEARCH
  "think" -> StepKind.THOUGHT
  else -> StepKind.OTHER
}

/** Steps of one kind in a row become one group. A step that did not simply finish stays on a line of its own. */
private fun grouped(rows: List<WorkRow>, spent: Map<String, Long>): List<WorkRow> {
  val out = ArrayList<WorkRow>(rows.size)
  val run = ArrayList<StepLine>()
  fun close() {
    if (run.size == 1) out += WorkRow.Step(run[0])
    if (run.size > 1) {
      val steps = run.toTypedArray().asList()
      val kind = steps[0].kind
      val times = steps.map { spent[it.key] }
      out += WorkRow.Group(
        key = "group:${steps[0].key}", kind = kind,
        title = when (kind) {
          StepKind.COMMAND -> "Ran ${steps.size} commands"
          StepKind.READ -> "Read ${steps.size} files"
          StepKind.SEARCH -> "Searched ${steps.size} times"
          else -> "Thought ×${steps.size}"
        },
        // The total is said only when every part of it is known.
        meta = if (times.all { it != null }) span(times.sumOf { it ?: 0 }) else "",
        steps = steps, forcedOpen = steps.any { it.end == StepEnd.RUNNING },
      )
    }
    run.clear()
  }
  for (row in rows) {
    val line = (row as? WorkRow.Step)?.line
    // A step with a card of its result stands by itself: the card is under it.
    if (line != null && line.kind in GROUPED && line.end == StepEnd.DONE && line.evidence == null) {
      if (run.isNotEmpty() && run[0].kind != line.kind) close()
      run += line
    }
    else {
      close()
      out += row
    }
  }
  close()
  return out
}

private fun needsOpen(row: WorkRow): Boolean = when (row) {
  is WorkRow.Ask -> true
  is WorkRow.Agents -> row.agents.any { needsOpen(it) }
  is WorkRow.Step -> row.line.end == StepEnd.RUNNING
  is WorkRow.Group -> row.forcedOpen
  is WorkRow.Agent -> row.forcedOpen || row.line.end == StepEnd.RUNNING
  else -> false
}

/** Whether one of [rows] has a clock that runs: a step or a subagent at work, at each depth. A step that waits for the user has none. */
fun hasClock(rows: List<WorkRow>): Boolean = rows.any { row ->
  when (row) {
    is WorkRow.Step -> row.line.runs
    is WorkRow.Group -> row.steps.any { it.runs }
    is WorkRow.Agent -> runs(row) || hasClock(row.children)
    is WorkRow.Agents -> hasClock(row.agents)
    else -> false
  }
}

/** Whether a clock that runs is on show in the work [rows]: in all rows when the work is [open], else in those of [outsideFold]. */
fun clockShown(rows: List<WorkRow>, open: Boolean): Boolean = hasClock(if (open) rows else outsideFold(rows))

private fun failedIn(row: WorkRow): Int = when (row) {
  is WorkRow.Step -> if (row.line.end == StepEnd.FAILED || row.line.end == StepEnd.REJECTED) 1 else 0
  is WorkRow.Agent -> (if (row.line.end == StepEnd.FAILED || row.line.end == StepEnd.REJECTED) 1 else 0) + row.children.sumOf { failedIn(it) }
  is WorkRow.Agents -> row.agents.sumOf { failedIn(it) }
  else -> 0
}

/** What a command is for, as the rows show it: one line with each character visible. */
internal fun shownDescription(text: String): String = plain(visible(text.take(TITLE_LOOKED_AT)), DESCRIPTION_LIMIT, oneLine = true)

/** [path] of [shownPath] as [StepLine.path] has it: each character visible, in one line. Of a path longer than [TARGET_LIMIT] the end stays, after `…`. */
private fun filePath(path: String): String {
  val shown = j3.shownFullPath(path)
  val text = plain(visible(shown.takeLast(TITLE_LOOKED_AT)), Int.MAX_VALUE, oneLine = true)
  if (shown.length <= TITLE_LOOKED_AT && text.length <= TARGET_LIMIT) return text
  val end = text.takeLast(TARGET_LIMIT)
  return "…" + if (Character.isLowSurrogate(end[0])) end.drop(1) else end
}

/** Whether a path as [shownPath] gives it is not in the thread's folder. */
private fun isOutside(shown: String): Boolean = shown.startsWith("/") || j3.isWholePath(shown) || shown.startsWith("~") || shown.startsWith("..")

/** The start of [text], enough for one line: nothing after it is looked at or copied. */
private fun head(text: String): String = if (text.length > HEAD) text.substring(0, HEAD) else text

/** The start of [title], without the backticks agents put round a command. */
private fun unwrapped(title: String): String =
  if (title.length >= 2 && title[0] == '`' && title[title.length - 1] == '`') title.substring(1, minOf(title.length - 1, HEAD + 1)) else head(title)

private fun stepsIn(row: WorkRow): Int = when (row) {
  is WorkRow.Step -> if (row.line.kind == StepKind.THOUGHT) 0 else 1
  is WorkRow.Group -> if (row.kind == StepKind.THOUGHT) 0 else row.steps.size
  is WorkRow.Agent -> 1 + row.steps
  is WorkRow.Agents -> row.agents.sumOf { stepsIn(it) }
  else -> 0
}

/**
 * What of [rows] stays on show when the turn is folded: a request that waits, a step that failed or was rejected,
 * a step with j3's card of its result, and a subagent with any of those inside it. A step the end of the turn cut
 * off is not one of them.
 */
fun outsideFold(rows: List<WorkRow>): List<WorkRow> = rows.flatMap { row ->
  // Of a group only its subagents that stay out, each as a row of its own: the line that counts them all is folded away.
  if (row is WorkRow.Agents) row.agents.filter { staysOut(it) } else if (staysOut(row)) listOf(row) else emptyList()
}

private fun staysOut(row: WorkRow): Boolean = when (row) {
  is WorkRow.Ask -> true
  // And a step with j3's card of its result: what the agent says of the run stands beside what j3 saw of it.
  is WorkRow.Step -> row.line.end == StepEnd.FAILED || row.line.end == StepEnd.REJECTED || row.line.evidence != null
  is WorkRow.Agent -> row.line.end == StepEnd.FAILED || row.line.end == StepEnd.REJECTED || row.children.any { staysOut(it) }
  is WorkRow.Group -> row.steps.any { it.end == StepEnd.FAILED || it.end == StepEnd.REJECTED }
  is WorkRow.Agents -> row.agents.any { staysOut(it) }
  else -> false
}

/** The note of a request whose answer holds for more than one time. The words of the choice are in the opened step. */
internal const val ALLOWED_ALWAYS = "allowed · always"

/** What became of a request, as the note on its step. */
internal fun permissionNote(item: TranscriptItem.Permission): String {
  val chosen = item.choices.firstOrNull { it.id == item.chosenId }
  // A rule's answer says so: refused by the project's rule, or allowed by the user's own allow rule.
  item.rule?.takeIf { item.resolved && (it.kind != j3.permissions.rules.RuleKind.ALLOW || item.automatic) }?.let { j3.permissions.rules.ruleNote(it) }?.let { return it }
  return when {
    item.chosenId == null -> "dismissed"
    chosen == null -> "answered"
    // The mode it was answered in, not the one the thread is in now.
    item.automatic && chosen.allows -> "allowed automatically" + (item.mode?.let { " · ${it.label}" } ?: "")
    item.automatic -> "rejected automatically" + (item.mode?.let { " · ${it.label}" } ?: "")
    !chosen.allows -> "rejected by you"
    chosen.once -> "allowed"
    else -> ALLOWED_ALWAYS
  }
}

/**
 * [path] as a step shows it: inside [workDir], the part after it; under [home], `~/…`; anywhere else, the whole path.
 * A path that leaves the folder is shown where it really is, not with `..` in front.
 */
fun shownPath(path: String, workDir: String?, home: String, windows: Boolean = j3.agents.ON_WINDOWS): String {
  // Too long to work on at a small cost: said as given, which is in full.
  if (path.length > PATH_LIMIT) return path
  val given = j3.pathForm(path, windows)
  if (!j3.isWholePath(given, windows)) {
    // From the folder the agent works in, when that is known. Otherwise it is said as given. `/x` is no path of Windows.
    val base = workDir?.takeIf { j3.isWholePath(it, windows) && !given.startsWith("~") && !given.startsWith("/") } ?: return given
    return shownPath(base.trimEnd('/') + "/" + given, workDir, home, windows)
  }
  val full = j3.plainPath(given, windows)
  // A root ends in a slash: what lies in one is said in full.
  val dir = workDir?.takeIf { j3.isWholePath(it, windows) }?.let { j3.plainPath(it, windows) }?.takeUnless { it.endsWith("/") }
  if (dir != null && full.startsWith("$dir/")) return full.substring(dir.length + 1)
  val user = home.takeIf { j3.isWholePath(it, windows) }?.let { j3.plainPath(it, windows) }?.takeUnless { it.endsWith("/") }
  if (user != null) {
    if (full == user) return "~"
    if (full.startsWith("$user/")) return "~" + full.substring(user.length)
  }
  return full
}

/** [command] with the home folder written `~`, wherever it stands as the start of a path. */
private fun homeShort(command: String, home: String): String {
  val user = home.trimEnd('/')
  if (!j3.isWholePath(user) || user.length < 2) return command
  val head = if (command.length > TARGET_LIMIT * 8) command.substring(0, TARGET_LIMIT * 8) else command
  val out = StringBuilder(head.length)
  var at = 0
  while (true) {
    val found = head.indexOf(user, at)
    if (found < 0) break
    val after = head.getOrNull(found + user.length)
    val before = head.getOrNull(found - 1)
    val whole = (after == null || after == '/' || after.isWhitespace() || after in "\"'`;&|)") && (before == null || !(before.isLetterOrDigit() || before in "/._-~"))
    out.append(head, at, found).append(if (whole) "~" else user)
    at = found + user.length
  }
  return out.append(head, at, head.length).toString()
}

/** [title] without one of [words] in front of it: agents name a step "Read src/a.kt", and the line says "Read" itself. */
internal fun dropWord(title: String, vararg words: String): String {
  for (word in words) if (title.length > word.length && title.startsWith(word, ignoreCase = true) && title[word.length] == ' ') return title.substring(word.length + 1)
  return title
}

/** How long something took: `0.3s`, `12s`, `3m 12s`. */
internal fun span(ms: Long): String = when {
  ms < 10_000 -> String.format(Locale.ROOT, "%.1fs", ms.coerceAtLeast(0) / 1000.0)
  else -> j3.ui.elapsed(ms / 1000)
}

private fun invisible(ch: Char): Boolean =
  ch == '؜' || ch in '​'..'‏' || ch in '‪'..'‮' || ch in '⁠'..'⁩' || ch == '﻿'

/** Code points that are letters or marks by their category and are drawn as nothing: fillers, variation selectors, the blank of Braille. */
private fun blank(point: Int): Boolean =
  point == 0x034F || point == 0x115F || point == 0x1160 || point == 0x17B4 || point == 0x17B5 || point in 0x180B..0x180F || point == 0x2800 ||
  point == 0x3164 || point == 0xFFA0 || point in 0xFE00..0xFE0F || point in 0xE0100..0xE01EF

/** Whether the code point [point] is drawn as itself: a space and a line break are, a character with no picture or one that turns the writing is not. */
private fun drawn(point: Int, tabs: Boolean = false): Boolean {
  if (point == ' '.code || point == '\n'.code || (tabs && point == '\t'.code)) return true
  if (blank(point)) return false
  return when (Character.getType(point).toByte()) {
    Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.UNASSIGNED, Character.PRIVATE_USE,
    Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR, Character.SPACE_SEPARATOR -> false
    else -> true
  }
}

/**
 * Whether [text] is drawn whole: every character of it has a picture and none changes the direction of the writing.
 * False for a soft hyphen, a character of no width, a control of the direction, any other format or control
 * character (a tab too), a space that is not the plain one, a surrogate without its pair, and a code point that
 * names no character. The row of a request and its card in Details both ask this before they offer an answer.
 * With [tabs] a tab passes: in the text of a plan it is the indent of code.
 */
fun showsWhole(text: String, tabs: Boolean = false): Boolean {
  var at = 0
  while (at < text.length) {
    val point = text.codePointAt(at)
    if (!drawn(point, tabs)) return false
    at += Character.charCount(point)
  }
  return true
}

/** A run of the text of a request. One that is [escaped] is the name of a character that is not drawn: `⟨U+00AD⟩`. */
data class Piece(val text: String, val escaped: Boolean)

/** [text] in runs, with every character that [showsWhole] refuses as its name: `A`, `⟨U+00AD⟩`, `B`. */
fun visiblePieces(text: String, tabs: Boolean = false): List<Piece> {
  val out = ArrayList<Piece>()
  val run = StringBuilder()
  var at = 0
  while (at < text.length) {
    val point = text.codePointAt(at)
    if (drawn(point, tabs)) run.appendCodePoint(point)
    else {
      if (run.isNotEmpty()) out += Piece(run.toString(), false)
      run.setLength(0)
      out += Piece("⟨U+%04X⟩".format(Locale.ROOT, point), true)
    }
    at += Character.charCount(point)
  }
  if (run.isNotEmpty()) out += Piece(run.toString(), false)
  return out
}

/** [text] with every character that is not drawn made visible: `A⟨U+00AD⟩B`. */
fun visible(text: String, tabs: Boolean = false): String = if (showsWhole(text, tabs)) text else visiblePieces(text, tabs).joinToString("") { it.text }

/**
 * Text from the agent as plain text of at most [limit] characters, with `…` when it was longer. It is cut before
 * anything else looks at it, so its cost does not grow with the text. Characters that change the direction of
 * writing or are not seen are dropped; control characters are shown as their pictures. With [oneLine], a line
 * break is shown as `⏎` and a tab as a space.
 */
internal fun plain(text: String, limit: Int, oneLine: Boolean): String {
  val out = StringBuilder(minOf(text.length, limit) + 1)
  var at = 0
  // Dropped characters do not count, but they are not looked through for ever either.
  val stop = minOf(text.length.toLong(), limit * 4L).toInt()
  while (at < stop && out.length < limit) {
    val ch = text[at++]
    when {
      invisible(ch) -> {}
      ch == '\r' -> {}
      ch == '\n' -> out.append(if (oneLine) '⏎' else '\n')
      ch == '\t' -> out.append(if (oneLine) ' ' else '\t')
      ch < ' ' -> out.append((0x2400 + ch.code).toChar())
      ch == '\u007F' -> out.append('␡')
      ch in '\u0080'..'\u009F' -> out.append('�')
      else -> out.append(ch)
    }
  }
  if (out.isNotEmpty() && Character.isHighSurrogate(out[out.length - 1]) && at < text.length) out.setLength(out.length - 1)
  if (at < text.length) out.append('…')
  return out.toString()
}

/** Where the last [lines] lines of [text] before [end] begin. Nothing before [from] is looked at: the answer is [from] when the lines begin before it. */
internal fun tailStart(text: CharSequence, from: Int, end: Int, lines: Int): Int {
  var found = 0
  var at = end - 1
  while (at >= from) {
    if (text[at] == '\n' && ++found == lines) return at + 1
    at--
  }
  return from
}

/**
 * A step opened in place: the whole command, the last lines of its output, and one line that says how it ended and
 * who allowed it. [permission] is the answered request for this call, when there was one.
 */
fun stepDetail(tool: TranscriptItem.ToolCall, permission: TranscriptItem.Permission?): StepDetail {
  val command = plain(tool.title, DETAIL_LIMIT, oneLine = false)
  var output: String? = null
  var more = 0
  val text = j3.threads.shownOutput(tool)
  if (!text.isNullOrEmpty()) {
    // Only the end of a long output is looked at. What is above that piece is not counted.
    val from = maxOf(0, text.length - TAIL_SCAN)
    var end = text.length
    while (end > from && (text[end - 1] == '\n' || text[end - 1] == '\r')) end--
    if (end > from) {
      val start = tailStart(text, from, end, TAIL_LINES)
      if (from > 0) more = -1 else for (i in 0 until start) if (text[i] == '\n') more++
      val tail = text.substring(start, end)
      // A tail too long to draw keeps its end, which is where a command says how it went.
      output = if (tail.length > DETAIL_LIMIT) "…" + plain(tail.substring(tail.length - DETAIL_LIMIT), DETAIL_LIMIT, oneLine = false) else plain(tail, DETAIL_LIMIT, oneLine = false)
    }
  }
  val chosen = permission?.choices?.firstOrNull { it.id == permission.chosenId }
  val took = if (tool.startedAt != null && tool.endedAt != null && tool.endedAt >= tool.startedAt) tool.endedAt - tool.startedAt else null
  val footer = listOfNotNull(
    tool.exitCode?.let { "exit $it" },
    "interrupted".takeIf { tool.interrupted },
    took?.let { span(it) },
    when {
      permission == null || !permission.resolved -> null
      permission.rule?.let { it.kind != j3.permissions.rules.RuleKind.ALLOW || permission.automatic } == true && j3.permissions.rules.ruleNote(permission.rule!!) != null -> j3.permissions.rules.ruleNote(permission.rule!!)
      permission.chosenId == null -> "dismissed"
      chosen == null -> "answered"
      permission.automatic -> (if (chosen.allows) "allowed automatically" else "rejected automatically") + (permission.mode?.let { " · ${it.label}" } ?: "")
      !chosen.allows -> "rejected by you"
      chosen.once -> "allowed by you"
      // The words are the agent's: what "always" covers is its rule, not j3's.
      else -> "allowed by you · " + plain(chosen.label, 80, oneLine = true)
    },
  ).joinToString(" · ")
  return StepDetail(command, output, more, footer)
}

private const val COUNT_TEXT_LIMIT = 400_000
private const val COUNT_CELLS_LIMIT = 250_000L

/**
 * The lines [diff] adds and removes, as a line-by-line comparison counts them. Null when the texts are too large to
 * compare at a small, fixed cost: then no number is shown.
 */
fun lineCounts(diff: FileDiff): Pair<Int, Int>? {
  val text = diff.after ?: return null
  if (text.length.toLong() + (diff.before?.length ?: 0) > COUNT_TEXT_LIMIT) return null
  val after = linesOf(text)
  val old = diff.before ?: return after.size to 0
  // Only one of the two ends with a line break: a line-by-line count would be one line off.
  if (old.isNotEmpty() && text.isNotEmpty() && old.endsWith('\n') != text.endsWith('\n')) return null
  val before = linesOf(old)
  var head = 0
  while (head < before.size && head < after.size && before[head] == after[head]) head++
  var tail = 0
  while (tail < before.size - head && tail < after.size - head && before[before.size - 1 - tail] == after[after.size - 1 - tail]) tail++
  val a = before.subList(head, before.size - tail)
  val b = after.subList(head, after.size - tail)
  if (a.isEmpty() || b.isEmpty()) return b.size to a.size
  if (a.size.toLong() * b.size > COUNT_CELLS_LIMIT) return null
  // The longest run of lines both have, in order: what is not in it was removed or added.
  var previous = IntArray(b.size + 1)
  var current = IntArray(b.size + 1)
  for (i in a.indices) {
    for (j in b.indices) current[j + 1] = if (a[i] == b[j]) previous[j] + 1 else maxOf(previous[j + 1], current[j])
    val swap = previous; previous = current; current = swap
  }
  val common = previous[b.size]
  return (b.size - common) to (a.size - common)
}

private fun linesOf(text: String): List<String> {
  if (text.isEmpty()) return emptyList()
  val lines = text.split('\n')
  return if (lines.last().isEmpty()) lines.subList(0, lines.size - 1) else lines
}
