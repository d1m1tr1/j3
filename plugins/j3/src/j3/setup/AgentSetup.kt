package j3.setup

import j3.agents.AgentCommand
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
 * the prose file to open for it, when there is one. Names and descriptions only: never a value of a setting, and
 * never a settings or config file.
 */
data class SetupRow(val name: String, val detail: String = "", val source: String = "", val file: Path? = null)

/**
 * What was found for an agent in a home folder and a work folder. A group with nothing in it is not in the map.
 * [roots] are the folders that were scanned, as their real paths were when the scan began. A file of a row is
 * opened only inside one of them, and they are not resolved again: a folder that leads elsewhere later opens nothing.
 */
data class AgentSetup(val groups: Map<SetupGroup, List<SetupRow>> = emptyMap(), val roots: List<Path> = emptyList())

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

/**
 * A group as the Details window draws it: its title with the count, its rows, and whether it starts closed. A row
 * has a file only when it opens. [roots] are the scanned folders, for the check when a row is opened.
 */
data class SetupGroupView(val group: SetupGroup, val title: String, val count: Int, val rows: List<SetupRow>, val collapsed: Boolean, val note: String? = null, val roots: List<Path> = emptyList())

/** A name of the agent's or of a file's, as it is shown: one line, cut at [max]. Never used as a path. */
fun clipName(name: String, max: Int = 60): String {
  val line = name.replace(Regex("""[\s\p{Cc}\p{Cf}\p{Z}]+"""), " ").trim()
  return if (line.length <= max) line else line.take(max - 1) + "…"
}

/**
 * The groups of "Agent setup" for a thread: what [setup] found, with [commands], what the agent announced for the
 * session, as the group Commands. An agent with no reader ([setup] null) has Commands alone. A group with nothing
 * in it is not drawn; one with more than five rows starts closed. The MCP group says what it cannot list.
 */
fun setupView(setup: AgentSetup?, commands: List<String>): List<SetupGroupView> =
  announcedSetup(setup, commands.map { AgentCommand(it, "") })

