package j3.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.artifacts.removeHostTip
import j3.pulls.DRAFTS_SETTING
import j3.pulls.FETCH_SETTING
import j3.ui.kit.Kit
import j3.ui.kit.KitMode
import j3.ui.kit.KitSpace.dp as S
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
class SettingsPagesKitUiTest {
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
  fun lightPages() = pages(KitMode.Light)

  @Test
  fun darkPages() = pages(KitMode.Dark)

  private val plugins = listOf(
    PluginRow("formatter", "Formatter", "2.4", "Tools", true, true, null, null),
    PluginRow("reader", "Notebook", "1.0", "Editors", true, false, "off: failed at start", "Missing dependency"),
    PluginRow("git", "Git", "bundled", "", false, true, "always on", null),
  )
  private val rules = PermissionsShown(
    listOf(RuleRow("Never run", "git push --force*", "refused 3 times"), RuleRow("Always asked", "git push*", "asked once")),
    listOf(RuleRow(null, "gradlew test*", "used 12 times")), emptyList(), NO_PROJECT_RULES, NO_ALLOW_RULES,
  )

  @Test
  fun `a narrow permissions card shows the project before its open button`() = runComposeUiTest {
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark, 18), LocalDensity provides Density(1f)) {
        Box(Modifier.size(178.dp, 400.dp)) {
          PermissionsPageContent(
            projectChoices(listOf("/work/site")), "/work/site", rules, PermissionsPageActions({}, {}, { _, _ -> }),
          )
        }
      }
    }
    val project = onNodeWithText("site").getBoundsInRoot()
    val open = onNodeWithContentDescription("Open j3.json").getBoundsInRoot()
    org.junit.jupiter.api.Assertions.assertTrue(project.right > project.left && project.bottom <= open.top)
  }

  private fun pages(mode: KitMode) = runComposeUiTest {
    var page by mutableStateOf(SettingsPage.PLUGINS)
    var editable by mutableStateOf(true)
    var stored by mutableStateOf(false)
    var narrow by mutableStateOf(false)
    val events = mutableListOf<String>()
    val pluginActions = PluginsPageActions(
      install = { events += "install" }, flip = { events += it.id }, remove = { events += "remove ${it.id}" },
      why = { events += "why ${it.id}" }, restart = { events += "restart" },
      marketplace = { events += "marketplace" }, browse = { events += "browse" },
    )
    val permissions = PermissionsPageActions(
      pick = { events += "pick $it" }, open = { events += "open $it" }, remove = { path, rule -> events += "remove $path $rule" },
    )
    val hosts = hostRows(mapOf("/work/j3" to listOf("img.example.com"), "/work/site" to listOf("images.example.org")))
    val prefix = mode.name.lowercase()
    val width = 620
    val height = 620
    setContent {
      val kit = kitValues(mode, if (narrow) 18 else 13)
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
          Box(
            Modifier.size(if (narrow) 320.dp else width.dp, height.dp)
              .background(Kit.colors.surfaceIsland).testTag("page").padding(S.s4),
          ) {
            key(page) {
              when (page) {
                SettingsPage.PLUGINS -> PluginsPageContent(plugins, true, true, stored, pluginActions, editable)
                SettingsPage.PERMISSIONS -> PermissionsPageContent(
                  projectChoices(listOf("/work/j3", "/work/site")), "/work/j3", rules, permissions,
                )
                SettingsPage.GIT -> GitPageContent(
                  "Found gh 2.62.", true, true, false, { events += "sign in" },
                  { events += "drafts $it" }, { events += "fetch $it" },
                )
                SettingsPage.ARTIFACTS -> ArtifactsPageContent(
                  listOf("claude.ai", "design.example.com"), { events += "add" }, { events += "remove $it" },
                )
                SettingsPage.BROWSER -> BrowserPageContent(LinkOpen.SYSTEM, { events += "link $it" })
                SettingsPage.APPEARANCE -> PictureHostsContent(hosts) { events += "forget ${it.project} ${it.host}" }
                SettingsPage.AGENTS, SettingsPage.WORKTREES, SettingsPage.QUICK_ACTIONS,
                SettingsPage.NOTIFICATIONS, SettingsPage.KEYS -> error("Unexpected page")
              }
            }
          }
        }
      }
    }

    capturePanel("page", "$prefix-plugins", width, height, "settings")
    onNodeWithText(MARKETPLACE_BROWSE).assertDoesNotExist()
    onNodeWithContentDescription("Formatter on").performClick()
    onNodeWithContentDescription("Why?").performClick()
    onNodeWithContentDescription(MARKETPLACE_SWITCH).performScrollTo().performClick()
    runOnIdle {
      stored = true
      editable = false
    }
    onNodeWithContentDescription("Formatter on").assertIsNotEnabled()
    onNodeWithContentDescription(PLUGINS_INSTALL).assertIsNotEnabled()
    onNodeWithContentDescription(MARKETPLACE_BROWSE).performScrollTo().performClick()
    assertEquals(listOf("formatter", "why reader", "marketplace", "browse"), events)

    runOnIdle { page = SettingsPage.PERMISSIONS }
    capturePanel("page", "$prefix-permissions", width, height, "settings")
    onNodeWithText("site").performClick()
    onNodeWithContentDescription("Open j3.json").performClick()
    onNodeWithContentDescription("Remove").performScrollTo().performClick()
    assertEquals(listOf("pick /work/site", "open /work/j3", "remove /work/j3 gradlew test*"), events.takeLast(3))

    runOnIdle { page = SettingsPage.GIT }
    capturePanel("page", "$prefix-git", width, height, "settings")
    onNodeWithContentDescription("Sign in in terminal").performClick()
    onNodeWithContentDescription(DRAFTS_SETTING).requestFocus()
    onNodeWithContentDescription(DRAFTS_SETTING).performKeyInput { pressKey(Key.Spacebar) }
    onNodeWithContentDescription(FETCH_SETTING).performClick()
    assertEquals(listOf("sign in", "drafts false", "fetch true"), events.takeLast(3))

    runOnIdle {
      narrow = true
      page = SettingsPage.ARTIFACTS
    }
    capturePanel("page", "$prefix-artifacts-narrow", 320, height, "settings")
    onNodeWithContentDescription(removeHostTip("design.example.com")).requestFocus()
    onNodeWithContentDescription(removeHostTip("design.example.com")).performKeyInput { pressKey(Key.Enter) }
    onNodeWithContentDescription(ADD_HOST).performClick()
    assertEquals(listOf("remove design.example.com", "add"), events.takeLast(2))

    runOnIdle {
      narrow = false
      page = SettingsPage.APPEARANCE
    }
    capturePanel("page", "$prefix-picture-hosts", width, height, "settings")
    onNodeWithContentDescription("Remove images.example.org from site").performClick()
    assertEquals("forget /work/site images.example.org", events.last())
  }
}
