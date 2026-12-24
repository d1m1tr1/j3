package j3.review

import j3.agents.AgentDefinition
import j3.changes.ChangesReader
import j3.checkpoints.Checkpoints
import j3.checkpoints.SnapshotText
import j3.permissions.PermissionMode
import j3.sessions.ThreadSession
import j3.sessions.handoffMask
import j3.threads.DurableKind
import j3.threads.DurableMessage
import j3.threads.DurableState
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.TurnOutcome
import j3.threads.scheduleDurableMessage
import j3.threads.visibleItems
import j3.ui.right.ChangeScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private val LOG = com.intellij.openapi.diagnostic.Logger.getInstance(SecondOpinions::class.java)

/** What a review would look at: [files] of them, against [base], in the words [words]; or the [problem] that nothing can be told. */
class OpinionChanges(val files: Int, val base: String?, val words: String, val problem: String? = null)

/** How the id of a message with a result begins. */
internal const val RESULT_ID = "review-"

/** What an agent asked for: checked words of a call of `ask_reviewer`. */
data class OpinionAsk(val scope: ChangeScope, val focus: String?, val requestId: String?)

/** What the agent is told at once. */
sealed interface OpinionAnswer {
  /** The review [review] runs. Its result comes later, as a message of j3. */
  data class Asked(val review: String, val reviewer: String, val files: Int) : OpinionAnswer

  /** Nothing was started. [review]: the one that is open already. */
  data class Not(val why: String, val review: String? = null) : OpinionAnswer

  data class Wrong(val why: String) : OpinionAnswer
}

/**
 * The second opinions that agents ask for (#92): the start of the review by the reviewer that the user picked, its end, and the way of the result
 * back into the thread that asked. The review is a thread as every review (#93), and is kept to reading by the same rules. The result goes back
 * as a durable message; how that reaches the agent is none of this. [session] makes the session of a thread; [fit] reads files.
 */
