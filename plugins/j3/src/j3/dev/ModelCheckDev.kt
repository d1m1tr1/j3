package j3.dev

import j3.J3Paths
import j3.agents.AgentDefinitions
import j3.agents.AgentProbe
import j3.agents.agentEnv
import j3.agents.checkModels
import j3.agents.modelCheckMeta
import j3.agents.parseAgyModels
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.ByteBuffer
import java.nio.file.SecureDirectoryStream
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes

/** The file that the hook of [MODEL_CHECK_HOOKS_SETTINGS] makes when Claude Code runs it. */
internal const val MODEL_CHECK_HOOK_MARKER = "/tmp/j3-51-hook-ran"

/** The `.claude/settings.json` of the hooks folder: a hook at the start of a session that makes [MODEL_CHECK_HOOK_MARKER]. */
internal const val MODEL_CHECK_HOOKS_SETTINGS = """{"hooks":{"SessionStart":[{"hooks":[{"type":"command","command":"touch /tmp/j3-51-hook-ran"}]}]}}"""

/** How long the command waits after the check before it looks: a hook or a write of the agent can come late. */
private const val SETTLE_MS = 2_000L

/** A file opened only when no name, and no link, stands there yet; written through this one handle. */
private val NEW_FILE: Set<java.nio.file.OpenOption> = setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)

/** The room for the names of the changed paths in one log line: the dev script shows about 270 signs of a line. */
private const val NAMES_ROOM = 200

/**
 * The words of `model-check-real <claude|codex|antigravity> [hooks=kept] [folder=hooks]`: [hooksKept] sends no meta
 * (the control run), [hooksFolder] checks in the folder with the hook. The two words are not for Antigravity.
 */
internal data class ModelCheckRealArgs(val agentId: String, val hooksKept: Boolean, val hooksFolder: Boolean)

/** The words after `model-check-real`; null for an agent that is not Claude Code, Codex or Antigravity, or for an unknown word. */
internal fun modelCheckRealArgs(text: String): ModelCheckRealArgs? {
  val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
  val agentId = words.firstOrNull()?.takeIf { it == "claude" || it == "codex" || it == "antigravity" } ?: return null
  val rest = words.drop(1)
  if (agentId == "antigravity") return if (rest.isEmpty()) ModelCheckRealArgs(agentId, hooksKept = false, hooksFolder = false) else null
  if (rest.any { it != "hooks=kept" && it != "folder=hooks" }) return null
  return ModelCheckRealArgs(agentId, hooksKept = "hooks=kept" in rest, hooksFolder = "folder=hooks" in rest)
}

/** The paths of [after] that are new or whose size or time of change is not that of [before], sorted. */
internal fun changedPaths(before: Map<String, Pair<Long, Long>>, after: Map<String, Pair<Long, Long>>): List<String> =
  after.filter { (path, look) -> before[path] != look }.keys.sorted()

/** How many paths of [after] under `sessions/` or `archived_sessions/` are not in [before]. */
internal fun newSessionFiles(before: Map<String, Pair<Long, Long>>, after: Map<String, Pair<Long, Long>>): Int =
  after.keys.count { it !in before && (it.startsWith("sessions/") || it.startsWith("archived_sessions/")) }

/** The name of the entry of [folder] in `projects/` of Claude Code: each sign that is not a letter or a digit becomes `-`. */
internal fun claudeProjectEntryName(folder: String): String = folder.replace(Regex("[^A-Za-z0-9]"), "-")

/** The word for the project entry: there before the check, made by it, or not there. Null (a failed look) is `unknown`. */
internal fun projectEntryWord(before: Boolean?, after: Boolean?): String = when {
  before == null || after == null -> "unknown"
  before -> "was-there"
  after -> "new"
  else -> "none"
}

/** What a look at a home found: each file by its path in the home with its size and time of change, and how many entries could not be read. */
internal class HomeLook(val files: Map<String, Pair<Long, Long>>, val unread: Int)

/**
 * The files under [home], by name, size and time of change; never their contents. A link in it is taken as an entry
 * and is not followed. Null when [home] itself cannot be read.
 */
