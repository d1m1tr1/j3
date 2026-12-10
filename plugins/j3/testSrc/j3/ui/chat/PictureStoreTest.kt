package j3.ui.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PictureStoreTest {
  @Test
  fun `a picture that was put is there, and one that was not is not`() {
    val store = PictureStore<String>(3)
    store.put("a", "A")
    assertEquals("A", store.get("a"))
    assertNull(store.get("b"))
    assertEquals(1, store.size)
  }

  @Test
  fun `at most the count is kept, and the oldest goes first`() {
    val store = PictureStore<Int>(3)
    for (n in 1..5) store.put("p$n", n)
    assertEquals(3, store.size)
    assertNull(store.get("p1"))
    assertNull(store.get("p2"))
    assertEquals(listOf(3, 4, 5), listOf("p3", "p4", "p5").map { store.get(it) })
  }

  @Test
  fun `a read does not make a picture younger`() {
    val store = PictureStore<Int>(2)
    store.put("a", 1)
    store.put("b", 2)
    store.get("a")
    store.put("c", 3)
    assertNull(store.get("a"))
    assertEquals(2, store.get("b"))
  }

  @Test
  fun `a picture that is put again takes the place of the one before and counts once, as the youngest`() {
    val store = PictureStore<Int>(2)
    store.put("a", 1)
    store.put("b", 2)
    store.put("a", 10)
    assertEquals(2, store.size)
    store.put("c", 3)
    // `b` is now the oldest.
    assertNull(store.get("b"))
    assertEquals(10, store.get("a"))
    assertEquals(3, store.get("c"))
  }

  @Test
  fun `the store of the chat keeps 64 pictures`() {
    val store = PictureStore<Int>()
    for (n in 1..70) store.put("p$n", n)
    assertEquals(64, store.size)
    assertEquals(MESSAGE_PICTURES_KEPT, store.size)
    assertNull(store.get("p6"))
    assertEquals(7, store.get("p7"))
  }

  @Test
  fun `a store of no count keeps one`() {
    val store = PictureStore<Int>(0)
    store.put("a", 1)
    store.put("b", 2)
    assertEquals(1, store.size)
    assertEquals(2, store.get("b"))
  }

  @Test
  fun `many threads put at once and the count holds`() {
    val store = PictureStore<Int>(8)
    val threads = (0 until 8).map { t -> Thread { for (n in 0 until 500) { store.put("t$t-$n", n); store.get("t$t-${n / 2}") } } }
    threads.forEach { it.start() }
    threads.forEach { it.join() }
    assertEquals(8, store.size)
  }

  @Test
  fun `a picture that is taken out is not there, and the others stay`() {
    val store = PictureStore<Int>(3)
    store.put("a", 1)
    store.put("b", 2)
    store.remove("a")
    store.remove("never put")
    assertNull(store.get("a"))
    assertEquals(2, store.get("b"))
    assertEquals(1, store.size)
  }
}
