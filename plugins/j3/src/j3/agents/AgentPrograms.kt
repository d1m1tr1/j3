package j3.agents

import com.intellij.diagnostic.rethrowControlFlowException
import j3.settings.AgentProgram
import j3.settings.AgentStatesService
import j3.settings.AgentVersionsDev
import j3.settings.CliInfo
import j3.settings.J3SettingsService
import j3.settings.programOf
import j3.settings.shortPath
import j3.settings.withProgram
import j3.settings.withProgramOf
import com.intellij.openapi.application.ApplicationManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.MessageFormat
import java.util.ResourceBundle
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/*
 * The version of the installed program of each agent, and whether j3 takes it (spec 2026-12-23, "One snapshot of what
 * is ready"). A version is read by `--version`, and kept while the file of the program is the same.
 */

private val versionWords by lazy { ResourceBundle.getBundle("messages.J3Versions") }

/** The text [key] about the versions of the agents, with [args]. An apostrophe is written twice in a text that has parts. */
internal fun versionWord(key: String, vararg args: Any): String =
  if (args.isEmpty()) versionWords.getString(key) else MessageFormat.format(versionWords.getString(key), *args)

/** Why no start of the agent [agentId] was tried. The message is a sentence of j3's, which says nothing of where the user's message is. */
class ProgramProblem(
  val kind: Kind, val agentId: String, message: String,
  /** The program that is too old, and its version. */
  val program: InstalledProgram? = null, val version: String? = null,
) : AgentStartProblem(message) {
  enum class Kind { NOT_INSTALLED, LOCATED_GONE, TOO_OLD }

  companion object {
    fun notInstalled(agentId: String, name: String): ProgramProblem = ProgramProblem(Kind.NOT_INSTALLED, agentId, versionWord("start.notInstalled", name))

    /** The program that the user located at [path] is gone. [home] is written `~`. */
    fun locatedGone(agentId: String, name: String, path: String, home: String): ProgramProblem =
      ProgramProblem(Kind.LOCATED_GONE, agentId, versionWord("start.locatedGone", name, shortPath(path, home)))

    fun tooOld(agentId: String, name: String, version: String, minimum: String, program: InstalledProgram? = null): ProgramProblem =
      ProgramProblem(Kind.TOO_OLD, agentId, versionWord("start.tooOld", name, version, minimum), program, version)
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
  /** By agent: goes up with [forget] and with what an update put in, so that a read that began before them is not kept. Guarded by itself. */
  private val changes = HashMap<String, Int>()
  /** Numbers the reads and the writes in the order in which they begin. Guarded by [changes]. */
  private var order = 0L
  /** By agent: the number of what was written last. What began before it is not kept. Guarded by [changes]. */
  private val last = HashMap<String, Long>()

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

  /** The number of a read that begins now, for the [put] of what it says. */
  fun begin(): Long = synchronized(changes) { ++order }

  /** Puts in what the owner of an update read itself; what a read said that began as [began] ([begin]) only when nothing that began later was written. */
  fun put(program: InstalledProgram, version: String?, began: Long? = null): Unit = synchronized(changes) {
    if (!isLatest(program.agentId, began ?: ++order)) return
    // What another read said cuts none off: of two reads the one that began later counts, whichever ends last.
    if (began == null) changes.merge(program.agentId, 1, Int::plus)
    if (version == null) kept.remove(program.agentId) else kept[program.agentId] = Kept(program.mark, version, now())
  }

  fun forget(agentId: String): Unit = synchronized(changes) {
    changes.merge(agentId, 1, Int::plus)
    last[agentId] = ++order
    kept.remove(agentId)
  }

  /** Whether what began as [began] is the newest for [agentId], and notes it then. Under [changes]. */
  private fun isLatest(agentId: String, began: Long): Boolean {
    if (began < (last[agentId] ?: 0)) return false
    last[agentId] = began
    return true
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
    val began = begin()
    val said = try { read(program) } catch (e: Exception) { rethrowControlFlowException(e); null }
    synchronized(changes) {
      if (changes[program.agentId] != before) return keptOf(program)?.version ?: said
      if (!isLatest(program.agentId, began)) return keptOf(program)?.version ?: said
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
data class Readiness(val agentId: String, val found: ProgramFound?, val version: String?, val minimum: String?, val check: AgentState?, val updates: Boolean = false,
                     /** Where the updates of the agent are turned off; null: they are not, as far as j3 can read. */
                     val updatesOff: Found? = null) {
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

  private class Written(var found: Long = 0, var check: Long = 0, var updates: Long = 0, /** The program that was asked for them. */ var asked: ProgramFound? = null)
  private val written = HashMap<String, Written>()
  private var last = 0L

  @Synchronized
  fun ticket(): Long = ++last

  /**
   * The program of [agentId] was looked for: [found], with its [version]. What the agent said stays while its program is
   * the same one. [updates]: whether its help lists an update; null when that was not asked, and [updatesOff] was not read then either.
   */
  @Synchronized
  fun found(agentId: String, found: ProgramFound, version: String?, minimum: String?, updates: Boolean? = null, updatesOff: Found? = null, ticket: Long = ticket()) {
    val order = written.getOrPut(agentId) { Written() }
    val known = _all.value[agentId]
    val asked = updates != null && ticket >= order.updates
    if (asked) {
      order.updates = ticket
      order.asked = found
    }
    if (ticket < order.found) {
      // A start found the same program meanwhile, and did not ask whether it can update itself.
      if (asked && known?.found == found) _all.value += agentId to known.copy(updates = updates == true, updatesOff = updatesOff)
      return
    }
    order.found = ticket
    val before = known?.takeIf { it.found == found }
    _all.value += agentId to Readiness(agentId, found, version, minimum, before?.check, updates ?: before?.updates ?: false, if (updates != null) updatesOff else known?.updatesOff)
  }

  /** Whether the program of [agentId] that is known now was asked for an update command: a start finds a new file and does not ask it. */
  @Synchronized
  fun knowsUpdates(agentId: String): Boolean = _all.value[agentId]?.found.let { it != null && it == written[agentId]?.asked }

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

/** The installed program of an agent that can be started now: [version] is what it said (null: none), [env] what it or its adapter is started with. */
data class ReadyProgram(val program: InstalledProgram, val version: String?, val env: Map<String, String>)

/** What the process of an agent is started with, and the [version] of the installed program behind it (null: not known). */
class AgentLaunch(val command: List<String>, val env: Map<String, String>, val version: String?)

/** What [AgentProgramFinder.afterInstall] found: the [program] (null: none) with its [version], and the located path that is [gone]. */
data class Installed(val program: InstalledProgram?, val version: String?, val gone: String?)

/**
 * The one way to the installed program of an agent (spec 2026-12-23, "Which program runs"): each start asks it, and
 * nothing of an earlier look counts. [env] is the environment of the agents, [stored] the programs that the user
 * located, [askAgain] asks the login shell for its PATH once more, [read] reads a version, and what is found goes into
 * the [book].
 */
class AgentProgramFinder(
  private val env: () -> Map<String, String>, private val stored: suspend () -> List<AgentProgram> = { emptyList() }, private val askAgain: suspend () -> Unit = {},
  private val read: suspend (InstalledProgram, Map<String, String>) -> String? = { program, now -> readVersion(program, now) },
  private val book: () -> ReadinessBook? = { null }, private val home: String = System.getProperty("user.home"),
  /** An update cuts a read of a version off, and it runs again after it. */
  private val gate: AgentGate = AGENT_GATE, now: () -> Long = System::currentTimeMillis,
  /** For a dev run with programs of its own: a located program outside this folder is none. Null: each one counts. */
  private val onlyIn: java.nio.file.Path? = null,
) {
  /** The versions of the programs that are stored or stand on the PATH. One that a page only holds is read each time. */
  val versions: ProgramVersions = ProgramVersions({ read(it, env()) }, now)

  private val asking = Mutex()
  private val asks = AtomicLong()

  /** The login shell is asked once more. Those that want it while it is asked share one question that began after they came. */
  private suspend fun askOnceMore() {
    val before = asks.get()
    asking.withLock {
      if (asks.get() > before) return
      asks.incrementAndGet()
      askAgain()
    }
  }

  /** The path of the program that the user located. */
  private suspend fun located(agentId: String, page: List<AgentProgram>?): String? =
    programOf(page ?: stored(), agentId)?.takeIf { path -> onlyIn == null || realProgram(path)?.let { java.nio.file.Path.of(it).startsWith(onlyIn) } == true }

  /** The program of [agentId] now, with the programs of a [page] of the settings in place of the stored ones. With [again] the login shell is asked once more before there is none. */
  private suspend fun find(agentId: String, page: List<AgentProgram>?, again: Boolean): ProgramFound {
    val located = located(agentId, page)
    val found = findProgram(agentId, env(), located)
    if (found != ProgramFound.Missing || !again || j3.settings.cliName(agentId) == null) return found
    askOnceMore()
    return findProgram(agentId, env(), located)
  }

  /**
   * Finds the program of [agentId] anew, reads its version, and notes both in the book. Fails with a [ProgramProblem]
   * when there is none, when the one that the user located is gone, and when it is too old. A [page] of the settings
   * asks with the programs that it holds: then nothing is noted.
   */
  suspend fun ready(agentId: String, page: List<AgentProgram>? = null, again: Boolean = true): ReadyProgram = withContext(Dispatchers.IO) {
    val (found, version) = look(agentId, page, again)
    val name = AgentDefinitions.byId(agentId)?.name ?: agentId
    val minimum = minimumOf(agentId)
    when (found) {
      ProgramFound.Missing -> throw ProgramProblem.notInstalled(agentId, name)
      is ProgramFound.LocatedGone -> throw ProgramProblem.locatedGone(agentId, name, found.path, home)
      is ProgramFound.There -> {
        if (!accepted(version, minimum)) throw ProgramProblem.tooOld(agentId, name, version.orEmpty(), minimum.orEmpty(), found.program)
        ReadyProgram(found.program, version, programEnv(found.program, env()))
      }
    }
  }

  /** What is installed now, and its version, for a decision about an agent that runs. It fails for no program, and does not ask the login shell again. */
  suspend fun installed(agentId: String): Pair<ProgramFound, String?> = withContext(Dispatchers.IO) { look(agentId, null, again = false) }

  /**
   * Looks for the program of [agentId] after something can have installed it, also in a folder that is new on the login
   * shell's PATH. When the program that the user located is gone, the first one on the PATH is found all the same, and
   * [Installed.gone] is the located path: whoever asks decides what becomes of it.
   */
  suspend fun afterInstall(agentId: String): Installed = withContext(Dispatchers.IO) {
    versions.forget(agentId)
    val (found, version) = look(agentId, null, again = true)
    if (found !is ProgramFound.LocatedGone) return@withContext Installed((found as? ProgramFound.There)?.program, version, null)
    val (other, its) = look(agentId, withProgramOf(stored(), agentId, null), again = true)
    Installed((other as? ProgramFound.There)?.program, its, found.path)
  }

  /** Reads the version of a script once more when its last read is a day old. For the next message: whoever sends one does not wait for it. */
  suspend fun refreshIfDue(agentId: String): Unit = gate.check(gateId(agentId)) { (find(agentId, null, again = false) as? ProgramFound.There)?.let { versions.refreshIfDue(it.program) } }

  private suspend fun look(agentId: String, page: List<AgentProgram>?, again: Boolean): Pair<ProgramFound, String?> = gate.check(gateId(agentId)) { lookNow(agentId, page, again) }

  private suspend fun lookNow(agentId: String, page: List<AgentProgram>?, again: Boolean): Pair<ProgramFound, String?> {
    val book = if (page == null) book() else null
    val ticket = book?.ticket()
    val found = find(agentId, page, again)
    val version = (found as? ProgramFound.There)?.program?.let { if (page == null) versions.of(it) else read(it, env()) }
    if (book != null && ticket != null) book.found(agentId, found, version, minimumOf(agentId), ticket = ticket)
    return found to version
  }

  /** The program of [agentId] for a row, with its version and whether it can update itself ([AgentProbe.cli]); null for an agent with no program that j3 knows. */
  suspend fun cli(agentId: String, page: List<AgentProgram>?): CliInfo? = gate.check(gateId(agentId)) { cliNow(agentId, page) }

  private suspend fun cliNow(agentId: String, page: List<AgentProgram>?): CliInfo? {
    if (find(agentId, page, again = true) == ProgramFound.Missing && j3.settings.cliName(agentId) == null) return null
    val before = versions.begin()
    val found = AgentProbe().cli(agentId, env(), located(agentId, page))
    // Read this moment: the next start need not read it again. Not over what an update or another look put in meanwhile.
    if (page == null && found?.version != null) found.program?.let { versions.put(it, found.version, began = before) }
    return found?.let { updatedByWinGet(agentId, it, home, ON_WINDOWS) }?.copy(updatesOff = updatesOff(agentId))
  }

  /**
   * Where the updates of [agentId] are turned off, read now from its local files and the environment, whatever the switch
   * for looking online says. Null when they are not, and when that cannot be read. Not on the UI thread.
   */
  fun updatesOff(agentId: String): Found? = if (agentId != "claude") null
    else readClaudeUpdates(AgentVersionsDev.home ?: home, env(), managedDir = AgentVersionsDev.managedDir ?: managedDir(System.getProperty("os.name").orEmpty())).updatesOff

  /** The environment of a terminal that runs the program at [path]: its folder stands first on the PATH. */
  fun environment(path: String): Map<String, String> = withProgram(env(), path)
}

/** [found] of [agentId] with no update of its own when WinGet installed it: that one is updated by WinGet alone, whatever the program's help lists. */
internal fun updatedByWinGet(agentId: String, found: CliInfo, home: String, windows: Boolean): CliInfo =
  if (found.program?.let { installOf(agentId, it.mark.realPath, home, null, windows, null)?.way } == InstallWay.WINGET) found.copy(updates = false) else found

/** The app's [AgentProgramFinder]. */
object AgentPrograms {
  private val app = AgentProgramFinder(
    { agentEnv() },
    stored = { ApplicationManager.getApplication()?.getService(J3SettingsService::class.java)?.loadedValues()?.agentPrograms ?: AgentDefinitions.programs },
    askAgain = { LoginPath.askAgain() }, book = { ApplicationManager.getApplication()?.getService(AgentStatesService::class.java)?.book },
  )

  /** Stands in for the app's in a test, which has programs, a PATH and a home of its own. */
  @Volatile
  internal var forTest: AgentProgramFinder? = null

  val finder: AgentProgramFinder get() = forTest ?: app
  val versions: ProgramVersions get() = finder.versions

  /** As [AgentProgramFinder.ready]. */
  suspend fun ready(agentId: String, page: List<AgentProgram>? = null, again: Boolean = true): ReadyProgram = finder.ready(agentId, page, again)

  /** As [AgentProgramFinder.installed]. */
  suspend fun installed(agentId: String): Pair<ProgramFound, String?> = finder.installed(agentId)

  /** As [AgentProgramFinder.refreshIfDue]. */
  suspend fun refreshIfDue(agentId: String): Unit = finder.refreshIfDue(agentId)
}
