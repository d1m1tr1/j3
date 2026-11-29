package j3.setup

import j3.ui.chat.plainLine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** The kinds of things an agent brings with it, in the order the Details window lists them. */
enum class SetupGroup(val title: String) {
  INSTRUCTIONS("Instructions"), SKILLS("Skills"), COMMANDS("Commands"), PLUGINS("Plugins"), MCP("MCP servers"), HOOKS("Hooks"), SUBAGENTS("Subagents"),
}

/**
 * One thing of the setup: its [name], a line about it, where it comes from (`User`, `Project`, `Plugin x`), and
 * the file to open for it, when there is one. Names and descriptions only: never a value of a setting.
 */
data class SetupRow(val name: String, val detail: String = "", val source: String = "", val file: Path? = null)

/** What was found for an agent in a home folder and a work folder. A group with nothing in it is not in the map. */
data class AgentSetup(val groups: Map<SetupGroup, List<SetupRow>> = emptyMap())

/** Reads what an agent of one kind brings with it. Reads the disk within [SetupBudget]: not for the UI thread. */
interface AgentSetupReader {
  fun read(home: Path, folder: Path): AgentSetup
}

/** The reader for the agent with this id; null for an agent j3 knows no folders of, such as one the user defined. */
fun setupReaderFor(agentId: String): AgentSetupReader? = when (agentId) {
  "claude" -> ClaudeSetupReader()
  "codex" -> CodexSetupReader()
  else -> null
}

const val MCP_NOTE = "Servers set in the agent's own account file are not listed."

/** A group as the Details window draws it: its title with the count, its rows, and whether it starts closed. */
data class SetupGroupView(val group: SetupGroup, val title: String, val count: Int, val rows: List<SetupRow>, val collapsed: Boolean, val note: String? = null)

/** A name of the agent's or of a file's, as it is shown: one line, cut at [max]. Never used as a path. */
fun clipName(name: String, max: Int = 60): String {
  val line = name.replace(Regex("\\s+"), " ").trim()
  return if (line.length <= max) line else line.take(max - 1) + "…"
}

/**
 * The groups of "Agent setup" for a thread: what [setup] found, with [commands], what the agent announced for the
 * session, as the group Commands. An agent with no reader ([setup] null) has Commands alone. A group with nothing
 * in it is not drawn; one with more than five rows starts closed. The MCP group says what it cannot list.
 */
fun setupView(setup: AgentSetup?, commands: List<String>): List<SetupGroupView> {
  val announced = commands.map { SetupRow(clipName(it.removePrefix("/").let { name -> "/$name" })) }
  return SetupGroup.entries.mapNotNull { group ->
    val rows = when (group) {
      // What the agent announced is exact; the files of commands are named only while it has announced nothing.
      SetupGroup.COMMANDS -> announced.ifEmpty { setup?.groups?.get(group).orEmpty() }
      else -> setup?.groups?.get(group).orEmpty()
    }.map { it.copy(name = clipName(it.name), detail = clipName(plainLine(it.detail), 120)) }
    if (rows.isEmpty()) null
    else SetupGroupView(group, group.title, rows.size, rows, collapsed = rows.size > 5, note = MCP_NOTE.takeIf { group == SetupGroup.MCP })
  }
}

/** How much one reading of a setup may cost: files opened or listed, and the size of each. */
class SetupBudget(private var files: Int = 500, val bytes: Long = 256 * 1024) {
  /** Takes one file from the budget; false when none is left. */
  fun take(): Boolean = files > 0 && run { files--; true }
}

/** The files j3 never opens, whatever names them: the agents' account and sign-in files. */
internal fun neverOpened(file: Path): Boolean {
  val name = file.fileName?.toString()?.lowercase() ?: return true
  return name == ".claude.json" || name == "auth.json" || "credential" in name || "token" in name || "secret" in name || name.startsWith(".env")
}

/**
 * The text of [file], when it is a plain file inside [scanned], links resolved, that the budget lets be read: null
 * for a file that is not there, too large, a link out of the scanned folder, or one of the files j3 never opens.
 */
internal fun readInScan(file: Path, scanned: Path, budget: SetupBudget): String? {
  if (neverOpened(file) || !budget.take()) return null
  return try {
    val real = file.toRealPath()
    if (!real.startsWith(scanned.toRealPath()) || neverOpened(real) || !Files.isRegularFile(real) || Files.size(real) > budget.bytes) null
    else Files.newInputStream(real).use { String(it.readNBytes(budget.bytes.toInt()), Charsets.UTF_8) }
  }
  catch (_: IOException) {
    null
  }
}

