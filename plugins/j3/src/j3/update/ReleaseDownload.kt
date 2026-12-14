package j3.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/*
 * The download of a new version of j3 (issue #18, plan "Calls made" 4 to 6): to a `.part` file in Downloads, from
 * GitHub's hosts only, exactly the size GitHub named, with its SHA-256 worked out on the way. The final name is given
 * only after the proofs ([J3Updates]).
 */

/** GitHub's hosts that a download may move to. */
val GITHUB_DOWNLOAD_HOSTS: Set<String> = setOf("github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com")

/** Each first address of a file of j3's releases starts with this path. */
const val RELEASE_DOWNLOAD_PATH: String = "/d1m1tr1/j3/releases/download/"

/** The words of a download that stopped (drawing frame 7). */
const val DOWNLOAD_STOPPED: String = "The download stopped: github.com did not answer."

/** The words when macOS refused a write to Downloads (ruling 1). */
const val DOWNLOADS_REFUSED: String = "macOS did not let j3 write to Downloads."

/** The words for any other write that did not succeed. */
const val DOWNLOADS_NOT_WRITTEN: String = "j3 could not write to Downloads."

/** Room that must be left on the disk beside the file. */
const val ROOM_SPARE: Long = 64L * 1024 * 1024

/** A size in MB as the drawing writes it: bytes / 1,000,000, rounded down. */
fun megabytes(bytes: Long): Long = bytes / 1_000_000

/** Calls made 5: the words when the disk of Downloads has not room for [size] bytes of j3 [version]. */
fun noRoomWords(version: String, size: Long): String = "There is not room for j3 $version in Downloads: it needs ${megabytes(size)} MB."

/** How a download ended. */
sealed interface Downloaded {
  data class Done(val part: Path, val sha256: String) : Downloaded
  data class Failed(val words: String) : Downloaded
  data object Stopped : Downloaded
}

private val SUM_LINE = Regex("([0-9a-fA-F]{64})(?: \\*|  )(.+)")

/** The `.sha256` asset's text: its 64 hex for [fileName], in small letters, or null. One line only, as the release workflow writes it. */
fun sha256Line(text: String, fileName: String): String? {
  val lines = text.lines().map { it.trimEnd('\r') }.filter { it.isNotBlank() }
  val found = lines.singleOrNull()?.let { SUM_LINE.matchEntire(it) } ?: return null
  return found.groupValues[1].lowercase().takeIf { found.groupValues[2] == fileName }
}

/**
 * Calls made 4 to 6. [hosts] are the hosts a move may go to, [firstHost] the host of the first address; [room] gives the
 * free room of a folder's disk; [idleMs] is how long the server may send nothing. Each request goes off the UI thread.
 */
