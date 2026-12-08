package j3.ui.chat

import j3.threads.TranscriptItem

/** What the chat draws: either one transcript item, or a run of the agent's working steps folded into one line. */
sealed interface ChatBlock {
  val key: String

  /**
   * The step list of a thread in Plan mode whose agent asked for no review: drawn as the card of a plan, after the
   * work of the turn that listed the steps.
   */
  data class PlanSteps(override val key: String, val steps: List<j3.agents.PlanEntry>) : ChatBlock

  data class Single(val item: TranscriptItem) : ChatBlock {
    override val key: String get() = item.key
  }

  /**
   * One turn's work: thoughts, plans, tool calls, requests for permission, and what the agent said between steps.
   * [running] is true while the agent is still adding to it, which is when it is shown open.
   */
  data class Activity(
    override val key: String, val steps: List<TranscriptItem>, val running: Boolean,
    /** How long the whole turn took, on the turn's first activity only; null while it runs and for old transcripts. */
    val seconds: Long? = null,
    /** The number of the turn this work belongs to: see [turnOf]. */
    val turn: Int = 1,
    /** The turn has work before this: a notice, a question or a steered message stood between. */
    val continued: Boolean = false,
  ) : ChatBlock

  /** The Markdown files the turn [turn] wrote, at the end of that turn: see [j3.threads.documentCard]. */
  data class Documents(val turn: Int, val card: j3.threads.DocumentCard) : ChatBlock {
    override val key: String get() = "documents:$turn"
  }
}

/** Time on a running clock: `0:24`, `12:05`, `1:02:03`. */
fun clock(seconds: Long): String {
  val s = seconds.coerceAtLeast(0)
  val tail = "%02d".format(s % 60)
  return if (s < 3600) "${s / 60}:$tail" else "${s / 3600}:${"%02d".format(s % 3600 / 60)}:$tail"
}

/** How long a turn took: `38s`, `4m 02s`, `1h 05m`. */
fun turnTime(seconds: Long): String {
  val s = seconds.coerceAtLeast(0)
  return when {
    s < 60 -> "${s}s"
    s < 3600 -> "${s / 60}m ${"%02d".format(s % 60)}s"
    else -> "${s / 3600}h ${"%02d".format(s % 3600 / 60)}m"
  }
}

/** The steps of a turn's work: the lines seen when it is open. What the agent said, its plan and a request that waits are no steps. */
fun stepCount(rows: List<WorkRow>): Int = rows.count { it is WorkRow.Step || it is WorkRow.Group || it is WorkRow.Agent || it is WorkRow.Agents }

private fun counted(count: Int, one: String, many: String): String = if (count == 1) one else many.replace("N", "$count")

/** What was done in a turn, by kind and in this order: `read 6 files, edited 1 file, ran 11 commands, searched 3 times, 2 subagents`. */
private fun turnSummary(counts: List<Pair<StepKind, Int>>): String {
  val by = counts.toMap()
  return listOfNotNull(
    by[StepKind.READ]?.takeIf { it > 0 }?.let { counted(it, "read 1 file", "read N files") },
    by[StepKind.EDIT]?.takeIf { it > 0 }?.let { counted(it, "edited 1 file", "edited N files") },
    by[StepKind.COMMAND]?.takeIf { it > 0 }?.let { counted(it, "ran 1 command", "ran N commands") },
    by[StepKind.SEARCH]?.takeIf { it > 0 }?.let { counted(it, "searched 1 time", "searched N times") },
    by[StepKind.AGENT]?.takeIf { it > 0 }?.let { counted(it, "1 subagent", "N subagents") },
  ).joinToString(", ")
}

/**
 * The line over a turn's work: `Worked for 21s · 6 steps`, or `Working for 14s · 6 steps` while it runs. [steps] is
 * [stepCount]. A time that is not known is left out, and so is a count of no step. A running turn with no step yet
 * says `thinking`. A running turn has a clock ([elapsed]), a finished one the time it took ([seconds]), both as
 * [turnTime] says it. Work from before the first message ([turn] is 0) is `Earlier work`. Later work of the same
 * turn is `Turn 2, continued`. These two keep the older line: the count, the clock, and the summary of [counts]
 * while the work is folded ([open] is false). The summary of the other lines is in [turnHeadTip].
 */
