package j3.nav

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HoverAsksTest {
  @Test
  fun `one asking at a time, and its answer is shown when the pointer stayed`() {
    val asks = HoverAsks()
    assertEquals(5, asks.moved(5))
    assertTrue(asks.pending)
    // The same place again while it is asked: nothing new.
    assertNull(asks.moved(5))
    assertEquals(true to null, asks.answered(5))
    assertFalse(asks.pending)
  }

  @Test
  fun `the place the pointer moved to while an asking ran is asked about when that one has answered`() {
    val asks = HoverAsks()
    assertEquals(5, asks.moved(5))
    assertNull(asks.moved(9))
    assertNull(asks.moved(12))
    // The answer for the place it left is not shown, and the last place is asked about, once.
    assertEquals(false to 12, asks.answered(5))
    assertTrue(asks.pending)
    assertEquals(true to null, asks.answered(12))
    assertFalse(asks.pending)
    // Back to the place that is being asked about: its answer is shown after all, and nothing is asked again.
    assertEquals(3, asks.moved(3))
    assertNull(asks.moved(8))
    assertNull(asks.moved(3))
    assertEquals(true to null, asks.answered(3))
  }

  @Test
  fun `a pointer that left gets no answer and no further asking`() {
    val asks = HoverAsks()
    assertEquals(5, asks.moved(5))
    assertNull(asks.moved(9))
    asks.cleared()
    assertEquals(false to null, asks.answered(5))
    assertFalse(asks.pending)
    // Cleared while one runs, and moved again before it answered: the new place waits for it.
    assertEquals(4, asks.moved(4))
    asks.cleared()
    assertNull(asks.moved(6))
    assertEquals(false to 6, asks.answered(4))
    assertEquals(true to null, asks.answered(6))
  }
}
