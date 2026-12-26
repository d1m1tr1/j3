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
import java.nio.file.attribute.PosixFilePermissions

/** One entry of a repository's `j3.json`: a command the user can run from the thread's tab. */
data class ProjectScript(
  val name: String, val command: String, val runOnWorktreeCreate: Boolean = false,
  /** The resources of the project that only one thread may hold, and that this command needs while it runs. */
  val needs: List<String> = emptyList(),
  /** What the command is for, when the file says so: only then does a run of it by the agent get a card of its result. */
  val kind: CommandKind? = null,
  /** The pattern that counts the line of the result, as the file gives it: one group for what passed, or two. Checked when the file is read ([summaryProblem]). */
  val summary: String? = null,
)

/**
 * The scripts a repository declares in `j3.json` at its root, for example
 * `{"scripts":[{"name":"Setup","command":"npm install","runOnWorktreeCreate":true},{"name":"Test","command":"npm test"}]}`.
 *
 * A file with anything wrong in it offers no scripts at all and says what is wrong in [problem]: running half of a
 * broken setup is worse than running none of it. Keys j3 does not know are ignored.
 */
data class ProjectActions(
  val scripts: List<ProjectScript>, val problem: String?, val copyToWorktree: List<String> = emptyList(),
  /** The names the file declares under `resources`: things only one thread may hold at a time. */
  val resources: List<String> = emptyList(),
) {
  /** What to run in a new worktree before the agent starts, in file order. */
  val setupCommands: List<String> get() = scripts.filter { it.runOnWorktreeCreate }.map { it.command }

  /**
   * What the commands of [setupCommands] need, by command: only those that need a resource. A command that needs
   * a name the file does not declare has a problem, and does not run. Two scripts with the same command are one
   * command here, under the name of the first, that needs what either needs.
   */
  val setupNeeds: Map<String, SetupNeed> get() =
    scripts.filter { it.runOnWorktreeCreate && it.needs.isNotEmpty() }.groupBy { it.command }.mapValues { (_, same) ->
      SetupNeed(same.first().name, same.flatMap { it.needs }.distinct(), same.firstNotNullOfOrNull { needsProblem(it, resources) })
    }

  /** [setupCommands] and [setupNeeds] of this one reading of the file. */
  val setup: SetupRead get() = SetupRead(setupCommands, setupNeeds)

  companion object {
    const val FILE_NAME = "j3.json"

    fun load(repository: String): ProjectActions {
      val file = Path.of(repository, FILE_NAME)
      if (!Files.isRegularFile(file)) return ProjectActions(emptyList(), null)
      val text = try {
        readBounded(file) ?: return ProjectActions(emptyList(), TOO_LARGE)
      }
      catch (_: Exception) {
        return ProjectActions(emptyList(), "$FILE_NAME could not be read: it is not valid JSON.")
      }
      return parse(text)
    }

    /** No list of commands is as large as this. A larger file is not read: not for its commands, and not to be written again. */
    const val MAX_BYTES = 1_048_576
    const val TOO_LARGE = "$FILE_NAME is larger than 1 MB, so j3 does not read it."

    /**
     * The text of [file], read once and of at most [MAX_BYTES]; null for a larger file. A file that grows while it
     * is read is not read past the limit.
     */
    fun readBounded(file: Path): String? {
      val bytes = Files.newInputStream(file).use { it.readNBytes(MAX_BYTES + 1) }
      return if (bytes.size > MAX_BYTES) null else String(bytes, Charsets.UTF_8)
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
      // The files for worktrees: paths as text, exactly as they are written, each said once. What they may name is decided where they are copied.
      val copy = when (val listed = root[COPY_KEY]) {
        null -> emptyList()
        is JsonArray -> listed.map { (it as? JsonPrimitive)?.takeIf { path -> path.isString }?.content?.takeIf { path -> path.isNotBlank() } ?: return broken(COPY_PROBLEM) }.distinct()
        else -> return broken(COPY_PROBLEM)
      }
      // The things only one thread may hold: names the project declares. Each is exclusive: there is no other kind.
      val resources = when (val declared = root[RESOURCES_KEY]) {
        null -> emptyList()
        is JsonObject -> declared.entries.map { (name, about) ->
          // Left out, or the word true and nothing else: not a text, a list or an object.
          val exclusive = (about as? JsonObject ?: return broken(RESOURCES_PROBLEM))["exclusive"]
          if (!resourceName(name) || (exclusive != null && ((exclusive as? JsonPrimitive)?.takeIf { !it.isString }?.content != "true"))) return broken(RESOURCES_PROBLEM)
          name
        }
        else -> return broken(RESOURCES_PROBLEM)
      }
      val list = root["scripts"] ?: return ProjectActions(emptyList(), null, copy, resources) to root
      if (list !is JsonArray) return broken("$FILE_NAME could not be read: \"scripts\" must be a list of scripts.")
      val scripts = ArrayList<ProjectScript>()
      for ((index, entry) in list.withIndex()) {
        val script = entry as? JsonObject
        val name = (script?.get("name") as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
        val command = (script?.get("command") as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
        if (name.isEmpty() || command.isEmpty()) return broken("$FILE_NAME: script ${index + 1} needs a name and a command.")
        if (scripts.any { it.name == name }) return broken("$FILE_NAME: two scripts are called \"$name\".")
        val onCreate = (script?.get("runOnWorktreeCreate") as? JsonPrimitive)?.content == "true"
        val needs = when (val named = script?.get(NEEDS_KEY)) {
          null -> emptyList()
          is JsonArray -> named.map { (it as? JsonPrimitive)?.takeIf { need -> need.isString }?.content?.takeIf(::resourceName) ?: return broken("$FILE_NAME: \"$NEEDS_KEY\" of script ${index + 1} must be a list of names of resources.") }.distinct()
          else -> return broken("$FILE_NAME: \"$NEEDS_KEY\" of script ${index + 1} must be a list of names of resources.")
        }
        // What the command is for, and the pattern that counts its result. Either is the project's to say, and either
        // can be wrong: a kind j3 does not know, or a pattern that is too long or no pattern, is a problem of the file.
        val kind = when (val said = script?.get(KIND_KEY)) {
          null -> null
          else -> (said as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { CommandKind.of(it) }
                  ?: return broken("$FILE_NAME: \"$KIND_KEY\" of script ${index + 1} must be \"test\", \"build\" or \"lint\".")
        }
        val summary = when (val said = script?.get(SUMMARY_KEY)) {
          null -> null
          else -> {
            val pattern = (said as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return broken("$FILE_NAME: \"$SUMMARY_KEY\" of script ${index + 1} must be a pattern, as text.")
            summaryProblem(pattern)?.let { return broken("$FILE_NAME: \"$SUMMARY_KEY\" of script ${index + 1} cannot be used: $it.") }
            pattern
          }
        }
        scripts += ProjectScript(name, command, onCreate, needs, kind, summary)
      }
      return ProjectActions(scripts, null, copy, resources) to root
    }

    /**
     * Adds the script [name] with [command] to the `j3.json` of [repository], as [withScript] writes it. [readText]
     * is the file as it was when the user was asked: null for no file. Returns why nothing was written, or null
     * when the file was written. Reads and writes a file: not for the UI thread.
     */
    fun add(repository: String, name: String, command: String, readText: String?, expectedFolder: FolderId? = null): String? =
      write(repository, readText, expectedFolder) { withScript(it, name, command) }

    /**
     * Adds [paths] to the `copyToWorktree` list of the `j3.json` of [repository], as [withCopyPaths] writes it, under
     * the rules of [write]: the file is read here and is not written over when it changed since. Returns why nothing
     * was written, or null. Reads and writes a file: not for the UI thread. [afterRead] is a seam for tests.
     */
    fun addCopyPaths(repository: String, paths: List<String>, afterRead: () -> Unit = {}): String? {
      val file = Path.of(repository, FILE_NAME)
      val folder = folderId(repository)
      val was = try {
        if (Files.isSymbolicLink(file)) return "$FILE_NAME is a link, and j3 does not write through a link."
        if (Files.exists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) readBounded(file) ?: return TOO_LARGE else null
      }
      catch (_: Exception) {
        return "$FILE_NAME could not be read, so it was not written."
      }
      afterRead()
      return write(repository, was, folder) { withCopyPaths(it, paths) }
    }

    /** Gives [temporary] the permissions of [file], or `rw-r--r--` when there is no file. A file system without POSIX permissions is left as it is. */
    private fun keepPermissions(file: Path, temporary: Path) {
      try {
        val permissions = if (Files.exists(file)) Files.getPosixFilePermissions(file) else PosixFilePermissions.fromString("rw-r--r--")
        Files.setPosixFilePermissions(temporary, permissions)
      }
      catch (_: UnsupportedOperationException) {
      }
    }

    /**
     * Writes the `j3.json` of [repository] as [change] makes it from the file's text. Nothing is written when the
     * folder or the file is a link, when the folder is no longer [expectedFolder] (the folder it was when the
     * user was asked; null for not known), when the file is no longer [readText], or when [change] refuses. The
     * new text goes to a file beside it first and takes its place in one step: the file is never half written.
     *
     * Writes of j3 to one file happen one at a time, and the file is compared again just before its new text takes
     * its place. Another program that saves the file, or puts another folder in the folder's place, in that last
     * moment is not seen. Whoever can do that can write the file itself: j3 does not defend the user's folder
     * against a program that has the user's rights in it.
     */
    fun write(repository: String, readText: String?, expectedFolder: FolderId? = null, change: (String?) -> AddScript): String? {
      val given = Path.of(repository)
      if (!Files.isDirectory(given)) return "$FILE_NAME was not written: $repository is not a folder."
      if (Files.isSymbolicLink(given)) return "$FILE_NAME was not written: its folder is a link."
      // Everything from here on is done in the folder as it really is: a link that takes the place of a folder
      // above it afterwards does not move the write.
      val id = folderId(repository) ?: return "$FILE_NAME was not written: $repository is not a folder."
      if (expectedFolder != null && id != expectedFolder) return CHANGED_ON_DISK
      val folder = id.real
      val file = folder.resolve(FILE_NAME)
      if (Files.isRegularFile(file) && runCatching { Files.size(file) > MAX_BYTES }.getOrDefault(false)) return TOO_LARGE
      fun now(): Result<String?> = runCatching { if (Files.exists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) (readBounded(file) ?: error("too large")) else null }
      synchronized(lockOf(file)) {
        if (Files.isSymbolicLink(file)) return "$FILE_NAME is a link, and j3 does not write through a link."
        if (Files.exists(file) && !Files.isRegularFile(file)) return "$FILE_NAME is not a file, so it was not written."
        val before = now().getOrElse { return "$FILE_NAME could not be read, so it was not written." }
        if (before != readText) return CHANGED_ON_DISK
        val text = when (val changed = change(before)) {
          is AddScript.Refused -> return changed.reason
          is AddScript.Ok -> changed.text
        }
        var temporary: Path? = null
        return try {
          temporary = Files.createTempFile(folder, ".$FILE_NAME.", ".tmp")
          Files.writeString(temporary, text)
          keepPermissions(file, temporary)
          // Once more, as late as can be: what was saved meanwhile is not written over.
          // One reading, which must have worked and must be the text that was read. And the folder is still that folder.
          val last = now()
          if (Files.isSymbolicLink(file) || last.isFailure || last.getOrNull() != readText || folderId(repository) != id) {
            Files.deleteIfExists(temporary)
            return CHANGED_ON_DISK
          }
          Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
          null
        }
        catch (e: Exception) {
          temporary?.let { runCatching { Files.deleteIfExists(it) } }
          "$FILE_NAME could not be written."
        }
      }
    }

    /**
     * Removes the `j3.json` of [repository], under the rules of [write]: only the file that is still [readText], in
     * the folder that is still [expectedFolder], and never a link. Returns why it was not removed, or null.
     */
    fun remove(repository: String, readText: String, expectedFolder: FolderId? = null): String? {
      val given = Path.of(repository)
      if (!Files.isDirectory(given)) return "$FILE_NAME was not removed: $repository is not a folder."
      if (Files.isSymbolicLink(given)) return "$FILE_NAME was not removed: its folder is a link."
      val id = folderId(repository) ?: return "$FILE_NAME was not removed: $repository is not a folder."
      if (expectedFolder != null && id != expectedFolder) return CHANGED_ON_DISK
      val file = id.real.resolve(FILE_NAME)
      synchronized(lockOf(file)) {
        if (Files.isSymbolicLink(file)) return "$FILE_NAME is a link, and j3 does not remove a link."
        val now = try {
          if (Files.isRegularFile(file)) Files.readString(file) else null
        }
        catch (_: Exception) {
          return "$FILE_NAME could not be read, so it was not removed."
        }
        if (now != readText || folderId(repository) != id) return CHANGED_ON_DISK
        return try {
          Files.delete(file)
          null
        }
        catch (_: Exception) {
          "$FILE_NAME could not be removed."
        }
      }
    }

    /** One lock for each file j3 writes, by its real path, for as long as the app runs. */
    private val locks = java.util.concurrent.ConcurrentHashMap<Path, Any>()
    private fun lockOf(file: Path): Any = locks.computeIfAbsent(file) { Any() }

    const val CHANGED_ON_DISK = "$FILE_NAME changed on disk. Try again."

    /** The key of the files that are copied into each new worktree: paths from the top of the repository. */
    const val COPY_KEY = "copyToWorktree"
    const val RESOURCES_KEY = "resources"
    const val NEEDS_KEY = "needs"
    const val KIND_KEY = "kind"
    const val SUMMARY_KEY = "summary"
    const val RESOURCES_PROBLEM = "$FILE_NAME could not be read: \"$RESOURCES_KEY\" must be an object of names, each with {\"exclusive\": true}. A name is $RESOURCE_NAME_RULE."
    const val COPY_PROBLEM = "$FILE_NAME could not be read: \"$COPY_KEY\" must be a list of paths."
  }
}

/**
 * A folder as it was at one moment: where it really is, and which folder of the disk it is ([key], as the file
 * system names it). A folder that was removed and made again under the same name has another key.
 */
data class FolderId(val real: Path, val key: Any?)

/** [FolderId] of [folder] now; null when it is no folder, or cannot be asked. Asks the file system: not for the UI thread. */
fun folderId(folder: String): FolderId? = runCatching {
  val real = Path.of(folder).toRealPath()
  val attributes = Files.readAttributes(real, java.nio.file.attribute.BasicFileAttributes::class.java, java.nio.file.LinkOption.NOFOLLOW_LINKS)
  // Java knows no such name on Windows, and Windows gives a folder that is made again at once the time of the one before: Windows itself is asked.
  val key = attributes.fileKey() ?: if (j3.agents.ON_WINDOWS) j3.ui.panel.folderIdentity(real) else null
  // A file system that has no name of its own for a folder says when the folder was made: one made again is younger.
  if (attributes.isDirectory) FolderId(real, key ?: attributes.creationTime()) else null
}.getOrNull()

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

/**
 * The text of a `j3.json` with [paths] in its list of files for worktrees, each once, behind those it has. [json] is
 * the file's text; null means there is no file. Every other key stays, in its order, and no list of scripts is
 * written into a file that had none. Only paths that name a file inside the project are added
 * ([j3.worktrees.copyNames]). A file with a problem is not changed: the problem is the refusal.
 *
 * With [replace] the list becomes [paths], in their order: a path that is not among them is taken out, an empty
 * list takes the key away, and the same list gives the text back as it is.
 */
fun withCopyPaths(json: String?, paths: List<String>, replace: Boolean = false): AddScript {
  val (actions, root) = if (json == null) ProjectActions(emptyList(), null) to null else ProjectActions.read(json)
  actions.problem?.let { return AddScript.Refused(it) }
  if (replace) {
    // What the file lists stays as it is written while it is still wanted; what is new must be a path of the project.
    val list = paths.distinct().filter { it in actions.copyToWorktree || j3.worktrees.copyNames(it) != null }
    if (json == null) {
      if (list.isEmpty()) return AddScript.Refused("Nothing to write: no file is ticked.")
    }
    else if (list == actions.copyToWorktree && (list.isNotEmpty() || root?.containsKey(ProjectActions.COPY_KEY) != true)) return AddScript.Ok(json)
    val keys = LinkedHashMap<String, JsonElement>()
    for ((key, value) in root.orEmpty()) if (key != ProjectActions.COPY_KEY) keys[key] = value else if (list.isNotEmpty()) keys[key] = JsonArray(list.map { JsonPrimitive(it) })
    if (ProjectActions.COPY_KEY !in keys && list.isNotEmpty()) keys[ProjectActions.COPY_KEY] = JsonArray(list.map { JsonPrimitive(it) })
    val text = printer(indentOf(json)).encodeToString(JsonObject.serializer(), JsonObject(keys))
    return AddScript.Ok(if (json != null && json.isNotEmpty() && !json.endsWith("\n")) text else text + "\n")
  }
  val wanted = paths.filter { j3.worktrees.copyNames(it) != null }.distinct()
  if (wanted.isEmpty()) return AddScript.Refused("Nothing to add: these paths are not files inside the project.")
  val added = wanted.filter { it !in actions.copyToWorktree }
  if (added.isEmpty()) return AddScript.Refused("${ProjectActions.FILE_NAME} lists these files already.")
  val list = JsonArray((root?.get(ProjectActions.COPY_KEY) as? JsonArray).orEmpty() + added.map { JsonPrimitive(it) })
  val keys = LinkedHashMap<String, JsonElement>()
  for ((key, value) in root.orEmpty()) keys[key] = if (key == ProjectActions.COPY_KEY) list else value
  if (ProjectActions.COPY_KEY !in keys) keys[ProjectActions.COPY_KEY] = list
  val text = printer(indentOf(json)).encodeToString(JsonObject.serializer(), JsonObject(keys))
  return AddScript.Ok(if (json != null && json.isNotEmpty() && !json.endsWith("\n")) text else text + "\n")
}
