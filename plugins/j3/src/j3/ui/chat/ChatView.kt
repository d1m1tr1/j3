package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.project.Project
import j3.agents.FileDiff
import j3.agents.ToolStatus
import j3.form
import j3.permissions.label
import j3.threads.TranscriptItem
import j3.ui.boxDropTarget
import j3.ui.kit.Kit
import j3.ui.kit.KitButton
import j3.ui.kit.KitField
import j3.ui.kit.KitRadius
import j3.ui.kit.KitRing
import j3.ui.kit.KitSelectionContainer
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.KitTooltip
import j3.ui.kit.RING_STEP
import j3.ui.kit.RingKind
import j3.ui.kit.glideToItem
import j3.ui.kit.motionRuns
import j3.ui.kit.rowSelected
import j3.ui.kit.rowText
import javax.swing.JComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.ui.component.Text

internal val chatWords by lazy { java.util.ResourceBundle.getBundle("messages.J3Chat") }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FindBar(
  query: String, change: (String) -> Unit, summary: String, hasMatches: Boolean, go: (Boolean) -> Unit, close: () -> Unit,
) {
  val focus = remember { FocusRequester() }
  LaunchedEffect(Unit) { focus.requestFocus() }
  FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalArrangement = Arrangement.spacedBy(S.s1)) {
    KitField(
      value = query, onValueChange = change, placeholder = "Find in thread",
      modifier = Modifier.weight(1f).widthIn(min = S.s8 * 4).focusRequester(focus).onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when (event.key) {
          Key.Enter -> { go(!event.isShiftPressed); true }
          Key.Escape -> { close(); true }
          else -> false
        }
      },
    )
    Row(Modifier.heightIn(min = Kit.size.controlH.dp), horizontalArrangement = Arrangement.spacedBy(S.s1),
        verticalAlignment = Alignment.CenterVertically) {
      Text(summary, color = Kit.colors.inkMuted, style = Kit.type.secondary, modifier = Modifier.weight(1f, fill = false), maxLines = 1)
      KitButton("↑", said = chatWords.getString("find.previous"), onClick = { go(false) }, enabled = hasMatches)
      KitButton("↓", said = chatWords.getString("find.next"), onClick = { go(true) }, enabled = hasMatches)
      KitButton("Close", onClick = close)
    }
  }
}

/** The chat as a Swing component, for hosting in an editor tab. */
fun chatPanel(model: ChatViewModel, project: Project, threadId: String): JComponent = j3.ui.j3ComposePanel {
  val tab = remember {
    ThreadTabActions(
      ship = { project.service<j3.ui.right.ShipController>().openFromBar(threadId) },
      showBackground = { j3.ui.windows.DetailsReveal.getInstance(project).request(threadId) },
      pullReviewCard = { project.service<PullReviews>().card(threadId) },
      showLook = { look -> project.service<j3.ui.panel.ThreadPanelController>().showLook(threadId, look) },
      visit = project.service<j3.ui.panel.TerminalVisitStarter>().let { starter ->
        VisitActions({ starter.show(threadId) }, { starter.end(threadId) }, { starter.go(threadId) }) { project.service<j3.ui.panel.ThreadPanelController>().showVisitChanges(threadId, it) }
      },
      pickReviewer = { host, bounds -> project.service<j3.ui.panel.ReviewerPicks>().pickForThread(threadId, host, bounds) { project.service<j3.ui.ThreadsController>().visibleId() == threadId } },
      postComment = { text, confirmation -> project.service<PullReviews>().post(threadId, text, confirmation) },
      // A script runs in a new terminal of the thread, named after it.
      runScript = { script -> project.service<j3.ui.panel.ThreadPanelController>().runScript(threadId, script.name, script.command) },
      addQuickAction = { addQuickAction(project, model) },
      showPlace = { j3.ui.showBranchPopup(project) },
      settle = { project.service<j3.ui.ThreadsController>().actions.settle(threadId, true) },
      submodules = j3.repos.RepoService.getInstance().submoduleLine(threadId),
      initSubmodules = { j3.repos.RepoService.getInstance().initialise(threadId) },
      stopSubmodules = { j3.repos.RepoService.getInstance().inits.stop(threadId) },
      openDocument = { path, lookedIn, source, gone -> project.service<j3.ui.panel.ThreadPanelController>().openDocument(threadId, path, lookedIn, source, gone) },
      showChanges = { project.service<j3.ui.panel.ThreadPanelController>().showChangesWindow() },
      showChangesScope = { scope -> project.service<j3.ui.panel.ThreadPanelController>().showChangesScope(threadId, scope) },
      showDocumentsInChanges = { turn, paths -> project.service<j3.ui.panel.ThreadPanelController>().showDocumentsInChanges(threadId, turn, paths) },
      // The first steps of a project just added: each fills the prompt or opens a window, none starts an agent.
      firstSteps = FirstStepsActions(
        step = { step ->
          when (step) {
            Step.TOUR -> model.takeTour()
            Step.COMMANDS -> j3.actions.openProjectCommands(project, folder = { j3.sessions.ThreadSessions.getInstance().store.get(model.threadId)?.let { j3.actions.commandsFolders(it) } }) {
              model.reloadQuick()
              model.lookAgain()
            }
            Step.FILES -> project.service<j3.ui.panel.ThreadPanelController>().showWindow(j3.ui.windows.J3Window.FILES)
          }
        },
        found = { link -> project.service<j3.ui.panel.ThreadPanelController>().showWindow(if (link == FoundLink.CHANGES) j3.ui.windows.J3Window.CHANGES else j3.ui.windows.J3Window.DETAILS) },
        confirmInitGit = {
          com.intellij.openapi.ui.Messages.showOkCancelDialog(project, INIT_GIT_QUESTION, "Initialise Git", "Initialise", "Cancel", null) == com.intellij.openapi.ui.Messages.OK
        },
      ),
      cancelClone = { project.service<j3.ui.ThreadsController>().cancelClone() },
      retryClone = { folder -> project.service<j3.ui.ThreadsController>().retryClone(folder) },
      startAfterClone = { folder, on, id -> project.service<j3.ui.ThreadsController>().setStartAfterClone(folder, on, id) },
      addProject = { way -> project.service<j3.ui.ThreadsController>().addProjectBy(way) },
      // Each agent as j3 last found it out, looked at when the picker opens: no handshake, no prompt.
      agents = AgentPickerActions(
        ready = j3.settings.AgentStatesService.getInstance().book.all,
        // Only the agents never asked: many threads, one probe per agent.
        refresh = { j3.settings.AgentStatesService.getInstance().states.refresh(unasked = true) },
        setUp = { j3.settings.showJ3Settings(project, j3.settings.SettingsPage.AGENTS, j3.settings.AGENTS_TO_INSTALL) },
        hidden = { j3.settings.J3SettingsService.getInstance().values.value.hiddenAgents.toSet() },
      ),
      showSelection = { j3.ui.files.showSelection(project, model.threadId) },
      sendTo = { text, itemKey, ask -> showSendPopup(project, model, text, itemKey, ask) },
      openThread = { id -> project.service<j3.ui.ThreadsController>().actions.open(id) },
      openLines = { ref -> j3.ui.files.LiveSelectionWatcher.of(project).openLines(model.threadId, ref.path, ref.startLine) },
      openPicture = { path -> openMessagePicture(project, path) },
      // The project's own file, never a worktree's copy: the rules are read from it.
      openRules = {
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.EDT).launch {
          val thread = j3.sessions.ThreadSessions.getInstance().store.get(model.threadId) ?: return@launch
          if (project.isDisposed) return@launch
          j3.ui.right.openInEditor(project, thread.projectPath, "j3.json", owner = j3.ui.files.Owner(thread.id, thread.projectPath, thread.workDir))
        }
      },
      // Read off the UI thread, through folders that are no links; what was read is shown, and the path is not opened again.
      openFile = { path ->
        com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread {
          val text = j3.threads.skillText(path) ?: return@executeOnPooledThread
          val name = listOfNotNull(path.parent?.fileName?.toString(), path.fileName?.toString()).joinToString(" · ")
          com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater {
            if (project.isDisposed) return@invokeLater
            val file = com.intellij.testFramework.LightVirtualFile(name, text).apply { isWritable = false }
            com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project).openFile(file, true)
          }
        }
      },
    )
  }
  val scope = rememberCoroutineScope()
  val target = remember(project, threadId) {
    if (j3.ui.web.browserEnabled()) j3.ui.web.PreviewTarget(project, threadId, scope) else null
  }
  androidx.compose.runtime.CompositionLocalProvider(j3.ui.web.LocalPreview provides target, LocalArtifactProject provides project) {
    ChatView(model, chooseFiles = {
      // The user picks; any file on the disk may be attached, also one outside the thread's folder.
      val descriptor = FileChooserDescriptor(true, false, false, false, false, true).withTitle("Attach Files")
      FileChooser.chooseFiles(descriptor, project, null).mapNotNull { runCatching { it.toNioPath() }.getOrNull() }
    }, tab = tab) { openDiff(project, it, threadId) }
  }
}

