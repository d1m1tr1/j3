package j3.sessions

import com.intellij.openapi.components.Service
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.service
import j3.actions.ProjectActions
import j3.agents.AgentDefinitions
import j3.agents.AgentPrograms
import j3.review.ReviewComments
import j3.worktrees.SetupRunner
import j3.threads.HomeGuard
import j3.threads.ThreadStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import j3.threads.away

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

  /**
   * The names that the user gives threads, from every window. On the disk first. It is no change of the thread's work: its place and
   * "Continue at reset" stay (#99).
   */
  internal val nameSaves = j3.threads.NameSaves(
    scope, write = { id, name -> store.setTitle(id, name, talk.secretsOf(id)) },
    saved = { thread -> thread.nameToSend?.let { getOrNull(thread.id)?.sendTitleIfActive(it) } },
  )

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
    // Of the installed program that a check starts, as it is now.
    version = { id -> AgentPrograms.installed(id).second },
    adapter = { id -> j3.agents.adapterVersion(id) },
    folder = { j3.J3Paths.home().resolve("model-check") },
    adapterThere = { id -> AgentDefinitions.adapters.firstOrNull { it.agentId == id }?.let { it.shared.ready(j3.agents.agentEnv()) != null } ?: true },
    adapterFetched = { id -> AgentDefinitions.adapters.none { it.agentId == id && it.shipped } },
    check = { id, folder ->
      // Without its program nothing is started, and no login shell is asked for a check that nobody pressed.
      AgentDefinitions.byId(id)?.takeIf { AgentPrograms.installed(id).first is j3.agents.ProgramFound.There }?.let { definition ->
        // Only the agent's id goes to the log: it is j3's own word, never the agent's.
        j3.agents.checkModels({ s -> definition.connect(s) }, scope, folder, meta = j3.agents.modelCheckMeta(id),
                              said = { com.intellij.openapi.diagnostic.Logger.getInstance(ThreadSessions::class.java).info("j3 model check $id: $it") })
      }
    },
    // Antigravity: `agy models` of the installed program. No session.
    list = { id ->
      val ready = try { AgentPrograms.ready(id, again = false) } catch (_: j3.agents.ProgramProblem) { null }
      ready?.let { j3.agents.AgentProbe().modelsOf(id, it.env, it.program.path) }?.let { j3.agents.parseAgyModels(it) }
    },
  )

  private val ending = EndingAgents()

  /** The agents' messaging tools of every thread (plan phase 11 section 7c): the sockets, the counts, the cards. */
  val talk: j3.talk.TalkService = j3.talk.TalkService(
    store, j3.J3Paths.home(),
    agentName = { AgentDefinitions.orMissing(it).name },
    deliverer = sessionDeliverer(::getOrNull),
    browserAgentChanged = { j3.ui.web.browserAgentChanged(it) },
    browserTurnEnded = { thread, started -> j3.ui.web.browserTurnEnded(thread, started) },
    agentIdentity = { id -> AgentDefinitions.byId(id)?.let(::identityOf)?.copy(id = id) ?: j3.threads.AgentIdentity(id) },
    removed = { j3.workspaces.WorkspacesService.getInstance().removedFolders() },
    removedNow = { j3.projects.RemovedProjects().list().toSet() },
    starting = j3.talk.AGENTS_START_THREADS,
    starter = ThreadStarter(
      store, session = ::getOrNull,
      offered = {
        val hidden = j3.settings.J3SettingsService.getInstance().values.value.hiddenAgents.toSet()
        j3.settings.pickerChoices(AgentDefinitions.all().map { it.id to it.name }, j3.settings.AgentStatesService.getInstance().book.all.value, hidden, null).first
      },
      defaults = { project -> kotlinx.coroutines.runBlocking { j3.ui.chat.newThreadStart(store.list(), project) } },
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
    secondOpinions = { if (j3.talk.SECOND_OPINION_ENABLED) opinions else null },
    remind = { j3.settings.J3SettingsService.getInstance().values.value.remindTools },
    awake = { j3.settings.J3SettingsService.getInstance().values.value.keepAwake && !j3.power.KeepAwakeService.getInstance().cannot.value },
    // The project's own `origin` on github.com, and `gh` as for pull requests: in a dev home never the user's.
    waitRepo = { thread -> thread.projectPath.takeIf { it.isNotBlank() }?.let { j3.pulls.githubSlug(it) } },
    waitProbe = { repo, kind, target, boundTo -> j3.talk.ghWaitProbe(repo, kind, target, boundTo, ::runGh) },
    onDurableWaiting = { id -> getOrNull(id)?.drainDurableMessages() },
    issueRunner = ::runGhForIssues,
    projectBoardChoice = { project -> j3.settings.J3SettingsService.getInstance().values.value.projectBoards[project] },
    saveProjectBoard = { project, choice ->
      // Another board ends the permission in every thread of the project.
      val settings = j3.settings.J3SettingsService.getInstance()
      if (settings.values.value.projectBoards[project] != choice) {
        settings.change { it.copy(projectBoards = if (choice == null) it.projectBoards - project else it.projectBoards + (project to choice)) }
        store.clearProjectIssueGrants(project)
      }
    },
  )

  private fun runGhForIssues(args: List<String>, stdin: String?): Pair<j3.talk.GhCommandOutput?, j3.talk.GhFailure> {
    val (program, env) = ghNow() ?: return null to j3.talk.GhFailure.NOT_INSTALLED
    return j3.talk.runGhWithStdin(args, stdin, program, env = env)
  }

  /** `gh` on the PATH of the login shell, with that environment; in a dev home only the stand-in of this run. Null for none. */
  internal fun ghNow(): Pair<String, Map<String, String>>? {
    val env = j3.agents.agentEnv().let { own -> j3.pulls.pullsGhPath(j3.pulls.inDevHome(), j3.pulls.devGhNow())?.let { own + ("PATH" to it) } ?: own }
    return j3.agents.resolveCommand("gh", env["PATH"])?.let { it to env }
  }

  /** `gh` with [args], found on the PATH of the login shell; null when it is not there or does not answer. */
  private fun runGh(args: List<String>): j3.talk.GhCommandOutput? {
    val (program, env) = ghNow() ?: return null
    return j3.talk.runGhProcess(args, program, env = env)
  }

  /** The second opinions that agents ask their thread's reviewer for (#92). */
  internal val opinions: j3.review.SecondOpinions by lazy {
    j3.review.SecondOpinions(
      store, scope, ::getOrNull,
      fit = { thread -> thread.reviewer?.let { j3.review.reviewerFit(it, ::modesOf) } }, known = ::modesOf, secrets = talk::secretsOf,
      changes = { thread, of -> j3.review.opinionChanges(thread, of, if (thread.worktreePath != null) emptyList() else j3.repos.RepoService.getInstance().lists()[thread.projectPath].orEmpty()) },
    )
  }

  /** The modes that the last session of [agent] named; null for none, and for one whose modes are known by definition. Reads a file. */
  internal fun modesOf(agent: j3.agents.AgentDefinition): Set<j3.permissions.PermissionMode>? =
    if (agent.learnsModes) knownModels.modesOf(agent.id, agent.custom?.command) else null

  /** The folders in which agents are being started. A clean-up takes a folder from here before it removes it. */
  val folders = j3.worktrees.AgentFolders()

  /** The threads whose session was made: read with no lock, as phase 2 of a restart writes under the store's. */
  private val opened: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

  private val suggests = kotlinx.coroutines.flow.MutableStateFlow(false)

  /** The suggested next message (#91): the user's switch, and Codex, which j3 asks by itself. Off until the settings were read. */
  val suggesting: SuggestionHub = SuggestionHub(
    suggests,
    SuggestionRequests(
      mapOf("codex" to j3.agents.CodexSuggestion()),
      // Only what is known already: nobody is asked for it.
      limits = { id ->
        com.intellij.openapi.application.ApplicationManager.getApplication().getServiceIfCreated(j3.usage.AccountUsageService::class.java)
          ?.usage?.value?.firstOrNull { it.agent.equals(id, ignoreCase = true) }?.limits.orEmpty()
      },
      version = { id -> j3.agents.AgentPrograms.installed(id).second },
    ),
    switch = { j3.settings.J3SettingsService.getInstance().let { it.isLoaded && it.values.value.suggestNextMessage } },
  )

  /** Asks before j3 or a window closes in which a thread goes on in the terminal. */
  internal val visitExit = VisitExit({ store.list().mapNotNullTo(HashSet()) { it.visit?.takeIf { v -> v.state == j3.threads.VisitState.IN_TERMINAL }?.id } })

  private val windowsAsk = object : com.intellij.openapi.project.VetoableProjectManagerListener {
    override fun canClose(project: com.intellij.openapi.project.Project): Boolean = mayClose(project)
  }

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
      suggesting = suggesting,
      secondPrompts = { j3.settings.J3SettingsService.getInstance().let { it.isLoaded && it.values.value.steerAntigravity } },
      onSent = { agentId, threadId -> j3.settings.AgentVersionsService.getInstance().messageSent(agentId, threadId) },
    )
  }

  init {
    val settings = j3.settings.J3SettingsService.getInstance()
    settings.whenLoaded {
      scope.launch {
        settings.values.collect { now ->
          val before = suggests.value
          if (now.suggestNextMessage == before) return@collect
          suggests.value = now.suggestNextMessage
          if (now.suggestNextMessage) suggesting.requests?.switchedOn()
          // What is offered goes at once, and a request that runs is cancelled.
          else for (session in sessions.all()) session.suggestionsOff()
        }
      }
    }
    com.intellij.openapi.application.ApplicationManager.getApplication().addApplicationListener(
      QueueExit(count = { sessions.all().sumOf { it.queued.value.size } }), this,
    )
    com.intellij.openapi.application.ApplicationManager.getApplication().addApplicationListener(visitExit, this)
    com.intellij.openapi.project.ProjectManager.getInstance().addProjectManagerListener(windowsAsk)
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
    // A second opinion that was under way when j3 was closed ends now, and its asking thread hears of it.
    scope.launch(kotlinx.coroutines.Dispatchers.IO) {
      if (store.list().any { it.asked != null }) opinions.resume()
    }
    // The user's messages that waited when j3 was closed or was cut off go back into the message box. No session writes over them before.
    HeldSteers.shared.expect(store.list().map { it.id })
    scope.launch(kotlinx.coroutines.Dispatchers.IO) {
      val drafts = j3.ui.chat.Drafts()
      for (thread in store.list()) {
        try {
          HeldSteers.shared.restore(store, thread.id, drafts, comments, ThreadQuotes.shared, keepIds = sessions.existing(thread.id)?.heldOnDiskIds().orEmpty())
        }
        catch (e: Exception) {
          com.intellij.diagnostic.rethrowControlFlowException(e)
          com.intellij.openapi.diagnostic.Logger.getInstance(ThreadSessions::class.java).warn("j3: the messages that waited were not restored: ${e.javaClass.simpleName}")
        }
      }
    }
    // What j3 has to tell agents and an earlier run did not deliver goes out, once each, and the waits go on.
    scope.launch(kotlinx.coroutines.Dispatchers.IO) {
      // First the threads that were in a terminal when j3 was closed: their sessions take them back, and what waits for them goes after that.
      for (thread in store.list()) if (thread.away) getOrNull(thread.id)
      for (id in j3.talk.threadsWithStoredMessages(store)) {
        try {
          getOrNull(id)?.deliverStored()
        }
        catch (e: Exception) {
          com.intellij.diagnostic.rethrowControlFlowException(e)
          com.intellij.openapi.diagnostic.Logger.getInstance(ThreadSessions::class.java).warn("j3: what was stored for an agent was not given: ${e.javaClass.simpleName}")
        }
      }
      // The messages of other threads that waited when j3 was closed.
      for (thread in store.list()) try {
        if (j3.threads.ThreadWaitingMessages.read(store, thread.id).isNotEmpty()) getOrNull(thread.id)?.takeUpWaiting({ left -> talk.goneAfterStart(left.fromId, thread.id) }) { left -> talk.facts(left.fromId) }
      }
      catch (e: Exception) {
        com.intellij.diagnostic.rethrowControlFlowException(e)
        com.intellij.openapi.diagnostic.Logger.getInstance(ThreadSessions::class.java).warn("j3: the messages that waited for a thread were not given: ${e.javaClass.simpleName}")
      }
      talk.resumeWaits()
      // Last: it can ask GitHub whether a change was made that j3 did not hear the end of.
      talk.issueDesk.recover()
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

  /** The thread was settled: the queue of its session, when it has one, keeps nothing that ended with that. */
  internal fun settled(threadId: String) { sessions.existing(threadId)?.dropOwnThatEnded() }

  /** Why the thread [threadId] cannot go on in the terminal now; null when it can. For a menu: no session is made for it, and what only a session knows is asked again at the start. Not for the UI thread. */
  internal fun visitRefusal(threadId: String): VisitRefusal? {
    val thread = store.get(threadId)?.takeUnless { sessions.isDeleting(threadId) } ?: return VisitRefusal.CLOSED
    val session = sessions.existing(threadId) ?: return visitRefusal(thread, VisitLink.shared)
    return session.visitRefusal()
  }

  /** Whether the window of [project] may close: the user is asked while a thread is in a terminal there. On the UI thread. */
  internal fun mayClose(project: com.intellij.openapi.project.Project): Boolean =
    visitExit.mayClose(project.getServiceIfCreated(j3.ui.panel.ThreadTerminals::class.java)?.visitsHere().orEmpty())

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

  /** The program of the agent [agentId] can be another one now: what a thread says of the one before is looked at again. */
  suspend fun programChanged(agentId: String): Unit = sessions.all().forEach { it.programChanged(agentId) }

  /** For the dev commands: the sessions that were made. */
  internal fun allForDev(): List<ThreadSession> = sessions.all()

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
    com.intellij.openapi.project.ProjectManager.getInstance().removeProjectManagerListener(windowsAsk)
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

  override fun deliverMessage(to: String, from: j3.talk.ThreadFacts, text: String, onDropped: () -> Unit): j3.talk.Deliverer.Received? =
    session(to)?.receiveFromThread(from, text, onDropped)

  override fun standing(to: String, id: String): j3.talk.Standing? = session(to)?.standing(id)

  override fun replace(to: String, id: String, sender: String, text: String): Boolean = session(to)?.replaceWaiting(id, sender, text) == true

  override fun <T> whileAgentIs(to: String, agent: j3.threads.AgentIdentity, give: () -> T): j3.talk.Deliverer.Held<T>? =
    session(to)?.whileAgentIs(agent, give)

  override fun deliverNote(to: String, from: j3.talk.ThreadFacts, text: String, onWritten: () -> Unit): Boolean? =
    session(to)?.deliverFromThread(from, text, onDropped = {}, note = true, onAccepted = onWritten)
}
