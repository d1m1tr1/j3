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
 * The newest versions j3 was told (spec 2026-12-11 and 2026-12-23, "The look online"). A look runs when Settings › Agents
 * opens, after an update, on `Check again`, and once a day for an agent when the user sends it a message ([MessageLooks]).
 * Never at start, never on a timer, and never with the switch off.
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

private val LOG = com.intellij.openapi.diagnostic.logger<MessageLooks>()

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
  /** Where each look is noted before it goes out. The first use reads a file. Null for a page's own versions: they are no looks of the app. */
  private val days: (() -> j3.agents.AgentLooks)? = null,
) {
  private val _newest = MutableStateFlow<Map<String, Newest>>(emptyMap())

  /** By agent id: what is known of its newest version. Empty with the switch off. */
  val newest: StateFlow<Map<String, Newest>> = _newest

  /** By agent, how many requests went out since j3 started: counted where one is made. */
  internal val requests = java.util.concurrent.ConcurrentHashMap<String, Int>()

  private val lock = Any()
  private val kept = HashMap<String, Kept>()

  /** By address, the request that runs. It says null when a message was to cause it and the last look for the agent is under a day old. */
  private val asking = HashMap<String, Deferred<Kept?>>()

  /** The answers are noted one after the other: a switch-off that comes after one takes it away again. */
  private val notes = Dispatchers.IO.limitedParallelism(1)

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

  /**
   * The look for a message that the user sent to [agentId], whose program [cli] tells: at most one request a day, whatever came
   * of the last one. With no request the version that the same address named before is known again. What a place does not say
   * takes nothing away. Ends with the look, and cuts none off that the settings began.
   */
  suspend fun lookForMessage(agentId: String, cli: suspend () -> CliInfo?) {
    ready()
    if (!on()) return
    val now = cli() ?: return
    val program = now.path ?: return
    val number = synchronized(lock) {
      if (_newest.value[agentId]?.program != program) _newest.update { it - agentId }
      looks.getOrPut(agentId) { ++counter }
    }
    lookOne(agentId, now, program, anew = false, number, message = true)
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
    if (days != null) scope.launch(notes) { days().forgetAnswers() }
  }

  /** Whether the look [number] of [agentId] is still the last one, with the switch on. Under [lock]. */
  private fun current(agentId: String, number: Long): Boolean = looks[agentId] == number && on()

  private suspend fun lookOne(agentId: String, cli: CliInfo, program: String, anew: Boolean, number: Long, message: Boolean = false) {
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
    fun known() = _newest.value[agentId]?.takeIf { it.place?.address == place.address }
    if (message && known() == null && days != null) {
      val before = withContext(Dispatchers.IO) { days().all.value[agentId] }
      if (before?.newest != null && before.address == place.address) show(agentId, number, first.copy(place = place, version = before.newest, checkedAt = before.askedAt))
    }
    val answer = answerOf(place, anew, agentId, number, message)
    if (message && answer?.version == null) known()?.takeIf { answer == null || it.version != null }?.let {
      return show(agentId, number, first.copy(place = place, version = it.version, failed = it.failed, checkedAt = it.checkedAt))
    }
    if (answer == null) return
    show(agentId, number, first.copy(place = place, version = answer.version, failed = answer.failed, checkedAt = answer.at))
  }

  private fun show(agentId: String, number: Long, newest: Newest) {
    synchronized(lock) {
      // A later look, a switch-off or another program since this look began: its answer is not shown.
      if (!current(agentId, number)) return
      _newest.update { it + (agentId to newest) }
    }
  }

  /** The answer of [place]: kept, or asked now. Null when the look [number] of [agentId] is no longer current, and for a [message] when the last look is under a day old. */
  private suspend fun answerOf(place: Place, anew: Boolean, agentId: String, number: Long, message: Boolean): Kept? {
    while (true) {
      val running = synchronized(lock) {
        // A switch-off or a later look since this look began: nobody is asked for it.
        if (!current(agentId, number)) return null
        val known = kept[place.address]
        if (!anew && known != null && now() - known.at < (if (known.version == null) FAILURE_KEPT_MS else ANSWER_KEPT_MS)) return known
        // One request per address at a time: a second ask waits for the one that runs.
        asking[place.address] ?: ask(place, era, agentId, message).also { asking[place.address] = it }
      }
      val said = try {
        running.await()
      }
      catch (e: kotlinx.coroutines.CancellationException) {
        // The request was stopped by a switch-off; this look goes on only when it was not itself cancelled.
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        return null
      }
      // The one that ran was a message's, and it was not due: the settings ask all the same.
      if (said != null || message) return said
    }
  }

  /**
   * Asks [place] once for [agentId], after that was noted; null when a [message] may not ask now. A fetch that throws is a
   * failure. What it said is kept only when no switch-off came since [asked].
   */
  private fun ask(place: Place, asked: Long, agentId: String, message: Boolean): Deferred<Kept?> {
    lateinit var self: Deferred<Kept?>
    self = scope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
      try {
        val noted = days?.let { withContext(Dispatchers.IO) { it() } }
        if (noted?.reserve(agentId, message) == false) return@async null
        if (synchronized(lock) { era != asked } || !on()) return@async null
        requests.merge(agentId, 1, Int::plus)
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
        if (noted != null) scope.launch(notes) { if (synchronized(lock) { era == asked }) noted.answered(agentId, place.address, made.version) }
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

/**
 * The look for each message of the user (spec 2026-12-23, "The look online"): it runs beside the message, which never waits for it.
 * [cli] gives the program of an agent once it was looked for, [offered] has [notices] told what is known now, and [notices] says it in
 * one thread. A failure is said nowhere.
 */
class MessageLooks(
  private val scope: CoroutineScope, private val versions: AgentVersions, private val cli: suspend (agentId: String) -> CliInfo?, private val offered: (agentId: String) -> Unit,
  private val notices: () -> AgentNotices,
) {
  /** By agent, how many looks run. Its lock makes one step of a press and its count, and of the last look and its end. */
  private val running = HashMap<String, Int>()

  /** The user pressed, and [threadId] took a message for [agentId]. Returns at once. */
  fun sent(agentId: String, threadId: String) {
    val told = notices()
    synchronized(running) {
      running.merge(agentId, 1, Int::plus)
      told.sent(agentId, threadId)
    }
    scope.launch(Dispatchers.IO) {
      try {
        versions.lookForMessage(agentId) { cli(agentId) }
      }
      catch (e: Exception) {
        com.intellij.diagnostic.rethrowControlFlowException(e)
        LOG.warn("j3: no look for a new version of an agent (${e.javaClass.simpleName})")
      }
      finally {
        // Before the end is said: the thread that sent has what this look found.
        offered(agentId)
        synchronized(running) {
          val left = (running[agentId] ?: 1) - 1
          if (left > 0) running[agentId] = left
          else {
            running -= agentId
            told.lookEnded(agentId)
          }
        }
      }
    }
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
    days = { AgentNoticesService.getInstance().looks },
  )

  private val messages = MessageLooks(scope, versions, ::checkedCli, { AgentNoticesService.getInstance().tellOffers() }) { AgentNoticesService.getInstance().notices }

  /** The user pressed, and the thread [threadId] took a message for [agentId]: once for each press, and never when a message leaves the queue. Returns at once. */
  fun messageSent(agentId: String, threadId: String) = messages.sent(j3.agents.gateId(agentId), threadId)

  /** The program of [agentId] as it is installed now. It is asked for its update command once, and again when it is another file. Null for an agent with no program that j3 knows. */
  private suspend fun checkedCli(agentId: String): CliInfo? {
    if (cliName(agentId) == null) return null
    val service = AgentStatesService.getInstance()
    j3.agents.AgentPrograms.installed(agentId)
    service.states.refresh(agentId, unasked = service.book.knowsUpdates(agentId))
    kotlinx.coroutines.withTimeoutOrNull(CHECK_WAIT_MS) { service.states.checks.first { it[agentId] !is AgentCheck.Checking } } ?: return null
    return service.book.all.value[agentId]?.cli
  }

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
