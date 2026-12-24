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
    /** Who did the turn, in a thread that had more than one agent; null where the turn is named already, and in every other thread. */
    val agent: TurnAgent? = null,
  ) : ChatBlock

  /** The name over a turn that begins with words: the agent of the turn [turn], in a thread that had more than one. */
  data class TurnHead(val turn: Int, val agent: TurnAgent) : ChatBlock {
    override val key: String get() = "agent:$turn"
  }

  /** The line over the message [message]: the agent took the thread over with it, and got [handover]. */
  data class Switched(val message: String, val handover: j3.threads.SentHandover) : ChatBlock {
    override val key: String get() = "switched:$message"
  }

  /**
   * The row at the end of a finished turn that edited files. [turn] says how many files and lines.
   * [last] is true for the thread's last turn. It decides the scope that the row opens: see [turnFilesScope].
   */
  data class Files(override val key: String, val turn: TurnFiles, val last: Boolean) : ChatBlock

  /** The Markdown files the turn [turn] wrote, at the end of that turn: see [j3.threads.documentCard]. */
  data class Documents(val turn: Int, val card: j3.threads.DocumentCard) : ChatBlock {
    override val key: String get() = "documents:$turn"
  }
}

/** What a turn changed: the [files] it edited, and the lines it [added] and [removed] in them. */
data class TurnFiles(val files: Int, val added: Int, val removed: Int)

private val turnLineCounts = LineCounts()

/** The files that the finished turn [activity] edited, counted once each, and the sum of the lines its edit steps say. Null while the turn runs, and when it edited nothing. */
fun turnFiles(activity: ChatBlock.Activity, workDir: String? = null): TurnFiles? = turnFiles(listOf(activity), workDir)

/**
 * As [turnFiles], for all the work of one turn: it can have more than one activity. A path is made absolute against
 * [workDir] and normalised, without the file system, so two names of one file count once. The step model has no
 * move: each path of a step counts as it is. A file outside [workDir] does not count: Changes cannot show it.
 */
fun turnFiles(activities: List<ChatBlock.Activity>, workDir: String? = null): TurnFiles? {
  if (activities.isEmpty() || activities.any { it.running }) return null
  val paths = HashSet<String>()
  var added = 0
  var removed = 0
  for (activity in activities) {
    val answered = activity.steps.filterIsInstance<TranscriptItem.Permission>().filter { it.resolved }.associateBy { it.toolCallKey }
    for (tool in activity.steps.filterIsInstance<TranscriptItem.ToolCall>()) {
      if (tool.kind != "edit" && tool.kind != "delete" && tool.kind != "move") continue
      if (j3.threads.callEnd(tool, answered[tool.key]) != j3.threads.CallEnd.DONE) continue
      val edited = tool.paths.ifEmpty { listOfNotNull(tool.diff?.path) }
      val inside = edited.filter { j3.threads.insideFolder(it, workDir) }.map { normalised(it, workDir) }
      if (inside.isEmpty()) continue
      paths += inside
      // The step keeps one diff. Its lines count only when its own file is inside.
      val lines = tool.diff?.takeIf { j3.threads.insideFolder(it.path, workDir) }?.let { diff -> synchronized(turnLineCounts) { turnLineCounts.of(diff) } }
      added += lines?.first ?: 0
      removed += lines?.second ?: 0
    }
  }
  return if (paths.isEmpty()) null else TurnFiles(paths.size, added, removed)
}

private fun normalised(path: String, workDir: String?): String = try {
  val given = java.nio.file.Path.of(path)
  (if (workDir != null) java.nio.file.Path.of(workDir).resolve(given) else given).normalize().toString()
}
catch (_: java.nio.file.InvalidPathException) {
  path
}

/** `1 file changed`, `3 files changed`. */
fun turnFilesText(files: Int): String = if (files == 1) "1 file changed" else "$files files changed"

/** The scope of Changes that the row of a turn opens: `This turn` for the thread's [last] turn, else `Since start`. */
fun turnFilesScope(last: Boolean): j3.ui.right.ChangeScope = if (last) j3.ui.right.ChangeScope.THIS_TURN else j3.ui.right.ChangeScope.SINCE_START

