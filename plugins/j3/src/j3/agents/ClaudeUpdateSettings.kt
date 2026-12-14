package j3.agents

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path

/*
 * Claude Code's update channel, its minimum version and its two switches, as Claude Code reads them: the user's
 * settings file, then the managed files; a later file wins, and the environment Claude Code starts with wins over the
 * files. j3 keeps these four values and nothing else of the files.
 */

enum class Channel(val word: String) { LATEST("latest"), STABLE("stable") }

/** Where a value was found: a file's path, or the environment j3 starts Claude Code with. */
sealed interface Found {
  data class File(val path: String) : Found
  data object Environment : Found
}

/**
 * What j3 keeps of Claude's settings: these values and nothing else. Null where nothing sets it. [channel] is null
 * when it is not known: a word j3 does not know, or a file it could not read ([unreadable] names those files).
 * [updatesOff] and [autoUpdaterOff] say where `DISABLE_UPDATES` and `DISABLE_AUTOUPDATER` were found on;
 * [unknownSwitch]: one of them has a value that is neither on nor off.
 */
data class ClaudeUpdates(
  val channel: Channel?, val channelFrom: Found?, val minimum: String?, val minimumFrom: Found?,
  val updatesOff: Found?, val autoUpdaterOff: Found?, val unknownSwitch: Boolean, val unreadable: List<String>,
)

const val DISABLE_UPDATES: String = "DISABLE_UPDATES"
const val DISABLE_AUTOUPDATER: String = "DISABLE_AUTOUPDATER"

private const val SETTINGS_MAX_BYTES = 1024 * 1024

/** The folder of Claude Code's managed settings on [os] (a value of `os.name`). */
fun managedDir(os: String): String = when {
  os.startsWith("Mac", ignoreCase = true) -> "/Library/Application Support/ClaudeCode"
  os.startsWith("Windows", ignoreCase = true) -> "C:\\Program Files\\ClaudeCode"
  else -> "/etc/claude-code"
}

/**
 * The managed files of [os], in the order they are read: `managed-settings.json`, then the `.json` files of
 * `managed-settings.d` by name, in string order ([list] gives the names in a folder).
 */
fun managedFiles(os: String, dir: String = managedDir(os), list: (String) -> List<String>): List<String> {
  val separator = if (os.startsWith("Windows", ignoreCase = true)) "\\" else "/"
  val folder = dir + separator + "managed-settings.d"
  val parts = list(folder).filter { it.endsWith(".json") && '/' !in it && '\\' !in it }.sorted()
  return listOf(dir + separator + "managed-settings.json") + parts.map { folder + separator + it }
}

/** On, off, or a value j3 does not know. */
private enum class Switch { ON, OFF, UNKNOWN }

/** A switch's value: `1`, `true`, `yes`, `on` in any case is on; empty, `0`, `false`, `no`, `off` is off. */
private fun switchOf(value: String): Switch = when (value.trim().lowercase()) {
  "1", "true", "yes", "on" -> Switch.ON
  "", "0", "false", "no", "off" -> Switch.OFF
  else -> Switch.UNKNOWN
}

private val VERSION_WORD = Regex("v?" + VERSION.pattern)

/**
 * The pure part: [texts] are (path, text or null when unreadable), the user's file first, the managed ones after;
 * [env] is the agent's environment. A later file wins, the environment wins over the files, and none is `latest`.
 */
