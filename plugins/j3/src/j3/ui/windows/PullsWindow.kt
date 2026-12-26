package j3.ui.windows

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.ex.CustomComponentAction
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import javax.swing.JComponent
import j3.pulls.GhProblem
import j3.pulls.PullGroup
import j3.pulls.pullWords
import j3.pulls.PullRow
import j3.pulls.PullTone
import j3.pulls.PullsMessage
import j3.pulls.PullsService
import j3.pulls.PullsView
import j3.pulls.pullLine
import j3.pulls.pullRowSaid
import j3.pulls.pullStateWord
import j3.pulls.pullsChoiceLabel
import j3.pulls.pullsHeader
import j3.pulls.pullsMessage
import j3.ui.addJ3ComposeTab
import j3.ui.kit.EmptyState
import j3.ui.kit.FOCUS_OFFSET_BUTTON
import j3.ui.kit.Kit
import j3.ui.kit.FoldChevron
import j3.ui.kit.KitMenu
import j3.ui.kit.KitTooltip
import j3.ui.kit.MenuItem
import j3.ui.kit.KitButton
import j3.ui.kit.KitList
import j3.ui.kit.KitListState
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.RowShown
import j3.ui.kit.RowShownState
import j3.ui.kit.kitFocusRing
import j3.ui.kit.kitListRowBehaviour
import j3.ui.kit.kitPress
import j3.ui.kit.partShown
import j3.ui.kit.rememberRowShown
import j3.ui.kit.shown
import j3.workspace.J3Workspace
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/*
 * The Pull requests window (board `Pulls`, 1 to 3): the open pull requests of the project in front, read through the
 * user's own `gh`. Off until the user opens it; `gh` is asked only while it is shown, on Refresh and on the choice,
 * at most once a minute. A row opens its page in the browser; nothing here writes to GitHub.
 */

internal class PullsWindowFactory : ToolWindowFactory, DumbAware {
  override suspend fun isApplicableAsync(project: Project): Boolean = J3Workspace.isWorkspace(project)

  override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
    val follow = project.service<GitLogFollow>().also { it.start() }
    val pulls = project.service<PullsService>()
    keepHeaderIcons(toolWindow)
    val showing = MutableStateFlow(toolWindow.isVisible)
    project.messageBus.connect(toolWindow.disposable).subscribe(com.intellij.openapi.wm.ex.ToolWindowManagerListener.TOPIC, object : com.intellij.openapi.wm.ex.ToolWindowManagerListener {
      override fun stateChanged(toolWindowManager: com.intellij.openapi.wm.ToolWindowManager) {
        showing.value = toolWindow.isVisible
      }
    })
    /** The project folder and branch of the thread or project in front. */
    fun place(): Pair<String?, String?> {
      val place = follow.view.value?.place
      val folder = when (place) {
        is j3.repos.Place.Thread -> place.project
        is j3.repos.Place.Project -> place.project
        else -> null
      }
      val branch = (place as? j3.repos.Place.Thread)?.let { j3.sessions.ThreadSessions.getInstance().store.get(it.threadId)?.branch }
      return folder to branch
    }
    val expanded = mutableMapOf<String, Set<String>>()
    fun ask() = place().let { (folder, branch) ->
      pulls.show(folder, { branchThreads(folder) }, branch, expanded = expanded[folder].orEmpty())
    }
    // Beside the title: the choice `Open` / `Mine`. At the right, before the window's own buttons: Refresh.
    val choice = PullsChoiceAction({ pulls.mine.value }) { pulls.mine.value = it }
    val refresh = HeaderIconAction({ HeaderIconLook(J3Icons.Refresh, "Refresh", "Read the pull requests again") }) { ask() }
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.EDT)
    com.intellij.openapi.util.Disposer.register(toolWindow.disposable) { scope.cancel() }
    scope.launch { pulls.mine.collect { choice.refresh() } }
    (toolWindow as? com.intellij.openapi.wm.ex.ToolWindowEx)?.setTabActions(choice)
    toolWindow.setTitleActions(listOf(refresh))
    toolWindow.addJ3ComposeTab("") {
      val view by follow.view.collectAsState()
      val visible by showing.collectAsState()
      val mine by pulls.mine.collectAsState()
      val shown by pulls.view.collectAsState()
      val place = view?.place
      val folder = when (place) {
        is j3.repos.Place.Thread -> place.project
        is j3.repos.Place.Project -> place.project
        else -> null
      }
      val branch = (place as? j3.repos.Place.Thread)?.let { j3.sessions.ThreadSessions.getInstance().store.get(it.threadId)?.branch }
      // Asked while shown only: a hidden window asks gh nothing, and a read it asked for before does not start.
      LaunchedEffect(visible) { pulls.visible = visible }
      val scans by j3.repos.RepoService.getInstance().repos.collectAsState()
      LaunchedEffect(visible, folder, mine, branch, scans[folder]) { if (visible) ask() }
      PullsPanel(shown, folder != null, actions = PullsActions(
        expand = { root ->
          if (folder != null) {
            expanded[folder] = expanded[folder].orEmpty() + root
            ask()
          }
        },
        open = { row -> openPage(row.url) },
        thread = { id -> j3.ui.ThreadLinks.open(id) },
        compare = { url -> openPage(url) },
        // A dev run signs in only with its stand-in: with none, the user's own gh is not started.
        signIn = { folder?.let { if (pulls.devGh != null || !pulls.inDevHome) signIn(project, it, pulls.devGh) } },
      ))
    }
  }
}

