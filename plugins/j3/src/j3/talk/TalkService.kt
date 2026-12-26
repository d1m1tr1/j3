package j3.talk

import com.intellij.openapi.diagnostic.Logger
import j3.browser.WebCommand
import j3.browser.WebReply
import j3.permissions.PermissionMode
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/*
 * Threads that message each other, wired (plan phase 11 section 7c): the tool server's host over the thread store
 * and the sessions. A message of one thread's agent reaches another thread only as the rules of `Talk.kt` say, and
 * only as a message of that thread's: never as the user's, never as an answer to an approval, never as a mode.
 */

/** What a thread's session needs of the messaging tools. */
interface TalkLink {
  /**
   * The bridge a new session of [thread] is given (its argv, and its secret in the environment), its socket open;
   * null when the thread's project is off, and when the socket cannot be made. The session ends it with
   * [j3.agents.AgentTools.release], which closes only this session's socket. Touches files: not for the UI thread.
   */
  fun toolsFor(thread: J3Thread): j3.agents.AgentTools? = null

  /**
   * Every secret that the tools of [threadId] had in this run of the app, also of a session that is over: no text
   * that goes to an agent holds one. One of an earlier run opens nothing, and is not known any more.
   */
  fun secretsOf(threadId: String): Collection<String> = emptyList()

  /** What the agent of [threadId] is told of j3's tools in front of a message; null when it reads their instructions itself. */
  fun toolWords(threadId: String): String? = null

  /** Whether j3 reminds agents of its tools, as the settings are now. */
  fun reminds(): Boolean = true

  /** The user sent a message in [threadId]: a row of messages between it and another thread without the user ends. */
  fun userSpoke(threadId: String) {}

  /** The user stopped [threadId]'s turn: a card of it that waits for the user is withdrawn, and sends nothing. */
  fun stopped(threadId: String) {}

  /** Turn-specific form of [stopped] so stopping an earlier turn never clears a newer turn's agent page size (#130). */
  fun stopped(threadId: String, turnStartedAt: Long?) = stopped(threadId)

  /**
   * The user changed the agent of [threadId]. A card of the agent before that waits is withdrawn. The threads of
   * [waiting] each have a message in its queue that was meant for the agent before: they are told that it waits.
   */
  fun agentChanged(threadId: String, waiting: Set<String> = emptySet()) {}

  /** Another program answers in [threadId] under the id of its agent, and the user was not asked: what they allowed the one before in the browser is over. */
  fun programChanged(threadId: String) {}

  /** A turn of [threadId] ended with [outcome]. Touches files: not for the UI thread. */
  fun turnEnded(threadId: String, outcome: j3.threads.TurnOutcome) {}

  /** A turn of [threadId] (started at [turnStartedAt]) finished: used to clear turn-scoped browser emulation (#130). */
  fun turnFinished(threadId: String, turnStartedAt: Long? = null) {}

  companion object {
    val NONE: TalkLink = object : TalkLink {}
  }
}

/** How a message reaches the receiver's session. */
fun interface Deliverer {
  /**
   * Hands [text] of the thread [from] to the session of [to]: null when it takes none (settled, deleted, being
   * deleted), true when the message waits behind a running turn, false when it starts a turn now. [onDropped] is
   * called when a message that was taken never reaches the agent. A [note] is j3's note about the thread [from],
   * which [to] started: it is written and handed to the agent as j3's, not as a message of that thread's agent.
   */
  fun deliver(to: String, from: ThreadFacts, text: String, onDropped: () -> Unit, note: Boolean): Boolean?

  /** As [deliver] of a message, with the id under which [standing] and [replace] know it. */
  fun deliverMessage(to: String, from: ThreadFacts, text: String, onDropped: () -> Unit): Received? = deliver(to, from, text, onDropped, note = false)?.let { Received(null, it) }

  /** What was taken: its [id], null when it is not known, and whether it [waits] behind a running turn. */
  class Received(val id: String?, val waits: Boolean)

  /** Where the message [id] for the thread [to] is now; null for one that is not there. */
  fun standing(to: String, id: String): Standing? = null

  /** Gives the message [id] that the thread [sender] sent to [to] the words [text]. False when it does not wait there any more. */
  fun replace(to: String, id: String, sender: String, text: String): Boolean = false

  /**
   * Runs [give], which saves and delivers one message to the thread [to], while that thread is sure to keep the agent
   * [agent]. Null, and nothing run, when it has another one or is being given another one. [give] must be short: the
   * user's change of agent waits for it. The default is for a receiver that has one agent only.
   */
  fun <T> whileAgentIs(to: String, agent: j3.threads.AgentIdentity, give: () -> T): Held<T>? = Held(give())

  /** What came of [whileAgentIs]. */
  class Held<T>(val value: T)

  /**
   * Hands j3's note [text] about the thread [from] to the session of [to], as [deliver] does with `note`. [onWritten]
   * is called once the note stands in [to]'s transcript: a note that only waits in the session's queue is lost when
   * j3 quits. The default takes a note that was taken as written.
   */
  fun deliverNote(to: String, from: ThreadFacts, text: String, onWritten: () -> Unit): Boolean? =
    deliver(to, from, text, {}, note = true).also { if (it != null) onWritten() }
}

/** How a started thread is made and gets its first message. Not for the UI thread: it reads the disk and git. */
fun interface Starter {
  /**
   * Makes the thread that [from] asks for with [ask], in [mode] or a stricter one, and hands it its first message.
   * It asks [call] whether the call may still act right before it makes the thread, and tells [call] when the first
   * message is not taken, also later. An exception means that no thread was made.
   */
  fun start(from: ThreadFacts, ask: StartAsk, mode: j3.permissions.PermissionMode, call: StartCall): Started

  /**
   * What [start] would make of [ask] now, in [mode] or a stricter one, for the card that asks the user; or why it
   * cannot start, so that the user is not asked about it. Makes nothing. The default foresees the starter's agent in
   * the project's folder.
   */
  fun foresee(from: ThreadFacts, ask: StartAsk, mode: j3.permissions.PermissionMode): Foreseen =
    Foreseen.Would(from.agent, null, startPlace(from.project, ask.worktree == true, null), mode, ask)
}

/** What a start would make, as its card says it. */
sealed interface Foreseen {
  /**
   * The new thread's [agent] (shown name) and [agentId], its [place] (as [startPlace] says it) and [mode]. [ask] has
   * the agent and the worktree chosen, so that Start makes what the card said.
   */
  data class Would(val agent: String, val agentId: String?, val place: String, val mode: j3.permissions.PermissionMode, val ask: StartAsk) : Foreseen

  /** Nothing can start, for [reason]: the reply to the agent. */
  data class Not(val reason: String) : Foreseen
}

/** How the running turn of a thread is stopped for the thread that started it. */
fun interface Stopper {
  /**
   * Stops the turn of [threadId] that runs now, without a question. False, and nothing stopped, when no turn of it
   * runs now. It does not wait for the agent: the turn ends after it.
   */
  fun stop(threadId: String): Boolean
}

/** What a [Starter] asks of the call it serves. */
interface StartCall {
  /**
   * Runs [make] when the socket of the call is still the thread's own, in one step against a renewal of it; null,
   * and nothing run, when it is not. [make] must be short: it holds back the thread's tools.
   */
  fun <T> ifLive(make: () -> T): T?

  /**
   * The last look at the starter, as it is in the thread store's own step that makes the thread (the store holds
   * its lock): why nothing may be made now, or null. A change of the starter's mode is serialized with it.
   */
  fun lastLook(starter: J3Thread?): String? = null

  /** The new thread [id] did not take its first message, now or later. */
  fun notTaken(id: String)
}

/** What came of a start. */
sealed interface Started {
  /** The thread [id] was made. [taken] is false when it did not take its first message. */
  data class Made(val id: String, val title: String, val taken: Boolean = true) : Started

  /** No thread was made, for [reason]: the reply to the agent. */
  data class Not(val reason: String) : Started
}

/** The tool's reply, and the line in the sender, for a message the receiver took at once. */
fun delivered(title: String): String = "Delivered to \"${oneLine(title)}\"."

/** The same for a message that waits behind the receiver's running turn. */
fun queued(title: String): String = "Waits in \"${oneLine(title)}\": it goes to the agent when the turn ends."

/** Where a message for a thread is. */
sealed interface Standing {
  /** It started a turn. */
  data object Started : Standing

  /** The agent has it in the turn that runs. */
  data object InTurn : Standing

  /** It is on its way into the running turn, and the agent has not said that it takes it. */
  data object OnWay : Standing

  /** It goes when the turn ends, with [others]. */
  data class Waits(val others: Int) : Standing

  /** It goes into the running turn once the user has answered what the agent asked. */
  data object AfterAnswer : Standing

  /** It waits for the user: they [stopped] the thread, or it waits for them for another reason. */
  data class Held(val stopped: Boolean) : Standing
}

/** What the sender is told of its message for the thread [title]. That the agent read it is never said: nobody knows it. */
fun standingWords(standing: Standing, title: String): String {
  val name = oneLine(title)
  return when (standing) {
    Standing.Started -> delivered(title)
    Standing.InTurn -> "Handed to the running turn of \"$name\"."
    Standing.OnWay -> "On its way to \"$name\": it goes into the running turn, or when that turn ends."
    is Standing.Waits -> if (standing.others <= 0) queued(title) else "Waits in \"$name\": it goes to the agent with ${standing.others} other${if (standing.others == 1) "" else "s"} when the turn ends."
    Standing.AfterAnswer -> "Waits in \"$name\": the user is asked something there. It goes to the agent after the answer."
    is Standing.Held -> if (standing.stopped) "Held: the user stopped \"$name\". The message waits there until the user goes on." else "Held: \"$name\" waits for the user. The message goes when the user goes on there."
  }
}

/** The reply to `replaces` with an id that waits no more. */
fun notChanged(title: String): String =
  "Not changed: no message of yours with this id waits in \"${oneLine(title)}\". It went to the agent, or it was removed. Send a new message if it is still needed."

/** The sender's notice for a message that waited in a thread and was dropped there unread: the thread deleted, or the message removed. */
fun goneNotice(title: String): String = "Not delivered: the message was dropped before \"${oneLine(title)}\" read it."

const val REFUSED_SENDER_SETTLED: String = "Refused: this thread is settled."
const val NOT_ANSWERED: String = "Not sent: nobody answered."

/** The reply for a thread whose project the user took out of j3 after the list was given. */
const val GONE_FROM_J3: String = "That thread is no longer open in j3."
const val DENIED: String = "Not sent: the user said no."

/** The reply to a call that came over a socket of the thread's that was opened anew since. */
const val TOOLS_CLOSED: String = "This thread's tools are closed."

/** The value of the secret's variable, however a program wrote it out: `NAME=v`, `NAME: v`, JSON `"NAME":"v"`, and the protocol's `"name":"NAME","value":"v"`. */
private val SECRET_SAID = Regex("(${TALK_SECRET_ENV}\"?\\s*[=:,]\\s*(?:\"value\"\\s*:\\s*)?\"?)[^\\s\",}]+")

/** [text] with each of [secrets] (16 characters or more) and any value of [TALK_SECRET_ENV] written as [mark]: for anything shown or logged of a start. */
fun withoutSecrets(text: String, secrets: Collection<String>, mark: String = "[secret]"): String {
  var shown = SECRET_SAID.replace(text) { "${it.groupValues[1]}$mark" }
  for (secret in secrets) if (secret.length >= 16) shown = shown.replace(secret, mark)
  return shown
}

private fun oneLine(title: String): String = j3.git.lineOf(title.take(480), 120).replace('"', '\'')

/** How long a hop is kept: the counts of a turn and of an hour need no older one. Rows and pauses are counted apart. */
private const val HOPS_KEPT_MS = 24 * 3_600_000L

/** The hour of `10 an hour` of starts. */
private const val HOUR_MS = 3_600_000L

/**
 * The messaging tools of every thread: the [ToolServer] in [home], the rules of [levels] per project, and the
 * record of what went from which thread to which ([Hop]s, in memory: an app restart starts the counts anew).
 * [agentName] names a thread's agent as it is shown. Not for the UI thread except [answerAsk] and [continueTalk].
 */
