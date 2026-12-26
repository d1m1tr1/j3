package j3.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.agents.MAKER_COMMANDS
import j3.agents.ToolsHere
import j3.agents.waysFor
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

/** The window Install as it is drawn and pressed (#90, Task 11c; board V13 and V14). Nothing is run. */
@OptIn(ExperimentalTestApi::class)
class InstallWindowUiTest {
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

  private val all = ToolsHere("mac", curl = true, shells = setOf("bash", "sh"), brew = true, npm = true, node = 24)
  private val windows = ToolsHere("windows", curl = true, shells = emptySet(), brew = false, npm = true, node = 24, powershell = true, winget = true)
  private fun choose(id: String, tools: ToolsHere = all, at: Int = 0) = InstallShown.Choose(waysFor(id, tools), at)
  private fun ran(run: InstallRun, id: String = "claude") = InstallShown.Ran(InstallOf(1, run, MAKER_COMMANDS.getValue(id).first()))
  private fun end(run: InstallRun, name: String = "Claude Code", signIn: Boolean = true, on: Boolean = true) = installEnd(run, name, "2.1.327", "/Users/me", signIn, true, on)

  private val calls = ArrayList<String>()
  private val actions = InstallWindowActions(
    pick = { calls += "pick $it" }, run = { calls += "run" }, look = { calls += "look" }, close = { calls += "close" }, act = { action, _ -> calls += action.name }, browse = { calls += it },
  )

