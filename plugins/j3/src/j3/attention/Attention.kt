package j3.attention

import j3.permissions.isPlanReview
import j3.settings.NotifySettings
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import j3.threads.TurnOutcome
import j3.ui.elapsed
import j3.usage.duration
import j3.usage.isLimited

enum class AttentionKind(val title: String) {
  APPROVAL("Approval needed"),
  QUESTION("Question"),
  FINISHED("Thread finished"),
  FAILED("Thread failed"),
  LIMITED("Usage limit reached"),
}

/** Something that happened to a thread that the user should hear about. [text] is the thread's title and one short detail. */
data class AttentionEvent(val threadId: String, val kind: AttentionKind, val title: String, val text: String)

private const val TEXT_LIMIT = 80

/** The first line of [text] that is not blank, at most [limit] characters long. */
fun firstLine(text: String, limit: Int = TEXT_LIMIT): String {
  val line = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return ""
  return if (line.length > limit) line.take(limit - 1) + "…" else line
}

/**
 * What happened to a thread between two versions of it that the user should hear about.
 *
 * A thread seen for the first time ([before] is null) gives nothing. A turn the user stopped gives nothing.
 * [detail] is what the thread waits for, for a thread that starts to wait. See [attentionDetail].
 */
fun attentionEvents(before: J3Thread?, after: J3Thread, detail: String? = null, nowMs: Long = System.currentTimeMillis()): List<AttentionEvent> {
  if (before == null) return emptyList()
  fun event(kind: AttentionKind, added: String?): List<AttentionEvent> = listOf(attentionEvent(after, kind, added))
  if (after.state == ThreadState.WAITING) {
    val started = before.state != ThreadState.WAITING
    return when {
      started -> event(if (after.question) AttentionKind.QUESTION else AttentionKind.APPROVAL, detail)
      // A question that opens while an approval is open is a second thing to answer.
      after.question && !before.question -> event(AttentionKind.QUESTION, detail)
      // Another request while the thread already waits. Null is no new request: the newest was answered.
      after.waitingOn != null && after.waitingOn != before.waitingOn -> event(if (after.question) AttentionKind.QUESTION else AttentionKind.APPROVAL, detail)
      else -> emptyList()
    }
  }
  // A card about a change on GitHub came, or the question for a board. The words name no text of the change.
  val asks = after.issueChanges.lastOrNull { it.asked && it.status == j3.talk.IssueChangeStatus.PENDING_CARD }?.takeIf { card -> before.issueChanges.none { it.id == card.id } }
  if (asks != null && after.state != ThreadState.SETTLED) return event(AttentionKind.APPROVAL, j3.talk.issueQuestion(asks))
  if (after.boardAsk != null && before.boardAsk == null) return event(AttentionKind.QUESTION, j3.talk.issueWord("board.which", j3.talk.projectName(after.projectPath)))
  // A turn ended: the thread is idle and the time of its last end is a new one.
  val finishedAt = after.finishedAt
  if (after.state != ThreadState.IDLE || finishedAt == null || finishedAt == before.finishedAt) return emptyList()
  // The last background subagent ended, and no turn ended since the look before: the failure or the limit of the
  // turn was told at the end of that turn.
  val toldBefore = after.turnEnd != null && after.turnEnd == before.turnEnd
  if (toldBefore && (after.outcome == TurnOutcome.FAILED || after.outcome == TurnOutcome.LIMITED)) return emptyList()
  return when (after.outcome) {
    // A background subagent of the thread still runs: the thread is not finished. The end of the last one writes a
    // new time of the end, and that is told. A failure and a limit are told at once.
    // So it is while the thread waits for something on GitHub.
    TurnOutcome.DONE -> if (after.liveWork > 0 || j3.talk.isWaiting(after)) emptyList() else event(AttentionKind.FINISHED, before.turnStartedAt?.let { elapsed((finishedAt - it) / 1000) })
    // What went wrong is an error text that can hold anything. It stays in the app.
    TurnOutcome.FAILED -> event(AttentionKind.FAILED, null)
    TurnOutcome.LIMITED -> event(AttentionKind.LIMITED, after.limitedUntil?.let { "resets in ${duration(it - nowMs / 1000)}" })
    TurnOutcome.STOPPED, null -> emptyList()
  }
}

private fun attentionEvent(thread: J3Thread, kind: AttentionKind, added: String?): AttentionEvent {
  val text = listOfNotNull(firstLine(thread.title), added?.let(::firstLine)).filter { it.isNotEmpty() }.joinToString(" · ")
  return AttentionEvent(thread.id, kind, kind.title, text)
}

