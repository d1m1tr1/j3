package j3.ui.right

import j3.changes.ChangeKind
import j3.changes.FileChange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Changes filtered to the documents of a turn. */
class TurnFilterTest {
  private fun change(path: String) = FileChange(path, ChangeKind.MODIFIED, 1, 0, binary = false, committed = false)

  @Test
  fun `the changes are those whose path is among the paths, in the order they had`() {
    val all = listOf(change("src/a.kt"), change("docs/specs/a.md"), change("docs/plans/b.md"), change("README.md"))
    assertEquals(listOf(change("docs/specs/a.md"), change("docs/plans/b.md")), filterChanges(all, setOf("docs/plans/b.md", "docs/specs/a.md", "docs/gone.md")))
    assertEquals(emptyList<FileChange>(), filterChanges(all, emptySet()))
    assertEquals(emptyList<FileChange>(), filterChanges(emptyList(), setOf("a.md")))
    // Only the very path: a file of the same name elsewhere is another file.
    assertEquals(emptyList<FileChange>(), filterChanges(all, setOf("a.md", "specs/a.md", "docs/specs")))
  }

  @Test
  fun `the chip names the turn and counts its documents, and the filter is of one thread only`() {
    val filter = TurnFilter("t1", 4, (1..12).mapTo(LinkedHashSet()) { "docs/$it.md" })
    assertEquals("Documents of turn 4 · 12", filterChip(filter))
    assertEquals("Show all changes", FILTER_OFF)
    assertEquals(filter, filterFor(filter, "t1"))
    // Another thread in front, or none: the filter is dropped.
    assertNull(filterFor(filter, "t2"))
    assertNull(filterFor(filter, null))
    assertNull(filterFor(null, "t1"))
    // What is said when no change of the filter is listed.
    assertEquals("None of the 12 documents of turn 4 is among these changes.", filterEmpty(filter))
    assertEquals("The document of turn 2 is not among these changes.", filterEmpty(TurnFilter("t1", 2, setOf("a.md"))))
  }
}
