package j3.ui.panel

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowManager
import j3.actions.ProjectActions
import j3.changes.ChangesReader
import j3.agents.AgentDefinitions
import j3.sessions.ThreadSessions
import j3.threads.Scratch
import j3.ui.chat.ThreadVirtualFile
import j3.worktrees.WorktreeManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import j3.usage.usageLines
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import j3.ui.right.RightPanelController
import j3.ui.windows.J3Window
import j3.ui.windows.folderReads

/** Follows the selected thread tab and keeps the panel's facts about it (scripts, what is unsaved) up to date. */
@OptIn(FlowPreview::class)
@Service(Service.Level.PROJECT)
internal class ThreadPanelController(private val project: Project, private val scope: CoroutineScope) {
  private val sessions get() = ThreadSessions.getInstance()

  /** The thread of the tab in front, kept while a file or a diff is in front: what the tabs say, before the project chooser is asked. */
  private val tabThread = MutableStateFlow<String?>(null)

  /**
   * The thread the windows are about: [tabThread] while it is the place under the project chooser
   * ([j3.repos.frontIsPlace]), else none. With the chooser on another project the windows show that project.
   */
  private val placeSelection = j3.repos.PlaceSelection()

  /** The thread of [placeSelection], for the windows that follow it. */
  private val selected: kotlinx.coroutines.flow.Flow<String?> = placeSelection.current.map { it.thread }.distinctUntilChanged()

  /** The thread the windows are about, for a view that follows it; null for none. */
  val selection: kotlinx.coroutines.flow.Flow<String?> get() = selected

  /** The thread of [placeSelection] at this moment. */
  private fun selectedNow(): String? = placeSelection.current.value.thread

  /** Whether the thread with this folder as its project has no project, as the file system said once. */
  private val scratchOf = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
  // Declared up here because the listeners started below use it straight away.
  private val _visible = MutableStateFlow<String?>(null)

  /** Where the store is told which thread was looked at: one at a time, off the UI thread. */
  private val looks = ThreadLooks(sessions.store, scope) { _visible.value }
  private val _title = MutableStateFlow(j3.ui.toolbarTitle(null))
  private val _state = MutableStateFlow<ThreadPanelState?>(null)
  val state: StateFlow<ThreadPanelState?> = _state

  /** What was picked in Changes and Files for each thread. Declared before `init`, whose coroutines use it. */
  val right = RightPanelController { showToolWindow(J3Window.CHANGES.id) }

  // Declared before `init`, whose coroutines use it.
  private val _runBar = MutableStateFlow<j3.ui.RunBar?>(null)

  /** The run widget of the selected thread, for the title bar. Kept so that the bar reads nothing else on the UI thread. */
  val runBar: StateFlow<j3.ui.RunBar?> = _runBar

  // Two coroutines publish: the one that follows the threads and the one that follows the clock. Reading a thread
  // and publishing what was read is one step, so an older reading is never published over a newer one.
  private val runBarLock = Any()

  private fun publishRunBar(threadId: String?) {
    val changed = synchronized(runBarLock) {
      val thread = threadId?.let { sessions.store.get(it) }?.takeIf { !sessions.isDeleting(it.id) }
      val made = thread?.let { j3.ui.runWidget(it) }?.let { j3.ui.RunBar(thread.id, it) }
      // Only for the thread that is still selected: another one may have been selected while this was made.
      (selectedNow() == threadId && _runBar.value != made).also { if (it) _runBar.value = made }
    }
    com.intellij.ide.ActivityTracker.getInstance().inc()
    // The bar is told now: the platform asks by itself only after a while, and after a long while with another application in front.
    if (changed) scope.launch(Dispatchers.EDT + com.intellij.openapi.application.ModalityState.any().asContextElement()) { if (!project.isDisposed) j3.ui.runBarChanged() }
  }

  /** The popup of the run widget, read off the UI thread and handed to [then] on it. */
  fun runRows(then: (List<j3.ui.RunRow>) -> Unit) {
    scope.launch(Dispatchers.IO) {
      val rows = j3.ui.runMenu(j3.projects.shownThreads(sessions.store.list()).filter { !sessions.isDeleting(it.id) })
      withContext(Dispatchers.EDT + com.intellij.openapi.application.ModalityState.any().asContextElement()) { then(rows) }
    }
  }

  /** The tool windows that are on screen. A hidden window has nothing read for it. Declared before `init`. */
  private val shownWindows = MutableStateFlow<Set<J3Window>>(emptySet())

  /** The threads that have a diff tab on screen. Declared before `init`. */
  private val diffTabs = MutableStateFlow<Set<String>>(emptySet())

  /** Says that the diff tab of [threadId] came on screen or left it: the list of its scope is read for it while it is there. */
  fun diffTabShown(threadId: String, shown: Boolean) {
    diffTabs.update { if (shown) it + threadId else it - threadId }
  }

  /** Brings the diff tab of [threadId] to the front. It shows the file that is chosen for the thread in Changes. */
  fun openDiffTab(threadId: String) {
    scope.launch(Dispatchers.IO) {
      // The store is asked off the UI thread; the tab is opened on it.
      if (sessions.store.get(threadId) == null) return@launch
      withContext(Dispatchers.EDT) { if (!project.isDisposed) project.service<j3.ui.diff.DiffTabs>().open(threadId) }
    }
  }

  private fun readShownWindows() {
    val manager = ToolWindowManager.getInstance(project)
    shownWindows.value = J3Window.entries.filterTo(HashSet()) { manager.getToolWindow(it.id)?.isVisible == true }
  }

  /** What git and the disk said about the folder of one thread. */
  private class FolderFacts(
    val threadId: String, val actions: ProjectActions?, val status: j3.worktrees.WorktreeStatus?,
    val changes: j3.changes.ThreadChanges?, val uncommitted: j3.changes.ThreadChanges?, val turns: Int, val reads: Long,
    val branch: j3.git.BranchState? = null,
    val snapshots: List<SnapshotFacts>? = null, val repository: Boolean = true,
    /** The changes of the last turn, and the number of the snapshot they were read from. */
    val thisTurn: j3.changes.ThreadChanges? = null, val thisTurnOf: Int? = null,
    /** The folder those changes were read in. */
    val thisTurnIn: String? = null,
    /** The folder of the thread when all of this was read. */
    val folder: String? = null,
    /** The branch the folder is on, read for a thread that has no branch of its own. */
    val headBranch: String? = null,
    /** The branch that the scope Branch compares with, what the thread's branch has that it lacks, and the commit the folder is at. */
    val branchBase: String? = null, val branchScope: j3.changes.ThreadChanges? = null, val head: String? = null,
    /** The marked files that are still what they were. */
    val viewed: Set<String> = emptySet(),
    /** For a folder of several repositories: what is uncommitted in each, and the repositories. */
    val repoChanges: List<j3.changes.RepoChanges>? = null, val repos: List<j3.repos.Repo> = emptyList(),
    /** For a folder that is itself a repository: what is uncommitted in each other repository of its place, and its own moved pointers. */
    val others: List<j3.changes.RepoChanges> = emptyList(), val ownPointers: List<j3.changes.PointerMove> = emptyList(),
  )

  /**
   * The repositories of the place of [thread]: those of its worktree, as they were read when its tab opened, and
   * for a thread in the project folder those of its project.
   */
  private fun placeRepos(thread: j3.threads.J3Thread): List<j3.repos.Repo> {
    val known = j3.repos.RepoService.getInstance()
    return if (thread.worktreePath != null) known.worktreeRepos.value[thread.id].orEmpty().filter { it.root == thread.worktreePath || it.root.startsWith(thread.worktreePath + "/") }
           else known.lists()[thread.projectPath].orEmpty()
  }

  /**
   * The files of [thread] that are marked as viewed and still are what they were. Only the marked files are read.
   * A mark of a file that is something else now is deleted. Reads the disk: not for the UI thread.
   */
  private fun viewedOf(thread: j3.threads.J3Thread): Set<String> {
    val saved = sessions.viewed.marks(thread.id)
    if (saved.isEmpty()) return emptySet()
    val folder = java.nio.file.Path.of(thread.workDir)
    // A file is read again only when the system says it changed: most looks at the folder read no file.
    val now = saved.keys.associateWith { fingerprints.of(folder, it) }
    val stale = j3.review.viewedStale(saved, now)
    // Only the marks that were judged: a mark made again while the files were read stays.
    if (stale.isNotEmpty()) sessions.viewed.forget(thread.id, saved.filterKeys { it in stale })
    return j3.review.viewedNow(saved, now)
  }

  /** The fingerprints of the marked files, kept between the reads of the folder. */
  private val fingerprints = j3.review.Fingerprints()

  /**
   * Marks the file at [path] of the thread [threadId] as viewed, or takes the mark back, and reads the folder again.
   * The mark holds for the bytes the file has now. A file that cannot be read is not marked, and Changes says so.
   */
  fun setViewed(threadId: String, path: String, viewed: Boolean) {
    scope.launch(Dispatchers.IO) {
      val thread = sessions.store.get(threadId) ?: return@launch
      if (!viewed) sessions.viewed.unmark(threadId, path)
      else {
        val now = j3.review.fingerprint(java.nio.file.Path.of(thread.workDir), path)
        when {
          now == null -> right.choose(threadId) { it.copy(notice = "$path cannot be read, or is too large, so it is not marked as viewed.") }
          // Not for a thread that was deleted while the file was read: its folder of marks would come back.
          sessions.store.get(threadId) == null || sessions.isDeleting(threadId) -> return@launch
          else -> sessions.viewed.mark(threadId, path, now)
        }
      }
      refresh()
    }
  }

