package j3.update

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.capturePanel
import j3.ui.kit.kitValues
import j3.ui.kit.testTheme
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class UpdateBodyUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() {
    awaitSwingTimers()
  }

  @Test
  fun lightUpdate() = update(KitMode.Light)

  @Test
  fun darkUpdate() = update(KitMode.Dark)

  private fun update(mode: KitMode) = runComposeUiTest {
    val kit = kitValues(mode, base = 18)
    val calls = mutableListOf<String>()
    val view = UpdateView(
      "Could not check for updates", lines = listOf("Could not reach GitHub." to Tone.FAILED),
      left = OPEN_ON_GITHUB, buttons = listOf(CLOSE, TRY_AGAIN), primary = TRY_AGAIN,
    )
    val actions = UpdateWindowActions({ label, _ -> calls += label }, { calls += OPEN_ON_GITHUB }, {}, {})
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
          Box(Modifier.size(320.dp, 320.dp).testTag("update").background(kit.colors.surfaceIsland)) {
            UpdateBody(view, UpdateState.Idle, actions)
          }
        }
      }
    }
    capturePanel("update", "${mode.name.lowercase()}-update", 320, 320, group = "extra")
    onNodeWithText(OPEN_ON_GITHUB).performClick()
    for (label in view.buttons) {
      val button = onNodeWithContentDescription(label)
      val bounds = button.getBoundsInRoot()
      assertTrue(bounds.left >= 0.dp && bounds.right <= 320.dp && bounds.bottom <= 320.dp && bounds.right > bounds.left)
      button.performClick()
    }
    assertEquals(listOf(OPEN_ON_GITHUB, CLOSE, TRY_AGAIN), calls)
  }
}
