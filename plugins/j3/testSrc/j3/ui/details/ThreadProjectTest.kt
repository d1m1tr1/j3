package j3.ui.details

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.kitValues
import j3.ui.kit.testTheme
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class ThreadProjectTest {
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

  private val folder = "/work/j3"
  private val commands = listOf(
    CommandRow("Test", "make test", null), CommandRow("Build", "make build", null),
    CommandRow("Publish", "make publish", null), CommandRow("Watch", "make watch", 8),
  )
  private val project = Workspace(
    listOf(FactRow("Workspace", "Default", "· also in Team"), FactRow("Project", "j3", dot = 1),
           FactRow("Place", "This checkout"), FactRow("Folder", folder, style = FactStyle.PATH),
           FactRow("Holds", "Simulator"), FactRow("Waits for", "Test account")),
    folder, commands, checkoutBranch = "main",
  )

  @Test
  fun narrowLocationKeepsTheWorkspaceBelowThePath() = runComposeUiTest {
    setContent {
      val kit = kitValues(KitMode.Dark, 18)
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit) {
          Box(Modifier.width(240.dp)) { ThreadProject(project, DetailsActions()) }
        }
      }
    }
    val path = onNodeWithText(folder, useUnmergedTree = true).getBoundsInRoot()
    val workspace = onNodeWithText("Default", useUnmergedTree = true).getBoundsInRoot()
    org.junit.jupiter.api.Assertions.assertTrue(workspace.top >= path.bottom)
  }

  @Test
  fun commandsStayCompactAndRunningTerminalsRemainAccessible() = runComposeUiTest {
    val runs = mutableListOf<CommandRow>()
    val stops = mutableListOf<CommandRow>()
    val seen = mutableListOf<String>()
    val actions = DetailsActions(
      runCommand = { runs += it }, stopCommand = { stops += it }, openTerminal = { seen += "terminal" },
      showFolder = { seen += "folder" }, copyPath = { seen += "copy" },
    )
    setContent {
      val kit = kitValues(KitMode.Dark)
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit) {
          Box(Modifier.width(320.dp)) { ThreadProject(project, actions) { seen += "fold" } }
        }
      }
    }
    onNodeWithText("main").assertExists()
    onNodeWithText("Simulator").assertExists()
    onNodeWithText("Test account").assertExists()
    onNodeWithText("also in Team").assertExists()
    onNodeWithText("make test").assertDoesNotExist()
    onNodeWithContentDescription("Run Publish").assertDoesNotExist()
    onNodeWithContentDescription("Run Test").performClick()
    val stop = onNodeWithContentDescription("Stop Watch and close its terminal")
    stop.requestFocus()
    stop.performKeyInput { pressKey(Key.Enter) }
    onNodeWithContentDescription("Commands").performClick()
    onNodeWithText("make publish").assertExists()
    onNodeWithContentDescription("Run Publish").performClick()
    onNodeWithContentDescription("Hide commands").performClick()
    onNodeWithText("make publish").assertDoesNotExist()
    onNodeWithContentDescription("Open a terminal here").performClick()
    onNodeWithContentDescription("Show in Finder").performClick()
    onNodeWithContentDescription("Copy path").performClick()
    onNodeWithContentDescription("Works in, expanded").performClick()
    runOnIdle {
      assertEquals(listOf(commands[0], commands[2]), runs)
      assertEquals(listOf(commands.last()), stops)
      assertEquals(listOf("terminal", "folder", "copy", "fold"), seen)
    }
  }

  @Test
  fun aNarrowWorktreeKeepsItsWarningsAndCommandSetup() = runComposeUiTest {
    var clicks = 0
    val worktree = Workspace(
      listOf(FactRow("Project", "j3", dot = 1), FactRow("Place", "Worktree", "of j3"),
             FactRow("Branch", "feat/one", "from main · 2 ahead"), FactRow("Folder", folder, style = FactStyle.PATH)),
      folder, emptyList(), canSetUp = true, note = WORKTREE_GONE, problem = "Invalid configuration",
    )
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light, base = 18)) {
        Box(Modifier.width(216.dp)) { ThreadProject(worktree, DetailsActions(setUpCommands = { clicks++ })) }
      }
    }
    onNodeWithText("from main · 2 ahead").assertExists()
    onNodeWithText(WORKTREE_GONE).assertExists()
    onNodeWithText("Invalid configuration").assertExists()
    onNodeWithContentDescription("Project commands…").performClick()
    runOnIdle { assertEquals(1, clicks) }
  }
}
