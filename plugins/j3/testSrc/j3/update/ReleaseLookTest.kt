package j3.update

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import j3.agents.Fetched
import j3.agents.NewestFetch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.util.Collections

class ReleaseLookTest {
  private var server: HttpServer? = null
  private val heard: MutableList<Map<String, List<String>>> = Collections.synchronizedList(ArrayList())
  private val now = 1_800_000_000_000L

  @AfterEach
  fun stop() {
    server?.stop(0)
  }

  /** A server of the test on 127.0.0.1 only; the headers of each request are kept in [heard]. */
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
    return "http://127.0.0.1:${made.address.port}/repos/d1m1tr1/j3/releases/latest"
  }

  private fun body(exchange: HttpExchange, code: Int, text: String) {
    val bytes = text.toByteArray()
    exchange.sendResponseHeaders(code, bytes.size.toLong())
    exchange.responseBody.use { it.write(bytes) }
  }

  private val fetch = NewestFetch(requireHttps = false, timeoutMs = 10_000, maxBytes = 1 shl 20, accept = GITHUB_JSON)

  private fun look(address: String, own: String? = "0.1.3"): Look =
    runBlocking { withTimeout(30_000) { lookForRelease(address, own, Os.MAC, "aarch64", { fetch.fetch(it) }, now = { now }) } }

  @Test
  fun `a newer tag is offered with the file of a Mac`() {
    val found = look(serve { body(it, 200, answerOf(tag = "v0.1.4")) }) as Look.Newer
    assertEquals("0.1.4", found.release.version)
    assertEquals("j3-aarch64.dmg", found.asset!!.first.name)
    assertEquals(now, found.at)
  }

  @Test
  fun `the same tag and a lower one are up to date`() {
    assertEquals(Look.UpToDate("0.1.3", now), look(serve { body(it, 200, answerOf(tag = "v0.1.3")) }))
    server?.stop(0)
    assertEquals(Look.UpToDate("0.1.3", now), look(serve { body(it, 200, answerOf(tag = "v0.1.2")) }))
  }

  @Test
  fun `a tag that is no version says so`() {
    assertEquals(Look.NotAVersion, look(serve { body(it, 200, answerOf(tag = "v0.1.4-rc1")) }))
  }

  @Test
  fun `an error of the server is a failure of github_com`() {
    assertEquals(Look.Failed("github.com"), look(serve { body(it, 500, "no") }))
  }

  @Test
  fun `a 403 with no requests left asks j3 to wait until the reset`() {
    val reset = (now + 5 * 60_000) / 1000
    val base = serve { exchange ->
      exchange.responseHeaders.add("x-ratelimit-remaining", "0")
      exchange.responseHeaders.add("x-ratelimit-reset", reset.toString())
      body(exchange, 403, "{\"message\":\"API rate limit exceeded\"}")
    }
    assertEquals(Look.Wait(5), look(base))
  }

  @Test
  fun `a 403 with requests left is a failure`() {
    val base = serve { exchange ->
      exchange.responseHeaders.add("x-ratelimit-remaining", "10")
      exchange.responseHeaders.add("x-ratelimit-reset", "1")
      body(exchange, 403, "no")
    }
    assertEquals(Look.Failed("github.com"), look(base))
  }

  @Test
  fun `a body over 1 MB is a failure`() {
    assertEquals(Look.Failed("github.com"), look(serve { body(it, 200, "x".repeat((1 shl 20) + 1)) }))
  }

  @Test
  fun `a server that answers after 11 s is a failure within 10_5 s`() {
    val base = serve { exchange ->
      Thread.sleep(11_000)
      body(exchange, 200, answerOf(tag = "v0.1.4"))
    }
    val start = System.nanoTime()
    assertEquals(Look.Failed("github.com"), look(base))
    val took = (System.nanoTime() - start) / 1_000_000
    assertTrue(took < 10_500, "took $took ms")
  }

  @Test
  fun `a move to another host is a failure`() {
    val base = serve { exchange ->
      exchange.responseHeaders.add("Location", "http://localhost:1/repos/d1m1tr1/j3/releases/latest")
      exchange.sendResponseHeaders(302, -1)
    }
    assertEquals(Look.Failed("github.com"), look(base))
    assertEquals(1, heard.size)
  }

  @Test
  fun `the request is one plain GET with j3 as its only name`() {
    look(serve { body(it, 200, answerOf()) })
    val headers = heard.single()
    assertEquals(listOf("j3"), headers["user-agent"])
    assertEquals(listOf("application/vnd.github+json"), headers["accept"])
    assertTrue("cookie" !in headers, headers.toString())
    assertTrue("authorization" !in headers, headers.toString())
  }

  @Test
  fun `with no version of its own j3 asks nothing`() {
    val base = serve { body(it, 200, answerOf(tag = "v9.9.9")) }
    assertEquals(Look.OwnUnknown, look(base, own = null))
    assertTrue(heard.isEmpty())
  }

  @Test
  fun `the minutes to wait are at least one, and only for a refusal with no requests left`() {
    assertEquals(1, waitMinutes(Fetched.Refused(429, "0", ((now + 5_000) / 1000).toString()), now))
    assertEquals(null, waitMinutes(Fetched.Refused(404, "0", "1"), now))
    assertEquals(null, waitMinutes(Fetched.Refused(403, "0", "soon"), now))
    assertEquals(null, waitMinutes(Fetched.Refused(403, null, "1"), now))
  }

  @Test
  fun `Codex on 753fc2839e96 - a reset far ahead or past the numbers is a failure, not a wait cut short`() {
    assertEquals(null, waitMinutes(Fetched.Refused(403, "0", Long.MAX_VALUE.toString()), now))
    assertEquals(null, waitMinutes(Fetched.Refused(403, "0", ((now + 8L * 24 * 3_600_000) / 1000).toString()), now))
    assertEquals(48 * 60, waitMinutes(Fetched.Refused(403, "0", ((now + 48L * 3_600_000) / 1000).toString()), now))
  }
}
