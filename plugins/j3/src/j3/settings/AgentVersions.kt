package j3.settings

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import j3.agents.Answer
import j3.agents.ClaudeUpdates
import j3.agents.Install
import j3.agents.NewestFetch
import j3.agents.Place
import j3.agents.versionWord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * The newest versions j3 was told (spec 2026-12-11, "The look online"). A look runs only when Settings › Agents
 * opens, after an update and on `Check again`; never at start and never on a timer; and never with the switch off.
 * Only the version, the time and the place are kept: the body of an answer is dropped.
 */

/**
 * What is known of the newest version of one agent whose program is at [program]: its [install], Claude's settings
 * ([claude]; null for any other agent), the [place] asked (null: none is known or none was asked), the [version] the
 * place named (null: none), whether the place did not answer ([failed]), and when it was asked ([checkedAt]; null:
 * not asked). A [version] of null with [failed] false and a [checkedAt] is a strange answer.
 */
data class Newest(
  val place: Place?, val install: Install?, val version: String?, val failed: Boolean, val checkedAt: Long?, val claude: ClaudeUpdates?,
  val program: String? = null,
  /** What tells the place of the program again; null: only the path is compared. */
  val places: j3.agents.InstallPlaces? = null,
) {
  /** Whether this is of the program that [cli] names now. Another package can stand at the same path since: it has another address. */
  fun isOf(cli: CliInfo?): Boolean {
    if (cli?.path == null || program != cli.path) return false
    if (places == null) return true
    val real = cli.program?.mark?.realPath ?: return false
    if (place == null) {
      // Claude's place can be missing because of its settings.
      return places.install(real) == install && (claude != null || places.place(real, cli.version, null) == null)
    }
    return places.place(real, cli.version, place.channel)?.address == place.address
  }
}

/** What the files on this computer tell of an agent's program: its [install], Claude's settings ([claude]; null for any other agent), and the [places] that told it. */
data class ProgramFacts(val install: Install?, val claude: ClaudeUpdates?, val places: j3.agents.InstallPlaces? = null)

/** How long an answer is kept. */
const val ANSWER_KEPT_MS: Long = 6 * 60 * 60 * 1000L

/** How long a failure or a strange answer is kept. */
const val FAILURE_KEPT_MS: Long = 10 * 60 * 1000L

/** An answer of an address: the [version] it named (null: failed or strange), whether it [failed], and when. */
private data class Kept(val version: String?, val failed: Boolean, val at: Long)

/**
 * Asks the places of the agents for their newest version and keeps the answers by address. [fetch] asks one
 * address (a test gives a fake one); [now] is the clock; [on] is the switch `Look for new versions of agents`;
 * [facts] tells the install and Claude's settings of an agent's program (it reads files: it runs on IO).
 */
