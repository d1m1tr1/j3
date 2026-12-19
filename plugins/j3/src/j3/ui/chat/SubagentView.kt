package j3.ui.chat

import j3.threads.TranscriptItem

/** What the window `Background work` shows of its subagents: nothing, the list of them, or one of them. */
sealed interface SubagentPage {
  data object None : SubagentPage
  data object List : SubagentPage
  data class Opened(val taskId: String) : SubagentPage
}

/**
 * What the window shows of the subagents [taskIds]: the one that is alone, else the one the user [opened] while it
 * is still in the window, else the list of them.
 */
fun subagentPage(taskIds: kotlin.collections.List<String>, opened: String?): SubagentPage = when {
  taskIds.isEmpty() -> SubagentPage.None
  taskIds.size == 1 -> SubagentPage.Opened(taskIds.single())
  opened != null && opened in taskIds -> SubagentPage.Opened(opened)
  else -> SubagentPage.List
}

/** The most calls of the agent's that the way from a step up to the subagent is looked along. */
private const val DEPTH_MAX = 16

/**
 * The call [toolKey] that started a subagent, the calls under it at any depth, and the requests for permission of
 * these calls, in the order of [items]. A call is under the subagent when the way up by its parent reaches it.
 */
internal fun subagentWork(items: kotlin.collections.List<TranscriptItem>, toolKey: String): kotlin.collections.List<TranscriptItem> {
  val parents = HashMap<String, String?>()
  for (item in items) if (item is TranscriptItem.ToolCall) parents[item.key] = item.parent
  val under = HashMap<String, Boolean>()
  fun isUnder(key: String): Boolean {
    under[key]?.let { return it }
    var at: String? = key
    var depth = 0
    while (at != null && depth <= DEPTH_MAX) {
      if (at == toolKey) break
      at = parents[at]
      depth++
    }
    return (at == toolKey).also { under[key] = it }
  }
  return items.filter { item ->
    when (item) {
      is TranscriptItem.ToolCall -> isUnder(item.key)
      is TranscriptItem.Permission -> item.toolCallKey in parents && isUnder(item.toolCallKey)
      else -> false
    }
  }
}

/**
 * The subagent that the call [toolKey] started, as the work log has it: its row, whose rows are its steps. Only its
 * own work is looked at, so the rows are those of the work log under its row. Null when [items] do not hold the call.
 * [behind] are the background subagents of the thread ([subagentsBehind]). [childKey] identifies one child of a shared launch.
 */
fun subagentOf(
  items: kotlin.collections.List<TranscriptItem>, toolKey: String, workDir: String?, home: String, now: Long, behind: Map<String, BackgroundRow> = emptyMap(),
  counts: (j3.agents.FileDiff) -> Pair<Int, Int>? = ::lineCounts, childKey: String = toolKey,
): WorkRow.Agent? {
  val work = subagentWork(items, toolKey)
  if (work.none { it.key == toolKey }) return null
  val rows = workLog(work, workDir, home, now, running = false, counts = counts, behind = behind).second
  return rows.firstNotNullOfOrNull { row ->
    when (row) {
      is WorkRow.Agent -> row.takeIf { it.line.key == childKey }
      is WorkRow.Agents -> row.agents.firstOrNull { it.line.key == childKey }
      else -> null
    }
  }
}

/**
 * The line under the description of a subagent: `Subagent · Opus · 68 steps`. Only what the agent sent: the
 * [model] when it named one, by its name in the thread's list ([modelName]) or else as it was named. The agent
 * sends no token count of a subagent, so the line has none.
 */
fun subagentLine(model: String?, steps: Int, modelName: (String) -> String?): String = listOfNotNull(
  "Subagent", model?.let { modelName(it) ?: it }, if (steps == 1) "1 step" else if (steps > 1) "$steps steps" else null,
).joinToString(" · ")

/**
 * The answer of the subagent that the call [toolKey] started: what its last hand-back call says
 * ([TranscriptItem.ToolCall.report]). Only a call right under it counts. A launch receipt is never an answer.
 */
fun subagentAnswer(items: kotlin.collections.List<TranscriptItem>, toolKey: String): String? =
  items.lastOrNull { it is TranscriptItem.ToolCall && it.parent == toolKey && !it.report.isNullOrBlank() && !j3.threads.isLaunchReceipt(it.report) }
    ?.let { (it as TranscriptItem.ToolCall).report }

/**
 * What the newest of [rows] does, as its row says it, short: `Running ./tools/dev-app.sh`. A command is named by its
 * first word, its program. Null when no row is a step.
 */
fun newestStep(rows: kotlin.collections.List<WorkRow>): String? {
  for (row in rows.asReversed()) {
    val line = when (row) {
      is WorkRow.Step -> row.line
      is WorkRow.Group -> row.steps.lastOrNull()
      is WorkRow.Agent -> row.line
      is WorkRow.Agents -> row.agents.lastOrNull()?.line
      else -> null
    } ?: continue
    val target = if (line.kind == StepKind.COMMAND) line.target.trim().substringBefore(' ') else line.target
    return listOf(line.verb, target).filter { it.isNotBlank() }.joinToString(" ").ifEmpty { null }
  }
  return null
}

/**
 * What a row of the list of subagents says at the right: `Running · 19m · Running ./tools/dev-app.sh` while it
 * runs, with its [newest] step, and `Finished · 5m` when it ended. A time that is not known is left out.
 */
fun subagentListState(row: BackgroundRow, now: Long, newest: String?): String {
  val words = detailsState(row, now).substringBefore(" · ")
  val until = if (row.state == j3.threads.BackgroundState.RUNNING) now else row.endedAt
  val time = until?.let { j3.ui.shortElapsed((it - row.startedAt) / 1000) }
  return listOfNotNull(words, time, newest.takeIf { row.state == j3.threads.BackgroundState.RUNNING }).joinToString(" · ")
}

/**
 * Whether the box of the steps follows the newest step after the box moved. A move by the user decides: it
 * follows when the box is at its end ([atEnd]). A move of the end by a new step keeps what was.
 */
fun followAfterScroll(following: Boolean, atEnd: Boolean, byUser: Boolean): Boolean = if (byUser) atEnd else following

/** The tick of the clock that the steps of a subagent are worked out again on: each second while it [running], never after. */
fun subagentClock(running: Boolean, now: Long): Long = if (running) now / 1000 else 0

/** Where the box of the steps goes after it changed: to its end, to its top, or nowhere. */
enum class BoxMove { END, TOP, STAY }

/**
 * Where the box of the steps goes. While the subagent runs and the box [following] it goes to the newest step. When
 * the subagent just [ended] it goes to the top, where its answer is now. Else it stays where the user left it.
 */
fun boxMove(following: Boolean, running: Boolean, ended: Boolean): BoxMove = when {
  ended -> BoxMove.TOP
  running && following -> BoxMove.END
  else -> BoxMove.STAY
}

/** The answer of a subagent as the window shows it: folded, or [all] of it up to [RESULT_DRAWN] characters, as [openedAgent] does in the work log. */
fun shownAnswer(answer: String, all: Boolean): OpenedAgent {
  val folded = foldedResult(answer)
  if (folded.more && !all) return OpenedAgent(emptyList(), folded.text, more = true, cut = false, whole = answer)
  val (drawn, cut) = drawnResult(answer, RESULT_DRAWN)
  return OpenedAgent(emptyList(), drawn, folded.more, cut, answer)
}
