package j3.ui.windows

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.pulls.CompareChoice
import j3.pulls.GhProblem
import j3.pulls.PullGroup
import j3.pulls.PullRow
import j3.pulls.PullTone
import j3.pulls.PullsView
import j3.pulls.ghSentence
import j3.pulls.pullRowSaid
import j3.ui.kit.Kit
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
class PullsPanelUiTest {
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

  private val first = PullRow(45, "open", PullTone.OPEN, "Restore focus after paste", "j3/paste → main · 2h", "https://github.com/studio/j3/pull/45", "branch")
  private val second = PullRow(44, "draft", PullTone.DRAFT, "Keep project names visible", "j3/labels → main · 1d", "https://github.com/studio/j3/pull/44", null)
  private val shown = PullsView.Shown("studio/j3", listOf(first, second), 0, false)

  @Test
  fun `focus follows the request on refresh and the thread has a separate keyboard action`() = runComposeUiTest {
    var view by mutableStateOf(shown)
    val opened = mutableListOf<String>()
    val actions = PullsActions(open = { opened.add(it.url) }, thread = { opened.add(it) })
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        Box(Modifier.size(360.dp, 240.dp)) { PullsPanel(view, true, actions) { 120_000L } }
      }
    }
    val list = onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.CollectionInfo))
    list.requestFocus()
    list.performKeyInput { pressKey(Key.K) }
    runOnIdle { view = shown.copy(rows = shown.rows.reversed()) }
    list.performKeyInput { pressKey(Key.Enter) }
    list.performKeyInput { pressKey(Key.DirectionDown) }
    list.performKeyInput { pressKey(Key.Tab) }
    val thread = onNodeWithContentDescription("Open thread for pull request #45")
    thread.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
    thread.performMouseInput { click() }
    onNodeWithContentDescription(pullRowSaid(first)).performClick()
    runOnIdle { assertEquals(listOf(second.url, "branch", "branch", first.url), opened) }
  }

  @Test
  fun light() = panel(KitMode.Light, 360, 13)

  @Test
  fun dark() = panel(KitMode.Dark, 360, 13)

  @Test
  fun narrow() = panel(KitMode.Dark, 224, 18)

  private fun panel(mode: KitMode, width: Int, base: Int) = runComposeUiTest {
    var view by mutableStateOf<PullsView>(shown.copy(rows = listOf(first.copy(line = "j3/preserve-focus-after-pasting-multiple-lines → main · 2h"), second)))
    var active by mutableStateOf(true)
    val compare = "https://github.com/studio/j3/compare"
    val opened = mutableListOf<String>()
    val actions = PullsActions(compare = { opened.add(it) }, signIn = { opened.add("terminal") })
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(mode, base), LocalDensity provides Density(1f)) {
        Box(Modifier.size(width.dp, 280.dp).background(Kit.colors.surfaceIsland).testTag("pulls")) {
          PullsPanel(view, active, actions) { 120_000L }
        }
      }
    }
    fun shot(name: String) = capturePanel("pulls", "$mode-$width-$name", width, 280, "pulls")
    onNodeWithText("studio/j3 · read 2m ago").assertIsDisplayed()
    onNodeWithText("Open", useUnmergedTree = true).assertIsDisplayed()
    onNodeWithContentDescription("Open thread for pull request #45").assertIsDisplayed()
    shot("list")
    val list = onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.CollectionInfo))
    list.requestFocus()
    list.performKeyInput { pressKey(Key.K) }
    shot("draft-focus")
    list.performKeyInput { pressKey(Key.MoveHome) }
    list.performKeyInput { pressKey(Key.Tab) }
    onNodeWithContentDescription("Open thread for pull request #45").assertIsFocused()
    shot("thread-focus")
    runOnIdle { view = PullsView.Waiting }
    onNodeWithText("Reading the pull requests…").assertIsDisplayed()
    shot("reading")
    runOnIdle { view = shown.copy(rows = emptyList(), mine = true) }
    onNodeWithText("None of the open pull requests are yours.").assertIsDisplayed()
    shot("mine")
    runOnIdle { view = PullsView.Failed(ghSentence(GhProblem.NotInstalled), GhProblem.NotInstalled, compare) }
    onNodeWithText("Pull requests open on the compare page instead.").assertIsDisplayed()
    shot("compare")
    onNodeWithContentDescription("Open the compare page").performClick()
    runOnIdle { view = PullsView.Failed(ghSentence(GhProblem.NotSignedIn), GhProblem.NotSignedIn) }
    onNodeWithText("Sign in to read pull requests for this project.").assertIsDisplayed()
    shot("sign-in")
    onNodeWithContentDescription("Sign in in terminal").performClick()
    runOnIdle { active = false }
    onNodeWithText("No project in front").assertIsDisplayed()
    onNodeWithContentDescription("Sign in in terminal").assertDoesNotExist()
    shot("no-project")
    runOnIdle {
      active = true
      view = PullsView.Failed(ghSentence(GhProblem.NotInstalled), GhProblem.NotInstalled)
    }
    onNodeWithContentDescription("Open the compare page").assertDoesNotExist()
    runOnIdle { view = PullsView.Failed(ghSentence(GhProblem.Network), GhProblem.Network) }
    onNodeWithText("GitHub could not be reached.").assertIsDisplayed()
    shot("network")
    assertEquals(listOf(compare, "terminal"), opened)
  }

  @Test fun groupedLight() = groups(KitMode.Light)

  @Test fun groupedDark() = groups(KitMode.Dark)

  private fun groups(mode: KitMode) = runComposeUiTest {
    val shop = first.copy(title = "Round the cart totals", line = "j3/totals → main · 2h", url = "https://github.com/acme/shop/pull/45")
    val api = first.copy(title = "Totals in cents", line = "fix/cents → main · 3h", url = "https://github.com/acme/shop-api/pull/45", threadId = null)
    val grouped = PullsView.Grouped("/shop", listOf(
      PullGroup("/shop", "shop", "acme/shop", listOf(shop, second.copy(number = 41, title = "Keep the size filter", line = "j3/filter → main · 1d"))),
      PullGroup("/api", "backend", "acme/shop-api", listOf(api, api.copy(number = 38, title = "Faster stock search", line = "stock → main · 4d"))),
      PullGroup("/tools", "tools", "acme/tools"),
    ), 0, false)
    var view by mutableStateOf<PullsView>(grouped)
    val opened = mutableListOf<String>()
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(mode, 13), LocalDensity provides Density(1f)) {
        Box(Modifier.size(328.dp, 310.dp).background(Kit.colors.surfaceIsland).testTag("pulls")) {
          PullsPanel(view, true, PullsActions(open = { opened.add(it.url) }, compare = { opened.add(it) })) { 120_000L }
        }
      }
    }
    onNodeWithText("3 repositories · read 2m ago").assertIsDisplayed()
    capturePanel("pulls", "$mode-groups", 328, 310, "pulls")
    val own = onNodeWithContentDescription("#45 in acme/shop,", substring = true)
    own.performClick()
    onNodeWithText("shop").performClick()
    own.assertDoesNotExist()
    onNodeWithContentDescription("#45 in acme/shop-api,", substring = true).performClick()
    capturePanel("pulls", "$mode-folded", 328, 310, "pulls")
    assertEquals(listOf(shop.url, api.url), opened)
    runOnIdle {
      view = grouped.copy(folder = "/mixed", groups = listOf(
        grouped.groups.first().copy(rows = listOf(shop)),
        grouped.groups[1].copy(rows = emptyList(), error = ghSentence(GhProblem.NotThisRepository)),
        PullGroup("/tools", "tools", null),
        PullGroup("/site", "site", "acme/site", loading = true),
        PullGroup("/lib", "shop › libs/ui", "acme/ui", deferred = true, submodule = true),
      ))
    }
    onNodeWithText("Not on GitHub").assertIsDisplayed()
    onNodeWithText("Submodule").assertIsDisplayed()
    capturePanel("pulls", "$mode-mixed", 328, 310, "pulls")
    runOnIdle {
      view = PullsView.Failed("", GhProblem.NotSignedIn, multiple = true)
    }
    onNodeWithText("Sign in to read pull requests for these repositories.").assertIsDisplayed()
    onNodeWithContentDescription("Sign in in terminal").assertIsDisplayed()
    capturePanel("pulls", "$mode-signed-out", 328, 310, "pulls")
    val compare = "https://github.com/acme/shop-api/compare"
    runOnIdle {
      view = PullsView.Failed("", GhProblem.NotInstalled, multiple = true, choices = listOf(
        CompareChoice("shop", "acme/shop", "https://github.com/acme/shop/compare"),
        CompareChoice("backend", "acme/shop-api", compare),
      ))
    }
    capturePanel("pulls", "$mode-missing", 328, 310, "pulls")
    onNodeWithContentDescription("Open the compare page").performClick()
    onNodeWithContentDescription("backend, acme/shop-api").performClick()
    assertEquals(compare, opened.last())
  }
}
