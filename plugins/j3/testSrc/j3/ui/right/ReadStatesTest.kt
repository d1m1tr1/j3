package j3.ui.right

import j3.ui.TabWord
import j3.ui.tabName
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Board `FilesStates`: what a list shows before its first read ends, and after. */
class ReadStatesTest {
  @Test
  fun `P15D - before the first read ends - nothing for 150 ms, then the turning mark, its words and three row shapes`() {
    assertEquals(ListShown.Waiting, listShown(readEnded = false, waitedMs = 100, rows = 0, problem = null, reading = Reading.CHANGES, project = "j3"))
    assertEquals(ListShown.Reading("Reading changes…", shapes = 3), listShown(readEnded = false, waitedMs = 150, rows = 0, problem = null, reading = Reading.CHANGES, project = "j3"))
    assertEquals("Reading files…", Reading.FILES.words)
    assertEquals("Reading changes since the thread started…", Reading.SINCE_START.words)
    assertEquals(150L, READING_SHOWN_AFTER_MS)
  }

  @Test
  fun `P15D - after the read - the rows, or no changes in the project, or the reason with Try again`() {
    assertEquals(ListShown.Rows, listShown(readEnded = true, waitedMs = 0, rows = 4, problem = null, reading = Reading.CHANGES, project = "j3"))
    assertEquals(ListShown.Empty("No changes in j3."), listShown(readEnded = true, waitedMs = 0, rows = 0, problem = null, reading = Reading.CHANGES, project = "j3"))
    assertEquals(ListShown.Failed("Changes could not be read: git did not answer in 30 s."), listShown(true, 0, 0, "Changes could not be read: git did not answer in 30 s.", Reading.CHANGES, "j3"))
    assertEquals(TRY_AGAIN, "Try again")
  }

  @Test
  fun `P15D - the count reads … until the read ends, never 0, and a later refresh turns the mark in the header alone`() {
    assertEquals("…", countShown(count = 0, readEnded = false))
    assertEquals("0", countShown(count = 0, readEnded = true))
    assertNull(countShown(count = null, readEnded = true))
    assertFalse(headerTurns(readEnded = false, busy = true), "the first read has its own state in the list")
    assertTrue(headerTurns(readEnded = true, busy = true))
    assertFalse(headerTurns(readEnded = true, busy = false))
    // A tab's count may be words: «…».
    val word = TabWord("Changed", countText = "…")
    assertEquals("Changed, …", tabName(word))
    assertEquals("…", word.countShown())
    assertEquals("14", TabWord("Changed", 14).countShown())
  }

  @Test
  fun `P15D - the line under the header no longer says refreshing`() {
    assertEquals(emptyList<String>(), belowHeader(ChangesSummary("1 file", "+3", null, null), busy = true))
  }
}
