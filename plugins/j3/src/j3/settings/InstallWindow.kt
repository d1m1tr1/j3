package j3.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import j3.agents.AgentDefinitions
import j3.agents.MAKER_COMMANDS
import j3.agents.MakerCommand
import j3.agents.MakerWay
import j3.agents.NotOffered
import j3.agents.OutcomeTone
import j3.agents.ProgramFound
import j3.agents.Readiness
import j3.agents.minimumOf
import j3.agents.versionWord
import j3.ui.chat.CopyButton
import j3.ui.details.LinkText
import j3.ui.kit.ButtonKind
import j3.ui.kit.Kit
import j3.ui.kit.KitButton
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.KitSwing
import j3.ui.kit.KitTooltip
import j3.ui.kit.Segmented
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import javax.swing.Action
import javax.swing.JComponent
import javax.swing.JPanel

/*
 * The window Install (board V13 and V14): the maker's own command before anything runs, then its terminal, then what came
 * of it. Its state is [InstallModel]'s and its words are [installEnd]'s.
 */

/** What the window can do. */
internal class InstallWindowActions(
  val pick: (Int) -> Unit, val run: () -> Unit, val look: () -> Unit, val close: () -> Unit, val act: (InstallAction, UpdateOffer?) -> Unit, val browse: (String) -> Unit,
)

/** The width of the window, and of its names of facts (board `.win`, `.fx`). */
internal const val INSTALL_WIDTH = 600
private const val FACT_NAMES = 96

@Composable
private fun InstallFact(name: String, value: @Composable () -> Unit) {
  Row(horizontalArrangement = Arrangement.spacedBy(S.s3)) {
    BasicText(name, Modifier.width(FACT_NAMES.dp).alignByBaseline(), style = Kit.type.secondary.copy(color = Kit.colors.inkMuted))
    Box(Modifier.weight(1f).alignByBaseline()) { value() }
  }
}

@Composable
private fun Said(text: String, muted: Boolean = false) = BasicText(text, style = Kit.type.body.copy(color = if (muted) Kit.colors.inkMuted else Kit.colors.ink))

@Composable
private fun Note(text: String, modifier: Modifier = Modifier) = BasicText(text, modifier, style = Kit.type.secondary.copy(color = Kit.colors.inkMuted))

/** An address as the window names it: without `https://` and a slash at its end. */
private fun shownPage(page: String): String = page.removePrefix("https://").trimEnd('/')

@Composable
private fun ChooseFacts(name: String, shown: InstallShown.Choose, actions: InstallWindowActions) {
  val command = shown.command
  Column(verticalArrangement = Arrangement.spacedBy(S.s0_5)) {
    val ways = shown.ways.offered.map { it.way.label }
    InstallFact(versionWord("install.way")) {
      // One way is nothing to choose.
      if (ways.size == 1) Said(ways.single()) else Segmented(ways, shown.at, actions.pick, enabled = !shown.pressed)
    }
    InstallFact(versionWord("install.command")) {
      Row(
        Modifier.fillMaxWidth().background(Kit.colors.surfaceFrame, RoundedCornerShape(KitRadius.dp.control)).padding(horizontal = S.s2, vertical = S.s1),
        horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically,
      ) {
        BasicText(command.command, Modifier.weight(1f), style = Kit.type.code.copy(color = Kit.colors.ink))
        CopyButton({ command.command }, label = versionWord("install.copy"), iconOnly = true, size = S.s6)
      }
    }
    InstallFact(versionWord("install.from")) {
      FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s1)) {
        LinkText(shownPage(command.page)) { actions.browse(command.page) }
        Note(versionWord("install.readOn", command.readOn), Modifier.align(Alignment.CenterVertically))
      }
    }
    InstallFact(versionWord("install.whatItDoes")) { Said(whatItDoes(command)) }
    if (shown.ways.left.isNotEmpty()) InstallFact(versionWord("install.left")) {
      Column { for ((left, why) in shown.ways.left) Said(notOfferedWords(left, why, name), muted = true) }
    }
    InstallFact(versionWord("install.who")) { Said(versionWord("install.whoSays")) }
  }
}

internal const val NODE_PAGE = "https://nodejs.org"
private const val BREW_PAGE = "https://brew.sh"

