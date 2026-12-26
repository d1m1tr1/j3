package j3.ui.windows

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.sync.withLock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ex.ToolWindowEx
import j3.ui.panel.ThreadPanelController
import j3.workspace.J3Workspace
import j3.ui.addJ3ComposeTab

/** What is saved of the folded blocks of the Details window, for the j3 window. */
private const val FOLDED_KEY = "j3.details.folded"

/** The Details window, on the right stripe: what needs the user, where the thread in front works, what its agent does and brings, and its snapshots. */
internal class DetailsWindowFactory : ToolWindowFactory, DumbAware {
  override suspend fun isApplicableAsync(project: Project): Boolean = J3Workspace.isWorkspace(project)

  @OptIn(kotlinx.coroutines.FlowPreview::class)
  override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
    val controller = project.service<ThreadPanelController>()
    // What stands beside the title of the window: the thread, or the project.
    val projectTitle = java.util.concurrent.atomic.AtomicReference<String?>(null)
    val header = DimTitleAction {
      val state = controller.state.value
      j3.ui.details.detailsHeader(controller.selectedThreadId(), state?.threadId, state?.title, projectTitle.get())
    }
    // The window is already titled "Details": an untitled single tab avoids a second title.
    toolWindow.addJ3ComposeTab("") {
      val panel by controller.state.collectAsState()
      val visible by controller.visible.collectAsState()
      val state = panel?.takeIf { visible == null || it.threadId == visible }
      val threadId = state?.threadId
      val sessions = j3.sessions.ThreadSessions.getInstance()
      // What the agent announced for the session, when the thread has one: the group Commands.
      // The session is found off the UI thread: making one is not work for a composition.
      val commands by androidx.compose.runtime.key(threadId) {
        produceState(emptyList<j3.agents.AgentCommand>()) {
          val found = threadId?.let { id ->
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { sessions.getOrNull(id) }
          } ?: return@produceState
          found.commands.collect { value = it }
        }
      }
      // `Read again` reads the setup again.
      var again by remember { androidx.compose.runtime.mutableStateOf(0) }
      val agentId = state?.agentId
      // Read off the UI thread, once for a thread, its folder, its agent, and its commands: not with every word of the agent.
      val setupRead by produceState<j3.ui.details.SetupRead?>(null, threadId, state?.folder, agentId, commands, again) {
        val now = state
        value = if (now == null) null else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
          val agent = sessions.store.get(now.threadId)?.agentId.orEmpty()
          j3.ui.details.SetupRead(now.threadId, now.folder, agent, j3.setup.readSetupView(agent, now.folder, commands))
        }
      }
      // What was read for another thread, folder, or agent is never shown under the current one.
      val setup = j3.ui.details.setupFor(setupRead, threadId, state?.folder, agentId)
      val threads = remember { project.service<j3.ui.ThreadsController>() }
      val filter by threads.projectFilter.collectAsState()
      var picked by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
      val artifactsReader = remember { ArtifactsReader(sessions.store, deleting = { sessions.isDeleting(it) }) }
      // One cached ChangesReader per folder & scope; refreshed only on file changes, base/folder changes, or explicit refresh (never on streamed transcript writes).
      val changesCache = remember { DetailsChangesCache() }
      val cachedChanges = remember { java.util.concurrent.atomic.AtomicReference<Pair<DetailsChangesKey, j3.changes.ThreadChanges?>?>(null) }
      val clearedEarlier = remember { androidx.compose.runtime.mutableStateMapOf<String, Int>() }
      var clearedRevision by remember { androidx.compose.runtime.mutableStateOf(0) }
      val currentFolder = remember { java.util.concurrent.atomic.AtomicReference<String?>(null) }
      androidx.compose.runtime.SideEffect { currentFolder.set(state?.folder) }
      var folderFileVersion by remember { androidx.compose.runtime.mutableStateOf(0L) }
      var settledFileVersion by remember { androidx.compose.runtime.mutableStateOf(0L) }
      androidx.compose.runtime.LaunchedEffect(folderFileVersion) {
        if (folderFileVersion > 0L) {
          kotlinx.coroutines.delay(DETAILS_CHANGES_DEBOUNCE_MS)
          settledFileVersion = folderFileVersion
        }
      }
      androidx.compose.runtime.DisposableEffect(project) {
        val bus = project.messageBus.connect()
        bus.subscribe(com.intellij.openapi.vfs.VirtualFileManager.VFS_CHANGES, object : com.intellij.openapi.vfs.newvfs.BulkFileListener {
          override fun after(events: List<com.intellij.openapi.vfs.newvfs.events.VFileEvent>) {
            val folder = currentFolder.get()?.trimEnd('/') ?: return
            if (events.any { ev -> val p = ev.path; p == folder || p.startsWith("$folder/") }) {
              com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater {
                if (!project.isDisposed) folderFileVersion++
              }
            }
          }
        })
        onDispose { bus.disconnect() }
      }
      val snapshotsKey = snapshotChangeKey(state?.snapshots)
      val changesRead by produceState<Pair<DetailsChangesKey, j3.changes.ThreadChanges?>?>(
        null, threadId, state?.folder, state?.baseCommit, state?.baseBranch, state?.worktree, state?.sinceStart, state?.sinceStartBase, state?.turns, snapshotsKey, settledFileVersion, again,
      ) {
        val id = threadId ?: run {
          cachedChanges.set(null)
          value = null
          return@produceState
        }
        val thread = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { sessions.store.get(id) } ?: return@produceState
        val scope = detailsChangeScope(thread)
        val key = DetailsChangesKey(thread.id, thread.workDir, scope, thread.baseCommit, thread.baseBranch)
        val reused = reusableSinceStart(state, thread, scope)
        val read = reused ?: (changesCache.readCoalesced(thread, scope) ?: return@produceState)
        // Reject stale results if folder or base changed while git ran.
        val after = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { sessions.store.get(id) } ?: return@produceState
        val afterKey = DetailsChangesKey(after.id, after.workDir, detailsChangeScope(after), after.baseCommit, after.baseBranch)
        if (afterKey != key) return@produceState
        val pair = key to read
        cachedChanges.set(pair)
        value = pair
      }
      val model = remember {
        j3.ui.details.DetailsModel(
          thread = { sessions.store.get(it) }, threads = { j3.projects.shownThreads(sessions.store.list()).filter { thread -> !sessions.isDeleting(thread.id) } },
          transcript = { sessions.store.peekTranscript(it) }, projects = { j3.projects.J3Projects().list() },
          repos = { j3.repos.RepoService.getInstance().lists()[it].orEmpty() },
          notes = { id -> runCatching { sessions.store.notesFile(id) }.getOrNull() },
          artifacts = { thread -> artifactsReader.rows(j3.artifacts.ArtifactPlace.Thread(thread.id, thread.projectPath)) },
          choices = { thread ->
            val session = sessions.getOrNull(thread.id)
            j3.ui.details.ThreadChoices(
              j3.ui.details.modeInForce(thread, j3.agents.AgentDefinitions.byId(thread.agentId), session?.reportedModes?.value),
              session?.models?.value.orEmpty(), session?.efforts?.value.orEmpty(),
            )
          },
          version = { thread -> j3.ui.details.versionFactsNow(thread, sessions.getOrNull(thread.id)) },
          reviewer = { thread -> project.service<j3.ui.panel.ReviewerPicks>().fit(thread) },
          runs = { id -> runCatching { j3.threads.ThreadRuns.read(sessions.store, id) }.getOrDefault(emptyList()) },
          waitingFiles = { id -> runCatching { j3.threads.ThreadWaitingMessages.read(sessions.store, id) }.getOrDefault(emptyList()) },
          changes = { thread ->
            val wantedKey = DetailsChangesKey(thread.id, thread.workDir, detailsChangeScope(thread), thread.baseCommit, thread.baseBranch)
            cachedChanges.get()?.takeIf { it.first == wantedKey }?.second
          },
          clearedBeforeTurn = { id -> clearedEarlier[id] ?: 0 },
        )
      }
      // The conversation changes many times a second while an agent writes: looked at once a second at most. A clock moves what runs.
      val revision by remember { sessions.store.revision.sample(DETAILS_EVERY_MS) }.collectAsState(0L)
      val tick by produceState(0L) {
        while (true) {
          kotlinx.coroutines.delay(DETAILS_CLOCK_MS)
          value++
        }
      }
      // Made off the UI thread: it reads the conversation, looks at files and, with no thread in front, asks git.
      val spaces by j3.workspaces.WorkspacesService.getInstance().changes.collectAsState()
      // The hosts of pages: a host removed takes its pages out of Details › Artifacts at once.
      val pageHosts by j3.settings.J3SettingsService.getInstance().values.collectAsState()
      // The row Version changes also with no word in the thread: an update, a look, a command that ended.
      val versions by produceState(0L, threadId) {
        val session = threadId?.let { id -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { sessions.getOrNull(id) } }
        j3.ui.details.versionChanges(session).collect { value++ }
      }
      val made by produceState<j3.ui.details.DetailsFacts?>(null, state, setup, filter, picked, revision, tick, again, spaces, pageHosts.artifactHosts, versions, pageHosts.agentVersionLook, changesRead, clearedRevision) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
          model.facts(j3.ui.details.DetailsAsk(state, setup, filter, picked, windowSpace(project)))
        }
      }
      // What was made for another thread is not shown for this one.
      val facts = j3.ui.details.shownFacts(made, threadId, state?.title.orEmpty(), state?.folder)
      val terminals = remember { project.service<j3.ui.panel.ThreadTerminals>() }
      val terminalsRevision by terminals.revision.collectAsState()
      val owner = threadId ?: facts.project?.path?.let { projectOwner(it) }
      val open = remember(owner, terminalsRevision) { owner?.let { terminals.of(it).associate { entry -> entry.name to entry.id } }.orEmpty() }
      androidx.compose.runtime.LaunchedEffect(visible, panel?.threadId, facts.threadId, facts.title, facts.project?.path) {
        projectTitle.set(facts.title.takeIf { facts.threadId == null && panel == null })
        header.refresh()
        DetailsDev.title.value = facts.title
        DetailsDev.about.value = facts.threadId ?: facts.project?.path
      }
      val properties = remember { com.intellij.ide.util.PropertiesComponent.getInstance(project) }
      var folded by remember { androidx.compose.runtime.mutableStateOf(j3.ui.details.foldedOf(properties.getValue(FOLDED_KEY))) }
      val setupFiles = remember(controller) { withSetupFiles(project, controller.actions) }
      val openDocument: (String) -> Unit = { path -> facts.threadId?.let { controller.openDocument(it, path, facts.workspace?.folder) { again++ } } }
      // The thread and the documents the window shows now: what a choice of a menu that is still open is checked against.
      val shownDocuments = remember { java.util.concurrent.atomic.AtomicReference<Pair<String?, List<String>>>(null to emptyList()) }
      androidx.compose.runtime.SideEffect { shownDocuments.set(facts.threadId to facts.documents.map { it.path }) }
      val stillShown = { id: String, row: j3.ui.details.DocumentRow -> shownDocuments.get().let { (thread, paths) -> j3.ui.details.documentStillShown(thread, paths, id, row.path) } }
      val sendDocument: ((j3.ui.details.DocumentRow, Boolean) -> Unit)? = facts.threadId?.let { id -> { row, ask ->
        // Details shows a thread also behind the tab of one of its files: the list opens while Details still shows this thread and this document.
        j3.ui.chat.showSendPopup(project, j3.ui.chat.SendFrom(id), j3.sessions.documentPiece(row.title, row.path), null, ask) { stillShown(id, row) }
      } }
      // The thread's live work (#79): its session's state, the clock, and what the user folded.
      // The session is kept with the thread it was found for: while another thread's loads, the last one is not
      // shown and its items cannot be stopped from this thread's Details.
      val foundSession by produceState<Pair<String, j3.sessions.ThreadSession?>?>(null, threadId) {
        value = null
        value = threadId?.let { id -> id to kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { sessions.getOrNull(id) } }
      }
      val liveSession = foundSession?.takeIf { it.first == threadId }?.second
      val liveThread = foundSession?.first?.takeIf { it == threadId }
      // Keyed by the session: what was collected of the last one is not kept for the next.
      val liveState = androidx.compose.runtime.key(liveSession) {
        remember { liveSession?.liveWork ?: kotlinx.coroutines.flow.MutableStateFlow(j3.sessions.LiveWorkState()) }.collectAsState().value
      }
      val queuedNow = androidx.compose.runtime.key(liveSession) {
        remember { liveSession?.queued ?: kotlinx.coroutines.flow.MutableStateFlow(emptyList()) }.collectAsState().value
      }
      val queueView = androidx.compose.runtime.key(liveSession) {
        remember { liveSession?.queue ?: kotlinx.coroutines.flow.MutableStateFlow(j3.sessions.QueueView()) }.collectAsState().value
      }
      val canSteerNow = androidx.compose.runtime.key(liveSession) {
        remember { liveSession?.canSteer ?: kotlinx.coroutines.flow.MutableStateFlow(false) }.collectAsState().value
      }
      // While something lives its time says seconds: a clock of a second, only then.
      val liveClock by produceState(0L, liveState.live.isNotEmpty()) {
        if (liveState.live.isEmpty()) return@produceState
        while (true) {
          kotlinx.coroutines.delay(LIVE_CLOCK_MS)
          value++
        }
      }
      // One map of fold choices indexed by (threadId, group) for all collapsible groups and reference rows (A15).
      val threadFolds = remember { androidx.compose.runtime.mutableStateMapOf<String, Boolean>() }
      // Read only for the subagents whose fold is open: the transcript is not read each second for nothing.
      val openAgents = liveState.entries.filter { it.kind == j3.sessions.LiveKind.SUBAGENT && threadFolds["$liveThread|item|${it.key}"] == true }.map { it.toolKey }.toSet()
      val liveSteps by produceState(emptyMap<String, j3.ui.details.StepsView>(), liveThread, revision, openAgents, liveClock) {
        val id = liveThread ?: run { value = emptyMap(); return@produceState }
        val keys = openAgents
        if (keys.isEmpty()) { value = emptyMap(); return@produceState }
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { j3.ui.details.subagentSteps(sessions.store.peekTranscript(id), keys, System.currentTimeMillis()) }
      }
      // Running now's Details (#79 Call 14): its request is taken once, by this window showing its thread. Now and
      // the Background group unfold, and after the layout the focus goes to the first item (or the group's head).
      val reveal = remember { DetailsReveal.getInstance(project) }
      val revealAsked by reveal.requests.pending.collectAsState()
      val focusFirst = remember { androidx.compose.ui.focus.FocusRequester() }
      // Opened onto the group: when the last item ends meanwhile, `Nothing runs in the background now.` says so.
      var openedOnto by remember(threadId) { androidx.compose.runtime.mutableStateOf(false) }
      // The request taken: its id, which the focus waits on. Taken and unfolded with no wait, so that the
      // recomposition that the taking causes cancels nothing.
      var revealTaken by remember(threadId) { androidx.compose.runtime.mutableStateOf<Long?>(null) }
      androidx.compose.runtime.LaunchedEffect(revealAsked, liveThread) {
        val id = liveThread ?: return@LaunchedEffect
        val taken = reveal.requests.take(id, System.currentTimeMillis()) ?: return@LaunchedEffect
        if (j3.ui.details.BlockId.NOW.name in folded) {
          folded = folded - j3.ui.details.BlockId.NOW.name
          properties.setValue(FOLDED_KEY, j3.ui.details.foldedSaved(folded))
        }
        threadFolds["$id|${j3.ui.details.LiveGroup.Background.name}"] = false
        openedOnto = true
        revealTaken = taken.id
      }
      // Keyed by the thread too: a switch meanwhile ends the wait, and focuses nothing of the other thread.
      androidx.compose.runtime.LaunchedEffect(revealTaken, threadId) {
        if (revealTaken == null) return@LaunchedEffect
        // Once the unfolded blocks are laid out the item takes the focus, which brings it into view.
        focusWhenLaidOut(focusFirst)
      }
      val shownLive = liveSession?.let { session ->
        j3.ui.details.liveGroups(liveState, liveState.turnRuns, queuedNow.isNotEmpty(), session.agentConnected(), openedOnto, remember(tick, liveClock, liveState) { System.currentTimeMillis() }, session.askableOwner())
      }
      val liveActions = j3.ui.details.LiveActions(
        groupFolded = { group -> threadFolds["$threadId|${group.name}"] ?: (group != j3.ui.details.LiveGroup.Background) },
        toggleGroup = { group -> threadFolds["$threadId|${group.name}"] = !(threadFolds["$threadId|${group.name}"] ?: (group != j3.ui.details.LiveGroup.Background)) },
        itemOpen = { key -> threadFolds["$threadId|item|$key"] == true },
        toggleItem = { key -> threadFolds["$threadId|item|$key"] = threadFolds["$threadId|item|$key"] != true },
        // To the thread whose session drew the item, and only while it is the one shown.
        showInChat = { item -> liveThread?.takeIf { ownsItem(liveSession, item) }?.let { showInThread(project, it, item.toolKey) } },
        stop = { item -> liveSession?.takeIf { ownsItem(it, item) }?.stopLive(listOf(item.key)) },
        output = { item -> j3.ui.details.rememberOutput(item, liveSession?.takeIf { ownsItem(it, item) }) },
        showAll = { item -> liveSession?.takeIf { ownsItem(it, item) }?.let { j3.ui.files.OutputTabs.getInstance(project).show(item.entry, it) } },
        steps = { item -> liveSteps[item.toolKey] },
        focusFirst = focusFirst,
      )
      val forced by DetailsDev.folded.collectAsState()
      val actions = j3.ui.details.DetailsActions(
        toggle = { id ->
          folded = j3.ui.details.foldedAfter(folded, id)
          properties.setValue(FOLDED_KEY, j3.ui.details.foldedSaved(folded))
        },
        groupOpen = if (forced != null) null else { group, defaultOpen ->
          val id = threadId
          if (id == null) defaultOpen else threadFolds["$id|open|$group"] ?: defaultOpen
        },
        toggleGroup = if (forced != null) null else { group, defaultOpen ->
          val id = threadId
          if (id != null) {
            val k = "$id|open|$group"
            threadFolds[k] = !(threadFolds[k] ?: defaultOpen)
          }
        },
        // To the thread whose card was drawn: a key is a thread's own, and names nothing in another thread.
        answer = { card, choice -> facts.threadId?.let { controller.answer(it, card.key, choice, card.revision) } },
        showInThread = { key -> threadId?.let { showInThread(project, it, key) } },
        openThread = { id -> project.service<j3.ui.ThreadsController>().actions.open(id) },
        openArtifact = { row -> act(project, artifactsReader, row, "Open") },
        allArtifacts = { threadId?.let { id -> showArtifactsOf(project, id, sessions.store.get(id)?.projectPath) } },
        openTerminal = controller.actions.openTerminal,
        openWait = { row -> row.url?.let { com.intellij.ide.BrowserUtil.browse(it) } },
        stopWait = { row ->
          facts.threadId?.let { id ->
            com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread { j3.talk.stopWait(sessions.store, id, row.id, System.currentTimeMillis(), byUser = true) }
          }
        },
        askAgain = {
          facts.threadId?.let { id ->
            com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread { if (sessions.store.get(id) != null) sessions.store.setIssueAutoGrant(id, null) }
          }
        },
        versionLink = { link ->
          val update = link.update
          if (update == null) j3.settings.installPage(link.agentId)?.let { com.intellij.ide.BrowserUtil.browse(it) }
          else j3.settings.AgentUpdatesService.getInstance().press(
            project, null, update, newest = j3.settings.AgentVersionsService.getInstance().versions.newest.value[link.agentId]?.takeIf { it.program == update.program.path && it.version == update.wanted }, threadId = facts.threadId,
          )
        },
        pickLabel = { facts.threadId?.let { project.service<j3.ui.ThreadsController>().pickLabel(it) } },
        pickReviewer = { host, bounds -> facts.threadId?.let { id -> project.service<j3.ui.panel.ReviewerPicks>().pickForThread(id, host, bounds) { shownDocuments.get().first == id } } },
        startReview = {
          facts.threadId?.let { id ->
            val thread = sessions.store.get(id)
            val count = facts.work.files?.count ?: facts.changedFiles.size
            val scope = thread?.let(::detailsChangeScope) ?: j3.ui.right.ChangeScope.SINCE_START
            val base = thread?.baseBranch ?: state?.baseBranch
            val label = j3.ui.right.scopeLabel(scope, base)
            project.service<j3.ui.panel.ReviewerPicks>().review(id, scope, base, count, label, { null }, { count }, restart = false)
          }
        },
        reviewAgain = {
          facts.threadId?.let { id ->
            val thread = sessions.store.get(id)
            val count = facts.work.files?.count ?: facts.changedFiles.size
            val scope = thread?.let(::detailsChangeScope) ?: j3.ui.right.ChangeScope.SINCE_START
            val base = thread?.baseBranch ?: state?.baseBranch
            val label = j3.ui.right.scopeLabel(scope, base)
            project.service<j3.ui.panel.ReviewerPicks>().review(id, scope, base, count, label, { null }, { count }, restart = true)
          }
        },
        stopReview = { reviewId ->
          com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread {
            kotlinx.coroutines.runBlocking { sessions.getOrNull(reviewId)?.stop() }
          }
        },
        signInReviewer = { _ -> j3.settings.showJ3Settings(project, j3.settings.SettingsPage.AGENTS) },
        openChanges = {
          com.intellij.openapi.wm.ToolWindowManager.getInstance(project).getToolWindow(j3.ui.windows.J3Window.CHANGES.id)?.activate(null)
        },
        sendQueuedNow = { messageId ->
          liveSession?.sendNow(messageId)
        },
        clearEarlierTasks = {
          facts.threadId?.let { id ->
            val turnCutoff = facts.currentTurn.coerceAtLeast(1)
            clearedEarlier[id] = maxOf(clearedEarlier[id] ?: 0, turnCutoff)
            clearedRevision++
          }
        },
        resumeAfterLimit = facts.threadId?.let { id ->
          {
            com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread {
              val thread = sessions.store.get(id) ?: return@executeOnPooledThread
              val until = thread.limitedUntil ?: return@executeOnPooledThread
              if (!j3.usage.isLimited(thread, System.currentTimeMillis() / 1000)) return@executeOnPooledThread
              sessions.store.allowContinue(id)
              sessions.store.setContinueAt(id, until, seenUpdatedAt = thread.updatedAt, unlessWithdrawn = true)
            }
          }
        },
        cancelContinue = facts.threadId?.let { id ->
          {
            val pressedOn = sessions.store.withdrawContinue(id)
            com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread {
              sessions.store.cancelContinue(id, pressedOn)
            }
          }
        },
        changeAgent = facts.threadId?.let { id ->
          {
            project.service<j3.ui.ThreadsController>().actions.open(id)
            j3.ui.chat.ComposerRequests.openPicker(id)
          }
        },
        showFolder = { state?.folder?.let { revealFolder(java.nio.file.Path.of(it)) } },
        copyPath = { state?.folder?.let { copyText(j3.shownFullPath(it)) } },
        runCommand = { row ->
          val path = facts.project?.path
          if (threadId != null) controller.runScript(threadId, row.name, row.command)
          else if (path != null) controller.runProjectScript(path, row.name, row.command)
        },
        stopCommand = { row -> if (owner != null && row.terminal != null) terminals.close(owner, row.terminal) },
        setUpCommands = {
          val path = facts.project?.path
          if (threadId != null) controller.actions.projectCommands()
          else if (path != null) j3.actions.openProjectCommands(project, folder = { j3.actions.editFolders(path, null) }) { again++ }
        },
        copyText = ::copyText,
        openDocument = openDocument,
        openNotes = { facts.threadId?.let { controller.openNotes(it) } },
        sendDocument = sendDocument,
        documentMenu = facts.threadId?.let { id ->
          sendDocument?.let { send -> { row -> showDocumentMenu(project, row, { stillShown(id, row) }, { openDocument(row.path) }, send) } }
        },
        openSetupFile = setupFiles.openSetupFile,
        openSetupFolder = { facts.setup?.folder?.let { revealFolder(it) } },
        manageSetup = { facts.setup?.cli?.let { cli -> threadId?.let { controller.openTerminal(it, cli, cli) } } },
        readSetupAgain = { again++ },
        addProject = { threads.addProject() },
        allWorkspaces = { j3.ui.showWorkspacesWindow() },
        // Each is the user's click, for the thread whose line was drawn. The files are copied off the UI thread; what
        // is said afterwards names files and counts them, and nothing else.
        copySetupFiles = { names ->
          facts.threadId?.let { id ->
            setupCopy(project, id, names, always = false) { again++ }
          }
        },
        alwaysCopySetupFiles = { names ->
          facts.threadId?.let { id ->
            setupCopy(project, id, names, always = true) { again++ }
          }
        },
        askUsage = controller.actions.askUsage,
        compareSnapshot = controller.actions.compareSnapshot,
        restoreSnapshot = controller.actions.restoreSnapshot,
        // In a workspace the row chooses the project in the title bar, which says it too.
        pickProject = { path -> if (facts.space != null) threads.showProject(path) else picked = path },
        projectTerminal = {
          facts.project?.path?.let { path ->
            controller.showTerminalWindow()
            terminals.openIn(projectOwner(path), path, terminalTabName(terminals.shell(), null, path))
          }
        },
        rescan = {
          facts.project?.path?.let { j3.repos.RepoService.getInstance().rescan(it) }
          again++
        },
        live = liveActions,
      )
      // What the thread holds and waits for, of the things only one thread may hold.
      val held by j3.actions.ResourceHolders.shared.revision.collectAsState()
      val resources = remember(held, facts.threadId) { facts.threadId?.let { j3.actions.ResourceHolders.shared.view(it) } }
      val withWork = j3.ui.details.withLiveWork(
        facts.copy(live = shownLive),
        liveSession?.let { liveState },
        queueView,
        canSteerNow,
        waitingForUser = facts.needsYou != null || facts.now?.waiting?.forUser == true,
      )
      j3.ui.details.DetailsView(j3.ui.details.withResources(j3.ui.details.withTerminals(withWork, open), resources) { id -> sessions.store.get(id)?.title ?: id }, forced ?: folded, actions)
    }
    // Beside the title, dim: the thread the details are of, or the project.
    (toolWindow as? ToolWindowEx)?.setTabActions(header)
  }
}

