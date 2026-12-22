package j3.sessions

import com.intellij.openapi.components.Service
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.service
import j3.actions.ProjectActions
import j3.agents.AgentDefinitions
import j3.review.ReviewComments
import j3.worktrees.SetupRunner
import j3.threads.HomeGuard
import j3.threads.ThreadStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The app's one [ThreadStore] and the live session of each thread that has been used since the app started. */
@Service(Service.Level.APP)
class ThreadSessions(private val scope: CoroutineScope) : Disposable {
  init {
    // Before the store is made: without the home, another j3 on it would find these threads running and mark them failed.
    HomeGuard.ensureOwned()
  }

  /** There must be exactly one store per app: a second one would treat running threads as interrupted. */
  val store: ThreadStore = ThreadStore().also { store ->
    // Every write of every conversation goes through the store: what a call or the end of a turn can have changed is told here, once.
    store.onItem = { id, before, now -> j3.changes.askOf(before, now)?.let { why -> store.get(id)?.let { j3.changes.FolderAsks.getInstance().ask(it.workDir, why) } } }
    store.onThread = { before, now -> j3.changes.askOf(before, now)?.let { j3.changes.FolderAsks.getInstance().ask(now.workDir, it) } }
  }

  /** The review comments waiting to be sent, for all threads. */
  val comments: ReviewComments = ReviewComments()

  /** The changed files marked as viewed, for all threads. */
  val viewed: j3.review.ViewedMarks = j3.review.ViewedMarks()

  /** What each agent listed the last time it ran, for the picker of a thread that has not started. */
  val knownModels = j3.agents.KnownModels()

  /**
   * The checks of the agents' models before their first thread (part 46): a session with no prompt in one fixed
   * folder of the j3 home, at most once a day per agent, again on a new version of the agent and on Check Again.
   * Antigravity is checked by `agy models` instead, never by a session.
   */
  val modelChecks = j3.agents.ModelChecks(
    scope, knownModels,
    // Asked of the stored program now, with `--version` alone: the program that a check starts. A version that a
    // page found can be of a program that the page holds and did not store.
    version = { id -> j3.agents.AgentProbe().version(id, j3.agents.agentEnv(), j3.settings.programOf(j3.settings.J3SettingsService.getInstance().values.value.agentPrograms, id)) },
    adapter = { id -> j3.agents.adapterVersion(id) },
    folder = { j3.J3Paths.home().resolve("model-check") },
    check = { id, folder ->
      AgentDefinitions.byId(id)?.let { definition ->
        // Only the agent's id goes to the log: it is j3's own word, never the agent's.
        j3.agents.checkModels({ s -> definition.connect(s) }, scope, folder, meta = j3.agents.modelCheckMeta(id),
                              said = { com.intellij.openapi.diagnostic.Logger.getInstance(ThreadSessions::class.java).info("j3 model check $id: $it") })
      }
    },
    // Antigravity: `agy models` of the stored program, with the same environment as the version above. No session.
    list = { id -> j3.agents.AgentProbe().modelsOf(id, j3.agents.agentEnv(), j3.settings.programOf(j3.settings.J3SettingsService.getInstance().values.value.agentPrograms, id))?.let { j3.agents.parseAgyModels(it) } },
  )

  private val ending = EndingAgents()

