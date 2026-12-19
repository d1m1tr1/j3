package j3.talk

import j3.threads.NOTES_HEADINGS
import j3.threads.NOTES_MAX_BYTES
import j3.threads.notesTemplate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class NotesSectionsTest {
  private val template = notesTemplate()

  @Test
  fun templateRoundTripsThroughOneEditAndClear() {
    assertEquals(NOTES_HEADINGS.associateWith { "" }, notesSections(template))
    for (name in NOTES_HEADINGS) {
      val body = "- First  \n- Second 🐾"
      val edited = checkNotNull(replaceNotesSection(template, name, "$body\n"))
      assertEquals(template.replace("## $name", "## $name\n$body"), edited)
      assertEquals(body, notesSections(edited)?.get(name))
      assertEquals(template, replaceNotesSection(edited, name, ""))
      assertEquals(edited, replaceNotesSection(edited, name, body))
    }
  }

  @Test
  fun preserveTheBomMixedSeparatorsAndMissingFinalNewline() {
    val before = "\uFEFFKeep this\r\n## Decisions\r\n- Pick A  \r\n\r\n## Rules given\n- Ask\n  ## Open  \r\n"
    val after = "\r\n\r\n## Done\n- Earlier"
    val text = before + "- Old" + after
    val edited = checkNotNull(replaceNotesSection(text, "Open", "- One\n- Two\r\n"))
    assertEquals(before + "- One\r\n- Two" + after, edited)
    assertEquals("- One\n- Two", notesSections(edited)?.get("Open"))
    assertEquals(edited.removeSuffix("Earlier") + "Later", replaceNotesSection(edited, "Done", "- Later"))
    assertEquals(template.trimEnd() + "\n- Last", replaceNotesSection(template.trimEnd(), "Done", "- Last"))
  }

  @Test
  fun headingsInsideFencedExamplesAreText() {
    val example = "  ````md\n## Done\n```\n## Open\n````\n~~~\n# Decisions\n~~~~"
    val text = checkNotNull(replaceNotesSection(template, "Rules given", example))
    assertEquals(example, notesSections(text)?.get("Rules given"))
    assertEquals("", notesSections(text)?.get("Done"))
    assertEquals(template, replaceNotesSection(text, "Rules given", ""))
  }

  @Test
  fun rejectAmbiguousLayoutsAndChangesToTheSectionStructure() {
    for (text in listOf(
      template.replace("## Done", ""), template + "## Open", template + "## Other", template.replace("## Open", "# Open"),
      template + "```", template + "\r", template + "\u0000", template + "\uD800",
    )) {
      assertNull(notesSections(text))
      assertNull(replaceNotesSection(text, "Decisions", "new"))
    }
    for (body in listOf(
      "## Done", "x\r\n   ## Open  ", "## Rules given ###", "# Other", "~~~\n## Done", "```\n```no",
      "\uFEFF## Done", "one\rtwo", "nul\u0000", "\uDFFF",
    )) {
      assertNull(replaceNotesSection(template, "Open", body))
    }
    assertNull(replaceNotesSection(template, "open", "new"))
    assertNull(replaceNotesSection(template, "Unknown", "new"))
  }

  @Test
  fun countUtf8BytesAfterJoiningTheFile() {
    val body = "a".repeat(NOTES_MAX_BYTES - template.length - 1)
    assertEquals(NOTES_MAX_BYTES, replaceNotesSection(template, "Open", body)?.length)
    assertNull(replaceNotesSection(template, "Open", body.dropLast(1) + "é"))
    assertNull(notesSections(template + body + "é"))
  }
}