/** For dev runs alone: the blocks that are drawn folded, whatever the user folded. Null in every other run. */
internal object DetailsDev {
  val folded = kotlinx.coroutines.flow.MutableStateFlow<Set<String>?>(null)

  /** What stands beside the title of the window, as it was last drawn: for the line of a dev command. */
  val title = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

  /** Whom the window was last drawn about: the thread's id, else the project's folder; null for all projects. */
  val about = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
}

private const val DETAILS_EVERY_MS = 1_000L
private const val DETAILS_CLOCK_MS = 20_000L
private const val LIVE_CLOCK_MS = 1_000L

/** How long the focus of Running now's Details waits for the unfolded group to be laid out, in milliseconds. */
private const val REVEAL_LAYOUT_MS = 2_000L
private const val REVEAL_STEP_MS = 16L

/** Focuses [focus] once its part is laid out: tried each step until [REVEAL_LAYOUT_MS]; with no part, nothing. */
private suspend fun focusWhenLaidOut(focus: androidx.compose.ui.focus.FocusRequester) {
  var waited = 0L
  while (waited <= REVEAL_LAYOUT_MS) {
    try {
      // Taken when the part is there: a request that the part did not take is tried again.
      val taken: Any = focus.requestFocus()
      if (taken != false) return
      kotlinx.coroutines.delay(REVEAL_STEP_MS)
      waited += REVEAL_STEP_MS
    }
    catch (_: IllegalStateException) {
      kotlinx.coroutines.delay(REVEAL_STEP_MS)
      waited += REVEAL_STEP_MS
    }
  }
}