/**
 * The choice `Open` / `Mine` beside the title of the window. It is a quiet select of the header, with text and a
 * chevron. [mine] says the choice now and [pick] changes it.
 */
internal class PullsChoiceAction(private val mine: () -> Boolean, private val pick: (Boolean) -> Unit) : DumbAwareAction(), CustomComponentAction {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  override fun actionPerformed(e: AnActionEvent) {}

  private val made = java.util.Collections.newSetFromMap(java.util.WeakHashMap<HeaderChoice, Boolean>())

  /** Says the choice in every header now. */
  fun refresh() {
    for (choice in made) fill(choice)
  }

  private fun fill(choice: HeaderChoice) {
    val label = pullsChoiceLabel(mine())
    if (choice.text != label) choice.text = label
  }

  override fun createCustomComponent(presentation: Presentation, place: String): JComponent = HeaderChoice { component ->
    val group = DefaultActionGroup()
    for (isMine in listOf(false, true)) group.add(object : DumbAwareToggleAction(pullsChoiceLabel(isMine)) {
      override fun getActionUpdateThread() = ActionUpdateThread.EDT
      override fun isSelected(e: AnActionEvent) = mine() == isMine
      override fun setSelected(e: AnActionEvent, state: Boolean) = pick(isMine)
    })
    val context = com.intellij.ide.DataManager.getInstance().getDataContext(component)
    j3.ui.selectPopup(null, group, context).showUnderneathOf(component)
  }.apply {
    toolTipText = "Which pull requests are listed"
    made += this
    fill(this)
  }

  override fun updateCustomComponent(component: JComponent, presentation: Presentation) {
    (component as? HeaderChoice)?.let { fill(it) }
  }
}

/** The threads of the project [folder] by their branch, for the link on a row. In memory only. */
private fun branchThreads(folder: String?): Map<String, String> {
  if (folder == null) return emptyMap()
  val place = folder.trimEnd('/')
  return j3.projects.shownThreads(j3.sessions.ThreadSessions.getInstance().store.list()).filter { it.projectPath.trimEnd('/') == place && it.archivedAt == null }
    .mapNotNull { thread -> thread.branch?.let { it to thread.id } }.toMap()
}

/** A page of github.com in the user's browser, through the platform; j3 fetches nothing. Only addresses that came through `pullUrlOk` or are the compare page reach here. */
private fun openPage(url: String) {
  if (url.startsWith("https://github.com/")) com.intellij.ide.BrowserUtil.browse(url)
}

