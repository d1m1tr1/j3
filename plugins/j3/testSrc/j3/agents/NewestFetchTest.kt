package j3.agents

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.util.Collections

class NewestFetchTest {
  private var server: HttpServer? = null
  private val heard: MutableList<Map<String, List<String>>> = Collections.synchronizedList(ArrayList())

  @AfterEach
  fun stop() {
    server?.stop(0)
  }

  /** A server of the test on 127.0.0.1 only: [answer] answers each request; the headers of each are kept in [heard]. */
  private fun serve(answer: (HttpExchange) -> Unit): String {
    val made = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    made.executor = java.util.concurrent.Executors.newCachedThreadPool()
    made.createContext("/") { exchange ->
      heard += exchange.requestHeaders.mapKeys { it.key.lowercase() }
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

  private fun body(exchange: HttpExchange, code: Int, bytes: ByteArray, length: Boolean = true) {
    exchange.sendResponseHeaders(code, if (length) bytes.size.toLong() else 0)
    exchange.responseBody.use { it.write(bytes) }
  }

  private fun move(exchange: HttpExchange, to: String) {
    exchange.responseHeaders.add("Location", to)
    exchange.sendResponseHeaders(302, -1)
  }

  private val fetch = NewestFetch(requireHttps = false)

  private fun get(address: String, with: NewestFetch = fetch): Answer = runBlocking { withTimeout(20_000) { with.get(address) } }

  @Test
  fun `a small body is the answer`() {
    val base = serve { body(it, 200, "2.1.345\n".toByteArray()) }
    assertEquals(Answer.Body("2.1.345\n"), get("$base/claude-code-releases/latest"))
  }

  @Test
  fun `a body over 256 KB is a failure, with and without its length`() {
    val big = ByteArray(256 * 1024 + 1) { '1'.code.toByte() }
    val said = serve { body(it, 200, big) }
    assertEquals(Answer.Failed("127.0.0.1"), get("$said/x"))
    stop()
    val unsaid = serve { body(it, 200, big, length = false) }
    assertEquals(Answer.Failed("127.0.0.1"), get("$unsaid/x"))
    stop()
    val exact = serve { body(it, 200, ByteArray(256 * 1024) { '1'.code.toByte() }, length = false) }
    assertTrue(get("$exact/x") is Answer.Body)
  }

  @Test
  fun `a slow server is a failure within the time limit`() {
    val base = serve { exchange ->
      exchange.sendResponseHeaders(200, 0)
      exchange.responseBody.use { out ->
        repeat(20) {
          out.write('1'.code)
          out.flush()
          Thread.sleep(1_000)
        }
      }
    }
    val start = System.nanoTime()
    assertEquals(Answer.Failed("127.0.0.1"), get("$base/x"))
    val took = (System.nanoTime() - start) / 1_000_000
    assertTrue(took < 5_500, "took $took ms")
  }

  @Test
  fun `an error of the server is a failure`() {
    val base = serve { body(it, 500, "oops".toByteArray()) }
    assertEquals(Answer.Failed("127.0.0.1"), get("$base/x"))
  }

  @Test
  fun `a move to the same host is followed, another host and a third move are not`() {
    val base = serve { exchange ->
      when (exchange.requestURI.path) {
        "/a" -> move(exchange, "/b")
        "/b" -> body(exchange, 200, "0.177.1".toByteArray())
        "/away" -> move(exchange, "http://localhost:${server!!.address.port}/b")
        "/1" -> move(exchange, "/2")
        "/2" -> move(exchange, "/3")
        "/3" -> move(exchange, "/b")
        else -> body(exchange, 404, ByteArray(0))
      }
    }
    assertEquals(Answer.Body("0.177.1"), get("$base/a"))
    heard.clear()
    assertEquals(Answer.Failed("127.0.0.1"), get("$base/away"))
    assertEquals(1, heard.size)
    heard.clear()
    assertEquals(Answer.Failed("127.0.0.1"), get("$base/1"))
    assertEquals(3, heard.size)
  }

  @Test
  fun `plain http is refused before any request`() {
    val base = serve { body(it, 200, "1.0.0".toByteArray()) }
    assertEquals(Answer.Failed("127.0.0.1"), get("$base/x", NewestFetch()))
    assertTrue(heard.isEmpty())
  }

  @Test
  fun `the request carries no cookie, no account, and j3 as its only name`() {
    val base = serve { exchange ->
      exchange.responseHeaders.add("Set-Cookie", "seen=1")
      body(exchange, 200, "1.0.0".toByteArray())
    }
    get("$base/x")
    get("$base/x")
    assertEquals(2, heard.size)
    for (headers in heard) {
      assertTrue("cookie" !in headers, headers.toString())
      assertTrue("authorization" !in headers, headers.toString())
      assertEquals(listOf("j3"), headers["user-agent"])
    }
  }

  @Test
  fun `a cancel ends the look at once`() {
    val base = serve { exchange ->
      Thread.sleep(10_000)
      body(exchange, 200, "1.0.0".toByteArray())
    }
    runBlocking {
      val look = async(kotlinx.coroutines.Dispatchers.Default) { fetch.get("$base/x") }
      delay(300)
      val start = System.nanoTime()
      look.cancel()
      runCatching { look.await() }
      val took = (System.nanoTime() - start) / 1_000_000
      assertTrue(took < 1_000, "took $took ms")
    }
  }
}
