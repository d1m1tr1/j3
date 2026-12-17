package j3.ui.chat

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import j3.diagram.DiagramLanguage
import j3.diagram.DiagramResult
import j3.diagram.Drawing
import j3.diagram.OVER_SIZE
import j3.diagram.TEXT_MAX
import j3.diagram.TOO_LARGE
import j3.diagram.Measure
import j3.diagram.PathStep
import j3.diagram.readDiagram
import j3.ui.kit.awaitSwingTimers
import org.jetbrains.jewel.foundation.theme.OverrideDarkMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

class DiagramCardTest {
  companion object {
    /** Start Skia's process-wide cleaner before the first path test checks for leaked threads. */
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      androidx.compose.ui.graphics.ImageBitmap(1, 1)
    }
  }

  private val drawing = Drawing(520f, 330f, emptyList())
  private val flowchart = DiagramResult.Drawn("Flowchart", drawing, "Flowchart, 5 boxes, 5 arrows")

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun onlyAClosedFenceStartsAJobAndSourceKeepsFocus() {
    val key = DiagramKey(DiagramLanguage.MERMAID, "graph LR\nBefore --> After", "Dialog")
    val arriving = mutableStateOf(true)
    var jobs = 0
    var copied = ""
    try {
      runComposeUiTest {
        setContent {
          OverrideDarkMode(false) {
            val block = MarkdownPart.Code("mermaid", key.code, arriving.value)
            DiagramCard(block, key, read = {
              jobs++
              flowchart
            }, copyButton = { text ->
              HeadWord("Copy", null) { copied = text() }
            })
          }
        }
        onNodeWithText(key.code).assertExists()
        onNodeWithText("Source").assertDoesNotExist()
        assertEquals(0, jobs)
        runOnIdle { arriving.value = false }
        onNodeWithContentDescription(flowchart.description).assertExists()
        onNodeWithText("Copy").performClick()
        assertEquals(key.code, copied)
        onNodeWithText("Source").requestFocus()
        onNodeWithText("Source").performKeyInput { pressKey(Key.Spacebar) }
        onNodeWithText("Source").assertIsFocused()
        onNodeWithText(key.code).assertExists()
        onNodeWithText("Source").performClick()
        onNodeWithContentDescription(flowchart.description).assertExists()
        assertEquals(1, jobs)
      }
    }
    finally {
      SourceChoices.set(key.code, false)
      awaitSwingTimers()
    }
  }

  @OptIn(ExperimentalTestApi::class)
  @Test
  fun aLargeSourceOrCanvasStillHasTheSourceAndCopy() {
    val original = "graph TD\nTall"
    val code = mutableStateOf(original)
    var copied = ""
    try {
      runComposeUiTest {
        setContent {
          OverrideDarkMode(false) {
            val block = MarkdownPart.Code("mermaid", code.value)
            val key = DiagramKey(DiagramLanguage.MERMAID, block.code, "Dialog")
            DiagramCard(block, key, read = {
              assertEquals(original, it.code)
              flowchart.copy(drawing = drawing.copy(height = 100_000f))
            }, copyButton = { text ->
              HeadWord("Copy", null) { copied = text() }
            })
          }
        }
        onNodeWithText(TOO_LARGE).assertExists()
        onNodeWithText(original).assertExists()
        onNodeWithText("Source").assertDoesNotExist()
        runOnIdle { code.value = "a".repeat(TEXT_MAX + 1) }
        onNodeWithText(OVER_SIZE).assertExists()
        onNodeWithText("Copy").performClick()
        assertEquals(code.value, copied)
      }
    }
    finally {
      awaitSwingTimers()
    }
  }

  @Test
  fun pathScalesEachPointAndTheControlPoint() {
    val steps = listOf(PathStep.Move(1f, 2f), PathStep.To(8f, 4f), PathStep.Curve(9f, 12f, 7f, 10f))
    assertEquals(Rect(2f, 4f, 18f, 24f), composeSteps(steps, 2f).getBounds())
  }

  @Test
  fun canvasLimitsApplyToBothDimensionsInPixels() {
    assertTrue(diagramFitsCanvas(drawing.copy(width = 16_000f, height = 16_000f), 2f))
    assertFalse(diagramFitsCanvas(drawing.copy(width = 16_500f), 2f))
    assertFalse(diagramFitsCanvas(drawing.copy(height = 16_500f), 2f))
    assertFalse(diagramFitsCanvas(drawing.copy(height = Float.NaN), 1f))
    assertFalse(diagramFitsCanvas(drawing.copy(width = 0f), 1f))
    for (unit in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.MAX_VALUE)) {
      assertFalse(diagramFitsCanvas(drawing, unit))
    }
  }

  @Test
  fun waitsForAClosedFenceEvenWhenTheDrawingIsCached() {
    val waiting = CardLook("Diagram", null, null, false, emptyList(), false)
    assertEquals(waiting, cardLook(arriving = true, result = flowchart))
    assertEquals(waiting, cardLook(arriving = true, result = null))
    assertEquals(waiting, cardLook(arriving = false, result = null))
  }

  @Test
  fun drawn() {
    val sequence = DiagramResult.Drawn("Sequence diagram", drawing, "Sequence diagram, 3 participants, 6 messages")
    for (result in listOf(flowchart, sequence)) {
      assertEquals(CardLook(result.title, drawing, result.description, true, emptyList(), false), cardLook(false, result))
    }
    assertEquals("Source", SOURCE)
    assertEquals("Open", OPEN)
  }

  @Test
  fun keepsTheSourceAndExplainsWhy() {
    val measure = Measure { _, _ -> 7f }
    val other = readDiagram("classDiagram", measure)
    val words = "j3 draws flowcharts and sequence diagrams. This is a class diagram."
    assertEquals(CardLook("Diagram", null, null, false, listOf(words), false), cardLook(false, other))

    val mistaken = readDiagram("flowchart TD\nA --> B{Has pictures?", measure)
    val error = "Line 2: the shape that begins with { has no end."
    assertEquals(CardLook("Flowchart", null, null, false, listOf(error), true), cardLook(false, mistaken))
    val errors = listOf("First", "Second")
    assertEquals(CardLook("Diagram", null, null, false, errors, true), cardLook(false, DiagramResult.Mistaken(null, errors)))

    val tooLarge = DiagramResult.TooLarge("Sequence diagram")
    val size = "This diagram is too large for j3 to lay out."
    assertEquals(CardLook("Sequence diagram", null, null, false, listOf(size), false), cardLook(false, tooLarge))
  }

  @Test
  fun remembersTheLast256SourceChoicesInOrderOfUse() {
    val choices = SourceShown()
    assertFalse(choices.shown("first"))
    choices.set("first", true)
    repeat(255) { choices.set("$it", true) }
    assertTrue(choices.shown("first"))
    choices.set("new", true)
    assertFalse(choices.shown("0"))
    assertTrue(choices.shown("first"))
    choices.set("first", false)
    assertFalse(choices.shown("first"))
    repeat(256) { choices.set("new$it", true) }
    assertFalse(choices.shown("new"))
  }

  @Test
  fun scalesDownToHalfThenScrolls() {
    assertEquals(1f, fitScale(520f, 600f))
    assertEquals(0.75f, fitScale(520f, 390f))
    assertEquals(0.5f, fitScale(520f, 200f))
    assertTrue(scrolls(520f, 200f))
    assertFalse(scrolls(520f, 260f))
    assertFalse(scrolls(520f, 390f))
    assertEquals(1f, fitScale(0f, 200f))
    assertEquals(1f, fitScale(520f, 0f))
    assertFalse(scrolls(0f, 200f))
    assertFalse(scrolls(520f, 0f))
  }
}