/** A thread's conversation with the composer under it. */
@Composable
fun ChatView(model: ChatViewModel, chooseFiles: (() -> List<java.nio.file.Path>)? = null, tab: ThreadTabActions = ThreadTabActions(), onOpenDiff: (FileDiff) -> Unit = {}) {
  val state by model.state.collectAsState()
  // Until the thread was first read: the empty ground of the tab, no text.
  if (state.loading) {
    Box(Modifier.fillMaxSize())
    return
  }
  // The scripts of the folder may have changed while the user was in another window.
  val inFront = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
  LaunchedEffect(inFront) { if (inFront) model.reloadQuick() }
  var shownBefore by remember { mutableStateOf<TabShows?>(null) }
  val shows = tabShows(state.newThread, state.firstSteps != null, state.items.size, state.readProblem != null, shownBefore)
  androidx.compose.runtime.SideEffect { shownBefore = shows }
  // Not known yet whether the thread has a message: the empty ground, as while it is read.
  if (shows == TabShows.NOTHING) {
    Box(Modifier.fillMaxSize())
    return
  }
  // One box for the form and for the conversation: what it holds, and a message on its way out of it, stay when the
  // form gives way with the first message.
  // How often the box sent something: the conversation then shows its end. Above the form, which the first message ends.
  val sends = remember(model) { androidx.compose.runtime.mutableIntStateOf(0) }
  // How often a card over the box gave the keyboard back to it.
  val boxAsked = remember(model) { androidx.compose.runtime.mutableIntStateOf(0) }
  val box = remember(model) {
    androidx.compose.runtime.movableContentOf<BoxArgs> { args ->
      Composer(args.state, model, chooseFiles, args.approvalSeenSince, args.startAfterClone, args.form, tab.addProject, tab.agents, tab.showSelection, visit = tab.visit, onSent = { sends.intValue++ }, focusAsked = boxAsked.intValue)
    }
  }
  // A drop on the form or anywhere on the conversation goes into the box.
  val drops = remember(model) { j3.ui.BoxDrops() }
  val dropPlace = Modifier.fillMaxSize().boxDropTarget(drops, enabled = state.missingAgent == null && state.firstSteps?.clone == null && state.visit?.locked != true)
  // A thread with no message: the form. Also for a project that has had no thread yet, and one whose folder a clone makes.
  if (shows == TabShows.FORM) {
    androidx.compose.runtime.CompositionLocalProvider(j3.ui.LocalBoxDrops provides drops) {
      Box(dropPlace) {
        NewThreadForm(state, model, tab) {
          box(BoxArgs(state, form = true, startAfterClone = { on -> state.firstSteps?.clone?.let { tab.startAfterClone(it.folder, on, model.threadId) } }))
        }
      }
    }
    return
  }
  val sight = remember { ApprovalSight() }
  // A link in a message to a file of the thread's folder opens it at its line ([fileTarget]); its pictures are drawn ([PictureView]).
  val linkScope = rememberCoroutineScope()
  val linkProject = LocalArtifactProject.current
  val place = remember(state.workDir, tab.openLines, tab.openDocument, linkProject) {
    state.workDir?.let { dir -> runCatching { java.nio.file.Path.of(dir) }.getOrNull() }?.let { folder ->
      MarkdownPlace(folder, project = model.projectOfThread() ?: folder.form(), reveal = { path ->
        linkScope.launch(Dispatchers.EDT) { revealChatFile(linkProject, path) }
      }) { target ->
        if (target.line == null && j3.threads.isHtmlPath(target.path)) tab.openDocument(target.path, folder.form(), false) {}
        else tab.openLines(j3.threads.SelectionRef(target.path, target.line ?: 1, target.line ?: 1))
      }
    }
  }
  androidx.compose.runtime.CompositionLocalProvider(
    LocalApprovalSight provides sight, LocalOpenLines provides tab.openLines, LocalOpenPicture provides tab.openPicture, LocalSendTo provides tab.sendTo, LocalOpenThread provides tab.openThread, LocalShowLook provides tab.showLook, LocalShowVisit provides tab.visit.changes, LocalPickReviewer provides tab.pickReviewer, LocalOpenRules provides tab.openRules,
    LocalMarkdownPlace provides place, j3.ui.LocalBoxDrops provides drops,
  ) {
  ProvideChatMarkdown {
  Column(dropPlace) {
  ThreadBar(state, tab)
  state.reviewOf?.let { ReviewHead(it, state.reviewedThere, state.agentName, state.readOnlyTip, model, tab.openThread) }
  state.reviewOfPull?.let { PullReviewHead(it, state.lastAnswer, tab.postComment) }
  // One readable column in the middle, however wide the window is.
  var tabHeight by remember { mutableStateOf(0.dp) }
  val density = androidx.compose.ui.platform.LocalDensity.current
  Box(Modifier.weight(1f).fillMaxWidth().onGloballyPositioned { tabHeight = with(density) { it.size.height.toDp() } }, contentAlignment = Alignment.TopCenter) {
  var closeFind by remember { mutableStateOf(0) }
  // The row that Running now asked the conversation to show ([wanted] takes it).
  var revealAsked by remember { mutableStateOf<String?>(null) }
  Column(
    Modifier.widthIn(max = ChatLook.COLUMN.dp).fillMaxSize().padding(start = S.s6, end = S.s6, top = S.s4, bottom = S.s3)
      // Escape closes the find bar from anywhere in the chat, not only from its own box.
      .onPreviewKeyEvent { event -> if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) { closeFind++; false } else false },
    verticalArrangement = Arrangement.spacedBy(S.s4),
  ) {
    val list = rememberLazyListState()
    val foreground = liveProcesses(state.items, state.running)
    // What runs in the background comes from the thread's LiveWork, as in Details and in the thread's row (#79).
    val liveNow = remember(state.live) { state.live.live }
    val liveKeys = remember(foreground, liveNow) { shownInRunningNow(foreground, liveNow) }
    var revealed by remember(model.threadId) { mutableStateOf<String?>(null) }
    var stepRequest by remember(model.threadId) { mutableStateOf<StepRequest?>(null) }
    // For a dev run: where the list stands, by its thread.
    LaunchedEffect(list) {
      androidx.compose.runtime.snapshotFlow { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset }.collect { j3.ui.ChatScrollSeen.at[model.threadId] = it }
    }
    // Follow the newest output while the user is at the bottom; leave the view alone once they scroll up to read.
    val last = state.items.lastOrNull()
    val growth = state.items.size to ((last as? TranscriptItem.AgentMessage)?.text?.length ?: 0)
    // Whether the user opened or closed an activity by hand; until they do, it is open exactly while it is running.
    val toggled = remember { mutableStateMapOf<String, Boolean>() }
    // For a dev run: the rows of the work log that it opens in this thread, and closes again.
    LaunchedEffect(model.threadId) {
      var opened = emptySet<String>()
      WorkLogDev.open.collect { asked ->
        opened.forEach { toggled.remove(it) }
        opened = asked?.takeIf { it.first == model.threadId }?.second.orEmpty()
        opened.forEach { toggled[it] = true }
      }
    }
    val follow = remember(list) { ListFollow(list) }
    // The way to a line that was asked for: a message that is sent ends it.
    var revealing by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    // The running turn's clock. Counted here, once a second, and only while a turn runs.
    var elapsed by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(state.turnStartedAt) {
      val started = state.turnStartedAt
      if (started == null) {
        elapsed = null
        return@LaunchedEffect
      }
      while (true) {
        elapsed = (System.currentTimeMillis() - started) / 1000
        delay(1000)
      }
    }
    val scope = rememberCoroutineScope()
    // Find in thread: the bar, what it found, and which match is in front.
    var findOpen by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var findCurrent by remember { mutableStateOf(-1) }
    // Searched off the UI thread: a long conversation is searched again on every piece of a streaming answer.
    var matches by remember { mutableStateOf(emptyList<FindMatch>()) }
    var searched by remember { mutableStateOf("") }
    val currentKey = matches.getOrNull(findCurrent)?.itemKey
    fun blockOf(itemKey: String) = state.blocks.indexOfFirst { block ->
      when (block) {
        is ChatBlock.Single -> block.item.key == itemKey
        is ChatBlock.Activity -> block.steps.any { it.key == itemKey }
        is ChatBlock.Documents -> false
        is ChatBlock.Files -> false
        is ChatBlock.PlanSteps -> false
        is ChatBlock.TurnHead -> false
        is ChatBlock.Switched -> false
      }
    }
    // Off, a System stop and a window behind: the list jumps to the line (#74, Ruling 3).
    val glides by androidx.compose.runtime.rememberUpdatedState(motionRuns())
    /** Shows the line of the item [key]; false when the conversation does not have it (yet). */
    fun reveal(key: String): Boolean {
      // Codex may launch several children on one line. Find that line, then unfold the requested child by its own key.
      val child = state.background.firstOrNull { it.codex && it.itemKey == key && it.kind == j3.threads.BackgroundKind.SUBAGENT }
      val index = blockOf(child?.toolKey ?: key)
      if (index < 0) return false
      revealed = key
      // A match inside a folded run of steps is no use hidden: its fold is opened, and in it the group, the subagent
      // and the step that hold the match.
      (state.blocks[index] as? ChatBlock.Activity)?.let { activity ->
        toggled[activity.key] = true
        val behind = subagentsBehind(state.background, state.followed)
        val rows = workLog(activity.steps, state.workDir, "", 0, activity.running, counts = { null }, behind = behind).second
        val target = behind[key]?.takeIf { it.codex }?.itemKey ?: key
        for (opened in keysToOpen(rows, target)) toggled[opened] = true
      }
      // What was said in the terminal is behind the fold of its line.
      if ((state.blocks[index] as? ChatBlock.Single)?.item is TranscriptItem.Visit) toggled[key] = true
      follow.leave()
      revealing = scope.launch {
        list.glideToItem(index) { glides }
        if (revealed == key) stepRequest = StepRequest(key)
      }
      return true
    }
    fun go(forward: Boolean) {
      findCurrent = nextMatch(matches.size, findCurrent, forward)
      matches.getOrNull(findCurrent)?.itemKey?.let { reveal(it) }
    }
    // A line asked for from outside (a subagent in the thread list). It waits here until the conversation has it.
    var wanted by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(revealAsked) {
      revealAsked?.let {
        wanted = it
        revealAsked = null
      }
    }
    LaunchedEffect(wanted, state.blocks) { wanted?.let { if (reveal(it)) wanted = null } }
    fun take(request: FindRequest) {
      if (request.itemKey != null) {
        wanted = request.itemKey
        return
      }
      findOpen = true
      request.query?.let { findQuery = it }
    }
    LaunchedEffect(closeFind) { if (closeFind > 0) findOpen = false }
    LaunchedEffect(model.threadId) {
      // A request made while this thread was being opened came before anybody listened here.
      FindRequests.takePending(model.threadId)?.let { take(it) }
      FindRequests.requests.collect { request ->
        if (request.threadId != model.threadId) return@collect
        FindRequests.handled(request.threadId)
        take(request)
      }
    }
    val sentWhenAsked = remember(findQuery, findOpen) { sends.intValue }
    LaunchedEffect(state.items, findQuery, findOpen) {
      val query = if (findOpen) findQuery else ""
      val found = if (query.isBlank()) emptyList() else withContext(Dispatchers.Default) { findInThread(state.items, query) }
      val newQuery = query != searched
      searched = query
      matches = found
      // With no match in front there is nothing to lose: one that a reply brings is marked, and moves nothing.
      val lost = findCurrent >= found.size
      when {
        found.isEmpty() -> findCurrent = -1
        // Something else is being looked for, or the place that was held is gone: start again from the first match.
        showsMatch(newQuery, sends.intValue != sentWhenAsked, lost, follow.on) -> { findCurrent = -1; go(forward = true) }
        findCurrent !in found.indices || newQuery -> findCurrent = nextMatch(found.size, -1, true)
        // The same search over a conversation that has grown or shrunk: stay where the user is.
      }
    }
    if (findOpen) {
      FindBar(findQuery, { findQuery = it }, findSummary(findQuery, matches, findCurrent), matches.isNotEmpty(), ::go) {
        findOpen = false
      }
    }
    val blocksNow by androidx.compose.runtime.rememberUpdatedState(state.blocks)
    SentShowsEnd(sends.intValue, follow, { blocksNow.lastIndex }) {
      wanted = null
      revealed = null
      stepRequest = null
      revealing?.cancel()
    }
    KeepsEnd(list, follow) { blocksNow.lastIndex }
    // The cards at the end of a turn are blocks without an item of their own.
    LaunchedEffect(growth, state.blocks.size, liveKeys, state.waits.size) {
      if (follow.on && state.blocks.isNotEmpty()) list.scrollToItem(state.blocks.lastIndex, Int.MAX_VALUE / 2)
    }
    Box(Modifier.weight(1f).fillMaxWidth().onGloballyPositioned { sight.view = it.boundsInWindow().let { bounds -> bounds.top.toInt() to bounds.bottom.toInt() } }) {
      if (state.readProblem != null && state.items.isEmpty()) {
        Text(state.readProblem!!, color = Kit.colors.inkMuted, modifier = Modifier.align(Alignment.Center))
      }
      else if (state.items.isEmpty()) {
        Text("Say what you want done. ${state.agentName} will work in this thread's project folder.",
             color = Kit.colors.inkMuted, modifier = Modifier.align(Alignment.Center))
      }
      KitSelectionContainer {
        LazyColumn(Modifier.fillMaxSize().nestedScroll(follow.scrolls), state = list, verticalArrangement = Arrangement.spacedBy(S.s4)) {
          items(state.blocks, key = { it.key }) { block ->
            // The block holding the match in front is outlined; marking the words inside it is not done.
            val found = currentKey != null && when (block) {
              is ChatBlock.Single -> block.item.key == currentKey
              is ChatBlock.Activity -> block.steps.any { it.key == currentKey }
              is ChatBlock.Documents -> false
              is ChatBlock.Files -> false
              is ChatBlock.PlanSteps -> false
              is ChatBlock.TurnHead -> false
              is ChatBlock.Switched -> false
        is ChatBlock.TurnHead -> false
        is ChatBlock.Switched -> false
            }
            val mark = if (found) Modifier.border(KitSpace.stroke, Kit.colors.focusRing, RoundedCornerShape(KitRadius.dp.card)).padding(S.s1_5) else Modifier
            Box(mark) {
              when (block) {
                is ChatBlock.Single -> androidx.compose.runtime.CompositionLocalProvider(LocalFolds provides toggled) { ItemView(block.item, model, onOpenDiff) }
                is ChatBlock.Activity -> {
                  val open = toggled[block.key] ?: block.running
                  val history = remember(block, liveKeys, revealed) { historyActivity(block, liveKeys, revealed) }
                  if (history.steps.isNotEmpty()) androidx.compose.runtime.CompositionLocalProvider(LocalStepRequest provides stepRequest) {
                    WorkLogView(history, open, { toggled[block.key] = !open }, if (block.running) elapsed else null, state.workDir, toggled, onOpenDiff, tab.openFile, state.quick.scripts,
                              turnEndTime(block, block === state.blocks.lastOrNull { it is ChatBlock.Activity }, state.turn, state.finishedAt,
                                          state.items.filterIsInstance<TranscriptItem.Cut>().map { it.at }, java.time.ZoneId.systemDefault()),
                              behind = subagentsBehind(state.background, state.followed), pinned = liveKeys) {
                      ItemView(it, model, onOpenDiff)
                    }
                  }
                }
                is ChatBlock.Documents -> DocumentsCardView(block, state.workDir, tab)
                is ChatBlock.Files -> FilesRow(block.turn) { tab.showChangesScope(turnFilesScope(block.last)) }
                is ChatBlock.PlanSteps -> PlanShell(planChip(null), null) { MarkdownMessage(planStepsMarkdown(block.steps)) }
                is ChatBlock.TurnHead -> TurnHeadView(block.agent)
                is ChatBlock.Switched -> (toggled[block.key] == true).let { open -> SwitchLineView(block.handover, open) { toggled[block.key] = !open } }
              }
            }
          }
          // What the thread waits for on GitHub: under the last words, and gone with its end, which has a line of its own.
          if (state.waits.isNotEmpty()) item("waits") { WaitLines(state.waits) { model.stopWaiting(it) } }
        }
      }
      if (list.canScrollForward) {
        // Scrolled up to read: one click back to the newest output, which also resumes following it.
        Text(
          "↓ Newest",
          modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = S.s2)
            .background(Kit.colors.surfaceIsland, CircleShape)
            .border(KitSpace.stroke, Kit.colors.border, CircleShape)
            .clickable {
              revealed = null
              scope.launch { follow.toEnd(state.blocks.lastIndex) }
            }
            .padding(horizontal = S.s3, vertical = S.s1),
        )
      }
    }
    // The agent's question sits above the composer while the turn waits. The composer stays usable under it.
    // Read once and not again: what was read last is shown, said to be out of date, and takes no answer.
    if (state.readProblem != null && state.items.isNotEmpty()) Text(state.readProblem!!, color = Kit.colors.warning)
    androidx.compose.runtime.key(model.threadId) {
      RunningNow(model, state, foreground, tab.showBackground) { revealAsked = it }
    }
    androidx.compose.runtime.key(model.threadId) {
      val blocked = state.question != null || state.gone != null ||
                    state.pendingDecisions.isNotEmpty() && state.openRequests > 0 && liveApproval(state.items, state.running)
      DecisionPanel(state.pendingDecisions, state.takesAnswers, blocked, model::answerDecision)
      // A request for approval and a question that holds the turn stand before it. The picks stay meanwhile.
      val behind = state.question != null || state.gone != null || state.questions != null && state.openRequests > 0 && liveApproval(state.items, state.running)
      val github = state.issue != null || state.boardAsk != null
      IssuePanel(state.issue, state.boardAsk, state.issueAgent, state.agentName, state.permissionMode, state.takesAnswers, behind || state.openRequests > 0 && liveApproval(state.items, state.running), issueRoom(tabHeight), model::pressIssue, model::pickBoard, model::boardLater, model::lookForBoards)
      QuestionsPanel(state.questions, state.questionsAside, state.takesAnswers, behind || github, model::answerQuestions, questionsRoom(tabHeight)) { boxAsked.intValue++ }
    }
    state.question?.let { question ->
      QuestionPanel(question, state.agentName, state.takesAnswers, state.permissionMode, state.modeBeforePlan, onBuild = { answers -> model.answerAndBuild(question.key, answers) },
                    notAnswered = questionProblem(question.key, state.buildRefused)) { answers ->
        model.answerQuestion(question.key, answers)
      }
    }
    // Since when the card of the request Enter is for can be seen: the end of its block is in the list's window, and
    // this window has the focus. Null while it cannot: Enter then approves nothing.
    state.gone?.let { gone -> GoneFolderBar(gone, model, tab.settle) }
    val enterKey = state.enter?.key
    val windowInfo = androidx.compose.ui.platform.LocalWindowInfo.current
    var seenSince by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(enterKey) {
      seenSince = null
      // Looked at ten times a second while a request is open: the time starts when the card comes into sight, and
      // starts again after every moment in which it was out of sight or the window was not in front.
      while (enterKey != null) {
        seenSince = if (sight.seen() && windowInfo.isWindowFocused) seenSince ?: monotonicMs() else null
        delay(100)
      }
    }
    j3.ui.web.PreviewOffer()
    // Asked again at the press itself: the card may have left the window since the last look.
    box(BoxArgs(state, form = false, approvalSeenSince = { if (sight.seen() && windowInfo.isWindowFocused) seenSince else null }))
  }
  }
  }
  }
  }
}

