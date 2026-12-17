package j3.ui.chat

/** The most characters of a command in the stop message. */
private const val STOP_COMMAND_MAX = 200

/**
 * The message that `Stop` sends for [tasks], as if the user typed it: one line for each task, in the order of the
 * tasks. A command: `Stop the background command <id>: <command>`. A subagent:
 * `Stop the background agent <id>: <description>`. The command is its first line that is not blank, cut at 200
 * characters with `…` at its end. The agent stops the task with its own tool: j3 has no request for it.
 */
fun stopMessage(tasks: List<BackgroundRow>): String = tasks.joinToString("\n") { task ->
  val line = task.command.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
  val command = if (line.length > STOP_COMMAND_MAX) line.take(STOP_COMMAND_MAX - 1) + "…" else line
  val what = if (task.kind == j3.threads.BackgroundKind.SUBAGENT) "agent" else "command"
  val id = if (task.codex) task.taskId.substringAfter(':') else task.taskId
  "Stop the background $what $id: $command"
}

/** How the button `Stop` is drawn: its [text], whether a press does something, and the [tip] that says why not. */
data class StopLook(val text: String, val enabled: Boolean, val tip: String?)

/** How long `Stop` reads `Stopping…` after a press, when the task does not end before, in milliseconds. */
const val STOP_WAIT_MS = 30_000L

/**
 * The look of `Stop` at the time [now]. [pressedAt] is when it was pressed for its task, null when it was not.
 * For [STOP_WAIT_MS] after a press it reads `Stopping…` and takes no press. Else it takes a press only in a thread
 * with no turn that runs ([turnRuns]) and no message in the queue ([queued]): the stop is a message of the user,
 * and it must not wait behind another one.
 */
fun stopLook(turnRuns: Boolean, queued: Boolean, pressedAt: Long?, now: Long): StopLook = when {
  pressedAt != null && now - pressedAt < STOP_WAIT_MS -> StopLook("Stopping…", false, null)
  turnRuns -> StopLook("Stop", false, "Stop the turn first")
  queued -> StopLook("Stop", false, "Send or remove the queued messages first")
  else -> StopLook("Stop", true, null)
}
