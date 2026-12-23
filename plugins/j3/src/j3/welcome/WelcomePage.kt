package j3.welcome

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.impl.EditorEmptyStateComponentProvider
import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.fileEditor.impl.buildEditorEmptyStateComponentOnUiThread
import com.intellij.openapi.project.Project
import j3.agents.AgentDefinitions
import j3.sessions.ThreadSessions
import j3.settings.WelcomeAgentRow
import j3.settings.AgentDot
import j3.settings.AgentStatesService
import j3.settings.J3SettingsService
import j3.settings.SettingsPage
import j3.settings.welcomeAgentRow
import j3.settings.showJ3Settings
import j3.ui.ThreadsController
import j3.workspace.J3Workspace
import j3.ui.RowOrStack
import j3.ui.kit.AgentBadge
import j3.ui.kit.ButtonKind
import j3.ui.kit.DotState
import j3.ui.kit.StatusDot
import j3.ui.kit.Kit
import j3.ui.kit.KitButton
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.jewel.ui.component.Text
import javax.swing.JComponent

/** What the app knows about showing the welcome page beyond the settings. */
@Service(Service.Level.APP)
class WelcomeService {
  /** The user asked for the page from the settings. It then shows until it is left. */
  val forced = MutableStateFlow(false)

  /** The settings file was read: before that the page does not show by itself. */
  val loaded = MutableStateFlow(false)

  companion object {
    fun getInstance(): WelcomeService = service()
  }
}

/** What the welcome page can do. */
internal class WelcomeActions(
  val use: (agentId: String) -> Unit, val signIn: (agentId: String) -> Unit, val addAgent: () -> Unit,
  val install: (agentId: String) -> Unit,
  val addProject: () -> Unit, val startWithoutProject: () -> Unit,
)