/** What a screen reader says for the row: `3 files changed, 11 added, 2 removed, Review`. A count of no line is left out. */
fun turnFilesSpoken(turn: TurnFiles): String =
  listOfNotNull(turnFilesText(turn.files), "${turn.added} added".takeIf { turn.added > 0 }, "${turn.removed} removed".takeIf { turn.removed > 0 }, "Review").joinToString(", ")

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
 * comes from its first step, so it stays the same block while steps are added to it. The work of a turn that the
 * agent started by itself is an activity of its own, of the same turn. A turn that is over and wrote
 * Markdown files has a card of them at its end. In Plan mode ([planMode]) the step list of a thread whose agent asked
 * for no review of a plan is a card too ([ChatBlock.PlanSteps]); its row in the work log stays. With [agentOf] each turn
 * starts with the name of its agent, and a line stands over the message with which an agent took the thread over.
 */
fun chatBlocks(
  items: List<TranscriptItem>, turnRunning: Boolean, planMode: Boolean = false, workDir: String? = null,
  /** Who did the turn that an item starts, in a thread that had more than one agent; null for every other thread. */
  agentOf: ((TranscriptItem) -> TurnAgent?)? = null,
): List<ChatBlock> {
  val blocks = ArrayList<ChatBlock>()
  val run = ArrayList<TranscriptItem>()
  // What the agent said since the run's last step: part of the run when another step follows, on its own when none does.
  val said = ArrayList<TranscriptItem>()
  // The duration of the turn being read, until an activity has taken it.
  var turnSeconds: Long? = null
  // The number of the turn being read, and whether an activity of it was made already.
  var turn = 0
  var turnHasWork = false
  // Who does the turn being read, until its name stands somewhere: on its first work, or over its first words.
  var unnamed: TurnAgent? = null
  // The documents each turn wrote, by its number.
  val written = j3.threads.documentsOf(items, workDir).groupBy { it.turn }
  val lastTurn = turnOf(items)
  // The activities of the turn being read.
  val turnWork = ArrayList<ChatBlock.Activity>()
  fun closeTurn() {
    if (turn > 0) turnFiles(turnWork, workDir)?.let { blocks += ChatBlock.Files("files:$turn", it, last = turn == lastTurn) }
    turnWork.clear()
    if (turn > 0) written[turn]?.let { j3.threads.documentCard(it) }?.let { blocks += ChatBlock.Documents(turn, it) }
  }
  // The notices of background commands that ended between two steps of the run.
  val endedInWork = ArrayList<TranscriptItem>()
  fun closeRun() {
    if (run.isNotEmpty()) {
      // Work before the first message, as a transcript that was handed over can have it, has the number 0: it is no turn's.
      // The work of a turn that the agent started by itself continues its turn, also when that turn had words only.
      val ownWork = (run.firstNotNullOfOrNull { partOf(it) } ?: 0) > 0
      val activity = ChatBlock.Activity("activity:${run.first().key}", run.toTypedArray().asList(), running = false, seconds = turnSeconds, turn = turn, continued = turnHasWork || ownWork, agent = unnamed)
      unnamed = null
      blocks += activity
      if (turn > 0) turnWork += activity
      turnHasWork = true
      turnSeconds = null
      run.clear()
    }
    // The notice of an end that came between two steps stands after the work, and before what was said after it.
    for (item in endedInWork) blocks += ChatBlock.Single(item)
    endedInWork.clear()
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
  // The part of the last row of a turn that was read: 0 for a row of a prompt, else the number of the own turn.
  var part = 0
  // A late step of a background subagent is read at the row of its subagent. The turns, the documents and the plan read [items].
  // The durable receipt stands in for a notification only until its message reaches the chat.
  val delivered = items.asSequence().filterIsInstance<TranscriptItem.FromThread>().mapNotNull { j3.talk.deliveredReceipt(it) }.toSet()
  for (item in underTheirRows(items)) {
    if (item is TranscriptItem.Notice && item.taskReport != null && (item.link to item.key) in delivered) continue
    // The state of a background command: the line over the message box shows it, and the conversation does not.
    if (item is TranscriptItem.Background) continue
    // The questions stand over the box until they are answered. What j3 told the agent in a running turn stands where it is about.
    if ((item is TranscriptItem.Notice && item.questionSet != null) || (item is TranscriptItem.FromThread && item.j3 && item.steer)) continue
    if (fromAnotherThread(item)) {
      aside += item
      continue
    }
    // A turn that the agent started by itself begins. The work before it is closed, and the answer before it
    // stands on its own. The notice of an end has no key of a turn, and changes nothing here.
    partOf(item)?.let {
      if (it != part) closeRun()
      part = it
    }
    // A message of another thread's agent starts a turn as the user's does.
    if (item is TranscriptItem.UserMessage || item is TranscriptItem.FromThread) {
      closeRun()
      // A steered message is part of the turn it went into; that turn's duration is on the message that started it.
      if (startsTurn(item)) {
        closeAside()
        closeTurn()
        turnSeconds = (item as? TranscriptItem.UserMessage)?.seconds
        turn++
        turnHasWork = false
        unnamed = agentOf?.invoke(item)
        val handover = (item as? TranscriptItem.UserMessage)?.handover
        if (agentOf != null && showsSwitch(handover, onItsWay = turnRunning && turn == lastTurn)) blocks += ChatBlock.Switched(item.key, handover!!)
      }
      // The same turn goes on after the message that was steered into it.
    }
    // It starts a turn, and the line of the answers, of the wait or of the review above says what it is about.
    if (item is TranscriptItem.FromThread && item.j3) continue
    val isStep = item is TranscriptItem.Thought || item is TranscriptItem.Plan || item is TranscriptItem.ToolCall || item is TranscriptItem.Permission
    when {
      isStep -> {
        // A notice of an end does not split the work: it leaves the words that it stood between, and stands after the work.
        for (earlier in said) if (earlier is TranscriptItem.CommandEnded) endedInWork += earlier else run += earlier
        said.clear()
        run += item
      }
      // The notice of an end keeps its place among the words of the agent, for as long as no step follows it.
      (item is TranscriptItem.AgentMessage || item is TranscriptItem.CommandEnded) && run.isNotEmpty() -> said += item
      else -> {
        closeRun()
        if (item is TranscriptItem.AgentMessage || item is TranscriptItem.Question) unnamed?.let {
          blocks += ChatBlock.TurnHead(turn, it)
          unnamed = null
        }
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
    // Work of an earlier part of the turn does not run: an own turn that has only words so far has no work yet.
    val ofPart = last >= 0 && (blocks[last] as ChatBlock.Activity).steps.firstNotNullOfOrNull { partOf(it) }.let { it == null || it == part }
    if (ofPart && (last + 1 until blocks.size).all { (blocks[it] as? ChatBlock.Single)?.item.let { item -> item is TranscriptItem.AgentMessage || (item != null && standsAside(item)) } }) {
      blocks[last] = (blocks[last] as ChatBlock.Activity).copy(running = true)
    }
  }
  return blocks
}

/** How many calls the way up from a step to the call that started its subagent can have. */
private const val LAUNCHER_DEPTH = 8

/**
 * [items] with each late step of a background subagent under the row of that subagent. The store keeps the order
 * of arrival: a step of a subagent that runs for hours comes after the answer of its turn, in a later turn, in a
 * turn of the agent's own, or with no turn. Such a step is work of the turn that started its subagent.
 *
 * The launchers are the calls that started a background subagent: the tool keys of the background items of the
 * kind subagent. A step of a launcher is a tool call whose way up by its parent reaches the launcher in at most
 * [LAUNCHER_DEPTH] calls, and a request of such a call. The steps that stand directly after the row of their
 * launcher are in their place. A step is late when another item stands between: a message of the agent or of the
 * user, a row of another turn or of another part, a call that is no step of that launcher. A late step is put after
 * the row of its launcher and after the steps that are in their place there, in the order of the transcript. No
 * other item moves. With no late step the answer is [items] itself.
 */
fun underTheirRows(items: List<TranscriptItem>): List<TranscriptItem> {
  val launchers = HashSet<String>()
  for (item in items) {
    if (item is TranscriptItem.Background && j3.threads.backgroundKind(item.kind) == j3.threads.BackgroundKind.SUBAGENT) launchers += item.toolKey
  }
  if (launchers.isEmpty()) return items
  val parents = HashMap<String, String?>()
  for (item in items) if (item is TranscriptItem.ToolCall) parents[item.key] = item.parent
  // The launcher of the call [key]; null for a call that is no step of a launcher, and for a launcher itself.
  fun launcherOf(key: String): String? {
    var at = parents[key]
    repeat(LAUNCHER_DEPTH) {
      val up = at ?: return null
      if (up in launchers) return up
      at = parents[up]
    }
    return null
  }
  // Per launcher whose row was read: the index of the last item that is its row or a step in its place.
  val last = HashMap<String, Int>()
  // The launcher whose row and steps were the last items read; null after each other item.
  var open: String? = null
  val late = LinkedHashMap<String, MutableList<TranscriptItem>>()
  val moved = BooleanArray(items.size)
  for ((index, item) in items.withIndex()) {
    // The item of background work is drawn in no place: it stands between no two rows.
    if (item is TranscriptItem.Background) continue
    if (item is TranscriptItem.ToolCall && item.key in launchers) {
      open = item.key
      last[item.key] = index
      continue
    }
    val launcher = when (item) {
      is TranscriptItem.ToolCall -> launcherOf(item.key)
      is TranscriptItem.Permission -> if (item.toolCallKey in launchers) null else launcherOf(item.toolCallKey)
      else -> null
    }
    when {
      launcher == null -> open = null
      launcher == open -> last[launcher] = index
      // A launcher whose row is not above, as after a cut, has no place for its steps.
      launcher in last -> {
        late.getOrPut(launcher) { ArrayList() } += item
        moved[index] = true
      }
      else -> open = null
    }
  }
  if (late.isEmpty()) return items
  val after = HashMap<Int, String>()
  for (launcher in late.keys) after[last.getValue(launcher)] = launcher
  val out = ArrayList<TranscriptItem>(items.size)
  for ((index, item) in items.withIndex()) {
    if (moved[index]) continue
    out += item
    after[index]?.let { out += late.getValue(it) }
  }
  return out
}

private val TURN_ROW = Regex("^t\\d+-")

/**
 * The part of its turn that [item] belongs to. It is 0 for a row of the turn of a prompt. Else it is the number of
 * the own turn ([j3.threads.ownPart]). A request has the part of its tool call. Null for an item with no key of a
 * row of a turn.
 */
private fun partOf(item: TranscriptItem): Int? {
  val key = if (item is TranscriptItem.Permission) item.toolCallKey else item.key
  return if (TURN_ROW.containsMatchIn(key)) j3.threads.ownPart(key) ?: 0 else null
}

/**
 * Whether [item] was written into this thread by what another thread did, at whatever moment that was: the offer of
 * an answer, the line that a piece of this thread was sent on, and what j3's messaging tools say.
 */
fun fromAnotherThread(item: TranscriptItem): Boolean = item is TranscriptItem.AnswerOffer || (item is TranscriptItem.Notice && item.link != null && item.key.startsWith("sent-")) ||
  // What j3's messaging tools say while a turn runs: the sender's card, a start card, a pause, a refusal. They stand after the turn's work.
  item is TranscriptItem.TalkAsk || item is TranscriptItem.TalkStart || item is TranscriptItem.TalkPaused || (item is TranscriptItem.Notice && item.key.startsWith("talk-")) ||
  // The lines of a stop: written in both threads while the stopped turn still runs.
  item is TranscriptItem.StoppedBy || item is TranscriptItem.StartedStopped

/**
 * Whether [item] is no part of the work of a turn and does not end that work: what another thread wrote
 * ([fromAnotherThread]), the line of a second opinion, and the notice that a background command ended.
 */
fun standsAside(item: TranscriptItem): Boolean = fromAnotherThread(item) || item is TranscriptItem.CommandEnded ||
  item is TranscriptItem.Notice && (item.decision != null || item.decisionReply != null || item.opinion != null)

/**
 * Background work of the thread, as the chat needs it: a command, or a subagent ([kind]). [exit] and [endedAt] are
 * null when they are not known. [outputPath] is text of the agent: it is checked at each read. [sessionId] is the
 * agent session that started it. [toolKey] is the key of the tool call that started it. For a subagent, [command]
 * is its description.
 */
data class BackgroundRow(
  val taskId: String, val command: String, val startedAt: Long, val state: j3.threads.BackgroundState, val exit: Int?, val endedAt: Long?,
  val outputPath: String, val sessionId: String?,
  val kind: j3.threads.BackgroundKind = j3.threads.BackgroundKind.COMMAND, val toolKey: String = "",
  /** The model of a subagent, when the agent named it; null otherwise. */
  val model: String? = null,
  val codex: Boolean = false,
  val answer: String? = null,
  val itemKey: String = "",
)

/** The background work of [items], in order. */
fun backgroundRows(items: List<TranscriptItem>): List<BackgroundRow> = items.filterIsInstance<TranscriptItem.Background>().map {
  BackgroundRow(
    // Masked as Details masks it: Running now's line and its spoken words show no secret.
    it.taskId, j3.threads.wholeCommand(it.command)?.lineSequence()?.first() ?: it.command, it.startedAt, j3.threads.backgroundState(it.state), it.exit, it.endedAt, it.outputPath, it.sessionId,
    j3.threads.backgroundKind(it.kind), it.toolKey, it.model, it.codex, it.answer, if (it.codex) it.key else "",
  )
}

/** The ids of the tasks of [live] that still run: the ones that Running now and the rows show as running. */
fun liveFollowed(live: j3.sessions.LiveWorkState): Set<String> = live.live.mapTo(HashSet()) { it.taskId }

/**
 * The commands of [rows] that run now: in the state running, and among the tasks that the live session follows
 * ([followed]). A running row that no session follows has nothing that can tell its end: it is not shown as running.
 */
fun backgroundRunning(rows: List<BackgroundRow>, followed: Set<String>): List<BackgroundRow> =
  rows.filter { it.state == j3.threads.BackgroundState.RUNNING && it.taskId in followed }

/**
 * The subagent rows by the key of their launch call. Additional children from one Codex call use their own keys.
 * A running row that the live session does not follow is given as gone: nothing can tell its end.
 */
fun subagentsBehind(rows: List<BackgroundRow>, followed: Set<String>): Map<String, BackgroundRow> = buildMap {
  for (row in rows) {
    if (row.kind != j3.threads.BackgroundKind.SUBAGENT) continue
    val key = if (row.codex && row.toolKey in this) row.itemKey else row.toolKey
    val lost = row.state == j3.threads.BackgroundState.RUNNING && row.taskId !in followed
    put(key, if (lost) row.copy(state = j3.threads.BackgroundState.GONE) else row)
  }
}

/**
 * What the card of a subagent says of the background work [row] that its call started: `running in the background`,
 * then `finished · 35m`, `failed · 2m`, `stopped · 1h 5m` or `ended with its session`. The time is how long the
 * subagent ran. It is left out when the end time is not known.
 */
fun backgroundCardState(row: BackgroundRow): String {
  val took = row.endedAt?.let { j3.ui.shortElapsed(((it - row.startedAt) / 1000).coerceAtLeast(0)) }
  return when (row.state) {
    j3.threads.BackgroundState.RUNNING -> "running in the background"
    j3.threads.BackgroundState.FINISHED -> listOfNotNull("finished", took).joinToString(" · ")
    j3.threads.BackgroundState.FAILED -> listOfNotNull("failed", took).joinToString(" · ")
    j3.threads.BackgroundState.STOPPED -> listOfNotNull("stopped", took).joinToString(" · ")
    j3.threads.BackgroundState.GONE -> "ended with its session"
  }
}

/** The steps of a plan as the card of a step list draws them: numbered, the first line of each. */
fun planStepsMarkdown(steps: List<j3.agents.PlanEntry>): String =
  steps.mapIndexed { index, step -> "${index + 1}. ${step.text.trim().lineSequence().firstOrNull().orEmpty().ifEmpty { "(nothing)" }}" }.joinToString("\n")