/**
 * What a waiting thread waits for: the [key] of the open item, what a notification may say about it, and whether
 * it is a [question] and not an approval.
 */
data class OpenAsk(val key: String, val detail: String?, val question: Boolean = false)

/** The setup-scripts question is j3's own, written as a permission item with this key. */
private fun isSetupQuestion(item: TranscriptItem.Permission): Boolean = item.toolCallKey.isEmpty() && item.key.startsWith("setup-")

/** What a notification may say about an open approval. Never a file's name or content, a plan, or command output. */
private fun approvalDetail(open: TranscriptItem.Permission, items: List<TranscriptItem>): String? {
  val tool = items.firstOrNull { it.key == open.toolCallKey } as? TranscriptItem.ToolCall
  if (isPlanReview(open.kind) || isPlanReview(tool?.kind)) return "Plan ready for review"
  // What j3 judged the request to be. A request that does not match its tool call has the kind "other".
  return when (open.kind ?: tool?.kind) {
    "execute" -> tool?.takeIf { it.kind == "execute" && !open.kindMismatch }?.let { firstLine(it.title) }?.ifEmpty { null } ?: "Run a command"
    "edit" -> "Edit a file"
    "delete" -> "Delete a file"
    "move" -> "Move a file"
    "read" -> "Read a file"
    else -> null
  }
}

/** Everything of a thread that is open, oldest first: each question and each approval, as what it is. */
fun openAsks(items: List<TranscriptItem>): List<OpenAsk> = items.mapNotNull { item ->
  when {
    item is TranscriptItem.Question && !item.resolved -> OpenAsk(item.key, firstLine(item.message).ifEmpty { null }, question = true)
    item is TranscriptItem.Permission && !item.resolved ->
      if (isSetupQuestion(item)) OpenAsk(item.key, firstLine(item.title).ifEmpty { null }, question = true) else OpenAsk(item.key, approvalDetail(item, items))
    else -> null
  }
}

/**
 * The newest open item of a waiting thread. Its detail is safe to show outside the app: the first line of a
 * command, the first line of the open question, or what kind of thing is asked. Never a file's name or content,
 * a plan, or command output.
 */
fun openAsk(thread: J3Thread, items: List<TranscriptItem>): OpenAsk? {
  if (thread.question) {
    val open = items.lastOrNull { (it is TranscriptItem.Question && !it.resolved) || (it is TranscriptItem.Permission && !it.resolved && it.toolCallKey.isEmpty()) }
    val text = when (open) {
      is TranscriptItem.Question -> open.message
      is TranscriptItem.Permission -> open.title
      else -> return null
    }
    return OpenAsk(open.key, firstLine(text).ifEmpty { null }, question = true)
  }
  val open = items.lastOrNull { it is TranscriptItem.Permission && !it.resolved } as? TranscriptItem.Permission ?: return null
  return OpenAsk(open.key, approvalDetail(open, items))
}

/** The detail of [openAsk]. */
fun attentionDetail(thread: J3Thread, items: List<TranscriptItem>): String? = openAsk(thread, items)?.detail

/** The number for the Dock icon. While j3 is not active nobody looks at the thread in front, so it counts too. */
fun badgeCount(threads: List<J3Thread>, visibleThreadId: String?, appActive: Boolean, nowMs: Long = System.currentTimeMillis()): Int =
  badgeCount(threads, setOfNotNull(visibleThreadId), appActive, nowMs)

/** Whether an event is shown, given what is in front and the settings. */
fun shouldNotify(event: AttentionEvent, visibleThreadId: String?, appActive: Boolean, settings: NotifySettings): Boolean =
  shouldNotify(event, setOfNotNull(visibleThreadId), appActive, settings)

private fun wanted(kind: AttentionKind, settings: NotifySettings): Boolean = when (kind) {
  AttentionKind.APPROVAL, AttentionKind.QUESTION -> settings.approval
  AttentionKind.FINISHED -> settings.finished
  AttentionKind.FAILED -> settings.failed
  AttentionKind.LIMITED -> settings.limited
}

enum class AttentionChannel {
  /** A notification of the operating system. */
  SYSTEM,

  /** A balloon in the j3 window. */
  BALLOON,
}

/** The operating system shows a notification only for an application that is not active. */
fun attentionChannel(appActive: Boolean): AttentionChannel = if (appActive) AttentionChannel.BALLOON else AttentionChannel.SYSTEM

/**
 * The threads that need the user: an open approval or question, and a failure or a limit they have not looked at.
 * The thread in front ([visibleThreadId]) is seen as it happens.
 */
fun needsYou(threads: List<J3Thread>, visibleThreadId: String?, nowMs: Long = System.currentTimeMillis()): List<J3Thread> =
  needsYou(threads, setOfNotNull(visibleThreadId), nowMs)