/**
 * Over the box of a thread whose folder is gone: what is gone, and what can be done. A worktree j3 made is made
 * again from its branch, on a click. Either way the thread can be settled.
 */
@Composable
internal fun GoneFolderBar(gone: GoneFolder, model: ChatViewModel, settle: (() -> Unit)?) {
  val colors = Kit.colors
  val red = Kit.colors.danger
  val shape = RoundedCornerShape(KitRadius.dp.card)
  var working by remember { mutableStateOf(false) }
  var problem by remember(gone) { mutableStateOf<String?>(null) }
  Column(Modifier.fillMaxWidth().border(KitSpace.stroke, red.copy(alpha = 0.5f), shape).padding(S.s3), verticalArrangement = Arrangement.spacedBy(S.s2)) {
    SelectionContainer { Text(gone.text) }
    gone.whyNot?.let { Text(it, color = colors.inkMuted) }
    problem?.let { Text(it, color = colors.danger) }
    Row(horizontalArrangement = Arrangement.spacedBy(S.s1_5)) {
      gone.recreate?.let { label ->
        PillButton(label, primary = true, tip = "Checks the branch out into the folder again. What was not committed in the folder that is gone is not brought back.", enabled = !working) {
          working = true
          model.launch {
            problem = model.recreateFolder()
            working = false
          }
        }
      }
      if (settle != null) PillButton("Settle", primary = false, tip = "The thread is done: it moves to Settled", onClick = settle)
    }
  }
}

/** Where the card of the request Enter is for says its place: see [ApprovalSight]. */
internal val LocalApprovalSight = androidx.compose.runtime.compositionLocalOf<ApprovalSight?> { null }

/** Opens the file of a selection that went with a message, at its lines; null where no file can be opened. */
internal val LocalOpenLines = androidx.compose.runtime.compositionLocalOf<((j3.threads.SelectionRef) -> Unit)?> { null }

/**
 * Opens the dialog "Project commands" on the thread's `j3.json`: its commands are the buttons of the tab. The
 * buttons are read again after a save.
 */
private fun addQuickAction(project: Project, model: ChatViewModel) {
  j3.actions.openProjectCommands(project, folder = { j3.sessions.ThreadSessions.getInstance().store.get(model.threadId)?.let { j3.actions.commandsFolders(it) } }) { model.reloadQuick() }
}

