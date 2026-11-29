package j3.review

import j3.J3Paths
import j3.changes.blobId
import j3.changes.linkPlace
import j3.changes.readInside
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.exists
import kotlin.io.path.readText

/**
 * The changed files that the user marked as viewed, per thread, in `<root>/<threadId>/viewed.json`: each path of
 * the thread's folder with the [fingerprint] the file had when it was marked. A mark is the thread's own: two
 * threads in one folder do not share marks. Kept on disk because a review often spans a restart.
 */
class ViewedMarks(private val root: Path = J3Paths.threads()) {
  private val serializer = MapSerializer(String.serializer(), String.serializer())
  private val _revision = MutableStateFlow(0L)

  /** Goes up by one on every change to any thread's marks. */
  val revision: StateFlow<Long> = _revision

  /** The marks of the thread: path to fingerprint. */
  @Synchronized
  fun marks(threadId: String): Map<String, String> {
    val file = file(threadId)
    if (!file.exists()) return emptyMap()
    return try {
      Json.decodeFromString(serializer, file.readText())
    }
    catch (_: Exception) {
      emptyMap()
    }
  }

  @Synchronized
  fun mark(threadId: String, path: String, fingerprint: String) {
    val current = marks(threadId)
    if (current[path] != fingerprint) write(threadId, current + (path to fingerprint))
  }

  @Synchronized
  fun unmark(threadId: String, path: String) {
    val current = marks(threadId)
    if (path in current) write(threadId, current - path)
  }

  /** Deletes every mark of the thread whose path is not in [still]. */
  @Synchronized
  fun keep(threadId: String, still: Set<String>) {
    val current = marks(threadId)
    val kept = current.filterKeys { it in still }
    if (kept.size != current.size) write(threadId, kept)
  }

  private fun file(threadId: String): Path = root.resolve(threadId).resolve("viewed.json")

  private fun write(threadId: String, marks: Map<String, String>) {
    val file = file(threadId)
    Files.createDirectories(file.parent)
    val temp = file.resolveSibling("viewed.json.tmp")
    Files.writeString(temp, Json.encodeToString(serializer, marks))
    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    _revision.update { it + 1 }
  }
}

/** The fingerprint of a file that is not there. */
const val FINGERPRINT_DELETED = "deleted"

/** An id of the length of the ids that fingerprints are made in. */
private val LIKE = "0".repeat(40)

/**
 * What the file at git's [path] in [folder] is now, as a short text that changes when its bytes change: the id of
 * its bytes. A link is not followed: its fingerprint is the place it names. A file that is gone is
 * [FINGERPRINT_DELETED]. Null when the file cannot be read: such a file cannot be marked. Reads the file: not for
 * the UI thread.
 */
fun fingerprint(folder: Path, path: String): String? {
  linkPlace(folder, path)?.let { return "link $it" }
  return try {
    readInside(folder, path) { blobId(it, LIKE) }
  }
  catch (_: NoSuchFileException) {
    // Nothing of that name, or something that is no plain file.
    try {
      if (Files.notExists(folder.resolve(path), LinkOption.NOFOLLOW_LINKS)) FINGERPRINT_DELETED else null
    }
    catch (_: java.nio.file.InvalidPathException) {
      null
    }
  }
  catch (_: IOException) {
    null
  }
}

/** The paths whose mark still holds: the file has the fingerprint it was marked with. [now] is what each marked file is now. */
fun viewedNow(marks: Map<String, String>, now: Map<String, String?>): Set<String> = marks.filterTo(LinkedHashMap()) { (path, was) -> now[path] == was }.keys

/** The marks to delete: the file is known to be something else now. A file that cannot be read keeps its mark, and has no tick. */
fun viewedStale(marks: Map<String, String>, now: Map<String, String?>): Set<String> = marks.filterTo(LinkedHashMap()) { (path, was) -> now[path].let { it != null && it != was } }.keys

/** The line under the bar: `2 of 18 viewed`. */
fun viewedText(viewed: Int, total: Int): String = "$viewed of $total viewed"

/** How much of the bar is filled: the share of [total] that is [viewed]. */
fun viewedShare(viewed: Int, total: Int): Float = if (total <= 0) 0f else (viewed.toFloat() / total).coerceIn(0f, 1f)
