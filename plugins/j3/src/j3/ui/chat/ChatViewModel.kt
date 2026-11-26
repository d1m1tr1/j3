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
  private val _state = MutableStateFlow(read())
  val state: StateFlow<ChatState> = _state

  init {
    // The revision cannot skip the last change, so the view never ends up showing a finished turn as running.
    scope.launch { store.revision.collect { _state.value = read() } }
    scope.launch { session.models.collect { _state.value = read() } }
    scope.launch { session.efforts.collect { _state.value = read() } }
    scope.launch { comments.revision.collect { _state.value = read() } }
    scope.launch { session.queued.collect { _state.value = read() } }
  }

  /** Sends [text] together with the review comments collected so far. Comments alone are enough to send. */
  fun send(text: String) {
    val pending = comments.list(threadId)
    if (text.isBlank() && pending.isEmpty()) return
    if (!_state.value.canSend) {
      // A turn is running: the message waits for it to end. Its comments are part of the queued text from here on,
      // so they are let go of now and cannot go out again with a later message.
      val queued = session.queue(formatReview(pending, text))
      if (session.queued.value.any { it.id == queued.id }) comments.clear(threadId, pending.map { it.id })
      return
    }
    // Cleared only once the message is in the transcript, and only the ones that went out with it: a comment added
    // while this is in flight belongs to the next message, and a refused send loses nothing.
    session.start(formatReview(pending, text)) { comments.clear(threadId, pending.map { it.id }) }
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
      comments = if (thread == null) emptyList() else comments.list(threadId),
      queued = session.queued.value,
    )
  }
}
