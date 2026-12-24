package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.review.Finding
import j3.review.FolderLook
import j3.review.LookGap
import j3.review.OpinionRequest
import j3.review.OpinionState
import j3.review.SecondOpinion
import j3.review.Severity
import j3.review.findingMessage
import j3.review.opinionNotes
import j3.review.opinionText
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.capturePanel
import j3.ui.kit.kitValues
import j3.ui.kit.testTheme
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/** The line of a second opinion and its findings (#92, board `FluentTools` F4 and board `ThreadReviewer` R6). */
@OptIn(ExperimentalTestApi::class)
class OpinionViewTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      androidx.compose.ui.graphics.ImageBitmap(1, 1)
    }

    private const val NOW = 1_000_000_000L
  }

  @AfterEach
  fun settle() = awaitSwingTimers()

  private val high = Finding(Severity.HIGH, "The tax line still uses the old rounding", "src/cart/Totals.kt", 48, "It rounds each line, so an order of three lines can be one cent off.", sure = true)
  private val medium = Finding(Severity.MEDIUM, "No test for an empty order", "test/OrderTest.kt", 12, "Order.total divides by the number of lines.", sure = true)
  private val low = Finding(Severity.LOW, "The name “calc” says little", "src/cart/Order.kt", 20, "“roundedTotal” would tell what it gives.")
  private fun opinion(state: OpinionState = OpinionState.DONE, vararg findings: Finding, listed: Boolean = true, files: Int = 4, look: FolderLook? = null, waits: Boolean = false, why: String? = null) =
    SecondOpinion(state, NOW - 48_000, OpinionRequest(null, "UNCOMMITTED", null), "Codex", if (state == OpinionState.NOT_ASKED) null else "r", files, null, why, waits, findings.toList(), listed, look)

  @Test
  fun `the words of the line and of what stands over the findings`() {
    fun line(opinion: SecondOpinion) = opinionText(opinion).removePrefix("Second opinion · ")
    assertEquals("Codex reviews 4 files", line(opinion(OpinionState.RUNS)))
    assertEquals("Codex reviews 1 file", line(opinion(OpinionState.RUNS, files = 1)))
    assertEquals("the review of Codex waits for you", line(opinion(OpinionState.RUNS, waits = true)))
    assertEquals("Codex reviewed 4 files · 2 findings", line(opinion(OpinionState.DONE, high, low)))
    assertEquals("Codex reviewed 1 file · 1 finding", line(opinion(OpinionState.DONE, high, files = 1)))
    assertEquals("Codex reviewed 4 files · no findings", line(opinion()))
    assertEquals("Codex reviewed 4 files", line(opinion(listed = false)))
    assertEquals("the review of Codex did not finish", line(opinion(OpinionState.UNFINISHED)))
    assertEquals("not asked, this thread has no reviewer", line(opinion(OpinionState.NOT_ASKED)))
    assertEquals("not asked, Codex is not signed in", line(opinion(OpinionState.NOT_ASKED, why = "Codex is not signed in.")))
    fun look(vararg paths: String, gap: LookGap? = null, moved: Boolean = false) = FolderLook(0, 1, paths.toList(), paths.size, moved, gap = gap)
    assertEquals(emptyList<String>(), opinionNotes(opinion(OpinionState.RUNS)))
    assertEquals(listOf("Files changed during the review: Totals.kt. A finding can be about an older text."), opinionNotes(opinion(look = look("src/Totals.kt"))))
    assertEquals(listOf("3 files changed during the review. A finding can be about an older text."), opinionNotes(opinion(look = look("a", "b", "c"))))
    assertEquals(listOf("It is not known whether files changed during the review: it took too long."), opinionNotes(opinion(look = look(gap = LookGap.TIME))))
    assertEquals(
      listOf("Codex did not finish the review. These are its findings until then.", "It is not known whether files changed during the review: j3 was closed meanwhile."),
      opinionNotes(opinion(OpinionState.UNFINISHED, high, look = look(gap = LookGap.CLOSED))),
    )
    assertEquals("From the review of Codex: The tax line still uses the old rounding (src/cart/Totals.kt:48). ", findingMessage("Codex", high))
    assertEquals("From the review of Codex: No place. ", findingMessage("Codex", Finding(Severity.LOW, "No place.")))
  }

  @Test
  fun `a review that runs is said in Now and in the row, after what the thread itself does`() {
    val thread = J3Thread("t", "Totals", "/x", "claude", null, ThreadState.WORKING, null, 0, 0)
    fun items(opinion: SecondOpinion) = listOf(TranscriptItem.UserMessage("t1-u", "go"), TranscriptItem.Notice("opinion-1", "", false, opinion = opinion))
    val now = j3.ui.threadNow(thread, items(opinion(OpinionState.RUNS)))
    assertEquals("Codex reviews 4 files · 48s", j3.ui.waitingLine(now, NOW)?.text)
    assertEquals("Waits for the review of Codex", j3.ui.line2OfNow(now, 0)?.lead)
    assertEquals("Codex reviews 4 files · 48s", j3.ui.waitingLine(j3.ui.threadNow(thread.copy(state = ThreadState.IDLE), items(opinion(OpinionState.RUNS))), NOW)?.text)
    assertEquals(null, j3.ui.threadNow(thread, items(opinion())))
    assertEquals("Running a.sh", j3.ui.waitingLine(j3.ui.threadNow(thread, items(opinion(OpinionState.RUNS)) + TranscriptItem.ToolCall("t1-tool-1", "a.sh", "execute", j3.agents.ToolStatus.RUNNING, command = "a.sh")), NOW)?.text)
  }

  private val said = ArrayList<String>()
  private var shown by mutableStateOf(listOf(opinion(OpinionState.DONE, high, medium, low)))
  private var mode by mutableStateOf(KitMode.Light)
  private var wide by mutableStateOf(672)
  private var tall by mutableStateOf(340)

  private fun view(test: ComposeUiTest.() -> Unit) = runComposeUiTest {
    setContent {
      val kit = kitValues(mode)
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
          Box(Modifier.size(wide.dp, tall.dp).testTag("view").background(kit.colors.surfaceIsland)) {
            Column(Modifier.padding(horizontal = if (wide < 400) 12.dp else 24.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
              for (one in shown) OpinionView(one, OpinionActions(
                openReview = { said += "open" }, pick = { said += "pick" }, openPlace = { path, line -> said += "$path:$line" }, add = { said += "add ${it.title}" }, dismiss = { index, off -> said += "dismiss $index $off" },
              ), frozenAt = NOW)
            }
          }
        }
      }
    }
    test()
  }

  @Test
  fun `the links of a finding come under the pointer and with the focus, and do what they say`() = view {
    onNodeWithText("Open the review").performClick()
    onNode(hasText("src/cart/Totals.kt:48", substring = true)).performFirstLinkClick()
    onNodeWithText("Add to message").assertDoesNotExist()
    val row = onNode(hasContentDescription("High. The tax line still uses the old rounding", substring = true) and hasContentDescription("sure", substring = true))
    // A screen reader finds no link inside the words: the row itself opens the place.
    row.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
    row.performMouseInput { moveTo(center) }
    waitForIdle()
    onNodeWithContentDescription("Add to message. ${high.title}").performClick()
    onNodeWithContentDescription("Dismiss. ${high.title}").performClick()
    row.performMouseInput { moveTo(androidx.compose.ui.geometry.Offset(-20f, -20f)) }
    waitForIdle()
    onNode(hasContentDescription("Medium. No test", substring = true)).requestFocus()
    waitForIdle()
    onNodeWithContentDescription("Dismiss. ${medium.title}").requestFocus()
    waitForIdle()
    onNodeWithContentDescription("Dismiss. ${medium.title}").performKeyInput { pressKey(Key.Enter) }
    waitForIdle()
    assertEquals(listOf("open", "src/cart/Totals.kt:48", "src/cart/Totals.kt:48", "add ${high.title}", "dismiss 0 true", "dismiss 1 true"), said)
  }

  @Test
  fun `a dismissed finding can be taken back, four are shown at first, and with no reviewer the link picks one`() {
    shown = listOf(opinion(OpinionState.DONE, low.copy(dismissed = true), *Array(9) { medium.copy(title = "Point $it") }), opinion(OpinionState.NOT_ASKED))
    tall = 720
    view {
      onNodeWithContentDescription("Undo. ${low.title}").performClick()
      onNode(hasText("Point 2")).assertExists()
      onNode(hasText("Point 3")).assertDoesNotExist()
      onNodeWithText("Show 6 more").performClick()
      waitForIdle()
      onNode(hasText("Point 8")).assertExists()
      onNodeWithText("Show 6 more").assertDoesNotExist()
      onNodeWithText("Pick a reviewer").performClick()
      assertEquals(listOf("dismiss 0 false", "pick"), said)
    }
  }

  @Test
  fun `pictures`() = view {
    val changed = FolderLook(0, 1, listOf("src/cart/Totals.kt"), 1)
    val sets = mapOf(
      "findings" to (listOf(opinion(OpinionState.DONE, high, medium, low.copy(dismissed = true))) to 672),
      "narrow" to (listOf(opinion(OpinionState.DONE, medium, high)) to 320),
      "lines" to (listOf(opinion(OpinionState.RUNS), opinion(OpinionState.RUNS, waits = true), opinion(), opinion(listed = false), opinion(OpinionState.UNFINISHED), opinion(OpinionState.NOT_ASKED), opinion(OpinionState.NOT_ASKED, why = "Codex is not signed in.")) to 672),
      "changed" to (listOf(opinion(OpinionState.DONE, high.copy(changed = true, why = "It rounds each line."), look = changed), opinion(OpinionState.UNFINISHED, medium, look = FolderLook(gap = LookGap.TIME))) to 672),
    )
    for (each in listOf(KitMode.Light, KitMode.Dark)) for ((name, set) in sets) {
      runOnIdle { mode = each; shown = set.first; wide = set.second }
      waitForIdle()
      if (name == "findings") onNode(hasContentDescription("High. The tax", substring = true)).performMouseInput { moveTo(center) }
      waitForIdle()
      capturePanel("view", "${each.name.lowercase()}-opinion-$name", set.second, 340, "threads")
    }
  }
}
