package j3.ui.kit

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.dp
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class KitMenuUiTest {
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

  @Test
  fun `Home and End keep the keyboard choice visible in a long settings menu`() = runComposeUiTest {
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        val items = List(40) { MenuItem("Project $it", run = {}) }
        KitMenu(listOf(items), {}, Modifier.testTag("menu").height(100.dp).verticalScroll(rememberScrollState()))
      }
    }
    waitForIdle()
    onNodeWithTag("menu").performKeyInput { pressKey(Key.MoveEnd) }
    onNodeWithContentDescription("Project 39").assertIsDisplayed()
    onNodeWithTag("menu").performKeyInput { pressKey(Key.MoveHome) }
    onNodeWithContentDescription("Project 0").assertIsDisplayed()
  }

  @Test
  fun `a menu takes the focus, runs a row of a submenu by keys, and Escape closes it`() = runComposeUiTest {
    val ran = ArrayList<String>()
    var closed by mutableIntStateOf(0)
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        KitMenu(
          listOf(
            listOf(MenuItem("Open", run = { ran += "Open" }), MenuItem("Copy path", enabled = false)),
            listOf(MenuItem("New", submenu = listOf(listOf(MenuItem("File", run = { ran += "File" }), MenuItem("Folder", run = { ran += "Folder" }))))),
          ),
          onClose = { closed++ }, modifier = Modifier.testTag("menu"),
        )
      }
    }
    waitForIdle()
    // Down twice: Open, then New (Copy path is disabled); Right opens New's submenu; Down, Enter runs Folder.
    onNodeWithTag("menu").performKeyInput { pressKey(Key.DirectionDown); pressKey(Key.DirectionDown); pressKey(Key.DirectionRight); pressKey(Key.DirectionDown); pressKey(Key.Enter) }
    waitForIdle()
    assertEquals(listOf("Folder"), ran)
    assertEquals(1, closed)
    // Escape closes the open submenu first, then the menu.
    onNodeWithTag("menu").performKeyInput { pressKey(Key.Escape) }
    waitForIdle()
    assertEquals(1, closed)
    onNodeWithTag("menu").performKeyInput { pressKey(Key.Escape) }
    waitForIdle()
    assertEquals(2, closed)
  }

  @Test
  fun `island tabs choose with Right, say their count, and a field says its error`() = runComposeUiTest {
    var chosen by mutableIntStateOf(0)
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        Column {
          IslandTabs(listOf(IslandTab("Changed", 190), IslandTab("All", 1200)), chosen, { chosen = it }, Modifier.testTag("tabs"))
          KitField("bad name", {}, Modifier.testTag("field"), placeholder = "Branch", state = FieldState.Error("Name taken"))
        }
      }
    }
    onNodeWithTag("tabs").requestFocus()
    onNodeWithTag("tabs").performKeyInput { pressKey(Key.DirectionRight) }
    waitForIdle()
    assertEquals(1, chosen)
    onNode(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("All, 1200, selected"))).assertExists()
    onNode(SemanticsMatcher.expectValue(SemanticsProperties.Error, "Name taken")).assertExists()
  }

  @Test
  fun `island tabs stand side by side, each as wide as its words, and a menu and its submenu are each 260 wide at least`() = runComposeUiTest {
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) {
        Column(Modifier.width(600.dp)) {
          IslandTabs(listOf(IslandTab("Changed", 190), IslandTab("All", 1200)), 0, {}, Modifier.testTag("tabs"))
          KitMenu(listOf(listOf(MenuItem("New", submenu = listOf(listOf(MenuItem("File")))))), onClose = {}, modifier = Modifier.testTag("menu"))
        }
      }
    }
    waitForIdle()
    val changed = onNode(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Changed, 190, selected"))).getBoundsInRoot()
    val all = onNode(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("All, 1200"))).getBoundsInRoot()
    assertTrue(changed.right.value - changed.left.value > 0f && all.right.value - all.left.value > 0f, "$changed $all")
    assertTrue(all.left.value >= changed.right.value, "$changed $all")
    onNodeWithTag("menu").performKeyInput { pressKey(Key.DirectionDown); pressKey(Key.DirectionRight) }
    waitForIdle()
    val file = onNode(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("File"))).getBoundsInRoot()
    val new = onNode(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("New"))).getBoundsInRoot()
    assertTrue(file.left.value >= new.right.value, "the submenu stands beside the menu: $new $file")
    assertTrue(file.right.value - file.left.value >= MENU_MIN_W - 2 * KitSpace.s1 - 2, "$file")
  }
}
