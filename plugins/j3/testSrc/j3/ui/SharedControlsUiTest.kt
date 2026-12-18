package j3.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.ui.kit.GalleryIcons
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.kitValues
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class SharedControlsUiTest {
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
  fun largeTextKeepsTheCountAndStacksTheButtons() = runComposeUiTest {
    var picked by mutableStateOf(0)
    val calls = mutableListOf<String>()
    val words = listOf(TabWord("All"), TabWord("Pending confirmation", enabled = false), TabWord("Changed", countText = "…"))
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark, base = 18), LocalDensity provides Density(1f)) {
        Column(Modifier.width(220.dp)) {
          TabsRow(words, picked, { picked = it }, oneLine = true)
          QuietRow(GalleryIcons.file, "Review", fact = "4m", expanded = false, tip = "docs/Review.md", onClick = { calls += "row" })
          StartButtons("Add a project", { calls += "add" }, { calls += "start" })
        }
      }
    }
    val strip = onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
    strip.requestFocus()
    strip.performKeyInput { pressKey(Key.DirectionRight) }
    runOnIdle { assertEquals(2, picked) }
    onNodeWithContentDescription("Changed, …").assertExists()
    onNodeWithContentDescription("More tabs").assertExists()
    val row = onNodeWithContentDescription("Review, 4m, collapsed")
    val bounds = row.getBoundsInRoot()
    assertEquals(31.dp, bounds.bottom - bounds.top)
    row.requestFocus()
    row.performKeyInput { pressKey(Key.Enter) }
    val add = onNodeWithContentDescription("Add a project")
    val start = onNodeWithContentDescription("Start without a project")
    assertTrue(add.getBoundsInRoot().bottom < start.getBoundsInRoot().top)
    add.performClick()
    start.performClick()
    runOnIdle { assertEquals(listOf("row", "add", "start"), calls) }
  }
}
