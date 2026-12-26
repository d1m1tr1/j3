package j3.ui.chat

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.DumbAwareAction
import j3.threads.TranscriptItem
import j3.threads.said
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/** An item of the conversation that contains what is being looked for, and how often. */
data class FindMatch(val itemKey: String, val occurrences: Int)

/** The text of an item that a person reads in the conversation; null for items that are controls, not text. */
private fun searchable(item: TranscriptItem, questions: Map<String, String>): String? = when (item) {
  is TranscriptItem.UserMessage -> item.text
  is TranscriptItem.AgentMessage -> item.text
  is TranscriptItem.Thought -> item.text
  // Behind the fold of its line, which a match opens.
  is TranscriptItem.Visit -> item.said
  // What a command is for is on the line of the opened command. The description of another call is not shown.
  is TranscriptItem.ToolCall -> listOfNotNull(item.title, item.description?.takeIf { stepKind(item.kind) == StepKind.COMMAND }).joinToString("\n")
  is TranscriptItem.Notice -> decisionText(item, questions) ?: item.opinion?.let { o -> (listOf(item.text) + o.findings.take(j3.review.FINDINGS_SHOWN).flatMap { listOfNotNull(it.title, it.place, it.why) }).joinToString("\n") } ?: item.text
  is TranscriptItem.Question -> item.message
  // The words of the card, not the answer it holds: that is the other thread's, and is found there.
  is TranscriptItem.AnswerOffer -> j3.sessions.offerOutcome(item) ?: j3.sessions.offerWords(item).let { it.first + it.second }
  // What j3 tells the agent by itself has a card or a line of its own, which is on show.
  is TranscriptItem.FromThread -> item.text.takeUnless { item.j3 }
  is TranscriptItem.TalkAsk -> item.text
  is TranscriptItem.TalkStart -> item.title + "\n" + item.text
  is TranscriptItem.CommandEnded -> commandEndedWords(item).text
  else -> null
}

/** Where [query] occurs in the conversation, in the order in which the chat draws it ([underTheirRows]). Case does not matter; the text is taken as typed, not as a pattern. */
fun findInThread(items: List<TranscriptItem>, query: String): List<FindMatch> {
  val wanted = query.trim()
  if (wanted.isEmpty()) return emptyList()
  val questions = j3.threads.decisions(items).associate { it.decision.id to it.decision.question }
  return underTheirRows(items).mapNotNull { item ->
    val text = searchable(item, questions) ?: return@mapNotNull null
    var count = 0
    var from = text.indexOf(wanted, ignoreCase = true)
    while (from >= 0) {
      count++
      from = text.indexOf(wanted, from + wanted.length, ignoreCase = true)
    }
    if (count == 0) null else FindMatch(item.key, count)
  }
}

/** `2 of 4`, `No matches`, or nothing while there is nothing to look for. */
fun findSummary(query: String, matches: List<FindMatch>, current: Int): String = when {
  query.isBlank() -> ""
  matches.isEmpty() -> "No matches"
  else -> "${current.coerceIn(0, matches.lastIndex) + 1} of ${matches.size}"
}

/**
 * Whether the conversation goes to a match by itself when a search is over. With a [newQuery]: unless the user sent
 * something since they typed it ([sentSince]). With the same one, when the match in front is gone ([lost]): not while the
 * conversation follows its end ([follows]).
 */
internal fun showsMatch(newQuery: Boolean, sentSince: Boolean, lost: Boolean, follows: Boolean): Boolean =
  if (newQuery) !sentSince else lost && !follows

/**
 * The match to go to from [current], round and round. [current] may be out of range: the conversation changes while
 * the agent writes, and the place held is brought back inside before moving. -1 when there is nothing to go to.
 */
fun nextMatch(count: Int, current: Int, forward: Boolean): Int {
  if (count <= 0) return -1
  if (current < 0) return if (forward) 0 else count - 1
  if (current >= count) return if (forward) 0 else count - 1
  return if (forward) (current + 1) % count else (current - 1 + count) % count
}

/**
 * Asks the chat of a thread to open its find bar. [query] is put in the box when given. With [itemKey] the find bar
 * stays as it is: the chat shows the line of that item instead, opening what holds it.
 */
class FindRequest(val threadId: String, val query: String? = null, val itemKey: String? = null)

object FindRequests {
  private val _requests = MutableSharedFlow<FindRequest>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
  val requests: SharedFlow<FindRequest> = _requests

  /** How long a request waits for a chat that is not there yet. */
  const val PENDING_MS = 10_000L

  /** Per thread, the last request and when it was made, until a chat has taken it. */
  private val pending = java.util.concurrent.ConcurrentHashMap<String, Pair<FindRequest, Long>>()

  val pendingCount: Int get() = pending.size

  /** Asks the chat of the thread to show the line of the item [itemKey]. */
  fun show(threadId: String, itemKey: String, nowMs: Long = System.currentTimeMillis()) = send(FindRequest(threadId, itemKey = itemKey), nowMs)

  fun open(threadId: String, query: String? = null, nowMs: Long = System.currentTimeMillis()) = send(FindRequest(threadId, query), nowMs)

  private fun send(request: FindRequest, nowMs: Long) {
    val threadId = request.threadId
    // A thread that is being opened has no chat to hear the request yet. The chat asks for it when it is there.
    pending.entries.removeIf { nowMs - it.value.second > PENDING_MS }
    pending[threadId] = request to nowMs
    _requests.tryEmit(request)
  }

  /** The request made for the thread before its chat was there, if it is not too old. It is given once. */
  fun takePending(threadId: String, nowMs: Long = System.currentTimeMillis()): FindRequest? {
    val (request, at) = pending.remove(threadId) ?: return null
    return request.takeIf { nowMs - at <= PENDING_MS }
  }

  /** The chat of the thread took a request as it came. */
  fun handled(threadId: String) {
    pending.remove(threadId)
  }
}

/** ⌘F in a thread: opens the find bar of the conversation in front. */
internal class FindInThreadAction : DumbAwareAction() {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  private fun thread(e: AnActionEvent): String? =
    e.project?.let { (FileEditorManager.getInstance(it).selectedFiles.firstOrNull() as? ThreadVirtualFile)?.threadId }

  override fun update(e: AnActionEvent) {
    e.presentation.isEnabledAndVisible = thread(e) != null
  }

  override fun actionPerformed(e: AnActionEvent) {
    thread(e)?.let { FindRequests.open(it) }
  }
}