class TalkService(
  private val store: ThreadStore,
  private val home: Path,
  private val agentName: (agentId: String) -> String,
  private val deliverer: Deliverer,
  private val levels: (project: String) -> Level = { TalkStore().level(it) },
  /** How long the sender's card waits for the user under `Ask each time`. */
  private val askLimitMs: Long = 10 * 60_000L,
  /** How long `send_message` waits for the receiver's agent to say whether it takes the message into its turn. */
  private val settleMs: Long = 3_000L,
  private val clock: () -> Long = System::currentTimeMillis,
  /** The folders taken out of j3 ([j3.projects.RemovedProjects]): their threads are as threads of a project turned off. */
  private val removed: () -> Set<String> = { emptySet() },
  /** The same, read from the file now: for a read and a message, so that a removal of a moment ago counts. */
  private val removedNow: () -> Set<String> = removed,
  /** The level of `Threads may start threads` per project. */
  private val startLevels: (project: String) -> Level = { TalkStore().startLevel(it) },
  /**
   * The lock that a write of a project's start level holds ([TalkStore.changeLock]). The last look before a making
   * holds it, so no Off is written between that look and the making. Taken only under [lock], never the other way.
   */
  private val startLevelLock: (project: String) -> Any = { TalkStore().changeLock },
  /** How often a project's start level was turned Off ([TalkStore.startOffs]): read under [startLevelLock]. */
  private val startLevelOffs: (project: String) -> Long = { TalkStore().startOffs(it) },
  /** Whether threads may start threads at all: false hides all three starting tools. */
  private val starting: Boolean = false,
  /** Makes a thread that a thread starts under Allowed. */
  private val starter: Starter = Starter { _, _, _, _ -> Started.Not(REFUSED_START_OFF) },
  /** Whether a folder is no project ([j3.threads.Scratch.isScratch]). Reads the disk. */
  private val isScratch: (String) -> Boolean = j3.threads.Scratch::isScratch,
  /** Stops the running turn of a thread that a thread started ([stop]). */
  private val stopper: Stopper = Stopper { false },
  /** The session check of stop_thread, without creating a session or requesting a stop. */
  private val canStop: (String) -> Boolean = { false },
  private val browserEnabled: () -> Boolean = { false },
  /** The live prompt of the calling session, shared by the browser and started-thread status checks. */
  private val browserTurn: (String) -> Long? = { null },
  /** The returned predicate must never take a session lock. */
  private val decisionLease: (String, Long) -> (() -> Boolean) = { _, _ -> { true } },
  private val browserCall: suspend (String, String, String?, WebCommand?, () -> Boolean, BrowserGate) -> WebReply =
    { _, _, _, _, _, _ -> WebReply(BROWSER_REFUSED, error = true) },
  /** Asks the user if the agent of a thread can act on an origin. The second value is the origin, the third is true for a private address. */
  private val browserConfirm: suspend (String, String, Boolean) -> Boolean = { _, _, _ -> false },
  /** How long one browser call can take, an ask included. A call that is not done then is refused. */
  private val browserLimitMs: Long = 30_000L,
  private val artifactsEnabled: Boolean = false,
  private val codeRoot: (J3Thread, String) -> String? = ::attachedCodeRoot,
  private val artifactHosts: () -> List<String> = { j3.artifacts.DEFAULT_PAGE_HOSTS },
  private val notesEnabled: Boolean = false,
  private val notesBusy: (Path) -> Boolean = { false },
  private val notesChanged: (Path) -> Unit = {},
  private val approveNotes: suspend (String, Long, String, String, Boolean) -> Boolean = { _, _, _, _, _ -> false },
  /** Tells the browser tabs of a thread that the user changed its agent. */
  private val browserAgentChanged: (thread: String) -> Unit = {},
  /** Tells the browser tabs of a thread that its turn ended, clearing any agent-set page size (#130). */
  private val browserTurnEnded: (thread: String, turnStartedAt: Long?) -> Unit = { _, _ -> },
  /** Which program an agent is now, by its id: what the user approves is approved for it. */
  private val agentIdentity: (agentId: String) -> j3.threads.AgentIdentity = { j3.threads.AgentIdentity(it) },
  /** GitHub repository (`owner/repo`) for `wait_for`, null when the project has none on GitHub. */
  private val waitRepo: (J3Thread) -> String? = { null },
  /** Probe seam for `wait_for` / `WaitPoller` (fake `gh` in tests). */
  private val waitProbe: (repo: String, kind: WaitKind, targetId: String, boundTo: String?) -> WaitProbe =
    { repo, kind, targetId, boundTo -> ghWaitProbe(repo, kind, targetId, boundTo) },
  /** Process seam for GitHub issue tools (`issue_list`, `issue_read`, `issue_change`). */
  private val issueRunner: (args: List<String>, stdin: String?) -> Pair<GhCommandOutput?, GhFailure> =
    { args, stdin -> runGhWithStdin(args, stdin) },
  /** Optional board metadata provider for `issue_read` and live `issue_change` version checks. */
  private val issueBoardMeta: (J3Thread, Int?) -> IssueBoardMeta = { _, _ -> IssueBoardMeta() },
  /** Saved GitHub board choice per project path (`Settings › Git`, #92). */
  private val projectBoardChoice: (projectPath: String) -> ProjectBoardChoice? = { null },
  /** Stores the board of a project, or that it has none. */
  private val saveProjectBoard: (projectPath: String, ProjectBoardChoice?) -> Unit = { _, _ -> },
  /** Whether this service offers the tools for issues; a test says it by itself. */
  private val issuesEnabled: Boolean = FLUENT_ISSUES_ENABLED && artifactsEnabled,
  /** Called after a wait finishes and schedules a durable message so the session drains it through `mayGive()`. */
  private val onDurableWaiting: (threadId: String) -> Unit = {},
  /** The second opinions that agents ask for; null while the tools for them are off. */
  private val secondOpinions: () -> j3.review.SecondOpinions? = { null },
  /** Whether j3 keeps the computer awake while agents work. */
  private val awake: () -> Boolean = { false },
  /** Whether j3 says in front of a message when to use its tools. */
  private val remind: () -> Boolean = { true },
) : TalkHost, TalkLink, AutoCloseable {
  private val waitPoller = WaitPoller(
    store = store,
    probe = { repo, kind, targetId, boundTo -> waitProbe(repo, kind, targetId, boundTo) },
    clock = clock,
    onDurableWaiting = onDurableWaiting,
  )

  /** j3 has started, and the sessions can be asked for: the waits of the threads go on. */
  internal fun resumeWaits() = waitPoller.resume()

  private val server = ToolServer(home, this)

  /** The presses of the user on the cards of changes on GitHub, and what follows of them. */
  internal val issueDesk = IssueDesk(
    store, { waitRepo(it) }, { args, stdin -> issueRunner(args, stdin) }, projectBoardChoice, saveProjectBoard, { server.maskActiveSecrets(setOf(it)) }, clock, onDurableWaiting,
  )

  private val lock = Any()
  private val hops = ArrayList<Hop>()

  /** The start cards whose Start was pressed, while the rules are asked again and the thread is made. */
  private val pressed: MutableSet<String> = ConcurrentHashMap.newKeySet()

  /** The cards that wait for the user, by key: completed with true for `Send once` and `Start`, false for `Deny` and `Don't start`. */
  private val asks = ConcurrentHashMap<String, Pair<String, CompletableFuture<Boolean>>>()

  private val workClaims = WorkClaims()
  private val permissionRevision = HashMap<String, Long>()
  private val addNoteRequests = ConcurrentHashMap<String, MutableMap<String, AddNoteRecord>>()

  /** Settings calls this after a successful write. Never create a bridge for an existing session. */
  internal fun toolsChanged(project: String) {
    val sharingOff = levelOf(project) == Level.OFF
    val sessions = synchronized(lock) {
      if (sharingOff) workClaims.clearProject(project)
      permissionRevision[project] = (permissionRevision[project] ?: 0L) + 1
      current.toMap()
    }
    for ((id, generation) in sessions) {
      if (generation >= 0 && store.get(id)?.projectPath == project) server.toolsChanged(id, generation)
    }
  }

  /** The hops as they are now, oldest first. For tests. */
  internal fun hops(): List<Hop> = synchronized(lock) { hops.toList() }

  /**
   * The pairs of threads that are paused, until the user's word in either: kept apart from [hops], so that no
   * eviction of old hops lifts a pause.
   */
  private val paused = HashSet<Set<String>>()

  /** Per pair of threads, the messages in a row between them since the user's word in either: no eviction reaches it. */
  private val chains = HashMap<Set<String>, Int>()

  /** Per thread, how often the user stopped it: writes hold [lock]. A decision can check this under the store lock. */
  private val stops = ConcurrentHashMap<String, Long>()

  /** Per thread, the start of the turn its counts are of and the messages sent in it: no pruning of hops reaches it. */
  private val turnCounts = HashMap<String, Pair<Long, Int>>()

  /** Writes the marks of first messages that were not taken, off the thread that told of them, in their order. */
  private val marks = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "j3 talk marks").apply { isDaemon = true } }

  /** Per thread, the times of the starts it made in the last hour. Guarded by [lock]. */
  private val startTimes = HashMap<String, ArrayList<Long>>()

  /** Per thread, the start of the turn its starts are counted in, and how many it made in it. Guarded by [lock]. */
  private val startTurns = HashMap<String, Pair<Long, Int>>()

  /**
   * Per thread, the generation of the socket that j3's tools of its session use now; -1 while a socket is being
   * opened anew. Writes hold [lock]. A decision can check this under the store lock.
   */
  private val current = ConcurrentHashMap<String, Long>()

  /** The generation of thread [id]'s socket now; null for none. */
  internal fun generationOf(id: String): Long? = synchronized(lock) { current[id]?.takeIf { it >= 0 } }

  /** Threads that were told their project is off, until it is on again: told once, refused at every call. */
  private val toldOff: MutableSet<String> = ConcurrentHashMap.newKeySet()

  private fun record(hop: Hop) {
    hops += hop
    if (hop.byUser) {
      paused.removeAll { hop.to in it }
      chains.keys.removeAll { hop.to in it }
    }
    else {
      val pair = setOf(hop.from, hop.to)
      val chain = (chains[pair] ?: 0) + 1
      chains[pair] = chain
      // Latched at the sixth: the seventh is paused whatever the hops still hold.
      if (chain >= CHAIN_LIMIT) paused += pair
    }
    // The hops count a turn and an hour: a day of them is kept, whatever else happens. A sender sends 20 an hour at most.
    val dayAgo = hop.at - HOPS_KEPT_MS
    if (hops.isNotEmpty() && hops[0].at < dayAgo) hops.removeAll { it.at < dayAgo }
  }

  private fun factsOf(thread: J3Thread): ThreadFacts =
    ThreadFacts(thread.id, thread.title, agentName(thread.agentId), thread.projectPath, thread.state, thread.branch, thread.archivedAt != null, agentIdentity(thread.agentId), thread.isReview)

  override fun facts(id: String): ThreadFacts? = store.get(id)?.let(::factsOf)

  override fun all(): List<ThreadFacts> = j3.projects.visibleThreads(store.list(), removed()).map(::factsOf)

  /** The rules of [project] now: a folder taken out of j3 is as a project turned off. */
  private fun levelOf(project: String): Level = if (j3.projects.hiddenByRemoval(project, removed())) Level.OFF else levels(project)

  override fun read(of: ThreadFacts, last: Int): String =
    if (j3.projects.hiddenByRemoval(of.project, removedNow())) GONE_FROM_J3 else readThread(store.transcript(of.id), last, mask = j3.sessions.handoffMask(secretsOf(of.id)))

  /** Whether [project] lets its threads start threads now: never while [starting] is false. */
  private fun startsOn(project: String): Boolean =
    starting && !j3.projects.hiddenByRemoval(project, removed()) && startLevels(project) != Level.OFF

  override fun tools(self: ThreadFacts): Set<String> = buildSet {
    val thread = store.get(self.id)
    if (levelOf(self.project) != Level.OFF) {
      addAll(MESSAGING_TOOLS)
      if (thread?.startedBy == null) remove(TOOL_REPORT)
    }
    if (startsOn(self.project)) addAll(listOf(TOOL_START, TOOL_STOP, TOOL_LIST_STARTED))
    if (artifactsOn(self)) {
      addAll(fileToolNames)
      if (!FLUENT_CARDS_ENABLED) remove(TOOL_ASK_QUESTIONS)
      else remove(TOOL_ASK_DECISION)
    }
    if (waitsOn(self)) addAll(waitToolNames)
    if (issuesOn(self)) {
      add(TOOL_ISSUE_LIST)
      add(TOOL_ISSUE_READ)
      if (store.get(self.id)?.isReview != true) add(TOOL_ISSUE_CHANGE)
    }
    if (opinionsOn(self)) {
      if (thread?.isReview != true) add(TOOL_ASK_REVIEWER)
      else if (thread.asked?.ended == false) add(TOOL_REPORT_FINDINGS)
    }
    if (notesOn(self) && store.peekTranscriptOrNull(self.id)?.none { it is TranscriptItem.Cut } == true) {
      addAll(notesToolNames)
      if (thread?.mayEditNotes() == false) {
        remove(TOOL_ADD_NOTE)
        remove(TOOL_UPDATE_NOTES)
      }
    }
    if (browserOn(self)) {
      val readOnly = thread?.isReview == true || thread?.permissionMode == j3.permissions.PermissionMode.PLAN
      addAll(if (readOnly) browserReadToolNames else browserToolNames)
    }
    if (thread?.isReview == true) retainAll(REVIEW_ALLOWED_TOOLS)
  }

  override fun refusedInReview(id: String, tool: String): String? = reviewRefusal(store.get(id)?.isReview == true, tool)

  // A level turned off after its sessions got their tools: its tools are refused from then on. Messaging's Off is
  // said once in the thread; starting's is told to the agent alone. A name that is no tool of j3's gets messaging's
  // answer, as before starting was there.
  override fun refusal(self: ThreadFacts, tool: String): String? = when (tool) {
    TOOL_START, TOOL_STOP, TOOL_LIST_STARTED -> if (startsOn(self.project)) null else REFUSED_START_OFF
    in fileToolNames -> if (artifactsOn(self)) null else fileUnavailable(tool)
    in notesToolNames -> if (notesOn(self)) null else NOTES_UNAVAILABLE
    in browserToolNames -> if (browserOn(self)) null else BROWSER_REFUSED
    else -> messagingRefusal(self)
  }

  private fun messagingRefusal(self: ThreadFacts): String? {
    if (levelOf(self.project) != Level.OFF) {
      toldOff -= self.id
      return null
    }
    if (toldOff.add(self.id)) notice(self.id, REFUSED_OFF)
    return REFUSED_OFF
  }

  private fun artifactsOn(self: ThreadFacts): Boolean =
    artifactsEnabled && !self.archived && !j3.projects.hiddenByRemoval(self.project, removed())

  /** `owner/name` of the project of [thread] on github.com; null for none. Reads the project's git config. */
  internal fun repoFor(thread: J3Thread): String? = waitRepo(thread)

  /** As j3's other tools for its own thread, and not in a review: it starts turns. */
  private fun waitsOn(self: ThreadFacts): Boolean = FLUENT_CARDS_ENABLED && artifactsOn(self) && store.get(self.id)?.isReview != true

  /** Not in an archived thread, and not in a project that was taken out of j3. In a review they only read. */
  private fun issuesOn(self: ThreadFacts): Boolean = issuesEnabled && !self.archived && !j3.projects.hiddenByRemoval(self.project, removed())

  private fun fileUnavailable(name: String): String = when (name) {
    in artifactToolNames -> ARTIFACT_UNAVAILABLE
    in decisionTools -> "Decisions are unavailable for this thread."
    in feedbackTools -> "Pull request feedback is unavailable for this thread."
    else -> "The editor tools are unavailable for this thread."
  }

  override fun artifacts(self: ThreadFacts, name: String, args: JsonObject, generation: Long): JsonObject {
    fun denied() = toolResult(fileUnavailable(name), true)
    if (!artifactsOn(self)) return denied()
    val prompt = browserTurn(self.id) ?: return denied()
    val thread = store.get(self.id) ?: return denied()
    val stopped = synchronized(lock) { stops[self.id] }
    val hosts = artifactHosts()
    val revision = if (name in artifactToolNames) null else store.transcriptRevision(self.id)
    fun valid(checkRevision: Boolean = true): Boolean {
      if (!server.isCurrent(self.id, generation) || browserTurn(self.id) != prompt || Thread.currentThread().isInterrupted) return false
      val now = store.get(self.id) ?: return false
      if (now.projectPath != self.project || now.workDir != thread.workDir || now.archivedAt != null ||
          !now.hasRunningTurn() || now.turnStartedAt != thread.turnStartedAt) return false
      if (!artifactsOn(self) || j3.projects.hiddenByRemoval(self.project, removedNow()) || hosts != artifactHosts()) return false
      if (checkRevision && revision != null && store.transcriptRevision(self.id) != revision) return false
      return synchronized(lock) { live(self.id, generation) && stops[self.id] == stopped }
    }
    if (!valid(checkRevision = name != TOOL_ASK_DECISION)) return denied()
    val mask = server.maskActiveSecrets(setOf(self.id))
    if (name in decisionTools) {
      val items = store.peekTranscriptOrNull(self.id) ?: return denied()
      if (name == TOOL_LIST_DECISIONS) {
        val page = listAllDecisionsJson(args, items, thread.questionsEndedAt, mask)
                   ?: return toolResult("Supply one visible decision id or a valid before cursor, or omit both.", true)
        return if (valid()) toolResult(page.toString(), false) else denied()
      }
      if (name == TOOL_ASK_QUESTIONS) {
        if (!FLUENT_CARDS_ENABLED) return denied()
        return askQuestionsCall(store, self.id, args, mask, clock()) { valid(checkRevision = false) }
      }
      val request = decisionRequest(args, items, clock(), mask)
                    ?: return toolResult("Supply a short question. Omit options or give two to four distinct, single-line choices. Choices cannot read as approvals, such as Allow or Deny.", true)
      val active = decisionLease(self.id, prompt)
      if (!valid(checkRevision = false) || revision == null || browserTurn(self.id) != prompt) return denied()
      // The store holds its own lock here. Do not acquire a session or service lock from the predicate.
      val entry = store.askDecision(self.id, request, revision) { now ->
        now.projectPath == self.project && now.workDir == thread.workDir && now.turnStartedAt == thread.turnStartedAt &&
        now.hasRunningTurn() && !Thread.currentThread().isInterrupted && server.isCurrent(self.id, generation) &&
        current[self.id] == generation && stops[self.id] == stopped && active()
      } ?: return toolResult("Could not save this decision. Check list_decisions. Up to three choices can stay open.", true)
      return if (valid(checkRevision = false)) toolResult(decisionReceipt(entry, mask).toString(), false) else denied()
    }
    if (name in feedbackTools) {
      if (self.project.isBlank() || isScratch(self.project)) return denied()
      val items = store.peekTranscriptOrNull(self.id) ?: return denied()
      val result = feedbackCall(thread, items, name, args, mask) { store.get(self.id) }
      return if (valid()) result else denied()
    }
    if (name in codeToolNames) {
      if (self.project.isBlank() || isScratch(self.project)) return denied()
      val root = j3.checkpoints.jdkFileSystem().getPath(thread.workDir)
      if (!root.isAbsolute) return denied()
      val identity = j3.code.rootIdentity(root) ?: return denied()
      val result = if (name == TOOL_FILE_DIAGNOSTICS) {
        val path = (args["path"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return denied()
        if (!validCodePath(path) || mask(path) != path) return denied()
        val repository = codeRoot(thread, path) ?: return denied()
        fileDiagnostics(thread.workDir, args, mask, repository) { codeRoot(thread, path) == it }
      }
      else navigationLookup(thread, name, args, mask)
      return if (j3.code.sameRoot(root, identity) && valid()) result else denied()
    }
    if (name in editorToolNames) return editorCall(store, thread, name, args, mask) { valid() }
    if (name == TOOL_SHOW_FILE) {
      return showFileCall(store, thread, args, mask, browserOn = { browserEnabled() && j3.ui.web.htmlBrowserEnabled() }) { valid() }
    }
    return artifactCall(store, thread, name, args, hosts, mask) { valid() }
  }

  override fun issues(self: ThreadFacts, name: String, args: JsonObject, generation: Long): JsonObject {
    fun denied(msg: String = "Issues are unavailable for this thread.") = toolResult(msg, true)
    if (!issuesOn(self) || name !in issueToolNames) return denied()
    val prompt = browserTurn(self.id) ?: return denied()
    val thread = store.get(self.id) ?: return denied()
    val stopped = synchronized(lock) { stops[self.id] }
    fun valid(): Boolean {
      if (!server.isCurrent(self.id, generation) || browserTurn(self.id) != prompt || Thread.currentThread().isInterrupted) return false
      val now = store.get(self.id) ?: return false
      if (now.projectPath != self.project || now.archivedAt != null || !now.hasRunningTurn() ||
          now.turnStartedAt != thread.turnStartedAt) return false
      return synchronized(lock) { live(self.id, generation) && stops[self.id] == stopped }
    }
    if (!valid()) return denied()
    val repo = waitRepo(thread)
    val readRunner: (List<String>) -> Pair<GhCommandOutput?, GhFailure> = { ghArgs -> issueRunner(ghArgs, null) }
    fun configuredBoard(t: J3Thread): ProjectBoardChoice? =
      projectBoardChoice(t.projectPath)?.takeIf { !it.none && !it.boardId.isNullOrBlank() }
    fun boardMetaFor(t: J3Thread, num: Int?): Pair<IssueBoardMeta?, GhFailure> {
      val choice = configuredBoard(t)
      return if (choice != null && !repo.isNullOrBlank() && num != null) {
        fetchIssueBoardMeta(repo, num, choice, issueRunner)
      }
      else {
        issueBoardMeta(t, num) to GhFailure.NONE
      }
    }
    /** The project has no board to use: it is asked for once, and the agent is told what came of that. Null when there is one. */
    fun boardFirst(id: String): JsonObject? {
      val now = store.get(id) ?: return denied()
      val choice = projectBoardChoice(now.projectPath)
      if (choice?.none == true) {
        store.append(id, TranscriptItem.Notice("no-board-${now.turnStartedAt}", issueWord("board.notMoved", projectName(now.projectPath)), isError = false, noBoard = true))
        return denied("The user says that this project has no board on GitHub. Do not ask again.")
      }
      if (choice != null) return null
      if (now.boardLater) return denied("The user picked no board for this project for now. Do not ask again in this thread.")
      if (now.boardAsk == null) {
        issueDesk.askForBoard(id, j3.threads.visibleItems(store.peekTranscriptOrNull(id).orEmpty()).lastOrNull { j3.ui.chat.startsTurn(it) }?.key)
        if (!valid()) {
          store.note(id) { it.copy(boardAsk = null) }
          return denied()
        }
      }
      return toolResult(buildJsonObject {
        put("status", "asked")
        put("message", "The user is asked which board belongs to this project. Go on with something else, or end your turn: j3 tells you the answer.")
      }.toString(), false)
    }
    return when (name) {
      TOOL_ISSUE_LIST -> {
        val mask = server.maskActiveSecrets(setOf(self.id))
        val choice = configuredBoard(thread)
        if (choice == null && "column" in args) boardFirst(self.id)?.let { return it }
        issueListCall(
          repo = repo,
          args = args,
          mask = mask,
          runner = readRunner,
          columnFor = if (choice == null) { n -> issueBoardMeta(thread, n).column } else null,
          columnsFor = if (choice != null && !repo.isNullOrBlank()) {
            { nums -> fetchIssuesBoardColumns(repo, nums, choice, issueRunner) }
          }
          else null,
          valid = ::valid,
        )
      }
      TOOL_ISSUE_READ -> {
        val mask = server.maskActiveSecrets(setOf(self.id))
        val (userRes, uFail) = readRunner(listOf("api", "--hostname", "github.com", "user"))
        val currentLogin = if (userRes != null && uFail == GhFailure.NONE) {
          runCatching {
            kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
              .parseToJsonElement(userRes.stdout)
              .let { (it as? JsonObject)?.get("login") as? JsonPrimitive }
              ?.content
          }.getOrNull()
        }
        else null
        issueReadCall(
          repo = repo,
          currentLogin = currentLogin,
          args = args,
          mask = mask,
          runner = readRunner,
          boardInfo = { n -> boardMetaFor(thread, n).first ?: IssueBoardMeta() },
          valid = ::valid,
        )
      }
      TOOL_ISSUE_CHANGE -> synchronized(issueThreadLock(self.id)) {
        if (!valid()) return@synchronized denied()
        val initial = store.get(self.id) ?: return@synchronized denied()
        if (initial.isReview) return@synchronized denied("Review threads cannot change GitHub issues.")
        if (repo.isNullOrBlank()) return@synchronized denied("This project has no GitHub repository.")
        val act = IssueAct.parse((args["act"] as? JsonPrimitive)?.takeIf { it.isString }?.content)
        val num = (args["number"] as? JsonPrimitive)?.content?.toIntOrNull()
        val boardChoice = projectBoardChoice(initial.projectPath)
        val boardConfigured = boardChoice != null && !boardChoice.none && !boardChoice.boardId.isNullOrBlank()
        if (act == IssueAct.MOVE && !boardConfigured && issueBoardMeta(initial, num).boardId == null) {
          if (initial.permissionMode == PermissionMode.PLAN) return@synchronized denied("Plan threads cannot change GitHub issues.")
          boardFirst(self.id)?.let { return@synchronized it }
        }
        val (meta, boardFail) = boardMetaFor(initial, num)
        if (act == IssueAct.MOVE && (meta == null || boardFail != GhFailure.NONE)) {
          return@synchronized denied("Not moved. ${ghErrorSentence(if (boardFail == GhFailure.NONE) GhFailure.OTHER else boardFail)}")
        }
        // When the board cannot be read, non-move acts continue with empty board metadata.
        val effectiveMeta = meta ?: IssueBoardMeta()
        // Fetch live GitHub context while holding the thread lock, then recheck thread/mode/generation (C1).
        val (liveCtx, ctxFail) = fetchLiveIssueRepoContext(repo, num, effectiveMeta, readRunner)
        if (liveCtx == null || ctxFail != GhFailure.NONE) {
          return@synchronized denied(ghErrorSentence(ctxFail))
        }
        if (!valid()) return@synchronized denied()
        // Another account or repository, or one that became public, ends the permission for good.
        store.get(self.id)?.issueAutoGrant?.let { if (!it.covers(liveCtx.repoId, liveCtx.accountHash, liveCtx.isPublic, null)) store.setIssueAutoGrant(self.id, null) }
        val current = store.get(self.id) ?: return@synchronized denied()
        val mask = server.maskActiveSecrets(setOf(self.id))
        val decision = evaluateIssueChange(
          mode = current.permissionMode,
          isReview = current.isReview,
          args = args,
          context = liveCtx,
          existingRecords = current.issueChanges,
          grant = current.issueAutoGrant,
          mask = mask,
          now = clock(),
          allowMove = boardConfigured || !effectiveMeta.boardId.isNullOrBlank(),
          pastRequests = current.issueRequests,
        )
        /** With what a card says of it. */
        fun forCard(record: IssueChangeRecord) = record.copy(
          sourceKey = j3.threads.visibleItems(store.peekTranscriptOrNull(self.id).orEmpty()).lastOrNull { j3.ui.chat.startsTurn(it) }?.key, agentId = initial.agentId, agentName = agentName(initial.agentId),
          // The user compares with it. A secret that stands on GitHub is not written to this disk.
          issueTitle = liveCtx.issueTitle?.let { maskIssueText(it, mask) },
          oldBody = if (record.act == IssueAct.EDIT && record.bodyShown != null) maskSecrets(maskBearer(withoutSecrets(mask(liveCtx.issueBody.orEmpty()), emptyList()))) else null,
          fromColumn = effectiveMeta.column, projectBoardId = boardChoice?.boardId, boardTitle = boardChoice?.title, boardOwner = boardChoice?.owner,
        )
        when (decision) {
          is IssueChangeDecision.Refused -> toolResult(decision.message, true)
          is IssueChangeDecision.Replay -> toolResult(
            buildJsonObject {
              put("status", decision.record.status.name.lowercase())
              put("record_id", decision.record.id)
              decision.record.url?.let { put("url", it) }
              decision.record.resultLine?.let { put("message", it) }
            }.toString(),
            decision.record.status == IssueChangeStatus.FAILED_NOT_SENT,
          )
          is IssueChangeDecision.NeedsCard -> {
            if (current.issueChanges.count { it.status == IssueChangeStatus.PENDING_CARD } >= ISSUE_CARDS_MAX) {
              return@synchronized denied("$ISSUE_CARDS_MAX changes wait for the user already. Wait until they are answered.")
            }
            store.setIssueChanges(self.id) { it + forCard(decision.record).copy(asked = true, duplicateWarning = decision.duplicateWarning) }
            toolResult(
              buildJsonObject {
                put("status", "pending_card")
                put("record_id", decision.record.id)
                put("duplicate_warning", decision.duplicateWarning)
                put("message", "Waiting for the user to confirm this GitHub change.")
              }.toString(),
              false,
            )
          }
          is IssueChangeDecision.SendNow -> {
            val hasGrant = current.issueAutoGrant?.covers(
              liveCtx.repoId, liveCtx.accountHash, liveCtx.isPublic, decision.record.boardId,
            ) == true
            val reval = revalidateBeforeSend(
              record = decision.record,
              liveMode = current.permissionMode,
              liveContext = liveCtx,
              userPressedCard = false,
              hasValidGrant = hasGrant,
            )
            if (reval != null) {
              if (current.issueAutoGrant != null && !hasGrant) store.setIssueAutoGrant(self.id, null)
              return@synchronized toolResult(reval, true)
            }
            fun persistRecord(updated: IssueChangeRecord) {
              store.setIssueChanges(self.id) { list ->
                val idx = list.indexOfFirst { it.id == updated.id }
                if (idx >= 0) list.toMutableList().apply { this[idx] = updated } else list + updated
              }
            }
            // It gets a card when the permission ends before it goes.
            val automatic = forCard(decision.record)
            fun claim(sending: IssueChangeRecord): IssueClaim = store.claimIssue(self.id, sending.copy(sentAt = System.currentTimeMillis())) {
              if (!valid()) IssueClaim.Refused(issueWord("end.turnOver")) else mayGoNow(it, sending, pressed = false)
            }
            persistRecord(automatic)
            val ended = if (decision.record.act == IssueAct.MOVE) {
              executeBoardMoveRecord(
                record = automatic.copy(sentAt = clock()),
                claim = ::claim,
                meta = effectiveMeta,
                targetColumn = decision.record.toColumn.orEmpty(),
                persist = ::persistRecord,
                mask = server.maskActiveSecrets(setOf(self.id)),
                stillAllowed = {
                  val nowT = store.get(self.id)
                  when {
                    !valid() -> "The session or turn is no longer active."
                    nowT == null -> "The thread was removed."
                    nowT.permissionMode == PermissionMode.PLAN -> "This thread is in Plan mode now."
                    nowT.permissionMode != PermissionMode.FULL_ACCESS &&
                      nowT.issueAutoGrant?.covers(liveCtx.repoId, liveCtx.accountHash, liveCtx.isPublic, decision.record.boardId) != true ->
                      "This thread no longer allows posting without asking."
                    boardConfigured && projectBoardChoice(nowT.projectPath)?.boardId != decision.record.boardId ->
                      "The project's board changed."
                    else -> null
                  }
                },
                runner = issueRunner,
              )
            }
            else {
              executeIssueChangeOnce(
                record = automatic,
                claim = ::claim,
                body = decision.record.bodyShown,
                persist = ::persistRecord,
                mask = server.maskActiveSecrets(setOf(self.id)),
                title = decision.record.title,
                labels = decision.record.labels,
                column = decision.record.toColumn,
                labelsPresent = decision.record.labelsPresent,
                now = clock(),
                runner = issueRunner,
              )
            }.let { issueDesk.say(self.id, it, toAgent = false) }
            if (ended.status == IssueChangeStatus.PENDING_CARD) return@synchronized toolResult(buildJsonObject {
              put("status", "pending_card")
              put("record_id", ended.id)
              put("message", "Waiting for the user to confirm this GitHub change.")
            }.toString(), false)
            toolResult(
              buildJsonObject {
                put("status", ended.status.name.lowercase())
                put("record_id", ended.id)
                ended.url?.let { put("url", it) }
                ended.resultLine?.let { put("message", it) }
              }.toString(),
              ended.status == IssueChangeStatus.FAILED_NOT_SENT,
            )
          }
        }
      }
      else -> denied()
    }
  }

  private fun opinionsOn(self: ThreadFacts): Boolean = secondOpinions() != null && !self.archived && !j3.projects.hiddenByRemoval(self.project, removed())

  override fun opinions(self: ThreadFacts, name: String, args: JsonObject, generation: Long): JsonObject {
    fun denied() = toolResult(OPINION_UNAVAILABLE, true)
    refusedInReview(self.id, name)?.let { return toolResult(it, true) }
    val opinions = secondOpinions()
    if (opinions == null || name !in opinionToolNames || !opinionsOn(self)) return denied()
    val prompt = browserTurn(self.id) ?: return denied()
    val thread = store.get(self.id) ?: return denied()
    val stopped = synchronized(lock) { stops[self.id] }
    // The mode does not count: the pick of a reviewer is the permission in each of them.
    fun valid(): Boolean {
      if (!server.isCurrent(self.id, generation) || browserTurn(self.id) != prompt || Thread.currentThread().isInterrupted) return false
      val now = store.get(self.id) ?: return false
      if (now.projectPath != self.project || now.archivedAt != null || !now.hasRunningTurn() || now.turnStartedAt != thread.turnStartedAt || now.isReview != thread.isReview) return false
      if (j3.projects.hiddenByRemoval(self.project, removedNow())) return false
      return synchronized(lock) { live(self.id, generation) && stops[self.id] == stopped }
    }
    if (!valid()) return denied()
    if (name == TOOL_ASK_REVIEWER) {
      val (ask, wrong) = opinionAsk(args)
      return if (ask == null) toolResult(wrong, true) else opinionReply(opinions.ask(self.id, ask, ::valid))
    }
    if (thread.asked?.ended != false) return toolResult(FINDINGS_REFUSED, true)
    val asker = thread.reviewOf?.threadId
    val secrets = secretsOf(self.id) + asker?.let(::secretsOf).orEmpty()
    val (findings, wrong) = findingsOf(args, Path.of(thread.workDir), j3.sessions.handoffMask(secrets))
    if (findings == null) return toolResult(wrong, true)
    if (!valid()) return denied()
    val taken = opinions.report(self.id, findings) ?: return toolResult(FINDINGS_REFUSED, true)
    return toolResult(if (taken == 1) "1 finding taken." else "$taken findings taken.", false)
  }

  override fun waits(self: ThreadFacts, name: String, args: JsonObject, generation: Long): JsonObject {
    fun denied() = toolResult("Waiting is unavailable for this thread or turn.", true)
    if (!waitsOn(self) || name !in waitToolNames) return denied()
    val prompt = browserTurn(self.id) ?: return denied()
    val thread = store.get(self.id) ?: return denied()
    val stopped = synchronized(lock) { stops[self.id] }
    fun valid(): Boolean {
      if (!server.isCurrent(self.id, generation) || browserTurn(self.id) != prompt || Thread.currentThread().isInterrupted) return false
      val now = store.get(self.id) ?: return false
      if (now.projectPath != self.project || now.archivedAt != null || !now.hasRunningTurn() ||
          now.turnStartedAt != thread.turnStartedAt || now.isReview) return false
      return synchronized(lock) { live(self.id, generation) && stops[self.id] == stopped }
    }
    if (!valid()) return denied()
    return if (name == TOOL_STOP_WAITING) {
      stopWaitingCall(store, self.id, args, clock())
    }
    else {
      val items = store.peekTranscriptOrNull(self.id).orEmpty()
      val sourceKey = j3.threads.visibleItems(items).lastOrNull { j3.ui.chat.startsTurn(it) }?.key
      val res = waitForCall(store, self.id, args, waitRepo(thread), waitProbe, clock(), sourceKey = sourceKey, mask = server.maskActiveSecrets(setOf(self.id)), valid = ::valid)
      waitPoller.wake()
      res
    }
  }

  private fun notesOn(self: ThreadFacts): Boolean =
    notesEnabled && !self.archived && !j3.projects.hiddenByRemoval(self.project, removed())

  override fun notes(self: ThreadFacts, name: String, args: JsonObject, generation: Long): JsonObject {
    fun denied() = toolResult(NOTES_UNAVAILABLE, true)
    if (name !in notesToolNames || !notesOn(self)) return denied()
    val thread = store.get(self.id) ?: return denied()
    val prompt = browserTurn(self.id) ?: return denied()
    val stopped = synchronized(lock) { stops[self.id] }
    val localFile = store.notesFile(self.id)
    val file = j3.checkpoints.jdkFileSystem().getPath(localFile.toString())
    fun valid(): Boolean {
      if (!server.isCurrent(self.id, generation) || browserTurn(self.id) != prompt || Thread.currentThread().isInterrupted) return false
      val now = store.get(self.id) ?: return false
      if (now.projectPath != self.project || now.archivedAt != null || !now.hasRunningTurn() ||
          now.turnStartedAt != thread.turnStartedAt || now.permissionMode != thread.permissionMode || now.isReview != thread.isReview) return false
      if (j3.projects.hiddenByRemoval(self.project, removedNow()) || !notesOn(self)) return false
      if (store.peekTranscriptOrNull(self.id)?.none { it is TranscriptItem.Cut } != true) return false
      return synchronized(lock) { live(self.id, generation) && stops[self.id] == stopped }
    }
    val mask = server.maskActiveSecrets(setOf(self.id))
    val busy = { notesBusy(localFile) }
    val approve: (String, String, Boolean) -> Boolean = { section, text, append ->
      valid() && runBlocking { withTimeoutOrNull(askLimitMs) { approveNotes(self.id, prompt, section, text, append) } == true }
    }
    val changed: (String) -> Unit = { section ->
      val title = java.text.MessageFormat.format(java.util.ResourceBundle.getBundle("messages.J3Chat").getString("notes.edit"), section)
      store.append(self.id, TranscriptItem.ToolCall("notes-edit-${UUID.randomUUID()}", title, "edit", j3.agents.ToolStatus.DONE,
                                                   paths = listOf(localFile.toString()), toolName = name))
      notesChanged(localFile)
    }
    return if (name == TOOL_ADD_NOTE) {
      // Request IDs belong to the thread (not the socket generation) so retries after a reconnect never duplicate.
      val requests = addNoteRequests.computeIfAbsent(self.id) { LinkedHashMap() }
      addNoteCall(thread, file, args, mask, requests, ::valid, busy, approve, changed)
    }
    else {
      notesCall(thread, file, name, args, mask, ::valid, busy, approve, changed)
    }
  }

  override fun work(self: ThreadFacts, name: String, args: JsonObject, generation: Long): JsonObject {
    refusedInReview(self.id, name)?.let { return toolResult(it, true) }
    fun denied() = toolResult("Work information is unavailable. Check the active turn and project sharing.", true)
    val prompt = browserTurn(self.id) ?: return denied()
    val thread = store.get(self.id) ?: return denied()
    val seen = synchronized(lock) { stops[self.id] to permissionRevision[self.project] }
    fun current() = live(self.id, generation) && stops[self.id] == seen.first && permissionRevision[self.project] == seen.second
    fun allowed(): Boolean {
      if (Thread.currentThread().isInterrupted || !server.isCurrent(self.id, generation) || browserTurn(self.id) != prompt) return false
      if (levelOf(self.project) == Level.OFF || j3.projects.hiddenByRemoval(self.project, removedNow())) return false
      return synchronized(lock) { current() }
    }
    if (self.project.isBlank() || thread.projectPath != self.project || !allowed() || isScratch(self.project)) return denied()
    val checkout = workCheckout(thread.workDir) ?: return denied()
    val mask = server.maskActiveSecrets(setOf(self.id))
    val request = workRequest(name, args, Path.of(checkout.root), mask)
      ?: return toolResult("Use relative paths or listed resources. Supply at most 16 targets. Use work_scope without arguments.", true)
    val owner = WorkOwner(self.project, checkout.root, self.id, thread.turnStartedAt, thread.workDir)
    fun active(who: WorkOwner): Boolean {
      val now = store.get(who.id) ?: return false
      return now.projectPath == who.project && now.workDir == who.workDir && now.turnStartedAt == who.turn &&
             now.archivedAt == null && now.hasRunningTurn()
    }
    if (!allowed()) return denied()
    val result = synchronized(lock) {
      if (!current() || !active(owner)) return denied()
      workClaims.apply(owner, checkout, thread.baseCommit, request, clock(), ::active)
    } ?: return toolResult("The claim limit is 16 per thread and 128 per project. Release unused claims.", true)
    if (!allowed() || !active(owner)) return denied()
    return toolResult(withoutSecrets(mask(result.toString()), emptyList()), false)
  }

  override fun recall(self: ThreadFacts, name: String, args: JsonObject, generation: Long): JsonObject {
    fun denied() = toolResult("This conversation is unavailable. Check the thread and its sharing settings.", true)
    val search = when (name) {
      TOOL_UPDATES, TOOL_TURN_DIFF, TOOL_LIST_RUNS, TOOL_RUN_RESULT -> null
      TOOL_CONTEXT -> if (args.isEmpty()) null else return toolResult("$TOOL_CONTEXT takes no arguments.", true)
      TOOL_HISTORY -> historyRequest(args, self.id) ?: return toolResult("Invalid history query, thread ID, limit or cursor.", true)
      else -> return denied()
    }
    val target = search?.id ?: self.id
    val turn = browserTurn(self.id) ?: return denied()
    val seen = synchronized(lock) { stops[self.id] to permissionRevision[self.project] }
    fun allowed(): Boolean {
      if (levelOf(self.project) == Level.OFF || j3.projects.hiddenByRemoval(self.project, removedNow())) return false
      if (store.get(target)?.projectPath != self.project) return false
      val now = store.get(self.id) ?: return false
      if (now.projectPath != self.project || now.archivedAt != null || !now.hasRunningTurn()) return false
      if (!server.isCurrent(self.id, generation) || browserTurn(self.id) != turn) return false
      return synchronized(lock) {
        live(self.id, generation) && stops[self.id] == seen.first && permissionRevision[self.project] == seen.second
      }
    }
    if (!allowed() || self.project.isBlank() || isScratch(self.project)) return denied()
    val revision = store.transcriptRevision(target)
    val items = store.peekTranscriptOrNull(target) ?: return denied()
    val mask = server.maskActiveSecrets(setOf(self.id, target))
    fun redact(text: String) = withoutSecrets(mask(text), emptyList())
    if (name == TOOL_TURN_DIFF || name == TOOL_LIST_RUNS || name == TOOL_RUN_RESULT) {
      val thread = store.get(self.id) ?: return denied()
      val result = if (name == TOOL_TURN_DIFF) turnDiff(thread, items, args, mask)
                   else runLookup(thread, items, name, args, ::redact)
      if (!allowed() || store.transcriptRevision(target) != revision || store.get(self.id)?.workDir != thread.workDir) return denied()
      return result
    }
    val result = if (name == TOOL_UPDATES) taskUpdates(items, args)
    else if (search == null) {
      val thread = store.get(self.id) ?: return denied()
      val notes = j3.threads.readNotes(store.notesFile(self.id))?.let(::redact)
      val related = store.list().filter { it.projectPath == self.project }
      threadContext(thread, notes, related, j3.threads.visibleItems(items), secretsOf(self.id))
    }
    else {
      searchHistory(target, items, search.query, search.limit, search.before, ::redact, includeReceived = target == self.id)
    }
    if (!allowed() || store.transcriptRevision(target) != revision) return denied()
    if (result == null && name == TOOL_UPDATES) return toolResult("Invalid report cursor. Retry without after.", true)
    if (result == null) return toolResult("The history cursor is no longer visible. Repeat the search without before.", true)
    return toolResult(mask(result.toString()), false)
  }

  private val pendingReports = ConcurrentHashMap.newKeySet<Pair<String, String>>()

  override fun tasks(self: ThreadFacts, name: String, args: JsonObject, generation: Long): JsonObject {
    refusedInReview(self.id, name)?.let { return toolResult(it, true) }
    if (name == TOOL_UPDATES) return recall(self, name, args, generation)
    fun denied() = toolResult("This thread cannot report to its parent now.", true)
    if (name != TOOL_REPORT) return denied()
    val payload = taskPayload(args) ?: return toolResult("Check the report fields, size, paths and sensitive values.", true)
    val child = store.get(self.id) ?: return denied()
    val parent = child.startedBy?.threadId?.let(::facts) ?: return denied()
    val prompt = browserTurn(self.id) ?: return denied()
    val seen = synchronized(lock) { stops[self.id] to permissionRevision[self.project] }
    fun valid(): Boolean {
      if (!server.isCurrent(self.id, generation) || browserTurn(self.id) != prompt) return false
      if (levelOf(self.project) == Level.OFF || j3.projects.hiddenByRemoval(self.project, removedNow())) return false
      val sender = store.get(self.id) ?: return false
      val receiver = store.get(parent.id) ?: return false
      if (parent.project != self.project || receiver.projectPath != self.project || receiver.archivedAt != null ||
          receiver.state == ThreadState.SETTLED || !sender.directChildOf(parent) || sender.archivedAt != null ||
          !sender.hasRunningTurn() || sender.turnStartedAt != child.turnStartedAt) return false
      return synchronized(lock) {
        live(self.id, generation) && stops[self.id] == seen.first && permissionRevision[self.project] == seen.second
      }
    }
    if (!valid() || self.project.isBlank() || isScratch(self.project)) return denied()
    val mask = server.maskActiveSecrets(setOf(self.id, parent.id))
    if (mask(payload.toString()) != payload.toString()) return denied()
    val request = self.id to payload.getValue("requestId").jsonPrimitive.content
    if (!pendingReports.add(request)) return toolResult("This report is pending. Retry the same requestId later.", true)
    try {
      val revision = store.transcriptRevision(parent.id)
      val items = store.peekTranscriptOrNull(parent.id) ?: return denied()
      val prior = items.asSequence().filterIsInstance<TranscriptItem.Notice>().firstOrNull {
        it.link == self.id && (it.taskReport?.get("report") as? JsonObject)?.get("requestId") == payload["requestId"]
      }
      if (prior != null) {
        if (prior !in j3.threads.visibleItems(items) || !valid() || store.transcriptRevision(parent.id) != revision) return denied()
        val record = prior.taskReport ?: return denied()
        if (record["report"] != payload) return toolResult("Use a new requestId for a changed report.", true)
        return taskReceipt(record.getValue("id").jsonPrimitive.content, duplicate = true)
      }
      val turn = j3.ui.chat.turnOf(j3.threads.visibleItems(store.peekTranscriptOrNull(self.id) ?: return denied()))
      val id = UUID.randomUUID().toString()
      val text = taskMessage(id, payload)
      var saved = false
      var failed = false
      val reply = sendMessage(self, parent, text, generation) {
        if (!valid()) return@sendMessage false
        saved = store.appendFlushed(parent.id, taskNotice(id, self, turn, clock(), payload))
        failed = !saved
        saved
      }
      if (failed) return toolResult("j3 could not save the report. Retry with the same requestId.", true)
      return if (saved) taskReceipt(id, duplicate = false, reply) else toolResult(reply, true)
    }
    finally {
      pendingReports.remove(request)
    }
  }

  private fun browserOn(self: ThreadFacts): Boolean =
    !self.archived && browserEnabled() && !j3.projects.hiddenByRemoval(self.project, removed())

  /**
   * The origins on which the user allowed agent actions, per thread and per segment of it: a permission is for one
   * agent, in the time it has the thread, and another one starts with none. Kept in memory only.
   */
  private val browserSites = ConcurrentHashMap<Pair<String, Int>, MutableSet<String>>()

  /** The segment of [thread] now: one agent's time in it. */
  private fun segmentOf(thread: String): Int = store.get(thread)?.segment ?: 0

  /** Records the user's permission for [address] in [thread]. For the browser trial only. */
  internal fun allowBrowserSite(thread: String, address: String, segment: Int = segmentOf(thread)) {
    val origin = j3.ui.web.browserOrigin(address) ?: return
    browserSites.computeIfAbsent(thread to segment) { ConcurrentHashMap.newKeySet() }.add(origin)
  }

  /**
   * Whether an agent tab of [thread] can load [address]. A private address needs the user's permission first. [segment]
   * is the one that the tab is for: a tab that the user took over from the agent before keeps what was allowed there.
   */
  internal fun browserMayLoad(thread: String, address: String, userPreview: Boolean, segment: Int = segmentOf(thread)): Boolean {
    if (userPreview || !j3.ui.web.privateAddress(address)) return true
    val origin = j3.ui.web.browserOrigin(address) ?: return false
    return browserSites[thread to segment]?.contains(origin) == true
  }

  override fun browser(self: ThreadFacts, name: String, args: JsonObject, generation: Long): JsonObject {
    fun denied() = toolResult(BROWSER_REFUSED, true)
    val turn = browserTurn(self.id) ?: return denied()
    val seen = synchronized(lock) { stops[self.id] }
    val thread = store.get(self.id) ?: return denied()
    val started = thread.turnStartedAt ?: return denied()
    val mode = thread.permissionMode
    val review = thread.isReview
    fun valid(): Boolean {
      val now = store.get(self.id) ?: return false
      if (now.archivedAt != null || now.projectPath != self.project || now.turnStartedAt != started ||
          now.state != ThreadState.WORKING && now.state != ThreadState.WAITING) return false
      if (now.permissionMode != mode || now.isReview != review || now.segment != thread.segment) return false
      if (browserTurn(self.id) != turn || !browserOn(self) || !server.isCurrent(self.id, generation)) return false
      return synchronized(lock) { live(self.id, generation) && stops[self.id] == seen }
    }
    if (!valid() || j3.projects.hiddenByRemoval(self.project, removedNow())) return denied()
    val request = browserRequest(name, args) ?: return toolResult("Invalid browser arguments.", true)
    request.error?.let { return toolResult(it, true) }
    if ((review || mode == PermissionMode.PLAN) && name !in browserReadToolNames) return toolResult(BROWSER_READ_ONLY, true)
    var refusedSite = false
    val gate = BrowserGate { address, userPreview ->
      val allowed = name !in browserReadToolNames && valid() && siteAllowed(self.id, thread.segment, address, userPreview, mode, ::valid)
      if (!allowed) refusedSite = true
      allowed
    }
    val reply = runBlocking {
      withTimeoutOrNull(browserLimitMs) {
        if (!valid()) return@withTimeoutOrNull null
        browserCall(self.id, request.operation, request.tab, request.command, ::valid, gate)
      }
    } ?: return denied()
    if (!valid()) return denied()
    if (refusedSite) return toolResult(BROWSER_SITE_DENIED, true)
    val result = browserResult(request, reply)
    return if (!j3.projects.hiddenByRemoval(self.project, removedNow()) && valid()) result else denied()
  }

  /**
   * Supervised asks before the first action on each origin in a thread. Every mode asks before the first action on a
   * private address, except one that the user typed or pressed in a tab of the thread.
   */
  private suspend fun siteAllowed(thread: String, segment: Int, address: String, userPreview: Boolean, mode: PermissionMode, valid: () -> Boolean): Boolean {
    val origin = j3.ui.web.browserOrigin(address) ?: return false
    val private = !userPreview && j3.ui.web.privateAddress(address)
    if (!private && mode != PermissionMode.SUPERVISED) return true
    if (browserSites[thread to segment]?.contains(origin) == true) return true
    // One question at a time per thread. A second call for the same origin then uses the first answer.
    return browserAsks.computeIfAbsent(thread) { Mutex() }.withLock {
      if (browserSites[thread to segment]?.contains(origin) == true) return@withLock valid()
      if (!valid()) return@withLock false
      val yes = coroutineScope {
        val ask = async { browserConfirm(thread, origin, private) }
        // A stop, a mode change or a new turn closes the question at once.
        while (!ask.isCompleted) {
          if (!valid()) {
            ask.cancel()
            return@coroutineScope false
          }
          delay(100)
        }
        ask.await()
      }
      if (!yes || !valid()) return@withLock false
      // In the segment that asked: an answer that comes after a change of agent is found by nobody.
      allowBrowserSite(thread, address, segment)
      // The turn can have ended in this moment, and another program can have the thread: it finds no late answer.
      valid().also { if (!it) browserSites[thread to segment]?.remove(origin) }
    }
  }

  /** How often another program took a thread. It goes up in one step with what was allowed: see [allowAtResume]. */
  private val programs = HashMap<String, Long>()

  /**
   * The user gives a tab at [address] to the agent of [segment]: asks as for its first action there, also when no turn runs.
   * [give] runs in the same step in which a yes is kept; when it says false, nothing is kept.
   */
  internal suspend fun allowAtResume(thread: String, address: String, segment: Int, give: () -> Boolean): AtResume {
    val origin = j3.ui.web.browserOrigin(address) ?: return AtResume.DENIED
    return browserAsks.computeIfAbsent(thread) { Mutex() }.withLock {
      val program = synchronized(programs) { programs[thread] }
      // The question that was open before this one can have been the same.
      val allowed = browserSites[thread to segment]?.contains(origin) == true
      if (!allowed && !browserConfirm(thread, origin, true)) return@withLock AtResume.DENIED
      synchronized(programs) {
        if (programs[thread] != program || segmentOf(thread) != segment || !give()) return@withLock AtResume.CHANGED
        allowBrowserSite(thread, address, segment)
      }
      AtResume.GIVEN
    }
  }

  private val browserAsks = ConcurrentHashMap<String, Mutex>()

  /** The secrets of [secretsOf], by thread. In memory only. */
  private val givenOut = ConcurrentHashMap<String, MutableSet<String>>()

  override fun secretsOf(threadId: String): Collection<String> = givenOut[threadId]?.toList().orEmpty()

  override fun keepsAwake(): Boolean = awake()

  override fun notTold(self: ThreadFacts): Set<String> {
    val thread = store.get(self.id) ?: return emptySet()
    val all = tools(self)
    return all - worthTelling(all, thread) { waitRepo(thread) }
  }

  override fun reminds(): Boolean = remind()

  override fun toolWords(threadId: String): String? {
    if (!reminds()) return null
    val self = facts(threadId) ?: return null
    val agentId = store.get(threadId)?.agentId ?: return null
    if (readsInstructions(agentId)) return null
    val allowed = (tools(self) - notTold(self)).ifEmpty { return null }
    return "$TOOLS_MARK " + toolInstructions(allowed, self.isReview, agentId, keepsAwake())
  }

  override fun toolsFor(thread: J3Thread): j3.agents.AgentTools? {
    val self = factsOf(thread)
    if (levelOf(thread.projectPath) == Level.OFF && !startsOn(thread.projectPath) &&
        !browserOn(self) && !notesOn(self) && !artifactsOn(self) && !opinionsOn(self) && !issuesOn(self)) return null
    return Lease(thread.id).open()
  }

  /**
   * The tools of one session of thread [threadId]: the socket it opened last and the secret of it. A renewal opens
   * the socket anew with a fresh secret; the release closes the socket only while it is still this lease's.
   */
  private inner class Lease(private val threadId: String) {
    // Both guarded by [leases]: an opening and a release are one step each, in the order they come.
    private var generation = -1L
    private var released = false

    /** Every secret this lease gave out: a start that failed may name any of them, and none is ever shown. */
    private val given = java.util.concurrent.CopyOnWriteArrayList<String>()

    fun open(): j3.agents.AgentTools? = synchronized(leases) {
      if (released) return@synchronized null
      try {
        // A secret of this session's own: the bridge proves the thread with it, and it goes when the session ends.
        val fresh = newSecret()
        given += fresh
        givenOut.computeIfAbsent(threadId) { ConcurrentHashMap.newKeySet() } += fresh
        // Calls over the socket that is replaced deliver nothing from this moment on, before it is closed.
        synchronized(lock) {
          workClaims.forget(threadId)
          current[threadId] = -1L
        }
        val opened = server.openGeneration(threadId, fresh)
        synchronized(lock) { current[threadId] = opened }
        generation = opened
        j3.agents.AgentTools(bridgeCommand(home, threadId), mapOf(TALK_SECRET_ENV to fresh), renew = ::open, release = ::release, secrets = { given.toList() })
      }
      catch (e: Exception) {
        synchronized(lock) { if (current[threadId] == -1L) current.remove(threadId) }
        // The reason is j3's own (a path too long, a run folder that is wrong); nothing of a thread is in it.
        LOG.warn("j3 talk: no tools for a session: ${e.javaClass.simpleName}")
        null
      }
    }

    fun release(): Unit = synchronized(leases) {
      released = true
      val was = generation
      synchronized(lock) {
        if (current[threadId] == was) {
          workClaims.forget(threadId)
          current.remove(threadId)
        }
      }
      server.close(threadId, was)
    }
  }

  /**
   * Openings and releases of the threads' sockets, one at a time: a generation is published in the order it was
   * made, and a release never misses a renewal. Never taken under [lock].
   */
  private val leases = Any()

  override fun stopped(threadId: String) = stopped(threadId, null)

  override fun stopped(threadId: String, turnStartedAt: Long?) {
    val withdrawn = synchronized(lock) {
      workClaims.forget(threadId)
      stops[threadId] = (stops[threadId] ?: 0L) + 1
      asks.entries.filter { it.value.first == threadId }.mapNotNull { (key, ask) -> ask.takeIf { asks.remove(key, it) } }
    }
    for ((_, waiting) in withdrawn) waiting.cancel(false)
    // When turnStartedAt is null the turn already ended (its own turnFinished cleans up); never pass null to browserTurnEnded.
    if (turnStartedAt != null) {
      try { browserTurnEnded(threadId, turnStartedAt) }
      catch (_: Exception) {}
    }
  }

  override fun agentChanged(threadId: String, waiting: Set<String>) {
    // What the agent before asked of the user is asked by nobody now.
    stopped(threadId)
    try { browserAgentChanged(threadId) }
    catch (e: Exception) { LOG.warn("j3 talk: the browser was not told of a change of agent: ${e.javaClass.simpleName}") }
    val changed = facts(threadId) ?: return
    for (sender in waiting) try { notice(sender, waitsForWord(titleFor(changed, sender))) } catch (_: Exception) {}
  }

  override fun programChanged(threadId: String) {
    synchronized(programs) {
      programs.merge(threadId, 1L, Long::plus)
      browserSites.keys.removeIf { it.first == threadId }
    }
    try { browserAgentChanged(threadId) }
    catch (e: Exception) { LOG.warn("j3 talk: the browser was not told of another program: ${e.javaClass.simpleName}") }
  }

  /** The title of [of] as the thread [reader] is told it: without the secrets that j3 knows in both threads. */
  override fun titleFor(of: ThreadFacts, reader: String): String =
    j3.sessions.titleWithoutSecrets(of.title, store.get(of.id)?.firstPrompt, secretsOf(of.id) + secretsOf(reader))

  override fun userSpoke(threadId: String) {
    synchronized(lock) { record(Hop(threadId, threadId, clock(), byUser = true)) }
  }

  /**
   * Where the sender's turn began, for `3 a turn`: the running turn's start, or, between turns, the end of the last
   * one, so that calls made between two turns share one turn's three.
   */
  private fun turnStart(id: String, now: Long): Long = store.get(id)?.let { it.turnStartedAt ?: it.finishedAt } ?: now

  private fun notice(threadId: String, text: String) {
    if (store.get(threadId) == null) return
    store.append(threadId, TranscriptItem.Notice("talk-${System.nanoTime()}", text, isError = false))
  }

  /** The message of thread [from] that waited for thread [to] when j3 was closed cannot go out after the start: [from] is told. */
  internal fun goneAfterStart(from: String, to: String) {
    if (facts(from) != null) notice(from, goneNotice(titleOf(to, from)))
  }

  private fun titleOf(id: String, reader: String): String = facts(id)?.let { titleFor(it, reader) } ?: id

  /** Whether a call over the socket of [generation] of thread [id] may still act: null came over no socket. Under [lock]. */
  private fun live(id: String, generation: Long?): Boolean = generation == null || current[id] == generation

  /** How often the thread [id] was stopped. */
  private fun stopsOf(id: String): Long = synchronized(lock) { stops[id] ?: 0L }

  /** What the rules say now of a message of [from] for [to], and the hop of it recorded when it goes: one step. New words for one that waits are no message more: with [replaces] nothing is counted. */
  private fun decide(from: ThreadFacts, to: ThreadFacts, asked: Boolean, stopsSeen: Long? = null, generation: Long? = null, replaces: Boolean = false): Pair<Delivery, Hop?> = synchronized(lock) {
    if (!live(from.id, generation)) return@synchronized Delivery.Refuse(TOOLS_CLOSED) to null
    // A card answered after its thread was stopped: nobody's answer, in one step with the decision.
    if (stopsSeen != null && (stops[from.id] ?: 0L) != stopsSeen) return@synchronized Delivery.Refuse(NOT_ANSWERED) to null
    val now = clock()
    val pair = setOf(from.id, to.id)
    val start = turnStart(from.id, now)
    val ownTurn = turnCounts[from.id]?.takeIf { it.first == start }?.second ?: 0
    val byHops = countsOf(hops, from.id, to.id, start, now)
    val counts = if (replaces) Counts(0, 0, if (pair in paused) CHAIN_LIMIT else 0)
      else byHops.copy(thisTurn = maxOf(byHops.thisTurn, ownTurn), chain = if (pair in paused) CHAIN_LIMIT else chains[pair] ?: 0, answers = answers(hops, from.id, to.id, start))
    val decision = mayDeliver(levelOf(from.project), from, to, counts, titleFor(to, from.id))
    // A message the user let go with `Send once` is not asked about a second time.
    val goes = decision == Delivery.Deliver || (asked && decision == Delivery.Ask)
    val hop = if (goes && !replaces) Hop(from.id, to.id, now, byUser = false, answer = counts.answers).also(::record) else null
    if (hop != null && !hop.answer) turnCounts[from.id] = start to ownTurn + 1
    (if (goes) Delivery.Deliver else decision) to hop
  }

  override fun send(from: ThreadFacts, to: ThreadFacts, text: String, generation: Long?, replaces: String?): String =
    refusedInReview(from.id, TOOL_SEND) ?: sendMessage(from, to, text, generation, replaces)

  private fun sendMessage(
    from: ThreadFacts, to: ThreadFacts, text: String, generation: Long?, replaces: String? = null, save: (() -> Boolean)? = null,
  ): String {
    if (from.archived || from.state == ThreadState.SETTLED) return REFUSED_SENDER_SETTLED.also { notice(from.id, it) }
    // Its project was taken out of j3 after the list was given.
    if (j3.projects.hiddenByRemoval(to.project, removedNow())) return GONE_FROM_J3
    val stopsSeen = stopsOf(from.id)
    val (decision, hop) = decide(from, to, asked = false, generation = generation, replaces = replaces != null)
    return when (decision) {
      Delivery.Deliver -> handOver(from, to, text, hop, generation, stopsSeen, replaces, save).reply
      is Delivery.Refuse -> decision.reason.also { if (it != TOOLS_CLOSED) notice(from.id, it) }
      Delivery.Paused -> paused(from, to)
      Delivery.Ask -> ask(from, to, text, generation, replaces, save)
    }
  }

  /** The level of starting of [project] now: Off while [starting] is false, and for a folder taken out of j3. */
  private fun startLevelOf(project: String): Level =
    if (!starting || j3.projects.hiddenByRemoval(project, removed())) Level.OFF else startLevels(project)

  /** What [id] started since [turnStart] and in the hour before [now]. Under [lock]. */
  private fun startCounts(id: String, turnStart: Long, now: Long): StartCounts {
    val times = startTimes[id]
    times?.removeAll { it <= now - HOUR_MS }
    if (times != null && times.isEmpty()) startTimes.remove(id)
    return StartCounts(startTurns[id]?.takeIf { it.first == turnStart }?.second ?: 0, times?.size ?: 0)
  }

  /** What a start call read when it came: the starter's stops, and the turns of its project's start level to Off. */
  private data class Seen(val stops: Long, val offs: Long)

  /** A start that the rules let go, its count taken: when, in which turn, how many more the turn has, and the mode its thread gets at most. */
  private data class Taken(val at: Long, val turnStart: Long, val left: Int, val mode: j3.permissions.PermissionMode)

  /**
   * What the rules say now of a start by [from], and its count taken when it goes: one step under [lock]. [asked]
   * is true after the user pressed Start on the card that read [stopsSeen]: Ask then lets it go, and a Stop since
   * the card was asked is nobody's answer.
   */
  private fun decideStart(from: ThreadFacts, scratch: Boolean, generation: Long?, asked: Boolean = false, stopsSeen: Long? = null): Pair<Delivery, Taken?> = synchronized(lock) {
    if (!live(from.id, generation)) return@synchronized Delivery.Refuse(TOOLS_CLOSED) to null
    if (stopsSeen != null && (stops[from.id] ?: 0L) != stopsSeen) return@synchronized Delivery.Refuse(START_NOT_ANSWERED) to null
    val thread = store.get(from.id) ?: return@synchronized Delivery.Refuse(TOOLS_CLOSED) to null
    // Settled after the call read its facts: the store's word now counts.
    if (thread.archivedAt != null || thread.state == ThreadState.SETTLED) return@synchronized Delivery.Refuse(REFUSED_SENDER_SETTLED) to null
    val now = clock()
    val start = turnStart(from.id, now)
    val counts = startCounts(from.id, start, now)
    val rule = mayStart(startLevelOf(from.project), from, thread.startedBy != null, counts, scratch)
    // A start the user let go with Start is not asked about a second time.
    val decision = if (asked && rule == Delivery.Ask) Delivery.Deliver else rule
    if (decision != Delivery.Deliver) return@synchronized decision to null
    startTimes.getOrPut(from.id) { ArrayList() } += now
    startTurns[from.id] = start to counts.thisTurn + 1
    val mode = startedMode(thread.permissionMode, j3.permissions.PermissionMode.entries.toSet())
    decision to Taken(now, start, START_TURN_LIMIT - counts.thisTurn - 1, mode)
  }

  /** A start that made no thread: its count is given back. */
  private fun giveBack(id: String, taken: Taken): Unit = synchronized(lock) {
    startTimes[id]?.remove(taken.at)
    startTurns[id]?.let { (start, count) -> if (start == taken.turnStart && count > 0) startTurns[id] = start to count - 1 }
  }

  /**
   * `start_thread` of [from]: under Allowed the thread is made at once ([starter]), within 3 a turn and 10 an hour.
   * A thread that an agent started asks the user, whatever the level. Not for the UI thread.
   */
  override fun start(from: ThreadFacts, ask: StartAsk, generation: Long?): String {
    refusedInReview(from.id, TOOL_START)?.let { return it }
    if (from.archived || from.state == ThreadState.SETTLED) return REFUSED_SENDER_SETTLED
    // Read before any slow step: a Stop, or an Off, after this starts nothing.
    val seen = synchronized(lock) { Seen(stops[from.id] ?: 0L, startLevelOffs(from.project)) }
    // Read off the lock: it looks at the disk.
    val scratch = isScratch(from.project)
    val (decision, taken) = decideStart(from, scratch, generation)
    return when (decision) {
      Delivery.Deliver -> make(from, ask, taken!!, generation, seen = seen)
      is Delivery.Refuse -> decision.reason
      Delivery.Ask -> askStart(from, ask, generation, seen)
      // The rules of starts never pause.
      Delivery.Paused -> START_NOT_ANSWERED
    }
  }

  /**
   * `Ask each time`: the card in the starter says what would start, and nothing starts before Start. After Start the
   * rules are asked again, as of that moment: a Stop, a project turned Off, a limit reached, a socket opened anew
   * start nothing. No answer in [askLimitMs] starts nothing. Not for the UI thread.
   */
  private fun askStart(from: ThreadFacts, ask: StartAsk, generation: Long?, seen: Seen): String {
    // Read before the slow foresight: a Stop while git is read is seen at the registration.
    val stopsSeen = seen.stops
    val starterMode = store.get(from.id)?.permissionMode ?: return TOOLS_CLOSED
    val requested = startedMode(starterMode, j3.permissions.PermissionMode.entries.toSet())
    val would = when (val seen = starter.foresee(from, ask, requested)) {
      is Foreseen.Not -> return seen.reason
      is Foreseen.Would -> seen
    }
    // Start makes what the card says, or nothing: the agent, the worktree, the base and the mode are pinned.
    val pinned = would.ask.copy(mode = would.ask.mode ?: would.mode)
    val key = "talk-start-${UUID.randomUUID()}"
    val answer = CompletableFuture<Boolean>()
    // Registered in one step with a look at the thread's stops and its count: a Stop after this sees the card.
    val left = synchronized(lock) {
      if ((stops[from.id] ?: 0L) != stopsSeen) return START_NOT_ANSWERED
      asks[key] = from.id to answer
      val now = clock()
      START_TURN_LIMIT - startCounts(from.id, turnStart(from.id, now), now).thisTurn - 1
    }
    try {
      val card = TranscriptItem.TalkStart(key, would.agent, would.place, would.mode.name, ask.title, ask.text, maxOf(left, 0),
                                          agentId = would.agentId, starterMode = starterMode.name)
      try {
        store.append(from.id, card)
      }
      catch (_: IllegalStateException) {
        return TOOLS_CLOSED
      }
      val start = try {
        answer.get(askLimitMs, TimeUnit.MILLISECONDS)
      }
      catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        null
      }
      catch (_: TimeoutException) {
        null
      }
      catch (_: java.util.concurrent.CancellationException) {
        null
      }
      val stopped = synchronized(lock) { (stops[from.id] ?: 0L) != stopsSeen }
      if (start == null || stopped) return START_NOT_ANSWERED.also { setStart(from.id, card, "gone") }
      if (!start) return START_DENIED.also { setStart(from.id, card, "denied") }
      pressed += key
      // What changed while the card waited counts. The rules are asked again, and the count is taken now.
      val now = facts(from.id) ?: return START_NOT_ANSWERED
      val scratch = isScratch(now.project)
      val (decision, taken) = decideStart(now, scratch, generation, asked = true, stopsSeen = stopsSeen)
      if (decision !is Delivery.Deliver) {
        val reason = (decision as? Delivery.Refuse)?.reason ?: START_NOT_ANSWERED
        if (reason == START_NOT_ANSWERED) setStart(from.id, card, "gone") else setStart(from.id, card, "refused", reason)
        return reason
      }
      // The thread's mode changed while the card waited: the card no longer says what would start.
      if (taken!!.mode != requested) {
        giveBack(from.id, taken)
        setStart(from.id, card, "refused", START_CHANGED)
        return START_CHANGED
      }
      return make(now, pinned, taken.copy(mode = would.mode), generation, card, seen, requested)
    }
    finally {
      asks.remove(key)
      pressed -= key
    }
  }

  /**
   * Why a start of [from] may not be made now, after its decision: a Stop or a turn to Off since the call came ([seen]), a starter
   * settled or gone, a mode of the starter that gives another mode than [requested], a level turned Off, or, for a
   * start that no card asked ([asked] false), a level that asks now.
   * Null when it may. Under [lock]. The count of the start is taken already.
   */
  private fun stillMay(from: ThreadFacts, asked: Boolean, seen: Seen?, requested: j3.permissions.PermissionMode): String? {
    if (seen != null && (stops[from.id] ?: 0L) != seen.stops) return if (asked) START_NOT_ANSWERED else START_STOPPED
    // Turned Off since the call came, also when it is on again now: what was asked of the user, or allowed, is withdrawn.
    if (seen != null && startLevelOffs(from.project) != seen.offs) return START_SETTING_CHANGED
    val thread = store.get(from.id) ?: return TOOLS_CLOSED
    if (thread.archivedAt != null || thread.state == ThreadState.SETTLED) return REFUSED_SENDER_SETTLED
    // The mode the new thread gets comes from the starter's mode now: another one than decided starts nothing.
    if (startedMode(thread.permissionMode, j3.permissions.PermissionMode.entries.toSet()) != requested) return if (asked) START_CHANGED else START_MODE_CHANGED
    val level = startLevelOf(from.project)
    if (level == Level.OFF) return REFUSED_START_OFF
    if (!asked && (level != Level.ALLOWED || thread.startedBy != null)) return START_SETTING_CHANGED
    return null
  }

  /** The card [card] of thread [threadId], answered: [state], and the [reason] of a refusal after Start. Only a card that still waits. */
  private fun setStart(threadId: String, card: TranscriptItem.TalkStart, state: String, reason: String? = null) {
    try {
      val now = store.transcript(threadId).lastOrNull { it.key == card.key } as? TranscriptItem.TalkStart ?: return
      if (now.state == "asked") store.append(threadId, now.copy(state = state, reason = reason))
    }
    catch (_: IllegalStateException) {
    }
  }

  /**
   * The user's press on the start card [key] of thread [threadId]: [start] for `Start`, else `Don't start`. A card
   * that waits no more (the agent stopped waiting, j3 restarted) is marked as gone, and nothing starts.
   */
  fun answerStart(threadId: String, key: String, start: Boolean) {
    val waiting = asks[key]
    // Only the thread the card is in answers it.
    if (waiting != null && waiting.first != threadId) return
    if (waiting != null) {
      // A second press on a card that is being answered changes nothing.
      waiting.second.complete(start)
      return
    }
    // A press while the thread of an earlier Start is made: that Start answers the card.
    if (key in pressed) return
    val card = store.transcript(threadId).lastOrNull { it.key == key } as? TranscriptItem.TalkStart ?: return
    setStart(threadId, card, "gone")
  }

  /**
   * Makes the thread of a start whose count is [taken], writes the line in the starter, and gives the reply for the
   * tool. [card] is the card the user pressed Start on: it turns `started`; with none the line is that of Allowed.
   */
  private fun make(
    from: ThreadFacts, ask: StartAsk, taken: Taken, generation: Long?, card: TranscriptItem.TalkStart? = null, seen: Seen? = null,
    requested: j3.permissions.PermissionMode = taken.mode,
  ): String {
    // Why the last look before the making said no; null when it did not.
    var refused: String? = null
    val call = object : StartCall {
      // Under [lock]: a renewal marks the old socket dead under it too, so it waits for a making under way. The rules
      // are looked at again in the same step: a Stop or a level turned down since the decision makes nothing.
      // The level's own lock is held too: a write of Off waits for the making, or the making sees it.
      override fun <T> ifLive(make: () -> T): T? = synchronized(lock) {
        if (!live(from.id, generation)) return@synchronized null
        synchronized(startLevelLock(from.project)) {
          refused = stillMay(from, asked = card != null, seen = seen, requested = requested)
          if (refused == null) make() else null
        }
      }
      override fun lastLook(starter: J3Thread?): String? {
        if (starter == null) return TOOLS_CLOSED
        if (startedMode(starter.permissionMode, j3.permissions.PermissionMode.entries.toSet()) != requested) return if (card != null) START_CHANGED else START_MODE_CHANGED
        return null
      }
      // A drop can be told on the UI thread (a message taken out of the queue): the write goes to a thread of its own.
      override fun notTaken(id: String) {
        marks.execute { firstMessageNotTaken(id) }
      }
    }
    // The starter says Not for a failure before its thread exists; an exception it could not place keeps the count.
    val result = try {
      starter.start(from, ask, taken.mode, call)
    }
    catch (e: Exception) {
      // An exception the starter could not place keeps the count: a thread may have been made. The card waits no more.
      if (card != null) setStart(from.id, card, "refused", START_NOT_MADE)
      throw e
    }
    if (result is Started.Not) {
      giveBack(from.id, taken)
      val reason = refused ?: result.reason
      if (card != null) setStart(from.id, card, if (reason == START_NOT_ANSWERED) "gone" else "refused", reason.takeIf { it != START_NOT_ANSWERED })
      return reason
    }
    val made = result as Started.Made
    val thread = store.get(made.id)
    val agent = thread?.let { agentName(it.agentId) } ?: card?.agent ?: from.agent
    val place = thread?.let { startPlace(from.project, it.wantsWorktree, it.baseBranch) } ?: card?.place ?: startPlace(from.project, false, null)
    val mode = (thread?.permissionMode ?: taken.mode).name
    val line = card?.copy(agent = agent, place = place, mode = mode, title = made.title, left = maxOf(taken.left, 0), state = "started", newThread = made.id,
                          at = taken.at, agentId = thread?.agentId ?: card.agentId)
               ?: TranscriptItem.TalkStart(
                 "talk-start-${UUID.randomUUID()}", agent, place, mode, made.title, ask.text, maxOf(taken.left, 0), state = "allowed", newThread = made.id,
                 at = taken.at, agentId = thread?.agentId,
               )
    try {
      if (store.get(from.id) != null) store.append(from.id, line)
    }
    catch (_: IllegalStateException) {
    }
    val safeMadeTitle = titleFor(store.get(made.id)?.let(::factsOf) ?: ThreadFacts(made.id, made.title, "", from.project, ThreadState.IDLE, null, archived = false), from.id)
    if (made.taken) return startedReply(safeMadeTitle, made.id)
    firstMessageNotTaken(made.id)
    return notTakenReply(safeMadeTitle, made.id)
  }

  /** Only the live caller can inspect its direct children. Recheck after resolving agents and session state. */
  override fun listStarted(self: ThreadFacts, generation: Long): JsonObject {
    fun closed() = toolResult(TOOLS_CLOSED, true)
    val turn = browserTurn(self.id) ?: return closed()
    val seen = synchronized(lock) {
      synchronized(startLevelLock(self.project)) { Seen(stops[self.id] ?: 0L, startLevelOffs(self.project)) }
    }
    fun refusal(): String? {
      if (!server.isCurrent(self.id, generation) || browserTurn(self.id) != turn) return TOOLS_CLOSED
      if (j3.projects.hiddenByRemoval(self.project, removedNow())) return REFUSED_START_OFF
      return synchronized(lock) {
        synchronized(startLevelLock(self.project)) {
          val now = store.get(self.id)
          when {
            !live(self.id, generation) || (stops[self.id] ?: 0L) != seen.stops -> TOOLS_CLOSED
            now == null || now.projectPath != self.project || now.archivedAt != null || !now.hasRunningTurn() -> TOOLS_CLOSED
            !startsOn(self.project) || startLevelOffs(self.project) != seen.offs -> REFUSED_START_OFF
            else -> null
          }
        }
      }
    }
    refusal()?.let { return toolResult(it, true) }
    if (self.project.isBlank() || isScratch(self.project)) return toolResult(REFUSED_NO_PROJECT, true)
    // Removal is project-wide. Filter on the exact project and the stored parent before looking up an agent or a session.
    val children = store.list().asSequence().filter { it.directChildOf(self) }.take(STARTED_LIST_MAX + 1).toList()
    val report = startedThreads(self, children, levelOf(self.project) != Level.OFF, ::factsOf, canStop) { child ->
      titleFor(factsOf(child), self.id)
    }
    if (children.any { store.get(it.id)?.directChildOf(self) != true }) return closed()
    refusal()?.let { return toolResult(it, true) }
    if (!server.isCurrent(self.id, generation) || browserTurn(self.id) != turn) return closed()
    return toolResult(report, false)
  }

  /**
   * `stop_thread` of [from]: it stops the turn that runs now in the thread [target], only when [from] started that
   * thread. The user allowed this, so nobody is asked. The look at the store and the call to [stopper] are one step
   * under [lock], so a turn that ended meanwhile is not running. Both threads get a line. Nothing is deleted.
   * Not for the UI thread.
   */
  override fun stop(from: ThreadFacts, target: String, generation: Long?): String {
    refusedInReview(from.id, TOOL_STOP)?.let { return it }
    val (reply, stopped) = synchronized(lock) {
      if (!live(from.id, generation)) return@synchronized TOOLS_CLOSED to null
      // The level's own lock is held for the look and the stop, as in a making: a write of Off waits, or is seen here.
      // Lock order: this lock, then the level's. The stopper takes neither again on this thread.
      synchronized(startLevelLock(from.project)) {
        if (!startsOn(from.project)) return@synchronized REFUSED_START_OFF to null
        val thread = store.get(target)
        val running = thread?.hasRunningTurn() == true
        stopRefusal(from, thread?.let(::factsOf), thread?.startedBy?.threadId, running)?.let { return@synchronized it to null }
        // Lock order: this lock, then the session's own. The session takes this lock again only on this thread.
        val caught = try {
          stopper.stop(target)
      }
      catch (e: Exception) {
        LOG.warn("j3 talk: a thread was not stopped: ${e.javaClass.simpleName}")
        false
      }
      // The session found no turn that runs: the store was a moment behind it.
      if (!caught) REFUSED_NOT_RUNNING to null else stoppedReply(titleFor(factsOf(thread!!), from.id)) to thread
      }
    }
    if (stopped == null) return reply
    val at = clock()
    val byTitle = store.get(from.id)?.title ?: from.title
    line(stopped.id, TranscriptItem.StoppedBy("talk-stopped-by-${UUID.randomUUID()}", from.id, byTitle, at))
    line(from.id, TranscriptItem.StartedStopped("talk-stopped-${UUID.randomUUID()}", stopped.id, stopped.title, at))
    return reply
  }

  /** Writes [item] in [threadId]; nothing when the thread is gone. */
  private fun line(threadId: String, item: TranscriptItem) {
    try {
      if (store.get(threadId) != null) store.append(threadId, item)
    }
    catch (_: IllegalStateException) {
    }
  }

  /**
   * The started thread [id] did not take its first message, at once or later: it stays, failed, and its first turn
   * counts as told, so that no second note comes. One path for both; the note to the starter goes from here. True
   * when this call marked it; false when it was marked or told before, or is gone.
   */
  fun firstMessageNotTaken(id: String): Boolean {
    var marked = false
    val thread = try {
      store.update(id) {
        if (it.firstTurnNoted || it.problem == FIRST_NOT_TAKEN) it
        else {
          marked = true
          it.copy(outcome = j3.threads.TurnOutcome.FAILED, problem = FIRST_NOT_TAKEN, finishedAt = it.finishedAt ?: clock(),
                  firstOutcome = it.firstOutcome ?: j3.threads.TurnOutcome.FAILED)
        }
      }
    }
    catch (_: IllegalStateException) {
      return false
    }
    if (marked && noting.add(id)) note(thread) { canRead -> notTakenNoteText(titleFor(facts(thread.id) ?: ThreadFacts(thread.id, thread.title, "", thread.projectPath, thread.state, thread.branch, thread.archivedAt != null), thread.startedBy?.threadId ?: ""), thread.id, canRead) }
    return marked
  }

  /**
   * The started threads whose note is on its way in this run: claimed in one step, so that one note goes, whatever
   * ends next. The stored mark ([j3.threads.J3Thread.firstTurnNoted]) comes only when the note is written.
   */
  private val noting: MutableSet<String> = ConcurrentHashMap.newKeySet()

  /**
   * The first turn of a started thread ended: its starter gets one note with [outcome]. The mark comes first, in one
   * step with the look at it, so only the call that marks the thread sends; a later turn finds it marked.
   */
  override fun turnFinished(threadId: String, turnStartedAt: Long?) {
    try { browserTurnEnded(threadId, turnStartedAt) }
    catch (_: Exception) {}
  }

  override fun turnEnded(threadId: String, outcome: j3.threads.TurnOutcome) {
    synchronized(lock) { workClaims.forget(threadId) }
    val now = store.get(threadId) ?: return
    if (now.startedBy == null || now.firstTurnNoted) return
    // The first turn's outcome is kept: a note that comes later, also after a restart, tells that one.
    val thread = try {
      store.update(threadId) { if (it.firstOutcome == null) it.copy(firstOutcome = outcome) else it }
    }
    catch (_: IllegalStateException) {
      return
    }
    if (!noting.add(threadId)) return
    val first = thread.firstOutcome ?: outcome
    note(thread) { canRead -> noteText(titleFor(facts(thread.id) ?: ThreadFacts(thread.id, thread.title, "", thread.projectPath, thread.state, thread.branch, thread.archivedAt != null), thread.startedBy?.threadId ?: ""), thread.id, first, canRead) }
  }

  /**
   * At the start of j3: a started thread whose first turn ended and whose note was never written in its starter (j3
   * quit before, or cut the turn off) gets it now, once. Not for the UI thread.
   */
  fun noteMissed() {
    for (thread in store.list()) {
      // An old thread has no first outcome: its last one is the best j3 knows.
      val outcome = thread.firstOutcome ?: thread.outcome ?: continue
      val starter = thread.startedBy?.threadId ?: continue
      if (thread.firstTurnNoted) continue
      if (thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING) continue
      if (!noting.add(thread.id)) continue
      // Saved in the starter, and j3 stopped before it set the mark: told now, with no second copy.
      when (noteStands(starter, thread.id)) {
        true -> {
          told(thread.id)
          continue
        }
        // Not read: no note, which could be a second one, and no mark. It stays held for this run, also when another
        // turn of it ends: the next start of j3 looks again.
        null -> continue
        false -> {}
      }
      note(thread) { canRead ->
        val safeTitle = titleFor(facts(thread.id) ?: ThreadFacts(thread.id, thread.title, "", thread.projectPath, thread.state, thread.branch, thread.archivedAt != null), starter)
        if (thread.problem == FIRST_NOT_TAKEN) notTakenNoteText(safeTitle, thread.id, canRead) else noteText(safeTitle, thread.id, outcome, canRead)
      }
    }
  }

  /** Whether the transcript of [starter] holds j3's note about [started]. Reads the file of a transcript not in memory. */
  /** True when it stands, false when it does not, null when the transcript could not be read: j3 does not know. */
  private fun noteStands(starter: String, started: String): Boolean? = try {
    store.transcript(starter).any { it is TranscriptItem.FromThread && it.note && it.fromThread == started }
  }
  catch (e: Exception) {
    LOG.warn("j3 talk: a starter's transcript was not read: ${e.javaClass.simpleName}")
    null
  }

  /** [id]'s note is written in its starter, or none can ever come: it is not given again, also after a restart. */
  private fun told(id: String) {
    try {
      store.update(id) { if (it.firstTurnNoted) it else it.copy(firstTurnNoted = true) }
    }
    catch (_: IllegalStateException) {
    }
  }

  /**
   * j3's note about the started thread [started] to the thread that started it: the [sentence], whose end says
   * `Read it with read_thread` only while the starter has that tool. It comes whatever the levels say. It makes no
   * hop and counts against no limit. None to a starter that is gone, settled or archived. Nothing throws.
   */
  private fun note(started: J3Thread, sentence: (canRead: Boolean) -> String) {
    try {
      val starter = started.startedBy?.let { store.get(it.threadId) }
      // None comes to a starter that is gone, settled or archived: told, so that no later look sends one.
      if (starter == null || starter.archivedAt != null || starter.state == ThreadState.SETTLED) return told(started.id)
      // read_thread is a tool of messaging (R5): the note names it only while messaging is on.
      val text = sentence(levelOf(starter.projectPath) != Level.OFF)
      // Told by what the starter's transcript holds, once it is on the disk: a session that only says it took the note tells nothing.
      deliverer.deliverNote(starter.id, factsOf(started), text, onWritten = {
        // A flush that failed leaves the note in memory only: not told, and the next start of j3 decides.
        val flushed = try {
          store.flush(starter.id)
          true
        }
        catch (e: Exception) {
          LOG.warn("j3 talk: a note was not written to the disk: ${e.javaClass.simpleName}")
          false
        }
        if (flushed && noteStands(starter.id, started.id) == true) told(started.id)
      })
    }
    catch (e: Exception) {
      // A note is j3's word about a turn that is over: a failure here must not reach that turn's end.
      LOG.warn("j3 talk: a note was not given: ${e.javaClass.simpleName}")
    }
  }

  /** The [reply] for the tool, and whether the receiver took the message. [changed]: it has another agent than the message was for. */
  private class Handed(val reply: String, val taken: Boolean, val changed: Boolean = false)

  /**
   * Gives the message to the receiver's session, in one step with a last look that the sender's socket is still its
   * own, that the sender was not stopped since [stopsSeen], and that the receiver has the agent that [to] names. [save] runs in the same step: nothing is saved for
   * another agent either. With [replaces] the message of that id gets the words, and nothing new is delivered.
   */
  private fun handOver(
    from: ThreadFacts, to: ThreadFacts, text: String, hop: Hop?, generation: Long?, stopsSeen: Long, replaces: String?, save: (() -> Boolean)?,
  ): Handed {
    val taken = AtomicBoolean(false)
    var closed = false
    var stopped = false
    var changed = false
    val received = synchronized(lock) {
      if (!live(from.id, generation)) {
        closed = true
        null
      }
      else if (stopsOf(from.id) != stopsSeen) {
        stopped = true
        null
      }
      else {
        val give: () -> Deliverer.Received? = {
          if (replaces != null) Deliverer.Received(replaces, waits = true).takeIf { deliverer.replace(to.id, replaces, from.id, text) }
          else if (save != null && !save()) {
            closed = true
            null
          }
          else deliverer.deliverMessage(to.id, from, text) {
            // Only a message that was taken and then never reached the agent: a refusal is answered below.
            if (taken.get()) notice(from.id, goneNotice(titleFor(to, from.id)))
          }
        }
        val held = to.identity?.let { deliverer.whileAgentIs(to.id, it, give) } ?: if (to.identity == null) Deliverer.Held(give()) else null
        changed = held == null
        held?.value
      }
    }
    if (received == null && save != null && !closed && !stopped && !changed) return Handed("The report was saved. The notification could not be queued.", taken = true)
    if (received == null) {
      if (hop != null) synchronized(lock) {
        hops.remove(hop)
        // Not taken: its place in the sender's turn is given back.
        if (!hop.answer) turnCounts[from.id]?.let { (start, count) -> if (count > 0) turnCounts[from.id] = start to count - 1 }
      }
      if (closed) return Handed(TOOLS_CLOSED, taken = false)
      if (stopped) return Handed(NOT_ANSWERED, taken = false)
      if (replaces != null && !changed && facts(to.id)?.let { !it.archived && it.state != ThreadState.SETTLED } == true) return Handed(notChanged(titleFor(to, from.id)), taken = false)
      val why = if (changed && facts(to.id) != null) changedAgent(titleFor(to, from.id)) else notDelivered(titleFor(to, from.id))
      notice(from.id, why)
      return Handed(why, taken = false, changed = changed)
    }
    taken.set(true)
    val title = titleFor(to, from.id)
    if (replaces != null) return Handed("Changed. " + said(to.id, replaces, title), taken = true)
    val at = clock()
    tally(from.id) { j3.threads.talkedWith(it, to.id, to.title, sent = true, at) }
    tally(to.id) { j3.threads.talkedWith(it, from.id, from.title, sent = false, at) }
    // A report is saved whatever becomes of its message: nobody waits for the agent there.
    val id = received.id?.takeIf { save == null } ?: return Handed(if (received.waits) queued(title) else delivered(title), taken = true)
    return Handed(said(to.id, id, title), taken = true)
  }

  /** Where the message [id] for the thread [to] is, in words for its sender, with the id. The agent of [to] gets [settleMs] to take it. Not under [lock]. */
  private fun said(to: String, id: String, title: String): String {
    val until = System.nanoTime() + settleMs * 1_000_000
    var standing = deliverer.standing(to, id)
    try {
      while (standing == Standing.OnWay && System.nanoTime() < until) {
        Thread.sleep(20)
        standing = deliverer.standing(to, id)
      }
    }
    catch (_: InterruptedException) {
      Thread.currentThread().interrupt()
    }
    return (standing?.let { standingWords(it, title) } ?: return goneNotice(title)) + " Id: $id."
  }

  /** Counts a message in [threadId]'s record of whom it talked to. A thread deleted meanwhile has none to count in. */
  private fun tally(threadId: String, change: (List<j3.threads.Talked>) -> List<j3.threads.Talked>) {
    try {
      store.update(threadId) { it.copy(talked = change(it.talked)) }
    }
    catch (_: IllegalStateException) {
    }
  }

  /** Six in a row without the user: both threads say so, once while it stands, with `Continue`. */
  private fun paused(from: ThreadFacts, to: ThreadFacts): String {
    for ((here, other) in listOf(from to to, to to from)) {
      val open = store.transcript(here.id).any { it is TranscriptItem.TalkPaused && it.otherThread == other.id && !it.continued }
      if (!open && store.get(here.id) != null) store.append(here.id, TranscriptItem.TalkPaused("talk-paused-${System.nanoTime()}", other.id, other.title))
    }
    return pausedNotice(titleFor(to, from.id))
  }

  /** `Ask each time`: the sender's card, and nothing leaves before the user's answer. Interrupted, it delivers nothing. */
  private fun ask(from: ThreadFacts, to: ThreadFacts, text: String, generation: Long?, replaces: String?, save: (() -> Boolean)?): String {
    val key = "talk-ask-${UUID.randomUUID()}"
    // The turn the agent asked in: a press after it ended (Stop, a failure) is answered by nobody.
    val answer = CompletableFuture<Boolean>()
    // Registered in one step with reading the thread's stops: a Stop after this sees the card, one before it is counted.
    val stopsSeen = synchronized(lock) {
      asks[key] = from.id to answer
      stops[from.id] ?: 0L
    }
    store.append(from.id, TranscriptItem.TalkAsk(key, to.id, to.title, to.agent, projectName(to.project), text, from.agent, toIdentity = to.identity))
    val send = try {
      answer.get(askLimitMs, TimeUnit.MILLISECONDS)
    }
    catch (_: InterruptedException) {
      Thread.currentThread().interrupt()
      null
    }
    catch (_: TimeoutException) {
      null
    }
    catch (_: java.util.concurrent.CancellationException) {
      null
    }
    finally {
      // From here a second press on the card changes nothing: this answer writes it.
      // One step for a press that comes now: it finds the card asked or being answered, never neither.
      synchronized(lock) {
        if (asks.containsKey(key)) pressed += key
        asks.remove(key)
      }
    }
    try {
      val stopped = synchronized(lock) { (stops[from.id] ?: 0L) != stopsSeen }
      if (send != true || stopped) {
        setAsk(from.id, key, if (stopped || send == null) "gone" else "denied")
        return if (send == false && !stopped) DENIED else NOT_ANSWERED
      }
      // `Send once` is the user's word in the sender's thread: a row of messages without the user ends there.
      userSpoke(from.id)
      // What changed while the card waited counts: the receiver settled, the project turned off, another agent.
      var state = "refused"
      try {
        val now = facts(from.id) ?: return NOT_ANSWERED.also { state = "gone" }
        val receiver = facts(to.id) ?: return goneNotice(titleFor(to, from.id)).also { notice(from.id, it) }
        // The word was for the agent that the card named.
        if (receiver.identity != to.identity) {
          state = "changed"
          return changedAgent(titleFor(receiver, from.id)).also { notice(from.id, it) }
        }
        val (decision, hop) = decide(now, receiver, asked = true, stopsSeen = stopsSeen, generation = generation, replaces = replaces != null)
        return when (decision) {
          Delivery.Deliver -> handOver(now, receiver, text, hop, generation, stopsSeen, replaces, save).let {
            state = if (it.taken) "sent" else if (it.changed) "changed" else if (it.reply == NOT_ANSWERED) "gone" else "refused"
            it.reply
          }
          is Delivery.Refuse -> decision.reason.also {
            if (it == NOT_ANSWERED) state = "gone"
            if (it != NOT_ANSWERED && it != TOOLS_CLOSED) notice(from.id, it)
          }
          Delivery.Paused -> paused(now, receiver)
          Delivery.Ask -> NOT_ANSWERED.also { state = "gone" }
        }
      }
      finally {
        // Written when it is known: the card says `sent` only for a message that was taken.
        try { setAsk(from.id, key, state) } catch (_: IllegalStateException) {}
      }
    }
    finally {
      pressed -= key
    }
  }

  private fun setAsk(threadId: String, key: String, state: String) {
    val card = store.transcript(threadId).lastOrNull { it.key == key } as? TranscriptItem.TalkAsk ?: return
    if (card.state == "asked") store.append(threadId, card.copy(state = state))
  }

  /** Whether the card [key] still waits for the user. */
  fun isAsking(key: String): Boolean = asks.containsKey(key)

  /**
   * The user's press on the sender's card [key] of thread [threadId]: [send] for `Send once`, else `Deny`. A card that
   * waits no more (the agent stopped waiting, j3 restarted) is marked as gone, and nothing is sent.
   */
  fun answerAsk(threadId: String, key: String, send: Boolean) {
    // A card that is being answered too: its answer writes it.
    val answered = synchronized(lock) { asks[key]?.second?.complete(send) != null || key in pressed }
    if (answered) return
    setAsk(threadId, key, "gone")
  }

  /** `Continue` on the paused notice [key] of thread [threadId]: the user's word, and both notices lose the button. */
  fun continueTalk(threadId: String, key: String) {
    val paused = store.transcript(threadId).lastOrNull { it.key == key } as? TranscriptItem.TalkPaused ?: return
    if (paused.continued) return
    userSpoke(threadId)
    store.append(threadId, paused.copy(continued = true))
    if (store.get(paused.otherThread) == null) return
    store.transcript(paused.otherThread).filterIsInstance<TranscriptItem.TalkPaused>().filter { it.otherThread == threadId && !it.continued }
      .forEach { store.append(paused.otherThread, it.copy(continued = true)) }
  }

  override fun close() {
    waitPoller.close()
    // A card that waits is nobody's answer: nothing is sent, and it is marked as gone.
    for ((_, waiting) in asks.values) waiting.cancel(false)
    // The marks told already are still written.
    marks.shutdown()
    server.close()
  }

  private companion object {
    val LOG = Logger.getInstance(TalkService::class.java)
  }
}

/** The name of a project's folder, as the cards say it. */
fun projectName(path: String): String = path.trimEnd('/').substringAfterLast('/').ifEmpty { path }
