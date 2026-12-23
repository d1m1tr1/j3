package j3.agents

import j3.agents.acp.ProcessAgentConnection
import j3.agents.replay.ReplayAgent
import j3.permissions.PermissionMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/** An agent j3 can start a thread with. [connect] makes a new, not yet started connection living in the given scope. */
class AgentDefinition(
  val id: String,
  val name: String,
  /** The agent's own mode for each j3 permission mode it has an equivalent of. Empty for an agent with [learnsModes]. */
  val modeIds: Map<PermissionMode, String> = emptyMap(),
  /** What to send the agent to have it print the account's usage and limits; its own command, answered without a model call. */
  val usageCommand: String? = null,
  /**
   * What each accepting answer to the agent's plan review stands for: the answer's id to the mode the thread is in
   * afterwards. The mode after a plan comes from here, from what the user chose, and never from what the agent says.
   */
  val planOptionModes: Map<String, PermissionMode> = emptyMap(),
  /** The accepting answers that mean "go on in the mode the thread had before it went into planning". */
  val planOptionsAsBefore: Set<String> = emptySet(),
  /** How j3 finds out whether the agent is on this machine. */
  val probe: ProbeWay = ProbeWay.BuiltIn,
  /**
   * j3 knows the modes of this agent only from what a session of it reports: an agent the user added. The modes
   * belong to that session and its thread. They are never kept here: the threads of an agent share this object.
   */
  val learnsModes: Boolean = false,
  /** The entry of the settings this agent was made of; null for a built-in agent. */
  val custom: j3.settings.CustomAgent? = null,
  val connect: (CoroutineScope) -> AgentConnection,
) {
  /**
   * The permission modes a thread with this agent can use, in the order of the menu. "Auto" needs an automatic review
   * of the agent's own, and "Plan" a planning mode of the agent's own. For an agent with [learnsModes] this is what a
   * new thread can be given ahead of a session: the modes j3 applies by its own answers ([J3_ANSWERED_MODES]).
   */
  val modes: List<PermissionMode>
    get() = if (learnsModes) J3_ANSWERED_MODES
            else PermissionMode.entries.filter { (it != PermissionMode.AUTO && it != PermissionMode.PLAN) || it in modeIds }
}

/**
 * The first executable file called [name] in the folders of a `PATH` string, or null. On [windows] the folders are
 * split at `;`, and [name] is tried with each extension of [pathExt] in its order (`claude.exe`, `npx.cmd`), or as it
 * is when it has one of them. Windows has no mode bits: a file there is enough. An entry under `/Volumes` or in a
 * guarded folder of [home] is passed over ([skippedPathEntry]); a program named by its full path is not looked for here.
 */
fun resolveCommand(
  name: String, path: String?, windows: Boolean = ON_WINDOWS, pathExt: String? = if (windows) System.getenv("PATHEXT") else null, home: String = System.getProperty("user.home"),
): String? {
  if (path.isNullOrEmpty()) return null
  val names = if (windows) windowsNames(name, pathExt) else listOf(name)
  for (folder in path.split(if (windows) ";" else ":")) {
    if (folder.isEmpty()) continue
    val entry = runCatching { Path.of(folder) }.getOrNull() ?: continue
    // A relative entry means "relative to the current folder", and the agent is started in the thread's folder, not
    // in j3's: the same entry would name a different program there, possibly one the repository brought along.
    if (!entry.isAbsolute) continue
    // A network volume or a guarded folder of the home folder: macOS would ask to let j3 in. Decided before any read.
    if (!windows && skippedPathEntry(folder, home) && folder !in LocatedFolders) continue
    for (each in names) {
      val candidate = runCatching { entry.resolve(each) }.getOrNull() ?: continue
      if (Files.isRegularFile(candidate) && (windows || Files.isExecutable(candidate))) return candidate.toString()
    }
  }
  return null
}

/** The extensions Windows tries when `PATHEXT` is not set. */
private const val DEFAULT_PATHEXT = ".COM;.EXE;.BAT;.CMD"

/** The names Windows tries for [name]: [name] itself when it ends in an extension of [pathExt], else [name] with each. */
internal fun windowsNames(name: String, pathExt: String?): List<String> {
  val extensions = (pathExt?.takeIf { it.isNotBlank() } ?: DEFAULT_PATHEXT).split(';').map { it.trim() }.filter { it.startsWith(".") }
  if (extensions.any { name.endsWith(it, ignoreCase = true) }) return listOf(name)
  return extensions.map { name + it.lowercase() }
}