fun claudeUpdates(texts: List<Pair<String, String?>>, env: Map<String, String>): ClaudeUpdates {
  var channel: Channel? = Channel.LATEST
  var channelFrom: Found? = null
  var minimum: String? = null
  var minimumFrom: Found? = null
  val switches = HashMap<String, Pair<Switch, Found>>()
  val unreadable = ArrayList<String>()
  for ((path, text) in texts) {
    val root = text?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() } as? JsonObject
    if (root == null) {
      unreadable += path
      continue
    }
    val from = Found.File(path)
    if ("autoUpdatesChannel" in root) {
      val word = (root["autoUpdatesChannel"] as? JsonPrimitive)?.takeIf { it.isString }?.content
      channel = Channel.entries.firstOrNull { it.word == word }
      channelFrom = from
    }
    if ("minimumVersion" in root) {
      val word = (root["minimumVersion"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
      minimum = word?.takeIf { it.length <= 40 && VERSION_WORD.matches(it) }?.removePrefix("v")
      minimumFrom = from.takeIf { minimum != null }
    }
    val vars = root["env"] as? JsonObject
    for (name in listOf(DISABLE_UPDATES, DISABLE_AUTOUPDATER)) {
      val value = vars?.get(name) ?: continue
      val word = (value as? JsonPrimitive)?.content
      switches[name] = (if (word == null) Switch.UNKNOWN else switchOf(word)) to from
    }
  }
  for (name in listOf(DISABLE_UPDATES, DISABLE_AUTOUPDATER)) {
    val value = env[name] ?: continue
    switches[name] = switchOf(value) to Found.Environment
  }
  // A file that could not be read may set the channel: then it is not known.
  if (unreadable.isNotEmpty()) channel = null
  return ClaudeUpdates(
    channel = channel, channelFrom = channelFrom, minimum = minimum, minimumFrom = minimumFrom,
    updatesOff = switches[DISABLE_UPDATES]?.takeIf { it.first == Switch.ON }?.second,
    autoUpdaterOff = switches[DISABLE_AUTOUPDATER]?.takeIf { it.first == Switch.ON }?.second,
    unknownSwitch = switches.values.any { it.first == Switch.UNKNOWN },
    unreadable = unreadable,
  )
}

/**
 * The user's settings file: `$CLAUDE_CONFIG_DIR/settings.json` when [env] sets that folder, as Claude Code reads it,
 * the value taken as it is; else `<home>/.claude/settings.json`.
 */
fun userSettingsFile(home: String, env: Map<String, String>, windows: Boolean = ON_WINDOWS): String {
  val separator = if (windows) "\\" else "/"
  val dir = env["CLAUDE_CONFIG_DIR"]?.takeIf { it.isNotEmpty() }
  return if (dir != null) dir.removeSuffix(separator) + separator + "settings.json" else home.trimEnd('/', '\\') + separator + ".claude" + separator + "settings.json"
}

/**
 * Reads the user's file and the managed files of [os] and calls [claudeUpdates]. A file that is surely not there is
 * left out. One that is there, or that j3 cannot tell (a folder on its way that cannot be entered), but is no regular
 * file, is over 1 MB or cannot be read is given as unreadable; so is a `managed-settings.d` that cannot be listed, and
 * a user's file that is no whole path. A link is followed. Not on the UI thread.
 */
internal fun readClaudeUpdates(
  home: String, env: Map<String, String>, os: String = System.getProperty("os.name").orEmpty(), managedDir: String = managedDir(os),
): ClaudeUpdates {
  val windows = os.startsWith("Windows", ignoreCase = true)
  val user = userSettingsFile(home, env, windows)
  val whole = if (windows) isWholeWindowsPath(user) else user.startsWith("/")
  val unlisted = ArrayList<String>()
  val managed = managedFiles(os, managedDir) { folder -> names(folder) ?: emptyList<String>().also { unlisted += folder } }
  val texts = (listOf(user) + managed).mapNotNull { path ->
    if (path == user && !whole) path to null else settingsText(path)?.let { path to it.text }
  } + unlisted.map { it to null }
  return claudeUpdates(texts, env)
}

/** The names in the folder [dir]; none when it is surely not there; null when it cannot be listed. */
private fun names(dir: String): List<String>? = try {
  Files.list(Path.of(dir)).use { files -> files.map { it.fileName.toString() }.toList() }
}
catch (_: Exception) {
  val there = runCatching { Files.notExists(Path.of(dir), LinkOption.NOFOLLOW_LINKS) }.getOrDefault(false)
  if (there) emptyList() else null
}

/** What was read of a settings file: its [text], or null when it cannot be read as one. */
private class Read(val text: String?)

/** Null when [path] is not there; else what was read of it. */
private fun settingsText(path: String): Read? {
  val file = try {
    Path.of(path)
  }
  catch (_: InvalidPathException) {
    return null
  }
  return try {
    // Not there only when j3 can tell: a folder on the way that cannot be entered makes it unreadable.
    if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return null
    if (!Files.isRegularFile(file) || Files.size(file) > SETTINGS_MAX_BYTES) return Read(null)
    val bytes = Files.newInputStream(file).use { it.readNBytes(SETTINGS_MAX_BYTES + 1) }
    Read(if (bytes.size > SETTINGS_MAX_BYTES) null else bytes.toString(Charsets.UTF_8))
  }
  catch (_: Exception) {
    Read(null)
  }
}
