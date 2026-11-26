package j3.ui.chat

import j3.agents.ModelChoice
import j3.sessions.ThreadSession
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

/** Everything the chat tab shows, as one value. */
data class ChatState(
  val title: String,
  val items: List<TranscriptItem>,
  val running: Boolean,
  val canSend: Boolean,
  val models: List<ModelChoice>,
  val modelId: String?,
  val agentName: String,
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
  private val scope: CoroutineScope,
) {
  private val _state = MutableStateFlow(read())
  val state: StateFlow<ChatState> = _state

  init {
    scope.launch { store.changes.filter { it == threadId }.collect { _state.value = read() } }
    scope.launch { session.models.collect { _state.value = read() } }
  }

  fun send(text: String) {
    if (text.isBlank() || !_state.value.canSend) return
    scope.launch {
      try {
        session.send(text)
      }
      catch (_: IllegalStateException) {
        // A turn started in the meantime; the composer already shows that.
      }
    }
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

  private fun read(): ChatState {
    val thread = store.get(threadId)
    val running = thread?.state == ThreadState.WORKING || thread?.state == ThreadState.WAITING
    return ChatState(
      title = thread?.title ?: "",
      items = if (thread == null) emptyList() else store.transcript(threadId),
      running = running,
      canSend = thread != null && !running,
      models = session.models.value,
      modelId = thread?.modelId,
      agentName = agentName,
    )
  }
}
