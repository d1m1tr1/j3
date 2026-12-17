package j3.diagram

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DiagramsTest {
  private fun read(text: String) = readDiagram(text, Measure { word, _ -> word.length * 7f })

  @Test
  fun outcomes() {
    val drawn = read("flowchart TD\nA --> B; B --> C & D; C & D --> E") as DiagramResult.Drawn
    assertEquals("Flowchart, 5 boxes, 5 arrows", drawn.description)
    assertEquals("Flowchart", drawn.title)
    assertEquals(DiagramResult.NotDrawn(notDrawnLine("a class diagram")), read("classDiagram"))
    assertEquals(DiagramResult.Mistaken(null, listOf("Line 1: $UNKNOWN_KIND")), read("hello"))
    assertEquals(DiagramResult.Mistaken(null, listOf("Line 1: $NO_FRONT_END")), read("---\ntitle: Test"))
    assertEquals(DiagramResult.Mistaken(null, listOf(OVER_SIZE)), read("x".repeat(65537)))
    assertEquals(DiagramResult.Mistaken("Flowchart", listOf("Line 2: the shape that begins with { has no end.")),
                 read("flowchart TD\nA --> B{Has pictures?"))
    assertEquals(DiagramResult.TooLarge("Flowchart"), readDiagram("graph TD\nA", Measure { _, _ -> 1f }, Stop { true }))
  }
}
