package j3.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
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
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class SelectRowsUiTest {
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
  fun light() = checkRows(KitMode.Light, 320, 13)

  @Test
  fun dark() = checkRows(KitMode.Dark, 320, 13)

  @Test
  fun narrowLight() = checkRows(KitMode.Light, 220, 18)

  @Test
  fun narrowDark() = checkRows(KitMode.Dark, 220, 18)

  private fun checkRows(mode: KitMode, width: Int, base: Int) = runComposeUiTest {
    val kit = kitValues(mode, base)
    val look = selectLook(focused = true, open = true, enabled = true, placeholder = false, dark = mode == KitMode.Dark)
    val items = listOf("j3", "PaperSpace", "Terminal", "Add project…")
    val picks = mutableListOf<Int>()
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
          Column(Modifier.size(width.dp, 240.dp).testTag("picker").background(kit.colors.surfaceFrame).padding(12.dp)) {
            SelectFieldShown(items.first(), look)
            SelectRows(items, selected = 0, at = 1, look.list, Modifier.fillMaxWidth(), lineBefore = 3, onPick = { picks.add(it) })
          }
        }
      }
    }
    capturePanel("picker", "${mode.name}-$width", width, 240, "dialogs")
    onNode(isSelected() and hasText("j3")).assertIsSelected()
    onNodeWithText("PaperSpace").assertIsNotSelected().performClick()
    runOnIdle { assertEquals(listOf(1), picks) }
  }
}
