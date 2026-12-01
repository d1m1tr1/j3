package j3.ui.chat

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** What a fetch of a picture gave: its bytes and kind, or why there are none, in words for the card. */
sealed interface Fetched {
  class Picture(val bytes: ByteArray, val type: PictureType) : Fetched
  data class Failed(val why: String) : Fetched
}

/** Whether a picture may be fetched from [url]: `https` only; with [requireHttps] off (a test's stand-in server), `http` too. */
fun fetchable(url: String, requireHttps: Boolean = true): Boolean {
  val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
  val scheme = uri.scheme?.lowercase() ?: return false
  if (uri.host.isNullOrEmpty() || uri.rawUserInfo != null) return false
  return scheme == "https" || (!requireHttps && scheme == "http")
}

/**
 * Fetches one picture, and only when the user asked for it or for its host. `https` only, with no cookie and no
 * referrer; at most [maxBytes] and [timeoutMs] for all of it; only a picture's types, read from the answer and from
 * the bytes themselves; a move to another address only when that address may be fetched too, three at most.
 */
class PictureFetch(
  private val requireHttps: Boolean = true,
  private val maxBytes: Int = PICTURE_MAX_BYTES,
  private val timeoutMs: Long = 10_000,
) {
  // No cookie handler, so no cookie is kept or sent; moves are followed by hand, to check each address.
  private val client: HttpClient = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofMillis(timeoutMs)).build()

  suspend fun fetch(url: String): Fetched =
    withTimeoutOrNull(timeoutMs) { runInterruptible(Dispatchers.IO) { fetchNow(url) } } ?: Fetched.Failed("it took longer than ${timeoutMs / 1000} s")

  private fun fetchNow(first: String): Fetched {
    var url = first
    val host = runCatching { URI(first).host?.lowercase() }.getOrNull()
    repeat(MOVES_MAX + 1) {
      if (!fetchable(url, requireHttps)) return Fetched.Failed("only https pictures are fetched")
      val request = HttpRequest.newBuilder(URI(url)).timeout(Duration.ofMillis(timeoutMs)).GET()
        .header("Accept", "image/png,image/jpeg,image/gif,image/webp,image/svg+xml")
        .header("User-Agent", "j3")
        .build()
      val response = try {
        client.send(request, HttpResponse.BodyHandlers.ofInputStream())
      }
      catch (e: InterruptedException) {
        throw e
      }
      catch (e: Exception) {
        return Fetched.Failed("the server could not be reached")
      }
      response.body().use { body ->
        val code = response.statusCode()
        if (code in 300..399) {
          val where = response.headers().firstValue("Location").orElse(null) ?: return Fetched.Failed("the server answered $code")
          url = runCatching { URI(url).resolve(where).toString() }.getOrNull() ?: return Fetched.Failed("the server sent an odd address")
          // The user agreed to this host, not to wherever it points: a move to another host is not followed.
          if (runCatching { URI(url).host?.lowercase() }.getOrNull() != host) return Fetched.Failed("the server moved it to another host")
          return@repeat
        }
        if (code != 200) return Fetched.Failed("the server answered $code")
        val type = response.headers().firstValue("Content-Type").orElse("").substringBefore(';').trim().lowercase()
        if (type !in PICTURE_TYPES) return Fetched.Failed("it is not a picture")
        val said = response.headers().firstValueAsLong("Content-Length").orElse(-1)
        if (said > maxBytes) return Fetched.Failed("it is larger than ${maxBytes / 1024 / 1024} MB")
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        try {
          while (true) {
            val read = body.read(buffer)
            if (read < 0) break
            bytes.write(buffer, 0, read)
            if (bytes.size() > maxBytes) return Fetched.Failed("it is larger than ${maxBytes / 1024 / 1024} MB")
          }
        }
        catch (e: java.io.InterruptedIOException) {
          throw e
        }
        catch (e: java.io.IOException) {
          return Fetched.Failed("the answer broke off")
        }
        val all = bytes.toByteArray()
        if (said >= 0 && all.size.toLong() != said) return Fetched.Failed("the answer broke off")
        val kind = pictureType(all) ?: return Fetched.Failed("it is not a picture")
        return Fetched.Picture(all, kind)
      }
    }
    return Fetched.Failed("the server moved it too often")
  }

  private companion object {
    const val MOVES_MAX = 3
    val PICTURE_TYPES = setOf("image/png", "image/jpeg", "image/jpg", "image/gif", "image/webp", "image/svg+xml")
  }
}
