package j3.talk

import j3.J3Paths
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap

/*
 * `Threads may message each other`, per project (plan phase 11, ruling 20): kept in j3's home, never in `j3.json`,
 * so that a cloned repository cannot let its threads talk on this machine. Off unless the user said otherwise.
 *
 * The file is `{"levels": {"<project path>": "OFF" | "ASK" | "ALLOWED"}, "starts": {…the same…}}`, mode `0600`.
 * `levels` is `Threads may message each other` (missing: off), `starts` is `Threads may start threads` (missing: Ask
 * each time). A file that cannot be read as that (not JSON, a map that is no object, a word of `starts` that is no
 * level, or a file that cannot be reached) reads as every project off, for both, and is not written over.
 */

/** The file of the levels in j3's home. */
fun talkFile(): Path = J3Paths.home().resolve("talk.json")

/** The most bytes of the file that are read. */
private const val FILE_MAX = 1 shl 20

/** The most projects kept. */
private const val PROJECTS_MAX = 1_000

/** The longest project path kept. */
private const val PROJECT_MAX = 4_096

private val JSON = Json { ignoreUnknownKeys = true }

/** What the file holds: the levels of messaging and the levels of starting, by project. */
internal data class TalkLevels(val levels: Map<String, Level>, val starts: Map<String, Level>)

/** [strict]: a word that is no level makes the whole map unreadable (null), so that a rewrite cannot lose it. */
private fun levelMap(root: JsonObject, key: String, strict: Boolean): Map<String, Level>? {
  val map = root[key] ?: return emptyMap()
  if (map !is JsonObject) return null
  val result = LinkedHashMap<String, Level>()
  for ((project, value) in map) {
    val name = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
    val level = Level.entries.firstOrNull { it.name == name }
    if (level != null) result[project] = level else if (strict) return null
  }
  return result
}

/** Both maps in [json]; null when [json] is not such a file. */
internal fun talkLevelsOf(json: String): TalkLevels? {
  val element = try { JSON.parseToJsonElement(json) } catch (_: Exception) { return null }
  val root = element as? JsonObject ?: return null
  return TalkLevels(levelMap(root, "levels", strict = false) ?: return null, levelMap(root, "starts", strict = true) ?: return null)
}

/** The levels of messaging by project in [json]; null when [json] is not such a file. */
internal fun levelsOf(json: String): Map<String, Level>? = talkLevelsOf(json)?.levels

/**
 * [all] as the file holds it. An `OFF` of messaging is not written, as it is what a missing project reads as. Starting
 * reads as `ASK` when missing, so each word of it is written, `OFF` too; a map with nothing in it is not written.
 */
internal fun talkJson(all: TalkLevels): String = buildJsonObject {
  putJsonObject("levels") { for ((project, level) in all.levels.toSortedMap()) if (level != Level.OFF) put(project, level.name) }
  if (all.starts.isNotEmpty()) putJsonObject("starts") { for ((project, level) in all.starts.toSortedMap()) put(project, level.name) }
}.toString()

/** [levels] as the file holds them; an `OFF` is not written, as it is what a missing project reads as. */
internal fun levelsJson(levels: Map<String, Level>): String = talkJson(TalkLevels(levels, emptyMap()))

/** The levels of the projects, in [file]. Reads and writes go through one lock per file in this process. */
class TalkStore(private val file: Path = talkFile()) {
  private val lock: Any = LOCKS.computeIfAbsent(file.toAbsolutePath().normalize()) { Any() }

