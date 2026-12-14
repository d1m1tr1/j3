package j3.agents

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/*
 * One look online for the newest version of an agent (spec 2026-12-11, "The look online"): one plain GET with no
 * cookie, no account, no version and no id. The body is given to the caller only, and never logged.
 */

/** What a look gave: the [text] of the answer, or a failure at [host]. */
sealed interface Answer {
  data class Body(val text: String) : Answer
  data class Failed(val host: String) : Answer
}

/**
 * One plain GET of an address: `https` only (`http` too with [requireHttps] off, for a test's server), no cookie,
 * the headers `Accept` and `User-Agent: j3` only, a move only to the same host and two at most, [timeoutMs] for all
 * of it, [maxBytes] at most.
 */
class NewestFetch(private val requireHttps: Boolean = true, private val timeoutMs: Long = 5_000, private val maxBytes: Int = 256 * 1024) {
  // No cookie handler, so no cookie is kept or sent; moves are followed by hand, to check each address.
  private val client: HttpClient = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofMillis(timeoutMs)).build()

  suspend fun get(address: String): Answer {
    val host = hostOf(address).orEmpty()
    return withTimeoutOrNull(timeoutMs) { runInterruptible(Dispatchers.IO) { getNow(address, host) } } ?: Answer.Failed(host)
  }

  private fun allowed(address: String): Boolean {
    val uri = runCatching { URI(address) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase() ?: return false
    if (uri.host.isNullOrEmpty() || uri.rawUserInfo != null) return false
    return scheme == "https" || (!requireHttps && scheme == "http")
  }

  private fun getNow(first: String, host: String): Answer {
    var address = first
    repeat(MOVES_MAX + 1) {
      if (!allowed(address)) return Answer.Failed(host)
      val request = HttpRequest.newBuilder(URI(address)).timeout(Duration.ofMillis(timeoutMs)).GET()
        .header("Accept", "text/plain, application/json")
        .header("User-Agent", "j3")
        .build()
      val response = try {
        client.send(request, HttpResponse.BodyHandlers.ofInputStream())
      }
      catch (e: InterruptedException) {
        throw e
      }
      catch (_: Exception) {
        return Answer.Failed(host)
      }
      response.body().use { body ->
        val code = response.statusCode()
        if (code in 300..399) {
          val where = response.headers().firstValue("Location").orElse(null) ?: return Answer.Failed(host)
          address = runCatching { URI(address).resolve(where).toString() }.getOrNull() ?: return Answer.Failed(host)
          // A move to another host is not followed: j3 says which host it asks.
          if (hostOf(address) != host) return Answer.Failed(host)
          return@repeat
        }
        if (code != 200) return Answer.Failed(host)
        if (response.headers().firstValueAsLong("Content-Length").orElse(-1) > maxBytes) return Answer.Failed(host)
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        try {
          while (true) {
            // A read that does not end on an interrupt must not outlive the look.
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val read = body.read(buffer)
            if (read < 0) break
            bytes.write(buffer, 0, read)
            if (bytes.size() > maxBytes) return Answer.Failed(host)
          }
        }
        catch (e: java.io.InterruptedIOException) {
          throw e
        }
        catch (_: java.io.IOException) {
          return Answer.Failed(host)
        }
        return Answer.Body(bytes.toString(Charsets.UTF_8))
      }
    }
    return Answer.Failed(host)
  }

  private companion object {
    const val MOVES_MAX = 2

    fun hostOf(address: String): String? = runCatching { URI(address).host?.lowercase() }.getOrNull()
  }
}
