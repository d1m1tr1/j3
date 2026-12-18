package j3.update

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.Collections

/** Holds the file at [path] open as j3 holds its part, with the keys of [keyOf]. */
internal fun holdFile(path: Path, keyOf: (Path) -> Any? = ::fileKeyOf): OwnFile = OwnFile.open(path, keyOf)!!

/**
 * The keys of the disk as Linux gives them: a file that is deleted and closed gives its key to the next new file. On
 * macOS this does not occur, so the test says it with [madeAfter].
 */
internal class LinuxKeys : (Path) -> Any? {
  private val same = HashMap<Any, Any>()

  override fun invoke(path: Path): Any? = fileKeyOf(path)?.let { same[it] ?: it }

  /** [path] was made after the file of [old] was deleted: it gets [old] when no one held that file open ([held]). */
  fun madeAfter(path: Path, old: Any, held: Boolean) {
    if (!held) same[fileKeyOf(path)!!] = old
  }
}

class ReleaseDownloadTest {
  @TempDir
  lateinit var downloads: Path

  private var server: HttpServer? = null
  private val asked: MutableList<String> = Collections.synchronizedList(ArrayList())
  private val bytes = ByteArray(10 * 1024) { (it * 31).toByte() }
  private val hex = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
  private val path = "/d1m1tr1/j3/releases/download/v0.1.4/j3-aarch64.dmg"

  /** Lets a handler of the server that holds its answer back go: at the end of each test, so no thread is left. */
  private val release = java.util.concurrent.CountDownLatch(1)

  /** The parts that the downloads of a test hold: let go at its end. */
  private val holds: MutableList<OwnFile> = Collections.synchronizedList(ArrayList())

  @AfterEach
  fun stop() {
    holds.forEach { it.close() }
    release.countDown()
    server?.stop(0)
  }

  /** A server of the test on 127.0.0.1; [answer] answers each request; each path asked is kept in [asked]. */
  private fun serve(answer: (HttpExchange) -> Unit): String {
    val made = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    made.executor = java.util.concurrent.Executors.newCachedThreadPool()
    made.createContext("/") { exchange ->
      asked += exchange.requestURI.path
      try {
        answer(exchange)
      }
      catch (_: Exception) {
      }
      finally {
        exchange.close()
      }
    }
    made.start()
    server = made
    return "http://127.0.0.1:${made.address.port}"
  }

  private fun send(exchange: HttpExchange, body: ByteArray) {
    exchange.sendResponseHeaders(200, body.size.toLong())
    exchange.responseBody.use { it.write(body) }
  }

  private fun move(exchange: HttpExchange, to: String) {
    exchange.responseHeaders.add("Location", to)
    exchange.sendResponseHeaders(302, -1)
  }

  private fun download(idleMs: Long = 60_000, room: (Path) -> Long = { Long.MAX_VALUE }, requireHttps: Boolean = false) =
    ReleaseDownload(requireHttps = requireHttps, hosts = setOf("127.0.0.1"), idleMs = idleMs, firstHost = "127.0.0.1", room = room)

  private fun get(base: String, size: Long = bytes.size.toLong(), with: ReleaseDownload = download(), url: String = base + path): Downloaded = runBlocking {
    withTimeout(30_000) { with.get(Asset("j3-aarch64.dmg", size, url, hex), "0.1.4", downloads, "j3-0.1.4-aarch64.dmg") {} }
  }.also { got -> (got as? Downloaded.Done)?.own?.let { holds += it } }

  private fun parts() = Files.list(downloads).use { list -> list.map { it.fileName.toString() }.toList() }