  /**
   * The branch that the scope Branch compares [thread] with. A name is looked up as a branch before it counts. A
   * thread that waits for its worktree has no branch of its own yet: its folder is still the project's.
   */
  private fun branchBaseOf(reader: ChangesReader, thread: j3.threads.J3Thread): String? {
    if (thread.wantsWorktree && thread.worktreePath == null) return null
    val recorded = thread.baseBranch
    val known = reader.localBranches(thread.workDir, listOfNotNull(recorded))
    // The project's checkout is asked only when the recorded branch does not answer.
    val project = if (recorded in known || thread.branch == null) null else reader.branchOf(thread.projectPath)
    val local = known + reader.localBranches(thread.workDir, listOfNotNull(project))
    return j3.ui.right.branchBase(recorded, thread.branch, project, local)
  }

  /** What the transcript of [threadId] says about the snapshot from before its last turn. */
  private fun turnSnapshotOf(threadId: String): j3.changes.TurnSnapshot {
    // The transcript first: a message that is in it belongs to a turn that the thread's record already shows.
    val items = sessions.store.peekTranscript(threadId)
    return j3.changes.turnSnapshot(items, sessions.store.get(threadId)?.turnStartedAt != null)
  }

  /** The thread and snapshot for which the folder was last asked to be read again. Used by the one coroutine that makes the state. */
  private var askedTurn: Pair<String, Int>? = null

  /** How many files differ between two snapshots, by their commits: a commit never changes. */
  private val snapshotCounts = java.util.concurrent.ConcurrentHashMap<String, Int>()

  /** The snapshots of [thread], oldest first, with what changed up to each of the ones that are listed. Runs git. */
  private fun snapshotFacts(thread: j3.threads.J3Thread): List<SnapshotFacts> {
    val snapshots = j3.checkpoints.Checkpoints(thread.id, java.nio.file.Path.of(thread.workDir))
    val all = snapshots.list()
    if (snapshotCounts.size > 2_000) snapshotCounts.clear()
    val listedFrom = all.size - SNAPSHOT_ROWS
    return all.mapIndexed { at, snapshot ->
      val before = all.getOrNull(at - 1)
      val changed = if (before == null || at < listedFrom) null else snapshotCounts.getOrPut("${before.commit}..${snapshot.commit}") { snapshots.changedPaths(before, snapshot).size }
      SnapshotFacts(snapshot.index, snapshot.label, snapshot.takenAt, changed)
    }
  }

  /** The pushes of the threads. Declared before `init`, whose coroutines use it. */
  val pushes = j3.git.Pushes({ workDir, branch -> j3.git.pushPlan(workDir, branch) }, { workDir, branch, address -> j3.git.pushBranch(workDir, branch, address) })

  /** The commits of the threads, made with the user's own git. Declared before `init`, whose coroutines use it. */
  val commits = j3.git.Commits(
    commitExpecting = { workDir, selection, message, amend, base, expectedHead -> j3.git.commitFiles(workDir, selection, message, amend, base, expectedHead = expectedHead) },
    commit = { workDir, selection, message, amend, base -> j3.git.commitFiles(workDir, selection, message, amend, base) },
  )

  /** Counts the ticks of Amend: what is read of a last commit is taken by the tick that asked for it alone. */
  private val amendTicks = java.util.concurrent.atomic.AtomicLong()

  /** The folders where a turn of a thread runs now. Asks the store: not for the UI thread. */
  private fun busyFolders(): Set<String> =
    sessions.store.list().filter { it.state == j3.threads.ThreadState.WORKING || it.state == j3.threads.ThreadState.WAITING }.mapTo(HashSet()) { it.workDir }

  /** The merges of the threads into their base branches, made with the user's own git. Declared before `init`, whose coroutines use it. */
  val merges = j3.git.Merges(
    { workDir, branch, base ->
      val busy = busyFolders()
      j3.git.readMergeFacts(workDir, branch, base, busy, turnRunsHere = workDir in busy)?.let { j3.git.mergePlan(it) }
      ?: j3.git.MergePlan.Refused("j3 could not read the branches, so it did not merge.")
    },
    { plan ->
      try {
        j3.git.mergeBranch(plan, ::busyFolders, { plan.facts.workDir in busyFolders() })
      }
      finally {
        // Also a merge that was refused or stopped can have written into the checkout of the base.
        plan.facts.baseFolder?.let { filesChanged(it) }
      }
    },
  )

  /** The commits each thread made in the repositories that are not its own. Declared before `init`. */
  private val ownCommits = j3.ui.right.OwnCommits()

  private val _amends = MutableStateFlow<Map<String, j3.ui.right.AmendView>>(emptyMap())

  /** What is known of the last commit of each thread that has Amend ticked. */
  val amends: StateFlow<Map<String, j3.ui.right.AmendView>> = _amends

  private val _generates = MutableStateFlow<Map<String, j3.ui.right.GenerateView>>(emptyMap())

  /** What `Generate` of each thread shows: running, the message offered, or why none came. In memory only. */
  val generates: StateFlow<Map<String, j3.ui.right.GenerateView>> = _generates

  /** The agent a press of `Generate` asks for a thread; a seam for the dev command, which hands the Replay agent's in. */
  internal var generateAgent: (j3.threads.J3Thread) -> j3.agents.AgentDefinition? = { j3.agents.AgentDefinitions.byId(it.agentId) }

  /** The one-off asking of an agent; a seam for the dev command. */
  internal var askOnce: suspend (j3.agents.AgentDefinition, String) -> j3.sessions.OneOffAnswer = { agent, prompt -> j3.sessions.askOnce(agent, prompt) }

  /** Whether the agent of [threadId] can be asked: it is known, and was not found missing. */
  fun generateReady(threadId: String): Boolean {
    val thread = sessions.store.get(threadId) ?: return false
    if (generateAgent(thread) == null) return false
    val check = j3.settings.AgentStatesService.getInstance().states.checks.value[thread.agentId] as? j3.settings.AgentCheck.Known ?: return true
    return check.state.found
  }

  /**
   * The user pressed `Generate` for [threadId]: the change of [selection] is read in the folder of the thread, or in
   * the repository at [root] of its place, and the thread's agent is asked once in a session of its own (ruling 9).
   * The message fills the box only when the box is as it was at the press; else it is offered beside it (ruling 10).
   * One run per thread at a time.
   */
  fun generate(threadId: String, selection: j3.git.CommitSelection, root: String? = null) {
    val thread = sessions.store.get(threadId)?.takeIf { !Scratch.isScratch(it.projectPath) } ?: return
    val agent = generateAgent(thread) ?: return
    val boxAtPress = right.commitDraftOf(threadId).message
    val running = j3.ui.right.GenerateView(j3.git.GenerateState.Running(System.currentTimeMillis()), agent.name, selection.paths.size, root, selection.paths, boxAtPress = boxAtPress)
    var started = false
    _generates.update { if (it[threadId]?.state is j3.git.GenerateState.Running) it else { started = true; it + (threadId to running) } }
    if (!started) return
    scope.launch(Dispatchers.IO) {
      var outcome: j3.ui.right.GenerateOutcome = j3.ui.right.GenerateOutcome.Failed(j3.sessions.ONE_OFF_NOT_STARTED)
      try {
        val folder = if (root == null) thread.workDir else namedRepo(thread, root)
        val signedIn = (j3.settings.AgentStatesService.getInstance().states.checks.value[thread.agentId] as? j3.settings.AgentCheck.Known)?.state?.signedIn
        outcome = when {
          folder == null -> j3.ui.right.GenerateOutcome.Failed("this repository is not among those of the thread any more")
          signedIn == false -> j3.ui.right.GenerateOutcome.Failed(j3.git.GENERATE_NOT_SIGNED_IN)
          else -> j3.ui.right.generateMessage({ j3.ui.right.readChange(folder, selection) }, { askOnce(agent, it) }, boxAtPress, { right.commitDraftOf(threadId).message })
        }
      }
      finally {
        // Kept with the repository and the files it was asked for. The commit area puts it into the box only while it
        // names those, and the box is blank as at the press ([j3.ui.right.generatedShow]); else it is offered.
        val view = when (val done = outcome) {
          is j3.ui.right.GenerateOutcome.Put -> running.copy(state = j3.git.GenerateState.Offered(done.text), fill = true)
          is j3.ui.right.GenerateOutcome.Offer -> running.copy(state = j3.git.GenerateState.Offered(done.text))
          is j3.ui.right.GenerateOutcome.Failed -> running.copy(state = j3.git.GenerateState.Failed(done.reason))
        }
        _generates.update { if (it[threadId] === running) it + (threadId to view) else it }
      }
    }
  }

  /** A generated message the commit area found to go into the box: put in one step with the look at the box, else left offered. */
  fun fillGenerated(threadId: String, root: String?, paths: List<String>) {
    val view = _generates.value[threadId] ?: return
    val text = (view.state as? j3.git.GenerateState.Offered)?.text ?: return
    // Only into the box of the repository and the files it was asked for, as the commit area names them now.
    if (!view.fill || view.root != root || view.paths != paths) return
    val put = right.putGenerated(threadId, view.boxAtPress, text)
    _generates.update { if (it[threadId] !== view) it else if (put) it - threadId else it + (threadId to view.copy(fill = false)) }
  }

