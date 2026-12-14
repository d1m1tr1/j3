package j3.ui.right

import j3.changes.ChangeKind
import j3.changes.FileChange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Changes filtered to the documents of a turn. */
class TurnFilterTest {
  private fun turnOf(paths: Set<String>) = ChangesFilter.Turn("t1", 1, paths)
  private fun change(path: String) = FileChange(path, ChangeKind.MODIFIED, 1, 0, binary = false, committed = false)

  @Test
  fun `the changes are those whose path is among the paths, in the order they had`() {
    val all = listOf(change("src/a.kt"), change("docs/specs/a.md"), change("docs/plans/b.md"), change("README.md"))
    assertEquals(listOf(change("docs/specs/a.md"), change("docs/plans/b.md")), filterChanges(all, turnOf(setOf("docs/plans/b.md", "docs/specs/a.md", "docs/gone.md"))))
    assertEquals(emptyList<FileChange>(), filterChanges(all, turnOf(emptySet())))
    assertEquals(emptyList<FileChange>(), filterChanges(emptyList(), turnOf(setOf("a.md"))))
    // Only the very path: a file of the same name elsewhere is another file.
    assertEquals(emptyList<FileChange>(), filterChanges(all, turnOf(setOf("a.md", "specs/a.md", "docs/specs"))))
  }

  @Test
  fun `the documents in another repository of the folder are found by their path from the top of the thread's folder`() {
    fun repo(root: String, vararg files: String) = j3.changes.RepoChanges(
      j3.repos.Repo(root, "/w", root.substringAfterLast('/'), j3.repos.RepoKind.entries.first()), "main", j3.changes.ThreadChanges(files.map { change(it) }, null),
      pointers = listOf(j3.changes.PointerMove("lib", "a", "b")),
    )
    val all = listOf(repo("/w/web", "docs/a.md", "src/x.kt"), repo("/w/api", "README.md"), repo("/w/libs/proto", "docs/a.md"))
    val kept = filterRepoChanges(all, "/w", turnOf(setOf("web/docs/a.md", "libs/proto/docs/a.md", "docs/a.md")))
    assertEquals(listOf("/w/web" to listOf("docs/a.md"), "/w/libs/proto" to listOf("docs/a.md")), kept.map { it.repo.root to it.changes!!.files.map { file -> file.path } })
    // A moved pointer is no document.
    assertEquals(true, kept.all { it.pointers.isEmpty() })
    // A repository that was not read, or that is not below the folder, has none of the documents.
    assertEquals(emptyList<j3.changes.RepoChanges>(), filterRepoChanges(listOf(repo("/elsewhere/web", "docs/a.md"), all[0].copy(changes = null)), "/w", turnOf(setOf("web/docs/a.md"))))
    // While the filter is on there is no Commit: it would act on files that are not listed.
    assertEquals(true to false, commitShown(null) to commitShown(ChangesFilter.Turn("t1", 1, setOf("a.md"))))
  }

  @Test
  fun `the chip names the turn and counts its documents, and the filter is of one thread only`() {
    val filter = ChangesFilter.Turn("t1", 4, (1..12).mapTo(LinkedHashSet()) { "docs/$it.md" })
    assertEquals("Documents of turn 4 · 12", filterChip(filter))
    assertEquals("Show all changes", FILTER_OFF)
    assertEquals(filter, filterFor(filter, "t1"))
    // Another thread in front, or none: the filter is dropped.
    assertNull(filterFor(filter, "t2"))
    assertNull(filterFor(filter, null))
    assertNull(filterFor(null, "t1"))
    // What is said when no change of the filter is listed.
    assertEquals("None of the 12 documents of turn 4 is among these changes.", filterEmpty(filter))
    assertEquals("The document of turn 2 is not among these changes.", filterEmpty(ChangesFilter.Turn("t1", 2, setOf("a.md"))))
  }

  @Test
  fun `a scope picked from the files row drops the filter`() {
    assertEquals(null, filterAfterScopePicked(ChangesFilter.Turn("t", 1, setOf("docs/a.md"))))
  }
}