/** The value of `PATH` in [env]; on [windows] under any spelling of the name (`Path`), as Windows reads it. */
fun pathOf(env: Map<String, String>, windows: Boolean = ON_WINDOWS): String? =
  env["PATH"] ?: if (windows) env.entries.firstOrNull { it.key.equals("PATH", ignoreCase = true) }?.value else null

/**
 * [env] with a `PATH` of whole folders only. An empty or relative entry means the folder a program is started in.
 * An agent is started in the thread's folder, and a wrapper such as `env` would look there for the program it is
 * given. An [env] without a `PATH` gets this process's, treated the same: the program would get that one otherwise.
 * A `PATH` that names no whole folder becomes the folders of the system's own programs.
 */
fun withWholePath(env: Map<String, String>): Map<String, String> {
  val path = env["PATH"] ?: System.getenv("PATH") ?: return env
  val whole = path.split(File.pathSeparator).filter { folder -> folder.isNotEmpty() && runCatching { Path.of(folder).isAbsolute }.getOrDefault(false) }
  // Never empty: a PATH without an entry names the current folder too.
  return env + ("PATH" to whole.ifEmpty { SYSTEM_PATH }.joinToString(File.pathSeparator))
}

/** Whether this j3 runs on Windows. */
val ON_WINDOWS: Boolean = System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)

/** The folders of the system's own programs, for a `PATH` that names no whole folder. */
private val SYSTEM_PATH = listOf("/usr/bin", "/bin")

const val CODEX_ADAPTER = "@agentclientprotocol/codex-acp@2.17.0"

private const val CODEX_ADAPTER_NAME = j3.agents.acp.CODEX_IMPLEMENTATION
private const val CODEX_ADAPTER_VERSION = "2.17.0"

/** The version of the adapter that j3 pins for the agent [agentId]; null for an agent that j3 starts with no adapter. */
fun adapterVersion(agentId: String): String? = when (agentId) {
  "claude" -> AgentDefinitions.claudePackage.version
  "codex" -> CODEX_ADAPTER_VERSION
  else -> null
}

/** What a thread says while j3 downloads the adapter [pkg]. */
internal fun downloadText(pkg: AgentPackage): String = "Downloading the ${pkg.name} ${pkg.version} (about ${pkg.megabytes} MB). This happens once for each version."

/** What a thread says while npx fetches the Codex adapter the first time. */
const val CODEX_FETCHING = "Getting the Codex adapter…"

/** npm's cache folder in [env]: `npm_config_cache` when it is set, else `~/.npm`; null with neither. */
fun npmCache(env: Map<String, String>): Path? {
  val folder = env["npm_config_cache"]?.takeIf { it.startsWith("/") } ?: env["HOME"]?.takeIf { it.startsWith("/") }?.let { "${it.trimEnd('/')}/.npm" }
  return folder?.let { runCatching { Path.of(it) }.getOrNull() }
}

/**
 * The script of the Codex adapter when npx fetched it whole into the cache of [env]: npx's folder for the spec
 * (the first 16 hex digits of its SHA-512), the adapter of the pinned version in it, npm's record of a finished
 * install, and no lock of an install that runs. Null otherwise. Only names and the version are read.
 */
internal fun cachedCodexAdapter(env: Map<String, String>): Path? = try {
  val digest = java.security.MessageDigest.getInstance("SHA-512").digest(CODEX_ADAPTER.toByteArray()).joinToString("") { "%02x".format(it) }
  val folder = npmCache(env)?.resolve("_npx")?.resolve(digest.take(16))
  val pkg = folder?.resolve("node_modules/$CODEX_ADAPTER_NAME")
  val script = pkg?.resolve("dist/index.js")
  when {
    folder == null || pkg == null || script == null -> null
    Files.exists(folder.resolve("concurrency.lock")) || !Files.isRegularFile(folder.resolve("node_modules/.package-lock.json")) -> null
    !Files.isRegularFile(script) -> null
    else -> {
      val manifest = Files.readString(pkg.resolve("package.json")).take(64 * 1024)
      val version = Regex("\"version\"\\s*:\\s*\"([^\"]*)\"").find(manifest)?.groupValues?.get(1)
      script.takeIf { version == CODEX_ADAPTER_VERSION }
    }
  }
}
catch (_: Exception) {
  null
}