/** Keep the name and state together. Actions wrap below them in a narrow editor. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WelcomeRow(row: WelcomeAgentRow, buttons: @Composable () -> Unit) {
  val colors = Kit.colors
  val dot = when (row.dot) {
    AgentDot.READY -> DotState.Working
    AgentDot.ATTENTION -> DotState.Waiting
    AgentDot.OFF -> DotState.Idle
  }
  Column(
    Modifier.fillMaxWidth().border(KitSpace.stroke, colors.border, RoundedCornerShape(KitRadius.dp.card))
      .padding(horizontal = S.s3, vertical = S.s2),
    verticalArrangement = Arrangement.spacedBy(S.s1),
  ) {
    FlowRow(
      Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalArrangement = Arrangement.spacedBy(S.s2),
    ) {
      Row(Modifier.align(Alignment.CenterVertically).padding(end = S.s2), horizontalArrangement = Arrangement.spacedBy(S.s2),
          verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.semantics { contentDescription = row.dot.meaning }) { StatusDot(dot) }
        if (row.id != "custom") AgentBadge(row.id, row.name)
        Text(row.name, style = Kit.type.bodyStrong, color = colors.ink)
      }
      buttons()
    }
    Text(row.line, style = Kit.type.body, color = colors.inkMuted)
    row.note?.let { Text(it, style = Kit.type.secondary, color = colors.inkMuted) }
  }
}

private const val CARD_WIDTH = 560

@Composable
internal fun WelcomeCard(rows: List<Pair<WelcomeAgentRow, List<WelcomeAction>>>, usedAgent: String?, signInNote: String?, actions: WelcomeActions) {
  val colors = Kit.colors
  Column(Modifier.widthIn(max = CARD_WIDTH.dp).padding(S.s4), verticalArrangement = Arrangement.spacedBy(S.s3)) {
    Column(
      Modifier.background(colors.surfaceIsland, RoundedCornerShape(KitRadius.dp.panel)).padding(S.s4),
      verticalArrangement = Arrangement.spacedBy(S.s2),
    ) {
      Text(WELCOME_TITLE, style = Kit.type.title, color = colors.ink)
      Text(WELCOME_TEXT, color = colors.inkMuted, style = Kit.type.body)
      for ((row, offered) in rows) {
        WelcomeRow(row) {
          RowOrStack(gap = S.s1_5, centred = false) {
            for (action in offered) {
              when {
                action == WelcomeAction.USE && usedAgent == row.id -> Text("New threads use it", color = colors.inkMuted, style = Kit.type.body)
                action == WelcomeAction.USE -> KitButton(action.label, { actions.use(row.id) })
                action == WelcomeAction.INSTALL || action == WelcomeAction.UPDATE -> KitButton(action.label, { actions.install(row.id) })
                else -> KitButton(action.label, { actions.signIn(row.id) })
              }
            }
          }
        }
      }
      WelcomeRow(WelcomeAgentRow("custom", "Custom agent", AgentDot.OFF, CUSTOM_AGENT_LINE)) { KitButton("Add…", actions.addAgent) }
      signInNote?.let { Text(it, color = colors.inkMuted, style = Kit.type.body) }
      RowOrStack(gap = S.s2) {
        KitButton("Add a project", actions.addProject, kind = ButtonKind.Primary)
        KitButton("Start without a project", actions.startWithoutProject)
      }
    }
    Text(WELCOME_FOOT, color = colors.inkMuted, style = Kit.type.body)
  }
}

/** The middle of the j3 window while no thread is open: the welcome page on a first run, else one quiet line. */
@Composable
private fun EmptyArea(project: Project) {
  val settings = J3SettingsService.getInstance()
  val welcome = WelcomeService.getInstance()
  val sessions = ThreadSessions.getInstance()
  val states = AgentStatesService.getInstance().states
  val book = AgentStatesService.getInstance().book
  val values by settings.values.collectAsState()
  val forced by welcome.forced.collectAsState()
  val loaded by welcome.loaded.collectAsState()
  val revision by sessions.store.revision.collectAsState()
  val agentsRevision by AgentDefinitions.revision.collectAsState()
  val ready by book.all.collectAsState()
  val removedFolders by j3.workspaces.WorkspacesService.getInstance().removed.collectAsState()
  val threads = remember(revision, removedFolders) { j3.projects.visibleThreads(sessions.store.list(), removedFolders).size }
  var signInNote by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(Unit) {
    settings.loadedValues()
    welcome.loaded.value = true
  }
  val shown = welcomeShown(loaded, values.welcomed, threads, forced)
  // Looked at when the page shows: nothing of an agent is started in its agent mode. Never on a timer.
  LaunchedEffect(shown) { if (shown) states.refresh() }
  // "Shown once": a j3 that has a thread has been used.
  LaunchedEffect(loaded, threads) { if (loaded && threads > 0 && !values.welcomed) settings.change { it.copy(welcomed = true) } }
  fun leave() {
    welcome.forced.value = false
    settings.change { it.copy(welcomed = true) }
  }
  Box(Modifier.fillMaxSize().background(Kit.colors.surfaceFrame), contentAlignment = Alignment.Center) {
    if (!shown) Text(NO_THREAD_OPEN, color = Kit.colors.inkMuted, style = Kit.type.body)
    else {
      val controller = project.service<ThreadsController>()
      val rows = agentsRevision.let { welcomeAgents(AgentDefinitions.all().map { it.id to it.name }) }.map { (id, name) -> welcomeAgentRow(id, name, ready[id]) to welcomeActions(id, ready[id]) }
      Box(Modifier.verticalScroll(rememberScrollState())) {
        WelcomeCard(
          rows, values.defaults.agentId, signInNote,
          WelcomeActions(
            use = { id -> settings.change { it.copy(defaults = j3.settings.withAgent(it.defaults, id, AgentDefinitions.byId(id)?.modes)) } },
            signIn = { id -> signInOf(id)?.let { signInNote = it.note; j3.settings.SignInTerminal.open(project, null, id, AgentDefinitions.byId(id)?.name ?: id) } },
            addAgent = { showJ3Settings(project, SettingsPage.AGENTS) },
            install = { id -> j3.settings.installPage(id)?.let { com.intellij.ide.BrowserUtil.browse(it) } },
            addProject = { leave(); controller.addProject() },
            startWithoutProject = { leave(); controller.actions.startWithoutProject() },
          ),
        )
      }
    }
  }
}

/** Puts [EmptyArea] where the j3 window has no thread open. Any other project keeps the platform's empty area. */
internal class J3EmptyStateProvider : EditorEmptyStateComponentProvider {
  override fun isAvailable(splitters: EditorsSplitters): Boolean = J3Workspace.isWorkspace(splitters.manager.project)

  override fun isFullContent(splitters: EditorsSplitters): Boolean = isAvailable(splitters)

  override suspend fun createComponent(splitters: EditorsSplitters): JComponent? {
    if (!isAvailable(splitters)) return null
    val project = splitters.manager.project
    return buildEditorEmptyStateComponentOnUiThread {
      org.jetbrains.jewel.foundation.enableNewSwingCompositing()
      j3.ui.j3ComposePanel { EmptyArea(project) }
    }
  }

  // The area is taken away when a thread opens: a page that was asked for from the settings was left by then.
  override fun disposeComponent(component: JComponent) {
    WelcomeService.getInstance().forced.value = false
  }
}
