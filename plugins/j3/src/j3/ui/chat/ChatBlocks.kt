package j3.ui.chat

import j3.threads.TranscriptItem

/** What the chat draws: either one transcript item, or a run of the agent's working steps folded into one line. */
sealed interface ChatBlock {
  val key: String

  data class Single(val item: TranscriptItem) : ChatBlock {
    override val key: String get() = item.key
  }

  /**
   * Consecutive thoughts, plans, tool calls and answered permission requests. [running] is true while the agent is
   * still adding to it, which is when it is shown open.
   */
  data class Activity(
    override val key: String, val steps: List<TranscriptItem>, val summary: String, val running: Boolean,
    /** How long the whole turn took, on the turn's first activity only; null while it runs and for old transcripts. */
    val seconds: Long? = null,
  ) : ChatBlock
}

/** Time on a running clock: `0:24`, `12:05`, `1:02:03`. */
fun clock(seconds: Long): String {
  val s = seconds.coerceAtLeast(0)
  val tail = "%02d".format(s % 60)
  return if (s < 3600) "${s / 60}:$tail" else "${s / 3600}:${"%02d".format(s % 3600 / 60)}:$tail"
}

/** The one line an activity is folded into. [elapsedSeconds] is how long the running turn has gone on, when known. */
fun activityLabel(block: ChatBlock.Activity, elapsedSeconds: Long? = null): String = when {
  block.running -> "Working · ${block.summary}" + (elapsedSeconds?.let { " · ${clock(it)}" } ?: "")
  block.seconds != null -> "Worked for ${j3.ui.elapsed(block.seconds)} · ${block.summary}"
  else -> "Worked · ${block.summary}"
}

/**
 * Groups a transcript for display. Messages, notices and permission requests that still need an answer stand on their
 * own and end a run; everything the agent did in between is one activity. The activity's key comes from its first
 * step, so it stays the same block while steps are added to it.
 */
fun chatBlocks(items: List<TranscriptItem>, turnRunning: Boolean): List<ChatBlock> {
  val blocks = ArrayList<ChatBlock>()
  val run = ArrayList<TranscriptItem>()
  // The duration of the turn being read, until an activity has taken it.
  var turnSeconds: Long? = null
  fun closeRun() {
    if (run.isEmpty()) return
    blocks += ChatBlock.Activity("activity:${run.first().key}", run.toList(), summary(run), running = false, seconds = turnSeconds)
    turnSeconds = null
    run.clear()
  }
  for (item in items) {
    if (item is TranscriptItem.UserMessage) {
      closeRun()
      // A steered message is part of the turn it went into; that turn's duration is on the message that started it.
      if (!item.steer) turnSeconds = item.seconds
    }
    val isStep = item is TranscriptItem.Thought || item is TranscriptItem.Plan || item is TranscriptItem.ToolCall ||
                 (item is TranscriptItem.Permission && item.resolved)
    if (isStep) {
      run += item
    }
    else {
      closeRun()
      blocks += ChatBlock.Single(item)
    }
  }
  closeRun()
  val last = blocks.lastOrNull()
  if (turnRunning && last is ChatBlock.Activity) blocks[blocks.lastIndex] = last.copy(running = true)
  return blocks
}

private fun summary(steps: List<TranscriptItem>): String {
  val tools = steps.filterIsInstance<TranscriptItem.ToolCall>()
  if (tools.isEmpty()) return "Thinking"
  val files = tools.mapNotNull { it.diff?.path }.distinct().size
  val stepsText = if (tools.size == 1) "1 step" else "${tools.size} steps"
  return when (files) {
    0 -> stepsText
    1 -> "$stepsText · 1 file edited"
    else -> "$stepsText · $files files edited"
  }
}