/** [CODEX_FETCHING] when the Codex adapter is not fetched whole yet; null when it is. For a thread that starts: a check fetches nothing. */
fun codexFetchNote(env: Map<String, String>): String? = if (cachedCodexAdapter(env) != null && resolveCommand("node", env["PATH"]) != null) null else CODEX_FETCHING

/**
 * How the Codex adapter is started in the environment [env]: once npx has fetched it whole, by node itself, with no
 * npm, no lock of npm and no network; else through npx, which uses what it has without asking the registry again.
 * Fails with what to do when Node.js is not there.
 */
fun codexCommand(env: Map<String, String>): List<String> {
  val node = resolveCommand("node", env["PATH"])
  cachedCodexAdapter(env)?.let { script -> if (node != null) return listOf(node, script.toString()) }
  val npx = resolveCommand("npx", env["PATH"])
            ?: throw AgentStartProblem(NODE_NEEDED)
  return listOf(npx, "--prefer-offline", "-y", CODEX_ADAPTER)
}

/** What a check says of a Codex that is there while its adapter is not on the disk yet: a check fetches nothing. */
const val CODEX_ADAPTER_LATER: String = "its adapter is fetched when the first thread starts"

private const val NODE_NEEDED = "Codex needs Node.js: npx was not found on your PATH. Install Node.js, then try again."

/**
 * How the Codex adapter is started for a check ([AgentProbe]): by node itself, and only once npx has fetched it
 * whole. Null when it is not on the disk yet: a check never goes through npx, which may ask the registry and fetch
 * the adapter. That is a thread's to do, when the user starts one ([codexCommand]). Fails with what to install when
 * the adapter is not there and npx is not either.
 */
fun codexProbeCommand(env: Map<String, String>): List<String>? {
  val node = resolveCommand("node", env["PATH"])
  cachedCodexAdapter(env)?.let { script -> if (node != null) return listOf(node, script.toString()) }
  if (resolveCommand("npx", env["PATH"]) == null) throw AgentStartProblem(NODE_NEEDED)
  return null
}

/** How long a built-in agent may take to open its session, counted from the end of its adapter's download. */
const val BUILT_IN_START_LIMIT_MS = 120_000L

/**
 * The limit on a start of Codex. npx fetches a missing adapter inside the agent's own process, so the fetch and the
 * start cannot be told apart. A start that [fetching] gets the time of a download too.
 */
internal fun codexStartLimitMs(fetching: Boolean): Long =
  if (fetching) DOWNLOAD_LIMIT_MINUTES * 60_000 + BUILT_IN_START_LIMIT_MS else BUILT_IN_START_LIMIT_MS

/** [connection] of the built-in agent [name] with the limit [limitMs] on its start, counted from [downloaded]. */
private fun builtInStartLimit(
  connection: AgentConnection, name: String, downloaded: Deferred<Unit>, limitMs: Long = BUILT_IN_START_LIMIT_MS,
): AgentConnection {
  return StartLimit(connection, limitMs, "$name did not start within ${startTime(limitMs)}. Send the message again.", downloaded)
}

object AgentDefinitions {
  /** Plays recorded turns. Costs nothing; used for trying the app out and for tests. */
  val replay = AgentDefinition(
    "replay", "Replay",
    modeIds = mapOf(
      PermissionMode.PLAN to "plan", PermissionMode.SUPERVISED to "ask", PermissionMode.AUTO_ACCEPT_EDITS to "edits", PermissionMode.AUTO to "auto",
    ),
    usageCommand = "usage",
    // What its plan scenario does after each answer.
    planOptionModes = mapOf("exit-plan-default" to PermissionMode.SUPERVISED, "exit-plan-accept-edits" to PermissionMode.AUTO_ACCEPT_EDITS),
  ) { ReplayAgent.connect(it) }

  /** The vendors' programs the user located, as the settings hold them now ([j3.settings.AgentProgram]). */
  @Volatile
  var programs: List<j3.settings.AgentProgram> = emptyList()

  /**
   * The environment the agent [agentId] is probed and run in: the login shell's, so that the agent finds the same
   * `PATH` and sign-in as a terminal would, with the folder of the program the user located for it first on `PATH`
   * ([j3.settings.withProgram]; nothing is put there for a program that has gone).
   */
  fun envFor(agentId: String): Map<String, String> = j3.settings.withProgram(agentEnv(), j3.settings.programOf(programs, agentId))