/** A card "Run this yourself" of the thread: its presses go to the model, and its clock ticks while the command runs. */
@Composable
private fun RunYourselfView(item: TranscriptItem.RunYourself, model: ChatViewModel) {
  val running = j3.threads.runState(item) is j3.threads.RunYourself.Running
  val now by androidx.compose.runtime.produceState(System.currentTimeMillis(), running, item.since) {
    while (running) {
      value = System.currentTimeMillis()
      kotlinx.coroutines.delay(1_000)
    }
  }
  val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
  RunYourselfCard(item, now, j3.ui.panel.shortPath(item.folder, max = 200), RunYourselfActions(
    run = { model.runYourself(item.key) }, copy = { clipboard.setText(AnnotatedString(item.command)) }, dismiss = { model.dismissRun(item.key) },
    send = { model.sendRunResultPressed(item.key, item.run) }, showTerminal = { model.showRunTerminal(item.key) },
  ))
}

@Composable
private fun ItemView(item: TranscriptItem, model: ChatViewModel, onOpenDiff: (FileDiff) -> Unit) {
  val colors = Kit.colors
  when (item) {
    is TranscriptItem.UserMessage -> UserMessageRow(item, model)
    is TranscriptItem.AgentMessage -> AgentMessageRow(item)
    is TranscriptItem.Thought -> MarkdownMessage(item.text)
    is TranscriptItem.Plan -> Column(verticalArrangement = Arrangement.spacedBy(S.s0_5)) {
      Text("Plan", color = colors.inkMuted)
      MarkdownMessage(planMarkdown(item.entries))
    }
    is TranscriptItem.ToolCall -> ToolCallView(item, onOpenDiff)
    is TranscriptItem.Permission -> PermissionView(item, model)
    is TranscriptItem.Question -> QuestionView(item, model)
    // One quiet line, in its colour. What it says in bold or as code is drawn so; an error is shown as it came.
    is TranscriptItem.Notice -> if (item.decision != null || item.decisionReply != null) {
                                  DecisionNotice(item, model.state.collectAsState().value.decisionQuestions)
                                }
                                else if (item.questionSetReply != null) AnsweredQuestions(item.questionSetReply, model.state.collectAsState().value.questionSets[item.questionSetReply.setId])
                                else if (item.waitEnd != null) WaitEndLine(item.waitEnd)
                                else if (item.issueEnd != null) IssueEndOf(item.issueEnd, model)
                                else if (item.noBoard) NoBoardLine(item.text, model::lookForBoards)
                                else if (item.signIn) SignInNotice(item, model)
                                else if (item.location != null || item.artifactId != null) FileNotice(item, model.threadId, onOpenDiff)
                                else if (item.opens != null) RuleNotice(item.text)
                                else if (item.opinion != null) OpinionRow(item.key, item.opinion, model)
                                else if (item.look != null) LookNotice(item.text, item.look)
                                else if (item.link != null) LinkLine(item.text, item.link)
                                else if (item.isError) Text(item.text, color = colors.danger)
                                // A line that has more to say says it under the pointer: the names of the files it counts.
                                else if (item.tip != null) KitTooltip(item.tip) { Text(styled(item.text), color = colors.inkMuted) }
                                else Text(styled(item.text), color = colors.inkMuted)
    is TranscriptItem.Cut -> CutView(item, model)
    is TranscriptItem.Visit -> VisitLineRow(item, LocalShowVisit.current)
    is TranscriptItem.RunYourself -> RunYourselfView(item, model)
    is TranscriptItem.AnswerOffer -> AnswerOfferCard(item, onBack = { model.sendAnswerBack(item.key) }, onDismiss = { model.dismissOffer(item.key) }, notSaved = item.key in model.state.collectAsState().value.offersNotSaved)
    is TranscriptItem.FromThread -> FromThreadCard(item, LocalOpenThread.current)
    is TranscriptItem.TalkAsk -> TalkAskCard(item, LocalOpenThread.current) { send -> model.answerTalk(item.key, send) }
    is TranscriptItem.TalkPaused -> TalkPausedNotice(item) { model.continueTalk(item.key) }
    is TranscriptItem.TalkStart -> TalkStartCard(item, item.newThread?.let { model.state.collectAsState().value.startedThreads[it] }, LocalOpenThread.current) { start ->
      model.answerStart(item.key, start)
    }
    is TranscriptItem.StartedStopped -> StartedStoppedLine(item, item.thread in model.state.collectAsState().value.startedThreads, LocalOpenThread.current)
    is TranscriptItem.StoppedBy -> StoppedByLine(item, item.byThread in model.state.collectAsState().value.startedThreads, LocalOpenThread.current)
    // The state of a background command is no row of the conversation.
    is TranscriptItem.Background -> {}
    is TranscriptItem.CommandEnded -> CommandEndedLine(item, model.codexTails)
  }
}

/**
 * The head of a review thread, as the board `ReviewButton` draws it: a line of 3 in violet at the left, `Review of`
 * the reviewed thread as a link, what was reviewed, `read-only` and the reviewer; at the right `Send findings to
 * "<title>"`, or, with that thread gone, a dim line that says so.
 */
@Composable
private fun ReviewHead(review: j3.review.ReviewOf, there: Boolean, reviewer: String, readOnly: String, model: ChatViewModel, openThread: (String) -> Unit) {
  val (lead, rest) = j3.review.reviewHead(review, reviewer)
  val violet = Kit.colors.prMerged
  val shape = RoundedCornerShape(KitRadius.dp.control)
  Row(
    Modifier.fillMaxWidth().padding(horizontal = S.s4, vertical = S.s1_5).background(Kit.colors.surfaceSunken, shape).height(androidx.compose.foundation.layout.IntrinsicSize.Min),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.width(S.s0_5).fillMaxHeight().background(violet))
    Row(Modifier.weight(1f).padding(horizontal = S.s2, vertical = S.s1_5), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
      Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
        Text("$lead ", maxLines = 1, softWrap = false)
        if (there) Text(review.title, color = Kit.colors.link, maxLines = 1, softWrap = false, modifier = Modifier.clickable { openThread(review.threadId) })
        else Text("\"${review.title}\"", maxLines = 1, softWrap = false)
        // Under the pointer: what "read-only" promises, and what j3 looks at.
        Box(Modifier.weight(1f, fill = false)) { KitTooltip(readOnly, enabled = readOnly.isNotEmpty()) { Text(rest, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) } }
      }
      if (there) PillButton(j3.review.sendFindingsLabel(review.title), primary = false, tip = "Puts the reviewer's last answer into that thread's message box. It is not sent.") {
        model.sendFindings(openThread)
      }
      else Text(j3.review.goneNotice(review.title), color = Kit.colors.inkMuted, style = Kit.type.secondary, maxLines = 1)
    }
  }
}

/**
 * The head of a review thread of a pull request (board `Ship`, 4): the notice in violet, `Post comment to PR #45`
 * when the reviewer has answered, and on its press the confirmation with the exact text, `Cancel` and `Post comment`.
 * Nothing is posted without that second press.
 */
@Composable
private fun PullReviewHead(review: j3.pulls.PullReview, answer: String?, post: (String, String) -> Unit) {
  // The text shown, with the id of this confirmation: a press of it posts that text once, however often it is called.
  var asking by androidx.compose.runtime.remember(review) { androidx.compose.runtime.mutableStateOf<Pair<String, String>?>(null) }
  // A dev run opens the confirmation as the press does, to draw it.
  val devAsk by PullReviewDev.asking.collectAsState()
  androidx.compose.runtime.LaunchedEffect(devAsk) { if (devAsk == review.url && !answer.isNullOrBlank()) asking = answer to java.util.UUID.randomUUID().toString() }
  val violet = Kit.colors.prMerged
  val shape = RoundedCornerShape(KitRadius.dp.control)
  Column(Modifier.fillMaxWidth().padding(horizontal = S.s4, vertical = S.s1_5), verticalArrangement = Arrangement.spacedBy(S.s2)) {
    Row(
      Modifier.fillMaxWidth().background(Kit.colors.surfaceSunken, shape).height(androidx.compose.foundation.layout.IntrinsicSize.Min),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(Modifier.width(S.s0_5).fillMaxHeight().background(violet))
      Row(Modifier.weight(1f).padding(horizontal = S.s2, vertical = S.s1_5), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
        Text(j3.pulls.pullReviewNotice(review.number, review.slug), modifier = Modifier.weight(1f))
        if (!answer.isNullOrBlank()) PillButton(j3.pulls.postCommentLabel(review.number), primary = false, tip = "Shows the exact text first; nothing is posted before you confirm it") { asking = answer to java.util.UUID.randomUUID().toString() }
      }
    }
    asking?.let { (text, confirmation) ->
      val frame = RoundedCornerShape(KitRadius.dp.card)
      Column(
        Modifier.fillMaxWidth().background(Kit.colors.surfaceSunken, frame).border(KitSpace.stroke, Kit.colors.border, frame).padding(horizontal = S.s3, vertical = S.s2),
        verticalArrangement = Arrangement.spacedBy(S.s2),
      ) {
        Text(j3.pulls.postConfirmTitle(review.number), fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
        Text(j3.pulls.postConfirmNote(review.slug), color = Kit.colors.inkMuted, style = Kit.type.secondary)
        Box(
          Modifier.fillMaxWidth().heightIn(max = S.s8 * 3).border(KitSpace.stroke, Kit.colors.borderStrong, RoundedCornerShape(KitRadius.dp.card))
            .background(Kit.colors.surfaceIsland, RoundedCornerShape(KitRadius.dp.card)).verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = S.s2, vertical = S.s1_5),
        ) { Text(text) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
          Box(Modifier.weight(1f))
          PillButton("Cancel", primary = false, tip = "Nothing is posted") { asking = null }
          PillButton("Post comment", primary = true, tip = "Posts this text to the pull request through your gh") {
            post(text, confirmation)
            asking = null
          }
        }
      }
    }
  }
}

/** For a dev run: the review whose confirmation is opened as a press of `Post comment to PR #N` opens it. */
internal object PullReviewDev {
  val asking = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
}

private suspend fun revealChatFile(project: Project?, path: java.nio.file.Path) {
  val title = withContext(Dispatchers.IO) { com.intellij.ide.actions.RevealFileAction.getActionName() }
  val question = java.text.MessageFormat.format(chatWords.getString("file.outside"), path.toString())
  if (com.intellij.openapi.ui.Messages.showOkCancelDialog(project, question, title, title,
      com.intellij.openapi.ui.Messages.getCancelButton(), null) != com.intellij.openapi.ui.Messages.OK) return
  val shown = withContext(Dispatchers.IO) {
    if (!java.nio.file.Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS) ||
        !com.intellij.ide.actions.RevealFileAction.isSupported()) return@withContext false
    try {
      com.intellij.ide.actions.RevealFileAction.openFile(path)
      true
    }
    catch (_: java.io.IOException) { false }
    catch (_: SecurityException) { false }
  }
  if (!shown) com.intellij.openapi.ui.Messages.showErrorDialog(project,
    java.text.MessageFormat.format(chatWords.getString("file.unavailable"), path.toString()), title)
}

