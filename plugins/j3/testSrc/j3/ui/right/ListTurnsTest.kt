package j3.ui.right

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ListTurnsTest {
  /** Plays [asks] at their times, each list taking [takesMs], until [until]. Gives the times at which lists started. */
  private fun starts(asks: List<Long>, takesMs: Long, until: Long): List<Long> {
    val turns = ListTurns()
    val started = ArrayList<Long>()
    var endsAt: Long? = null
    for (now in 0..until) {
      if (now in asks) turns.asked(now)
      if (endsAt == now) { turns.ended(now); endsAt = null }
      if (turns.startsAt()?.let { it <= now } == true) {
        turns.started(now)
        started += now
        endsAt = now + takesMs
      }
    }
    return started
  }

  @Test
  fun `nothing is listed unasked`() = assertNull(ListTurns().startsAt())

  @Test
  fun `asks in a row are one list, half a second after the first`() {
    assertEquals(listOf(500L), starts((0L..400 step 40).toList(), takesMs = 10, until = 5_000))
  }

  @Test
  fun `a stream of asks cannot hold the list off`() {
    assertEquals(500L, starts((0L..10_000 step 100).toList(), takesMs = 10, until = 12_000).first())
  }

  @Test
  fun `asks while a list runs give one more after it`() {
    assertEquals(listOf(500L, 1_700L), starts(listOf(0, 700), takesMs = 600, until = 10_000))
    assertEquals(listOf(500L, 1_700L), starts(listOf(0, 600, 700, 800, 900, 1_000), takesMs = 600, until = 10_000))
  }

  @Test
  fun `the next list rests as long as the last one took, five seconds at most`() {
    // Runs 500 to 2500.
    assertEquals(listOf(500L, 4_500L), starts(listOf(0, 600), takesMs = 2_000, until = 20_000))
    // Runs 500 to 9500.
    assertEquals(listOf(500L, 14_500L), starts(listOf(0, 600), takesMs = 9_000, until = 20_000))
    // An ask long after a list does not rest again.
    assertEquals(listOf(500L, 10_500L), starts(listOf(0, 10_000), takesMs = 2_000, until = 20_000))
  }

  @Test
  fun `at once is at once, but for a list that runs and its rest`() {
    val turns = ListTurns()
    turns.asked(0, atOnce = true)
    assertEquals(0L, turns.startsAt())
    turns.started(0)
    turns.asked(100, atOnce = true)
    assertNull(turns.startsAt())
    turns.ended(300)
    assertEquals(600L, turns.startsAt())
    // A press while an ask waits does not wait with it.
    val waiting = ListTurns()
    waiting.asked(0)
    waiting.asked(100, atOnce = true)
    assertEquals(100L, waiting.startsAt())
    // An ask after the press does not put it off.
    waiting.asked(200)
    assertEquals(100L, waiting.startsAt())
  }

  @Test
  fun `only another list changes rows`() {
    val list = FolderList("/w", listOf("a"), emptyList(), emptyMap(), emptyMap(), emptyList(), inRepository = true, cutAt = null)
    assertTrue(changesRows(null, FolderRead.Listed(list)))
    assertFalse(changesRows(list, FolderRead.Listed(list.copy(paths = listOf("a")))))
    assertTrue(changesRows(list, FolderRead.Listed(list.copy(links = mapOf("a" to "b")))))
    assertFalse(changesRows(list, FolderRead.Failed("git")))
    assertFalse(changesRows(null, FolderRead.Failed("git")))
  }
}
