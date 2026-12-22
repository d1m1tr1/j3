package j3.ui.chat

import j3.sessions.LiveEntry
import j3.sessions.LiveKind
import j3.sessions.LiveState

private val runningWords by lazy { java.util.ResourceBundle.getBundle("messages.J3Chat") }

/** The mark of a line of Running now: the kit's ring, or the dashed circle while a subagent runs. */
internal enum class LineMark { Ring, Dashed }

/**
 * One thing that runs, as Running now counts and announces it: a command of the turn by its call's key, or a live entry
 * by its own. [toolKey] is the call that started it.
 */
internal data class RunningTask(val key: String, val toolKey: String, val words: String, val what: String?, val stopping: Boolean)

/**
 * A line of Running now (board #74 M6): [words], then [what] it is: a command ([code]), a description or a count. [since] is
 * the start of a single task, and null for grouped work, which shows no time. [tasks] are what runs under the line.
 * [stopping]: every one of them is being stopped. [oldest] is the key of the one that runs longest, and [began] its start:
 * the mark of the line goes by them, so a line that counts one less turns on, and new work waits its start delay.
 */
internal data class RunningLine(
  val key: String, val mark: LineMark, val words: String, val what: String?, val code: Boolean, val since: Long?,
  val stop: StopLook, val stopping: Boolean, val tasks: List<RunningTask>,
  val oldest: String, val began: Long?,
) {
  /** The one line of the background work: its first button is Details. */
  val background: Boolean get() = key == BACKGROUND_KEY
}

/** The key of the background line. It is one line, whatever runs under it. */
internal const val BACKGROUND_KEY = "running-background"

/** `1 command`, `2 commands`: [count] with the word [key], or its plural. */
private fun counted(count: Int, key: String): String = "$count ${runningWords.getString(if (count == 1) key else "$key.many")}"

/**
 * The lines of Running now: a line for each command of the turn ([foreground], [foregroundProcesses]), then one for the
 * background work of [live], the entries of the thread's LiveWork, which Details and the thread's row count too (#79).
 * Stop of a command is the composer's: it stops the turn. Stop of the background work is #79's ([stopLook]).
 */
internal fun runningLines(foreground: List<ForegroundProcess>, live: List<LiveEntry>, turnRuns: Boolean, queued: Boolean): List<RunningLine> = buildList {
  val current = runningWords.getString("process.current")
  for (process in foreground) {
    val what = process.command
    add(RunningLine(process.key, LineMark.Ring, current, what, code = true, process.since, StopLook(runningWords.getString("process.stop"), true, null), stopping = false,
                    listOf(RunningTask(process.key, process.key, current, what, stopping = false)), process.key, process.since))
  }
  val running = live.filter { it.state.live }
  if (running.isEmpty()) return@buildList
  val background = runningWords.getString("process.background")
  val agents = running.count { it.kind == LiveKind.SUBAGENT }
  val commands = running.size - agents
  fun what(entry: LiveEntry) = j3.threads.plainLine(entry.label)
  val single = running.singleOrNull()
  val counts = listOfNotNull(
    counted(commands, "process.command").takeIf { commands > 0 }, counted(agents, "process.subagent").takeIf { agents > 0 },
  ).joinToString(runningWords.getString("process.and"))
  val oldest = running.minBy { it.startedAt }
  val stopping = running.all { it.state == LiveState.STOPPING }
  add(RunningLine(
    BACKGROUND_KEY, if (agents > 0) LineMark.Dashed else LineMark.Ring, background, single?.let(::what) ?: counts, code = single?.kind == LiveKind.COMMAND,
    single?.startedAt, stopLook(turnRuns, queued, stopping, cannot = running.none { it.canSignal || it.agentAlive }), stopping,
    running.map { RunningTask(it.key, it.toolKey, background, what(it), it.state == LiveState.STOPPING) },
    oldest.key, oldest.startedAt,
  ))
}

/** `Current turn, npm run build -- --watch, 1m 04s, running`: what a line says of itself, with [time] when it has one. A narrow line that does not draw its command says it too. */
internal fun lineSaid(line: RunningLine, time: String?): String =
  listOfNotNull(line.words, line.what, time, runningWords.getString(if (line.stopping) "process.said.stopping" else "process.said.running")).joinToString(", ")

/** The first button of a line, which Enter on the line presses: Show in chat of a command, Details of the background work. */
internal fun firstButton(line: RunningLine): String = runningWords.getString(if (line.background) "process.details" else "process.show")

/** `Stop: background, 3 subagents`: the name of [button] on [line] for a screen reader. */
internal fun buttonName(button: String, line: RunningLine): String =
  "$button: " + listOfNotNull(line.words.replaceFirstChar { it.lowercase() }, line.what).joinToString(", ")

/**
 * What a screen reader is told when Running now goes from [before] to [now]: each thing that began, is being stopped or
 * ended, once. It goes by the work, not by the lines: a line that counts one more says only the new one, and a time that
 * goes on, a scroll and a fold say nothing. A command that goes to the background has not ended.
 */
internal fun runningNews(before: List<RunningLine>, now: List<RunningLine>): List<String> {
  val was = before.flatMap { it.tasks }.associateBy { it.key }
  val tasks = now.flatMap { it.tasks }
  val here = tasks.associateBy { it.key }
  val moved = tasks.filter { it.key !in was }.mapTo(HashSet()) { it.toolKey }
  fun said(task: RunningTask, state: String) = listOfNotNull(task.words, task.what, runningWords.getString(state)).joinToString(", ")
  return was.values.filter { it.key !in here && it.key !in moved }.map { said(it, "process.said.ended") } +
    tasks.mapNotNull { task ->
      val old = was[task.key]
      when {
        task.stopping && old?.stopping != true -> said(task, "process.said.stopping")
        // Also when a Stop did not end it: the last word was stopping.
        old == null || old.stopping && !task.stopping -> said(task, "process.said.running")
        else -> null
      }
    }
}