  /** The located programs a page of the settings holds and has not stored yet; null while no page holds any. Only a check of an agent looks at them. */
  @Volatile
  var heldPrograms: List<j3.settings.AgentProgram>? = null

  /**
   * The environment the agent [agentId] is checked in ([j3.settings.probeEnv]): as [envFor], but with the program a
   * page of the settings holds in place of the stored one, so that the handshake and the look for the vendor's
   * program are of one installation. A thread never runs in it.
   */
  fun probeEnvFor(agentId: String): Map<String, String> = j3.settings.probeEnv(agentEnv(), programs, heldPrograms, agentId)

  /**
   * The ACP adapter for Claude Code, as listed in the ACP registry (entry `claude-acp`), its release 0.119.2 of 2026-12-22.
   * Only the Apple-silicon macOS build is listed here because that is the only platform j3 is built for so far.
   * The adapter's licence is proprietary: j3 downloads it to the user's machine and never redistributes it.
   */
  val claudePackage = AgentPackage(
    id = "claude-acp",
    name = "Claude agent",
    version = "0.119.2",
    archiveUrl = "https://github.com/agentclientprotocol/claude-agent-acp/releases/download/v0.119.2/claude-agent-acp-darwin-arm64.zip",
    sha256 = "0a17566de066e66845f328516ac9aa0bb9831c9abc3232efdf8762359d4ef294",
    command = "./claude-agent-acp",
    megabytes = 226,
  )

  /** The install of [claudePackage]: a start that stops waiting for it leaves it running for the next one. */
  private val claudeInstall = SharedInstall({ AgentInstaller().installed(claudePackage) }, { AgentInstaller().install(claudePackage) })

  /** Claude Code, using the sign-in the user already has. The adapter is downloaded the first time it is needed. */
  val claude = AgentDefinition(
    "claude", "Claude Code",
    // Claude's adapter starts every session in "auto", where it decides for itself what needs approval. A thread's
    // permission mode is applied as soon as the session exists, so a supervised thread is switched to "default".
    modeIds = mapOf(
      PermissionMode.PLAN to "plan",
      PermissionMode.SUPERVISED to "default",
      PermissionMode.AUTO_ACCEPT_EDITS to "acceptEdits",
      PermissionMode.AUTO to "auto",
      PermissionMode.FULL_ACCESS to "bypassPermissions",
    ),
    usageCommand = "/usage",
    // The adapter's answers to "Ready to code?" (read 2026-11-27). The "clear" ones also emptied the context; 0.119.2 offers them no more.
    planOptionModes = mapOf(
      "exit-plan-default" to PermissionMode.SUPERVISED,
      "exit-plan-accept-edits" to PermissionMode.AUTO_ACCEPT_EDITS, "exit-plan-clear-accept-edits" to PermissionMode.AUTO_ACCEPT_EDITS,
      "exit-plan-auto" to PermissionMode.AUTO, "exit-plan-clear-auto" to PermissionMode.AUTO,
      "exit-plan-bypass" to PermissionMode.FULL_ACCESS, "exit-plan-clear-bypass" to PermissionMode.FULL_ACCESS,
    ),
    // The adapter as it lies on the disk. A probe downloads nothing.
    probe = ProbeWay.Handshake(
      { probeEnvFor("claude") }, "its adapter is downloaded when the first thread starts",
      { withContext(Dispatchers.IO) { AgentInstaller().installed(claudePackage)?.let { listOf(it.toString()) } } },
      // Claude Code itself is there: the adapter is j3's to fetch, so the agent is not "not installed".
      foundWithout = { env -> resolveCommand("claude", env["PATH"]) != null },
    ),
  ) { scope ->
    val downloaded = CompletableDeferred<Unit>()
    // The login shell's environment, so the agent finds the same PATH and sign-in as a terminal would.
    val process = ProcessAgentConnection(scope, envFor("claude")) { _, onStatus ->
      val command = claudeInstall.command { onStatus(downloadText(claudePackage)) }
      downloaded.complete(Unit)
      listOf(command.toString())
    }
    builtInStartLimit(process, "Claude Code", downloaded)
  }

