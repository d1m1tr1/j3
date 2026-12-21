package j3.ui.kit

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/** A row knows that its own text is selected (#74, check 0b and Ruling 11). */
@OptIn(ExperimentalTestApi::class)
class KitSelectionUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      androidx.compose.ui.graphics.ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun timers() = awaitSwingTimers()

  /** Reads what is selected outside of the rows: a row that is scrolled away cannot leave its last answer here. */
  @androidx.compose.runtime.Composable
  private fun Known(known: MutableMap<Int, Boolean>) {
    for (index in 0..3) known[index] = rowSelected("r$index")
  }

  @Test
  fun `only the rows whose own text is selected say so, also with the same words, across rows and after a scroll`() = runComposeUiTest {
    lateinit var list: LazyListState
    val selected = java.util.TreeSet<Int>()
    val known = HashMap<Int, Boolean>()
    var composed = 0
    setContent {
      list = rememberLazyListState()
      KitSelectionContainer {
        Known(known)
        LazyColumn(Modifier.height(100.dp).testTag("list"), state = list) {
          items(30) { index ->
            composed++
            if (rowSelected("r$index")) selected += index else selected -= index
            Column { BasicText(rowText("r$index", "npm test"), Modifier.testTag("r$index")) }
          }
        }
      }
    }
    fun now(): List<Int> { waitForIdle(); return selected.toList() }
    assertEquals(emptyList<Int>(), now())
    onNodeWithTag("r1").performMouseInput { click(centerLeft) }
    assertEquals(emptyList<Int>(), now(), "a click selects nothing")
    val before = composed
    onNodeWithTag("r1").performMouseInput { moveTo(centerLeft); press(); moveTo(center); moveTo(centerRight); release() }
    assertEquals(listOf(1), now())
    assertEquals(before + 1, composed, "only the row whose answer changed recomposes")
    runBlocking { list.scrollToItem(20) }
    waitForIdle()
    assertEquals(listOf(1), known.filterValues { it }.keys.toList(), "a selected row that scrolled away is still selected")
    runBlocking { list.scrollToItem(0) }
    assertEquals(listOf(1), now())
    onNodeWithTag("list").performMouseInput { moveTo(Offset(5f, 5f)); press(); moveTo(Offset(20f, 40f)); release() }
    assertEquals(listOf(0, 1, 2), now())
    onNodeWithTag("r3").performMouseInput { click(centerLeft) }
    assertEquals(emptyList<Int>(), now(), "a click elsewhere takes the selection away")
  }

  @Test
  fun `no file outside the kit scrolls or turns with an animation of its own`() {
    val sources = checkNotNull(j3PluginFolder()).resolve("src/j3").toRealPath()
    val found = java.nio.file.Files.walk(sources).use { files ->
      files.filter { it.toString().endsWith(".kt") && !it.startsWith(sources.resolve("ui/kit")) }.toList()
    }.filter { file ->
      val code = stripCommentsAndStrings(java.nio.file.Files.readString(file))
      "animateScrollToItem" in code || "rememberInfiniteTransition" in code
    }
    assertEquals(emptyList<Any>(), found)
  }
}
