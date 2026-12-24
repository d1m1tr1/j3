package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.agents.AgentDefinitions
import j3.agents.AgentGate
import j3.agents.AgentLooks
import j3.agents.FileMark
import j3.agents.GateHeld
import j3.agents.InstalledProgram
import j3.agents.Offer
import j3.agents.ProgramFound
import j3.agents.Readiness
import j3.agents.agentTest
import j3.sessions.RefusedModel
import j3.sessions.ThreadSession
import j3.settings.AgentNotices
import j3.settings.UpdateEnd
import j3.settings.UpdateRun
import j3.settings.VersionNotice
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.capturePanel
import j3.ui.kit.kitValues
import j3.ui.kit.testTheme
import j3.withTempHome
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/** The line about versions over the box, drawn (#90, Task 16). */
@OptIn(ExperimentalTestApi::class)
class VersionLineUiTest {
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

  private fun ready(id: String = "claude", updates: Boolean = true) = Readiness(id, ProgramFound.There(InstalledProgram(id, "/b/$id", "/b/$id", FileMark("/b/$id", 1, 1), false, false)), "2.1.352", null, null, updates)
  private val out = VersionLineFacts("claude", "Claude Code", "t", VersionNotice("claude", "2.1.357", "2.1.352", "t", stable = false), ready = ready())
  private val runs = VersionLineFacts("claude", "Claude Code", "t", end = UpdateEnd("claude", "2.1.352", "2.1.357", UpdateEnd.Kind.RUNS), run = UpdateRun.Running(terminalShown = false), ready = ready())

