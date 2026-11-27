package j3.settings

import j3.J3Paths
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** Which events of a thread are told to the user, and how. */
@Serializable
data class NotifySettings(
  /** An approval is needed or a question is open. */
  val approval: Boolean = true,
  val finished: Boolean = true,
  val failed: Boolean = true,
  val limited: Boolean = true,
  val sound: Boolean = false,
  /** Also for the thread in front while j3 is the active application. */
  val whileActive: Boolean = false,
)

/** The version of the file this j3 writes. A file with a higher one is not read. A file without one is of version 1. */
private const val VERSION = 1

/** One read or write of a settings file at a time in this process, whoever does it. */
private val DISK = Any()

/** What this version knows of `settings.json`. */
@Serializable
private data class SettingsFile(val notify: NotifySettings = NotifySettings())

/**
 * j3's own settings, in `~/.j3/settings.json`. They are read once with [load] and kept in memory.
 *
 * A file that cannot be read, or that a newer j3 wrote, gives the defaults. It is moved to `settings.json.bad`
 * first, and if that fails nothing is written for the rest of the run: the file is never written over.
 *
 * [load] and [update] work on the disk. [set] does not.
 */
class J3Settings(
  private val file: Path = J3Paths.home().resolve("settings.json"),
  private val keepAside: (Path) -> Unit = ::moveAside,
  /** Told what happened to a file that was not used. */
  private val notice: (String) -> Unit = {},
) {
  private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
  /** Guards what is in memory. Never held during work on the disk: the UI thread takes it. */
  private val lock = Any()

  private val _notify = MutableStateFlow(NotifySettings())

  /** A change was made in this run: the file read later does not replace it. */
  private var changed = false

  /** The file could not be read and could not be moved aside. */
  @Volatile
  private var blocked = false

  /** The file as it was read, with the fields this version does not know. Used under [DISK]. */
  private var read: JsonObject? = null

  val notify: StateFlow<NotifySettings> = _notify

  fun load() {
    synchronized(DISK) {
      if (!Files.exists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
      var why = "could not be read"
      val loaded = try {
        val whole = Json.parseToJsonElement(Files.readString(file)) as JsonObject
        val version = whole["version"]
        if (version != null && ((version as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull() ?: Int.MAX_VALUE) > VERSION) {
          why = "was written by a newer j3 (version $version)"
          null
        }
        else whole to json.decodeFromJsonElement(SettingsFile.serializer(), whole)
      }
      catch (_: Exception) {
        null
      }
      if (loaded == null) {
        try {
          keepAside(file)
          notice("${file.fileName} $why. The defaults are used, and the file is kept beside it as ${file.fileName}.bad.")
        }
        catch (_: Exception) {
          blocked = true
          notice("${file.fileName} $why and could not be moved aside. The defaults are used and nothing is written in this run.")
        }
        return
      }
      read = loaded.first
      synchronized(lock) { if (!changed) _notify.value = loaded.second.notify }
    }
  }

  /** Changes the settings in memory only. [save] writes them. */
  fun set(value: NotifySettings) {
    synchronized(lock) {
      changed = true
      _notify.value = value
    }
  }

  /**
   * Writes the settings as they are now, and keeps the fields of the file that this version does not know. The
   * file is written beside its place under a name of its own and moved in. One write at a time in this process.
   */
  fun save() {
    synchronized(DISK) {
      if (blocked) return
      Files.createDirectories(file.parent)
      val before = read.orEmpty()
      val notify = JsonObject((before["notify"] as? JsonObject).orEmpty() + (json.encodeToJsonElement(NotifySettings.serializer(), _notify.value) as JsonObject))
      val whole = JsonObject(mapOf("version" to JsonPrimitive(VERSION)) + before.filterKeys { it != "version" } + mapOf("notify" to notify))
      val temp = Files.createTempFile(file.parent, "settings", ".tmp")
      try {
        Files.writeString(temp, json.encodeToString(JsonObject.serializer(), whole))
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
      }
      finally {
        Files.deleteIfExists(temp)
      }
      read = whole
    }
  }

  fun update(change: (NotifySettings) -> NotifySettings) {
    synchronized(lock) { set(change(_notify.value)) }
    save()
  }
}

/** Moves [file] to `<name>.bad`, or to `<name>.bad.1` and so on when that name is taken. */
private fun moveAside(file: Path) {
  var target = file.resolveSibling(file.fileName.toString() + ".bad")
  var n = 0
  while (Files.exists(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) target = file.resolveSibling(file.fileName.toString() + ".bad.${++n}")
  Files.move(file, target)
}
