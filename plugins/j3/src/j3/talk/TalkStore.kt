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
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.ConcurrentHashMap

/*
 * `Threads may message each other`, per project (plan phase 11, ruling 20): kept in j3's home, never in `j3.json`,
 * so that a cloned repository cannot let its threads talk on this machine. Off unless the user said otherwise.
 *
 * The file is `{"levels": {"<project path>": "OFF" | "ASK" | "ALLOWED"}}`, mode `0600`. A file that cannot be read
 * as that reads as every project off, and is not written over.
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

/** The levels by project in [json]; null when [json] is not such a file. */
internal fun levelsOf(json: String): Map<String, Level>? {
  val element = try { JSON.parseToJsonElement(json) } catch (_: Exception) { return null }
  val root = element as? JsonObject ?: return null
  val levels = root["levels"] ?: return emptyMap()
  if (levels !is JsonObject) return null
  return levels.entries.mapNotNull { (project, value) ->
    val name = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
    Level.entries.firstOrNull { it.name == name }?.let { project to it }
  }.toMap()
}

/** [levels] as the file holds them; an `OFF` is not written, as it is what a missing project reads as. */
internal fun levelsJson(levels: Map<String, Level>): String = buildJsonObject {
  putJsonObject("levels") { for ((project, level) in levels.toSortedMap()) if (level != Level.OFF) put(project, level.name) }
}.toString()

/** The levels of the projects, in [file]. Reads and writes go through one lock per file in this process. */
class TalkStore(private val file: Path = talkFile()) {
  private val lock: Any = LOCKS.computeIfAbsent(file.toAbsolutePath().normalize()) { Any() }

  /** What the file holds; null when it cannot be read as the file of levels. */
  private fun read(): Map<String, Level>? {
    try {
      if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return emptyMap()
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null
      Files.newByteChannel(file, setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)).use { channel ->
        val size = channel.size()
        if (size > FILE_MAX) return null
        val bytes = ByteBuffer.allocate(size.toInt())
        while (bytes.hasRemaining() && channel.read(bytes) >= 0) Unit
        return levelsOf(String(bytes.array(), 0, bytes.position(), StandardCharsets.UTF_8))
      }
    }
    catch (_: IOException) {
      return null
    }
    catch (_: SecurityException) {
      return null
    }
  }

  /** The level of [project]: [Level.OFF] unless the user set another, and when the file cannot be read. */
  fun level(project: String): Level = synchronized(lock) { read()?.get(project) ?: Level.OFF }

  /** Whether the file can be read; false means every project reads as off and nothing is written. */
  fun readable(): Boolean = synchronized(lock) { read() != null }

  /** Sets [project]'s level. False when it was not kept: the file could not be read or written, or [project] is no path. */
  fun setLevel(project: String, level: Level): Boolean = synchronized(lock) {
    if (project.isEmpty() || project.length > PROJECT_MAX || project.any { it.isISOControl() }) return@synchronized false
    val now = read() ?: return@synchronized false
    if ((now[project] ?: Level.OFF) == level) return@synchronized true
    val next = if (level == Level.OFF) now - project else now + (project to level)
    if (next.size > PROJECTS_MAX) return@synchronized false
    val text = levelsJson(next)
    // What could not be read back is not written.
    if (text.toByteArray(StandardCharsets.UTF_8).size > FILE_MAX) return@synchronized false
    write(text)
  }

  private fun write(text: String): Boolean {
    var temp: Path? = null
    try {
      val dir = file.toAbsolutePath().parent ?: return false
      Files.createDirectories(dir)
      temp = Files.createTempFile(dir, ".talk", ".tmp", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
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
  }
}
