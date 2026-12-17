package j3.diagram

import j3.ui.chat.cardLook
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LeftOutTest {
  private val chart = "flowchart TD\nA --> B"
  private val sequence = "sequenceDiagram\nA->>B: Hello"

  private fun drawn(code: String) = readDiagram(code, Measure { text, _ -> text.length * 7f }) as DiagramResult.Drawn

  private fun checkLeftOut(plain: String, changed: String) {
    val before = drawn(plain)
    val after = drawn(changed)
    assertFalse(before.leftOut)
    assertTrue(after.leftOut, changed)
    assertEquals(before.copy(leftOut = true), after, changed)
    assertEquals(cardLook(false, before), cardLook(false, after))
  }

  @Test
  fun frontMatterAndSettingsDoNotChangeEitherDrawing() {
    for (sample in listOf(chart, sequence)) {
      checkLeftOut(sample, "---\ntitle: Not used\n---\n$sample")
      checkLeftOut(sample, "%%{init}%%\n$sample")
      checkLeftOut(sample, "%%{init: {\n  \"theme\": \"dark\"\n}}%%\n$sample")
      checkLeftOut(sample, "$sample\n%%{init: {\"theme\": \"dark\"}}%%")
      checkLeftOut(sample, "$sample\n%%{\n  init: {\n  \"theme\": \"light\"\n  }\n}%%")
    }
  }

  @Test
  fun unfinishedDirectiveInAFlowchartReportsItsOpeningLine() {
    val text = "$chart\n%%{init:\nB --> C"
    val problem = Mistake(3, "the directive that begins with %%{ has no end.")
    assertEquals(Read.Bad(listOf(problem)), readFlowchart(text))
    assertEquals(DiagramResult.Mistaken("Flowchart", listOf(problem.text)), readDiagram(text, Measure { _, _ -> 1f }))
  }

  @Test
  fun unfinishedDirectiveInASequenceReportsItsOpeningLine() {
    val text = "$sequence\n%%{init}%%\n  %%{init:\nB-->>A: Hello"
    val problem = Mistake(4, "the directive that begins with %%{ has no end.")
    assertEquals(Read.Bad(listOf(problem)), readSequence(text))
    assertEquals(DiagramResult.Mistaken("Sequence diagram", listOf(problem.text)), readDiagram(text, Measure { _, _ -> 1f }))
  }

  @Test
  fun unfinishedDirectiveBeforeTheKindAlsoReportsItsOpeningLine() {
    val prefix = "%% a comment\n%%{init:\n"
    val problem = Mistake(2, "the directive that begins with %%{ has no end.")
    assertEquals(Read.Bad(listOf(problem)), readFlowchart(prefix + chart))
    assertEquals(Read.Bad(listOf(problem)), readSequence(prefix + sequence))
    assertEquals(DiagramResult.Mistaken(null, listOf(problem.text)), readDiagram(prefix + chart, Measure { _, _ -> 1f }))
  }

  @Test
  fun flowchartStylesAndClickActionsDoNotChangeTheDrawing() {
    for (statement in listOf(
      "classDef warm fill:#f96", "class A warm", "style A fill:#f9f", "linkStyle 0 stroke:#ff3",
      "click A href \"https://example.invalid\"", "click A callback",
    )) checkLeftOut(chart, "$chart; $statement")
    checkLeftOut(chart, "flowchart TD\nA:::warm --> B")
    checkLeftOut(chart, "flowchart TD\nA --> B:::warm")
  }

  @Test
  fun sequenceLinksAndPropertiesDoNotChangeTheDrawing() {
    for (statement in listOf(
      "links A: {\"More\": \"https://example.invalid\"}", "link A: More @ https://example.invalid", "properties A: {\"id\": 1}",
    )) checkLeftOut(sequence, "$sequence\n$statement")
  }

  @Test
  fun ordinaryWordsAndCommentsDoNotGiveTheFileWarning() {
    for (sample in listOf(
      "%% click A callback\n$chart\n%% classDef warm",
      "%%{init_example: false}%%\n$chart",
      "flowchart LR\nA[\"classDef; style A; click A; :::warm\"] -->|linkStyle; click| B",
      "flowchart LR\nA[\"%%{init}%%\"] --> B[---]",
      "flowchart TD\nsubgraph X\ndirection LR\nA --> B\nend",
      "sequenceDiagram\nparticipant A as links\nA->>B: style :::name click link\nNote over B: properties",
      "sequenceDiagram\nbox Two\nparticipant A\nend\ncreate participant B\nA->>B: Hello\ndestroy B",
    )) assertFalse(drawn(sample).leftOut, sample)
  }

  @Test
  fun fileNamesLimitsAndWords() {
    for (name in listOf("a.mmd", "A.MERMAID", "many.dots.MmD", "a.mermaid")) assertTrue(isMermaidFile(name), name)
    for (name in listOf("a.mmd.bak", "mmd", ".mmd", ".mermaid", "a.md", "a.mmd ", "")) assertFalse(isMermaidFile(name), name)
    assertFalse(fileTooLarge(65_536))
    assertTrue(fileTooLarge(65_537))
    assertEquals("This file is too large to draw.", FILE_TOO_LARGE)
    assertEquals("j3 left out the styling and links of this file.", FILE_LEFT_OUT)
  }
}
