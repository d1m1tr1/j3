package j3.agents

import com.intellij.diagnostic.rethrowControlFlowException
import j3.settings.shortPath
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.MessageFormat
import java.util.ResourceBundle
import java.util.concurrent.ConcurrentHashMap

/*
 * The version of the installed program of each agent, and whether j3 takes it (spec 2026-12-23, "One snapshot of what
 * is ready"). A version is read by `--version`, and kept while the file of the program is the same.
 */

private val versionWords by lazy { ResourceBundle.getBundle("messages.J3Versions") }

/** The text [key] about the versions of the agents, with [args]. An apostrophe is written twice in a text that has parts. */
internal fun versionWord(key: String, vararg args: Any): String =
  if (args.isEmpty()) versionWords.getString(key) else MessageFormat.format(versionWords.getString(key), *args)

/** Why no start of the agent [agentId] was tried. The message is a sentence of j3's, which says nothing of where the user's message is. */
class ProgramProblem(val kind: Kind, val agentId: String, message: String) : AgentStartProblem(message) {
  enum class Kind { NOT_INSTALLED, LOCATED_GONE, TOO_OLD }

  companion object {
    fun notInstalled(agentId: String, name: String): ProgramProblem = ProgramProblem(Kind.NOT_INSTALLED, agentId, versionWord("start.notInstalled", name))

    /** The program that the user located at [path] is gone. [home] is written `~`. */
    fun locatedGone(agentId: String, name: String, path: String, home: String): ProgramProblem =
      ProgramProblem(Kind.LOCATED_GONE, agentId, versionWord("start.locatedGone", name, shortPath(path, home)))

    fun tooOld(agentId: String, name: String, version: String, minimum: String): ProgramProblem =
      ProgramProblem(Kind.TOO_OLD, agentId, versionWord("start.tooOld", name, version, minimum))
  }
}

/** How long `--version` may take. */
const val VERSION_LIMIT_MS: Long = 5_000

/** How long the version of a script counts: what it starts can be updated without its file. */
private const val SCRIPT_AGAIN_MS = 24 * 3_600_000L

/** True when [version] is no version, or [minimum] is null. By [compareVersions]. */
fun accepted(version: String?, minimum: String?): Boolean {
  if (version == null || minimum == null) return true
  return (compareVersions(version, minimum) ?: return true) >= 0
}

/** What [program] says its version is, in the environment [env]; null when it says none within [limitMs]. */
suspend fun readVersion(program: InstalledProgram, env: Map<String, String>, limitMs: Long = VERSION_LIMIT_MS): String? =
  // The file that an adapter is given: the link to it can lead to another version a moment later.
  AgentProbe().version(program.agentId, programEnv(program, env), program.start, limitMs)

/**
 * The version of the installed program of each agent, [read] once and kept while its file is the same ([FileMark]). One
 * that could not be read is not kept: it is asked again at the next need. [now] is in milliseconds.
 */
class ProgramVersions(private val read: suspend (InstalledProgram) -> String?, private val now: () -> Long) {
  private class Kept(val mark: FileMark, val version: String, val readAt: Long)

  private val kept = ConcurrentHashMap<String, Kept>()
  /** By agent: one program is started at a time. */
  private val reading = ConcurrentHashMap<String, Mutex>()
  /** By agent: goes up with [put] and [forget], so that a read that began before them is not kept. Guarded by itself. */
  private val changes = HashMap<String, Int>()

  /** The kept version while the [FileMark] is the same, else read now. Null: not readable. */
  suspend fun of(program: InstalledProgram): String? {
    val before = synchronized(changes) {
      keptOf(program)?.let { return it.version }
      changes[program.agentId]
    }
    // Whoever was before can have read it.
    return lockOf(program).withLock { keptOf(program)?.version ?: readNow(program, before) }
  }

  /** For a script whose last read is 24 h old: reads again. Called beside a message, never before it. */
  suspend fun refreshIfDue(program: InstalledProgram) {
    val before = synchronized(changes) {
      if (!isDue(program)) return
      changes[program.agentId]
    }
    lockOf(program).withLock { if (isDue(program)) readNow(program, before) }
  }

  /** Puts in what the owner of an update read itself. */
  fun put(program: InstalledProgram, version: String?): Unit = synchronized(changes) {
    changes.merge(program.agentId, 1, Int::plus)
    if (version == null) kept.remove(program.agentId) else kept[program.agentId] = Kept(program.mark, version, now())
  }

  fun forget(agentId: String): Unit = synchronized(changes) {
    changes.merge(agentId, 1, Int::plus)
    kept.remove(agentId)
  }

  private fun lockOf(program: InstalledProgram): Mutex = reading.computeIfAbsent(program.agentId) { Mutex() }

