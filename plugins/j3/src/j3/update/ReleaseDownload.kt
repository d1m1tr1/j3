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

/** The words when the free room of Downloads cannot be read. */
const val ROOM_UNKNOWN: String = "j3 could not read how much room there is in Downloads."

/** Room that must be left on the disk beside the file. */
const val ROOM_SPARE: Long = 64L * 1024 * 1024

/** A size in MB as the drawing writes it: bytes / 1,000,000, rounded down. */
fun megabytes(bytes: Long): Long = bytes / 1_000_000

/** Calls made 5: the words when the disk of Downloads has not room for [size] bytes of j3 [version]. */
fun noRoomWords(version: String, size: Long): String = "There is not room for j3 $version in Downloads: it needs ${megabytes(size)} MB."

/** How a download ended. */
sealed interface Downloaded {
  /**
   * The [part] that j3 made and wrote, its hash, and [own], j3's hold on it: null when the disk gives no key. The one
   * that gets [own] must close it when the part is placed or deleted.
   */
  data class Done(val part: Path, val sha256: String, val own: OwnFile? = null) : Downloaded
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
  private fun open(first: String, stream: AtomicReference<InputStream?>, last: AtomicLong, idle: AtomicBoolean): HttpResponse<InputStream>? {
    var address = first
    repeat(MOVES_MAX + 1) {
      if (idle.get()) return null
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
      // An answer is a sign of life; a watch that ended meanwhile closes this answer too.
      last.set(System.nanoTime())
      if (idle.get()) {
        response.body().close()
        return null
      }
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

  /** The text of [asset], a `.sha256` file: exactly its size and [max] bytes at most, through the same rules as a download; null for anything else. */
  suspend fun text(asset: Asset, max: Int = 1024): String? {
    if (asset.size > max || !firstAllowed(asset.url)) return null
    val stream = AtomicReference<InputStream?>()
    val last = AtomicLong(System.nanoTime())
    val idle = AtomicBoolean()
    return withStream(stream, last, idle) {
      val response = open(asset.url, stream, last, idle) ?: return@withStream null
      response.body().use { body ->
        val bytes = body.readNBytes(max + 1)
        bytes.takeIf { it.size.toLong() == asset.size }?.toString(Charsets.UTF_8)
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
              // No byte and no answer for too long: the whole download ends. Each answer that comes later is closed too.
              if (idle.get() || (System.nanoTime() - last.get()) / 1_000_000 > idleMs) {
                idle.set(true)
                runCatching { stream.get()?.close() }
              }
            }
          }
          finally {
            // A stop: a read that waits on the server ends now.
            runCatching { stream.get()?.close() }
          }
        }
        try {
          runInterruptible { read() }.takeUnless { idle.get() }
        }
        catch (e: IOException) {
          null
        }
        finally {
          watch.cancel()
        }
      }
    }

  /**
   * Downloads [asset] of j3 [version] to `<name>.part` in [folder] (the Downloads folder). [progress] gets the bytes so
   * far. Returns on a stop with the `.part` deleted; each failure deletes it too.
   */
  suspend fun get(asset: Asset, version: String, folder: Path, name: String, progress: (Long) -> Unit): Downloaded {
    if (name.isEmpty() || name.any { it == '/' || it == '\\' || it.isISOControl() } || name.startsWith(".")) return Downloaded.Failed(DOWNLOADS_NOT_WRITTEN)
    val real = withContext(Dispatchers.IO) { runCatching { folder.toRealPath() }.getOrNull() } ?: return Downloaded.Failed(DOWNLOADS_NOT_WRITTEN)
    val free = withContext(Dispatchers.IO) { runCatching { room(real) }.getOrNull() } ?: return Downloaded.Failed(ROOM_UNKNOWN)
    if (free < asset.size + ROOM_SPARE) return Downloaded.Failed(noRoomWords(version, asset.size))
    if (!firstAllowed(asset.url)) return Downloaded.Failed(DOWNLOAD_STOPPED)
    val part = real.resolve("$name.part")
    if (part.parent != real) return Downloaded.Failed(DOWNLOADS_NOT_WRITTEN)
    var made: FileChannel? = null
    var own: OwnFile? = null
    var kept = false
    try {
      // Made, and kept open, in one step with the cleanup's: a stop right after it still deletes it.
      // Set inside the block: a stop as it returns still finds them for the cleanup.
      val making = withContext(NonCancellable + Dispatchers.IO) {
        makePart(part).also { result ->
          made = result.getOrNull()
          if (made != null) own = OwnFile.open(part)
        }
      }
      making.exceptionOrNull()?.let { return Downloaded.Failed(it.message ?: DOWNLOADS_NOT_WRITTEN) }
      if (own == null) return Downloaded.Failed(DOWNLOADS_NOT_WRITTEN)
      val stream = AtomicReference<InputStream?>()
      val last = AtomicLong(System.nanoTime())
      val idle = AtomicBoolean()
      val channel = made!!
      val got = withStream(stream, last, idle) { copy(asset, channel, stream, last, idle, progress) }
      kotlin.coroutines.coroutineContext.ensureActive()
      val result = (got ?: Downloaded.Failed(DOWNLOAD_STOPPED)).let { if (it is Downloaded.Done) it.copy(part = part, own = own) else it }
      kept = result is Downloaded.Done
      return result
    }
    finally {
      withContext(NonCancellable + Dispatchers.IO) {
        runCatching { made?.close() }
        // Only the file that j3 made: one put in its place meanwhile is not deleted. It is deleted before it is let go.
        if (!kept) {
          deleteIfOurs(part, own)
          own?.close()
        }
        // A part that is kept stays held: the hold goes to the caller with it.
      }
    }
  }

