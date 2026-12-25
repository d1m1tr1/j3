package j3.threads

import com.intellij.openapi.diagnostic.Logger
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

private val LOG = Logger.getInstance(ThreadListFile::class.java)

/** A file of a thread that cannot be read is moved to its name with this behind it. */
private const val UNREAD = ".unread"

/**
 * A list that j3 keeps beside a thread in a file of its own, [name] in the folder of the thread. `thread.json` does not
 * have it: an older j3 that writes the thread anew would drop it. An entry that this version cannot read stays in the file.
 * Reads and writes files: not for the UI thread.
 */
class ThreadListFile<T : Any>(private val name: String, private val serializer: KSerializer<T>) {
  private val json = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
  }
  private val locks = ConcurrentHashMap<Path, Any>()

  private class Content<T>(val items: List<T>, val unknown: List<JsonElement>, val readable: Boolean = true)

  private fun file(store: ThreadStore, threadId: String): Path = store.notesFile(threadId).resolveSibling(name)

  private fun lock(file: Path): Any = locks.computeIfAbsent(file) { Any() }

  /** The entries of the thread [threadId], in their order; none when the file is not there or cannot be read. */
  fun read(store: ThreadStore, threadId: String): List<T> = file(store, threadId).let { file -> synchronized(lock(file)) { content(file).items } }

  /**
   * Writes what [next] makes of the entries, in one step with every other change. False when it was not kept: the thread
   * is gone, or the disk refused. A file that cannot be read is put aside first.
   */
  fun change(store: ThreadStore, threadId: String, next: (List<T>) -> List<T>): Boolean {
    val file = file(store, threadId)
    synchronized(lock(file)) {
      var kept = false
      // Never in the place of a folder that a deletion took away.
      store.ifExists(threadId) {
        kept = try {
          val now = content(file)
          val items = next(now.items)
          if (!now.readable) Files.move(file, file.resolveSibling(name + UNREAD), StandardCopyOption.REPLACE_EXISTING)
          if (items != now.items || !now.readable) write(file, now.unknown + items.map { json.encodeToJsonElement(serializer, it) })
          true
        }
        catch (e: IOException) {
          LOG.warn("j3: $name of the thread $threadId was not written (${e.javaClass.simpleName})")
          false
        }
      }
      return kept
    }
  }

  private fun content(file: Path): Content<T> {
    if (Files.notExists(file)) return Content(emptyList(), emptyList())
    val all = try {
      json.parseToJsonElement(Files.readString(file)) as? JsonArray
    }
    catch (_: IOException) { null }
    catch (_: SerializationException) { null }
    if (all == null) return Content(emptyList(), emptyList(), readable = false)
    val items = ArrayList<T>()
    val unknown = ArrayList<JsonElement>()
    for (element in all) {
      try { items += json.decodeFromJsonElement(serializer, element) }
      // A SerializationException is one of these.
      catch (_: IllegalArgumentException) { unknown += element }
    }
    return Content(items, unknown)
  }

  private fun write(file: Path, all: List<JsonElement>) {
    if (all.isEmpty()) {
      Files.deleteIfExists(file)
      return
    }
    val temp = Files.createTempFile(file.parent, ".$name", ".tmp", *j3.ownerOnly(file.parent, folder = false))
    try {
      Files.writeString(temp, JsonArray(all).toString())
      try {
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
      }
      catch (_: AtomicMoveNotSupportedException) {
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
      }
    }
    finally {
      Files.deleteIfExists(temp)
    }
  }
}
