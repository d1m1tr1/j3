package j3.dev

import j3.J3Paths
import j3.agents.AgentDefinitions
import j3.agents.agentEnv
import j3.agents.checkModels
import j3.agents.modelCheckMeta
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** The file that the hook of [MODEL_CHECK_HOOKS_SETTINGS] makes when Claude Code runs it. */
internal const val MODEL_CHECK_HOOK_MARKER = "/tmp/j3-51-hook-ran"

/** The `.claude/settings.json` of the hooks folder: a hook at the start of a session that makes [MODEL_CHECK_HOOK_MARKER]. */
internal const val MODEL_CHECK_HOOKS_SETTINGS = """{"hooks":{"SessionStart":[{"hooks":[{"type":"command","command":"touch /tmp/j3-51-hook-ran"}]}]}}"""

/** How long the command waits after the check before it looks: a hook or a write of the agent can come late. */
private const val SETTLE_MS = 2_000L

/** The room for the names of the changed paths in one log line. */
private const val NAMES_ROOM = 160

/**
 * The words of `model-check-real <claude|codex> [hooks=kept] [folder=hooks]`: [hooksKept] sends no meta (the control
 * run), [hooksFolder] checks in the folder with the hook.
 */
internal data class ModelCheckRealArgs(val agentId: String, val hooksKept: Boolean, val hooksFolder: Boolean)

/** The words after `model-check-real`; null for an agent that is not Claude Code or Codex, or for an unknown word. */
internal fun modelCheckRealArgs(text: String): ModelCheckRealArgs? {
  val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
  val agentId = words.firstOrNull()?.takeIf { it == "claude" || it == "codex" } ?: return null
  val rest = words.drop(1)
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

/**
 * [names] as `[a, b]` in about [room] signs. The names that do not fit are counted as ` +<k> more`. The first name
 * is always given, cut to [room] when it is longer.
 */
internal fun cappedNames(names: List<String>, room: Int): String {
  val shown = ArrayList<String>()
  var length = 2
  for (name in names) {
    val cut = if (name.length > room) name.take(room - 1) + "…" else name
    val added = cut.length + if (shown.isEmpty()) 0 else 2
    if (shown.isNotEmpty() && length + added > room) break
    shown += cut
    length += added
  }
  val more = names.size - shown.size
  return shown.joinToString(", ", "[", "]") + if (more > 0) " +$more more" else ""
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
 * - Codex: the paths under `CODEX_HOME` (else `~/.codex`) that are new or changed, by name only, and the count of
 *   new files under `sessions/` and `archived_sessions/`.
 * Each item is one short line, without the prefix of the log. The folder and the marker are not deleted here.
 */
internal suspend fun modelCheckRealDev(text: String): List<String> = withContext(Dispatchers.IO) {
  val userHome = System.getProperty("user.home")
  devHomeProblem(System.getProperty("j3.home"), userHome)?.let { return@withContext listOf("not run: $it") }
  val args = modelCheckRealArgs(text) ?: return@withContext listOf("not run: usage model-check-real <claude|codex> [hooks=kept] [folder=hooks]")
  val definition = AgentDefinitions.byId(args.agentId) ?: return@withContext listOf("not run: ${args.agentId} is not an agent of this home")
  val folder = J3Paths.home().resolve(if (args.hooksFolder) "model-check-hooks" else "model-check")
  if (Files.isSymbolicLink(folder)) return@withContext listOf("not run: a link stands at the check folder")
  Files.createDirectories(folder)
  if (args.hooksFolder) {
    val settings = Files.createDirectories(folder.resolve(".claude")).resolve("settings.json")
    Files.writeString(settings, MODEL_CHECK_HOOKS_SETTINGS)
  }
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
      lines += if (homeBefore == null || homeAfter == null) "codex codexHome=unread (${if (homeBefore == null) "before" else "after"})"
      else {
        val changed = changedPaths(homeBefore.files, homeAfter.files)
        "codex sessions=new:${newSessionFiles(homeBefore.files, homeAfter.files)} gone=${homeBefore.files.keys.count { it !in homeAfter.files }}" +
        " unread=${homeAfter.unread} changed=${cappedNames(changed, NAMES_ROOM)}"
      }
    }
  }
  lines
}
