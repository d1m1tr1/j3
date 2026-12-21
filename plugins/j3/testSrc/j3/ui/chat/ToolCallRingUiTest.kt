package j3.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import j3.agents.ToolStatus
import j3.threads.TranscriptItem
import j3.ui.kit.KitMode
import j3.ui.kit.KitSelectionContainer
import j3.ui.kit.MotionRig
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.gapAt
import j3.ui.kit.kitColors
import j3.ui.kit.kitValues
import j3.ui.kit.motionFrames
import j3.ui.kit.motionSurface
import j3.ui.kit.passMs
import j3.ui.kit.phaseTo
import j3.ui.kit.pixelsOf
import j3.ui.kit.testTheme
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/** The ring of a tool call in the chat (#74 Task 7, board M1 and M4). */
@OptIn(ExperimentalTestApi::class)
class ToolCallRingUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      androidx.compose.ui.graphics.ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun timers() = awaitSwingTimers()

  private fun call(key: String, status: ToolStatus = ToolStatus.RUNNING, output: String? = "12 tests") =
    TranscriptItem.ToolCall(key, "Run npm test", "execute", status, output = output)

  private fun ComposeUiTest.calls(rig: MotionRig, vararg calls: () -> TranscriptItem.ToolCall) = motionSurface(rig) {
    JewelTheme(testTheme(kitValues(KitMode.Dark)), swingCompatMode = false) {
      KitSelectionContainer {
        Column(Modifier.width(360.dp)) { for (call in calls) Tagged(call()) }
      }
    }
  }

  @Composable
  private fun Tagged(call: TranscriptItem.ToolCall) = Column(Modifier.testTag(call.key)) { ToolCallView(call) {} }

  @Test
  fun `a running call shows a 12 ring in inkMuted where the half circle was, and the other states their signs`() = runComposeUiTest {
    val rig = MotionRig()
    var status by mutableStateOf(ToolStatus.RUNNING)
    calls(rig, { call("a", status) })
    onAllNodesWithText("◐", substring = true, useUnmergedTree = true).fetchSemanticsNodes().let { assertEquals(0, it.size) }
    val row = pixelsOf("a")
    // The ring stands in the middle of a slot of 16, as the board's `.g`.
    assertEquals("top", row.gapAt(kitColors(dark = true).inkMuted, 12, 2, (row.height - 12) / 2))
    val left = onNodeWithText("Run npm test", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.left
    for ((next, sign) in listOf(ToolStatus.PENDING to "○", ToolStatus.DONE to "✓", ToolStatus.FAILED to "✕")) {
      status = next
      motionFrames()
      onNodeWithText(sign, useUnmergedTree = true).assertExists()
      assertEquals(left, onNodeWithText("Run npm test", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.left, "no word moves: $next")
    }
  }

  @Test
  fun `a running call says running once, and the ring says nothing`() = runComposeUiTest {
    calls(MotionRig(), { call("a") }, { call("b", output = null) })
    for (tag in listOf("a", "b")) {
      fun said(node: androidx.compose.ui.semantics.SemanticsNode): List<String> =
        node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + node.children.flatMap(::said)
      assertEquals(listOf("Run npm test, running"), said(onNodeWithTag(tag).fetchSemanticsNode()))
    }
  }

  @Test
  fun `it turns, and holds still under the pointer and with the focus`() = runComposeUiTest {
    val rig = MotionRig()
    calls(rig, { call("a") })
    passMs(rig, 400)
    motionFrames()
    assertEquals(1, rig.motion.subscribers)
    phaseTo(rig, 250)
    val row = pixelsOf("a")
    assertEquals("right", row.gapAt(kitColors(dark = true).inkMuted, 12, 2, (row.height - 12) / 2))
    onNodeWithTag("a").performMouseInput { moveTo(center) }
    motionFrames()
    assertEquals(0, rig.motion.subscribers)
    onNodeWithTag("a").performMouseInput { exit() }
    motionFrames()
    assertEquals(1, rig.motion.subscribers)
    onNodeWithContentDescription("Run npm test, running").requestFocus()
    motionFrames()
    assertEquals(0, rig.motion.subscribers)
  }

  @Test
  fun `it holds still while its own text is selected, and another row's selection leaves it turning`() = runComposeUiTest {
    val rig = MotionRig()
    // No output: the row is not a button, and a drag in it selects its words.
    calls(rig, { call("a", output = null) }, { call("b", output = null) })
    passMs(rig, 400)
    motionFrames()
    assertEquals(2, rig.motion.subscribers)
    onNodeWithTag("a").performMouseInput { moveTo(androidx.compose.ui.geometry.Offset(30f, centerY)); press(); moveTo(androidx.compose.ui.geometry.Offset(60f, centerY)); moveTo(androidx.compose.ui.geometry.Offset(70f, centerY)); release(); exit() }
    motionFrames()
    assertEquals(1, rig.motion.subscribers, "the row whose words are selected holds still, the other turns")
    onNodeWithTag("b").performMouseInput { moveTo(androidx.compose.ui.geometry.Offset(30f, centerY)); press(); release(); exit() }
    motionFrames()
    assertEquals(2, rig.motion.subscribers, "the selection went")
  }

  @Test
  fun `the ring of the model picker turns on the shared ticker, and is still under Off`() = runComposeUiTest {
    val rig = MotionRig()
    motionSurface(rig) {
      JewelTheme(testTheme(kitValues(KitMode.Dark)), swingCompatMode = false) { Column(Modifier.testTag("ring")) { LookingRing() } }
    }
    passMs(rig, 400)
    motionFrames()
    assertEquals(1, rig.motion.subscribers)
    val accent = kitColors(dark = true).accent
    fun arc(): List<Boolean> = pixelsOf("ring").let { map -> listOf(map.width - 2 to 1, map.width - 2 to map.height - 2, 1 to map.height - 2, 1 to 1).map { (x, y) -> map[x, y].blue - map[x, y].red > (accent.blue - accent.red) / 2 } }
    val seen = (0..3).map { phaseTo(rig, it * 250L); arc().indexOf(true) }
    assertEquals(listOf(0, 1, 2, 3), seen, "a quarter of accent that turns once a second")
    rig.allowed.value = false
    motionFrames()
    assertEquals(0, rig.motion.subscribers)
    assertEquals(0, arc().indexOf(true))
  }
}