/** Whether [item] is one of [session]'s entries, with the same owner: what an item's button acts on. */
internal fun ownsItem(session: j3.sessions.ThreadSession?, item: j3.ui.details.LiveItem): Boolean =
  session != null && session.liveWork.value.entries.any { it.key == item.key && it.owner == item.entry.owner }

/** Brings the tab of the thread [threadId] to the front and shows the line of the item [key] in it. On the UI thread. */
internal fun showInThread(project: Project, threadId: String, key: String) {
  if (project.isDisposed) return
  com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project).openFile(project.service<j3.ui.chat.ThreadFiles>().file(threadId), true)
  j3.ui.chat.FindRequests.show(threadId, key)
}

/** Shows [folder] in the file manager of the system, when it is a folder at that moment. Asked off the UI thread. */
private fun revealFolder(folder: java.nio.file.Path) {
  com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread {
    if (java.nio.file.Files.isDirectory(folder)) com.intellij.ide.actions.RevealFileAction.openDirectory(folder)
  }
}

/**
 * The menu of the document [row] of Details, at the pointer: [open] and the two of [send]. `Open` is not enabled for
 * a document that cannot be opened. A choice acts only while [shown] says that Details still shows the document.
 * Nothing is sent when the menu opens. On the UI thread.
 */
private fun showDocumentMenu(project: Project, row: j3.ui.details.DocumentRow, shown: () -> Boolean, open: () -> Unit, send: (j3.ui.details.DocumentRow, Boolean) -> Unit) {
  val group = com.intellij.openapi.actionSystem.DefaultActionGroup()
  for ((entry, enabled) in j3.ui.details.documentMenuEntries(canOpen = row.state == j3.threads.DocState.THERE)) {
    // As in the menu of the Artifacts window: a line before the two that go to another thread.
    if (entry == j3.ui.chat.SEND_TO_THREAD) group.addSeparator()
    group.add(object : com.intellij.openapi.project.DumbAwareAction(entry) {
      override fun getActionUpdateThread() = com.intellij.openapi.actionSystem.ActionUpdateThread.EDT
      override fun update(e: com.intellij.openapi.actionSystem.AnActionEvent) {
        e.presentation.isEnabled = enabled
      }
      override fun actionPerformed(e: com.intellij.openapi.actionSystem.AnActionEvent) {
        if (!enabled || !shown()) return
        when (entry) {
          j3.ui.chat.SEND_TO_THREAD -> send(row, false)
          j3.ui.chat.ASK_ANOTHER_THREAD -> send(row, true)
          else -> open()
        }
      }
    })
  }
  val component = com.intellij.openapi.wm.WindowManager.getInstance().getFrame(project)?.rootPane ?: return
  val popup = j3.ui.selectPopup(null, group, com.intellij.ide.DataManager.getInstance().getDataContext(component), showDisabled = true, icons = true)
  java.awt.MouseInfo.getPointerInfo()?.location?.let { popup.show(com.intellij.ui.awt.RelativePoint(it)) } ?: popup.showCenteredInCurrentWindow(project)
}