internal fun announcedSetup(setup: AgentSetup?, commands: List<AgentCommand>): List<SetupGroupView> {
  val announced = commands.map { command ->
    val detail = command.description.ifBlank { command.hint.orEmpty() }
    SetupRow("/${command.name.removePrefix("/")}", detail)
  }
  return SetupGroup.entries.mapNotNull { group ->
    val rows = when (group) {
      // What the agent announced is exact; the files of commands are named only while it has announced nothing.
      SetupGroup.COMMANDS -> announced.ifEmpty { setup?.groups?.get(group).orEmpty() }
      else -> setup?.groups?.get(group).orEmpty()
    }.map { it.copy(name = clipName(it.name), detail = clipName(plainLine(it.detail), 120), file = it.file?.takeIf { file -> opens(group, file) }) }
    if (rows.isEmpty()) null
    else SetupGroupView(group, group.title, rows.size, rows, collapsed = rows.size > 5, note = MCP_NOTE.takeIf { group == SetupGroup.MCP }, roots = setup?.roots.orEmpty())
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
 * The bytes of the plain file at [real], a whole path with no link in it, when they are [maxBytes] at most. Every
 * folder from the top of the file system down is opened from the folder above it and no link is followed, also not
 * at the file ([j3.changes.readInside], strict). A link put anywhere on the path after it was checked is not read
 * through. Null for any other case, and on a system that cannot read that way.
 */
internal fun readNoLink(real: Path, maxBytes: Long): ByteArray? = try {
  val top = real.root
  if (top == null || !real.isAbsolute) null
  else j3.changes.readInside(top, top.relativize(real).joinToString("/"), strict = true) { channel ->
    // The file can grow after its size was asked: the read has its own limit.
    if (channel.size() > maxBytes) null else j3.changes.firstBytes(channel, maxBytes.toInt() + 1).takeIf { it.size <= maxBytes }
  }
}
catch (_: IOException) {
  null
}

/**
 * The text of [file], when it is a plain file inside [scanned] that the budget lets be read. [scanned] is the real
 * path of the scanned folder as it was when the scan began, null when it was not there: it is not resolved again.
 * Null for a file that is not there, too large, a link out of the scanned folder, or one of the files j3 never
 * opens. The file is read by its real path with no link followed ([readNoLink]).
 */
internal fun readInScan(file: Path, scanned: Path?, budget: SetupBudget): String? {
  if (scanned == null || neverOpened(file) || !budget.take()) return null
  val real = realOrNull(file) ?: return null
  if (!real.startsWith(scanned) || neverOpened(real)) return null
  return readNoLink(real, budget.bytes)?.let { String(it, Charsets.UTF_8) }
}

/**
 * The entries of [dir], when it is a folder inside [scanned], links resolved: as many as the budget has left, by
 * name. A folder of any size is read no further than that: the rest of it is not looked at. [scanned] is the real
 * path that was kept when the scan began, as for [readInScan].
 */
internal fun listInScan(dir: Path, scanned: Path?, budget: SetupBudget): List<Path> = try {
  if (scanned == null || !Files.isDirectory(dir) || !dir.toRealPath().startsWith(scanned)) emptyList()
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

/** What a name that is shown instead of a name that is no plain name. */
const val UNNAMED = "(unnamed)"

private val plainName = Regex("[A-Za-z0-9_.-]{1,64}")
private val tokenStarts = listOf("sk-", "pk-", "rk-", "ghp_", "gho_", "ghu_", "ghs_", "ghr_", "github_pat_", "glpat-", "xoxa-", "xoxb-", "xoxp-", "AKIA", "ASIA", "AIza", "eyJ")
private val longRun = Regex("[A-Za-z0-9]{32,}")

/** Whether [name] has the form of a key or a token: a known start of one, or 32 letters and digits in a row. */
internal fun looksLikeToken(name: String): Boolean = (name.length >= 20 && tokenStarts.any { name.startsWith(it) }) || longRun.containsMatchIn(name)

/**
 * A name taken from a settings or config file, as it is shown: the name itself only when it is 1 to 64 of the
 * characters `A-Z a-z 0-9 _ . -` and does not look like a token. Any other name is shown as [UNNAMED].
 */
fun shownName(name: String): String = if (plainName.matches(name) && !looksLikeToken(name)) name else UNNAMED

private val instructionNames = setOf("CLAUDE.md", "CLAUDE.local.md", "AGENTS.md", "AGENTS.override.md")

/** Whether [file] is a prose file by its name: a Markdown file that is none of the files j3 never opens. */
private fun prose(file: Path): Boolean = file.fileName?.toString()?.endsWith(".md", ignoreCase = true) == true && !neverOpened(file)

/**
 * Whether a row of [group] that names [file] opens it as a tab. Only a prose file opens: an instruction file, the
 * `SKILL.md` of a skill, the Markdown file of a subagent or of a command. A row of a server, a hook or a plugin
 * opens nothing, and a settings or config file opens for no group. The disk is not read.
 */
fun opens(group: SetupGroup, file: Path): Boolean {
  val name = file.fileName?.toString() ?: return false
  return prose(file) && when (group) {
    SetupGroup.INSTRUCTIONS -> name in instructionNames
    SetupGroup.SKILLS -> name == "SKILL.md"
    SetupGroup.SUBAGENTS, SetupGroup.COMMANDS -> true
    SetupGroup.PLUGINS, SetupGroup.MCP, SetupGroup.HOOKS -> false
  }
}

/**
 * Whether [real], the real path of the file of a row of [group], may be opened now. It must be a plain prose file
 * inside one of [roots], the real paths of the scanned folders. A null path is a file that is gone.
 */
fun safeToOpen(real: Path?, roots: List<Path>, group: SetupGroup): Boolean =
  real != null && group != SetupGroup.PLUGINS && group != SetupGroup.MCP && group != SetupGroup.HOOKS && prose(real) &&
  roots.any { real != it && real.startsWith(it) } && Files.isRegularFile(real, LinkOption.NOFOLLOW_LINKS)

/** The file a row asks to open: the [group] of the row, the [file] it names, and the scanned folders [roots]. */
data class SetupFile(val group: SetupGroup, val file: Path, val roots: List<Path>)

/**
 * The real path of the file of [asked], resolved at this moment, or null when nothing may be opened: see [opens]
 * and [safeToOpen]. The roots are taken as the scan kept them. Reads the disk: not for the UI thread.
 */
fun fileToOpen(asked: SetupFile): Path? {
  if (!opens(asked.group, asked.file)) return null
  val real = realOrNull(asked.file)
  return real?.takeIf { safeToOpen(it, asked.roots, asked.group) }
}

/** What a row opens: the [name] of the file and its [text] as it was read at the click. */
data class SetupText(val name: String, val text: String)

/**
 * The text that the row of [asked] opens, or null when nothing may be opened. The file that [fileToOpen] names is
 * read by its real path with no link followed on the whole way to it ([readNoLink]): a link put on the path after
 * the check is not read through. What is shown is this text, not the path. A file that is no text or is larger
 * than a file that is shown gives null. Reads the disk: not for the UI thread.
 */
fun textToOpen(asked: SetupFile): SetupText? {
  val real = fileToOpen(asked) ?: return null
  val bytes = readNoLink(real, j3.ui.right.MAX_SHOWN_BYTES) ?: return null
  return if (bytes.any { it == 0.toByte() }) null else SetupText(real.fileName.toString(), bytes.decodeToString())
}

private fun realOrNull(path: Path): Path? = try {
  path.toRealPath()
}
catch (_: IOException) {
  null
}

/** An instruction file in [dir] as a row: only a file that lies in that folder itself, links resolved, and is safe to open. */
private fun instruction(dir: Path, name: String, detail: String, source: String, budget: SetupBudget): SetupRow? {
  val file = dir.resolve(name)
  if (!Files.exists(file) || !budget.take()) return null
  return if (fileToOpen(SetupFile(SetupGroup.INSTRUCTIONS, file, listOfNotNull(realOrNull(dir)))) != null) SetupRow(name, detail, source, file) else null
}

/**
 * The folder of a plugin that its list names as [installPath]: only a whole path that lies inside [pluginHome],
 * with its dots and its links resolved. [pluginHome] is the real path of the folder of plugins as it was when the
 * scan began, null when it was not there: it is not resolved again. Null for any other: nothing of it is read.
 */
internal fun pluginFolder(installPath: String, pluginHome: Path?): Path? = try {
  val named = Path.of(installPath)
  if (!named.isAbsolute || pluginHome == null) null else named.toRealPath().takeIf { it.startsWith(pluginHome) && it != pluginHome }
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

/**
 * The names of the entries of the object [key] of the JSON [text], as [shownName] shows them: the names alone,
 * never what they hold. Empty for any other shape.
 */
internal fun jsonNames(text: String?, key: String): List<String> {
  val root = try { text?.let { lenient.parseToJsonElement(it) } } catch (_: Exception) { null }
  return ((root as? JsonObject)?.get(key) as? JsonObject)?.keys?.map(::shownName).orEmpty()
}

/** An installed plugin as its list names it: [name] as it is shown, and [path], which is never shown. Its version is a value, and is not read. */
internal data class InstalledPlugin(val name: String, val path: String?)

/**
 * The plugins of Claude's `installed_plugins.json`: an object `plugins` whose entries are named `name@source` and
 * hold an object, or a list of them, with `installPath`. Any other shape gives nothing.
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
    InstalledPlugin(shownName(id.substringBefore('@')), text("installPath"))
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
internal fun skillsIn(skills: Path, scanned: Path?, source: String, budget: SetupBudget): List<SetupRow> =
  listInScan(skills, scanned, budget).mapNotNull { dir ->
    val file = dir.resolve("SKILL.md")
    val about = frontMatter(readInScan(file, scanned, budget) ?: return@mapNotNull null)
    SetupRow(about["name"] ?: dir.fileName.toString(), about["description"].orEmpty(), source, file)
  }

/** The Markdown files of [dir], and of the folders in it when [deep], as rows named by their front matter or their file. */
internal fun markdownIn(dir: Path, scanned: Path?, source: String, budget: SetupBudget, deep: Boolean = false, depth: Int = 0): List<SetupRow> =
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
    val way = upToRepository(folder)
    // Kept before anything is read: the real paths of the folders as they are now. They are the boundaries of every
    // read below and of every later click, and none is resolved again.
    val userReal = realOrNull(user)
    val folderReal = realOrNull(folder)
    val scanned = listOfNotNull(userReal, realOrNull(way.last()))
    val pluginHome = realOrNull(user.resolve("plugins"))?.takeIf { userReal != null && it.startsWith(userReal) }
    val plugins = installedPlugins(readInScan(user.resolve("plugins/installed_plugins.json"), userReal, budget))
    // A plugin's folder is read only where the list says it is and only inside the folder of plugins.
    val pluginFolders = plugins.mapNotNull { plugin -> plugin.path?.let { pluginFolder(it, pluginHome) }?.let { plugin to it } }

    val instructions = ArrayList<SetupRow>()
    for (dir in way) for (name in listOf("CLAUDE.md", ".claude/CLAUDE.md", "CLAUDE.local.md", "AGENTS.md")) {
      instruction(dir, name, if (dir == folder) "" else dir.fileName?.toString().orEmpty(), "Project", budget)?.let { instructions += it }
    }
    instruction(user, "CLAUDE.md", "", "User", budget)?.let { instructions += it }

    val skills = skillsIn(user.resolve("skills"), userReal, "User", budget) + skillsIn(project.resolve("skills"), folderReal, "Project", budget) +
                 pluginFolders.flatMap { (plugin, at) -> skillsIn(at.resolve("skills"), pluginHome, "Plugin ${plugin.name}", budget) }
    val commands = (markdownIn(project.resolve("commands"), folderReal, "Project", budget) + markdownIn(user.resolve("commands"), userReal, "User", budget)).map { it.copy(name = "/" + it.name) }
    val subagents = markdownIn(project.resolve("agents"), folderReal, "Project", budget, deep = true) + markdownIn(user.resolve("agents"), userReal, "User", budget, deep = true) +
                    pluginFolders.flatMap { (plugin, at) -> markdownIn(at.resolve("agents"), pluginHome, "Plugin ${plugin.name}", budget) }
    val hooks = listOf(user.resolve("settings.json") to (userReal to "User settings"), project.resolve("settings.json") to (folderReal to "Project settings"), project.resolve("settings.local.json") to (folderReal to "Local settings"))
      .flatMap { (file, where) -> jsonNames(readInScan(file, where.first, budget), "hooks").map { SetupRow(it, "", where.second) } } +
                pluginFolders.flatMap { (plugin, at) -> at.resolve("hooks/hooks.json").let { file -> jsonNames(readInScan(file, pluginHome, budget), "hooks").map { SetupRow(it, "", "Plugin ${plugin.name}") } } }
    val mcp = folder.resolve(".mcp.json").let { file -> jsonNames(readInScan(file, folderReal, budget), "mcpServers").map { SetupRow(it, "", "Project") } } +
              pluginFolders.flatMap { (plugin, at) -> at.resolve(".mcp.json").let { file -> jsonNames(readInScan(file, pluginHome, budget), "mcpServers").map { SetupRow(it, "", "Plugin ${plugin.name}") } } }
    return grouped(
      SetupGroup.INSTRUCTIONS to instructions, SetupGroup.SKILLS to skills, SetupGroup.COMMANDS to commands,
      SetupGroup.PLUGINS to plugins.map { SetupRow(it.name) }, SetupGroup.MCP to mcp, SetupGroup.HOOKS to hooks, SetupGroup.SUBAGENTS to subagents,
    ).copy(roots = scanned + pluginFolders.map { it.second })
  }
}

/** A header of a TOML text: the keys of `[a.b]` or of `[[a.b]]`, as they are written, and whether it is of a list of tables. */
internal data class TomlHeader(val path: List<String>, val array: Boolean)

/**
 * The headers of the TOML [text], in their order. A line is a header only where TOML reads a header: not in a
 * string, a multi-line string, a comment, a list or an inline table. Null when the text cannot be followed to its
 * end: then nothing of it is used. No value is kept.
 */
internal fun tomlHeaders(text: String?): List<TomlHeader>? = text?.let { TomlScan(it).headers() }

/** Walks a TOML text token by token. It knows where each string, comment, list and inline table ends, and keeps the headers alone. */
private class TomlScan(private val text: String) {
  private class Lost : Exception()

  private var at = 0

  fun headers(): List<TomlHeader>? = try {
    val found = ArrayList<TomlHeader>()
    if (text.startsWith('\uFEFF')) at++
    while (true) {
      blanks()
      if (at >= text.length) break
      if (newline()) continue
      when (text[at]) {
        '#' -> comment()
        '[' -> {
          at++
          val array = peek() == '['
          if (array) at++
          val path = keys()
          expect(']')
          if (array) expect(']')
          lineEnd()
          found += TomlHeader(path, array)
        }
        else -> {
          keys()
          expect('=')
          blanks()
          value(0)
          lineEnd()
        }
      }
    }
    found
  }
  catch (_: Lost) {
    null
  }

  private fun peek(): Char? = text.getOrNull(at)

  private fun expect(c: Char) {
    if (peek() != c) throw Lost()
    at++
  }

  private fun blanks() {
    while (peek() == ' ' || peek() == '\t') at++
  }

  private fun newline(): Boolean = when {
    peek() == '\n' -> { at++; true }
    text.startsWith("\r\n", at) -> { at += 2; true }
    else -> false
  }

  private fun comment() {
    while (at < text.length && text[at] != '\n') at++
  }

  /** The rest of a line after a header or a value: blanks and a comment at most. */
  private fun lineEnd() {
    blanks()
    if (peek() == '#') comment()
    if (at < text.length && !newline()) throw Lost()
  }

  /** Blanks, line ends and comments: what may stand between the entries of a list or of an inline table. */
  private fun gaps() {
    while (true) {
      blanks()
      if (peek() == '#') comment() else if (!newline()) return
    }
  }

  /** Keys with dots between them, and the blanks around them. */
  private fun keys(): List<String> {
    val path = ArrayList<String>()
    while (true) {
      blanks()
      path += key()
      blanks()
      if (peek() != '.') return path
      at++
    }
  }

  private fun key(): String = when (peek()) {
    '"' -> quoted('"', escapes = true)
    '\'' -> quoted('\'', escapes = false)
    else -> {
      val start = at
      while (peek()?.let { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' } == true) at++
      if (at == start) throw Lost()
      text.substring(start, at)
    }
  }

  /**
   * One escape of a basic string, from its backslash: one of those TOML has. A `\u` or a `\U` has its hexadecimal
   * digits, and names a character that Unicode has and that is no half of a pair. With [lines], in a string over
   * lines, also a backslash that ends its line. Any other is not followed.
   */
  private fun escape(lines: Boolean) {
    at++
    val digits = when (peek()) {
      'b', 't', 'n', 'f', 'r', '"', '\\' -> 0
      'u' -> 4
      'U' -> 8
      else -> {
        // A backslash, blanks, and the end of the line: the string goes on with the next line.
        if (!lines) throw Lost()
        blanks()
        if (!newline()) throw Lost()
        return
      }
    }
    at++
    var named = 0L
    repeat(digits) {
      val digit = peek()?.let { Character.digit(it, 16) } ?: -1
      if (digit < 0 || peek()!! > 'f') throw Lost()
      named = named * 16 + digit
      at++
    }
    if (digits > 0 && (named in 0xD800..0xDFFF || named > 0x10FFFF)) throw Lost()
  }

  /** A string on one line, from its quote to its quote: what is between them, as it is written. */
  private fun quoted(quote: Char, escapes: Boolean): String {
    at++
    val start = at
    while (true) {
      val c = peek()
      when {
        c == null || c == '\n' || c == '\r' -> throw Lost()
        escapes && c == '\\' -> escape(lines = false)
        c == quote -> return text.substring(start, at++)
        else -> at++
      }
    }
  }

  /** A string over lines, from its three quotes to its three quotes. Up to two more quotes may end it. */
  private fun multiLine(quote: Char, escapes: Boolean) {
    val fence = quote.toString().repeat(3)
    at += 3
    while (true) {
      when {
        at >= text.length -> throw Lost()
        escapes && text[at] == '\\' -> escape(lines = true)
        text.startsWith(fence, at) -> {
          at += 3
          repeat(2) { if (peek() == quote) at++ }
          return
        }
        else -> at++
      }
    }
  }

  private fun value(depth: Int) {
    if (depth > 32) throw Lost()
    when {
      text.startsWith("\"\"\"", at) -> multiLine('"', escapes = true)
      text.startsWith("'''", at) -> multiLine('\'', escapes = false)
      peek() == '"' -> quoted('"', escapes = true)
      peek() == '\'' -> quoted('\'', escapes = false)
      peek() == '[' -> entries(']', depth) { value(depth + 1) }
      peek() == '{' -> entries('}', depth) {
        keys()
        expect('=')
        blanks()
        value(depth + 1)
      }
      else -> scalar()
    }
  }

  /** A list or an inline table: entries with commas between them, up to [close]. */
  private fun entries(close: Char, depth: Int, entry: () -> Unit) {
    if (depth >= 32) throw Lost()
    at++
    while (true) {
      gaps()
      if (peek() == close) break
      entry()
      gaps()
      if (peek() == ',') at++ else if (peek() != close) throw Lost()
    }
    at++
  }

  /** A number, a truth value or a date: a run of their characters. A date may have one blank before its time. */
  private fun scalar() {
    val start = at
    while (true) {
      val c = peek()
      when {
        c != null && (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c in "+-_.:") -> at++
        c == ' ' && at > start && text.getOrNull(at + 1)?.isDigit() == true && text[start].isDigit() -> at++
        else -> break
      }
    }
    if (at == start) throw Lost()
  }
}

/**
 * The names of the tables `[<table>.<name>]` and `[<table>.<name>.…]` of a TOML text, as [shownName] shows them,
 * each once. From the headers alone: no value is looked at. Empty for a text that cannot be followed.
 */
internal fun tomlTables(text: String?, table: String): List<String> =
  tomlHeaders(text).orEmpty().filter { it.path.size >= 2 && it.path[0] == table }.map { it.path[1] }.distinct().map { id ->
    // A Codex plugin key can have the form name@marketplace. Validate both parts before showing its name.
    val market = id.substringAfter('@', "")
    if (table == "plugins" && '.' !in market && shownName(market) != UNNAMED) shownName(id.substringBefore('@'))
    else shownName(id)
  }

/** Whether a TOML text has the table [table] or a table below it. False for a text that cannot be followed. */
internal fun tomlHasTable(text: String?, table: String): Boolean = tomlHeaders(text).orEmpty().any { it.path.first() == table }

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
    // Kept before anything is read: the real paths of the folders as they are now. They are the boundaries of every
    // read below and of every later click, and none is resolved again.
    val ownReal = realOrNull(own)
    val agentsReal = realOrNull(home.resolve(".agents"))
    val topReal = realOrNull(way.last())
    val folderReal = realOrNull(folder)
    val scanned = listOfNotNull(ownReal, agentsReal, topReal)
    listOf("AGENTS.override.md", "AGENTS.md").firstOrNull { Files.exists(own.resolve(it)) }?.let { name -> instruction(own, name, "", "User", budget) }?.let { instructions += it }
    // From the top of the repository down to the folder, as Codex reads them.
    for (dir in way.asReversed()) {
      instruction(dir, "AGENTS.md", if (dir == folder) "" else dir.fileName?.toString().orEmpty(), "Project", budget)?.let { instructions += it }
    }
    val skills = way.flatMap { skillsIn(it.resolve(".agents/skills"), topReal, "Project", budget) } + skillsIn(home.resolve(".agents/skills"), agentsReal, "User", budget)
    val configs = listOf(own.resolve("config.toml") to (ownReal to "User config"), folder.resolve(".codex/config.toml") to (folderReal to "Project config"))
      .mapNotNull { (file, where) -> readInScan(file, where.first, budget)?.let { where.second to it } }
    // A row of the config keeps no file: the config is never opened.
    fun tables(table: String) = configs.flatMap { (source, text) -> tomlTables(text, table).map { SetupRow(it, "", source) } }
    val hooks = configs.filter { tomlHasTable(it.second, "hooks") }.map { (source, _) -> SetupRow("hooks are set", "", source) }
    return grouped(
      SetupGroup.INSTRUCTIONS to instructions, SetupGroup.SKILLS to skills, SetupGroup.PLUGINS to tables("plugins"),
      SetupGroup.MCP to tables("mcp_servers"), SetupGroup.HOOKS to hooks, SetupGroup.SUBAGENTS to tables("agents"),
    ).copy(roots = scanned)
  }
}
