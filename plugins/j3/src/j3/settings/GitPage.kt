package j3.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.project.Project
import j3.pulls.DRAFTS_NOTE
import j3.pulls.DRAFTS_SETTING
import j3.pulls.FETCH_NOTE
import j3.pulls.FETCH_SETTING
import j3.pulls.GH_SETTING
import j3.pulls.GIT_PAGE_FOOTER
import j3.talk.BoardAsk
import j3.talk.GitHubBoardOption
import j3.talk.issueWord
import j3.ui.chat.ProjectBoardRowState
import j3.ui.chat.visible
import j3.ui.kit.Kit
import j3.ui.kit.KitButton
import j3.ui.kit.KitMenu
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.MenuItem
import j3.ui.kit.MenuNav
import j3.ui.kit.SettingsCard
import j3.ui.kit.SettingsDivider
import j3.ui.kit.SettingsRow
import javax.swing.JComponent
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Settings › Git and pull requests (board `Ship`, 5): whether j3 finds `gh` (`gh --version`, asked when the page is
 * shown), `Sign in in terminal` (the user's own `gh auth login` in a terminal of its own, which j3 reads nothing of),
 * `Create pull requests as drafts`, and `Fetch from remotes in the background` (part 20: off until the user turns it
 * on, and put on every open window at once by [j3.ui.BackgroundFetchFollow]). Each is written at once. Nothing waits
 * for Apply.
 */
internal class J3GitConfigurable(private val project: Project?) : SearchableConfigurable {
  private val found = MutableStateFlow<String?>(null)
  private val ghFound = MutableStateFlow(false)

  override fun getId(): String = SettingsPage.GIT.id

  override fun getDisplayName(): String = SettingsPage.GIT.title

  override fun createComponent(): JComponent {
    // Asked off the UI thread: gh is a program.
    com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread {
      // Chosen by the j3 home, not by a project: in a dev home only this run's stand-in, or none, is ever run.
      val pulls = project?.takeIf { !it.isDisposed }?.getService(j3.pulls.PullsService::class.java)
      val runner = j3.pulls.ghRunnerFor(j3.pulls.inDevHome(), pulls?.devGh)
      val result = runner.found(System.getProperty("user.home"))
      ghFound.value = result is j3.pulls.GhResult.Done
      found.value = j3.pulls.ghFoundLine(result)
    }
    org.jetbrains.jewel.foundation.enableNewSwingCompositing()
    return j3.ui.j3ComposePanel {
      val line by found.collectAsState()
      val there by ghFound.collectAsState()
      val values by J3SettingsService.getInstance().values.collectAsState()
      val sessions = j3.sessions.ThreadSessions.getInstance()
      val projects = remember { talkProjects(j3.projects.shownThreads(sessions.store.list()), max = 30) }
      val desk = sessions.talk.issueDesk
      val boards = remember {
        BoardChoices(
          look = { project -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { desk.boards(project, j3.pulls.githubSlug(project)) } },
          choose = { project, board -> com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread { desk.choose(project, board) } },
        )
      }
      GitPageContent(
        line, there, values.pullDrafts, values.gitBackgroundFetch, signIn = { signIn() },
        setDrafts = { on -> J3SettingsService.getInstance().change { it.copy(pullDrafts = on) } },
        setFetch = { on -> J3SettingsService.getInstance().change { it.copy(gitBackgroundFetch = on) } },
        boards = if (!j3.talk.FLUENT_ISSUES_ENABLED) null else boards,
        rows = projects.map { ProjectBoardRowState(it, j3.talk.projectName(it), values.projectBoards[it]) },
      )
    }
  }

  /**
   * `gh auth login` as the program of a terminal window of its own, as the agents sign in. In a dev home the stand-in
   * of this run, and with none nothing: the user's own gh is never started from a dev run.
   */
  private fun signIn() = ghInTerminal("auth", "login", project = project)

  override fun isModified(): Boolean = false

  override fun apply() {}
}

/** The user's `gh` with [args] in a terminal window of its own, which j3 reads nothing of. In a dev home the stand-in of this run, and with none nothing. */
internal fun ghInTerminal(vararg args: String, project: Project? = null) {
  val dev = j3.pulls.devGhNow()
  if (dev == null && j3.pulls.inDevHome()) return
  val app = com.intellij.openapi.application.ApplicationManager.getApplication()
  val modality = com.intellij.openapi.application.ModalityState.defaultModalityState()
  // Where gh is, is looked up on the disk.
  app.executeOnPooledThread {
    val start = signInStart(listOf(dev?.toString() ?: "gh") + args, j3.agents.agentEnv(), System.getProperty("user.home")) ?: return@executeOnPooledThread
    app.invokeLater({ SignInWindow(project, null, "gh", start, null).show() }, modality)
  }
}

/** Asks GitHub for the boards of a project, and stores the one that was picked; null: none. */
internal class BoardChoices(val look: suspend (project: String) -> BoardAsk, val choose: (project: String, GitHubBoardOption?) -> Unit)

/** The GitHub board of each project (board FluentTools, F6). */
@Composable
internal fun BoardRows(rows: List<ProjectBoardRowState>, choices: BoardChoices) = Column(Modifier.fillMaxWidth()) {
  BasicText(issueWord("git.boards"), style = Kit.type.bodyStrong.copy(color = Kit.colors.ink))
  BasicText(issueWord("git.boards.note"), Modifier.padding(top = S.s0_5, bottom = S.s2), style = Kit.type.secondary.copy(color = Kit.colors.inkMuted))
  rows.forEachIndexed { index, row ->
    if (index > 0) Box(Modifier.fillMaxWidth().height(KitSpace.stroke).background(Kit.colors.border))
    key(row.projectPath) { BoardRow(row, choices) }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BoardRow(row: ProjectBoardRowState, choices: BoardChoices) {
  var open by remember { mutableStateOf(false) }
  var ask by remember { mutableStateOf<BoardAsk?>(null) }
  val opener = remember { FocusRequester() }
  Row(Modifier.fillMaxWidth().padding(vertical = S.s1_5), horizontalArrangement = Arrangement.spacedBy(S.s3), verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(S.s2).background(Kit.colors.projects[j3.ui.projectColor(row.projectName)], RoundedCornerShape(S.s0_5)))
    FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween) {
      BasicText(row.projectName, style = Kit.type.body.copy(color = Kit.colors.ink))
      Row(horizontalArrangement = Arrangement.spacedBy(S.s3)) {
        BasicText(row.value, style = Kit.type.body.copy(color = if (row.choice?.none == true) Kit.colors.inkMuted else Kit.colors.ink))
        row.owner?.let { BasicText(it, style = Kit.type.secondary.copy(color = Kit.colors.inkMuted)) }
      }
    }
    Box {
      KitButton(issueWord("git.change"), { ask = null; open = true }, Modifier.focusRequester(opener), said = "${issueWord("git.change")} ${row.projectName}")
      if (open) {
        LaunchedEffect(Unit) { ask = choices.look(row.projectPath) }
        val close = { open = false; opener.requestFocus(); Unit }
        Popup(alignment = Alignment.TopEnd, onDismissRequest = close, properties = PopupProperties(focusable = true)) {
          BoardMenu(row, ask, close) { choices.choose(row.projectPath, it) }
        }
      }
    }
  }
}

private val PICKED = listOf("M3.5 8.5l3 3 6-7")

/** The list after Change…: the boards, and that the project has none. [ask]: null while j3 looks for them. */
@Composable
internal fun BoardMenu(row: ProjectBoardRowState, ask: BoardAsk?, close: () -> Unit, shownNav: MenuNav? = null, choose: (GitHubBoardOption?) -> Unit) {
  val said = when {
    ask == null -> issueWord("git.looking")
    ask.noRight -> issueWord("board.noRight")
    else -> ask.problem
  }
  val boards = ask?.boards.orEmpty().map { MenuItem(visible(it.title), PICKED.takeIf { _ -> it.id == row.choice?.boardId }, enabled = it.hasStatusField) { choose(it) } }
  key(ask) {
    KitMenu(
      listOf(if (said != null) listOf(MenuItem(said, enabled = false)) else boards, listOf(MenuItem(issueWord("board.none"), PICKED.takeIf { row.choice?.none == true }) { choose(null) })),
      close, shownNav = shownNav, head = issueWord("git.boardOf", row.projectName),
    )
  }
}

@Composable
internal fun GitPageContent(
  found: String?, ghThere: Boolean, drafts: Boolean, fetch: Boolean, signIn: () -> Unit, setDrafts: (Boolean) -> Unit, setFetch: (Boolean) -> Unit,
  boards: BoardChoices? = null, rows: List<ProjectBoardRowState> = emptyList(),
) {
  Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
    SettingsCard {
      SettingsRow(GH_SETTING, found ?: settingsPageWord("git.looking")) {
        if (ghThere) PageButton(settingsPageWord("git.sign.in"), press = signIn)
      }
      SettingsDivider()
      SettingsRow(DRAFTS_SETTING, DRAFTS_NOTE) { PageSwitch(drafts, DRAFTS_SETTING) { setDrafts(!drafts) } }
      SettingsDivider()
      SettingsRow(FETCH_SETTING, FETCH_NOTE) { PageSwitch(fetch, FETCH_SETTING) { setFetch(!fetch) } }
      SettingsDivider()
      BasicText(GIT_PAGE_FOOTER, style = Kit.type.secondary.copy(color = Kit.colors.inkMuted))
    }
    if (boards != null && rows.isNotEmpty()) SettingsCard(Modifier.padding(top = S.s4)) { BoardRows(rows, boards) }
  }
}
