package j3.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.capturePanel
import j3.ui.kit.kitValues
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class SettingsDialogUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      androidx.compose.ui.graphics.ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() {
    awaitSwingTimers()
  }

  @Test
  fun `search and clearing it retain the last page even across an empty result`() = runComposeUiTest {
    val shown = mutableStateOf(SettingsPage.WORKTREES)
    val query = mutableStateOf("")
    fun left() = sectionsFor(query.value, SETTING_ENTRIES)
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        Box(Modifier.size(240.dp, 500.dp).testTag("list")) {
          SettingsList(::left, shown, query, {
            query.value = it
            sectionShown(shown.value, left())?.let { page -> shown.value = page }
          }, { shown.value = it })
        }
      }
    }
    capturePanel("list", "sections", 240, 500, "settings")
    val search = onNodeWithContentDescription(SETTINGS_SEARCH)
    search.performTextReplacement("sound")
    onNodeWithText(SettingsPage.NOTIFICATIONS.title).assertIsDisplayed()
    onNodeWithText(SettingsPage.WORKTREES.title).assertDoesNotExist()
    search.performTextReplacement("zzz")
    onNodeWithText(SETTINGS_NO_MATCH).assertIsDisplayed()
    assertEquals(SettingsPage.NOTIFICATIONS, shown.value)
    search.performTextReplacement("")
    onNodeWithText(SettingsPage.WORKTREES.title).performClick()
    waitForIdle()
    assertEquals(SettingsPage.WORKTREES, shown.value)
    search.requestFocus()
    search.performKeyInput {
      pressKey(Key.Tab)
      pressKey(Key.MoveEnd)
      pressKey(Key.Enter)
    }
    waitForIdle()
    assertEquals(SettingsPage.PLUGINS, shown.value)
  }

  @Test
  fun `footer keeps actions distinct and shows the validation error before save errors`() = runComposeUiTest {
    val dirty = mutableStateOf(false)
    val problem = mutableStateOf<String?>(null)
    val notSaved = mutableStateOf<String?>(null)
    val pressed = mutableListOf<String>()
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light, 18)) {
        Box(Modifier.size(480.dp, 52.dp).testTag("foot")) {
          SettingsFoot(dirty, problem, notSaved, { pressed.add("cancel") }, { pressed.add("apply") }, { pressed.add("ok") })
        }
      }
    }
    val apply = onNodeWithContentDescription("Apply")
    apply.assertIsNotEnabled()
    runOnIdle {
      dirty.value = true
      notSaved.value = "Could not save"
      problem.value = "Invalid branch prefix"
    }
    onNodeWithText("Invalid branch prefix").assertIsDisplayed()
    capturePanel("foot", "invalid", 480, 52, "settings")
    apply.performClick()
    runOnIdle { problem.value = null }
    onNodeWithText("Could not save").assertIsDisplayed()
    onNodeWithContentDescription("Cancel").performClick()
    onNodeWithContentDescription("OK").performClick()
    waitForIdle()
    assertEquals(listOf("apply", "cancel", "ok"), pressed)
  }
}
