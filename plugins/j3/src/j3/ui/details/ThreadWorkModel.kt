package j3.ui.details

import j3.actions.EvidenceRow
import j3.actions.EvidenceState
import j3.agents.PlanEntry
import j3.review.ReviewFit
import j3.sessions.LiveEntry
import j3.sessions.LiveKind
import j3.sessions.LiveState
import j3.sessions.LiveWorkState
import j3.sessions.QueueHold
import j3.sessions.QueueView
import j3.sessions.QueuedMessage
import j3.threads.BackgroundKind
import j3.threads.BackgroundState
import j3.threads.CallEnd
import j3.threads.J3Thread
import j3.threads.RunRecord
import j3.threads.SUBAGENT_TOOLS
import j3.threads.ThreadState
import j3.threads.ThreadWork
import j3.threads.TranscriptItem
import j3.threads.TurnOutcome
import j3.threads.WaitingMessage
import j3.threads.WorkBackground
import j3.threads.WorkCheck
import j3.threads.WorkFiles
import j3.threads.WorkMessage
import j3.threads.WorkRead
import j3.threads.WorkReview
import j3.threads.WorkReviewer
import j3.threads.WorkStep
import j3.threads.WorkTask
import j3.threads.WorkTasks
import j3.threads.WorkThread
import j3.threads.away
import j3.threads.backgroundKind
import j3.threads.backgroundState
import j3.threads.callEnd
import j3.threads.callRuns
import j3.threads.findingsCount
import j3.threads.plainLine
import j3.threads.subagentTitle
import j3.threads.waitingCalls

/*
 * Plan 2.1: fills [ThreadWork] from what already exists in the transcript, live work, queue, runs and reviews.
 * Pure functions; nothing here reads disk or draws UI.
 */

/** Maximum ended background commands and subagents kept in Details so long threads stay bounded. */
internal const val ENDED_CAP: Int = 20

/** Maximum open tasks from earlier turns kept in Details so long threads stay bounded. */
internal const val EARLIER_TASKS_CAP: Int = 50

/** Shown in Details Card 1 from the 8th turn in a row without the user (spec B). */
internal fun turnsWithoutUserNote(count: Int): String? = if (count >= 8) "$count of 10 turns without you" else null

/** What the right side of the Reviewer row shows (board J3). */
internal data class ReviewerRightAction(
  val label: String,
  val clickable: Boolean,
  val stopIcon: Boolean = false,
  val againIcon: Boolean = false,
  val tip: String? = null,
)

internal fun reviewerRightAction(
  reviewer: WorkReviewer,
  hasChanges: Boolean,
  signIn: Boolean,
  runningAge: String? = null,
): ReviewerRightAction = when (reviewer.state) {
  WorkReview.NONE -> ReviewerRightAction("", clickable = false)
  WorkReview.CHOSEN -> if (hasChanges) ReviewerRightAction("Review now", clickable = true)
                       else ReviewerRightAction("no changes yet", clickable = false)
  WorkReview.RUNS -> ReviewerRightAction("Reviewing", clickable = true, stopIcon = true, tip = runningAge?.let { "Running for $it" })
  WorkReview.ENDED -> {
    val label = when (reviewer.findings) {
      null -> "Show"
      0 -> "no findings"
      1 -> "1 finding"
      else -> "${reviewer.findings} findings"
    }
    ReviewerRightAction(label, clickable = true, againIcon = hasChanges)
  }
  WorkReview.CANNOT -> ReviewerRightAction(if (signIn) "Sign in" else "Choose another", clickable = true, tip = reviewer.reason)
}

/** Keys and toolKeys of background subagents that currently have an unresolved approval waiting under them. */
internal fun waitingBackgroundKeys(items: List<TranscriptItem>, live: Boolean): Set<String> {
  if (!live) return emptySet()
  val asking = HashSet<String>()
  val calls = HashMap<String, TranscriptItem.ToolCall>()
  val backgrounds = ArrayList<TranscriptItem.Background>()
  for (item in items) {
    when (item) {
      is TranscriptItem.Permission -> if (!item.resolved) asking += item.toolCallKey
      is TranscriptItem.ToolCall -> calls[item.key] = item
      is TranscriptItem.Background -> backgrounds += item
      else -> {}
    }
  }
  if (asking.isEmpty()) return emptySet()
  val waiting = waitingCalls(asking) { calls[it]?.parent }
  val out = HashSet<String>()
  for (call in calls.values) if (call.key in waiting && call.toolName in SUBAGENT_TOOLS) out += call.key
  for (bg in backgrounds) {
    if (bg.toolKey in waiting) {
      out += bg.key
      if (bg.toolKey.isNotEmpty()) out += bg.toolKey
    }
  }
  return out
}