fun turnHead(turn: Int, continued: Boolean, steps: Int, running: Boolean, elapsed: Long?, seconds: Long?, counts: List<Pair<StepKind, Int>>, open: Boolean): String {
  if (turn <= 0 || continued) {
    val time = if (running) elapsed?.let { clock(it) } else seconds?.let { turnTime(it) }
    return listOfNotNull(
      (if (turn > 0) "Turn $turn" else "Earlier work") + if (continued) ", continued" else "",
      if (counts.isEmpty()) "thinking" else if (steps == 1) "1 step" else "$steps steps",
      time,
      turnSummary(counts).takeIf { !open && it.isNotEmpty() },
    ).joinToString(" · ")
  }
  val time = if (running) elapsed else seconds
  val word = (if (running) "Working" else "Worked") + (time?.let { " for ${turnTime(it)}" } ?: "")
  val count = when {
    steps == 1 -> "1 step"
    steps > 1 -> "$steps steps"
    running -> "thinking"
    else -> null
  }
  return listOfNotNull(word, count).joinToString(" · ")
}

/**
 * The end time at the right of the head of [block]: `18:24`, in [zone]. Only the head of the [last] work of the
 * thread's last turn ([lastTurn]) has one, when that turn is finished and the thread kept the time it ended
 * ([finishedAt], epoch milliseconds). A cut at or after that time ([cutTimes]) took the turn back, so the time is of
 * a turn that is gone: it is not said. Otherwise null.
 */
fun turnEndTime(block: ChatBlock.Activity, last: Boolean, lastTurn: Int, finishedAt: Long?, cutTimes: List<Long>, zone: java.time.ZoneId): String? =
  if (!last || block.running || block.turn != lastTurn || finishedAt == null || cutTimes.any { it >= finishedAt }) null
  else java.time.format.DateTimeFormatter.ofPattern("HH:mm").format(java.time.Instant.ofEpochMilli(finishedAt).atZone(zone))

/** What a screen reader says for the head: the [head] text, then the [tip] when there is one. `Worked for 21s · 6 steps, read 6 files`. */
fun turnHeadSpoken(head: String, tip: String?): String = if (tip == null) head else "$head, $tip"

/**
 * What was done in the turn, said in the tip of [turnHead]: `read 6 files, ran 11 commands`. The parameters are those
 * of [turnHead]. It is null when nothing is to say, and when the work is open: the rows say it then. The older
 * lines of `Earlier work` and `, continued` have the summary in the line, and have no tip.
 */
@Suppress("UNUSED_PARAMETER")
fun turnHeadTip(turn: Int, continued: Boolean, steps: Int, running: Boolean, elapsed: Long?, seconds: Long?, counts: List<Pair<StepKind, Int>>, open: Boolean): String? =
  if (open || turn <= 0 || continued) null else turnSummary(counts).takeIf { it.isNotEmpty() }

/**
 * Groups a transcript for display. Everything the agent did in a turn is one activity: its thoughts, plans and tool
 * calls, the requests for permission, and what it said between two steps. What it says after its last step stands on
 * its own, and so do the user's messages, notices, questions and cuts, which end an activity. The activity's key
 * comes from its first step, so it stays the same block while steps are added to it. A turn that is over and wrote
 * Markdown files has a card of them at its end. In Plan mode ([planMode]) the step list of a thread whose agent asked
 * for no review of a plan is a card too ([ChatBlock.PlanSteps]); its row in the work log stays.
 */
