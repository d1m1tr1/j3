package j3.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import j3.ui.kit.KitMode
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.kitValues
import j3.ui.kit.testTheme
import org.jetbrains.jewel.foundation.layout.BasicTableLayout
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/** The widths of the columns of a table in a message that has less room than its words on one line take. */
@OptIn(ExperimentalTestApi::class)
class MarkdownTableUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() = awaitSwingTimers()

  /** [table] in [width], its cells as the renderer of Markdown tables makes them: styled words (their layout is the one on the screen) in room of their own. */
  private fun ComposeUiTest.show(table: List<List<String>>, width: Int) {
    val kit = kitValues(KitMode.Dark)
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        Box(Modifier.width(width.dp)) {
          BasicTableLayout(table.size, table.first().size, Color.Gray, rows = table.map { row ->
            row.map { words -> @Composable { Box(Modifier.padding(horizontal = 13.dp, vertical = 6.dp)) { BasicText(AnnotatedString(words)) } } }
          })
        }
      }
    }
    waitForIdle()
  }

  private fun ComposeUiTest.texts(): List<Pair<SemanticsNode, TextLayoutResult>> =
    onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes().map { node ->
      val found = mutableListOf<TextLayoutResult>()
      node.config.getOrNull(SemanticsActions.GetTextLayoutResult)!!.action!!(found)
      node to found.single()
    }

  /** The words that a line's end cuts in two. */
  private fun cutWords(layout: TextLayoutResult): List<String> {
    val text = layout.layoutInput.text.text
    return (0 until layout.lineCount - 1).mapNotNull { line ->
      val end = layout.getLineEnd(line)
      if (end in 1 until text.length && text[end - 1].isLetterOrDigit() && text[end].isLetterOrDigit()) text else null
    }
  }

  @Test
  fun `a short column keeps its words whole beside long ones`() = runComposeUiTest {
    show(listOf(
      listOf("What makes it good", "Claude", "Codex", "Antigravity", "Other agents", "Plan"),
      listOf("Reads your messages while working", "yes", "yes", "can, but j3 doesn't use it", "depends on the agent", "use it where it exists; otherwise deliver all waiting messages together"),
      listOf("Doesn't sit waiting for long tests", "yes", "often waits", "often waits", "not known", "j3 runs the command and wakes the agent"),
      listOf("Shows its work in Details", "yes", "mostly", "very little", "very little", "same panel for all"),
    ), 680)
    val texts = texts()
    assertEquals(24, texts.size)
    assertEquals(emptyList<String>(), texts.flatMap { cutWords(it.second) })
  }

  @Test
  fun `a word longer than the room is cut, the table stays in its place, and short columns stay whole`() = runComposeUiTest {
    val path = "plugins/j3/src/j3/ui/chat/" + "AVeryLongNameOfAFile".repeat(8)
    show(listOf(listOf("File", "State"), listOf(path, "changed")), 360)
    val texts = texts()
    for ((node, layout) in texts) {
      assertTrue(node.boundsInRoot.right <= with(density) { 360.dp.toPx() }, node.boundsInRoot.toString())
      if (layout.layoutInput.text.text != path) assertEquals(1, layout.lineCount, layout.layoutInput.text.text)
    }
  }

  @Test
  fun `a table with room for all is as wide as its words`() = runComposeUiTest {
    show(listOf(listOf("A", "B"), listOf("one word", "two words")), 680)
    assertEquals(listOf(1, 1, 1, 1), texts().map { it.second.lineCount })
    val right = texts().maxOf { it.first.boundsInRoot.right }
    assertTrue(right < with(density) { 340.dp.toPx() }, "$right")
  }
}
