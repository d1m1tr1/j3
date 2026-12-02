package j3.ui.windows

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import j3.pulls.GhProblem
import j3.pulls.PullRow
import j3.pulls.PullTone
import j3.pulls.PullsService
import j3.pulls.PullsView
import j3.pulls.pullsEmpty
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
      fun ask() = pulls.show(folder, { branchThreads(folder) }, branch)
      // Asked while shown only: a hidden window asks gh nothing, and a read it asked for before does not start.
      LaunchedEffect(visible) { pulls.visible = visible }
      LaunchedEffect(visible, folder, mine, branch) { if (visible) ask() }
      PullsPanel(shown, mine, folder != null, actions = PullsActions(
        pick = { pulls.mine.value = it },
        refresh = { ask() },
        open = { row -> openPage(row.url) },
        thread = { id -> j3.ui.ThreadLinks.open(id) },
        compare = { url -> openPage(url) },
        // A dev run signs in only with its stand-in: with none, the user's own gh is not started.
        signIn = { folder?.let { if (pulls.devGh != null || !pulls.inDevHome) signIn(project, it, pulls.devGh) } },
      ))
    }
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
  val pick: (mine: Boolean) -> Unit = {},
  val refresh: () -> Unit = {},
  val open: (PullRow) -> Unit = {},
  val thread: (threadId: String) -> Unit = {},
  val compare: (url: String) -> Unit = {},
  val signIn: () -> Unit = {},
)

private val SMALL = 12.sp
private val BODY = 13.sp
private val EDGE = Shade(0xB4B8C4, 0x4E5157)

/** The window's content (board `Pulls`, 1 to 3): the head with `Open` / `Mine` and Refresh, then the rows, or one sentence. */
@Composable
internal fun PullsPanel(view: PullsView, mine: Boolean, hasProject: Boolean, actions: PullsActions = PullsActions(), nowMs: () -> Long = System::currentTimeMillis) {
  val dim = JewelTheme.globalColors.text.info
  val line = themeColor(ThemeKeys.LINE, J3Palette.line)
  // The age under the head moves with the clock.
  val now by produceState(nowMs()) { while (true) { delay(30_000); value = nowMs() } }
  Column(Modifier.fillMaxSize()) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      // The window's own head says "Pull requests"; the choice and Refresh stand at the right, as on the board.
      Box(Modifier.weight(1f))
      Segments(listOf("Open", "Mine"), if (mine) 1 else 0) { actions.pick(it == 1) }
      Text("⟳", color = dim, fontSize = 15.sp, modifier = Modifier.semantics { contentDescription = "Refresh"; role = Role.Button }.clickable { actions.refresh() }.padding(horizontal = 2.dp))
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(line))
    when {
      !hasProject -> Message(j3.pulls.PULLS_NO_PROJECT)
      view is PullsView.Waiting -> Message("Reading the pull requests…")
      view is PullsView.Failed -> Message(view.sentence) {
        if (view.problem == GhProblem.NotInstalled && view.compare != null) Link("Open the compare page") { actions.compare(view.compare) }
        if (view.problem == GhProblem.NotSignedIn) EdgeButton("Sign in in terminal", actions.signIn)
      }
      view is PullsView.Shown && view.rows.isEmpty() -> Message(pullsEmpty(view.slug, view.mine))
      view is PullsView.Shown -> {
        Text(pullsHeader(view.slug, view.readAt, now), color = dim, fontSize = SMALL, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(shadeColor(J3Palette.hover)))
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
          items(view.rows, key = { it.number }) { row -> PullRowView(row, actions) }
        }
      }
    }
  }
}

@Composable
private fun Message(text: String, actions: @Composable () -> Unit = {}) {
  Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(text, color = JewelTheme.globalColors.text.info, fontSize = BODY)
    actions()
  }
}

@Composable
private fun Link(text: String, onClick: () -> Unit) {
  Text(text, color = shadeColor(J3Palette.blue), fontSize = BODY, maxLines = 1, modifier = Modifier.semantics { role = Role.Button }.clickable(onClick = onClick))
}

@Composable
private fun PullRowView(row: PullRow, actions: PullsActions) {
  val dim = JewelTheme.globalColors.text.info
  Column(Modifier.fillMaxWidth()) {
    Row(
      Modifier.fillMaxWidth().semantics { role = Role.Button; contentDescription = "Pull request #${row.number}" }.clickable { actions.open(row) }.padding(horizontal = 12.dp, vertical = 6.dp),
      horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top,
    ) {
      Text("#${row.number}", fontFamily = FontFamily.Monospace, fontSize = SMALL, modifier = Modifier.width(34.dp).padding(top = 1.dp), maxLines = 1)
      Chip(row.chip, row.tone)
      Column(Modifier.weight(1f)) {
        Text(row.title, fontSize = BODY, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically) {
          Text(row.line, color = dim, fontSize = SMALL, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
          row.threadId?.let { id ->
            Text(" · ", color = dim, fontSize = SMALL)
            Text("thread", color = shadeColor(J3Palette.blue), fontSize = SMALL, modifier = Modifier.semantics { role = Role.Button }.clickable { actions.thread(id) })
          }
        }
      }
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(shadeColor(J3Palette.hover)))
  }
}

/** The state of a pull request as a small pill: draft dim, open green, merged purple, closed red. */
@Composable
internal fun Chip(text: String, tone: PullTone) {
  val ink = when (tone) {
    PullTone.DRAFT -> JewelTheme.globalColors.text.info
    PullTone.OPEN -> shadeColor(J3Palette.green)
    PullTone.MERGED -> shadeColor(PURPLE)
    PullTone.CLOSED -> shadeColor(J3Palette.red)
  }
  Text(
    text, color = ink, fontSize = 11.sp, maxLines = 1,
    modifier = Modifier.border(1.dp, shadeColor(EDGE), RoundedCornerShape(8.dp)).padding(horizontal = 6.dp),
  )
}

private val PURPLE = Shade(0x7A44C9, 0xA571E6)

@Composable
private fun EdgeButton(text: String, onClick: () -> Unit) {
  val shape = RoundedCornerShape(6.dp)
  Text(
    text, fontSize = BODY, maxLines = 1,
    modifier = Modifier.border(1.dp, shadeColor(EDGE), shape).semantics { role = Role.Button }.clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 2.dp),
  )
}

@Composable
private fun Segments(choices: List<String>, on: Int, pick: (Int) -> Unit) {
  val shape = RoundedCornerShape(6.dp)
  val edge = shadeColor(EDGE)
  Row(Modifier.border(1.dp, edge, shape).clip(shape), verticalAlignment = Alignment.CenterVertically) {
    for ((at, choice) in choices.withIndex()) {
      if (at > 0) Box(Modifier.size(width = 1.dp, height = 22.dp).background(edge))
      Text(
        choice, fontSize = BODY, maxLines = 1,
        modifier = Modifier.background(if (at == on) shadeColor(J3Palette.selection) else Color.Transparent)
          .semantics { role = Role.RadioButton; stateDescription = if (at == on) "selected" else "not selected" }
          .clickable { if (at != on) pick(at) }.padding(horizontal = 10.dp, vertical = 2.dp),
      )
    }
  }
}