/** No way can be run here: what is missing, and where to get it. */
@Composable
private fun NoTools(name: String, left: List<Pair<MakerCommand, NotOffered>>, actions: InstallWindowActions) {
  val both = left.map { it.first.way }.toSet() == setOf(MakerWay.NPM, MakerWay.HOMEBREW) && left.all { it.second is NotOffered.Missing }
  Said(versionWord(if (both) "install.none.npmHomebrew" else "install.none", name))
  Column(verticalArrangement = Arrangement.spacedBy(S.s0_5)) {
    for ((command, why) in left) InstallFact(command.way.label) {
      when {
        command.way == MakerWay.NPM && why is NotOffered.Missing -> FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s1)) {
          command.node?.let { Said(versionWord("install.none.npm", "$it")) }
          LinkText(shownPage(NODE_PAGE)) { actions.browse(NODE_PAGE) }
        }
        command.way == MakerWay.HOMEBREW && why is NotOffered.Missing -> LinkText(shownPage(BREW_PAGE)) { actions.browse(BREW_PAGE) }
        why is NotOffered.Missing && why.tool == "curl" -> Said(versionWord("install.none.curl"))
        else -> Said(notOfferedWords(command, why, name).substringAfter(", ").replaceFirstChar(Char::uppercaseChar))
      }
    }
  }
}

/** The part over the terminal: all that is known before the command runs, and the command alone after that. */
@Composable
internal fun InstallTop(name: String, shown: InstallShown, actions: InstallWindowActions) {
  when (shown) {
    InstallShown.Looking -> Note(versionWord("install.looking"))
    is InstallShown.Choose -> ChooseFacts(name, shown, actions)
    is InstallShown.NoTools -> NoTools(name, shown.left, actions)
    InstallShown.PageOnly -> Said(versionWord("install.none", name))
    is InstallShown.Ran -> shown.install.command?.let { command ->
      InstallFact(versionWord("install.command")) { BasicText(command.command, style = Kit.type.code.copy(color = Kit.colors.ink)) }
    }
  }
}

/** The part under the terminal: the note of the maker, or how the install stands ([end]), and the buttons. */
@Composable
internal fun InstallBottom(name: String, shown: InstallShown, end: InstallEnd?, actions: InstallWindowActions) {
  val note = when (shown) {
    is InstallShown.Choose -> shown.command.note
    is InstallShown.NoTools -> shown.left.firstNotNullOfOrNull { it.first.note }
    else -> null
  }
  if (note != null) Note(versionWord(note))
  val refused = (shown as? InstallShown.Choose)?.refused
  if (refused != null) BasicText(
    when (refused) {
      InstallStart.CHANGING -> versionWord("install.changing", name)
      InstallStart.NO_TERMINAL -> versionWord("install.noTerminal")
      else -> versionWord("install.inUse", name)
    }, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    style = Kit.type.body.copy(color = Kit.colors.warning),
  )
  if (shown is InstallShown.Ran) Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
    if (end == null) Note(versionWord("install.typesNothing"))
    else {
      val ink = when (end.tone) {
        OutcomeTone.GOOD -> Kit.colors.success
        OutcomeTone.WARN -> Kit.colors.warning
        OutcomeTone.BAD -> Kit.colors.danger
        OutcomeTone.PLAIN -> Kit.colors.ink
      }
      BasicText(end.line, style = Kit.type.bodyStrong.copy(color = ink))
      if (end.more.isNotEmpty()) Note(end.more)
    }
  }
  val page = when (shown) {
    is InstallShown.Ran -> end != null && InstallAction.HOW_TO_INSTALL in end.actions
    else -> true
  }
  Foot(link = { if (page) LinkText(InstallAction.HOW_TO_INSTALL.label) { actions.act(InstallAction.HOW_TO_INSTALL, null) } }) {
    when (shown) {
      is InstallShown.Choose -> {
        val cancel = remember { FocusRequester() }
        // Again when the window gets the focus after it was drawn: Enter must never find Run by itself.
        val active = LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(active) { runCatching { cancel.requestFocus() } }
        KitButton(versionWord("install.cancel"), actions.close, Modifier.focusRequester(cancel))
        KitButton(versionWord("install.run"), actions.run, kind = ButtonKind.Primary, enabled = !shown.pressed)
      }
      is InstallShown.NoTools -> {
        KitButton(versionWord("install.close"), actions.close)
        KitButton(versionWord("install.lookAgain"), actions.look)
      }
      InstallShown.Looking, InstallShown.PageOnly -> KitButton(versionWord("install.close"), actions.close)
      is InstallShown.Ran -> {
        KitButton(versionWord("install.close"), actions.close)
        for (action in end?.actions.orEmpty()) if (action != InstallAction.HOW_TO_INSTALL && action != InstallAction.OPEN_TERMINAL) {
          val tip = if (action == InstallAction.HAS_ENDED) versionWord("gate.hasEndedTip") else ""
          KitTooltip(tip, enabled = tip.isNotEmpty()) {
            KitButton(action.label, { actions.act(action, end?.update) }, kind = if (action == InstallAction.SIGN_IN) ButtonKind.Primary else ButtonKind.Default)
          }
        }
      }
    }
  }
}