  /**
   * The agents that may review a thread of [threadAgent]: found and not known to be signed out. The Replay agent
   * reviews only a Replay thread, and then it is the only one: no real agent is ever started from a dev thread.
   */
  /** The agent that reviews for a thread of [threadAgent]: the one chosen in Settings, else a ready one; null for none. */
  fun reviewerFor(threadAgent: String): j3.agents.AgentDefinition? =
    j3.review.reviewerFor(threadAgent, j3.settings.J3SettingsService.getInstance().values.value.reviewerAgent, reviewers(threadAgent))?.let { j3.agents.AgentDefinitions.byId(it) }

  private fun reviewers(threadAgent: String): List<String> {
    if (threadAgent == j3.agents.AgentDefinitions.replay.id) return listOf(threadAgent)
    val checks = j3.settings.AgentStatesService.getInstance().states.checks.value
    return j3.agents.AgentDefinitions.all().map { it.id }.filter { id ->
      id != j3.agents.AgentDefinitions.replay.id && j3.review.readyToReview((checks[id] as? j3.settings.AgentCheck.Known)?.state)
    }
  }

  /** The Review button for [threadId] with [files] in the scope the list shows, said in [scopeWords]; and the review that is open, when one is. */
  fun reviewButton(threadId: String, files: Int, scopeWords: String, scope: j3.ui.right.ChangeScope = j3.ui.right.ChangeScope.UNCOMMITTED): j3.review.ReviewButton {
    val thread = sessions.store.get(threadId) ?: return j3.review.ReviewButton(false, j3.review.REVIEW_NOTHING)
    j3.review.reviewOffered(scope, thread.isReview).second?.let { return j3.review.ReviewButton(false, it) }
    val open = j3.review.openReview(sessions.store.list(), threadId)
    val reviewer = j3.review.reviewerFor(thread.agentId, j3.settings.J3SettingsService.getInstance().values.value.reviewerAgent, reviewers(thread.agentId))
    return j3.review.reviewButton(files, reviewer, reviewer?.let { j3.agents.AgentDefinitions.byId(it)?.name }, scopeWords, open != null)
  }

  /**
   * The user pressed Review for [threadId]: the review that is open comes to the front; else a read-only thread of
   * the reviewer is made in the same folder and sent the review prompt (ruling 11). Only ever on this press.
   */
  fun review(threadId: String, scope: j3.ui.right.ChangeScope, base: String?, files: Int, scopeWords: String) {
    this.scope.launch(Dispatchers.IO) {
      val thread = sessions.store.get(threadId) ?: return@launch
      val reviewer = j3.review.reviewerFor(thread.agentId, j3.settings.J3SettingsService.getInstance().values.value.reviewerAgent, reviewers(thread.agentId))
        ?.let { j3.agents.AgentDefinitions.byId(it) }
      val open = j3.review.openReview(sessions.store.list(), threadId)
      val id = when {
        open != null -> open.id
        reviewer == null || files <= 0 || !j3.review.reviewOffered(scope, thread.isReview).first -> return@launch
        else -> j3.review.startReview(sessions.store, j3.review.ReviewAsk(threadId, thread.title, scope, base, files, thread.workDir), reviewer, scopeWords, thread.baseCommit) { made, prompt ->
          sessions.get(made).start(prompt)
        }?.threadId ?: return@launch
      }
      withContext(Dispatchers.EDT) { if (!project.isDisposed) project.service<j3.ui.ThreadsController>().actions.open(id) }
    }
  }

  /** `Use it`: the generated message that is offered takes the box's place, by the user's press. */
  fun useGenerated(threadId: String) {
    val offered = (_generates.value[threadId]?.state as? j3.git.GenerateState.Offered)?.text ?: return
    right.draftCommit(threadId, right.commitDraftOf(threadId).copy(message = offered))
    _generates.update { it - threadId }
  }

  /** `Dismiss`: the generated message that is offered goes. */
  fun dismissGenerated(threadId: String) = _generates.update { if (it[threadId]?.state is j3.git.GenerateState.Running) it else it - threadId }

  private val facts = MutableStateFlow<FolderFacts?>(null)
  private val refreshes = MutableStateFlow(0L)
  private val _refreshing = MutableStateFlow(false)

  /** True while a read of the folder of the thread in front has been going on for a while: what is shown is the last known state. */
  val refreshing: StateFlow<Boolean> = _refreshing

  /**
   * Counts the changes of the tab in front, of a thread's tab or any other, and the first look: a choice made before a
   * change is told by it. Declared above the block below, whose listener uses it at once.
   */
  private val tabChanges = java.util.concurrent.atomic.AtomicLong()