internal fun lookAtHome(home: Path): HomeLook? {
  val root = try { home.toRealPath() } catch (_: IOException) { return null }
  if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) return null
  val files = HashMap<String, Pair<Long, Long>>()
  var unread = 0
  var rootFailed = false
  Files.walkFileTree(root, emptySet(), Int.MAX_VALUE, object : SimpleFileVisitor<Path>() {
    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
      files[root.relativize(file).toString()] = attrs.size() to attrs.lastModifiedTime().toMillis()
      return FileVisitResult.CONTINUE
    }

    override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
      if (file == root) rootFailed = true else unread++
      return FileVisitResult.CONTINUE
    }

    override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
      if (exc != null) { if (dir == root) rootFailed = true else unread++ }
      return FileVisitResult.CONTINUE
    }
  })
  return if (rootFailed) null else HomeLook(files, unread)
}

/** Whether [path] is there (a link too, not followed); null when the disk cannot say. */
private fun there(path: Path): Boolean? = when {
  Files.exists(path, LinkOption.NOFOLLOW_LINKS) -> true
  Files.notExists(path, LinkOption.NOFOLLOW_LINKS) -> false
  else -> null
}

/**
 * Issue #51, Task 4: checks the models of the real Claude Code or Codex as the app does ([checkModels] with the
 * agent's own start and, unless `hooks=kept`, [modelCheckMeta]) and says what the check left. It keeps nothing in the
 * list of known models. It runs in the dev home only, off the UI thread.
 * - The folder is `model-check` of the dev home, or with `folder=hooks` `model-check-hooks`, with a
 *   `.claude/settings.json` that holds [MODEL_CHECK_HOOKS_SETTINGS].
 * - Claude Code: whether [MODEL_CHECK_HOOK_MARKER] is there after the check (it is deleted before), and whether the
 *   entry of the folder in `projects/` of Claude Code was there before, is new, or is not there. Only that one name
 *   is looked at.
 * - Codex: the count of new files under `sessions/` and `archived_sessions/` of `CODEX_HOME` (else `~/.codex`), or
 *   `inconclusive` when a look could not read an entry, then every path there that is new or changed, by name only.
 * - Antigravity: see [antigravityCheckDev].
 * Each item is one short line, without the prefix of the log. The folder and the marker are not deleted here.
 */
internal suspend fun modelCheckRealDev(text: String): List<String> = withContext(Dispatchers.IO) {
  val userHome = System.getProperty("user.home")
  devHomeProblem(System.getProperty("j3.home"), userHome)?.let { return@withContext listOf("not run: $it") }
  val args = modelCheckRealArgs(text) ?: return@withContext listOf("not run: usage model-check-real <claude|codex> [hooks=kept] [folder=hooks] | antigravity")
  if (args.agentId == "antigravity") return@withContext antigravityCheckDev()
  val definition = AgentDefinitions.byId(args.agentId) ?: return@withContext listOf("not run: ${args.agentId} is not an agent of this home")
  val folder = J3Paths.home().resolve(if (args.hooksFolder) "model-check-hooks" else "model-check")
  if (Files.isSymbolicLink(folder)) return@withContext listOf("not run: a link stands at the check folder")
  Files.createDirectories(folder)
  if (args.hooksFolder) writeHooksSettings(folder)?.let { return@withContext listOf("not run: $it") }
  val env = agentEnv()
  val claudeEntry = (env["CLAUDE_CONFIG_DIR"]?.takeIf { it.isNotBlank() }?.let { Path.of(it) } ?: Path.of(userHome, ".claude"))
    .resolve("projects").resolve(claudeProjectEntryName(folder.toRealPath().toString()))
  val codexHome = env["CODEX_HOME"]?.takeIf { it.isNotBlank() }?.let { Path.of(it) } ?: Path.of(userHome, ".codex")
  val marker = Path.of(MODEL_CHECK_HOOK_MARKER)

  val entryBefore = if (args.agentId == "claude") there(claudeEntry) else null
  if (args.agentId == "claude") Files.deleteIfExists(marker)
  val homeBefore = if (args.agentId == "codex") lookAtHome(codexHome) else null

  val said = ArrayList<String>()
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  val began = System.nanoTime()
  val known = try {
    checkModels({ s -> definition.connect(s) }, scope, folder, meta = if (args.hooksKept) null else modelCheckMeta(args.agentId),
                said = { synchronized(said) { said += it } })
  }
  finally {
    scope.cancel()
  }
  val totalMs = (System.nanoTime() - began) / 1_000_000
  delay(SETTLE_MS)

  val lines = ArrayList<String>()
  lines += "agent=${args.agentId} hooks=${if (args.hooksKept) "kept" else "off"} folder=${folder.fileName} ${synchronized(said) { said.joinToString("; ") }} total_ms=$totalMs" +
           " models=${known?.models?.size ?: "-"} efforts=${known?.efforts?.size ?: "-"} current=${known?.current ?: "-"}"
  when (args.agentId) {
    "claude" -> {
      val hookFile = when (there(marker)) { true -> "present"; false -> "absent"; null -> "unknown" }
      lines += "claude hookFile=$hookFile projectEntry=${projectEntryWord(entryBefore, there(claudeEntry))}"
    }
    "codex" -> {
      val homeAfter = lookAtHome(codexHome)
      if (homeBefore == null || homeAfter == null) lines += "codex codexHome=unread (${if (homeBefore == null) "before" else "after"})"
      else {
        lines += codexSummary(homeBefore, homeAfter)
        // Every changed name, over as many short lines as needed.
        lines += changedLines(changedPaths(homeBefore.files, homeAfter.files), NAMES_ROOM)
      }
    }
  }
  lines
}

