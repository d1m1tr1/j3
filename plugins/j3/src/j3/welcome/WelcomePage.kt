package j3.welcome

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.OutlinedButton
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

/** One agent of the welcome page, for its narrow column: a dot for its state, its name and its buttons on one line, and what is known of it under them. */
@Composable
private fun WelcomeRow(row: WelcomeAgentRow, buttons: @Composable () -> Unit) {
  val colors = JewelTheme.globalColors
  val dot = when (row.dot) {
    AgentDot.READY -> j3.ui.statusColor(j3.ui.ThreadStatus.WORKING)
    AgentDot.ATTENTION -> j3.ui.statusColor(j3.ui.ThreadStatus.APPROVAL)
    AgentDot.OFF -> colors.text.info
  }
  Column(
    Modifier.fillMaxWidth().border(1.dp, colors.borders.normal, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 8.dp),
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
      Box(Modifier.size(8.dp).background(dot, androidx.compose.foundation.shape.CircleShape).semantics { contentDescription = row.dot.meaning })
      // j3's own letter mark of the agent, as Settings › Agents draws it: no vendor's logo.
      if (row.id != "custom") {
        val mark = j3.settings.agentMark(row.id, row.name)
        Box(Modifier.size(18.dp).background(androidx.compose.ui.graphics.Color(0xFF000000 or mark.back), RoundedCornerShape(4.dp)), contentAlignment = Alignment.Center) {
          Text(mark.letter, color = androidx.compose.ui.graphics.Color(0xFF000000 or mark.fore), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
      }
      Text(row.name, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
      buttons()
    }
    Text(row.line, color = colors.text.info)
    row.note?.let { Text(it, color = colors.text.info) }
  }
}

@Composable
internal fun WelcomeCard(rows: List<Pair<WelcomeAgentRow, List<WelcomeAction>>>, usedAgent: String?, signInNote: String?, actions: WelcomeActions) {
  val colors = JewelTheme.globalColors
  Column(Modifier.widthIn(max = 560.dp).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Column(
      Modifier.background(colors.borders.normal.copy(alpha = 0.18f), RoundedCornerShape(10.dp)).border(1.dp, colors.borders.normal, RoundedCornerShape(10.dp)).padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Text(WELCOME_TITLE, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
      Text(WELCOME_TEXT, color = colors.text.info)
      for ((row, offered) in rows) {
        WelcomeRow(row) {
          Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            for (action in offered) {
              when {
                action == WelcomeAction.USE && usedAgent == row.id -> Text("New threads use it", color = colors.text.info)
                action == WelcomeAction.USE -> OutlinedButton(onClick = { actions.use(row.id) }) { Text(action.label) }
                action == WelcomeAction.INSTALL -> OutlinedButton(onClick = { actions.install(row.id) }) { Text(action.label) }
                else -> OutlinedButton(onClick = { actions.signIn(row.id) }) { Text(action.label) }
              }
            }
          }
        }
      }
      WelcomeRow(WelcomeAgentRow("custom", "Custom agent", AgentDot.OFF, CUSTOM_AGENT_LINE)) { OutlinedButton(onClick = actions.addAgent) { Text("Add…") } }
      signInNote?.let { Text(it, color = colors.text.info) }
      j3.ui.StartButtons("Add a project", actions.addProject, actions.startWithoutProject)
    }
    Text(WELCOME_FOOT, color = colors.text.info)
  }
}

/** The middle of the j3 window while no thread is open: the welcome page on a first run, else one quiet line. */
@Composable
private fun EmptyArea(project: Project) {
  val settings = J3SettingsService.getInstance()
  val welcome = WelcomeService.getInstance()
  val sessions = ThreadSessions.getInstance()
  val states = AgentStatesService.getInstance().states
  val values by settings.values.collectAsState()
  val forced by welcome.forced.collectAsState()
  val loaded by welcome.loaded.collectAsState()
  val revision by sessions.store.revision.collectAsState()
  val agentsRevision by AgentDefinitions.revision.collectAsState()
  val checks by states.checks.collectAsState()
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
  Box(Modifier.fillMaxSize().background(JewelTheme.globalColors.panelBackground), contentAlignment = Alignment.Center) {
    if (!shown) Text(NO_THREAD_OPEN, color = JewelTheme.globalColors.text.info)
    else {
      val controller = project.service<ThreadsController>()
      val rows = agentsRevision.let { welcomeAgents(AgentDefinitions.all().map { it.id to it.name }) }.map { (id, name) -> welcomeAgentRow(id, name, checks[id]) to welcomeActions(id, checks[id]) }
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