/**
 * `gh auth login` in a terminal tab of the project, shown to the user, who answers it; j3 reads nothing of it. In a
 * dev run the stand-in [devGh] is what runs, by its full path: the user's own gh is never started from a dev run.
 */
private fun signIn(project: Project, folder: String, devGh: java.nio.file.Path?) {
  val command = if (devGh != null) "'" + devGh.toString().replace("'", "'\\''") + "' auth login" else "gh auth login"
  project.service<j3.ui.panel.ThreadTerminals>().openIn(projectOwner(folder), folder, "gh auth login") { entry ->
    if (entry == null) return@openIn
    com.intellij.openapi.wm.ToolWindowManager.getInstance(project).getToolWindow(J3Window.TERMINAL.id)?.show()
    entry.widget.widget.sendCommandToExecute(command)
  }
}

/** What the window's controls do. */
internal class PullsActions(
  val open: (PullRow) -> Unit = {},
  val thread: (threadId: String) -> Unit = {},
  val compare: (url: String) -> Unit = {},
  val signIn: () -> Unit = {},
  val expand: (String) -> Unit = {},
)

/** The native header owns the filter and Refresh. */
@Composable
internal fun PullsPanel(view: PullsView, hasProject: Boolean, actions: PullsActions = PullsActions(), nowMs: () -> Long = System::currentTimeMillis) {
  val message = pullsMessage(view, hasProject)
  if (message != null) {
    Message(message, (view as? PullsView.Failed)?.takeIf { hasProject }, actions)
    return
  }
  val now by produceState(nowMs()) { while (true) { delay(30_000); value = nowMs() } }
  if (view is PullsView.Grouped) {
    key(view.folder, view.mine) { Groups(view, now, actions) }
    return
  }
  if (view !is PullsView.Shown) return
  Column(Modifier.fillMaxSize()) {
    BasicText(
      pullsHeader(view.slug, view.readAt, now), Modifier.fillMaxWidth().padding(horizontal = S.s3, vertical = S.s1),
      style = Kit.type.secondary.copy(color = Kit.colors.inkMuted), maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
    key(view.slug, view.mine) {
      KitList(
        view.rows.size, remember { KitListState() }, Modifier.weight(1f).fillMaxWidth().padding(horizontal = S.s1),
        key = { view.rows[it].number },
        label = { view.rows[it].let { row -> "${row.title}, pull request #${row.number}, ${pullStateWord(row.tone)}" } },
        onOpen = { actions.open(view.rows[it]) },
      ) { index, shown -> PullRowView(view.rows[index], shown, actions) }
    }
  }
}

private data class Entry(val group: PullGroup, val row: PullRow? = null) {
  val key: Any = if (row == null) group.root else group.slug to row.number
  val label = if (row == null) listOfNotNull(group.name, group.slug).joinToString(", ")
              else "${row.title}, ${pullWords("number", row.number.toString(), group.slug.orEmpty())}, ${pullStateWord(row.tone)}"
}

@Composable
private fun Groups(view: PullsView.Grouped, now: Long, actions: PullsActions) {
  var folded by remember { mutableStateOf(emptySet<String>()) }
  val entries = remember(view.groups, folded) {
    buildList {
      for (group in view.groups) {
        add(Entry(group))
        if (group.root !in folded) group.rows.forEach { add(Entry(group, it)) }
      }
    }
  }
  fun open(entry: Entry) {
    val group = entry.group
    when {
      entry.row != null -> actions.open(entry.row)
      group.deferred -> actions.expand(group.root)
      group.root in folded -> folded -= group.root
      group.rows.isNotEmpty() -> folded += group.root
    }
  }
  val count = if (view.groups.size == 1) pullWords("one") else pullWords("repositories", view.groups.size.toString())
  Column(Modifier.fillMaxSize()) {
    BasicText(
      view.readAt?.let { pullsHeader(count, it, now) } ?: count,
      Modifier.fillMaxWidth().padding(horizontal = S.s3, vertical = S.s1),
      style = Kit.type.secondary.copy(color = Kit.colors.inkMuted), maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
    KitList(
      entries.size, remember { KitListState() }, Modifier.weight(1f).fillMaxWidth().padding(horizontal = S.s1),
      key = { entries[it].key }, label = { entries[it].label }, onOpen = { open(entries[it]) },
      enabled = { entries[it].group.let { group -> group.deferred || group.rows.isNotEmpty() } },
    ) { index, shown ->
      val entry = entries[index]
      val group = entry.group
      if (entry.row == null) GroupHead(entry, group.root !in folded && !group.deferred, shown) { open(entry) }
      else {
        val number = pullWords("number", entry.row.number.toString(), group.slug.orEmpty())
        KitTooltip(number) { PullRowView(entry.row, shown, actions, number) }
      }
    }
  }
}

@Composable
private fun GroupHead(entry: Entry, open: Boolean, shown: RowShown, toggle: () -> Unit) {
  val group = entry.group
  val state = rememberRowShown()
  val colors = Kit.colors
  val shape = RoundedCornerShape(KitRadius.dp.control)
  val active = group.deferred || group.rows.isNotEmpty()
  val dim = Kit.type.secondary.copy(color = colors.inkMuted)
  val status = when {
    group.loading -> pullWords("reading")
    group.uninitialised || (group.submodule && group.deferred) -> pullWords("submodule")
    group.deferred || group.error != null || group.slug == null -> ""
    else -> group.rows.size.toString()
  }
  Column(Modifier.padding(top = S.s1)) {
    val press = if (active) Modifier.kitListRowBehaviour(state, entry.label, null, toggle) else Modifier
    Row(
      Modifier.fillMaxWidth().heightIn(min = Kit.size.row1.dp)
        .background(if (state.shown().over) colors.surfaceControl else Color.Transparent, shape)
        .kitFocusRing(shown.ring, shape).then(press).padding(start = S.s1, end = S.s2),
      verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(S.s1_5),
    ) {
      if (active) FoldChevron(open, colors.inkMuted) else Spacer(Modifier.size(S.s3))
      Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(S.s1_5)) {
        BasicText(group.name, style = Kit.type.bodyStrong.copy(color = colors.ink),
                  maxLines = 1, overflow = TextOverflow.Ellipsis)
        BasicText(group.slug ?: if (group.uninitialised) "" else pullWords("local"), Modifier.weight(1f), style = dim,
                  maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
      BasicText(status, style = dim, maxLines = 1)
    }
    group.error?.let { BasicText(it, Modifier.padding(start = S.s4 + S.s1_5, end = S.s2), style = dim) }
  }
}

private val pullIcon = listOf(
  "M3 4a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0-3 0M3 12a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0-3 0",
  "M10 12a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0-3 0M4.5 5.5v5M11.5 10.5V6.5a2 2 0 0 0-2-2H7",
)

@Composable
private fun Message(message: PullsMessage, failure: PullsView.Failed?, actions: PullsActions) {
  val compare = failure?.compare?.takeIf { failure.problem == GhProblem.NotInstalled }
  val choices = failure?.takeIf { it.problem == GhProblem.NotInstalled }?.choices.orEmpty()
  val button = when {
    choices.isNotEmpty() || compare != null -> "Open the compare page"
    failure?.problem == GhProblem.NotSignedIn -> "Sign in in terminal"
    else -> null
  }
  val sentence = when (failure?.problem) {
    GhProblem.NotSignedIn -> if (failure.multiple) pullWords("sign.in") else "Sign in to read pull requests for this project."
    GhProblem.NotInstalled -> if (compare != null || choices.isNotEmpty()) "Pull requests open on the compare page instead." else "Install gh to read pull requests for this project."
    else -> message.sentence.orEmpty()
  }
  Column(
    Modifier.fillMaxSize().padding(start = S.s3, end = S.s3, bottom = S.s3)
      .background(Kit.colors.surfaceSunken, RoundedCornerShape(KitRadius.dp.card))
      .verticalScroll(rememberScrollState()).padding(S.s3),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(S.s2, Alignment.CenterVertically),
  ) {
    EmptyState(pullIcon, message.heading.orEmpty(), sentence)
    if (button != null && choices.isNotEmpty()) {
      var picking by remember(failure) { mutableStateOf(false) }
      Box {
        KitButton(button, onClick = { picking = true }, chevron = true)
        if (picking) Popup(
          alignment = Alignment.TopCenter, offset = IntOffset(0, with(androidx.compose.ui.platform.LocalDensity.current) {
            Kit.size.controlH.dp.roundToPx() + S.s1.roundToPx()
          }), onDismissRequest = { picking = false }, properties = PopupProperties(focusable = true),
        ) {
          KitMenu(listOf(choices.map { choice ->
            MenuItem(choice.name, icon = listOf("M2.5 4.5h4l1.5 1.5h5.5v7h-11z"), shortcut = choice.slug) { actions.compare(choice.url) }
          }), onClose = { picking = false })
        }
      }
    }
    else if (button != null) KitButton(button, onClick = {
      if (compare != null) actions.compare(compare) else actions.signIn()
    }, wrapLabel = true)
  }
}

@Composable
private fun PullRowView(row: PullRow, shown: RowShown, actions: PullsActions, number: String? = null) {
  val said = if (number == null) pullRowSaid(row) else "$number, ${row.title}, ${pullStateWord(row.tone)}"
  val state = rememberRowShown()
  val linkState = rememberRowShown()
  val colors = Kit.colors
  val shape = RoundedCornerShape(KitRadius.dp.control)
  val tone = when (row.tone) {
    PullTone.OPEN -> colors.success
    PullTone.DRAFT -> colors.inkMuted
    PullTone.CLOSED -> colors.danger
    PullTone.MERGED -> colors.prMerged
  }
  Column(
    Modifier.fillMaxWidth().background(if (state.shown().over) colors.surfaceControl else Color.Transparent, shape)
      .kitFocusRing(shown.ring && !linkState.focused, shape)
      .kitListRowBehaviour(state, said, onMenu = null, onClick = { actions.open(row) })
      .padding(start = if (number == null) S.s2 else S.s4 + S.s1_5, end = S.s2, top = S.s1_5, bottom = S.s1_5),
    verticalArrangement = Arrangement.spacedBy(S.s0_5),
  ) {
    BasicText(row.title, style = Kit.type.bodyStrong.copy(color = colors.ink), maxLines = 1, overflow = TextOverflow.Ellipsis)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(S.s2)) {
      Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(S.s2)) {
        BasicText(
          pullLine(row), Modifier.weight(1f, fill = false), style = Kit.type.secondary.copy(color = colors.inkMuted),
          maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        row.threadId?.let { id -> ThreadLink(row.number, shown, linkState) { actions.thread(id) } }
      }
      BasicText(pullStateWord(row.tone), style = Kit.type.secondary.copy(color = tone), maxLines = 1, softWrap = false)
    }
  }
}

/** A separate Tab destination. Enter on this link must never propagate to the list. */
@Composable
private fun ThreadLink(number: Int, shown: RowShown, state: RowShownState, open: () -> Unit) {
  val requester = shown.actionsFocus
  val report = shown.actionsShown
  DisposableEffect(requester, report) {
    report?.invoke(requester != null)
    onDispose { report?.invoke(false) }
  }
  val focus = if (requester == null) Modifier else Modifier.focusRequester(requester)
  BasicText(
    "thread",
    focus.onFocusChanged { shown.actionsFocused?.invoke(it.hasFocus) }
      .kitFocusRing(state.partShown().ring, RoundedCornerShape(KitRadius.dp.control), FOCUS_OFFSET_BUTTON)
      .kitPress(state, "Open thread for pull request #$number", Role.Button, true, open),
    style = Kit.type.secondary.copy(color = Kit.colors.link), maxLines = 1,
  )
}
