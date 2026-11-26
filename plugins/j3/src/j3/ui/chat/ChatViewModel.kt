package j3.ui.chat

import j3.agents.ModelChoice
import j3.permissions.PermissionMode
import j3.review.ReviewComment
import j3.review.ReviewComments
import j3.review.formatReview
import j3.sessions.QueuedMessage
import j3.sessions.ThreadSession
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Everything the chat tab shows, as one value. */
data class ChatState(
  val title: String,
  val items: List<TranscriptItem>,
  /** [items] grouped for display. */
  val blocks: List<ChatBlock>,
  val running: Boolean,
  val canSend: Boolean,
  val models: List<ModelChoice>,
  val modelId: String?,
  val agentName: String,
  val permissionMode: PermissionMode,
  val permissionModes: List<PermissionMode>,
  val efforts: List<ModelChoice>,
  val effortId: String?,
  /** Review comments waiting to go out with the next message. */
  val comments: List<ReviewComment> = emptyList(),
  /** Follow-ups waiting for the running turn to end. */
  val queued: List<QueuedMessage> = emptyList(),
  /** When the running turn started, for the clock on it; null when nothing runs. */
  val turnStartedAt: Long? = null,
)

/**
 * The chat tab without its drawing: turns the store and the session into one [ChatState] and passes the user's
 * actions on. Holds no Compose types, so it is tested without a window.
 */
class ChatViewModel(
  private val threadId: String,
  private val store: ThreadStore,
  private val session: ThreadSession,
  private val agentName: String,
  /** The permission modes this thread's agent supports. */
  private val modes: List<PermissionMode>,
  private val scope: CoroutineScope,
  private val comments: ReviewComments = ReviewComments(),
) {
  // Several things can ask for a refresh at the same moment, on different threads. Reading and publishing is one
  // step, so an older reading can never be published over a newer one and leave the view behind for good.
  // Declared before the listeners below are started: they use it straight away.
  private val refreshLock = Any()
  private val _state = MutableStateFlow(read())
  private fun refresh() = synchronized(refreshLock) { _state.value = read() }
  val state: StateFlow<ChatState> = _state

  init {
    // The revision cannot skip the last change, so the view never ends up showing a finished turn as running.
    scope.launch { store.revision.collect { refresh() } }
    scope.launch { session.models.collect { refresh() } }
    scope.launch { session.efforts.collect { refresh() } }
    scope.launch { comments.revision.collect { refresh() } }
    scope.launch { session.queued.collect { refresh() } }
  }

  /**
   * Sends [text] together with the review comments collected so far; comments alone are enough to send. While a turn
   * is running the message waits behind it.
   */
  fun send(text: String) {
    // Comments already promised to a message that is on its way are not offered to this one.
    val pending = comments.pending(threadId)
    if (text.isBlank() && pending.isEmpty()) return
    val ids = pending.map { it.id }
    comments.reserve(ids)
    // The session says whether the message is waiting or going out; this view's own idea of "running" can be a moment
    // old. Comments are deleted when the agent gets them, or at once when they are part of a waiting message, and
    // handed back if the turn ends before the agent got anything.
    val submitted = session.submit(
      formatReview(pending, text),
      // Whatever happens to the file, the promise ends here: a comment that could not be deleted shows up again
      // instead of staying hidden for good.
      onAccepted = { try { comments.clear(threadId, ids) } catch (_: Exception) {} finally { comments.release(ids) } },
      onDropped = { comments.release(ids) },
    )
    if (submitted == null) {
      comments.release(ids)
      return
    }
    if (submitted.waiting) {
      // Part of a waiting message from here on. If that message is removed, the comments went with it.
      try { comments.clear(threadId, ids) } finally { comments.release(ids) }
    }
  }

  fun sendNow(id: String) {
    session.sendNow(id)
  }

  fun removeQueued(id: String) {
    session.removeQueued(id)
  }

  fun removeComment(id: String) {
    comments.remove(threadId, id)
  }

  fun stop() {
    scope.launch { session.stop() }
  }

  fun answer(permissionKey: String, choiceId: String?) {
    scope.launch { session.answer(permissionKey, choiceId) }
  }

  fun selectModel(id: String) {
    scope.launch { session.selectModel(id) }
  }

  fun selectPermissionMode(mode: PermissionMode) {
    scope.launch { session.selectPermissionMode(mode) }
  }

  fun selectEffort(id: String) {
    scope.launch { session.selectEffort(id) }
  }

  private fun read(): ChatState {
    val thread = store.get(threadId)
    val running = thread?.state == ThreadState.WORKING || thread?.state == ThreadState.WAITING
    val items = if (thread == null) emptyList() else store.transcript(threadId)
    return ChatState(
      title = thread?.title ?: "",
      items = items,
      blocks = chatBlocks(items, running),
      running = running,
      canSend = thread != null && !running,
      models = session.models.value,
      modelId = thread?.modelId,
      agentName = agentName,
      permissionMode = thread?.permissionMode ?: PermissionMode.SUPERVISED,
      permissionModes = modes,
      efforts = session.efforts.value,
      effortId = thread?.effortId,
      comments = if (thread == null) emptyList() else comments.pending(threadId),
      queued = session.queued.value,
      turnStartedAt = thread?.turnStartedAt,
    )
  }
}