  @Test
  fun installerCanBePlacedAfterTheWriterCloses() {
    val base = serve { send(it, bytes) }
    val installer = Asset("j3.exe", bytes.size.toLong(), base + path.replace("j3-aarch64.dmg", "j3.exe"), hex)
    val done = runBlocking {
      withTimeout(30_000) { download().get(installer, "0.1.4", downloads, "j3-0.1.4.exe") {} }
    } as Downloaded.Done
    done.own.use { own ->
      assertEquals(hex, done.sha256)
      val target = downloads.toRealPath().resolve("j3-0.1.4.exe")
      assertEquals(target, placeFile(done.part, installer, "0.1.4", own))
      assertTrue(bytes.contentEquals(Files.readAllBytes(target)))
    }
    // Windows may keep a deleted name until the last handle closes.
    assertFalse(Files.exists(done.part))
  }

  @Test
  fun `the file of its size is downloaded to its part with its hash`() {
    val got = get(serve { send(it, bytes) }) as Downloaded.Done
    assertEquals(hex, got.sha256)
    assertEquals(downloads.toRealPath().resolve("j3-0.1.4-aarch64.dmg.part"), got.part)
    assertTrue(bytes.contentEquals(Files.readAllBytes(got.part)))
  }

  @Test
  fun `one byte more or less than GitHub named is a failure, and no part is left`() {
    val base = serve { send(it, bytes) }
    assertTrue(get(base, size = bytes.size - 1L) is Downloaded.Failed)
    assertEquals(emptyList<String>(), parts())
    assertTrue(get(base, size = bytes.size + 1L) is Downloaded.Failed)
    assertEquals(emptyList<String>(), parts())
  }

  @Test
  fun `more bytes than named with no length given is a failure`() {
    val base = serve { exchange ->
      exchange.sendResponseHeaders(200, 0)
      exchange.responseBody.use { it.write(bytes) }
    }
    assertTrue(get(base, size = bytes.size - 1L) is Downloaded.Failed)
    assertEquals(emptyList<String>(), parts())
  }

  @Test
  fun `a move to an allowed host is followed, to another host it is a failure`() {
    var base = ""
    base = serve { exchange -> if (exchange.requestURI.path == path) move(exchange, "$base/assets/1") else send(exchange, bytes) }
    assertTrue(get(base) is Downloaded.Done)
    Files.delete(downloads.resolve("j3-0.1.4-aarch64.dmg.part"))
    server?.stop(0)
    asked.clear()
    val other = serve { exchange -> if (exchange.requestURI.path == path) move(exchange, "http://localhost:${server!!.address.port}/assets/1") else send(exchange, bytes) }
    assertTrue(get(other) is Downloaded.Failed)
    assertEquals(listOf(path), asked.toList())
    assertEquals(emptyList<String>(), parts())
  }

  @Test
  fun `six moves are a failure`() {
    var base = ""
    base = serve { exchange -> move(exchange, "$base/m/${asked.size}") }
    assertTrue(get(base) is Downloaded.Failed)
    assertEquals(6, asked.size)
  }

  @Test
  fun `http with https asked for is a failure before any request`() {
    val base = serve { send(it, bytes) }
    assertTrue(get(base, with = download(requireHttps = true)) is Downloaded.Failed)
    assertTrue(asked.isEmpty())
  }

  @Test
  fun `a first address outside the releases of j3 is a failure before any request`() {
    val base = serve { send(it, bytes) }
    assertTrue(get(base, url = "$base/other/j3/releases/download/v0.1.4/j3-aarch64.dmg") is Downloaded.Failed)
    assertTrue(asked.isEmpty())
  }

  @Test
  fun `a cancel half way stops the download and deletes the part`() {
    val base = serve { exchange ->
      exchange.sendResponseHeaders(200, bytes.size.toLong())
      exchange.responseBody.write(bytes, 0, 100)
      exchange.responseBody.flush()
      release.await(20, java.util.concurrent.TimeUnit.SECONDS)
    }
    runBlocking {
      val seen = java.util.concurrent.atomic.AtomicLong()
      val job = async(Dispatchers.Default) { download().get(Asset("j3-aarch64.dmg", bytes.size.toLong(), base + path, hex), "0.1.4", downloads, "j3-0.1.4-aarch64.dmg") { seen.set(it) } }
      withTimeout(10_000) { while (seen.get() == 0L) delay(20) }
      val start = System.nanoTime()
      job.cancel()
      runCatching { job.await() }
      assertTrue((System.nanoTime() - start) / 1_000_000 < 2_000)
    }
    assertEquals(emptyList<String>(), parts())
  }