/**
 * Issue #51, Task 7: runs `agy models` as the app does ([AgentProbe.modelsOf] with [parseAgyModels], the same
 * environment and the program set in Settings), with `agy conversations list` before it and, after [SETTLE_MS], after
 * it. The lines say how many rows agy listed (`rows`, `unknown` when agy was not found, did not start, did not end in time, did not end with 0 or printed more than 64 KiB), the time of
 * `agy models` (`ms`) and of the whole command (`total_ms`), and [conversationsLine]: never a model, a title or an id.
 * It keeps nothing in the list of known models.
 */
private suspend fun antigravityCheckDev(): List<String> {
  val agentId = "antigravity"
  val env = agentEnv()
  val located = j3.settings.programOf(j3.settings.J3SettingsService.getInstance().values.value.agentPrograms, agentId)
  val probe = AgentProbe()
  val began = System.nanoTime()
  val before = probe.conversationsOf(agentId, env, located)
  val modelsBegan = System.nanoTime()
  val printed = probe.modelsOf(agentId, env, located)
  val modelsMs = (System.nanoTime() - modelsBegan) / 1_000_000
  delay(SETTLE_MS)
  val after = probe.conversationsOf(agentId, env, located)
  val totalMs = (System.nanoTime() - began) / 1_000_000
  return listOf(
    "agent=$agentId rows=${printed?.let { parseAgyModels(it).size } ?: "unknown"} ms=$modelsMs total_ms=$totalMs",
    conversationsLine(before, after),
  )
}

/**
 * Writes [MODEL_CHECK_HOOKS_SETTINGS] to `.claude/settings.json` of [folder], through a new file [tempName] in
 * `.claude`, made and written through one handle that does not follow a link, and a move over the old file. Where
 * the system gives a [SecureDirectoryStream], both are done by name in `.claude` opened in the open [folder]. It
 * refuses, and writes nothing, when a link stands at `.claude`, at `settings.json` or at [tempName], or when they are
 * not a folder and a file of [folder]. The reason when it refuses, else null.
 */