class AgentVersions(
  private val scope: CoroutineScope,
  private val fetch: suspend (String) -> Answer,
  private val now: () -> Long,
  private val on: () -> Boolean,
  private val facts: suspend (agentId: String, cli: CliInfo) -> ProgramFacts,
  /** Returns once the stored settings were read: before, the switch is not known. */
  private val ready: suspend () -> Unit = {},
) {
  private val _newest = MutableStateFlow<Map<String, Newest>>(emptyMap())

  /** By agent id: what is known of its newest version. Empty with the switch off. */
  val newest: StateFlow<Map<String, Newest>> = _newest

  private val lock = Any()
  private val kept = HashMap<String, Kept>()
  private val asking = HashMap<String, Deferred<Kept>>()

  /** By agent id, the number of its last look: an older look's answer is not shown. */
  private val looks = HashMap<String, Long>()
  private var counter = 0L

  /** One more of these for a page of the settings with programs of its own. It begins with the answers that are kept here, and tells nothing back. */
  fun forPage(): AgentVersions {
    val made = AgentVersions(scope, fetch, now, on, facts, ready)
    synchronized(lock) { made.kept.putAll(kept) }
    return made
  }

  /** Counts the switch-offs: an answer asked before one is neither kept nor shown. */
  private var era = 0L

  /**
   * Looks for the newest version of each agent of [clis] whose program was found; with [anew] no kept answer is
   * used. An agent whose program was not found loses what was known of it. Nothing with the switch off: then what is
   * known is cleared. Returns at once, with the job that ends when each look has ended.
   */
  fun look(clis: Map<String, CliInfo>, anew: Boolean = false): Job {
    if (!on()) {
      forget()
      return Job().apply { complete() }
    }
    val jobs = ArrayList<Job>()
    for ((agentId, cli) in clis) {
      val program = cli.path
      val number = synchronized(lock) {
        // What was known of another program of this agent, or of none, is not of this one.
        if (_newest.value[agentId]?.program != program) _newest.update { it - agentId }
        (++counter).also { looks[agentId] = it }
      }
      if (program != null && agentId in pageLook(mapOf(agentId to cli), true)) jobs += scope.launch { lookOne(agentId, cli, program, anew, number) }
    }
    return scope.launch { jobs.joinAll() }
  }

  /** An update of [agentId] ended and its program is [cli] now: its place is asked anew, and no other. */
  fun lookAfterUpdate(agentId: String, cli: CliInfo): Job = look(mapOf(agentId to cli), anew = true)

  /**
   * Looks for each agent of [ids] once its check in [checks] has ended, with the program [clis] gives then; an agent
   * whose check ends late is looked for when it ends. Gives up on the agents still checked after [waitMs].
   */
  suspend fun lookAsChecked(
    checks: kotlinx.coroutines.flow.Flow<Map<String, AgentCheck>>, clis: () -> Map<String, CliInfo>, ids: Collection<String>, anew: Boolean,
    waitMs: Long = CHECK_WAIT_MS,
  ) {
    val left = ids.toMutableSet()
    kotlinx.coroutines.withTimeoutOrNull(waitMs) {
      checks.first { now ->
        val ended = left.filter { now[it] !is AgentCheck.Checking && clis()[it] != null }
        if (ended.isNotEmpty()) {
          left -= ended.toSet()
          look(clis().filterKeys { it in ended }, anew)
        }
        left.isEmpty()
      }
    }
  }

  /** The switch was turned off: what is known and kept is dropped, a request that runs is stopped, and no look that runs shows its answer. */
  fun forget() {
    val stopped = synchronized(lock) {
      looks.clear()
      counter++
      era++
      kept.clear()
      _newest.value = emptyMap()
      asking.values.toList().also { asking.clear() }
    }
    stopped.forEach { it.cancel() }
  }

  /** Whether the look [number] of [agentId] is still the last one, with the switch on. Under [lock]. */
  private fun current(agentId: String, number: Long): Boolean = looks[agentId] == number && on()

  private suspend fun lookOne(agentId: String, cli: CliInfo, program: String, anew: Boolean, number: Long) {
    // Before the stored settings were read the switch is not known: nothing is asked until then.
    ready()
    if (synchronized(lock) { !current(agentId, number) }) return
    val (install, claude, places) = withContext(Dispatchers.IO) { facts(agentId, cli) }
    val first = Newest(null, install, null, failed = false, checkedAt = null, claude = claude, program = program, places = places)
    // Updates turned off, or Claude's settings not readable: nothing is asked.
    if (claude != null && (claude.updatesOff != null || claude.channel == null || claude.unknownSwitch)) return show(agentId, number, first)
    val place = j3.agents.placeOf(agentId, install, claude?.channel, cli.version, places?.machine) ?: return show(agentId, number, first)
    synchronized(lock) {
      // Another place now (another channel): what the old one said is not shown while the new one is asked.
      if (current(agentId, number) && _newest.value[agentId]?.let { it.place?.address != place.address } == true) _newest.update { it - agentId }
    }
    val answer = answerOf(place, anew, agentId, number) ?: return
    show(agentId, number, first.copy(place = place, version = answer.version, failed = answer.failed, checkedAt = answer.at))
  }

  private fun show(agentId: String, number: Long, newest: Newest) {
    synchronized(lock) {
      // A later look, a switch-off or another program since this look began: its answer is not shown.
      if (!current(agentId, number)) return
      _newest.update { it + (agentId to newest) }
    }
  }

  /** The answer of [place]: kept, or asked now; null when the look [number] of [agentId] is no longer current. */
  private suspend fun answerOf(place: Place, anew: Boolean, agentId: String, number: Long): Kept? {
    val running = synchronized(lock) {
      // A switch-off or a later look since this look began: nobody is asked for it.
      if (!current(agentId, number)) return null
      val known = kept[place.address]
      if (!anew && known != null && now() - known.at < (if (known.version == null) FAILURE_KEPT_MS else ANSWER_KEPT_MS)) return known
      // One request per address at a time: a second ask waits for the one that runs.
      asking[place.address] ?: ask(place, era).also { asking[place.address] = it }
    }
    return try {
      running.await()
    }
    catch (e: kotlinx.coroutines.CancellationException) {
      // The request was stopped by a switch-off; this look goes on only when it was not itself cancelled.
      kotlinx.coroutines.currentCoroutineContext().ensureActive()
      null
    }
  }

  /** Asks [place] once. A fetch that throws is a failure. What it said is kept only when no switch-off came since [asked]. */
  private fun ask(place: Place, asked: Long): Deferred<Kept> {
    lateinit var self: Deferred<Kept>
    self = scope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
      try {
        val answer = try {
          withContext(Dispatchers.IO) { fetch(place.address) }
        }
        catch (e: kotlinx.coroutines.CancellationException) {
          throw e
        }
        catch (_: Exception) {
          Answer.Failed(place.host)
        }
        val made = when (answer) {
          is Answer.Body -> Kept(j3.agents.versionOfAnswer(answer.text, place.kind), failed = false, at = now())
          is Answer.Failed -> Kept(null, failed = true, at = now())
        }
        synchronized(lock) { if (era == asked) kept[place.address] = made }
        made
      }
      finally {
        synchronized(lock) { if (asking[place.address] === self) asking.remove(place.address) }
      }
    }
    self.start()
    return self
  }
}