  @Test
  fun `the lines at 720 and at 320, with their links`() {
    val lines = listOf(
      out, out.copy(held = GateHeld(2)), runs, runs.copy(end = UpdateEnd("claude", "2.1.352", "2.1.357", UpdateEnd.Kind.FAILED, exit = 1, program = (ready().found as ProgramFound.There).program)),
      out.copy(refusedModel = RefusedModel("claude", "claude-opus-5-6", "Opus 5.5")),
    ).map { versionLine(it)!! }
    for (mode in listOf(KitMode.Light, KitMode.Dark)) for ((width, height) in listOf(720 to 260, 320 to 420)) runComposeUiTest {
      val did = ArrayList<String>()
      val kit = kitValues(mode, base = 13)
      setContent {
        JewelTheme(testTheme(kit), swingCompatMode = false) {
          CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
            Column(Modifier.size(width.dp, height.dp).background(kit.colors.surfaceIsland).testTag("lines").padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
              for (line in lines) VersionStrip(line, { link, _ -> did += link.name }) { did += "hide ${it.hide}" }
            }
          }
        }
      }
      capturePanel("lines", "versions-$width-${mode.name.lowercase()}", width, height, "settings")
      onNodeWithContentDescription("Try again. Runs: claude update").performClick()
      onAllNodesWithText("Open terminal")[0].performClick()
      onAllNodesWithText("Update")[0].performClick()
      // Dim: a press does nothing.
      onAllNodesWithText("Update")[1].performClick()
      onNodeWithContentDescription("Hide").performClick()
      runOnIdle { assertEquals(listOf("TRY_AGAIN", "OPEN_TERMINAL", "UPDATE", "hide END"), did) }
      val words = onNodeWithText("Claude Code 2.1.357 is out. You have 2.1.352.").getBoundsInRoot()
      val update = onAllNodesWithText("Update")[0].getBoundsInRoot()
      if (width == 320) assertTrue(update.top >= words.bottom, "$words $update") else assertTrue(update.top < words.bottom && update.left > words.right, "$words $update")
      assertEquals(lines.size, onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)).fetchSemanticsNodes().size)
    }
  }

  /** The box, the queue and the line are the real ones over a thread with a real queue. The conversation is a list with the card of the request at its end, which follows as the real one does. */
  @Test
  fun `a notice, a queue and an approval at once leave Deny and the box in sight at 320, and x gives the focus back`() = withTempHome { home ->
    agentTest { scope ->
      val store = ThreadStore()
      val agent = AgentDefinitions.replay
      val id = store.create(home.toString(), "replay", null, "Totals").id
      val session = ThreadSession(id, store, agent, scope)
      val notices = AgentNotices(scope, { AgentLooks(home.resolve("looks.json"), { 1L }, {}) }) { "2.1.352" }
      val versions = ThreadVersions(notices, MutableStateFlow(mapOf("replay" to ready("replay"))), MutableStateFlow(emptyMap()), MutableStateFlow(emptyMap()), AgentGate()) { _, _, _ -> }
      val model = ChatViewModel(id, store, session, "Claude Code", agent.modes, scope, versions = versions).loaded()
      session.send("count")
      notices.sent("replay", id)
      notices.offered("replay", Offer.Newer("2.1.357"), "2.1.352")
      withTimeout(10_000) { model.versionLine.first { it != null } }
      val command = "./bazel.cmd test //plugins/j3:j3-tests_test"
      val card = ApprovalCard("Run the tests", "Ask before running commands", command, listOf(ApprovalButton("allow", "Allow once", true), ApprovalButton("deny", "Deny", false)), null, pieces = visiblePieces(command))
      runComposeUiTest {
        val kit = kitValues(KitMode.Light, base = 13)
        setContent {
          JewelTheme(testTheme(kit), swingCompatMode = false) {
            CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
              val state by model.state.collectAsState()
              val list = rememberLazyListState()
              val follow = remember { ListFollow(list) }
              val rows = if (state.openRequests > 0) 21 else 20
              LaunchedEffect(rows) { list.scrollToItem(rows - 1, Int.MAX_VALUE / 2) }
              KeepsEnd(list, follow) { rows - 1 }
              Column(Modifier.size(320.dp, 560.dp).testTag("chat").background(kit.colors.surfaceIsland).padding(12.dp)) {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list) {
                  items(20) { BasicText("A line of the reply") }
                  if (rows > 20) item { ApprovalPanel(card, true, null) {} }
                }
                Composer(state, model)
              }
            }
          }
        }
        waitForIdle()
        onNode(hasSetTextAction()).requestFocus()
        session.start("two-asks")
        waitUntil(timeoutMillis = 15_000) { store.get(id)?.state == ThreadState.WAITING && model.state.value.openRequests > 0 }
        session.submit("Then add it to the changelog.")
        waitUntil(timeoutMillis = 10_000) { model.state.value.queued.size == 1 }
        waitForIdle()
        capturePanel("chat", "notice-queue-approval-320", 320, 560, "settings")
        val box = onNode(hasSetTextAction()).getBoundsInRoot()
        val line = onNodeWithText("Claude Code 2.1.357 is out. You have 2.1.352.", substring = true).getBoundsInRoot()
        assertTrue(box.bottom <= 560.dp && box.bottom - box.top >= 16.dp, "$box")
        assertTrue(line.bottom <= box.top, "$line over $box")
        val deny = onAllNodesWithText("Deny").fetchSemanticsNodes()
        assertTrue(deny.isNotEmpty(), "no button to refuse")
        assertTrue(deny.last().boundsInRoot.let { it.height > 8 && it.top >= 0 && it.bottom <= line.top.value }, "${deny.last().boundsInRoot} over $line")
        // By the keyboard: the line goes, and the box has the focus.
        onNodeWithContentDescription("Hide until the next version").requestFocus()
        onNodeWithContentDescription("Hide until the next version").performKeyInput { pressKey(Key.Enter) }
        waitUntil(timeoutMillis = 10_000) { model.versionLine.value == null }
        waitForIdle()
        onNode(hasSetTextAction()).assertIsFocused()
      }
      session.stop()
      delay(50)
    }
  }
}