  /** The agents' messaging tools of every thread (plan phase 11 section 7c): the sockets, the counts, the cards. */
  val talk: j3.talk.TalkService = j3.talk.TalkService(
    store, j3.J3Paths.home(),
    agentName = { AgentDefinitions.orMissing(it).name },
    deliverer = sessionDeliverer(::getOrNull),
    browserAgentChanged = { j3.ui.web.browserAgentChanged(it) },
    agentIdentity = { id -> AgentDefinitions.byId(id)?.let(::identityOf)?.copy(id = id) ?: j3.threads.AgentIdentity(id) },
    removed = { j3.workspaces.WorkspacesService.getInstance().removedFolders() },
    removedNow = { j3.projects.RemovedProjects().list().toSet() },
    starting = j3.talk.AGENTS_START_THREADS,
    starter = ThreadStarter(
      store, session = ::getOrNull,
      offered = {
        val hidden = j3.settings.J3SettingsService.getInstance().values.value.hiddenAgents.toSet()
        j3.settings.pickerChoices(AgentDefinitions.all().map { it.id to it.name }, j3.settings.AgentStatesService.getInstance().states.checks.value, hidden, null).first
      },
      defaults = { project ->
        // Once the settings file was read: a thread must not start on the defaults by accident.
        val chosen = kotlinx.coroutines.runBlocking { j3.settings.J3SettingsService.getInstance().loadedValues().defaults }
        j3.ui.chat.newThreadDefaults(store.list(), project, AgentDefinitions.all().map { it.id }.toSet(), chosen = chosen)
      },
    ),
    // `stop_thread`: the running turn of a thread that the caller started, stopped without a question.
    stopper = { id -> getOrNull(id)?.stopRunningTurn() ?: false },
    canStop = ::canStopTurn,
    artifactsEnabled = true,
    artifactHosts = { j3.settings.J3SettingsService.getInstance().values.value.artifactHosts },
    notesEnabled = true,
    approveNotes = ::approveNotes,
    notesBusy = ::notesEditorBusy,
    notesChanged = { path ->
      com.intellij.openapi.vfs.LocalFileSystem.getInstance().findFileByPath(path.toString())?.let {
        com.intellij.openapi.vfs.VfsUtil.markDirtyAndRefresh(false, false, false, it)
      }
    },
    browserEnabled = { j3.ui.web.browserEnabled() },
    browserTurn = ::currentBrowserTurn,
    decisionLease = ::decisionLease,
    browserCall = { thread, operation, tab, command, valid, gate -> j3.ui.web.browserCall(thread, operation, tab, command, gate, valid) },
    browserConfirm = { thread, origin, private -> j3.ui.web.confirmAgentSite(thread, origin, private) },
  )

  /** The folders in which agents are being started. A clean-up takes a folder from here before it removes it. */
  val folders = j3.worktrees.AgentFolders()

  /** The threads whose session was made: read with no lock, as phase 2 of a restart writes under the store's. */
  private val opened: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

  private val sessions = SessionRegistry { id ->
    opened += id
    val thread = store.get(id) ?: error("Thread $id does not exist.")
    val agent = AgentDefinitions.orMissing(thread.agentId)
    ThreadSession(
      id, store, agent, scope,
      currentAgent = AgentDefinitions::byId,
      setup = { repository -> j3.actions.setupOf(ProjectActions.load(repository)) },
      copyPaths = { repository -> ProjectActions.load(repository).copyToWorktree },
      // The login shell's environment, as for agents: a script must find the same PATH as it would in a terminal.
      setupRunner = SetupRunner(runDir = { j3.J3Paths.run() }, environment = { j3.agents.agentEnv() }),
      ending = ending,
      folders = folders,
      knownModels = knownModels,
      keepsNotes = true,
      filesChanged = { j3.changes.FolderAsks.getInstance().ask(it, j3.changes.AskWhy.J3_WROTE) },
      // The user's standing choice for a limit, as stored at the moment a turn ends; Pause and ask until the settings were read.
      onLimit = { j3.settings.J3SettingsService.getInstance().let { if (it.isLoaded) it.values.value.onLimit else j3.settings.OnLimit.PAUSE } },
      talk = talk,
    )
  }