fun chatBlocks(items: List<TranscriptItem>, turnRunning: Boolean, planMode: Boolean = false): List<ChatBlock> {
  val blocks = ArrayList<ChatBlock>()
  val run = ArrayList<TranscriptItem>()
  // What the agent said since the run's last step: part of the run when another step follows, on its own when none does.
  val said = ArrayList<TranscriptItem>()
  // The duration of the turn being read, until an activity has taken it.
  var turnSeconds: Long? = null
  // The number of the turn being read, and whether an activity of it was made already.
  var turn = 0
  var turnHasWork = false
  // The documents each turn wrote, by its number.
  val written = j3.threads.documentsOf(items).groupBy { it.turn }
  fun closeTurn() {
    if (turn > 0) written[turn]?.let { j3.threads.documentCard(it) }?.let { blocks += ChatBlock.Documents(turn, it) }
  }
  fun closeRun() {
    if (run.isNotEmpty()) {
      // Work before the first message, as a transcript that was handed over can have it, has the number 0: it is no turn's.
      blocks += ChatBlock.Activity("activity:${run.first().key}", run.toTypedArray().asList(), running = false, seconds = turnSeconds, turn = turn, continued = turnHasWork)
      turnHasWork = true
      turnSeconds = null
      run.clear()
    }
    for (item in said) blocks += ChatBlock.Single(item)
    said.clear()
  }
  // What another thread wrote into this one while a turn ran: it is no part of the turn's work and does not end it.
  // It stands after the work of the turn it came in.
  val aside = ArrayList<TranscriptItem>()
  fun closeAside() {
    for (item in aside) blocks += ChatBlock.Single(item)
    aside.clear()
  }
  for (item in items) {
    if (fromAnotherThread(item)) {
      aside += item
      continue
    }
    // A message of another thread's agent starts a turn as the user's does.
    if (item is TranscriptItem.UserMessage || item is TranscriptItem.FromThread) {
      closeRun()
      // A steered message is part of the turn it went into; that turn's duration is on the message that started it.
      if (item !is TranscriptItem.UserMessage || !item.steer) {
        closeAside()
        closeTurn()
        turnSeconds = (item as? TranscriptItem.UserMessage)?.seconds
        turn++
        turnHasWork = false
      }
      // The same turn goes on after the message that was steered into it.
    }
    val isStep = item is TranscriptItem.Thought || item is TranscriptItem.Plan || item is TranscriptItem.ToolCall || item is TranscriptItem.Permission
    when {
      isStep -> {
        run += said
        said.clear()
        run += item
      }
      item is TranscriptItem.AgentMessage && run.isNotEmpty() -> said += item
      else -> {
        closeRun()
        blocks += ChatBlock.Single(item)
      }
    }
  }
  closeRun()
  closeAside()
  if (!turnRunning) closeTurn()
  if (planMode) {
    // The step list of a thread that plans and has no review of a plan: one card, after the work that holds the newest list.
    val plan = threadPlan(items)
    val list = items.lastOrNull { it is TranscriptItem.Plan }
    // No review waits, and the newest list is the agent's own and newer than the draft: a plan that was approved earlier hides no new planning.
    val newer = list != null && (plan?.draft == null || items.indexOf(list) > items.indexOfFirst { it.key == plan.draft.key })
    if (plan != null && list != null && plan.review == null && plan.ticked && newer && plan.steps.isNotEmpty()) {
      val at = blocks.indexOfLast { it is ChatBlock.Activity && it.steps.any { step -> step.key == list.key } }
      if (at >= 0) blocks.add(at + 1, ChatBlock.PlanSteps("plan-steps:${list.key}", plan.steps))
    }
  }
  if (turnRunning) {
    // The last activity runs for as long as nothing follows it but what the agent is saying.
    val last = blocks.indexOfLast { it is ChatBlock.Activity }
    if (last >= 0 && (last + 1 until blocks.size).all { (blocks[it] as? ChatBlock.Single)?.item.let { item -> item is TranscriptItem.AgentMessage || (item != null && fromAnotherThread(item)) } }) {
      blocks[last] = (blocks[last] as ChatBlock.Activity).copy(running = true)
    }
  }
  return blocks
}

/**
 * Whether [item] was written into this thread by what another thread did, at whatever moment that was: the offer of
 * an answer, the line that a piece of this thread was sent on, and what j3's messaging tools say.
 */
fun fromAnotherThread(item: TranscriptItem): Boolean = item is TranscriptItem.AnswerOffer || (item is TranscriptItem.Notice && item.link != null && item.key.startsWith("sent-")) ||
  // What j3's messaging tools say while a turn runs: the sender's card, a pause, a refusal. They stand after the turn's work.
  item is TranscriptItem.TalkAsk || item is TranscriptItem.TalkPaused || (item is TranscriptItem.Notice && item.key.startsWith("talk-"))

/** The steps of a plan as the card of a step list draws them: numbered, the first line of each. */
fun planStepsMarkdown(steps: List<j3.agents.PlanEntry>): String =
  steps.mapIndexed { index, step -> "${index + 1}. ${step.text.trim().lineSequence().firstOrNull().orEmpty().ifEmpty { "(nothing)" }}" }.joinToString("\n")
