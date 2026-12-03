package j3.sessions

import com.intellij.openapi.components.Service
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.service
import j3.actions.ProjectActions
import j3.agents.AgentDefinitions
import j3.review.ReviewComments
import j3.worktrees.SetupRunner
import j3.threads.ThreadStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The app's one [ThreadStore] and the live session of each thread that has been used since the app started. */
@Service(Service.Level.APP)
class ThreadSessions(private val scope: CoroutineScope) : Disposable {
  /**
   * The right to use the home folder, kept until the app ends. It is taken before the store is made: without it,
   * another j3 on this home would find these threads running and mark them failed.
   */
  private val homeLock: j3.threads.HomeLock = HomeGuard.take(j3.J3Paths.home())

  /** There must be exactly one store per app: a second one would treat running threads as interrupted. */
  val store: ThreadStore = ThreadStore()

  /** The review comments waiting to be sent, for all threads. */
  val comments: ReviewComments = ReviewComments()

  /** The changed files marked as viewed, for all threads. */
  val viewed: j3.review.ViewedMarks = j3.review.ViewedMarks()

  /** What each agent listed the last time it ran, for the picker of a thread that has not started. */
  val knownModels = j3.agents.KnownModels()

  private val ending = EndingAgents()

  /** The agents' messaging tools of every thread (plan phase 11 section 7c): the sockets, the counts, the cards. */
  val talk: j3.talk.TalkService = j3.talk.TalkService(
    store, j3.J3Paths.home(),
    agentName = { AgentDefinitions.orMissing(it).name },
    deliverer = { to, from, text, onDropped -> getOrNull(to)?.deliverFromThread(from, text, onDropped) },
  )

  /** The folders in which agents are being started. A clean-up takes a folder from here before it removes it. */
  val folders = j3.worktrees.AgentFolders()

  private val sessions = SessionRegistry { id ->
    val thread = store.get(id) ?: error("Thread $id does not exist.")
    val agent = AgentDefinitions.orMissing(thread.agentId)
    ThreadSession(
      id, store, agent, scope,
      currentAgent = AgentDefinitions::byId,
      setup = { repository -> j3.actions.setupOf(ProjectActions.load(repository)) },
      copyPaths = { repository -> ProjectActions.load(repository).copyToWorktree },
      // The login shell's environment, as for agents: a script must find the same PATH as it would in a terminal.
      setupRunner = SetupRunner(runDir = { j3.J3Paths.run() }, environment = j3.agents.agentEnv()),
      ending = ending,
      folders = folders,
      knownModels = knownModels,
      keepsNotes = true,
      // The user's standing choice for a limit, as stored at the moment a turn ends; Pause and ask until the settings were read.
      onLimit = { j3.settings.J3SettingsService.getInstance().let { if (it.isLoaded) it.values.value.onLimit else j3.settings.OnLimit.PAUSE } },
      talk = talk,
    )
  }

  /** The session of [threadId]. Fails for a thread that does not exist or is being deleted: see [getOrNull]. */
  fun get(threadId: String): ThreadSession = sessions.get(threadId) ?: error("Thread $threadId is being deleted.")

  /** The session of [threadId]; null for a thread that is gone or is being deleted, which takes no new work. */
  fun getOrNull(threadId: String): ThreadSession? = if (store.get(threadId) == null) null else try { sessions.get(threadId) } catch (_: IllegalStateException) { null }

  fun closeAll() {
    closeEvery(sessions)
  }

  /** The folders in which agents run: those of the open sessions, and those that were let go and have not ended. */
  fun runningIn(): List<String> = sessions.all().mapNotNull { it.connectionFolder } + ending.folders()

  /** The ends of the agents that were let go, have not ended, and were started in a folder that [same] accepts. */
  fun endingIn(same: (folder: String) -> Boolean): List<java.util.concurrent.CompletableFuture<j3.agents.AgentEnd>> = ending.endsIn(same)

  fun close(threadId: String) {
    sessions.remove(threadId)?.close()
  }

  /**
   * Ends the thread's session and then removes the thread, off the caller's thread: stopping a turn and closing can
   * wait. Null when the thread is already being deleted. A thread whose session cannot be ended is not removed.
   */
  fun closeAndDelete(threadId: String): Job? {
    // Noted at once, on the caller's thread: from here the thread is not shown, not opened, and takes no work.
    // A thread with a worktree leaves a note of it: the worktree can then be cleaned up after the thread is gone.
    // A thread that asked this one a question it did not answer is told it is gone, once it is.
    return launchDeletion(scope, sessions, threadId, tellingAskers(store) { j3.worktrees.deleteRecording(store, j3.worktrees.LeftWorktrees(), it) }) { text ->
      store.append(threadId, j3.threads.TranscriptItem.Notice("delete-${System.nanoTime()}", text, isError = true))
    }
  }

  /** Whether the thread is on its way out: its session is being closed and the thread removed after it. */
  fun isDeleting(threadId: String): Boolean = sessions.isDeleting(threadId)

  /** The app is closing: stop every agent process and make sure nothing that was shown is missing from disk. */
  override fun dispose() {
    closeAll()
    talk.close()
    store.flushAll()
    homeLock.close()
  }

  companion object {
    fun getInstance(): ThreadSessions = service()
  }
}

/** Takes the lock on the home, or shows that another j3 holds it and ends the app. */
private object HomeGuard {
  private val refused = java.util.concurrent.atomic.AtomicBoolean(false)

  /**
   * The lock on [home]. When another j3 holds it, a dialog is shown, the app quits, and [j3.threads.HomeInUseException]
   * is thrown so that no store is made. Every later caller gets the exception too, and the dialog is shown once.
   */
  fun take(home: java.nio.file.Path): j3.threads.HomeLock {
    j3.threads.HomeLock.take(home)?.let { return it }
    if (refused.compareAndSet(false, true)) {
      val app = com.intellij.openapi.application.ApplicationManager.getApplication()
      app.invokeLater({
        com.intellij.openapi.ui.Messages.showErrorDialog(j3.threads.homeInUseMessage(home), "j3")
        app.exit(true, true, false)
      }, com.intellij.openapi.application.ModalityState.any())
    }
    throw j3.threads.HomeInUseException(home)
  }
}
