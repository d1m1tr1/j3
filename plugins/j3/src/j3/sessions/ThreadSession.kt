package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.ModelChoice
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.TranscriptReducer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The live side of one thread: it owns the connection to the agent, runs turns, and writes everything that
 * happens into the [ThreadStore]. The UI never talks to an agent directly; it reads the store and calls this.
 */
class ThreadSession(
  private val threadId: String,
  private val store: ThreadStore,
  private val agent: AgentDefinition,
  private val scope: CoroutineScope,
) {
  private val _models = MutableStateFlow<List<ModelChoice>>(emptyList())

  /** Models the agent offers. Empty until the agent has been started, and for agents that offer none. */
  val models: StateFlow<List<ModelChoice>> = _models

  private val running = AtomicBoolean(false)
  @Volatile private var connection: AgentConnection? = null
  @Volatile private var stopRequested = false

  /** Open permission requests of the running turn: transcript key to the agent's request id. */
  private val openPermissions = ConcurrentHashMap<String, String>()

  /**
   * Starts a turn that belongs to this session, not to whoever asked for it. The chat tab uses this: closing the tab
   * must not cut a running turn short or leave the agent working unrecorded.
   */
  fun start(text: String): Job = scope.launch {
    try {
      send(text)
    }
    catch (_: IllegalStateException) {
      // A turn was already running; the composer shows that.
    }
  }

  /** Sends [text] as the next user message and suspends until the agent's turn is over. */
  suspend fun send(text: String) {
    if (text.isBlank()) return
    check(running.compareAndSet(false, true)) { "A turn is already running." }
    stopRequested = false
    val turn = store.transcript(threadId).count { it is TranscriptItem.UserMessage } + 1
    val reducer = TranscriptReducer(turn)
    try {
      store.append(threadId, TranscriptItem.UserMessage("t$turn-u", text))
      store.update(threadId) {
        it.copy(state = ThreadState.WORKING, title = if (turn == 1) text.trim().lineSequence().first().take(TITLE_LENGTH) else it.title)
      }
      val hadConnection = connection != null
      val connection = connect(reducer) ?: return
      if (stopRequested) {
        // Stopped while the agent was still starting (or being downloaded): nothing has been sent to it yet.
        store.append(threadId, reducer.notice("Stopped.", isError = false))
        return
      }
      if (!hadConnection && turn > 1) {
        store.append(threadId, reducer.notice("The agent was restarted and does not remember the earlier messages in this thread.", isError = false))
      }
      connection.prompt(text).collect { event ->
        reducer.apply(event)?.let { store.append(threadId, it) }
        when (event) {
          is AgentEvent.PermissionAsked -> {
            openPermissions["perm-${event.requestId}"] = event.requestId
            store.flush(threadId)
            setState(ThreadState.WAITING)
          }
          is AgentEvent.Failed -> dropConnection()
          is AgentEvent.TurnEnded -> if (stopRequested) store.append(threadId, reducer.notice("Stopped.", isError = false))
          else -> {}
        }
      }
    }
    finally {
      closeOpenPermissions()
      store.flush(threadId)
      running.set(false)
      setState(ThreadState.IDLE)
    }
  }

  /** Answers an open permission request. A null [choiceId] dismisses it. */
  suspend fun answer(permissionKey: String, choiceId: String?) {
    val requestId = openPermissions.remove(permissionKey) ?: return
    markResolved(permissionKey, choiceId)
    if (openPermissions.isEmpty() && running.get()) setState(ThreadState.WORKING)
    connection?.answerPermission(requestId, choiceId)
  }

  /** Remembers the model on the thread and, if the agent is already running, switches it now. */
  suspend fun selectModel(modelId: String) {
    store.update(threadId) { it.copy(modelId = modelId) }
    connection?.selectModel(modelId)
  }

  suspend fun stop() {
    if (!running.get()) return
    stopRequested = true
    connection?.cancel()
  }

  fun close() {
    dropConnection()
  }

  /** The existing connection, or a newly started one. On failure writes an error notice and returns null. */
  private suspend fun connect(reducer: TranscriptReducer): AgentConnection? {
    connection?.let { return it }
    val thread = store.get(threadId) ?: return null
    val fresh = agent.connect(scope)
    try {
      val info = fresh.start(Path.of(thread.projectPath))
      _models.value = info.models
      val wanted = thread.modelId
      if (wanted != null && wanted != info.currentModelId && info.models.any { it.id == wanted }) fresh.selectModel(wanted)
      val model = if (wanted != null && info.models.any { it.id == wanted }) wanted else info.currentModelId
      store.update(threadId) { it.copy(sessionId = info.sessionId, modelId = model) }
      connection = fresh
      return fresh
    }
    catch (e: CancellationException) {
      fresh.close()
      throw e
    }
    catch (e: Throwable) {
      fresh.close()
      reducer.apply(AgentEvent.Failed(e.message ?: "The agent could not be started."))?.let { store.append(threadId, it) }
      return null
    }
  }

  private fun dropConnection() {
    connection?.close()
    connection = null
  }

  /** Requests still open when a turn ends can no longer be answered; show them as dismissed. */
  private fun closeOpenPermissions() {
    val keys = openPermissions.keys.toList()
    openPermissions.clear()
    for (key in keys) markResolved(key, null)
  }

  private fun markResolved(permissionKey: String, choiceId: String?) {
    val item = store.transcript(threadId).firstOrNull { it.key == permissionKey } as? TranscriptItem.Permission ?: return
    store.append(threadId, item.copy(chosenId = choiceId, resolved = true))
  }

  private fun setState(state: ThreadState) {
    val current = store.get(threadId) ?: return
    // A thread the user settled stays settled; only the live states are this session's to change.
    if (current.state == state || (current.state == ThreadState.SETTLED && state == ThreadState.IDLE)) return
    store.update(threadId) { it.copy(state = state) }
  }

  private companion object {
    const val TITLE_LENGTH = 60
  }
}
