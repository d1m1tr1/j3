package j3.welcome

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.settings.AgentDot
import j3.settings.PickerSwitch
import j3.settings.WelcomeAgentRow
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.capturePanel
import j3.ui.kit.kitValues
import j3.ui.kit.testTheme
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class WelcomeCardUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() {
    awaitSwingTimers()
  }

  @Test
  fun lightWelcome() = welcome(KitMode.Light)

  @Test
  fun darkWelcome() = welcome(KitMode.Dark)

  private val calls = mutableListOf<String>()
  private val actions = WelcomeActions(
    use = { calls += "use $it" }, signIn = { calls += "sign in $it" }, addAgent = { calls += "agent" }, install = { calls += "install $it" },
    addProject = { calls += "project" }, startWithoutProject = { calls += "scratch" }, page = { calls += "page $it" }, update = { calls += "update ${it.agentId}" },
    lookAgain = { calls += "look" }, locate = { calls += "locate" }, flip = { calls += "flip $it" }, plans = { calls += "plans $it" },
  )

  private fun androidx.compose.ui.test.ComposeUiTest.show(mode: KitMode, agents: WelcomeAgents, width: Int, height: Int, base: Int) {
    val kit = kitValues(mode, base = base)
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
          Box(Modifier.size(width.dp, height.dp).testTag("welcome").background(kit.colors.surfaceFrame)) { WelcomeCard(agents, null, actions) }
        }
      }
    }
  }

  private val claude = WelcomeInstalled(WelcomeAgentRow("claude", "Claude Code", AgentDot.READY, "Found · 2.1.357 · sign-in not checked"), listOf(WelcomeAction.SIGN_IN, WelcomeAction.USE), PickerSwitch(true, true), used = true)
  private val opencode = WelcomeInstalled(WelcomeAgentRow("opencode", "OpenCode", AgentDot.ATTENTION, "Found · 2.6.7 · not signed in"), listOf(WelcomeAction.SIGN_IN, WelcomeAction.USE), PickerSwitch(true, true), used = false)
  private val codex = WelcomeInstalled(WelcomeAgentRow("codex", "Codex", AgentDot.ATTENTION, "Too old: 0.160.0, needs 0.166.0"), listOf(WelcomeAction.RUN_UPDATE), PickerSwitch(false, false, "Update Codex first."), used = false,
    update = j3.settings.UpdateOffer("codex", "Codex", j3.agents.InstalledProgram("codex", "/x/codex", "/x/codex", j3.agents.FileMark("/x/codex", 1, 1), located = false, script = false), "0.160.0"))
  private fun other(id: String, name: String, installs: Boolean = true) = WelcomeOther(id, name, j3.agents.makerLine(id)!!, installs, j3.agents.makerPlans(id))
  private val others = listOf(other("antigravity", "Antigravity"), other("gemini", "Gemini CLI"), other("copilot", "GitHub Copilot CLI"))

  private fun welcome(mode: KitMode) = runComposeUiTest {
    show(mode, WelcomeAgents(listOf(claude, opencode, codex), others), 592, 640, 13)
    capturePanel("welcome", "v10-some-${mode.name.lowercase()}", 592, 640, group = "settings")
    onNodeWithText("New threads use it").assertExists()
    for (label in listOf("Use", "Update", "Look again", "Install… Antigravity", "Locate it…", "Add agent…", "Add a project", "Start without a project")) onNodeWithContentDescription(label).performClick()
    onNodeWithContentDescription("Show in pickers OpenCode").performClick()
    // The reason stands with the switch that cannot be turned on, and it keeps its Tab stop.
    onNodeWithContentDescription("Show in pickers Codex. Update Codex first.").assertIsNotEnabled().performClick()
    assertEquals(listOf("use opencode", "update codex", "look", "install antigravity", "locate", "agent", "project", "scratch", "flip opencode"), calls)
  }

  @Test
  fun `nothing was found, and the page while it looks`() {
    for (mode in listOf(KitMode.Light, KitMode.Dark)) runComposeUiTest {
      calls.clear()
      val all = listOf(other("antigravity", "Antigravity"), other("claude", "Claude Code"), other("codex", "Codex"), other("gemini", "Gemini CLI", installs = false), other("copilot", "GitHub Copilot CLI"), other("opencode", "OpenCode"))
      show(mode, WelcomeAgents(emptyList(), all), 592, 640, 13)
      capturePanel("welcome", "v10-none-${mode.name.lowercase()}", 592, 640, group = "settings")
      onNodeWithText("No coding agent was found on this computer").assertExists()
      onNodeWithText("j3 needs one to work. Pick the one whose account you already have. You can add others at any time.").assertExists()
      onNodeWithContentDescription("How to install Gemini CLI").performClick()
      // A free plan is a plain fact, where the maker's page names it. The words of the others are those of their pages.
      for (line in listOf("By Google · free plan with a personal Google account", "By Anthropic · needs a paid Claude plan or a Console account", "By OpenAI · needs a ChatGPT plan or an API key")) onNodeWithText(line).assertExists()
      for (name in listOf("Antigravity", "Claude Code", "Codex")) onNodeWithContentDescription("Plans $name").performClick()
      for (name in listOf("Gemini CLI", "GitHub Copilot CLI", "OpenCode")) onNodeWithContentDescription("Plans $name").assertDoesNotExist()
      assertEquals(listOf("page gemini", "plans https://antigravity.google/pricing", "plans https://claude.com/pricing", "plans https://learn.chatgpt.com/docs/pricing"), calls)
    }
    runComposeUiTest {
      val row = { id: String, name: String -> WelcomeInstalled(WelcomeAgentRow(id, name, AgentDot.OFF, "Checking…"), emptyList(), switch = null, used = false) }
      show(KitMode.Light, WelcomeAgents(listOf(row("claude", "Claude Code"), row("codex", "Codex")), emptyList(), looking = true, more = 4), 592, 420, 13)
      capturePanel("welcome", "v10-looking-light", 592, 420, group = "settings")
      onNodeWithText("Looking for agents on this computer…").assertExists()
      onNodeWithText("and 4 more").assertExists()
      // The page can be used at once.
      onNodeWithContentDescription("Add a project").performClick()
    }
  }

  @Test
  fun `in a narrow editor every button stays inside`() = runComposeUiTest {
    show(KitMode.Light, WelcomeAgents(listOf(claude, codex), others), 360, 760, 13)
    capturePanel("welcome", "v10-narrow-light", 360, 760, group = "settings")
    for (label in listOf("Sign in…", "Update", "Install… Gemini CLI", "Plans Antigravity", "Add a project", "Start without a project", "Show in pickers Claude Code")) {
      val bounds = onNodeWithContentDescription(label).getBoundsInRoot()
      assertTrue(bounds.left >= 0.dp && bounds.right <= 360.dp && bounds.right > bounds.left, label)
    }
  }
}
