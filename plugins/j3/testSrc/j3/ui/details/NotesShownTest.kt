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
    assertEquals(NotesRow("4 decisions · 2 open", "4 decisions · 2 open · changed in turn 6 · kept by the agent", kept = true, openItems = listOf("x", "y"), decisionItems = listOf("a", "b", "c")), notesRow(text, 6, told = true))
    assertEquals(NotesRow("empty · the agent was told where they are", "empty · the agent was told where they are", kept = false), notesRow(j3.threads.notesTemplate(), null, told = true))
    assertEquals(NotesRow("not read", "not read", kept = false), notesRow(null, null, told = true))
  }

  @Test
  fun `P6 - the notes row has the counts as its fact and the rest in its tooltip`() {
    val text = "## Decisions\n- a\n## Open\n" + (1..30).joinToString("") { "- o$it\n" }
    assertEquals(NotesRow("1 decision · 30 open", "1 decision · 30 open · changed in turn 7 · kept by the agent", kept = true, openItems = listOf("o1", "o2", "o3"), decisionItems = listOf("a")), notesRow(text, 7, told = true))
    // Without a turn there is nothing more to say than the counts.
    assertEquals(NotesRow("1 decision · 30 open", "1 decision · 30 open · kept by the agent", kept = true, openItems = listOf("o1", "o2", "o3"), decisionItems = listOf("a")), notesRow(text, null, told = true))
    // Empty or unread notes keep the whole line of today as the fact, and have no mark.
    assertEquals(NotesRow("empty", "empty", kept = false), notesRow(j3.threads.notesTemplate(), null, told = false))
    assertEquals(NotesRow("not read", "not read", kept = false), notesRow(null, 3, told = true))
  }

  @Test
  fun `P6 - five documents are listed, then how many more`() {
    val rows = (1..9).map { DocumentRow("D$it", "docs/$it.md", 1, j3.threads.DocState.THERE) }
    assertEquals(5 to 4, shownDocuments(rows, expanded = false).let { it.first.size to it.second })
    assertEquals(listOf("D1", "D2", "D3", "D4", "D5"), shownDocuments(rows, expanded = false).first.map { it.title })
    assertEquals(5 to 0, shownDocuments(rows.take(5), expanded = false).let { it.first.size to it.second })
    assertEquals(9 to 0, shownDocuments(rows, expanded = true).let { it.first.size to it.second })
    assertEquals(0 to 0, shownDocuments(emptyList(), expanded = false).let { it.first.size to it.second })
  }

  @Test
  fun `final review 1 - a removed document and one not checked say so as the fact, in place of the turn`() {
    val rows = listOf(j3.threads.DocState.THERE, j3.threads.DocState.REMOVED, j3.threads.DocState.UNKNOWN).map { DocumentRow("Plan", "docs/plan.md", 7, it) }
    assertEquals(listOf("turn 7", "removed", "not checked"), rows.map { documentFact(it) })
    assertEquals(listOf("docs/plan.md", "docs/plan.md · removed", "docs/plan.md · not checked"), rows.map { documentTip(it) })
  }

  @Test
  fun `thread notes have their own section even when there are no files`() {
    val notes = NotesRow("empty", "empty", kept = false)
    val document = DocumentRow("Plan", "docs/plans/p.md", 2, j3.threads.DocState.THERE)
    assertEquals(2, threadFileCount(DetailsFacts(title = "t", threadId = "t", notes = notes, documents = listOf(document, document.copy(path = "docs/q.md")))))
    assertEquals(listOf(Block(BlockId.NOTES, folded = false, summary = "empty")), detailsBlocks(DetailsFacts(title = "t", threadId = "t", notes = notes), emptySet()))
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

  @Test
  fun thePreviewCountsListItemsAndShortensThreadIds() {
    val id = "018a1234-abcd-4040-80ab-123456789abc"
    val text = "## Decisions\nKeep the project.\n## Open\n- Check thread $id"
    val row = notesRow(text, null, true)
    assertEquals("1 open", row.fact)
    assertEquals("1 open · Counts include list items under Decisions and Open.", row.tip)
    assertEquals(listOf("Check thread 018a1234…"), row.openItems)
    assertEquals("No listed items", notesRow("## Decisions\nKeep the project.", null, true).fact)
    assertEquals("Notes · From 018a1234…", notesTabTitle("From $id"))
    assertEquals(id, notesThread("/threads/$id/notes.md", "/threads"))
  }
}
