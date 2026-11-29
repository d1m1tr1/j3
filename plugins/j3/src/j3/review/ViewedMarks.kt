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

  /**
   * Deletes each mark of [judged] that is still the mark that was judged: the same path with the same fingerprint.
   * A mark that was made again since, for other bytes, stays, and so does every mark that is not in [judged].
   */
  @Synchronized
  fun forget(threadId: String, judged: Map<String, String>) {
    if (judged.isEmpty()) return
    val current = marks(threadId)
    val kept = current.filter { (path, print) -> judged[path] != print }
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

/** A file larger than this has no fingerprint: it would be read whole each time it changes. */
const val FINGERPRINT_MAX = 20_000_000L

/**
 * What the file at git's [path] in [folder] is now, as a short text that changes when its bytes change: the id of
 * its bytes. A link is not followed: its fingerprint is the place it names. A file that is gone is
 * [FINGERPRINT_DELETED]. Null when the file cannot be read, when it is larger than [max], and for a path that is
 * no path below the folder or leads through a link: such a file cannot be marked. Reads the file: not for the UI
 * thread.
 */
fun fingerprint(folder: Path, path: String, max: Long = FINGERPRINT_MAX): String? {
  if (j3.changes.namesOf(path) == null) return null
  linkPlace(folder, path)?.let { return "link $it" }
  return try {
    readInside(folder, path) { if (it.size() > max) null else blobId(it, LIKE) }
  }
  catch (_: NoSuchFileException) {
    // Nothing of that name, or something that is no plain file. Asked only inside the folder, and through no link.
    try {
      val file = folder.resolve(path)
      if (j3.changes.leadsThroughFolders(folder, file) && Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) FINGERPRINT_DELETED
      else if (Files.notExists(file.parent, LinkOption.NOFOLLOW_LINKS) && missingBelow(folder, file)) FINGERPRINT_DELETED
      else null
    }
    catch (_: java.nio.file.InvalidPathException) {
      null
    }
  }
  catch (_: IOException) {
    null
  }
}

/** Whether [file] is not there because a folder on the way to it is not there, with real folders down to that point. */
private fun missingBelow(root: Path, file: Path): Boolean {
  var at = file.parent
  while (at != null && at != root && at.startsWith(root) && Files.notExists(at, LinkOption.NOFOLLOW_LINKS)) at = at.parent
  // The first folder that is there: it and the folders above it are real folders.
  return at != null && at.startsWith(root) && (at == root || (Files.isDirectory(at, LinkOption.NOFOLLOW_LINKS) && j3.changes.leadsThroughFolders(root, at.resolve("x"))))
}

/**
 * The fingerprints of files, each worked out again only when the system says the file changed: its size, the time
 * of its last change and the time the system last noted a change of it. Kept in memory. Not for the UI thread.
 */
class Fingerprints(private val hash: (Path, String) -> String? = { folder, path -> fingerprint(folder, path) }) {
  private data class Stamp(val size: Long, val modified: Long, val noted: Any?, val key: Any?)

  private val known = object : LinkedHashMap<Pair<String, String>, Pair<Stamp, String?>>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, String>, Pair<Stamp, String?>>?): Boolean = size > KEPT
  }

  /** What the system says about the plain file at [path]; null for anything else, and through a link. */
  private fun stamp(folder: Path, path: String): Stamp? = try {
    val file = folder.resolve(path)
    if (j3.changes.namesOf(path) == null || !j3.changes.leadsThroughFolders(folder, file)) null
    else {
      val facts = Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
      val noted = try { Files.getAttribute(file, "unix:ctime", LinkOption.NOFOLLOW_LINKS) } catch (_: Exception) { null }
      if (!facts.isRegularFile) null else Stamp(facts.size(), facts.lastModifiedTime().toMillis(), noted, facts.fileKey())
    }
  }
  catch (_: Exception) {
    null
  }

  /** The fingerprint of the file at [path] in [folder], as [fingerprint] gives it. */
  fun of(folder: Path, path: String): String? {
    val place = folder.toString() to path
    val before = stamp(folder, path)
    if (before != null) synchronized(known) { known[place] }?.takeIf { it.first == before }?.let { return it.second }
    val print = hash(folder, path)
    // Kept only when the file was the same before and after it was read.
    val after = stamp(folder, path)
    synchronized(known) { if (before != null && before == after) known[place] = before to print else known.remove(place) }
    return print
  }

  private companion object {
    const val KEPT = 2_000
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

