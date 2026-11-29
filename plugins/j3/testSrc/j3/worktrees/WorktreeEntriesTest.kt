package j3.worktrees

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class WorktreeEntriesTest {
  @Test
  fun `the list is read by its NUL records, so a line break in a path is part of the path`() {
    val listed = "worktree /r\u0000HEAD abc\u0000branch refs/heads/main\u0000\u0000" +
                 "worktree /w/a\nbranch refs/heads/x\u0000HEAD def\u0000branch refs/heads/j3/a\u0000\u0000" +
                 "worktree /w/b\u0000HEAD def\u0000detached\u0000prunable gitdir file points to non-existent location\u0000\u0000" +
                 "worktree /w/c\u0000bare\u0000\u0000"
    assertEquals(
      listOf(
        WorktreeEntry("/r", "main", false),
        WorktreeEntry("/w/a\nbranch refs/heads/x", "j3/a", false),
        WorktreeEntry("/w/b", null, true),
        WorktreeEntry("/w/c", null, false),
      ),
      worktreeEntries(listed),
    )
  }

  @Test
  fun `nothing listed, and a record without a path, give no entry`() {
    assertEquals(emptyList<WorktreeEntry>(), worktreeEntries(""))
    assertEquals(listOf(WorktreeEntry("/w", null, false)), worktreeEntries("HEAD abc\u0000\u0000worktree /w\u0000"))
  }

  @Test
  fun `a path that is not text is no path j3 can name, and is never taken for another one`() {
    val listed = "worktree /w/".toByteArray() + byteArrayOf(0xFF.toByte()) + "\u0000HEAD abc\u0000branch refs/heads/j3/a\u0000\u0000worktree /w/b\u0000detached\u0000\u0000".toByteArray()
    assertEquals(listOf(WorktreeEntry(null, "j3/a", false), WorktreeEntry("/w/b", null, true)), worktreeEntries(listed))
  }
}
