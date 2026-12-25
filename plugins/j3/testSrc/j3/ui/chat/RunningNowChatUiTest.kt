package j3.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import j3.agents.agentTest
import j3.agents.AgentDefinitions
import j3.sessions.ThreadSession
import j3.threads.ThreadStore
import j3.ui.kit.CoroutineTickTimer
import j3.ui.kit.KitMode
import j3.ui.kit.LiveMotion
import j3.ui.kit.LocalKit
import j3.ui.kit.LocalMotion
import j3.ui.kit.MotionEnv
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.kitValues
import j3.ui.kit.runJ3ComposeUiTest
import j3.ui.kit.testTheme
import j3.withTempHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/**
 * Running now with the model of a thread and its work log (#74 Task 13): Replay plays what Claude Code sends for a command.
 * The whole [ChatView] needs the application, which unit tests have not; [Chat] joins the parts of it that Running now is wired to.
 */
@OptIn(ExperimentalTestApi::class)
class RunningNowChatUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      androidx.compose.ui.graphics.ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun timers() = awaitSwingTimers()

  private suspend fun ChatViewModel.await(what: (ChatState) -> Boolean): ChatState = withTimeout(10_000) { state.first(what) }

  private val command = "npm run build -- --watch"
  private lateinit var motion: LiveMotion

  private fun ComposeUiTest.names(part: String): List<String> =
    onAllNodes(hasContentDescription(part, substring = true)).fetchSemanticsNodes().map { it.config.getOrNull(SemanticsProperties.ContentDescription)!!.joinToString() }

  private fun ComposeUiTest.await(what: String, ms: Long = 15_000, done: () -> Boolean) = waitUntil(what, ms) { done() }

  /** The chat of a Replay thread that was sent [prompt], in a window in front with motion on. */
  private fun chat(prompt: String, question: suspend (String) -> Boolean = { true }, test: ComposeUiTest.(ChatViewModel, ThreadTabCalls) -> Unit) = withTempHome { home ->
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create(home.toString(), "replay", null, "New thread").id
      val session = ThreadSession(id, store, AgentDefinitions.replay, background)
      val model = ChatViewModel(id, store, session, "Replay", emptyList(), background, confirmStop = question).loaded()
      val calls = ThreadTabCalls()
      session.sentToAgent = { calls.sent += it }
      model.send(prompt)
      model.await { it.items.any { item -> item is j3.threads.TranscriptItem.ToolCall } }
      try {
        runJ3ComposeUiTest {
          setContent {
            val scope: CoroutineScope = androidx.compose.runtime.rememberCoroutineScope()
            val env = androidx.compose.runtime.remember { MotionEnv(LiveMotion(CoroutineTickTimer(scope)).also { motion = it }, androidx.compose.runtime.mutableStateOf(true)) }
            JewelTheme(testTheme(kitValues(KitMode.Dark)), swingCompatMode = false) {
              CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark), LocalMotion provides env, LocalAnnounce provides { calls.said += it }) {
                Chat(model, calls)
              }
            }
          }
          test(model, calls)
        }
      }
      finally {
        session.stop()
      }
    }
  }

  /** Past the 300 ms after which a mark begins to move. */
  private fun ComposeUiTest.settled() {
    mainClock.advanceTimeBy(600)
    waitForIdle()
  }

  private fun ComposeUiTest.marks(): Int = runOnIdle { motion.subscribers }

  @androidx.compose.runtime.Composable
  private fun Chat(model: ChatViewModel, calls: ThreadTabCalls) {
    val state by model.state.collectAsState()
    val foreground = liveProcesses(state.items, state.running)
    val pinned = shownInRunningNow(foreground, state.live.live)
    var revealed by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    val toggled = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateMapOf<String, Boolean>() }
    Column(Modifier.size(700.dp, 700.dp)) {
      for (block in state.blocks.filterIsInstance<ChatBlock.Activity>()) {
        val history = historyActivity(block, pinned, revealed)
        if (history.steps.isNotEmpty()) WorkLogView(history, open = true, onToggle = {}, elapsed = null, workDir = state.workDir, toggled = toggled, onOpenDiff = {}, pinned = pinned) {}
      }
      RunningNow(model, state, foreground, showBackground = { calls.details++ }, show = { calls.shown += it; revealed = it })
    }
  }

  private class ThreadTabCalls {
    val sent = java.util.concurrent.CopyOnWriteArrayList<String>()
    val shown = java.util.concurrent.CopyOnWriteArrayList<String>()
    var details = 0
    val said = java.util.concurrent.CopyOnWriteArrayList<String>()
  }

  @Test
  fun `a command of Claude Code goes from its line to Running now after 2 s, and never has a ring in both`() = chat("claude-command") { _, calls ->
    await("its line in the work log") { names("Running, $command").isNotEmpty() }
    assertEquals(emptyList<String>(), names("Current turn"), "not before 2 s")
    settled()
    assertEquals(1, marks(), "the ring of its line")
    await("Running now") { names("Current turn, $command").isNotEmpty() }
    assertEquals(emptyList<String>(), names("Running, $command"), "its line has left the work log")
    settled()
    assertEquals(2, marks(), "the heading's dot and the ring in Running now")
    assertEquals(listOf("Current turn, $command, running"), calls.said.toList())
    // Show in chat brings the line back, with the icon of its kind: its ring is in Running now.
    onNode(hasContentDescription("Current turn, $command", substring = true)).requestFocus()
    waitForIdle()
    onNode(hasContentDescription("Show in chat: current turn, $command")).performClick()
    await("the line in the chat again") { names("Running, $command").isNotEmpty() }
    assertTrue(names("Current turn, $command").isNotEmpty())
    // The pointer is on the line of Running now and holds its ring: a ring in the chat would be the second mark.
    settled()
    assertEquals(1, marks(), "the heading's dot alone")
  }

  @Test
  fun `Stop on the command line stops the turn, and the block goes`() = chat("claude-command") { model, calls ->
    await("Running now") { names("Current turn, $command").isNotEmpty() }
    onNode(hasContentDescription("Current turn, $command", substring = true)).requestFocus()
    waitForIdle()
    onNode(hasContentDescription("Stop: current turn, $command")).performClick()
    await("the turn has stopped") { !model.state.value.running }
    await("the block is gone") { names("Running now").isEmpty() }
    assertEquals("Current turn, $command, ended", calls.said.last())
  }

  @Test
  fun `Stop on the command line asks as the composer's does while subagents hold the turn`() {
    val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
    chat("claude-command-held", question = { asked += it; false }) { model, _ ->
      await("Running now") { names("Current turn, $command").isNotEmpty() }
      onNode(hasContentDescription("Current turn, $command", substring = true)).requestFocus()
      waitForIdle()
      onNode(hasContentDescription("Stop: current turn, $command")).performClick()
      await("the question") { asked.isNotEmpty() }
      assertEquals(1, asked.size)
      assertTrue(model.state.value.running, "Cancel keeps the turn")
    }
  }

  @Test
  fun `background work of the thread is one line, its Details asks for the group, and its Stop waits for the turn`() = chat("claude-command-held") { model, calls ->
    await("the background line") { names("Background, ").isNotEmpty() && names("Current turn, $command").isNotEmpty() }
    assertEquals(model.state.value.live.live.size, model.state.value.live.counts.let { it.commands + it.subagents })
    onNode(hasContentDescription("Background, ", substring = true)).requestFocus()
    waitForIdle()
    onNode(hasContentDescription("Details: background, ", substring = true)).performClick()
    waitForIdle()
    assertEquals(1, calls.details)
    assertTrue(names("Stop: background, ").single().endsWith("Stop the turn first"))
    val before = calls.sent.size
    onNode(hasContentDescription("Stop: background, ", substring = true)).performClick()
    settled()
    assertEquals(before, calls.sent.size, "nothing goes to the agent")
    assertTrue(model.state.value.live.live.all { it.state == j3.sessions.LiveState.RUNNING })
  }

  @Test
  fun `after the turn the background Stop asks the agent once, and the line says Stopping`() = chat("subagent") { model, calls ->
    await("the turn is over and the line stays") { !model.state.value.running && names("Background, ").isNotEmpty() }
    val before = calls.sent.size
    onNode(hasContentDescription("Background, ", substring = true)).requestFocus()
    waitForIdle()
    val stop = names("Stop: background, ").single()
    assertFalse(stop.endsWith("Stop the turn first"), stop)
    onNode(hasContentDescription(stop)).performClick()
    await("stopping") { calls.said.any { it.endsWith(", stopping") } }
    assertEquals(1, calls.said.count { it.endsWith(", stopping") })
    assertTrue(names("Background, ").single().endsWith(", stopping"))
    assertTrue(names("Stop: background, ").single().endsWith("Stopping…"))
    onNode(hasContentDescription("Stop: background, ", substring = true)).performClick()
    await("the message to the agent") { calls.sent.size > before }
    mainClock.advanceTimeBy(1_000)
    assertEquals(1, calls.sent.size - before, "${calls.sent}")
  }
}