internal fun writeHooksSettings(folder: Path, tempName: String = "settings-${java.util.UUID.randomUUID()}.json"): String? {
  if (Files.isSymbolicLink(folder) || !Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) return "the hooks folder is not a folder of its own; nothing was written"
  val claude = folder.resolve(".claude")
  if (Files.isSymbolicLink(claude)) return "a link stands at .claude of the hooks folder; nothing was written"
  if (!Files.exists(claude, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(claude)
  if (Files.isSymbolicLink(claude) || !Files.isDirectory(claude, LinkOption.NOFOLLOW_LINKS) || claude.toRealPath().parent != folder.toRealPath()) {
    return ".claude of the hooks folder is not a folder in it; nothing was written"
  }
  val settings = claude.resolve("settings.json")
  if (Files.isSymbolicLink(settings) || (Files.exists(settings, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(settings, LinkOption.NOFOLLOW_LINKS))) {
    return "a link or a folder stands at .claude/settings.json of the hooks folder; nothing was written"
  }
  val bytes = ByteBuffer.wrap(MODEL_CHECK_HOOKS_SETTINGS.toByteArray())
  val written = try {
    Files.newDirectoryStream(folder).use { outer ->
      if (outer is SecureDirectoryStream<Path>) {
        // `.claude` is opened in the open hooks folder without following a link, and the file is made and moved by
        // name in it: a folder or a link put in the place of either since the look is not followed.
        outer.newDirectoryStream(Path.of(".claude"), LinkOption.NOFOLLOW_LINKS).use { claudeStream ->
          val name = Path.of(tempName)
          try {
            claudeStream.newByteChannel(name, NEW_FILE).use { it.write(bytes) }
            claudeStream.move(name, claudeStream, Path.of("settings.json"))
          }
          catch (e: IOException) {
            if (e !is FileAlreadyExistsException) runCatching { claudeStream.deleteFile(name) }
            throw e
          }
        }
      }
      else {
        val temp = claude.resolve(tempName)
        try {
          Files.newByteChannel(temp, NEW_FILE).use { it.write(bytes) }
          Files.move(temp, settings, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }
        catch (e: IOException) {
          if (e !is FileAlreadyExistsException) runCatching { Files.deleteIfExists(temp) }
          throw e
        }
      }
    }
    true
  }
  catch (_: IOException) {
    false
  }
  if (!written) return "the hooks settings could not be written as a new file of .claude; nothing was written"
  return null
}

/**
 * The Codex line of two looks at its home. When an entry could not be read in either look, a file there can look
 * new: then the line says `inconclusive` with both counts, and gives no count of new sessions.
 */
internal fun codexSummary(before: HomeLook, after: HomeLook): String {
  val changed = changedPaths(before.files, after.files).size
  if (before.unread > 0 || after.unread > 0) return "codex inconclusive unreadBefore=${before.unread} unreadAfter=${after.unread} changed=$changed"
  return "codex sessions=new:${newSessionFiles(before.files, after.files)} gone=${before.files.keys.count { it !in after.files }} unread=0 changed=$changed"
}

/**
 * Every name of [names], over as many lines as needed, each `codex changed <i>/<n>: a, b` with names in about [room]
 * signs. A name longer than [room] has a line of its own and is not cut.
 */
internal fun changedLines(names: List<String>, room: Int): List<String> {
  val groups = ArrayList<MutableList<String>>()
  var length = 0
  for (name in names) {
    val last = groups.lastOrNull()
    if (last == null || length + 2 + name.length > room) {
      groups += mutableListOf(name)
      length = name.length
    }
    else {
      last += name
      length += 2 + name.length
    }
  }
  return groups.mapIndexed { i, group -> "codex changed ${i + 1}/${groups.size}: ${group.joinToString(", ")}" }
}

/**
 * The line that compares two outputs of `agy conversations list`: how many lines that are not blank each has, and
 * whether a SHA-256 of their sorted lines is the same. It holds no text of the lists and not the digest. A list that
 * could not be read ([before] or [after] is null) gives `conversations unknown`.
 */
internal fun conversationsLine(before: String?, after: String?): String {
  if (before == null || after == null) return "conversations unknown"
  val a = conversationLines(before)
  val b = conversationLines(after)
  return "conversations before=${a.size} after=${b.size} same=${digestOf(a).contentEquals(digestOf(b))}"
}

/** The lines of [text] that are not blank, trimmed and sorted. */
private fun conversationLines(text: String): List<String> = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.sorted()

/** A SHA-256 of [lines], each with the end of a line after it. */
private fun digestOf(lines: List<String>): ByteArray =
  java.security.MessageDigest.getInstance("SHA-256").digest(lines.joinToString("") { it + "\n" }.toByteArray(Charsets.UTF_8))
