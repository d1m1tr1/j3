package j3.review

import j3.threads.J3Thread
import j3.threads.ThreadState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class CommentThreadTest {
  private fun thread(id: String, project: String, worktree: String? = null, state: ThreadState = ThreadState.IDLE) =
    J3Thread(id, "T", project, "replay", null, state, null, 0, 0, worktreePath = worktree)

  private val a = thread("a", "/x/repo", "/w/repo/a")
  private val b = thread("b", "/x/repo", "/w/repo/b")
  private val main = thread("main", "/x/repo")

  @Test
  fun `a diff opened from a thread belongs to that thread whatever is selected`() {
    assertEquals("a", threadForComment(taggedThreadId = "a", filePath = "/w/repo/a/f.kt", threads = listOf(a, b), selectedThreadId = "b"))
  }

  @Test
  fun `a tag for a thread that no longer exists is not used`() {
    assertEquals("b", threadForComment("gone", "/w/repo/b/f.kt", listOf(a, b), "a"))
  }

  @Test
  fun `a file belongs to the one thread whose folder holds it`() {
    assertEquals("b", threadForComment(null, "/w/repo/b/src/f.kt", listOf(a, b, main), selectedThreadId = "a"))
  }

  @Test
  fun `when several threads share the folder the selected one wins if it is among them`() {
    val other = thread("other", "/x/repo")
    assertEquals("other", threadForComment(null, "/x/repo/f.kt", listOf(main, other, a), selectedThreadId = "other"))
  }

  @Test
  fun `when several threads share the folder and none of them is selected there is no answer`() {
    val other = thread("other", "/x/repo")
    assertNull(threadForComment(null, "/x/repo/f.kt", listOf(main, other, a), selectedThreadId = "a"))
  }

  @Test
  fun `a file in no thread's folder goes to the selected thread`() {
    assertEquals("a", threadForComment(null, "/elsewhere/f.kt", listOf(a, b), selectedThreadId = "a"))
    assertNull(threadForComment(null, "/elsewhere/f.kt", listOf(a, b), selectedThreadId = null))
  }

  @Test
  fun `settled threads and a selection that no longer exists are ignored`() {
    val settled = thread("s", "/x/repo", "/w/repo/s", ThreadState.SETTLED)
    assertEquals("a", threadForComment(null, "/w/repo/s/f.kt", listOf(a, settled), selectedThreadId = "a"))
    assertNull(threadForComment(null, "/elsewhere/f.kt", listOf(a), selectedThreadId = "deleted"))
  }

  @Test
  fun `a sibling folder with the same prefix is not inside`() {
    assertEquals("a", threadForComment(null, "/w/repo/ab/f.kt", listOf(a, b), selectedThreadId = "a"))
  }
}
