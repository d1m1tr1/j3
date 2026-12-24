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

  @Test
  fun `files dropped for a box that is not drawn yet wait beside its words, and none takes the place of another`() {
    val (one, two) = java.nio.file.Path.of("/one") to java.nio.file.Path.of("/two")
    ComposerRequests.insertWhenShown("left-c", "@src/a.kt", nowMs = 1_000)
    ComposerRequests.dropWhenShown("left-c", listOf(one), nowMs = 1_100)
    ComposerRequests.dropWhenShown("left-c", listOf(one, two), nowMs = 1_200)
    ComposerRequests.focusWhenShown("left-c", nowMs = 1_300)
    val taken = ComposerRequests.takeLeft("left-c", nowMs = 1_400)
    assertEquals(listOf(one, two), taken?.drop)
    assertEquals("@src/a.kt" to true, taken?.insert to taken?.focus)
    assertNull(ComposerRequests.takeLeft("left-c", nowMs = 1_500))
    ComposerRequests.dropWhenShown("left-c", listOf(one), nowMs = 2_000)
    ComposerRequests.insertWhenShown("left-c", "@two", nowMs = 2_100)
    assertEquals(listOf(one) to "@two", ComposerRequests.takeLeft("left-c", nowMs = 2_200).let { it?.drop to it?.insert })
    // Files left long ago do not come later.
    ComposerRequests.dropWhenShown("left-c", listOf(one), nowMs = 1_000)
    ComposerRequests.dropWhenShown("left-c", listOf(two), nowMs = 1_001 + ComposerRequests.LEFT_FOR_MS)
    assertEquals(listOf(two), ComposerRequests.takeLeft("left-c", nowMs = 1_002 + ComposerRequests.LEFT_FOR_MS)?.drop)
  }

  @Test
  fun `files whose box went away before it had them wait for the next one, however long that takes`() {
    val (one, two) = java.nio.file.Path.of("/one") to java.nio.file.Path.of("/two")
    ComposerRequests.keepDropped("left-d", emptyList())
    assertNull(ComposerRequests.takeLeft("left-d"))
    ComposerRequests.keepDropped("left-d", listOf(one))
    ComposerRequests.keepDropped("left-d", listOf(one, two))
    ComposerRequests.insertWhenShown("left-d", "@src/a.kt", nowMs = 1_000)
    val taken = ComposerRequests.takeLeft("left-d", nowMs = 1_100)
    assertEquals(listOf(one, two) to "@src/a.kt", taken?.drop to taken?.insert)
    ComposerRequests.keepDropped("left-d", listOf(two))
    assertEquals(listOf(two), ComposerRequests.takeLeft("left-d", nowMs = Long.MAX_VALUE)?.drop)
    assertNull(ComposerRequests.takeLeft("left-d"))
  }

  @Test
  fun `two links and two pictures for a closed thread are all in its box when it opens, also after 11 seconds, and only once`() {
    val (one, two) = java.nio.file.Path.of("/one.png") to java.nio.file.Path.of("/two.png")
    ComposerRequests.keepWords("left-e", "https://a.example/")
    ComposerRequests.keepDropped("left-e", listOf(one))
    ComposerRequests.keepWords("left-e", "https://b.example/")
    ComposerRequests.keepDropped("left-e", listOf(two))
    ComposerRequests.insertWhenShown("left-e", "@src/a.kt", nowMs = 1_000)
    val taken = ComposerRequests.takeLeft("left-e", nowMs = 1_001 + ComposerRequests.LEFT_FOR_MS)
    assertEquals(listOf("https://a.example/", "https://b.example/"), taken?.words)
    assertEquals(listOf(one, two), taken?.drop)
    assertNull(taken?.insert, "that one waits for ten seconds only")
    assertNull(ComposerRequests.takeLeft("left-e"))
    ComposerRequests.keepWords("left-e", "https://a.example/")
    ComposerRequests.insertWhenShown("left-e", "@src/a.kt", nowMs = 1_000)
    assertEquals(listOf("https://a.example/") to "@src/a.kt", ComposerRequests.takeLeft("left-e", nowMs = 1_001)?.let { it.words to it.insert })
  }
}
