package j3.threads

import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger

/** How the store reads a transcript file: one read for all who want it at the same time, and line by line. */
class TranscriptReadTest {
  /** A store that counts its reads. The first read stops before the file is read until [release] is open. Then [fail] can end it. */
  private class HeldStore(private val fail: () -> Unit = {}) : ThreadStore() {
    val reads = AtomicInteger()
    val inRead = CountDownLatch(1)
    val release = CountDownLatch(1)

    override fun beforeFirstRead(id: String) {
      if (reads.incrementAndGet() > 1) return
      inRead.countDown()
      release.await()
      fail()
    }
  }

  private class Reader<T>(read: () -> T) {
    private val result = CompletableFuture<Result<T>>()
    val thread = Thread { result.complete(runCatching(read)) }.apply { isDaemon = true; start() }

    fun get(): T = result.get(10, SECONDS).getOrThrow()
    fun failure(): Throwable = result.get(10, SECONDS).let { it.exceptionOrNull() ?: throw AssertionError("The read gave ${it.getOrNull()}") }

    /** Waits until the reader waits, or is over. */
    fun settled(): Reader<T> {
      val until = System.nanoTime() + SECONDS.toNanos(10)
      while (thread.state != Thread.State.WAITING && !result.isDone) {
        check(System.nanoTime() < until) { "The reader is ${thread.state}" }
        Thread.sleep(2)
      }
      return this
    }
  }

