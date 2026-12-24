package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.agents.ModelChoice
import j3.agents.ToolStatus
import j3.threads.TranscriptItem
import j3.permissions.PermissionMode
import j3.ui.kit.ComposerWell
import j3.ui.kit.Kit
import j3.ui.kit.KitMode
import j3.ui.kit.KitSpace.dp as S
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
class ComposerKitUiTest {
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

  private val state = ChatState(
    title = "Keyboard shortcuts", items = emptyList(), blocks = emptyList(), running = false, canSend = true,
    models = listOf(ModelChoice("opus", "Opus 5.5"), ModelChoice("sonnet", "Sonnet 4.6"), ModelChoice("haiku", "Haiku 4.5")) +
      (1..6).map { ModelChoice("other-$it", "Other $it") },
    modelId = "opus", agentName = "Claude Code", agentNames = listOf("Claude Code"),
    permissionMode = PermissionMode.AUTO, permissionModes = listOf(PermissionMode.AUTO),
    efforts = listOf(ModelChoice("low", "Low"), ModelChoice("medium", "Medium"), ModelChoice("high", "High")), effortId = "medium",
  )

  @Composable
  private fun Panel(mode: KitMode, base: Int, width: Int, height: Int, content: @Composable () -> Unit) {
    val kit = kitValues(mode, base)
    JewelTheme(testTheme(kit), swingCompatMode = false) {
      CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
        Column(
          Modifier.size(width.dp, height.dp).background(Kit.colors.surfaceIsland).testTag("sample").padding(S.s3),
          verticalArrangement = Arrangement.spacedBy(S.s3),
        ) { content() }
      }
    }
  }

  @Test
  fun theProcessButtonRevealsTheCallAndLeavesWhenItEnds() = runComposeUiTest {
    val start = TranscriptItem.UserMessage("u", "test")
    val call = TranscriptItem.ToolCall("tool", "Terminal", "execute", ToolStatus.RUNNING, startedAt = System.currentTimeMillis() - 5000,
                                       command = "./tests.cmd --module intellij.j3.tests")
    var status by mutableStateOf(ToolStatus.RUNNING)
    var shown: String? = null
    setContent {
      Panel(KitMode.Dark, 13, 540, 160) {
        RunningPanel(runningLines(liveProcesses(listOf(start, call.copy(status = status)), true), emptyList(), turnRuns = true, queued = false), RunningActions(show = { shown = it }))
      }
    }
    // The heading folds the block, and the line's buttons come with the focus on it.
    val line = "Current turn, ./tests.cmd --module intellij.j3.tests"
    val show = "Show in chat: current turn, ./tests.cmd --module intellij.j3.tests"
    onNodeWithContentDescription("Running now · 1, expanded").performClick()
    onNodeWithContentDescription(line, substring = true).assertDoesNotExist()
    onNodeWithContentDescription("Running now · 1, collapsed").performClick()
    // At rest it is there for the Tab key, and out of sight.
    onNodeWithContentDescription(show).onParent().assert(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(ButtonsAtRest))
    onNodeWithContentDescription(line, substring = true).requestFocus()
    onNodeWithContentDescription(show).performClick()
    runOnIdle {
      assertEquals("tool", shown)
      status = ToolStatus.DONE
    }
    onNodeWithContentDescription(show).assertDoesNotExist()
    onNodeWithContentDescription("Running now", substring = true).assertDoesNotExist()
  }

  @Test
  fun currentWorkScrollsIndependentlyOfHistoryAndQueue() = runComposeUiTest {
    val commands = (1..9).map { ForegroundProcess("task$it", "build --target module-$it", null) }
    val queued = j3.sessions.QueuedMessage("m", "Check the screenshots next.")
    val live = listOf("x", "y").map {
      j3.sessions.LiveEntry(it, it, j3.sessions.LiveKind.COMMAND, j3.sessions.LiveProvider.CLAUDE, j3.sessions.Owner(1, "s"), "make $it", "make $it", 0)
    }
    var details = false
    var stopped = false
    setContent {
      Panel(KitMode.Dark, 13, 660, 420) {
        androidx.compose.foundation.lazy.LazyColumn(Modifier.height(140.dp).testTag("history")) {
          items(40) { BasicText("Completed step $it", modifier = Modifier.padding(S.s1), style = j3.ui.kit.Kit.type.body.copy(color = j3.ui.kit.Kit.colors.inkMuted)) }
        }
        RunningPanel(runningLines(commands, live, turnRuns = false, queued = false), RunningActions(details = { details = true }, stopBackground = { stopped = it == listOf("x", "y") }))
        QueuePanel(listOf(queued), answerable = true, running = true, {}, {}, {})
      }
    }
    val header = onNodeWithText("Running now · 11")
    val queue = onNodeWithText(queued.text)
    val before = header.getBoundsInRoot()
    val bottom = queue.getBoundsInRoot()
    onNodeWithTag("history").performScrollToIndex(24)
    assertEquals(before, header.getBoundsInRoot())
    val history = onNodeWithText("Completed step 24").getBoundsInRoot()
    onNodeWithTag("running-processes").performScrollToIndex(8)
    assertEquals(history, onNodeWithText("Completed step 24").getBoundsInRoot())
    assertEquals(bottom, queue.getBoundsInRoot())
    capturePanel("sample", "running-history", 660, 420)
    onNodeWithContentDescription("Background, 2 commands, running").requestFocus()
    onNodeWithContentDescription("Details: background, 2 commands").performClick()
    onNodeWithContentDescription("Stop: background, 2 commands").performClick()
    runOnIdle { assertTrue(details && stopped) }
  }

  @Test
  fun locationOffersWaitForAClickAndShowStaleTargets() = runComposeUiTest {
    val ref = j3.threads.SelectionRef("src/App.kt", 12, 18)
    val notice = TranscriptItem.Notice("where", "src/App.kt · 12–18", false, location = ref, locationRevision = "saved")
    var available by mutableStateOf(true)
    val opened = mutableListOf<String>()
    setContent {
      Panel(KitMode.Light, 13, 540, 240) {
        for (view in listOf("source", "diff", "diagram")) {
          FileNoticeRow(notice.copy(locationView = view), view != "source" || available) { opened += view }
        }
      }
    }
    runOnIdle { assertTrue(opened.isEmpty()) }
    val source = "Open ${notice.text} in the editor"
    onNodeWithContentDescription(source).performClick()
    onNodeWithContentDescription("Open the diff for ${notice.text}").performClick()
    onNodeWithContentDescription("Open the diagram for ${notice.text}").performClick()
    runOnIdle {
      assertEquals(listOf("source", "diff", "diagram"), opened)
      available = false
    }
    onNodeWithContentDescription(source).assertDoesNotExist()
    onNodeWithText("Location unavailable").assertExists()
  }

  @Test
  fun queueActionsWrapAndStayUsableAtLargeText() = runComposeUiTest {
    val events = mutableListOf<String>()
    val message = j3.sessions.QueuedMessage("m", "Also check the list of files and the keyboard shortcuts.")
    var compact by mutableStateOf(true)
    setContent {
      Panel(if (compact) KitMode.Dark else KitMode.Light, if (compact) 18 else 13, if (compact) 260 else 580, 240) {
        QueuePanel(listOf(message), answerable = true, running = true,
                   { events.add("send $it") }, { events.add("edit $it") }, { events.add("remove $it") })
      }
    }
    onNodeWithContentDescription("You, ${message.text}", substring = true).performClick()
    val label = onNodeWithText(message.text)
    val send = onNodeWithText("Send now")
    onNodeWithText("Send now can stop the current turn.").assertExists()
    capturePanel("sample", "queue-compact", 260, 240)
    assertTrue(send.getBoundsInRoot().top >= label.getBoundsInRoot().bottom)
    send.performClick()
    onNodeWithText("Edit").performClick()
    onNodeWithText("Remove").performClick()
    runOnIdle {
      assertEquals(listOf("send m", "edit m", "remove m"), events)
      compact = false
    }
    onNodeWithText("Send now can stop the current turn.").assertExists()
    capturePanel("sample", "queue-wide", 580, 240)
    assertTrue(send.getBoundsInRoot().top >= label.getBoundsInRoot().bottom)
  }

  @Test
  fun theQueueSaysWhyTheAgentTakesNoneYet() = runComposeUiTest {
    var hold by mutableStateOf<j3.sessions.QueueHold?>(null)
    setContent {
      Panel(KitMode.Dark, 13, 580, 240) {
        QueuePanel(listOf(j3.sessions.QueuedMessage("m", "next")), answerable = true, running = true, {}, {}, {}, head = queueHead(hold, null, emptyMap(), null, "Codex"))
      }
    }
    val words = "This agent can’t take messages until the turn ends."
    onNodeWithText(words).assertDoesNotExist()
    runOnIdle { hold = j3.sessions.QueueHold.AGENT_TAKES_NONE }
    onNodeWithText(words).assertExists()
  }

  @Test
  fun lightComposer() = composer(KitMode.Light)

  @Test
  fun darkComposer() = composer(KitMode.Dark)

  private fun composer(mode: KitMode) = runComposeUiTest {
    var narrow by mutableStateOf(false)
    var running by mutableStateOf(false)
    val events = mutableListOf<String>()
    val prefix = mode.name.lowercase()
    val card = StartCard("Continue “working to 0.2.0”", "Continue with recent messages and a copy of the active notes", true)
    setContent {
      Panel(mode, if (narrow) 18 else 13, if (narrow) 240 else 660, if (narrow) 540 else 300) {
        if (!running) FormHead("What should the agent do in j3?", null)
        ComposerWell(
          field = {
            BasicText(
              if (running) "Queue a message. ⌘↵ steers now" else "Check the keyboard shortcuts in the new composer.",
              Modifier.testTag("field"), style = Kit.type.chat.copy(color = if (running) Kit.colors.inkMuted else Kit.colors.ink),
            )
          },
          bar = {
            ComposerToolbar(
              attach = { IconBox("Attach", { events += "attach" }) { plusGlyph(it) } },
              mode = {
                QuietButton("Mode", { events += "mode" }) {
                  BasicText("Auto", style = Kit.type.body.copy(color = Kit.colors.ink))
                  j3.ui.Chevron(Kit.colors.inkMuted)
                }
              },
              model = {
                ComposerModelButton(state, "Model") { events += "model" }
              },
              actions = {
                if (running) {
                  QuietButton("Send now", { events += "steer" }) { BasicText("Steer", style = Kit.type.body.copy(color = Kit.colors.ink)) }
                  ComposerAction(j3.ui.kit.RoundKind.Stop, "Stop", true) { events += "stop" }
                }
                else StartButton(true) { events += "start" }
              },
            )
          },
          modifier = Modifier.testTag("well"),
        )
        if (!running) StartFromCards(listOf(card to { events += "continue" }))
      }
    }
    capturePanel("sample", "$prefix-composer", 660, 300)
    val well = onNodeWithTag("well").getBoundsInRoot()
    val field = onNodeWithTag("field").getBoundsInRoot()
    val attach = onNodeWithContentDescription("Attach")
    val start = onNodeWithContentDescription("Start")
    assertEquals(S.s4, field.left - well.left)
    assertEquals(S.s3, field.top - well.top)
    assertEquals(S.s6, start.getBoundsInRoot().top - field.bottom)
    assertEquals(S.s4, well.right - start.getBoundsInRoot().right)
    attach.performClick()
    runOnIdle { narrow = true }
    capturePanel("sample", "$prefix-composer-narrow", 240, 540)
    val box = onNodeWithTag("well").getBoundsInRoot()
    val controls = listOf(attach, onNodeWithText("Auto"), onNodeWithText("Opus 5.5 · Medium"), start)
    val bounds = controls.map { it.getBoundsInRoot() }
    for ((i, rect) in bounds.withIndex()) {
      assertTrue(rect.right > rect.left && rect.bottom > rect.top && rect.left >= box.left && rect.right <= box.right, "$rect in $box")
      for (prior in bounds.take(i)) assertTrue(rect.top >= prior.bottom || rect.left >= prior.right, "$prior before $rect")
    }
    assertTrue(bounds.last().top >= bounds.first().bottom)
    controls[1].performClick()
    controls[2].performClick()
    start.requestFocus()
    start.performKeyInput { pressKey(Key.Enter) }
    onNodeWithText(card.title).performClick()
    runOnIdle {
      assertEquals(listOf("attach", "mode", "model", "start", "continue"), events)
      running = true
    }
    capturePanel("sample", "$prefix-composer-running", 240, 540)
    val stop = onNodeWithContentDescription("Stop")
    val steer = onNodeWithText("Steer")
    val stopRect = stop.getBoundsInRoot()
    assertEquals(kitValues(mode, 18).size.controlH.dp, stopRect.right - stopRect.left)
    assertTrue(stopRect.left >= steer.getBoundsInRoot().right)
    steer.performClick()
    stop.performClick()
    runOnIdle { assertEquals(listOf("steer", "stop"), events.takeLast(2)) }
  }

  @Test
  fun lightPicker() = picker(KitMode.Light)

  @Test
  fun darkPicker() = picker(KitMode.Dark)

  private fun picker(mode: KitMode) = runComposeUiTest {
    val picked = mutableListOf<String>()
    setContent {
      Panel(mode, 13, 324, 590) {
        PickerSections(state, emptyMap(), {}, { picked += it }, { picked += it }, {})
      }
    }
    capturePanel("sample", mode.name.lowercase() + "-composer-picker", 324, 590)
    onNodeWithText("Opus 5.5").assertIsSelected()
    onNodeWithText("Medium").assertIsSelected()
    onNode(hasSetTextAction()).performTextInput("sonn")
    onNodeWithText("Opus 5.5").assertDoesNotExist()
    onNodeWithText("Sonnet 4.6").performScrollTo().performClick()
    onNodeWithText("High").performScrollTo().performClick()
    runOnIdle { assertEquals(listOf("sonnet", "high"), picked) }
  }
}
