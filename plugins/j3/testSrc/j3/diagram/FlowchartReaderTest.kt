package j3.diagram

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test

class FlowchartReaderTest {
  private fun chart(text: String): Flowchart = when (val read = readFlowchart(text)) {
    is Read.Ok -> read.value
    is Read.Bad -> fail("mistakes: ${read.mistakes.map { it.text }}")
  }

  private fun mistakes(text: String): List<String> = when (val read = readFlowchart(text)) {
    is Read.Ok -> fail("no mistake in: $text")
    is Read.Bad -> read.mistakes.map { it.text }
  }

  private fun ids(text: String) = chart(text).nodes.map { it.id }

  private fun split(text: String) = statements(text, 1, "").map { it.line to it.text }

  // Task 4: the direction and the statements.

  @Test
  fun `the direction is the first word after the kind, and down when there is none`() {
    assertEquals(Direction.DOWN, chart("flowchart TB").direction)
    assertEquals(Direction.DOWN, chart("flowchart TD").direction)
    assertEquals(Direction.UP, chart("flowchart BT").direction)
    assertEquals(Direction.RIGHT, chart("flowchart LR").direction)
    assertEquals(Direction.LEFT, chart("graph RL").direction)
    assertEquals(Direction.DOWN, chart("graph").direction)
    assertEquals(Direction.DOWN, chart("graph;").direction)
    assertEquals(Direction.RIGHT, chart("graph LR;").direction)
  }

  @Test
  fun `a direction j3 does not know is a mistake of line 1`() {
    assertEquals(listOf("Line 1: j3 does not know the direction \"XY\"."), mistakes("flowchart XY"))
    assertEquals(listOf("Line 3: j3 does not know the direction \"XY\"."), mistakes("\n%% x\nflowchart XY\n  A"))
  }

  @Test
  fun `what stands after a semicolon on the first line is a statement`() {
    assertEquals(listOf("A", "B"), ids("graph LR; A; B"))
    assertEquals(listOf("A"), ids("graph;A"))
  }

  @Test
  fun `a statement ends at a line end or at a semicolon outside quotes and shapes`() {
    assertEquals(listOf(2 to "A", 2 to "B"), split("flowchart TD\nA; B"))
    assertEquals(listOf(2 to "A[\"x;y\"]"), split("flowchart TD\nA[\"x;y\"]"))
    assertEquals(listOf(2 to "A[x;y]", 3 to "B"), split("flowchart TD\nA[x;y]\n  B  "))
    assertEquals(listOf(2 to "A{x;y}", 2 to "C"), split("flowchart TD\nA{x;y}; C"))
    assertEquals(listOf(2 to "A", 4 to "B"), split("flowchart TD\nA;;\n%% B; C\nB"))
    assertEquals(listOf(1 to "A", 1 to "B", 2 to "C"), statements("graph LR\nC", 1, "; A; B").map { it.line to it.text })
    // An unclosed shape ends at the line end.
    assertEquals(listOf(2 to "A[x;", 3 to "B"), split("flowchart TD\nA[x;\nB"))
  }

  @Test
  fun `a comment line between statements changes nothing`() {
    assertEquals(listOf("A", "B"), ids("flowchart TD\n  A\n  %% A comment; with C\n  B"))
    assertEquals(listOf("A", "B"), ids("flowchart TD\r\n  A\r\n  B\r\n"))
  }

  @Test
  fun `the styling words and click are read and left out`() {
    val text = """
      flowchart TD
        direction LR
        classDef warm fill:#f96
        class A warm
        style A fill:#f9f
        linkStyle 0 stroke:#ff3
        click A href "https://example.com"
        click B callback
        A
    """.trimIndent()
    assertEquals(listOf("A"), ids(text))
    assertEquals(Direction.DOWN, chart(text).direction)
    assertEquals(listOf("classy"), ids("flowchart TD\n  classy"))
    assertEquals(listOf("styles", "clicked"), ids("flowchart TD\n  styles\n  clicked"))
  }

  @Test
  fun `a bare id is a box with its id as its text`() {
    val node = chart("flowchart TD\n  A").nodes.single()
    assertEquals(FlowNode("A", Shape.BOX, "A", null), node)
  }

  @Test
  fun `the stop signal is asked for each statement`() {
    var asked = 0
    readFlowchart("flowchart TD\n  A\n  B; C\n  %% x\n", Stop { asked++; false })
    assertEquals(3, asked)
  }
}
