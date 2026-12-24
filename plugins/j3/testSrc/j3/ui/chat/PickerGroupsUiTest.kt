package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.agents.AgentState
import j3.agents.FileMark
import j3.agents.InstalledProgram
import j3.agents.ProgramFound
import j3.agents.Readiness
import j3.permissions.PermissionMode
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.capturePanel
import j3.ui.kit.kitValues
import j3.ui.kit.testTheme
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/** The picker of an empty thread with the agents that are there, and with none (#90, Task 11d; board V12). */
@OptIn(ExperimentalTestApi::class)
class PickerGroupsUiTest {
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

  private val names = listOf("claude" to "Claude Code", "opencode" to "OpenCode", "gemini" to "Gemini CLI", "copilot" to "GitHub Copilot CLI", "antigravity" to "Antigravity")
  private fun there(id: String, signedIn: Boolean? = true) =
    Readiness(id, ProgramFound.There(InstalledProgram(id, "/x/$id", "/x/$id", FileMark("/x/$id", 1, 1), located = false, script = false)), null, null, AgentState(true, null, signedIn, ""))
  private fun missing(id: String) = Readiness(id, ProgramFound.Missing, null, null, AgentState(false, null, null, ""))
  private fun state(noAgent: Boolean) = ChatState(
    title = "New thread", items = emptyList(), blocks = emptyList(), running = false, canSend = true, models = emptyList(), modelId = null, agentName = "Claude Code", agentNames = names.map { it.second },
    permissionMode = PermissionMode.SUPERVISED, permissionModes = listOf(PermissionMode.SUPERVISED), efforts = emptyList(), effortId = null, noAgent = noAgent,
    newThread = NewThreadChoices(emptyList(), null, canWorktree = false, worktree = false, baseBranches = emptyList(), baseBranch = null, agents = names, agentId = "claude", locked = false),
  )

  private fun ComposeUiTest.show(mode: KitMode, noAgent: Boolean, ready: List<Readiness>, onSetUp: () -> Unit = {}) {
    val kit = kitValues(mode, base = 13)
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
          Column(Modifier.size(340.dp, 260.dp).background(kit.colors.surfaceFrame).testTag("picker").padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PickerSections(state(noAgent), ready.associateBy { it.agentId }, onAgent = {}, onModel = {}, onEffort = {}, onSetUp = onSetUp)
            if (noAgent) {
              SwitchStrip(noAgentLine(), canTry = false) { onSetUp() }
              ComposerModelButton(state(true), "Agent and model") {}
            }
          }
        }
      }
    }
    waitForIdle()
  }

  @Test
  fun `the agents that are ready and on, and how many can be installed`() {
    for (mode in listOf(KitMode.Light, KitMode.Dark)) runComposeUiTest {
      var setUp = 0
      show(mode, false, listOf(there("claude"), there("opencode"), missing("gemini"), missing("copilot"), missing("antigravity"))) { setUp++ }
      capturePanel("picker", "v12-two-${mode.name.lowercase()}", 340, 260, "settings")
      onNodeWithText("OpenCode").assertExists()
      onNodeWithText("Gemini CLI").assertDoesNotExist()
      onNodeWithText("3 can be installed", useUnmergedTree = true).assertExists()
      onNodeWithText("More agents…", useUnmergedTree = true).performClick()
      runOnIdle { assertEquals(1, setUp) }
    }
    runComposeUiTest {
      show(KitMode.Light, false, listOf(there("claude"), there("opencode", signedIn = false), missing("gemini")))
      onNodeWithText("1 needs sign-in", useUnmergedTree = true).assertExists()
    }
  }

  @Test
  fun `with no agent the list says so, the button does too, and the line asks for one`() {
    for (mode in listOf(KitMode.Light, KitMode.Dark)) runComposeUiTest {
      var setUp = 0
      show(mode, true, names.map { missing(it.first) }) { setUp++ }
      capturePanel("picker", "v12-none-${mode.name.lowercase()}", 340, 260, "settings")
      for (text in listOf("No agent is ready", "Install one", "No agent", "j3 needs an agent for this thread.")) onNodeWithText(text, useUnmergedTree = true).assertExists()
      // The agent that only stands in is named nowhere, and there is no model to pick.
      for (text in listOf("Claude Code", "Model")) onNodeWithText(text, useUnmergedTree = true).assertDoesNotExist()
      onNodeWithText("Install an agent…", useUnmergedTree = true).performClick()
      runOnIdle { assertEquals(1, setUp) }
    }
  }
}