private val LocalArtifactProject = androidx.compose.runtime.staticCompositionLocalOf<Project?> { null }

@Composable
private fun FileNotice(notice: TranscriptItem.Notice, threadId: String, onOpenDiff: (FileDiff) -> Unit) {
  val project = LocalArtifactProject.current
  val scope = rememberCoroutineScope()
  var state by remember(project, threadId, notice) { mutableStateOf<j3.talk.ShownFileState?>(null) }
  LaunchedEffect(project, threadId, notice) {
    state = if (project == null) j3.talk.ShownFileState.Unavailable
    else withContext(Dispatchers.IO) {
      val store = j3.sessions.ThreadSessions.getInstance().store
      if (notice.location != null) {
        if (j3.talk.shownLocation(store, threadId, notice) != null) j3.talk.ShownFileState.Ok(j3.talk.ShownArtifact("", "", ""))
        else j3.talk.ShownFileState.Unavailable
      }
      else j3.talk.shownFileState(store, threadId, notice)
    }
  }
  FileNoticeRow(notice, state) {
    if (project != null && state is j3.talk.ShownFileState.Ok) {
      state = null
      scope.launch(Dispatchers.EDT) {
        val ok = if (notice.location != null) openLocation(project, threadId, notice, onOpenDiff) else openArtifact(project, threadId, notice)
        state = if (ok) j3.talk.ShownFileState.Ok(j3.talk.ShownArtifact("", "", ""))
        else withContext(Dispatchers.IO) {
          if (notice.location != null) j3.talk.ShownFileState.Unavailable
          else j3.talk.shownFileState(j3.sessions.ThreadSessions.getInstance().store, threadId, notice)
        }
      }
    }
  }
}

@Composable
internal fun FileNoticeRow(notice: TranscriptItem.Notice, available: Boolean?, onOpen: () -> Unit) {
  val state = when (available) {
    true -> j3.talk.ShownFileState.Ok(j3.talk.ShownArtifact("", "", ""))
    false -> j3.talk.ShownFileState.Unavailable
    null -> null
  }
  FileNoticeRow(notice, state, pageBrowserOn = j3.ui.web.htmlBrowserEnabled(), onOpen = onOpen)
}

@Composable
internal fun FileNoticeRow(notice: TranscriptItem.Notice, state: j3.talk.ShownFileState?, pageBrowserOn: Boolean = j3.ui.web.htmlBrowserEnabled(), onOpen: () -> Unit) {
  val kind = when {
    notice.location == null -> "artifact"
    notice.locationView == "diff" -> "diff"
    notice.locationView == "diagram" -> "diagram"
    else -> "location"
  }
  val sub = notice.shownPath?.let { path ->
    val base = listOfNotNull(path, notice.shownKind).joinToString(" · ")
    if (notice.shownKind == "page" && !pageBrowserOn) "$base · ${chatWords.getString("artifact.opensAsText")}" else base
  }
  val iconPaths = when (notice.shownKind) {
    "page" -> listOf("M2 4.5A1.5 1.5 0 0 1 3.5 3h9A1.5 1.5 0 0 1 14 4.5v7a1.5 1.5 0 0 1-1.5 1.5h-9A1.5 1.5 0 0 1 2 11.5v-7Z", "M2 6h12")
    "picture" -> PICTURE_ICON
    "document" -> listOf("M4.5 2h5L13 5.5v8a1 1 0 0 1-1 1h-7.5a1 1 0 0 1-1-1V3a1 1 0 0 1 1-1Z", "M9.5 2v3.5H13", "M5.5 8.5h5", "M5.5 11h3.5")
    else -> null
  }
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
    if (iconPaths != null) LineIcon(iconPaths, Kit.colors.inkMuted, size = 16f)
    Column(Modifier.weight(1f)) {
      Text(notice.text, color = Kit.colors.ink)
      if (sub != null) Text(sub, color = Kit.colors.inkMuted, style = Kit.type.secondary)
    }
    if (state != null && state !is j3.talk.ShownFileState.Ok) {
      val unavailable = when {
        notice.location != null -> "location.unavailable"
        state is j3.talk.ShownFileState.Missing -> "artifact.missing"
        state is j3.talk.ShownFileState.Changed -> "artifact.changed"
        else -> "artifact.unavailable"
      }
      Text(chatWords.getString(unavailable), color = Kit.colors.inkMuted, style = Kit.type.secondary)
    }
    else DisableSelection {
      KitButton(
        chatWords.getString("$kind.open"),
        said = java.text.MessageFormat.format(chatWords.getString("$kind.openNamed"), notice.text),
        enabled = state is j3.talk.ShownFileState.Ok,
        onClick = onOpen,
      )
    }
  }
}

private suspend fun openLocation(project: Project, threadId: String, notice: TranscriptItem.Notice, onOpenDiff: (FileDiff) -> Unit): Boolean {
  val store = j3.sessions.ThreadSessions.getInstance().store
  val thread = store.get(threadId) ?: return false
  val owner = j3.ui.files.Owner(threadId, thread.projectPath, thread.workDir)
  fun stillWanted(): Boolean {
    val current = store.get(threadId)
    return !project.isDisposed && current != null && current.archivedAt == null &&
           current.projectPath == owner.project && current.workDir == owner.folder &&
           project.service<j3.ui.panel.ThreadPanelController>().selectedThreadId() == threadId
  }
  if (notice.locationView == "diff") {
    val diff = withContext(Dispatchers.IO) { j3.talk.shownDiff(store, threadId, notice) } ?: return false
    if (!stillWanted()) return false
    onOpenDiff(diff)
    return true
  }
  val ref = withContext(Dispatchers.IO) { j3.talk.shownLocation(store, threadId, notice) } ?: return false
  if (!stillWanted()) return false
  val diagram = notice.locationView == "diagram"
  return j3.ui.right.openPlaced(
    project, thread.workDir, ref.path, owner = owner,
    line = if (diagram) null else ref.startLine, sourceEndLine = if (diagram) null else ref.endLine, diagram = diagram,
    inside = { j3.talk.shownLocation(store, threadId, notice) == ref }, stillWanted = ::stillWanted,
  ) == j3.ui.right.Placed.OPENED
}

private suspend fun openArtifact(project: Project, threadId: String, notice: TranscriptItem.Notice): Boolean {
  val store = j3.sessions.ThreadSessions.getInstance().store
  val target = withContext(Dispatchers.IO) { j3.talk.shownArtifact(store, threadId, notice) } ?: return false
  if (project.isDisposed) return false
  return when (j3.ui.right.openPlaced(
    project, target.folder, target.relative, owner = j3.ui.files.Owner(threadId, target.project, target.folder), html = true,
    expectedStamp = notice.shownStamp,
    inside = { j3.talk.shownArtifact(store, threadId, notice) == target },
  )) {
    j3.ui.right.Placed.OPENED, j3.ui.right.Placed.AT_TOP -> true
    j3.ui.right.Placed.REFUSED, j3.ui.right.Placed.NOT_WANTED -> false
  }
}

/** Opens the `j3.json` of the thread's project; null where there are no tabs. */
val LocalOpenRules = androidx.compose.runtime.staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * A request refused by the project's rule, as the board `Rules` draws it: a line of 3 in red at the left, on the
 * panel's ground, the words with the rule as code, and `Open j3.json` at the right.
 */
/**
 * The agent asked for a sign-in: the line in the colour of an error, as a rule's, and `Sign in in a terminal`
 * where that agent has a sign-in j3 can open. j3 never sees what is typed there.
 */
@Composable
private fun SignInNotice(item: TranscriptItem.Notice, model: ChatViewModel) {
  val shape = RoundedCornerShape(KitRadius.dp.control)
  Row(
    Modifier.fillMaxWidth().background(Kit.colors.surfaceSunken, shape).height(androidx.compose.foundation.layout.IntrinsicSize.Min),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.width(S.s0_5).fillMaxHeight().background(Kit.colors.danger))
    Row(Modifier.weight(1f).padding(horizontal = S.s2, vertical = S.s1_5), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
      Text(item.text, color = Kit.colors.danger, modifier = Modifier.weight(1f))
      if (model.canSignIn(item)) DisableSelection {
        Text(j3.settings.SIGN_IN_BUTTON, color = Kit.colors.link, maxLines = 1, softWrap = false, modifier = Modifier.clickable { model.signIn(item) })
      }
    }
  }
}

@Composable
private fun RuleNotice(text: String) {
  val open = LocalOpenRules.current
  val shape = RoundedCornerShape(KitRadius.dp.control)
  Row(
    Modifier.fillMaxWidth().background(Kit.colors.surfaceSunken, shape).height(androidx.compose.foundation.layout.IntrinsicSize.Min),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.width(S.s0_5).fillMaxHeight().background(Kit.colors.danger))
    Row(Modifier.weight(1f).padding(horizontal = S.s2, vertical = S.s1_5), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
      ChipText(text, modifier = Modifier.weight(1f))
      if (open != null) DisableSelection { Text("Open j3.json", color = Kit.colors.link, maxLines = 1, softWrap = false, modifier = Modifier.clickable { open() }) }
    }
  }
}

/**
 * j3's own words with the code in them as chips ([chipped]), as the board `Rules` draws a rule: mono, on the panel's
 * ground, a 1 px line round it, corners of 4. A chip that runs over a line end is drawn on each line it is on.
 */
