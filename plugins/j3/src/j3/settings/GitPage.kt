package j3.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.project.Project
import j3.pulls.DRAFTS_NOTE
import j3.pulls.DRAFTS_SETTING
import j3.pulls.FETCH_NOTE
import j3.pulls.FETCH_SETTING
import j3.pulls.GH_SETTING
import j3.pulls.GIT_PAGE_FOOTER
import j3.ui.kit.Kit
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
      GitPageContent(
        line, there, values.pullDrafts, values.gitBackgroundFetch, signIn = { signIn() },
        setDrafts = { on -> J3SettingsService.getInstance().change { it.copy(pullDrafts = on) } },
        setFetch = { on -> J3SettingsService.getInstance().change { it.copy(gitBackgroundFetch = on) } },
      )
    }
  }

  /**
   * `gh auth login` as the program of a terminal window of its own, as the agents sign in. In a dev home the stand-in
   * of this run, and with none nothing: the user's own gh is never started from a dev run.
   */
  private fun signIn() {
    val pulls = project?.takeIf { !it.isDisposed }?.getService(j3.pulls.PullsService::class.java)
    val dev = pulls?.devGh
    if (dev == null && j3.pulls.inDevHome()) return
    val argv = listOf(dev?.toString() ?: "gh", "auth", "login")
    val start = signInStart(argv, j3.agents.agentEnv(), System.getProperty("user.home")) ?: return
    SignInWindow(project, null, "gh", start, null).show()
  }

  override fun isModified(): Boolean = false

  override fun apply() {}
}

@Composable
internal fun GitPageContent(
  found: String?, ghThere: Boolean, drafts: Boolean, fetch: Boolean, signIn: () -> Unit, setDrafts: (Boolean) -> Unit, setFetch: (Boolean) -> Unit,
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
  }
}
