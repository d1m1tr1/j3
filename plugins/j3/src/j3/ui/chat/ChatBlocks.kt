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
  data class Activity(override val key: String, val steps: List<TranscriptItem>, val summary: String, val running: Boolean) : ChatBlock
}

/**
 * Groups a transcript for display. Messages, notices and permission requests that still need an answer stand on their
 * own and end a run; everything the agent did in between is one activity. The activity's key comes from its first
 * step, so it stays the same block while steps are added to it.
 */
fun chatBlocks(items: List<TranscriptItem>, turnRunning: Boolean): List<ChatBlock> {
  val blocks = ArrayList<ChatBlock>()
  val run = ArrayList<TranscriptItem>()
  fun closeRun() {
    if (run.isEmpty()) return
    blocks += ChatBlock.Activity("activity:${run.first().key}", run.toList(), summary(run), running = false)
    run.clear()
  }
  for (item in items) {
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
