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

  private val claude = plain.copy(agentId = "claude")
  private val gemini = plain.copy(agentId = "gemini")

  /** The words and the links of the line over the box of [thread], whose agent [name] did not start. */
  private fun notStarted(kind: Kind, name: String = "Claude Code", thread: J3Thread = claude, detail: String? = null, replies: Boolean = true, inQueue: Boolean = false, updatesOff: Boolean = false, queued: Set<String> = setOf("m1", "m2")) =
    switchLine(thread, name, SwitchProblem(kind, thread.agentId, detail, inQueue, updatesOff, messageId = "m1".takeIf { inQueue }), waiting = 0, signsIn = true, idle = true, cut = false, replies = replies, queued = queued)
      ?.let { assertTrue(it.warns); assertEquals("m1".takeIf { inQueue }, it.queued); it.text to it.links }

  @Test
  fun `N90 - no program - each thread says it in its words, with the way to install it and to Settings`() {
    val links = listOf(SwitchLink.INSTALL, SwitchLink.SETTINGS)
    assertEquals("Claude Code was not found on this computer. Your message is back in the box." to links, notStarted(Kind.NOT_INSTALLED, replies = false))
    assertEquals("j3 now runs the Claude Code installed on this computer, and did not find one. Your message is back in the box. The conversation is kept." to links, notStarted(Kind.NOT_INSTALLED))
    assertEquals("j3 now runs the Codex installed on this computer, and did not find one. Your message is in the queue. The conversation is kept." to links, notStarted(Kind.NOT_INSTALLED, "Codex", plain, inQueue = true))
    assertEquals("Gemini CLI was not found on this computer. Your message is back in the box. The conversation is kept." to links, notStarted(Kind.NOT_INSTALLED, "Gemini CLI", gemini))
    // The page of an agent that the user added is not known.
    assertEquals(listOf(SwitchLink.SETTINGS), notStarted(Kind.NOT_INSTALLED, "Mine", plain.copy(agentId = "custom:mine"))!!.second)
  }

  @Test
  fun `N90 - a located program that is gone, one that is too old and one that did not start`() {
    val gone = j3.agents.ProgramProblem.locatedGone("claude", "Claude Code", "/Users/me/bin/claude", "/Users/me").message
    assertEquals("Claude Code was not found at ~/bin/claude. Your message is back in the box." to listOf(SwitchLink.SETTINGS), notStarted(Kind.LOCATED_GONE, detail = gone))
    val old = j3.agents.ProgramProblem.tooOld("claude", "Claude Code", "2.1.290", "2.1.331").message
    assertEquals("Claude Code 2.1.290 is too old for j3, which needs 2.1.331. Your message is back in the box." to listOf(SwitchLink.HOW_TO_UPDATE), notStarted(Kind.TOO_OLD, detail = old))
    assertEquals("Claude Code 2.1.290 is too old for j3, which needs 2.1.331. Updates are turned off for Claude Code. Your message is in the queue." to listOf(SwitchLink.HOW_TO_UPDATE), notStarted(Kind.TOO_OLD, detail = old, updatesOff = true, inQueue = true))
    val again = listOf(SwitchLink.TRY_AGAIN, SwitchLink.SETTINGS)
    assertEquals("Claude Code could not start. Your message is back in the box." to again, notStarted(Kind.START, detail = "Claude Code needs Node.js."))
    val version = switchLine(claude, "Claude Code", SwitchProblem(Kind.START, "claude", version = "2.1.357"), 0, signsIn = true, idle = true, cut = false)!!
    assertEquals("Claude Code 2.1.357 did not start. Your message is back in the box." to again, version.text to version.links)
    assertEquals("Claude Code still has this conversation open somewhere else. Close it there, then try again. Your message is back in the box." to listOf(SwitchLink.TRY_AGAIN), notStarted(Kind.IN_USE))
    assertEquals("Claude Code did not start within 120 s. Your message is in the queue." to again, notStarted(Kind.TIME, detail = "120 s", inQueue = true))
  }

  @Test
  fun `N90 - a program that is too old and can update itself offers Update, which is dim while its agent runs`() = runComposeUiTest {
    val program = j3.agents.InstalledProgram("claude", "/x/bin/claude", "/x/bin/claude", j3.agents.FileMark("/x/bin/claude", 1, 1), located = false, script = true)
    val said = switchLine(plain.copy(agentId = "claude"), "Claude Code", SwitchProblem(Kind.TOO_OLD, "claude", "Claude Code 2.1.290 is too old for j3, which needs 2.1.331.", version = "2.1.290", updates = program),
                          0, signsIn = true, idle = true, cut = false)!!
    assertEquals(listOf(SwitchLink.UPDATE) to j3.settings.UpdateOffer("claude", "Claude Code", program, "2.1.290"), said.links to said.update)
    fun press(held: j3.agents.GateHeld = j3.agents.GateHeld(), refused: j3.settings.UpdateStart? = null) = updatePress(program, "Claude Code", held, refused)
    assertEquals(UpdatePress("Runs: claude update", true), press())
    assertEquals(UpdatePress(j3.agents.updateWaitsTip(1, "Claude Code"), false), press(j3.agents.GateHeld(turns = 1)))
    assertEquals(UpdatePress("Claude Code is answering a short request of j3. Update when it has ended.", false), press(j3.agents.GateHeld(oneOffs = 1)))
    assertEquals(UpdatePress("A check of Claude Code has not ended yet. Press Update again in a moment.", true), press(refused = j3.settings.UpdateStart.Busy))
    val pressed = ArrayList<SwitchLink>()
    show(said, 624, canTry = false, pressed = pressed)
    onNodeWithText("Update").performClick()
    runOnIdle { assertEquals(listOf(SwitchLink.UPDATE), pressed) }
  }

  @Test
  fun `N90 - the line goes with its message, also when another one waits, and with the agent it is about`() {
    assertNull(notStarted(Kind.START, inQueue = true, queued = setOf("m2")))
    assertNull(switchLine(gemini, "Gemini CLI", SwitchProblem(Kind.NOT_INSTALLED, "claude"), 0, signsIn = true, idle = true, cut = false))
  }

  @Test
  fun `N90 - after a change of agent the way back stays beside the links of the program`() {
    val said = line(problem = SwitchProblem(Kind.NOT_INSTALLED, "codex"))!!
    assertEquals("Codex was not found on this computer. Your message is back in the box. The conversation is kept." to listOf(SwitchLink.INSTALL, SwitchLink.SETTINGS, SwitchLink.BACK), said.text to said.links)
  }

  @Test
  fun `N90 - the links of the program can be pressed with an empty box`() = runComposeUiTest {
    val pressed = ArrayList<SwitchLink>()
    show(line(problem = SwitchProblem(Kind.NOT_INSTALLED, "codex"))!!, 624, canTry = false, pressed = pressed)
    onNodeWithText("Install…").performClick()
    onNodeWithText("Open Settings").performClick()
    runOnIdle { assertEquals(listOf(SwitchLink.INSTALL, SwitchLink.SETTINGS), pressed) }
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