class ReleaseDownload(
  private val requireHttps: Boolean = true, private val hosts: Set<String> = GITHUB_DOWNLOAD_HOSTS, private val idleMs: Long = 60_000,
  private val firstHost: String = "github.com", private val room: (Path) -> Long = { Files.getFileStore(it).usableSpace },
) {
  // No cookie handler, so no cookie is kept or sent; moves are followed by hand, to check each address.
  private val client: HttpClient = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofMillis(minOf(idleMs, 30_000))).build()

  private fun allowedScheme(uri: URI): Boolean {
    val scheme = uri.scheme?.lowercase() ?: return false
    return scheme == "https" || (!requireHttps && scheme == "http")
  }

  /** Whether [address] may be asked: an allowed scheme, no account in it, a host of [allowed]. */
  private fun allowed(address: String, allowed: Set<String>): Boolean {
    val uri = runCatching { URI(address) }.getOrNull() ?: return false
    if (!allowedScheme(uri) || uri.rawUserInfo != null) return false
    return uri.host?.lowercase() in allowed
  }

  /** The first address of an asset: on [firstHost], under the releases of j3. */
  private fun firstAllowed(address: String): Boolean {
    if (!allowed(address, setOf(firstHost))) return false
    val path = runCatching { URI(address).normalize().rawPath }.getOrNull() ?: return false
    return path.startsWith(RELEASE_DOWNLOAD_PATH) && ".." !in path
  }

  /**
   * Opens [first] and follows at most five moves to [hosts]: the answer of 200, or null. [stream] holds its body as soon
   * as it is there, so that a stop can close it.
   */
  private fun open(first: String, stream: AtomicReference<InputStream?>): HttpResponse<InputStream>? {
    var address = first
    repeat(MOVES_MAX + 1) {
      if (address != first && !allowed(address, hosts)) return null
      val request = HttpRequest.newBuilder(URI(address)).timeout(Duration.ofMillis(idleMs)).GET().header("User-Agent", "j3").build()
      val response = try {
        client.send(request, HttpResponse.BodyHandlers.ofInputStream())
      }
      catch (e: InterruptedException) {
        throw e
      }
      catch (_: Exception) {
        return null
      }
      stream.set(response.body())
      val code = response.statusCode()
      if (code in 300..399) {
        response.body().close()
        val where = response.headers().firstValue("Location").orElse(null) ?: return null
        address = runCatching { URI(address).resolve(where).toString() }.getOrNull() ?: return null
        return@repeat
      }
      if (code != 200) {
        response.body().close()
        return null
      }
      return response
    }
    return null
  }

  /** The text of [asset], a `.sha256` file: [max] bytes at most, through the same rules as a download; null for anything else. */
  suspend fun text(asset: Asset, max: Int = 1024): String? {
    if (asset.size > max || !firstAllowed(asset.url)) return null
    val stream = AtomicReference<InputStream?>()
    return withStream(stream) {
      val response = open(asset.url, stream) ?: return@withStream null
      response.body().use { body ->
        val bytes = body.readNBytes(max + 1)
        bytes.takeIf { it.size <= max }?.toString(Charsets.UTF_8)
      }
    }
  }

  /** Runs [read] off the UI thread; a stop, or [idleMs] with no byte read, closes [stream]. Null after a stop of time. */
  private suspend fun <T> withStream(stream: AtomicReference<InputStream?>, last: AtomicLong = AtomicLong(System.nanoTime()), idle: AtomicBoolean = AtomicBoolean(), read: () -> T): T? =
    withContext(Dispatchers.IO) {
      coroutineScope {
        val watch = launch {
          try {
            while (true) {
              delay((idleMs / 4).coerceIn(10, 1_000))
              if ((System.nanoTime() - last.get()) / 1_000_000 > idleMs) {
                idle.set(true)
                break
              }
            }
          }
          finally {
            // A stop, or no byte for too long: a read that waits on the server ends now.
            if (idle.get() || !isActive()) runCatching { stream.get()?.close() }
          }
        }
        try {
          runInterruptible { read() }
        }
        catch (e: IOException) {
          null
        }
        finally {
          watch.cancel()
        }
      }
    }

  private fun kotlinx.coroutines.CoroutineScope.isActive(): Boolean = coroutineContext[kotlinx.coroutines.Job]?.isActive == true

  /**
   * Downloads [asset] of j3 [version] to `<name>.part` in [folder] (the Downloads folder). [progress] gets the bytes so
   * far. Returns on a stop with the `.part` deleted; each failure deletes it too.
   */
  suspend fun get(asset: Asset, version: String, folder: Path, name: String, progress: (Long) -> Unit): Downloaded {
    if (name.isEmpty() || name.any { it == '/' || it == '\\' || it.isISOControl() } || name.startsWith(".")) return Downloaded.Failed(DOWNLOADS_NOT_WRITTEN)
    val real = withContext(Dispatchers.IO) { runCatching { folder.toRealPath() }.getOrNull() } ?: return Downloaded.Failed(DOWNLOADS_NOT_WRITTEN)
    val free = withContext(Dispatchers.IO) { runCatching { room(real) }.getOrNull() }
    if (free == null || free < asset.size + ROOM_SPARE) return Downloaded.Failed(noRoomWords(version, asset.size))
    if (!firstAllowed(asset.url)) return Downloaded.Failed(DOWNLOAD_STOPPED)
    val part = real.resolve("$name.part")
    if (part.parent != real) return Downloaded.Failed(DOWNLOADS_NOT_WRITTEN)
    val made = withContext(Dispatchers.IO) { makePart(part) }
    if (made != null) return Downloaded.Failed(made)
    var kept = false
    try {
      val stream = AtomicReference<InputStream?>()
      val last = AtomicLong(System.nanoTime())
      val idle = AtomicBoolean()
      val got = withStream(stream, last, idle) { copy(asset, part, stream, last, progress) }
      kotlin.coroutines.coroutineContext.ensureActive()
      val result = got ?: Downloaded.Failed(DOWNLOAD_STOPPED)
      kept = result is Downloaded.Done
      return result
    }
    finally {
      if (!kept) withContext(NonCancellable + Dispatchers.IO) { runCatching { Files.deleteIfExists(part) } }
    }
  }

  /** Makes the empty `.part`, owner-only, never through a link. Null when it is made, else the words of the failure. */
  private fun makePart(part: Path): String? = try {
    // An old part of the same name is taken away only when it is a plain file, not a link.
    if (Files.exists(part, LinkOption.NOFOLLOW_LINKS)) {
      if (Files.isSymbolicLink(part) || !Files.isRegularFile(part, LinkOption.NOFOLLOW_LINKS)) throw IOException("not a plain file")
      Files.delete(part)
    }
    val posix = part.fileSystem.supportedFileAttributeViews().contains("posix")
    if (posix) Files.createFile(part, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))) else Files.createFile(part)
    null
  }
  catch (_: AccessDeniedException) {
    DOWNLOADS_REFUSED
  }
  catch (_: IOException) {
    DOWNLOADS_NOT_WRITTEN
  }

  /** The bytes of [asset] into [part], hashed on the way: exactly its size, or a failure. */
  private fun copy(asset: Asset, part: Path, stream: AtomicReference<InputStream?>, last: AtomicLong, progress: (Long) -> Unit): Downloaded {
    val response = open(asset.url, stream) ?: return Downloaded.Failed(DOWNLOAD_STOPPED)
    val length = response.headers().firstValueAsLong("Content-Length").orElse(-1)
    if (length >= 0 && length != asset.size) {
      response.body().close()
      return Downloaded.Failed(DOWNLOAD_STOPPED)
    }
    val digest = MessageDigest.getInstance("SHA-256")
    var total = 0L
    response.body().use { body ->
      FileChannel.open(part, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS).use { out ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
          if (Thread.currentThread().isInterrupted) throw InterruptedException()
          val read = body.read(buffer)
          if (read < 0) break
          last.set(System.nanoTime())
          total += read
          if (total > asset.size) return Downloaded.Failed(DOWNLOAD_STOPPED)
          digest.update(buffer, 0, read)
          val chunk = ByteBuffer.wrap(buffer, 0, read)
          while (chunk.hasRemaining()) out.write(chunk)
          progress(total)
        }
        out.force(true)
      }
    }
    if (total != asset.size) return Downloaded.Failed(DOWNLOAD_STOPPED)
    return Downloaded.Done(part, digest.digest().joinToString("") { "%02x".format(it) })
  }

  private companion object {
    const val MOVES_MAX = 5
  }
}