/**
 * The entries of [dir], when it is a folder inside [scanned], links resolved: as many as the budget has left, by
 * name. A folder of any size is read no further than that: the rest of it is not looked at.
 */
internal fun listInScan(dir: Path, scanned: Path, budget: SetupBudget): List<Path> = try {
  if (!Files.isDirectory(dir) || !dir.toRealPath().startsWith(scanned.toRealPath())) emptyList()
  else Files.newDirectoryStream(dir).use { stream ->
    val taken = ArrayList<Path>()
    val entries = stream.iterator()
    while (entries.hasNext() && budget.take()) taken.add(entries.next())
    taken.sortedBy { it.fileName.toString() }
  }
}
catch (_: IOException) {
  emptyList()
}

/**
 * Whether [file] may be named as a row and opened as a tab: a plain file that is there, that is not one of the
 * files j3 never opens, and that is no link to one. Asked when a row is made, and again when its file is opened.
 */
fun safeToOpen(file: Path): Boolean = try {
  val real = file.toRealPath()
  !neverOpened(file) && !neverOpened(real) && Files.isRegularFile(real)
}
catch (_: IOException) {
  false
}

/** An instruction file in [dir] as a row: only a file that lies in that folder itself, links resolved, and is safe to open. */
private fun instruction(dir: Path, name: String, detail: String, source: String, budget: SetupBudget): SetupRow? {
  val file = dir.resolve(name)
  if (!Files.exists(file) || !budget.take() || !safeToOpen(file)) return null
  val inside = try { file.toRealPath().startsWith(dir.toRealPath()) } catch (_: IOException) { false }
  return if (inside) SetupRow(name, detail, source, file) else null
}

/**
 * The folder of a plugin that its list names as [installPath]: only a whole path that lies inside [pluginHome],
 * the folder of plugins, with its dots and its links resolved. Null for any other: nothing of it is read.
 */
internal fun pluginFolder(installPath: String, pluginHome: Path): Path? = try {
  val named = Path.of(installPath)
  if (!named.isAbsolute) null else named.toRealPath().takeIf { it.startsWith(pluginHome.toRealPath()) && it != pluginHome.toRealPath() }
}
catch (_: Exception) {
  null
}

/** `name` and `description` from the lines between the two `---` at the top of a Markdown file. Nothing else of it is kept. */
internal fun frontMatter(text: String): Map<String, String> {
  val lines = text.lineSequence().toList()
  if (lines.firstOrNull()?.trim() != "---") return emptyMap()
  val found = HashMap<String, String>()
  for (line in lines.drop(1)) {
    if (line.trim() == "---") break
    val key = line.substringBefore(':', "").trim()
    val value = line.substringAfter(':').trim().trim('"', '\'')
    // A key with nothing after it says nothing: the file's own name stands for it.
    if ((key == "name" || key == "description") && value.isNotBlank()) found[key] = value
  }
  return found
}

private val lenient = Json { ignoreUnknownKeys = true; isLenient = true }

/** The names of the entries of the object [key] of the JSON [text]: the names alone, never what they hold. Empty for any other shape. */
internal fun jsonNames(text: String?, key: String): List<String> {
  val root = try { text?.let { lenient.parseToJsonElement(it) } } catch (_: Exception) { null }
  return ((root as? JsonObject)?.get(key) as? JsonObject)?.keys?.toList().orEmpty()
}

/** An installed plugin as its list names it. */
internal data class InstalledPlugin(val name: String, val version: String, val path: String?)

/**
 * The plugins of Claude's `installed_plugins.json`: an object `plugins` whose entries are named `name@source` and
 * hold an object, or a list of them, with `version` and `installPath`. Any other shape gives nothing.
 */
