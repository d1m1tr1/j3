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
  reviewTranscript: (String) -> List<TranscriptItem> = { emptyList() },
  threadTitle: (String) -> String? = { null },
): ThreadWork {
  val (background, ended) = workBackgrounds(thread, items, live, runs)
  return ThreadWork(
    step = workStep(thread, items),
    tasks = workTasks(thread, items),
    background = background,
    ended = ended,
    waiting = workWaiting(thread, queued, waitingFiles, queueHold, takesSteer),
    checks = workCheck(evidence),
    files = files?.takeIf { it.count > 0 },
    threads = thread.talked.map { t -> WorkThread(t.thread, threadTitle(t.thread) ?: t.title, t.sent, t.received) },
    reviewer = workReviewer(thread, reviewerFit, reviews, reviewTranscript),
  )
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
  val read = workRead(queue.hold, waitingForUser, takesSteer)
  val fromQueue = queue.messages.map { it.toWorkMessage(read) }
  val seen = fromQueue.mapTo(HashSet()) { it.id }
  val kept = current.waiting.filter { it.id !in seen }.map { it.copy(read = read) }
  return facts.copy(work = current.copy(background = background, ended = ended, waiting = fromQueue + kept))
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

private fun workTasks(thread: J3Thread, items: List<TranscriptItem>): WorkTasks? {
  val plansPerTurn = ArrayList<List<PlanEntry>>()
  var latestInTurn: List<PlanEntry>? = null
  for (item in items) {
    if (j3.ui.chat.startsTurn(item)) {
      latestInTurn?.let { plansPerTurn += it }
      latestInTurn = null
    }
    else if (item is TranscriptItem.Plan && item.entries.isNotEmpty()) {
      latestInTurn = item.entries
    }
  }
  latestInTurn?.let { plansPerTurn += it }
  if (plansPerTurn.isEmpty()) return null
  val live = thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING
  val latest = plansPerTurn.last()
  val activeIndex = latest.indexOfFirst { !it.done }
  val now = latest.mapIndexed { index, entry ->
    WorkTask(plainLine(entry.text), done = entry.done, running = live && index == activeIndex)
  }
  val seen = now.mapTo(HashSet()) { it.text.trim() }
  val leftOpen = ArrayList<WorkTask>()
  for (earlier in plansPerTurn.dropLast(1)) {
    for (entry in earlier) {
      if (entry.done) continue
      val text = plainLine(entry.text)
      if (text.isNotEmpty() && seen.add(text.trim())) {
        leftOpen += WorkTask(text, done = false, running = false)
      }
    }
  }
  return WorkTasks(now, leftOpen)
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
        if (item.key in coveredKeys || (item.toolKey.isNotEmpty() && item.toolKey in coveredTools)) continue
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
  val ended = all.filter { it.state != BackgroundState.RUNNING }.sortedByDescending { it.endedAt ?: it.startedAt ?: 0L }
  return running to ended
}

private fun workRead(hold: QueueHold?, waitingForUser: Boolean, takesSteer: Boolean): WorkRead = when {
  hold == QueueHold.STOPPED || hold == QueueHold.FAILED || hold == QueueHold.WAITS -> WorkRead.HELD
  waitingForUser -> WorkRead.AFTER_ANSWER
  takesSteer && hold != QueueHold.AGENT_TAKES_NONE -> WorkRead.AFTER_STEP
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
  val read = workRead(queueHold, waitingForUser = thread.state == ThreadState.WAITING, takesSteer = takesSteer)
  val out = ArrayList<WorkMessage>(queued.size + waitingFiles.size)
  val seen = HashSet<String>()
  for (msg in queued) {
    if (seen.add(msg.id)) out += msg.toWorkMessage(read)
  }
  for (msg in waitingFiles) {
    if (seen.add(msg.id)) {
      out += WorkMessage(
        id = msg.id,
        from = msg.fromTitle,
        fromAgent = msg.fromAgent,
        firstLine = plainLine(msg.text.lineSequence().firstOrNull().orEmpty()),
        since = msg.queuedAt,
        read = read,
      )
    }
  }
  return out
}

private fun workCheck(evidence: List<EvidenceRow>): WorkCheck? {
  val newest = evidence.filter { it.evidence != null && it.evidence.state != EvidenceState.RUNNING }.maxByOrNull { it.turn }
    ?: return null
  val ev = newest.evidence!!
  return WorkCheck(name = newest.kind.label, passed = ev.state == EvidenceState.ENDED, exitCode = ev.exit, at = null)
}

private fun workReviewer(
  thread: J3Thread,
  fit: ReviewFit?,
  reviews: List<J3Thread>,
  reviewTranscript: (String) -> List<TranscriptItem>,
): WorkReviewer? {
  if (thread.isReview) return null
  val pick = thread.reviewer ?: return WorkReviewer(WorkReview.NONE)
  if (fit is ReviewFit.No) return WorkReviewer(WorkReview.CANNOT, agentId = pick.agent.id, reason = fit.words)
  val matching = reviews.filter { it.reviewOf?.threadId == thread.id && it.agentId == pick.agent.id }
  val running = matching.firstOrNull {
    it.state != ThreadState.SETTLED && (it.state == ThreadState.WORKING || it.state == ThreadState.WAITING)
  }
  if (running != null) return WorkReviewer(WorkReview.RUNS, agentId = pick.agent.id, since = running.turnStartedAt ?: running.createdAt)
  val ended = matching.filter { it.outcome == TurnOutcome.DONE }.maxByOrNull { it.lastEndAt ?: it.updatedAt }
  if (ended != null) {
    val count = j3.talk.lastAnswer(reviewTranscript(ended.id), running = false)?.let { findingsCount(it) }
    return WorkReviewer(WorkReview.ENDED, agentId = pick.agent.id, since = ended.lastEndAt ?: ended.updatedAt, findings = count)
  }
  return WorkReviewer(WorkReview.CHOSEN, agentId = pick.agent.id)
}