  private fun ComposeUiTest.show(name: String, shown: InstallShown, end: InstallEnd? = null, mode: KitMode = KitMode.Light) {
    val kit = kitValues(mode, base = 13)
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
          Box(Modifier.width(INSTALL_WIDTH.dp).testTag("install")) {
            InstallBody(name, shown, end, actions, if (shown is InstallShown.Ran && shown.install.command != null) ({ Box(Modifier.fillMaxWidth().height(64.dp).background(kit.colors.surfaceFrame)) }) else null)
          }
        }
      }
    }
    waitForIdle()
  }

  @Test
  fun `Cancel has the focus, Enter does not run, and Tab reaches Run`() = runComposeUiTest {
    show("Claude Code", choose("claude"))
    onNodeWithContentDescription("Cancel").assertIsFocused()
    onNodeWithTag("install").performKeyInput { pressKey(Key.Enter) }
    runOnIdle { assertEquals(listOf("close"), calls) }
    onNodeWithTag("install").performKeyInput { pressKey(Key.Tab) }
    onNodeWithContentDescription("Run").assertIsFocused()
    onNodeWithTag("install").performKeyInput { pressKey(Key.Enter) }
    runOnIdle { assertEquals(listOf("close", "run"), calls) }
  }

  @Test
  fun `the command, its page and what it does are shown, and another way is picked`() = runComposeUiTest {
    show("Codex", choose("codex", all.copy(npm = false, node = null)))
    for (text in listOf(
      "curl -fsSL https://chatgpt.com/codex/install.sh | sh", "· read on ${j3.agents.COMMANDS_READ_ON}", "npm, because it was not found", "The command. j3 downloads nothing and adds nothing to it.",
      "Downloads a script from chatgpt.com and runs it at once. You do not see the script first. It can add a line to your shell's settings.",
      "At the end it asks “Start Codex now?”. Answer n: j3 goes on by itself.",
    )) onNodeWithText(text).assertExists()
    onNodeWithText("Homebrew").performClick()
    onNodeWithContentDescription("github.com/openai/codex").performClick()
    onNodeWithContentDescription("How to install").performClick()
    onNodeWithContentDescription("Copy command").assertExists()
    runOnIdle { assertEquals(listOf("pick 1", "https://github.com/openai/codex", "HOW_TO_INSTALL"), calls) }
  }

  @Test
  fun `on Windows the maker's commands for it are shown, with the day they were read`() {
    runComposeUiTest {
      show("Claude Code", choose("claude", windows))
      for (text in listOf("irm https://claude.ai/install.ps1 | iex", "· read on 2026-12-26", "Anthropic recommends this way. Claude Code then updates itself.")) onNodeWithText(text).assertExists()
      onNodeWithText("WinGet").performClick()
      runOnIdle { assertEquals(listOf("pick 1"), calls) }
    }
    runComposeUiTest {
      show("Claude Code", choose("claude", windows, at = 1))
      for (text in listOf("winget install Anthropic.ClaudeCode", "Claude Code does not update itself this way.")) onNodeWithText(text).assertExists()
    }
    runComposeUiTest {
      show("Codex", choose("codex", windows.copy(npm = false, node = null)))
      for (text in listOf("npm, because it was not found", "At the end it asks “Start Codex now?”. Answer n: j3 goes on by itself.")) onNodeWithText(text).assertExists()
    }
  }

  @Test
  fun `a press that did not begin is said, and Run waits while it has no answer`() = runComposeUiTest {
    var shown by mutableStateOf(choose("claude"))
    val kit = kitValues(KitMode.Light, base = 13)
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit) { InstallBody("Claude Code", shown, null, actions) }
      }
    }
    shown = shown.copy(pressed = true)
    waitForIdle()
    onNodeWithContentDescription("Run").performClick()
    runOnIdle { assertEquals(emptyList<String>(), calls) }
    shown = shown.copy(pressed = false, refused = InstallStart.IN_USE)
    onNodeWithText("Claude Code is in use. Press Run again when it has finished.").assertExists()
    shown = shown.copy(refused = InstallStart.CHANGING)
    onNodeWithText("Another update or install of Claude Code runs.").assertExists()
  }

  @Test
  fun `no tool for any way`() = runComposeUiTest {
    val none = waysFor("gemini", all.copy(brew = false, npm = false, node = null)).left
    show("Gemini CLI", InstallShown.NoTools(none))
    for (text in listOf("Gemini CLI is installed with npm or with Homebrew. Neither was found on this computer.", "Comes with Node.js, version 20 or newer.")) onNodeWithText(text).assertExists()
    onNodeWithContentDescription("nodejs.org").performClick()
    onNodeWithContentDescription("brew.sh").performClick()
    onNodeWithContentDescription("Look again").performClick()
    onNodeWithContentDescription("Close").performClick()
    runOnIdle { assertEquals(listOf("https://nodejs.org", "https://brew.sh", "look", "close"), calls) }
  }

  @Test
  fun `each end has its buttons`() {
    val ends = listOf(
      Triple(InstallRun.Installed("2.1.357", false, true, 0), true, listOf("Close", "Sign in…")),
      Triple(InstallRun.Installed("2.1.357", false, false, 0), false, listOf("Close", "Turn on", "Sign in…")),
      Triple(InstallRun.Installed("2.1.290", true, true, 0), true, listOf("Close", "Update")),
      Triple(InstallRun.NotThere(0), true, listOf("How to install", "Close", "Locate…")),
      Triple(InstallRun.NotThere(1), true, listOf("How to install", "Close", "Try again")),
      Triple(InstallRun.Unseen(true), true, listOf("Close", "It has ended")),
      Triple(InstallRun.Running(true), true, listOf("Close")),
    )
    for ((run, on, buttons) in ends) runComposeUiTest {
      calls.clear()
      val said = end(run, on = on)
      show("Claude Code", ran(run), said)
      if (said == null) onNodeWithText("This is the maker's own command. j3 types nothing after it: if it asks something, answer it here.").assertExists()
      else onNodeWithText(said.line).assertExists()
      for (button in buttons) onNodeWithContentDescription(button).performClick()
      runOnIdle { assertEquals(buttons.size, calls.size, "$run: $calls") }
      assertEquals(1, calls.count { it == "close" })
    }
  }

  /** The states of the board, for the eye: with `J3_SETTINGS_SHOTS=1`. */
  @Test
  fun `pictures of V13 and V14`() {
    val states = listOf(
      Triple("v13-1-three-ways", "Claude Code" to choose("claude"), null),
      Triple("v13-2-another-way", "Claude Code" to choose("claude", at = 1), null),
      Triple("v13-3-one-missing", "Codex" to choose("codex", all.copy(npm = false, node = null)), null),
      Triple("v13-4-no-tool", "Gemini CLI" to InstallShown.NoTools(waysFor("gemini", all.copy(brew = false, npm = false, node = null)).left), null),
      Triple("v14-1-runs", "Claude Code" to ran(InstallRun.Running(true)), null),
      Triple("v14-2-installed", "Claude Code" to ran(InstallRun.Installed("2.1.357", false, true, 0)), end(InstallRun.Installed("2.1.357", false, true, 0))),
      Triple("v14-3-failed", "Claude Code" to ran(InstallRun.NotThere(1)), end(InstallRun.NotThere(1))),
      Triple("v14-4-not-found", "Claude Code" to ran(InstallRun.NotThere(0)), end(InstallRun.NotThere(0))),
    )
    for (mode in listOf(KitMode.Light, KitMode.Dark)) for ((file, what, end) in states) runComposeUiTest {
      show(what.first, what.second, end, mode)
      val bounds = onNodeWithTag("install").getBoundsInRoot()
      capturePanel("install", "$file-${mode.name.lowercase()}", INSTALL_WIDTH, (bounds.bottom - bounds.top).value.toInt(), "settings")
    }
  }
}