  /**
   * Makes the empty `.part` with `CREATE_NEW`, owner-only where the disk knows owners, never through a link, and keeps
   * it open: the bytes go into the file that was made, whatever is put at its name later. A failure's message is its words.
   */
  private fun makePart(part: Path): Result<FileChannel> = try {
    // An old part of the same name is taken away only when it is a plain file, not a link.
    if (Files.exists(part, LinkOption.NOFOLLOW_LINKS)) {
      if (Files.isSymbolicLink(part) || !Files.isRegularFile(part, LinkOption.NOFOLLOW_LINKS)) throw IOException("not a plain file")
      Files.delete(part)
    }
    val options = mutableSetOf<java.nio.file.OpenOption>(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)
    // Keep the new Windows file at this name until the separate hold has captured its identity.
    if (currentOs() == Os.WINDOWS) options.add(com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE)
    val posix = part.fileSystem.supportedFileAttributeViews().contains("posix")
    val made = if (posix) FileChannel.open(part, options, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))) else FileChannel.open(part, options)
    if (currentOs() == Os.WINDOWS && j3.knowsOwners(part)) {
      try {
        j3.keepForOwner(part, j3.OwnKind.FILE, j3.WindowsOwnerDisk, admins = true)
      }
      catch (e: IOException) {
        // Empty still, and nobody can have put another file at its name.
        made.close()
        runCatching { Files.deleteIfExists(part) }
        throw e
      }
    }
    Result.success(made)
  }
  catch (_: AccessDeniedException) {
    Result.failure(IOException(DOWNLOADS_REFUSED))
  }
  catch (_: UnsupportedOperationException) {
    Result.failure(IOException(DOWNLOADS_NOT_WRITTEN))
  }
  catch (_: IOException) {
    Result.failure(IOException(DOWNLOADS_NOT_WRITTEN))
  }

  /** The bytes of [asset] into [out], the `.part` that was made, hashed on the way: exactly its size, or a failure. */
  private fun copy(asset: Asset, out: FileChannel, stream: AtomicReference<InputStream?>, last: AtomicLong, idle: AtomicBoolean, progress: (Long) -> Unit): Downloaded {
    val response = open(asset.url, stream, last, idle) ?: return Downloaded.Failed(DOWNLOAD_STOPPED)
    val length = response.headers().firstValueAsLong("Content-Length").orElse(-1)
    if (length >= 0 && length != asset.size) {
      response.body().close()
      return Downloaded.Failed(DOWNLOAD_STOPPED)
    }
    val digest = MessageDigest.getInstance("SHA-256")
    var total = 0L
    response.body().use { body ->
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
    if (total != asset.size) return Downloaded.Failed(DOWNLOAD_STOPPED)
    return Downloaded.Done(Path.of(""), digest.digest().joinToString("") { "%02x".format(it) })
  }

  private companion object {
    const val MOVES_MAX = 5
  }
}

/** What the disk calls the file at [path] itself, not through a link; null when it cannot say. */
internal fun fileKeyOf(path: Path): Any? = lookup {
  val attributes = Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
  if (!attributes.isRegularFile) null else downloadKey(path, attributes.fileKey(), currentOs() == Os.WINDOWS, ::windowsFileKey)
}

private inline fun <T> lookup(read: () -> T?): T? = try {
  read()
}
catch (_: UnsupportedOperationException) {
  null
}
catch (_: IOException) {
  null
}
catch (_: SecurityException) {
  null
}

internal fun downloadKey(path: Path, basic: Any?, windows: Boolean, nativeKey: (Path) -> Any?): Any? =
  basic ?: if (windows) nativeKey(path) else null

/**
 * A file that j3 made, by its [key] ([fileKeyOf]), and held open by [channel] from when j3 made it. Linux gives the key
 * of a file that is deleted and closed to the next new file at once. While j3 holds the file, its key goes to no other
 * file. [keyOf] reads the key of a path. Nothing is read or written through [channel]: an interrupt of a write does
 * not close it.
 */
class OwnFile private constructor(private val channel: FileChannel, private val key: Any, private val keyOf: (Path) -> Any?) : AutoCloseable {
  /** Whether j3 still holds the file. */
  internal val held: Boolean get() = channel.isOpen

  /** Whether [path] is this file itself, not a link and not a file put in its place. False when j3 holds it no more. */
  fun isAt(path: Path): Boolean = channel.isOpen && lookup {
    Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && keyOf(path) == key
  } == true

  /** Lets the file go. After this, [isAt] is false. */
  override fun close() {
    runCatching { channel.close() }
  }

  internal companion object {
    /** The hold of the file that j3 just made at [path], not through a link; null when the disk gives no key or it cannot be opened. */
    fun open(path: Path, keyOf: (Path) -> Any? = ::fileKeyOf): OwnFile? {
      val channel = lookup { FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS) } ?: return null
      var own: OwnFile? = null
      try {
        val key = lookup { keyOf(path) } ?: return null
        own = OwnFile(channel, key, keyOf)
        return own
      }
      finally {
        if (own == null) runCatching { channel.close() }
      }
    }
  }
}

/** Deletes [path] only when it is still the file [own] and a plain file. */
internal fun deleteIfOurs(path: Path, own: OwnFile?) {
  if (own == null || !own.isAt(path)) return
  runCatching { Files.delete(path) }
}