private fun copyText(text: String) = com.intellij.openapi.ide.CopyPasteManager.getInstance().setContents(java.awt.datatransfer.StringSelection(text))

/** [actions] with the opening of a file of the agent's setup: as a tab that is read. */
private fun withSetupFiles(project: Project, actions: j3.ui.panel.ThreadPanelActions) = j3.ui.panel.ThreadPanelActions(
  openTerminal = actions.openTerminal, projectCommands = actions.projectCommands, commit = actions.commit, gitLog = actions.gitLog, askUsage = actions.askUsage,
  compareSnapshot = actions.compareSnapshot, restoreSnapshot = actions.restoreSnapshot,
  openSetupFile = { asked, moved -> openSetupText(project, asked, moved) },
)

/** On the tab of a file of a setup: the path of the row that opened it. A second click on the row takes the place of that tab. */
private val SETUP_ROW = com.intellij.openapi.util.Key.create<java.nio.file.Path>("j3.setup.row")

/**
 * Opens the file of the row [asked] as a tab that is read, or calls [moved] on the UI thread when it may not be
 * opened any more. Asked at the click, whatever made the row. The tab shows the text that was read through the
 * check ([j3.setup.textToOpen]), and no file of the disk: nothing can be put in the place of the file between the
 * check and the tab.
 */
