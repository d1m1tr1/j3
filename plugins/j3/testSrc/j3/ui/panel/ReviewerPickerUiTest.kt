package j3.ui.panel

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.review.OpeningKey
import j3.review.PickerRow
import j3.review.ReviewerChoices
import j3.threads.AgentIdentity
import j3.threads.ReviewerPick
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

/** The picker of a reviewer as it is drawn and pressed (#93, board `ThreadReviewer`, R1 to R4). */
@OptIn(ExperimentalTestApi::class)
class ReviewerPickerUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      androidx.compose.ui.graphics.ImageBitmap(1, 1)
    }

    private const val NO_ASKING = "My agent has no mode that asks first, so j3 cannot keep a review read-only."
    private const val OWN = "This thread's agent. It reviews in a new session."
  }

  @AfterEach
  fun settle() = awaitSwingTimers()

  private fun row(id: String, name: String, enabled: Boolean = true, chosen: Boolean = false, note: String? = null) = PickerRow(id, name, ReviewerPick(AgentIdentity(id), name), enabled, chosen, note)
  private val codex = row("codex", "Codex")
  private val dim = row("custom:x", "My agent", enabled = false, note = NO_ASKING)
  private val details = ReviewerChoices("Reviewer", false, "Read-only. It runs when you press Review in Changes.",
                                        listOf(PickerRow(null, "None", null, true, true), codex, row("claude", "Claude Code", note = OWN), dim), true, "1 needs sign-in")
  private val asks = details.copy(title = "Who reviews these 4 files?", asks = true, hint = "The review starts when you pick. The pick is kept for this thread.", rows = details.rows.drop(1))
  private val refused = asks.copy(rows = listOf(row("codex", "Codex", enabled = false, chosen = true, note = "Codex is not signed in."), row("claude", "Claude Code", note = OWN)))
  private val nobody = asks.copy(title = "Who reviews PR #45?", hint = "No agent is ready.", rows = emptyList())

  private val said = ArrayList<String>()
  private var choices by mutableStateOf(details)
  private var mode by mutableStateOf(KitMode.Light)
  private var high = 0

  private fun picker(opened: OpeningKey = OpeningKey(false), keys: Boolean = false, test: ComposeUiTest.() -> Unit) = runComposeUiTest {
    setContent {
      val kit = kitValues(mode)
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
          Box(Modifier.size(320.dp, 280.dp).testTag("picker").background(kit.colors.surfaceFrame).padding(10.dp)) {
            androidx.compose.runtime.key(choices.title) { ReviewerPickerView(choices, opened, keys, { said += "pick ${it.name}" }, { said += "more" }) { high = it } }
          }
        }
      }
    }
    test()
  }

  private fun ComposeUiTest.keys(keys: List<Key>) {
    onNodeWithContentDescription(choices.title + ". " + choices.hint).performKeyInput { for (key in keys) pressKey(key) }
    waitForIdle()
  }

  @Test
  fun `the keys go over the rows that can be picked, also More agents, and Enter and Space pick`() = picker {
    keys(listOf(Key.Enter))
    keys(listOf(Key.DirectionDown, Key.Enter))
    keys(listOf(Key.DirectionDown, Key.Spacebar))
    // Past the one that cannot be picked.
    keys(listOf(Key.DirectionDown, Key.Enter))
    keys(listOf(Key.DirectionDown, Key.Enter))
    keys(listOf(Key.DirectionUp, Key.Enter))
    keys(listOf(Key.MoveHome, Key.Enter))
    assertEquals(listOf("pick None", "pick Codex", "pick Claude Code", "more", "pick None", "more", "pick None"), said)
  }

  @Test
  fun `a press picks a row, and one that cannot be picked says why and does nothing`() = picker {
    onNodeWithContentDescription("Codex").performClick()
    onNodeWithContentDescription("My agent. $NO_ASKING").assertIsNotEnabled()
    onNodeWithContentDescription("My agent. $NO_ASKING").performClick()
    onNodeWithContentDescription("More agents…. 1 needs sign-in").performClick()
    waitForIdle()
    assertEquals(listOf("pick Codex", "more"), said)
    onNodeWithContentDescription("None, chosen").assertExists()
  }

  @Test
  fun `the Enter that opened it does not pick when it is let go, and the next one does`() {
    choices = asks
    picker(OpeningKey(true), keys = true) {
      onNodeWithContentDescription(asks.title + ". " + asks.hint).performKeyInput { keyDown(Key.Enter); keyUp(Key.Enter) }
      waitForIdle()
      assertEquals(emptyList<String>(), said)
      keys(listOf(Key.Enter))
      assertEquals(listOf("pick Codex"), said)
    }
  }

  @Test
  fun `it is as high as its rows, and changes with them`() = picker {
    waitForIdle()
    val before = high
    assertEquals(true, before in 180..260, "$before")
    runOnIdle { choices = nobody }
    waitForIdle()
    assertEquals(true, high < before - 80, "$high after $before")
  }

  @Test
  fun `pictures`() = picker(keys = true) {
    for (each in listOf(KitMode.Light, KitMode.Dark)) for ((name, shown) in listOf("details" to details, "asks" to asks, "refused" to refused, "nobody" to nobody)) {
      runOnIdle { mode = each; choices = shown }
      waitForIdle()
      onNodeWithTag("picker")
      capturePanel("picker", "${each.name.lowercase()}-reviewer-$name", 320, 280, "threads")
    }
  }
}
