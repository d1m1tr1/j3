package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import j3.settings.InstallRun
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

/** The lines of an install over the box, wide and narrow (#90, Task 11e; board V15). */
@OptIn(ExperimentalTestApi::class)
class InstallLineUiTest {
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

  private fun line(run: InstallRun, signedIn: Boolean? = null) = installLine(run, "claude", "Claude Code", "2.1.327", signedIn, signIn = true, canUpdate = true)

  @Test
  fun `V15 - each line with its links, at 720 and at 320`() {
    val lines = listOf(
      line(InstallRun.Running(terminalShown = false)), line(InstallRun.Installed("2.1.357", false, true, 0)), line(InstallRun.Installed("2.1.357", false, true, 0), signedIn = true),
      line(InstallRun.NotThere(0)), line(InstallRun.NotThere(1)), line(InstallRun.Installed("2.1.290", true, true, 0)), line(InstallRun.Unseen(false)),
    )
    for (mode in listOf(KitMode.Light, KitMode.Dark)) for ((width, height) in listOf(720 to 330, 320 to 560)) runComposeUiTest {
      val did = ArrayList<String>()
      val kit = kitValues(mode, base = 13)
      setContent {
        JewelTheme(testTheme(kit), swingCompatMode = false) {
          CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
            Column(Modifier.size(width.dp, height.dp).background(kit.colors.surfaceIsland).testTag("lines").padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
              SwitchStrip(SwitchLine("claude", "Claude Code", true, "Claude Code was not found on this computer. Your message is back in the box.", listOf(SwitchLink.INSTALL, SwitchLink.SETTINGS)), canTry = false) { did += it.name }
              for (each in lines) InstallStrip(each, onLink = { action, _ -> did += action.name }, onHide = { did += "hide" })
            }
          }
        }
      }
      capturePanel("lines", "v15-$width-${mode.name.lowercase()}", width, height, "settings")
      for (label in listOf("Install…", "Sign in…", "Try again", "Update")) onNodeWithText(label).performClick()
      onNodeWithContentDescription("It has ended. Lets the waiting messages go. Press it only when the command in the terminal has ended.").performClick()
      runOnIdle { assertEquals(listOf("INSTALL", "SIGN_IN", "TRY_AGAIN", "UPDATE", "HAS_ENDED"), did) }
      val update = onNodeWithText("Update").getBoundsInRoot()
      assertTrue(update.left >= 0.dp && update.right <= width.dp)
    }
  }

  @Test
  fun `the line is hidden by its x`() = runComposeUiTest {
    var hidden = 0
    val kit = kitValues(KitMode.Light, base = 13)
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit) { InstallStrip(line(InstallRun.NotThere(1)), onLink = { _, _ -> }, onHide = { hidden++ }) }
      }
    }
    onNodeWithContentDescription("Hide").performClick()
    runOnIdle { assertEquals(1, hidden) }
  }
}