internal fun installedPlugins(text: String?): List<InstalledPlugin> {
  val root = try { text?.let { lenient.parseToJsonElement(it) } } catch (_: Exception) { null }
  val plugins = (root as? JsonObject)?.get("plugins") as? JsonObject ?: return emptyList()
  return plugins.entries.mapNotNull { (id, value) ->
    val entry = when (value) {
      is JsonObject -> value
      is JsonArray -> value.firstOrNull() as? JsonObject
      else -> null
    } ?: return@mapNotNull null
    fun text(key: String) = (entry[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    InstalledPlugin(id.substringBefore('@'), text("version").orEmpty(), text("installPath"))
  }
}

/** The folders from [folder] up to the top of its repository, the folder first: the folder alone when it is in none. Twenty at most. */
internal fun upToRepository(folder: Path): List<Path> {
  val way = ArrayList<Path>()
  var at: Path? = folder
  while (at != null && way.size < 20) {
    way.add(at)
    if (Files.exists(at.resolve(".git"), LinkOption.NOFOLLOW_LINKS)) return way
    at = at.parent
  }
  return listOf(folder)
}

/** The skills of the folder [skills]: each folder in it with a `SKILL.md`, named by that file or by its folder. */
internal fun skillsIn(skills: Path, scanned: Path, source: String, budget: SetupBudget): List<SetupRow> =
  listInScan(skills, scanned, budget).mapNotNull { dir ->
    val file = dir.resolve("SKILL.md")
    val about = frontMatter(readInScan(file, scanned, budget) ?: return@mapNotNull null)
    SetupRow(about["name"] ?: dir.fileName.toString(), about["description"].orEmpty(), source, file)
  }

/** The Markdown files of [dir], and of the folders in it when [deep], as rows named by their front matter or their file. */
internal fun markdownIn(dir: Path, scanned: Path, source: String, budget: SetupBudget, deep: Boolean = false, depth: Int = 0): List<SetupRow> =
  listInScan(dir, scanned, budget).flatMap { entry ->
    when {
      Files.isDirectory(entry) -> if (deep && depth < 4) markdownIn(entry, scanned, source, budget, deep, depth + 1) else emptyList()
      entry.fileName.toString().endsWith(".md") -> {
        val about = readInScan(entry, scanned, budget)?.let { frontMatter(it) } ?: return@flatMap emptyList()
        listOf(SetupRow(about["name"] ?: entry.fileName.toString().removeSuffix(".md"), about["description"].orEmpty(), source, entry))
      }
      else -> emptyList()
    }
  }

private fun grouped(vararg groups: Pair<SetupGroup, List<SetupRow>>): AgentSetup = AgentSetup(groups.filter { it.second.isNotEmpty() }.toMap())

/**
 * What Claude Code brings: read from `<home>/.claude` and from the work folder, as its documentation says where
 * each thing is kept. `~/.claude.json` is never opened, so servers set there are not listed.
 */
class ClaudeSetupReader : AgentSetupReader {
  override fun read(home: Path, folder: Path): AgentSetup {
    val budget = SetupBudget()
    val user = home.resolve(".claude")
    val project = folder.resolve(".claude")
    val plugins = installedPlugins(readInScan(user.resolve("plugins/installed_plugins.json"), user, budget))
    // A plugin's folder is read only where the list says it is and only inside the folder of plugins.
    val pluginHome = user.resolve("plugins")
    val pluginFolders = plugins.mapNotNull { plugin -> plugin.path?.let { pluginFolder(it, pluginHome) }?.let { plugin to it } }

    val instructions = ArrayList<SetupRow>()
    for (dir in upToRepository(folder)) for (name in listOf("CLAUDE.md", ".claude/CLAUDE.md", "CLAUDE.local.md", "AGENTS.md")) {
      instruction(dir, name, if (dir == folder) "" else dir.fileName?.toString().orEmpty(), "Project", budget)?.let { instructions += it }
    }
    instruction(user, "CLAUDE.md", "", "User", budget)?.let { instructions += it }

    val skills = skillsIn(user.resolve("skills"), user, "User", budget) + skillsIn(project.resolve("skills"), folder, "Project", budget) +
                 pluginFolders.flatMap { (plugin, at) -> skillsIn(at.resolve("skills"), pluginHome, "Plugin ${plugin.name}", budget) }
    val commands = (markdownIn(project.resolve("commands"), folder, "Project", budget) + markdownIn(user.resolve("commands"), user, "User", budget)).map { it.copy(name = "/" + it.name) }
    val subagents = markdownIn(project.resolve("agents"), folder, "Project", budget, deep = true) + markdownIn(user.resolve("agents"), user, "User", budget, deep = true) +
                    pluginFolders.flatMap { (plugin, at) -> markdownIn(at.resolve("agents"), pluginHome, "Plugin ${plugin.name}", budget) }
    val hooks = listOf(user.resolve("settings.json") to (user to "User settings"), project.resolve("settings.json") to (folder to "Project settings"), project.resolve("settings.local.json") to (folder to "Local settings"))
      .flatMap { (file, where) -> jsonNames(readInScan(file, where.first, budget), "hooks").map { SetupRow(it, "", where.second, file) } } +
                pluginFolders.flatMap { (plugin, at) -> at.resolve("hooks/hooks.json").let { file -> jsonNames(readInScan(file, pluginHome, budget), "hooks").map { SetupRow(it, "", "Plugin ${plugin.name}", file) } } }
    val mcp = folder.resolve(".mcp.json").let { file -> jsonNames(readInScan(file, folder, budget), "mcpServers").map { SetupRow(it, "", "Project", file) } } +
              pluginFolders.flatMap { (plugin, at) -> at.resolve(".mcp.json").let { file -> jsonNames(readInScan(file, pluginHome, budget), "mcpServers").map { SetupRow(it, "", "Plugin ${plugin.name}", file) } } }
    return grouped(
      SetupGroup.INSTRUCTIONS to instructions, SetupGroup.SKILLS to skills, SetupGroup.COMMANDS to commands,
      SetupGroup.PLUGINS to plugins.map { SetupRow(it.name, it.version) }, SetupGroup.MCP to mcp, SetupGroup.HOOKS to hooks, SetupGroup.SUBAGENTS to subagents,
    )
  }
}

/** The names of the tables `[<table>.<name>]` of a TOML text, by the lines that open them alone: no value is looked at. */
internal fun tomlTables(text: String?, table: String): List<String> {
  val head = Regex("""^\s*\[\[?\s*""" + Regex.escape(table) + """\.(?:"([^"\]]+)"|'([^'\]]+)'|([A-Za-z0-9_-]+))""")
  return text.orEmpty().lineSequence().mapNotNull { line -> head.find(line)?.let { it.groupValues.drop(1).first { name -> name.isNotEmpty() } } }.distinct().toList()
}

/** Whether a TOML text has the table [table] or a table below it. */
internal fun tomlHasTable(text: String?, table: String): Boolean =
  text.orEmpty().lineSequence().any { Regex("""^\s*\[\[?\s*""" + Regex.escape(table) + """\s*[.\]]""").containsMatchIn(it) }

/**
 * What Codex brings: skills in `.agents/skills`, its instruction files, and from its `config.toml` the names of
 * the tables of servers, plugins and agents, and whether hooks are set. Where Codex keeps its plugins' own files,
 * its hooks file, its prompts and its agents' definitions is not confirmed, and is not read.
 */
class CodexSetupReader : AgentSetupReader {
  override fun read(home: Path, folder: Path): AgentSetup {
    val budget = SetupBudget()
    val way = upToRepository(folder)
    val instructions = ArrayList<SetupRow>()
    val own = home.resolve(".codex")
    listOf("AGENTS.override.md", "AGENTS.md").firstOrNull { Files.exists(own.resolve(it)) }?.let { name -> instruction(own, name, "", "User", budget) }?.let { instructions += it }
    // From the top of the repository down to the folder, as Codex reads them.
    for (dir in way.asReversed()) {
      instruction(dir, "AGENTS.md", if (dir == folder) "" else dir.fileName?.toString().orEmpty(), "Project", budget)?.let { instructions += it }
    }
    val top = way.last()
    val skills = way.flatMap { skillsIn(it.resolve(".agents/skills"), top, "Project", budget) } + skillsIn(home.resolve(".agents/skills"), home.resolve(".agents"), "User", budget)
    val configs = listOf(own.resolve("config.toml") to (own to "User config"), folder.resolve(".codex/config.toml") to (folder to "Project config"))
      .mapNotNull { (file, where) -> readInScan(file, where.first, budget)?.let { Triple(file, where.second, it) } }
    fun tables(table: String) = configs.flatMap { (file, source, text) -> tomlTables(text, table).map { SetupRow(it, "", source, file) } }
    val hooks = configs.filter { tomlHasTable(it.third, "hooks") }.map { (file, source, _) -> SetupRow("hooks are set", "", source, file) }
    return grouped(
      SetupGroup.INSTRUCTIONS to instructions, SetupGroup.SKILLS to skills, SetupGroup.PLUGINS to tables("plugins"),
      SetupGroup.MCP to tables("mcp_servers"), SetupGroup.HOOKS to hooks, SetupGroup.SUBAGENTS to tables("agents"),
    )
  }
}