@Composable
internal fun ChipText(text: String, modifier: Modifier = Modifier, color: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified, fontSize: androidx.compose.ui.unit.TextUnit = androidx.compose.ui.unit.TextUnit.Unspecified) {
  val shown = remember(text) { chipped(text) }
  var layout by remember(text) { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
  val ground = Kit.colors.surfaceSunken
  val line = Kit.colors.border
  Text(shown, color = color, fontSize = fontSize, onTextLayout = { layout = it }, modifier = modifier.drawBehind {
    val drawn = layout ?: return@drawBehind
    val chips = chipRanges(drawn.layoutInput.text)
    if (chips.isEmpty()) return@drawBehind
    val lines = (0 until drawn.lineCount).map { drawn.getLineStart(it) until drawn.getLineEnd(it, visibleEnd = true) }
    val beside = S.s1.toPx()
    val one = KitSpace.stroke.toPx()
    val round = androidx.compose.ui.geometry.CornerRadius(S.s1.toPx())
    for (chip in chips) for (piece in linePieces(chip, lines)) {
      val at = drawn.getLineForOffset(piece.first)
      val left = drawn.getHorizontalPosition(piece.first, usePrimaryDirection = true)
      val right = if (piece.last + 1 >= lines[at].last + 1) drawn.getLineRight(at) else drawn.getHorizontalPosition(piece.last + 1, usePrimaryDirection = true)
      val x = minOf(left, right) - beside
      val size = androidx.compose.ui.geometry.Size(kotlin.math.abs(right - left) + beside * 2, drawn.getLineBottom(at) - drawn.getLineTop(at))
      val top = androidx.compose.ui.geometry.Offset(x, drawn.getLineTop(at))
      drawRoundRect(ground, top, size, round)
      drawRoundRect(line, top + androidx.compose.ui.geometry.Offset(one / 2, one / 2), androidx.compose.ui.geometry.Size(size.width - one, size.height - one), round, style = androidx.compose.ui.graphics.drawscope.Stroke(one))
    }
  })
}

/** Brings the tab of another thread forward; null where there are no tabs. */
val LocalOpenThread = androidx.compose.runtime.staticCompositionLocalOf<((String) -> Unit)?> { null }

/** What j3 found in the folder after a message to a reviewer, whole, with `Show changes` while its two snapshots are kept. */
@Composable
private fun LookNotice(text: String, look: j3.review.FolderLook) {
  val show = LocalShowLook.current
  Row(horizontalArrangement = Arrangement.spacedBy(S.s2)) {
    Text(text, color = Kit.colors.inkMuted, modifier = Modifier.weight(1f, fill = false))
    if (show != null && look.shows) DisableSelection { Text(j3.review.reviewerWord("look.show"), color = Kit.colors.link, maxLines = 1, softWrap = false, modifier = Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button) { show(look) }) }
  }
}

/** The second opinion that this thread's agent asked for, with what its links do. */
@Composable
private fun OpinionRow(key: String, opinion: j3.review.SecondOpinion, model: ChatViewModel) {
  val open = LocalOpenThread.current
  val lines = LocalOpenLines.current
  val pick = LocalPickReviewer.current
  val host = j3.ui.LocalHostPanel.current
  val there = opinion.review != null && opinion.review in model.state.collectAsState().value.startedThreads
  OpinionView(opinion, OpinionActions(
    openReview = if (open == null || !there) null else ({ open(opinion.review!!) }),
    pick = pick?.let { { bounds -> it(host(), bounds) } },
    openPlace = lines?.let { { path, line -> it(j3.threads.SelectionRef(path, line ?: 1, line ?: 1)) } },
    add = { finding -> ComposerRequests.insertWhenShown(model.threadId, j3.review.findingMessage(opinion.reviewer, finding)) },
    dismiss = { index, dismissed -> model.dismissFinding(key, index, dismissed) },
  ))
}

/** Opens the picker of the row Reviewer for the thread shown; null where there is none. */
internal val LocalPickReviewer = androidx.compose.runtime.staticCompositionLocalOf<UnderPress?> { null }

/** Shows the folder before and after a message to a reviewer; null where that cannot be shown. */
internal val LocalShowLook = androidx.compose.runtime.staticCompositionLocalOf<((j3.review.FolderLook) -> Unit)?> { null }

/** A line that links this thread and another, as the board `SendToThread` draws it: the words dim, and `Open` for the other thread. */
@Composable
private fun LinkLine(text: String, threadId: String) {
  val open = LocalOpenThread.current
  Row(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
    Text(text, color = Kit.colors.inkMuted, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
    if (open != null) DisableSelection { Text("Open", color = Kit.colors.link, maxLines = 1, softWrap = false, modifier = Modifier.clickable { open(threadId) }) }
  }
}

/** A question in the conversation: quiet lines. The open one is answered in the panel above the composer. */
@Composable
private fun QuestionView(item: TranscriptItem.Question, model: ChatViewModel) {
  val state by model.state.collectAsState()
  Column(verticalArrangement = Arrangement.spacedBy(S.s0_5)) {
    for (line in questionLines(item, inRunningTurn(state.items, item.key, state.running), asCard = state.question?.key == item.key)) Text(line, color = Kit.colors.inkMuted)
  }
}

/** Where the conversation was cut back: one line, with Undo for as long as nothing came after it. */
@Composable
private fun CutView(item: TranscriptItem.Cut, model: ChatViewModel) {
  val state by model.state.collectAsState()
  val dim = Kit.colors.inkMuted
  // The message it names is hidden: the line was worked out from the whole transcript, with the state.
  val line = state.cuts[item.key] ?: return
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
    Text("↶", color = dim)
    Text(line.text, color = dim, modifier = Modifier.weight(1f, fill = false))
    if (line.canUndo) DisableSelection {
      Text("Undo", color = Kit.colors.ink, style = Kit.type.secondary, modifier = Modifier.clickable { model.undoRewind(item.key) })
    }
  }
}

@Composable
internal fun UserBubble(text: String, maxWidth: Int, ring: androidx.compose.ui.graphics.Color) {
  val shape = RoundedCornerShape(KitRadius.dp.card)
  Text(
    text, style = Kit.type.chat, color = Kit.colors.ink,
    modifier = Modifier.widthIn(max = maxWidth.dp).border(KitSpace.stroke, ring, shape).background(Kit.colors.surfaceFrame, shape)
      .focusable().padding(horizontal = S.s4, vertical = S.s3),
  )
}

/**
 * The user's own message as the board draws it: a filled bubble at the right, at most 520 wide. `Copy` and `Edit from
 * here` come under it while the pointer is over the row or the keyboard is in it ([userRowOffer]); their line keeps
 * its height, so nothing moves when they come and go.
 */
@Composable
private fun UserMessageRow(item: TranscriptItem.UserMessage, model: ChatViewModel) {
  val colors = Kit.colors
  // Only whether a turn runs: a row is not drawn again for each piece of an answer that arrives.
  val running by remember(model) { model.state.map { it.running }.distinctUntilChanged() }.collectAsState(model.state.value.running)
  // Nothing is cut while the thread is in the terminal.
  val shut by remember(model) { model.state.map { it.visit?.locked == true }.distinctUntilChanged() }.collectAsState(model.state.value.visit?.locked == true)
  val source = remember { MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  var focused by remember { mutableStateOf(false) }
  val offer = userRowOffer(item, running || shut, hovered, focused)
  val focus = userRowFocus(item)
  val ring = if (focused) colors.focusRing else androidx.compose.ui.graphics.Color.Transparent
  // The bubble is at most 80 percent of the column: see [bubbleMaxWidth].
  androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
  val bubbleMax = bubbleMaxWidth(maxWidth.value.toInt())
  Column(
    Modifier.fillMaxWidth().hoverable(source).onFocusChanged { focused = it.hasFocus },
    horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(S.s1),
  ) {
    if (item.text.isNotEmpty()) {
      UserBubble(item.text, bubbleMax, ring)
    }
    // The project's rules went to the agent in front of this message: one dim line, and the rules under `Show`.
    item.rulesSent?.let { RulesSentLine(it) }
    if (item.selections.isNotEmpty()) {
      // The lines of files that went with the message, as the chip in the box said them: each opens its file at those lines.
      val open = LocalOpenLines.current
      val dim = Kit.colors.inkMuted
      Row(horizontalArrangement = Arrangement.spacedBy(S.s1_5)) {
        for (selection in item.selections) {
          KitTooltip(j3.ui.files.SENT_TIP) {
            Row(
              (if (open == null) Modifier else Modifier.clickable { open(selection) }),
              horizontalArrangement = Arrangement.spacedBy(S.s1), verticalAlignment = Alignment.CenterVertically,
            ) {
              androidx.compose.foundation.Canvas(Modifier.size(Kit.size.icon.dp)) { selectionGlyph(dim) }
              Text(j3.ui.files.selectionChip(selection.path, selection.startLine, selection.endLine), color = Kit.colors.link, style = Kit.type.secondary, maxLines = 1)
            }
          }
        }
      }
    }
    if (item.attachments.isNotEmpty()) {
      // What went with the message: a picture as the picture, any other file by its name. The files stay where they are on disk.
      // A message without text has the keyboard here, so its actions can be reached without a pointer.
      val held = if (focus == UserRowFocus.ATTACHMENTS) Modifier.border(KitSpace.stroke, ring, RoundedCornerShape(KitRadius.dp.card)).focusable().padding(S.s0_5) else Modifier
      // 8 under the bubble, as the board has it: the rows of this column stand 4 apart.
      SentAttachments(item.attachments, Modifier.padding(top = S.s1).then(held))
    }
    Row(Modifier.heightIn(min = Kit.size.controlH.dp), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
      // Given to the agent in the middle of its turn, not at the start of one.
      if (offer.steer) Text("Steer", color = colors.inkMuted, style = Kit.type.secondary)
      if (offer.copy) DisableSelection { CopyButton({ item.text }, iconOnly = true, size = S.s6) }
      // The user's own earlier words can go to another thread like anything else of the conversation.
      if (offer.copy) SendButtons(item.text, item.key, size = S.s6)
      if (offer.edit) EditFromHereLink {
        // The tab's own scope: going back is worked out and asked about even when the link has gone from under the
        // pointer, or the row has been scrolled out of sight.
        model.launch {
          // Worked out off the UI thread; the dialog is the platform's own, on it.
          val rewind = model.rewindOffer(item.key) ?: return@launch
          val restore = withContext(Dispatchers.EDT) { askRewind(rewindDialog(rewind)) } ?: return@launch
          model.rewind(item.key, restore)
        }
      }
    }
  }
  }
}

/** `This project's rules were sent with it · 1 never, 1 always asked · Show`, as the board `Rules` draws it; `Show` lists them. */
@Composable
private fun RulesSentLine(sent: j3.permissions.rules.SentRules) {
  var open by remember(sent) { mutableStateOf(false) }
  val dim = Kit.colors.inkMuted
  Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(S.s0_5)) {
    Row(horizontalArrangement = Arrangement.spacedBy(S.s1), verticalAlignment = Alignment.CenterVertically) {
      Text(j3.permissions.rules.rulesSentLine(sent) + " ·", color = dim, style = Kit.type.secondary, maxLines = 1)
      DisableSelection { Text(if (open) "Hide" else "Show", color = Kit.colors.link, style = Kit.type.secondary, maxLines = 1, modifier = Modifier.clickable { open = !open }) }
    }
    if (open) {
      for (rule in sent.never) Text(styled("Never run `${rule.replace('`', '\'')}`"), color = dim, style = Kit.type.secondary)
      for (rule in sent.ask) Text(styled("Always asked `${rule.replace('`', '\'')}`"), color = dim, style = Kit.type.secondary)
    }
  }
}