@Composable
private fun Foot(link: @Composable () -> Unit, buttons: @Composable RowScope.() -> Unit) {
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(S.s2), verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.weight(1f)) { link() }
    buttons()
  }
}

/** The whole window in one column, with the [terminal] between its parts. */
@Composable
internal fun InstallBody(name: String, shown: InstallShown, end: InstallEnd?, actions: InstallWindowActions, terminal: (@Composable () -> Unit)? = null) {
  Column(Modifier.fillMaxWidth().background(Kit.colors.surfaceIsland).padding(horizontal = S.s4, vertical = S.s3), verticalArrangement = Arrangement.spacedBy(S.s3)) {
    InstallTop(name, shown, actions)
    if (terminal != null) terminal()
    InstallBottom(name, shown, end, actions)
  }
}

/** Whether j3 can run the update of the program that [ready] names. */
internal fun canUpdate(ready: Readiness?): Boolean = ready != null && ready.updates && ready.updatesOff == null && ready.found is ProgramFound.There

/** The words of [install] of the agent [agentId], with what the app knows of it now. */
internal fun installEndNow(agentId: String, name: String, install: InstallOf, ready: Readiness?, hidden: Collection<String>): InstallEnd? =
  updateOf(agentId, name, install, ready).let { update ->
    installEnd(install.run, name, minimumOf(agentId), j3.userHome(), SignInTerminal.offered(agentId), update != null, agentId !in hidden)?.copy(update = update)
  }

/** The update of the program that [ready] names; null when it cannot update itself. A press is for what was shown, and is refused when that has changed. */
internal fun updateOf(agentId: String, name: String, ready: Readiness?): UpdateOffer? =
  (ready?.found as? ProgramFound.There)?.program?.takeIf { canUpdate(ready) }?.let { UpdateOffer(agentId, name, it, ready.version) }

/** As above, for the program that [install] left: none when another one, or another version, is known by now. */
internal fun updateOf(agentId: String, name: String, install: InstallOf, ready: Readiness?): UpdateOffer? =
  updateOf(agentId, name, ready)?.takeIf { it.version == (install.run as? InstallRun.Installed)?.version && it.program.path == install.program?.path && it.program.mark.realPath == install.program.mark.realPath }

/** Does [action] for the agent [agentId], in the window and in a thread alike. [update]: what `Update` was drawn for. On the UI thread. */
internal fun runInstallAction(action: InstallAction, project: Project?, parent: Component?, agentId: String, name: String, update: UpdateOffer? = null) {
  when (action) {
    InstallAction.SIGN_IN -> SignInTerminal.open(project, parent, agentId, name)
    InstallAction.TURN_ON -> J3SettingsService.getInstance().change { it.copy(hiddenAgents = it.hiddenAgents - agentId) }
    InstallAction.UPDATE -> if (update != null) AgentUpdatesService.getInstance().press(project, parent, update)
    InstallAction.HOW_TO_UPDATE, InstallAction.HOW_TO_INSTALL -> installPage(agentId)?.let { BrowserUtil.browse(it) }
    InstallAction.LOCATE -> locateProgram(project, parent, agentId, name)
    InstallAction.TRY_AGAIN -> openInstall(project, parent, agentId)
    InstallAction.OPEN_TERMINAL -> openInstall(project, parent, agentId, last = true)
    InstallAction.HAS_ENDED -> AgentInstallsService.getInstance().installs.saidEnded(agentId)
    InstallAction.SETTINGS -> showJ3Settings(project, SettingsPage.AGENTS, AGENTS_TO_INSTALL)
  }
}

