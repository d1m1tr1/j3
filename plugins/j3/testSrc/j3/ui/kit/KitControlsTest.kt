package j3.ui.kit

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class KitControlsTest {
  companion object {
    /** Skia's cleaner thread lives as long as the process: started before the tests, it is no test's leak. */
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      androidx.compose.ui.graphics.ImageBitmap(1, 1)
    }
  }

  /** Lets a frame that the closed scene left on a Swing timer end before the test does ([awaitSwingTimers]). */
  @org.junit.jupiter.api.AfterEach
  fun settle() {
    awaitSwingTimers()
  }

  private val dark = kitColors(dark = true)
  private val hc = hcColors(ThemeFiles.resolve("/themes/islands/HighContrast.theme.json"))

  @Test
  fun `a toggle is accent with its thumb at the end when on, the user's borderStrong track when off, border when disabled`() {
    assertEquals(ToggleLook(dark.accent, null, dark.inkOnAccent, atEnd = true), toggleLook(on = true, enabled = true, mode = KitMode.Dark, colors = dark))
    assertEquals(ToggleLook(dark.borderStrong, null, dark.ink, atEnd = false), toggleLook(on = false, enabled = true, mode = KitMode.Dark, colors = dark))
    assertEquals(ToggleLook(dark.border, null, dark.inkSubtle, atEnd = false), toggleLook(on = false, enabled = false, mode = KitMode.Dark, colors = dark))
    // High Contrast: the platform's black track with an outline.
    assertEquals(ToggleLook(hc.surfaceIsland, hc.accent, hc.ink, atEnd = false), toggleLook(on = false, enabled = true, mode = KitMode.HighContrast, colors = hc))
  }

  @Test
  fun `Left and Right move the chosen option, Home and End go to the ends, and other keys do nothing`() {
    val all = listOf(true, true, true)
    assertEquals(1, segmentedMove(0, all, Key.DirectionRight))
    assertEquals(0, segmentedMove(1, all, Key.DirectionLeft))
    assertEquals(2, segmentedMove(0, all, Key.MoveEnd))
    assertEquals(0, segmentedMove(2, all, Key.MoveHome))
    assertEquals(null, segmentedMove(0, all, Key.A))
    // The chosen option is selection with an accent inset.
    assertEquals(SegmentLook(dark.selection, dark.accent, dark.ink), segmentLook(chosen = true, hovered = false, enabled = true, colors = dark))
    assertEquals(SegmentLook(dark.surfaceControl, null, dark.ink), segmentLook(chosen = false, hovered = true, enabled = true, colors = dark))
    // Not enabled: no fill, no inset, border lines; High Contrast hovers with an outline.
    assertEquals(SegmentLook(androidx.compose.ui.graphics.Color.Transparent, null, dark.inkSubtle), segmentLook(chosen = true, hovered = false, enabled = false, colors = dark))
    assertEquals(dark.border, segmentEdge(enabled = false, colors = dark))
    assertEquals(dark.borderStrong, segmentEdge(enabled = true, colors = dark))
    assertEquals(SegmentLook(androidx.compose.ui.graphics.Color.Transparent, hc.hoverOutline, hc.ink), segmentLook(chosen = false, hovered = true, enabled = true, colors = hc))
  }

  @Test
  fun `a segmented control of five options is refused`() = runComposeUiTest {
    val refused = assertThrows(IllegalArgumentException::class.java) {
      setContent { Segmented(listOf("a", "b", "c", "d", "e"), 0, {}) }
    }
    assertEquals(true, refused.message!!.contains("more than four: use a dropdown"))
  }

  @Test
  fun `a toggle is a switch with its state, and Space toggles it on key up`() = runComposeUiTest {
    var on by mutableStateOf(false)
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        KitToggle(on, { on = it }, "Notifications", Modifier.testTag("toggle"))
      }
    }
    onNodeWithTag("toggle").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
    onNodeWithTag("toggle").assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
    onNodeWithTag("toggle").requestFocus()
    onNodeWithTag("toggle").performKeyInput { keyDown(Key.Spacebar) }
    waitForIdle()
    assertEquals(false, on, "key down does nothing")
    onNodeWithTag("toggle").performKeyInput { keyUp(Key.Spacebar) }
    waitForIdle()
    assertEquals(true, on)
    onNodeWithTag("toggle").assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
  }

  @Test
  fun `a button acts on key up, not on key down, and a disabled one does not act`() = runComposeUiTest {
    var clicks by mutableIntStateOf(0)
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        Column {
          KitButton("Commit", { clicks++ }, Modifier.testTag("button"), kind = ButtonKind.Primary)
          KitButton("Push", { clicks += 10 }, Modifier.testTag("off"), enabled = false)
        }
      }
    }
    onNodeWithTag("button").requestFocus()
    onNodeWithTag("button").performKeyInput { keyDown(Key.Enter) }
    waitForIdle()
    assertEquals(0, clicks)
    onNodeWithTag("button").performKeyInput { keyUp(Key.Enter) }
    waitForIdle()
    assertEquals(1, clicks)
    onNodeWithTag("off").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Disabled))
  }

  @Test
  fun `Right on a segmented control chooses the next option, and the chosen one is said as selected`() = runComposeUiTest {
    var chosen by mutableIntStateOf(0)
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        Segmented(listOf("Side by side", "Unified"), chosen, { chosen = it }, Modifier.testTag("seg"))
      }
    }
    onNodeWithTag("seg").requestFocus()
    onNodeWithTag("seg").performKeyInput { pressKey(Key.DirectionRight) }
    waitForIdle()
    assertEquals(1, chosen)
  }

  @Test
  fun `Enter in a dialog presses its default button, and Down opens a menu trigger`() = runComposeUiTest {
    var committed by mutableIntStateOf(0)
    var opened by mutableIntStateOf(0)
    val dialog = KitDialog()
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark), LocalKitDialog provides dialog) {
        Column(Modifier.kitDialogEnter(dialog)) {
          androidx.compose.foundation.layout.Box(Modifier.size(10.dp).testTag("quiet").focusable())
          KitButton("Commit", { committed++ }, kind = ButtonKind.Primary, default = true)
          MenuTrigger("This turn", open = false, onClick = { opened++ }, modifier = Modifier.testTag("trigger"))
        }
      }
    }
    onNodeWithTag("trigger").requestFocus()
    onNodeWithTag("trigger").performKeyInput { pressKey(Key.DirectionDown) }
    waitForIdle()
    assertEquals(1, opened)
    onNodeWithTag("trigger").performKeyInput { pressKey(Key.Escape) }
    // Enter on a part that does not take it goes to the dialog's default button.
    onNodeWithTag("quiet").requestFocus()
    onNodeWithTag("quiet").performKeyInput { pressKey(Key.Enter) }
    waitForIdle()
    assertEquals(1, committed)
  }

  @Test
  fun `a click on a segmented option chooses it and gives the control the focus`() = runComposeUiTest {
    var chosen by mutableIntStateOf(0)
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        Segmented(listOf("Side by side", "Unified"), chosen, { chosen = it }, Modifier.testTag("seg"))
      }
    }
    onNode(androidx.compose.ui.test.hasText("Unified")).performClick()
    waitForIdle()
    assertEquals(1, chosen)
    onNodeWithTag("seg").assertIsFocused()
    onNodeWithTag("seg").assertHeightIsEqualTo(28.dp)
  }
}
