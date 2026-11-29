package j3.ui.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ComposerRequestsTest {
  @Test
  fun `words left for a box that is not drawn yet are taken once, by the box of that thread, and not long after`() {
    ComposerRequests.insertWhenShown("left-a", "@src/a.kt", nowMs = 1_000)
    assertNull(ComposerRequests.takeLeft("left-b", nowMs = 1_100))
    val taken = ComposerRequests.takeLeft("left-a", nowMs = 1_200)
    assertEquals("@src/a.kt" to true, taken?.insert to taken?.focus)
    assertNull(ComposerRequests.takeLeft("left-a", nowMs = 1_300))
    // The tab never came to the front: words left long ago are not put into the box at some later time.
    ComposerRequests.insertWhenShown("left-a", "@src/old.kt", nowMs = 1_000)
    assertNull(ComposerRequests.takeLeft("left-a", nowMs = 1_000 + ComposerRequests.LEFT_FOR_MS + 1))
    assertNull(ComposerRequests.takeLeft("left-a", nowMs = 1_100))
    // What is left later takes the place of what was left before.
    ComposerRequests.insertWhenShown("left-a", "@one", nowMs = 5_000)
    ComposerRequests.insertWhenShown("left-a", "@two", nowMs = 5_100)
    assertEquals("@two", ComposerRequests.takeLeft("left-a", nowMs = 5_200)?.insert)
  }
}
