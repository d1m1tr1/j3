package j3.ui.web

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.settings.BrowserPageContent
import j3.settings.LINK_OPEN_SETTING
import j3.settings.LinkOpen
import j3.ui.chat.LinkTooltipCard
import j3.ui.kit.Kit
import j3.ui.kit.KitMode
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.capturePanel
import j3.ui.kit.kitValues
import j3.ui.kit.runJ3ComposeUiTest
import j3.ui.kit.testTheme
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/** Visual and interaction checks for #129 (Settings › Browser and two-line link tooltip) in light and dark. */
@OptIn(ExperimentalTestApi::class)
class ThreadLinksUiTest {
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
  fun `Settings Browser segmented control toggles setting and tooltip shows address and both ways in light and dark`() {
    for ((mode, name) in listOf(KitMode.Light to "light", KitMode.Dark to "dark")) {
      runJ3ComposeUiTest {
        val picked = mutableListOf<LinkOpen>()
        setContent {
          val kit = kitValues(mode, 13)
          var setting by remember { mutableStateOf(LinkOpen.SYSTEM) }
          JewelTheme(testTheme(kit), swingCompatMode = false) {
            CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
              Box(Modifier.size(560.dp, 260.dp).background(Kit.colors.surfaceIsland).testTag("links-board").padding(S.s4)) {
                Column(verticalArrangement = Arrangement.spacedBy(S.s4)) {
                  BrowserPageContent(setting, onPick = { setting = it; picked += it }, mac = true)
                  LinkTooltipCard(linkTooltip("https://docs.pay.example/rounding", local = false, setting, browser = true, mac = true))
                }
              }
            }
          }
        }
        onNodeWithText(LINK_OPEN_SETTING).assertIsDisplayed()
        onNodeWithText("Click: system browser · ⌘ click: a tab of j3").assertIsDisplayed()
        capturePanel("links-board", "links-$name", 560, 260, "links")
        onNodeWithText("j3").performClick()
        waitForIdle()
        assertEquals(listOf(LinkOpen.J3), picked)
        onNodeWithText("Click: a tab of j3 · ⌘ click: system browser").assertIsDisplayed()
      }
    }
  }
}