internal fun threadWork(
  thread: J3Thread,
  items: List<TranscriptItem>,
  evidence: List<EvidenceRow> = emptyList(),
  live: LiveWorkState? = null,
  runs: List<RunRecord> = emptyList(),
  queued: List<QueuedMessage> = emptyList(),
  waitingFiles: List<WaitingMessage> = emptyList(),
  queueHold: QueueHold? = null,
  takesSteer: Boolean = false,
  files: WorkFiles? = null,
  reviewerFit: ReviewFit? = null,
  reviews: List<J3Thread> = emptyList(),
  /** How many findings the ended review has; null when its answer gave no list. */
  findings: (J3Thread) -> Int? = { null },
  threadTitle: (String) -> String? = { null },
  /** Earlier plans from turns at or before this turn are excluded (per-thread Clear cutoff). */
  clearedBeforeTurn: Int = 0,
): ThreadWork {
  val (background, ended) = workBackgrounds(thread, items, live, runs)
  return ThreadWork(
    step = workStep(thread, items),
    tasks = workTasks(thread, items, clearedBeforeTurn),
    background = background,
    ended = ended,
    waiting = workWaiting(thread, queued, waitingFiles, queueHold, takesSteer),
    checks = workCheck(evidence),
    files = files?.takeIf { it.count > 0 },
    threads = thread.talked.map { t -> WorkThread(t.thread, threadTitle(t.thread) ?: t.title, t.sent, t.received) },
    reviewer = workReviewer(thread, reviewerFit, reviews, findings),
    replySince = replyStartedAt(thread, items),
  )
}

/** Start timestamp of the current reply message, or null when not actively writing or unknown (never substitutes turnStartedAt). */
private fun replyStartedAt(thread: J3Thread, items: List<TranscriptItem>): Long? {
  if (thread.state != ThreadState.WORKING) return null
  val from = items.indexOfLast { j3.ui.chat.startsTurn(it) }
  val turnItems = if (from < 0) items else items.subList(from + 1, items.size)
  val last = turnItems.lastOrNull() as? TranscriptItem.AgentMessage ?: return null
  return last.startedAt
}

/** Merges live session state ([live], [queue], [takesSteer]) into [facts]'s [ThreadWork] without touching other fields. */
internal fun withLiveWork(
  facts: DetailsFacts,
  live: LiveWorkState?,
  queue: QueueView,
  takesSteer: Boolean,
  waitingForUser: Boolean,
): DetailsFacts {
  if (facts.threadId == null) return facts
  val current = facts.work
  val (background, ended) = if (live == null) current.background to current.ended else mergeLiveBackgrounds(current, live)
  fun read(ofThread: Boolean) = if (facts.takesNoMessage) WorkRead.HELD else workRead(queue.hold, waitingForUser, takesSteer, ofThread)
  val fromQueue = queue.messages.map { it.toWorkMessage(read(it.from != null)) }
  val seen = fromQueue.mapTo(HashSet()) { it.id }
  val kept = current.waiting.filter { it.id !in seen }.map { it.copy(read = read(it.from != null)) }
  return facts.copy(
    queueHold = queue.hold,
    work = current.copy(background = background, ended = ended, waiting = fromQueue + kept),
  )
}

private fun workStep(thread: J3Thread, items: List<TranscriptItem>): WorkStep? {
  if (thread.state != ThreadState.WORKING) return null
  val runningCmd = j3.ui.chat.runningCommands(items).firstOrNull()
  if (runningCmd != null) {
    val text = plainLine(j3.ui.chat.commandOf(runningCmd))
    return WorkStep(runningCmd.key, text.ifEmpty { plainLine(runningCmd.title) }, command = true, since = runningCmd.startedAt)
  }
  val from = items.indexOfLast { j3.ui.chat.startsTurn(it) }
  val turnItems = if (from < 0) items else items.subList(from + 1, items.size)
  val answered = HashMap<String, TranscriptItem.Permission>()
  val asking = HashSet<String>()
  val calls = HashMap<String, TranscriptItem.ToolCall>()
  for (item in turnItems) {
    when (item) {
      is TranscriptItem.Permission -> if (item.resolved) answered[item.toolCallKey] = item else asking += item.toolCallKey
      is TranscriptItem.ToolCall -> calls[item.key] = item
      else -> {}
    }
  }
  val waiting = waitingCalls(asking) { calls[it]?.parent }
  val running = turnItems.filterIsInstance<TranscriptItem.ToolCall>().lastOrNull { call ->
    call.toolName !in SUBAGENT_TOOLS && callRuns(call, answered[call.key], asking = call.key in waiting, within = true)
  } ?: return null
  val label = plainLine(running.title).ifEmpty { plainLine(running.toolName.orEmpty()) }
  return WorkStep(running.key, label, command = false, since = running.startedAt)
}

