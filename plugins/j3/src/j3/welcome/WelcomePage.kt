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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.impl.EditorEmptyStateComponentProvider
import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.fileEditor.impl.buildEditorEmptyStateComponentOnUiThread
import com.intellij.openapi.project.Project
import j3.agents.AgentDefinitions
import j3.sessions.ThreadSessions
import j3.agents.versionWord
import j3.settings.AgentDot
import j3.settings.AgentStatesService
import j3.settings.J3SettingsService
import j3.settings.SettingsPage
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
import j3.ui.kit.KitToggle
import j3.ui.details.LinkText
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
  /** The maker's page: how to install or to update. */
  val page: (agentId: String) -> Unit = {},
  val update: (j3.settings.UpdateOffer) -> Unit = {},
  val lookAgain: () -> Unit = {},
  /** Opens the settings where the program of an agent is located. */
  val locate: () -> Unit = {},
  /** The switch of an agent in the pickers. */
  val flip: (agentId: String) -> Unit = {},
  /** Opens the maker's page of the plans. */
  val plans: (page: String) -> Unit = {},
)

/** Keep the name and state together. Actions wrap below them in a narrow editor. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WelcomeRow(shown: WelcomeInstalled, buttons: @Composable () -> Unit) {
  val colors = Kit.colors
  val row = shown.row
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
        AgentBadge(row.id, row.name)
        Text(row.name, style = Kit.type.bodyStrong, color = colors.ink)
      }
      buttons()
    }
    // A program that is too old needs an act of the user: its line has the colour of its dot.
    Text(row.line, style = Kit.type.body, color = if (shown.switch?.tip != null) colors.warning else colors.inkMuted)
    row.note?.let { Text(it, style = Kit.type.secondary, color = colors.inkMuted) }
  }
}

/** The agents that are not there, in one frame: who makes each, which account it needs, and the way to it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OtherAgents(others: List<WelcomeOther>, actions: WelcomeActions) {
  val shape = RoundedCornerShape(KitRadius.dp.card)
  Column(Modifier.fillMaxWidth().clip(shape).border(KitSpace.stroke, Kit.colors.border, shape)) {
    others.forEachIndexed { index, other ->
      if (index > 0) Box(Modifier.fillMaxWidth().height(KitSpace.stroke).background(Kit.colors.border))
      Row(Modifier.fillMaxWidth().padding(horizontal = S.s3, vertical = S.s1_5), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
          AgentBadge(other.id, other.name)
          Column {
            Text(other.name, style = Kit.type.bodyStrong, color = Kit.colors.ink)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s1_5)) {
              if (other.line.isNotEmpty()) Text(other.line, style = Kit.type.secondary, color = Kit.colors.inkMuted)
              other.plans?.let { page -> LinkText(versionWord("welcome.plans"), small = true, said = versionWord("welcome.plans") + " " + other.name) { actions.plans(page) } }
            }
          }
        }
        if (other.installs) KitButton(versionWord("install.button"), { actions.install(other.id) }, said = versionWord("install.button") + " " + other.name)
        else KitButton(WelcomeAction.INSTALL.label, { actions.page(other.id) }, said = WelcomeAction.INSTALL.label + " " + other.name)
      }
    }
  }
}

/** The heading of a group, with what stands at its right. */
@Composable
private fun GroupHead(words: String, right: @Composable () -> Unit = {}) {
  Row(Modifier.fillMaxWidth().padding(top = S.s2), verticalAlignment = Alignment.CenterVertically) {
    Text(words, Modifier.weight(1f).semantics { heading() }, style = Kit.type.secondary, color = Kit.colors.inkMuted)
    right()
  }
}