  init {
    com.intellij.openapi.application.ApplicationManager.getApplication().addApplicationListener(
      QueueExit(count = { sessions.all().sumOf { it.queued.value.size } }), this,
    )
    // Below [sessions]: the notes that a quit or a crash lost are given once, off the UI thread.
    scope.launch(kotlinx.coroutines.Dispatchers.IO) {
      try {
        talk.noteMissed()
      }
      catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        com.intellij.openapi.diagnostic.Logger.getInstance(ThreadSessions::class.java).warn("j3 talk: the notes left from before were not given: ${e.javaClass.simpleName}")
      }
    }
    // Phase 2 of the restart (#79 Call 8), off the UI thread: the counts of live work are rebuilt from the
    // transcripts, and each thread with running work gets its session, which finds out what still runs.
    scope.launch(kotlinx.coroutines.Dispatchers.IO) {
      try {
        for (id in restoreLiveCounts(store) { it in opened }) getOrNull(id)
      }
      catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        com.intellij.openapi.diagnostic.Logger.getInstance(ThreadSessions::class.java).warn("j3: the live work of the threads was not looked at again: ${e.javaClass.simpleName}")
      }
    }
  }

  /** The session of [threadId]. Fails for a thread that does not exist or is being deleted: see [getOrNull]. */
  fun get(threadId: String): ThreadSession = sessions.get(threadId) ?: error("Thread $threadId is being deleted.")

  /** The session of [threadId]; null for a thread that is gone or is being deleted, which takes no new work. */
  fun getOrNull(threadId: String): ThreadSession? = if (store.get(threadId) == null) null else try { sessions.get(threadId) } catch (_: IllegalStateException) { null }

  private fun canStopTurn(id: String): Boolean = !sessions.isDeleting(id) && sessions.existing(id)?.canStopRunningTurn == true

  private suspend fun approveNotes(id: String, prompt: Long, section: String, text: String, append: Boolean): Boolean =
    sessions.existing(id)?.approveNotesEdit(prompt, section, text, append) == true

  private fun notesEditorBusy(path: java.nio.file.Path): Boolean {
    val file = com.intellij.openapi.vfs.LocalFileSystem.getInstance().findFileByPath(path.toString()) ?: return false
    val documents = com.intellij.openapi.fileEditor.FileDocumentManager.getInstance()
    if (documents.getCachedDocument(file)?.let(documents::isDocumentUnsaved) == true) return true
    return com.intellij.openapi.project.ProjectManager.getInstance().openProjects.any {
      it.getServiceIfCreated(j3.ui.files.NotesTabs::class.java)?.platformMaySave(file.path) == false
    }
  }

  private fun decisionLease(threadId: String, prompt: Long): () -> Boolean {
    val session = sessions.existing(threadId)
    return { session?.acceptsDecision(prompt) == true }
  }

  private fun currentBrowserTurn(threadId: String): Long? = sessions.existing(threadId)?.browserTurn

  fun closeAll() {
    closeEvery(sessions)
  }

  /**
   * Waits until every agent that was closed has ended, with the group it leads, for at most [limitMs] in all. True when
   * all ended in time. The ends are waited for together: the time does not grow with the number of agents.
   */
  fun awaitEnded(limitMs: Long): Boolean = awaitAllEnds(ending.endsIn { true }, limitMs)

  /** The folders in which agents run: those of the open sessions, and those that were let go and have not ended. */
  fun runningIn(): List<String> = sessions.all().mapNotNull { it.connectionFolder } + ending.folders()

  internal fun hasPreviewWork(id: String) = sessions.all().any { it.hasPreviewWork(id) }

  /** The folders of the agents that follow a background command or a subagent. Makes no session. */
  fun followingIn(): Set<String> = sessions.all().filter { it.followedTasks.isNotEmpty() }.mapNotNullTo(HashSet()) { it.connectionFolder }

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
    // The processes of the agents must not outlive the app. The wait is bounded by the time a stop takes at most.
    awaitEnded(j3.agents.acp.STOP_LIMIT_MS)
    talk.close()
    store.flushAll()
  }

  companion object {
    fun getInstance(): ThreadSessions = service()
  }
}

/**
 * The [j3.talk.Deliverer] over the sessions that [session] gives. A note counts as written only when its session
 * took it into the conversation: one that waits in the queue is lost if j3 quits.
 */
fun sessionDeliverer(session: (String) -> ThreadSession?): j3.talk.Deliverer = object : j3.talk.Deliverer {
  override fun deliver(to: String, from: j3.talk.ThreadFacts, text: String, onDropped: () -> Unit, note: Boolean): Boolean? =
    session(to)?.deliverFromThread(from, text, onDropped, note)

  override fun <T> whileAgentIs(to: String, agent: j3.threads.AgentIdentity, give: () -> T): j3.talk.Deliverer.Held<T>? =
    session(to)?.whileAgentIs(agent, give)

  override fun deliverNote(to: String, from: j3.talk.ThreadFacts, text: String, onWritten: () -> Unit): Boolean? =
    session(to)?.deliverFromThread(from, text, onDropped = {}, note = true, onAccepted = onWritten)
}
