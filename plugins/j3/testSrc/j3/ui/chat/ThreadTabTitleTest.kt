package j3.ui.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ThreadTabTitleTest {
  @Test
  fun `a title of up to 40 characters is shown whole, and a blank one as Thread`() {
    assertEquals("Fix the login", threadTabTitle("Fix the login"))
    val forty = "a".repeat(40)
    assertEquals(forty, threadTabTitle(forty))
    assertEquals("Thread", threadTabTitle("  "))
  }

  @Test
  fun `a longer title is cut to 40 characters with an ellipsis at the end`() {
    val long = "Look into why the split halves of the editor come out uneven and why the divider cannot be dragged"
    val shown = threadTabTitle(long)
    assertEquals(TAB_TITLE_MOST, shown.length)
    assertEquals(long.take(39) + "…", shown)
    // A space before the cut is not kept.
    assertEquals("a".repeat(38) + "…", threadTabTitle("a".repeat(38) + " " + "b".repeat(10)))
  }

  @Test
  fun `the cut never splits a character in two`() {
    val faces = "😀".repeat(50)
    val shown = threadTabTitle(faces)
    assertEquals(TAB_TITLE_MOST, shown.codePointCount(0, shown.length))
    assertEquals("😀".repeat(39) + "…", shown)
  }

  @Test
  fun `the tabs of notes and diffs are cut the same way`() {
    assertEquals("Notes · short", cutTabTitle("Notes · short"))
    val diff = "Branch diff · " + "a".repeat(60) + ".kt"
    assertEquals(diff.take(39) + "…", cutTabTitle(diff))
  }
}
