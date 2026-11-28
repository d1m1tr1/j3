package j3.actions

import j3.J3Paths
import j3.worktrees.SetupApprovals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** The files of a repository's top folder that say which commands it has. A lock file or a wrapper says so by being there. */
val SUGGESTION_FILES: List<String> = listOf(
  "package.json", "package-lock.json", "pnpm-lock.yaml", "yarn.lock", "bun.lock", "bun.lockb", "Makefile", "gradlew", "mvnw", "pom.xml",
  "Cargo.toml", "go.mod", "pyproject.toml", "requirements.txt", "composer.json",
)

private const val SUGGESTION_FILE_LIMIT = 262_144
private const val MAX_SUGGESTIONS = 12

/**
 * [SUGGESTION_FILES] as the folder [repository] has them, by name. A file is read up to a limit, and a link or a
 * folder of such a name is not read. Reads files: not for the UI thread. No command is run.
 */
fun readSuggestionFiles(repository: String): Map<String, String> {
  val read = LinkedHashMap<String, String>()
  for (name in SUGGESTION_FILES) {
    val file = Path.of(repository, name)
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue
    read[name] = try {
      Files.newInputStream(file).use { String(it.readNBytes(SUGGESTION_FILE_LIMIT), Charsets.UTF_8) }
    }
    catch (_: Exception) {
      continue
    }
  }
  return read
}

/** Where a suggestion stands in the list: setup, then dev or start, build, test, lint, then everything else. */
private fun rank(name: String): Int = when (name.lowercase()) {
  "dev", "start", "serve" -> 1
  "build" -> 2
  "test" -> 3
  "lint" -> 4
  else -> 5
}

private val MAKE_TARGET = Regex("^([A-Za-z0-9][A-Za-z0-9_.-]*)\\s*:(?!=)")

private fun scriptNames(json: String): List<String> = try {
  ((Json.parseToJsonElement(json) as? JsonObject)?.get("scripts") as? JsonObject)?.keys?.filter { it.isNotBlank() }.orEmpty()
}
catch (_: Exception) {
  emptyList()
}

private fun isJsonObject(json: String): Boolean = try { Json.parseToJsonElement(json) is JsonObject } catch (_: Exception) { false }

/**
 * The commands a repository already declares, as suggestions for its `j3.json`. [files] are the contents of
 * [SUGGESTION_FILES] by name: see [readSuggestionFiles]. Worked out from those texts alone: no command is run and
 * no agent is asked. The usual ones come first, a name is used once, and there are at most twelve. Only the
 * installing of dependencies is suggested for a new worktree.
 */
fun suggestScripts(files: Map<String, String>): List<ProjectScript> {
  val found = ArrayList<Pair<Int, ProjectScript>>()
  fun add(rank: Int, name: String, command: String, setup: Boolean = false) {
    found += rank to ProjectScript(name, command, setup)
  }
  files["package.json"]?.takeIf { isJsonObject(it) }?.let { text ->
    val manager = when {
      "pnpm-lock.yaml" in files -> "pnpm"
      "yarn.lock" in files -> "yarn"
      "bun.lock" in files || "bun.lockb" in files -> "bun"
      else -> "npm"
    }
    add(0, "Setup", "$manager install", setup = true)
    for (name in scriptNames(text)) add(rank(name), name, "$manager run $name")
  }
  files["Makefile"]?.let { text ->
    for (line in text.lineSequence()) {
      val target = MAKE_TARGET.find(line)?.groupValues?.get(1) ?: continue
      add(rank(target), target, "make $target")
    }
  }
  if ("gradlew" in files) {
    add(2, "build", "./gradlew build")
    add(3, "test", "./gradlew test")
  }
  if ("mvnw" in files) add(3, "test", "./mvnw test") else if ("pom.xml" in files) add(3, "test", "mvn test")
  if ("Cargo.toml" in files) {
    add(2, "build", "cargo build")
    add(3, "test", "cargo test")
  }
  if ("go.mod" in files) {
    add(2, "build", "go build ./...")
    add(3, "test", "go test ./...")
  }
  val python = listOfNotNull(files["pyproject.toml"], files["requirements.txt"])
  if ("requirements.txt" in files) add(0, "Setup", "pip install -r requirements.txt", setup = true) else if ("pyproject.toml" in files) add(0, "Setup", "pip install -e .", setup = true)
  if (python.any { "pytest" in it }) add(3, "test", "pytest")
  files["composer.json"]?.takeIf { isJsonObject(it) }?.let { text ->
    add(0, "Setup", "composer install", setup = true)
    for (name in scriptNames(text)) add(rank(name), name, "composer $name")
  }
  val names = HashSet<String>()
  val out = ArrayList<ProjectScript>()
  // In the order of the ranks, and inside one rank as the files have them.
  for ((_, script) in found.sortedBy { it.first }) {
    if (out.size == MAX_SUGGESTIONS) break
    // A name that is taken: the command says which one this is.
    val name = if (names.add(script.name)) script.name else if (names.add(script.command)) script.command else continue
    out += script.copy(name = name)
  }
  return out
}

/**
 * A row of the dialog "Project commands". [was] is the name the script has in the file, for a row that came from
 * the file: its other keys are kept under that name. [include] is the tick of a suggestion: a row without it is not written.
 */
data class CommandRow(val name: String, val command: String, val runOnWorktreeCreate: Boolean = false, val was: String? = null, val include: Boolean = true)

/**
 * The text of a `j3.json` with [rows] as its list of scripts, in their order. [json] is the file's text; null means
 * there is no file. Every key j3 does not know stays: of the file, and of each script that is still there. A file
 * with a problem is not changed: the problem is the refusal.
 */