  private fun threadWith(vararg keys: String): String {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "T").id
    for (key in keys) store.append(id, TranscriptItem.UserMessage(key, "text of $key"))
    store.flush(id)
    return id
  }

  private fun fileOf(home: Path, id: String): Path = home.resolve("threads").resolve(id).resolve("transcript.jsonl")

  private fun keys(items: List<TranscriptItem>?): List<String>? = items?.map { it.key }

  @Test
  fun `all who want a transcript at the same time share one read`() = withTempHome {
    val id = threadWith("u1", "u2")
    val store = HeldStore()
    val first = Reader { store.transcript(id) }
    assertTrue(store.inRead.await(10, SECONDS))
    val others = List(3) { Reader { store.transcript(id) } } + Reader { store.peekTranscriptOrNull(id)!! }
    others.forEach { it.settled() }
    store.release.countDown()
    for (reader in others + first) assertEquals(listOf("u1", "u2"), keys(reader.get()))
    assertEquals(1, store.reads.get())
  }

  @Test
  fun `a transcript that is wanted while a peek reads it is in memory after that read, and one that is only peeked at is not`() = withTempHome {
    val id = threadWith("u1")
    val peeked = HeldStore()
    val peeks = listOf(Reader { peeked.peekTranscriptOrNull(id) }.also { assertTrue(peeked.inRead.await(10, SECONDS)) }, Reader { peeked.peekTranscriptOrNull(id) }.settled())
    peeked.release.countDown()
    for (peek in peeks) assertEquals(listOf("u1"), keys(peek.get()))
    assertEquals(1, peeked.reads.get())
    assertNull(peeked.transcriptInMemory(id))

    val wanted = HeldStore()
    val peek = Reader { wanted.peekTranscriptOrNull(id) }
    assertTrue(wanted.inRead.await(10, SECONDS))
    val whole = Reader { wanted.transcript(id) }.settled()
    wanted.release.countDown()
    assertEquals(listOf("u1"), keys(peek.get()))
    assertSame(whole.get(), wanted.transcriptInMemory(id))
    assertEquals(1, wanted.reads.get())
  }

  @Test
  fun `a read that fails with an error fails for all who wait, and the next one reads anew`() = withTempHome {
    val id = threadWith("u1")
    val store = HeldStore { throw OutOfMemoryError("made up") }
    val first = Reader { store.transcript(id) }
    assertTrue(store.inRead.await(10, SECONDS))
    val others = listOf(Reader { store.transcript(id) }, Reader { store.peekTranscriptOrNull(id) }).map { it.settled() }
    store.release.countDown()
    for (reader in others + first) assertTrue(reader.failure() is OutOfMemoryError)
    assertEquals(1, store.reads.get())
    assertEquals(listOf("u1"), keys(store.transcript(id)))
    assertEquals(2, store.reads.get())
  }

  @Test
  fun `a file that cannot be read is null for a peek that waited, and an error for a transcript that waited`() = withTempHome {
    val id = threadWith("u1")
    val store = HeldStore { throw java.io.IOException("made up") }
    val first = Reader { store.peekTranscriptOrNull(id) }
    assertTrue(store.inRead.await(10, SECONDS))
    val peek = Reader { store.peekTranscriptOrNull(id) }.settled()
    val whole = Reader { store.transcript(id) }.settled()
    store.release.countDown()
    assertNull(first.get())
    assertNull(peek.get())
    assertTrue(whole.failure() is java.io.IOException)
    assertEquals(1, store.reads.get())
  }

  @Test
  fun `a read that was cancelled is no failure for one who waited - it reads itself`() = withTempHome {
    val id = threadWith("u1")
    val store = HeldStore { throw java.util.concurrent.CancellationException("made up") }
    val first = Reader { store.transcript(id) }
    assertTrue(store.inRead.await(10, SECONDS))
    val other = Reader { store.transcript(id) }.settled()
    store.release.countDown()
    assertTrue(first.failure() is java.util.concurrent.CancellationException)
    assertEquals(listOf("u1"), keys(other.get()))
    assertEquals(2, store.reads.get())
  }

  @Test
  fun `one who waits and is interrupted gets the transcript and stays interrupted`() = withTempHome {
    val id = threadWith("u1")
    val store = HeldStore()
    val first = Reader { store.transcript(id) }
    assertTrue(store.inRead.await(10, SECONDS))
    val other = Reader { keys(store.transcript(id)) to Thread.currentThread().isInterrupted }.settled()
    other.thread.interrupt()
    store.release.countDown()
    assertEquals(listOf("u1") to true, other.get())
    assertEquals(listOf("u1"), keys(first.get()))
    assertEquals(1, store.reads.get())
  }

  @Test
  fun `a change of a thread that reads its transcript does not wait for a read that waits for the store`() = withTempHome {
    val id = threadWith("u1")
    val store = HeldStore()
    val first = Reader { store.transcript(id) }
    assertTrue(store.inRead.await(10, SECONDS))
    // The change runs under the lock of the store, and the first read needs that lock at its end.
    val change = Reader { store.update(id) { it.copy(title = keys(store.transcript(id))!!.single()) }.title }
    assertEquals("u1", change.get())
    store.release.countDown()
    assertEquals(listOf("u1"), keys(first.get()))
  }

  @Test
  fun `a peek after a change on the disk does not take a read from before the change`() = withTempHome { home ->
    val id = threadWith("u1")
    val file = fileOf(home, id)
    val read = CountDownLatch(1)
    val resume = CountDownLatch(1)
    val store = object : ThreadStore() {
      val after = AtomicInteger()
      override fun afterFirstRead(id: String) {
        if (after.incrementAndGet() > 1) return
        read.countDown()
        resume.await()
      }
    }
    val first = Reader { store.transcript(id) }
    assertTrue(read.await(10, SECONDS))
    // The file can be written but not read: the new line goes to the disk and nothing is in memory.
    assertTrue(file.toFile().setReadable(false))
    try { store.append(id, TranscriptItem.UserMessage("u2", "meanwhile")) } finally { file.toFile().setReadable(true) }
    assertEquals(listOf("u1", "u2"), keys(Reader { store.peekTranscriptOrNull(id) }.get()))
    resume.countDown()
    assertEquals(listOf("u1", "u2"), keys(first.get()))
  }

  @Test
  fun `a thread that is deleted while its transcript is read gives nothing to all who wait`() = withTempHome {
    val id = threadWith("u1")
    val store = HeldStore()
    val first = Reader { store.transcript(id) }
    assertTrue(store.inRead.await(10, SECONDS))
    val others = listOf(Reader { store.transcript(id) }, Reader { store.peekTranscriptOrNull(id)!! }).map { it.settled() }
    store.delete(id)
    store.release.countDown()
    for (reader in others + first) assertEquals(emptyList<TranscriptItem>(), reader.get())
    assertNull(store.transcriptInMemory(id))
  }

  @Test
  fun `a transcript is read line by line and not held whole`() = withTempHome { home ->
    val id = threadWith("u1")
    val line = " ".repeat(1_000) + "\n"
    val size = 16_000 * line.length.toLong()
    Files.writeString(fileOf(home, id), line.repeat(16_000), java.nio.file.StandardOpenOption.APPEND)
    val threads = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    val store = ThreadStore()
    store.peekTranscript(id)
    val before = threads.currentThreadAllocatedBytes
    assertEquals(listOf("u1"), keys(store.peekTranscript(id)))
    val made = threads.currentThreadAllocatedBytes - before
    // The lines themselves are made once. The file as bytes and as one text would be twice its size more.
    assertTrue(made < 2 * size, "$made bytes were made for a file of $size")
  }

  @Test
  fun `every kind of line end, blank line, unfinished character and unknown line reads as before`() = withTempHome { home ->
    fun message(key: String, text: String) = """{"type":"UserMessage","key":"$key","text":"$text"}"""
    val whole = message("u9", "caf\u00e9 \u4e16 \ud83d\ude00").toByteArray()
    // Cut inside each of the characters of two, three and four bytes, at every byte.
    val cuts = (1..12).map { whole.copyOf(whole.size - 2 - it) }
    val head = (message("u1", "one") + "\r\n" + "\n \t\r\r\n" + message("u2", "two \u4e16") + "\r" + """{"type":"OfLater","key":"x"}""" + "\n" +
                message("u1", "one again") + "\n" + "no json\r\n" + "\u0085" + message("u3", "three\u2028") + "\n\u0085\n\u2028\n" + message("u4", "four") + "\n").toByteArray()
    val broken = byteArrayOf(0xE4.toByte(), 0xB8.toByte(), '\n'.code.toByte(), 0xFF.toByte(), 0xC0.toByte(), 0x80.toByte(), 0xED.toByte(), 0xA0.toByte(), 0x80.toByte(), '\r'.code.toByte())
    val inText = message("u5", "X").toByteArray().flatMap { if (it == 'X'.code.toByte()) listOf(0xF0.toByte(), 0x9F.toByte(), 0xC3.toByte()) else listOf(it) }.toByteArray() + '\n'.code.toByte()
    for (tail in cuts + byteArrayOf() + whole) {
      val bytes = head + broken + inText + tail
      val id = threadWith("u0")
      Files.write(fileOf(home, id), bytes)
      // The rule: the text of the whole file, in lines, blank ones left out, and the last version of an item at its first place.
      val lines = String(bytes, Charsets.UTF_8).lineSequence().filter { it.isNotBlank() }.toList()
      val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; coerceInputValues = true }
      val rows = lines.map { line -> line to try { json.decodeFromString(TranscriptItem.serializer(), line) } catch (_: Exception) { null } }
      val items = LinkedHashMap<String, TranscriptItem>()
      val order = ArrayList<String>()
      for ((line, item) in rows) if (item == null) order += line else { if (item.key !in items) order += item.key; items[item.key] = item }
      val store = ThreadStore()
      assertEquals(items.values.toList(), store.transcript(id))
      assertNotNull(items["u5"])
      // A rewrite puts each line that was not decoded back at its place, to the letter.
      store.append(id, TranscriptItem.UserMessage("gone", "x"))
      store.remove(id, "gone")
      store.flush(id)
      val written = Files.readString(fileOf(home, id)).removeSuffix("\n").split("\n").map { line ->
        try { json.decodeFromString(TranscriptItem.serializer(), line).key } catch (_: Exception) { line }
      }
      assertEquals(order, written)
    }
  }
}