  private fun keptOf(program: InstalledProgram): Kept? = kept[program.agentId]?.takeIf { it.mark == program.mark }

  /** Also when the clock was set back since: how long ago the read was is not known then. */
  private fun isDue(program: InstalledProgram): Boolean = program.script && keptOf(program)?.let { now() - it.readAt !in 0 until SCRIPT_AGAIN_MS } == true

  /**
   * Reads the version and keeps it, unless something was put in or forgotten since [before], the number of changes when
   * it was asked for. A daily read that says nothing leaves the version that is kept, for one more day.
   */
  private suspend fun readNow(program: InstalledProgram, before: Int?): String? {
    val said = try { read(program) } catch (e: Exception) { rethrowControlFlowException(e); null }
    synchronized(changes) {
      if (changes[program.agentId] != before) return keptOf(program)?.version ?: said
      (said ?: keptOf(program)?.version)?.let { kept[program.agentId] = Kept(program.mark, it, now()) }
    }
    return said
  }
}

/** How far j3 knows an agent, in the order in which it is asked (spec 2026-12-23, "One snapshot of what is ready"). */
enum class ReadyState { NOT_CHECKED, NOT_INSTALLED, LOCATED_GONE, TOO_OLD, CHECKED }

/**
 * What j3 knows of the agent [agentId] at one moment: its program ([found]; null while it was not looked for, and for
 * an agent with no program that j3 knows), that program's own [version], the lowest one that j3 takes ([minimum]), and
 * what the agent said ([check]; null: not asked). [updates]: the program's help lists an update command.
 */
data class Readiness(val agentId: String, val found: ProgramFound?, val version: String?, val minimum: String?, val check: AgentState?, val updates: Boolean = false) {
  val state: ReadyState
    get() = when {
      found == null && check == null -> ReadyState.NOT_CHECKED
      found == ProgramFound.Missing -> ReadyState.NOT_INSTALLED
      found is ProgramFound.LocatedGone -> ReadyState.LOCATED_GONE
      !accepted(version, minimum) -> ReadyState.TOO_OLD
      else -> ReadyState.CHECKED
    }
}

/** The lowest version of the agent [agentId] that j3 takes; null for none. */
fun minimumOf(agentId: String): String? = AGENT_CATALOG.firstOrNull { it.id == agentId }?.minVersion

/**
 * What is known of each agent, for all that ask whether one is ready. Whoever writes takes a [ticket] before it looks
 * at the disk: of two looks the one that began later counts, whichever ends last.
 */
class ReadinessBook {
  private val _all = MutableStateFlow<Map<String, Readiness>>(emptyMap())

  /** By agent id. An agent that was never looked for is not in it. */
  val all: StateFlow<Map<String, Readiness>> = _all

  private class Written(var found: Long = 0, var check: Long = 0)
  private val written = HashMap<String, Written>()
  private var last = 0L

  @Synchronized
  fun ticket(): Long = ++last

  /**
   * The program of [agentId] was looked for: [found], with its [version]. What the agent said stays while its program is
   * the same one. [updates]: whether its help lists an update; null when that was not asked.
   */
  @Synchronized
  fun found(agentId: String, found: ProgramFound, version: String?, minimum: String?, updates: Boolean? = null, ticket: Long = ticket()) {
    val order = written.getOrPut(agentId) { Written() }
    if (ticket < order.found) return
    order.found = ticket
    val before = _all.value[agentId]?.takeIf { it.found == found }
    _all.value += agentId to Readiness(agentId, found, version, minimum, before?.check, updates ?: before?.updates ?: false)
  }

  /** The agent [agentId] was asked, with the program [of] (null: it has none that j3 knows), and said [check]. An answer of another program than the one that is known now is dropped. */
  @Synchronized
  fun checked(agentId: String, check: AgentState, ticket: Long, of: ProgramFound?) {
    val order = written.getOrPut(agentId) { Written() }
    val now = _all.value[agentId]
    if (ticket < order.check || now?.found != of) return
    order.check = ticket
    _all.value += agentId to (now?.copy(check = check) ?: Readiness(agentId, null, null, minimumOf(agentId), check))
  }

  /** Puts in all that is known of an agent at once, as another book has it. */
  @Synchronized
  fun put(readiness: Readiness) {
    val now = ticket()
    written.getOrPut(readiness.agentId) { Written() }.let { it.found = now; it.check = now }
    _all.value += readiness.agentId to readiness
  }

  @Synchronized
  fun forget(agentId: String) {
    // The order stays: a look that began before does not bring the agent back.
    written.getOrPut(agentId) { Written() }.let { it.found = ticket(); it.check = it.found }
    _all.value -= agentId
  }
}
