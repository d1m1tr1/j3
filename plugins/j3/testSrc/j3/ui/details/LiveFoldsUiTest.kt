package j3.ui.details

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.sessions.LiveEntry
import j3.sessions.LiveKind
import j3.sessions.LiveProvider
import j3.sessions.LiveWorkState
import j3.sessions.Owner
import j3.sessions.ThreadSession
import j3.threads.ThreadStore
import j3.ui.kit.LocalPanelShowing
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.runJ3ComposeUiTest
import j3.withTempHome
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.StandardOpenOption

/** The fold of a command's output reads its file only while it can be seen (#80). */
@OptIn(ExperimentalTestApi::class)
class LiveFoldsUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      androidx.compose.ui.graphics.ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() = awaitSwingTimers()

  @Test
  fun `a fold in a window that is not on screen reads nothing, and reads on when it is`() = withTempHome { home ->
    agentTest { background ->
      val file = Files.createDirectories(home.toRealPath().resolve("-p/s-1/tasks")).resolve("b1.output")
      Files.writeString(file, "one\n")
      val store = ThreadStore()
      val session = ThreadSession(store.create("/tmp", "replay", null, "Fold").id, store, AgentDefinitions.replay, background)
      val entry = LiveEntry("bg-a", "b1", LiveKind.COMMAND, LiveProvider.CLAUDE, Owner(1, "s-1"), "sleep 60", "sleep 60", 0, outputPath = file.toString())
      val item = liveItem(entry, LiveWorkState(listOf(entry)), turnRuns = false, queued = false, agentAlive = true, now = 0)
      val showing = mutableStateOf(true)
      runJ3ComposeUiTest {
        setContent {
          CompositionLocalProvider(LocalPanelShowing provides showing) { BasicText("read: " + rememberOutput(item, session)?.lines.orEmpty().joinToString(",")) }
        }
        fun reads(text: String) = onAllNodesWithText("read: $text").fetchSemanticsNodes().size == 1
        waitUntil(timeoutMillis = 10_000) { mainClock.advanceTimeBy(FOLD_READ_MS); reads("one") }
        showing.value = false
        waitForIdle()
        Files.writeString(file, "two\n", StandardOpenOption.APPEND)
        repeat(5) { mainClock.advanceTimeBy(FOLD_READ_MS); Thread.sleep(50); waitForIdle() }
        assertEquals(true, reads("one"))
        showing.value = true
        waitUntil(timeoutMillis = 10_000) { mainClock.advanceTimeBy(FOLD_READ_MS); reads("one,two") }
      }
    }
  }
}