  @Test
  fun `a server that stops sending for longer than the idle time is a failure`() {
    val base = serve { exchange ->
      exchange.sendResponseHeaders(200, bytes.size.toLong())
      exchange.responseBody.write(bytes, 0, 100)
      exchange.responseBody.flush()
      release.await(5, java.util.concurrent.TimeUnit.SECONDS)
    }
    val start = System.nanoTime()
    assertEquals(Downloaded.Failed(DOWNLOAD_STOPPED), get(base, with = download(idleMs = 500)))
    assertTrue((System.nanoTime() - start) / 1_000_000 < 3_000)
    assertEquals(emptyList<String>(), parts())
  }

  @Test
  fun `a part that is a link is not followed`() {
    val target = Files.createTempFile("j3-target", ".txt")
    try {
      Files.createSymbolicLink(downloads.resolve("j3-0.1.4-aarch64.dmg.part"), target)
      assertTrue(get(serve { send(it, bytes) }) is Downloaded.Failed)
      assertEquals(0L, Files.size(target))
      assertTrue(Files.isSymbolicLink(downloads.resolve("j3-0.1.4-aarch64.dmg.part")))
    }
    finally {
      Files.deleteIfExists(target)
    }
  }

  @Test
  fun `an old part that is a file is replaced`() {
    Files.writeString(downloads.resolve("j3-0.1.4-aarch64.dmg.part"), "old")
    assertTrue(get(serve { send(it, bytes) }) is Downloaded.Done)
  }

  @Test
  fun `not enough room is a failure with the words of the plan, before any request`() {
    val base = serve { send(it, bytes) }
    val got = get(base, size = 588_995_614, with = download(room = { 588_995_614L + 64 * 1024 * 1024 - 1 }))
    assertEquals(Downloaded.Failed("There is not room for j3 0.1.4 in Downloads: it needs 588 MB."), got)
    assertTrue(asked.isEmpty())
  }

  @Test
  fun `a name with a path in it is refused`() {
    val base = serve { send(it, bytes) }
    val got = runBlocking { download().get(Asset("j3-aarch64.dmg", bytes.size.toLong(), base + path, hex), "0.1.4", downloads, "../x.dmg") {} }
    assertTrue(got is Downloaded.Failed)
    assertTrue(asked.isEmpty())
  }

  @Test
  fun `the text of the sha256 file is read through the same rules, 1 KB at most`() {
    val line = "$hex *j3-aarch64.dmg\n"
    val base = serve { exchange -> if (exchange.requestURI.path.endsWith(".sha256")) send(exchange, line.toByteArray()) else send(exchange, ByteArray(2000)) }
    val sum = Asset("j3-aarch64.dmg.sha256", line.length.toLong(), "$base$path.sha256", null)
    assertEquals(line, runBlocking { download().text(sum) })
    assertNull(runBlocking { download().text(sum.copy(url = base + path, size = 2000)) })
    assertNull(runBlocking { download(requireHttps = true).text(sum) })
  }

  @Test
  fun `a line of a sha256 file gives the hex of its file only`() {
    assertEquals(hex, sha256Line("$hex *j3-aarch64.dmg\n", "j3-aarch64.dmg"))
    assertEquals(hex, sha256Line("$hex  j3-aarch64.dmg", "j3-aarch64.dmg"))
    assertEquals(hex, sha256Line("${hex.uppercase()} *j3-aarch64.dmg", "j3-aarch64.dmg"))
    assertNull(sha256Line("$hex *j3.exe", "j3-aarch64.dmg"))
    assertNull(sha256Line("${hex.drop(1)} *j3-aarch64.dmg", "j3-aarch64.dmg"))
    assertNull(sha256Line("$hex j3-aarch64.dmg", "j3-aarch64.dmg"))
    assertNull(sha256Line("", "j3-aarch64.dmg"))
  }