/** The list of the turn of now, and what the lists of earlier turns (after [clearedBeforeTurn]) left open: a task counts as its newest list says. */
private fun workTasks(thread: J3Thread, items: List<TranscriptItem>, clearedBeforeTurn: Int = 0): WorkTasks? {
  val earlier = ArrayList<Pair<Int, List<PlanEntry>>>()
  var latest: List<PlanEntry> = emptyList()
  var latestTurn = 0
  for (item in items) {
    if (j3.ui.chat.startsTurn(item)) {
      if (latest.isNotEmpty() && latestTurn > clearedBeforeTurn) earlier += latestTurn to latest
      latest = emptyList()
      latestTurn = j3.threads.turnNumberOf(item.key) ?: (latestTurn + 1)
    }
    else if (item is TranscriptItem.Plan && item.entries.isNotEmpty()) {
      latest = item.entries
    }
  }
  val live = thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING
  val now = latest.map { entry ->
    val isRunning = live && entry.running && !entry.done
    WorkTask(plainLine(entry.text), done = entry.done, running = isRunning, since = if (isRunning) entry.startedAt else null)
  }
  val seen = now.mapTo(HashSet()) { it.text.trim() }
  // The newest list first, and what it finished too: an older list knows nothing of that.
  val grouped = earlier.asReversed().mapNotNull { (turnNum, list) ->
    val openInTurn = list.filter { entry -> plainLine(entry.text).trim().let { it.isNotEmpty() && seen.add(it) } && !entry.done }
      .map { WorkTask(plainLine(it.text), done = false) }
    if (openInTurn.isEmpty()) null else turnNum to openInTurn
  }
  val allLeftOpen = grouped.asReversed().flatMap { it.second }
  val overflow = (allLeftOpen.size - EARLIER_TASKS_CAP).coerceAtLeast(0)
  // Keep the NEWEST 50 open tasks, never the oldest 50.
  val leftOpen = if (overflow > 0) allLeftOpen.takeLast(EARLIER_TASKS_CAP) else allLeftOpen
  return WorkTasks(now, leftOpen, leftOpenOverflow = overflow)
    .takeIf { now.isNotEmpty() || leftOpen.isNotEmpty() }
}

/** Actual transcript turn number of the newest earlier turn that has a plan list (used as the Clear cutoff). */
internal fun maxEarlierTaskTurn(items: List<TranscriptItem>): Int {
  var latestHasPlan = false
  var latestTurn = 0
  var maxEarlier = 0
  for (item in items) {
    if (j3.ui.chat.startsTurn(item)) {
      if (latestHasPlan && latestTurn > maxEarlier) maxEarlier = latestTurn
      latestHasPlan = false
      latestTurn = j3.threads.turnNumberOf(item.key) ?: (latestTurn + 1)
    }
    else if (item is TranscriptItem.Plan && item.entries.isNotEmpty()) {
      latestHasPlan = true
    }
  }
  return maxEarlier
}

private fun LiveEntry.toWorkBackground(): WorkBackground {
  val kind = if (kind == LiveKind.COMMAND) BackgroundKind.COMMAND else BackgroundKind.SUBAGENT
  val mapped = when (state) {
    LiveState.RUNNING, LiveState.STOPPING -> BackgroundState.RUNNING
    LiveState.FAILED -> BackgroundState.FAILED
    LiveState.STOPPED -> BackgroundState.STOPPED
    LiveState.GONE -> BackgroundState.GONE
    LiveState.ENDED -> BackgroundState.FINISHED
  }
  return WorkBackground(
    key = key,
    kind = kind,
    label = plainLine(label),
    command = command.takeIf { kind == BackgroundKind.COMMAND && it.isNotBlank() },
    startedAt = startedAt,
    state = mapped,
    endedAt = if (mapped == BackgroundState.RUNNING) null else endedAt,
    exitCode = exit,
    run = null,
  )
}

private fun RunRecord.toWorkBackground(): WorkBackground {
  val state = when {
    endedAt == null -> BackgroundState.RUNNING
    exitCode == null -> BackgroundState.GONE
    exitCode == 0 -> BackgroundState.FINISHED
    else -> BackgroundState.FAILED
  }
  return WorkBackground(
    key = "run:$id",
    kind = BackgroundKind.COMMAND,
    label = plainLine(title).ifEmpty { plainLine(command) },
    command = command,
    startedAt = startedAt,
    state = state,
    endedAt = endedAt,
    exitCode = exitCode,
    run = id,
  )
}

