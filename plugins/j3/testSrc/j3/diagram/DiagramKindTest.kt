package j3.diagram

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class DiagramKindTest {
  @Test
  fun `flowchart and graph in any case are flowcharts, with what stands after the word`() {
    assertEquals(BlockKind.Drawn(DiagramKind.FLOWCHART, 1, "TD"), blockKind("flowchart TD\n  A --> B"))
    assertEquals(BlockKind.Drawn(DiagramKind.FLOWCHART, 1, ""), blockKind("graph"))
    assertEquals(BlockKind.Drawn(DiagramKind.FLOWCHART, 1, "LR"), blockKind("Flowchart LR"))
    assertEquals(BlockKind.Drawn(DiagramKind.FLOWCHART, 1, "LR; A --> B"), blockKind("graph LR; A --> B"))
    assertEquals(BlockKind.Drawn(DiagramKind.FLOWCHART, 1, "; A --> B"), blockKind("graph; A --> B"))
  }

  @Test
  fun `sequenceDiagram is a sequence diagram`() {
    assertEquals(BlockKind.Drawn(DiagramKind.SEQUENCE, 1, ""), blockKind("sequenceDiagram\n  A->>B: hi"))
  }

  @Test
  fun `empty lines, comments and directives before the kind are skipped`() {
    assertEquals(BlockKind.Drawn(DiagramKind.FLOWCHART, 5, "TD"), blockKind("\n\n%% note\n%%{init: {\"theme\":\"dark\"}}%%\nflowchart TD"))
    assertEquals(BlockKind.Drawn(DiagramKind.FLOWCHART, 4, "TD"), blockKind("\n  \n%%{init: {\"theme\":\"dark\"}}%%\nflowchart TD"))
    assertEquals(BlockKind.Drawn(DiagramKind.FLOWCHART, 5, ""), blockKind("%%{init: {\n  \"theme\": \"dark\"\n}\n}%%\ngraph"))
    assertEquals(BlockKind.Drawn(DiagramKind.FLOWCHART, 2, "TD"), blockKind("\r\nflowchart TD\r\n"))
    // A comment after the end of a directive.
    assertEquals(BlockKind.Drawn(DiagramKind.FLOWCHART, 2, "TD"), blockKind("%%{init: {}}%% %% comment\nflowchart TD"))
    assertEquals(BlockKind.Drawn(DiagramKind.FLOWCHART, 3, "TD"), blockKind("%%{init: {\n}}%% %% comment\nflowchart TD"))
  }

  @Test
  fun `front matter is skipped, and front matter with no end says so`() {
    assertEquals(BlockKind.Drawn(DiagramKind.SEQUENCE, 4, ""), blockKind("---\ntitle: x\n---\nsequenceDiagram"))
    assertEquals(BlockKind.NoEnd(1), blockKind("---\ntitle: x"))
    assertEquals(BlockKind.NoEnd(2), blockKind("\n---\ntitle: x\nflowchart TD"))
  }

  @Test
  fun `the other kinds give their plain names`() {
    val names = mapOf(
      "classDiagram" to "a class diagram", "classDiagram-v2" to "a class diagram",
      "stateDiagram" to "a state diagram", "stateDiagram-v2" to "a state diagram",
      "erDiagram" to "an ER diagram", "gantt" to "a Gantt chart", "pie" to "a pie chart", "journey" to "a user journey",
      "gitGraph" to "a Git graph", "mindmap" to "a mind map", "timeline" to "a timeline",
      "quadrantChart" to "a quadrant chart", "requirementDiagram" to "a requirement diagram",
      "C4Context" to "a C4 diagram", "C4Container" to "a C4 diagram", "C4Component" to "a C4 diagram",
      "C4Dynamic" to "a C4 diagram", "C4Deployment" to "a C4 diagram",
      "sankey" to "a Sankey diagram", "sankey-beta" to "a Sankey diagram",
      "xychart" to "an XY chart", "xychart-beta" to "an XY chart",
      "block" to "a block diagram", "block-beta" to "a block diagram",
      "packet" to "a packet diagram", "packet-beta" to "a packet diagram",
      "kanban" to "a kanban board", "architecture" to "an architecture diagram", "architecture-beta" to "an architecture diagram",
    )
    for ((word, name) in names) {
      assertEquals(BlockKind.Other(name), blockKind("$word\n  x"), word)
      assertEquals(BlockKind.Other(name), blockKind("$word title here"), word)
    }
    assertEquals(BlockKind.Other("a pie chart"), blockKind("pie;"))
  }

  @Test
  fun `a text with no kind is unknown, at its line or at line 1`() {
    assertEquals(BlockKind.Unknown(1), blockKind("hello"))
    assertEquals(BlockKind.Unknown(3), blockKind("\n%% x\nhello world"))
    assertEquals(BlockKind.Unknown(1), blockKind(""))
    assertEquals(BlockKind.Unknown(1), blockKind("%% a comment\n".repeat(1_000_000 / 13)))
    assertEquals(BlockKind.Unknown(1), blockKind("%%{init: no end"))
    assertEquals(BlockKind.Unknown(1), blockKind("flowcharts TD"))
  }

  @Test
  fun `the language of a fence is mermaid in any case, and nothing else`() {
    assertEquals(DiagramLanguage.MERMAID, diagramLanguage("Mermaid"))
    assertEquals(DiagramLanguage.MERMAID, diagramLanguage("MERMAID"))
    assertEquals(DiagramLanguage.MERMAID, diagramLanguage("mermaid"))
    assertNull(diagramLanguage("mermaids"))
    assertNull(diagramLanguage(""))
    assertNull(diagramLanguage("kotlin"))
  }

  @Test
  fun `the words of the card are the board's`() {
    assertEquals("j3 draws flowcharts and sequence diagrams. This is a class diagram.", notDrawnLine("a class diagram"))
    assertEquals("Diagram", DIAGRAM_HEAD)
    assertEquals("Flowchart", DiagramKind.FLOWCHART.title)
    assertEquals("Sequence diagram", DiagramKind.SEQUENCE.title)
  }
}
