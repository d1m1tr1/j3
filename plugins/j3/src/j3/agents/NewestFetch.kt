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

/** What a GET gave, with what a refusal says of the limit of requests: for a look that tells a wait from a failure. */
sealed interface Fetched {
  data class Body(val text: String) : Fetched
  /** An answer that is not 200: its [code], and the headers `x-ratelimit-remaining` and `x-ratelimit-reset` only. */
  data class Refused(val code: Int, val remaining: String?, val reset: String?) : Fetched
  data class Failed(val host: String) : Fetched
}

/**
 * One plain GET of an address: `https` only (`http` too with [requireHttps] off, for a test's server), no cookie,
 * the headers `Accept` ([accept]) and `User-Agent: j3` only, a move only to the same host and two at most, [timeoutMs] for all
 * of it, [maxBytes] at most.
 */
class NewestFetch(
  private val requireHttps: Boolean = true, private val timeoutMs: Long = 5_000, private val maxBytes: Int = 256 * 1024,
  private val accept: String = "text/plain, application/json",
) {
  // No cookie handler, so no cookie is kept or sent; moves are followed by hand, to check each address.
  private val client: HttpClient = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofMillis(timeoutMs)).build()

  suspend fun get(address: String): Answer = when (val got = fetch(address)) {
    is Fetched.Body -> Answer.Body(got.text)
    is Fetched.Refused -> Answer.Failed(hostOf(address).orEmpty())
    is Fetched.Failed -> Answer.Failed(got.host)
  }

  /** The same GET, with a refusal told apart from a failure. */
  suspend fun fetch(address: String): Fetched {
    val host = hostOf(address).orEmpty()
    return withTimeoutOrNull(timeoutMs) { runInterruptible(Dispatchers.IO) { getNow(address, host) } } ?: Fetched.Failed(host)
  }

  private fun allowed(address: String): Boolean {
    val uri = runCatching { URI(address) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase() ?: return false
    if (uri.host.isNullOrEmpty() || uri.rawUserInfo != null) return false
    return scheme == "https" || (!requireHttps && scheme == "http")
  }

  private fun getNow(first: String, host: String): Fetched {
    var address = first
    repeat(MOVES_MAX + 1) {
      if (!allowed(address)) return Fetched.Failed(host)
      val request = HttpRequest.newBuilder(URI(address)).timeout(Duration.ofMillis(timeoutMs)).GET()
        .header("Accept", accept)
        .header("User-Agent", "j3")
        .build()
      val response = try {
        client.send(request, HttpResponse.BodyHandlers.ofInputStream())
      }
      catch (e: InterruptedException) {
        throw e
      }
      catch (_: Exception) {
        return Fetched.Failed(host)
      }
      response.body().use { body ->
        val code = response.statusCode()
        if (code in 300..399) {
          val where = response.headers().firstValue("Location").orElse(null) ?: return Fetched.Failed(host)
          address = runCatching { URI(address).resolve(where).toString() }.getOrNull() ?: return Fetched.Failed(host)
          // A move to another host is not followed: j3 says which host it asks.
          if (hostOf(address) != host) return Fetched.Failed(host)
          return@repeat
        }
        if (code != 200) {
          val headers = response.headers()
          return Fetched.Refused(code, headers.firstValue("x-ratelimit-remaining").orElse(null)?.take(20), headers.firstValue("x-ratelimit-reset").orElse(null)?.take(20))
        }
        if (response.headers().firstValueAsLong("Content-Length").orElse(-1) > maxBytes) return Fetched.Failed(host)
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        try {
          while (true) {
            // A read that does not end on an interrupt must not outlive the look.
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val read = body.read(buffer)
            if (read < 0) break
            bytes.write(buffer, 0, read)
            if (bytes.size() > maxBytes) return Fetched.Failed(host)
          }
        }
        catch (e: java.io.InterruptedIOException) {
          throw e
        }
        catch (_: java.io.IOException) {
          return Fetched.Failed(host)
        }
        return Fetched.Body(bytes.toString(Charsets.UTF_8))
      }
    }
    return Fetched.Failed(host)
  }

  private companion object {
    const val MOVES_MAX = 2

    fun hostOf(address: String): String? = runCatching { URI(address).host?.lowercase() }.getOrNull()
  }
}