/** Asks for the program of the agent [agentId] and stores its path at once. A file that cannot be the program is refused with the reason. */
internal fun locateProgram(project: Project?, parent: Component?, agentId: String, name: String): Boolean {
  val title = "Locate $name"
  val descriptor = com.intellij.openapi.fileChooser.FileChooserDescriptorFactory.createSingleFileNoJarsDescriptor().withTitle(title)
  val file = com.intellij.openapi.fileChooser.FileChooser.chooseFile(descriptor, parent, project, null) ?: return false
  val problem = programProblem(file.path)
  if (problem != null) {
    com.intellij.openapi.ui.Messages.showErrorDialog(parent, problem, title)
    return false
  }
  J3SettingsService.getInstance().change { it.copy(agentPrograms = withProgramOf(it.agentPrograms, agentId, file.path)) }
  AgentStatesService.getInstance().programsChanged(listOf(agentId))
  return true
}

/** The windows that are open, by agent. On the UI thread. */
private val open = HashMap<String, InstallWindow>()

/**
 * Opens the window Install of the agent [agentId] over [parent], or brings it to the front. It shows the install that runs, or
 * the [last] one. On the UI thread; it returns at once.
 */
fun openInstall(project: Project?, parent: Component?, agentId: String, last: Boolean = false) {
  // An agent that the user added and that is one of the catalogue is installed as that one.
  @Suppress("NAME_SHADOWING") val agentId = j3.agents.gateId(agentId)
  open[agentId]?.let { shown ->
    shown.window?.toFront()
    return
  }
  val name = AgentDefinitions.byId(agentId)?.name ?: agentId
  if (agentId !in MAKER_COMMANDS) {
    installPage(agentId)?.let { BrowserUtil.browse(it) }
    return
  }
  val made = InstallWindow(project, parent, agentId, name, last)
  open[agentId] = made
  Disposer.register(made.disposable) { open.remove(agentId) }
  com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater({ if (!made.isDisposed) made.show() }, ModalityState.any())
}

/** For a dev run: the window of the agent [agentId] with the installs that its Run goes to. Null when none is open. On the UI thread. */
internal fun openInstallWindow(agentId: String): Pair<java.awt.Window, AgentInstalls>? = open[agentId]?.let { shown -> shown.window?.let { it to shown.installs } }

/** As above, also for a window that is not on show yet. */
internal fun installsOfWindow(agentId: String): AgentInstalls? = open[agentId]?.installs

/** Closes the windows whose Run goes to [installs], also one that is not on show yet. On the UI thread. */
internal fun closeInstallWindows(installs: AgentInstalls) {
  for (window in open.values.filter { it.installs === installs }) window.close(DialogWrapper.CANCEL_EXIT_CODE)
}

/** The agents whose window Install is open, or is about to be. On the UI thread. */
internal fun openInstallWindows(): Set<String> = open.keys.toSet()

