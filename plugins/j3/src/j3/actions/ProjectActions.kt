package j3.actions

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** One entry of a repository's `j3.json`: a command the user can run from the thread's tab. */
data class ProjectScript(val name: String, val command: String, val runOnWorktreeCreate: Boolean = false)

/**
 * The scripts a repository declares in `j3.json` at its root, for example
 * `{"scripts":[{"name":"Setup","command":"npm install","runOnWorktreeCreate":true},{"name":"Test","command":"npm test"}]}`.
 *
 * A file with anything wrong in it offers no scripts at all and says what is wrong in [problem]: running half of a
 * broken setup is worse than running none of it. Keys j3 does not know are ignored.
 */
data class ProjectActions(val scripts: List<ProjectScript>, val problem: String?) {
  /** What to run in a new worktree before the agent starts, in file order. */
  val setupCommands: List<String> get() = scripts.filter { it.runOnWorktreeCreate }.map { it.command }

  companion object {
    const val FILE_NAME = "j3.json"

    fun load(repository: String): ProjectActions {
      val file = Path.of(repository, FILE_NAME)
      if (!Files.isRegularFile(file)) return ProjectActions(emptyList(), null)
      val text = try {
        Files.readString(file)
      }
      catch (_: Exception) {
        return ProjectActions(emptyList(), "$FILE_NAME could not be read: it is not valid JSON.")
      }
      return parse(text)
    }

    /** What the [text] of a `j3.json` declares. */
    fun parse(text: String): ProjectActions = read(text).first

    /** [parse], and with it the file as an object when it is one. */
    internal fun read(text: String): Pair<ProjectActions, JsonObject?> {
      fun broken(why: String) = ProjectActions(emptyList(), why) to null
      val root = try {
        Json.parseToJsonElement(text)
      }
      catch (_: Exception) {
        return broken("$FILE_NAME could not be read: it is not valid JSON.")
      }
      if (root !is JsonObject) return broken("$FILE_NAME could not be read: it must be an object with a \"scripts\" list.")
      val list = root["scripts"] ?: return ProjectActions(emptyList(), null) to root
      if (list !is JsonArray) return broken("$FILE_NAME could not be read: \"scripts\" must be a list of scripts.")
      val scripts = ArrayList<ProjectScript>()
      for ((index, entry) in list.withIndex()) {
        val script = entry as? JsonObject
        val name = (script?.get("name") as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
        val command = (script?.get("command") as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
        if (name.isEmpty() || command.isEmpty()) return broken("$FILE_NAME: script ${index + 1} needs a name and a command.")
        if (scripts.any { it.name == name }) return broken("$FILE_NAME: two scripts are called \"$name\".")
        val onCreate = (script?.get("runOnWorktreeCreate") as? JsonPrimitive)?.content == "true"
        scripts += ProjectScript(name, command, onCreate)
      }
      return ProjectActions(scripts, null) to root
    }

    /**
     * Adds the script [name] with [command] to the `j3.json` of [repository], as [withScript] writes it. [readText]
     * is the file as it was when the user was asked: null for no file. Returns why nothing was written, or null
     * when the file was written. Reads and writes a file: not for the UI thread.
     */
    fun add(repository: String, name: String, command: String, readText: String?): String? = write(repository, readText) { withScript(it, name, command) }

    /**
     * Writes the `j3.json` of [repository] as [change] makes it from the file's text. Nothing is written when the
     * file is a link, when it is no longer [readText], or when [change] refuses. The new text goes to a file beside
     * it first and takes its place in one step: the file is never half written.
     */
    fun write(repository: String, readText: String?, change: (String?) -> AddScript): String? {
      val folder = Path.of(repository)
      val file = folder.resolve(FILE_NAME)
      if (!Files.isDirectory(folder)) return "$FILE_NAME was not written: $repository is not a folder."
      if (Files.isSymbolicLink(file)) return "$FILE_NAME is a link, and j3 does not write through a link."
      if (Files.exists(file) && !Files.isRegularFile(file)) return "$FILE_NAME is not a file, so it was not written."
      val now = try {
        if (Files.exists(file)) Files.readString(file) else null
      }
      catch (_: Exception) {
        return "$FILE_NAME could not be read, so it was not written."
      }
      if (now != readText) return CHANGED_ON_DISK
      val text = when (val changed = change(now)) {
        is AddScript.Refused -> return changed.reason
        is AddScript.Ok -> changed.text
      }
      var temporary: Path? = null
      return try {
        temporary = Files.createTempFile(folder, ".$FILE_NAME.", ".tmp")
        Files.writeString(temporary, text)
        Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        null
      }
      catch (e: Exception) {
        temporary?.let { runCatching { Files.deleteIfExists(it) } }
        "$FILE_NAME could not be written."
      }
    }

    const val CHANGED_ON_DISK = "$FILE_NAME changed on disk. Try again."
  }
}

/** What came of changing the text of a `j3.json`: the new text, or why it was not changed. */
sealed interface AddScript {
  data class Ok(val text: String) : AddScript
  data class Refused(val reason: String) : AddScript
}

/**
 * The text of a `j3.json` with one more script, [name] with [command], at the end of its list. [json] is the file's
 * text; null means there is no file. Every other key and entry stays, in its order. The script is never one that
 * runs by itself: no `runOnWorktreeCreate` is written. A file with a problem is not changed: the problem is the refusal.
 */
fun withScript(json: String?, name: String, command: String): AddScript {
  val newName = name.trim()
  val newCommand = command.trim()
  if (newName.isEmpty() || newCommand.isEmpty()) return AddScript.Refused("A quick action needs a name and a command.")
  val (actions, root) = if (json == null) ProjectActions(emptyList(), null) to null else ProjectActions.read(json)
  actions.problem?.let { return AddScript.Refused(it) }
  if (actions.scripts.any { it.name == newName }) return AddScript.Refused("${ProjectActions.FILE_NAME} already has a script called \"$newName\".")
  val entry = JsonObject(linkedMapOf("name" to JsonPrimitive(newName), "command" to JsonPrimitive(newCommand)))
  val list = JsonArray((root?.get("scripts") as? JsonArray).orEmpty() + entry)
  return AddScript.Ok(printed(root, list, json))
}

/** [root] with [scripts] as its list of scripts, in the place the list had, or at the end. Written in the manner of [was]. */
internal fun printed(root: JsonObject?, scripts: JsonArray, was: String?): String {
  val keys = LinkedHashMap<String, JsonElement>()
  for ((key, value) in root.orEmpty()) keys[key] = if (key == "scripts") scripts else value
  if ("scripts" !in keys) keys["scripts"] = scripts
  val text = printer(indentOf(was)).encodeToString(JsonObject.serializer(), JsonObject(keys))
  // A file that ended without a line break still ends without one.
  return if (was != null && was.isNotEmpty() && !was.endsWith("\n")) text else text + "\n"
}

/** What a file is indented by: the white space before its first indented line. Two spaces for no file, and for a file on one line. */
internal fun indentOf(text: String?): String =
  text?.let { Regex("\\n([ \\t]+)\\S").find(it) }?.groupValues?.get(1) ?: "  "

@OptIn(ExperimentalSerializationApi::class)
private fun printer(indent: String) = Json {
  prettyPrint = true
  prettyPrintIndent = indent
}
