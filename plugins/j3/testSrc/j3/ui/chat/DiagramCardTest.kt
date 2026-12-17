package j3.ui.chat

import j3.diagram.DiagramResult
import j3.diagram.Drawing
import j3.diagram.Measure
import j3.diagram.readDiagram
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DiagramCardTest {
  private val drawing = Drawing(520f, 330f, emptyList())
  private val flowchart = DiagramResult.Drawn("Flowchart", drawing, "Flowchart, 5 boxes, 5 arrows")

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