  /** What the file holds; null when it cannot be read as the file of levels. */
  private fun read(): TalkLevels? {
    try {
      // Only a confirmed absence is a missing file; a file that cannot be reached is unreadable.
      if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return TalkLevels(emptyMap(), emptyMap())
      if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return null
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null
      Files.newByteChannel(file, setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)).use { channel ->
        val size = channel.size()
        if (size > FILE_MAX) return null
        val bytes = ByteBuffer.allocate(size.toInt())
        while (bytes.hasRemaining() && channel.read(bytes) >= 0) Unit
        return talkLevelsOf(String(bytes.array(), 0, bytes.position(), StandardCharsets.UTF_8))
      }
    }
    catch (_: IOException) {
      return null
    }
    catch (_: SecurityException) {
      return null
    }
  }

  /** The lock that every read and write of [file] holds in this process. */
  val changeLock: Any get() = lock

  /** The level of [project]: [Level.OFF] unless the user set another, and when the file cannot be read. */
  fun level(project: String): Level = synchronized(lock) { read()?.levels?.get(project) ?: Level.OFF }

  /** Both maps as the file holds them now, in one read; null when the file cannot be read. */
  internal fun levelsNow(): TalkLevels? = synchronized(lock) { read() }

  /** Whether the file can be read; false means every project reads as off and nothing is written. */
  fun readable(): Boolean = synchronized(lock) { read() != null }

  /** The level of starting threads in [project]: [Level.ASK] when the file has no word for it, [Level.OFF] when the file cannot be read. */
  fun startLevel(project: String): Level = synchronized(lock) { read()?.let { it.starts[project] ?: Level.ASK } ?: Level.OFF }

  /** Sets [project]'s level of messaging. False when it was not kept: the file could not be read or written, or [project] is no path. */
  fun setLevel(project: String, level: Level): Boolean = change(project) { now ->
    if ((now.levels[project] ?: Level.OFF) == level) null
    else now.copy(levels = if (level == Level.OFF) now.levels - project else now.levels + (project to level))
  }

  /**
   * How often [project]'s start level was turned Off in this process, by any store of this file. A card that waits
   * reads it, and a later Start that finds it moved starts nothing: Off and on again withdraws the card.
   */
  fun startOffs(project: String): Long = OFFS[offsKey(project)]?.get() ?: 0L

  private fun offsKey(project: String) = file.toAbsolutePath().normalize().toString() + "\u0000" + project

  /** Sets [project]'s level of starting threads, with the same rules as [setLevel]. A turn to Off is counted ([startOffs]) under the same lock. */
  fun setStartLevel(project: String, level: Level): Boolean = synchronized(lock) {
    var turnedOff = false
    val kept = change(project) { now ->
      if ((now.starts[project] ?: Level.ASK) == level) null
      else {
        turnedOff = level == Level.OFF
        now.copy(starts = if (level == Level.ASK) now.starts - project else now.starts + (project to level))
      }
    }
    if (kept && turnedOff) OFFS.computeIfAbsent(offsKey(project)) { java.util.concurrent.atomic.AtomicLong() }.incrementAndGet()
    kept
  }

  /** [next] gives the file's new content, or null when nothing changes. */
  private fun change(project: String, next: (TalkLevels) -> TalkLevels?): Boolean = synchronized(lock) {
    if (project.isEmpty() || project.length > PROJECT_MAX || project.any { it.isISOControl() }) return@synchronized false
    val now = read() ?: return@synchronized false
    val after = next(now) ?: return@synchronized true
    if (after.levels.size > PROJECTS_MAX || after.starts.size > PROJECTS_MAX) return@synchronized false
    val text = talkJson(after)
    // What could not be read back is not written.
    if (text.toByteArray(StandardCharsets.UTF_8).size > FILE_MAX) return@synchronized false
    write(text)
  }

  private fun write(text: String): Boolean {
    var temp: Path? = null
    try {
      val dir = file.toAbsolutePath().parent ?: return false
      Files.createDirectories(dir)
      temp = Files.createTempFile(dir, ".talk", ".tmp", *j3.ownerOnly(dir, folder = false))
      Files.write(temp, text.toByteArray(StandardCharsets.UTF_8))
      try {
        Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
      }
      catch (_: AtomicMoveNotSupportedException) {
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
      }
      temp = null
      return true
    }
    catch (_: IOException) {
      return false
    }
    catch (_: SecurityException) {
      return false
    }
    finally {
      temp?.let { runCatching { Files.deleteIfExists(it) } }
    }
  }

  private companion object {
    val LOCKS = ConcurrentHashMap<Path, Any>()

    /** The counts of [startOffs], by file and project. */
    val OFFS = ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>()
  }
}
