package j3.ui.details

import j3.ui.files.notesTabTitle
import j3.ui.files.notesThread
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class NotesShownTest {
  @Test
  fun `the row of the notes says what is in them, and has its mark once something is`() {
    val text = "## Decisions\n- a\n- b\n- c\n- d\n## Open\n- x\n- y\n"
    assertEquals(NotesRow("4 decisions · 2 open · changed in turn 6", kept = true), notesRow(text, 6, told = true))
    assertEquals(NotesRow("empty · the agent was told where they are", kept = false), notesRow(j3.threads.notesTemplate(), null, told = true))
    assertEquals(NotesRow("not read", kept = false), notesRow(null, null, told = true))
  }

  @Test
  fun `the notes are the first of the documents, and are counted with them`() {
    val notes = NotesRow("empty", kept = false)
    val document = DocumentRow("Plan", "docs/plans/p.md", 2, j3.threads.DocState.THERE)
    assertEquals(3, documentCount(DetailsFacts(title = "t", threadId = "t", notes = notes, documents = listOf(document, document.copy(path = "docs/q.md")))))
    assertEquals(listOf(Block(BlockId.DOCUMENTS, folded = false, summary = "1")), detailsBlocks(DetailsFacts(title = "t", threadId = "t", notes = notes), emptySet()))
    assertEquals(emptyList<Block>(), detailsBlocks(DetailsFacts(title = "t", threadId = "t"), emptySet()))
  }

  @Test
  fun `a file is the notes of a thread only where the notes of a thread are`() {
    val threads = "/home/me/.j3/threads"
    assertEquals("0c1d", notesThread("$threads/0c1d/notes.md", threads))
    assertEquals("0c1d", notesThread("$threads/0c1d/notes.md", "$threads/"))
    assertNull(notesThread("$threads/0c1d/transcript.jsonl", threads))
    assertNull(notesThread("$threads/0c1d/sub/notes.md", threads))
    assertNull(notesThread("$threads/notes.md", threads))
    assertNull(notesThread("/work/repo/notes.md", threads))
    assertNull(notesThread("${threads}x/0c1d/notes.md", threads))
    assertNull(notesThread("$threads/../notes.md", threads))
    assertEquals("Notes · Fix paste into the composer", notesTabTitle("Fix paste into the composer\nsecond line"))
    assertEquals("Notes · thread", notesTabTitle("  "))
  }
}
