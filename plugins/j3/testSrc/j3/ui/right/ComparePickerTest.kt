package j3.ui.right

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Issue #46: the words of the picker and of the diff tab of Compare with Branch…, as board frame 4 and ruling 1 have them. */
class ComparePickerTest {
  @Test
  fun `the picker and the tab name the file, the ref and the commit that was read`() {
    assertEquals("Compare feed.go with", pickerTitle("feed.go"))
    assertEquals(Triple("feed.go: main ↔ your copy", "main · 3f2a91c", "Your copy"), compareTitles("feed.go", "main", "3f2a91c0aa11bb22cc33dd44ee55ff6677889900"))
    assertEquals("j3 could not list the branches of this repository.", REFS_NOT_READ)
    assertEquals("This repository has no branch or tag yet.", NO_REFS)
  }
}