fun needsYouCount(threads: List<J3Thread>, visibleThreadId: String?, nowMs: Long = System.currentTimeMillis()): Int = needsYou(threads, visibleThreadId, nowMs).size

/**
 * Remembers each thread as it was last seen and tells what changed since. It starts from the threads as they are
 * ([initial]), so nothing that happened before is told. A thread that is not among them was made later: all that
 * happened to it is news, however late it is first seen.
 */
class AttentionTracker(initial: List<J3Thread>) {
  private val seen = HashMap<String, J3Thread>().apply { for (thread in initial) put(thread.id, thread) }

  /** Per waiting thread, the keys of the open items that were told. Two looks can miss the time between two requests. */
  private val told = HashMap<String, MutableSet<String>>()

  /** The events between the last call and [threads] as they are now. [open] is asked only for a thread that waits: see [openAsks]. */
  @Synchronized
  fun changed(threads: List<J3Thread>, open: (J3Thread) -> List<OpenAsk>, nowMs: Long = System.currentTimeMillis()): List<AttentionEvent> {
    val events = ArrayList<AttentionEvent>()
    for (after in threads) {
      val known = seen.put(after.id, after)
      if (known === after) continue
      val before = known ?: after.copy(state = ThreadState.IDLE, question = false, finishedAt = null, outcome = null)
      if (after.state != ThreadState.WAITING) {
        told.remove(after.id)
        events += attentionEvents(before, after, null, nowMs)
        continue
      }
      val asks = open(after)
      val keys = told.getOrPut(after.id) { HashSet() }
      // Each open request is told once, as what it is: two that came between two looks are two events.
      val fresh = asks.filter { keys.add(it.key) }
      // Nothing open that can be named: what the thread itself says.
      events += if (asks.isEmpty()) attentionEvents(before, after, null, nowMs)
                else fresh.map { attentionEvent(after, if (it.question) AttentionKind.QUESTION else AttentionKind.APPROVAL, it.detail) }
    }
    val ids = threads.mapTo(HashSet()) { it.id }
    seen.keys.retainAll(ids)
    told.keys.retainAll(ids)
    return events
  }
}

/** [badgeCount] over every open window: [visible] is the thread in front of each. */
fun badgeCount(threads: List<J3Thread>, visible: Set<String>, appActive: Boolean, nowMs: Long = System.currentTimeMillis()): Int =
  needsYou(threads, if (appActive) visible else emptySet(), nowMs).size

/** [shouldNotify] over every open window: [visible] is the thread in front of each. */
fun shouldNotify(event: AttentionEvent, visible: Set<String>, appActive: Boolean, settings: NotifySettings): Boolean {
  if (!wanted(event.kind, settings)) return false
  if (appActive && event.threadId in visible) return settings.whileActive
  return true
}

/** [needsYou] over every open window: a thread in front of any of them ([visible]) is seen as it happens. */
fun needsYou(threads: List<J3Thread>, visible: Set<String>, nowMs: Long = System.currentTimeMillis()): List<J3Thread> = threads.filter {
  it.state == ThreadState.WAITING ||
  (it.state == ThreadState.IDLE && (it.outcome == TurnOutcome.FAILED || isLimited(it, nowMs / 1000)) && it.id !in visible && (it.finishedAt ?: 0) > it.readAt)
}

/** An open j3 window as `Open thread` sees it: whether it is in [front], when it was [lastUsed], and whether it [shows] the thread. */
data class AttentionWindow(val key: String, val front: Boolean, val lastUsed: Long, val shows: Boolean)

/** Where `Open thread` of a notification opens it. */
sealed interface OpenThreadIn {
  data class Window(val key: String) : OpenThreadIn
  data class Workspace(val id: String) : OpenThreadIn
}

/**
 * Where a thread of [threadProject] opens: the front window that shows it, else the open window used last that
 * shows it, else the workspace used last that shows it ([j3.workspaces.shownIn]: Default for a project in none).
 */
fun openThreadIn(windows: List<AttentionWindow>, threadProject: String?, workspaces: List<j3.workspaces.Workspace>): OpenThreadIn {
  val showing = windows.filter { it.shows }
  (showing.firstOrNull { it.front } ?: showing.maxByOrNull { it.lastUsed })?.let { return OpenThreadIn.Window(it.key) }
  val workspace = workspaces.filter { j3.workspaces.shownIn(threadProject, it, workspaces) }.maxByOrNull { it.lastUsed ?: 0 }
  return OpenThreadIn.Workspace(workspace?.id ?: j3.workspaces.DEFAULT_ID)
}