  init {
    // The tab in front changes on the UI thread. This is made on any thread: the first one to ask for it makes it.
    // Listening and the first look are one step on the UI thread, so no change of tab falls between them.
    j3.ui.onUi(
      com.intellij.openapi.application.ApplicationManager.getApplication().isDispatchThread,
      later = { step -> scope.launch(Dispatchers.EDT + com.intellij.openapi.application.ModalityState.any().asContextElement()) { step() } },
    ) {
      project.messageBus.connect(scope).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
        override fun selectionChanged(event: FileEditorManagerEvent) {
          tabChanges.incrementAndGet()
          // A diff or a file opened from a thread keeps that thread's panel; only another thread replaces it.
          // Leaving a thread's tab and arriving at one both count as having seen it up to now.
          // What is in front right now; null for any other kind of tab and when the last tab closes.
          // Set before the store hears that the old tab was left: whoever asks the store "is it in front" in one step
          // with a write gets the new answer from here on.
          _visible.value = (event.newFile as? ThreadVirtualFile)?.threadId
          // A thread that was marked unread while it was in front becomes unread here. The store writes a file: not
          // in this step, and the changes of the tab in their order. The tab that came is noted only while it is in front.
          val left = (event.oldFile as? ThreadVirtualFile)?.threadId
          val came = (event.newFile as? ThreadVirtualFile)?.threadId
          looks.tabChanged(left, came, System.currentTimeMillis())
          // With no tab left the windows are about no thread: the welcome page never shows the last one.
          // The diff tab of a thread is that thread's: the windows are about it while the tab is in front.
          val thread = (event.newFile as? ThreadVirtualFile)?.threadId ?: (event.newFile as? j3.ui.diff.DiffTabFile)?.threadId
          tabThread.value = j3.ui.windows.threadAfterTabChange(tabThread.value, thread, event.newFile != null)
        }
      })
      // The first look counts as a change: a tab changed before the listener was there is not missed.
      tabChanges.incrementAndGet()
      val first = (FileEditorManager.getInstance(project).selectedFiles.firstOrNull() as? ThreadVirtualFile)?.threadId
      tabThread.value = first
      _visible.value = first
      // The store writes a file: not in this step. Only while that tab is still in front: leaving it is told by the listener.
      if (first != null) looks.opened(first)
    }
    scope.launch(Dispatchers.IO) {
      // The thread of the tabs is the thread of the windows only under the project chooser: a thread of another
      // project than the chosen one is not. Looked at again when the tab, the chooser or the thread's project changes.
      val filter = project.service<j3.ui.ThreadsController>().projectFilter
      combine(tabThread, filter, sessions.store.revision.sample(REFRESH_EVERY_MS).onStart { emit(0L) }) { tab, chosen, _ -> tab to chosen }.collect { (tab, chosen) ->
        val thread = tab?.let { sessions.store.get(it) }
        val ref = thread?.let { j3.repos.ThreadRef(it.id, j3.repos.projectKeyOf(it.projectPath, scratchOf.computeIfAbsent(it.projectPath) { path -> Scratch.isScratch(path) })) }
        // A thread that is not in the store yet, or no more, is left to what follows the store.
        val next = if (thread == null) tab else tab.takeIf { j3.repos.frontIsPlace(ref, chosen) }
        // Only when both are still as they were looked at: the next look is on its way otherwise.
        if (tabThread.value == tab && filter.value == chosen) {
          // The thread and what it was worked out for, as one value.
          placeSelection.publish(next, tab, chosen)
        }
      }
    }
    scope.launch {
      // Reading the scripts and asking git what changed costs several process starts. While an agent streams, the
      // store changes many times a second: the folder is read again every few seconds at most, one read at a time,
      // and what piles up while a read runs becomes one more read. Sampled, not debounced: a debounce would never
      // fire during a stream. A change of thread, of tab or of scope is read at once.
      var reads = 0L
      combine(selected, sessions.store.revision.sample(FOLDER_EVERY_MS).onStart { emit(0L) }, refreshes) { id, _, _ -> id }.conflate().collect { id ->
        kotlinx.coroutines.coroutineScope {
          val slow = launch {
            delay(SLOW_READ_MS)
            _refreshing.value = true
          }
          try {
            facts.value = readFolder(id, ++reads)
          }
          finally {
            slow.cancel()
            _refreshing.value = false
          }
        }
      }
    }
    scope.launch {
      // The thread's own record is cheap and is followed closely. A change of thread shows at once, with the folder's
      // facts following when they are read: facts of another thread are never shown for this one.
      // The state is made off this coroutine. A thread that is selected meanwhile ends the making, and the state of
      // the thread before it is not published after that.
      publishLatest(
        combine(selected, sessions.store.revision.sample(REFRESH_EVERY_MS).onStart { emit(0L) }, facts) { id, _, read -> id to read },
        make = { (id, read) -> state(id, read?.takeIf { it.threadId == id }) },
        still = { (id, _), made -> stillShown(id, made) },
        // On the UI thread, where a thread is selected: no other thread is selected between the last look and the publishing.
        publish = { (id, _), made -> withContext(Dispatchers.EDT + com.intellij.openapi.application.ModalityState.any().asContextElement()) { if (selectedNow() == id) _state.value = made } },
      )
    }
    project.messageBus.connect(scope).subscribe(com.intellij.openapi.wm.ex.ToolWindowManagerListener.TOPIC, object : com.intellij.openapi.wm.ex.ToolWindowManagerListener {
      override fun stateChanged(toolWindowManager: ToolWindowManager) = readShownWindows()
    })
    scope.launch(Dispatchers.EDT + com.intellij.openapi.application.ModalityState.any().asContextElement()) { readShownWindows() }
    // The title bar is drawn from actions, which the platform asks on the UI thread, and again only after something
    // was done in the window. The run widget is worked out here, off that thread, and the platform is told when a
    // thread changes, so the bar follows the thread.
    scope.launch(Dispatchers.IO) {
      combine(selected, sessions.store.revision.sample(REFRESH_EVERY_MS).onStart { emit(0L) }) { id, _ -> id }.collect { publishRunBar(it) }
    }
    scope.launch(Dispatchers.IO) {
      // A running time moves with the clock.
      while (true) {
        delay(RUN_BAR_EVERY_MS)
        if (_runBar.value?.widget?.stoppable == true) publishRunBar(selectedNow())
      }
    }
    // A window that comes on screen shows the folder as it is now.
    scope.launch { shownWindows.collect { refresh() } }
    scope.launch { diffTabs.collect { refresh() } }
    scope.launch(Dispatchers.IO) {
      combine(_visible, sessions.store.revision.sample(REFRESH_EVERY_MS).onStart { emit(0L) }) { id, _ -> id }
        .collect { id ->
          _title.value = j3.ui.toolbarTitle(id?.let { sessions.store.get(it) })
          // Nothing is remembered for a thread that was deleted.
          if (right.changes.value.isNotEmpty() || right.files.value.isNotEmpty() || pushes.states.value.isNotEmpty() || right.commitDrafts.value.isNotEmpty() ||
              commits.states.value.isNotEmpty() || _amends.value.isNotEmpty() || merges.states.value.isNotEmpty()) {
            val ids = sessions.store.list().mapTo(HashSet()) { it.id }
            right.retain(ids)
            ownCommits.retain(ids)
            pushes.retain { it in ids }
            commits.retain { it in ids }
            merges.retain { it in ids }
            _amends.update { all -> if (all.keys.all { it in ids }) all else all.filterKeys { it in ids } }
          }
        }
    }
    scope.launch {
      // Limits count down and then expire with nothing changing in the store, so the usage lines alone are worked
      // out again now and then. Only those: the rest of the panel costs git calls and has not changed.
      while (true) {
        delay(USAGE_EVERY_MS)
        val current = _state.value ?: continue
        if (current.usage.isEmpty()) continue
        val lines = usageLines(sessions.store.get(current.threadId)?.usage, System.currentTimeMillis() / 1000)
        // Applied to whatever the panel shows at that instant, and only if it is still this thread.
        if (lines != current.usage) _state.update { now -> if (now?.threadId == current.threadId) now.copy(usage = lines) else now }
      }
    }
  }

  val actions = ThreadPanelActions(
    openTerminal = { shown()?.let { openTerminal(it.id) } },
    projectCommands = { shown()?.let { thread -> j3.actions.openProjectCommands(project, folder = { j3.actions.commandsFolders(thread) }) { refresh() } } },
    // Committing is the user's act, done in the platform's own commit window; j3 only brings it up.
    commit = { showToolWindow(j3.ui.windows.COMMIT_WINDOW) },
    gitLog = { showToolWindow(J3Window.GIT_LOG.id) },
    compareSnapshot = { number -> shown()?.let { compareSnapshot(it, number) } },
    restoreSnapshot = { number -> shown()?.let { restoreSnapshot(it, number) } },
    askUsage = {
      shown()?.let { thread ->
        AgentDefinitions.byId(thread.agentId)?.usageCommand?.let { command -> ThreadSessions.getInstance().get(thread.id).submit(command) }
      }
    },
  )

  /**
   * The thread whose tab is in front at this moment, or null. Unlike [selectedThreadId] it does not remember a thread
   * after its tab is closed or another kind of tab is selected: this is "what the user can see", not "what the panel shows".
   */
  val visible: StateFlow<String?> = _visible

  /** The number of changes of the tab in front so far ([tabChanges]). */
  fun tabChanges(): Long = tabChanges.get()

  /** What the window's title bar says. Worked out here, off the UI thread: it asks the file system about the thread's folder. */
  val title: StateFlow<j3.ui.ToolbarTitle> = _title

  /**
   * The thread the windows are about, for actions elsewhere in the window that act "on the current thread". None in
   * the moment after the tab or the chooser changed ([j3.repos.actionThread]): never the thread before.
   */
  fun selectedThreadId(): String? =
    placeSelection.actionThread(tabThread.value, project.service<j3.ui.ThreadsController>().projectFilter.value)

  /** Brings [window] up. */
  fun showWindow(window: j3.ui.windows.J3Window) = showToolWindow(window.id)

  private fun showToolWindow(id: String) {
    val manager = ToolWindowManager.getInstance(project)
    manager.invokeLater { manager.getToolWindow(id)?.show() }
  }

  /** The thread the panel is showing right now. Buttons act on this one, never on a selection the panel has not caught up with. */
  private fun shown() = _state.value?.threadId?.let { sessions.store.get(it) }

  /**
   * Marks the thread [threadId] unread, in the order of the changes of the tab: a tab that was left before this
   * does not make the thread read again afterwards. The thread in front becomes unread when its tab is left.
   */
  fun markUnread(threadId: String) {
    // Whether it is in front is what it is at the click. A tab that is left after the click comes after it in the queue.
    looks.markUnread(threadId)
  }

  /** Marks the thread [threadId] read, in the order of the changes of the tab and the clicks of Mark Unread. */
  fun markRead(threadId: String) {
    looks.markSeen(threadId)
  }

  /**
   * The user answered the request [key] of the thread [threadId] from the Details window, with the choice [choiceId]:
   * the answer goes the way the thread's own row sends it ([j3.sessions.answerRequest]). [seenRevision] is the
   * revision of the request the card was made from. The session is found off the caller's thread.
   */
  fun answer(threadId: String, key: String, choiceId: String, seenRevision: Int): kotlinx.coroutines.Job =
    j3.sessions.answerRequest(scope, { sessions.getOrNull(threadId) }, key, choiceId, seenRevision)

  /** Brings the Changes window up. */
  fun showChangesWindow() = showToolWindow(J3Window.CHANGES.id)

  /** Brings the Changes window up with [scope] picked for the thread [threadId], and no file or notice from before. */
  fun showChangesScope(threadId: String, scope: j3.ui.right.ChangeScope) {
    right.choose(threadId) { it.copy(scope = scope, selected = null, notice = null) }
    val manager = ToolWindowManager.getInstance(project)
    manager.invokeLater {
      val window = manager.getToolWindow(J3Window.CHANGES.id) ?: return@invokeLater
      window.show {
        com.intellij.util.ui.UIUtil.findComponentOfType(window.component, j3.ui.right.ChangesTab::class.java)?.showAllChanges()
      }
    }
  }

  /**
   * Brings the Changes window up with the documents that turn [turn] of the thread [threadId] wrote and nothing
   * else: [paths] from the top of the thread's folder. The filter is the window's own, until its cross is pressed.
   */
  fun showDocumentsInChanges(threadId: String, turn: Int, paths: Set<String>) {
    val manager = ToolWindowManager.getInstance(project)
    manager.invokeLater {
      val window = manager.getToolWindow(J3Window.CHANGES.id) ?: return@invokeLater
      window.show {
        com.intellij.util.ui.UIUtil.findComponentOfType(window.component, j3.ui.right.ChangesTab::class.java)?.showDocuments(j3.ui.right.ChangesFilter.Turn(threadId, turn, paths))
      }
    }
  }

  /** The presses of Commit File…, Commit Folder… and a folder's Show Changes: the last one acts. */
  private val changesAsks = j3.ui.right.LatestAsk()

  /**
   * Commit File…, Commit Folder… and a folder's Show Changes of Files (issue #46): opens Changes for thread
   * [threadId] with [filter] alone, the path of a row of [folder] named [name]. First, off the UI thread, the thread
   * must still work in [folder], and the path must resolve inside it with no link on the way; else [say] tells why on
   * the UI thread and nothing opens. With [commit], the scope is Uncommitted and the focus goes to the message box
   * with the caret at the end; without, the scope stays and the focus stays in the list.
   */
  fun commitInChanges(filter: j3.ui.right.ChangesFilter.Path, folder: String, name: String, commit: Boolean, say: (String) -> Unit) {
    val manager = ToolWindowManager.getInstance(project)
    // Only the last press acts: an older one whose check ends later does not overwrite it.
    val ask = changesAsks.next()
    scope.launch(Dispatchers.IO) {
      val thread = sessions.store.get(filter.threadId)
      val refusal = if (thread == null) "The thread is gone." else {
        val resolved = if (filter.path.isEmpty()) "" else j3.ui.right.insideFolder(java.nio.file.Path.of(thread.workDir), filter.path)?.relative
        j3.ui.right.pathTargetRefusal(thread.workDir, folder, resolved, filter.path, name, commit)
      }
      if (refusal != null) {
        manager.invokeLater { say(refusal) }
        return@launch
      }
      manager.invokeLater {
        if (!changesAsks.isLatest(ask)) return@invokeLater
        val window = manager.getToolWindow(J3Window.CHANGES.id) ?: return@invokeLater
        window.show {
          if (!changesAsks.isLatest(ask)) return@show
          val tab = com.intellij.util.ui.UIUtil.findComponentOfType(window.component, j3.ui.right.ChangesTab::class.java) ?: return@show
          // Looked at again from memory as the window is up: the same thread in front, in the same folder.
          // The tab follows the selection a little later: a thread is in front only when the selection has it too.
          j3.ui.right.showRefusal(filter, tab.frontThreadId()?.takeIf { it == selectedNow() }, sessions.store.get(filter.threadId)?.workDir, folder)?.let { return@show say(it) }
          if (commit) right.choose(filter.threadId) { it.copy(scope = j3.ui.right.ChangeScope.UNCOMMITTED, selected = null, notice = null) }
          tab.showDocuments(filter)
          if (commit) tab.focusCommitMessage()
        }
      }
      refresh()
    }
  }

  /**
   * How a card "Run this yourself" runs its command: in a new terminal of its thread, with the Terminal window
   * brought up so that the run is seen.
   */
  val runTerminal = j3.ui.chat.RunTerminal(
    run = { threadId, key, command, folder, started, stopping, ended ->
      showToolWindow(J3Window.TERMINAL.id)
      project.service<ThreadTerminals>().runCommand(threadId, key, folder, command, started, stopping = stopping, ended = ended)
    },
    show = { threadId, key ->
      showToolWindow(J3Window.TERMINAL.id)
      project.service<ThreadTerminals>().showRun(threadId, key)
    },
  )

  /**
   * Runs the command [name] of the thread's `j3.json`, which the user pressed. The file is read again, off the UI
   * thread: of the thread's folder, else of the main checkout ([j3.actions.scriptNow]). A command that no file names
   * so any more, and one that needs a name the file does not declare, does not run, and the thread says why. A
   * command that needs nothing runs in a terminal of the thread as before. One that needs resources runs when it
   * has them all ([j3.actions.ResourceHolders]): until then it waits, and the thread says so.
   */
  fun runScript(threadId: String, name: String, command: String) {
    scope.launch(Dispatchers.IO) {
      val thread = sessions.store.get(threadId) ?: return@launch
      fun say(text: String) = sessions.store.append(threadId, j3.threads.TranscriptItem.Notice("needs-${System.nanoTime()}", text, isError = true))
      val found = j3.actions.scriptNow(listOf(thread.workDir, thread.projectPath).distinct().map { folder ->
        if (!java.nio.file.Files.isRegularFile(java.nio.file.Path.of(folder, j3.actions.ProjectActions.FILE_NAME))) null else runCatching { j3.actions.ProjectActions.load(folder) }.getOrNull()
      }, name, command)
      if (found == null) return@launch say("$name was not run: ${j3.actions.ProjectActions.FILE_NAME} does not name this command any more.")
      val (script, declared) = found
      j3.actions.needsProblem(script, declared)?.let { return@launch say(it) }
      if (script.needs.isEmpty()) return@launch openTerminal(threadId, name, command)
      // The names are the project's: every thread of it, in whichever worktree, asks under the project folder as it really is.
      fun ownerOf(path: String) = runCatching { java.nio.file.Path.of(path).toRealPath().toString() }.getOrDefault(path)
      val owner = ownerOf(thread.projectPath)
      val holders = j3.actions.ResourceHolders.shared
      val terminals = project.service<ThreadTerminals>()
      val key = "needs:$owner:$name"
      holders.ask(owner, threadId, name, script.needs, start = {
        val now = sessions.store.get(threadId)
        // The thread is of another project by now: the command of this one is not run in that one's folder.
        if (now == null || ownerOf(now.projectPath) != owner) holders.ended(owner, threadId, name)
        else {
          showToolWindow(J3Window.TERMINAL.id)
          terminals.runCommand(threadId, key, now.workDir, command, started = { refused ->
            if (refused != null) {
              holders.ended(owner, threadId, name)
              scope.launch(Dispatchers.IO) { say("$name was not run: $refused.") }
            }
          }, gone = { holders.ended(owner, threadId, name) }) { exit, text ->
            if (saysNothingRan(exit, text)) say("$name: $RUN_GONE.")
          }
        }
      }, stop = { terminals.closeRun(threadId, key) }, title = thread.title)
    }
  }

  /**
   * Runs the command [name] of the project at [path], which has no thread in front, in the project folder. The
   * rules are those of [runScript], but for the wait: a command whose resources a thread holds is not run, and the
   * Terminal window says who holds them.
   */
  fun runProjectScript(path: String, name: String, command: String) {
    scope.launch(Dispatchers.IO) {
      val terminals = project.service<ThreadTerminals>()
      val asker = j3.ui.windows.projectOwner(path)
      val file = if (!java.nio.file.Files.isRegularFile(java.nio.file.Path.of(path, j3.actions.ProjectActions.FILE_NAME))) null else runCatching { j3.actions.ProjectActions.load(path) }.getOrNull()
      val found = j3.actions.scriptNow(listOf(file), name, command) ?: return@launch terminals.say(asker, "$name was not run: ${j3.actions.ProjectActions.FILE_NAME} does not name this command any more")
      val (script, declared) = found
      j3.actions.needsProblem(script, declared)?.let { return@launch terminals.say(asker, it) }
      showToolWindow(J3Window.TERMINAL.id)
      if (script.needs.isEmpty()) return@launch terminals.runIn(asker, path, name, command)
      val owner = runCatching { java.nio.file.Path.of(path).toRealPath().toString() }.getOrDefault(path)
      val holders = j3.actions.ResourceHolders.shared
      val key = "needs:$owner:$name"
      val asked = holders.ask(owner, asker, name, script.needs, start = {
        terminals.runCommand(asker, key, path, command, started = { refused ->
          if (refused != null) {
            holders.ended(owner, asker, name)
            terminals.say(asker, "$name was not run: $refused")
          }
        }, gone = { holders.ended(owner, asker, name) }) { exit, text ->
          if (saysNothingRan(exit, text)) terminals.say(asker, "$name: $RUN_GONE")
        }
      }, stop = { terminals.closeRun(asker, key) }, wait = false, title = j3.repos.folderName(path))
      if (asked is j3.actions.Asked.Waiting) {
        val holder = sessions.store.get(asked.holder)?.title?.let { "“${j3.ui.chat.plain(it, 40, oneLine = true)}”" } ?: "the project"
        terminals.say(asker, "$name was not run: ${asked.on} is held by $holder")
      }
    }
  }

  init {
    // A thread that settled or was deleted waits for nothing, and its commands are told to stop: what they hold is free when their processes are gone.
    scope.launch {
      @OptIn(kotlinx.coroutines.FlowPreview::class)
      sessions.store.revision.sample(500).collect {
        val holders = j3.actions.ResourceHolders.shared
        if (!holders.isEmpty()) holders.retainThreads { id ->
          // A project with no thread is no thread that can settle: its command ends with its terminal.
          j3.ui.windows.ownerProject(id) != null || (sessions.store.get(id).let { it != null && it.state != j3.threads.ThreadState.SETTLED } && !sessions.isDeleting(id))
        }
      }
    }
  }

  /** Brings the Terminal window up. */
  fun showTerminalWindow() = showToolWindow(J3Window.TERMINAL.id)

  /**
   * Opens the document at [path] of the folder of the thread [threadId] as a tab that is read. The path is looked
   * at again at this moment, inside the folder the thread has now: a file that is gone, or that leads out of the
   * folder, opens nothing, and [gone] runs so that its row is looked at again. [lookedIn] is the folder the row was
   * made in: in any other folder nothing opens. A Markdown file opens as its preview,
   * or with [source] as its text.
   */
  fun openDocument(threadId: String, path: String, lookedIn: String?, source: Boolean = false, gone: () -> Unit = {}) {
    // On the UI thread, where a tab is opened; the disk is asked off it.
    scope.launch(Dispatchers.EDT) {
      val thread = withContext(Dispatchers.IO) { sessions.store.get(threadId) } ?: return@launch
      // The row was made by a look in another folder: the thread has moved, and the path names another file now.
      if (!j3.ui.details.mayOpenDocument(lookedIn, thread.workDir)) {
        gone()
        return@launch
      }
      val owner = j3.ui.files.Owner(thread.id, thread.projectPath, thread.workDir)
      val opened = j3.ui.right.openInEditor(project, thread.workDir, path, owner = owner, html = !source) {
        // Asked of what the panel holds, on the UI thread: the store may be writing to the disk.
        val now = _state.value
        now == null || now.threadId != threadId || now.folder == thread.workDir
      }
      if (!opened) gone()
      else {
        // As the row asked, for this tab and for now: what the user chose for the window stays chosen.
        val editor = FileEditorManager.getInstance(project).selectedEditor
        if (editor?.file?.name == path.substringAfterLast('/')) {
          when (editor) {
            is j3.ui.files.MarkdownFileEditor -> {
              editor.showAs(if (source) j3.ui.files.PreviewLayout.SOURCE else j3.ui.files.PreviewLayout.PREVIEW)
            }
            is j3.ui.files.DiagramTextEditor -> if (source) editor.showAs(j3.ui.files.DiagramLayout.TEXT)
          }
        }
      }
    }
  }

  /**
   * Opens the notes of the thread [threadId] in a tab the user can write in: the one file of the j3 window that is
   * not only read when it opens. What is typed is saved when the tab is left or closed ([j3.ui.files.NotesTabs]).
   * j3 itself writes nothing in them.
   */
  fun openNotes(threadId: String) {
    scope.launch(Dispatchers.EDT) {
      val (thread, folder) = withContext(Dispatchers.IO) {
        val thread = sessions.store.get(threadId) ?: return@withContext null
        val file = runCatching { sessions.store.notesFile(threadId) }.getOrNull() ?: return@withContext null
        // The thread's own folder: one that is a link leads to another thread's notes, which are not opened as these.
        if (java.nio.file.Files.isSymbolicLink(file.parent)) return@withContext null
        thread to file.parent.toString()
      } ?: return@launch
      project.service<j3.ui.files.NotesTabs>()
      j3.ui.right.openInEditor(project, folder, j3.threads.NOTES_FILE, editable = true, owner = j3.ui.files.Owner(thread.id, thread.projectPath, thread.workDir))
    }
  }

  /** Starts a terminal of the thread [threadId] and brings the Terminal window up, so the terminal is seen and its shell starts. */
  fun openTerminal(threadId: String, name: String? = null, command: String? = null) {
    showToolWindow(J3Window.TERMINAL.id)
    project.service<ThreadTerminals>().open(threadId, name, command)
  }

  /**
   * The user pressed Push for the thread [threadId]: works out what a push of the thread's branch would do, for
   * the user to see. Nothing is pushed. Only a thread with a branch of its own has a push.
   */
  fun askPush(threadId: String, root: String? = null) {
    val thread = sessions.store.get(threadId) ?: return
    scope.launch(Dispatchers.IO) {
      if (root == null) thread.branch?.let { pushes.ask(thread.id, thread.workDir, it, thread.baseBranch) }
      else {
        // Another repository of the place: the branch it is on at this moment, read here.
        val folder = namedRepo(thread, root) ?: return@launch
        val branch = runCatching { ChangesReader().branchOf(folder) }.getOrNull() ?: return@launch
        pushes.ask(thread.id, folder, branch, null)
      }
    }
  }

  /** The user confirmed the push that is shown for [threadId]: runs exactly that push, then reads the folder again. */
  fun confirmPush(threadId: String, shown: j3.git.PushState.Asking) {
    scope.launch(Dispatchers.IO) {
      pushes.confirm(threadId, shown)
      refresh()
    }
  }

  fun dismissPush(threadId: String) = pushes.dismiss(threadId)

  /**
   * The user typed a commit message for [threadId], or ticked or unticked Amend. With Amend ticked the last commit is read: whether it may be amended, and its message.
   */
  fun draftCommit(threadId: String, draft: j3.ui.right.CommitDraft, root: String? = null) {
    val before = right.commitDraftOf(threadId)
    right.draftCommit(threadId, draft)
    // What a commit that was made said goes with the next key. Why a commit failed stays until the next commit.
    if (commits.stateOf(threadId) is j3.git.CommitState.Done) commits.dismiss(threadId)
    if (draft.amend && !before.amend) {
      // Bound to its repository at the tick, before anything is read: a press of Commit meanwhile amends nothing, here or elsewhere.
      val token = amendTicks.incrementAndGet()
      _amends.update { it + (threadId to j3.ui.right.AmendView(j3.ui.right.AMEND_READING, null, root, token)) }
      readAmend(threadId, root, token)
    }
    else if (!draft.amend) _amends.update { it - threadId }
  }

  /**
   * Reads the last commit of the folder of [threadId], or of the repository at [root] of its place, off the UI
   * thread. An empty message box gets its message. Reading only.
   */
  private fun readAmend(threadId: String, root: String?, token: Long) {
    scope.launch(Dispatchers.IO) {
      val unread = "j3 could not read the last commit, so it does not amend it."
      val thread = sessions.store.get(threadId)
      val folder = if (thread == null) null else if (root == null) thread.workDir else namedRepo(thread, root)
      val view = when {
        // The thread or the repository is gone since the tick: said, and not left as a reading that never ends.
        thread == null || folder == null -> j3.ui.right.AmendView("This repository is not among those of the thread any more, so nothing is amended.", null, root, token)
        root == null -> {
          val read = runCatching { j3.git.readAmendFacts(folder, thread.baseCommit) }.getOrNull()
          j3.ui.right.AmendView(if (read == null) unread else read.refusal(thread.baseCommit), read?.message, root, token)
        }
        else -> {
          // In another repository only a commit that the thread made there itself is amended.
          val read = runCatching { j3.git.readAmendFacts(folder, null) }.getOrNull()
          j3.ui.right.AmendView(if (read == null) unread else j3.ui.right.amendRefusalElsewhere(read.head, ownCommits.owns(threadId, folder, read.head), read.onRemote), read?.message, root, token)
        }
      }
      // Taken only by the tick that asked: unticked, or ticked again since, this reading is of neither.
      _amends.update { j3.ui.right.amendRead(it, threadId, view) }
      if (_amends.value[threadId] == view && view.refusal == null && !view.message.isNullOrBlank()) right.fillCommitMessage(threadId, view.message)
    }
  }

  /** [root] when it is an initialised repository of the place of [thread] other than its own folder, as the scan found it; else null. */
  private fun namedRepo(thread: j3.threads.J3Thread, root: String): String? =
    placeRepos(thread).firstOrNull { it.root == root && it.initialised && it.root != thread.workDir }?.root

  /**
   * The user pressed Commit for [threadId]: commits exactly the files of [selection], which is the list the user
   * sees, in the folder of the thread and nowhere else, with the message and the Amend that are typed and ticked.
   * Then the box is emptied, Amend is unticked and the folder is read again. A commit that was not made leaves both.
   * With [andPush], and only after a commit that was made, a push of the thread's branch is worked out and shown,
   * as a press of Push does: nothing is pushed before the user confirms what is shown.
   */
  fun commit(threadId: String, selection: j3.git.CommitSelection, andPush: Boolean, root: String? = null) {
    scope.launch(Dispatchers.IO) {
      val thread = sessions.store.get(threadId)?.takeIf { !Scratch.isScratch(it.projectPath) } ?: return@launch
      val draft = right.commitDraftOf(threadId)
      // The commit is made in the one repository that Changes names, and in no other: the folder of the thread, or
      // an initialised repository of the thread's own place, as the scan found it.
      val folder = if (root == null) thread.workDir else namedRepo(thread, root) ?: return@launch
      // Amend holds for the repository it was ticked in, and only when its last commit was read and may be amended.
      if (draft.amend && j3.ui.right.amendRefusalFor(true, _amends.value[threadId], root) != null) return@launch
      val reader = ChangesReader()
      val headBefore = if (root == null) null else runCatching { reader.head(folder) }.getOrNull()
      // In another repository the commit to amend is the thread's own, looked at again at this moment: a commit that came on top since is left alone.
      if (root != null && draft.amend && !ownCommits.owns(threadId, folder, headBefore)) {
        _amends.update { it + (threadId to j3.ui.right.AmendView(j3.ui.right.amendRefusalElsewhere(headBefore, owned = false, onRemote = false), null, root)) }
        return@launch
      }
      val base = if (root == null) thread.baseCommit else headBefore?.takeIf { draft.amend }?.let { ownCommits.parentOf(threadId, folder, it) }
      // The commit operation itself amends this very commit, or nothing.
      val result = commits.start(thread.id, folder, selection, draft.message, draft.amend, base, expectedHead = headBefore.takeIf { root != null && draft.amend })
      if (result is j3.git.CommitResult.Done) {
        if (root != null) {
          // The commit that was made, by its whole id, and what it stands on: the parent of the commit it replaced when it was amended.
          val made = runCatching { reader.head(folder) }.getOrNull()?.takeIf { it.startsWith(result.id) }
          if (made != null) ownCommits.note(threadId, folder, made, if (draft.amend) base else headBefore)
        }
        right.draftCommit(threadId, j3.ui.right.CommitDraft())
        _amends.update { it - threadId }
      }
      filesChanged(folder)
      refresh()
      // The branch the commit went to: the thread's own in its folder, and in another repository the branch that one is on.
      val branch = if (root == null) thread.branch else (result as? j3.git.CommitResult.Done)?.branch
      if (branch != null && j3.ui.right.afterCommit(result, andPush, branch)) pushes.ask(thread.id, folder, branch, if (root == null) thread.baseBranch else null)
    }
  }

  /**
   * The user pressed `Merge into main…` for [threadId]: reads what a merge of the thread's branch into [base], the
   * base that the button named at the press, would meet. A merge that cannot run is refused with its reason. Else [confirm] asks the user
   * with the question, and only on a yes the merge runs, exactly the one that was shown. Then the folder is read
   * again. Nothing is pushed, the thread is not settled, and nothing is removed.
   */
  fun askMerge(threadId: String, base: String, confirm: suspend (j3.git.MergeState.Asking) -> Boolean = ::confirmMerge) {
    scope.launch(Dispatchers.IO) {
      val thread = sessions.store.get(threadId) ?: return@launch
      val branch = thread.branch ?: return@launch
      merges.ask(thread.id, thread.workDir, branch, base)
      val asking = merges.stateOf(threadId) as? j3.git.MergeState.Asking ?: return@launch
      if (!confirm(asking)) {
        merges.dismiss(threadId)
        return@launch
      }
      merges.confirm(threadId)
      // The base can be checked out in the project's folder: git names that folder as it really is, the panel as the project does.
      filesChanged(thread.projectPath)
      refresh()
    }
  }

  /** Asks the question of a merge in a dialog: `Merge` and `Cancel`. */
  private suspend fun confirmMerge(asking: j3.git.MergeState.Asking): Boolean = withContext(Dispatchers.EDT) {
    com.intellij.openapi.ui.Messages.showOkCancelDialog(
      project, asking.question, "Merge into ${asking.base}", if (asking.withoutCheckout) "Merge Without a Checkout" else "Merge", "Cancel",
      com.intellij.openapi.ui.Messages.getQuestionIcon(),
    ) == com.intellij.openapi.ui.Messages.OK
  }

  /** The user pressed Stop on the merge of [threadId] that runs. */
  fun stopMerge(threadId: String) = merges.stop(threadId)

  /** The user pressed `Settle this thread` after a merge: the thread is settled as its menu settles it, with the question about its folder. */
  fun settleAfterMerge(threadId: String) {
    merges.dismiss(threadId)
    project.service<j3.ui.ThreadsController>().settleIfIdle(threadId)
  }

  /** The user pressed Stop on the commit of [threadId] that runs. */
  fun stopCommit(threadId: String) = commits.stop(threadId)

  /**
   * Shows what differs between snapshot [number] of [thread] and its folder now, file by file, in the platform's
   * diff window. Everything is read off the UI thread; only the window is opened on it.
   */
  private fun compareSnapshot(thread: j3.threads.J3Thread, number: Int) {
    scope.launch(Dispatchers.IO) {
      val compared = ThreadSessions.getInstance().get(thread.id).compareWithNow(number)
      val title = _state.value?.snapshots?.rows?.firstOrNull { it.index == number }?.title ?: "Snapshot #$number"
      // Both sides from the two snapshots, read by commands tied to the thread's repository: a turn that starts now changes neither.
      val snapshots = j3.checkpoints.Checkpoints(thread.id, java.nio.file.Path.of(thread.workDir))
      val sides = compared?.paths?.sorted()?.take(MAX_COMPARED)?.map { path -> path to comparedSides(snapshots.text(compared.from, path), snapshots.text(compared.now, path)) }
      val left = (compared?.paths?.size ?: 0) - MAX_COMPARED
      // Each side coloured by a file of the name its language is told by, as a side of the Changes tab is; its type
      // told here, off the UI thread, since telling one may wait for the grammars to be read.
      val standIns = sides.orEmpty().associate { (path, texts) ->
        path to texts?.let { (before, now) ->
          j3.ui.diff.typedStandIn(j3.ui.chat.colourName(path, j3.ui.chat.firstLineOf(before.ifEmpty { now }))) to
            j3.ui.diff.typedStandIn(j3.ui.chat.colourName(path, j3.ui.chat.firstLineOf(now.ifEmpty { before })))
        }
      }
      refresh()
      withContext(Dispatchers.EDT) {
        when {
          compared == null -> com.intellij.openapi.ui.Messages.showInfoMessage(project, "The snapshot cannot be compared now: a turn runs, or it is no longer kept.", "Compare with Now")
          sides.isNullOrEmpty() -> com.intellij.openapi.ui.Messages.showInfoMessage(project, "The folder is as it was at “$title”.", "Compare with Now")
          else -> {
            val contents = com.intellij.diff.DiffContentFactory.getInstance()
            val more = if (left > 0) listOf(com.intellij.diff.requests.MessageDiffRequest("$left more files differ and are not shown here.")) else emptyList()
            val requests = more + sides.map { (path, texts) ->
              if (texts == null) com.intellij.diff.requests.MessageDiffRequest("$path is binary, too large or a link on one side, so it is not shown as text.")
              else {
                val (beforeFile, nowFile) = standIns.getValue(path)!!
                com.intellij.diff.requests.SimpleDiffRequest(path, contents.create(project, texts.first, beforeFile), contents.create(project, texts.second, nowFile), title, "Now")
              }
            }
            com.intellij.diff.DiffManager.getInstance().showDiff(project, com.intellij.diff.chains.SimpleDiffRequestChain(requests), com.intellij.diff.DiffDialogHints.DEFAULT)
          }
        }
      }
    }
  }

  /**
   * The user asked for the files of [thread] to go back to snapshot [number]: counts what would change, asks with
   * that number, and only on a yes puts the files back. What was done is said in the thread; a refusal is shown here.
   */
  private fun restoreSnapshot(thread: j3.threads.J3Thread, number: Int) {
    scope.launch(Dispatchers.IO) {
      val session = ThreadSessions.getInstance().get(thread.id)
      val title = _state.value?.snapshots?.rows?.firstOrNull { it.index == number }?.title ?: "Snapshot #$number"
      val why = _state.value?.snapshots?.whyNotRestore
      val changed = if (why != null) null else session.changedFromSnapshot(number)
      val question = changed?.let { restoreQuestion(title, it) }
      val go = withContext(Dispatchers.EDT) {
        when {
          changed == null -> {
            com.intellij.openapi.ui.Messages.showInfoMessage(project, why ?: "The files cannot be put back now: a turn runs, or the snapshot is no longer kept.", "Restore Files")
            false
          }
          question == null -> {
            com.intellij.openapi.ui.Messages.showInfoMessage(project, "The files are already as they were at “$title”.", "Restore Files")
            false
          }
          else -> com.intellij.openapi.ui.Messages.showOkCancelDialog(project, question, "Restore Files to “$title”?", "Restore", "Cancel", com.intellij.openapi.ui.Messages.getQuestionIcon()) == com.intellij.openapi.ui.Messages.OK
        }
      }
      if (go) {
        val refused = session.restoreSnapshot(number)
        if (refused != null) withContext(Dispatchers.EDT) { com.intellij.openapi.ui.Messages.showErrorDialog(project, refused, "Restore Files") }
      }
      refresh()
    }
  }

  /** j3 wrote into [folder] itself: whoever lists it lists it again. */
  private fun filesChanged(folder: String) = j3.changes.FolderAsks.getInstance().ask(folder, j3.changes.AskWhy.J3_WROTE)

  /** Asks for the folder of the thread in front to be read again now. */
  fun refresh() = refreshes.update { it + 1 }

  /**
   * Shows the file [path] of the thread [threadId], or of the thread in front, in Changes, and brings that window
   * up. [path] may come from an agent: it is resolved inside the thread's folder, off the UI thread, and a
   * path that leaves the folder is refused with a line in the tab. For a thread with no project [otherwise] runs.
   */
  fun showChange(threadId: String?, path: String, otherwise: () -> Unit) {
    scope.launch(Dispatchers.IO) {
      val thread = (threadId ?: selectedNow())?.let { sessions.store.get(it) } ?: return@launch
      if (Scratch.isScratch(thread.projectPath)) {
        otherwise()
        return@launch
      }
      val inside = j3.ui.right.insideFolder(java.nio.file.Path.of(thread.workDir), path)
      right.showFile(thread.id, inside?.relative, if (inside == null) "$path is not inside the thread's folder, so it is not shown." else null)
      refresh()
      // The diff itself is in the tab of the thread. A path that is refused opens none: Changes says why.
      if (inside != null) openDiffTab(thread.id)
    }
  }

  /**
   * Shows [change], the change of the file [path] of the thread [threadId] in [folder], in Changes, from the menu of Files: in
   * the scope that Changes shows when that scope has the file ([j3.ui.right.scopeFor]), else in Since start.
   */
  fun showChangeOfFile(threadId: String, folder: String, path: String, change: j3.changes.FileChange) {
    val wanted = j3.ui.right.scopeFor(change, right.choiceOf(threadId).scope)
    scope.launch(Dispatchers.IO) {
      val thread = sessions.store.get(threadId) ?: return@launch
      // The folder and the file the menu saw: another worktree now, or a file that became a link, shows nothing.
      val resolved = j3.ui.right.insideFolder(java.nio.file.Path.of(thread.workDir), path)?.relative
      val refusal = j3.ui.right.changeTargetRefusal(thread.workDir, folder, resolved, path)
      right.showFile(thread.id, if (refusal == null) path else null, refusal, wanted)
      refresh()
      if (refusal == null) openDiffTab(thread.id)
    }
  }

  private suspend fun readFolder(threadId: String?, reads: Long): FolderFacts? {
    val thread = threadId?.let { sessions.store.get(it) } ?: return null
    return withContext(Dispatchers.IO) {
      val turns = j3.ui.chat.turnOf(j3.threads.visibleItems(sessions.store.peekTranscript(thread.id)))
      if (Scratch.isScratch(thread.projectPath)) return@withContext FolderFacts(thread.id, null, null, null, null, turns, reads, folder = thread.workDir)
      // Only what a window on screen shows is read.
      val choice = right.choiceOf(thread.id)
      val scope = choice.scope
      val junk = choice.showJunk
      val shown = j3.ui.windows.windowsRead(shownWindows.value, thread.id in diffTabs.value)
      val wanted = folderReads(scope, shown)
      // The file the thread's tab reads: the worktree's, or the project's when only the project has one.
      fun hasCommands(folder: String?) = folder != null && java.nio.file.Files.isRegularFile(java.nio.file.Path.of(folder, ProjectActions.FILE_NAME))
      val actions = if (wanted.scripts) ProjectActions.load(j3.ui.chat.commandsFolder(thread.projectPath, thread.worktreePath, hasCommands(thread.worktreePath), hasCommands(thread.projectPath))) else null
      val status = if (!wanted.scripts) null else thread.worktreePath?.let { path -> runCatching { WorktreeManager().status(path) }.getOrNull() }
      // A thread that has not had its first message yet has no starting point, and nothing to list.
      val reader = ChangesReader()
      // A thread in a folder that only holds repositories: each repository is read by itself. A thread in a
      // repository keeps its own lists, and the other repositories of its place are read beside them.
      val ofProject = placeRepos(thread)
      val several = j3.changes.severalRepositories(ofProject, thread.workDir)
      val own = j3.changes.ownRepo(thread.workDir, ofProject)
      val beside = j3.changes.otherRepos(thread.workDir, ofProject)
      val repoChanges = if (!several) null
                        else (if (!wanted.uncommitted && !wanted.sinceStart) null else runCatching { j3.changes.readRepoChanges(ofProject, reader, junk) }.getOrNull())
                             ?: ofProject.filter { it.initialised }.map { j3.changes.RepoChanges(it, null, null) }
      val others = if (beside.none { it.initialised } || !wanted.branchBase) emptyList()
                   else runCatching { j3.changes.readRepoChanges(beside, reader, junk) }.getOrNull() ?: beside.filter { it.initialised }.map { j3.changes.RepoChanges(it, null, null) }
      // The path of a submodule in a list of the thread's own repository is its pointer, and no file: each once, by its path.
      val ownPointers = LinkedHashMap<String, j3.changes.PointerMove>()
      val pointerIds = HashMap<String, Pair<String, String>?>()
      fun ownList(list: j3.changes.ThreadChanges?): j3.changes.ThreadChanges? {
        if (list == null || own == null || beside.isEmpty()) return list
        val split = j3.changes.withPointers(j3.changes.RepoChanges(own, null, list), beside) { path -> pointerIds.getOrPut(path) { j3.changes.pointerIds(own, path, reader) } }
        split.pointers.forEach { ownPointers.putIfAbsent(it.path, it) }
        return split.changes
      }
      // First: with a branch to compare with, Changes on the scope Branch does not show the list since the start.
      val branchBase = if (!wanted.branchBase || several) null else runCatching { branchBaseOf(reader, thread) }.getOrNull()
      // The lists of one tree are not read for a folder of several repositories: each repository is listed by itself.
      val sinceStart = !several && wanted.sinceStart && j3.ui.windows.readsSinceStart(scope, shown, branchBase)
      // A thread with no starting point has nothing since it: read, and empty. A read that threw says so: neither is left "being read".
      val changes = when {
        !sinceStart -> null
        thread.baseCommit == null && thread.sessionId == null -> j3.changes.ThreadChanges(emptyList(), null)
        else -> runCatching { ownList(reader.read(thread.workDir, thread.baseCommit, junk)) }.getOrElse { j3.changes.ThreadChanges(emptyList(), CHANGES_NOT_READ) }
      }
      val uncommitted = if (!wanted.uncommitted || several) null else runCatching { ownList(reader.readUncommitted(thread.workDir, junk)) }.getOrElse { j3.changes.ThreadChanges(emptyList(), CHANGES_NOT_READ) }
      // From the snapshot the transcript names at this moment.
      val turn = (turnSnapshotOf(thread.id) as? j3.changes.TurnSnapshot.Taken)?.takeIf { wanted.thisTurn && !several }
      // The folder as the thread names it now: a first turn can have given the thread its worktree since it was read above.
      val turnFolder = sessions.store.get(thread.id)?.workDir
      val thisTurn = if (turn == null || turnFolder == null) null else runCatching { ownList(reader.readThisTurn(turnFolder, thread.id, turn.index, junk)) }.getOrNull()
      val branchScope = if (!wanted.branchScope || branchBase == null) null else runCatching { ownList(reader.readBranch(thread.workDir, branchBase, junk)) }.getOrNull()
      val headCommit = if (!wanted.branchBase) null else runCatching { reader.head(thread.workDir) }.getOrNull()
      val branch = if (!wanted.branch || thread.baseCommit == null) null else runCatching { j3.git.readBranchState(thread.workDir, thread.baseBranch, thread.baseCommit) }.getOrNull()
      // A list and a comparison per snapshot.
      val details = wanted.snapshots
      val repository = !details || runCatching { WorktreeManager().isRepository(thread.workDir) }.getOrDefault(false)
      val snapshots = if (!details) null else if (!repository) emptyList() else runCatching { snapshotFacts(thread) }.getOrNull()
      // For the title bar, which is always on screen: one short command, and none for a thread with a branch of its own.
      val head = if (thread.branch != null) null else runCatching { j3.git.runGit(thread.workDir, "symbolic-ref", "--short", "-q", "HEAD").takeIf { it.ok }?.output?.trim()?.takeIf { it.isNotEmpty() } }.getOrNull()
      // Asked again here, after the git commands: a window hidden meanwhile has no file read for it.
      val viewed = if (!wanted.viewed || J3Window.CHANGES !in j3.ui.windows.windowsRead(shownWindows.value, thread.id in diffTabs.value)) emptySet() else runCatching { viewedOf(thread) }.getOrDefault(emptySet())
      FolderFacts(thread.id, actions, status, changes, uncommitted, turns, reads, branch, snapshots, repository, thisTurn, turn?.index, turnFolder, folder = thread.workDir, headBranch = head,
                  branchBase = branchBase, branchScope = branchScope, head = headCommit, viewed = viewed, repoChanges = repoChanges, repos = if (several || beside.isNotEmpty()) ofProject else emptyList(), others = others, ownPointers = ownPointers.values.toList())
    }
  }

  /**
   * Whether [made], the state made for the thread [id], is the state to show now: that thread is still the selected
   * one, it is in the folder the state names, and the snapshot from before its last turn is the one the state has.
   */
  private fun stillShown(id: String?, made: ThreadPanelState?): Boolean {
    if (selectedNow() != id) return false
    val thread = id?.let { sessions.store.get(it) }
    if (made == null || thread == null) return made == null && thread == null
    return made.threadId == thread.id && made.folder == thread.workDir && (made.scratch || made.turnSnapshot == turnSnapshotOf(thread.id))
  }

  private suspend fun state(threadId: String?, facts: FolderFacts?): ThreadPanelState? {
    val thread = threadId?.let { sessions.store.get(it) } ?: return null
    // What was read in another folder is not this folder's: the thread got its worktree since. The next read is of this one.
    val read = facts?.takeIf { it.folder == thread.workDir }
    // Whether a thread has a project is asked of the file system.
    return withContext(Dispatchers.IO) {
      val turn = turnSnapshotOf(thread.id)
      val taken = (turn as? j3.changes.TurnSnapshot.Taken)?.index
      // A turn has started since the folder was read: the list of the turn before is not shown as this turn's, and
      // the folder is read again at once, once per snapshot.
      val current = taken != null && read?.thisTurnOf == taken && read.thisTurnIn == thread.workDir
      if (taken != null && !current && right.choiceOf(thread.id).scope == j3.ui.right.ChangeScope.THIS_TURN && askedTurn != thread.id to taken) {
        askedTurn = thread.id to taken
        refresh()
      }
      threadPanelState(thread, read?.actions, read?.status, read?.changes, uncommitted = read?.uncommitted, turns = read?.turns ?: 0, folderReads = read?.reads ?: 0, branchState = read?.branch,
                       snapshots = read?.snapshots, repository = read?.repository ?: true, turnSnapshot = turn, thisTurn = read?.thisTurn?.takeIf { current },
                       headBranch = read?.headBranch, branchBase = read?.branchBase, branchScope = read?.branchScope, head = read?.head, viewed = read?.viewed.orEmpty())
        ?.copy(repoChanges = read?.repoChanges, repos = read?.repos.orEmpty(), others = read?.others.orEmpty(), ownPointers = read?.ownPointers.orEmpty())
    }
  }

  private companion object {
    const val REFRESH_EVERY_MS = 500L
    const val FOLDER_EVERY_MS = 2_000L
    const val SLOW_READ_MS = 1_000L
    const val USAGE_EVERY_MS = 30_000L
    const val RUN_BAR_EVERY_MS = 5_000L
    /** The most files a comparison opens. */
    const val MAX_COMPARED = 200
  }
}

/** How often [publishLatest] makes a state again that was out of date when it was made. */
private const val MAKE_AGAIN = 3

/**
 * Makes a state for each of [asked] and gives it to [publish]. A new ask ends the making for the ask before it, and
 * what that making still gives is dropped. A state is published only when [still] says, at that moment, that it is
 * the state of what was asked for. A state that is not is made again, [MAKE_AGAIN] times at most: the next ask
 * makes it then.
 */
internal suspend fun <A, S> publishLatest(asked: kotlinx.coroutines.flow.Flow<A>, make: suspend (A) -> S, still: (A, S) -> Boolean, publish: suspend (A, S) -> Unit) {
  asked.collectLatest { ask ->
    repeat(MAKE_AGAIN) {
      val made = make(ask)
      // A making that does not stop when it is told to still ends here.
      currentCoroutineContext().ensureActive()
      if (still(ask, made)) {
        publish(ask, made)
        return@collectLatest
      }
    }
  }
}

/** What a list of changes says when reading it failed in a way git's own words do not tell. */
internal const val CHANGES_NOT_READ: String = "Changes could not be read."