internal fun openSetupText(project: Project, asked: j3.setup.SetupFile, moved: () -> Unit) {
  val application = com.intellij.openapi.application.ApplicationManager.getApplication()
  application.executeOnPooledThread {
    val read = j3.setup.textToOpen(asked)
    application.invokeLater {
      if (project.isDisposed) return@invokeLater
      if (read == null) {
        moved()
        return@invokeLater
      }
      val manager = com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project)
      // Nothing is kept of a tab after it closes: the tabs that are open are asked.
      for (open in manager.openFiles) if (open.getUserData(SETUP_ROW) == asked.file) manager.closeFile(open)
      val shown = com.intellij.testFramework.LightVirtualFile(read.name, read.text).apply { isWritable = false }
      shown.putUserData(SETUP_ROW, asked.file)
      manager.openFile(shown, true)
    }
  }
}

/**
 * The two buttons of the line about setup files, for the thread [threadId] as it is now: `Copy now` copies [names]
 * from its project folder into its worktree, and with [always] they are listed in the project's `j3.json`. Off the
 * UI thread; [done] runs on it afterwards. A thread that has no worktree any more gets nothing.
 */
private fun setupCopy(project: com.intellij.openapi.project.Project, threadId: String, names: List<String>, always: Boolean, done: () -> Unit) {
  val application = com.intellij.openapi.application.ApplicationManager.getApplication()
  application.executeOnPooledThread {
    val thread = j3.sessions.ThreadSessions.getInstance().store.get(threadId)
    val worktree = thread?.worktreePath
    val said: Pair<String, Boolean>? = when {
      thread == null || worktree == null -> null
      always -> j3.ui.details.alwaysCopySetupFiles(thread.projectPath, names)?.let { it to true } ?: (j3.ui.details.alwaysSaid(names.count { it in j3.ui.details.SETUP_FILES }) to false)
      else -> try {
        j3.ui.details.copyNowProblem(j3.ui.details.copySetupFiles(thread.projectPath, worktree, names))?.let { it to true }
      }
      catch (_: Exception) {
        "The setup files could not be copied." to true
      }
    }
    application.invokeLater {
      if (project.isDisposed) return@invokeLater
      if (said != null) {
        com.intellij.notification.NotificationGroupManager.getInstance().getNotificationGroup("j3.threads")
          .createNotification(said.first, if (said.second) com.intellij.notification.NotificationType.WARNING else com.intellij.notification.NotificationType.INFORMATION).notify(project)
      }
      done()
    }
  }
}