private fun workBackgrounds(
  thread: J3Thread,
  items: List<TranscriptItem>,
  live: LiveWorkState?,
  runs: List<RunRecord>,
): Pair<List<WorkBackground>, List<WorkBackground>> {
  val all = ArrayList<WorkBackground>()
  val coveredKeys = HashSet<String>()
  val coveredTools = HashSet<String>()
  if (live != null) {
    for (entry in live.entries) {
      all += entry.toWorkBackground()
      coveredKeys += entry.key
      if (entry.toolKey.isNotEmpty()) coveredTools += entry.toolKey
    }
  }
  for (record in runs) {
    val item = record.toWorkBackground()
    if (coveredKeys.add(item.key)) all += item
  }
  val answered = HashMap<String, TranscriptItem.Permission>()
  val asking = HashSet<String>()
  val calls = HashMap<String, TranscriptItem.ToolCall>()
  val bgTools = HashSet<String>()
  for (item in items) {
    when (item) {
      is TranscriptItem.Permission -> if (item.resolved) answered[item.toolCallKey] = item else asking += item.toolCallKey
      is TranscriptItem.ToolCall -> calls[item.key] = item
      is TranscriptItem.Background -> if (item.toolKey.isNotEmpty()) bgTools += item.toolKey
      else -> {}
    }
  }
  val waiting = waitingCalls(asking) { calls[it]?.parent }
  val liveTurn = thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING
  val turns = j3.ui.chat.turnOf(items)
  var turn = 0
  for (item in items) {
    if (j3.ui.chat.startsTurn(item)) turn++
    when (item) {
      is TranscriptItem.Background -> {
        // Codex starts several children in one call: only their own keys tell them apart.
        if (item.key in coveredKeys || (!item.codex && item.toolKey.isNotEmpty() && item.toolKey in coveredTools)) continue
        val kind = backgroundKind(item.kind)
        val state = backgroundState(item.state)
        all += WorkBackground(
          key = item.key,
          kind = kind,
          label = plainLine(item.command),
          command = item.command.takeIf { kind == BackgroundKind.COMMAND && it.isNotBlank() },
          startedAt = item.startedAt,
          state = state,
          endedAt = item.endedAt,
          exitCode = item.exit,
        )
        coveredKeys += item.key
        if (item.toolKey.isNotEmpty()) coveredTools += item.toolKey
      }
      is TranscriptItem.ToolCall -> {
        if (item.toolName !in SUBAGENT_TOOLS) continue
        if (item.key in coveredKeys || item.key in coveredTools || item.key in bgTools) continue
        val end = callEnd(item, answered[item.key])
        val runsNow = callRuns(item, answered[item.key], asking = item.key in waiting, within = liveTurn && turn == turns)
        val state = when {
          runsNow -> BackgroundState.RUNNING
          end == CallEnd.FAILED -> BackgroundState.FAILED
          end == CallEnd.OPEN || end == CallEnd.INTERRUPTED || end == CallEnd.REJECTED -> BackgroundState.STOPPED
          else -> BackgroundState.FINISHED
        }
        all += WorkBackground(
          key = item.key,
          kind = BackgroundKind.SUBAGENT,
          label = plainLine(item.title).ifEmpty { subagentTitle(item.subject) ?: "Subagent" },
          startedAt = item.startedAt,
          state = state,
        )
        coveredKeys += item.key
      }
      else -> {}
    }
  }
  return partitionBackgrounds(all)
}

private fun mergeLiveBackgrounds(current: ThreadWork, live: LiveWorkState): Pair<List<WorkBackground>, List<WorkBackground>> {
  val all = ArrayList<WorkBackground>()
  val coveredKeys = HashSet<String>()
  val coveredTools = HashSet<String>()
  for (entry in live.entries) {
    all += entry.toWorkBackground()
    coveredKeys += entry.key
    if (entry.toolKey.isNotEmpty()) coveredTools += entry.toolKey
  }
  for (existing in current.background + current.ended) {
    if (existing.key !in coveredKeys && existing.key !in coveredTools) {
      all += existing
      coveredKeys += existing.key
    }
  }
  return partitionBackgrounds(all)
}

private fun partitionBackgrounds(all: List<WorkBackground>): Pair<List<WorkBackground>, List<WorkBackground>> {
  val running = all.filter { it.state == BackgroundState.RUNNING }
  val ended = all.filter { it.state != BackgroundState.RUNNING }
    .sortedByDescending { it.endedAt ?: it.startedAt ?: 0L }
    .take(ENDED_CAP)
  return running to ended
}

