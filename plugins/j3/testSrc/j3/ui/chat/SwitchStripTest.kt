package j3.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.sessions.SwitchProblem
import j3.sessions.SwitchProblem.Kind
import j3.threads.AgentIdentity
import j3.threads.AgentSegment
import j3.threads.J3Thread
import j3.threads.PreviousAgent
import j3.threads.ThreadState
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.kitValues
import j3.ui.kit.testTheme
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/** The line over the box after a change of agent (#82, S3 and S5). */
@OptIn(ExperimentalTestApi::class)
class SwitchStripTest {
  companion object {
    @BeforeAll
    @JvmStatic
    fun startSkia() {
      ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() = awaitSwingTimers()

  private val plain = J3Thread("t1", "Totals", "/x/shop", "codex", null, ThreadState.IDLE, null, 0, 0)
  private val waits = plain.copy(segment = 1, opening = true, handoffDue = true, previous = PreviousAgent(AgentIdentity("claude"), "Claude Code", 0, sessionId = "c"))

  private fun line(thread: J3Thread = waits, problem: SwitchProblem? = null, waiting: Int = 0, signsIn: Boolean = true, idle: Boolean = true, cut: Boolean = false) =
    switchLine(thread, "Codex", problem, waiting, signsIn, idle, cut)

  @Test
  fun `after a switch it says who answers and that nothing is sent yet, and takes the switch back`() {
    assertEquals(SwitchLine("codex", "Codex", false, "Codex answers from your next message. Nothing is sent to it yet.", listOf(SwitchLink.BACK), "Claude Code"), line())
    assertNull(line(plain))
    assertNull(line(waits.copy(opening = false, previous = null, handoffDue = false, segments = listOf(AgentSegment(0, AgentIdentity("claude"), "Claude Code")))))
    // A message on its way: whether something was sent is not known at this moment.
    assertNull(line(idle = false))
  }

  @Test
  fun `a command that is changed after the first answer is said, with the way to ask again and none back`() {
    val later = waits.copy(opening = false, previous = null, handoffDue = false, segments = listOf(AgentSegment(0, AgentIdentity("claude"), "Claude Code")))
    val changed = SwitchProblem(SwitchProblem.Kind.CHANGED, "codex")
    assertEquals(SwitchLine("codex", "Codex", true, "Codex was changed in Settings after you picked it. Your message is back in the box. The conversation is kept.", listOf(SwitchLink.TRY_AGAIN)), line(later, changed))
    assertEquals("Codex was changed in Settings after you picked it. Your message is in the queue. The conversation is kept.", line(later, changed.copy(inQueue = true))!!.text)
  }

  @Test
  fun `it counts the messages that wait, one and more`() {
    assertEquals("Codex answers from your next message. 1 message waits for it. Nothing is sent to it yet.", line(waiting = 1)!!.text)
    assertEquals("Codex answers from your next message. 2 messages wait for it. Nothing is sent to it yet.", line(waiting = 2)!!.text)
  }

  @Test
  fun `after a refused try and a restart it does not say that nothing was sent`() {
    val tried = waits.copy(previous = waits.previous!!.copy(tried = true))
    assertEquals("Codex answers from your next message." to listOf(SwitchLink.BACK), line(tried)!!.let { it.text to it.links })
    // Something went, and nobody knows whether the agent has it: there is no way back that is free.
    assertEquals("Codex answers from your next message." to emptyList<SwitchLink>(), line(waits.copy(previous = null))!!.let { it.text to it.links })
  }

  @Test
  fun `each failure says what happened, that the message is back and what can be done`() {
    fun said(kind: Kind, detail: String? = null, signsIn: Boolean = true) = line(problem = SwitchProblem(kind, "codex", detail), signsIn = signsIn)!!.let { assertTrue(it.warns); Triple(it.text, it.links, it.tip) }
    val kept = " Your message is back in the box. The conversation is kept."
    val try2 = listOf(SwitchLink.TRY_AGAIN, SwitchLink.BACK)
    assertEquals(Triple("Codex is not signed in.$kept", listOf(SwitchLink.SIGN_IN) + try2, null), said(Kind.SIGN_IN))
    assertEquals(Triple("Codex is not signed in.$kept", try2, null), said(Kind.SIGN_IN, signsIn = false))
    assertEquals(Triple("Codex did not start within 120 s.$kept", try2, null), said(Kind.TIME, "120 s"))
    assertEquals(Triple("Codex could not start.$kept", try2, "Codex needs Node.js."), said(Kind.START, "Codex needs Node.js."))
    assertEquals(Triple("Codex has no mode that asks first.$kept", try2, null), said(Kind.MODE, "Codex has no mode that asks first."))
    assertEquals(Triple("Claude Code has not closed yet.$kept", try2, null), said(Kind.OLD_AGENT, "Claude Code"))
    assertEquals(Triple("Codex was changed in Settings after you picked it.$kept", try2, null), said(Kind.CHANGED))
    // After a message that may have arrived there is no way back.
    assertEquals(listOf(SwitchLink.TRY_AGAIN), line(waits.copy(previous = null), SwitchProblem(Kind.TIME, "codex", "120 s"))!!.links)
  }

  @Test
  fun `after a rewind a thread with two agents says what the new session gets`() {
    val back = plain.copy(segment = 1, handoffDue = true, segments = listOf(AgentSegment(0, AgentIdentity("claude"), "Claude Code")))
    assertEquals("Codex starts a new session with your next message. It gets only the messages above.", line(back, cut = true)!!.text)
    assertNull(line(back, cut = false))
    assertNull(line(plain.copy(handoffDue = true), cut = true))
  }

  private fun ComposeUiTest.show(line: SwitchLine, width: Int, canTry: Boolean = true, pressed: MutableList<SwitchLink> = ArrayList()) {
    val kit = kitValues(KitMode.Light)
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) { Box(Modifier.width(width.dp)) { SwitchStrip(line, canTry) { pressed += it } } }
      }
    }
    waitForIdle()
  }

  @Test
  fun `the links stand beside the text, and under it at 320, and nothing is cut`() {
    val failed = line(problem = SwitchProblem(Kind.SIGN_IN, "codex"))!!
    runComposeUiTest {
      val pressed = ArrayList<SwitchLink>()
      show(line()!!, 624, pressed = pressed)
      val text = onNodeWithText(line()!!.text).getBoundsInRoot()
      val back = onNodeWithText("Back to Claude Code").getBoundsInRoot()
      assertTrue(back.left >= text.right && back.top < text.bottom, "$text $back")
      onNodeWithText("Back to Claude Code").performClick()
      runOnIdle { assertEquals(listOf(SwitchLink.BACK), pressed) }
    }
    runComposeUiTest {
      show(failed, 296)
      val text = onNodeWithText(failed.text).getBoundsInRoot()
      for (link in listOf("Sign in in a terminal", "Try again", "Back to Claude Code")) {
        val at = onNodeWithText(link).getBoundsInRoot()
        assertTrue(at.top >= text.bottom && at.right <= 296.dp, "$link $at")
      }
    }
  }

  @Test
  fun `a long name of an agent is not cut in the way back`() = runComposeUiTest {
    val name = "My own agent with a very long name for the release of the shop"
    show(line(waits.copy(previous = waits.previous!!.copy(agentName = name)))!!, 296)
    val at = onNodeWithText("Back to $name").getBoundsInRoot()
    assertTrue(at.bottom - at.top > 24.dp && at.right <= 296.dp, "$at")
  }

  @Test
  fun `Try again is off while the box is empty`() = runComposeUiTest {
    val pressed = ArrayList<SwitchLink>()
    show(line(problem = SwitchProblem(Kind.TIME, "codex", "120 s"))!!, 624, canTry = false, pressed = pressed)
    onNodeWithText("Try again").assertIsNotEnabled()
    onNodeWithText("Try again").performClick()
    runOnIdle { assertEquals(emptyList<SwitchLink>(), pressed) }
  }

  @Test
  fun `the strip is announced when it changes, in one piece`() = runComposeUiTest {
    val now = mutableStateOf(line()!!)
    val kit = kitValues(KitMode.Light)
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) { CompositionLocalProvider(LocalKit provides kit) { SwitchStrip(now.value, true) {} } }
    }
    val live = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
    onNode(live).assertExists()
    val id = onNode(live).fetchSemanticsNode().id
    runOnIdle { now.value = line(waiting = 1)!! }
    // The same node says the new words: it is not taken away and put there again.
    assertEquals(id, onNode(live).fetchSemanticsNode().id)
    assertFalse(onNode(live).fetchSemanticsNode().config.toString().contains("Back to"))
  }
}
