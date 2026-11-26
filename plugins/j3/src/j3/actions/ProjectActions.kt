package j3.actions

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.Path

/** One entry of a repository's `j3.json`: a command the user can run from the thread panel. */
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
      fun broken(why: String) = ProjectActions(emptyList(), why)
      val root = try {
        Json.parseToJsonElement(Files.readString(file))
      }
      catch (_: Exception) {
        return broken("$FILE_NAME could not be read: it is not valid JSON.")
      }
      if (root !is JsonObject) return broken("$FILE_NAME could not be read: it must be an object with a \"scripts\" list.")
      val list = root["scripts"] ?: return ProjectActions(emptyList(), null)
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
      return ProjectActions(scripts, null)
    }
  }
}
