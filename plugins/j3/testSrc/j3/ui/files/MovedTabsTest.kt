package j3.ui.files

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class MovedTabsTest {
  @Test
  fun `the tab of the file itself goes to the new name`() {
    assertEquals("/w/src/b.kt", movedPath("/w/src/a.kt", "/w/src/a.kt", "/w/src/b.kt"))
  }

  @Test
  fun `a tab of a file below a folder goes with the folder`() {
    assertEquals("/w/lib/deep/b.kt", movedPath("/w/src/deep/b.kt", "/w/src", "/w/lib"))
  }

  @Test
  fun `a file beside it whose name begins the same stays`() {
    assertNull(movedPath("/w/ab", "/w/a", "/w/x"))
    assertNull(movedPath("/w/ab/c.kt", "/w/a", "/w/x"))
    assertNull(movedPath("/w/other.kt", "/w/src", "/w/lib"))
  }
}