/** The app's newest versions: the real fetch, or the dev answers ([AgentVersionsDev]) in a dev run. */
@Service(Service.Level.APP)
class AgentVersionsService(private val scope: CoroutineScope) {
  val versions: AgentVersions = AgentVersions(
    scope,
    fetch = { address -> AgentVersionsDev.answers?.let { devAnswer(it, address) } ?: realFetch(address) },
    now = System::currentTimeMillis,
    on = { J3SettingsService.getInstance().values.value.agentVersionLook },
    facts = ::agentFacts,
    ready = { J3SettingsService.getInstance().loadedValues() },
  )

  /**
   * Once the checks of the agents [ids] that [states] runs have ended (each at most 2 min, each looked for when its own ended), looks for them with the
   * programs found ([anew]: no kept answer). Returns at once: the page never waits.
   */
  fun lookWhenChecked(states: AgentStates, ids: Collection<String>, anew: Boolean = false, into: AgentVersions = versions) {
    scope.launch { into.lookAsChecked(states.checks, { states.clis.value }, ids, anew) }
  }

  /** The newest versions for a page of the settings with programs of its own: what they say stays there. */
  fun forPage(): AgentVersions = versions.forPage()

  /** After the update of [agentId] ended: once its check ended, its place is asked anew with the program found then. */
  fun lookAfterUpdate(states: AgentStates, agentId: String) {
    scope.launch { versions.lookAsChecked(states.checks, { states.clis.value }, listOf(agentId), anew = true) }
  }

  companion object {
    fun getInstance(): AgentVersionsService = service()
  }
}

private suspend fun realFetch(address: String): Answer {
  AgentVersionsDev.realFetches.incrementAndGet()
  return NewestFetch().get(address)
}

/** The dev answer of [address]: its text, a failure for null or for an address with none. Never the network. */
private fun devAnswer(answers: Map<String, String?>, address: String): Answer =
  answers[address]?.let { Answer.Body(it) } ?: Answer.Failed(runCatching { java.net.URI(address).host }.getOrNull().orEmpty())

/** The install of the program at [real]. Null when that is not the file that was checked: the version of [cli] is of the other one, and a new check follows. */
internal fun installNow(cli: CliInfo, real: String?, places: j3.agents.InstallPlaces): Install? =
  real?.takeIf { cli.program == null || cli.program.mark.realPath == it }?.let(places::install)