fun withScripts(json: String?, rows: List<CommandRow>): AddScript {
  val clean = rows.map { it.copy(name = it.name.trim(), command = it.command.trim()) }
  if (clean.any { it.name.isEmpty() || it.command.isEmpty() }) return AddScript.Refused("Every command needs a name and a command.")
  clean.groupBy { it.name }.entries.firstOrNull { it.value.size > 1 }?.let { return AddScript.Refused("Two commands are called \"${it.key}\".") }
  val (actions, root) = if (json == null) ProjectActions(emptyList(), null) to null else ProjectActions.read(json)
  actions.problem?.let { return AddScript.Refused(it) }
  val old = HashMap<String, JsonObject>()
  for (entry in (root?.get("scripts") as? JsonArray).orEmpty()) {
    val script = entry as? JsonObject ?: continue
    (script["name"] as? JsonPrimitive)?.content?.trim()?.let { old[it] = script }
  }
  val entries = clean.map { row ->
    val keys = LinkedHashMap<String, JsonElement>(row.was?.let { old[it] }.orEmpty())
    keys["name"] = JsonPrimitive(row.name)
    keys["command"] = JsonPrimitive(row.command)
    if (row.runOnWorktreeCreate) keys["runOnWorktreeCreate"] = JsonPrimitive(true) else keys.remove("runOnWorktreeCreate")
    JsonObject(keys)
  }
  return AddScript.Ok(printed(root, JsonArray(entries), json))
}

/** What becomes of a `j3.json` when its last command is removed. */
enum class LastRow { REMOVE_FILE, EMPTY_LIST }

/**
 * The file goes only when j3 made it ([createdByJ3]) and it holds nothing but the list ([otherKeys] is false): a
 * file somebody wrote, or added to, keeps an empty list.
 */
fun afterLastRow(createdByJ3: Boolean, otherKeys: Boolean): LastRow = if (createdByJ3 && !otherKeys) LastRow.REMOVE_FILE else LastRow.EMPTY_LIST

/** Whether the `j3.json` with the text [json] has a key beside its list of scripts. A text that is no object has none to keep. */
fun hasOtherKeys(json: String): Boolean = try {
  (Json.parseToJsonElement(json) as? JsonObject)?.keys.orEmpty().any { it != "scripts" }
}
catch (_: Exception) {
  false
}

/** The `j3.json` files j3 made itself, by where they really are. Kept in j3's own folder, one path a line. */
class CreatedCommands(private val file: Path = J3Paths.home().resolve("created-commands.txt")) {
  private fun key(path: Path): String = runCatching { path.parent.toRealPath().resolve(path.fileName).toString() }.getOrDefault(path.toAbsolutePath().normalize().toString())

  private fun read(): List<String> = try { if (Files.isRegularFile(file)) Files.readAllLines(file).filter { it.isNotBlank() } else emptyList() } catch (_: Exception) { emptyList() }

  private fun write(lines: List<String>) {
    Files.createDirectories(file.parent)
    val temporary = file.resolveSibling(file.fileName.toString() + ".tmp")
    Files.write(temporary, lines)
    Files.move(temporary, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
  }

  @Synchronized fun isCreated(path: Path): Boolean = key(path) in read()

  @Synchronized fun note(path: Path) {
    val key = key(path)
    val lines = read()
    if (key !in lines) write(lines + key)
  }

  @Synchronized fun forget(path: Path) {
    val key = key(path)
    val lines = read()
    if (key in lines) write(lines - key)
  }
}

/** What came of a save: why nothing was written ([problem]), and whether a file that was not there was made. */
data class CommandsSaved(val problem: String?, val newFile: Boolean)

/**
 * Saves the rows of the dialog to the `j3.json` of [folder]. [readText] and [expectedFolder] are the file and the
 * folder as the dialog read them: see [ProjectActions.write]. Rows that are not ticked are not written. With no row
 * left the file is removed or keeps an empty list: see [afterLastRow]. A file that was made is noted in [created].
 *
 * When the file was written and [approveFor] names a repository, the commands that are ticked for a new worktree
 * are approved for it in [approvals], as exactly that list: the user has just written them. Nothing is approved
 * when nothing was written. Reads and writes files: not for the UI thread.
 */
fun saveCommands(
  folder: String, readText: String?, expectedFolder: FolderId?, rows: List<CommandRow>, approveFor: String?,
  created: CreatedCommands = CreatedCommands(), approvals: SetupApprovals = SetupApprovals(),
): CommandsSaved {
  val kept = rows.filter { it.include }
  val file = Path.of(folder, ProjectActions.FILE_NAME)
  if (kept.isEmpty()) {
    if (readText == null) return CommandsSaved(null, newFile = false)
    if (afterLastRow(created.isCreated(file), hasOtherKeys(readText)) == LastRow.REMOVE_FILE) {
      val problem = ProjectActions.remove(folder, readText, expectedFolder)
      if (problem == null) created.forget(file)
      return CommandsSaved(problem, newFile = false)
    }
  }
  val problem = ProjectActions.write(folder, readText, expectedFolder) { withScripts(it, kept) }
  if (problem != null) return CommandsSaved(problem, newFile = false)
  if (readText == null) created.note(file)
  val setup = kept.filter { it.runOnWorktreeCreate }.map { it.command.trim() }
  if (approveFor != null && setup.isNotEmpty()) runCatching { approvals.approve(approveFor, setup) }
  return CommandsSaved(null, newFile = readText == null)
}