/**
 * The workspace of the window of [project], for Details: its Works in row, and with no thread in front its block and
 * the head. Null for a window that is no workspace's. Reads the store: off the UI thread.
 */
internal fun windowSpace(project: com.intellij.openapi.project.Project): j3.ui.details.WindowSpace? {
  val id = j3.workspace.J3Workspace.workspaceIdOf(project) ?: return null
  val service = j3.workspaces.WorkspacesService.getInstance()
  val all = runCatching { service.all() }.getOrDefault(emptyList())
  return j3.ui.details.windowSpaceOf(id, all) { runCatching { service.projectsOf(id) }.getOrDefault(emptyList()) }
}

/** Key identifying a cached git comparison for Details so stale folder/base results are never shown. */
internal data class DetailsChangesKey(
  val threadId: String,
  val folder: String,
  val scope: j3.ui.right.ChangeScope,
  val baseCommit: String?,
  val baseBranch: String?,
)

/** Debounce window before reading git after a burst of VFS file changes in Details. */
internal const val DETAILS_CHANGES_DEBOUNCE_MS: Long = 300L

/** Details starts with the same comparison scope as Changes: Since start, in every thread. */
internal fun detailsChangeScope(thread: j3.threads.J3Thread): j3.ui.right.ChangeScope = j3.ui.right.ChangeScope.SINCE_START