/** When the agent reads a message. One [ofThread] goes into the running turn by itself; the user's own goes when the turn ends, or when they press Send now. */
private fun workRead(hold: QueueHold?, waitingForUser: Boolean, takesSteer: Boolean, ofThread: Boolean): WorkRead = when {
  hold == QueueHold.STOPPED || hold == QueueHold.FAILED || hold == QueueHold.WAITS -> WorkRead.HELD
  waitingForUser || hold == QueueHold.AFTER_ANSWER -> WorkRead.AFTER_ANSWER
  ofThread && takesSteer && hold != QueueHold.AGENT_TAKES_NONE -> WorkRead.AFTER_STEP
  else -> WorkRead.AFTER_TURN
}

private fun QueuedMessage.toWorkMessage(read: WorkRead): WorkMessage = WorkMessage(
  id = id,
  from = from?.title,
  fromAgent = from?.agent,
  firstLine = plainLine((typed ?: text).lineSequence().firstOrNull().orEmpty()),
  since = queuedAt,
  read = read,
)

private fun workWaiting(
  thread: J3Thread,
  queued: List<QueuedMessage>,
  waitingFiles: List<WaitingMessage>,
  queueHold: QueueHold?,
  takesSteer: Boolean,
): List<WorkMessage> {
  // In the terminal no message goes to the agent, and none after a return that failed (#30).
  fun read(ofThread: Boolean) = if (thread.away) WorkRead.HELD else workRead(queueHold, waitingForUser = thread.state == ThreadState.WAITING, takesSteer = takesSteer, ofThread)
  val out = ArrayList<WorkMessage>(queued.size + waitingFiles.size)
  val seen = HashSet<String>()
  for (msg in queued) {
    if (seen.add(msg.id)) out += msg.toWorkMessage(read(msg.from != null))
  }
  for (msg in waitingFiles) {
    if (seen.add(msg.id)) {
      out += WorkMessage(
        id = msg.id,
        from = msg.fromTitle,
        fromAgent = msg.fromAgent,
        firstLine = plainLine(msg.text.lineSequence().firstOrNull().orEmpty()),
        since = msg.queuedAt,
        read = read(true),
      )
    }
  }
  return out
}

/** The newest check that ended. One that was stopped says nothing; of two in one turn the one that failed counts. */
private fun workCheck(evidence: List<EvidenceRow>): WorkCheck? {
  val newest = evidence.filter { it.evidence?.state == EvidenceState.ENDED || it.evidence?.state == EvidenceState.FAILED }
    .maxWithOrNull(compareBy({ it.turn }, { it.evidence?.state == EvidenceState.FAILED })) ?: return null
  val ev = newest.evidence ?: return null
  return WorkCheck(name = newest.kind.label, passed = ev.state == EvidenceState.ENDED, exitCode = ev.exit, at = newest.endedAt, key = newest.toolKey)
}

/** The number of findings in the last answer of a review with the conversation [items]; null when it gave no list. */
internal fun reviewFindings(items: List<TranscriptItem>): Int? = j3.talk.lastAnswer(items, running = false)?.let { findingsCount(it) }

private fun workReviewer(
  thread: J3Thread,
  fit: ReviewFit?,
  reviews: List<J3Thread>,
  findings: (J3Thread) -> Int?,
): WorkReviewer? {
  if (thread.isReview) return null
  val pick = thread.reviewer ?: return WorkReviewer(WorkReview.NONE)
  val matching = reviews.filter { it.reviewOf?.threadId == thread.id && it.agentId == pick.agent.id }
  val running = matching.firstOrNull {
    it.state != ThreadState.SETTLED && (it.state == ThreadState.WORKING || it.state == ThreadState.WAITING)
  }
  if (running != null) return WorkReviewer(WorkReview.RUNS, agentId = pick.agent.id, since = running.turnStartedAt ?: running.createdAt)
  // After the one that runs: that can still be opened and stopped.
  if (fit is ReviewFit.No) return WorkReviewer(WorkReview.CANNOT, agentId = pick.agent.id, reason = fit.words)
  val ended = matching.filter { it.outcome == TurnOutcome.DONE }.maxByOrNull { it.lastEndAt ?: it.updatedAt }
  if (ended != null) {
    return WorkReviewer(WorkReview.ENDED, agentId = pick.agent.id, since = ended.lastEndAt ?: ended.updatedAt, findings = findings(ended))
  }
  return WorkReviewer(WorkReview.CHOSEN, agentId = pick.agent.id)
}
