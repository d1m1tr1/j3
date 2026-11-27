package j3.settings

import j3.J3Paths
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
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

/** `settings.json` as it is on disk. */
@Serializable
private data class SettingsFile(val notify: NotifySettings = NotifySettings())

/**
 * j3's own settings, in `~/.j3/settings.json`. They are read once with [load] and kept in memory.
 *
 * A file that cannot be read gives the defaults. It is moved to `settings.json.bad` first, and if that fails
 * nothing is written for the rest of the run: the file is never written over.
 *
 * [load] and [update] work on the disk. [set] does not.
 */
class J3Settings(
  private val file: Path = J3Paths.home().resolve("settings.json"),
  private val keepAside: (Path) -> Unit = ::moveAside,
) {
  private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
  /** Guards what is in memory. Never held during work on the disk: the UI thread takes it. */
  private val lock = Any()

  /** One read or write of the file at a time. */
  private val diskLock = Any()
  private val _notify = MutableStateFlow(NotifySettings())

  /** A change was made in this run: the file read later does not replace it. */
  private var changed = false

  /** The file could not be read and could not be moved aside. */
  @Volatile
  private var blocked = false

  val notify: StateFlow<NotifySettings> = _notify

  fun load() {
    synchronized(diskLock) {
      if (!Files.exists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
      val read = try {
        json.decodeFromString(SettingsFile.serializer(), Files.readString(file))
      }
      catch (_: Exception) {
        try {
          keepAside(file)
        }
        catch (_: Exception) {
          blocked = true
        }
        return
      }
      synchronized(lock) { if (!changed) _notify.value = read.notify }
    }
  }

  /** Changes the settings in memory only. [save] writes them. */
  fun set(value: NotifySettings) {
    synchronized(lock) {
      changed = true
      _notify.value = value
    }
  }

  /** Writes the settings as they are now. The file is written beside its place and moved in. */
  fun save() {
    synchronized(diskLock) {
      if (blocked) return
      Files.createDirectories(file.parent)
      val temp = file.resolveSibling(file.fileName.toString() + ".tmp")
      Files.writeString(temp, json.encodeToString(SettingsFile.serializer(), SettingsFile(_notify.value)))
      Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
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
