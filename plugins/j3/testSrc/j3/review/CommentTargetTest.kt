package j3.review

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class CommentTargetTest {
  private val text = "zero\none\ntwo\nthree\nfour"

  /** Lines and columns as an editor reports them: counted from 0. */
  private fun target(file: String?, tag: String? = null, start: Int, end: Int, endColumn: Int = 1, selection: Boolean = true) =
    commentTarget(file, tag, "/repo", start, end, endColumn, selection, text)

  @Test
  fun `a selection inside the thread's folder gives a relative path and whole lines`() {
    assertEquals(CommentTarget("src/a.kt", 2, 3, "one\ntwo"), target("/repo/src/a.kt", start = 1, end = 2, endColumn = 2))
  }

  @Test
  fun `lines are one based`() {
    assertEquals(CommentTarget("a.kt", 1, 1, "zero"), target("/repo/a.kt", start = 0, end = 0))
  }

  @Test
  fun `no selection comments the caret line`() {
    assertEquals(CommentTarget("a.kt", 4, 4, "three"), target("/repo/a.kt", start = 3, end = 3, endColumn = 0, selection = false))
  }

  @Test
  fun `a selection ending at the start of a line stops at the line before`() {
    assertEquals(CommentTarget("a.kt", 2, 3, "one\ntwo"), target("/repo/a.kt", start = 1, end = 3, endColumn = 0))
  }

  @Test
  fun `a selection of nothing at the start of a line is that line`() {
    assertEquals(CommentTarget("a.kt", 3, 3, "two"), target("/repo/a.kt", start = 2, end = 2, endColumn = 0))
  }

  @Test
  fun `a file outside the folder keeps its absolute path`() {
    assertEquals("/elsewhere/a.kt", target("/elsewhere/a.kt", start = 0, end = 0)!!.path)
    assertEquals("/repo-other/a.kt", target("/repo-other/a.kt", start = 0, end = 0)!!.path)
  }

  @Test
  fun `a diff side without a file uses its tag`() {
    assertEquals("src/a.kt", target(null, tag = "/repo/src/a.kt", start = 0, end = 0)!!.path)
  }

  @Test
  fun `a real file wins over a tag`() {
    assertEquals("b.kt", target("/repo/b.kt", tag = "/repo/a.kt", start = 0, end = 0)!!.path)
  }

  @Test
  fun `neither a file nor a tag gives nothing`() {
    assertNull(target(null, start = 0, end = 0))
  }

  @Test
  fun `lines past the end of the text are clamped`() {
    assertEquals(CommentTarget("a.kt", 5, 5, "four"), target("/repo/a.kt", start = 4, end = 9))
    assertNull(commentTarget("/repo/a.kt", null, "/repo", 0, 0, 0, false, ""))
  }
}