  /**
   * Codex, through its ACP adapter (registry entry `codex-acp`, read 2026-11-26), run with npx so nothing is installed
   * by j3: npx fetches it when the first thread of Codex starts, and never before. It uses the Codex sign-in the user already has. The modes are the ones the adapter reported on 2026-11-26, and 2.17.0 has them too.
   */
  val codex = AgentDefinition(
    "codex", "Codex",
    // The adapter starts a session in the mode that the sandbox of the user's Codex configuration gives; a thread's mode is applied once the session exists.
    modeIds = mapOf(
      PermissionMode.SUPERVISED to "read-only",
      PermissionMode.AUTO_ACCEPT_EDITS to "workspace-write",
      PermissionMode.AUTO to "agent",
      PermissionMode.FULL_ACCESS to "agent-full-access",
    ),
    usageCommand = "/status",
    // "Implement this plan?" names no mode: Codex goes on as it was before planning.
    planOptionsAsBefore = setOf("implement_plan"),
    // The adapter as it lies on the disk, as Claude's: a check runs no npx and fetches nothing.
    probe = ProbeWay.Handshake(
      { probeEnvFor("codex") }, CODEX_ADAPTER_LATER, { env -> codexProbeCommand(env) },
      // Codex itself is there: its adapter comes with the first thread, so the agent is not "not installed".
      foundWithout = { env -> resolveCommand("codex", env["PATH"]) != null },
    ),
  ) { scope ->
    val env = envFor("codex")
    val limitMs = codexStartLimitMs(fetching = codexFetchNote(env) != null)
    val resolved = CompletableDeferred<Unit>()
    val process = ProcessAgentConnection(scope, env) { _, onStatus ->
      val fetching = codexFetchNote(env)
      val command = codexCommand(env)
      onStatus(fetching ?: "Starting Codex.")
      resolved.complete(Unit)
      command
    }
    builtInStartLimit(process, "Codex", resolved, limitMs)
  }

  /**
   * The agents of the catalogue that have a command ([AGENT_CATALOG]: OpenCode, Gemini CLI, GitHub Copilot CLI,
   * Antigravity), in its order: each checked by a handshake once its `--help` names its ACP words, and started as an
   * agent the user added is ([catalogDefinition]).
   */
  private val catalogued: List<AgentDefinition> = AGENT_CATALOG.mapNotNull { entry -> catalogDefinition(entry, { probeEnvFor(entry.id) }) { envFor(entry.id) } }

  private val builtIn = listOf(claude, codex) + catalogued + replay

  @Volatile
  private var merged: List<AgentDefinition> = builtIn

  private val _revision = kotlinx.coroutines.flow.MutableStateFlow(0)

  /** Goes up each time the agents of the user changed. */
  val revision: kotlinx.coroutines.flow.StateFlow<Int> = _revision

  /** Takes the agents the user added, as the settings hold them now. Nothing is started. */
  @Synchronized
  fun useCustom(agents: List<j3.settings.CustomAgent>) {
    aliases = mergedAliases(builtIn, agents)
    val now = mergedAgents(builtIn, agents, merged) { agentEnv() }
    if (now.size == merged.size && now.indices.all { now[it] === merged[it] }) return
    merged = now
    _revision.value++
  }

  /** The built-in agents and then the ones the user added. */
  fun all(): List<AgentDefinition> = merged

  /** The agents of the user that are a catalogue agent ([mergedAliases]): their id, and that agent's. */
  @Volatile
  private var aliases: Map<String, String> = emptyMap()

  /** The agent [id]; for an agent of the user that is a catalogue agent, that agent. */
  fun byId(id: String): AgentDefinition? = all().firstOrNull { it.id == id } ?: aliases[id]?.let { same -> all().firstOrNull { it.id == same } }

  /** The agent [id], or what stands in for an agent j3 does not know: it answers nothing and says so. Never another agent. */
  fun orMissing(id: String): AgentDefinition = byId(id) ?: missingAgent(id) { byId(id) }
}

/**
 * The modes j3 applies to any agent by answering its permission requests itself: they need no mode of the agent's
 * own (board `DefaultMode`). Auto and Plan do: the agent reviews its own actions, or plans.
 */
val J3_ANSWERED_MODES: List<PermissionMode> = listOf(PermissionMode.SUPERVISED, PermissionMode.AUTO_ACCEPT_EDITS, PermissionMode.FULL_ACCESS)
