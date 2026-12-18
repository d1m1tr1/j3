package j3.welcome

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
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.settings.AgentDot
import j3.settings.WelcomeAgentRow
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
class WelcomeCardUiTest {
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
  fun lightWelcome() = welcome(KitMode.Light)

  @Test
  fun darkWelcome() = welcome(KitMode.Dark)

  private fun welcome(mode: KitMode) = runComposeUiTest {
    val kit = kitValues(mode, base = 18)
    val calls = mutableListOf<String>()
    val actions = WelcomeActions(
      use = { calls += "use $it" }, signIn = { calls += "sign in $it" }, addAgent = { calls += "agent" },
      install = { calls += "install $it" }, addProject = { calls += "project" }, startWithoutProject = { calls += "scratch" },
    )
    val row = WelcomeAgentRow("codex", "Codex", AgentDot.READY, "Ready")
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
          Box(Modifier.size(360.dp, 760.dp).testTag("welcome").background(kit.colors.surfaceFrame)) {
            WelcomeCard(listOf(row to listOf(WelcomeAction.USE)), null, null, actions)
          }
        }
      }
    }
    capturePanel("welcome", "${mode.name.lowercase()}-welcome", 360, 760, group = "extra")
    for (label in listOf("Use", "Add…", "Add a project", "Start without a project")) {
      val button = onNodeWithContentDescription(label)
      val bounds = button.getBoundsInRoot()
      assertTrue(bounds.left >= 0.dp && bounds.right <= 360.dp && bounds.bottom <= 760.dp && bounds.right > bounds.left)
      button.performClick()
    }
    assertEquals(listOf("use codex", "agent", "project", "scratch"), calls)
  }
}
