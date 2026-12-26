package j3.ui.web

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.kitValues
import j3.ui.kit.runJ3ComposeUiTest
import j3.ui.kit.testTheme
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class BrowserAllowUiTest {
  companion object {
    @BeforeAll
    @JvmStatic
    fun startSkia() {
      ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() = awaitSwingTimers()

  private fun ComposeUiTest.show(mode: KitMode = KitMode.Light, content: @androidx.compose.runtime.Composable () -> Unit) {
    val kit = kitValues(mode)
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) { Box(Modifier.width(620.dp).testTag("all")) { content() } }
      }
    }
    waitForIdle()
  }

  @Test
  fun `Not now has the focus, and only Allow allows`() = runJ3ComposeUiTest {
    val answers = ArrayList<String>()
    show { AllowBrowserView(onCancel = { answers += "no" }) { answers += "allow" } }
    onNodeWithContentDescription("Not now").assertIsFocused()
    onNodeWithTag("all").performKeyInput { pressKey(Key.Enter) }
    onNodeWithText(RULE_FILE).assertExists()
    onNodeWithContentDescription("Allow…").performClick()
    runOnIdle { assertEquals(listOf("no", "allow"), answers) }
  }

  @Test
  fun `the card says what is so and what can be done`() = runJ3ComposeUiTest {
    val asked = ArrayList<String>()
    show {
      Column { for (state in BrowserAllow.entries) BrowserAllowCard(state) { asked += state.name } }
    }
    onNodeWithContentDescription("Try again").performClick()
    onNodeWithContentDescription("Restart").performClick()
    onNodeWithText(browserWord("allow.never")).assertExists()
    runOnIdle { assertEquals(listOf("FAILED", "RESTART"), asked) }
  }
}