/**
 * An agent message with its three action buttons under it ([agentRowOffer]). The buttons are always composed, so the
 * Tab key reaches them; they are drawn clear (alpha 0) until the pointer is over the message or the keyboard is in
 * it, and a button that has the keyboard shows. The row is 28 high whether they show or not.
 */
@Composable
private fun AgentMessageRow(item: TranscriptItem.AgentMessage) {
  val source = remember { MutableInteractionSource() }
  val under by source.collectIsHoveredAsState()
  val hovered = j3.ui.LocalShown.current?.hovered ?: under
  var focused by remember { mutableStateOf(false) }
  val sendTo = LocalSendTo.current != null && item.text.isNotBlank()
  val shown = agentRowOffer(hovered, focused, sendTo).isNotEmpty()
  val all = agentRowOffer(hovered = true, focused = true, sendTo = sendTo)
  Column(Modifier.hoverable(source).onFocusChanged { focused = it.hasFocus }, verticalArrangement = Arrangement.spacedBy(S.s1)) {
    MarkdownMessage(item.text, card = false)
    // The markdown as the agent wrote it, which is what pastes well elsewhere; and the ways to hand it to another thread.
    Row(Modifier.height(Kit.size.controlH.dp).alpha(if (shown) 1f else 0f), horizontalArrangement = Arrangement.spacedBy(S.s0_5), verticalAlignment = Alignment.CenterVertically) {
      DisableSelection {
        if (RowAction.COPY in all) CopyButton({ item.text }, iconOnly = true)
        if (RowAction.SEND in all) SendButtons(item.text, item.key)
      }
    }
  }
}

/** Under the user's own message, while no turn runs: goes back to before it, after asking. */
@Composable
private fun EditFromHereLink(onClick: () -> Unit) {
  DisableSelection {
    Text("Edit from here", color = Kit.colors.inkMuted, style = Kit.type.secondary, maxLines = 1, softWrap = false, modifier = Modifier.clickable(onClick = onClick))
  }
}

/** The quiet action under a message. */
@Composable
private fun CopyLink(text: String) {
  // Kept out of text selection: dragging over a message should not pick up the word "Copy".
  DisableSelection {
    CopyButton({ text })
  }
}

/**
 * A tool call as one line: its sign, its title, and its output or change when it is opened. The sign of a call that runs
 * is the kit's ring of 12 in a slot of 16 (board #74 M1). It turns, and holds still under the pointer, with the focus
 * in the row and while the row's own words are selected.
 */
@Composable
internal fun ToolCallView(item: TranscriptItem.ToolCall, onOpenDiff: (FileDiff) -> Unit) {
  val colors = Kit.colors
  var open by remember(item.key) { mutableStateOf(false) }
  val detail = item.diff?.let { if (it.tooLarge) "${it.path}\n$TOO_LARGE_TEXT" else "${it.path}\n- ${it.before ?: ""}\n+ ${it.after ?: ""}" } ?: item.output
  val pointer = remember { MutableInteractionSource() }
  val over by pointer.collectIsHoveredAsState()
  var focused by remember { mutableStateOf(false) }
  val frozen = over || focused || rowSelected(item.key)
  fun words(text: String) = rowText(item.key, text)
  // The pointer over the opened output is over the call too.
  Column(Modifier.hoverable(pointer)) {
    val runs = item.status == ToolStatus.RUNNING
    Row(
      Modifier.onFocusChanged { focused = it.hasFocus }
        .semantics(mergeDescendants = true) { if (runs) contentDescription = "${item.title}, running" }
        .clickable(enabled = detail != null) { open = !open },
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(Modifier.width(Kit.size.icon.dp), contentAlignment = Alignment.Center) {
        when (item.status) {
          ToolStatus.PENDING -> Text(words("○"), color = colors.inkMuted)
          ToolStatus.RUNNING -> KitRing(RingKind.Live, colors.inkMuted, RING_STEP, turning = true, frozen = frozen, identity = item.key)
          ToolStatus.DONE -> Text(words("✓"), color = colors.inkMuted)
          ToolStatus.FAILED -> Text(words("✕"), color = colors.danger)
        }
      }
      Text(words(item.title), color = colors.inkMuted, modifier = Modifier.padding(start = S.s1_5))
      if (detail != null) Text(words(if (open) "  ▾" else "  ▸"), color = colors.inkMuted)
      item.diff?.let { diff ->
        Text(words("   Open diff"), color = colors.focusRing, modifier = Modifier.clickable { onOpenDiff(diff) })
      }
    }
    if (open && detail != null) {
      Text(words(detail), fontFamily = FontFamily.Monospace, color = colors.inkMuted,
           modifier = Modifier.padding(start = S.s4, top = S.s1).border(KitSpace.stroke, colors.border, RoundedCornerShape(KitRadius.dp.control)).padding(S.s2))
    }
  }
}

