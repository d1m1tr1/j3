package j3.diagram

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class DrawingTest {
  @Test
  fun `a path of two points is a move and a line`() {
    assertEquals(listOf(PathStep.Move(0f, 0f), PathStep.To(10f, 0f)), roundedPath(listOf(0f, 0f, 10f, 0f), 6f))
  }

  @Test
  fun `a right angle stops the corner before its point and curves to the corner after it`() {
    assertEquals(
      listOf(PathStep.Move(0f, 0f), PathStep.To(14f, 0f), PathStep.Curve(20f, 0f, 20f, 6f), PathStep.To(20f, 20f)),
      roundedPath(listOf(0f, 0f, 20f, 0f, 20f, 20f), 6f),
    )
  }

  @Test
  fun `the corner is at most half of the shorter segment`() {
    assertEquals(
      listOf(PathStep.Move(0f, 0f), PathStep.To(2f, 0f), PathStep.Curve(4f, 0f, 4f, 2f), PathStep.To(4f, 4f)),
      roundedPath(listOf(0f, 0f, 4f, 0f, 4f, 4f), 6f),
    )
  }

  @Test
  fun `a point given twice makes no curve, and an empty path is empty`() {
    assertEquals(listOf(PathStep.Move(0f, 0f), PathStep.To(10f, 0f)), roundedPath(listOf(0f, 0f, 10f, 0f, 10f, 0f), 6f))
    assertEquals(
      listOf(PathStep.Move(0f, 0f), PathStep.To(14f, 0f), PathStep.Curve(20f, 0f, 20f, 6f), PathStep.To(20f, 20f)),
      roundedPath(listOf(0f, 0f, 20f, 0f, 20f, 0f, 20f, 20f), 6f),
    )
    assertEquals(emptyList<PathStep>(), roundedPath(emptyList(), 6f))
    assertEquals(listOf(PathStep.Move(3f, 4f)), roundedPath(listOf(3f, 4f), 6f))
    assertEquals(listOf(PathStep.Move(3f, 4f)), roundedPath(listOf(3f, 4f, 3f, 4f), 6f))
  }

  @Test
  fun `the heads have their shapes at the tip`() {
    assertEquals(listOf(10f, 0f, 3f, -3.5f, 3f, 3.5f), headShape(Head.ARROW, 10f, 0f, 0f, 0f))
    assertEquals(listOf(3f, -3.5f, 10f, 0f, 3f, 3.5f), headShape(Head.OPEN, 10f, 0f, 0f, 0f))
    assertEquals(listOf(3f, -3.5f, 10f, 3.5f, 3f, 3.5f, 10f, -3.5f), headShape(Head.CROSS, 10f, 0f, 0f, 0f))
    assertEquals(listOf(6.5f, 0f, 3.5f), headShape(Head.CIRCLE, 10f, 0f, 0f, 0f))
    assertEquals(emptyList<Float>(), headShape(Head.NONE, 10f, 0f, 0f, 0f))
    // Pointing down: the tip is at the bottom.
    assertEquals(listOf(0f, 10f, 3.5f, 3f, -3.5f, 3f), headShape(Head.ARROW, 0f, 10f, 0f, 0f))
  }

  @Test
  fun `a tip that equals its start has no head`() {
    for (head in Head.entries) assertEquals(emptyList<Float>(), headShape(head, 5f, 5f, 5f, 5f), head.name)
  }

  @Test
  fun `the line heights are the kit's body and secondary styles`() {
    assertEquals(18f, lineHeight(BODY_SIZE))
    assertEquals(16f, lineHeight(SECONDARY_SIZE))
  }

  @Test
  fun `the description counts in words a screen reader says`() {
    assertEquals("Flowchart, 6 boxes, 7 arrows", described(DiagramKind.FLOWCHART, 6, 7))
    assertEquals("Flowchart, 1 box, 1 arrow", described(DiagramKind.FLOWCHART, 1, 1))
    assertEquals("Sequence diagram, 3 participants, 6 messages", described(DiagramKind.SEQUENCE, 3, 6))
    assertEquals("Sequence diagram, 1 participant, 0 messages", described(DiagramKind.SEQUENCE, 1, 0))
  }

  @Test
  fun `two drawings with equal items are equal`() {
    fun drawing(text: String) = Drawing(100f, 50f, listOf(
      DrawItem.Box(1f, 2f, 30f, 20f, 8f, Tone.NODE, Tone.NODE_LINE),
      DrawItem.Line(listOf(0f, 0f, 10f, 10f), 6f, Tone.EDGE, 1.3f, 0f, 0f, Head.ARROW, Head.NONE),
      DrawItem.Words(text, 5f, 5f, BODY_SIZE, Tone.TEXT, Anchor.MIDDLE),
      DrawItem.Diamond(5f, 5f, 10f, 10f, Tone.NODE, Tone.NODE_LINE),
      DrawItem.Circle(5f, 5f, 3f, Tone.NODE, Tone.NODE_LINE),
      DrawItem.Figure(5f, 5f, Tone.TEXT),
    ))
    assertEquals(drawing("a"), drawing("a"))
    assertEquals(drawing("a").hashCode(), drawing("a").hashCode())
    assertNotEquals(drawing("a"), drawing("b"))
  }
}
