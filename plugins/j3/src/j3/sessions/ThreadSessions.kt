package j3.sessions

import com.intellij.openapi.components.Service
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.service
import j3.actions.ProjectActions
import com.intellij.util.EnvironmentUtil
import j3.agents.AgentDefinitions
import j3.review.ReviewComments
import j3.worktrees.SetupRunner
import j3.threads.ThreadStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** The app's one [ThreadStore] and the live session of each thread that has been used since the app started. */
@Service(Service.Level.APP)
class ThreadSessions(private val scope: CoroutineScope) : Disposable {
  /** There must be exactly one store per app: a second one would treat running threads as interrupted. */
  val store: ThreadStore = ThreadStore()

  /** The review comments waiting to be sent, for all threads. */
  val comments: ReviewComments = ReviewComments()

  private val sessions = ConcurrentHashMap<String, ThreadSession>()

  fun get(threadId: String): ThreadSession = sessions.computeIfAbsent(threadId) { id ->
    val thread = store.get(id) ?: error("Thread $id does not exist.")
    val agent = AgentDefinitions.byId(thread.agentId) ?: AgentDefinitions.replay
    ThreadSession(
      id, store, agent, scope,
      setupScripts = { repository -> ProjectActions.load(repository).setupCommands },
      // The login shell's environment, as for agents: a script must find the same PATH as it would in a terminal.
      setupRunner = SetupRunner(environment = EnvironmentUtil.getEnvironmentMap()),
    )
  }

  fun closeAll() {
    for (session in sessions.values) session.close()
    sessions.clear()
  }

  fun close(threadId: String) {
    sessions.remove(threadId)?.close()
  }

  /**
   * Ends the thread's session and then removes the thread, off the caller's thread: closing can wait for an answer
   * that is on its way to the agent. Null when the thread is already being deleted.
   */
  fun closeAndDelete(threadId: String): Job? {
    // Noted at once, on the caller's thread: from here the thread is not shown and not opened.
    if (!beginDeletion(deleting, threadId)) return null
    return scope.launch(Dispatchers.IO) { finishDeletion(deleting, threadId, ::close, store::delete) }
  }

  private val deleting: MutableSet<String> = ConcurrentHashMap.newKeySet()

  /** Whether the thread is on its way out: its session is being closed and the thread removed after it. */
  fun isDeleting(threadId: String): Boolean = threadId in deleting

  /** The app is closing: stop every agent process and make sure nothing that was shown is missing from disk. */
  override fun dispose() {
    closeAll()
    store.flushAll()
  }

  companion object {
    fun getInstance(): ThreadSessions = service()
  }
}