/** The line of a change on GitHub that ended. Whether it can be tried again is said by the thread. */
@Composable
private fun IssueEndOf(record: j3.talk.IssueChangeRecord, model: ChatViewModel) {
  val state by model.state.collectAsState()
  IssueEndLine(IssueEndState(record, record.id in state.issuesAgain), model::pressIssue)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PermissionView(item: TranscriptItem.Permission, model: ChatViewModel) {
  val state by model.state.collectAsState()
  val tool = state.items.firstOrNull { it.key == item.toolCallKey } as? TranscriptItem.ToolCall
  // Which draft of the plan this review is: counted over what the thread shows.
  val draft = remember(state.items, item.key) { planDrafts(state.items).firstOrNull { it.key == item.key }?.number }
  planCard(item, tool, draft)?.let { plan ->
    PlanCardView(plan, state.takesAnswers) { model.answer(item.key, it, item.revision) }
    return
  }
  val card = approvalCard(item, tool, state.permissionMode, alone = state.openRequests == 1)
  val sight = LocalApprovalSight.current?.takeIf { state.enter?.key == item.key }
  ApprovalPanel(card, state.takesAnswers, sight) { button ->
    val always = card.always
    val once = item.choices.firstOrNull { it.allows && it.once }
    if (button.id == ALWAYS_RULE_BUTTON && always != null && once != null) model.answerAlways(item.key, always.pattern, once.id, item.revision)
    else if (button.id != ALWAYS_RULE_BUTTON) model.answer(item.key, button.id, item.revision)
  }
}

@Composable
private fun ApprovalChoice(button: ApprovalButton, onAnswer: () -> Unit) {
  val kind = if (button.primary) j3.ui.kit.ButtonKind.Primary else j3.ui.kit.ButtonKind.Default
  KitTooltip(button.tip) { KitButton(button.label, onAnswer, kind = kind, wrapLabel = true) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ApprovalPanel(card: ApprovalCard, answerable: Boolean, sight: ApprovalSight?, onAnswer: (ApprovalButton) -> Unit) {
  val colors = Kit.colors
  if (card.outcome != null) {
    // Answered: one quiet line, so a long thread is not a wall of old cards.
    Row(horizontalArrangement = Arrangement.spacedBy(S.s2)) {
      Text(card.heading, color = colors.inkMuted)
      Text(card.outcome, color = colors.inkMuted)
    }
    return
  }
  // The one thing in the thread waiting for the user: a quiet card, as board `Approval` draws it. Only the dot is amber.
  val shape = RoundedCornerShape(KitRadius.dp.card)
  // The card Enter is for says where it is drawn, and that it is no longer drawn when it goes.
  androidx.compose.runtime.DisposableEffect(sight) { onDispose { sight?.card = null } }
  Column(
    (if (sight == null) Modifier else Modifier.onGloballyPositioned {
      // Where the whole card is laid out, also the part of it that the list cuts off: a card that is half hidden is not seen.
      val top = it.positionInWindow().y.toInt()
      sight.card = top to top + it.size.height
    }).fillMaxWidth().border(KitSpace.stroke, Kit.colors.borderStrong, shape).padding(horizontal = S.s4, vertical = S.s3),
    verticalArrangement = Arrangement.spacedBy(S.s2),
  ) {
    // Why this request is asked in this mode is said when the pointer rests on the head.
    KitTooltip(card.modeNote) {
      // A screen reader says "Approval" and then the question, as the chip and the question did.
      Row(Modifier.semantics(mergeDescendants = true) { contentDescription = "Approval: ${card.heading}" }, horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
        // The dot is decoration: it has no name of its own.
        Box(Modifier.size(Kit.size.dot.dp).background(Kit.colors.warning, CircleShape))
        Text(styled(card.heading), style = Kit.type.chatStrong, modifier = Modifier.weight(1f))
      }
    }
    if (card.detail != null) {
      // A character that is not drawn stands here as its number, in the colour of a warning: it is told from the same letters typed out.
      val mark = Kit.colors.warning
      val words = androidx.compose.ui.text.buildAnnotatedString {
        for (piece in card.pieces) {
          if (piece.escaped) pushStyle(androidx.compose.ui.text.SpanStyle(color = mark, fontWeight = FontWeight.Medium))
          append(piece.text)
          if (piece.escaped) pop()
        }
      }
      Text(words, style = Kit.type.code,
           modifier = Modifier.fillMaxWidth().background(Kit.colors.surfaceFrame, RoundedCornerShape(KitRadius.dp.card)).padding(horizontal = S.s2, vertical = S.s2))
    }
    if (card.escaped) Text(ESCAPED_NOTE, color = Kit.colors.warning, style = Kit.type.secondary)
    // A project's rule made this ask: the card says which, as the board draws it.
    card.ruleNote?.let { ChipText(it, color = colors.inkMuted, fontSize = Kit.type.secondary.fontSize) }
    if (answerable) FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalArrangement = Arrangement.spacedBy(S.s2)) {
      for (button in card.buttons) ApprovalChoice(button) {
        onAnswer(button)
      }
    }
  }
}

/**
 * A plan card with its [chip] and [title] above the [content].
 */
@Composable
internal fun PlanShell(chip: String, title: String?, content: @Composable () -> Unit) {
  val shape = RoundedCornerShape(KitRadius.dp.card)
  Column(
    Modifier.fillMaxWidth().background(Kit.colors.surfaceSunken, shape).border(KitSpace.stroke, Kit.colors.borderStrong, shape).padding(S.s4),
    verticalArrangement = Arrangement.spacedBy(S.s2),
  ) {
    Row(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
      Pill(chip, Kit.colors.selection, Kit.colors.ink)
      if (title != null) Text(styled(title), fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    }
    content()
  }
}

/**
 * A plan review: the chip with its draft number and the title, the agent's plan as markdown, and under it, while
 * the review is open, the agent's own choices and Copy. Answered, one quiet line: the chip's words and the answer.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlanCardView(card: PlanCard, answerable: Boolean, onAnswer: (String) -> Unit) {
  val colors = Kit.colors
  if (card.outcome != null) {
    Row(horizontalArrangement = Arrangement.spacedBy(S.s2)) {
      Text(card.chip, color = colors.inkMuted)
      Text(card.outcome, color = colors.inkMuted)
    }
    return
  }
  PlanShell(card.chip, card.title) {
    // Drawn anew for each text: a plan that changed is never shown as it was while the buttons answer the new one.
    if (card.plan.isBlank()) Text("The agent sent no text for its plan.", color = colors.inkMuted)
    else if (card.body.isNotBlank()) androidx.compose.runtime.key(card.body) {
      // As the board: the rows of a list 6 apart, and the paragraph that closes the plan softer than its steps.
      val body = remember(card.body) { planBody(card.body) }
      PlanMarkdown(soft = false) { MarkdownMessage(body.main) }
      body.closes?.let { PlanMarkdown(soft = true) { MarkdownMessage(it) } }
    }
    if (card.escaped) Text(ESCAPED_NOTE, color = Kit.colors.warning, style = Kit.type.secondary)
    if (answerable) FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s2), verticalArrangement = Arrangement.spacedBy(S.s1_5)) {
      for (button in card.buttons) {
        ApprovalChoice(button) { onAnswer(button.id) }
      }
    }
    if (card.plan.isNotBlank()) CopyLink(card.plan)
  }
}

internal fun styled(text: String): AnnotatedString = buildAnnotatedString {
  for (span in inlineSpans(text)) {
    when (span.style) {
      InlineStyle.PLAIN -> append(span.text)
      InlineStyle.BOLD -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(span.text) }
      InlineStyle.CODE -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(span.text) }
    }
  }
}

/**
 * The documents a turn wrote, at its end: each with its title and its path, and `Open` and `Open source` while the
 * file is a plain file inside the thread's folder. That is looked at off the UI thread when the card is drawn, and
 * again when a click found the file gone. A file that is gone or outside the folder says `removed` and opens nothing.
 */
private const val DOCUMENT_LOOK_MS = 5_000L

@Composable
private fun DocumentsCardView(block: ChatBlock.Documents, workDir: String?, tab: ThreadTabActions) {
  var again by remember(block.key) { mutableStateOf(0) }
  // With the folder they were made in: a look in the folder the thread had before opens nothing in this one.
  val looked by androidx.compose.runtime.produceState<Pair<String?, Map<String, j3.threads.DocLook>>>(null to emptyMap(), block.card, workDir, again) {
    // Looked at again while the card is drawn: a file that is deleted loses its `Open` without a click.
    while (true) {
      value = workDir to if (workDir == null) emptyMap() else withContext(Dispatchers.IO) { block.card.rows.associate { it.path to j3.threads.lookAt(java.nio.file.Path.of(workDir), it.path) } }
      kotlinx.coroutines.delay(DOCUMENT_LOOK_MS)
    }
  }
  val looks = if (workDir != null && j3.ui.details.mayOpenDocument(looked.first, workDir)) looked.second else emptyMap()
  DocumentsCard(block.card, block.turn, workDir, looks, tab) { again++ }
}

/**
 * Documents of turn [turn]. Each title stands above its path. The actions wrap below the path. Show `Open` and `Open source`
 * while [looks] says the file is there. A file that is gone says `removed`, dimmer, and has no link. More than
 * three documents are one line that counts them and names two of their folders, with `Show in Changes`.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DocumentsCard(card: j3.threads.DocumentCard, turn: Int, workDir: String?, looks: Map<String, j3.threads.DocLook>, tab: ThreadTabActions, lookAgain: () -> Unit = {}) {
  val shape = RoundedCornerShape(KitRadius.dp.card)
  val line = Kit.colors.border
  val dim = Kit.colors.inkMuted
  val quiet = Kit.colors.inkSubtle
  val link = Kit.colors.link
  DisableSelection {
    Column(Modifier.fillMaxWidth().border(KitSpace.stroke, line, shape).padding(horizontal = S.s3, vertical = S.s2), verticalArrangement = Arrangement.spacedBy(S.s1_5)) {
      card.line?.let { counted ->
        Row(horizontalArrangement = Arrangement.spacedBy(S.s3), verticalAlignment = Alignment.CenterVertically) {
          val folders = j3.threads.cardFolders(card.all, workDir)
          Text(buildAnnotatedString {
            append(counted)
            if (folders.isNotEmpty()) withStyle(SpanStyle(color = dim)) { append(" · $folders") }
          }, modifier = Modifier.weight(1f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
          Text("Show in Changes", color = link, maxLines = 1, softWrap = false, modifier = Modifier.clickable {
            // The documents as git names them, from the top of the folder the thread works in now.
            if (workDir == null) tab.showChanges() else tab.showDocumentsInChanges(turn, j3.threads.documentPaths(card.all, workDir))
          })
        }
      }
      card.rows.forEachIndexed { index, document ->
        if (index > 0) Box(Modifier.fillMaxWidth().height(KitSpace.stroke).background(line))
        val look = looks[document.path]
        val removed = look?.state == j3.threads.DocState.REMOVED
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(S.s1)) {
          if (removed) {
            // The word stays in sight beside a title that is cut.
            Row {
              Text(document.title, color = dim, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
              Text(" · removed", color = quiet, maxLines = 1, softWrap = false)
            }
          }
          else Text(document.title, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
          Text(look?.relative ?: plain(document.path, 200, oneLine = true), color = if (removed) quiet else dim, style = Kit.type.code, maxLines = 1,
               overflow = androidx.compose.ui.text.style.TextOverflow.StartEllipsis)
          FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s3), verticalArrangement = Arrangement.spacedBy(S.s1)) {
            if (look?.state == j3.threads.DocState.THERE) {
              Text("Open", color = link, maxLines = 1, softWrap = false, modifier = Modifier.clickable { tab.openDocument(look.relative, workDir, false, lookAgain) })
              Text("Open source", color = link, maxLines = 1, softWrap = false, modifier = Modifier.clickable { tab.openDocument(look.relative, workDir, true, lookAgain) })
            }
            // To another thread goes where the document is, never what is in it: that thread reads the file itself.
            tab.sendTo?.let { send ->
              for ((words, ask) in listOf(SEND_TO_THREAD to false, ASK_ANOTHER_THREAD to true)) {
                Text(words, color = dim, style = Kit.type.secondary, maxLines = 1, softWrap = false,
                     modifier = Modifier.clickable { send(j3.sessions.documentPiece(document.title, look?.relative ?: document.path), null, ask) })
              }
            }
          }
        }
      }
    }
  }
}

/** What the box of a tab is given where it is drawn: in the [form], or under the conversation. */
private class BoxArgs(val state: ChatState, val form: Boolean, val approvalSeenSince: () -> Long? = { null }, val startAfterClone: (Boolean) -> Unit = {})

/**
 * The row at the end of a turn that edited files, as its board draws it: a line of 1 dp with corners of 10, 12 by 9
 * around. It reads `[file] 3 files changed   +11 −2   Review`. The whole row is one button: the Tab key
 * reaches it, Enter or Space presses it, and a screen reader says [turnFilesSpoken]. A press runs [onReview].
 */
@Composable
internal fun FilesRow(turn: TurnFiles, onReview: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  val focused by source.collectIsFocusedAsState()
  val hovered by source.collectIsHoveredAsState()
  val focus = remember { FocusRequester() }
  val keys = remember { CopyKeys() }
  val press by androidx.compose.runtime.rememberUpdatedState(onReview)
  val shape = RoundedCornerShape(KitRadius.dp.card)
  val ink = Kit.colors.ink
  val line = Kit.colors.border
  val ring = Kit.colors.focusRing
  DisableSelection {
    Row(
      Modifier.fillMaxWidth()
        .then(if (hovered) Modifier.background(line.copy(alpha = 0.25f), shape) else Modifier)
        .border(if (focused) S.s0_5 else KitSpace.stroke, if (focused) ring else line, shape)
        .pointerHoverIcon(PointerIcon.Hand)
        .hoverable(source)
        .semantics(mergeDescendants = true) {
          role = Role.Button
          contentDescription = turnFilesSpoken(turn)
          onClick { press(); true }
        }
        .onKeyEvent { event ->
          val key = copyKeyName(event.key)
          if (keys.key(event.type == KeyEventType.KeyDown, key)) press()
          key != null
        }
        .focusRequester(focus)
        .onFocusChanged { if (!it.isFocused) keys.letGo() }
        .focusable(interactionSource = source)
        .pointerInput(Unit) { detectTapGestures(onTap = { focus.requestFocus(); press() }) }
        .padding(horizontal = S.s3, vertical = S.s2),
      horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically,
    ) {
      androidx.compose.foundation.Canvas(Modifier.size(Kit.size.icon.dp)) {
        val u = size.width / 14f
        val page = androidx.compose.ui.graphics.Path().apply {
          moveTo(3f * u, 1.5f * u); lineTo(8.5f * u, 1.5f * u); lineTo(11.5f * u, 4.5f * u); lineTo(11.5f * u, 12.5f * u); lineTo(3f * u, 12.5f * u); close()
        }
        drawPath(page, ink, style = androidx.compose.ui.graphics.drawscope.Stroke(1.2f * u, join = androidx.compose.ui.graphics.StrokeJoin.Round))
      }
      Text(turnFilesText(turn.files), color = ink, style = Kit.type.body, modifier = Modifier.weight(1f),
           maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
      turn.added.takeIf { it > 0 }?.let { Text("+$it", color = Kit.colors.success, style = Kit.type.chat, maxLines = 1, softWrap = false) }
      turn.removed.takeIf { it > 0 }?.let { Text("−$it", color = Kit.colors.danger, style = Kit.type.chat, maxLines = 1, softWrap = false) }
      Text("Review", color = Kit.colors.link, style = Kit.type.chat, maxLines = 1, softWrap = false)
    }
  }
}