/**
 * Reuses [state]'s already-read Since-start comparison only when it was provably read in [thread.workDir] against
 * [thread.baseCommit] (via [ThreadPanelState.sinceStartBase]); returns null otherwise so Details reads with its own cache.
 */
internal fun reusableSinceStart(
  state: j3.ui.panel.ThreadPanelState?,
  thread: j3.threads.J3Thread,
  scope: j3.ui.right.ChangeScope,
): j3.changes.ThreadChanges? {
  if (scope != j3.ui.right.ChangeScope.SINCE_START || state == null || state.sinceStart == null) return null
  if (state.folder != thread.workDir || state.sinceStartBase != thread.baseCommit) return null
  return state.sinceStart
}

/** Stable snapshot key that ignores ticking age text ("now" -> "1m") and changes only when snapshots are added or removed. */
internal fun snapshotChangeKey(snapshots: j3.ui.panel.SnapshotsSection?): Any? =
  snapshots?.let { it.older to it.rows.map { r -> r.index } }

/**
 * Retains one [j3.changes.ChangesReader] per active folder and scope, and coalesces concurrent triggers so at most
 * one git read runs and superseded waiters drop out instead of queueing behind a blocking lock.
 */
internal class DetailsChangesCache(
  private val loader: ((j3.threads.J3Thread, j3.ui.right.ChangeScope) -> j3.changes.ThreadChanges)? = null,
) {
  private data class Key(val workDir: String, val scope: j3.ui.right.ChangeScope, val baseBranch: String?, val baseCommit: String?)
  private var key: Key? = null
  private var reader: j3.changes.ChangesReader? = null
  private val runLock = kotlinx.coroutines.sync.Mutex()
  private val latestTicket = java.util.concurrent.atomic.AtomicLong(0L)

  suspend fun readCoalesced(thread: j3.threads.J3Thread, scope: j3.ui.right.ChangeScope = detailsChangeScope(thread)): j3.changes.ThreadChanges? {
    val ticket = latestTicket.incrementAndGet()
    return runLock.withLock {
      if (latestTicket.get() != ticket) return@withLock null
      kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        if (latestTicket.get() != ticket) null else read(thread, scope)
      }
    }
  }

  @Synchronized
  fun read(thread: j3.threads.J3Thread, scope: j3.ui.right.ChangeScope = detailsChangeScope(thread)): j3.changes.ThreadChanges {
    if (loader != null) return loader.invoke(thread, scope)
    if (thread.baseCommit == null && thread.sessionId == null) return j3.changes.ThreadChanges(emptyList(), null)
    return try {
      val wanted = Key(thread.workDir, scope, thread.baseBranch, thread.baseCommit)
      val active = if (key == wanted && reader != null) reader!! else j3.changes.ChangesReader().also { key = wanted; reader = it }
      when (scope) {
        j3.ui.right.ChangeScope.SINCE_START -> active.read(thread.workDir, thread.baseCommit)
        j3.ui.right.ChangeScope.BRANCH -> active.readBranch(thread.workDir, thread.baseBranch.orEmpty())
        else -> active.readUncommitted(thread.workDir)
      }
    }
    catch (_: Exception) {
      j3.changes.ThreadChanges(emptyList(), "The changes could not be read.")
    }
  }
}
