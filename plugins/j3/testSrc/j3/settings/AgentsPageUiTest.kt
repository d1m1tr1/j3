package j3.settings

import androidx.compose.ui.test.onAllNodesWithText
import j3.agents.NodeHere
import j3.agents.AdapterState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.agents.Outcome
import j3.agents.OutcomeTone
import j3.agents.RowTone
import j3.agents.SHOW_IN_PICKERS
import j3.talk.Level
import j3.ui.kit.KitColor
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
class AgentsPageUiTest {
  companion object {
    @BeforeAll
    @JvmStatic
    fun startSkia() {
      ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() {
    awaitSwingTimers()
  }

  @Test
  fun light() = agents(KitMode.Light)

  @Test
  fun dark() = agents(KitMode.Dark)

  private fun agents(mode: KitMode) = runComposeUiTest {
    val rows = listOf(
      AgentsPageRow(
        "codex", "Codex", agentMark("codex", "Codex"), "Signed in · 0.94.0 → 0.95.0", RowTone.GOOD,
        listOf(RowAction(AgentButton.RUN_UPDATE, "Update", false, primary = true), RowAction(AgentButton.CONFIGURE, "Configure", false)),
        PickerSwitch(true, true), strong = "0.95.0", source = SourceLine("Found at ", "github.com", null, " · today"),
      ),
      AgentsPageRow(
        "claude", "Claude", agentMark("claude", "Claude"), "Found · not signed in", RowTone.ATTENTION,
        listOf(RowAction(AgentButton.SIGN_IN, "Sign in", false)), PickerSwitch(false, false),
      ),
      AgentsPageRow(
        "antigravity", "Antigravity", agentMark("antigravity", "Antigravity"), "Not installed", RowTone.DIM,
        listOf(RowAction(AgentButton.INSTALL, "How to install", true)), null,
      ),
    )
    val calls = mutableListOf<String>()
    val actions = AgentsPageActions(
      press = { row, button -> calls += "${row.id} $button" }, add = { calls += "add" }, dismiss = { calls += "dismiss" },
      flip = { calls += it.id }, checkAgain = { calls += "check" }, flipLook = { calls += "agents $it" }, flipJ3Look = { calls += "j3 $it" }, flipSuggest = { calls += "suggest $it" }, flipAntigravity = { calls += "antigravity $it" }, flipAdapters = { calls += "adapters $it" },
    )
    var tab by mutableStateOf(AgentTab.SETUP)
    var suggest by mutableStateOf(true)
    var stillAsks by mutableStateOf(true)
    var narrow by mutableStateOf(false)
    var editable by mutableStateOf(true)
    setContent {
      key(narrow) {
        val kit = kitValues(mode, base = if (narrow) 18 else 13)
        JewelTheme(testTheme(kit), swingCompatMode = false) {
          CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
            val width = if (narrow) 300 else 620
            Column(Modifier.size(width.dp, 720.dp).testTag("agents").background(kit.colors.surfaceIsland).padding(12.dp)) {
              AgentsPageContent(
                rows, 0, actions, editable,
                talk = listOf(TalkRow("j3", "j3", Level.ASK)), pickTalk = { _, setting, level -> calls += "$setting $level" },
                look = true, adapters = true, j3Look = false, suggest = suggest, stillAsks = stillAsks, steerAntigravity = true, tab = tab,
              )
            }
          }
        }
      }
    }
    val name = "agents-${mode.name.lowercase()}"
    capturePanel("agents", name, 620, 720, "settings")
    onNodeWithText(CHECK_AGAIN).performClick()
    onNodeWithContentDescription("Update").performClick()
    val picker = onNodeWithContentDescription("$SHOW_IN_PICKERS Codex")
    picker.requestFocus()
    picker.performKeyInput { pressKey(Key.Spacebar) }
    onNodeWithContentDescription("$SHOW_IN_PICKERS Claude").assertIsNotEnabled()
    runOnIdle { tab = AgentTab.UPDATES }
    capturePanel("agents", "$name-updates", 620, 720, "settings")
    onNodeWithContentDescription(LOOK_SETTING).performClick()
    onNodeWithContentDescription(J3_VERSIONS_SETTING).performClick()
    // Under the versions of the agents, as M6 has it, with what it costs. The note about open threads is there only when it is off and one is open.
    val open = "Claude Code threads that are open now stop asking when their agent starts again."
    assertTrue(onNodeWithText(LOOK_SETTING).getBoundsInRoot().bottom < onNodeWithText(ADAPTER_SETTING).getBoundsInRoot().top)
    assertTrue(onNodeWithText(ADAPTER_SETTING).getBoundsInRoot().bottom < onNodeWithText(SUGGEST_SETTING).getBoundsInRoot().top)
    onNodeWithContentDescription(ADAPTER_SETTING).performClick()
    assertTrue(onNodeWithText(SUGGEST_SETTING).getBoundsInRoot().bottom < onNodeWithText(J3_VERSIONS_SETTING).getBoundsInRoot().top)
    onNodeWithText(open, substring = true).assertDoesNotExist()
    onNodeWithContentDescription(SUGGEST_SETTING).performClick()
    assertTrue(onNodeWithText(SUGGEST_SETTING).getBoundsInRoot().bottom < onNodeWithText(STEER_ANTIGRAVITY_SETTING).getBoundsInRoot().top)
    onNodeWithContentDescription(STEER_ANTIGRAVITY_SETTING).performClick()
    runOnIdle { suggest = false }
    onNodeWithText(open, substring = true).assertExists()
    capturePanel("agents", "$name-suggest-off", 620, 720, "settings")
    runOnIdle { stillAsks = false }
    onNodeWithText(open, substring = true).assertDoesNotExist()
    runOnIdle { tab = AgentTab.ACCESS }
    capturePanel("agents", "$name-access", 620, 720, "settings")
    onNodeWithText("j3").assertExists()
    runOnIdle { tab = AgentTab.SETUP }
    // Who reviews is picked for each thread (#93): the page has no row for it.
    onNodeWithText("Reviewer").assertDoesNotExist()
    onNodeWithText("Automatic", substring = true).assertDoesNotExist()
    runOnIdle {
      assertEquals(listOf("check", "codex RUN_UPDATE", "codex", "agents false", "j3 true", "adapters false", "suggest false", "antigravity false"), calls)
      narrow = true
    }
    capturePanel("agents", "$name-narrow", 300, 720, "settings")
    val title = onNodeWithText("Codex").getBoundsInRoot()
    val update = onNodeWithContentDescription("Update").getBoundsInRoot()
    assertTrue(title.right > title.left && update.top >= title.bottom)
    runOnIdle { editable = false }
    picker.assertIsNotEnabled()
    onNodeWithContentDescription("Update").assertIsNotEnabled()
    onNodeWithText("How to install").performClick()
    runOnIdle { assertEquals("antigravity INSTALL", calls.last()) }
  }

  @Test
  fun eachTabKeepsItsOwnScrollPosition() = runComposeUiTest(effectContext = kotlinx.coroutines.test.StandardTestDispatcher()) {
    val kit = kitValues(KitMode.Dark)
    var tab by mutableStateOf(AgentTab.ACCESS)
    val projects = (1..6).map { TalkRow("/projects/$it", "Project $it", Level.ASK) }
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
          Column(Modifier.size(380.dp, 240.dp).testTag("viewport").background(kit.colors.surfaceIsland)) {
            AgentsPageContent(
              emptyList(), 0, AgentsPageActions(press = { _, _ -> }, add = {}, dismiss = {}),
              talk = projects, look = true, j3Look = true, tab = tab,
            )
          }
        }
      }
    }
    val first = onNodeWithText("Project 1")
    val top = first.getBoundsInRoot().top
    first.performMouseInput { moveTo(center); scroll(1f) }
    waitForIdle()
    assertTrue(first.getBoundsInRoot().top < top)
    val last = onNodeWithText("Project 6")
    last.performScrollTo().assertIsDisplayed()
    val offset = last.getBoundsInRoot().top
    capturePanel("viewport", "access-small", 380, 240, "settings")
    runOnIdle { tab = AgentTab.UPDATES }
    onNodeWithText(LOOK_SETTING).assertIsDisplayed()
    last.assertDoesNotExist()
    runOnIdle { tab = AgentTab.ACCESS }
    last.assertIsDisplayed()
    assertEquals(offset, last.getBoundsInRoot().top)
  }

  @Test
  fun `the switch that keeps the computer awake stands under the list, and says when it cannot be done`() {
    for (mode in listOf(KitMode.Light, KitMode.Dark)) runComposeUiTest {
      val calls = mutableListOf<Boolean>()
      var on by mutableStateOf(true)
      var cannot by mutableStateOf(false)
      val kit = kitValues(mode, base = 13)
      setContent {
        JewelTheme(testTheme(kit), swingCompatMode = false) {
          CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
            Column(Modifier.size(672.dp, 220.dp).testTag("agents").background(kit.colors.surfaceFrame).padding(12.dp)) {
              AgentsPageContent(emptyList(), 0, AgentsPageActions({ _, _ -> }, {}, {}, flipAwake = { calls += it }), awake = on, awakeCannot = cannot)
            }
          }
        }
      }
      assertTrue(onNodeWithText("Add agent…").getBoundsInRoot().bottom < onNodeWithText(AWAKE_SETTING).getBoundsInRoot().top)
      onNodeWithText("The screen can still turn off. Closing the lid still sleeps.").assertExists()
      val no = "This system does not let j3 do this."
      onNodeWithText(no).assertDoesNotExist()
      capturePanel("agents", "awake-on-${mode.name.lowercase()}", 672, 220, "settings")
      onNodeWithContentDescription(AWAKE_SETTING).performClick()
      runOnIdle { cannot = true }
      onNodeWithText(no).assertExists()
      capturePanel("agents", "awake-cannot-${mode.name.lowercase()}", 672, 220, "settings")
      // It is off: nobody asks for it.
      runOnIdle { on = false }
      onNodeWithText(no).assertDoesNotExist()
      capturePanel("agents", "awake-off-${mode.name.lowercase()}", 672, 220, "settings")
      onNodeWithContentDescription(AWAKE_SETTING).performClick()
      assertEquals(listOf(false, true), calls)
    }
  }

  @Test
  fun `the switch of the words about j3's tools is the second row of the card, as board R1 draws it`() {
    for (mode in listOf(KitMode.Light, KitMode.Dark)) runComposeUiTest {
      val calls = mutableListOf<Boolean>()
      var on by mutableStateOf(true)
      val kit = kitValues(mode, base = 13)
      setContent {
        JewelTheme(testTheme(kit), swingCompatMode = false) {
          CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
            Column(Modifier.size(708.dp, 280.dp).testTag("agents").background(kit.colors.surfaceFrame).padding(12.dp)) {
              AgentsPageContent(emptyList(), 0, AgentsPageActions({ _, _ -> }, {}, {}, flipRemind = { calls += it }), awake = true, remind = on)
            }
          }
        }
      }
      val note = "At the start of a session, and after a command that held up a turn for over 5 minutes, j3 tells the agent when to use its tools. This adds a few words to your message. You do not see them in the thread."
      onNodeWithText(note).assertExists()
      assertTrue(onNodeWithText("The screen can still turn off. Closing the lid still sleeps.").getBoundsInRoot().bottom < onNodeWithText(REMIND_SETTING).getBoundsInRoot().top)
      capturePanel("agents", "remind-on-${mode.name.lowercase()}", 708, 280, "settings")
      onNodeWithContentDescription(REMIND_SETTING).performClick()
      runOnIdle { on = false }
      capturePanel("agents", "remind-off-${mode.name.lowercase()}", 708, 280, "settings")
      onNodeWithContentDescription(REMIND_SETTING).performClick()
      assertEquals(listOf(false, true), calls)
    }
  }

  @Test
  fun searchRoutesToTheMatchingTab() {
    for ((term, tab) in listOf(
      "effort" to AgentTab.DEFAULTS, "message each other" to AgentTab.ACCESS,
      "updates" to AgentTab.UPDATES, "new threads" to AgentTab.DEFAULTS, "check for updates" to AgentTab.UPDATES,
      "suggestion" to AgentTab.UPDATES, "predict" to AgentTab.UPDATES, "tab" to AgentTab.UPDATES, "next prompt" to AgentTab.UPDATES, "adapter" to AgentTab.UPDATES, "npm" to AgentTab.UPDATES, "awake" to AgentTab.SETUP, "caffeinate" to AgentTab.SETUP,
    )) {
      assertTrue(SettingsPage.AGENTS in sectionsFor(term, SETTING_ENTRIES))
      assertEquals(tab, agentSearchTab(term))
    }
    assertEquals(null, agentSearchTab("  "))
    // Who reviews is no setting any more (#93).
    assertEquals(null, agentSearchTab("reviewer"))
    assertEquals(AgentTab.UPDATES, agentTabFor("agents.j3versions"))
    assertEquals(AgentTab.DEFAULTS, agentTabFor("agents.mode"))
  }

  @Test
  fun updateStripEscapesProgramOutputAndFollowsTheme() {
    val result = Outcome("<script>", "A & B", OutcomeTone.BAD)
    for (dark in listOf(false, true)) {
      val html = outcomeHtml(result, dark)
      assertTrue(html.contains("&lt;script&gt;") && html.contains("A &amp; B"))
      assertTrue(html.contains(String.format("#%06X", KitColor.Danger.of(dark))))
    }
  }

  @Test
  fun `A1 and A2 - the line of the adapter stands last, and its link is pressed`() {
    fun row(id: String, state: AdapterState) = AgentsPageRow(
      id, id, agentMark(id, id), "Ready · 2.1.358", RowTone.GOOD, listOf(RowAction(AgentButton.CONFIGURE, "Configure", false)), PickerSwitch(true, true),
      source = SourceLine("Installed by its own installer · newest version from ", "downloads.claude.ai", "https://downloads.claude.ai", " · checked 2m ago"), adapter = adapterLine("0.119.2", state),
    )
    val rows = listOf(row("claude", AdapterState.Failed("Could not download it: no network.")), row("codex", AdapterState.NeedsNode(NodeHere.Missing, 20)), row("other", AdapterState.Later), row("last", AdapterState.Ready()))
    for ((mode, width) in listOf(KitMode.Light to 620, KitMode.Dark to 620, KitMode.Light to 300)) runComposeUiTest {
      val calls = mutableListOf<String>()
      val kit = kitValues(mode, base = 13)
      setContent {
        JewelTheme(testTheme(kit), swingCompatMode = false) {
          CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
            Column(Modifier.size(width.dp, 720.dp).testTag("agents").background(kit.colors.surfaceIsland).padding(12.dp)) {
              // The links go on before the settings were read, as the pages of the vendors do.
              AgentsPageContent(rows, 0, AgentsPageActions(press = { _, _ -> }, add = {}, dismiss = {}, adapter = { row, link -> calls += "${row.id} $link" }), editable = false, look = true)
            }
          }
        }
      }
      capturePanel("agents", "adapter-line-${mode.name.lowercase()}-$width", width, 720, "settings")
      val failed = onNodeWithText("the download failed", substring = true).getBoundsInRoot()
      val sources = onAllNodesWithText("Installed by its own installer", substring = true)
      assertTrue(sources[0].getBoundsInRoot().bottom <= failed.top)
      onNodeWithContentDescription("Adapter 0.119.2 · the download failed. Could not download it: no network.").assertExists()
      onNodeWithText("Try again").performScrollTo().performClick()
      onNodeWithText("Get Node.js").performScrollTo().performClick()
      onNodeWithText("Download now").performScrollTo().performClick()
      runOnIdle { assertEquals(listOf("claude TRY_AGAIN", "codex GET_NODE", "other DOWNLOAD"), calls) }
    }
  }

  @Test
  fun `V11 - the installed agents and the others, and a switch that says why it is off`() {
    val catalog = j3.agents.AGENT_CATALOG
    fun row(id: String, version: String?, signedIn: Boolean? = null, hidden: Set<String> = emptySet(), install: InstallRun? = null): AgentsPageRow {
      val entry = catalog.first { it.id == id }
      val path = "/bin/$id"
      val cli = if (version == null) CliInfo(null, null, false) else CliInfo(path, version, false, updates = true, program = j3.agents.InstalledProgram(id, path, path, j3.agents.FileMark(path, 1, 1), false, false))
      return catalogPageRow(entry, if (id == "claude") "Claude Code" else entry.name, AgentCheck.Known(j3.agents.AgentState(version != null, null, signedIn, "")), cli, hidden, installs = true, install = install)
    }
    val rows = listOf(
      row("claude", "2.1.357", true), row("codex", "0.160.0"), row("opencode", "2.6.7", false), row("gemini", "0.74.1", hidden = setOf("gemini")),
      row("cursor", null), row("copilot", null), row("grok", null), row("antigravity", null, install = InstallRun.Running(terminalShown = false)),
    )
    for (mode in listOf(KitMode.Light, KitMode.Dark)) runComposeUiTest {
      val calls = mutableListOf<String>()
      var toOthers by mutableStateOf(false)
      var height by mutableStateOf(460)
      val kit = kitValues(mode, base = 13)
      setContent {
        JewelTheme(testTheme(kit), swingCompatMode = false) {
          CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
            Column(Modifier.size(620.dp, height.dp).testTag("agents").background(kit.colors.surfaceIsland).padding(12.dp)) {
              AgentsPageContent(rows, 0, AgentsPageActions(press = { row, button -> calls += "${row.id} $button" }, add = {}, dismiss = {}), look = true, toOthers = toOthers)
            }
          }
        }
      }
      capturePanel("agents", "v11-${mode.name.lowercase()}", 620, 460, "settings")
      onNodeWithText("Installed").assertExists()
      val installed = onNodeWithText("Gemini CLI").getBoundsInRoot()
      val head = onNodeWithText("Not installed").getBoundsInRoot()
      val other = onNodeWithText("Antigravity").getBoundsInRoot()
      assertTrue(installed.bottom <= head.top && head.bottom <= other.top)
      onNodeWithContentDescription("$SHOW_IN_PICKERS GitHub Copilot CLI. Install GitHub Copilot CLI first.").assertIsNotEnabled()
      onNodeWithContentDescription("$SHOW_IN_PICKERS Codex. Update Codex first.").assertIsNotEnabled()
      // A list that is longer than its window.
      runOnIdle { height = 260 }
      waitForIdle()
      runOnIdle { toOthers = true }
      waitForIdle()
      assertTrue(onNodeWithText("Not installed").getBoundsInRoot().top < head.top, "the page went to the others")
      onNodeWithText("Open terminal").performScrollTo().performClick()
      onNodeWithContentDescription("Install…").performScrollTo().performClick()
      runOnIdle { assertEquals(listOf("antigravity OPEN_TERMINAL", "copilot INSTALL_HERE"), calls) }
    }
  }
}