/** The window. Closing it before Run runs nothing; after Run it leaves the command running. */
private class InstallWindow(private val project: Project?, parent: Component?, private val agentId: String, private val agentName: String, last: Boolean) :
  DialogWrapper(project, parent, true, IdeModalityType.IDE) {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT + ModalityState.any().asContextElement())
  val installs = AgentInstallsService.getInstance().installs
  private val model = InstallModel(scope, agentId, { again -> installs.offer(agentId, again) }, { shown -> installs.start(project, shown) { place(it) } }, installs.runs, last)
  private val middle = JPanel(BorderLayout())

  /** The number of the install whose terminal is in the window. */
  private var placed: Long? = null
  private val panels = ArrayList<JComponent>()

  private val actions = InstallWindowActions(pick = model::pick, run = model::run, look = { model.look() }, close = { close(CANCEL_EXIT_CODE) }, act = ::act, browse = { BrowserUtil.browse(it) })

  init {
    title = versionWord("install.title", agentName)
    init()
    Disposer.register(disposable) {
      scope.cancel()
      installs.shown(agentId, false)
    }
    if (model.shown.value is InstallShown.Ran) installs.shown(agentId, true)
    // Also an install that another window began, and one whose window was closed before it had its terminal.
    scope.launch {
      model.shown.collect { shown -> if (shown is InstallShown.Ran && shown.install.command != null && shown.install.number != placed) installs.terminal(agentId)?.let(::place) }
    }
  }

  override fun createActions(): Array<Action> = emptyArray()

  override fun getPreferredFocusedComponent(): JComponent? = panels.firstOrNull()

  /**
   * Puts the [terminal] into the window. The command starts when it is on show: when this window was closed right after Run, another
   * one shows it. A terminal without a window would wait for every modal window to close.
   */
  private fun place(terminal: CommandTerminal) {
    // A window of the agent that is open by now takes it by itself.
    if (isDisposed) return if (agentId in open) Unit else openInstall(project, null, agentId, last = true)
    val component = terminal.component ?: return
    placed = installs.runs.value[agentId]?.number
    middle.removeAll()
    component.preferredSize = Dimension(KitSwing.space(INSTALL_WIDTH), KitSwing.space(TERMINAL_HEIGHT))
    middle.add(component, BorderLayout.CENTER)
    repack()
  }

  private fun act(action: InstallAction, update: UpdateOffer?) {
    when (action) {
      // The ways again, in this window: nothing runs before Run.
      InstallAction.TRY_AGAIN -> {
        middle.removeAll()
        model.look()
        repack()
      }
      InstallAction.TURN_ON, InstallAction.HAS_ENDED, InstallAction.HOW_TO_INSTALL, InstallAction.HOW_TO_UPDATE, InstallAction.OPEN_TERMINAL, InstallAction.SETTINGS -> runInstallAction(action, project, contentPane, agentId, agentName)
      // What opens a window of its own takes the place of this one.
      InstallAction.SIGN_IN, InstallAction.UPDATE -> {
        val over = window?.owner
        close(OK_EXIT_CODE)
        runInstallAction(action, project, over, agentId, agentName, update)
      }
      InstallAction.LOCATE -> if (locateProgram(project, contentPane, agentId, agentName)) close(OK_EXIT_CODE)
    }
  }

  override fun createCenterPanel(): JComponent {
    org.jetbrains.jewel.foundation.enableNewSwingCompositing()
    return JPanel(BorderLayout()).apply {
      add(part { shown, end ->
        // Before the command runs the window is one part, so that Tab goes through all of it.
        if (shown is InstallShown.Ran) Padded { InstallTop(agentName, shown, actions) } else InstallBody(agentName, shown, end, actions)
      }, BorderLayout.NORTH)
      add(middle, BorderLayout.CENTER)
      add(part { shown, end -> if (shown is InstallShown.Ran) Padded { InstallBottom(agentName, shown, end, actions) } }, BorderLayout.SOUTH)
    }
  }

  @Composable
  private fun Padded(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().background(Kit.colors.surfaceIsland).padding(horizontal = S.s4, vertical = S.s3), verticalArrangement = Arrangement.spacedBy(S.s3)) { content() }
  }

  private fun part(content: @Composable (InstallShown, InstallEnd?) -> Unit): JComponent {
    lateinit var panel: JComponent
    panel = j3.ui.j3ComposePanel {
      val shown by model.shown.collectAsState()
      val ready by AgentStatesService.getInstance().book.all.collectAsState()
      val values by J3SettingsService.getInstance().values.collectAsState()
      val end = (shown as? InstallShown.Ran)?.let { installEndNow(agentId, agentName, it.install, ready[agentId], values.hiddenAgents) }
      Box(Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true).onSizeChanged { fit(panel, it.height) }) { content(shown, end) }
    }
    panel.preferredSize = Dimension(KitSwing.space(INSTALL_WIDTH), 1)
    panels += panel
    return panel
  }

  /** A part is as high as what it says. [pixels] are of the Compose root. */
  private fun fit(panel: JComponent, pixels: Int) {
    // A part that says nothing keeps one point: with none it is never drawn again, also when it has something to say.
    val height = j3.ui.hostHeight(pixels, com.intellij.ui.scale.JBUIScale.sysScale(panel)).coerceAtLeast(1)
    if (panel.preferredSize.height == height) return
    panel.preferredSize = Dimension(KitSwing.space(INSTALL_WIDTH), height)
    // A new preferred size alone does not reach the containers around it: they keep the one that they had counted.
    panel.invalidate()
    repack()
  }

  /** Not while Compose measures: the window is packed after it. */
  private fun repack() {
    contentPane?.revalidate()
    javax.swing.SwingUtilities.invokeLater { if (!isDisposed) window?.pack() }
  }

  private companion object {
    const val TERMINAL_HEIGHT = 280
  }
}
