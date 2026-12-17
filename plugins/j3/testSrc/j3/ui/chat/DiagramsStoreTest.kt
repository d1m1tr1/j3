package j3.ui.chat

import j3.diagram.DiagramLanguage
import j3.diagram.DiagramResult
import j3.diagram.Measure
import j3.diagram.TEXT_MAX
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DiagramsStoreTest {
  private fun key(code: String) = DiagramKey(DiagramLanguage.MERMAID, code, "Dialog")
  private val large = DiagramResult.TooLarge("Flowchart")

  @Test
  fun keepsTheLast64Used() {
    val store = DiagramStore()
    for (i in 0..64) store.put(key("$i"), large)
    assertNull(store.get(key("0")))
    for (i in 1..64) assertSame(large, store.get(key("$i")))
    store.get(key("1"))
    store.put(key("65"), large)
    assertNull(store.get(key("2")))
    assertSame(large, store.get(key("1")))
  }

  @Test
  fun sizeFontAndTheme() {
    val store = DiagramStore()
    val full = key("x".repeat(TEXT_MAX))
    store.put(full, large)
    assertSame(large, store.get(full))
    assertNull(store.get(full.copy(font = "Serif")))
    assertNull(store.get(full.copy(dark = true)))
    val over = key(full.code + "x")
    store.put(over, large)
    assertNull(store.get(over))
  }

  @Test
  fun measuresWithTheGivenSize() {
    val measure = AwtMeasure("Dialog")
    assertEquals(0f, measure.width("", 13))
    val width = measure.width("abcd", 13)
    assertTrue(width > measure.width("ab", 13))
    assertTrue(width > measure.width("abcd", 11))
    assertEquals(width, measure.width("abcd", 13))
  }

  @Test
  fun readsOffTheCallerThreadAndReusesTheDrawing() {
    Executors.newSingleThreadExecutor { Thread(it, "diagram caller") }.asCoroutineDispatcher().use { caller ->
      runBlocking(caller) {
        val key = key("flowchart TD\nA --> B; B --> C & D; C & D --> E")
        val thread = Thread.currentThread()
        var measured = false
        val result = Diagrams.result(key, measure = Measure { text, _ ->
          assertNotSame(thread, Thread.currentThread())
          measured = true
          text.length * 7f
        })
        assertTrue(measured)
        assertTrue(result is DiagramResult.Drawn)
        assertSame(result, Diagrams.result(key, clock = { error("The second call started a new read") }))
      }
    }
  }

  @Test
  fun cachesTimeout() = runBlocking {
    val key = key("flowchart TD\nA --> Timeout")
    var time = 0L
    assertEquals(large, Diagrams.result(key, clock = { time.also { time += 3_000_000_000L } }))
    assertEquals(large, Diagrams.store.get(key))
  }

  @Test
  fun cancellationDoesNotStoreATimeout() = runBlocking {
    val key = key("flowchart TD\nA --> Cancel")
    val job = launch {
      Diagrams.result(key, measure = Measure { _, _ ->
        cancel()
        1f
      })
    }
    job.join()
    assertTrue(job.isCancelled)
    assertNull(Diagrams.store.get(key))
  }

  @Test
  fun atMostTwoLayoutsRunTogether() = runBlocking {
    val started = CountDownLatch(2)
    val release = CountDownLatch(1)
    val third = CountDownLatch(1)
    try {
      repeat(2) { i ->
        launch(start = CoroutineStart.UNDISPATCHED) {
          Diagrams.result(key("flowchart TD\nA --> Worker$i"), measure = Measure { _, _ ->
            started.countDown()
            check(release.await(10, TimeUnit.SECONDS))
            1f
          })
        }
      }
      assertTrue(started.await(5, TimeUnit.SECONDS))
      launch(start = CoroutineStart.UNDISPATCHED) {
        Diagrams.result(key("flowchart TD\nA --> Third"), measure = Measure { _, _ ->
          third.countDown()
          1f
        })
      }
      assertFalse(third.await(250, TimeUnit.MILLISECONDS))
    }
    finally {
      release.countDown()
    }
    assertTrue(third.await(5, TimeUnit.SECONDS))
  }
}
