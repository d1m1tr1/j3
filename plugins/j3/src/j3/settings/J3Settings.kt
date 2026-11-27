package j3.settings

import j3.J3Paths
import j3.permissions.PermissionMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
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

/**
 * What a new thread starts with. Null is "no choice": the agent of the last thread, the agent's own model and
 * effort, and a worktree when the last thread of the project had one.
 */
@Serializable
data class NewThreadDefaults(
  val agentId: String? = null,
  /** Of the agent [agentId], in the agent's own ids. Not used for another agent. */
  val modelId: String? = null,
  val effortId: String? = null,
  val permissionMode: PermissionMode = PermissionMode.SUPERVISED,
  /** True for a worktree of the thread's own, false for the checkout of the project. */
  val worktree: Boolean? = null,
)

/** Where worktrees are made and which are removed without a question. */
@Serializable
data class WorktreeSettings(
  /** The folder worktrees are made in; null for `worktrees` in j3's home. */
  val root: String? = null,
  /** Remove the worktree of a settled thread when nothing in it would be lost. */
  val cleanSettled: Boolean = false,
  /** The same for a deleted thread. */
  val cleanDeleted: Boolean = false,
)

/**
 * An agent the user added: a program that speaks ACP on its standard input and output. [command] is the program and
 * its arguments as they are handed to the system, with no shell between. It runs in the user's own environment:
 * j3 keeps no variables for it, so no key or token is stored here.
 */
@Serializable
data class CustomAgent(val id: String, val name: String, val command: List<String>)

/** Everything this version knows of `settings.json`. */
@Serializable
data class SettingsValues(
  val notify: NotifySettings = NotifySettings(),
  val defaults: NewThreadDefaults = NewThreadDefaults(),
  val worktrees: WorktreeSettings = WorktreeSettings(),
  val customAgents: List<CustomAgent> = emptyList(),
  /** The welcome page was shown and left. */
  val welcomed: Boolean = false,
)

/** The version of the file this j3 writes. A file with a higher one is not read. A file without one is of version 1. */
private const val VERSION = 1

/** One read or write of a settings file at a time in this process, whoever does it. */
private val DISK = Any()

/**
 * j3's own settings, in `~/.j3/settings.json`. They are read once with [load] and kept in memory.
 *
 * A file that cannot be read, or that a newer j3 wrote, gives the defaults. It is moved to `settings.json.bad`
 * first, and if that fails nothing is written for the rest of the run: the file is never written over.
 *
 * [load], [save], [update] and [updateAll] work on the disk. [set] and [change] do not.
 */
class J3Settings(
  private val file: Path = J3Paths.home().resolve("settings.json"),
  private val keepAside: (Path) -> Unit = ::moveAside,
  /** Told what happened to a file that was not used. */
  private val notice: (String) -> Unit = {},
) {
  // A value of a newer j3 that this version does not know, such as a permission mode, gives the default of its setting.
  private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true; coerceInputValues = true }
  /** Guards what is in memory. Never held during work on the disk: the UI thread takes it. */
  private val lock = Any()

  private val _values = MutableStateFlow(SettingsValues())
  private val _notify = MutableStateFlow(NotifySettings())

  /** The changes made before the file was read, in their order: they are made again to what the file holds. Used under [lock]. */
  private var early: ArrayList<(SettingsValues) -> SettingsValues>? = ArrayList()

  /** The file could not be read and could not be moved aside. */
  @Volatile
  private var blocked = false

  /** The file as it was read, with the fields this version does not know. Used under [DISK]. */
  private var read: JsonObject? = null

  val values: StateFlow<SettingsValues> = _values

  val notify: StateFlow<NotifySettings> = _notify

  fun load() {
    synchronized(DISK) {
      val loaded = if (!Files.exists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) null else readFile()
      read = loaded?.first
      synchronized(lock) {
        val before = early
        early = null
        // A second read replaces nothing: what is in memory is newer than the file.
        if (loaded != null && before != null) put(before.fold(loaded.second) { values, change -> change(values) })
      }
    }
  }

  /** The file and what this version reads in it. Null, with the file moved aside, when it cannot be used. */
  private fun readFile(): Pair<JsonObject, SettingsValues>? {
    var why = "could not be read"
    val loaded = try {
      val whole = Json.parseToJsonElement(Files.readString(file)) as JsonObject
      val version = whole["version"]
      if (version != null && ((version as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull() ?: Int.MAX_VALUE) > VERSION) {
        why = "was written by a newer j3 (version $version)"
        null
      }
      else whole to json.decodeFromJsonElement(SettingsValues.serializer(), whole)
    }
    catch (_: Exception) {
      null
    }
    if (loaded != null) return loaded
    try {
      keepAside(file)
      notice("${file.fileName} $why. The defaults are used, and the file is kept beside it as ${file.fileName}.bad.")
    }
    catch (_: Exception) {
      blocked = true
      notice("${file.fileName} $why and could not be moved aside. The defaults are used and nothing is written in this run.")
    }
    return null
  }

  /** Under [lock]. An agent whose command carries a key or a token is not kept: it would be written into the file. */
  private fun put(values: SettingsValues) {
    val kept = values.customAgents.filterNot { j3.agents.carriesSecret(it.command) }
    val dropped = values.customAgents.size - kept.size
    // The agents are not named: a name could be the key.
    if (dropped > 0) notice("$dropped custom ${if (dropped == 1) "agent was" else "agents were"} not kept: the command carries a key or a token, and j3 does not keep those.")
    _values.value = if (dropped > 0) values.copy(customAgents = kept) else values
    _notify.value = values.notify
  }

  /** Changes the settings in memory only. [save] writes them. Gives the settings as they are afterwards. */
  fun change(how: (SettingsValues) -> SettingsValues): SettingsValues = synchronized(lock) {
    early?.add(how)
    put(how(_values.value))
    _values.value
  }

  /** [change] for the notifications alone. */
  fun set(value: NotifySettings) {
    change { it.copy(notify = value) }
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
      val now = json.encodeToJsonElement(SettingsValues.serializer(), _values.value) as JsonObject
      // A group of settings keeps the fields of its own that this version does not know. So does each agent of
      // the list, found again by its id, while it is on the list.
      val known = now.mapValues { (key, value) ->
        when (value) {
          is JsonObject -> JsonObject((before[key] as? JsonObject).orEmpty() + value)
          is JsonArray -> {
            val was = (before[key] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().filter { it["id"] is JsonPrimitive }.associateBy { it["id"] }
            JsonArray(value.map { entry -> if (entry is JsonObject && entry["id"] in was) JsonObject(was.getValue(entry["id"]) + entry) else entry })
          }
          else -> value
        }
      }
      val whole = JsonObject(mapOf("version" to JsonPrimitive(VERSION)) + before.filterKeys { it != "version" } + known)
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

  fun update(change: (NotifySettings) -> NotifySettings) = updateAll { it.copy(notify = change(it.notify)) }

  /** [change], then [save]. */
  fun updateAll(how: (SettingsValues) -> SettingsValues) {
    change(how)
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