/** The install of [cli]'s program from its real path, and Claude's settings for Claude. Reads files: not on the UI thread. */
private fun agentFacts(agentId: String, cli: CliInfo): ProgramFacts {
  val home = AgentVersionsDev.home ?: System.getProperty("user.home")
  val env = j3.agents.AgentDefinitions.envFor(agentId)
  val real = cli.path?.let { j3.agents.realProgram(it) }
  val places = j3.agents.InstallPlaces(agentId, home, env["HOMEBREW_PREFIX"], env["CODEX_HOME"], j3.agents.ON_WINDOWS, j3.agents.THIS_MACHINE)
  val install = installNow(cli, real, places)
  val claude = if (agentId == "claude") j3.agents.readClaudeUpdates(home, env, managedDir = AgentVersionsDev.managedDir ?: j3.agents.managedDir(System.getProperty("os.name").orEmpty())) else null
  return ProgramFacts(install, claude, places)
}

/** For dev runs: answers by address in place of the network ([answers]; null: the real fetch), and the folders to read. */
internal object AgentVersionsDev {
  @Volatile var answers: Map<String, String?>? = null

  /** The home to tell the install by and to read Claude's user settings from; null: the user's. */
  @Volatile var home: String? = null

  /** The folder of Claude's managed settings; null: the system's. */
  @Volatile var managedDir: String? = null

  /** How many real fetches ran: a dev run checks that none did. */
  val realFetches: java.util.concurrent.atomic.AtomicInteger = java.util.concurrent.atomic.AtomicInteger()
}

/** The agents of [clis] that a look asks for: none with the switch off, and none whose program was not found. */
fun pageLook(clis: Map<String, CliInfo>, on: Boolean): List<String> = if (!on) emptyList() else clis.filterValues { it.path != null }.keys.toList()

/** The line under `Look for new versions of agents`: every place j3 can ask, and what they get. Antigravity's is named in words, and a press opens its whole address. */
fun switchNote(hosts: List<String>, machine: j3.agents.Machine?): SourceLine {
  val after = " " + versionWord("look.note.sends")
  // j3 knows no address of it for this computer, so it is not asked.
  if (machine == null) return SourceLine(versionWord("look.note.asks", hosts.dropLast(1).joinToString(", "), hosts.last()), null, null, after)
  return SourceLine(versionWord("look.note.asks", hosts.joinToString(", "), "").trimEnd() + " ", versionWord("look.antigravity"), j3.agents.antigravityAddress(machine), after)
}

/**
 * What the row of the program [cli] offers from [newest]: null while no look gave an answer; with the switch off, not
 * known. An answer of another program is not of this one: not known.
 */
fun offerOf(cli: CliInfo?, newest: Newest?, switchOn: Boolean): j3.agents.Offer? {
  if (cli?.path == null) return null
  // Read from the user's own files, with no look online: it holds with the switch off too.
  if (cli.updatesOff != null) return j3.agents.Offer.TurnedOff
  if (!switchOn) return j3.agents.Offer.NotKnown(j3.agents.NotKnownWhy.SWITCH_OFF)
  if (newest == null) return null
  // An answer of another program is not of this one: not known, until the look of this program answers.
  if (!newest.isOf(cli)) return j3.agents.Offer.NotKnown(j3.agents.NotKnownWhy.NO_ANSWER)
  val claude = newest.claude
  val why = when {
    claude != null && (claude.channel == null || claude.unknownSwitch) -> j3.agents.NotKnownWhy.SETTINGS
    newest.place == null -> j3.agents.NotKnownWhy.NO_PLACE
    newest.failed -> j3.agents.NotKnownWhy.NO_ANSWER
    newest.version == null -> j3.agents.NotKnownWhy.STRANGE_ANSWER
    else -> null
  }
  return j3.agents.updateOffer(cli.version, newest.version, newest.place?.channel, claude?.minimum, claude?.updatesOff != null, why)
}

/** How long the page waits for the checks of the agents: one that ends later is not looked for. */
private const val CHECK_WAIT_MS = 120_000L
