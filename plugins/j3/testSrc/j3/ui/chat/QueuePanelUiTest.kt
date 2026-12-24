package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.agents.Attachment
import j3.agents.AttachmentKind
import j3.sessions.QueuedMessage
import j3.talk.ThreadFacts
import j3.threads.AgentIdentity
import j3.threads.ThreadState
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
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/** The queue over the box as `2026-12-24-queued-messages` draws it (#103, step 3). */
@OptIn(ExperimentalTestApi::class)
class QueuePanelUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() = awaitSwingTimers()

  private fun from(title: String, agent: String, id: String) = ThreadFacts("t-$title", title, agent, "/tmp", ThreadState.IDLE, null, false, AgentIdentity(id))
  private val agy = from("agy improvements", "Antigravity", "antigravity")
  private val plan = from("Release planning", "Codex", "codex")
  private val five = listOf(
    QueuedMessage("m1", "The usage design is approved. Can we start after #90 lands?", from = agy),
    QueuedMessage("m2", "All 7,977 tests passed. I’ll check the address bar in the app next.", from = plan),
    QueuedMessage("m3", "Please check the narrow layout with a larger font."),
    QueuedMessage("m4", "I’ll keep the usage panel changes separate from the agent update.", from = agy),
    QueuedMessage("m5", "The only merge conflict is in the release notes.", from = plan),
  )

  private var messages by mutableStateOf(five)
  private var height by mutableIntStateOf(460)
  private var width by mutableIntStateOf(660)
  private var base by mutableIntStateOf(13)
  private var mode by mutableStateOf(KitMode.Dark)
  private var answerable by mutableStateOf(true)
  private var head by mutableStateOf(QueueHead(QueueStatus.AFTER_TURN))
  private var switch by mutableStateOf(QueueSwitch())
  private var fold = QueueFold()
  private val events = mutableListOf<String>()

  private fun panel(test: ComposeUiTest.() -> Unit) = runComposeUiTest {
    setContent {
      val kit = kitValues(mode, base)
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f), LocalAnnounce provides { events += "said $it" }) {
          Column(Modifier.size(width.dp, height.dp).background(Kit.colors.surfaceIsland).testTag("sample").padding(S.s3), verticalArrangement = Arrangement.spacedBy(S.s2)) {
            Column(Modifier.testTag("queue")) {
              QueuePanel(messages, answerable, running = true, { events += "send $it" }, { events += "edit $it" }, { id -> events += "remove $id"; messages = messages.filter { it.id != id } },
                         switch, head, fold) { events += "box" }
            }
          }
        }
      }
    }
    test()
  }

  private fun ComposeUiTest.row(said: String) = onNodeWithContentDescription(said, substring = true)
  private fun ComposeUiTest.none(vararg words: String) { for (each in words) onNodeWithText(each).assertDoesNotExist() }

  @Test
  fun `nothing, one, three and twenty messages`() = panel {
    for (count in listOf(1, 3)) {
      messages = (1..count).map { QueuedMessage("q$it", "message $it") }
      onNodeWithText("Queued · $count").assertExists()
      for (n in 1..count) onNodeWithText("message $n").assertIsDisplayed()
      onNodeWithText("Show", substring = true).assertDoesNotExist()
    }
    messages = (1..20).map { QueuedMessage("q$it", "message $it") }
    onNodeWithText("Queued · 20").assertExists()
    none("message 4")
    onNodeWithText("Show 17 more").performClick()
    onNodeWithText("message 20").assertExists()
    // The list scrolls inside a bounded room.
    assertTrue(onNodeWithTag("queue").getBoundsInRoot().let { it.bottom - it.top } <= 300.dp)
    onNodeWithText("Show fewer").performClick()
    none("message 4")
    messages = emptyList()
    onNodeWithText("Queued", substring = true).assertDoesNotExist()
    assertEquals(0.dp, onNodeWithTag("queue").getBoundsInRoot().let { it.bottom - it.top })
  }

  @Test
  fun `a row opens in its place with the whole message, one at a time, and its actions go to its message`() = panel {
    val log = Attachment("/x/error.log", "error.log", AttachmentKind.FILE)
    messages = listOf(five[0], QueuedMessage("m3", "\nFirst line\nsecond line", listOf(log)), QueuedMessage("n", "\"Tidy routes\" has ended.", from = plan, note = true))
    none("Send now", "Edit", "Remove")
    onNodeWithText("error.log").assertExists()
    row("agy improvements").performClick()
    onNodeWithText("Send now can stop the current turn.").assertIsDisplayed()
    none("Edit")
    row("You, First line").performClick()
    // The first one is closed again.
    assertEquals("m3", fold.row)
    onNodeWithText("First line\nsecond line", substring = true).assertExists()
    onNodeWithText("Send now").performClick()
    onNodeWithText("Edit").performClick()
    row("j3 · Thread update").performClick()
    onNodeWithText("About Release planning").assertExists()
    none("Edit")
    onNodeWithText("Remove").performClick()
    runOnIdle { assertEquals(listOf("send m3", "edit m3", "box", "remove n"), events.filter { !it.startsWith("said") }) }
  }

  @Test
  fun `a folded queue has its count and its state alone, with nothing for the Tab key under it`() = panel {
    head = QueueHead(QueueStatus.PAUSED, "You stopped the turn.")
    row("agy improvements").performClick()
    onNodeWithText("You stopped the turn.").assertExists()
    onNodeWithContentDescription("Queued · 5, Paused, expanded").performClick()
    onNodeWithContentDescription("Queued · 5, Paused, collapsed").assertExists()
    none("You stopped the turn.", "Send now", "Remove", "Show 2 more")
    row("agy improvements").assertDoesNotExist()
    onNodeWithContentDescription("Queued · 5, Paused, collapsed").performClick()
    // The row that was open is open again.
    onNodeWithText("Send now").assertExists()
  }

  @Test
  fun `a message for another agent is said above the rows also when its row is not shown, and is sent there only by its own action`() = panel {
    val words = "Approved for Claude Code. Codex does not get it by itself."
    switch = QueueSwitch(mapOf("m5" to words), agentName = "Codex") { events += "to Codex $it" }
    head = QueueHead(QueueStatus.REVIEW)
    onNodeWithText("Review needed").assertExists()
    onNodeWithText(words).assertExists()
    none("The only merge conflict is in the release notes.")
    onNodeWithText("Review").performClick()
    assertEquals("m5", fold.row)
    onNodeWithText("The only merge conflict is in the release notes.").assertIsDisplayed()
    none("Send now")
    runOnIdle { assertEquals(listOf("said Queued · 5, Review needed"), events) }
    onNodeWithText("Send to Codex").performClick()
    runOnIdle { assertEquals("to Codex m5", events.last()) }
  }

  @Test
  fun `a message of a thread before the first of the user can only be removed, and a thread that is only read has no actions`() = panel {
    switch = QueueSwitch(opening = true, agentName = "Codex")
    row("agy improvements").performClick()
    onNodeWithText("Codex starts with your next message. This message goes after it.").assertExists()
    none("Send now")
    onNodeWithText("Remove").assertExists()
    answerable = false
    none("Send now", "Remove", "Edit")
    onNodeWithContentDescription("agy improvements", substring = true).assertExists()
    onNodeWithText("The usage design is approved. Can we start after #90 lands?").assertExists()
  }

  @Test
  fun `the keyboard opens a row, Escape comes back to it, and a row that goes gives the focus to the nearest one or to the box`() = panel {
    messages = five.take(3)
    row("Release planning").requestFocus()
    row("Release planning").performKeyInput { pressKey(Key.Enter) }
    onNodeWithText("Remove").requestFocus()
    onNodeWithText("Remove").performKeyInput { pressKey(Key.Escape) }
    none("Remove")
    row("Release planning").assertIsFocused()
    row("Release planning").performKeyInput { pressKey(Key.Spacebar) }
    onNodeWithText("Remove").requestFocus()
    onNodeWithText("Remove").performKeyInput { pressKey(Key.Enter) }
    waitForIdle()
    row("You, Please").assertIsFocused()
    // One that goes by itself, too.
    messages = five.take(1)
    waitForIdle()
    row("agy improvements").assertIsFocused()
    messages = emptyList()
    waitForIdle()
    assertEquals("box", events.last())
  }

  @Test
  fun `an arrival moves neither the focus nor the row that is read, and what goes before it does not close it`() = panel {
    messages = five.take(3)
    row("You, Please").performClick()
    row("You, Please").requestFocus()
    val before = row("You, Please").getBoundsInRoot()
    messages = five
    waitForIdle()
    row("You, Please").assertIsFocused()
    assertEquals(before, row("You, Please").getBoundsInRoot())
    // One comes back to the head of the queue: the row that is read is the fourth now, and stays in sight.
    messages = listOf(QueuedMessage("m0", "came back")) + five
    waitForIdle()
    onNodeWithText("Send now").assertExists()
    onNodeWithText("Show 2 more").assertExists()
    row("You, Please").assertIsFocused()
  }

  @Test
  fun `the source stands over the words in a narrow room and with large type, and beside them else`() = panel {
    fun over(): Boolean = onNodeWithText("Release planning", useUnmergedTree = true).getBoundsInRoot().bottom <= onNodeWithText(five[1].text, useUnmergedTree = true).getBoundsInRoot().top
    assertEquals(false, over())
    // The words of all rows begin at one line.
    assertEquals(onNodeWithText(five[1].text, useUnmergedTree = true).getBoundsInRoot().left, onNodeWithText(five[2].text, useUnmergedTree = true).getBoundsInRoot().left)
    width = 400
    waitForIdle()
    assertEquals(true, over())
    width = 600
    base = 18
    waitForIdle()
    assertEquals(true, over())
  }

  @Test
  fun `a long message scrolls by itself, with its actions in reach`() = panel {
    messages = listOf(QueuedMessage("m1", (1..60).joinToString("\n") { "line $it" }), five[1])
    row("You, line 1").performClick()
    waitForIdle()
    onNodeWithText("Send now").assertIsDisplayed()
    onNodeWithText("Remove").assertIsDisplayed()
    val queue = onNodeWithTag("queue").getBoundsInRoot()
    assertTrue(queue.bottom - queue.top <= 300.dp, "$queue")
  }

  @Test
  fun `Codex on 2124353e84ff - of two messages for another agent the one that is not shown is said, and Review gives it the focus`() = panel {
    switch = QueueSwitch(mapOf("m2" to "The second needs you.", "m5" to "The fifth needs you."), agentName = "Codex")
    head = QueueHead(QueueStatus.REVIEW)
    onNodeWithText("The fifth needs you.").assertExists()
    onNodeWithText("Review").requestFocus()
    onNodeWithText("Review").performKeyInput { pressKey(Key.Enter) }
    waitForIdle()
    assertEquals("m5", fold.row)
    row("message 5 of 5").assertIsFocused()
  }

  @Test
  fun `Codex on 2124353e84ff - each message that comes to need the user is said once`() = panel {
    head = QueueHead(QueueStatus.REVIEW)
    switch = QueueSwitch(mapOf("m2" to "x"), agentName = "Codex")
    waitForIdle()
    switch = QueueSwitch(mapOf("m2" to "x", "m5" to "x"), agentName = "Codex")
    waitForIdle()
    messages = five.drop(1)
    switch = QueueSwitch(mapOf("m2" to "x", "m5" to "x"), agentName = "Codex")
    waitForIdle()
    assertEquals(listOf("said Queued · 5, Review needed", "said Queued · 5, Review needed"), events)
  }

  @Test
  fun `Codex on 2124353e84ff - a message that comes back to the head leaves the one that is read in sight, and there is no more to show`() = panel {
    width = 324
    messages = listOf(five[0], five[1], QueuedMessage("m3", (1..9).joinToString("\n") { "line $it" }))
    row("You, line 1").performClick()
    waitForIdle()
    onNodeWithText("Remove").assertIsDisplayed()
    messages = listOf(QueuedMessage("m0", "came back")) + messages
    waitForIdle()
    onNodeWithText("Remove").assertIsDisplayed()
    onNodeWithText("Show", substring = true).assertDoesNotExist()
  }

  @Test
  fun `Codex on 2124353e84ff - in little room the whole panel leaves the box its place`() = panel {
    messages = (1..20).map { QueuedMessage("q$it", "message $it") }
    head = QueueHead(QueueStatus.PAUSED, "You stopped the turn. Send a message or select Send now to go on.")
    fold.all = true
    base = 18
    for (each in listOf(300, 240)) {
      height = each
      waitForIdle()
      val queue = onNodeWithTag("queue").getBoundsInRoot()
      assertTrue(queue.bottom <= (each - 120).dp, "$each: $queue")
      onNodeWithText("Queued · 20").assertIsDisplayed()
    }
  }

  @Test
  fun `what is open is kept for each thread by itself`() {
    val one = QueueFold.of("queue-one").also { it.row = "m1"; it.open = false }
    assertSame(one, QueueFold.of("queue-one"))
    assertNotSame(one, QueueFold.of("queue-two"))
  }

  @Test
  fun `pictures`() = panel {
    for (each in listOf(KitMode.Dark, KitMode.Light)) {
      mode = each
      val name = each.name.lowercase()
      width = 660
      messages = five
      fold.row = null
      waitForIdle()
      capturePanel("sample", "$name-queue", 660, 460)
      width = 324
      messages = listOf(five[0], five[2])
      fold.row = "m1"
      waitForIdle()
      capturePanel("sample", "$name-queue-narrow", 324, 460)
    }
  }
}
