package j3.ui.windows

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.ex.CustomComponentAction
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbAwareToggleAction
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.swing.JComponent
import j3.pulls.PullsMessage
import j3.pulls.pullLine
import j3.pulls.pullRowSaid
import j3.pulls.pullStateShade
import j3.pulls.pullStateWord
import j3.pulls.pullsChoiceLabel
import j3.pulls.pullsMessage
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import j3.pulls.GhProblem
import j3.pulls.PullRow
import j3.pulls.PullsService
import j3.pulls.PullsView
import j3.pulls.pullsHeader
import j3.ui.J3Palette
import j3.ui.Shade
import j3.ui.ThemeKeys
import j3.ui.addJ3ComposeTab
import j3.ui.shadeColor
import j3.ui.themeColor
import j3.workspace.J3Workspace
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text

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
    fun ask() = place().let { (folder, branch) -> pulls.show(folder, { branchThreads(folder) }, branch) }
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
      LaunchedEffect(visible, folder, mine, branch) { if (visible) ask() }
      PullsPanel(shown, folder != null, actions = PullsActions(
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
 * The choice `Open` / `Mine` beside the title of the window: a quiet select of the header, with text and a chevron.
 * [mine] says the choice now and [pick] changes it.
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
  return j3.sessions.ThreadSessions.getInstance().store.list().filter { it.projectPath.trimEnd('/') == place && it.archivedAt == null }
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
)

private val SMALL = 12.sp
private val BODY = 13.sp
private val TITLE = 14.sp
private val EDGE = Shade(0xB4B8C4, 0x4E5157)

/** The window's content (board `Pulls`, 4): the line of the repository and the rows, or one message in the middle. The choice and Refresh are in the title row. */
@Composable
internal fun PullsPanel(view: PullsView, hasProject: Boolean, actions: PullsActions = PullsActions(), nowMs: () -> Long = System::currentTimeMillis) {
  val dim = JewelTheme.globalColors.text.info
  // The age under the head moves with the clock.
  val now by produceState(nowMs()) { while (true) { delay(30_000); value = nowMs() } }
  val message = pullsMessage(view, hasProject)
  Column(Modifier.fillMaxSize()) {
    when {
      message != null -> Message(message, view, actions)
      view is PullsView.Shown -> {
        Text(pullsHeader(view.slug, view.readAt, now), color = dim, fontSize = SMALL, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp))
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
          items(view.rows, key = { it.number }) { row -> PullRowView(row, actions) }
        }
      }
    }
  }
}

/** A message in the middle of the window: a pull request glyph, a heading, the sentence, and what a failure offers. */
@Composable
private fun Message(message: PullsMessage, view: PullsView, actions: PullsActions) {
  val dim = JewelTheme.globalColors.text.info
  Column(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
    Canvas(Modifier.size(28.dp)) { pullGlyph(dim) }
    message.heading?.let { Text(it, fontSize = TITLE, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center) }
    message.sentence?.let { Text(it, color = dim, fontSize = BODY, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 220.dp)) }
    if (view is PullsView.Failed) {
      if (view.problem == GhProblem.NotInstalled && view.compare != null) Link("Open the compare page") { actions.compare(view.compare) }
      if (view.problem == GhProblem.NotSignedIn) EdgeButton("Sign in in terminal", actions.signIn)
    }
  }
}

/** The mark of a pull request: two dots on a line, and a dot with an arrow that bends to it. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.pullGlyph(ink: Color) {
  val w = size.width
  val stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = w * 1.7f / 24f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
  for ((x, y) in listOf(6f to 5f, 6f to 19f, 18f to 19f)) drawCircle(ink, radius = w * 2.2f / 24f, center = Offset(w * x / 24f, w * y / 24f), style = stroke)
  drawLine(ink, Offset(w * 6f / 24f, w * 7.2f / 24f), Offset(w * 6f / 24f, w * 16.8f / 24f), strokeWidth = stroke.width, cap = stroke.cap)
  val bend = androidx.compose.ui.graphics.Path().apply { moveTo(w * 18f / 24f, w * 16.8f / 24f); lineTo(w * 18f / 24f, w * 9f / 24f); cubicTo(w * 18f / 24f, w * 6f / 24f, w * 16f / 24f, w * 5f / 24f, w * 13f / 24f, w * 5f / 24f) }
  drawPath(bend, ink, style = stroke)
  drawPath(androidx.compose.ui.graphics.Path().apply { moveTo(w * 15f / 24f, w * 2.6f / 24f); lineTo(w * 12.4f / 24f, w * 5f / 24f); lineTo(w * 15f / 24f, w * 7.4f / 24f) }, ink, style = stroke)
}

@Composable
private fun Link(text: String, onClick: () -> Unit) {
  Text(text, color = shadeColor(J3Palette.blue), fontSize = BODY, maxLines = 1, modifier = Modifier.semantics { role = Role.Button }.clickable(onClick = onClick))
}

/** One row, in the shape of a thread row: the title, then the line `#45 · j3/paste-fix → main · 2h · thread` and the state word at its right. */
@Composable
private fun PullRowView(row: PullRow, actions: PullsActions) {
  val dim = JewelTheme.globalColors.text.info
  val source = remember { MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  val shape = RoundedCornerShape(9.dp)
  Column(
    Modifier.fillMaxWidth().background(if (hovered) shadeColor(J3Palette.hover) else Color.Transparent, shape).hoverable(source)
      .semantics { role = Role.Button; contentDescription = pullRowSaid(row) }.clickable { actions.open(row) }.padding(horizontal = 10.dp, vertical = 8.dp),
    verticalArrangement = Arrangement.spacedBy(2.dp),
  ) {
    Text(row.title, fontSize = TITLE, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
      Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
        Text(pullLine(row), color = dim, fontSize = SMALL, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        row.threadId?.let { id ->
          Text(" \u00b7 ", color = dim, fontSize = SMALL)
          Text("thread", color = shadeColor(J3Palette.blue), fontSize = SMALL, maxLines = 1, modifier = Modifier.semantics { role = Role.Button }.clickable { actions.thread(id) })
        }
      }
      Text(pullStateWord(row.tone), color = shadeColor(pullStateShade(row.tone)), fontSize = SMALL, maxLines = 1, softWrap = false)
    }
  }
}

@Composable
private fun EdgeButton(text: String, onClick: () -> Unit) {
  val shape = RoundedCornerShape(6.dp)
  Text(
    text, fontSize = BODY, maxLines = 1,
    modifier = Modifier.border(1.dp, shadeColor(EDGE), shape).semantics { role = Role.Button }.clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 2.dp),
  )
}