  @Test
  fun `Codex on cea04e35e203 - slow moves, each within the idle time, still download`() {
    var base = ""
    base = serve { exchange ->
      Thread.sleep(300)
      if (exchange.requestURI.path == path || exchange.requestURI.path.startsWith("/m/") && asked.size < 4) move(exchange, "$base/m/${asked.size}") else send(exchange, bytes)
    }
    assertTrue(get(base, with = download(idleMs = 500)) is Downloaded.Done)
  }

  @Test
  fun `Codex on cea04e35e203 - a file put in the place of the part is not deleted`() {
    val keys = LinuxKeys()
    val part = downloads.resolve("x.part")
    Files.writeString(part, "ours")
    val ours = holdFile(part, keys)
    val key = keys(part)!!
    Files.delete(part)
    Files.writeString(part, "theirs")
    keys.madeAfter(part, key, ours.held)
    deleteIfOurs(part, ours)
    assertEquals("theirs", Files.readString(part))
    ours.close()
    holdFile(part, keys).use { deleteIfOurs(part, it) }
    assertTrue(Files.notExists(part))
  }

  @Test
  fun `CI on Linux - a part is held from when it is made, and a file that is let go is never j3's`() {
    val got = get(serve { send(it, bytes) }) as Downloaded.Done
    val own = got.own!!
    assertTrue(own.held)
    assertTrue(own.isAt(got.part))
    own.close()
    // A key that the disk could now give to another file is no proof.
    assertFalse(own.isAt(got.part))
    deleteIfOurs(got.part, own)
    assertTrue(Files.exists(got.part))
  }

  @Test
  fun `Codex on b31d4a6 - an interrupt of a write does not let the part go, and the part is still deleted`() {
    val part = downloads.resolve("x.part")
    val writer = FileChannel.open(part, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
    val own = holdFile(part)
    Thread.currentThread().interrupt()
    try {
      runCatching { writer.write(java.nio.ByteBuffer.wrap(bytes)) }
    }
    finally {
      Thread.interrupted()
    }
    // The interrupt closed the channel that wrote, as a Cancel does.
    assertFalse(writer.isOpen)
    assertTrue(own.held)
    deleteIfOurs(part, own)
    own.close()
    assertTrue(Files.notExists(part))
  }

  @Test
  fun `CI on Linux - with the keys of Linux, a file put in place of a part that j3 let go is not deleted`() {
    val keys = LinuxKeys()
    val part = downloads.resolve("x.part")
    Files.writeString(part, "ours")
    val ours = holdFile(part, keys)
    val key = keys(part)!!
    ours.close()
    Files.delete(part)
    Files.writeString(part, "theirs")
    keys.madeAfter(part, key, ours.held)
    // The other file has j3's old key now, as on Linux: only the hold tells them apart.
    assertEquals(key, keys(part))
    deleteIfOurs(part, ours)
    assertEquals("theirs", Files.readString(part))
  }

  @Test
  fun `Codex on cea04e35e203 - a sha256 file of another size than GitHub named is not read`() {
    val line = "$hex *j3-aarch64.dmg\n"
    val base = serve { send(it, line.toByteArray()) }
    val sum = Asset("j3-aarch64.dmg.sha256", line.length + 1L, "$base$path.sha256", null)
    assertNull(runBlocking { download().text(sum) })
  }

  @Test
  fun `Codex on cea04e35e203 - a free room that cannot be read is said so, not as too little`() {
    val base = serve { send(it, bytes) }
    assertEquals(Downloaded.Failed(ROOM_UNKNOWN), get(base, with = download(room = { throw java.io.IOException("no") })))
    assertTrue(asked.isEmpty())
  }
}
