package j3.threads

import j3.J3Paths
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readLines
import kotlin.io.path.readText

/**
 * Threads and their transcripts on disk: `<root>/<id>/thread.json` and `<root>/<id>/transcript.jsonl`.
 *
 * The transcript file is append-only, one item per line; a later line with the same key replaces the earlier one when
 * it is read back, and a crash can damage the last line at most. Transcripts are kept in memory once read.
 */
class ThreadStore(private val root: Path = J3Paths.threads()) {
  private val json = Json { ignoreUnknownKeys = true }
  private val lock = Any()
  private val transcripts = HashMap<String, LinkedHashMap<String, TranscriptItem>>()

  /** Per thread, the newest item that has not been written to disk yet. */
  private val unwritten = HashMap<String, TranscriptItem>()
  private val _changes = MutableSharedFlow<String>(extraBufferCapacity = 1024)

  /** The id of a thread, after anything about it changed. */
  val changes: SharedFlow<String> = _changes

  init {
    // A thread found "working" when a store starts was interrupted by the app closing or crashing: nothing is running it now.
    synchronized(lock) {
      for (thread in readAll()) {
        if (thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING) write(thread.copy(state = ThreadState.IDLE))
      }
    }
  }

  /** Newest first by last update. */
  fun list(): List<J3Thread> = synchronized(lock) { readAll().sortedByDescending { it.updatedAt } }

  fun get(id: String): J3Thread? = synchronized(lock) { read(id) }

  fun create(projectPath: String, agentId: String, modelId: String?, title: String): J3Thread {
    val now = System.currentTimeMillis()
    val thread = J3Thread(UUID.randomUUID().toString(), title, projectPath, agentId, modelId, ThreadState.IDLE, null, now, now)
    synchronized(lock) { write(thread) }
    _changes.tryEmit(thread.id)
    return thread
  }

  fun update(id: String, change: (J3Thread) -> J3Thread): J3Thread {
    val updated = synchronized(lock) {
      val current = read(id) ?: error("Thread $id does not exist.")
      change(current).copy(id = id, updatedAt = maxOf(System.currentTimeMillis(), current.updatedAt + 1)).also { write(it) }
    }
    _changes.tryEmit(id)
    return updated
  }

  /** Items in the order they first appeared, each in its latest version. Lines that cannot be read are skipped. */
  fun transcript(id: String): List<TranscriptItem> = synchronized(lock) { loaded(id).values.toList() }

  /**
   * Adds or replaces an item. Readers of this store see it at once. It reaches the disk when a different item
   * follows it or on [flush]: a streamed message is rewritten for every chunk, and writing each version would make
   * the transcript file grow with the square of the message length.
   */
  fun append(id: String, item: TranscriptItem) {
    synchronized(lock) {
      check(root.resolve(id).isDirectory()) { "Thread $id does not exist." }
      val waiting = unwritten[id]
      if (waiting != null && waiting.key != item.key) writeLine(id, waiting)
      unwritten[id] = item
      loaded(id)[item.key] = item
    }
    _changes.tryEmit(id)
  }

  /** Writes the latest item to disk if it is not there yet. Call at the points where losing it would matter. */
  fun flush(id: String) {
    synchronized(lock) { unwritten.remove(id)?.let { writeLine(id, it) } }
  }

  private fun loaded(id: String): LinkedHashMap<String, TranscriptItem> = transcripts.getOrPut(id) {
    val file = root.resolve(id).resolve(TRANSCRIPT)
    val items = LinkedHashMap<String, TranscriptItem>()
    for (line in if (file.exists()) file.readLines() else emptyList()) {
      if (line.isBlank()) continue
      val item = try {
        json.decodeFromString(TranscriptItem.serializer(), line)
      }
      catch (_: Exception) {
        continue
      }
      items[item.key] = item
    }
    items
  }

  private fun writeLine(id: String, item: TranscriptItem) {
    val dir = root.resolve(id)
    if (!dir.isDirectory()) return
    val line = json.encodeToString(TranscriptItem.serializer(), item) + "\n"
    Files.writeString(dir.resolve(TRANSCRIPT), line, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
  }

  @OptIn(ExperimentalPathApi::class)
  fun delete(id: String) {
    synchronized(lock) {
      unwritten.remove(id)
      transcripts.remove(id)
      root.resolve(id).deleteRecursively()
    }
    _changes.tryEmit(id)
  }

  private fun readAll(): List<J3Thread> {
    if (!root.isDirectory()) return emptyList()
    return root.listDirectoryEntries().filter { it.isDirectory() }.mapNotNull { read(it.fileName.toString()) }
  }

  private fun read(id: String): J3Thread? {
    val file = root.resolve(id).resolve(THREAD)
    if (!file.exists()) return null
    return try {
      json.decodeFromString(J3Thread.serializer(), file.readText())
    }
    catch (_: Exception) {
      null
    }
  }

  /** Written to a temporary file and moved into place, so a crash never leaves half a thread file. */
  private fun write(thread: J3Thread) {
    val dir = root.resolve(thread.id)
    Files.createDirectories(dir)
    val temp = dir.resolve("$THREAD.tmp")
    Files.writeString(temp, json.encodeToString(J3Thread.serializer(), thread))
    Files.move(temp, dir.resolve(THREAD), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
  }

  private companion object {
    const val THREAD = "thread.json"
    const val TRANSCRIPT = "transcript.jsonl"
  }
}