class SecondOpinions(
  private val store: ThreadStore,
  private val scope: CoroutineScope,
  private val session: (threadId: String) -> ThreadSession?,
  private val fit: (J3Thread) -> ReviewFit?,
  private val known: (AgentDefinition) -> Set<PermissionMode>?,
  private val secrets: (threadId: String) -> Collection<String>,
  private val changes: (J3Thread, ChangeScope) -> OpinionChanges = { thread, of -> opinionChanges(thread, of) },
  private val clock: () -> Long = System::currentTimeMillis,
) {
  /** After the last work in the background has ended, an agent begins a turn of its own with what came of it. So long is waited for one. */
  internal var ownTurnMs = 3_000L

  /** How long a review whose reply has ended waits for its work in the background. */
  internal var liveWaitMs = 10 * 60_000L

  /** How long the end of a review waits for the last look at the folder. */
  internal var lookWaitMs = 30_000L

  private val followed: MutableSet<String> = ConcurrentHashMap.newKeySet()

  /**
   * The agent of the thread [threadId] asks for its reviewer. [valid] says whether the call still counts: its turn runs, nobody pressed Stop.
   * It is asked again right before the review is made, and so is everything that the user can change meanwhile.
   */
  fun ask(threadId: String, ask: OpinionAsk, valid: () -> Boolean): OpinionAnswer =
    // One after the other: a repeated call finds what the first one wrote, and the count of the hour is that of this moment.
    synchronized(asking.computeIfAbsent(threadId) { Any() }) { askNow(threadId, ask, valid) }

  private val asking = ConcurrentHashMap<String, Any>()

  private fun askNow(threadId: String, ask: OpinionAsk, valid: () -> Boolean): OpinionAnswer {
    val thread = store.get(threadId) ?: return GONE
    if (thread.isReview) return OpinionAnswer.Not(j3.talk.REFUSED_IN_REVIEW)
    val mask = handoffMask(secrets(threadId))
    // It is kept with the thread and goes to another agent: masked for both.
    val request = OpinionRequest(ask.requestId, ask.scope.name, ask.focus?.let(mask))
    val lines = store.transcript(threadId).mapNotNull { (it as? TranscriptItem.Notice)?.opinion }
    if (ask.requestId != null) lines.firstOrNull { line -> line.requests.any { it.id == ask.requestId } }?.let { first ->
      return if (request in first.requests) answerOf(first) else OpinionAnswer.Wrong("This request_id was used for another request. Use a new one.")
    }
    fun check(now: J3Thread) = reviewerAskCheck(now, fit(now), openReview(store.list(), threadId))
    val ready = when (val check = check(thread)) {
      AskReviewerCheck.InReview -> return OpinionAnswer.Not(j3.talk.REFUSED_IN_REVIEW)
      AskReviewerCheck.NoReviewer -> return notAsked(threadId, request, null, valid)
      is AskReviewerCheck.Cannot -> return notAsked(threadId, request, check.words, valid)
      is AskReviewerCheck.AlreadyOpen -> return isOpen(check.threadId)
      is AskReviewerCheck.Ready -> check
    }
    if (lines.count { it.review != null && it.at > clock() - HOUR_MS } >= OPINIONS_AN_HOUR) return OpinionAnswer.Not("This thread has asked for $OPINIONS_AN_HOUR reviews in the last hour. Go on without one.")
    val changed = changes(thread, ask.scope)
    changed.problem?.let { return OpinionAnswer.Not(it) }
    if (changed.files <= 0) return OpinionAnswer.Not("There is nothing to review: no file is changed in this scope.")
    val key = "opinion-${UUID.randomUUID()}"
    val source = visibleItems(store.transcript(threadId)).lastOrNull { j3.ui.chat.startsTurn(it) }?.key
    val opinion = SecondOpinion(OpinionState.RUNS, clock(), request, ready.agent.name, files = changed.files)
    var sees: AskReviewerCheck? = null
    val started = startReview(
      store, ReviewAsk(threadId, thread.title, ask.scope, changed.base, changed.files, thread.workDir), ready.agent, changed.words, thread.baseCommit, secrets(threadId), known(ready.agent),
      asked = AskedOpinion(key, source),
      // The reviewer as it is now. Another one that was picked meanwhile counts for the next request.
      still = { valid() && store.get(threadId)?.takeIf { it.workDir == thread.workDir }?.let(::check).also { sees = it } == ready },
      // The pick itself once more, in one step with the making: a pick is a write of the store too.
      same = { now -> now?.reviewer == thread.reviewer },
    ) { made, prompt ->
      store.append(threadId, TranscriptItem.Notice(key, opinionText(opinion), isError = false, opinion = opinion.copy(review = made)))
      store.flush(threadId)
      follow(made)
      send(made, prompt + opinionPrompt(request.focus))
    }
    if (started == null) return if (!valid()) GONE else when (val now = sees) {
      AskReviewerCheck.NoReviewer -> notAsked(threadId, request, null, valid)
      is AskReviewerCheck.Cannot -> notAsked(threadId, request, now.words, valid)
      is AskReviewerCheck.AlreadyOpen -> isOpen(now.threadId)
      else -> OpinionAnswer.Not("The reviewer of this thread was changed just now. Ask again.")
    }
    return if (started.made) OpinionAnswer.Asked(started.threadId, ready.agent.name, changed.files) else isOpen(started.threadId)
  }

  /** The first message of a review is j3's own: when it does not go it is in no box and no queue, and the review has ended with the reason. */
  private fun send(review: String, prompt: String) {
    fun notStarted(why: String) {
      ofReview(review) { it.copy(notStarted = why) }
    }
    val taken = try { session(review)?.submit(j3.agents.Message(prompt), onDropped = { notStarted("") }, onNotStarted = ::notStarted) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { LOG.warn("j3 review: a review did not start: ${e.javaClass.simpleName}"); null }
    if (taken == null) notStarted("")
  }

  /** What stands in [threadId] when nobody was asked: one line for a reason in a turn, whatever number of times the agent asks. */
  private fun notAsked(threadId: String, request: OpinionRequest, words: String?, valid: () -> Boolean): OpinionAnswer {
    if (!valid()) return GONE
    val turn = visibleItems(store.transcript(threadId)).lastOrNull { j3.ui.chat.startsTurn(it) }?.key
    val key = "opinion-none-$turn-${words.orEmpty().hashCode().toUInt()}"
    val before = (store.transcript(threadId).firstOrNull { it.key == key } as? TranscriptItem.Notice)?.opinion?.requests.orEmpty()
    val opinion = SecondOpinion(OpinionState.NOT_ASKED, clock(), request, why = words, earlier = before)
    store.append(threadId, TranscriptItem.Notice(key, opinionText(opinion), isError = false, opinion = opinion))
    return answerOf(opinion)
  }

  private fun answerOf(opinion: SecondOpinion): OpinionAnswer =
    if (opinion.review != null) OpinionAnswer.Asked(opinion.review, opinion.reviewer, opinion.files)
    else OpinionAnswer.Not(opinion.why?.let { "$it j3 asks no other agent." } ?: "The user has set no reviewer for this thread. They can pick one in Details.")

  private fun isOpen(review: String): OpinionAnswer {
    val runs = store.get(review)?.let { it.state == ThreadState.WORKING || it.state == ThreadState.WAITING || it.asked?.ended == false } == true
    return OpinionAnswer.Not("A review of this thread is open already. It ${if (runs) "still runs" else "has ended, and is open until the user settles it or its result is with you"}. No other one was started.", review)
  }

  /** The reviewer of [review] reports [findings], in place of what it reported before. Null when it cannot: no agent asked for this review, or its turn is over. */
  fun report(review: String, findings: List<Finding>): Int? {
    var taken = false
    // In the turn of j3's own message only: what the user asks for in the review afterwards is theirs.
    if (laterTurn(store.transcript(review))) return null
    ofReview(review, { it.turnStartedAt != null && it.asked?.ended == false }) { taken = true; it.copy(findings = findings) }
    return if (taken) findings.size else null
  }

  private fun ofReview(review: String, only: (J3Thread) -> Boolean = { true }, change: (AskedOpinion) -> AskedOpinion) {
    try { store.note(review) { now -> if (now.asked == null || !only(now)) now else now.copy(asked = change(now.asked)) } }
    catch (_: IllegalStateException) { }
  }

  /** What was under way when j3 was closed: each review that no result came of yet ends now, and one whose result was given is settled. */
  fun resume() {
    for (thread in store.list()) if (thread.asked != null && thread.state != ThreadState.SETTLED && thread.archivedAt == null) follow(thread.id, restarted = true)
  }

  private fun follow(review: String, restarted: Boolean = false) {
    if (!followed.add(review)) return
    scope.launch(Dispatchers.IO) {
      try {
        val thread = store.get(review) ?: return@launch
        if (thread.asked?.ended == false) {
          // After a restart only a review whose whole end was seen before is done: work in the background and the last look are lost.
          val whole = !restarted || (thread.lookDue == null && thread.liveWork == 0)
          // Its session says what j3 could not look at while it was closed.
          if (restarted) session(review)?.awaitSnapshots()
          if (!(restarted || awaitEnd(review)) || !finish(review, whole)) return@launch letGo(review)
        }
        settleWhenGiven(review)
      }
      catch (e: CancellationException) { throw e }
      catch (e: Exception) { LOG.warn("j3 review: a second opinion was not followed to its end", e) }
      finally { followed -= review }
    }
  }

  /** The line of the asking thread for [review] while its request stands; null when a rewind took it away, and when the user settled the thread since, also if it is open again. */
  private fun lineOf(review: J3Thread): TranscriptItem.Notice? = review.reviewOf?.threadId?.let(store::get)?.let { standing(it, review.asked?.key) }

  private fun standing(asker: J3Thread, key: String?): TranscriptItem.Notice? {
    val line = visibleItems(store.transcript(asker.id)).firstOrNull { it.key == key } as? TranscriptItem.Notice ?: return null
    // To settle ends what the agent asked for until then, as its questions and its waits.
    return line.takeIf { asker.state != ThreadState.SETTLED && asker.archivedAt == null && asker.questionsEndedAt.let { it == null || it < (line.opinion?.at ?: 0) } }
  }

  /** The first message of the review, which is j3's own, as it is now. */
  private fun ownMessage(review: String): TranscriptItem.UserMessage? = store.transcript(review).firstOrNull { it is TranscriptItem.UserMessage } as? TranscriptItem.UserMessage

  /**
   * Waits until the review has said all that it says to j3's own message: its turn is over, and so are the work that the turn left running, a turn
   * that the agent began with it, and the last look at the folder. A later message, as one of the user, ends that time too. False when nobody
   * waits for it any more: its thread is gone or was settled, or a rewind took the request away.
   */
  private suspend fun awaitEnd(review: String): Boolean {
    var there = true
    store.revision.first {
      delay(LOOK_MS)
      val thread = store.get(review)
      val line = thread?.let(::lineOf)
      there = line != null
      if (thread == null || line == null) return@first true
      val waits = thread.state == ThreadState.WAITING
      line.opinion?.takeIf { it.waits != waits }?.let { write(thread, it.copy(waits = waits)) }
      thread.asked?.notStarted != null || ownMessage(review)?.outcome != null
    }
    if (!there) return false
    val since = System.nanoTime()
    fun past(limitMs: Long) = (System.nanoTime() - since) / 1_000_000 > limitMs
    var worked = false
    while (true) {
      val thread = store.get(review) ?: return false
      if (lineOf(thread) == null) return false
      if (thread.asked?.notStarted != null) return true
      val later = laterTurn(store.transcript(review))
      val looks = thread.lookDue?.turn == OWN_TURN
      when {
        // The look at the end of j3's own message is made before the next one goes.
        later -> if (!looks || past(lookWaitMs)) return true
        thread.runs() || thread.liveWork > 0 -> {
          worked = true
          if (past(liveWaitMs)) return true
        }
        // The turn says that it is over a moment before its worker has asked for the look at the folder.
        session(review)?.busy == true -> {}
        worked -> {
          worked = false
          delay(ownTurnMs)
          continue
        }
        else -> {
          session(review)?.awaitSnapshots()
          if (store.get(review)?.lookDue?.turn != OWN_TURN || past(liveWaitMs + lookWaitMs)) return true
        }
      }
      delay(WAIT_MS)
    }
  }

  /** Nobody waits for the review any more: what runs of it is stopped, and it is settled. One that the user wrote in goes on, as any review of theirs. */
  private suspend fun letGo(review: String) {
    endLine(review)
    if (try { userWroteIn(store.transcript(review)) } catch (_: IllegalStateException) { true }) return settle(review)
    if (session(review)?.stopRunningTurn() == true) withTimeoutOrNull(lookWaitMs) { while (store.get(review)?.runs() == true) delay(LOOK_MS) }
    settle(review)
  }

  /** The line of a request that ended with its thread does not go on counting. */
  private fun endLine(review: String) {
    val thread = store.get(review) ?: return
    val asker = thread.reviewOf?.threadId?.let(store::get) ?: return
    val opinion = (visibleItems(store.transcript(asker.id)).firstOrNull { it.key == thread.asked?.key } as? TranscriptItem.Notice)?.opinion ?: return
    if (opinion.state == OpinionState.RUNS) write(thread, opinion.copy(state = OpinionState.UNFINISHED, waits = false, why = reviewerWord("unfinished.settled"), seconds = ((clock() - opinion.at) / 1000).coerceAtLeast(0)))
  }

  private fun J3Thread.runs() = state == ThreadState.WORKING || state == ThreadState.WAITING

  /**
   * Writes the end of the review into the line of the asking thread, and gives the result back, once. [whole]: j3 was there up to the end of it.
   * False when the request is not on show any more.
   */
  private fun finish(review: String, whole: Boolean): Boolean {
    val thread = store.get(review) ?: return false
    val asked = thread.asked ?: return false
    val asker = thread.reviewOf?.threadId ?: return false
    val before = lineOf(thread)?.opinion ?: return false
    val message = ownMessage(review)
    val started = asked.notStarted == null && message != null
    // Only what belongs to j3's own message: a reply to the user in the same review is the user's.
    val items = ownTurn(visibleItems(store.transcript(review)))
    val done = started && whole && message?.outcome == TurnOutcome.DONE
    // It can be written after a later message: by its key, not by its place.
    val seen = (store.transcript(review).firstOrNull { it.key == "t$OWN_TURN-looked" } as? TranscriptItem.Notice)?.look
    val look = (if (thread.lookDue?.turn == OWN_TURN) (seen ?: FolderLook()).copy(gap = seen?.gap ?: LookGap.TIME) else seen).takeIf { started }
    val mask = handoffMask(secrets(asker) + secrets(review))
    val opinion = before.copy(
      state = if (done) OpinionState.DONE else OpinionState.UNFINISHED, seconds = ((clock() - before.at) / 1000).coerceAtLeast(0), waits = false,
      why = if (done) null else if (!whole || message?.outcome == null && asked.notStarted == null) reviewerWord("unfinished.closed") else mask(unfinishedWhy(message?.outcome, asked.notStarted)),
      findings = asked.findings.orEmpty().map { it.copy(changed = lineChanged(thread, look, it)) }, listed = asked.findings != null, look = look,
    )
    val answer = if (opinion.listed) null else j3.talk.lastAnswer(items, running = false)?.let(mask)?.let { j3.talk.cutText(it, OPINION_TEXT_MAX) }
    write(thread, opinion)
    store.flush(asker)
    val result = DurableMessage(resultId(review), mask(opinionResult(opinion, started, answer)), DurableKind.AUTO_CONTINUATION, createdAt = clock(), sourceKey = asked.sourceKey)
    // The look whether the request still stands and the writing are one step: a rewind or a settle comes before it, and nothing is written, or after it, and
    // takes the message away. Once by its id, also when j3 is closed before the next line. From here on the way of it is the session's.
    var stands = false
    try {
      // No event of the thread: the turn that it starts moves the thread in the list.
      store.note(asker) { now ->
        stands = standing(now, asked.key) != null
        if (stands) scheduleDurableMessage(now, result).thread else now
      }
    }
    catch (_: IllegalStateException) { return false }
    if (!stands) return false
    ofReview(review) { it.copy(ended = true) }
    session(asker)?.drainDurableMessages()
    return true
  }

  private fun write(review: J3Thread, opinion: SecondOpinion) {
    val asker = review.reviewOf?.threadId ?: return
    val key = review.asked?.key ?: return
    try { store.append(asker, TranscriptItem.Notice(key, opinionText(opinion), isError = false, opinion = opinion)) } catch (_: IllegalStateException) { }
  }

  /** The agent has the result, or nobody waits for it: the review is settled, so that another one can be asked for. One that the user wrote in is theirs, and stays open. */
  private suspend fun settleWhenGiven(review: String) {
    val asker = store.get(review)?.reviewOf?.threadId ?: return
    store.revision.first {
      delay(LOOK_MS)
      val waits = store.get(asker)?.takeIf { it.state != ThreadState.SETTLED && it.archivedAt == null }?.durableMessages?.any { it.id == resultId(review) && it.state != DurableState.HANDED_OVER } == true
      !waits || store.get(review)?.state.let { it == null || it == ThreadState.SETTLED }
    }
    settle(review)
  }

  private fun settle(review: String) {
    val users = try { userWroteIn(store.transcript(review)) } catch (_: IllegalStateException) { return }
    try {
      store.update(review) { now ->
        // From here on it is a review like any other: one that is opened again is the user's.
        val free = now.copy(asked = null)
        if (users || now.state != ThreadState.IDLE) free else j3.ui.endedWithSettle(free.copy(state = ThreadState.SETTLED))
      }
    }
    catch (_: IllegalStateException) { }
  }

  /**
   * The user dismisses the finding [index] of the line [key] of the thread [threadId], or takes it up again. The agent hears of it with the
   * user's next message; not at all when it is taken back before that.
   */
  fun dismiss(threadId: String, key: String, index: Int, dismissed: Boolean) {
    val line = store.transcript(threadId).firstOrNull { it.key == key } as? TranscriptItem.Notice ?: return
    val opinion = line.opinion ?: return
    val finding = opinion.findings.getOrNull(index)?.takeIf { it.dismissed != dismissed } ?: return
    val next = opinion.copy(findings = opinion.findings.mapIndexed { at, one -> if (at == index) one.copy(dismissed = dismissed) else one })
    store.append(threadId, line.copy(opinion = next))
    val base = "finding-${opinion.review}-$index-"
    store.note(threadId) { now ->
      val told = now.durableMessages.filter { it.id.startsWith(base) }
      val waiting = told.lastOrNull()?.takeIf { it.state != DurableState.HANDED_OVER }
      if (waiting != null) now.copy(durableMessages = now.durableMessages - waiting)
      else scheduleDurableMessage(now, DurableMessage("$base${told.size}", dismissedNote(opinion.reviewer, finding, back = !dismissed), DurableKind.PASSIVE_NOTE, createdAt = clock(), sourceKey = line.key)).thread
    }
  }

  /** Whether the line of [finding] is another one than before the review. Only where the look says that its file differs. */
  private fun lineChanged(review: J3Thread, look: FolderLook?, finding: Finding): Boolean {
    val line = finding.line ?: return false
    if (look?.from == null || finding.path == null || finding.path !in look.paths) return false
    return try {
      val folder = Path.of(review.workDir)
      val checkpoints = Checkpoints(review.id, folder)
      val before = when (val text = checkpoints.list().firstOrNull { it.index == look.from }?.let { checkpoints.text(it, finding.path) }) {
        is SnapshotText.Text -> text.text.lineSequence().elementAtOrNull(line - 1)
        SnapshotText.Missing -> null
        else -> return false
      }
      val file = j3.ui.right.insideFolder(folder, finding.path)?.file
      val now = if (file == null || !Files.isRegularFile(file) || Files.size(file) > LINE_FILE_MAX) null else Files.readString(file).lineSequence().elementAtOrNull(line - 1)
      before != now
    }
    catch (_: java.io.IOException) { false }
  }

  internal companion object {
    private const val HOUR_MS = 3_600_000L
    private const val LOOK_MS = 50L
    private const val WAIT_MS = 200L

    /** The turn of j3's own message: a review begins with it. */
    private const val OWN_TURN = 1
    private const val LINE_FILE_MAX = 4_000_000L
    val GONE = OpinionAnswer.Wrong("This turn is over, so no review was started.")
    fun resultId(review: String) = RESULT_ID + review
  }
}

/** What [thread] has changed in the scope [of]. Runs git. [repos] are the repositories of its place. */
internal fun opinionChanges(thread: J3Thread, of: ChangeScope, repos: List<j3.repos.Repo> = emptyList(), reader: ChangesReader = ChangesReader()): OpinionChanges {
  fun not(why: String) = OpinionChanges(0, null, "", why)
  val base = if (of == ChangeScope.BRANCH) branchBaseOf(reader, thread) ?: return not("This thread has no branch to compare with. Ask with another scope.") else null
  if (of == ChangeScope.UNCOMMITTED && j3.changes.severalRepositories(repos, thread.workDir)) {
    val all = j3.changes.readRepoChanges(repos, reader).mapNotNull { it.changes }
    return OpinionChanges(all.sumOf { it.files.size + it.notListed }, null, of.label)
  }
  val changes = when (of) {
    ChangeScope.UNCOMMITTED -> reader.readUncommitted(thread.workDir)
    ChangeScope.SINCE_START -> if (thread.baseCommit == null) return not("This thread has no commit that it started from. Ask with another scope.") else reader.read(thread.workDir, thread.baseCommit)
    ChangeScope.BRANCH -> reader.readBranch(thread.workDir, base!!)
    ChangeScope.THIS_TURN -> return not(REVIEW_NOT_THIS_TURN)
  }
  if (changes.problem != null) return not("j3 cannot list the changes of this folder, so there is nothing to review.")
  return OpinionChanges(changes.files.size + changes.notListed, base, j3.ui.right.scopeLabel(of, base))
}

/**
 * The branch that the scope Branch compares [thread] with. A name is looked up as a branch before it counts. A
 * thread that waits for its worktree has no branch of its own yet: its folder is still the project's.
 */
internal fun branchBaseOf(reader: ChangesReader, thread: J3Thread): String? {
  if (thread.wantsWorktree && thread.worktreePath == null) return null
  val recorded = thread.baseBranch
  val known = reader.localBranches(thread.workDir, listOfNotNull(recorded))
  // The project's checkout is asked only when the recorded branch does not answer.
  val project = if (recorded in known || thread.branch == null) null else reader.branchOf(thread.projectPath)
  val local = known + reader.localBranches(thread.workDir, listOfNotNull(project))
  return j3.ui.right.branchBase(recorded, thread.branch, project, local)
}