private const val CARD_WIDTH = 560

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WelcomeCard(agents: WelcomeAgents, signInNote: String?, actions: WelcomeActions) {
  val colors = Kit.colors
  Column(Modifier.widthIn(max = CARD_WIDTH.dp).padding(S.s4), verticalArrangement = Arrangement.spacedBy(S.s3)) {
    Column(
      Modifier.background(colors.surfaceIsland, RoundedCornerShape(KitRadius.dp.panel)).padding(S.s4),
      verticalArrangement = Arrangement.spacedBy(S.s2),
    ) {
      Text(WELCOME_TITLE, style = Kit.type.title, color = colors.ink)
      Text(if (agents.none) versionWord("welcome.useful") else WELCOME_TEXT, color = colors.inkMuted, style = Kit.type.body)
      GroupHead(versionWord(if (agents.looking) "group.looking" else if (agents.none) "group.none" else "group.installed")) {
        if (!agents.looking) LinkText(versionWord("welcome.lookAgain"), small = true, onClick = actions.lookAgain)
      }
      if (agents.none) Text(
        buildAnnotatedString {
          append(versionWord("welcome.needsOne") + " ")
          withStyle(SpanStyle(fontWeight = Kit.type.bodyStrong.fontWeight)) { append(versionWord("welcome.pickOne")) }
          append(" " + versionWord("welcome.addOthers"))
        }, style = Kit.type.body, color = colors.ink,
      )
      for (shown in agents.installed) key(shown.row.id) {
        WelcomeRow(shown) {
          RowOrStack(gap = S.s2) {
            if (shown.used) Text(versionWord("welcome.used"), color = colors.inkMuted, style = Kit.type.body)
            for (action in shown.offers) {
              when (action) {
                WelcomeAction.USE -> if (!shown.used) KitButton(action.label, { actions.use(shown.row.id) })
                WelcomeAction.INSTALL, WelcomeAction.UPDATE -> KitButton(action.label, { actions.page(shown.row.id) })
                WelcomeAction.RUN_UPDATE -> KitButton(action.label, { shown.update?.let(actions.update) })
                WelcomeAction.SIGN_IN -> KitButton(action.label, { actions.signIn(shown.row.id) })
              }
            }
            if (shown.switch != null) KitToggle(shown.switch.on, { actions.flip(shown.row.id) }, j3.agents.SHOW_IN_PICKERS + " " + shown.row.name, enabled = shown.switch.enabled, whyOff = shown.switch.tip)
          }
        }
      }
      if (agents.more > 0) Text(versionWord("group.more", "${agents.more}"), color = colors.inkMuted, style = Kit.type.secondary)
      if (agents.others.isNotEmpty()) {
        if (!agents.none) GroupHead(versionWord("group.others"))
        OtherAgents(agents.others, actions)
      }
      if (!agents.looking) FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s1)) {
        Text(versionWord("welcome.locateBefore"), color = colors.inkMuted, style = Kit.type.secondary)
        LinkText(versionWord("welcome.locate"), small = true, onClick = actions.locate)
        Text(versionWord("welcome.addBefore"), color = colors.inkMuted, style = Kit.type.secondary)
        LinkText(versionWord("welcome.add"), small = true, onClick = actions.addAgent)
      }
      signInNote?.let { Text(it, color = colors.inkMuted, style = Kit.type.body) }
      RowOrStack(Modifier.padding(top = S.s1), gap = S.s2) {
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
      val names = agentsRevision.let { welcomeAgents(AgentDefinitions.all().map { it.id to it.name }) }
      val shownAgents = welcomeGroups(names, ready, values.hiddenAgents.toSet(), values.defaults.agentId) { j3.agents.canInstallHere(it) }
      fun nameOf(id: String) = AgentDefinitions.byId(id)?.name ?: id
      Box(Modifier.verticalScroll(rememberScrollState())) {
        WelcomeCard(
          shownAgents, signInNote,
          WelcomeActions(
            use = { id -> settings.change { it.copy(defaults = j3.settings.withAgent(it.defaults, id, AgentDefinitions.byId(id)?.modes)) } },
            signIn = { id -> signInOf(id)?.let { signInNote = it.note; j3.settings.SignInTerminal.open(project, null, id, nameOf(id)) } },
            addAgent = { showJ3Settings(project, SettingsPage.AGENTS) },
            install = { id -> j3.settings.openInstall(project, null, id) },
            page = { id -> j3.settings.installPage(id)?.let { com.intellij.ide.BrowserUtil.browse(it) } },
            update = { offer -> j3.settings.AgentUpdatesService.getInstance().press(project, null, offer) },
            lookAgain = { states.refresh(anew = true) },
            locate = { showJ3Settings(project, SettingsPage.AGENTS, j3.settings.AGENTS_TO_INSTALL) },
            flip = { id -> settings.change { it.copy(hiddenAgents = j3.settings.flipped(it.hiddenAgents, id)) } },
            plans = { com.intellij.ide.BrowserUtil.browse(it) },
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
