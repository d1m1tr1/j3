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
  /**
   * Nobody has seen yet that this agent asks before it changes something, in the mode in which it should: it takes a prompt to find out. It
   * counts as one that does not ask, so it reviews nothing ([j3.review.keepsToReading]).
   */
  val askingUnproven: Boolean = false,
  /** The entry of the settings this agent was made of; null for a built-in agent. */
  val custom: j3.settings.CustomAgent? = null,
  /** What j3 starts to read a session of this agent without opening it ([j3.agents.acp.SessionReader]); null for an agent whose sessions cannot be read so. */
  val reads: (suspend () -> AgentLaunch)? = null,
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

/** The adapter of Codex that is a part of j3, and the checksum of its file: `tools/adapters.sh` gives both. */
const val CODEX_ADAPTER_VERSION = "2.17.0"
internal const val CODEX_ADAPTER_SHA256 = "812b89aafbf686423fce75a108e2d62b9d074f28f91141361ddc2b188e63e008"

/** The version of the adapter that j3 pins for the agent [agentId]; null for an agent that j3 starts with no adapter. */
fun adapterVersion(agentId: String): String? = when (agentId) {
  "claude" -> CLAUDE_ADAPTER_VERSION
  "codex" -> CODEX_ADAPTER_VERSION
  else -> null
}

/** What a thread says while j3 downloads the adapter [pkg]. */
internal fun downloadText(pkg: AgentPackage): String = "Downloading the ${pkg.name} ${pkg.version} (about ${pkg.megabytes} MB). This happens once for each version."

/** What a check says of an agent that is there while its adapter is not on the disk yet: a check fetches nothing. */
const val ADAPTER_LATER: String = "its adapter is downloaded when the first thread starts"

/** How long a built-in agent may take to open its session, counted from the end of its adapter's download. */
const val BUILT_IN_START_LIMIT_MS = 120_000L

/** [connection] of the built-in agent [name] with the limit [limit] on its start, counted from [downloaded]. */
private fun builtInStartLimit(
  connection: AgentConnection, name: String, downloaded: Deferred<Unit>,
): AgentConnection = StartLimit(connection, { BUILT_IN_START_LIMIT_MS }, { "$name did not start within ${startTime(it)}. Send the message again." }, downloaded)

/** What a check of a built-in agent starts: its adapter as it lies on the disk. A check downloads nothing. */
private fun adapterProbe(source: AdapterSource): ProbeWay = ProbeWay.Handshake(ADAPTER_LATER, { held ->
  val ready = AgentPrograms.ready(source.agentId, held, again = false)
  ProbeStart(ready.env, withContext(Dispatchers.IO) { source.shared.ready(ready.env) })
})

/**
 * What starts the adapter of [source]: it is installed first where it is not there. [onStatus] hears what is waited for,
 * and [onReady] that nothing is any more.
 */
private suspend fun adapterLaunch(source: AdapterSource, onStatus: (String) -> Unit = {}, onReady: () -> Unit = {}): AgentLaunch {
  // The program first: with none, no adapter is fetched.
  var ready = AgentPrograms.ready(source.agentId)
  var waited = false
  val command = withContext(Dispatchers.IO) {
    source.shared.command(ready.env) {
      waited = true
      onStatus(it)
    }
  }
  // A download takes minutes: what was found before it can be gone, or another one.
  if (waited) ready = AgentPrograms.ready(source.agentId)
  onReady()
  return AgentLaunch(command, ready.env, ready.version)
}

/** A thread's connection to the built-in agent [name] through the adapter of [source]. */
private fun adapterConnection(scope: CoroutineScope, source: AdapterSource, name: String): AgentConnection {
  val downloaded = CompletableDeferred<Unit>()
  val process = ProcessAgentConnection(scope, onSession = { AdapterCleanup.afterSession(source) }) { _, onStatus ->
    adapterLaunch(source, onStatus) { downloaded.complete(Unit) }
  }
  return builtInStartLimit(process, name, downloaded)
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
    set(value) {
      LocatedFolders.use(value)
      field = value
    }

  /**
   * The environment of a terminal in which the user updates the agent [agentId]: the login shell's, so that it has the same
   * `PATH` and sign-in as a terminal of the user's, with the folder of the program the user located for it first on `PATH`
   * ([j3.settings.withProgram]; nothing is put there for a program that has gone).
   */
  fun envFor(agentId: String): Map<String, String> = j3.settings.withProgram(agentEnv(), j3.settings.programOf(programs, agentId))

  /** The ACP adapter for Claude Code on this computer; null when none is made for it. */
  val claudePackage: AgentPackage? = claudePackageHere()

  /** The adapter of Claude Code: by npm, or as the archive [claudePackage]. */
  internal val claudeAdapter: AdapterSource = FetchedAdapter("claude", CLAUDE_NPM, claudePackage, { noClaudeAdapter() }, own = OwnNode.app)

  /** The adapter of Codex: a part of j3. Its packages ask for Node.js 20. */
  internal val codexAdapter: AdapterSource = ShippedAdapter("codex", "Codex", "codex-acp", CODEX_ADAPTER_VERSION, 20, CODEX_ADAPTER_SHA256, own = OwnNode.app)

  /** The adapters that j3 starts agents through, in the order in which it fetches what it must. */
  internal val adapters: List<AdapterSource> = listOf(claudeAdapter, codexAdapter)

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
    probe = adapterProbe(claudeAdapter),
    reads = { adapterLaunch(claudeAdapter) },
  ) { scope -> adapterConnection(scope, claudeAdapter, "Claude Code") }

  /**
   * Codex, through its ACP adapter (registry entry `codex-acp`, read 2026-11-26), which is
   * a part of j3 ([ShippedAdapter]). It uses the Codex sign-in the user already has. The modes are the ones the adapter reported on 2026-11-26, and 2.17.0 has them too.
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
    probe = adapterProbe(codexAdapter),
    reads = { adapterLaunch(codexAdapter) },
  ) { scope -> adapterConnection(scope, codexAdapter, "Codex") }

  /**
   * The agents of the catalogue that have a command ([AGENT_CATALOG]: OpenCode, Gemini CLI, GitHub Copilot CLI,
   * Antigravity), in its order: each checked by a handshake once its `--help` names its ACP words, and started as an
   * agent the user added is ([catalogDefinition]).
   */
  private val catalogued: List<AgentDefinition> = AGENT_CATALOG.mapNotNull { entry -> catalogDefinition(entry) }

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
