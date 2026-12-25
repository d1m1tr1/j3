package j3.ui.chat

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import j3.agents.ToolStatus
import j3.threads.TranscriptItem
import j3.ui.kit.KitMode
import j3.ui.kit.KitSelectionContainer
import j3.ui.kit.MotionRig
import j3.ui.kit.apart
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.gapAt
import j3.ui.kit.kitColors
import j3.ui.kit.kitValues
import j3.ui.kit.motionFrames
import j3.ui.kit.motionSurface
import j3.ui.kit.passMs
import j3.ui.kit.phaseTo
import j3.ui.kit.pixelsOf
import j3.ui.kit.runJ3ComposeUiTest
import j3.ui.kit.testTheme
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/** The ring of a line of the work log whose call runs (#74, board M1 "Tool call · chat"). */
@OptIn(ExperimentalTestApi::class)
class WorkLogRingUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      androidx.compose.ui.graphics.ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun timers() = awaitSwingTimers()

  private fun call(key: String, title: String, kind: String, status: ToolStatus, path: String? = null) =
    TranscriptItem.ToolCall(key, title, kind, status, paths = listOfNotNull(path), startedAt = System.currentTimeMillis() - 3_000,
                            endedAt = if (status == ToolStatus.DONE) System.currentTimeMillis() else null)

  private val ink = kitColors(dark = true).inkMuted

  private fun ComposeUiTest.log(rig: MotionRig, steps: () -> List<TranscriptItem>, pinned: () -> Set<String> = { emptySet() }) = motionSurface(rig) {
    JewelTheme(testTheme(kitValues(KitMode.Dark)), swingCompatMode = false) {
      KitSelectionContainer {
        Column(Modifier.width(600.dp).testTag("log")) {
          WorkLogView(ChatBlock.Activity("activity:a", steps(), running = true, seconds = null, turn = 1, continued = false), open = true, onToggle = {}, elapsed = 3, workDir = "/w",
                      toggled = androidx.compose.runtime.remember { mutableStateMapOf() }, onOpenDiff = {}, pinned = pinned()) {}
          Box(Modifier.size(10.dp).testTag("elsewhere").focusable())
        }
      }
    }
  }

  /** Where the gap of the ring in the row that says [words] is; the row's slot of 16 begins `s2` in. */
  private fun ComposeUiTest.gap(words: String): String {
    val row = onNode(hasContentDescription(words, substring = true)).fetchSemanticsNode().boundsInRoot
    val log = onNodeWithTag("log").fetchSemanticsNode().boundsInRoot
    val left = (row.left - log.left).toInt() + 8 + 2
    val top = (row.top - log.top).toInt() + (row.height.toInt() - 12) / 2
    return pixelsOf("log").gapAt(ink, 12, left, top)
  }

  /** The pixels of the 16 slot at the start of the row that says [words]. */
  private fun ComposeUiTest.slot(words: String): List<androidx.compose.ui.graphics.Color> {
    val row = onNode(hasContentDescription(words, substring = true)).fetchSemanticsNode().boundsInRoot
    val log = onNodeWithTag("log").fetchSemanticsNode().boundsInRoot
    val map = pixelsOf("log")
    val left = (row.left - log.left).toInt() + 8
    val top = (row.top - log.top).toInt() + (row.height.toInt() - 16) / 2
    return (0 until 16).flatMap { y -> (0 until 16).map { x -> map[left + x, top + y] } }
  }

  private fun ComposeUiTest.said(words: String): String =
    onNode(hasContentDescription(words, substring = true)).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)!!.single()

  @Test
  fun `the line whose call runs has the ring in place of its icon, and the icon comes back with no shift of the words`() = runJ3ComposeUiTest {
    val rig = MotionRig()
    var status by mutableStateOf(ToolStatus.RUNNING)
    log(rig, { listOf(call("a", "Read a.go", "read", ToolStatus.DONE, "/w/a.go"), call("b", "Search totals", "search", status)) })
    passMs(rig, 400)
    motionFrames()
    assertEquals(1, rig.motion.subscribers, "the line that runs, and not the one before it")
    phaseTo(rig, 0)
    assertEquals("top", gap("Searching"))
    phaseTo(rig, 250)
    assertEquals("right", gap("Searching"))
    val left = onNodeWithText("Searching", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.left
    status = ToolStatus.DONE
    motionFrames()
    assertEquals(0, rig.motion.subscribers)
    // The first line is an ended read: its icon is the same eye.
    assertEquals(slot("Read,"), slot("Searched"), "the icon of its kind is back")
    assertTrue(slot("Searched").any { it.apart(ink) < 0.1f })
    assertEquals(left, onNodeWithText("Searched", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.left)
  }

  @Test
  fun `it holds still under the pointer, with the focus and while its own words are selected`() = runJ3ComposeUiTest {
    val rig = MotionRig()
    log(rig, { listOf(call("a", "Read a.go", "read", ToolStatus.RUNNING, "/w/a.go"), call("b", "Search totals", "search", ToolStatus.RUNNING)) })
    passMs(rig, 400)
    motionFrames()
    assertEquals(2, rig.motion.subscribers)
    val row = onNode(hasContentDescription("Searching", substring = true))
    row.performMouseInput { moveTo(center) }
    motionFrames()
    phaseTo(rig, 500)
    assertEquals("top" to "bottom", gap("Searching") to gap("Reading"))
    row.performMouseInput { exit() }
    motionFrames()
    assertEquals(2, rig.motion.subscribers)
    row.requestFocus()
    motionFrames()
    assertEquals(1, rig.motion.subscribers)
    onNode(hasContentDescription("Reading", substring = true)).requestFocus()
    motionFrames()
    phaseTo(rig, 500)
    assertEquals("bottom" to "top", gap("Searching") to gap("Reading"))
  }

  @Test
  fun `Codex on b39d23ab8da4 - a selected word or time of its own holds it still, and another line goes on`() {
    // The verb at the left, and the clock at the right.
    for (word in listOf("Searching", "0:03")) runJ3ComposeUiTest {
      val rig = MotionRig()
      // Lines with nothing to open: a drag in them selects.
      log(rig, { listOf(call("a", "Read a.go", "read", ToolStatus.RUNNING, "/w/a.go"), call("b", "Search totals", "search", ToolStatus.RUNNING)) })
      passMs(rig, 400)
      motionFrames()
      assertEquals(2, rig.motion.subscribers)
      val text = onAllNodes(androidx.compose.ui.test.hasText(word), useUnmergedTree = true)
      val at = text[if (word == "0:03") 1 else 0]
      at.performMouseInput { moveTo(centerLeft); press(); moveTo(center); moveTo(centerRight); release(); exit() }
      motionFrames()
      onNodeWithTag("elsewhere").requestFocus()
      motionFrames()
      phaseTo(rig, 500)
      assertEquals("top" to "bottom", gap("Searching") to gap("Reading"), word)
      assertEquals(1, rig.motion.subscribers, word)
    }
  }

  @Test
  fun `a line that waits for the user, failed or ended has the icon of its kind and never holds the ticker`() = runJ3ComposeUiTest {
    val rig = MotionRig()
    log(rig, {
      listOf(
        call("a", "npm install", "execute", ToolStatus.PENDING),
        TranscriptItem.Permission("p", "a", "npm install", listOf(j3.agents.PermissionChoice("allow", "Allow once", allows = true, once = true)), resolved = false),
        call("b", "Search totals", "search", ToolStatus.FAILED), call("c", "Read a.go", "read", ToolStatus.DONE, "/w/a.go"),
      )
    })
    passMs(rig, 2_000)
    assertEquals(0, rig.motion.subscribers)
    assertEquals(0L, rig.motion.ticks)
  }

  @Test
  fun `the line says its kind and running, once`() = runJ3ComposeUiTest {
    val rig = MotionRig()
    var status by mutableStateOf(ToolStatus.RUNNING)
    log(rig, { listOf(call("a", "Read a.go", "read", status, "/w/a.go"), call("b", "npm test", "execute", status)) })
    assertEquals("Reading, a.go, 0:03, running, collapsed", said("Reading"))
    assertEquals("Running, npm test, 0:03, collapsed", said("Running"))
    status = ToolStatus.DONE
    motionFrames()
    assertTrue("running" !in said("Read,"), said("Read,"))
  }

  @Test
  fun `a call that Claude Code announces and runs has the ring until it ends`() = runJ3ComposeUiTest {
    // Its wire (live-work-wire.jsonl): the call comes as pending, no word says that it is in progress, then it is completed.
    val rig = MotionRig()
    var status by mutableStateOf(ToolStatus.PENDING)
    log(rig, { listOf(call("a", "sleep 60; echo done", "execute", status)) })
    passMs(rig, 400)
    motionFrames()
    assertEquals(1, rig.motion.subscribers)
    phaseTo(rig, 0)
    assertEquals("top", gap("Running"))
    status = ToolStatus.DONE
    motionFrames()
    assertEquals(0, rig.motion.subscribers)
  }

  @Test
  fun `a line whose call Running now shows keeps its icon, so no command has a ring in both places`() = runJ3ComposeUiTest {
    val rig = MotionRig()
    var pinned by mutableStateOf(emptySet<String>())
    // Two running commands. After 2 s Running now has them, and Show in chat brought the first line back.
    log(rig, { listOf(call("a", "npm test", "execute", ToolStatus.RUNNING), call("b", "Search totals", "search", ToolStatus.RUNNING)) }, { pinned })
    passMs(rig, 400)
    motionFrames()
    assertEquals(2, rig.motion.subscribers)
    phaseTo(rig, 0)
    val ring = slot("Running")
    pinned = setOf("a")
    motionFrames()
    assertEquals(1, rig.motion.subscribers)
    assertTrue(slot("Running") != ring)
    assertEquals("top", gap("Searching"))
    assertEquals("Running, npm test, 0:03, collapsed", said("Running"), "the line still says that it runs")
  }
}
