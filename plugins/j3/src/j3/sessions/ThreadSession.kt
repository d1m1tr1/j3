package j3.sessions

import com.intellij.diagnostic.rethrowControlFlowException
import j3.agents.AgentCommand
import j3.agents.acp.ReadPlace
import j3.checkpoints.Checkpoint
import j3.checkpoints.Checkpoints
import j3.checkpoints.RestoreResult
import j3.agents.Attachment
import j3.agents.AttachmentKind
import j3.agents.Message
import j3.agents.PromptCapabilities
import j3.agents.SteerOutcome
import j3.agents.Dispatch
import j3.form
import j3.threads.HandoverState
import j3.agents.attachmentsProblem
import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.OwnTurn
import j3.agents.ToolStatus
import j3.threads.BackgroundKind
import j3.threads.BackgroundState
import j3.threads.codexTaskId
import j3.threads.liveChild
import j3.threads.codexItem
import j3.agents.ModelChoice
import j3.permissions.PermissionMode
import j3.permissions.PermissionRequest
import j3.permissions.SWITCH_MODE
import j3.permissions.isPlanReview
import j3.permissions.label
import j3.threads.ThreadState
import j3.threads.Scratch
import j3.threads.TurnOutcome
import j3.usage.after
import j3.threads.ThreadStore
import j3.threads.VisitMessage
import j3.threads.away
import j3.threads.planOfCodex
import j3.threads.beginVisit
import j3.threads.endVisit
import j3.threads.undoVisit
import j3.threads.visitBack
import j3.threads.visitCannotReturn
import j3.threads.visitReturns
import j3.threads.TranscriptItem
import j3.threads.TranscriptReducer
import j3.threads.cutIsLast
import j3.threads.visibleItems
import j3.agents.PermissionChoice
import j3.worktrees.SetupApprovals
import j3.worktrees.SetupRunner
import j3.worktrees.WorktreeManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Why the path of the notes is due again, as it is kept with the thread. */
const val NOTES_DUE_SUMMARY = "summary"
const val NOTES_DUE_RESUME = "resume"

/** What goes to the agent about the notes and its folder with a message ([text]), and what the thread says of it ([said], null for the first telling). */
class NotesNote(val text: String, val said: String?)

/** What the card of a question says when `Answer and build` did not answer it. */
const val BUILD_REFUSED = "The agent did not leave Plan mode; nothing was answered"

/** The question [key] that `Answer and build` did not answer, and the [line] its card shows. */
data class BuildRefused(val key: String, val line: String)

/** A follow-up message typed while the agent was working. */
data class QueuedMessage(
  val id: String, val text: String, val attachments: List<Attachment> = emptyList(), val selections: List<SelectionPayload> = emptyList(),
  /** The folder the thread worked in when [selections] were taken; null for not said. */
  val selectionsFolder: String? = null,
  /** The card "Run this yourself" whose result this message carries, and which run of it; null for any other message. */
  val runCard: j3.threads.RunRef? = null,
  /** The pieces of other threads that go with the message. */
  val quotes: List<ThreadQuote> = emptyList(),
  /** The thread whose agent sent this message with j3's tool; null for a message of the user's. */
  val from: j3.talk.ThreadFacts? = null,
  /** True for j3's note about [from], a thread that this thread started: not a message of that thread's agent. */
  val note: Boolean = false,
  /** True for a durable j3 message (#92): delivered verbatim with its own envelope, never through `wrapNote`. */
  val durable: Boolean = false,
  /** Durable message IDs carried by this queued entry (for reservation, removal, and rewind). */
  val durableIds: Set<String> = emptySet(),
  /** Originating transcript keys for durable messages in this queued entry (for rewind cancellation). */
  val durableSourceKeys: Set<String> = emptySet(),
  /** For a message of another thread's agent: the agent it was meant for. Another agent of this thread is not given it. */
  val approvedFor: j3.threads.AgentIdentity? = null,
  /** As [Message.typed]. */
  val typed: String? = null,
  /** As [Message.comments]. */
  val comments: List<j3.review.ReviewComment> = emptyList(),
  /** As [Message.rawText]. */
  val rawText: String? = null,
  /** When the message was given to the thread, in epoch milliseconds; 0 when not known. */
  val queuedAt: Long = 0,
)

/** What the messages that wait are waiting for, as the session knows it. */
enum class QueueHold {
  /** The end of the running turn: the first of them goes then by itself. */
  AFTER_TURN,

  /** Only subagents hold the turn open, and the agent takes no message into it: they go when it ends. */
  AGENT_TAKES_NONE,

  /** The user's answer to a plan, an approval or a question: the user steered the first, and it goes into the running turn then. */
  AFTER_ANSWER,

  /** The user stopped the turn before them. */
  STOPPED,

  /** The turn before them failed, or its message was not sent. */
  FAILED,

  /** The user, for another reason: a change of agent that was given up, a thread that was settled. */
  WAITS,

  /** The agent that the user changed to starts with a message of the user's. */
  NEW_AGENT,

  /** The first is j3's own, which goes on after the user's next message. */
  AUTO,

  /** An update or an install of the agent: [QueueView.reason] says which. */
  UPDATE,
}

/**
 * The [messages] that wait and what [hold]s them, both of one moment. No [hold]: nothing can be promised or said, as
 * while a message is on its way to the agent. [reason]: the words of the agent's gate.
 */
data class QueueView(val messages: List<QueuedMessage> = emptyList(), val hold: QueueHold? = null, val reason: String? = null)

/**
 * What differs between a snapshot and the folder as it was when they were compared: the snapshot [from], the snapshot
 * [now] taken of the folder for it, and the [paths] that are not the same in the two. Both sides are snapshots, so
 * what is shown of them is of one moment whatever happens in the folder afterwards.
 */
class SnapshotComparison(val from: Checkpoint, val now: Checkpoint, val paths: List<String>)

/** The most messages that wait and go in one turn, and the most characters of them. */
private const val JOINED_MESSAGES = 10
private const val JOINED_CHARACTERS = 60_000

/** Of how many messages the session knows where they went. */
private const val HANDED_KEPT = 200

private const val NO_IMAGES = "This agent does not take images."

/** The kinds of a tool call that change a file. */
private val CHANGING_KINDS = setOf("edit", "delete", "move")

/**
 * The live side of one thread: it owns the connection to the agent, runs turns, and writes everything that
 * happens into the [ThreadStore]. The UI never talks to an agent directly; it reads the store and calls this.
 */
class ThreadSession(
  /** The thread of the session: what a view of its live work is checked against. */
  val threadId: String,
  private val store: ThreadStore,
  agent: AgentDefinition,
  private val scope: CoroutineScope,
  private val worktrees: WorktreeManager = WorktreeManager(),
  /**
   * The commands to run in a new worktree before the agent starts, given the thread's repository, with what each
   * needs of the things only one thread may hold. Reads a file: asked once for a worktree, before the user is asked.
   */
  private val setup: (repository: String) -> j3.actions.SetupRead = { j3.actions.SetupRead() },
  private val setupRunner: SetupRunner = SetupRunner(runDir = { j3.J3Paths.run() }),
  /** Who holds those things. */
  private val holders: j3.actions.ResourceHolders = j3.actions.ResourceHolders.shared,
  /** The files to copy into a new worktree before anything runs in it, given the thread's repository: paths from its top. Reads a file. */
  private val copyPaths: (repository: String) -> List<String> = { emptyList() },
  private val setupApprovals: SetupApprovals = SetupApprovals(),
  /**
   * The lines added and removed in a folder since a commit; null when that cannot be told. Runs git: it is called
   * off the UI thread and outside every lock.
   */
  private val countLines: (workDir: String, baseCommit: String) -> Pair<Int, Int>? = { workDir, baseCommit ->
    j3.changes.lineTotals(j3.changes.ChangesReader(worktrees).read(workDir, baseCommit))
  },
  /** The snapshots of the thread in a folder. They run git: they are used off the UI thread only. */
  private val checkpoints: (workDir: String) -> Checkpoints = { Checkpoints(threadId, Path.of(it)) },
  /**
   * Whether the thread keeps notes: a file of its own that is made with its first message, whose path the agent is
   * told in front of that message, and again after a summary or a new session. The app's threads do.
   */
  private val keepsNotes: Boolean = false,
  /**
   * The agent with an id as j3 knows it now; null when it knows none. Asked before each turn: the user can change
   * or remove an agent in the settings while a thread of it is open. Without it the agent stays the one given.
   */
  private val currentAgent: ((id: String) -> AgentDefinition?)? = null,
  /** Where the session notes an agent that it let go and that has not ended yet. */
  private val ending: EndingAgents = EndingAgents(),
  /** Where the session notes the folder in which it is about to start an agent. The same one as the clean-up has. */
  private val folders: j3.worktrees.AgentFolders = j3.worktrees.AgentFolders(),
  /** Where what the agent lists at its start is kept, for the picker of a thread that has not started. */
  private val knownModels: j3.agents.KnownModels? = null,
  /** The message boxes of the threads: told when a quoted block was taken out of a message at its send. */
  private val quoteBoxes: ThreadQuotes = ThreadQuotes.shared,
  /** What the user chose for a turn a limit ends: asked as the turn ends. A thread limited before stays as it is. */
  private val onLimit: () -> j3.settings.OnLimit = { j3.settings.OnLimit.PAUSE },
  /** The rules of a project, read from its own `j3.json` at each request and each message. Reads a file. */
  private val projectRulesOf: (projectPath: String) -> j3.permissions.rules.ProjectRules = { j3.permissions.rules.readProjectRules(it) },
  /** j3's own allow rules kept for a project. Reads a file. */
  private val allowRulesOf: (projectPath: String) -> List<String> = { j3.permissions.rules.AllowRulesStore(j3.permissions.rules.allowRulesFile()).read(it).patterns },
  /** The agents' messaging tools: what a new agent session is given, and who hears that the user spoke. */
  private val talk: j3.talk.TalkLink = j3.talk.TalkLink.NONE,
  /** Told of a folder whose files this session or its view changed itself: a restore, a setup command, a saved plan, `git init`. Called on any thread. */
  internal val filesChanged: (folder: String) -> Unit = {},
  /** The folder of Claude's own files, where the record of an agent session is. Reads the environment: asked off the UI thread only. */
  private val claudeConfig: () -> Path = { claudeConfigDir(j3.agents.agentEnv(), Path.of(j3.userHome())) },
  /** The processes of the system, for the liveness check and Stop (#79 Call 5). A test gives a table of its own. */
  private val processes: ProcessTable = RealProcesses,
  /** What the threads share about the suggested next message. Null: no agent is asked for one, and j3 has its fixed sentences. */
  private val suggesting: SuggestionHub? = null,
  /** Told once for each press of the user that sent a message to the agent with this id: j3 looks for a new version of it then. It returns at once. Not when a message leaves the queue. */
  private val onSent: (agentId: String, threadId: String) -> Unit = { _, _ -> },
  /** What a stay in the agent's own terminal program needs (#30). */
  private val visits: VisitLink = VisitLink.shared,
) {
  /** Who answers in this thread. Fixed from the first message on; before that [useAgent] can change it. */
  @Volatile private var agent: AgentDefinition = agent

  private val _models = MutableStateFlow<List<ModelChoice>>(emptyList())

  /** Models the agent offers. Empty until the agent has been started, and for agents that offer none. */
  val models: StateFlow<List<ModelChoice>> = _models

  private val _efforts = MutableStateFlow<List<ModelChoice>>(emptyList())

  /** Reasoning-effort levels the agent offers. Empty until the agent has been started, and for agents that offer none. */
  val efforts: StateFlow<List<ModelChoice>> = _efforts

  private val _commands = MutableStateFlow<List<AgentCommand>>(emptyList())

  /** The agent's own commands, as it last listed them. Empty until the agent has been started, and for agents that list none. */
  val commands: StateFlow<List<AgentCommand>> = _commands

  private val _promptCapabilities = MutableStateFlow<PromptCapabilities?>(null)

  /** What the agent takes in a message beside text. Null until the agent has been started: not known yet. */
  val promptCapabilities: StateFlow<PromptCapabilities?> = _promptCapabilities

  private val _canSteer = MutableStateFlow(false)

  /** Whether the agent says it takes a message in the middle of a turn. False until the agent has been started. */
  val canSteer: StateFlow<Boolean> = _canSteer

  private val _reportedModes = MutableStateFlow<ReportedModes?>(null)

  /**
   * What the session of an agent the user added says about its modes. Null without a session, and for an agent j3
   * knows ahead of one. It is this thread's own: another thread of the same agent has its own session.
   */
  val reportedModes: StateFlow<ReportedModes?> = _reportedModes

  /** Set when a steered message was written into the running turn: what the agent says next belongs under it. */
  @Volatile private var steered = false

  /** The number of the turn in which the user last accepted a plan, or -1: in that turn the agent is not followed back into planning. */
  @Volatile private var planAcceptedIn = -1L

  /** Held while a row of the running turn, or a steered message, is written: the two never interleave. */
  private val transcriptOrder = Any()

  private val _liveWork = MutableStateFlow(LiveWorkState())

  /**
   * The thread's live work: its background commands and subagents, each with its true state (#79). [live] is its
   * only writer, under [transcriptOrder]; in the same step it writes the thread's counts ([j3.threads.J3Thread.live]).
   */
  val liveWork: StateFlow<LiveWorkState> = _liveWork

  /** The members retained under each command's root, by entry key (#79 Call 5). Guarded by [transcriptOrder]. */
  private val liveMembers = HashMap<String, Set<ProcIdentity>>()

  /** The replies that began in this session, by their turn: the end of what an earlier run or session left is told to nobody. Guarded by [transcriptOrder]. */
  private val turnsHere = HashSet<Long>()

  /** How often the liveness check looks, in milliseconds. */
  @Volatile internal var liveCheckMs = LIVE_CHECK_MS

  /** How much the time of a call is made wider when the check looks for its process, for tests. */
  internal var rootSlackBeforeMs: Long
    get() = liveCheck.slackBeforeMs
    set(value) { liveCheck.slackBeforeMs = value }

  /** Wakes the liveness check at once. */
  private val checkWake = Channel<Unit>(Channel.CONFLATED)

  /** The coroutine of the liveness check; null when none runs. Guarded by [transcriptOrder]. */
  private var checkJob: Job? = null

  /** The liveness check of this session (#79 Ruling 3, Call 6). */
  private val liveCheck = LiveCheck(
    processes, entries = { _liveWork.value.entries }, agentOf = { livingAgentOf(it) }, sessionId = { sessionIdNow() },
    reads = { owner -> followerOf(owner)?.reads ?: 0L }, readRound = { owner -> followerOf(owner)?.round() },
    retained = { synchronized(transcriptOrder) { liveMembers[it].orEmpty() } },
    retain = { key, members -> synchronized(transcriptOrder) { if (_liveWork.value.entries.any { it.key == key }) liveMembers[key] = members } },
    // A process gone is applied after a step of Stop has recorded its signals ([stopSteps], taken by [backgroundEnded]).
    apply = { checked(it) },
    // Every call of the thread but a subagent's own (a subagent runs inside the agent and starts no process itself).
    // A call with no known start is taken to have run since ever.
    calls = {
      val now = System.currentTimeMillis()
      store.transcript(threadId).mapNotNull { item ->
        (item as? TranscriptItem.ToolCall)?.takeIf { it.kind != "think" }?.let { call -> call.key to CallWindow(call.startedAt ?: 0L, call.endedAt ?: now) }
      }
    },
  )

  /** Held by a step of Stop while it signals and records, and by the check while it applies a process gone. Taken before [transcriptOrder]. */
  private val stopSteps = Any()

  /** The follower of the record of the connection [owner]; null when the one that runs is another's, or none runs. */
  private fun followerOf(owner: Owner): BackgroundFollower? {
    val (f, agent) = synchronized(followLock) { follower to followerAgent }
    if (f == null || agent == null) return null
    return f.takeIf { synchronized(transcriptOrder) { ownerOf(agent) } == owner }
  }

  /** The coroutine of the liveness check, for tests. */
  internal fun liveCheckJob(): Job? = synchronized(transcriptOrder) { checkJob }

  /** Starts the liveness check when a command that it looks at lives and none runs. To be called under [transcriptOrder]. */
  private fun ensureCheck() {
    if (liveCheck.watched().isEmpty()) return
    // A check that runs looks now: a short command has its one chance to be seen while it lives.
    if (checkJob != null) { checkNow(); return }
    checkJob = scope.launch(Dispatchers.IO) {
      while (true) {
        // It ends in one step with the look that finds nothing to watch: a start after it starts a new check.
        if (synchronized(transcriptOrder) { liveCheck.watched().isEmpty().also { if (it) checkJob = null } }) break
        try {
          liveCheck.once()
        }
        catch (e: Exception) {
          rethrowControlFlowException(e)
          LOG.warn("j3: a look at the processes of live work failed (${e.javaClass.simpleName})")
        }
        withTimeoutOrNull(liveCheckMs) { checkWake.receive() }
      }
    }
  }

  /** The thread was deleted: the liveness check ends and the live work is let go, with no signal to any process. */
  internal fun forgetLiveWork() {
    synchronized(transcriptOrder) {
      checkJob?.cancel()
      checkJob = null
      _liveWork.value = LiveWorkState()
    }
  }

  /** Asks the liveness check for a look now. */
  internal fun checkNow() { checkWake.trySend(Unit) }

  /** The process of the living agent of the connection [owner]; null when that connection is not the session's, has ended, or has no process. */
  private fun livingAgentOf(owner: Owner): ProcIdentity? {
    val c = synchronized(gate) { connection } ?: return null
    if (c.exited?.isCompleted == true) return null
    val id = c.agentProcess?.identity ?: return null
    return id.takeIf { synchronized(transcriptOrder) { ownerOf(c) } == owner }
  }

  /** A signal of the liveness check: a found process is kept on the entry and its item; a gone one ends the entry by [backgroundEnded]. */
  private fun checked(signal: LiveSignal): Unit = synchronized(stopSteps) {
    when (signal) {
      is LiveSignal.ProcessGone -> {
        val entry = _liveWork.value.entries.firstOrNull { it.key == signal.key } ?: return
        backgroundEnded(entry.taskId, BackgroundState.FINISHED, null, signal.at, by = EndedBy.CHECK, check = signal)
      }
      is LiveSignal.ProcessSeen -> synchronized(transcriptOrder) {
        val had = _liveWork.value.entries.firstOrNull { it.key == signal.key }?.identity
        val now = live(signal).entries.firstOrNull { it.key == signal.key }?.identity
        if (had == null && now != null) {
          // The identity is kept in the transcript too: after a restart it is the only authority to signal.
          (store.transcript(threadId).lastOrNull { it.key == signal.key } as? TranscriptItem.Background)?.let {
            try {
              store.append(threadId, it.copy(pid = now.pid, pidStart = now.start.toString()))
            }
            catch (e: Exception) {
              rethrowControlFlowException(e)
            }
          }
        }
      }
      else -> synchronized(transcriptOrder) { live(signal) }
    }
  }

  /** One more at each start of a quiet wait ([awaitDone]). Guarded by [transcriptOrder]. */
  private var doneWaits = 0L

  /** The owner of each connection that started work here: a new number per connection. Guarded by [transcriptOrder]. */
  private val owners = java.util.WeakHashMap<AgentConnection, Owner>()
  private var ownersMade = 0L

  /** The owner of [agent]. To be called under [transcriptOrder]. */
  private fun ownerOf(agent: AgentConnection): Owner = owners.getOrPut(agent) { Owner(++ownersMade, sessionIdNow()) }

  /**
   * Applies [signal] to the live work. When the counts change, the new state and the thread's counts are set in one
   * write of the store, so each write of the thread has the counts of the state of that moment. To be called under
   * [transcriptOrder]; it takes no other lock but the store's and does no IO but the store's write.
   */
  private fun live(signal: LiveSignal): LiveWorkState {
    val before = _liveWork.value
    val after = apply(before, signal)
    if (after === before) return after
    if (signal is LiveSignal.TurnStarted && !signal.control) turnsHere += signal.generation
    // Each new wait has its own number: an older timer of the same reply does nothing.
    if (after.pendingDone != null && after.pendingDone != before.pendingDone) awaitDone(after.pendingDone, ++doneWaits)
    if (signal is LiveSignal.TurnStarted && !signal.control) {
      // A new reply: the ends that a record could still correct are let go, and so is their following.
      val kept = after.entries.mapTo(HashSet()) { it.taskId }
      followedTasks = followedTasks - before.entries.filter { it.correctable && it.taskId !in kept }.mapTo(HashSet()) { it.taskId }
      liveMembers.keys.retainAll(after.entries.mapTo(HashSet()) { it.key })
    }
    if (after.counts == before.counts || store.get(threadId) == null) {
      _liveWork.value = after
      if (signal is LiveSignal.Started) ensureCheck()
      return after
    }
    try {
      store.update(threadId) {
        _liveWork.value = after
        // In the same write: the child row of a subagent that ended goes with its count (#79 L1).
        val alive = after.live.mapTo(HashSet()) { e -> e.key }
        val children = it.subagents.filter { child -> !child.liveChild || child.key in alive }
        if (after.counts != j3.threads.LiveCounts()) request?.cancel()
        if (it.live == after.counts && children.size == it.subagents.size) it else it.copy(live = after.counts, subagents = children)
      }
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      // Deleted in this moment, or the disk refused: the state holds, and the next write puts the counts on the disk.
      _liveWork.value = after
      LOG.warn("j3: the counts of live work were not written (${e.javaClass.simpleName})")
    }
    if (signal is LiveSignal.Started) ensureCheck()
    return after
  }

  /** What a call of the agent's stop tool said so far: the tool, the task it names, its output, and its end. */
  private class StopCall(var tool: String? = null, var target: String? = null, var field: String? = null, var output: String? = null, var done: Boolean = false, var told: Boolean = false)

  /**
   * The calls of the agent's stop tool, by the owner of their connection and the agent's id of the call, the oldest
   * first; at most [STOP_CALLS_MAX]. The name, the input, the output and the status come in different updates.
   * Guarded by [transcriptOrder].
   */
  private val stopCalls = LinkedHashMap<Pair<Long, String>, StopCall>()

  /**
   * Notes [event] of [connection] when it is a part of a call of the agent's stop tool (`TaskStop`, `KillShell`,
   * `KillBash`). Gives the task that the call stopped, once: when the call ended done with a result that says it
   * stopped that task ([j3.threads.stopConfirmed]). A result that says the task had ended already stops nothing.
   * One recogniser for the steps of a turn, of a subagent and of no turn. To be called under [transcriptOrder].
   */
  private fun stopOf(connection: AgentConnection, event: AgentEvent): String? {
    val id: String
    val tool: String?
    val target: String?
    var field: String? = null
    var output: String? = null
    var done = false
    when (event) {
      is AgentEvent.ToolCallStarted -> { id = event.id; tool = event.toolName; target = event.stopsTask; field = event.stopsField }
      is AgentEvent.ToolCallUpdated -> { id = event.id; tool = event.toolName; target = event.stopsTask; field = event.stopsField; output = event.output; done = event.status == ToolStatus.DONE }
      else -> return null
    }
    val key = ownerOf(connection).connection to id
    val call = stopCalls[key] ?: run {
      if (tool !in STOP_TOOL_NAMES && target == null) return null
      StopCall().also {
        stopCalls[key] = it
        while (stopCalls.size > STOP_CALLS_MAX) stopCalls.remove(stopCalls.keys.first())
      }
    }
    tool?.let { call.tool = it }
    target?.let { call.target = it }
    field?.let { call.field = it }
    // No more than the receipt that is read: a long output is not kept for the session's life.
    output?.let { call.output = it.take(j3.threads.STOP_RECEIPT_KEPT) }
    if (done) call.done = true
    val task = call.target ?: return null
    // The task named in the field of the call's own tool (`task_id` of TaskStop, `shell_id` of KillShell), as stopTarget reads it.
    if (call.told || !call.done || call.tool !in STOP_TOOL_NAMES || (call.field != null && call.field != j3.agents.acp.stopField(call.tool)) ||
        !j3.threads.stopConfirmed(call.output, task)) return null
    call.told = true
    return task
  }

  /**
   * The calls of the agent's subagents that it was asked to run in the background, as [BackgroundStarts] of a turn
   * keeps them for the calls of the turn. Guarded by [transcriptOrder].
   */
  private var stepStarts = j3.threads.BackgroundStarts()

  /**
   * The stops that a call of the stop tool told for a task that had no live entry yet, by the owner of the
   * connection and the task id, the oldest first; at most [STOP_CALLS_MAX]. A step of a subagent can start and stop
   * its command before the session read the subagent's start; the command's start takes its stop. Guarded by
   * [transcriptOrder].
   */
  private val stopsEarly = LinkedHashMap<Pair<Long, String>, Long>()

  /**
   * A stop that a call of the stop tool of [connection] told for [task]: it ends the task now, or, when the task has
   * no live entry of that connection yet, it waits for its start ([stopsEarly]).
   */
  private fun toolStopped(connection: AgentConnection, task: String) {
    val now = System.currentTimeMillis()
    val waits = synchronized(transcriptOrder) {
      val owner = ownerOf(connection)
      if (_liveWork.value.entries.any { it.taskId == task && it.owner == owner }) false
      else {
        stopsEarly[owner.connection to task] = now
        while (stopsEarly.size > STOP_CALLS_MAX) stopsEarly.remove(stopsEarly.keys.first())
        true
      }
    }
    if (!waits) backgroundEnded(task, BackgroundState.STOPPED, null, now, by = EndedBy.TOOL, from = connection)
  }

  /** The stop that waited for the start of [task] of [owner], taken out; null when none did. To be called under [transcriptOrder]. */
  private fun stopEarly(owner: Owner, task: String): Long? = stopsEarly.remove(owner.connection to task)

  /**
   * The last work of the reply [generation] ended with no turn open: the thread reads Done at once. After
   * [agentsDoneWaitMs] (the end usually wakes the agent, and the end of that turn says done) the end time is written
   * once, only if the reply still waits for it: a turn or a new start meanwhile took it.
   */
  private fun awaitDone(generation: Long, wait: Long) {
    scope.launch {
      delay(agentsDoneWaitMs)
      synchronized(transcriptOrder) {
        if (_liveWork.value.pendingDone != generation || doneWaits != wait) return@launch
        try {
          if (store.get(threadId) != null) store.update(threadId) { thread ->
            if (thread.state != ThreadState.IDLE || thread.turnStartedAt != null) thread
            // A new time of the end makes the thread unread and is told once.
            else maxOf(System.currentTimeMillis(), (thread.finishedAt ?: 0) + 1).let {
              thread.copy(finishedAt = it, backgroundFinishedAt = it, turnFinishedAt = thread.turnEnd)
            }
          }
        }
        catch (e: Exception) {
          rethrowControlFlowException(e)
          LOG.warn("j3: the end time of a thread was not written (${e.javaClass.simpleName})")
        }
        live(LiveSignal.DoneWritten(generation))
      }
    }
  }

  /** The entry of the live work for [item], started by [owner]. */
  private fun liveEntry(item: TranscriptItem.Background, owner: Owner, provider: LiveProvider, parentKey: String? = null, call: TranscriptItem.ToolCall? = null): LiveEntry = LiveEntry(
    key = item.key, taskId = item.taskId,
    kind = if (j3.threads.backgroundKind(item.kind) == BackgroundKind.SUBAGENT) LiveKind.SUBAGENT else LiveKind.COMMAND,
    // The whole command, every line, from the call (Call 11); the item's one line when there is no call. Both masked,
    // the row's label too: it is its first line.
    provider = provider, owner = owner, label = j3.threads.wholeCommand(item.command)?.lineSequence()?.first() ?: item.command,
    command = j3.threads.wholeCommand(call?.command) ?: j3.threads.wholeCommand(item.command) ?: item.command, startedAt = item.startedAt,
    outputPath = item.outputPath, toolKey = item.toolKey, parentKey = parentKey, callSeenAt = call?.startedAt,
  )

  internal val codexTails = CodexTails()
  /** The connection whose late updates we take. Guarded by [transcriptOrder]. */
  private var codexOwner: AgentConnection? = null
  private var codexExited = false
  private var codexJob: Job? = null
  /** The exit code can come before or after completion. Keep it with this command of this connection only. */
  private class CodexCommand(val key: String, val toolKey: String, var exit: Int? = null)
  private val codexCommands = LinkedHashMap<String, CodexCommand>()
  private val missingCodexTools = LinkedHashMap<j3.agents.CodexTool, String>()

  /**
   * The ids of the background tasks that the live connection started and that still run. It changes only under
   * [transcriptOrder]. A task that is not here has no session that can tell its end.
   */
  @Volatile
  var followedTasks: Set<String> = emptySet()
    private set

  /**
   * Per running background subagent, by the agent's id of the tool call that started it: the reducer that writes
   * its steps. The reducer has the turn and the part of that call, so a step has the key head of its subagent in
   * each turn, and with no turn. Read and written under [transcriptOrder] only.
   */
  private val agentSteps = HashMap<String, TranscriptReducer>()

  /**
   * Per step of a running background subagent, by the agent's id of the step: the id of the call that started its
   * subagent. A request of a step names the step by its id only. Read and written under [transcriptOrder] only.
   */
  private val agentStepOf = HashMap<String, String>()

  /**
   * The [steps] of a background subagent that got its end. [until] is the place on the wire of the last event before
   * that end; it has no limit until the connection said it.
   */
  private class EndedSteps(val steps: TranscriptReducer) {
    @Volatile var until = Long.MAX_VALUE
  }

  /**
   * As [agentSteps], for the subagents that got their end, the oldest first. Events of their steps can still wait to
   * be read, in a turn or in the steps that came with no turn. Such an event changes the row of its step. At most
   * [ENDED_STEPS_MAX] are kept, of the live connection only. Read and written under [transcriptOrder] only.
   */
  private val agentStepsOver = LinkedHashMap<String, EndedSteps>()

  /**
   * The steps that the connection gave with no prompt open before the session read the start of their subagent, the
   * oldest first. The connection knows the start when it puts it in the events of a turn, and the session reads
   * those events later. At most [EARLY_STEPS_MAX] are kept. Read and written under [transcriptOrder] only.
   */
  private val agentStepsEarly = ArrayDeque<AgentEvent>()

  /**
   * The tasks whose report came before the session read the start of their subagent, the oldest first, with the
   * owner of the connection that told it. Such a subagent gets its end when its start is read from the same
   * connection. At most [ENDED_AGENTS_MAX]. Read and written under [transcriptOrder] only.
   */
  private val agentReportsEarly = LinkedHashMap<String, Owner>()

  /**
   * The calls whose background subagent got its end here, the oldest first. A step of such a subagent that still
   * comes is dropped, not kept for later. At most [ENDED_AGENTS_MAX]. Read and written under [transcriptOrder] only.
   */
  private val agentStepsEnded = LinkedHashSet<String>()

  /**
   * The ids of the messages that a Stop sent, each with the connection that it is for ([Unit] when there was none):
   * their turns are control turns, which keep the reply and its Ended.
   */
  private val controlIds = java.util.concurrent.ConcurrentHashMap<String, Any>()

  /** Whether a Stop's message for [asked] can still reach that agent: another one does not know the tasks that it names. Takes no lock. */
  private fun stillAsked(asked: Any?): Boolean = asked !is AgentConnection || (connection === asked && asked.exited?.isCompleted != true)

  /** The turn that a Stop's message started; null when none runs. */
  @Volatile private var controlTurn: Int? = null

  /** Stop of live work (#79 Ruling 4, Call 7). */
  internal val liveStop = LiveStop(
    scope, processes, entries = { _liveWork.value.entries },
    reserve = { keys, id -> reserveStop(keys, id) },
    stepLock = stopSteps,
    ask = { entries, given, dropped ->
      // The very connection that started them: another one can have come since the press.
      val asked = connection?.takeIf { c -> synchronized(transcriptOrder) { ownerOf(c) } == entries.first().owner }
      asked != null && submitIfIdle(stopMessageOf(entries), onAccepted = given, onDropped = dropped, control = true, to = asked)
    },
    agentAlive = { askableOwner() == it },
    agentOf = { livingAgentOf(it) },
    retained = { key -> synchronized(transcriptOrder) { liveMembers[key].orEmpty() } },
    apply = { checked(it) },
    gone = { e -> e.identity?.let { checked(LiveSignal.ProcessGone(e.key, e.owner, it, System.currentTimeMillis(), 0, 1)) } },
    reserveDirect = { keys, id ->
      synchronized(transcriptOrder) {
        val now = System.currentTimeMillis()
        _liveWork.value.entries.filter { it.key in keys && it.canStopDirectly }.onEach {
          live(LiveSignal.StopAsked(it.key, it.owner, StopAttempt(id, StopStep.ASKED, asked = false, closes = true), now))
        }
      }
    },
  )

  /**
   * The user pressed Stop on the live entries [keys]: one attempt for those that run and do not stop already. With an
   * agent it asks the agent first (one message); after 5 s it ends the commands' own processes, SIGKILL 3 s later.
   * With no agent only commands with a kept identity can be stopped. True when something is being stopped.
   */
  fun stopLive(keys: Collection<String>): Boolean = liveStop.press(keys) != null

  /** The owner whose agent a Stop asks now: the living connection's; null with none. Another owner's entry is stopped directly. */
  fun askableOwner(): Owner? = synchronized(gate) { connection }?.takeIf { agentAlive() }?.let { c -> synchronized(transcriptOrder) { ownerOf(c) } }

  /** Whether the agent of the session can be asked now: Details says what Stop does by it (Rulings 13, 16). */
  fun agentConnected(): Boolean = agentAlive()

  /** Whether the agent of the session is connected and its process (when it has one) runs. */
  private fun agentAlive(): Boolean = synchronized(gate) { connection }?.let { it.exited?.isCompleted != true } == true

  /** Reserves the entries [keys] for the stop [id]: STOPPING, under [transcriptOrder]. With no agent, only those with a kept identity. */
  private fun reserveStop(keys: Collection<String>, id: Long): List<LiveEntry> {
    val living = agentAlive()
    // Only the agent that started an entry is asked to stop it: a restored command, or one of an earlier connection,
    // is not that agent's task (its id may name another task of the new one).
    val current = synchronized(gate) { connection }?.takeIf { living }
    val ownerNow = current?.let { c -> synchronized(transcriptOrder) { ownerOf(c) } }
    // The ask is a message of the user: while a turn runs or a message waits, Stop takes no press (the view says why).
    // What that agent did not start is not asked for: j3 stops it directly, also then.
    val busy = living && synchronized(gate) { retired || workerActive || pending.isNotEmpty() }
    return synchronized(transcriptOrder) {
      val now = System.currentTimeMillis()
      _liveWork.value.entries.filter { it.key in keys && it.state == LiveState.RUNNING && if (it.owner == ownerNow) !busy else it.canSignal }.onEach {
        live(LiveSignal.StopAsked(it.key, it.owner, StopAttempt(id, StopStep.ASKED, asked = ownerNow != null && it.owner == ownerNow), now))
      }
    }
  }


  /** How often Claude's record is read for the end of a background task, in milliseconds. */
  internal var recordPollMs = 2_000L

  /**
   * How long the session waits for a turn after the last background work of the thread ended with no turn open,
   * in milliseconds, before it writes the end time ([awaitDone]). The end wakes the agent in most cases. Then the end
   * of that turn says done.
   */
  @Volatile internal var agentsDoneWaitMs = 5_000L

  /**
   * How long the start of an own turn waits for one more read of Claude's record, in milliseconds. The read finds
   * the notice of the background command whose end woke the agent, so the notice stands before the work.
   */
  internal var ownNoticeWaitMs = 1_500L

  /**
   * The quiet time of an own turn for each connection that this session opens, in milliseconds. Null keeps the time
   * of the connection. For the dev command `own-turn` and for tests: Replay has no other end of an own turn.
   */
  @Volatile internal var ownQuietMs: Long? = null

  /** How the last own turn that this session read ended ([OwnTurn.endedBy]). Null before the first one. */
  @Volatile internal var ownEndedBy: String? = null

  /** The last start of a follower ([startFollower]). When it is complete, [follower] is set if a follower runs. */
  @Volatile private var followerStart: kotlinx.coroutines.Job? = null

  /** Guards [follower]. Nothing else is locked while it is held. */
  private val followLock = Any()

  /** The reader of Claude's record for the tasks of [followedTasks]; null when none runs. */
  private var follower: BackgroundFollower? = null

  /** The connection whose agent [follower] follows. Guarded by [followLock]. */
  private var followerAgent: AgentConnection? = null

  /** One more each time the followed tasks ended with their session ([backgroundGone]). Guarded by [followLock]. */
  private var followRound = 0

  /**
   * The own turn that the session reads now, when the agent of the thread is Claude. Null when it reads none, and
   * for each other agent: only Claude has a record that tells the end of a turn. Set and cleared by [runOwnTurn].
   */
  @Volatile private var ownOpen: OwnTurn? = null

  /**
   * The own turn that the session reads now, for each agent. Null when it reads none. A Stop sends no cancel for a
   * turn that has its end at the connection: the cancel would stop the next turn of the agent. Set and cleared by
   * [runOwnTurn].
   */
  @Volatile private var ownRead: OwnTurn? = null

  /** The agent session whose project folder [recordProject] found, and the name of that folder. */
  @Volatile private var recordFound: Pair<String, String>? = null

  /** The agent session that the last search of [recordProject] was for, and the time of that search, as [System.nanoTime] gives it. */
  @Volatile private var recordSearched: Pair<String, Long>? = null

  /** The job of the reader of Claude's record; null when none runs. For tests. */
  internal fun followerJob(): kotlinx.coroutines.Job? = synchronized(followLock) { follower?.job }

  /** One read of Claude's record by the follower that runs, done when it returns; nothing when none runs. For tests. */
  internal suspend fun followerRound(): ReadOutcome? = synchronized(followLock) { follower }?.round()


  /**
   * The sweep that the session does once at its start: [sweepBackground] on [Dispatchers.IO]. A sweep that fails,
   * as for a thread that was deleted, changes nothing.
   */
  internal val swept: Job = scope.launch(Dispatchers.IO) {
    try {
      sweepBackground()
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
    }
    try {
      finishHandover()
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
    }
  }

  private val running = AtomicBoolean(false)
  @Volatile private var connection: AgentConnection? = null

  /** The agent session the project's rules last went to, and the words that went: sent again to another session, or when they changed. */
  @Volatile private var rulesSentOn: Pair<AgentConnection, String>? = null

  /**
   * The folder the agent of the open connection was started in; null without a connection. An agent that was let
   * go is in [EndingAgents] until it has ended.
   */
  @Volatile
  var connectionFolder: String? = null
    private set
  @Volatile private var stopRequested = false

  /**
   * The turn that runs has no agent yet: it waits at the gate, or it is not decided whether the agent stays. The agent of
   * the session has nothing of the turn: a Stop leaves it alone, and it gets no steered message. Guarded by [gate].
   */
  private var noAgentYet = false

  /** The agent that makes room for another version of its program: the new one starts when this one has ended. Guarded by [gate]. */
  private var replaced: AgentConnection? = null

  /** Completed by a Stop: ends the wait of a turn for a folder that a clean-up has. Null when no turn is about to start an agent. */
  @Volatile private var folderWait: CompletableDeferred<Unit>? = null

  /** Counts the closes of the session. A turn that waits for its folder ends when the number changes during its wait. */
  private val closes = java.util.concurrent.atomic.AtomicInteger()

  /** An agent [connection] whose start in [folder] has not returned yet. */
  private class Starting(val connection: AgentConnection, val folder: String)

  /**
   * The agent whose start runs; null when none runs. The session has its agent here until the start publishes it as
   * [connection]. Both change only under [gate]. Whoever takes an agent out of them closes it ([takeOut]): it is
   * closed once. A Stop and a close end a start this way.
   */
  private var starting: Starting? = null
  /** What the keys of the running turn's tool calls begin with; null when no turn runs. */
  @Volatile private var subagentTurn: String? = null
  /** The running turn has a subagent: only then is the turn looked through for them. */
  @Volatile private var subagentsSeen = false

  /** Listens to what the current connection says about the agent's mode between turns. Ends with the connection. */
  @Volatile private var announcements: Job? = null

  /** Reads what the agent proposes as the next message. */
  @Volatile private var proposals: Job? = null

  /** The connection whose agent was asked for that at its start. */
  @Volatile private var askedForSuggestions: AgentConnection? = null

  /** Collects the lists of models that the agent sends after its start: the newest is shown and kept. */
  @Volatile private var listings: Job? = null

  /** Listens for the turns that the agent of the current connection starts by itself. Ends with the connection. */
  @Volatile private var ownSignals: Job? = null

  /**
   * Listens for the steps of background subagents that the current connection gives with no prompt open
   * ([AgentConnection.backgroundSteps]). Ends with the connection.
   */
  @Volatile private var agentStepsJob: Job? = null

  /** The listener for the steps of background subagents; null when no connection is open. For tests. */
  internal fun agentStepsListener(): Job? = agentStepsJob

  /** The mode of the agent's own that the last notice about an unpicked mode between turns was written for. */
  @Volatile private var lastMismatch: String? = null

  /** Guards [counting] and [countAgain]. */
  private val countState = Any()

  /** Whether a count of the changed lines runs. */
  private var counting = false

  /** Whether a turn ended while that count ran: the thread is counted once more when it is over. */
  private var countAgain = false

  /** The snapshot that is being taken after a turn. Whatever needs the folder as that turn left it waits for it. */
  @Volatile private var afterSnapshot: Job? = null

  /** The looks at the folder of a review, before and after what each message set going. Used by [snapshotBefore] and [snapshotAfter], one after the other. */
  private val reviewLooks = ReviewLooks(threadId, store, checkpoints)

  init {
    // j3 was closed before it could look at the folder after a message of this review: said before anything else is looked at.
    if (store.get(threadId)?.lookDue != null) afterSnapshot = scope.launch(Dispatchers.IO) { reviewLooks.closedMeanwhile() }
  }

  /** Waits for the end of the work that a message of a review left in the background. */
  @Volatile private var lookLater: Job? = null

  /** How long the snapshot before a turn may take. A turn whose snapshot takes longer goes on without one. */
  internal var snapshotLimitMs = 60_000L

  /** Whether the current connection picked up the thread's earlier agent session. */
  @Volatile private var resumed = false

  /**
   * [turn] is the number of the turn the request came in. [content] is what the user reads of the request, and
   * [revision] its version: one more each time [content] changes while the request is open.
   */
  private class OpenPermission(
    val requestId: String, val request: PermissionRequest, val turn: Long, val content: j3.threads.RequestContent, val revision: Int = 0,
    /** What the project's rules and j3's allow rules said of the request when it came: a mode that changes later is judged with it. */
    val verdict: j3.permissions.rules.RuleVerdict = j3.permissions.rules.RuleVerdict.None,
    /** The command as the agent gave it, unmasked: matched against the rules, and against what its tool call says later. Never stored. */
    val command: String? = null,
  )

  /** Open permission requests of the running turn, by transcript key. */
  private val openPermissions = ConcurrentHashMap<String, OpenPermission>()

  /** Open questions of the running turn: transcript key to the agent's request id. */
  private val openQuestions = ConcurrentHashMap<String, String>()

  /**
   * Held while a question is opened, answered or closed, and while an approval is given, the message to the agent
   * included. An answer is therefore wholly before a Stop or a close, and reaches the agent, or wholly after it, and
   * is refused.
   */
  private val answerGate = Mutex()

  /** Held while the thread's mode is read to decide on it, or written. Never held across a call to the agent. */
  private val modeLock = Mutex()

  /**
   * Held for the whole of `Answer and build` ([answerAndBuild]), and while a mode the user picks is written, and
   * while an answer of the user's to a question goes: each is wholly before or wholly after a build. A pick does not
   * hold it while the agent is told the mode. Taken first, before every other lock here, and by nothing that the
   * agent sets off.
   */
  private val selectionOrder = Mutex()

  /** For how long `Answer and build` waits for the agent to say whether it took the mode. After that it counts as refused. */
  internal var buildSwitchWaitMs = 30_000L

  private val _buildRefused = MutableStateFlow<BuildRefused?>(null)

  /** The question that `Answer and build` did not answer, and the line that says so on its card. Null once it is answered, closed or tried again. */
  val buildRefused: StateFlow<BuildRefused?> = _buildRefused

  /** Counts the writes of the thread's mode. Read and changed under [modeLock]. */
  private var modeRevision = 0L

  /** Held while the agent is told the thread's mode: one call at a time, so the last call carries the newest mode. */
  private val agentModeOrder = Mutex()

  /** A mode written for a plan answer that the agent does not have yet: what the thread had before, and the write's revision. */
  private class ProvisionalMode(
    val revision: Long, val mode: PermissionMode, val modeBeforePlan: PermissionMode?,
    /** Nothing was written: a mode the user picked after the plan answer was kept, and there is nothing to take back. */
    val kept: Boolean = false,
  )

  /** For tests: whether a Stop is asked for and not yet used up by the next turn. */
  internal val stopIsRequested: Boolean get() = stopRequested

  /** For tests: whether the session has an agent connection it talks to. */
  internal val connected: Boolean get() = connection != null

  private val _queued = MutableStateFlow<List<QueuedMessage>>(emptyList())

  /** Follow-up messages waiting for the running turn to end. Kept in memory only. */
  val queued: StateFlow<List<QueuedMessage>> = _queued

  private val _queue = MutableStateFlow(QueueView())

  /** The same messages, with what holds them. */
  val queue: StateFlow<QueueView> = _queue

  private class NotesApproval(val prompt: Long, val mode: PermissionMode) {
    val key = "notes-${UUID.randomUUID()}"
    val answer = CompletableDeferred<String?>()
  }

  @Volatile private var pendingNotes: NotesApproval? = null

  /** The question "run this repository's setup scripts?" while it is waiting for an answer: its transcript key and the answer. */
  @Volatile private var pendingSetup: Pair<String, CompletableDeferred<String?>>? = null

  /** Who sent a message that waits. Only the user's own carries a conversation that is due. */
  private enum class MessageOrigin {
    USER,

    /** The agent of another thread. */
    THREAD,

    /** j3's note about another thread. */
    NOTE,

    /** The message of a Stop to the agent. */
    CONTROL,

    /** j3, for a thread that goes on by itself when a limit resets. */
    AUTO,
  }

  /** A message waiting for its turn, with what to do at the moment it is handed to the agent. */
  private class Pending(
    var message: QueuedMessage, val onAccepted: () -> Unit, val onDropped: () -> Unit = {},
    /** Handed in while nothing was running: it starts at once and is never shown as waiting. */
    var immediate: Boolean = false,
    /** Called once if a message that was to start at once ends up waiting after all. */
    val onWaiting: () -> Unit = {},
    /** Asked about the thread in the step that marks it as working: false, and the message is dropped unsent and unrecorded. */
    val onlyIf: ((j3.threads.J3Thread) -> Boolean)? = null,
    /**
     * Called with the reason when the message was to start the thread or an agent that the user changed to, and that
     * did not start: see [startProblem] and [switchProblem]. The message is the sender's again. Null for a sender
     * that takes nothing back: its message waits in the queue then.
     */
    val onNotStarted: ((String) -> Unit)? = null,
    /** Called each time the message goes back to the queue unsent: a thread settled meanwhile, an attachment gone. */
    val onHeld: () -> Unit = {},
    val origin: MessageOrigin = MessageOrigin.USER,
    /**
     * The user pressed, and it started at once. False for a message that was put behind a turn, came from another
     * thread, or fell back from steering, and from then on: it belongs to the queue, also at a second try. Guarded by the gate.
     */
    var sentNow: Boolean = false,
  ) {
    /** The number of the last turn that the message did not get into: j3 does not try that turn again by itself. Guarded by the gate. */
    var refusedIn = 0L

    /** A Stop took the message back before it went: it waits, and what waits behind it, until the user acts again. Guarded by the gate. */
    var takenBack = false

    /**
     * The number of the segment whose agent the user gave this message to, with a press or by typing it for that
     * agent. Only such a message starts an agent that has taken none yet. Guarded by the gate.
     */
    var releasedFor: Int? = null

    /** The user typed it after they confirmed a change of agent, in the reservation of this number: it is for the new agent. Guarded by the gate. */
    var duringSwitch: Long? = null

    /** The turn into which the user steered this message while an answer waited; 0 for any other. Guarded by [gate]. */
    var steerTurn: Long = 0L

    /** The Stop of its own sender after which it came, by number, while the stopped turn was not over; 0 for none. Guarded by [gate]. */
    var afterStarterStop: Int = 0

    /** True while this message is kept on disk so a close or abrupt kill restores it to the message box. Guarded by [gate]. */
    var heldOnDisk: Boolean = false

    /** [closes] count when [heldOnDisk] was set: a [close] hands this record over to the next start. Guarded by [gate]. */
    var heldAtClose: Int = 0

    /** No longer about to start: waiting like any other. Call under the gate; run the result outside it. */
    fun nowWaiting(): () -> Unit {
      if (!immediate) return {}
      immediate = false
      sentNow = false
      return onWaiting
    }
  }

  /**
   * Whether [thread] takes a message at the moment of sending. A thread that is gone takes none, and neither does
   * a settled one: the user opens it again first. Every sender goes through [submit], so this is the one check.
   */
  private fun takesMessage(thread: j3.threads.J3Thread?): Boolean = thread != null && thread.state != ThreadState.SETTLED

  /** What [submit] did with a message: [waiting] is true when a turn was running and the message was put behind it. */
  class Submitted(val message: QueuedMessage, val waiting: Boolean)

  // Everything about "which message runs next" is decided under [gate], by one worker at a time. Before this, sending,
  // queueing and send-now each started turns on their own, and their overlaps lost messages or sent them twice.
  private val gate = Any()
  private val pending = ArrayDeque<Pending>()
  private var workerActive = false
  /** Set by send-now: the next selection goes ahead although the running turn was stopped to make room for it. */
  private var preempt = false

  /** The message that [preempt] is about. Guarded by [gate]. */
  private var pressed: Pending? = null
  /** Counts turns, so a stop meant for one turn is not applied to the next. */
  @Volatile private var turnNumber = 0L
  /** Names the worker that holds [workerActive], so a late release cannot take the claim away from a newer worker. */
  private var workerToken = 0L
  /**
   * The reservation of a change of agent, from the moment the user confirmed it until it is over; null when none is
   * under way. While it is set nobody picks a message, gives one to a running turn or starts a worker, and no claim
   * is given: the old agent gets nothing more. Guarded by [gate].
   */
  private var switching: Long? = null

  /**
   * The thread is on its way into the agent's own terminal program: from the press until the visit is noted with it, or given up.
   * What it holds is what a change of agent holds. Guarded by [gate].
   */
  private var leaving = false

  /** Whether nobody picks a message or starts a worker now: the agent changes, or the thread is in a terminal ([j3.threads.away]). Call under [gate]. */
  private val heldAll: Boolean get() = switching != null || leaving || store.get(threadId)?.away == true

  /** The number of the turn that the last reservation found; -1 for none. Guarded by [gate]. */
  private var switchedIn = -1L

  /** Counts the reservations. Guarded by [gate]. */
  private var reservations = 0L

  /** The number of the last change of agent that was made. Guarded by [gate]. */
  private var lastChange = -1L

  /** Whether the agent still has to get the conversation: a message that is steered cannot carry it, and waits for a turn. */
  private fun conversationDue(): Boolean = store.get(threadId)?.handoffDue == true

  /**
   * The segment that runs when its agent has taken no message yet: only the user's own message starts it. Null for
   * any other. Reads the thread from the store's map, which takes no lock.
   */
  private fun openingSegment(): Int? = store.get(threadId)?.takeIf { it.opening }?.segment

  /**
   * The place in [pending] of the message that goes next; -1 when none may. Call under [gate].
   *
   * An agent that has taken no message yet gets one that the user gave to it. Later a message that another thread's
   * agent sent for an agent before is passed over: it does not hold up those behind it.
   */
  private fun nextToGo(): Int {
    if (heldAll) return -1
    openingSegment()?.let { opens -> return pending.indexOfFirst { it.origin == MessageOrigin.USER && it.releasedFor == opens } }
    val at = pending.indexOfFirst { !forAnother(it) && !heldForWord(it) }
    return if (at >= 0 && pending[at].takenBack) -1 else at
  }

  /** Whether [message] starts no turn before a word of the user, as [j3.threads.AUTO_CONTINUE_LIMIT] turns in a row went without one. */
  private fun heldByCount(message: Pending): Boolean =
    withoutUser(message) && (store.get(threadId)?.autoContinueCount ?: 0) >= j3.threads.AUTO_CONTINUE_LIMIT

  /** Whether [message] of another thread starts no turn, as the user stopped this one and did not go on since. */
  private fun heldByStop(message: Pending): Boolean =
    (message.origin == MessageOrigin.THREAD || (message.origin == MessageOrigin.NOTE && !message.message.durable)) && store.get(threadId)?.userStopped == true

  /** Whether [message] waits for a word of the user: after a Stop, or as too many turns went without one. */
  private fun heldForWord(message: Pending): Boolean = heldByStop(message) || heldByCount(message)

  /** The Stop, by its number ([stops]), that the thread made which started this one; 0 for none. Guarded by [gate]. */
  private var starterStop = 0

  /** Whether [message] came after the Stop of the thread that wrote it, and before the stopped turn was over: it starts the thread again. Call under [gate]. */
  private fun startsAgain(message: Pending): Boolean =
    message.afterStarterStop != 0 && message.afterStarterStop == stops && starterStop == stops && !message.takenBack && !forAnother(message) && !heldForWord(message)

  /** Whether a turn of [message] alone is one without a word of the user: another thread wrote it, or j3 by itself. What the user arranged for a time is theirs. */
  private fun withoutUser(message: Pending): Boolean =
    (message.origin == MessageOrigin.THREAD || message.origin == MessageOrigin.NOTE) && !pressedByUser(message.message)

  /** Whether [message] is what j3 sends for a press of the user. */
  private fun pressedByUser(message: QueuedMessage): Boolean =
    message.durable && store.get(threadId)?.durableMessages.orEmpty().any { it.id in message.durableIds && it.kind == j3.threads.DurableKind.USER_PRESSED }

  /** Notes with the thread whether a message of another thread is held by the count: `Continue` is offered for it. Not under [gate]. */
  private fun noteThreadsHeld() {
    val held = synchronized(gate) { !workerActive && pending.any { it.message.from != null && !it.message.durable && !forAnother(it) && heldByCount(it) } }
    if (store.get(threadId)?.let { it.threadsHeld != held } == true) store.note(threadId) { it.copy(threadsHeld = held) }
  }

  /** Whether [message] was meant for an agent that this thread had before. */
  private fun forAnother(message: Pending): Boolean {
    val meant = message.message.approvedFor ?: return false
    return meant != identityNow()
  }

  /** Which program the agent of the thread is now, as the settings have it. Takes no lock. */
  private fun identityNow(): j3.threads.AgentIdentity {
    val id = store.get(threadId)?.agentId ?: agent.id
    return identityOf(agentNow(id) ?: agent).copy(id = id)
  }

  /** Which program answers in the session: the settings can have another one since ([identityNow]). */
  private fun identityOfRunning(): j3.threads.AgentIdentity = identityOf(agent).copy(id = store.get(threadId)?.agentId ?: agent.id)

  /** Whether the program of the agent is being updated or installed now. */
  private fun agentChanges(): Boolean = j3.agents.gateId(store.get(threadId)?.agentId ?: agent.id) in j3.agents.AGENT_GATE.changing.value

  /** How many messages of other threads are being saved and delivered ([whileAgentIs]). Guarded by [gate]. */
  private var receiving = 0

  /** The agent for which the message that this thread delivers was approved: the settings can change meanwhile. */
  private val receivedFor = ThreadLocal<j3.threads.AgentIdentity>()

  /**
   * Runs [give] while the thread is sure to keep the agent [agent]: one message of another thread, approved for it, is
   * saved and delivered. Null, and nothing run, when the thread has another agent or is being given one. A change of
   * agent waits for it. No lock is held meanwhile.
   */
  internal fun <T> whileAgentIs(agent: j3.threads.AgentIdentity, give: () -> T): j3.talk.Deliverer.Held<T>? {
    synchronized(gate) {
      if (switching != null || identityNow() != agent) return null
      receiving++
    }
    try {
      receivedFor.set(agent)
      return j3.talk.Deliverer.Held(give())
    }
    finally {
      receivedFor.remove()
      synchronized(gate) { receiving-- }
    }
  }

  /**
   * The user gives the message [id] of another thread's agent, which was meant for an agent before, to the one that
   * the thread has now; nothing when that is not the one that the user saw ([seen]). It starts no agent that has taken nothing yet: it goes after the user's own message.
   */
  fun sendTo(id: String, seen: j3.threads.AgentIdentity? = null) {
    // The press is a word of the user.
    if (synchronized(gate) { pending.any { it.message.id == id && heldByStop(it) } }) store.note(threadId) { j3.threads.resetAutoContinueOnUserAction(it) }
    val token = synchronized(gate) {
      // Read once: the settings can change at any moment, and the word was for the agent that is compared.
      val now = identityNow()
      if (retired || heldAll || (seen != null && seen != now)) return
      val index = pending.indexOfFirst { it.message.id == id && it.message.from != null }
      if (index < 0) return
      val next = pending[index]
      next.message = next.message.copy(approvedFor = now)
      next.takenBack = false
      publishQueued()
      if (openingSegment() != null || workerActive) return
      // Said for this one: it goes before what else waits.
      pending.removeAt(index)
      pending.addFirst(next)
      claim()
    }
    launchWorker(token)
  }

  /**
   * Reserves the session for a change of agent that the user confirmed: from here on no message reaches the agent
   * that runs. The number of the reservation; null when one is under way or the thread is being deleted. It only
   * reserves, in one step with every claim and pick: it stops nothing and waits for nothing. Ends with [endSwitch].
   */
  internal fun beginSwitch(): Long? = synchronized(gate) { reserveSwitch() }.also { tellDropped() }

  /** The messages of j3's own that a reservation took out of the queue, until their senders are told. Guarded by [gate]. */
  private val droppedOwn = ArrayList<Pending>()

  /** Tells the senders of [droppedOwn]: a Stop that waited to ask the old agent goes back to what it was. Outside the locks. */
  private fun tellDropped() {
    val dropped = synchronized(gate) { ArrayList(droppedOwn).also { droppedOwn.clear() } }
    for (message in dropped) try { message.onDropped() } catch (_: Exception) {}
  }

  /** The step of [beginSwitch] itself. Call under [gate], and [tellDropped] after it. */
  private fun reserveSwitch(): Long? {
    if (heldAll || retired) return null
    // The turn that starts, or runs: when its message has not gone, it is taken back whatever becomes of the change.
    switchedIn = if (workerActive) turnNumber else -1
    // What j3 itself had to say was for the agent that is left.
    val own = pending.filter { it.origin == MessageOrigin.CONTROL || it.origin == MessageOrigin.AUTO }
    pending.removeAll(own)
    // One that a Stop had to close a moment ago can still run, too.
    closings += letGo.filter { it !in closings && !hasEnded(it) }
    droppedOwn += own
    return (++reservations).also {
      switching = it
      endOffers()
      publishQueued()
    }
  }

  /**
   * Ends the [reservation]. With [changed] the thread has its new agent: what the user typed meanwhile starts it. Else
   * the messages wait for the user, as after a Stop. A turn that the agent opened by itself is taken then.
   */
  internal fun endSwitch(reservation: Long, changed: Boolean) {
    var held = true
    val token = synchronized(gate) {
      if (switching != reservation) return
      switching = null
      // Given up: a press from before this moment was for an agent that the user does not get. It is counted as a change.
      if (changed) lastChange = reservation else reservations++
      val segment = store.get(threadId)?.segment
      for (message in pending) {
        // An agent that has taken nothing yet starts with what the user gives to it, and the rest follows. After a return
        // nothing else holds what waited: it was not sent when the agent changed, and is not sent by the way back.
        if (changed) message.takenBack = openingSegment() == null && message.duringSwitch != reservation
        if (message.duringSwitch != reservation) continue
        if (changed) message.releasedFor = segment else message.takenBack = true
        message.duringSwitch = null
      }
      leftBy = null
      publishHold()
      if (retired || workerActive) return
      if (changed && nextToGo() >= 0) held = false
      else if (!ownDue && ownAside.isEmpty()) return
      claim()
    }
    launchWorker(token, held)
  }

  /**
   * The own turns that a turn of a prompt took from the connection and did not read. Each has its connection.
   * Such a turn is open, or it started after the prompt. The worker runs them first. Guarded by [gate].
   */
  private val ownAside = ArrayDeque<Pair<AgentConnection, OwnTurn>>()

  /**
   * Set while the agent is asked to take a message that left the queue ([giveToTurn]). The message can come back as
   * the first one, so no next message is picked meanwhile. Completed when the message has its place. Guarded by [gate].
   */
  private var giving: CompletableDeferred<Unit>? = null

  /** The pending entry currently handed to [giveToTurn], until accepted or returned. Guarded by [gate]. */
  private var givingPending: Pending? = null

  /** The pending entries currently in [runTurn], until accepted, held back, or dropped. Guarded by [gate]. */
  private var runningBatch: List<Pending> = emptyList()

  /** True while [close] is running: prevents [workingIfNothingIsOpen] from steering into the closing connection or clearing held messages on disk. */
  @Volatile private var closing = false

  /** Whether the running turn waits for the user to answer a plan, an approval, a question, or setup/notes. */
  private fun waitingForUser(): Boolean =
    openPermissions.isNotEmpty() || openQuestions.isNotEmpty() || pendingSetup != null || pendingNotes != null

  /** Ids of held steered messages still owned live by this session (not yet closed). */
  internal fun heldOnDiskIds(): Set<String> = synchronized(gate) {
    val mark = closes.get()
    if (closing) emptySet()
    else (runningBatch + listOfNotNull(givingPending) + pending).filter { it.heldOnDisk && it.heldAtClose == mark }.mapTo(HashSet()) { it.message.id }
  }

  /** The messages of other threads that an earlier run of j3 left, until [takeUpWaiting]. Read once. */
  private val leftWaiting: List<j3.threads.WaitingMessage> by lazy { j3.threads.ThreadWaitingMessages.read(store, threadId) }
  @Volatile private var tookUpWaiting = false

  /** One write of what waits at a time, of both files, each with what waits then. A close holds it, so that none is under way when it begins. */
  private val waitingWrites = Any()

  /** Whether a Stop keeps [message], a message of another thread, for the user. Not one with which the starter goes on after its own Stop. Call under [gate]. */
  private fun heldByUser(message: Pending): Boolean =
    !startsAgain(message) && (message.takenBack || stopRequested || leftBy == QueueHold.STOPPED || heldByStop(message))

  /** How often what the files hold changed, and up to which change both are written. Guarded by [gate]. */
  private var diskChanges = 0L
  private var diskWritten = 0L

  /** What waits changed since it was written to disk. A close writes it before it ends. Call under [gate]. */
  private val diskDue: Boolean get() = diskWritten != diskChanges

  /** The messages of other threads on disk that a Stop holds, as they were written last. Guarded by [gate]. */
  private var heldWritten: Set<String> = emptySet()

  /**
   * Has each message that waits kept on disk: the user's own go back into the box after a restart, those of other threads go out. Not what
   * j3 itself says, which is kept elsewhere, and not the result of a card, which its card keeps. Call under [gate].
   */
  private fun keepWaiting() {
    if (closing || threadDeleted) return
    var changed = false
    for (each in pending) if (!each.heldOnDisk && !each.immediate && !each.message.durable && each.message.runCard == null &&
                              (each.origin == MessageOrigin.USER || each.origin == MessageOrigin.THREAD)) {
      each.heldOnDisk = true
      changed = true
    }
    val held = pending.filter { it.origin == MessageOrigin.THREAD && it.heldOnDisk && heldByUser(it) }.mapTo(HashSet()) { it.message.id }
    if (!changed && held == heldWritten) return
    heldWritten = held
    for (each in pending) if (each.heldOnDisk) each.heldAtClose = closes.get()
    diskChanges++
    scope.launch(Dispatchers.IO) { syncHeldOnDisk() }
  }

  /** The messages of other threads that an earlier run of j3 left: they wait again with their ids, or go out. [onGone]: this one cannot. */
  internal fun takeUpWaiting(onGone: (j3.threads.WaitingMessage) -> Unit, now: (j3.threads.WaitingMessage) -> j3.talk.ThreadFacts?) {
    try {
      for (left in leftWaiting) {
        val from = now(left) ?: j3.talk.ThreadFacts(left.fromId, left.fromTitle, left.fromAgent, left.fromProject, ThreadState.IDLE, null, false)
        submit(Message(left.text), onAccepted = {}, onDropped = { onGone(left) }, from = from, left = left)
      }
    }
    finally {
      synchronized(gate) {
        tookUpWaiting = true
        if (leftWaiting.isNotEmpty()) diskChanges++
      }
      if (leftWaiting.isNotEmpty()) syncHeldOnDisk()
    }
  }

  /** A seam for tests: runs after the file of other threads' messages was written, and before that of the user's. */
  @Volatile internal var betweenWrites: (() -> Unit)? = null

  /** A seam for tests: runs before a write, on the thread that does it. */
  @Volatile internal var beforeWrite: (() -> Unit)? = null

  /** Writes the messages that wait to disk ([keepWaiting]). Never called under [gate]. */
  private fun syncHeldOnDisk() {
    beforeWrite?.invoke()
    val left = leftWaiting
    synchronized(waitingWrites) {
      // Nothing new: another write or a close was faster. After a close what waited belongs to the next session, and must stay in the files.
      val changes = synchronized(gate) { if (diskDue) diskChanges else null } ?: return
      // Taken before the file's own lock and the store's, which are never asked for under [gate].
      val waiting = synchronized(gate) {
        val mark = closes.get()
        if (closing || threadDeleted) null
        else {
          val mine = (runningBatch + listOfNotNull(givingPending) + pending).distinct().filter { it.heldOnDisk && it.heldAtClose == mark && it.origin == MessageOrigin.THREAD }.mapNotNull { each ->
            val from = each.message.from ?: return@mapNotNull null
            j3.threads.WaitingMessage(each.message.id, each.message.text, from.id, from.title, from.agent, from.project, each.message.queuedAt, approvedFor = each.message.approvedFor, held = heldByUser(each))
          }
          // What was not taken up yet stays in the file.
          if (tookUpWaiting) mine else left.filter { old -> mine.none { it.id == old.id } } + mine
        }
      }
      val othersWritten = waiting == null || j3.threads.ThreadWaitingMessages.change(store, threadId) { waiting }
      betweenWrites?.invoke()
      val written = HeldSteers.shared.sync(store, threadId) {
        synchronized(gate) {
          val mark = closes.get()
          if (closing || threadDeleted) null
          else (runningBatch + listOfNotNull(givingPending) + pending).distinct().filter { it.heldOnDisk && it.heldAtClose == mark && it.message.from == null }.map { it.message.toHeldSteer() }
        }
      }
      // Only now: a close that comes before this writes again. So does the next write, when the disk refused one of the files.
      if (written && othersWritten) synchronized(gate) { diskWritten = maxOf(diskWritten, changes) }
    }
  }

  /** The messages that wait were held for the user when the running turn was picked. Guarded by [gate]. */
  private var heldForUser = false

  /** A message of j3's own went before messages that were held for the user: they stay held, until the user sends one. Guarded by [gate]. */
  private var behindOwn = false

  /** When the agent itself last wrote something in the running turn, as [System.nanoTime] gives it. Null before its first word. */
  @Volatile private var agentSpokeAt: Long? = null

  /** The number of the turn that only subagents hold open now, as the last look of [giveWhileHeld] found it; 0 for none. Guarded by [gate]. */
  private var heldTurn = 0L

  /** Told when a message waits: the running turn may be held by subagents only, and then takes it at once. */
  private val heldLook = Channel<Unit>(Channel.CONFLATED)

  /** How long the agent must have been quiet, in milliseconds: see [heldBySubagents]. */
  @Volatile internal var heldQuietMs = HELD_QUIET_MS

  /** How often a turn with a message that waits is looked at, in milliseconds. */
  @Volatile internal var heldPollMs = 500L

  /** A seam for tests: runs after `Send now` looked for subagents ([HeldStep.LOOKED]), after [heldSince] said yes ([HeldStep.JUDGED]), and after a message left the queue for the turn ([HeldStep.TAKEN]). */
  internal var heldStep: (suspend (HeldStep) -> Unit)? = null

  internal enum class HeldStep { LOOKED, JUDGED, TAKEN }

  /** Counts the presses of Stop, so a message that was on its way to the agent during one waits after it. Written under [gate]. */
  @Volatile private var stops = 0

  /** The agent began a session, or its context was summarised, and it was not told of j3's tools since. */
  @Volatile private var toolWordsDue = false

  /** How many Stops of the user are noted with the thread and do not count in [stops] yet. */
  private val stopping = AtomicInteger()

  /** Notes [change] with the thread. Memory has it also when the disk refuses, and the file gets it with the next one: what follows is not given up for that. */
  private fun noteAnyway(change: (j3.threads.J3Thread) -> j3.threads.J3Thread) {
    try { store.note(threadId, change) }
    catch (e: java.io.IOException) { LOG.warn("j3: a change of the thread $threadId is not on disk yet (${e.javaClass.simpleName})") }
  }

  /** [stops] as it was when the user last let the agent go on, with a message or with `Continue`. Guarded by [gate]. */
  private var goneOnAfter = -1

  /**
   * Set when the agent opened a turn by itself while the session was claimed. Cleared when a worker asks the
   * connection and finds no such turn. Guarded by [gate].
   */
  private var ownDue = false

  /**
   * Held while the next turn is picked and while a turn is being cancelled. A cancel decided for turn N therefore
   * either reaches the agent before turn N+1 is picked, or finds the number changed and does nothing; it can never
   * land on N+1.
   */
  private val transition = Mutex()

  /** How long the agent may take to say what it did with a steered message. */
  internal var steerTimeoutMs = 15_000L

  /**
   * How often a turn of a prompt looks for an own turn that its prompt took over, in milliseconds. It looks only
   * until the prompt gives its first event.
   */
  internal var ownTakeOverMs = 100L

  /** How long a cancel may take before the agent is given up on. */
  internal var cancelTimeoutMs = 5_000L

  /** The last turn whose agent sent an end. The worker can still be saving its reply. Guarded by [gate]. */
  @Volatile private var agentEndedTurn = 0L

  /** Browser calls are valid only during a prompt. Setup and background turns have no access. */
  @Volatile private var browserPrompt: Long? = null
  internal val browserTurn: Long? get() = synchronized(gate) {
    browserPrompt?.takeIf { it == turnNumber && agentEndedTurn != it && !retired && !stopRequested && running.get() }
  }

  /** Check a captured prompt under the transcript lock without acquiring the session gate. */
  internal fun acceptsDecision(prompt: Long): Boolean =
    browserPrompt == prompt && turnNumber == prompt && agentEndedTurn != prompt && !retired && !stopRequested && running.get()

  /** The prompt whose connection we closed after Stop timed out. Guarded by [gate]. */
  private var forcedStopTurn = 0L

  /** How long a count of the changed lines may take. A count that takes longer is stopped and leaves no numbers. */
  internal var countLimitMs = 20_000L

  private val _startProblem = MutableStateFlow<String?>(null)

  /**
   * Why the first message of the thread did not start it; null when there is nothing to say. The message was not
   * recorded and went back to its sender. Gone with the next turn, and with [forgetStartProblem].
   */
  val startProblem: StateFlow<String?> = _startProblem

  private val _switchProblem = MutableStateFlow<SwitchProblem?>(null)

  /**
   * Why the agent that the user changed to took no message; null when there is nothing to say. The message went back
   * to its sender. Gone with the next turn and with the next change of agent.
   */
  val switchProblem: StateFlow<SwitchProblem?> = _switchProblem

  /** The user changed where the thread works: what was said about the start that failed is over. */
  fun forgetStartProblem() {
    _startProblem.value = null
  }

  /** A seam for tests: runs in an answer after it took its request, and before it writes a mode or calls the agent. */
  internal var afterClaim: (suspend () -> Unit)? = null

  /** A seam for tests: runs in the worker when a turn is over, before it is marked as no longer running. */
  internal var beforeTurnEnds: (() -> Unit)? = null

  /** A seam for tests: runs in [stopRunningTurn] after it saw a turn that runs, before it marks the Stop. */
  internal var stopSawRunning: (() -> Unit)? = null

  /** A seam for tests and dev runs: told the text of each message as it goes to the agent. */
  internal var sentToAgent: ((String) -> Unit)? = null

  /** A seam for tests: a turn that the agent opens by itself starts no worker, as when the change of agent comes first. */
  @Volatile internal var ownSignalsHeldForTest = false

  /** A seam for tests: what [connection] says after its collectors were let go, as one of them could still be under way with it. */
  internal suspend fun heardForTest(connection: AgentConnection, said: Any) {
    if (said is AgentEvent.ModeChanged) modeAnnouncedBetweenTurns(connection, said.modeId)
    if (said is j3.agents.ModelsListed) modelsListed(connection, said)
    if (said is AgentEvent.ToolCallStarted) lateStep(connection, said)
    if (said is Unit) ownTurnOpened(connection)
  }

  /** For tests: how many steps wait for the start of their subagent. */
  internal fun earlyStepsForTest(): Int = synchronized(transcriptOrder) { agentStepsEarly.size }

  /** For tests: [whileIdle]. */
  internal suspend fun whileIdleForTest(block: suspend () -> Unit) { whileIdle { block() } }

  /** For tests: the last work of the thread ended now, and its Done waits. */
  internal fun waitDoneForTest() = synchronized(transcriptOrder) {
    _liveWork.value = _liveWork.value.copy(pendingDone = 1)
    awaitDone(1, ++doneWaits)
  }

  /** The seams for tests of a handover and of a change of agent. */
  internal val switchSeams = SwitchSeams()

  /** For tests: called at each step of a start for a new version. */
  @Volatile internal var restartStep: (suspend (RestartStep) -> Unit)? = null

  /** A seam for tests: runs in the worker after a turn is completely over and before the next message is picked. */
  internal var betweenTurns: (suspend () -> Unit)? = null

  /** A seam for tests: runs when a steered message, or one of `Send now`, is looked at, a moment after its press. */
  internal var steerPicked: (suspend () -> Unit)? = null

  /** A seam for tests: runs in the worker after it picked an own turn and before it reads that turn. */
  internal var ownPicked: (suspend () -> Unit)? = null

  /** A seam for tests: runs under [gate] when a started agent passed its checks and is about to be published. */
  internal var publishing: (() -> Unit)? = null

  /**
   * Runs [block] if this session has not been used yet and is not about to be: nothing running, nothing waiting,
   * nothing being delivered, no agent started. A message sent meanwhile waits until [block] is over, so what [block] changes about the thread is
   * what that message finds. Null when the session is in use.
   */
  fun <T> whileUnused(block: () -> T): T? = synchronized(gate) {
    if (workerActive || pending.isNotEmpty() || connection != null || receiving > 0 || heldAll) null else block()
  }

  /**
   * Makes [definition] the agent of this thread. Only for a thread that has not talked to an agent yet; false, and
   * nothing changes, for any other.
   */
  fun useAgent(definition: AgentDefinition): Boolean = whileUnused {
    val thread = store.get(threadId)
    if (thread == null || thread.sessionId != null || store.transcript(threadId).any { it is TranscriptItem.UserMessage }) false
    else {
      takeAgent(definition)
      // What was said was about the agent before.
      _switchProblem.value = null
      true
    }
  } ?: false

  /** The name of the agent [now] of [thread] when the user confirmed another program under its id for this segment; else null. */
  private fun changedTarget(thread: j3.threads.J3Thread, now: AgentDefinition?): String? =
    now?.name?.takeIf { thread.openingAs != null && identityOf(now) != thread.openingAs }

  /** Why a message that was approved for [approvedFor] does not go to the agent [now], which is another one; else null. */
  private fun changedSince(approvedFor: j3.threads.AgentIdentity?, now: AgentDefinition): Unstarted? =
    // By the id that the thread has, as [identityNow]: the settings can lead it to an agent of another id.
    if (approvedFor == null || identityOf(now).copy(id = approvedFor.id) == approvedFor) null else Unstarted(switchWord("start.approved", now.name))

  /** The id that a sign-in notice of this moment names: for an agent the user added that is a catalogue agent, that agent's. */
  private fun askingAgent(): String? = store.get(threadId)?.agentId?.let { agentNow(it)?.id ?: it }

  /** The agent [id] as the settings have it now; null for one that is gone. */
  private fun agentNow(id: String): AgentDefinition? = if (currentAgent != null) currentAgent.invoke(id) else agent.takeIf { it.id == id }

  /** What the question before a change to [to] says now; null when the thread is gone or the change is refused. Reads files: not for the UI thread. */
  internal suspend fun switchSeen(to: AgentDefinition): SwitchSeen? = (looked(to) as? Looked.Seen)?.seen

  /** [switchSeen], or why the change is refused; null when the thread is gone. */
  internal suspend fun switchLook(to: AgentDefinition): Pair<SwitchSeen?, SwitchResult.Refused?>? = when (val look = looked(to)) {
    is Looked.Seen -> look.seen to null
    is Looked.No -> if (store.get(threadId) == null) null else null to (look.result as? SwitchResult.Refused)
  }

  private sealed interface Looked {
    class Seen(val seen: SwitchSeen) : Looked
    class No(val result: SwitchResult) : Looked
  }

  private suspend fun looked(to: AgentDefinition): Looked = withContext(Dispatchers.IO) {
    val thread = store.get(threadId)
    if (thread == null || !takesAgent(thread)) return@withContext Looked.No(SwitchResult.Refused(closedWhy()))
    val known = try { knownModels?.modesOf(to.id, to.custom?.command) } catch (e: Exception) { rethrowControlFlowException(e); null }
    val fit = when (val fit = switchFit(thread, to, known)) {
      is SwitchFit.Refused -> return@withContext Looked.No(SwitchResult.Refused(fit.reason))
      is SwitchFit.Fits -> fit
    }
    val visible = visibleItems(store.transcript(threadId))
    val mask = handoffMask(talk.secretsOf(threadId))
    val goes = switchText(visible, mask)
    // As the next message will find it: a thread that is gone gives nothing, and its notes come with its conversation.
    val other = readContinued()?.takeIf { !it.gone }
    val sent = SwitchSent(goes != null, goes?.omitted == true, goes?.hasFirst == true, goes?.hasPlan == true,
                          notes = namesNotes(visible) || other?.context?.bringsNotes == true, continues = other?.id, continuesTitle = other?.title,
                          terminal = goes != null && visible.any { it is TranscriptItem.Visit })
    synchronized(transcriptOrder) {
      val live = _liveWork.value.live
      val work = live.associate { SwitchWork(it.owner.connection, it.key) to it.canSignal }
      val commands = live.filter { it.kind == LiveKind.COMMAND }.map { SwitchCommand(shortCommand(mask(it.command.ifBlank { it.label })), it.canSignal) }
      Looked.Seen(SwitchSeen(thread.segment, identityOf(to), fit.mode, synchronized(gate) { replyNow() }, work, sent, cutsNow(),
                             live.count { it.kind == LiveKind.SUBAGENT }, commands, fit.note))
    }
  }

  /** The keys of the rewinds that stand in the thread. */
  private fun cutsNow(): Set<String> = store.transcript(threadId).filterIsInstance<TranscriptItem.Cut>().mapTo(HashSet()) { it.key }

  /** The number of the turn that runs, or that starts now; null for none. Call under [gate]. */
  private fun replyNow(): Long? = turnNumber.takeIf { workerActive && running.get() }

  /** Why the thread takes no other agent now, for the user. */
  private fun closedWhy(): String {
    val thread = store.get(threadId)
    return switchWord(when {
      thread == null || synchronized(gate) { retired } -> "closed.deleted"
      thread.archivedAt != null -> "closed.archived"
      thread.state == ThreadState.SETTLED -> "closed.settled"
      thread.away -> "closed.terminal"
      else -> "fit.closed"
    })
  }

  /** Why there is no way back to an agent before, for the user. */
  private fun noWayBack(): String {
    val thread = store.get(threadId)?.takeIf(::takesAgent) ?: return closedWhy()
    val last = thread.segments.lastOrNull { it.agent.id != thread.agentId } ?: return switchWord("back.none", agent.name)
    return switchWord("back.taken", agent.name, last.agentName)
  }

  /** Whether another agent can be put on [thread] at all: not on one that is settled, archived or in the terminal. */
  private fun takesAgent(thread: j3.threads.J3Thread): Boolean = thread.state != ThreadState.SETTLED && thread.archivedAt == null && !thread.away

  /** Whether a new agent finds more in the notes than their empty headings. After a rewind they are kept from it. Notes that cannot be read count as notes. */
  private fun namesNotes(visible: List<TranscriptItem>): Boolean {
    if (!keepsNotes || visible.any { it is TranscriptItem.Cut }) return false
    val file = try { store.notesFile(threadId) } catch (_: Exception) { return false }
    if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return false
    val notes = j3.threads.readNotes(file) ?: return true
    return j3.threads.continuedNotes(notes) != null
  }

  /**
   * Puts the agent [to] in the place of the one that has the thread, on the word of the user, who saw [seen]. Nothing
   * is sent to it: the user's next message starts it and carries the conversation. An agent that is the way back
   * ([j3.threads.J3Thread.previous]) goes on in its own session ([switchBack]).
   *
   * Three phases, and no lock is held over a wait.
   * 1. Reserve: in one step with every claim, pick and start of a worker ([beginSwitch]). From here the old agent gets nothing.
   * 2. Wait for the worker, then sever: the connection is closed and taken out. An effect of a connection asks at its
   *    own moment whether it is still the session's, so nothing the old agent says later counts.
   * 3. Commit, under the locks of what the user can pick meanwhile, in this order: [selectionOrder], [pickOrder],
   *    [agentModeOrder], [modeLock]; then [gate] alone and the store alone. A pick lands before the change, or on the new agent.
   *
   * The other orders of the session: [transition] or [selectionOrder] then [answerGate]; [answerGate] then [modeLock];
   * [selectionOrder] then [modeLock]; [agentModeOrder] then [modeLock]; [pickOrder] then [gate]; [stopSteps],
   * [transcriptOrder], [gate]. The commit does not take [transition] or [answerGate]: an answer can hold [answerGate] and
   * wait for [modeLock]. No worker runs then, so there is nothing to cancel.
   */
  internal suspend fun switchAgent(to: AgentDefinition, seen: SwitchSeen, onReserved: () -> Unit = {}): SwitchResult = withContext(Dispatchers.IO + NonCancellable) {
    swept.join()
    val target = agentNow(to.id)
    if (target == null || identityOf(target) != seen.to) return@withContext SwitchResult.LookAgain
    val thread = store.get(threadId) ?: return@withContext SwitchResult.Refused(closedWhy())
    if (thread.agentId == target.id) return@withContext confirmedAgain(thread, target, seen, onReserved)
    val now = when (val look = looked(target)) {
      is Looked.No -> return@withContext look.result
      is Looked.Seen -> look.seen
    }
    if (!seen.covers(now)) return@withContext SwitchResult.LookAgain
    // The agent before goes on in its own session, after the same look at what the user saw.
    if (thread.previous?.agent == seen.to) return@withContext switchBack(seen = seen).also { if (it != SwitchResult.LookAgain) try { onReserved() } catch (_: Exception) {} }
    val reservation = reserve(seen) ?: return@withContext SwitchResult.LookAgain
    try { onReserved() } catch (_: Exception) {}
    change(reservation, seen) { current, from ->
      // Asked again of the thread as it is in this step: a mode that was picked meanwhile counts.
      val known = try { knownModels?.modesOf(target.id, target.custom?.command) } catch (e: Exception) { rethrowControlFlowException(e); null }
      val again = agentNow(target.id)
      when (val fit = switchFit(current, target, known)) {
        is SwitchFit.Refused -> SwitchResult.Refused(fit.reason) to null
        is SwitchFit.Fits -> if (again == null || identityOf(again) != seen.to || fit.mode != seen.mode || fit.note != seen.modeNote || current.segment != seen.segment || cutsNow() != seen.cuts) SwitchResult.LookAgain to null
                             else SwitchResult.Done to Changed(switched(current, from, target, fit.mode, talk.secretsOf(threadId)) { store.nextTitleNumber(threadId, current) }, again)
      }
    }
  }

  /** The user confirmed the agent that [thread] has already: another program stands under its id since the change, and it is the one from now on. */
  private suspend fun confirmedAgain(thread: j3.threads.J3Thread, target: AgentDefinition, seen: SwitchSeen, onReserved: () -> Unit): SwitchResult {
    if (changedTarget(thread, target) == null) return SwitchResult.Done
    val now = when (val look = looked(target)) {
      is Looked.No -> return look.result
      is Looked.Seen -> look.seen
    }
    if (!seen.covers(now)) return SwitchResult.LookAgain
    if (busy) return SwitchResult.LookAgain
    // Reserved and made as each change: no press, no old program and no command of it reaches over to the new one.
    val reservation = reserve(seen) ?: return SwitchResult.LookAgain
    try { onReserved() } catch (_: Exception) {}
    return change(reservation, seen) { current, _ ->
      val again = agentNow(target.id)
      if (current.segment != seen.segment || current.agentId != target.id || again == null || identityOf(again) != seen.to) SwitchResult.LookAgain to null
      else SwitchResult.Done to Changed(renewed(current, target, seen.mode, talk.secretsOf(threadId)) { store.nextTitleNumber(threadId, current) }, again)
    }
  }

  /**
   * Takes a change of agent back that the new agent took no message in: the agent before goes on, in its own session.
   * Asks nothing of the user. With [onlyIdle] it does nothing while a message is on its way, and with [seen] it stops only what the user saw. Refused when there is no such way, and when that agent is not set up as it was.
   */
  internal suspend fun switchBack(onlyIdle: Boolean = false, seen: SwitchSeen? = null): SwitchResult = withContext(Dispatchers.IO + NonCancellable) {
    swept.join()
    val before = store.get(threadId)?.takeIf(::takesAgent)?.previous ?: return@withContext SwitchResult.Refused(noWayBack())
    val back = agentNow(before.agent.id)
    if (back == null || identityOf(back).copy(id = before.agent.id) != before.agent) return@withContext SwitchResult.Refused(switchWord("fit.gone", before.agentName))
    // In one step with every start of a message: one that began since the user saw an idle thread is not stopped unasked.
    val reservation = (if (seen != null) reserve(seen) else synchronized(gate) { if (onlyIdle && workerActive) null else reserveSwitch() }.also { tellDropped() })
                      ?: return@withContext SwitchResult.LookAgain
    change(reservation, seen) { current, _ ->
      // The new agent took a message in this moment: there is no way back that is free any more.
      if (current.previous?.agent != before.agent) SwitchResult.LookAgain to null else SwitchResult.Done to Changed(returned(current, back), back)
    }
  }

  /** The thread after a change, and the agent it has then. */
  private class Changed(val thread: j3.threads.J3Thread, val agent: AgentDefinition)

  /** Reserves the change that the user confirmed, in one step with a last look at what runs: null when more runs than [seen] has. */
  private fun reserve(seen: SwitchSeen): Long? = synchronized(transcriptOrder) {
    val more = _liveWork.value.live.any { seen.work[SwitchWork(it.owner.connection, it.key)] != it.canSignal }
    synchronized(gate) { if (more || replyNow().let { it != null && it != seen.reply }) null else reserveSwitch() }
  }.also { tellDropped() }

  /**
   * The change under [reservation], for both directions: stops the reply and then the work that the user saw in [seen],
   * severs, and commits what [make] gives for the thread as it
   * is under the locks. The thread keeps its agent when [make] gives no thread.
   */
  private suspend fun change(reservation: Long, seen: SwitchSeen?, make: (current: j3.threads.J3Thread, from: AgentDefinition) -> Pair<SwitchResult, Changed?>): SwitchResult {
    var done = false
    try {
      // The reply first: when it does not end, the agent stays, and nothing else was stopped.
      stopForSwitch()
      if (!awaitWorker(switchWaitMs)) {
        store.append(threadId, TranscriptItem.Notice("switch-${System.nanoTime()}", switchWord("stop.failed", agent.name), isError = true))
        store.flush(threadId)
        return SwitchResult.NotStopped
      }
      // Only what the question named under Stops, and reserved before the agent closes: its end is then a stop.
      val stops = seen?.work?.filter { (work, known) -> known || isSubagent(work) }?.map { it.key.key }.orEmpty()
      val stopping = liveStop.pressDirect(stops)
      if (stopping.isNotEmpty()) synchronized(gate) { closings += Closing(agent.name, null, null, stopping) }
      // Those that listen to the old agent are cancelled with the connection, and waited for a moment. Each asks also
      // at its own effect whether the agent is still the session's.
      val listeners = listOfNotNull(announcements, proposals, listings, ownSignals, agentStepsJob, codexJob, followerStart)
      dropConnection()
      withTimeoutOrNull(ASIDE_WAIT_MS) { listeners.forEach { it.join() } }
      settleAside()
      // An agent can hold a pick for as long as it takes to answer. It is closed, so the wait is short; it has an end all the same.
      return withTimeoutOrNull(RETIRE_WAIT_MS) {
        selectionOrder.withLock { pickOrder.withLock { agentModeOrder.withLock { modeLock.withLock {
          if (synchronized(gate) { switching != reservation || retired }) return@withTimeoutOrNull SwitchResult.Refused(closedWhy())
          val current = store.get(threadId)?.takeIf(::takesAgent) ?: return@withTimeoutOrNull SwitchResult.Refused(closedWhy())
          val (result, changed) = make(current, agent)
          if (changed == null) return@withTimeoutOrNull result
          switchSeams.reached(SwitchStep.CHANGING)
          val written = try {
            // In one step with the store: a thread that was settled, or written by somebody else meanwhile, is looked at again.
            var same = false
            store.update(threadId) { now ->
              same = now == current && !retired
              if (same) changed.thread else now
            }
            same
          }
          catch (_: IllegalStateException) {
            // The thread was deleted in this moment.
            return@withTimeoutOrNull SwitchResult.Refused(closedWhy())
          }
          catch (e: java.io.IOException) {
            // The thread in memory has its new agent; the file catches up with the next write.
            LOG.warn("j3: a change of agent was not written (${e.javaClass.simpleName})")
            store.get(threadId)?.segment == changed.thread.segment
          }
          if (!written) return@withTimeoutOrNull if (retired) SwitchResult.Refused(closedWhy()) else SwitchResult.LookAgain
          takeAgent(changed.agent)
          // The work of the agent before is over for the user, who acted on the thread: its end makes nothing unread later.
          synchronized(transcriptOrder) { live(LiveSignal.AgentChanged) }
          modeRevision++
          modeTold = null
          lastMismatch = null
          rulesSentOn = null
          resumed = false
          _switchProblem.value = null
          done = true
          // The agents that were promised the one before: each hears of it once. Not after a return, when it is that agent again.
          val meant = synchronized(gate) { pending.filter { forAnother(it) }.mapNotNullTo(LinkedHashSet()) { it.message.from?.id } }
          talk.agentChanged(threadId, meant)
          result
        } } } }
      } ?: SwitchResult.NotStopped
    }
    finally {
      endSwitch(reservation, changed = done)
    }
  }

  /** Whether the live [work] is a subagent: it ends with its agent, and needs no process of its own to be stopped. */
  private fun isSubagent(work: SwitchWork): Boolean = _liveWork.value.entries.any { it.key == work.key && it.owner.connection == work.owner && it.kind == LiveKind.SUBAGENT }

  /** How long a change of agent waits for the reply that it stops, in milliseconds. */
  @Volatile internal var switchWaitMs = RETIRE_WAIT_MS

  /** How long a start waits for the agent that the user changed away from, in milliseconds. */
  @Volatile internal var closingWaitMs = j3.agents.acp.STOP_LIMIT_MS + CLOSING_MARGIN_MS

  /**
   * An agent that a change let go of, called [name]: the end of its processes ([ended], null for one with none), the
   * [exited] of its own process, and the attempts that are [stopping] work.
   */
  private class Closing(
    val name: String, val ended: java.util.concurrent.CompletableFuture<j3.agents.AgentEnd>?, val exited: kotlinx.coroutines.Deferred<Int>?, val stopping: List<Job>,
  ) {
    /** The gate of the agent waits for its end, or did. Guarded by the gate of the session. */
    var toldGate = false
  }

  /** The agents that changes, of the agent or of its version, let go of and that may still run. No agent of the thread starts beside one. Guarded by [gate]. */
  private val closings = ArrayList<Closing>()

  /** The agents of the thread that were let go for any reason and may still run: a change of agent waits for them too. Guarded by [gate]. */
  private val letGo = ArrayList<Closing>()

  /**
   * Stops the turn that a reservation found, and no later one: the Stop of the user's confirmation. It is not waited
   * for here: an agent that never takes an answer would hold it for ever, and the change has its own limit.
   */
  private fun stopForSwitch() {
    val turn = synchronized(gate) { turnNumber.takeIf { workerActive } } ?: return
    scope.launch {
      // Between the pick and the start of a turn there is nothing to stop yet.
      while (synchronized(gate) { workerActive && turnNumber == turn && !running.get() }) delay(5)
      stop(turn)
    }
  }

  /** Whether the end of [closing] is known, and nothing of it is left. */
  private fun hasEnded(closing: Closing): Boolean = closing.ended?.let { it.isDone && !it.isCompletedExceptionally && it.getNow(null)?.allEnded == true } == true

  /** Whether a stop that the change of agent waits for is under way. */
  private fun stopsStill(closing: Closing): Boolean = closing.stopping.any { it.isActive }

  /**
   * Waits until each agent that a change let go of has ended, and the stop of its work is over. Null when all did: a
   * command that outlived its stop, or that j3 could not stop, does not hold the start. Else the name of the agent that
   * still runs. A Stop, a close and the end of [closingWaitMs] end the wait. An end that could not be listed is
   * taken for one when the agent's own process has exited and no other is left.
   */
  private suspend fun awaitClosings(closesBefore: Int): String? {
    val until = System.nanoTime() + closingWaitMs * 1_000_000
    for (closing in synchronized(gate) { ArrayList(closings) }) {
      while (closing.ended?.isDone == false || stopsStill(closing)) {
        if (stopRequested || closes.get() != closesBefore) return null
        if (System.nanoTime() >= until) return closing.name
        delay(20)
      }
      val end = try { closing.ended?.getNow(null) } catch (_: Exception) { j3.agents.AgentEnd(unsure = true) }
      if (end != null && !end.allEnded) {
        if (end.notEnded.any { it.isAlive } || closing.exited?.isCompleted == false) return closing.name
        LOG.info("j3: the end of an agent that was changed could not be listed; its own process has exited")
      }
      synchronized(gate) { closings -= closing }
    }
    return null
  }

  /** Waits until no worker runs, at most [limitMs]. Under a reservation none starts after that. */
  private suspend fun awaitWorker(limitMs: Long): Boolean = withTimeoutOrNull(limitMs) {
    while (busy || synchronized(gate) { receiving > 0 }) delay(10)
    true
  } == true

  /** The session is of the agent [definition] from here on, and knows nothing of what the one before listed or can do. */
  internal fun takeAgent(definition: AgentDefinition) {
    agent = definition
    sessionLost = false
    _reportedModes.value = null
    _models.value = emptyList()
    _efforts.value = emptyList()
    _commands.value = emptyList()
    _promptCapabilities.value = null
    _canSteer.value = false
  }

  /** Set while the thread is being deleted: no message is taken. Guarded by [gate]. */
  @Volatile private var retired = false

  /** The thread is gone for good: a message that the agent gives back now has no queue to come back to. Guarded by [gate]. */
  private var threadDeleted = false

  /** Whether a worker of the session runs: a turn, or the step between two turns. */
  internal val busy: Boolean get() = synchronized(gate) { workerActive }

  internal fun hasPreviewWork(id: String) = id == threadId && (busy || followedTasks.isNotEmpty())

  /**
   * Takes the session out of use, for the deletion of its thread: from here on no message is taken, the running turn
   * is stopped as Stop does, and the worker is waited for. False when the turn is not over after [waitMs].
   * Messages that wait stay where they are: they go with the thread, or wait on when the deletion fails.
   */
  suspend fun retire(waitMs: Long = RETIRE_WAIT_MS): Boolean {
    refuseWork()
    // The whole of it has the limit: a Stop can wait for an answer that is on its way to the agent.
    return withTimeoutOrNull(waitMs) {
      stop()
      while (busy || synchronized(gate) { switching != null || leaving }) delay(20)
      // The return writes snapshots too, and its line. It is not waited for: it comes again when the thread stays.
      synchronized(gate) { returnJob }?.cancelAndJoin()
      // A snapshot that is still being taken would write the thread's refs again after they were removed.
      afterSnapshot?.join()
      // The block's own answer: without it, a session with no snapshot under way would read as one that did not stop.
      true
    } != null
  }

  /** The first step of [retire], for the caller's own thread: from here on no message is taken, steered or sent now. */
  fun refuseWork() {
    synchronized(gate) {
      retired = true
      publishHold()
      endOffers()
      // Nothing is picked from here on, so the worker has no message to wait for.
      giving?.complete(Unit)
    }
  }

  /**
   * Takes back [retire]: the deletion failed, and the thread is in use again. A turn that the agent opened by itself
   * meanwhile was not taken. A worker takes it now, and sends no message that waits.
   */
  fun revive() {
    var held = false
    synchronized(gate) { retired = false }
    if (store.get(threadId)?.visit?.state == j3.threads.VisitState.RETURNING) startReturn(closes.get())
    val token = synchronized(gate) {
      retired = false
      publishHold()
      if ((!ownDue && ownAside.isEmpty()) || workerActive || heldAll) return
      // A message that is on its way to the agent can come back: it waits as the others do.
      held = pending.isNotEmpty() || giving != null
      claim()
    }
    launchWorker(token, held)
  }

  /**
   * The thread was deleted: the messages of other threads' agents that waited in it will never reach an agent, and
   * their senders are told ([deliverFromThread]'s `onDropped`). The user's own go with the thread, as before.
   */
  internal fun dropMessagesOfThreads() {
    val dropped = synchronized(gate) {
      threadDeleted = true
      val of = pending.filter { it.message.from != null }
      pending.removeAll(of)
      publishQueued()
      of
    }
    for (message in dropped) try { message.onDropped() } catch (_: Exception) {}
  }

  /** Claims the session for a new worker. Call under [gate]. */
  private fun claim(): Long {
    workerActive = true
    endOffers()
    stopRequested = false
    return ++workerToken
  }

  /**
   * Gives back the claim of the worker [token] when the worker still has it. A worker that ends the ordinary way gave
   * its claim back before. One that was cut off, or that failed, did not. An own turn that it did not take is then
   * run by a new worker, which sends no message that waits.
   */
  private fun release(token: Long) {
    val next = synchronized(gate) {
      if (!workerActive || workerToken != token) return
      workerActive = false
      preempt = false
      gateWait = null
      if (leftBy == null) leftBy = QueueHold.FAILED
      publishHold()
      if (retired || heldAll || !scope.isActive || (!ownDue && ownAside.isEmpty())) return
      claim()
    }
    launchWorker(next, held = true)
  }

  /**
   * Runs a worker in the session's scope. If the scope is already over the worker never runs, and the claim is given back.
   * With [held] the worker sends no message that waits, and with [alone] only the first one: see [work].
   */
  private fun launchWorker(token: Long, held: Boolean = false, alone: Boolean = false): Job {
    val job = scope.launch { work(token, held, alone) }
    job.invokeOnCompletion { release(token) }
    return job
  }

  /**
   * The agent opened a turn by itself. With no worker active, a worker starts and takes the turn. An active worker
   * finds the turn when it picks its next work. A thread that is being deleted takes no such turn.
   */
  private fun ownTurnOpened(from: AgentConnection? = null) {
    var held = false
    val token = synchronized(gate) {
      // The signal of an agent that the session let go since: its turns were taken with its close.
      if (from != null && connection !== from) return
      ownDue = true
      if (ownSignalsHeldForTest) return
      if (retired || workerActive || heldAll) return
      // The messages that wait now were held for the user. This worker does not send them. One that is on its way to
      // the agent can come back, and waits with them.
      held = pending.isNotEmpty() || giving != null
      claim()
    }
    launchWorker(token, held)
  }

  /**
   * Gives the session a message to send. With nothing running it starts at once, ahead of anything left waiting from
   * before; otherwise it waits behind the running turn. While only subagents hold that turn open, a message that waits
   * goes into it at once ([giveWhileHeld]). Never loses a message. Null for blank text. Null also for
   * a thread that is settled or deleted at this moment: nothing is taken, and the sender is told through its
   * `onDropped`.
   */
  fun submit(text: String, onAccepted: () -> Unit = {}, onDropped: () -> Unit = {}): Submitted? = submit(Message(text), onAccepted, onDropped)

  /** [submit] with attachments. Attachments alone are a message; blank text without any is not. */
  fun submit(message: Message, onAccepted: () -> Unit = {}, onDropped: () -> Unit = {}, onWaiting: () -> Unit = {}, onNotStarted: ((String) -> Unit)? = null, pressedAt: Long? = null, take: SuggestionTake? = null): Submitted? =
    submit(message, onAccepted, onDropped, onWaiting, onNotStarted, from = null, pressedAt = pressedAt, take = take)

  private val _offers = MutableStateFlow(0L)

  /**
   * Goes up when a suggested message that was offered before is over: a turn starts, a card waits for the user, or a message
   * joins the queue. Written under [gate], in one step with what ends it, so a [SuggestionTake] cannot pass by it.
   */
  val offers: StateFlow<Long> = _offers

  /** What the agent and j3 propose after the last reply. In memory, and of this session alone. */
  internal val replies = ReplySuggestions(scope)

  /** What was offered as the next message is over. */
  private fun endOffers() = synchronized(gate) {
    _offers.value++
    replies.begun()
  }

  /** The user is done with the suggestions of the reply [number] ([EndedReply.number]). */
  internal fun suggestionsDone(number: Long) = replies.dismissed(number)

  /** The number of the last change of agent that began. A press that is handed over later says with it which agent the user saw. */
  internal val changeMark: Long get() = synchronized(gate) { reservations }

  /**
   * A message of the agent of the thread [from], sent with j3's tool: it waits behind a running turn, or starts one
   * (wakes the thread), as a message does. It is written as that thread's ([TranscriptItem.FromThread]), never as the
   * user's, and handed to the agent under j3's line that says so. It answers no approval and changes no mode: it is
   * the next message, nothing else. Null when the thread takes no message now; else whether it waits. A [note] is
   * j3's note about [from], a thread that this thread started: written as such, and handed over under j3's own line
   * for notes ([j3.talk.wrapNote]). [onHeld] is called each time the message goes back to the queue unsent.
   * [onAccepted] is called once the message is written in this thread and on its way to the agent.
   */
  fun deliverFromThread(from: j3.talk.ThreadFacts, text: String, onDropped: () -> Unit, note: Boolean = false, onHeld: () -> Unit = {}, onAccepted: () -> Unit = {}): Boolean? =
    submit(Message(text), onAccepted = onAccepted, onDropped = onDropped, from = from, note = note, onHeld = onHeld)?.waiting

  /** As [deliverFromThread] of a message, with the id for [standing] and [replaceWaiting]. */
  internal fun receiveFromThread(from: j3.talk.ThreadFacts, text: String, onDropped: () -> Unit): j3.talk.Deliverer.Received? =
    submit(Message(text), onAccepted = {}, onDropped = onDropped, from = from)?.let { j3.talk.Deliverer.Received(it.message.id, it.waiting) }

  /** The last messages that the agent got, and whether each went into a turn that ran. Guarded by [gate]. */
  private val handed = LinkedHashMap<String, Boolean>()

  /** Where the message [id] is now, by the rules that say when it goes; null for one that never came or was dropped. */
  internal fun standing(id: String): j3.talk.Standing? = synchronized(gate) {
    handed[id]?.let { return if (it) j3.talk.Standing.InTurn else j3.talk.Standing.Started }
    if (givingPending?.message?.id == id) return j3.talk.Standing.OnWay
    if (runningBatch.any { it.message.id == id }) return j3.talk.Standing.Started
    val message = pending.firstOrNull { it.message.id == id } ?: return null
    if (message.immediate) return j3.talk.Standing.Started
    val stopped = stopRequested || leftBy == QueueHold.STOPPED || heldByStop(message)
    when {
      startsAgain(message) -> j3.talk.Standing.OnWay
      message.takenBack || heldByStop(message) || heldForUser || !workerActive || stopRequested || openingSegment() != null || forAnother(message) -> j3.talk.Standing.Held(stopped)
      _canSteer.value && message.refusedIn != turnNumber && waitingForUser() -> j3.talk.Standing.AfterAnswer
      followsIntoTurn(message) && (mayGiveOfThread(message) || (givingPending != null && _canSteer.value)) -> j3.talk.Standing.OnWay
      else -> j3.talk.Standing.Waits(pending.count { it !== message && !forAnother(it) })
    }
  }

  /** Whether neither [message] nor one of a thread before it, which keeps its place, was refused by the turn that runs. Call under [gate]. */
  private fun followsIntoTurn(message: Pending): Boolean {
    for (each in pending) {
      if (each.message.from != null && !each.message.durable && !forAnother(each) && (each.refusedIn == turnNumber || each.takenBack)) return false
      if (each === message) return true
    }
    return false
  }

  /** Gives the message [id], which the thread [sender] sent and which still waits, the words [text]: in its place and with its id. False when it waits no more. */
  internal fun replaceWaiting(id: String, sender: String, text: String): Boolean = putInPlace(id, sender, text).also { if (it) syncHeldOnDisk() }

  private fun putInPlace(id: String, sender: String, text: String): Boolean = synchronized(gate) {
    val waiting = pending.firstOrNull { it.message.id == id && it.message.from?.id == sender && !it.message.note && !it.message.durable && !it.immediate } ?: return false
    waiting.message = waiting.message.copy(text = text, approvedFor = receivedFor.get() ?: identityNow())
    if (waiting.heldOnDisk) diskChanges++
    publishQueued()
    true
  }

  private fun submit(
    message: Message, onAccepted: () -> Unit, onDropped: () -> Unit, onWaiting: () -> Unit = {}, onNotStarted: ((String) -> Unit)? = null, from: j3.talk.ThreadFacts?,
    note: Boolean = false, onHeld: () -> Unit = {},
    /** The numbers of Stops and of changes of agent when the message was first given to the session: after one more it starts no turn, and waits for the user. */
    waitsAfter: Pair<Int, Long>? = null,
    /** The number of the change of agent that was under way at the press ([changeMark]): the message is for the agent of that change, and waits when it was given up or another came after it. */
    forChange: Long? = null,
    /** [changeMark] as it was when the user pressed: after another change of agent the message is not taken, and stays with its sender. */
    pressedAt: Long? = null,
    /** It was to go into a running turn, and the agent did not take it. */
    steered: Boolean = false,
    /** The message is a suggestion that the user took and did not change: it goes only while that still stands. */
    take: SuggestionTake? = null,
    /** True for a durable j3 message (#92) using its own untruncated envelope. */
    durable: Boolean = false,
    durableIds: Set<String> = emptySet(),
    durableSourceKeys: Set<String> = emptySet(),
    /** The message is one that an earlier run of j3 left. */
    left: j3.threads.WaitingMessage? = null,
  ): Submitted? {
    if (message.text.isBlank() && message.attachments.isEmpty() && message.quotes.isEmpty()) return null
    if (onlyOtherProjects(message)) {
      onDropped()
      return null
    }
    @Suppress("NAME_SHADOWING") val message = QueuedMessage(
      left?.id ?: UUID.randomUUID().toString(), message.text, message.attachments, message.selections, message.selectionsFolder, message.runCard, message.quotes, from, note,
      durable = durable,
      durableIds = durableIds,
      durableSourceKeys = durableSourceKeys,
      // A note is j3's own, and is for whoever the thread's agent is.
      approvedFor = if (from != null && !note && !durable) left?.approvedFor ?: receivedFor.get() ?: identityNow() else null, typed = message.typed,
      comments = message.comments, rawText = message.rawText, queuedAt = left?.queuedAt ?: System.currentTimeMillis(),
    )
    val origin = if (from == null) MessageOrigin.USER else if (note) MessageOrigin.NOTE else MessageOrigin.THREAD
    val refused = Any()
    // Asked of the store before the gate: the store answers under a lock of its own.
    val takes = takesMessage(store.get(threadId))
    val startedBy = store.get(threadId)?.startedBy?.threadId
    var changing = false
    // Whether the messages that wait stay where they are after this one: j3's own frees none that a Stop holds back.
    var alone = false
    var persistHeld = false
    val token = synchronized(gate) {
      // Decided in one step with taking the message: a thread that is being deleted takes none.
      if (retired || !takes || (pressedAt != null && pressedAt != reservations)) return@synchronized refused
      if (take != null && take.offered != _offers.value) {
        take.withdrawn = true
        return@synchronized refused
      }
      endOffers()
      changing = switching != null
      if (left?.held == true && !workerActive) leftBy = QueueHold.STOPPED
      val takenBack = left?.held == true || (waitsAfter != null && waitsAfter != (stops to reservations)) || (forChange != null && switching != forChange && (lastChange != forChange || reservations != forChange))
      // While the agent changes nothing starts. A new agent is started by the user alone.
      val waits = workerActive || heldAll || takenBack || (origin != MessageOrigin.USER && (openingSegment() != null || heldForWord(Pending(message, onAccepted, origin = origin))))
      val token = if (waits) null else claim()
      alone = durable && token != null && pending.isNotEmpty()
      if (alone) behindOwn = true
      else if (origin == MessageOrigin.USER && !takenBack && behindOwn) {
        behindOwn = false
        heldForUser = false
      }
      // The user says something new: what an earlier Stop held back goes after it, as each message that waits.
      // An automatic one waits until these words have gone ([userSent]).
      if (!takenBack && origin == MessageOrigin.USER) pending.forEach { if (it.origin != MessageOrigin.AUTO) it.takenBack = false }
      val opens = openingSegment()
      if (token != null) pending.addFirst(Pending(message, onAccepted, onDropped, immediate = true, onWaiting = onWaiting, onNotStarted = onNotStarted, onHeld = onHeld, origin = origin, sentNow = origin == MessageOrigin.USER && !steered).also { it.releasedFor = opens })
      else pending.addLast(Pending(message, onAccepted, onDropped, onNotStarted = onNotStarted, onHeld = onHeld, origin = origin).also {
        it.takenBack = takenBack
        if (origin == MessageOrigin.THREAD && stopRequested && starterStop == stops && from?.id == startedBy) it.afterStarterStop = stops
        if (origin == MessageOrigin.USER && !takenBack) {
          it.releasedFor = opens
          it.duringSwitch = switching
        }
        if (steered && origin == MessageOrigin.USER && !takenBack && running.get() && waitingForUser()) {
          it.steerTurn = turnNumber
          it.heldOnDisk = true
          it.heldAtClose = closes.get()
          persistHeld = true
          diskChanges++
        }
      })
      // An automatic one goes on after the user's words, not before them.
      if (!takenBack && origin == MessageOrigin.USER) {
        val auto = pending.filter { it.origin == MessageOrigin.AUTO && it.takenBack }
        pending.removeAll(auto)
        pending.addAll(auto)
      }
      publishQueued()
      token
    }
    if (token === refused) {
      onDropped()
      return null
    }
    if (persistHeld) syncHeldOnDisk()
    if (token == null && origin != MessageOrigin.USER) noteThreadsHeld()
    if (origin == MessageOrigin.USER) _visitProblem.value = null
    if (token is Long) launchWorker(token, alone = alone) else heldLook.trySend(Unit)
    // One that did not get into a turn was told of there. During a change of agent the thread has the old one still.
    if (origin == MessageOrigin.USER && !steered && !changing) sent()
    return Submitted(message, waiting = token == null)
  }

  /** The user's press sent a message to the agent that the thread has. */
  private fun sent() {
    store.get(threadId)?.let { onSent(it.agentId, threadId) }
  }

  /**
   * Sends [text] only if nothing is running and nothing is waiting, decided in one step: a message the user sends
   * in the same moment is either seen here, and nothing is sent, or comes after and waits behind this one.
   * [onlyIf] is asked about the thread in the very step that marks it as working. If it says no, there is no turn:
   * nothing is sent, nothing is written, and the thread stays as it is. [onDropped] is called once if the message is
   * taken out of the queue unsent, or its turn ends before the agent got it. [onAccepted] is called once when it goes
   * to the agent. A [control] message, a Stop's, is only for the agent that is connected now, and never stays in the
   * queue: when it cannot go it is dropped. It only makes room for a turn that the agent opens by itself.
   */
  fun submitIfIdle(
    text: String, onlyIf: (j3.threads.J3Thread) -> Boolean = { true }, onDropped: () -> Unit = {}, control: Boolean = false,
    onAccepted: () -> Unit = {},
    /** For a [control] message: the connection that it is for. Nothing is taken when the session has another one by now. */
    to: AgentConnection? = null,
  ): Boolean {
    if (text.isBlank()) return false
    val token = synchronized(gate) {
      // Not while the agent changes, and not to one that the user has not started yet.
      if (retired || workerActive || pending.isNotEmpty() || heldAll || openingSegment() != null || (to != null && connection !== to)) return false
      val queued = QueuedMessage(UUID.randomUUID().toString(), text)
      // A Stop's message: its turn is a control turn (#79 Call 7).
      if (control) controlIds[queued.id] = to ?: connection ?: Unit
      pending.addFirst(Pending(queued, onAccepted = onAccepted, onDropped = { controlIds.remove(queued.id); onDropped() }, immediate = true, onlyIf = onlyIf, origin = if (control) MessageOrigin.CONTROL else MessageOrigin.AUTO))
      publishQueued()
      claim()
    }
    launchWorker(token)
    return true
  }

  /**
   * Starts a turn that belongs to this session, not to whoever asked for it. The chat tab uses this: closing the tab
   * must not cut a running turn short or leave the agent working unrecorded. The job ends when the session is idle again.
   */
  fun start(text: String, onAccepted: () -> Unit = {}): Job = start(Message(text), onAccepted)

  fun start(message: Message, onAccepted: () -> Unit = {}): Job {
    submit(message, onAccepted)
    return scope.launch { while (synchronized(gate) { workerActive }) delay(20) }
  }

  /**
   * Sends [text] as the next user message and suspends until the agent's turn, and any follow-ups queued behind it,
   * are over. [onAccepted] is called once, at the moment the message is handed to the agent, and not at all if the
   * turn ends before that. Refused while a turn is running: use [queue] or [submit] for that.
   */
  suspend fun send(text: String, onAccepted: () -> Unit = {}) = send(Message(text), onAccepted)

  suspend fun send(message: Message, onAccepted: () -> Unit = {}) {
    if (message.text.isBlank() && message.attachments.isEmpty() && message.quotes.isEmpty()) return
    if (onlyOtherProjects(message)) return
    val token = synchronized(gate) {
      check(!retired) { "The thread is being deleted." }
      check(!workerActive) { "A turn is already running." }
      check(switching == null) { "The agent is being changed." }
      check(!heldAll) { "The thread goes on in the terminal." }
      pending.addFirst(Pending(QueuedMessage(UUID.randomUUID().toString(), message.text, message.attachments, message.selections, message.selectionsFolder, message.runCard, message.quotes), onAccepted, immediate = true, sentNow = true).also { it.releasedFor = openingSegment() })
      publishQueued()
      claim()
    }
    work(token)
  }

  /** Adds a follow-up to send when the running turn is over. With nothing running it is sent straight away. */
  fun queue(text: String): QueuedMessage = queue(Message(text))

  fun queue(message: Message): QueuedMessage = submit(message)?.message ?: QueuedMessage("", message.text, message.attachments, message.selections, message.selectionsFolder, message.runCard, message.quotes)

  /** [message] left the queue unsent: a `Send now` on it is over, and sends no other one. Call under [gate]. */
  private fun notPressed(message: Pending) {
    if (message !== pressed) return
    pressed = null
    preempt = false
  }

  /**
   * The user's words went to the agent: an automatic message that was kept goes on after them, and the auto-continue count resets outside [gate].
   * [after] is [stops] as it was when the words were given: what a later Stop holds, they do not let go.
   */
  private fun userSent(after: Int) {
    synchronized(gate) {
      if (after == stops) for (message in pending) if (message.origin == MessageOrigin.AUTO) message.takenBack = false
      publishHold()
    }
    actsAgain(after)
  }

  /** The user acted: the count of what j3 told by itself begins anew, and what a Stop before that or the count held goes on. Not under [gate]. */
  private fun actsAgain(after: Int) {
    val last = synchronized(gate) { (after == stops).also { if (it) goneOnAfter = stops } }
    if (!last) {
      noteAnyway { j3.threads.resetAutoContinueOnAnswers(it) }
      synchronized(gate) { publishHold() }
      return
    }
    // Looked at again in the step that writes: the note of a Stop is written before it counts.
    noteAnyway { if (stopping.get() > 0 || stops != after) j3.threads.resetAutoContinueOnAnswers(it) else j3.threads.resetAutoContinueOnUserAction(it) }
    // The Stop that the line over the queue named is over.
    synchronized(gate) { publishHold() }
    drainDurableMessages()
  }

  /** Takes the waiting message [id] out of the queue. True when it was still waiting: then it never reaches the agent. */
  fun removeQueued(id: String): Boolean {
    var hadHeld = false
    val removed = synchronized(gate) {
      val removed = pending.filter { it.message.id == id }
      pending.removeAll(removed)
      removed.forEach {
        notPressed(it)
        if (it.heldOnDisk) {
          it.heldOnDisk = false
          hadHeld = true
          diskChanges++
        }
      }
      publishQueued()
      removed
    }
    if (hadHeld) syncHeldOnDisk()
    if (removed.any { it.message.from != null }) noteThreadsHeld()
    // User-removed durable messages are over (never re-drained at the next drain or restart).
    val removedDurableIds = removed.flatMapTo(LinkedHashSet()) { it.message.durableIds }
    // It will never reach the agent: whoever sent it gets back what it was holding for it.
    fun tell() { for (message in removed) message.onDropped() }
    // That is written to the disk, and a press asks for it: not on its thread.
    if (removedDurableIds.isNotEmpty()) {
      synchronized(takenOut) { takenOut += removedDurableIds }
      scope.launch(Dispatchers.IO) {
        if (!writesLater) return@launch
        writeTakenOut()
        tell()
      }
    }
    else tell()
    return removed.isNotEmpty()
  }

  /** The messages of j3 that the user took out of the queue and that are not written as such yet. */
  private val takenOut = LinkedHashSet<String>()

  /** Writes [takenOut]. Also when the session closes: a coroutine that has not run by then never does. */
  private fun writeTakenOut() {
    // Not written under the lock: a press waits for it.
    val now = synchronized(takenOut) { takenOut.toSet() }
    if (now.isEmpty()) return
    if (store.get(threadId) != null) store.note(threadId) { j3.threads.letCommandTextGo(j3.threads.markDurableHandedOver(it, now), now) }
    drainingDurable.removeAll(now)
    synchronized(takenOut) { takenOut.removeAll(now) }
  }

  /**
   * Hands [message] to the agent now, into the turn it is in, without stopping that turn. If the agent takes it, it is
   * written to the transcript as the user's message, marked as steered, and [onAccepted] is called. When the agent
   * does not have it (no turn running, an agent that cannot be steered, an agent that says its turn is over) the
   * message is given to [submit] exactly as Queue would have done: it waits behind the running turn ([onWaiting] says
   * so), or goes out at once if there is none. When nobody knows whether the agent has it (no answer in time, an
   * answer j3 cannot read, a failure after the request went out) it is written as steered with a warning and is not
   * sent again. One of the three always happens, and never two. After another change of agent than [pressedAt] nothing
   * of it happens: [onRefused] is called before this returns.
   */
  fun steer(message: Message, onAccepted: () -> Unit = {}, onDropped: () -> Unit = {}, onWaiting: () -> Unit = {}, onNotStarted: ((String) -> Unit)? = null, pressedAt: Long? = null, onRefused: (() -> Unit)? = null): Job {
    // As it is at the press: the work can begin after a Stop, or after a whole change of agent.
    var seen = 0
    var switches = 0L
    var changing = false
    val gone = synchronized(gate) {
      seen = stops
      switches = reservations
      changing = switching != null
      if (pressedAt != null && pressedAt != reservations) null else retired
    }
    // Pressed for an agent that the thread has no more: said at once, so that the message stays with its sender.
    if (gone == null) {
      onRefused?.invoke()
      return Job().apply { complete() }
    }
    // While a plan, an approval, or a question waits, hold the message in the queue and write it to disk before
    // returning, so clearing the draft box right after this press can never lose it on an abrupt kill.
    if (steerPicked == null && !gone && !changing && running.get() && waitingForUser() &&
      !(message.text.isBlank() && message.attachments.isEmpty() && message.quotes.isEmpty()) &&
      takesMessage(store.get(threadId)) && !onlyOtherProjects(message)
    ) {
      sent()
      val submitted = submit(message, onAccepted, onDropped, onWaiting, onNotStarted, from = null, waitsAfter = seen to switches, steered = true)
      if (submitted?.waiting == true) onWaiting()
      return Job().apply { complete() }
    }
    return scope.launch { steer(message, gone, seen to switches, changing, onAccepted, onDropped, onWaiting, onNotStarted) }
  }

  private suspend fun steer(
    message: Message, gone: Boolean, seen: Pair<Int, Long>, changing: Boolean, onAccepted: () -> Unit, onDropped: () -> Unit, onWaiting: () -> Unit,
    onNotStarted: ((String) -> Unit)?,
  ) {
    steerPicked?.invoke()
    if (message.text.isBlank() && message.attachments.isEmpty() && message.quotes.isEmpty()) return
    // A thread that is being deleted takes nothing, into a running turn either. Neither does a settled or deleted one.
    if (gone || synchronized(gate) { retired } || !takesMessage(store.get(threadId)) || onlyOtherProjects(message)) {
      onDropped()
      return
    }
    // Typed after the user confirmed a change of agent: it is for the new one, and waits for it.
    if (changing) {
      if (submit(message, onAccepted, onDropped, onWaiting, onNotStarted, from = null, forChange = seen.second, steered = true)?.waiting == true) onWaiting()
      return
    }
    // Pressed for an agent that the thread has no more: it goes into no turn of another one, and waits for the user.
    if (synchronized(gate) { reservations != seen.second }) {
      if (submit(message, onAccepted, onDropped, onWaiting, onNotStarted, from = null, waitsAfter = seen, steered = true)?.waiting == true) onWaiting()
      return
    }
    sent()
    intoTurn(message, seen, { onAccepted(); userSent(seen.first) }) {
      // The agent does not have it: only then is it safe to send it the ordinary way.
      // A message that is refused is told to its sender by [submit] itself. After a Stop that took it back it waits.
      val submitted = submit(message, onAccepted, onDropped, onWaiting, onNotStarted, from = null, waitsAfter = seen, steered = true)
      if (submitted?.waiting == true) onWaiting()
    }
  }

  /**
   * Asks the agent to take [message] into the turn it is in. The message is written as steered when the agent has it
   * or may have it, and [onAccepted] is called. Else [notTaken] is called with what the agent said, and nothing was
   * sent or written. One of the two always happens, and never both. No lock is held while the agent is asked. A Stop
   * or a change of agent after [seen] takes the message back when it has not gone yet.
   */
  private suspend fun intoTurn(
    message: Message, seen: Pair<Int, Long>, onAccepted: () -> Unit,
    /** The message of another thread's agent, or j3's note about one, that [message] is; null for the user's own. It goes under j3's line and is written as that thread's. */
    sent: QueuedMessage? = null,
    /** Asked under [gate] in the step that gives the message away; false keeps it. */
    may: () -> Boolean = { true },
    /** Called at once when the agent has the message or may have it, before anything is written of it. */
    onGone: () -> Unit = {},
    notTaken: (SteerOutcome) -> Unit,
  ) {
    val connection = connection
    // The turn the message is meant for, counted before the agent is asked: the answer can come after that turn.
    val turn = nextTurn(store.transcript(threadId)) - 1
    // And the agent that is asked.
    val asked = store.get(threadId)?.agentId
    // Whether the message may have gone. Before that nothing of it is with the agent, however this ends.
    val went = AtomicBoolean(false)
    val own = OwnWords()
    val outcome = if (connection == null || !running.get() || !_canSteer.value || closing || (sent == null && waitingForUser())) SteerOutcome.NO_RUNNING_TURN else try {
      // No answer in time: the agent was asked, and whether it took the message is not known.
      // What was selected in files goes in front of the words, as for a message that starts a turn.
      withTimeoutOrNull(steerTimeoutMs) { connection.steer(if (sent != null) Message(toldFrom(sent, own)) else Message(withNotes(own, message.text, withQuotes(quotesOf(message.text, message.quotes), withSelections(selectionsOf(message.text, message.selections, message.selectionsFolder), message.text), ::maskedQuoteTitle)), message.attachments)) {
        switchSeams.reached(SwitchStep.CLAIMING)
        val reads = readsOnly(connection)
        synchronized(gate) {
          reads && readsNow(connection) && !retired && !closing && (sent != null || !waitingForUser()) && switching == null && seen == (stops to reservations) && !noAgentYet && modeDue !== connection && openingSegment() == null && !conversationDue() && this@ThreadSession.connection === connection &&
            !(agent.learnsModes && store.get(threadId)?.permissionMode?.let { supervisedInAutomaticMode(it, _reportedModes.value) } == true) &&
            // The settings can name another program by now than the one that runs: the message goes to neither in place of the other.
            (sent?.approvedFor == null || (sent.approvedFor == identityNow() && sent.approvedFor == identityOfRunning())) && may()
        }.also { if (it) went.set(true) }
      } } ?: if (went.get()) SteerOutcome.UNKNOWN else SteerOutcome.NO_RUNNING_TURN
    }
    catch (_: CancellationException) {
      // Cut off while the agent was being asked, by whoever asked or by the connection closing: the agent may have
      // the message. It is recorded below before this ends; nothing below waits for anything.
      if (went.get()) SteerOutcome.UNKNOWN else SteerOutcome.NO_RUNNING_TURN
    }
    catch (_: Exception) {
      // The connection says "nothing was sent" by its answer, not by failing: a failure may have come after the request went out.
      if (went.get()) SteerOutcome.UNKNOWN else SteerOutcome.NO_RUNNING_TURN
    }
    if (outcome == SteerOutcome.NO_RUNNING_TURN || outcome == SteerOutcome.UNSUPPORTED) {
      own.back()
      notTaken(outcome)
      return
    }
    onGone()
    own.gone()
    if (sent != null) {
      // Its sender is told when it is written, and not before. A note that could not be written does not count: the next
      // start of j3 decides about it. A message of an agent is with this one, written or not.
      var written = false
      try {
        writeSteered(sent, turn, asked, outcome)
        written = true
      }
      finally {
        if (written || !sent.note) onAccepted()
      }
    }
    else try {
      onAccepted()
    }
    finally {
      // The agent has it, or may have: it is recorded whatever else goes wrong, and never sent a second time by j3.
      val key = "t$turn-s${System.nanoTime()}"
      synchronized(transcriptOrder) {
        store.append(threadId, TranscriptItem.UserMessage(key, message.text, attachments = message.attachments, steer = true, selections = refs(selectionsOf(message.text, message.selections, message.selectionsFolder)),
                                                           quotes = quotesOf(message.text, message.quotes).map { it.ref }, agentId = asked))
        talk.userSpoke(threadId)
        typedLast = message.typed?.let { key to it }
        // Only for a message the agent said it took: one it may not have is not called sent in the other thread.
        if (outcome != SteerOutcome.UNKNOWN) linkQuotes(quotesOf(message.text, message.quotes), key, turn)
        if (outcome == SteerOutcome.UNKNOWN) {
          store.append(threadId, TranscriptItem.Notice(
            "$key-n", "The agent did not say whether it took the message above. It was not sent again: send it again if the agent does not act on it.", isError = true,
          ))
        }
        steered = true
      }
      store.flush(threadId)
    }
    // A cancellation that was held back for the record above.
    currentCoroutineContext().ensureActive()
  }

  /** Writes [message] of another thread, which went into the turn [turn] of the agent [agentId]: as that thread's, and never as the user's. */
  private fun writeSteered(message: QueuedMessage, turn: Int, agentId: String?, outcome: SteerOutcome) {
    val from = message.from ?: return
    val key = "t$turn-s${System.nanoTime()}"
    synchronized(transcriptOrder) {
      store.append(threadId, TranscriptItem.FromThread(key, from.id, from.title, from.agent, writtenText(message), note = message.note, agentId = agentId, steer = true, j3 = message.durable))
      if (outcome == SteerOutcome.UNKNOWN) store.append(threadId, TranscriptItem.Notice("$key-n", chatWord("steer.unknown.thread"), isError = true))
      steered = true
    }
    if (message.durable) store.note(threadId) { j3.threads.letCommandTextGo(it, message.durableIds) }
    store.flush(threadId)
  }

  /**
   * What j3 tells the agent by itself with one message, of those that are stored with the thread (#92). They are noted before they go, as on their
   * way, and again when the agent has them ([gone]) or they did not go after all ([back]).
   */
  private inner class OwnWords {
    private val ids = LinkedHashSet<String>()

    /** The words of the messages [wanted] and of the notes that go with the next message, or of the notes alone. Each says its id. Null for none. */
    fun take(wanted: Set<String> = emptySet()): String? {
      val thread = store.get(threadId) ?: return null
      val reserved = j3.threads.waitingPassiveNotes(thread).mapNotNullTo(LinkedHashSet()) { note -> note.id.takeIf { it !in wanted && drainingDurable.add(it) } }
      // Read again under the reservation: another message can have taken a note along, and let its place go, since the thread was read.
      val now = store.get(threadId)
      val notes = now?.let { j3.threads.waitingPassiveNotes(it) }.orEmpty().filter { it.id in reserved }
      drainingDurable.removeAll(reserved - notes.mapTo(HashSet()) { it.id })
      val all = notes + now?.durableMessages.orEmpty().filter { it.id in wanted && mayGo(it) }
      if (all.isEmpty()) return null
      // Several messages can go in one turn, each with its own: noted once.
      val taken = all.mapTo(LinkedHashSet()) { it.id }
      ids += taken
      store.note(threadId) { j3.threads.durableOnWay(it, taken) }
      store.flush(threadId)
      return all.joinToString("\n\n") { j3.threads.formatDurableText(it) }
    }

    /** The agent has them, or may have them. */
    fun gone() {
      if (ids.isEmpty()) return
      store.note(threadId) { j3.threads.markDurableHandedOver(it, ids) }
      drainingDurable.removeAll(ids)
      ids.clear()
    }

    fun back() {
      if (ids.isEmpty()) return
      store.note(threadId) { j3.threads.durableOnWay(it, ids, back = true) }
      // The message itself stays reserved while it waits in the queue: only the notes go with whichever is next.
      val notes = store.get(threadId)?.let { j3.threads.waitingPassiveNotes(it) }.orEmpty().mapTo(HashSet()) { it.id }
      drainingDurable.removeAll(ids intersect notes)
      ids.clear()
    }
  }

  /** Whether [message] of j3 waits and no Stop holds it. */
  private fun mayGo(message: j3.threads.DurableMessage): Boolean = message.state == j3.threads.DurableState.WAITING && !message.held

  /** Whether there is something left to tell of [message], when it is j3's own: a Stop holds it by now, or it went away with a settled thread. */
  private fun stillGoes(message: QueuedMessage): Boolean =
    !message.durable || store.get(threadId)?.durableMessages?.any { it.id in message.durableIds && mayGo(it) } == true

  /** The thread was settled: what j3 had in the queue for its agent leaves it. */
  internal fun dropOwnThatEnded() {
    val gone = synchronized(gate) { pending.filter { it.message.durable } }.filterNot { stillGoes(it.message) }
    val taken = synchronized(gate) {
      gone.filter { pending.remove(it) }.also { all ->
        all.forEach(::notPressed)
        if (all.isNotEmpty()) publishQueued()
      }
    }
    for (each in taken) each.onDropped()
  }

  /** [told] with j3's notes in front, which go with the next message of the user's. Not with a command of the agent's own ([typed]), which must stand at the start. */
  private fun withNotes(own: OwnWords, typed: String, told: String): String =
    if (typed.trimStart().startsWith("/")) told else own.take()?.let { "$it\n\n$told" } ?: told

  /** The words of [message] as the conversation keeps them. One of j3's own: what it says, without its frame. */
  private fun writtenText(message: QueuedMessage): String =
    if (!message.durable) message.text
    else store.get(threadId)?.durableMessages?.filter { it.id in message.durableIds }?.joinToString("\n\n") { it.text }?.takeIf { it.isNotBlank() } ?: message.text

  /** What the agent is told of [message], which is of another thread: under j3's line that says whose it is. [own]: what of it is j3's own. */
  private fun toldFrom(message: QueuedMessage, own: OwnWords): String {
    // Looked at before ([stillGoes]): there is something to tell but in the moment in between.
    if (message.durable) return own.take(message.durableIds) ?: error("nothing to tell any more")
    if (message.note) return j3.talk.wrapNote(message.text)
    val from = checkNotNull(message.from)
    val title = titleWithoutSecrets(from.title, store.get(from.id)?.firstPrompt, talk.secretsOf(from.id) + talk.secretsOf(threadId))
    return j3.talk.wrapForAgent(from, message.text, title)
  }

  /**
   * Takes a waiting message out of the queue and returns it, for the user to edit. Null when it is no longer waiting:
   * sent meanwhile, removed, or taken already, so pressing twice gives it once. Whoever sent it gets back what it was
   * holding for it, as with [removeQueued].
   */
  fun takeQueued(id: String): QueuedMessage? {
    var hadHeld = false
    val taken = synchronized(gate) {
      // Not one that is about to start: that one is on its way and is not shown as waiting. Not one of another
      // thread's agent either: put into the box, its words would go out as the user's.
      val index = pending.indexOfFirst { it.message.id == id && !it.immediate && it.message.from == null }
      if (index < 0) return null
      pending.removeAt(index).also {
        notPressed(it)
        if (it.heldOnDisk) {
          it.heldOnDisk = false
          hadHeld = true
          diskChanges++
        }
        publishQueued()
      }
    }
    if (hadHeld) syncHeldOnDisk()
    taken.onDropped()
    return taken.message
  }

  /**
   * Sends a queued message now instead of at the end of the turn. While a subagent of the thread runs, the message
   * goes into the running turn and nothing is stopped ([giveToTurn]): a stop would end the subagent with the turn. A
   * message that cannot go into the turn waits first in the queue, and the conversation says so once. With no
   * subagent the running turn is stopped first, the way the Stop button would, so nothing the agent was waiting on is
   * answered for the user. Does nothing if the message is no longer waiting, so pressing it twice sends once.
   */
  fun sendNow(id: String): Job {
    // The agent that the user sees at the press: a change of agent that is over before the message goes takes the press with it.
    // One that is given up does, too: the press can have been for the agent that the user does not get.
    val pressed = changeMark to store.get(threadId)?.segment
    return scope.launch {
      steerPicked?.invoke()
      // The press is a word of the user: the count that holds the message begins anew.
      if (synchronized(gate) { pending.any { it.message.id == id && heldForWord(it) } }) store.note(threadId) { j3.threads.resetAutoContinueOnUserAction(it) }
      sendNow(id, pressed)
    }
  }

  private suspend fun sendNow(id: String, pressed: Pair<Long, Int?>) {
    while (true) {
      // Asked of the store before the gate: the store answers under a lock of its own.
      val looked = synchronized(gate) { turnNumber }
      val held = subagentsRun()
      heldStep?.invoke(HeldStep.LOOKED)
      var token: Long? = null
      var stopTurn: Long? = null
      var given: Given? = null
      var stays = false
      var later = false
      val before = synchronized(gate) {
        if (retired) return
        val index = pending.indexOfFirst { it.message.id == id }
        if (index < 0) return
        // The user confirmed a change of agent: the message stays where it is, and the old agent does not get it.
        if (heldAll || pressed != (reservations to store.get(threadId)?.segment)) return
        givingNow()?.let { return@synchronized it }
        if (workerActive && turnNumber != looked) {
          later = true
          return@synchronized null
        }
        val opens = openingSegment()
        // Meant for the agent before: this press does not send it to another one.
        if (forAnother(pending[index]) || (opens != null && pending[index].origin != MessageOrigin.USER)) return
        val next = pending.removeAt(index)
        next.takenBack = false
        next.releasedFor = opens
        when {
          !workerActive -> token = claim()
          // The first message of a new agent is on its way: this one is the next, and stops nothing.
          opens != null -> {}
          // A turn that is being stopped already takes its subagents with it: the message goes after it, as ever.
          held && !waitingForUser() && running.get() && !stopRequested && !next.immediate ->
            if (_canSteer.value && next.origin != MessageOrigin.CONTROL) given = Given(next, stops to reservations, turnNumber, CompletableDeferred(), pressed = true).also {
              giving = it.over
              givingPending = next
            } else stays = true
          else -> {
            preempt = true
            this.pressed = next
            stopRequested = true
            stopTurn = turnNumber
          }
        }
        if (given == null) pending.addFirst(next)
        publishQueued()
        null
      }
      if (before != null) {
        // Another message is on its way to the agent: what happens to this one is decided after it.
        before.await()
        continue
      }
      // Another turn runs now, and it can have subagents: it is looked at anew.
      if (later) continue
      given?.let { return giveToTurn(it) }
      if (stays) return sayItWaits(id)
      folderWait?.complete(Unit)
      token?.let { work(it) } ?: stopTurn?.let { cancelTurn(it) }
      return
    }
  }

  /**
   * A message that left the queue for the running turn: [next], the number of Stops before it ([stops]), and [over],
   * completed when it has its place. [pressed] says that the user pressed `Send now`.
   */
  private class Given(val next: Pending, val seen: Pair<Int, Long>, /** The turn that it is for. */ val turn: Long, val over: CompletableDeferred<Unit>, val pressed: Boolean,
    /** Its place in the queue, which it gets back when it does not go. */ val at: Int = 0) {
    /** The agent spoke or asked something since the look, or the turn is over: it did not refuse the message, and is asked again when it is quiet. */
    @Volatile var early = false
  }

  /** Whether the agent wrote nothing since [spoke] and nothing waits for the user. Call under [gate]. */
  private fun stillQuiet(spoke: Long): Boolean =
    agentSpokeAt == spoke && openPermissions.isEmpty() && openQuestions.isEmpty() && pendingSetup == null && pendingNotes == null

  /**
   * Gives a message that left the queue to the agent, into the running turn. A message that the agent does not have
   * is the first of the queue again, and goes by the ordinary rule: behind a turn that runs, or at once with nothing
   * running. After a Stop it waits for the user, as each waiting message does.
   */
  private suspend fun giveToTurn(given: Given) {
    val next = given.next
    val message = next.message.let { Message(it.text, it.attachments, it.selections, it.selectionsFolder, it.runCard, it.quotes, it.typed, it.comments, it.rawText) }
    var token: Long? = null
    var waits = false
    // Whether the message has its place: at the agent, or in the queue.
    var placed = false
    // Told outside the lock, once the message is back.
    var tell: (() -> Unit)? = null
    fun comesBack(outcome: SteerOutcome) = synchronized(gate) {
      placed = true
      if (threadDeleted) {
        if (next.message.from != null) tell = next.onDropped
        return@synchronized
      }
      // j3's own is stored with the thread: after a Stop or a change of agent it leaves the queue, and goes as the stored state says.
      if (next.message.durable && given.seen != (stops to reservations)) {
        tell = {
          drainingDurable.removeAll(next.message.durableIds)
          // Not when the user let the agent go on since that Stop.
          if (synchronized(gate) { given.seen.first != stops && goneOnAfter != stops }) holdOwnAfterStop() else drainDurableMessages()
        }
        if (giving === given.over) {
          giving = null
          if (givingPending === next) givingPending = null
        }
        publishQueued()
        return@synchronized
      }
      tell = next.onHeld
      // An agent that is told to go back to its mode did not refuse it: it is asked again when it is back.
      if ((modeDue == null || modeDue !== connection) && !given.early) next.refusedIn = turnNumber
      // Another agent since: it was picked for the one before.
      if (reservations != given.seen.second) next.takenBack = true
      pending.add(given.at.coerceAtMost(pending.size), next)
      if (giving === given.over) {
        giving = null
        if (givingPending === next) givingPending = null
      }
      publishQueued()
      if (!workerActive && !retired && !heldAll && given.seen == (stops to reservations)) token = claim()
      waits = given.pressed && outcome == SteerOutcome.UNSUPPORTED && workerActive && token == null && given.seen == (stops to reservations)
    }
    try {
      heldStep?.invoke(HeldStep.TAKEN)
      // A Stop since the message left the queue: the agent is not asked, and the message waits for the user.
      if (synchronized(gate) { stopRequested || switching != null || given.seen != (stops to reservations) }) comesBack(SteerOutcome.NO_RUNNING_TURN)
      // A settled thread takes no message, and a message of pieces of other projects only is not sent: both wait.
      else if (!takesMessage(store.get(threadId)) || onlyOtherProjects(message)) comesBack(SteerOutcome.UNSUPPORTED)
      else {
        // It is for the turn that was looked at, and not for one that the agent opened since; and for no program that is being changed.
        val may = {
          (turnNumber == given.turn && agentEndedTurn != given.turn && running.get() && !agentChanges() &&
            // Asked under the lock of the claim: what a thread wrote stays in the queue until the user has answered.
            (given.pressed || next.message.from == null || next.message.durable || !waitingForUser()))
            .also { given.early = !it }
        }
        if (next.message.from == null) intoTurn(message, given.seen, { placed = true; handedOver(next, given.seen.first) }, may = may, notTaken = ::comesBack)
        else intoTurn(message, given.seen, { handedOver(next, given.seen.first) }, next.message, may = may, onGone = { placed = true }, notTaken = ::comesBack)
      }
    }
    finally {
      // The thread could not be read: the agent was not asked.
      if (!placed) comesBack(SteerOutcome.NO_RUNNING_TURN)
      synchronized(gate) {
        if (giving === given.over) {
          giving = null
          if (givingPending === next) givingPending = null
        }
        publishHold()
      }
      given.over.complete(Unit)
      token?.let { launchWorker(it) }
      try { tell?.invoke() } catch (_: Exception) {}
    }
    if (waits) sayItWaits(next.message.id)
  }

  /** The message that is on its way to the agent now; null when none is, and for a thread that is being deleted. Call under [gate]. */
  private fun givingNow(): CompletableDeferred<Unit>? = giving?.takeIf { !it.isCompleted }

  /** The agent has the message [next], or may have it: whoever sent it is told. [after] is [stops] as it was when the message left the queue. */
  private fun handedOver(next: Pending, after: Int) {
    val hadHeld = synchronized(gate) {
      if (givingPending === next) givingPending = null
      handed[next.message.id] = runningBatch.none { it === next }
      if (handed.size > HANDED_KEPT) handed.remove(handed.keys.first())
      runningBatch = runningBatch.filter { it !== next }
      val mine = next.heldOnDisk && next.heldAtClose == closes.get()
      next.heldOnDisk = false
      if (mine) diskChanges++
      mine
    }
    if (hadHeld) syncHeldOnDisk()
    // A message that carries the result of a card: the card is sent for good only now, when the agent has it.
    next.message.runCard?.let { j3.threads.RunYourselfCards.of(store).handedToAgent(threadId, it.card, it.run) }
    next.onAccepted()
    if (next.origin == MessageOrigin.USER) userSent(after)
  }

  /** Says once in the conversation why the message [id] was not sent now. */
  private fun sayItWaits(id: String) {
    val key = "waits-$id"
    if (store.transcript(threadId).any { it.key == key }) return
    store.append(threadId, TranscriptItem.Notice(key, SEND_NOW_WAITS, isError = false))
    store.flush(threadId)
  }

  /** Whether a subagent of the thread runs: one in the background that this session follows, or one that the running turn waits for. */
  private fun subagentsRun(): Boolean = runningSubagents(store.transcript(threadId), subagentTurn?.takeIf { running.get() }, followedTasks).isNotEmpty()

  /**
   * Gives the messages that wait to the agent, into the turn [number], while only subagents hold that turn open: an
   * agent can keep a turn open for as long as its subagents run. One at a time, in their order. Ends with the turn.
   * Nobody cuts it off: a message that the agent is asked to take must get its place.
   */
  private suspend fun giveWhileHeld(number: Long) {
    while (true) {
      val (gives, looks) = synchronized(gate) {
        if (retired || !workerActive || turnNumber != number) return
        mayGive() to couldGive()
      }
      // j3's own goes into the turn whether or not subagents hold it: the user pressed for it, or the agent waits for it.
      val own = synchronized(gate) {
        if (turnNumber != number) return
        val at = pending.indexOfFirst(::mayGiveOwn)
        if (at < 0) null
        else Given(pending.removeAt(at), stops to reservations, number, CompletableDeferred(), pressed = false, at = at).also {
          giving = it.over
          publishQueued()
        }
      }
      if (own != null) {
        try {
          giveToTurn(own)
        }
        catch (e: CancellationException) {
          throw e
        }
        catch (e: Exception) {
          LOG.warn("j3: a message of j3 for a running turn was not written (${e.javaClass.simpleName})")
        }
        continue
      }
      // A message the user steered while a plan, approval, or question waited goes into this turn once answered.
      val steeredAfterAnswer = synchronized(gate) {
        if (turnNumber != number) return
        val next = firstToGo()
        if (next != null && next.steerTurn == number && !waitingForUser() && mayGive()) {
          val at = pending.indexOf(next)
          Given(pending.removeAt(at), stops to reservations, number, CompletableDeferred(), pressed = false, at = at).also {
            giving = it.over
            givingPending = next
            publishQueued()
          }
        }
        else null
      }
      if (steeredAfterAnswer != null) {
        try {
          giveToTurn(steeredAfterAnswer)
        }
        catch (e: Exception) {
          rethrowControlFlowException(e)
          LOG.warn("j3: a steered message that waited for an answer was not written (${e.javaClass.simpleName})")
        }
        continue
      }
      // What another thread wrote is for the agent now: it goes by itself, also before what the user left for the end of the turn.
      val ofThread = synchronized(gate) {
        if (turnNumber != number) return
        val next = pending.firstOrNull { it.message.from != null && !it.message.durable && !forAnother(it) }
        if (next != null && mayGiveOfThread(next)) {
          val at = pending.indexOf(next)
          Given(pending.removeAt(at), stops to reservations, number, CompletableDeferred(), pressed = false, at = at).also {
            giving = it.over
            givingPending = next
            publishQueued()
          }
        }
        else null
      }
      if (ofThread != null) {
        try {
          giveToTurn(ofThread)
        }
        catch (e: Exception) {
          rethrowControlFlowException(e)
          LOG.warn("j3: a message of a thread for a running turn was not written (${e.javaClass.simpleName})")
        }
        continue
      }
      val held = if (looks) heldSince() else null
      synchronized(gate) {
        if (turnNumber != number) return
        // Said of an agent that takes no message into a turn: what waits goes when the turn ends.
        heldTurn = if (held != null) number else 0
        publishHold()
      }
      val quietSince = held.takeIf { gives }
      if (quietSince != null) heldStep?.invoke(HeldStep.JUDGED)
      val given = if (quietSince == null) null else synchronized(gate) {
        // What was looked at must still be so: the agent wrote nothing since, and asks nothing.
        if (turnNumber != number || !mayGive() || !stillQuiet(quietSince)) null
        else {
          val next = pending.removeAt(pending.indexOfFirst { !forAnother(it) })
          Given(next, stops to reservations, number, CompletableDeferred(), pressed = false).also {
            giving = it.over
            givingPending = next
            publishQueued()
          }
        }
      }
      if (given == null) withTimeoutOrNull(heldPollMs) { heldLook.receive() }
      else try {
        giveToTurn(given)
      }
      catch (e: CancellationException) {
        throw e
      }
      catch (e: Exception) {
        LOG.warn("j3: a message for a turn that subagents hold was not written (${e.javaClass.simpleName})")
      }
    }
  }

  /**
   * Whether the first message that waits may go into the running turn without a press: not after a Stop, not a Stop's,
   * which has a turn of its own, not an automatic one, which starts a turn when its time has come, not one that the agent
   * did not take before, and not a command of the agent's own, which starts a turn. A message behind such a one waits
   * with it. One of another thread's agent goes as that thread's ([toldFrom]). Call under [gate].
   */
  private fun mayGive(): Boolean = couldGive() && _canSteer.value && firstToGo()?.refusedIn != turnNumber

  /** Whether [message], which is j3's own, may go into the turn that runs now. Call under [gate]. */
  private fun mayGiveOwn(message: Pending): Boolean = message.message.durable && takesNow(message)

  /**
   * Whether [message], which another thread wrote, may go into the turn that runs now: not while the user is asked something, and not
   * before the agent wrote its first word of the turn, as it would say that no turn runs. Call under [gate].
   */
  private fun mayGiveOfThread(message: Pending): Boolean = takesNow(message) && !heldByStop(message) && !waitingForUser() && !heldForUser && !closing && agentSpokeAt != null

  /** Whether the running turn can take [message] by itself. Call under [gate]. */
  private fun takesNow(message: Pending): Boolean =
    !message.takenBack && !message.immediate && message.refusedIn != turnNumber && _canSteer.value && !retired && switching == null && openingSegment() == null &&
    !conversationDue() && running.get() && !noAgentYet && !stopRequested && !preempt && givingNow() == null && !agentChanges() && (modeDue == null || modeDue !== connection)

  /** The first message that waits for the agent of now: what was meant for an agent before is passed over, as by the worker. Call under [gate]. */
  private fun firstToGo(): Pending? = pending.firstOrNull { !forAnother(it) }

  /** [mayGive], but for what the agent itself can: whether it takes a message into a turn, and whether it did not take this one. Call under [gate]. */
  private fun couldGive(): Boolean {
    val next = firstToGo() ?: return false
    return !retired && !closing && switching == null && openingSegment() == null && !conversationDue() && running.get() && !noAgentYet && !stopRequested && !preempt && !heldForUser && givingNow() == null && !agentChanges() &&
           (modeDue == null || modeDue !== connection) && !next.immediate && next.origin != MessageOrigin.CONTROL && next.origin != MessageOrigin.AUTO && !next.takenBack && !next.message.text.trimStart().startsWith("/")
  }

  /**
   * The last word of the agent ([agentSpokeAt]) when only subagents hold the running turn open now ([heldBySubagents]).
   * Else null. Not under [gate]: it reads the store.
   */
  private fun heldSince(): Long? {
    val spoke = agentSpokeAt ?: return null
    val quiet = (System.nanoTime() - spoke) / 1_000_000
    if (quiet < heldQuietMs) return null
    val turn = subagentTurn ?: return null
    val working = store.get(threadId)?.state == ThreadState.WORKING && openPermissions.isEmpty() && openQuestions.isEmpty() &&
      pendingSetup == null && pendingNotes == null
    return spoke.takeIf { heldBySubagents(store.transcript(threadId), turn, followedTasks, working, quiet, heldQuietMs) }
  }

  /**
   * The one loop that runs turns. While turns end the ordinary way, what waits goes out together ([takeJoined]). After a stop or a
   * failure the rest wait: the user has to look first. A stop that arrives between two turns counts as well.
   *
   * A turn that the agent started by itself goes first: the agent works on it already. With [held] the messages
   * that wait are not sent after it. They were held for the user before this worker started. With [alone] the first message is
   * j3's own and goes, and those behind it stay so.
   */
  private suspend fun work(token: Long, held: Boolean = false, alone: Boolean = false) {
    // With [alone] the first message goes alone: those behind it were held for the user before, until a message of the user's frees them.
    var firstGone = false
    var lastEndedNormally = true
    var first = true
    // Whether the messages that wait stay in the queue when the own turns of this worker are over.
    var holds = held
    var endsHeld = false
    try {
      while (true) {
        if (!first) betweenTurns?.invoke()
        first = false
        // A message that the agent is asked to take can come back as the next one to send. It is asked only while a
        // turn runs, so no other message is on its way after this wait.
        while (true) (synchronized(gate) { givingNow() } ?: break).await()
        val nowWaiting = ArrayList<() -> Unit>()
        var own: OwnTurn? = null
        var ownAgent: AgentConnection? = null
        var pickedAfter = 0
        // Read before the gate: it can read a file.
        val began = synchronized(gate) { pending.size > 1 } && store.transcript(threadId).any { j3.ui.chat.startsTurn(it) }
        val batch = transition.withLock { synchronized(gate) {
          // A thread that is being deleted takes no own turn.
          // An own turn that was put aside is read also when its connection is gone: its events have an end then.
          // Nor does a thread whose agent changes: the change reads what is left of them.
          val takes = !retired && !heldAll
          val aside = if (takes) ownAside.removeFirstOrNull() else null
          val agent = aside?.first ?: connection
          own = aside?.second ?: if (takes) agent?.takeOwnTurn() else null
          if (own != null) {
            ownAgent = agent
            // After a Stop or a failure the messages wait for the user. An own turn that ends well does not send them.
            if (!preempt && pending.isNotEmpty() && !(lastEndedNormally && !stopRequested)) {
              if (!holds) leftBy = if (stopRequested) QueueHold.STOPPED else QueueHold.FAILED
              holds = true
            }
            // A message that was to start at once waits behind the own turn. It is shown as waiting.
            if (pending.any { it.immediate }) {
              pending.forEach { nowWaiting += it.nowWaiting() }
              publishQueued()
            }
            stopRequested = false
            turnNumber++
            endOffers()
            heldForUser = holds
            runsCommand = false
            publishHold()
            return@synchronized emptyList()
          }
          // Not for a thread that is being deleted: its own turn was not asked for, and waits for [revive].
          if (takes) ownDue = false
          // A thread that is being deleted starts no turn: what waits stays waiting.
          val goOn = if (!takes) false else if (preempt) true else lastEndedNormally && !stopRequested && !holds && !(alone && firstGone && behindOwn)
          // Where the messages are held for the user, one of j3's own still goes: it frees none of them.
          var at = if (goOn) nextToGo() else -1
          // So it does after a Stop, when the user let the agent go on before this worker was done with the stopped turn.
          val ownNext = at < 0 && takes && (if (stopRequested) goneOnAfter == stops else lastEndedNormally) && openingSegment() == null
          if (ownNext) at = pending.indexOfFirst { it.message.durable && !it.takenBack && !heldByCount(it) }
          // The thread that stopped this one wrote again: nobody else would go on. The rest goes after it, as when the turn was over before.
          if (at < 0 && takes && stopRequested && openingSegment() == null) at = pending.indexOfFirst(::startsAgain)
          val picked = if (at >= 0) pending.removeAt(at) else null
          if (picked == null) {
            // Decided and released in one step, so a message arriving now either sees this worker or starts its own.
            workerActive = false
            if (stopRequested) leftBy = QueueHold.STOPPED else if (!lastEndedNormally) leftBy = QueueHold.FAILED
            preempt = false
            // Nothing sends a Stop's message later: it is not the user's, and it must not go out by surprise.
            val stops = pending.filter { it.origin == MessageOrigin.CONTROL }
            pending.removeAll(stops)
            if (stops.isNotEmpty()) publishQueued()
            nowWaiting += stops.map { it.onDropped }
            // A limit that was over before this worker was done: nobody looks again for what j3 has to tell.
            if (!lastEndedNormally && !stopRequested) nowWaiting += {
              if (store.get(threadId)?.let { it.outcome == TurnOutcome.LIMITED && it.limitedUntil != null } == true) {
                ownOutOfQueue()
                drainDurableMessages()
              }
            }
            // A message that was to start at once and was stopped first is waiting like any other from here on, and
            // has to be shown as such: unseen, it would go out by surprise behind the next thing the user sends.
            if (pending.any { it.immediate }) {
              pending.forEach { nowWaiting += it.nowWaiting() }
              publishQueued()
            }
            publishHold()
            emptyList()
          }
          else {
            preempt = false
            stopRequested = false
            turnNumber++
            endOffers()
            firstGone = true
            val rest = holds || ownNext || (alone && behindOwn)
            // A worker that holds the messages for the user goes on doing so after the one that the user sent out of them.
            heldForUser = rest
            if (!rest) leftBy = null
            runsCommand = picked.message.text.trimStart().startsWith("/")
            // Where the others are held for the user, only j3's own go along.
            (listOf(picked) + if (began) takeJoined(picked, ownOnly = rest) else emptyList()).also {
              runningBatch = it
              pickedAfter = stops
              publishQueued()
            }
          }
        } }
        // Their senders are told outside the locks.
        for (tell in nowWaiting) try { tell() } catch (_: Exception) {}
        val woke = own
        val wokeAgent = ownAgent
        val closesBeforeTurn = closes.get()
        if (woke != null || batch.isNotEmpty()) synchronized(gate) { turnNumber }.let { number -> scope.launch { giveWhileHeld(number) } }
        if (woke != null && wokeAgent != null) {
          // Nobody asked for this turn, so nobody takes its failure. The kind of the failure only.
          lastEndedNormally = try {
            ownPicked?.invoke()
            runOwnTurn(wokeAgent, woke)
          }
          catch (e: CancellationException) {
            throw e
          }
          catch (e: Exception) {
            LOG.warn("j3: an own turn of the agent was not read to its end (${e.javaClass.simpleName})")
            false
          }
          if (closes.get() != closesBeforeTurn) lastEndedNormally = false
          continue
        }
        if (batch.isEmpty()) {
          // The turn that ended was the last without the user: another thread's message waits for `Continue`.
          endsHeld = true
          return
        }
        // An attachment can vanish or grow while its message waits. Such a message is not sent and not dropped: it
        // goes back to the head of the queue, where the user can edit or remove it, and the rest wait behind it.
        // The messages are out of the queue from here on. Whatever happens below, each either reaches the agent, or
        // goes back to the head of the queue, or its sender is told it was dropped: one of the three, always.
        var going = batch
        var accepted = false
        var held = false
        val tellHeld = ArrayList<() -> Unit>()
        /**
         * With [tellLater] its sender is told when the turn is over: the thread is made as it was first, and what the sender
         * writes of it stays. With [yields] the message only makes room for a turn of the agent's own, and goes after it.
         */
        fun hold(tellLater: Boolean = false, yields: Boolean = false) {
          held = true
          val tell = synchronized(gate) {
            runningBatch = emptyList()
            // Behind the one that the user pressed `Send now` on meanwhile.
            var place = if (preempt && pending.firstOrNull().let { it != null && it === pressed }) 1 else 0
            going.flatMap { next ->
              // Its schedule is used up, and was asked whether it may go: it waits as a message of its own, until the user acts
              // when it did not only make room.
              val waits = if (next.origin == MessageOrigin.AUTO) Pending(next.message, next.onAccepted, next.onDropped, origin = next.origin).also { it.takenBack = !yields || stopRequested } else next
              pending.add(place++, waits)
              next.releasedFor = null
              // A change of agent that was given up leaves it for the user, too.
              if (switchedIn == turnNumber) next.takenBack = true
              listOf(next.nowWaiting(), next.onHeld)
            }.also { publishQueued() }
          }
          for (each in tell) if (tellLater) tellHeld += each else try { each() } catch (_: Exception) {}
        }
        /** Only [bad] goes back, for the reason [problem]: it waits for the user. The others go on without it. */
        fun holdOnly(bad: Pending, problem: String) {
          synchronized(gate) {
            going = going.filter { it !== bad }
            runningBatch = runningBatch.filter { it !== bad }
            bad.takenBack = true
            pending.add(pending.indexOfFirst { !it.takenBack }.let { if (it < 0) pending.size else it }, bad)
            publishQueued()
          }
          try { bad.onHeld() } catch (_: Exception) {}
          store.append(threadId, TranscriptItem.Notice("attach-${System.nanoTime()}", notSent(problem), isError = true))
          store.flush(threadId)
        }
        try {
          val problems = LinkedHashMap<Pending, String>()
          for (next in batch) if (next.message.attachments.isNotEmpty()) try {
            withContext(Dispatchers.IO) { attachmentsProblem(next.message.attachments) }?.let { problems[next] = it }
          }
          catch (e: CancellationException) {
            throw e
          }
          catch (e: Exception) {
            problems[next] = "An attachment could not be looked at (${e.message ?: e.javaClass.simpleName})."
          }
          if (problems.size == batch.size) {
            hold()
            for (problem in problems.values) store.append(threadId, TranscriptItem.Notice("attach-${System.nanoTime()}", notSent(problem), isError = true))
            store.flush(threadId)
            lastEndedNormally = false
            continue
          }
          for ((bad, problem) in problems) holdOnly(bad, problem)
          val over = going.filterNot { stillGoes(it.message) }
          // All of them: [going] stays, and the end of this turn tells their senders.
          if (over.size == going.size) continue
          if (over.isNotEmpty()) {
            synchronized(gate) { going = going - over.toSet(); runningBatch = runningBatch - over.toSet() }
            for (each in over) try { each.onDropped() } catch (_: Exception) {}
          }
          lastEndedNormally = runTurn(going, onHeld = { later, yields -> hold(later, yields) }, onOneHeld = ::holdOnly) {
            accepted = true
            for (next in going) handedOver(next, pickedAfter)
          } && closes.get() == closesBeforeTurn
        }
        finally {
          val droppedHeld = synchronized(gate) {
            runningBatch = emptyList()
            going.count { next ->
              (!accepted && !held && next.heldOnDisk && !closing && next.heldAtClose == closes.get()).also { if (it) next.heldOnDisk = false }
            }.also { if (it > 0) diskChanges++ } > 0
          }
          if (droppedHeld) syncHeldOnDisk()
          // The turn ended before the agent got the messages: whoever sent one gets back what it was holding for it.
          // Not for a message that went back to the queue: that one is still on its way.
          if (!accepted && !held) for (next in going) next.onDropped()
          for (tell in tellHeld) try { tell() } catch (_: Exception) {}
        }
      }
    }
    finally {
      release(token)
      if (endsHeld) noteThreadsHeld()
    }
  }

  /** Whether [message] can go in one turn with others: no command of the agent's own, no schedule, nothing of a Stop, no answer that the user pressed. Call under [gate]. */
  private fun joins(message: Pending): Boolean {
    if (message.immediate || message.takenBack || message.onlyIf != null || message.origin == MessageOrigin.CONTROL || message.origin == MessageOrigin.AUTO) return false
    val sent = message.message
    if (sent.from == null && sent.text.trimStart().startsWith("/")) return false
    return !pressedByUser(sent)
  }

  /**
   * Takes out of the queue what goes in one turn with [first], in its order: the messages of threads and of j3, then those of the user. It
   * ends at the first message that goes alone, at a word of a thread behind one of the user's, and at the most that one turn takes. With
   * [ownOnly] only j3's own are taken. Nothing for a turn that carries the conversation to its agent. Call under [gate].
   */
  private fun takeJoined(first: Pending, ownOnly: Boolean): List<Pending> {
    if (!joins(first) || openingSegment() != null || conversationDue() || store.get(threadId)?.previous != null) return emptyList()
    val taken = ArrayList<Pending>()
    var pictures = picturesOf(first.message)
    var characters = lengthOf(first.message)
    var userSpoke = first.message.from == null
    for (next in pending) {
      if (forAnother(next) || (ownOnly && !next.message.durable) || (first.origin != MessageOrigin.USER && heldByStop(next))) continue
      if (!joins(next) || (userSpoke && next.message.from != null)) break
      pictures += picturesOf(next.message)
      characters += lengthOf(next.message)
      if (taken.size + 2 > JOINED_MESSAGES || pictures > j3.agents.MAX_IMAGES || characters > JOINED_CHARACTERS) break
      if (next.message.from == null) userSpoke = true
      taken += next
    }
    pending.removeAll(taken.toSet())
    return taken
  }

  private fun picturesOf(message: QueuedMessage): Int = message.attachments.count { it.kind == AttachmentKind.IMAGE }

  /** How many characters [message] brings into a turn, without the frames of j3. */
  private fun lengthOf(message: QueuedMessage): Int = writtenText(message).length + message.quotes.sumOf { it.text.length } + message.selections.sumOf { it.text?.length ?: 0 }

  private fun publishQueued() {
    _queued.value = pending.filter { !it.immediate }.map { it.message }
    publishHold()
  }

  /** Says anew what holds the messages that wait. Call under [gate]. */
  private fun publishHold() {
    keepWaiting()
    val messages = _queued.value
    val hold = if (messages.isEmpty()) null else queueHold()
    _queue.value = QueueView(messages, hold, gateWait.takeIf { hold == QueueHold.UPDATE })
  }

  /** [queue] as it is at this moment: also after a change of the thread or of the settings, which the session is not told of. */
  internal fun queueNow(): QueueView = synchronized(gate) {
    publishHold()
    _queue.value
  }

  /** Why the messages that wait were left for the user, when that is known. Null once one of them goes. Guarded by [gate]. */
  private var leftBy: QueueHold? = null

  /** The running turn is of a command of the agent's own: a new agent has not taken the thread over with it. Guarded by [gate]. */
  private var runsCommand = false

  /** What the turn that waits at the gate of its agent says of it; null when none waits there. Guarded by [gate]. */
  private var gateWait: String? = null
    set(words) {
      field = words
      _waitsForProgram.value = words != null
    }

  private val _waitsForProgram = MutableStateFlow(false)

  /** Whether a message waits until the program of the agent was updated or installed. */
  val waitsForProgram: StateFlow<Boolean> = _waitsForProgram

  /** The session is claimed with no turn: for a rewind or an undo. Guarded by [gate]. */
  private var claimedAside = false

  /** What holds the messages that wait. The rules are those of [nextToGo], [mayGive] and the worker: here they are only said. Call under [gate]. */
  private fun queueHold(): QueueHold? {
    if (retired || heldAll) return null
    val first = firstToGo() ?: return null
    // Kept for the user, by the message itself or by the worker.
    val left = if (first.origin == MessageOrigin.AUTO && first.takenBack) QueueHold.AUTO else leftBy ?: if (heldByStop(first)) QueueHold.STOPPED else QueueHold.WAITS
    return when {
      store.get(threadId)?.state == ThreadState.SETTLED -> QueueHold.WAITS
      !workerActive -> if (openingSegment() != null) QueueHold.NEW_AGENT else left
      claimedAside || preempt || givingNow() != null -> null
      stopRequested || heldByStop(first) -> QueueHold.STOPPED
      gateWait != null -> QueueHold.UPDATE
      openingSegment() != null && runsCommand && nextToGo() < 0 -> QueueHold.NEW_AGENT
      heldForUser || (first.takenBack && openingSegment() == null) -> left
      first.steerTurn == turnNumber && _canSteer.value && waitingForUser() -> QueueHold.AFTER_ANSWER
      heldTurn == turnNumber && couldGive() && !mayGive() -> QueueHold.AGENT_TAKES_NONE
      else -> QueueHold.AFTER_TURN
    }
  }

  private fun notSent(problem: String) = "Not sent: $problem The message is in the queue: edit it or remove it."

  /**
   * The number of the turn that starts next: one more than any turn that left a row. A turn whose message was refused
   * leaves rows and no message; the next turn must not write over them.
   */
  private fun nextTurn(items: List<TranscriptItem>): Int = (items.maxOfOrNull { j3.threads.turnNumberOf(it.key) ?: 0 } ?: 0) + 1

  /** One message of a turn: its row [key] in the conversation, and what goes with its words. */
  private class Part(val pending: Pending, var key: String) {
    val message: QueuedMessage = pending.message
    var selections: List<SelectionPayload> = emptyList()
    var quotes: List<ThreadQuote> = emptyList()
  }

  /**
   * What the steps of one turn ([runTurn]) hand on to each other. A field that a step sets is read by the steps after
   * it alone, and by the end of the turn ([endTurn]).
   */
  private inner class TurnRun(
    /** The messages of the turn, in their order. The words of the user stand last. Changed only by [composeMessage]. */
    var parts: List<Part>, val onHeld: (tellLater: Boolean, yields: Boolean) -> Unit, val onOneHeld: (message: Pending, problem: String) -> Unit, val onAccepted: () -> Unit,
    /** The conversation before this turn. */
    val before: List<TranscriptItem>,
    /** Counted by the messages that started a turn: a steered one went into a turn that was already there. */
    val turn: Int, val reducer: TranscriptReducer,
    /** Set when the agent that the user confirmed has another command since. */
    val target: Unstarted?,
    /** The number of closes when the turn began. */
    val closesBefore: Int,
  ) {
    /** The message that says what kind of turn it is: the last one, which is the user's when any of them is. */
    val lead: Part get() = parts.last()
    val message: QueuedMessage get() = lead.message
    val origin: MessageOrigin get() = lead.pending.origin
    val onlyIf: ((j3.threads.J3Thread) -> Boolean)? get() = lead.pending.onlyIf
    /** Null for messages that go together: these all go back to the queue, as only one of them could come back into the box. */
    val onNotStarted: ((String) -> Unit)? get() = parts.singleOrNull()?.pending?.onNotStarted

    /** As [Pending.sentNow]. */
    val sentNow: Boolean get() = lead.pending.sentNow
    val text: String get() = message.text

    /** A message of another thread's agent: written as that thread's, and handed over as its quote. */
    val from: j3.talk.ThreadFacts? get() = message.from

    /** The thread's first message, as far as the transcript goes: one that was refused is not in it. */
    val first: Boolean = before.none { j3.ui.chat.startsTurn(it) }

    /** The key of the [lead] in the conversation. */
    val row: String get() = lead.key

    /** What j3 tells by itself with this message. */
    val own = OwnWords()

    /** What takes the events of this turn. Null until the message is on its way to the agent. */
    var taken: TurnEvents? = null

    /** Set when the message is on its way to the agent: a turn that ended before it gave the agent nothing. */
    var handed = false
    var broken: String? = null

    /** The agent opened a turn of its own while the message waited for an update: that turn goes first, and the message after it. */
    var yields = false

    /** The gate of the agent, held until this turn has ended. */
    var pass: j3.agents.AgentGate.Pass? = null

    /** The connection this turn talks to, kept for the end of the turn: a failure drops the session's own reference. */
    var turnConnection: AgentConnection? = null

    /** Set when [onlyIf] said no: there was no turn, and nothing about one is written. */
    var noTurn = false

    /** Set when the thread was settled by then: there was no turn, and the message is kept. */
    var settled = false

    /** Set when the turn got as far as its folder: only then is there something to take a snapshot of afterwards. */
    var snapshots = false

    /** Before-turn checkpoint index and wall-clock start time for #100 artifact capture (independent of message type). */
    var beforeCheckpoint: Int? = null
    var turnStartMs: Long = 0L

    /** Set when the first message could not get its worktree: there was no turn, and the thread is as it was before. */
    var notStarted = false

    /** Set when the disk did not take the conversation that was to go: the message is back in the queue, and the thread says why. */
    var diskRefused = false

    /** Set when the message went to the agent, or may have. */
    var sent = false

    /** Set when the message went back to the queue already. */
    var backInQueue = false

    /** Why the agent was not started, or did not take the message, when the message goes back to the user. */
    var waitsFor: Unstarted? = null

    /** The first work of the agent on the message was seen: it has the message, whatever comes after. */
    val worked = AtomicBoolean(false)

    /** The live work before this turn. */
    var liveBefore: LiveWorkState? = null

    /** Says what became of the conversation that this turn was to carry, when the turn is over. */
    var handoverEnds: (() -> Unit)? = null

    /** The thread as it was before it was marked as working. */
    var was: j3.threads.J3Thread? = null

    // Of [beginTurn]: whether the message is a command of the agent's own, the thread that is continued, the worktree.
    var command = false
    var other: Continued? = null
    var made: WorktreeMade? = null

    /** Of [recordMessage]: the rows that say how the folder of the thread was made. They stay when the message comes back. */
    var ofFolder: Set<String> = emptySet()

    /** Of [recordMessage]: how many files without a readable name the thread had said before; null when nothing was said. */
    var unnamedBefore: Int? = null

    /** Of [recordMessage]: whom a Stop's message is for. */
    var stopFor: Any? = null

    /** Of [connectTurn]: the agent was started for this message, in a thread that has others. */
    var anew = false

    // Of [composeMessage]: the thread as the message is made for it, and what goes with the message.
    lateinit var asked: j3.threads.J3Thread
    var handoffDue = false
    var handsOver = false
    lateinit var mask: (String) -> String
    var notes: NotesNote? = null
    var notesResult: Continuation.Notes? = null
    /** The message carries the words about j3's tools. */
    var toolsTold = false
    var preface: String? = null
    var rules: j3.permissions.rules.ProjectRules? = null
    var offered: j3.threads.SentHandover? = null
    lateinit var outgoing: Message

    /** The agent of this turn. Only after [connectTurn]. */
    fun connection(): AgentConnection = checkNotNull(turnConnection)
  }

  /**
   * One turn. True when it ended the ordinary way: the agent finished, nothing failed and nobody stopped it.
   * [onHeld] is called instead of [onAccepted] when the messages turn out not to be sendable as they are (an
   * attachment gone, an agent that takes no images): nothing went to the agent and they are to be kept. Of several [messages] only
   * the one that cannot go is kept, by [onOneHeld], and the others go.
   */
  private suspend fun runTurn(
    messages: List<Pending>, onHeld: (tellLater: Boolean, yields: Boolean) -> Unit, onOneHeld: (message: Pending, problem: String) -> Unit, onAccepted: () -> Unit,
  ): Boolean {
    // The sweep of the session's start decides first what of an earlier run still lives: a reply that ends before
    // it would write its end time with work that is restored after it (#79 Call 4).
    swept.join()
    // Whether to stop is decided where the turn was picked, under the gate; resetting it here could erase a Stop
    // pressed in the moment between picking the turn and starting it.
    agentSpokeAt = null
    synchronized(gate) {
      noAgentYet = true
      running.set(true)
    }
    val before = store.transcript(threadId)
    val turn = nextTurn(before)
    val reducer = TranscriptReducer(turn, agentId = askingAgent())
    steered = false
    // The agent that the user confirmed has another command since: it is not started with the conversation before the user confirms that one.
    val target = store.get(threadId)?.let { t ->
      changedTarget(t, agentNow(t.agentId))?.let {
        talk.programChanged(threadId)
        Unstarted(switchWord("start.changed", it), SwitchProblem(SwitchProblem.Kind.CHANGED, t.agentId))
      }
    }
    val parts = messages.mapIndexed { at, next -> Part(next, partKey(turn, at)) }
    val run = TurnRun(parts, onHeld, onOneHeld, onAccepted, before, turn, reducer, target, closes.get())
    val sent: Boolean
    try {
      sent = beginTurn(run) && recordMessage(run) && connectTurn(run) && composeMessage(run) && sendMessage(run)
    }
    catch (e: Throwable) {
      // Cut off from outside (the app closing, a scope ending) or broken by something nobody handled: either way
      // the turn did not finish, and must not be recorded as if it had.
      run.broken = if (e is CancellationException) "The turn was interrupted." else (e.message ?: e.javaClass.simpleName)
      throw e
    }
    finally {
      // Each step on its own: a disk that refuses one write must not leave the thread marked as working for good.
      closeOpenCalls(reducer)
      try { run.handoverEnds?.invoke() }
      catch (e: Exception) { LOG.warn("j3: the end of a handover could not be noted (${e.javaClass.simpleName})") }
      try {
        closeOpenPermissions()
        withContext(NonCancellable) { answerGate.withLock { cancelQuestions(run.turnConnection, closeOpenQuestions()) } }
        // What a disk that refuses still has to take is written with the next item.
        try { store.flush(threadId) } catch (e: java.io.IOException) { if (!run.diskRefused) throw e }
      }
      finally {
        beforeTurnEnds?.invoke()
        // Under the gate a thread's stop checks [running] and marks the Stop under: the stop comes wholly before
        // this, and the turn ends STOPPED, or after it, and finds no turn that runs.
        synchronized(gate) {
          running.set(false)
          noAgentYet = false
        }
        try { endTurn(run) } finally { leaveGate(run) }
      }
    }
    // The message is the first of the queue again, and goes when the agent's own turn is over.
    if (run.yields) return !stopRequested
    return sent && run.taken?.endedNormally == true && !stopRequested
  }

  /** Marks the thread as working and makes its worktree. False when there is no turn for the message now. */
  private suspend fun beginTurn(run: TurnRun): Boolean {
    val message = run.message
    val origin = run.origin
    val onlyIf = run.onlyIf
    val onNotStarted = run.onNotStarted
    val text = run.text
    val from = run.from
    val first = run.first
    val target = run.target
    _startProblem.value = null
    _switchProblem.value = null
    // Marked as working before the message is written: the other way round there is a moment in which the
    // thread shows a new message and still looks idle, and whoever looks then takes the turn for finished.
    store.update(threadId) {
      // One step with marking the thread as working: whatever the user did to the thread before this is seen
      // here, and whatever they do after it finds a running turn.
      if ((onlyIf != null && !onlyIf(it)) || !stillAsked(controlIds[message.id])) {
        run.noTurn = true
        return@update it
      }
      if (target != null) {
        run.settled = true
        return@update it
      }
      // A thread that was settled since the message was taken starts no turn: a turn would open it again.
      if (!takesMessage(it)) {
        run.settled = true
        return@update it
      }
      run.was = it
      titleState?.let { st -> synchronized(st.lock) { st.sentThisTurn = false; st.turnEndedNormally = false; st.retried = false; st.refused = null } }
      val autoTitle = if (first && !it.isReview && from == null) {
        text.trim().lineSequence().first().ifBlank { message.attachments.firstOrNull()?.name ?: message.quotes.firstOrNull()?.let { q -> quoteHead(q.title, q.turn, q.plain) } ?: "" }.take(TITLE_LENGTH)
      }
      else null
      val existingOwn = j3.threads.effectiveOwnName(it)
      val nextTitle = if (existingOwn != null) it.title else (autoTitle ?: it.title)
      val nextOwn = if (existingOwn != null && autoTitle != null) existingOwn.copy(automatic = autoTitle) else it.ownName
      val nextNameToSend = if (first && !it.isReview && from == null && existingOwn == null && autoTitle != null && text.isNotBlank()) {
        j3.threads.maskedSessionName(autoTitle, text.take(j3.threads.FIRST_PROMPT_MAX_CHARS), talk.secretsOf(threadId))?.let { masked ->
          j3.threads.NameToSend(masked, store.nextTitleNumber(threadId, it), nextTitle)
        }
      }
      else it.nameToSend
      it.copy(
        state = ThreadState.WORKING, title = nextTitle, ownName = nextOwn, nameToSend = nextNameToSend,
        turnStartedAt = System.currentTimeMillis(), turnDurationMs = null, outcome = null, problem = null, question = false,
        usage = it.usage?.copy(turnTokens = null),
        subagents = it.subagents.filter { child -> child.liveChild }, subagentsRan = 0,
        // A new turn is the user acting: what was noted about a limit that ended the last one is over.
        limitedUntil = null, continueAt = null, continueAskedAt = null, limitDismissed = false,
      )
    }
    if (run.noTurn) return false
    if (run.settled) {
      // A Stop's message does not wait for the user in the queue: it is dropped, and the stop is let go.
      if (origin == MessageOrigin.CONTROL) return false
      if (target != null && origin == MessageOrigin.USER && onNotStarted != null) {
        onNotStarted(target.words)
        _switchProblem.value = target.problem
        return false
      }
      // Not sent and not dropped: it waits in the queue, where the user can edit or remove it.
      run.onHeld(false, false)
      if (target != null) _switchProblem.value = target.problem?.copy(inQueue = true)
      store.append(threadId, TranscriptItem.Notice("settled-${System.nanoTime()}", notSent(target?.words ?: "this thread is settled."), isError = true))
      store.flush(threadId)
      return false
    }
    // The conversation of another thread that goes with this message is read now, before anything is made or
    // recorded: what is handed over is what that thread said at Start.
    // Never with another message than the user's own: what the user chose to continue goes with it.
    run.command = text.trimStart().startsWith("/")
    val handsOverNow = origin == MessageOrigin.USER && !run.command
    run.other = if (handsOverNow) readContinued() else null
    val other = run.other
    // The worktree is made before the message is recorded. A first message whose worktree cannot be made leaves
    // no trace: the thread is not started, and the sender has the message back with the reason.
    // Another agent's words never name this thread's branch or folder: its title does.
    run.made = if (other?.gone == true) null else makeWorktree(if (from != null) store.get(threadId)?.title.orEmpty() else text)
    val problem = if (other?.gone == true) continueGone(other.title) else run.made?.problem
    // The thread that was to be continued is gone: said once, and the next press starts this thread by itself.
    if (other?.gone == true) store.update(threadId) { if (it.continues == other.id) it.copy(continues = null, continuesTitle = null) else it }
    if (problem != null && first) {
      run.notStarted = true
      run.was?.let { old ->
        store.update(threadId) {
          beforeTurn(it, old)
        }
      }
      _startProblem.value = problem
      try { onNotStarted?.invoke(problem) } catch (_: Exception) {}
      return false
    }
    return true
  }

  /** Writes the message into the conversation, prepares the folder and takes its snapshot. False when the message cannot go on. */
  private suspend fun recordMessage(run: TurnRun): Boolean {
    val message = run.message
    val turn = run.turn
    val first = run.first
    val reducer = run.reducer
    val other = run.other
    subagentTurn = "t$turn-"
    // From here the turn ends by [finishTurn]: the live work knows the reply.
    // The turn of a Stop's message is a control turn: it keeps the reply, its Ended and its last words.
    run.stopFor = controlIds.remove(message.id)
    val control = run.stopFor != null
    controlTurn = if (control) turn else null
    synchronized(transcriptOrder) {
      run.liveBefore = _liveWork.value
      live(LiveSignal.TurnStarted(turn.toLong(), System.currentTimeMillis(), control))
    }
    for (part in run.parts) {
      // What was selected in files goes with the words; the thread keeps the files and the lines, not the text.
      val sent = part.message
      part.selections = selectionsOf(sent.text, sent.selections, sent.selectionsFolder)
      part.quotes = quotesOf(sent.text, sent.quotes)
      writeMessage(part, joined = part !== run.parts.first(), stop = control)
      // Taken in a folder the thread has left since, in the moment before the session had the message: said, not sent.
      if (part.selections.isEmpty() && sent.selections.isNotEmpty() && takesSelection(sent.text)) store.append(threadId, reducer.notice(SELECTION_NOT_SENT, isError = false))
    }
    if (other?.gone == true) {
      // A thread that has messages keeps this one, with the reason under it.
      store.append(threadId, reducer.notice(continueGone(other.title), isError = true))
      return false
    }
    val rows = store.transcript(threadId).mapTo(HashSet()) { it.key }
    if (!prepareWorkspace(turn, first, reducer, run.made)) return false
    if (run.made != null) run.ofFolder = store.transcript(threadId).mapNotNullTo(HashSet()) { item -> item.key.takeIf { it !in rows } }
    run.snapshots = true
    run.turnStartMs = System.currentTimeMillis()
    // The folder as it is before the agent hears of the message. The message is on show already and is written
    // again with the number of its snapshot.
    val before = snapshotBefore(turn)
    if (store.get(threadId)?.isReview == true) lookBefore(turn, before)
    (before as? j3.checkpoints.TakeResult.Done)?.taken?.let { taken ->
      run.beforeCheckpoint = taken.snapshot.index
      val keys = run.parts.mapTo(HashSet()) { it.key }
      store.transcript(threadId).filter { it.key in keys }.filterIsInstance<TranscriptItem.UserMessage>().forEach { store.append(threadId, it.copy(checkpoint = taken.snapshot.index)) }
      run.unnamedBefore = unnamedSaid
      sayUnnamed(taken, "t$turn-unnamed")
    }
    return true
  }

  private class TitleSend(val entry: j3.threads.NameToSend, val sessionId: String?, val agentId: String)

  /** Per-connection state and single-flight queue for `session/set_title` (#99); nothing leaks across connections. */
  private inner class TitleConnState(val connection: AgentConnection) {
    val lock = Any()
    var sentThisTurn = false
    var refused: j3.threads.NameToSend? = null
    var turnEndedNormally = false
    var retried = false
    var lastSend: TitleSend? = null

    val queue: TitleQueue = TitleQueue(
      scope,
      send = { entry ->
        if (this@ThreadSession.connection !== connection || !connection.canSetTitle) return@TitleQueue false
        val snapshot = store.get(threadId) ?: return@TitleQueue false
        if (j3.threads.effectiveNameToSend(snapshot)?.number != entry.number) return@TitleQueue false
        synchronized(lock) { lastSend = TitleSend(entry, snapshot.sessionId, snapshot.agentId) }
        val ok = connection.setTitle(entry.text)
        if (!ok) {
          val currentNow = store.get(threadId)?.let { j3.threads.effectiveNameToSend(it) }
          val stillCurrent = currentNow != null && currentNow.number == entry.number
          val retryNow = synchronized(lock) {
            if (this@ThreadSession.connection !== connection || !stillCurrent) false
            else if (turnEndedNormally && !retried) {
              retried = true
              refused = null
              true
            }
            else {
              refused = entry
              false
            }
          }
          if (retryNow && currentNow != null && this@ThreadSession.connection === connection) {
            queue.offer(currentNow)
          }
        }
        else {
          synchronized(lock) {
            if (refused?.number == entry.number) refused = null
          }
        }
        ok
      },
      onSent = { entry ->
        if (this@ThreadSession.connection !== connection) return@TitleQueue
        val sentFor = synchronized(lock) { lastSend?.takeIf { it.entry.number == entry.number } } ?: return@TitleQueue
        store.clearNameToSendIfMatch(threadId, entry.number, sentFor.sessionId, sentFor.agentId)
      },
    )
  }

  private val titleStateLock = Any()
  @Volatile private var titleState: TitleConnState? = null

  private fun titleStateFor(conn: AgentConnection): TitleConnState = synchronized(titleStateLock) {
    val existing = titleState
    if (existing != null && existing.connection === conn) existing
    else TitleConnState(conn).also { titleState = it }
  }

  /** Sends [entry] to the active agent connection if it supports session titles (#99). Never starts an agent. */
  internal fun sendTitleIfActive(entry: j3.threads.NameToSend) {
    val conn = connection ?: return
    if (!conn.canSetTitle) return
    titleStateFor(conn).queue.offer(entry)
  }

  /** Sends a pending name at most once per turn, on the first non-failure event (or good end). */
  private fun sendDueTitleOnFirstEvent() {
    val conn = connection ?: return
    val state = titleStateFor(conn)
    val shouldSend = synchronized(state.lock) {
      if (state.sentThisTurn) false else {
        state.sentThisTurn = true
        true
      }
    }
    if (!shouldSend) return
    val due = store.get(threadId)?.let { j3.threads.effectiveNameToSend(it) } ?: return
    sendTitleIfActive(due)
  }

  /** If the first-event title send was refused (or finishes refused later), retry it once after a clean turn end. */
  private fun retryRefusedTitleIfDue() {
    val conn = connection ?: return
    val state = titleStateFor(conn)
    val retry = synchronized(state.lock) {
      state.turnEndedNormally = true
      val pending = state.refused
      if (pending != null && !state.retried) {
        state.retried = true
        state.refused = null
        pending
      }
      else null
    } ?: return
    val current = store.get(threadId)?.let { j3.threads.effectiveNameToSend(it) } ?: return
    if (current.number == retry.number) sendTitleIfActive(current)
  }

  /** Gets the agent for the message. False when there is none, and after a Stop. */
  private suspend fun connectTurn(run: TurnRun): Boolean {
    val reducer = run.reducer
    if (stopRequested) {
      // Stopped while the worktree was being set up: the agent is not even started.
      store.append(threadId, reducer.notice("Stopped.", isError = false))
      return false
    }
    if (!passGate(run)) return false
    val connectionBefore = connection
    // What an earlier start left is not this one's.
    startWaits = null
    val carries = run.origin == MessageOrigin.USER && !run.command
    val connection = connectFor(run.stopFor, reducer, run.parts.firstNotNullOfOrNull { it.message.approvedFor }, run.closesBefore, carries) ?: return false.also {
      run.waitsFor = startWaits
      startWaits = null
    }
    run.anew = connection !== connectionBefore && !run.first
    run.turnConnection = connection
    // A Stop comes before this and is seen below, or finds a turn that has its agent.
    synchronized(gate) { noAgentYet = false }
    if (synchronized(gate) { startedWith.first } != null) lookBeside(agent.id)
    if (stopRequested) {
      // Stopped while the agent was still starting (or being downloaded): nothing has been sent to it yet.
      store.append(threadId, reducer.notice("Stopped.", isError = false))
      return false
    }
    return true
  }

  /**
   * Waits for an update or an install of the thread's agent, and holds its gate for this turn. A Stop and a close end the
   * wait, and leave an agent that is there as it is: false then, and the thread says why.
   */
  private suspend fun passGate(run: TurnRun): Boolean {
    val reducer = run.reducer
    fun agentsGate() = j3.agents.gateId(store.get(threadId)?.agentId ?: agent.id)
    fun ends() = stopRequested || closes.get() != run.closesBefore
    var waited = false
    // The user can be asked something in a turn of the agent's own, and an update can take long: no message holds it up.
    fun ownFirst() = waited && synchronized(gate) { ownDue && connection != null }
    while (true) {
      val id = agentsGate()
      val name = agentNow(id)?.name ?: agent.name
      val pass = j3.agents.AGENT_GATE.enter(id, j3.agents.GateUse.TURN, waits = {
        waited = true
        val words = j3.agents.changingNotice(name, it)
        synchronized(gate) { gateWait = words; publishHold() }
        store.append(threadId, reducer.notice(words, isError = false))
      }, stop = { ends() || ownFirst() })
      synchronized(gate) { gateWait = null; publishHold() }
      if (pass == null && !ends()) {
        run.yields = true
        return false
      }
      if (pass == null || ends()) {
        pass?.leave(null)
        if (stopRequested) stoppedBeforeStart(reducer) else closedBeforeStart(reducer)
        return false
      }
      run.pass = pass
      if (agentsGate() == id) return true
      // The agent of the thread is another one since: it has a gate of its own.
      run.pass = null
      pass.leave(null)
    }
  }

  /** The program behind a launcher can change without its file: it is looked at once a day, beside a message, for the next one. */
  private fun lookBeside(agentId: String) {
    scope.launch(Dispatchers.IO) {
      try { j3.agents.AgentPrograms.refreshIfDue(agentId) }
      catch (e: Exception) { rethrowControlFlowException(e) }
    }
  }

  /** The turn has ended. An agent that was let go in it holds the gate until its processes are gone. */
  private fun leaveGate(run: TurnRun) {
    val pass = run.pass ?: return
    // Each once: also one whose stop is over already and left a process, or could not tell.
    val ends = synchronized(gate) { letGo.filter { !it.toldGate && !hasEnded(it) }.onEach { it.toldGate = true }.mapNotNull { it.ended } }
    if (ends.isEmpty()) return pass.leave(null)
    pass.leave(java.util.concurrent.CompletableFuture.allOf(*ends.toTypedArray()).handle { _, _ ->
      val said = ends.map { try { it.getNow(null) } catch (_: Exception) { null } ?: j3.agents.AgentEnd(unsure = true) }
      j3.agents.AgentEnd(said.flatMap { it.notEnded }, said.any { it.unsure })
    })
  }

  /** Makes what the agent is sent: the message with the conversation, the notes and the rules that are due. False when it cannot go as it is. */
  private suspend fun composeMessage(run: TurnRun): Boolean {
    holdUnsendable(run)
    val message = run.message
    val origin = run.origin
    val text = run.text
    val from = run.from
    val turn = run.turn
    val before = run.before
    val reducer = run.reducer
    val command = run.command
    val other = run.other
    val anew = run.anew
    val attachments = run.parts.flatMap { it.message.attachments }
    val connection = run.connection()
    // After a cut the agent starts anew, and the thread said so where it was cut. The conversation that is kept
    // goes with this message as text, once. Not with a command of the agent's own, which must stand at the start:
    // then it goes with the message after. Only with a message of the user's own.
    // A session that could not be resumed is given the conversation as well: [stored] made it due.
    if (anew && !resumed) store.update(threadId) { if (it.handoffIfNew && !it.handoffDue) it.copy(handoffDue = true) else it }
    val asked = store.get(threadId) ?: return false
    val segment = asked.segment
    val handoffDue = asked.handoffDue
    val handsOver = handoffDue && origin == MessageOrigin.USER && !command
    if (anew && !resumed && !handoffDue) {
      val canResume = synchronized(gate) { startedWith?.second }
      store.append(threadId, reducer.notice(j3.agents.restartNotice(agent.id, agent.name, canResume), isError = false))
    }
    // No secret that j3 knows goes with a conversation: those of its own tools, in this thread and in the one that is continued, too.
    val secrets = talk.secretsOf(threadId) + other?.id?.let(talk::secretsOf).orEmpty()
    val mask = handoffMask(secrets)
    val shownBefore = visibleItems(before)
    val handover = when {
      !handsOver -> null
      segment > 0 -> switchText(shownBefore, mask)?.text
      else -> handoffText(shownBefore, mask)
    }
    // What the agent is sent. The message is kept and shown as the user wrote it.
    // The conversation of another thread, under a head that names it. Its branch is named when this folder started from it.
    fun continuedText(hasNotes: Boolean) = other?.context?.let { context ->
      val now = store.get(threadId)
      val head = context.head(titleWithoutSecrets(other.title, other.firstPrompt, secrets), other.branch?.takeIf { now?.worktreePath != null && now.baseBranch == it }, hasNotes, mask)
      handoffText(other.shown, mask, head = head) ?: listOf(HANDOFF_START, head, HANDOFF_END).joinToString("\n\n")
    }
    // The pieces of other threads stand first, each under the line that says whose words they are.
    // Of several messages each stands in its own frame, and the user's come last, without one.
    val words = run.parts.joinToString("\n\n") { part ->
      if (part.message.from != null) toldFrom(part.message, run.own)
      else withQuotes(part.quotes, withSelections(part.selections, part.message.text), ::maskedQuoteTitle)
    }
    val told = if (from != null) words else withNotes(run.own, text, words)
    // The notes of the thread: made once, with their headings, and the agent is told where they are in front of
    // the first message; again with the first message after its context was summarised or its session began
    // anew, also when [connect] let an open agent go for a changed program. The path only: j3 never sends what is in them, and never writes in them again.
    // Not in a thread that changed its agent and shows a rewind: the notes can say what the rewind hid.
    // Nor with a message that leaves the other conversation due: the one that carries it makes the notes.
    var notes = if ((segment > 0 && shownBefore.any { it is TranscriptItem.Cut }) || (asked.continues != null && other == null)) null else notesNote(text, anew = anew && !resumed)
    // Its tools, at the same moments, for an agent that does not read their instructions; and what a long command of the last turn cost.
    val plain = from != null || !text.trimStart().startsWith("/")
    val begins = run.first || (anew && !resumed)
    // Kept until a message can have them: the notes are not told of in each thread, and a command of the agent's own takes nothing in front of it.
    if (begins) toolWordsDue = true
    val toolWords = if (plain && (notes != null || toolWordsDue) && talkTools != null) talk.toolWords(threadId) else null
    val reminder = if (plain && !begins && talk.reminds()) j3.talk.commandReminder(asked.agentId, shownBefore) else null
    // The project's rules, read now from its own j3.json: in front of the first message this agent session gets,
    // and again when they changed since. Not in front of a command of the agent's own, which must stand at the start.
    val rules = if (from == null && text.trimStart().startsWith("/")) null else store.get(threadId)?.let { projectRulesOf(it.projectPath) }
    val preface = rules?.let { j3.permissions.rules.rulesPreface(it) }?.takeIf { words -> rulesSentOn.let { it == null || it.first !== connection || it.second != words } }
    fun prepare(): Message {
      val continued = continuedText(notes != null)
      return Message(
        j3.permissions.rules.withRules(preface, j3.threads.withNotes(listOfNotNull(notes?.text, toolWords, reminder).joinToString("\n\n").ifEmpty { null }, when {
          // A rewind in a thread that still owes the other conversation: both go, each in its own frame.
          continued != null -> withHandoff(continued, withHandoff(handover, told))
          else -> withHandoff(handover, told)
        })),
        attachments,
      )
    }
    var outgoing = prepare()
    // Only now is it known what this agent takes: the first message of a thread is written before the agent starts.
    // And only now are the files read: what is read here is what is sent, so nothing can change in between.
    var refusal = when {
      attachments.isEmpty() -> null
      takesNoPicture(attachments) -> NO_IMAGES
      else -> connection.check(outgoing)
    }
    val notesResult = if (refusal == null) other?.context?.startNotes(store, threadId) else null
    if (notesResult?.available == false && notes != null) {
      // Do not point the agent at an unsafe path. Check attachments again against the exact message we send.
      notes = null
      outgoing = prepare()
      if (attachments.isNotEmpty()) refusal = connection.check(outgoing)
    }
    if (refusal != null) {
      // Back in the queue first, then out of the transcript: the message is always in one of the two. Nothing
      // went to the agent, so it is not recorded as said; it is written again when it does go out.
      run.backInQueue = true
      run.onHeld(false, false)
      for (part in run.parts) store.remove(threadId, part.key)
      store.append(threadId, TranscriptItem.Notice("attach-${System.nanoTime()}", notSent(refusal), isError = true))
      return false
    }
    // The very text that goes is on the disk with the message before anything is sent: after a crash j3 finds how far it got.
    val row = run.row
    val offered = handover?.let { j3.threads.SentHandover(segment, UUID.randomUUID().toString(), asked.agentId, agent.name, j3.ui.chat.sentTo(agent), it, HandoverState.OFFERED) }
    if (offered != null) {
      if (!writeHandover(row, offered)) {
        run.diskRefused = true
        run.backInQueue = true
        if (notesResult?.made == true) other?.context?.takeBackNotes(store, threadId)
        run.onHeld(false, false)
        store.remove(threadId, row)
        try { store.append(threadId, TranscriptItem.Notice("handover-${System.nanoTime()}", notSent(HANDOVER_NOT_SAVED), isError = true)) }
        catch (_: java.io.IOException) {}
        return false
      }
      switchSeams.reached(SwitchStep.RECORDED)
    }
    run.asked = asked
    run.handoffDue = handoffDue
    run.handsOver = handsOver
    run.mask = mask
    run.notes = notes
    run.notesResult = notesResult
    run.toolsTold = toolWords != null
    run.preface = preface
    run.rules = rules
    run.offered = offered
    run.outgoing = outgoing
    return true
  }

  /** Whether [attachments] have a picture and the agent takes none. */
  private fun takesNoPicture(attachments: List<Attachment>): Boolean = attachments.any { it.kind == AttachmentKind.IMAGE } && _promptCapabilities.value?.images == false

  /** Of several messages those whose files the agent does not take go back to the queue, and the rows of the others close up. One message alone is left to [composeMessage]. */
  private suspend fun holdUnsendable(run: TurnRun) {
    if (run.parts.size < 2) return
    val connection = run.connection()
    val refused = LinkedHashMap<Part, String>()
    for (part in run.parts) {
      val files = part.message.attachments
      val problem = if (files.isEmpty()) null else if (takesNoPicture(files)) NO_IMAGES else connection.check(Message(part.message.text, files))
      if (problem != null) refused[part] = problem
    }
    if (refused.isEmpty() || refused.size == run.parts.size) return
    val keys = run.parts.map { it.key }
    val rows = store.transcript(threadId).associateBy { it.key }
    val stay = run.parts.filter { it !in refused }
    // In the queue first, then out of the conversation: each message is always in one of the two.
    for ((part, problem) in refused) run.onOneHeld(part.pending, problem)
    val words = stay.map { rows.getValue(it.key) }
    for ((at, part) in stay.withIndex()) {
      part.key = keys[at]
      store.append(threadId, words[at].startingAt(part.key, joined = at > 0))
    }
    for (key in keys.drop(stay.size)) store.remove(threadId, key)
    run.parts = stay
  }

  /** The row of a message that starts a turn, alone or [joined] with the one before it, under the key [key]. */
  private fun TranscriptItem.startingAt(key: String, joined: Boolean): TranscriptItem = when (this) {
    is TranscriptItem.UserMessage -> copy(key = key, steer = joined, joined = joined)
    is TranscriptItem.FromThread -> copy(key = key, steer = joined, joined = joined)
    else -> this
  }

  /** Sends the message and takes the events of the agent to the end of the turn. */
  private suspend fun sendMessage(run: TurnRun): Boolean {
    val origin = run.origin
    val text = run.text
    val from = run.from
    val turn = run.turn
    val row = run.row
    val reducer = run.reducer
    val worked = run.worked
    val other = run.other
    val connection = run.connection()
    val asked = run.asked
    val segment = asked.segment
    val handoffDue = run.handoffDue
    val handsOver = run.handsOver
    val mask = run.mask
    val notes = run.notes
    val notesResult = run.notesResult
    val preface = run.preface
    val rules = run.rules
    val offered = run.offered
    val outgoing = run.outgoing
    // Whether the message may go: null until the connection asked, right before it goes.
    val went = java.util.concurrent.atomic.AtomicReference<Boolean>()
    val opens = handsOver || asked.opening || asked.previous != null || (other != null && !other.gone)
    suspend fun agentWorks() {
      // What the agent did before the message went is no work on it.
      if (!opens || went.get() != true || !worked.compareAndSet(false, true)) return
      try {
        offered?.let { writeHandover(row, it.copy(state = HandoverState.TAKEN)) }
        switchSeams.reached(SwitchStep.WORKED)
        switchSeams.reached(SwitchStep.COMMITTING)
        val carried = origin == MessageOrigin.USER && (handsOver || !handoffDue)
        store.update(threadId) { now ->
          delivered(now, segment, carried, offered?.attempt).let { if (other != null && it.continues == other.id) it.copy(continues = null, continuesTitle = null) else it }
        }
        // The agent did not take its session up, and got the conversation instead: said once, when it has it.
        if (handsOver && sessionLost) {
          sessionLost = false
          if (offered != null) store.append(threadId, reducer.notice(newSessionWords(), isError = false))
        }
        // Both threads keep a line of what went from one to the other, with the way to the other.
        if (other != null) {
          val notice = reducer.notice(continuedNotice(other.title), isError = false)
          other.context?.links(notice)?.forEach { store.append(threadId, it) }
          if (notesResult != null) store.append(threadId, reducer.notice(notesResult.message, isError = !notesResult.available))
        }
      }
      catch (e: CancellationException) { throw e }
      // The answer of the agent is not lost for it. The conversation then stays due, or is found taken at the next start.
      catch (e: Exception) { LOG.warn("j3: a handover that was taken could not be noted (${e.javaClass.simpleName})") }
    }
    if (opens) run.handoverEnds = {
      // Not sent, or refused by an agent that wants a sign-in and did nothing: the conversation was not given.
      if (!worked.get()) {
        if (went.get() != true || run.taken?.signInRefused == true) {
          if (offered != null) writeHandover(row, null)
        }
        // It went, and nobody knows whether the agent has it. It stays due, and there is no way back that is free.
        else store.update(threadId) { reached(it, segment) }
        // The conversation goes again, and the path of the notes with it. The notes are made anew then: the other thread can have changed.
        if (notesResult?.made == true) other?.context?.takeBackNotes(store, threadId)
        if (other != null && notes != null && !asked.notesTold) store.update(threadId) { if (it.notesTold) it.copy(notesTold = false) else it }
      }
    }
    // What was typed first is kept with the thread: it is offered again without this conversation being read.
    // Only now: a first message that was refused is not in the conversation, and is not the thread's first prompt.
    // A write that fails does not hold the message back: the conversation still says the prompt.
    if (run.first && from == null) try {
      j3.ui.chat.keptFirstPrompt(text).takeIf { it.isNotEmpty() }?.let { typed -> store.update(threadId) { if (it.firstPrompt == null) it.copy(firstPrompt = typed) else it } }
    }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) {}
    /** Notes what goes with the message, at the moment it goes. A message that is taken back before tells the agent nothing. */
    fun goesNow() {
      // From here the message is on its way to the agent: whoever sent it may let go of what it was built from.
      // Not earlier: a turn that ends before this point (no worktree, agent would not start, stopped) delivered nothing.
      run.handed = true
      run.own.gone()
      // Before the sender is told: `Continue` and a word of the user begin the count anew there.
      if (run.parts.all { withoutUser(it.pending) }) store.note(threadId) { j3.threads.turnWithoutUser(it) }
      run.onAccepted()
      if (run.toolsTold) toolWordsDue = false
      if (preface != null && rules != null) {
        rulesSentOn = connection to preface
        // The line under the message says the rules went with it.
        (store.transcript(threadId).firstOrNull { it.key == row } as? TranscriptItem.UserMessage)?.let { sent ->
          store.append(threadId, sent.copy(rulesSent = j3.permissions.rules.SentRules(rules.never, rules.ask)))
        }
      }
      val path = notes
      if (path != null) try {
        store.update(threadId) { it.copy(notesTold = true, notesDue = null) }
        path.said?.let { store.append(threadId, reducer.notice(it, isError = false)) }
      }
      // A write that fails does not hold the message back: it goes with the path, which is what is then kept as told.
      catch (e: CancellationException) { throw e }
      catch (_: Exception) {}
      // The message is on the disk before the thread says that something went: after a crash it shows a turn with no end.
      if (asked.previous != null) store.flush(threadId)
      if (asked.previous != null) store.update(threadId) { now -> now.previous?.takeIf { now.segment == segment && !it.tried }?.let { now.copy(previous = it.copy(tried = true)) } ?: now }
      if (offered != null) writeHandover(row, offered.copy(state = HandoverState.SENT))
    }
    // The other threads of the quotes keep a line of what went, with the way to this one: written once the agent
    // shows that it has the message, not before. A message that never reached it is not called sent.
    var linksDue = true
    fun handedOver() {
      if (linksDue) {
        linksDue = false
        for (part in run.parts) if (part.quotes.isNotEmpty()) linkQuotes(part.quotes, part.key, turn)
      }
    }
    val number = synchronized(gate) { turnNumber }
    sentToAgent?.invoke(outgoing.text)
    val dispatch = Dispatch {
      switchSeams.reached(SwitchStep.CLAIMING)
      val inMode = backInMode(connection) && readsOnly(connection)
      val autoBlocked = agent.learnsModes && store.get(threadId)?.permissionMode?.let { supervisedInAutomaticMode(it, _reportedModes.value) } == true
      // One step with a Stop and a close: they came first, and nothing goes, or the message went before them.
      val goes = synchronized(gate) { turnNumber == number && !stopRequested && !retired && switching == null && this.connection === connection && modeDue !== connection && inMode && readsNow(connection) && !autoBlocked }
      // The agent left the mode of its review since: the message waits for its next start.
      if (!goes && autoBlocked) {
        // Said once, with the message that goes back to the queue ([endTurn]).
        run.waitsFor = Unstarted(supervisedBlockedWords(_reportedModes.value))
      }
      else if (!goes && (!inMode || modeDue === connection || !readsNow(connection))) {
        run.waitsFor = Unstarted(switchWord("review.left", agent.name))
        stopReviewer(connection)
      }
      if (goes) goesNow()
      went.set(goes)
      if (goes) run.sent = true
      goes
    }
    val events = TurnEvents(connection, reducer, number, masks = mask.takeIf { asked.opening }, onTaken = { agentWorks() }) { if (went.get() == true) handedOver() }
    run.taken = events
    val promptAt = System.currentTimeMillis()
    // Takes the turns that the agent opened by itself after this message was picked and before its prompt started.
    // The connection ended such a turn when the prompt started, so its events have an end. They are rows of this
    // turn. Its end is not the end of this turn. Its requests still wait at the agent, and are asked as requests
    // of this turn. A turn that is open, or that started after the prompt, is not read here: it comes after the
    // prompt on the wire, and a turn that is open has no end to wait for. The worker runs it after this turn.
    suspend fun takeOver() {
      // Each own turn of this connection that waits, the oldest first: the turns that were put aside, then the
      // turns that the connection has.
      val waiting = ArrayDeque<OwnTurn>()
      synchronized(gate) {
        val mine = ownAside.filter { it.first === connection }
        ownAside.removeAll(mine)
        mine.mapTo(waiting) { it.second }
      }
      while (true) waiting += connection.takeOwnTurn() ?: break
      // The last turn that came before the prompt on the wire: the prompt ended it, or it ended before the prompt.
      // Each turn before it is older, so it came before the prompt also. The connection knows the border: a turn
      // that opened and ended after [promptAt] can still stand before the prompt. The time is for a connection
      // that does not tell.
      val last = waiting.indexOfLast { own -> own.endedBy.let { it == "prompt" || (it != null && (own.beforePrompt || own.startedAt < promptAt)) } }
      try {
        // Not cut short: each of these turns has ended, so the read is short. A cut in the middle would leave
        // the rest to another reader, which has no knowledge of the rows and the calls of this one.
        if (last >= 0) withContext(NonCancellable) {
          repeat(last + 1) {
            waiting.first().events.collect { if (it !is AgentEvent.TurnEnded) events.take(it, ofPrompt = false) }
            waiting.removeFirst()
          }
          // What the agent says to the message starts a new row, under the rows of its own turn.
          synchronized(transcriptOrder) { reducer.split() }
        }
      }
      finally {
        // The turns that this turn does not read, and a turn whose read failed: the worker runs them.
        if (waiting.isNotEmpty()) synchronized(gate) { for (own in waiting.reversed()) ownAside.addFirst(connection to own) }
      }
    }
    // One reader at a time: the watch and the collect of the prompt take events only with this lock.
    val reading = Mutex()
    val promptSpoke = AtomicBoolean(false)
    kotlinx.coroutines.coroutineScope {
      // An agent can hold the prompt behind a request of the own turn that the prompt took over. Then the prompt
      // gives no event, and the request must reach the user all the same. So the session looks for that turn also
      // while the prompt is quiet. From the first event of the prompt, the collect does this.
      val watch = launch {
        while (!promptSpoke.get()) {
          reading.withLock { if (!promptSpoke.get()) takeOver() }
          delay(ownTakeOverMs)
        }
      }
      synchronized(gate) { browserPrompt = number }
      try {
        connection.prompt(outgoing, dispatch).collect { event ->
          promptSpoke.set(true)
          reading.withLock {
            takeOver()
            events.take(event)
          }
        }
      }
      finally {
        synchronized(gate) { browserPrompt = null }
        if (pendingNotes != null) withContext(NonCancellable) { answerGate.withLock { finishNotes(null) } }
      }
      promptSpoke.set(true)
      // A prompt that gave no event after it took an own turn over: the work of that turn is still kept.
      reading.withLock { takeOver() }
      watch.cancel()
    }
    // The events stopped with no end: the agent is gone, and an answer will not come. A Stop explains it as well.
    // The session was closed before the message went.
    if (run.waitsFor != null && went.get() == false) Unit
    else if (!events.sawEnd && went.get() == false && !stopRequested) closedBeforeStart(reducer)
    // A message that was taken back before it went is explained by the Stop too.
    else if (!events.sawEnd && (went.get() == false || synchronized(gate) { forcedStopTurn == number })) {
      store.append(threadId, reducer.notice("Stopped.", isError = false))
    }
    else if (!events.sawEnd && !stopRequested) {
      run.broken = "The agent stopped without an answer."
      awaitCodexExit(connection)
      dropConnection()
    }
    return true
  }

  /** What the chat says when the agent did not take its session up and the conversation went with the message. */
  private fun newSessionWords(): String = synchronized(gate) { startedWith.first }
    ?.let { j3.agents.versionWord("chat.newSession", agent.name, it) } ?: j3.agents.versionWord("chat.newSessionOnly", agent.name)

  /** For a test: false when what is written behind a press never runs, as when j3 ends. */
  internal var writesLater = true

  /** The stored messages of j3 that are in the queue or on their way. */
  private val drainingDurable = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

  /** What j3 stored for the agent and an earlier run of j3 did not deliver goes out now: each once, in the order in which it was stored. */
  internal fun deliverStored() {
    store.note(threadId) { j3.threads.letCommandTextGo(j3.threads.dropDurableOfSettled(it)) }
    j3.talk.recoverPendingQuestionReplies(store, threadId)
    drainDurableMessages()
  }

  /** The words of j3 to its own thread come from this sender. */
  private fun ownSender(thread: j3.threads.J3Thread) = j3.talk.ThreadFacts(threadId, "j3", "j3", thread.projectPath, thread.state, thread.branch, thread.archivedAt != null)

  /**
   * Puts the stored messages of j3 that may go into the queue: from there they go into the running turn, start one together, or wait as the
   * queue says. Each is reserved before it is there, so that two looks never send it twice. It is noted as handed over when the agent has it
   * ([OwnWords]).
   */
  internal fun drainDurableMessages(): Boolean {
    // One look sends at a time, so that the messages keep their order. A look that comes meanwhile is made by that one.
    if (drainLooks.getAndIncrement() != 0) return false
    var any = false
    try {
      while (true) {
        val seen = drainLooks.get()
        while (drainNext()) any = true
        if (drainLooks.compareAndSet(seen, 0)) return any
      }
    }
    catch (e: Throwable) {
      drainLooks.set(0)
      throw e
    }
  }

  /** The looks at the stored messages that were asked for since the one that sends began. 0: none sends. */
  private val drainLooks = java.util.concurrent.atomic.AtomicInteger()

  private fun drainNext(): Boolean {
    val thread = store.get(threadId) ?: return false
    // A limit holds the thread: it waits for the next turn, as the user's own messages would do no better.
    if (j3.usage.isLimited(thread, System.currentTimeMillis() / 1000)) {
      thread.limitedUntil?.let(::lookAgainAt)
      return false
    }
    val next = j3.threads.nextDurableToDrain(thread, drainingDurable.toSet()) ?: return false
    if (!drainingDurable.add(next.id)) return false
    // Another look can have sent it, and let its place go, since the thread was read.
    if (store.get(threadId)?.durableMessages?.any { it.id == next.id && it.state == j3.threads.DurableState.WAITING && !it.held } != true) {
      drainingDurable.remove(next.id)
      return drainNext()
    }
    val ids = setOf(next.id)
    return submit(
      Message(j3.threads.durableLabel(listOf(next))),
      onAccepted = { drainDurableMessages() },
      onDropped = { drainingDurable.removeAll(ids) },
      from = ownSender(thread), note = true, durable = true, durableIds = ids, durableSourceKeys = setOfNotNull(next.sourceKey),
    ) != null
  }

  private val limitLook = java.util.concurrent.atomic.AtomicReference<Job?>()

  /** Looks again for what j3 has to tell when the limit of the thread is over, at [until] (seconds since 1970). In steps: a Mac that slept is late by one at most. */
  private fun lookAgainAt(until: Long) {
    val look = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
      while (true) delay((until * 1000 - System.currentTimeMillis()).takeIf { it > 0 }?.coerceAtMost(60_000) ?: break)
      drainDurableMessages()
    }
    limitLook.getAndSet(look)?.cancel()
    look.start()
  }

  /** After a Stop: what j3 had to tell leaves the queue and waits for `Continue`. */
  private fun holdOwnAfterStop() {
    // Noted first: a look at the same time finds it held, or what it put into the queue is taken out below.
    store.note(threadId) { j3.threads.holdDurableAfterStop(it) }
    ownOutOfQueue()
  }

  /** What j3 has to tell and what is in the queue leaves it. It stays stored with the thread. */
  private fun ownOutOfQueue() {
    val taken = synchronized(gate) {
      pending.filter { it.message.durable }.also { all ->
        pending.removeAll(all)
        all.forEach(::notPressed)
        if (all.isNotEmpty()) publishQueued()
      }
    }
    for (each in taken) drainingDurable.removeAll(each.message.durableIds)
  }

  /** `Continue` over the box: all that waits goes as one message, and the count begins anew. When it does not go after all, both are as before. */
  internal fun continueFromHold(): Boolean {
    val before = store.get(threadId) ?: return false
    fun waits(message: j3.threads.DurableMessage) = message.state == j3.threads.DurableState.WAITING && message.kind != j3.threads.DurableKind.PASSIVE_NOTE
    val reserved = before.durableMessages.filter { waits(it) && drainingDurable.add(it.id) }
    // Read again under the reservation, as in [drainDurableMessages].
    val still = store.get(threadId)?.durableMessages?.filter(::waits)?.mapTo(HashSet()) { it.id }.orEmpty()
    val waiting = reserved.filter { it.id in still }
    drainingDurable.removeAll(reserved.filter { it.id !in still }.mapTo(HashSet()) { it.id })
    synchronized(gate) { goneOnAfter = stops }
    store.note(threadId) { j3.threads.resetAutoContinueOnUserAction(it) }
    // What the count held in the queue goes on too, after what goes now.
    val counted = !before.stopHeld && before.autoContinueCount >= j3.threads.AUTO_CONTINUE_LIMIT
    if (waiting.isEmpty()) {
      val token = synchronized(gate) { if (counted && !retired && !workerActive && nextToGo() >= 0) claim() else null }
      token?.let { launchWorker(it) }
      return token != null
    }
    val ids = waiting.mapTo(LinkedHashSet()) { it.id }
    val sent = submit(
      Message(j3.threads.durableLabel(waiting)),
      // The user pressed: none of these counts as a turn without them.
      onAccepted = { store.note(threadId) { it.copy(autoContinueCount = 0) }; drainDurableMessages() },
      onDropped = {
        drainingDurable.removeAll(ids)
        store.note(threadId) { now ->
          if (now.durableMessages.none { it.id in ids && it.state == j3.threads.DurableState.WAITING }) now
          else now.copy(continueWaiting = true, stopHeld = before.stopHeld, autoContinueCount = before.autoContinueCount, durableMessages = now.durableMessages.map { if (it.id in ids && before.stopHeld) it.copy(held = true) else it })
        }
      },
      from = ownSender(before), note = true, durable = true, durableIds = ids, durableSourceKeys = waiting.mapNotNullTo(LinkedHashSet()) { it.sourceKey },
    )
    if (counted) synchronized(gate) { behindOwn = false }
    return sent != null
  }

  /** Finishes the turn, or undoes its start when the message never went. After the turn counts as running no more. */
  private fun endTurn(run: TurnRun) {
    // Nothing of it went, or it is noted by now.
    run.own.back()
    val origin = run.origin
    val turn = run.turn
    val worked = run.worked
    // No turn started: nothing of a turn is finished, and what the thread says of its last turn stays.
    val endedNormally = run.taken?.endedNormally == true
    // The user changed the agent before the message went: the turn did not happen, and the message waits again.
    val old = run.was
    val switches = synchronized(gate) { switching != null || switchedIn == turnNumber }
    val inTurn = !run.backInQueue && !run.noTurn && !run.settled && !run.notStarted && old != null
    // The agent that the user changed to did not take the message: it did not start, was stopped before the message
    // went, or answered it with its request for a sign-in and nothing else.
    val signIn = run.sent && run.taken?.signInRefused == true && !worked.get()
    val refused = inTurn && old?.opening == true && origin == MessageOrigin.USER && (!run.sent || signIn)
    val opened = refused && !switches
    // A message whose files the agent refuses, or whose context the disk does, waits in the queue again: it never went either.
    if (run.noTurn || run.settled || run.notStarted || run.backInQueue) lookForgets(turn)
    val takenBack = inTurn && ((!run.sent && (run.waitsFor != null || switches || run.yields)) || refused)
    if (takenBack && old != null) {
      lookForgets(turn)
      if (opened) {
        // A Stop and a close are the user's: they need no reason.
        if (signIn) run.waitsFor = unstarted(SwitchProblem.Kind.SIGN_IN)
        else if (run.waitsFor == null && !stopRequested && closes.get() == run.closesBefore) run.waitsFor = unstarted(SwitchProblem.Kind.START, startNotice(turn))
      }
      if (refused && signIn) letRefusedGo(old)
      // An agent that did not start, in a thread that did not change it: said in the line over the box, not in the chat.
      // After a change of agent, one of the queue that met no program waits in its place too.
      // So is one that cannot be kept to the reading of its review, or that is another program than the one that was picked for it.
      val review = store.get(threadId)?.isReview == true
      val failed = run.waitsFor?.problem?.takeIf {
        (it.kind.ofStart || (review && (it.kind == SwitchProblem.Kind.MODE || it.kind == SwitchProblem.Kind.CHANGED))) && !switches && (!old.opening || (it.kind.ofProgram && !run.sentNow))
      }
      // The first message of a review that an agent asked for is j3's own: it waits in no queue, whatever kept it from going (#92).
      val back = run.onNotStarted?.takeIf { if (failed == null) opened || (origin == MessageOrigin.USER && store.get(threadId)?.asked != null) else run.sentNow }
      // One of j3's own is kept when it made room for a turn of the agent's own, and an automatic one when its agent did not
      // start. What a change of agent took back was for the one before.
      val kept = when (origin) {
        MessageOrigin.USER, MessageOrigin.THREAD, MessageOrigin.NOTE -> true
        MessageOrigin.CONTROL -> run.yields && !switches
        MessageOrigin.AUTO -> (run.yields || run.waitsFor != null) && !switches
      }
      // It stays the message of its Stop, for the connection that the Stop was for.
      if (kept) run.stopFor?.let { controlIds[run.message.id] = it }
      // Given back first, and then taken out of the chat: it is always in one of the two.
      takeBackStart(turn, old, run.liveBefore, run.taken?.ownNotices.orEmpty(), if (back != null) ({ back(run.waitsFor?.words.orEmpty()) }) else if (kept) ({ run.onHeld(true, run.yields) }) else null, if (failed != null) run.ofFolder else emptySet())
      // What was said of the files in the snapshot is gone from the chat: the next try says it.
      run.unnamedBefore?.let { unnamedSaid = it }
      // The commit that the work is measured from is looked up anew when the thread starts.
      if (failed != null && run.first) store.update(threadId) { if (it.worktreePath == null) it.copy(baseCommit = old.baseCommit) else it }
      if (back != null) _switchProblem.value = run.waitsFor?.problem
      else if (failed != null) { if (kept) _switchProblem.value = failed.copy(inQueue = true, messageId = run.parts.first().message.id) }
      else run.waitsFor?.takeIf { origin != MessageOrigin.CONTROL }?.let {
        if (it.problem?.kind == SwitchProblem.Kind.CHANGED) _switchProblem.value = it.problem.copy(inQueue = true)
        store.append(threadId, TranscriptItem.Notice("start-${System.nanoTime()}", notSent(it.words), isError = true))
      }
      store.flush(threadId)
    }
    else if (!run.noTurn && !run.settled && !run.notStarted) finishTurn(turn, endedNormally && !stopRequested, run.broken, run.taken?.limits?.values.orEmpty().filter { it.status == REJECTED }, run.snapshots, handed = run.handed, reason = run.taken?.reason, byUser = origin == MessageOrigin.USER, beforeCheckpoint = run.beforeCheckpoint, turnStartMs = run.turnStartMs)
    // Only now: until the turn is over its message could still go back, and it needs its text then.
    val told = run.parts.flatMapTo(HashSet()) { it.message.durableIds }
    if (told.isNotEmpty() && store.get(threadId) != null) store.note(threadId) { j3.threads.letCommandTextGo(it, told) }
    // A turn that ended by itself answered what other threads asked with it: each is offered that answer, once.
    if (!run.noTurn && !run.settled && !run.notStarted && endedNormally && !stopRequested) offerAnswers(turn)
  }

  /** The key of the message at [at] among those that start the turn [turn] together. */
  private fun partKey(turn: Int, at: Int): String = if (at == 0) j3.threads.turnKey(turn) else "t$turn-j$at"

  /** Writes [part], which starts a turn or goes [joined] with the message that does, into the conversation. [stop]: it is a Stop's. */
  private fun writeMessage(part: Part, joined: Boolean, stop: Boolean) {
    val key = part.key
    val message = part.message
    val agentId = store.get(threadId)?.agentId
    val from = message.from
    if (from != null) store.append(threadId, TranscriptItem.FromThread(key, from.id, from.title, from.agent, writtenText(message), note = message.note, agentId = agentId, steer = joined, j3 = message.durable, joined = joined))
    else {
      store.append(threadId, TranscriptItem.UserMessage(key, message.text, attachments = message.attachments, steer = joined, selections = refs(part.selections), quotes = part.quotes.map { it.ref }, agentId = agentId, stop = stop, joined = joined))
      talk.userSpoke(threadId)
      typedLast = message.typed?.let { key to it }
    }
  }

  /**
   * [connect] for a message. A Stop's message, which is for [stopFor], starts no agent and goes to no other one: null
   * then, and the message is let go.
   */
  private suspend fun connectFor(stopFor: Any?, reducer: TranscriptReducer, approvedFor: j3.threads.AgentIdentity?, closesBefore: Int, carries: Boolean): AgentConnection? {
    if (stillAsked(stopFor)) {
      val made = connect(reducer, approvedFor, closesBefore, starts = stopFor !is AgentConnection, carries = carries && stopFor == null)
      if (made == null && stopFor !is AgentConnection) return null
      if (stopFor !is AgentConnection || made === stopFor) return made
    }
    startWaits = Unstarted("")
    return null
  }

  /** Why a message did not go, in [words] for a notice; [problem] when it was to start the agent that the user changed to. */
  private class Unstarted(val words: String, val problem: SwitchProblem? = null)

  /** The agent of the thread did not take a message because of [kind], with [detail] for the user. Known secrets are masked. */
  private fun unstarted(kind: SwitchProblem.Kind, detail: String? = null, version: String? = null): Unstarted {
    val shown = detail?.let(handoffMask(talk.secretsOf(threadId)))
    val words = when (kind) {
      SwitchProblem.Kind.SIGN_IN -> switchWord("start.signIn", agent.name)
      SwitchProblem.Kind.TIME -> switchWord("start.time", agent.name, shown.orEmpty())
      SwitchProblem.Kind.OLD_AGENT -> switchWord("start.old", shown.orEmpty())
      SwitchProblem.Kind.IN_USE -> switchWord("start.inUse", agent.name)
      SwitchProblem.Kind.CHANGED -> switchWord("start.changed", agent.name)
      SwitchProblem.Kind.MODE -> shown.orEmpty()
      SwitchProblem.Kind.START, SwitchProblem.Kind.NOT_INSTALLED, SwitchProblem.Kind.LOCATED_GONE, SwitchProblem.Kind.TOO_OLD ->
        shown ?: version?.let { j3.agents.versionWord("start.didNotStart", agent.name, it) } ?: switchWord("start.failed", agent.name)
    }
    return Unstarted(words, SwitchProblem(kind, store.get(threadId)?.agentId ?: agent.id, shown, version = version))
  }

  /** Why the start of the agent failed as [e]; [version] is that of its installed program, when the start found it. The words of an agent or its adapter are not kept: they can hold anything. */
  private fun unstarted(e: Throwable, version: String?): Unstarted = when {
    j3.agents.needsSignIn(e) -> unstarted(SwitchProblem.Kind.SIGN_IN)
    e is j3.agents.ProgramProblem -> unstarted(when (e.kind) {
      j3.agents.ProgramProblem.Kind.NOT_INSTALLED -> SwitchProblem.Kind.NOT_INSTALLED
      j3.agents.ProgramProblem.Kind.LOCATED_GONE -> SwitchProblem.Kind.LOCATED_GONE
      j3.agents.ProgramProblem.Kind.TOO_OLD -> SwitchProblem.Kind.TOO_OLD
    }, e.message)
    e is j3.agents.StartTooLong -> unstarted(SwitchProblem.Kind.TIME, e.within)
    e is j3.agents.SessionInUse -> unstarted(SwitchProblem.Kind.IN_USE)
    else -> unstarted(SwitchProblem.Kind.START, (e as? j3.agents.AgentStartProblem)?.message, version)
  }

  /** What j3 said last in the turn [turn] of why it could not go on: before an agent answers, each such line is j3's own. */
  private fun startNotice(turn: Int): String? =
    (store.transcript(threadId).lastOrNull { it is TranscriptItem.Notice && it.isError && it.key.startsWith("t$turn-") } as? TranscriptItem.Notice)?.text

  /**
   * Lets the agent go that answered the message with its request for a sign-in: it can have read its sign-in at its
   * start. What went with the message counts as not told, as it was in [old].
   */
  private fun letRefusedGo(old: j3.threads.J3Thread) {
    dropConnection()
    store.update(threadId) { if (it.segment == old.segment) it.copy(sessionId = null, notesTold = old.notesTold, notesDue = old.notesDue) else it }
  }

  /** The title of [quote] as this thread's agent is told it: without the secrets that j3 knows in both threads. A page or a file keeps its own. */
  private fun maskedQuoteTitle(quote: ThreadQuote): String =
    if (quote.plain) quote.title
    else titleWithoutSecrets(quote.title, store.get(quote.fromThread)?.firstPrompt, talk.secretsOf(quote.fromThread) + talk.secretsOf(threadId))

  /** [now] with what the start of a turn changed as it was in [old]. A thread that was settled meanwhile stays settled. */
  private fun beforeTurn(now: j3.threads.J3Thread, old: j3.threads.J3Thread): j3.threads.J3Thread {
    val nowOwn = j3.threads.effectiveOwnName(now)
    val oldOwn = j3.threads.effectiveOwnName(old)
    val userClearedDuringStart = oldOwn != null && nowOwn == null
    val restoredTitle = when {
      nowOwn != null -> now.title
      userClearedDuringStart -> oldOwn.automatic
      else -> old.title
    }
    val restoredOwn = when {
      nowOwn != null -> nowOwn.copy(automatic = oldOwn?.automatic ?: old.title)
      userClearedDuringStart -> null
      else -> old.ownName
    }
    val restoredSend = when {
      nowOwn != null -> now.nameToSend
      userClearedDuringStart -> {
        val draft = now.copy(title = restoredTitle, ownName = null, nameToSend = null, firstPrompt = old.firstPrompt)
        j3.threads.nameFor(draft, talk.secretsOf(threadId))?.let { j3.threads.NameToSend(it, store.nextTitleNumber(threadId, now), restoredTitle) }
      }
      else -> old.nameToSend
    }
    // Restore only turnTokens when the session ID did not change; preserve replacement session usage otherwise.
    val restoredUsage = if (now.sessionId == old.sessionId) {
      now.usage?.copy(turnTokens = old.usage?.turnTokens) ?: old.usage
    }
    else now.usage
    return now.copy(
      state = if (now.state == ThreadState.SETTLED) ThreadState.SETTLED else old.state, title = restoredTitle, ownName = restoredOwn, nameToSend = restoredSend, turnStartedAt = old.turnStartedAt,
      turnDurationMs = old.turnDurationMs, usage = restoredUsage,
      outcome = old.outcome, problem = old.problem, question = old.question, subagents = old.subagents.filter { !it.liveChild } + now.subagents.filter { it.liveChild }, subagentsRan = old.subagentsRan,
      limitedUntil = old.limitedUntil, continueAt = old.continueAt, continueAskedAt = old.continueAskedAt, limitDismissed = old.limitDismissed,
      firstPrompt = old.firstPrompt,
    )
  }

  /**
   * Undoes the start of the turn [turn], whose message never went to the agent: the thread is as it was in [old], and
   * the message leaves the conversation with every notice of its start. It goes back to the queue first ([onHeld]), so
   * that it is always in one of the two; null for a message of j3's own, which is not kept. No end is told to anybody.
   * The rows [ofFolder] stay: what they say of the thread's folder is still so.
   */
  private fun takeBackStart(turn: Int, old: j3.threads.J3Thread, live: LiveWorkState?, ownNotices: Set<String>, onHeld: (() -> Unit)?, ofFolder: Set<String>) {
    onHeld?.invoke()
    subagentTurn = null
    subagentsSeen = false
    controlTurn = null
    for (item in store.transcript(threadId)) {
      // What the agent did by itself in that moment is its work, and stays.
      val ofStart = item is TranscriptItem.UserMessage || item is TranscriptItem.FromThread || item is TranscriptItem.Notice
      if (ofStart && item.key.startsWith("t$turn-") && item.key !in ownNotices && item.key !in ofFolder) store.remove(threadId, item.key)
    }
    synchronized(transcriptOrder) {
      live?.let { live(LiveSignal.TurnWithdrawn(turn.toLong(), it)) }
      if (store.get(threadId) != null) store.update(threadId) { beforeTurn(it, old) }
    }
  }

  /** The handover that went last to the agent of the segment [segment], or was to go; null when there is none. */
  private fun newestHandover(items: List<TranscriptItem>, segment: Int?): j3.threads.SentHandover? =
    items.asReversed().firstNotNullOfOrNull { item -> (item as? TranscriptItem.UserMessage)?.handover?.takeIf { it.segment == segment } }

  /** Writes [handover] with the message [key], on the disk before this returns. False when the disk did not take it, and when the message is gone. */
  private fun writeHandover(key: String, handover: j3.threads.SentHandover?): Boolean {
    val message = store.transcript(threadId).lastOrNull { it.key == key } as? TranscriptItem.UserMessage ?: return false
    return store.appendFlushed(threadId, message.copy(handover = handover))
  }

  /**
   * Finishes what a crash left of the newest handover of the segment that runs. The agent took it: the thread is written
   * as after its delivery. Else nobody knows whether the agent has it: it stays due. Reads a file: not for the UI thread.
   */
  private fun finishHandover() {
    val thread = store.get(threadId) ?: return
    if (!thread.handoffDue && !thread.opening && thread.previous == null) return
    // Something went to the new agent, and the app ended before the turn had its end: a command carries no record. Nobody
    // knows what the agent has, so the way back is not free any more. A turn that ended has its duration.
    if (thread.previous?.tried == true) {
      val last = store.peekTranscriptOrNull(threadId)?.lastOrNull { it is TranscriptItem.UserMessage && !it.steer } as? TranscriptItem.UserMessage
      if (last != null && last.agentId == thread.agentId && last.seconds == null) store.update(threadId) { reached(it, thread.segment) }
    }
    val newest = newestHandover(store.peekTranscriptOrNull(threadId) ?: return, thread.segment) ?: return
    // Done with before: what is due now became due after it.
    if (newest.attempt == thread.handoffSettled) return
    store.update(threadId) {
      // The message that carried it carried the conversation of a thread that is continued, too.
      if (newest.state == HandoverState.TAKEN) delivered(it, newest.segment, carried = true, attempt = newest.attempt).copy(continues = null, continuesTitle = null) else reached(it, newest.segment)
    }
  }

  /**
   * One turn that the agent started by itself, with no message of the user. Its rows are a part of the last turn
   * of the thread: their keys start with `t<turn>-o<part>-`. It writes no message, takes no snapshot before it, and
   * leaves the title and the limit fields of the thread. A settled thread stays settled. True when the turn ended
   * the ordinary way.
   */
  private suspend fun runOwnTurn(connection: AgentConnection, own: OwnTurn): Boolean {
    // Before [running]: a Stop that finds a turn that runs finds also which own turn it is.
    ownRead = own
    agentSpokeAt = null
    running.set(true)
    var taken: TurnEvents? = null
    var broken: String? = null
    val before = store.transcript(threadId)
    val turn = (nextTurn(before) - 1).coerceAtLeast(1)
    val part = j3.threads.nextOwnPart(before, turn)
    val reducer = TranscriptReducer(turn, part = part, agentId = askingAgent())
    steered = false
    try {
      store.update(threadId) {
        j3.threads.turnWithoutUser(it).copy(
          state = if (it.state == ThreadState.SETTLED) ThreadState.SETTLED else ThreadState.WORKING,
          turnStartedAt = own.startedAt, turnDurationMs = null, outcome = null, problem = null, question = false,
          usage = it.usage?.copy(turnTokens = null),
          subagents = it.subagents.filter { child -> child.liveChild }, subagentsRan = 0,
        )
      }
      // It is of the last message of a review: the folder is looked at once more after it.
      if (store.get(threadId)?.isReview == true) reviewLooks.reopen(turn)
      subagentTurn = "t$turn-o$part-"
      // A turn of the agent's own: it runs, and it is no reply of the user.
      synchronized(transcriptOrder) { live(LiveSignal.TurnStarted(ownGeneration(turn, part), own.startedAt, control = true)) }
      val number = synchronized(gate) { turnNumber }
      val events = TurnEvents(connection, reducer, number) {}
      events.own = true
      taken = events
      // A Stop that came after the worker picked this turn found no turn to cancel. It is applied now, whatever
      // the first event of the turn is. Read after [running] was set: this turn or that Stop sees the other.
      // A turn that ended at the agent gets no cancel: its events have an end, and the cancel would stop the next
      // turn of the agent.
      if (stopRequested) {
        events.stopRepeated = true
        if (own.endedBy == null) scope.launch { cancelTurn(number) }
      }
      // Claude's record tells the end of a turn. No other agent has such a record.
      if (agent.id == j3.agents.AgentDefinitions.claude.id) {
        ownOpen = own
        followOwnTurn(connection)
      }
      // The end of a background command wakes the agent. One more read of the record finds the notice of that end,
      // so it stands before the work. The events wait in the channel of the own turn. The wait has a limit.
      // A follower that still starts is waited for in the same limit.
      if (followedTasks.isNotEmpty()) withTimeoutOrNull(ownNoticeWaitMs) {
        followerStart?.join()
        synchronized(followLock) { follower }?.round()
      }
      own.events.collect { events.take(it) }
      // The events stopped with no end: the agent is gone. A Stop explains it as well.
      if (!events.sawEnd && !stopRequested) {
        broken = "The agent stopped."
        dropIfCurrent(connection)
      }
    }
    catch (e: Throwable) {
      broken = if (e is CancellationException) "The turn was interrupted." else (e.message ?: e.javaClass.simpleName)
      throw e
    }
    finally {
      // The follower ends when no task runs.
      if (ownOpen === own) ownOpen = null
      // The session reads this turn no more. A turn that is still open at the connection gets its end there: a
      // request of it does not wait with no reader.
      if (own.endedBy == null) try { own.end("reader") } catch (_: Exception) {}
      ownEndedBy = own.endedBy
      // Each step on its own, as at the end of a turn of a prompt.
      closeOpenCalls(reducer)
      try {
        closeOpenPermissions()
        withContext(NonCancellable) { answerGate.withLock { cancelQuestions(connection, closeOpenQuestions()) } }
        store.flush(threadId)
      }
      finally {
        // As for a turn of a message: one step against a thread's stop ([stopRunningTurn]).
        synchronized(gate) { running.set(false) }
        ownRead = null
        // No answer is offered to another thread: no message of this turn asked for one.
        finishTurn(turn, taken?.endedNormally == true && !stopRequested, broken, taken?.limits?.values.orEmpty().filter { it.status == REJECTED }, snapshot = true, part = part, reason = taken?.reason)
      }
    }
    return taken?.endedNormally == true && !stopRequested
  }

  /**
   * Takes the events of one turn, one after the other. [take] writes each event to the transcript and acts on it.
   * The events come from [connection]. The rows get their keys from [reducer]. [number] is the number of the turn in
   * the session, for a Stop and for an answer. [take] calls [onWork] at each event that shows that the agent works
   * on the turn. It calls [onTaken] before, and for less: an end counts only when it is an ordinary one.
   */
  private inner class TurnEvents(
    val connection: AgentConnection, val reducer: TranscriptReducer, val number: Long,
    /** Masks what the agent says of a failure; null to show it as it came. */
    val masks: ((String) -> String)? = null,
    val onTaken: suspend () -> Unit = {}, val onWork: () -> Unit,
  ) {
    /** The notices of a turn that the agent opened by itself, which this turn took over. */
    val ownNotices = HashSet<String>()

    /** The agent answered the message with its request for a sign-in. */
    var signInRefused = false

    /** Whether the events had an end: a turn end or a failure. */
    var sawEnd = false

    /** Whether the agent ended the turn by itself, with no Stop asked. */
    var endedNormally = false

    /** The agent's own word for the end of the turn. */
    var reason: String? = null

    /** What the agent said about the limits of the account during this turn, by window. The last word on each counts. */
    val limits = HashMap<String?, j3.usage.UsageLimit>()

    /** What the calls of this turn say about a run in the background. Used under [transcriptOrder] only. */
    private val backgroundStarts = j3.threads.BackgroundStarts()

    /** Set when the cancel was sent again for a Stop that came before the agent showed work on this turn. */
    var stopRepeated = false

    /** Set for a turn that the agent started by itself. Its failure lets go only the connection that it came from. */
    var own = false
    private val liveChildren = mutableSetOf<String>()
    private val observedRuns = mutableSetOf<String>()

    private suspend fun observedHead(event: AgentEvent): String? {
      val (id, command) = when (event) {
        is AgentEvent.ToolCallStarted -> event.id to j3.talk.runCommand(event.command, event.kind, event.title)
        is AgentEvent.ToolCallUpdated -> {
          if (event.status == ToolStatus.DONE || event.status == ToolStatus.FAILED) return null
          event.id to j3.talk.runCommand(event.command, event.kind, event.title)
        }
        else -> return null
      }
      if (command == null || id in observedRuns || !j3.talk.isRunCommand(command)) return null
      observedRuns += id
      val folder = snapshotFolder() ?: return null
      return try {
        withTimeoutOrNull(1_000) { kotlinx.coroutines.runInterruptible(Dispatchers.IO) { j3.talk.runHead(folder, command) } }
      }
      catch (e: CancellationException) {
        throw e
      }
      catch (_: Exception) {
        null
      }
    }

    /**
     * Takes the event [said]. With [ofPrompt] false, the event is of an own turn that the prompt of this turn took over.
     * Such an event does not show that the agent has the message.
     */
    suspend fun take(said: AgentEvent, ofPrompt: Boolean = true) {
      val event = if (said is AgentEvent.Failed && masks != null) said.copy(message = masks(said.message)) else said
      if (ofPrompt && (event is AgentEvent.TurnEnded || event is AgentEvent.Failed)) {
        synchronized(gate) {
          agentEndedTurn = number
          // The exit after our forced close is not a failure of the agent.
          if (event is AgentEvent.Failed && forcedStopTurn == number) return
        }
      }
      // A call of the agent's stop tool, of the turn or of a subagent, that stopped a task: its command reads stopped.
      synchronized(transcriptOrder) {
        // A step of a subagent whose start is not read yet asks for the background: its receipt can come later by the
        // subagent's path ([agentStep]), which then knows the ask.
        if (event is AgentEvent.ToolCallUpdated && event.parent != null && event.backgroundAsked) stepStarts.note(stepCall(connection, event.id), true, null)
        stopOf(connection, event)
      }?.let { task -> toolStopped(connection, task) }
      // A step of a running background subagent is no work of this turn. Its own reducer writes it, under the row
      // of its subagent. It does not show that the agent has the message, and it repeats no Stop.
      if (synchronized(transcriptOrder) { agentStep(event, connection) } != null) {
        subagentsSeen = true
        noteSubagents()
        return
      }
      // Only what shows that the agent works on this message: what it lists and counts can come before the message is sent.
      val works = event is AgentEvent.MessageChunk || event is AgentEvent.ThoughtChunk || event is AgentEvent.ToolCallStarted || event is AgentEvent.PermissionAsked ||
                  event is AgentEvent.QuestionAsked
      // A word with nothing in it is no work: the agent can still refuse the message.
      val empty = (event as? AgentEvent.MessageChunk)?.text?.isEmpty() == true || (event as? AgentEvent.ThoughtChunk)?.text?.isEmpty() == true
      if (ofPrompt && ((works && !empty) || (event as? AgentEvent.TurnEnded)?.reason == "end_turn")) {
        onTaken()
        sendDueTitleOnFirstEvent()
      }
      if (ofPrompt && (works || event is AgentEvent.TurnEnded)) onWork()
      if (ofPrompt && event is AgentEvent.Failed && event.signIn) signInRefused = true
      // A Stop can reach the agent before the message does, and an agent ignores a cancel for a turn it has not
      // got yet. Something the agent sends while a Stop is asked for shows it is working on this turn: the cancel
      // is sent once more, for this turn only.
      if (ofPrompt && stopRequested && !stopRepeated && (event is AgentEvent.MessageChunk || event is AgentEvent.ThoughtChunk ||
                                              event is AgentEvent.ToolCallStarted || event is AgentEvent.PermissionAsked ||
                                              event is AgentEvent.QuestionAsked)) {
        stopRepeated = true
        scope.launch { cancelTurn(number) }
      }
      // One step with the writing of a steered message: an event is either wholly before that message, in the row
      // it was already growing, or wholly after it, in a new row under it.
      val runRevision = observedHead(event)
      var agentStarted = false
      // The subagent that started here and whose report was read before.
      var reported: String? = null
      // The command that started here and whose stop by the agent's tool was read before, with the time of the stop.
      var stoppedEarly: Pair<String, Long>? = null
      val item = synchronized(transcriptOrder) {
        if (steered) {
          steered = false
          reducer.split()
        }
        reducer.apply(event, stopped = stopRequested, runRevision = runRevision).let { applied ->
          // A request of a step of a background subagent names the row of that step, which has the key head of its subagent.
          if (applied is TranscriptItem.Permission && event is AgentEvent.PermissionAsked) {
            agentStepOf[event.toolCallId]?.let { agentSteps[it] ?: agentStepsOver[it]?.steps }?.let { applied.copy(toolCallKey = it.keyOf(event.toolCallId)) } ?: applied
          }
          else applied
        }.also { made ->
          // Before the item is written: who sees the end of a call sees also that the agent worked just now.
          if (!ofPrompt && made is TranscriptItem.Notice) ownNotices += made.key
          if (ofAgentItself(event, made)) agentSpokeAt = System.nanoTime()
          // A request or a question is written where it is taken in ([asked], [questionAsked]): shown before, it
          // could be answered while nothing is there yet to take the answer, and the answer would be lost.
          if (made != null && made !is TranscriptItem.Permission && !(made is TranscriptItem.Question && event is AgentEvent.QuestionAsked)) store.append(threadId, made)
          // In the same step as the writing of the tool call: no answer is taken between the new text of the
          // call and the new revision of its request.
          if (made is TranscriptItem.ToolCall) requestChanged(made.key)
          // A call that now runs in the background gets its item after the call, once.
          if (made is TranscriptItem.ToolCall && event is AgentEvent.ToolCallUpdated && codexOwner !== connection) {
            backgroundStarts.note(event.id, event.backgroundAsked, event.background)?.let { start ->
              val background = j3.threads.backgroundItem(made, start, store.get(threadId)?.sessionId, System.currentTimeMillis(), callId = event.id)
              // Followed before the item is there: a reader of the item finds its task followed. Noted as started
              // in this run of the app also: the sweep of no session ends it.
              followedTasks = followedTasks + start.taskId
              startedHere += startedKey(background.key)
              // The entry first: a reader of the item finds it live, and the thread's counts have it.
              val owner = ownerOf(connection)
              live(LiveSignal.Started(liveEntry(background, owner, LiveProvider.CLAUDE, parentKey = made.parent, call = made)))
              try {
                store.append(threadId, background)
              }
              catch (e: Exception) {
                // No item: the entry has no work that j3 can show. It ends with no time told, and is not followed.
                followedTasks = followedTasks - start.taskId
                startedHere -= startedKey(background.key)
                live(LiveSignal.RecordEnded(background.key, owner, LiveState.GONE, null, System.currentTimeMillis(), EndedBy.SESSION))
                throw e
              }
              followBackground(connection)
              stopEarly(owner, start.taskId)?.let { stoppedEarly = start.taskId to it }
              agentStarted = start.kind == j3.threads.BackgroundKind.SUBAGENT
              // The steps of this subagent get the turn and the part of this call, whenever they come.
              if (agentStarted) j3.threads.headOf(background.toolKey)?.let { (turn, part) -> followSteps(event.id, background.toolKey, TranscriptReducer(turn, part), connection) }
              // A report that another connection told is no end of this start.
              if (agentStarted && agentReportsEarly[start.taskId] == owner && agentReportsEarly.remove(start.taskId) != null) reported = start.taskId
            }
          }
        }
      }
      val live = (event as? AgentEvent.ToolCallStarted)?.liveChildren ?: (event as? AgentEvent.ToolCallUpdated)?.liveChildren
      if (ofPrompt && !own && live != null && synchronized(transcriptOrder) { codexOwner === connection }) {
        val new = live.starts.filter { codexTaskId(it.task.kind, it.task.taskId) !in followedTasks }
        if (new.isNotEmpty()) {
          installCodexStarts(connection, reducer, new)
          for (start in new) liveChildren += codexTaskId(start.task.kind, start.task.taskId)
        }
        val ends = live.ends.filter { liveChildren.remove(codexTaskId(it.kind, it.taskId)) }
        if (ends.isNotEmpty()) codexUpdate(connection, j3.agents.CodexUpdate(ends))
      }
      // One more background subagent runs: the thread keeps the count.
      if (agentStarted) agentsChanged()
      reported?.let { backgroundEnded(it, j3.threads.BackgroundState.FINISHED, null, System.currentTimeMillis(), by = EndedBy.SUBAGENT_RECORD, from = connection) }
      stoppedEarly?.let { (task, at) -> backgroundEnded(task, BackgroundState.STOPPED, null, at, by = EndedBy.TOOL, from = connection) }
      if (item is TranscriptItem.Permission && event is AgentEvent.PermissionAsked) {
        asked(connection, item, event, number)
        noteSubagents()
        return
      }
      if (item is TranscriptItem.ToolCall) {
        if (item.parent != null || item.toolName in j3.threads.SUBAGENT_TOOLS) subagentsSeen = true
        noteSubagents()
      }
      if (item is TranscriptItem.Question && event is AgentEvent.QuestionAsked) {
        questionAsked(connection, item, event)
        return
      }
      when (event) {
        is AgentEvent.QuestionWithdrawn -> questionWithdrawn(event.requestId)
        is AgentEvent.ModeChanged -> modeChanged(connection, event.modeId, reducer, number)
        // An update without a cost or a limit does not mean there is none: the agent sends those only now and then.
        is AgentEvent.Usage -> {
          for (limit in event.usage.limits) limits[limit.kind] = limit
          val usedBefore = store.get(threadId)?.usage?.used
          val merged = event.usage.after(store.get(threadId)?.usage)
          // A context that fell to under half was summarised: the agent is pointed to its notes with the next message.
          val summarised = j3.threads.summarised(usedBefore, merged.used)
          if (summarised) toolWordsDue = true
          if (summarised) store.update(threadId) { if (it.notesTold && it.notesDue == null) it.copy(notesDue = NOTES_DUE_SUMMARY) else it }
          // Agents repeat themselves; an update that changes nothing is not written to disk again.
          if (merged != store.get(threadId)?.usage) store.update(threadId) { it.copy(usage = merged) }
        }
        is AgentEvent.TurnTokens -> {
          // Token-only turn update: never replaces context usage or invokes the summary detector.
          val before = store.get(threadId)?.usage
          val next = before?.copy(turnTokens = event.tokens) ?: j3.usage.ThreadUsage(0L, 0L, turnTokens = event.tokens)
          if (next != before) store.update(threadId) { it.copy(usage = next) }
        }
        is AgentEvent.CommandsAvailable -> _commands.value = event.commands
        // The agent took the report of a subagent: the subagent is over. The record tells the same end, and it
        // alone knows a failure and a stop. The first of the two counts. A command ends by the record only.
        is AgentEvent.BackgroundReported -> if (event.taskId in followedTasks && followsSubagent(event.taskId) && synchronized(transcriptOrder) { codexOwner !== connection }) {
          backgroundEnded(event.taskId, j3.threads.BackgroundState.FINISHED, null, System.currentTimeMillis(), by = EndedBy.SUBAGENT_RECORD, from = connection)
        }
        is AgentEvent.BackgroundEnded -> if (event.taskId in followedTasks) {
          val by = if (followsSubagent(event.taskId)) EndedBy.SUBAGENT_RECORD else EndedBy.RECORD
          backgroundEnded(event.taskId, event.state, event.exitCode, System.currentTimeMillis(), by = by, from = connection)
        }
        is AgentEvent.Failed -> {
          sawEnd = true
          awaitCodexExit(connection)
          if (own) dropIfCurrent(connection) else dropConnection()
        }
        is AgentEvent.TurnEnded -> {
          sawEnd = true
          reason = event.reason
          if (ofPrompt && !own && synchronized(transcriptOrder) { codexOwner === connection }) {
            // Only the wire tracker knows which children it can keep following after the reply.
            for (start in event.codexStarts) liveChildren.remove(codexTaskId(start.task.kind, start.task.taskId))
            for (id in liveChildren) endCodex(connection, id, BackgroundState.GONE)
            if (event.codexStarts.isNotEmpty() || event.missingTools.isNotEmpty()) {
              try {
                if (event.missingTools.isNotEmpty()) synchronized(transcriptOrder) {
                  if (codexOwner === connection && !codexExited) {
                    for (tool in event.missingTools) missingCodexTools[tool] = reducer.keyOf(tool.id)
                    while (missingCodexTools.size > ENDED_AGENTS_MAX * 2) missingCodexTools.remove(missingCodexTools.keys.first())
                  }
                }
                if (event.codexStarts.isNotEmpty()) installCodexStarts(connection, reducer, event.codexStarts, event.reason)
              }
              finally {
                connection.codexStartsInstalled()
              }
            }
          }
          if (stopRequested) store.append(threadId, reducer.notice("Stopped.", isError = false))
          else if (event.reason == "end_turn") {
            endedNormally = true
            retryRefusedTitleIfDue()
          }
          // Ended for a reason of the agent's own in a turn in which it reported a limit as reached: said in words.
          else if (limits.values.any { it.status == REJECTED }) store.append(threadId, reducer.notice("Usage limit reached.", isError = true))
        }
        else -> {}
      }
    }
  }

  /** No call of the turn stays "running" after it: a clock on it would count for ever. */
  private fun closeOpenCalls(reducer: TranscriptReducer) {
    // One call that cannot be written does not keep the others open, nor the rest of the turn's end from happening.
    synchronized(transcriptOrder) {
      if (store.get(threadId) == null) return
      // A step of a background subagent that runs is no call of the turn, also when this reducer wrote its first
      // row: its own reducer has it. A row that another writer gave an end is not written over with an older copy.
      val steps = agentStepOf.mapNotNullTo(HashSet()) { (id, launcher) -> agentSteps[launcher]?.keyOf(id) }
      val open = reducer.close().filter { it.key !in steps }
      if (open.isEmpty()) return
      val stored = store.transcript(threadId).associateBy { it.key }
      val running = stored.values.filterIsInstance<TranscriptItem.Background>()
        .filter { it.codex && it.kind == BackgroundKind.COMMAND.word && it.state == BackgroundState.RUNNING.word }
        .mapTo(HashSet()) { it.toolKey }
      j3.threads.storeEach(open.filter { it.key !in running && (stored[it.key] as? TranscriptItem.ToolCall)?.endedAt == null }) { store.append(threadId, it) }
    }
  }

  /**
   * Offers the answer of turn [turn] to every thread that asked for one with a message of that turn
   * ([asksOfTurn]): written into the asking thread's conversation as a card, once for a question, and never over
   * an offer that is there. Nothing is sent to anybody: `Send answer back` is the user's press, and only fills a box.
   */
  private fun offerAnswers(turn: Int) {
    try {
      val items = visibleItems(store.transcript(threadId))
      val asks = asksOfTurn(items, turn)
      if (asks.isEmpty()) return
      val answer = answerOfTurn(items, turn) ?: return
      val here = store.get(threadId) ?: return
      for (ask in asks) {
        val asker = store.get(ask.fromThread)
        // Asked again now: the two threads may have been of one project when the question was put, and not be any more.
        if (ask.fromThread == threadId || asker == null || !mayReceive(here, asker)) continue
        if (store.transcript(ask.fromThread).any { it.key == offerKey(ask.id) }) continue
        // The turn as the thread shows it: its number among the turns that are still there.
        store.append(ask.fromThread, answerOffer(ask, threadId, here.title, turnOfItem(items, "t$turn-u"), answer, project = here.projectPath))
        // On the disk now: nobody would make the offer again after the app went down.
        store.flush(ask.fromThread)
      }
    }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) {}
  }

  /**
   * Back to idle, with how the turn ended for the thread list to show. With a [part] above 0, the turn is one that
   * the agent started by itself. Then only the notices of that part say whether it failed. Its time is added to the
   * time of the turn [turn]. The snapshot after the turn [turn] is taken again.
   */
  /** The generation of the own turn [part] of the turn [turn] in the live work: never that of a turn of the user. */
  private fun ownGeneration(turn: Int, part: Int): Long = -(turn.toLong() * 100_000 + part)

  private fun finishTurn(turn: Int, endedNormally: Boolean, broken: String?, reached: List<j3.usage.UsageLimit>, snapshot: Boolean, part: Int = 0, handed: Boolean = true,
                         /** The agent's own word for the end, and whether a message of the user began the turn: for what is suggested after it. */
                         reason: String? = null, byUser: Boolean = false,
                         beforeCheckpoint: Int? = null, turnStartMs: Long = 0L) {
    val items = store.transcript(threadId)
    val error = (if (part > 0) items.filter { it.key.startsWith("t$turn-o$part-") } else items.drop(items.indexOfLast { it.key == "t$turn-u" } + 1))
      .filterIsInstance<TranscriptItem.Notice>().lastOrNull { it.isError }
    val outcome = when {
      // The user's Stop explains an interruption that follows it.
      stopRequested -> TurnOutcome.STOPPED
      broken != null -> TurnOutcome.FAILED
      endedNormally -> TurnOutcome.DONE
      // The turn did not finish, and in this very turn the agent said a limit is reached. A limit some earlier turn
      // reported is still on the thread's usage and says nothing about why this one ended.
      reached.isNotEmpty() -> TurnOutcome.LIMITED
      error != null -> TurnOutcome.FAILED
      // Ended for a reason of the agent's own (a length limit, a refusal) without reporting an error.
      else -> TurnOutcome.DONE
    }
    val thread = store.get(threadId) ?: return
    // How long the turn took and how it ended go on the message that started it: the same row, written again.
    val started = thread.turnStartedAt
    val message = when (val item = items.lastOrNull { it.key == "t$turn-u" }) {
      is TranscriptItem.UserMessage -> {
        val took = started?.let { ((System.currentTimeMillis() - it) / 1000).coerceAtLeast(0) }
        item.copy(seconds = if (took == null) item.seconds else if (part > 0) (item.seconds ?: 0) + took else took, outcome = outcome)
      }
      is TranscriptItem.FromThread -> item.copy(outcome = outcome)
      else -> null
    }
    if (message != null) {
      // A nicety: if it cannot be written, the thread still has to be put back to idle below.
      try {
        store.append(threadId, message)
        store.flush(threadId)
      }
      catch (e: Exception) {
        com.intellij.openapi.diagnostic.Logger.getInstance(ThreadSession::class.java).warn("j3: the duration and the end of turn $turn could not be saved", e)
      }
    }
    val turnPrefix = subagentTurn
    subagentTurn = null
    val hadSubagents = subagentsSeen
    subagentsSeen = false
    // The user's choice for a limit as it stands before this turn's limit is written: one stored after it is not for this limit.
    val choice = if (outcome == TurnOutcome.LIMITED) runCatching { onLimit() }.getOrDefault(j3.settings.OnLimit.PAUSE) else j3.settings.OnLimit.PAUSE
    // The turn ends in the live work and the thread is written in one step under [transcriptOrder]: an end of the
    // last work before it finds the turn open (this write tells done), one after it finds the turn closed and the
    // work counted (the quiet wait tells done). Never both.
    val endedAt = System.currentTimeMillis()
    // Not a Stop that only makes room for a message of the user's.
    val holdsOwn = outcome == TurnOutcome.STOPPED && synchronized(gate) { !preempt }
    val written = synchronized(transcriptOrder) {
      live(LiveSignal.TurnEnded(if (part > 0) ownGeneration(turn, part) else turn.toLong(), endedAt))
      store.update(threadId) {
        // Read under the store's lock, where the counts change too. A failure and a limit are told at once (#79).
        val holds = _liveWork.value.entries.any { it.ofReply } && outcome != TurnOutcome.FAILED && outcome != TurnOutcome.LIMITED
        // Every call and request of the turn is closed by now: what stays is a subagent that failed, or the number that ran.
        val all = if (turnPrefix != null && hadSubagents) j3.threads.subagentsOf(store.transcript(threadId), turnPrefix) else emptyList()
        val (kept, ran) = j3.threads.subagentsAfterTurn(all)
        it.copy(
          subagents = kept + it.subagents.filter { child -> child.liveChild }, subagentsRan = ran, checkedBy = if (turnPrefix != null && hadSubagents) j3.threads.checkedWith(it.checkedBy, store.transcript(threadId), turnPrefix) else it.checkedBy,
          // A thread the user settled stays settled.
          state = if (it.state == ThreadState.SETTLED) ThreadState.SETTLED else ThreadState.IDLE,
          turnStartedAt = null,
          turnDurationMs = started?.let { s -> (endedAt - s).coerceAtLeast(0L) } ?: it.turnDurationMs,
          finishedAt = if (holds) it.finishedAt else endedAt, turnFinishedAt = endedAt,
          outcome = outcome, lastSaid = if (part == 0 && controlTurn == turn) it.lastSaid else j3.ui.lastSaidOf(items, turn, outcome),
          problem = if (outcome == TurnOutcome.FAILED) (broken ?: error?.text)?.lineSequence()?.firstOrNull()?.take(200) else null, question = false,
          // With several windows reached the thread can go on when the last of them has reset; one without a time makes that unknown.
          limitedUntil = if (outcome == TurnOutcome.LIMITED && reached.none { l -> l.resetsAt == null }) reached.maxOf { l -> l.resetsAt!! } else null,
          continueAt = null, continueAskedAt = null, limitDismissed = false,
          // What j3 had to tell is held with the Stop, in one step: also when j3 ends right after it.
        ).let { stopped -> if (holdsOwn) j3.threads.holdDurableAfterStop(stopped) else stopped }
      }
    }
    replied(written, outcome, reason, byUser)
    // "Resume at reset" stored: the wish is noted on the thread as a press of "Continue at reset" notes it, against
    // the thread as this step wrote it. Anything that changed the thread since (Dismiss, a new name) came first.
    j3.usage.noteOnLimit(store, written, choice)
    // The first turn of a thread that a thread started: its starter hears how it ended, once. Not a turn whose
    // message never reached the agent: its sender is told that the message was not taken ([Pending.onDropped]).
    if (handed) try { talk.turnEnded(threadId, outcome) } catch (_: Exception) {}
    try { talk.turnFinished(threadId, started) } catch (_: Exception) {}
    countChangedLines()
    if (snapshot) snapshotAfter(turn, beforeCheckpoint = beforeCheckpoint, turnStartMs = turnStartMs)
    // What j3 has to tell goes on after the turn. After a Stop it waits for the user, but for a Stop that only makes room for a message of theirs.
    if (holdsOwn) {
      // Unless the user let the agent go on meanwhile.
      if (synchronized(gate) { goneOnAfter != stops }) holdOwnAfterStop()
    }
    else if (outcome != TurnOutcome.STOPPED) {
      // In the queue it would wait for the user. Out of it, it goes when the limit is over.
      if (written.limitedUntil != null) ownOutOfQueue()
      drainDurableMessages()
    }
  }

  /** Whether the user writes in [thread]: it is no review, and no agent of another thread started it. */
  private fun usersThread(thread: j3.threads.J3Thread): Boolean = !thread.isReview && thread.startedBy == null

  /** The agent of [from] proposes [texts] after its last reply, in place of what it proposed before. What does not pass the checks is not there. */
  private fun agentProposed(from: AgentConnection, proposal: j3.agents.Proposal) {
    if (connection !== from || suggesting?.isOn != true || !proposal.current()) return
    val user = (store.transcript(threadId).lastOrNull { it is TranscriptItem.UserMessage } as? TranscriptItem.UserMessage)?.text
    val mask = handoffMask(talk.secretsOf(threadId) + talkTools?.secrets?.invoke().orEmpty())
    val good = proposal.texts.asSequence().mapNotNull { suggestionText(it, user, mask) }.distinctBy { it.lowercase() }.take(SUGGESTIONS_KEPT).toList()
    if (good.isNotEmpty()) suggesting.proposedItself(store.get(threadId)?.agentId ?: agent.id)
    replies.proposed(good, proposal.current)
  }

  /** The row of the last message of the user that the agent has, and what of it they typed; null when nobody said. In memory only. */
  @Volatile private var typedLast: Pair<String, String>? = null

  /** The message boxes of the thread, by a key of each. */
  private val boxes = MutableStateFlow<Map<Any, BoxView>>(emptyMap())

  /** The box [key] of a window is as [view] says; null when it is gone. */
  internal fun boxSeen(key: Any, view: BoxView?) {
    boxes.update { if (view == null) it - key else it + (key to view) }
    // At once: a box that is hidden and shown again before anybody looks was hidden all the same.
    if (!boxOpen()) request?.cancel()
  }

  /** The request of j3's after the last reply, from the reply on. */
  @Volatile private var request: Job? = null

  /** Whether a box of the thread is in sight with nothing in it. */
  internal fun boxOpen(): Boolean = boxes.value.values.any { it.shown && it.empty }

  /** What a request of j3's proposed last, to know whether the user takes it. */
  @Volatile private var requested: String? = null

  /** The user took [text] into the box. */
  internal fun suggestionTaken(text: String) {
    if (text == requested) store.get(threadId)?.let { suggesting?.requests?.taken(it.agentId) }
  }

  /**
   * Whether the thread is as a request needs it: asked before it is planned, before it starts, and before a word goes. The agent
   * does not do it itself, and is the thread's; nothing plans, works in the background or waits for the user's decision.
   */
  private fun mayRequest(hub: SuggestionHub, agentId: String): Boolean {
    val thread = store.get(threadId) ?: return false
    return hub.isOn && thread.state != ThreadState.SETTLED && thread.archivedAt == null && thread.agentId == agentId && !hub.proposes(agentId) && thread.permissionMode != PermissionMode.PLAN && thread.liveWork == 0 &&
           hub.requests?.full(agentId) == false && j3.threads.decisions(store.transcript(threadId)).none { it.reply == null }
  }

  /**
   * What a request after the reply of [thread] sends; null when none is made: another agent or program does it, nobody would see
   * it, something still works in the background, or it is not known what the user typed.
   */
  private fun requestAfter(thread: j3.threads.J3Thread): String? {
    val requests = suggesting?.requests ?: return null
    if (!mayRequest(suggesting, thread.agentId) || boxes.value.values.none { it.shown && it.focused && it.empty }) return null
    val (key, typed) = typedLast?.takeIf { it.second.isNotBlank() } ?: return null
    val items = store.transcript(threadId)
    val turn = items.drop(items.indexOfLast { (it is TranscriptItem.UserMessage && !it.steer) || (it is TranscriptItem.FromThread && !it.steer) }.coerceAtLeast(0))
    // The reply is to all that the agent was told in the turn. With a message of another thread among it, it can hold what is that thread's.
    if (turn.any { it is TranscriptItem.FromThread }) return null
    // The last words of the user are the ones that are known to be typed.
    val user = turn.indexOfLast { it is TranscriptItem.UserMessage }
    if (user < 0 || turn[user].key != key) return null
    val said = turn.drop(user + 1).lastOrNull { it is TranscriptItem.AgentMessage } as? TranscriptItem.AgentMessage
    if (said == null || said.text.isBlank()) return null
    if (!requests.due(thread.agentId)) {
      scope.launch { requests.lookAgain(thread.agentId) }
      return null
    }
    return suggestionPrompt(typed, said.text, handoffMask(talk.secretsOf(threadId) + talkTools?.secrets?.invoke().orEmpty()))
  }

  /** Asks for the next message after the reply [number] of the agent [agentId], once, while somebody can see it. */
  private fun requestNext(number: Long, agentId: String, prompt: String) {
    val hub = suggesting ?: return
    val requests = hub.requests ?: return
    fun open(focus: Boolean) = replies.expects(number) && mayRequest(hub, agentId) && boxes.value.values.any { it.shown && it.empty && (it.focused || !focus) }
    var good: String? = null
    val job = scope.launch {
      delay(hub.pauseMs)
      if (!open(focus = true)) return@launch
      val answer = requests.ask(agentId, prompt) { open(focus = true) }
      val mask = handoffMask(talk.secretsOf(threadId) + talkTools?.secrets?.invoke().orEmpty())
      good = (answer as? SuggestionAnswer.Said)?.let { suggestionText(it.text, typedLast?.second, mask, asked = true) }?.takeIf { open(focus = false) }
      good?.let {
        requested = it
        requests.shown(agentId)
      }
    }
    // From the reply on, the pause too: what ended it once does not let it go on when that is over. Another app in front does not end it.
    val watch = scope.launch {
      // The store too: a mode, work in the background and a decision are told there.
      merge(replies.now, boxes, hub.on, hub.own, store.revision).first { !open(focus = false) }
      job.cancel()
    }
    request = job
    if (!boxOpen()) job.cancel()
    // In every case, also when it was ended before it began: the box waits for this.
    job.invokeOnCompletion { problem ->
      watch.cancel()
      replies.answered(number, good.takeIf { problem == null })
    }
  }

  /** Ends the offers after the reply [number] when the thread is settled, archived or gone, for good: a thread that is opened again has none. */
  private fun watchReply(number: Long) {
    scope.launch {
      merge(replies.now, store.revision).first {
        val thread = store.get(threadId)
        val gone = thread == null || thread.state == ThreadState.SETTLED || thread.archivedAt != null
        if (gone) synchronized(gate) { if (_offers.value == number) endOffers() }
        gone || replies.now.value?.reply?.number != number
      }
    }
  }

  /** The user turned the suggestions off: what is offered or on its way is over. */
  internal fun suggestionsOff() = endOffers()

  /** The turn is over and written: from here on a next message can be suggested. Not with a message in the queue, also once that is gone. */
  private fun replied(thread: j3.threads.J3Thread?, outcome: TurnOutcome, reason: String?, byUser: Boolean) {
    // A review is read: its box offers nothing, from no source (#91).
    if (thread == null || thread.isReview) return
    // What ends the offers from here on is for this reply too: with another number it is over before it was told.
    val number = _offers.value
    val ended = EndedReply(0, thread.agentId, outcome, reason, byUser, ownThread = usersThread(thread), plans = thread.permissionMode == PermissionMode.PLAN, folder = thread.workDir)
    // Read before the lock: it reads the conversation. A message in the queue is asked about first, as this counts the replies.
    val prompt = if (!offerRules(ended).request || synchronized(gate) { pending.isNotEmpty() }) null else requestAfter(thread)
    synchronized(gate) {
      if (retired || heldAll || number != _offers.value || suggesting?.isOn == false) return
      replies.ended(
        ended.copy(number = number), requests = prompt != null,
        asked = connection != null && connection === askedForSuggestions && suggesting?.waitsFor(thread.agentId) == true,
        blocked = pending.isNotEmpty() || givingNow() != null,
      )
      if (prompt != null && replies.expects(number)) requestNext(number, thread.agentId, prompt)
    }
    watchReply(number)
  }

  /**
   * The folder snapshots are taken of. Null for a thread that has none: one without a project, and one that asked
   * for a worktree and did not get it, whose work must not be mixed up with the project folder.
   */
  private fun snapshotFolder(): String? {
    val thread = store.get(threadId) ?: return null
    if (Scratch.isScratch(thread.projectPath) || (thread.wantsWorktree && thread.worktreePath == null)) return null
    return thread.workDir
  }

  /** How many files the thread last said were not in a snapshot because j3 cannot show their names. */
  @Volatile
  private var unnamedSaid = 0

  /** Says in the thread, under [key], how many files [taken] does not have. Said when the number changes, not for every snapshot. */
  private fun sayUnnamed(taken: Checkpoints.Taken, key: String) {
    if (taken.unnamed > 0 && taken.unnamed != unnamedSaid) store.append(threadId, TranscriptItem.Notice(key, j3.checkpoints.notInSnapshot(taken.unnamed), isError = false))
    unnamedSaid = taken.unnamed
  }

  /** The snapshot before turn [turn], or why there is none. It comes after the snapshot that follows the turn before. */
  private suspend fun snapshotBefore(turn: Int): j3.checkpoints.TakeResult {
    afterSnapshot?.join()
    return takeSnapshot(snapshotFolder(), "before turn $turn")
  }

  /** A snapshot of [folder] in the time that each one has, or why there is none. */
  private suspend fun takeSnapshot(folder: String?, label: String): j3.checkpoints.TakeResult {
    if (folder == null) return j3.checkpoints.TakeResult.Unavailable
    return try {
      withTimeoutOrNull(snapshotLimitMs) { withContext(Dispatchers.IO) { kotlinx.coroutines.runInterruptible { checkpoints(folder).tryTake(label) } } } ?: j3.checkpoints.TakeResult.TimedOut
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (e: Exception) {
      LOG.warn("j3: no snapshot $label of thread $threadId", e)
      j3.checkpoints.TakeResult.Failed
    }
  }

  /** What came of the last try to go on in a terminal when it started no program: the chat says it until the next message or try. Null for nothing to say. */
  val visitProblem: StateFlow<HandOver?> get() = _visitProblem
  private val _visitProblem = MutableStateFlow<HandOver?>(null)

  internal fun referredForTest(): Set<Int> = referredCheckpoints()

  /** The visit whose conversation the next start of the agent of [thread] opens, and no other; null for a thread that was in no terminal since its last start. */
  private fun visitToOpen(thread: j3.threads.J3Thread): j3.threads.TerminalVisit? =
    thread.visit?.takeIf { !it.state.holds && it.agentId == thread.agentId && it.sessionId == thread.sessionId }

  /** Why the thread cannot go on in the agent's own terminal program now; null when it can. The program itself is not looked for. Not for the UI thread. */
  fun visitRefusal(): VisitRefusal? {
    val thread = store.get(threadId)?.takeUnless { synchronized(gate) { retired } } ?: return VisitRefusal.CLOSED
    return visitRefusal(thread, visits) { synchronized(transcriptOrder) { synchronized(gate) { heldByWork() } } }
  }

  /** What of the session itself keeps the thread here. Call under [transcriptOrder] and [gate]. */
  private fun heldByWork(): VisitRefusal? = when {
    // Asked again here: another hand over may have been faster since [visitRefusal] read the thread.
    leaving || store.get(threadId)?.away == true -> VisitRefusal.AWAY
    switching != null -> VisitRefusal.SWITCHING
    waitingForUser() -> VisitRefusal.QUESTION
    workerActive -> VisitRefusal.WORKING
    pending.isNotEmpty() || receiving > 0 || giving?.isCompleted == false -> VisitRefusal.WAITING
    _liveWork.value.live.isNotEmpty() || connection?.let(::isUnsettled) == true -> VisitRefusal.BACKGROUND
    else -> null
  }

  /**
   * The thread goes on in the agent's own program (#30): from here on no message reaches the agent, and what comes waits.
   * The agent of j3 is closed, and the end of its processes waited for: two writers would spoil the conversation. Then
   * j3 notes how far it knows the record and how the folder is, and only then does [start] start the program in a
   * terminal. Whatever goes wrong before that leaves the thread as it was. The end of the program is the way back.
   */
  internal suspend fun handOver(start: suspend (visit: j3.threads.TerminalVisit, folder: String) -> VisitStart): HandOver = withContext(Dispatchers.IO) {
    swept.join()
    // The thread says that it is idle a moment before its worker lets go.
    val until = System.currentTimeMillis() + FINISHING_WAIT_MS
    while (busy && finishing() && System.currentTimeMillis() < until) delay(10)
    visitRefusal()?.let { return@withContext HandOver.Refused(it) }
    val seen = synchronized(transcriptOrder) { synchronized(gate) {
      heldByWork()?.let { return@withContext HandOver.Refused(it) }
      if (retired) return@withContext HandOver.Refused(VisitRefusal.CLOSED)
      leaving = true
      stopRequested = false
      // An agent that was let go a moment ago can still run, too.
      closings += letGo.filter { it !in closings && !hasEnded(it) }
      endOffers()
      publishHold()
      stops to closes.get()
    } }
    _visitProblem.value = null
    fun over() = synchronized(gate) { retired || (stops to closes.get()) != seen }
    try {
      val result = withContext(NonCancellable) { leave(::over, seen.second, start) }
      if (result is HandOver.NotStarted || result is HandOver.NotClosed) _visitProblem.value = result
      result
    }
    finally {
      synchronized(gate) { leaving = false }
      goOn(seen.second)
    }
  }

  private suspend fun leave(over: () -> Boolean, closesBefore: Int, start: suspend (j3.threads.TerminalVisit, String) -> VisitStart): HandOver {
    dropConnection()
    settleAside()
    if (awaitClosings(closesBefore) != null) return HandOver.NotClosed
    if (over()) return HandOver.Ended
    val thread = store.get(threadId) ?: return HandOver.Ended
    val session = thread.sessionId ?: return HandOver.Refused(VisitRefusal.NO_SESSION)
    val folder = thread.workDir
    if (!Files.isDirectory(Path.of(folder))) return HandOver.Refused(VisitRefusal.FOLDER)
    // A session of this thread that was closed before this one was made can have an agent that still ends. One whose stop
    // is over and left a process is waited for, too; one whose stop could not tell will never be known to be gone.
    val until = System.nanoTime() + closingWaitMs * 1_000_000
    while (true) {
      val left = ending.endsOf(threadId)
      if (left.isEmpty()) break
      if (over()) return HandOver.Ended
      if (System.nanoTime() >= until || left.any(::cannotTell)) return HandOver.NotClosed
      delay(20)
    }
    val (place, taken) = coroutineScope {
      val read = async { visits.read(agent, session, Path.of(folder), null)?.place }
      val taken = async { snapshotForVisit("before the terminal") }
      read.await() to taken.await()
    }
    if (over()) return HandOver.Ended
    val visit = j3.threads.TerminalVisit(UUID.randomUUID().toString(), thread.agentId, session, place?.cursor, place?.lastId, taken?.index, System.currentTimeMillis(), j3.threads.VisitState.IN_TERMINAL)
    val before = thread.visit
    // Known before it is noted: a session of the thread that is made meanwhile waits for it, and does not take the thread back.
    val run = VisitLink.Run(visit.id, before, over)
    if (visits.runs.putIfAbsent(threadId, run) != null) return HandOver.Refused(VisitRefusal.AWAY)
    fun none() {
      store.undoVisit(threadId, visit.id, before)
      visits.runs.remove(threadId, run)
      run.ended.complete(null)
    }
    var ended: kotlinx.coroutines.Deferred<Int?>? = null
    try {
      // On the disk before the program can write: j3 may not live to see its end.
      if (!store.beginVisit(threadId, visit)) {
        // The box was open while this was prepared: the user may have picked Plan.
        return if (store.get(threadId)?.planOfCodex == true) HandOver.Refused(VisitRefusal.PLAN) else HandOver.NotStarted(null)
      }
      if (over()) return HandOver.Ended
      val started = start(visit, folder)
      ended = started.ended ?: return if (run.over) HandOver.Ended else HandOver.NotStarted(started.problem)
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      LOG.warn("j3: the terminal of an agent's own program did not start (${e.javaClass.simpleName})")
      return HandOver.NotStarted((e as? j3.agents.AgentStartProblem)?.message)
    }
    finally {
      if (ended == null) none()
    }
    follow(run, closesBefore)
    scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
      // An end that is not told as one is an end, too: the thread never waits for a program that nobody follows any more.
      run.ended.complete(try { ended.await() } catch (_: Exception) { VisitLink.UNKNOWN_EXIT })
    }
    return HandOver.InTerminal
  }

  /** Whether the stop behind [end] is over and does not know what is left of its agent. */
  private fun cannotTell(end: java.util.concurrent.CompletableFuture<j3.agents.AgentEnd>): Boolean =
    end.isDone && (end.isCompletedExceptionally || end.getNow(null)?.unsure != false)

  /** Waits for the end of the program of [run], and takes the thread back then. A session that was closed meanwhile only notes the end: the next one takes the thread back. */
  private fun follow(run: VisitLink.Run, closesBefore: Int) {
    scope.launch(Dispatchers.IO) {
      val exit = run.ended.await()
      try {
        if (exit != null) store.visitReturns(threadId, run.visitId, System.currentTimeMillis())
        // Nothing ever ran there: there is nothing to come back from.
        else if (store.undoVisit(threadId, run.visitId, run.before) && !run.over) _visitProblem.value = HandOver.NotStarted(null)
      }
      finally {
        visits.runs.remove(threadId, run)
      }
      if (closes.get() != closesBefore) return@launch
      if (exit != null) startReturn(closesBefore) else goOn(closesBefore)
    }
  }

  /** The return that this session does; a deletion ends it, and [revive] starts it again. Guarded by [gate]. */
  private var returnJob: Job? = null

  private fun startReturn(closesBefore: Int) {
    synchronized(gate) {
      if (!retired) returnJob = scope.launch(Dispatchers.IO) { comeBack(closesBefore) }
    }
  }

  /** A session that is made for a thread in the terminal waits for the program that runs there. For any other visit that is not over it takes the thread back. */
  private fun takeUpVisit() {
    val visit = store.get(threadId)?.visit?.takeIf { it.state == j3.threads.VisitState.IN_TERMINAL || it.state == j3.threads.VisitState.RETURNING } ?: return
    val run = visits.runs[threadId]?.takeIf { it.visitId == visit.id }
    val closesBefore = closes.get()
    if (run != null) return follow(run, closesBefore)
    scope.launch(Dispatchers.IO) {
      store.visitReturns(threadId, visit.id, System.currentTimeMillis())
      startReturn(closesBefore)
    }
  }

  /**
   * Takes the thread back after a stay in the terminal: the line of the visit, with what changed and what was said there, in
   * one write, and then the thread is free. It starts nothing for that. When j3 ends in the middle, the next start does
   * it again: the line has the id of the visit, so there is never a second one.
   */
  private suspend fun comeBack(closesBefore: Int): Unit = visits.returning.computeIfAbsent(threadId) { Mutex() }.withLock {
    val thread = store.get(threadId) ?: return
    // A session of before did it meanwhile: what waits here goes on.
    val visit = thread.visit?.takeIf { it.state == j3.threads.VisitState.RETURNING } ?: return goOn(closesBefore)
    if (store.transcript(threadId).none { it.key == visitKey(visit) }) {
      val folder = thread.workDir
      val there = Files.isDirectory(Path.of(folder))
      val (read, taken) = coroutineScope {
        val read = async { if (there) agentNow(visit.agentId)?.let { visits.read(it, visit.sessionId, Path.of(folder), ReadPlace(visit.cursor, visit.lastMessageId)) } else null }
        val taken = async { if (there && visit.checkpoint != null) snapshotForVisit("after the terminal") else null }
        read.await() to taken.await()
      }
      val files = if (taken == null) null else changedBetween(folder, visit.checkpoint, taken)
      val messages = read?.messages.orEmpty().map { VisitMessage(it.user, it.text) }
      // j3 did not see its end, and nothing happened there: maybe nothing ever ran.
      val nothing = visit.endedAt == null && read != null && messages.isEmpty() && (files ?: 0) == 0
      if (!nothing) {
        val line = TranscriptItem.Visit(visitKey(visit), visit.agentId, visit.startedAt, visit.endedAt, files, visit.checkpoint, taken?.index, messages)
        if (store.get(threadId) == null) return
        // A disk that refuses it: the running app has it, and the file gets it with the next line.
        if (!store.appendFlushed(threadId, line)) store.append(threadId, line)
      }
      filesChanged(folder)
    }
    store.visitBack(threadId, visit.id)
    goOn(closesBefore)
  }

  /** The snapshot of the thread's folder [label], after the one of the last turn; null when there is none. */
  private suspend fun snapshotForVisit(label: String): j3.checkpoints.Checkpoint? {
    afterSnapshot?.join()
    return (takeSnapshot(snapshotFolder(), label) as? j3.checkpoints.TakeResult.Done)?.taken?.snapshot
  }

  /** How many files of [folder] differ between the snapshot with the number [before] and [after]; null when that cannot be told. */
  private suspend fun changedBetween(folder: String, before: Int?, after: j3.checkpoints.Checkpoint): Int? = withTimeoutOrNull(snapshotLimitMs) {
    kotlinx.coroutines.runInterruptible {
      val snapshots = checkpoints(folder)
      val from = snapshots.list().firstOrNull { it.index == before } ?: return@runInterruptible null
      (snapshots.compare(from, after) as? j3.checkpoints.ComparisonResult.Done)?.paths?.size
    }
  }

  /** Lets go on what waited while the thread was in the terminal, or on its way. Not in a session that was closed since ([closesBefore]): the next one has it. */
  private fun goOn(closesBefore: Int) {
    var held = false
    val token = synchronized(gate) {
      publishHold()
      if (retired || workerActive || heldAll || closes.get() != closesBefore) return
      if (nextToGo() < 0) {
        if (!ownDue && ownAside.isEmpty()) return
        held = true
      }
      claim()
    }
    launchWorker(token, held)
  }

  /** The user tries once more to open the conversation of the visit: what waits goes, else the next message does it. */
  internal fun tryReturnAgain() {
    val visit = store.get(threadId)?.visit?.takeIf { it.state == j3.threads.VisitState.CANNOT_RETURN } ?: return
    if (store.visitBack(threadId, visit.id)) goOn(closes.get())
  }

  /** The user gives the conversation that does not open again up: the agent begins a new one, and gets what the thread shows. False when that is not the case any more. */
  internal suspend fun startNewAfterVisit(): Boolean {
    val visit = store.get(threadId)?.visit?.takeIf { it.state == j3.threads.VisitState.CANNOT_RETURN } ?: return false
    val closesBefore = synchronized(gate) {
      if (leaving || retired) return false
      // Nothing goes to an agent before the one of the old conversation is gone.
      leaving = true
      closes.get()
    }
    return try {
      withContext(NonCancellable) {
        // Another window may try again in this moment: one write says who was first, and only then something is ended.
        val newest = newestHandover(store.transcript(threadId), store.get(threadId)?.segment)
        store.endVisit(threadId, visit.id) { sessionOver(it, newest?.attempt) }.also { mine ->
          if (mine) {
            dropConnection()
            settleAside()
          }
        }
      }
    }
    finally {
      synchronized(gate) { leaving = false }
      // Also what the other window let go meanwhile.
      goOn(closesBefore)
    }
  }

  /** How long the looks at the folder of a review may take at one end, the waits for other git commands of j3 included: the next message waits for them. */
  internal var lookLimitMs = 15_000L

  /** Runs [look], which reads git, in its time; else [late], which reads none. */
  private suspend fun inLookTime(look: () -> Unit, late: () -> Unit) = withContext(Dispatchers.IO) {
    withTimeoutOrNull(lookLimitMs) { kotlinx.coroutines.runInterruptible { look() }; true } ?: late()
    Unit
  }

  /** The message of turn [turn] goes to the agent of a review now. What the message before it left running is looked at: once this one went, that work is in the time of this one. */
  private suspend fun lookBefore(turn: Int, taken: j3.checkpoints.TakeResult) {
    reviewLooks.open?.let { open -> inLookTime({ reviewLooks.look(open, taken, runs = true) }) { reviewLooks.look(open, j3.checkpoints.TakeResult.TimedOut, runs = true) } }
    val folder = snapshotFolder()
    inLookTime({ reviewLooks.begin(turn, folder, taken) }) { reviewLooks.begin(turn, folder, j3.checkpoints.TakeResult.TimedOut) }
  }

  /** The message of turn [turn] never went to the agent of a review: the one before it is the last again, with the work that it left running. */
  private fun lookForgets(turn: Int) {
    val before = reviewLooks.forget(turn) ?: return
    // That work ended while this message was on its way: nobody looked then. Or the one who waits for the end is here first.
    if (_liveWork.value.live.isNotEmpty()) lookWhenOver(before)
    else if (reviewLooks.claim(before)) snapshotAfter(before, "after the work of turn $before")
  }

  /** The folder is looked at once more when what the message of turn [turn] left running has ended. */
  private fun lookWhenOver(turn: Int) {
    lookLater?.cancel()
    lookLater = scope.launch {
      _liveWork.first { it.live.isEmpty() }
      if (reviewLooks.claim(turn)) snapshotAfter(turn, "after the work of turn $turn")
    }
  }

  /**
   * After what the message of turn [turn] set going so far, the folder of a review is looked at. While something of it runs in the background,
   * it is looked at once more when that has ended. How something ended is not known when its agent went while it ran.
   */
  private suspend fun lookAfter(turn: Int, taken: j3.checkpoints.TakeResult) {
    // Its message never went: the wait for the work of the one before goes on.
    if (!reviewLooks.looksAt(turn)) return
    val work = _liveWork.value
    val runs = work.live.isNotEmpty()
    val began = reviewLooks.began(turn)
    val unknown = work.entries.any { it.state == LiveState.GONE && (it.endedAt ?: Long.MAX_VALUE) >= began }
    inLookTime({ reviewLooks.look(turn, taken, runs, unknown) }) { reviewLooks.look(turn, j3.checkpoints.TakeResult.TimedOut, runs, unknown) }
    if (runs) lookWhenOver(turn) else lookLater?.cancel()
  }

  /**
   * Keeps which files turn [turn] left changed in [folder], from the snapshot [beforeCheckpoint] to the one just [taken] (#100). It runs on its
   * own: neither the snapshot nor the next turn waits for it. A turn with no snapshot of its own before it is never compared with an older one.
   */
  private fun captureArtifacts(turn: Int, folder: String, snapshots: Checkpoints, taken: Checkpoints.Taken, beforeCheckpoint: Int?, turnStartMs: Long) {
    if (beforeCheckpoint == null || beforeCheckpoint == taken.snapshot.index) return
    val afterSnap = taken.snapshot
    val turnKey = "t$turn-u"
    // Run artifact diff capture off the snapshot job so the next turn never waits for it.
    scope.launch(Dispatchers.IO) {
      if (synchronized(gate) { retired } || store.get(threadId) == null) return@launch
      try {
        val before = snapshots.list().firstOrNull { it.index == beforeCheckpoint } ?: return@launch
        if (before.commit == afterSnap.commit) return@launch
        val changed = snapshots.changedPaths(before, afterSnap)
        val turnEndMs = afterSnap.takenAt
        val ownItems = store.peekTranscriptOrNull(threadId).orEmpty()
        val ownStart = ownItems.indexOfLast { it.key == turnKey }
        val ownEdited = (if (ownStart >= 0) ownItems.subList(ownStart, ownItems.size) else ownItems)
          .filterIsInstance<TranscriptItem.ToolCall>()
          .filter { it.kind == "edit" && !it.interrupted && (it.startedAt == null || it.startedAt <= turnEndMs) }
          .flatMapTo(HashSet()) { listOfNotNull(it.diff?.path) + it.paths }
        val others = store.list().filter { it.id != threadId && it.workDir == folder }
        val overlapping = others.filter { other ->
          other.state == ThreadState.WORKING || other.state == ThreadState.WAITING ||
            (turnStartMs > 0L && (other.turnFinishedAt ?: 0L) >= turnStartMs)
        }
        val otherOnlyEdited = overlapping.flatMapTo(HashSet()) { other ->
          val oItems = store.peekTranscriptOrNull(other.id).orEmpty()
          // Include edits whose interval overlaps [turnStartMs, turnEndMs].
          oItems.filterIsInstance<TranscriptItem.ToolCall>()
            .filter {
              it.kind == "edit" && !it.interrupted &&
                (it.startedAt == null || it.startedAt <= turnEndMs) &&
                (turnStartMs == 0L || (it.endedAt ?: Long.MAX_VALUE) >= turnStartMs)
            }
            .flatMap { listOfNotNull(it.diff?.path) + it.paths }
        } - ownEdited
        val secrets = (setOf(threadId) + others.map { it.id }).flatMapTo(HashSet()) { talk.secretsOf(it) }
        val mask: (String) -> String = { text -> secrets.fold(text) { acc, s -> if (s.isNotEmpty()) acc.replace(s, "[secret]") else acc } }
        j3.artifacts.captureTurnArtifacts(turn, changed, otherOnlyEdited, folder, mask)
          ?.copy(turnKey = turnKey)
          ?.let { record ->
            store.setTurnArtifacts(threadId) { kept ->
              j3.artifacts.boundTurnArtifacts(kept.filterNot { it.turnKey == turnKey || (it.turnKey == null && it.turn == turn) } + record)
            }
          }
      }
      catch (e: Exception) {
        com.intellij.diagnostic.rethrowControlFlowException(e)
        LOG.warn("j3: no turn artifacts after turn $turn of thread $threadId", e)
      }
    }
  }

  /**
   * Takes the snapshot after turn [turn], on the side: the turn is over and recorded, and nothing of it waits for
   * this. Old snapshots are dropped then, never one a message refers to. It is not cut short when the
   * session's scope ends: a turn that was cut off because the scope ended still gets its snapshot. It has the time limit
   * of every snapshot instead.
   */
  private fun snapshotAfter(turn: Int, label: String = "after turn $turn", beforeCheckpoint: Int? = null, turnStartMs: Long = 0L) {
    val folder = snapshotFolder()
    val review = store.get(threadId)?.isReview == true
    if (folder == null && !review) return
    val earlier = afterSnapshot
    // A job of the session's scope, so whoever waits for the scope to end waits for this too. It starts although
    // the scope is over, and is not cut short.
    afterSnapshot = scope.launch(Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.ATOMIC) {
      withContext(NonCancellable) {
        earlier?.join()
        // A thread that is being deleted, or is gone, gets no more snapshots.
        if (synchronized(gate) { retired } || store.get(threadId) == null) return@withContext
        try {
          val began = System.nanoTime()
          val taken = takeSnapshot(folder, label)
          // A file the turn made is said to be missing now: no later turn may come to say it.
          (taken as? j3.checkpoints.TakeResult.Done)?.let { if (!synchronized(gate) { retired } && store.get(threadId) != null) sayUnnamed(it.taken, "t$turn-unnamed-after") }
          if (taken == j3.checkpoints.TakeResult.TimedOut) LOG.warn("j3: the snapshot $label of thread $threadId took longer than $snapshotLimitMs ms and was stopped")
          // Before the old ones go: the line names the snapshots that it needs.
          if (review) lookAfter(turn, taken)
          if (folder != null && taken is j3.checkpoints.TakeResult.Done) {
            captureArtifacts(turn, folder, checkpoints(folder), taken.taken, beforeCheckpoint, turnStartMs)
          }
          // All of it in the time of one snapshot, as before; a little is always left.
          if (folder != null) withTimeoutOrNull((snapshotLimitMs - (System.nanoTime() - began) / 1_000_000).coerceAtLeast(PRUNE_LEAST_MS)) {
            kotlinx.coroutines.runInterruptible {
              val snapshots = checkpoints(folder)
              snapshots.prune(referredCheckpoints())
              if (review) snapshots.list().mapTo(HashSet()) { it.index }.takeIf { it.isNotEmpty() }?.let(reviewLooks::pruned)
            }
          }
        }
        catch (e: Exception) {
          LOG.warn("j3: no snapshot $label of thread $threadId", e)
        }
      }
    }
  }

  /**
   * Runs [block] while nothing else of the session runs: no turn, and none can start until it is over. A message
   * sent meanwhile waits and goes out afterwards. Null, and [block] does not run, while a turn runs or the thread is
   * being deleted.
   */
  private suspend fun <T> whileIdle(block: suspend () -> T): T? {
    // The thread says it is idle a moment before the turn's worker lets go of the session. A press in that moment
    // waits for it, off the caller's thread and for a bounded time; a turn that really runs is not waited for.
    val until = System.currentTimeMillis() + FINISHING_WAIT_MS
    while (synchronized(gate) { workerActive && !retired } && finishing() && System.currentTimeMillis() < until) delay(10)
    var waited = 0
    val token = synchronized(gate) {
      if (workerActive && !retired && finishing() && System.currentTimeMillis() >= until) LOG.info("j3: thread $threadId was still finishing its turn after $FINISHING_WAIT_MS ms; the press did nothing")
      if (retired || workerActive || heldAll) return null
      // Not as a worker claims the session: messages that a Stop left waiting are not sent on because of this.
      workerActive = true
      claimedAside = true
      endOffers()
      stopRequested = false
      waited = pending.size
      publishHold()
      ++workerToken
    }
    try {
      // Off the UI thread, and as a whole: a caller that goes away in the middle must not leave the files put back
      // and the thread not saying so.
      return withContext(Dispatchers.IO + NonCancellable) { block() }
    }
    finally {
      // Null: no worker starts. Else whether the worker holds the messages that wait.
      val held = synchronized(gate) {
        if (workerToken == token) claimedAside = false
        if (!workerActive || workerToken != token) null
        // What was sent meanwhile goes out now, as it would have without this. Not when messages waited before:
        // those are held until the user says so, and what arrived waits with them, where it is seen. Not after a Stop.
        // A "Send now" during this is not a Stop: it asked for the message to go out when this ends.
        else if (retired || heldAll || pending.isEmpty() || (!preempt && (waited > 0 || stopRequested))) {
          // The agent opened a turn by itself meanwhile: a worker takes it, and sends no message that waits.
          if (!retired && ownDue && !heldAll) pending.isNotEmpty()
          else {
            workerActive = false
            preempt = false
            null
          }
        }
        else false
      }.also { synchronized(gate) { publishHold() } }
      if (held != null) launchWorker(token, held)
    }
  }

  /** Whether the thread says no turn runs: with the worker still active, it is only finishing the one that ended. */
  private fun finishing(): Boolean = store.get(threadId)?.state.let { it != ThreadState.WORKING && it != ThreadState.WAITING }

  /** The thread's folder when its files may be put back to a snapshot: only a worktree of the thread's own. */
  private fun restorableFolder(thread: j3.threads.J3Thread): String? =
    thread.worktreePath?.takeIf { !Scratch.isScratch(thread.projectPath) }

  /** Puts the files of [folder] back to snapshot [number]. Null when there is no such snapshot or nothing could be done. Runs git: off the UI thread, and not cut short. */
  private suspend fun restoreTo(folder: String, number: Int): RestoreResult? = withContext(Dispatchers.IO + NonCancellable) {
    afterSnapshot?.join()
    val snapshots = checkpoints(folder)
    val target = snapshots.list().firstOrNull { it.index == number } ?: return@withContext null
    // Also a restore that stopped half way wrote files.
    try { snapshots.restore(target) } finally { filesChanged(folder) }
  }

  /** Whether [result] left the folder short of the snapshot: the restore stopped, or a file was left as it is. */
  private fun incomplete(result: RestoreResult): Boolean = result.problem != null || result.skipped.isNotEmpty()

  /** What a restore says about the files it left because j3 cannot show their names; null when there are none. */
  private fun unnamedLeft(result: RestoreResult): String? = when (result.unnamed) {
    0 -> null
    1 -> "1 file with a name j3 cannot show was left as it is"
    else -> "${result.unnamed} files with names j3 cannot show were left as they are"
  }

  private fun restoreProblem(result: RestoreResult): String {
    val shown = result.skipped.take(SKIPPED_NAMED).joinToString(", ") { it.take(120) }
    val more = (result.skipped.size - SKIPPED_NAMED).takeIf { it > 0 }?.let { " and $it more" } ?: ""
    val left = if (result.skipped.isEmpty()) null else "${if (result.skipped.size == 1) "this file was" else "these files were"} left as ${if (result.skipped.size == 1) "it is" else "they are"}: $shown$more"
    // File names are in it, and a name can hold a line break or a character that turns the writing round.
    val why = listOfNotNull(result.problem?.trimEnd('.'), left, unnamedLeft(result)).joinToString(". Also, ").take(2_000)
      .map { if (it.isISOControl() || it.category == CharCategory.FORMAT) '\uFFFD' else it }.joinToString("")
    return "Putting the files back did not finish: $why. The folder as it was before is kept as snapshot #${result.safety.index} (${result.safety.label})."
  }

  /**
   * How many files of the thread's folder differ from the snapshot taken before the message [messageKey]: what
   * putting the files back would change. Null when that cannot be told: a turn runs, the thread does not work in a
   * worktree of its own, or the snapshot is not kept. The folder as it is now is snapshotted for the comparison.
   */
  suspend fun changedSince(messageKey: String): Int? = whileIdle {
    val number = (store.transcript(threadId).firstOrNull { it.key == messageKey } as? TranscriptItem.UserMessage)?.checkpoint ?: return@whileIdle null
    changedFrom(number, "before going back")
  }

  /**
   * Cuts the conversation back to before the user's message [messageKey] and gives that message's text back, for
   * the composer. Of a turn that several messages started, all go, and the text of each of the user's comes back. With [restoreFiles] the files of the folder are put back to the snapshot taken before the message;
   * the folder as it is now is snapshotted first, and the cut notes that snapshot. Nothing is deleted: what is cut
   * stays in the transcript behind a [TranscriptItem.Cut]. The agent's session ends here: the next message starts a
   * new one and carries the conversation that is kept, as text.
   *
   * Null, and nothing changes, when a turn runs; when the message is not one of the user's that is shown and started
   * a turn; and, with [restoreFiles], when the thread does not work in a worktree of its own, the message has no
   * snapshot, or the files could not be put back. A restore that stopped half way is said in the thread.
   */
  suspend fun rewind(messageKey: String, restoreFiles: Boolean): String? = whileIdle {
    // What a crash left of a handover is finished first: it would take what this makes due for what was given.
    swept.join()
    val thread = store.get(threadId) ?: return@whileIdle null
    if (thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING) return@whileIdle null
    val items = store.transcript(threadId)
    val message = visibleItems(items).firstOrNull { it.key == messageKey } as? TranscriptItem.UserMessage ?: return@whileIdle null
    val together = j3.threads.startingWith(items, message)
    if (together.isEmpty()) return@whileIdle null
    val start = if (message.joined) j3.threads.turnKey(j3.threads.turnNumberOf(messageKey) ?: return@whileIdle null) else messageKey
    var safety: Int? = null
    if (restoreFiles) {
      val folder = restorableFolder(thread) ?: return@whileIdle null
      val number = message.checkpoint ?: return@whileIdle null
      val result = restoreTo(folder, number) ?: return@whileIdle null
      if (incomplete(result)) {
        store.append(threadId, TranscriptItem.Notice("restore-${System.nanoTime()}", restoreProblem(result), isError = true))
        store.flush(threadId)
        return@whileIdle null
      }
      safety = result.safety.index
    }
    var at = System.currentTimeMillis()
    while (items.any { it.key == "cut-$at" }) at++
    val key = "cut-$at"
    // The agent cannot take its conversation back: its session ends here, before the thread says so.
    endAgentSession()
    store.append(threadId, TranscriptItem.Cut(key, start, at, filesRestored = restoreFiles, safetyCheckpoint = safety))
    // Cancel waiting durable messages and active waits originating from hidden turns. Of the conversation as it is with the cut: the user can
    // have answered questions while the files were put back.
    val now = store.transcript(threadId)
    val visibleKeys = j3.threads.visibleItems(now).mapTo(HashSet()) { it.key }
    val hiddenKeys = now.filter { it.key !in visibleKeys }.mapTo(HashSet()) { it.key }
    if (hiddenKeys.isNotEmpty()) {
      // Drop already-queued durable messages originating from hidden turns so they never go out after rewind.
      val cancelledQueued = synchronized(gate) {
        val hit = pending.filter { it.message.durableSourceKeys.any { k -> k in hiddenKeys } }
        pending.removeAll(hit)
        hit.forEach(::notPressed)
        if (hit.isNotEmpty()) publishQueued()
        hit
      }
      for (entry in cancelledQueued) drainingDurable.removeAll(entry.message.durableIds)
      store.note(threadId) { j3.talk.dropRewoundIssues(j3.talk.dropRewoundWaits(j3.threads.dropRewoundDurableMessages(it, hiddenKeys), hiddenKeys), hiddenKeys) }
    }
    // In a thread that changed its agent the line over the box says it, with the name of the agent.
    if (thread.segments.isEmpty()) store.append(threadId, TranscriptItem.Notice("$key-n", NEW_SESSION_NOTICE, isError = false))
    store.flush(threadId)
    // Details shows only the work of the turns that are still shown.
    showEnds(again = true)
    showLastWords()
    if (together.size == 1) message.text else together.map { it.text }.filter { it.isNotBlank() }.joinToString("\n\n")
  }

  /**
   * Takes the cut [cutKey] back: the conversation it hid is shown again, and when the files had been put back they
   * return to the snapshot taken just before that. Only while the cut is the last thing that happened in the thread
   * and no turn runs. The agent's session does not come back: the next message still starts a new one, with the
   * whole conversation as text. False, and the cut stays, when it cannot be taken back.
   */
  suspend fun undoRewind(cutKey: String): Boolean = whileIdle {
    // What a crash left of a handover is finished first: it would take what this makes due for what was given.
    swept.join()
    val thread = store.get(threadId) ?: return@whileIdle false
    if (thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING) return@whileIdle false
    val items = store.transcript(threadId)
    val cut = items.firstOrNull { it.key == cutKey } as? TranscriptItem.Cut ?: return@whileIdle false
    if (!cutIsLast(items, cutKey)) return@whileIdle false
    if (cut.filesRestored) {
      val result = cut.safetyCheckpoint?.let { number -> restorableFolder(thread)?.let { restoreTo(it, number) } }
      if (result == null) {
        store.append(threadId, TranscriptItem.Notice("$cutKey-undo", "Not undone: the snapshot of the files as they were is no longer there.", isError = true))
        store.flush(threadId)
        return@whileIdle false
      }
      if (incomplete(result)) {
        store.append(threadId, TranscriptItem.Notice("$cutKey-undo", restoreProblem(result), isError = true))
        store.flush(threadId)
        return@whileIdle false
      }
    }
    // Still so: the session the agent had is over, whatever the thread shows again.
    endAgentSession()
    store.remove(threadId, cutKey)
    store.remove(threadId, "$cutKey-undo")
    store.flush(threadId)
    showEnds(again = true)
    showLastWords()
    true
  } ?: false

  /**
   * What differs between snapshot [number] and the thread's folder as it is now, for looking at. The folder is
   * snapshotted for it, which changes nothing the user sees. Null while a turn runs, for a thread without
   * snapshots, and when the snapshot is not kept.
   */
  suspend fun compareWithNow(number: Int): SnapshotComparison? = whileIdle {
    val thread = store.get(threadId) ?: return@whileIdle null
    if (thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING) return@whileIdle null
    val folder = snapshotFolder() ?: return@whileIdle null
    withContext(Dispatchers.IO) {
      afterSnapshot?.join()
      val snapshots = checkpoints(folder)
      val target = snapshots.list().firstOrNull { it.index == number } ?: return@withContext null
      val now = snapshots.snapshot("when compared") ?: return@withContext null
      SnapshotComparison(target, now, snapshots.changedPaths(target, now))
    }
  }

  /** What changed between the snapshots with the numbers [from] and [to]. Null when they are not kept any more. */
  suspend fun compareSnapshots(from: Int, to: Int): SnapshotComparison? {
    val folder = snapshotFolder() ?: return null
    return withContext(Dispatchers.IO) {
      afterSnapshot?.join()
      val snapshots = checkpoints(folder)
      val kept = snapshots.list()
      val first = kept.firstOrNull { it.index == from } ?: return@withContext null
      val second = kept.firstOrNull { it.index == to } ?: return@withContext null
      (snapshots.compare(first, second) as? j3.checkpoints.ComparisonResult.Done)?.let { SnapshotComparison(first, second, it.paths) }
    }
  }

  /** What a look at the folder of this review found, for looking at: its two snapshots and the paths. Null when they are not kept any more; the line loses its link then. */
  suspend fun compareLook(look: j3.review.FolderLook): SnapshotComparison? {
    val folder = snapshotFolder() ?: return null
    return withContext(Dispatchers.IO) {
      afterSnapshot?.join()
      val snapshots = checkpoints(folder)
      val kept = snapshots.list()
      val from = kept.firstOrNull { it.index == look.from }
      val to = kept.firstOrNull { it.index == look.to }
      if (from == null || to == null) {
        // An empty list is also what a git that failed gives: that takes no link away.
        if (kept.isNotEmpty()) reviewLooks.pruned(kept.mapTo(HashSet()) { it.index })
        return@withContext null
      }
      (snapshots.compare(from, to) as? j3.checkpoints.ComparisonResult.Done)?.let { SnapshotComparison(from, to, it.paths) }
    }
  }

  /**
   * How many files of the thread's folder differ from snapshot [number]: what putting the files back to it would
   * change. Null when that cannot be told: a turn runs, the thread does not work in a worktree of its own, or the
   * snapshot is not kept. The folder as it is now is snapshotted for the comparison.
   */
  suspend fun changedFromSnapshot(number: Int): Int? = whileIdle { changedFrom(number, "before restore") }

  private suspend fun changedFrom(number: Int, label: String): Int? {
    val thread = store.get(threadId) ?: return null
    if (thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING) return null
    val folder = restorableFolder(thread) ?: return null
    return withContext(Dispatchers.IO) {
      afterSnapshot?.join()
      val snapshots = checkpoints(folder)
      val target = snapshots.list().firstOrNull { it.index == number } ?: return@withContext null
      val now = snapshots.snapshot(label) ?: return@withContext null
      snapshots.changedPaths(now, target).size
    }
  }

  /**
   * Puts the files of the thread's folder back to snapshot [number], on the user's word in the Details tab. The
   * folder as it is now is snapshotted first, and the thread says what was done and where that snapshot is. The
   * conversation and the agent's session stay as they are. Null when the files went back; otherwise why not, for
   * the user: a turn runs, the thread does not work in a worktree of its own, the snapshot is not kept, or the
   * restore stopped half way.
   */
  suspend fun restoreSnapshot(number: Int): String? {
    val refused = whileIdle {
      val thread = store.get(threadId) ?: return@whileIdle "The thread is no longer there."
      if (thread.state == ThreadState.WORKING || thread.state == ThreadState.WAITING) return@whileIdle NOT_WHILE_A_TURN_RUNS
      val folder = restorableFolder(thread) ?: return@whileIdle "Restoring is only for threads that work in their own worktree."
      val done = withContext(Dispatchers.IO + NonCancellable) {
        afterSnapshot?.join()
        val snapshots = checkpoints(folder)
        val target = snapshots.list().firstOrNull { it.index == number } ?: return@withContext null
        target to (try { snapshots.restore(target) } finally { filesChanged(folder) })
      } ?: return@whileIdle "Snapshot #$number is no longer kept."
      val (target, result) = done
      if (result == null) return@whileIdle "The files were not put back: the folder could not be snapshotted first."
      if (result.problem != null) {
        store.append(threadId, TranscriptItem.Notice("restore-${System.nanoTime()}", restoreProblem(result), isError = true))
        store.flush(threadId)
        return@whileIdle restoreProblem(result)
      }
      val what = listOfNotNull(
        result.restored.takeIf { it > 0 }?.let { "$it written" }, result.deleted.takeIf { it > 0 }?.let { "$it removed" },
        result.skipped.size.takeIf { it > 0 }?.let { "$it left as ${if (it == 1) "it is" else "they are"}" },
      ).joinToString(", ").ifEmpty { "nothing had to change" }
      store.append(threadId, TranscriptItem.Notice(
        "restore-${System.nanoTime()}",
        "Files put back to snapshot #${target.index} (${target.label}): $what. ${unnamedLeft(result)?.let { "$it. " } ?: ""}The folder as it was before is kept as snapshot #${result.safety.index}.",
        isError = false))
      store.flush(threadId)
      ""
    }
    return when (refused) {
      null -> NOT_WHILE_A_TURN_RUNS
      "" -> null
      else -> refused
    }
  }

  /** Ends the agent's session for good: the next message starts a new one and is given the conversation as text. */
  private suspend fun endAgentSession() {
    dropConnection()
    // Before the thread says that it was cut back: work of the old agent that is read later would stand after the cut.
    settleAside()
    val newest = newestHandover(store.transcript(threadId), store.get(threadId)?.segment)
    store.update(threadId) { sessionOver(it, newest?.attempt) }
  }

  /** [thread] without its agent's session. What that session cost and how full its context was is over with it. The account's limits are not. */
  private fun sessionOver(thread: j3.threads.J3Thread, settled: String?): j3.threads.J3Thread =
    sessionEnded(thread, settled, talk.secretsOf(threadId)) { store.nextTitleNumber(threadId, thread) }

  /**
   * Reads what the agent did by itself in the turns that no worker took, now that its connection is closed: into the
   * rows of the last turn, and nothing else. They change no mode, usage, limit or list, ask nothing and start nothing.
   * What cannot be read in [ASIDE_WAIT_MS] is let go. Call while no worker can run.
   */
  private suspend fun settleAside() {
    val left = synchronized(gate) {
      ownDue = false
      ArrayList(ownAside).also { ownAside.clear() }
    }
    if (left.isEmpty()) return
    var read = 0
    withTimeoutOrNull(ASIDE_WAIT_MS) {
      for ((_, own) in left) {
        val before = store.transcript(threadId)
        val turn = (nextTurn(before) - 1).coerceAtLeast(1)
        val reducer = TranscriptReducer(turn, part = j3.threads.nextOwnPart(before, turn))
        try {
          own.events.collect { event ->
            if (event is AgentEvent.TurnEnded || event is AgentEvent.Failed || event is AgentEvent.PermissionAsked || event is AgentEvent.QuestionAsked) return@collect
            synchronized(transcriptOrder) { reducer.apply(event)?.let { store.append(threadId, it) } }
          }
        }
        finally {
          closeOpenCalls(reducer)
        }
        read++
      }
    }
    if (read < left.size) LOG.info("j3: ${left.size - read} turns that an agent opened by itself were not read to their end")
    store.flush(threadId)
  }

  /** The snapshots that the transcript refers to: they are kept however old they are. */
  private fun referredCheckpoints(): Set<Int> {
    val items = store.transcript(threadId)
    val referred = items.mapNotNullTo(HashSet()) { (it as? TranscriptItem.UserMessage)?.checkpoint }
    // The two sides of a stay in the terminal, also of one that is not over.
    referred += listOfNotNull(store.get(threadId)?.visit?.checkpoint) + items.filterIsInstance<TranscriptItem.Visit>().flatMap { listOfNotNull(it.before, it.after) }
    // The two sides of a line that says what changed during a review.
    referred += reviewLooks.referred(items)
    // The way back from a cut, for as long as the cut can be undone.
    for (item in items) if (item is TranscriptItem.Cut && item.safetyCheckpoint != null && cutIsLast(items, item.key)) referred += item.safetyCheckpoint
    return referred
  }

  /** For tests: waits until the snapshot after the last turn is taken. */
  internal suspend fun awaitSnapshots() {
    afterSnapshot?.join()
  }

  /**
   * Counts the lines the thread changed and keeps them on the thread, for the thread list. On the side: the turn is
   * over and recorded before this starts, and nothing waits for it. One count runs at a time. A turn that ends
   * while a count runs asks for one more: that count is not written, because it is older than the turn, and the
   * thread is counted once again afterwards, however many turns ended meanwhile. A count that fails, or takes
   * longer than [countLimitMs], leaves no counts.
   */
  private fun countChangedLines() {
    if (store.get(threadId)?.baseCommit == null) return
    synchronized(countState) {
      if (counting) {
        countAgain = true
        return
      }
      counting = true
      countAgain = false
    }
    val job = scope.launch(Dispatchers.IO) {
      while (true) {
        val thread = store.get(threadId)
        val base = thread?.baseCommit
        val lines = if (thread == null || base == null) null else try {
          // Interruptible: when the limit is reached, or the session's scope ends, the git command that runs is stopped.
          withTimeoutOrNull(countLimitMs) { kotlinx.coroutines.runInterruptible { countLines(thread.workDir, base) } }
        }
        catch (e: CancellationException) {
          throw e
        }
        catch (_: Exception) {
          null
        }
        ensureActive()
        // Decided in one step with the write: a turn that ended meanwhile makes this count the older word, and it
        // is taken again; and counts for a folder or a commit the thread has left are not the thread's.
        val again = synchronized(countState) {
          if (countAgain) {
            countAgain = false
            true
          }
          else {
            counting = false
            if (thread != null && base != null) try {
              store.setLines(threadId, lines) { it.workDir == thread.workDir && it.baseCommit == base }
            }
            catch (e: Exception) {
              com.intellij.openapi.diagnostic.Logger.getInstance(ThreadSession::class.java).warn("j3: the line counts of thread $threadId could not be saved", e)
            }
            false
          }
        }
        if (!again) return@launch
      }
    }
    // Cut off, or never run: the next turn's count is not kept waiting for this one.
    job.invokeOnCompletion { cause -> if (cause != null) synchronized(countState) { counting = false; countAgain = false } }
  }

  private fun String?.isExecute() = this.equals("execute", ignoreCase = true)

  /** A request from the agent: answered at once if the thread's mode covers it, shown to the user otherwise. */
  private suspend fun asked(connection: AgentConnection, item: TranscriptItem.Permission, event: AgentEvent.PermissionAsked, turn: Long) {
    val thread = store.get(threadId) ?: return
    val tool = store.transcript(threadId).firstOrNull { it.key == item.toolCallKey } as? TranscriptItem.ToolCall
    // What the tool call was announced as and what the request says about itself must agree. If the request claims a
    // different kind, it is treated as a kind no mode approves by itself; files named by either one all have to pass.
    val announced = tool?.kind
    val claimed = event.toolKind
    val kind = when {
      // A plan review is one whichever of the two says so: no mode may answer it, so a second name must not hide it.
      isPlanReview(announced) || isPlanReview(claimed) -> SWITCH_MODE
      announced != null && claimed != null && announced != claimed -> "other"
      else -> claimed ?: announced ?: "other"
    }
    val choices = if (thread.isReview && (kind == SWITCH_MODE || answersPlan(item.choices))) planChoicesInReview(item.choices) else item.choices
    if (alone(thread) && refusedToReviewer(kind, setOf(announced, claimed), item.choices)) {
      // The user did not ask for a reviewer that works (#92): it is told no, and nobody is asked. Also after a Stop: a refusal approves nothing.
      answerGate.withLock {
        try { connection.deliverPermission(event.requestId, item.choices.firstOrNull { !it.allows }?.id) } catch (e: CancellationException) { throw e } catch (_: Exception) { }
      }
      return
    }
    val request = PermissionRequest(kind, (tool?.paths.orEmpty() + event.paths).distinct(), choices)
    // The command as the request names it, else as its tool call was announced. Matched against the rules of the
    // project's own j3.json, read now, and j3's allow rules for the project (ruling 4: never a worktree's copy).
    val command = j3.permissions.rules.requestCommand(event.command, tool?.command)
    // A mismatch keeps its mode decision on "other", but a command still meets the project's rules as one.
    val ruleKind = if (announced.isExecute() || claimed.isExecute() || command != null) "execute" else kind
    val verdict = rulesVerdict(thread, ruleKind, command)
    @Suppress("NAME_SHADOWING") val item = item.copy(
      choices = choices, kind = request.toolKind, paths = request.paths, kindMismatch = announced != null && claimed != null && announced != claimed,
      command = j3.permissions.rules.keptCommand(command),
    )
    // A request about a tool call nobody announced can be anything, a plan review included: the agent may say what
    // it is only afterwards. No mode answers it; it is for the user. A project's `never` still refuses it.
    val ruled = j3.permissions.rules.decideWithRules(thread.permissionMode, request, thread.projectPath, verdict, notesPaths(), thread.workDir)
    val decision = if (tool == null && ruled !is j3.permissions.rules.RuleDecision.Refuse) j3.permissions.rules.RuleDecision.Ask else ruled
    // The rule that made this happen, kept with the request; counted once it did.
    val mark = when {
      decision is j3.permissions.rules.RuleDecision.Refuse -> j3.permissions.rules.RuleMark(j3.permissions.rules.RuleKind.NEVER, decision.rule)
      decision is j3.permissions.rules.RuleDecision.Answer && verdict is j3.permissions.rules.RuleVerdict.Allow -> j3.permissions.rules.RuleMark(j3.permissions.rules.RuleKind.ALLOW, verdict.rule)
      decision is j3.permissions.rules.RuleDecision.Ask && verdict is j3.permissions.rules.RuleVerdict.Ask -> j3.permissions.rules.RuleMark(j3.permissions.rules.RuleKind.ASK, verdict.rule)
      else -> null
    }
    when (decision) {
      is j3.permissions.rules.RuleDecision.Refuse -> answerGate.withLock {
        // The project's rule is the user's word given beforehand: answered with the agent's one-time refusal, or
        // ended as a request nobody answered when it offers none. Also after a Stop: a refusal approves nothing.
        val delivered = try { connection.deliverPermission(event.requestId, decision.choiceId) } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
        val nth = 1 + store.transcript(threadId).count { it is TranscriptItem.Permission && it.rule?.kind == j3.permissions.rules.RuleKind.NEVER && it.rule.pattern == decision.rule }
        store.append(threadId, item.copy(
          chosenId = decision.choiceId.takeIf { delivered }, resolved = true, automatic = delivered, mode = thread.permissionMode.takeIf { delivered },
          rule = mark!!.copy(nth = nth),
        ))
        store.append(threadId, TranscriptItem.Notice(
          "${item.key}-refused", j3.permissions.rules.refusedNotice(decision.rule), isError = true, opens = rulesFileOf(thread.projectPath),
        ))
        j3.permissions.rules.ruleCounters.fired(thread.projectPath, decision.rule)
      }
      is j3.permissions.rules.RuleDecision.Answer -> answerGate.withLock {
        // In one step with a Stop, like an answer of the user's: after a Stop nothing is approved for them, and
        // an approval is recorded only when the agent's request was still waiting for it.
        val delivered = !stopRequested && connection.deliverPermission(event.requestId, decision.choiceId)
        store.append(threadId, item.copy(
          chosenId = decision.choiceId.takeIf { delivered }, resolved = true, automatic = delivered, mode = thread.permissionMode.takeIf { delivered },
          rule = mark.takeIf { delivered },
        ))
        if (delivered && mark != null) j3.permissions.rules.ruleCounters.fired(thread.projectPath, mark.pattern)
      }
      // In one step with a Stop, like an answer: a request that comes after it is never waited on.
      j3.permissions.rules.RuleDecision.Ask -> answerGate.withLock {
        @Suppress("NAME_SHADOWING") val item = item.copy(rule = mark)
        if (mark != null) j3.permissions.rules.ruleCounters.fired(thread.projectPath, mark.pattern)
        if (stopRequested) {
          // Shown as dismissed. The agent hears of it through the cancel of its turn.
          store.append(threadId, item.copy(resolved = true))
          store.flush(threadId)
          return@withLock
        }
        // One step with a change of the tool call ([requestChanged]): the content is read as the request is written.
        endOffers()
        synchronized(transcriptOrder) {
          val now = store.transcript(threadId).firstOrNull { it.key == item.toolCallKey } as? TranscriptItem.ToolCall
          openPermissions[item.key] = OpenPermission(event.requestId, request, turn, j3.threads.requestContent(item, now), verdict = verdict, command = command)
          store.append(threadId, item)
        }
        store.flush(threadId)
        if (store.get(threadId) != null) store.update(threadId) { it.copy(state = ThreadState.WAITING, waitingOn = item.key) }
      }
    }
  }

  /**
   * Answers an open permission request. A null [choiceId] dismisses it. [seenRevision] is the revision of the
   * request that the answer was given to ([TranscriptItem.Permission.revision]). A request that changed since
   * takes no answer: it stays open, and the thread says [j3.threads.REQUEST_CHANGED].
   */
  suspend fun answer(permissionKey: String, choiceId: String?, seenRevision: Int) {
    // The connection to tell the thread's mode to: a plan was accepted, or its acceptance was taken back.
    var tell: AgentConnection? = null
    var telling: Job? = null
    // The writes of the mode as they stand when the user's answer comes in, before any wait: a mode the user
    // picks while the answer waits for its turn is newer than the answer, and stays.
    val modeSeen = modeLock.withLock { modeRevision }
    try {
      answerGate.withLock { answerUnderGate(permissionKey, choiceId, seenRevision, modeSeen) { tell = it } }
    }
    finally {
      // The agent is told the mode j3 decided on, whatever its own idea of the answer is. The session does that
      // itself: it goes on when whoever answered is cut off, so the agent is not left in another mode.
      telling = tell?.let { connection -> scope.launch { applyMode(connection, atStart = false) } }
    }
    // Outside the gate: an agent that is slow to switch must not hold up a Stop.
    telling?.join()
  }

  /** The revision that the open request [permissionKey] has now; 0 for a request that is not open. For a test that answers a request as it stands. */
  internal fun revisionOf(permissionKey: String): Int = openPermissions[permissionKey]?.revision ?: 0

  /** Whether an answer for turn [turn] comes too late: Stop was pressed, or that turn is over. */
  private fun tooLate(turn: Long): Boolean = synchronized(gate) { stopRequested || turnNumber != turn } || !running.get()

  /**
   * [answer], in one step with a Stop: wholly before it, and then the agent gets the answer, or after it, and then
   * the answer is refused. [tellMode] gets the connection to tell the thread's mode to, when a plan was accepted or
   * its acceptance was taken back.
   */
  private suspend fun answerUnderGate(permissionKey: String, choiceId: String?, seenRevision: Int, modeSeen: Long, tellMode: (AgentConnection) -> Unit) {
    pendingNotes?.takeIf { it.key == permissionKey }?.let {
      if (seenRevision == 0 && (choiceId == null || choiceId == "allow" || choiceId == "deny")) finishNotes(choiceId)
      return
    }
    pendingSetup?.takeIf { it.first == permissionKey }?.let { (key, answer) ->
      // j3's own question never changes: an answer that names another revision was given to something else.
      if (seenRevision != 0) return
      // After a Stop an answer is refused. It is recorded only when the question took it: one that Stop or an
      // earlier answer closed already stays as it was closed.
      val given = choiceId.takeIf { !stopRequested }
      if (answer.complete(given)) markResolved(key, given, automatic = false)
      return
    }
    val connection = connection
    // The request is taken and Stop is looked at in one step, under the lock Stop sets its flag under.
    // One step with the writing of a tool call ([requestChanged]): the request is looked at and taken with no
    // change of its tool call in between.
    val (open, refused) = synchronized(transcriptOrder) {
      // What the thread holds now is what a click would be about: a tool call that is not what the revision was
      // made from makes a new revision first, and the answer is then one to an earlier revision.
      (store.transcript(threadId).firstOrNull { it.key == permissionKey } as? TranscriptItem.Permission)?.let { requestChanged(it.toolCallKey) }
      synchronized(gate) {
        val open = openPermissions[permissionKey] ?: return
        // The request is taken only as the version the answer saw. One that changed since, also in this moment, stays open.
        if (open.revision != seenRevision || !openPermissions.remove(permissionKey, open)) null
        else open to (choiceId != null && (stopRequested || connection == null || !running.get() || open.turn != turnNumber))
      }
    } ?: run {
      store.append(threadId, TranscriptItem.Notice("changed-$permissionKey", j3.threads.REQUEST_CHANGED, isError = false))
      return
    }
    // In a review the answer is looked at once more where it goes: one that is not offered, or not any more, is no answer.
    @Suppress("NAME_SHADOWING") val choiceId = choiceId?.takeIf { id ->
      store.get(threadId)?.isReview != true || (!isPlanReview(open.request.toolKind) && !answersPlan(open.request.choices)) || planChoicesInReview(open.request.choices).any { it.id == id && it.id != REVIEW_REFUSES }
    }
    if (refused) {
      // Stop was pressed, or the turn the request came in is over: nothing is sent and nothing is recorded as
      // given. The request is shown as dismissed; the agent hears of it through the cancel of its turn.
      markResolved(permissionKey, null, automatic = false)
      workingIfNothingIsOpen()
      return
    }
    // An accepted plan: the thread's mode is the one the chosen answer stands for, written before the agent hears
    // of the answer, so that whatever the agent then says about its mode is measured against it. A plan that is
    // rejected or dismissed changes nothing: the thread stays as it is.
    val accepted = if (isPlanReview(open.request.toolKind)) open.request.choices.firstOrNull { it.id == choiceId }?.takeIf { it.allows } else null
    var provisional: ProvisionalMode? = null
    var given: String? = null
    var approved: PlanToSave? = null
    try {
      afterClaim?.invoke()
      // The plan as it is approved, and the folder the thread works in now: taken before the agent hears of the
      // answer, so that nothing it does with it, and nothing the thread is given after, is what gets written.
      // A review changes no file, so its plan stays in the chat.
      if (accepted != null && savesPlans && store.get(threadId)?.isReview != true) approved = planToSave(permissionKey)
      if (accepted != null) provisional = planAccepted(accepted, open.turn, modeSeen)
      // Writing the mode can wait for others. A Stop pressed meanwhile is the last word: nothing is sent.
      // This look at Stop, under the lock Stop sets its flag under, is where the answer is decided on. A Stop that
      // comes after it waits for the gate this answer holds: the agent gets the answer first and the cancel second.
      // Recorded as given only when the agent's request was still waiting for it: one the agent took back, or whose
      // turn ended in this moment, is shown as dismissed.
      val delivered = if (choiceId != null && tooLate(open.turn)) false else try {
        connection?.deliverPermission(open.requestId, choiceId) ?: false
      }
      catch (e: CancellationException) {
        throw e
      }
      catch (_: Exception) {
        false
      }
      given = choiceId.takeIf { delivered }
    }
    finally {
      // Also when the answer was cut off: the card is never left open, and a mode nobody got is never left behind.
      withContext(NonCancellable) {
        val written = provisional
        if (written != null) {
          // The plan was not accepted after all: the thread is as it was, unless the mode was written again since.
          if (given == null) takeBack(written)
          if (connection != null && this@ThreadSession.connection === connection) tellMode(connection)
        }
        markResolved(permissionKey, given, automatic = false)
        workingIfNothingIsOpen()
        // The agent has the approval of its plan: the plan is written to a file of the thread's folder, off this thread.
        // A plan that was refused, dismissed or stopped is written nowhere.
        // Started whatever becomes of the session: an approved plan gets its file, or the line that says why not.
        if (accepted != null && given != null) approved?.let { plan ->
          planSave = scope.launch(Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.ATOMIC) { savePlanOf(permissionKey, plan) }
        }
      }
    }
  }

  /** Whether [choices] are the agent's answers to a plan, by their ids: it can say what it asks about after it asked. */
  private fun answersPlan(choices: List<PermissionChoice>): Boolean = choices.any { it.id in agent.planOptionModes || it.id in agent.planOptionsAsBefore }

  /** Whether [thread] is a review that an agent asked for and the user has written nothing in: only j3's own first message is there. */
  private fun alone(thread: j3.threads.J3Thread): Boolean = thread.asked != null && !j3.review.userWroteIn(store.transcript(threadId))

  /** Whether j3 itself refuses a request of a reviewer that an agent asked for: to change a file, or to leave the reading mode. [named]: the kinds that the call and the request name. */
  private fun refusedToReviewer(kind: String, named: Set<String?>, choices: List<PermissionChoice>): Boolean =
    kind == SWITCH_MODE || answersPlan(choices) || (named + kind).any { it?.lowercase() in CHANGING_KINDS }

  /**
   * Of the answers [choices] to a plan, those that a review offers: the ones that refuse, and the ones after which the agent goes on in its
   * mode that asks first. An answer that j3 does not know allows more. With none that refuses, one of j3's own stands for it.
   */
  private fun planChoicesInReview(choices: List<PermissionChoice>): List<PermissionChoice> {
    val asks = modeIdsNow()[PermissionMode.SUPERVISED] != null
    val kept = choices.filter { !it.allows || (asks && (agent.planOptionModes[it.id] == PermissionMode.SUPERVISED || it.id in agent.planOptionsAsBefore)) }
    return if (kept.any { !it.allows }) kept else kept + PermissionChoice(REVIEW_REFUSES, j3.review.reviewerWord("plan.refuse"), allows = false)
  }

  /** A seam for tests: whether an approved plan is written to a file. */
  @Volatile internal var savesPlans = true

  /** A seam for tests: the day a plan's file is named by. */
  @Volatile internal var planDay: () -> java.time.LocalDate = { java.time.LocalDate.now() }

  /** A seam for tests: runs when the writing of an approved plan begins, before anything of the thread is read for it. */
  @Volatile internal var planSaveStarts: (suspend () -> Unit)? = null

  /** The writing of the plan that was approved last, for a test to wait for. */
  @Volatile internal var planSave: Job? = null

  /** An approved plan as it is written to its file: the [folder] the thread worked in, the [title] its file is named by, and the [text]. */
  private class PlanToSave(val folder: String, val title: String, val text: String)

  /** The plan of the review [key] as it stands now, with the folder the thread works in now; null when there is no such thread or review. */
  private fun planToSave(key: String): PlanToSave? {
    val thread = store.get(threadId) ?: return null
    val items = store.transcript(threadId)
    val item = items.firstOrNull { it.key == key } as? TranscriptItem.Permission ?: return null
    val raw = j3.ui.chat.planText(item, items.firstOrNull { it.key == item.toolCallKey } as? TranscriptItem.ToolCall)
    // A review with no text of its own: the steps the agent listed, as the Plan window shows them.
    val steps = if (raw.isNotBlank()) emptyList() else j3.ui.chat.threadPlan(j3.threads.visibleItems(items))?.steps.orEmpty()
    return PlanToSave(thread.workDir, j3.ui.chat.planTitle(raw).first ?: thread.title, planFileText(raw, steps, thread.title))
  }

  /**
   * Writes the approved [plan] of the review [key] to a new file in `docs/plans` of the folder the thread worked in
   * ([savePlanNamed]): never outside that folder, never over a file. The review then says where its plan is
   * ([TranscriptItem.Permission.savedAs]), and the conversation says it too, or says why nothing was written. The
   * approval stands either way. Not cut off once it began. Nothing of the plan is logged.
   */
  private suspend fun savePlanOf(key: String, plan: PlanToSave) = withContext(NonCancellable) {
    planSaveStarts?.invoke()
    val saved = try {
      if (plan.text.isEmpty()) PlanSaved.NotSaved(PLAN_EMPTY) else 
        // Through the file system of the JDK itself: a folder opened through the app's own cannot be held open, and no plan would be saved in the app.
        savePlanNamed(j3.checkpoints.jdkFileSystem().getPath(plan.folder), planDay(), plan.title, plan.text)
    }
    catch (_: Exception) {
      // Whatever went wrong: the conversation says that nothing was saved, never nothing at all.
      PlanSaved.NotSaved(PLAN_NOT_WRITABLE)
    }
    // Also a plan that was not saved can have left a folder or a part of a file.
    filesChanged(plan.folder)
    // A thread that was deleted meanwhile takes no line: there is no conversation to say it in.
    runCatching {
      // One step with every other writing of the card.
      synchronized(transcriptOrder) {
        if (saved is PlanSaved.Saved) {
          (store.transcript(threadId).firstOrNull { it.key == key } as? TranscriptItem.Permission)?.let { store.append(threadId, it.copy(savedAs = saved.relative)) }
        }
        store.append(threadId, TranscriptItem.Notice("plan-saved-$key", planSavedNotice(saved), isError = saved is PlanSaved.NotSaved))
      }
    }
    Unit
  }

  /**
   * Undoes the mode written for a plan answer the agent never got. Only when that write is still the last one: a
   * mode picked since then is the user's, and stays.
   */
  private suspend fun takeBack(written: ProvisionalMode) = modeLock.withLock {
    planAcceptedIn = -1L
    if (written.kept || modeRevision != written.revision) return@withLock
    modeRevision++
    store.update(threadId) { it.copy(permissionMode = written.mode, modeBeforePlan = written.modeBeforePlan) }
  }

  /**
   * The tool call [toolKey] was announced or changed. A request about it that is still open has a new content then:
   * its revision goes up, so an answer given to what was shown before is refused ([answer]). A call that the agent
   * now says is a plan review makes its request one: the card says so, and no mode answers it.
   */
  private fun requestChanged(toolKey: String) {
    if (openPermissions.isEmpty()) return
    // One step with the writing of an answer ([markResolved]): the card is written again while it is open, or not
    // at all. A card answered in this moment is never written back as open.
    synchronized(transcriptOrder) {
      val items = store.transcript(threadId)
      val tool = items.firstOrNull { it.key == toolKey } as? TranscriptItem.ToolCall ?: return
      // Iterated directly: copying a concurrent map first (toList) can fail when an entry goes away between the
      // size check and the read.
      for ((key, open) in openPermissions) {
        val shown = items.firstOrNull { it.key == key } as? TranscriptItem.Permission ?: continue
        if (shown.toolCallKey != toolKey || shown.resolved) continue
        val asked = open.request.toolKind
        // A plan review stays one. A call that is now of another kind than the request makes the request of a kind
        // that no mode answers. Every file the call now names has to pass too.
        val kind = when {
          isPlanReview(tool.kind) || isPlanReview(asked) -> SWITCH_MODE
          tool.kind == asked -> asked
          else -> "other"
        }
        if (store.get(threadId)?.let(::alone) == true && refusedToReviewer(kind, setOf(tool.kind, asked), shown.choices)) {
          // What it is came after the question: it is refused all the same, and nobody can allow it any more.
          val no = shown.choices.firstOrNull { !it.allows }?.id
          if (openPermissions.remove(key, open)) {
            store.append(threadId, shown.copy(resolved = true, chosenId = no, automatic = true))
            val from = synchronized(gate) { connection }
            scope.launch { try { from?.deliverPermission(open.requestId, no) } catch (e: CancellationException) { throw e } catch (_: Exception) { } }
            workingIfNothingIsOpen()
          }
          continue
        }
        val paths = (open.request.paths + tool.paths).distinct()
        val choices = if (kind == SWITCH_MODE && store.get(threadId)?.isReview == true) planChoicesInReview(shown.choices) else shown.choices
        val after = shown.copy(choices = choices, kind = kind, paths = paths, kindMismatch = shown.kindMismatch || (kind == "other" && asked != "other"))
        val content = j3.threads.requestContent(after, tool)
        // A command that changed under its request was judged by no rule: it stays the user's, whatever the mode,
        // and an answer given to the command shown before is refused.
        val command = j3.permissions.rules.requestCommand(open.command, tool.command)
        val commandChanged = command != open.command
        val revision = j3.threads.revisionAfter(open.revision, open.content, content).let { if (commandChanged && it == open.revision) it + 1 else it }
        if (revision == open.revision) continue
        val request = open.request.copy(toolKind = kind, paths = paths, choices = choices)
        val verdict = if (!commandChanged) open.verdict else j3.permissions.rules.RuleVerdict.Ask("")
        // Replaced only when it is still this one: a request that was taken for an answer in this moment is not put back.
        if (openPermissions.replace(key, open, OpenPermission(open.requestId, request, open.turn, content, revision, verdict, command))) {
          store.append(threadId, after.copy(revision = revision, command = j3.permissions.rules.keptCommand(command)))
        }
      }
    }
  }

  /**
   * Puts the thread in the mode the accepted plan answer [choice] stands for. An answer nobody listed stands for
   * asking about everything. Returns what to undo if the agent does not get the answer.
   */
  private suspend fun planAccepted(choice: PermissionChoice, turn: Long, modeSeen: Long): ProvisionalMode? = modeLock.withLock {
    // Stop was pressed while this waited for the lock: the plan is not accepted, and no mode is written for it.
    if (tooLate(turn)) return@withLock null
    val thread = store.get(threadId) ?: return@withLock null
    planAcceptedIn = turn
    // The user picked a mode after giving this answer: the plan is accepted, and the thread keeps the newer mode.
    // The agent is told that mode after the answer, like any mode a plan answer leaves.
    if (modeRevision != modeSeen) return@withLock ProvisionalMode(modeRevision, thread.permissionMode, thread.modeBeforePlan, kept = true)
    val mode = when {
      // A review thread is read-only: an accepted plan goes on asking for everything.
      thread.isReview -> PermissionMode.SUPERVISED
      else -> when (choice.id) {
      in agent.planOptionModes -> agent.planOptionModes.getValue(choice.id)
      // A thread that is not in Plan for j3 (the agent planned in a way of its own, or the user picked another
      // mode a moment ago) goes on in the mode it is in. One that is goes back to the mode it came from.
      in agent.planOptionsAsBefore ->
        if (thread.permissionMode != PermissionMode.PLAN) thread.permissionMode
        else thread.modeBeforePlan?.takeIf { it != PermissionMode.PLAN } ?: PermissionMode.SUPERVISED
      else -> {
        store.append(threadId, TranscriptItem.Notice(
          "mode-${System.nanoTime()}",
          "j3 does not know what the answer \"${choice.label}\" lets the agent do, so this thread is in ${PermissionMode.SUPERVISED.label} and asks for everything.", isError = false,
        ))
        PermissionMode.SUPERVISED
      }
      }
    }
    val revision = ++modeRevision
    store.update(threadId) { it.copy(permissionMode = mode, modeBeforePlan = null) }
    ProvisionalMode(revision, thread.permissionMode, thread.modeBeforePlan)
  }

  /** The agent asks the user something. Only the user answers it: no mode does, and no way a turn ends does. */
  private suspend fun questionAsked(connection: AgentConnection, item: TranscriptItem.Question, event: AgentEvent.QuestionAsked) = answerGate.withLock {
    if (stopRequested) {
      // Asked after Stop was pressed: nobody is to be kept waiting for it. It is cancelled at once.
      synchronized(transcriptOrder) { store.append(threadId, item) }
      markQuestion(item.key, null)
      store.flush(threadId)
      cancelQuestions(connection, listOf(event.requestId))
      return@withLock
    }
    endOffers()
    // Taken in before it is shown: an answer given the moment it shows finds it.
    openQuestions[item.key] = event.requestId
    synchronized(transcriptOrder) {
      store.append(threadId, event.autoAnswerSeconds?.let { item.copy(autoAnswerAt = System.currentTimeMillis() + it * 1000) } ?: item)
    }
    store.flush(threadId)
    // In one step: whoever watches the store must never see a question as an approval first.
    if (store.get(threadId) != null) store.update(threadId) { it.copy(state = ThreadState.WAITING, question = true, waitingOn = item.key) }
  }

  /** The agent took its question back: it is shown as dismissed, and the agent is told nothing. */
  private suspend fun questionWithdrawn(requestId: String) = answerGate.withLock {
    val key = openQuestions.entries.firstOrNull { it.value == requestId }?.key ?: return@withLock
    if (openQuestions.remove(key) == null) return@withLock
    markQuestion(key, null)
    workingIfNothingIsOpen()
  }

  /**
   * Answers an open question of the agent's. Null [answers] dismiss it: the agent is told that nobody answered.
   * Does nothing for a question that is no longer open, so it is answered once and never after its turn.
   */
  suspend fun answerQuestion(key: String, answers: Map<String, List<String>>?): Boolean =
    // After an `Answer and build` that is under way, never in the middle of it: there the thread shows a mode the agent may not be in yet.
    selectionOrder.withLock { answerQuestionIf(key, answers) { true } }

  /**
   * [answerQuestion], when [allowed] says yes under the gate answers are given under: asked there, so that what it
   * looks at is as it is when the answer goes. A no leaves the question open. True when the agent was given the answer.
   */
  private suspend fun answerQuestionIf(
    key: String, answers: Map<String, List<String>>?,
    /** `Answer and build`: an answer that fails on its way to the agent leaves the question open, as it was. */
    keepWhenItFails: Boolean = false,
    allowed: suspend () -> Boolean,
  ): Boolean = answerGate.withLock {
    if (!allowed()) return@withLock false
    val requestId = openQuestions.remove(key) ?: return@withLock false
    val connection = connection
    // After a Stop, or with nobody left to tell, an answer is refused: not sent, not recorded as given. The
    // question is shown as dismissed and the agent is told that nobody answered.
    val wanted = answers?.takeIf { !stopRequested && connection != null && running.get() }
    // Recorded as given only when the agent's question was still waiting for it.
    var failed = false
    val delivered = try {
      wanted != null && connection != null && connection.deliverQuestion(requestId, wanted)
    }
    catch (e: CancellationException) {
      markQuestion(key, null)
      throw e
    }
    catch (_: Exception) {
      failed = true
      false
    }
    // The answer did not go, and nothing says the agent's question is gone: the question waits as before, to be
    // answered again. Not after a Stop, and not when the turn is over: then it is closed below, as any other.
    if (failed && keepWhenItFails && wanted != null && !stopRequested && running.get() && this.connection === connection) {
      openQuestions[key] = requestId
      return@withLock false
    }
    markQuestion(key, wanted.takeIf { delivered })
    workingIfNothingIsOpen()
    if (wanted == null) cancelQuestions(connection, listOf(requestId))
    wanted != null && delivered
  }

  /** After an answer: the thread counts as a question only while one is open, and works again when nothing is. */
  private fun workingIfNothingIsOpen() {
    if (openQuestions.isEmpty() && pendingSetup == null && store.get(threadId)?.question == true) store.update(threadId) { it.copy(question = false) }
    if (openPermissions.isEmpty() && openQuestions.isEmpty() && pendingNotes == null && running.get()) {
      setState(ThreadState.WORKING)
      if (pendingSetup == null && !closing && !stopRequested && !retired && synchronized(gate) { switching == null }) {
        heldLook.trySend(Unit)
      }
    }
    // The newest request was answered and an older one is open still: the thread waits on nothing new.
    val on = store.get(threadId)?.waitingOn
    if (on != null && !openPermissions.containsKey(on) && !openQuestions.containsKey(on) && pendingSetup?.first != on && pendingNotes?.key != on) {
      store.update(threadId) { it.copy(waitingOn = null) }
    }
  }

  /**
   * `Answer and build`: the thread leaves Plan mode for the mode it had before, Supervised when none is known, and
   * then the question [key] is answered with [answers]. One step: a mode that the user picks meanwhile waits until
   * it is over ([selectionOrder]). The answer goes only when the thread then shows that mode, the agent took it, and
   * no Stop came: a question is never answered in a mode the thread does not show, or the agent is not in. When the
   * agent refuses the mode, or anything else comes between the switch and the answer, the thread is in Plan mode
   * again, as the agent is, and a question that still waits says [BUILD_REFUSED] ([buildRefused]). j3 cannot make an
   * agent build. It can stop holding it to read-only. In a thread that is not in Plan mode nothing happens.
   */
  suspend fun answerAndBuild(key: String, answers: Map<String, List<String>>) = selectionOrder.withLock {
    val thread = store.get(threadId) ?: return@withLock
    // Only a question that waits, in a thread that plans, with no Stop pressed: else nothing changes.
    if (thread.permissionMode != PermissionMode.PLAN || stopRequested || !openQuestions.containsKey(key)) return@withLock
    _buildRefused.value = null
    val after = thread.modeBeforePlan?.takeIf { it != PermissionMode.PLAN } ?: PermissionMode.SUPERVISED
    var answered = false
    var wrote: Long? = null
    try {
      // The agent is told its own matching mode; a refusal is this step's to say.
      // What else waits is not decided under the new mode yet: not before the agent has taken it and has its answer.
      // The writing of the mode is known before the agent is asked: a step that is cut off there still takes it back.
      // An agent that does not say in time whether it took the mode has not taken it.
      wrote = writeMode(after)
      if (wrote != null) connection?.let { withTimeoutOrNull(buildSwitchWaitMs) { switchAgentMode(it, atStart = false, quietRefusal = true) } }
      val told = modeTold
      // Asked once more where the answer goes: the thread shows the mode, the agent took it, nothing told it another
      // mode since, and no Stop came. Nor was the mode written again since the agent took it: by the agent itself,
      // or by an answer to a plan. Not cut off between the agent having the answer and this knowing so.
      answered = withContext(NonCancellable) {
        answerQuestionIf(key, answers, keepWhenItFails = true) {
          !stopRequested && store.get(threadId)?.permissionMode == after && told != null && told.mode == after && told.taken && modeTold === told &&
          modeLock.withLock { modeRevision == told.revision }
        }
      }
      if (answered) connection?.let { answerWhatTheModeCovers(it) }
    }
    finally {
      // Also when this was cut off: a thread that left Plan mode for an answer that did not go is not left there.
      if (!answered) withContext(NonCancellable) { backToPlan(key, wrote, thread.modeBeforePlan) }
    }
  }

  /** [answerAndBuild] in the session's own scope: a tab that is closed after the press does not cut it in two. */
  fun answerAndBuildInSession(key: String, answers: Map<String, List<String>>): Job = scope.launch { answerAndBuild(key, answers) }

  /**
   * `Answer and build` did not answer the question [key]: the thread, whose mode it wrote as the writing [wrote],
   * plans again, with [before] as its mode from before, and so does the agent. An agent that refused the mode is in
   * its plan mode still and is told nothing. A mode that somebody else wrote meanwhile stands, also the same mode:
   * it is theirs. Call under [selectionOrder].
   */
  private suspend fun backToPlan(key: String, wrote: Long?, before: PermissionMode?) {
    val written = modeLock.withLock {
      if (wrote == null || modeRevision != wrote) return@withLock null
      modeRevision++
      request?.cancel()
      store.update(threadId) { it.copy(permissionMode = PermissionMode.PLAN, modeBeforePlan = before) }
      modeRevision
    }
    if (written != null) {
      val told = modeTold
      if (told != null && told.revision == wrote && !told.taken) modeTold = ModeTold(PermissionMode.PLAN, taken = true, revision = written)
      // Bounded as the way out was: an agent that answers nothing does not hold every later pick, and every answer.
      else connection?.let { withTimeoutOrNull(buildSwitchWaitMs) { applyMode(it, atStart = false) } }
    }
    // In one step with an answer or a close of the question: a question that is gone gets no line.
    answerGate.withLock { if (openQuestions.containsKey(key)) _buildRefused.value = BuildRefused(key, BUILD_REFUSED) }
  }

  /**
   * Changes how much the agent may do without asking. Takes effect at once: the agent is switched to its own matching
   * mode if it has one, and requests that are already waiting are decided again under the new mode.
   */
  suspend fun selectPermissionMode(mode: PermissionMode) {
    // Written after an `Answer and build` that is under way, never in the middle of it. Not held while the agent is
    // told: a mode picked while the agent takes its time over the one before is written at once, and told next.
    selectionOrder.withLock { writeMode(mode) } ?: return
    connection?.let { applyMode(it, atStart = false) }
  }

  /** Writes [mode] as the thread's. Gives the writing, null when nothing was written: an agent the user added takes only a mode its session has. */
  private suspend fun writeMode(mode: PermissionMode): Long? = modeLock.withLock {
    // A review thread is read-only: it plans or asks for everything, and takes no other mode.
    if (store.get(threadId)?.isReview == true) {
      if (mode != PermissionMode.PLAN && mode != PermissionMode.SUPERVISED) return@withLock null
      // And only one that its agent has itself: j3's own answers do not keep a review.
      if ((!agent.learnsModes || _reportedModes.value != null) && mode !in modeIdsNow()) return@withLock null
    }
    // Ahead of a session only a mode is taken back.
    if (agent.learnsModes) {
      val reported = _reportedModes.value
      val answered = mode in j3.agents.J3_ANSWERED_MODES && answersHold(reported)
      val keptAuto = reported == null && mode == PermissionMode.AUTO &&
        knownModels?.let { kept -> try { kept.modesOf(agent.id, agent.custom?.command)?.contains(PermissionMode.AUTO) } catch (_: Exception) { null } } == true
      if (!answered && !keptAuto && (reported == null || mode !in reported.ids)) return@withLock null
    }
    modeRevision++
    // At once, and for good: back from Plan before anybody looks is a change all the same.
    request?.cancel()
    store.update(threadId) { it.copy(permissionMode = mode, modeBeforePlan = beforePlan(it, mode)) }
    modeRevision
  }

  /**
   * Brings the agent and the open requests in line with the mode stored on the thread. One call to the agent at a
   * time, and each from the stored mode as it is when its turn comes. A mode written while the agent was being told
   * an older one is told next. So the agent is not left in a looser mode than the thread shows.
   */
  private suspend fun applyMode(connection: AgentConnection, atStart: Boolean, quietRefusal: Boolean = false): Boolean {
    if (!switchAgentMode(connection, atStart, quietRefusal)) return false
    // Outside the mode lock: the open requests are decided under the gate answers are given under, and whoever
    // holds that gate may be waiting for the mode lock.
    answerWhatTheModeCovers(connection)
    return true
  }

  private suspend fun switchAgentMode(connection: AgentConnection, atStart: Boolean, quietRefusal: Boolean = false): Boolean =
    agentModeOrder.withLock { tellAgentTheMode(connection, atStart, quietRefusal) }

  /** The last time the agent was told a mode: which mode of the thread, as which writing of it ([revision]), and whether the agent took it. */
  private class ModeTold(val mode: PermissionMode, val taken: Boolean, val revision: Long)
  @Volatile private var modeTold: ModeTold? = null

  /** Call under [agentModeOrder]. False when the agent did not take the mode at the start, or the thread is gone. */
  private suspend fun tellAgentTheMode(connection: AgentConnection, atStart: Boolean, quietRefusal: Boolean = false): Boolean {
    while (true) {
      // The mode is read under its lock and the agent is called outside it: an agent that takes its time over the
      // switch, or waits for an answer first, must not keep the mode from being written.
      val (mode, revision) = modeLock.withLock { store.get(threadId)?.let { it.permissionMode to modeRevision } } ?: return false
      // The session let this agent go while the call waited: there is nobody to tell, and nothing to say of the agent it has now.
      if (this.connection !== connection) return true
      // j3's own answers apply a mode the agent has no word for: the agent is put in its asking mode, and j3 answers.
      if (atStart) store.get(threadId)?.takeIf { it.permissionMode == mode }?.let(::missingMode)?.let {
        startWaits = it
        return false
      }
      val review = store.get(threadId)?.isReview == true
      // j3's own answers do not keep a review: with no mode of the agent's own for it, its agent is stopped.
      if (review && !atStart && modeIdsNow()[mode] == null) {
        store.append(threadId, TranscriptItem.Notice("mode-${System.nanoTime()}", switchWord("review.left", agent.name), isError = true))
        stopReviewer(connection)
        return false
      }
      val asking = modeIdsNow()[PermissionMode.SUPERVISED].takeIf { agent.learnsModes && mode in j3.agents.J3_ANSWERED_MODES }
      // For Auto-accept edits its asking mode first: its own mode of that name lets edits through unasked, also outside
      // the thread's folder, which j3's answers refuse. Full access lets everything through either way.
      val agentMode = (if (mode == PermissionMode.AUTO_ACCEPT_EDITS) asking else null) ?: modeIdsNow()[mode] ?: asking ?: return if (agent.learnsModes) withoutAMatchingMode(mode, revision, atStart) ?: continue else {
        // This agent has no mode of its own for it: there is nothing to tell, and nothing it could refuse.
        modeTold = ModeTold(mode, taken = true, revision = revision)
        true
      }
      val before = switchStarts(agentMode)
      val loose = synchronized(gate) { looseModes }
      val switched = try {
        // In a review the agent has to say itself that it is in the mode: that it took the request is not enough.
        connection.selectMode(agentMode) && (store.get(threadId)?.isReview != true || connection.confirmsMode(agentMode))
      }
      catch (e: CancellationException) {
        switchEnded(connection, before)
        throw e
      }
      catch (_: Exception) {
        false
      }
      // Noted also for a switch that was overtaken: the agent is where the switch left it, whatever the thread wants now.
      if (switched) agentIsIn(connection, agentMode) else switchEnded(connection, before)
      // The session let this agent go before it answered. What it said is not said of the thread, nor of the agent it has
      // now: that one is told the thread's mode by its own start, which waits for this to end.
      if (this.connection !== connection) return true
      modeTold = ModeTold(mode, switched, revision)
      // The mode was written again meanwhile: what the agent said about the older one no longer counts.
      // Also not when the agent was let go while this waited for the lock.
      if (modeLock.withLock { if (this.connection !== connection) return true; modeRevision != revision }) continue
      // Who asked for the mode puts the thread back themselves and says so ([answerAndBuild]).
      if (!switched && quietRefusal) return false
      // Not for Supervised itself: there is no stricter mode to fall back to, and the notice below says what holds.
      if (!switched && agent.learnsModes && !atStart && !review && mode != PermissionMode.SUPERVISED) {
        // Nothing but its session says which mode this agent is in. The thread does not keep a mode the agent
        // refused: j3 would answer its requests under a mode the menu does not show.
        modeLock.withLock {
          if (this.connection !== connection) return true
          if (modeRevision != revision) return@withLock
          modeRevision++
          store.update(threadId) { it.copy(permissionMode = PermissionMode.SUPERVISED, modeBeforePlan = null) }
        }
        val reported = _reportedModes.value
        store.append(threadId, TranscriptItem.Notice(
          "mode-${System.nanoTime()}",
          "${agent.name} could not be switched to its ${mode.label} mode. ${whereTheAgentIs(reported)} j3 asks you about each request the agent sends.",
          isError = true,
        ))
        continue
      }
      if (!switched && atStart && store.get(threadId)?.let { it.opening || needsMode(it) } == true) {
        startWaits = unstarted(SwitchProblem.Kind.MODE, switchWord("start.mode", agent.name, mode.label))
        return false
      }
      // j3's own answers are no way through for a review: the agent is stopped.
      if (!switched && !atStart && store.get(threadId)?.isReview == true) {
        store.append(threadId, TranscriptItem.Notice("mode-${System.nanoTime()}", switchWord("review.left", agent.name), isError = true))
        stopReviewer(connection)
        return false
      }
      if (!switched) {
        val text = if (atStart) "The agent could not be switched to its ${mode.label} mode, so nothing was sent to it. " +
                                "Send the message again to retry, or pick another mode."
                   else "The agent could not be switched to its ${mode.label} mode, so it may act without asking. " +
                        "j3 still applies ${mode.label} to every request the agent sends."
        store.append(threadId, TranscriptItem.Notice("mode-${System.nanoTime()}", text, isError = true))
        if (atStart) return false
      }
      // Back in its mode, and it announced no other one since it was told: it takes messages again. A start says so itself.
      else if (!atStart) synchronized(gate) { if (modeDue === connection && looseModes == loose) modeDue = null }.also { heldLook.trySend(Unit) }
      return true
    }
  }

  /**
   * Stops the reply of [reviewer], which does not keep to the mode of its review, and lets it go. From here on it takes
   * no message: the next one starts it anew, and it is asked for the mode again. Touches no agent that comes after it.
   */
  private fun stopReviewer(reviewer: AgentConnection) {
    val turn = synchronized(gate) {
      if (connection !== reviewer) return
      modeDue = reviewer
      // Not a turn whose message has not come to this agent: it goes on with the next start.
      if (workerActive && browserPrompt == turnNumber) turnNumber else -1
    }
    fun runs() = synchronized(gate) { workerActive && turnNumber == turn }
    scope.launch {
      while (runs() && !running.get()) delay(5)
      stop(turn)
      withTimeoutOrNull(RETIRE_WAIT_MS) { while (runs()) delay(20) }
      dropIfCurrent(reviewer)
    }
  }

  /**
   * Whether [thread] goes on only with an agent that has the thread's mode itself: j3's own answers are no way
   * through. Every review, at each start. In a thread that changed its agent: Plan at each start, Supervised for an agent
   * that has taken no message yet.
   */
  private fun needsMode(thread: j3.threads.J3Thread): Boolean =
    thread.isReview || thread.segment > 0 && (thread.permissionMode == PermissionMode.PLAN || (thread.opening && thread.permissionMode == PermissionMode.SUPERVISED))

  /** Why the session of the agent cannot keep the mode of [thread], which it has to ([needsMode]); null when it can. */
  private fun missingMode(thread: j3.threads.J3Thread): Unstarted? {
    val unproven = thread.isReview && agent.askingUnproven
    if (!needsMode(thread) || (modeIdsNow()[thread.permissionMode] != null && !unproven)) return null
    val why = if (unproven) "fit.review" else if (thread.permissionMode == PermissionMode.PLAN) "fit.plan" else if (thread.isReview) "fit.review" else "fit.asks"
    return unstarted(SwitchProblem.Kind.MODE, switchWord(why, agent.name))
  }

  /** The agent's own mode for each j3 mode, as this thread knows it now: of the session for an agent the user added. */
  private fun modeIdsNow(): Map<PermissionMode, String> = if (agent.learnsModes) _reportedModes.value?.ids.orEmpty() else agent.modeIds

  /** Notes that the agent of [connection] is in the mode [modeId] of its own now. Only kept for an agent the user added, and not for one that the session let go. */
  private fun agentIsIn(connection: AgentConnection, modeId: String) {
    while (true) {
      val before = _reportedModes.value ?: return
      // After the modes were read: those of the next agent are others, and are not written over.
      if (this.connection !== connection) return
      if (before.current == modeId || _reportedModes.compareAndSet(before, before.copy(current = modeId, leaving = null))) break
    }
  }

  /**
   * A switch of the agent to the mode [to] of its own begins. Until it ends nothing says which of the two modes the
   * agent is in, and the menu shows none. Gives what to hand to [switchEnded] when the agent does not take the mode.
   */
  private fun switchStarts(to: String): ReportedModes? {
    while (true) {
      val before = _reportedModes.value ?: return null
      if (before.current == to || before.current == null) return null
      if (_reportedModes.compareAndSet(before, before.copy(current = null, leaving = before.current))) return before
    }
  }

  /** The agent of [connection] did not take the mode: it is where it was [before], unless it said something else meanwhile, or another agent is there now. */
  private fun switchEnded(connection: AgentConnection, before: ReportedModes?) {
    if (before == null) return
    while (true) {
      val now = _reportedModes.value ?: return
      if (this.connection !== connection) return
      if (now.current != null || _reportedModes.compareAndSet(now, now.copy(current = before.current, leaving = null))) return
    }
  }

  /** The agent's mode [modeId] in a notice: never by an id that j3 does not know. */
  private fun ownMode(modeId: String): String = ownModePhrase(modeId, _reportedModes.value?.names.orEmpty())

  /** A sentence on the mode the agent is in by its own account. */
  private fun whereTheAgentIs(reported: ReportedModes?): String =
    if (reported?.current == null) "It goes by its own permissions." else "It is in ${ownModePhrase(reported.current, reported.names)}."

  /** Notice shown when a Supervised send is refused because the agent is in `accept-edits`, `auto` or `full`. */
  private fun supervisedBlockedWords(reported: ReportedModes?): String =
    if (reported != null && PermissionMode.SUPERVISED in reported.ids)
      "The agent could not be switched to its Supervised mode, so nothing was sent to it. Send the message again to retry, or pick another mode."
    else
      "${agent.name} has no mode that j3 knows as Supervised. ${whereTheAgentIs(reported)} Nothing was sent to it."

  /**
   * The thread of an agent the user added holds [mode], and the session has no mode of that meaning. Call under
   * [agentModeOrder]. Null when the mode was written again meanwhile.
   *
   * Supervised stays on the thread as j3's own rule: j3 asks about each request the agent sends. The menu names the
   * agent's own mode. A looser mode does not stay, and at the start nothing is sent: the user picked it for an agent
   * that had it.
   */
  private suspend fun withoutAMatchingMode(mode: PermissionMode, revision: Long, atStart: Boolean): Boolean? {
    val reported = _reportedModes.value
    if (mode in j3.agents.J3_ANSWERED_MODES && (mode == PermissionMode.SUPERVISED || answersHold(reported))) {
      // Never send a Supervised turn while the agent is in a recognized automatic mode (accept-edits, auto, full).
      if (supervisedInAutomaticMode(mode, reported)) {
        val words = supervisedBlockedWords(reported)
        if (atStart && store.get(threadId)?.opening == true) {
          startWaits = unstarted(SwitchProblem.Kind.MODE, switchWord("start.noMode", agent.name, mode.label))
          return false
        }
        store.append(threadId, TranscriptItem.Notice("mode-${System.nanoTime()}", words, isError = true))
        if (atStart) startWaits = unstarted(SwitchProblem.Kind.MODE, words)
        return false
      }
      // j3's own answers apply the mode. Said once for a session, and only by an agent that has modes.
      val does = if (mode == PermissionMode.SUPERVISED) "j3 asks you about each request the agent sends." else "j3 answers each request the agent sends as ${mode.label} does."
      if (atStart && reported?.current != null) store.append(threadId, TranscriptItem.Notice(
        "mode-${System.nanoTime()}", "${agent.name} has no mode that j3 knows as ${mode.label}. ${whereTheAgentIs(reported)} $does", isError = false,
      ))
      return true
    }
    val written = modeLock.withLock {
      if (modeRevision != revision) return@withLock false
      modeRevision++
      store.update(threadId) { it.copy(permissionMode = PermissionMode.SUPERVISED, modeBeforePlan = null) }
      true
    }
    if (!written) return null
    if (atStart && store.get(threadId)?.opening == true) {
      startWaits = unstarted(SwitchProblem.Kind.MODE, switchWord("start.noMode", agent.name, mode.label))
      return false
    }
    val sent = if (atStart) " Nothing was sent to it. Send the message again to go on." else ""
    store.append(threadId, TranscriptItem.Notice(
      "mode-${System.nanoTime()}", "${agent.name} has no ${mode.label} mode in this session. ${whereTheAgentIs(reported)}$sent", isError = true,
    ))
    return !atStart
  }

  /**
   * Decides the open requests again under the thread's mode as it is now. In one step with a Stop, like an answer
   * of the user's: after a Stop nothing is approved for them.
   */
  private suspend fun answerWhatTheModeCovers(connection: AgentConnection) = answerGate.withLock {
    for (key in ArrayList(openPermissions.keys)) {
      // Looked at before each answer: a Stop pressed while an earlier one went out ends this.
      // So does an agent that the session let go: nothing is answered in its name.
      if (stopRequested || !running.get() || this.connection !== connection) return@withLock
      val thread = store.get(threadId) ?: return@withLock
      val mode = thread.permissionMode
      // The rules are read again: a rule written, or a j3.json broken, while the request waited counts. A request a
      // rule asked, or whose command changed, stays asked whatever the files say now.
      val waiting = openPermissions[key] ?: continue
      val fresh = if (waiting.verdict is j3.permissions.rules.RuleVerdict.Ask) waiting.verdict else rulesVerdict(thread, waiting.request.toolKind, waiting.command)
      // What the tool call is known as is read, and the request taken, in one step with the agent's rows being
      // written: a tool call that turns into a plan review is seen here, or comes after the request was taken.
      // A plan review is never answered by a mode, and neither is a request whose tool call nobody has announced.
      val (open, choiceId) = synchronized(transcriptOrder) {
        val open = openPermissions[key] ?: return@synchronized null
        val items = store.transcript(threadId)
        val tool = (items.firstOrNull { it.key == key } as? TranscriptItem.Permission)?.let { shown -> items.firstOrNull { it.key == shown.toolCallKey } as? TranscriptItem.ToolCall }
        if (tool == null || isPlanReview(tool.kind) || isPlanReview(open.request.toolKind)) return@synchronized null
        // The rules said their word when the request came: a request a rule asks stays asked whatever the mode.
        // Read for the request as it was when the files were read: one that changed since is left for the next look.
        if (open !== waiting) return@synchronized null
        val decision = j3.permissions.rules.decideWithRules(mode, open.request, thread.projectPath, fresh, notesPaths(), thread.workDir)
        val choice = when (decision) {
          is j3.permissions.rules.RuleDecision.Answer -> decision.choiceId
          // A never rule written while the request waited refuses it now, as it would have at the request.
          is j3.permissions.rules.RuleDecision.Refuse -> decision.choiceId
          j3.permissions.rules.RuleDecision.Ask -> return@synchronized null
        }
        if (openPermissions.remove(key) == null) null else Triple(open, choice, decision as? j3.permissions.rules.RuleDecision.Refuse)
      }?.let { (open, choice, refusal) ->
        if (refusal != null) {
          val delivered = try { connection.deliverPermission(open.requestId, choice) } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
          withContext(NonCancellable) {
            val nth = 1 + store.transcript(threadId).count { it is TranscriptItem.Permission && it.rule?.kind == j3.permissions.rules.RuleKind.NEVER && it.rule.pattern == refusal.rule }
            (store.transcript(threadId).firstOrNull { it.key == key } as? TranscriptItem.Permission)?.let { shown ->
              store.append(threadId, shown.copy(chosenId = choice.takeIf { delivered }, resolved = true, automatic = delivered, mode = mode.takeIf { delivered },
                                                rule = j3.permissions.rules.RuleMark(j3.permissions.rules.RuleKind.NEVER, refusal.rule, nth)))
            }
            store.append(threadId, TranscriptItem.Notice("$key-refused", j3.permissions.rules.refusedNotice(refusal.rule), isError = true, opens = rulesFileOf(thread.projectPath)))
            j3.permissions.rules.ruleCounters.fired(thread.projectPath, refusal.rule)
          }
          null
        }
        else if (choice == null) null else open to choice
      } ?: continue
      var delivered = false
      try {
        delivered = try { connection.deliverPermission(open.requestId, choiceId) } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
      }
      finally {
        // Also when this was cut off: the request was taken, so nothing else will close its card.
        withContext(NonCancellable) { markResolved(key, choiceId.takeIf { delivered }, automatic = delivered, mode = mode.takeIf { delivered }) }
      }
    }
    if (store.get(threadId)?.state == ThreadState.WAITING) workingIfNothingIsOpen()
  }

  /** What a thread that goes to [mode] remembers as its mode before planning: set on the way in, kept while planning, gone after. */
  private fun beforePlan(thread: j3.threads.J3Thread, mode: PermissionMode): PermissionMode? = when {
    mode != PermissionMode.PLAN -> null
    thread.permissionMode == PermissionMode.PLAN -> thread.modeBeforePlan
    else -> thread.permissionMode
  }

  /**
   * The agent says it changed its own mode. That is only compared with the thread's mode, which the user set: by
   * picking it, or by the answer they gave to a plan. The same mode: nothing to do. The agent going into planning,
   * where it changes nothing, is followed, except in the turn in which the user accepted a plan. Anything else, a mode j3 has no name for included, is a change nobody
   * picked: the thread keeps its mode and the agent is put back in it, so it never acts more freely than the thread shows.
   */
  private suspend fun modeChanged(connection: AgentConnection, modeId: String, reducer: TranscriptReducer, turn: Long) {
    agentIsIn(connection, modeId)
    val putBack = modeLock.withLock {
      val current = store.get(threadId)?.permissionMode ?: return
      val ids = modeIdsNow()
      val mode = ids.entries.firstOrNull { it.value == modeId }?.key
      when {
        // j3 did not put this agent in a mode, so there is none to put it back in. The menu follows the agent.
        agent.learnsModes && current !in ids -> {
          store.append(threadId, reducer.notice("The agent says it is now in ${ownMode(modeId)}.", isError = false))
          false
        }
        mode == null -> {
          outOfMode(connection)
          store.append(threadId, reducer.notice(
            "The agent says it is now in ${ownMode(modeId)}. This thread stays in ${current.label}, and the agent was told to go back to it.",
            isError = false,
          ))
          true
        }
        mode == current -> false
        // Not in the turn in which the user accepted a plan: there they chose what comes after planning.
        mode == PermissionMode.PLAN && planAcceptedIn != turn -> {
          modeRevision++
          store.update(threadId) { it.copy(permissionMode = mode, modeBeforePlan = beforePlan(it, mode)) }
          false
        }
        else -> {
          outOfMode(connection)
          store.append(threadId, reducer.notice(
            "The agent says it is now in its ${mode.label} mode, which you did not pick. This thread stays in ${current.label}, and the agent was told to go back to it.",
            isError = false,
          ))
          true
        }
      }
    }
    if (putBack) applyMode(connection, atStart = false)
  }

  /** The number of the last announcement of a mode that a review does not have. Guarded by [gate]. */
  private var looseModes = 0L

  /**
   * [connection] said that it is in another mode than the thread's. The agent of a review takes no message from here
   * until it is back ([modeDue]).
   */
  private fun outOfMode(connection: AgentConnection) {
    if (store.get(threadId)?.isReview != true) return
    synchronized(gate) {
      if (this.connection !== connection) return
      looseModes++
      modeDue = connection
    }
  }

  /**
   * Whether a message may go to the agent of [connection]: in a review only while the agent itself says that it is in the mode of the
   * thread. Asked right before each message goes, whatever way it came.
   */
  private suspend fun readsOnly(connection: AgentConnection): Boolean {
    val thread = store.get(threadId)?.takeIf { it.isReview } ?: return true
    if (agent.askingUnproven) return false
    return connection.confirmsMode(modeIdsNow()[thread.permissionMode] ?: return false)
  }

  /** As [readsOnly], by what the agent said last, without waiting: it can have left the mode since it was asked. */
  private fun readsNow(connection: AgentConnection): Boolean {
    val thread = store.get(threadId)?.takeIf { it.isReview } ?: return true
    return !agent.askingUnproven && modeIdsNow()[thread.permissionMode]?.let(connection::isInMode) == true
  }

  /** How long a message waits for an agent that is told to go back to its mode, in milliseconds. */
  @Volatile internal var modeWaitMs = RETIRE_WAIT_MS

  /** Waits while [connection] is told to go back to its mode. False when it did not: it is let go, and takes nothing. */
  private suspend fun backInMode(connection: AgentConnection): Boolean {
    withTimeoutOrNull(modeWaitMs) { while (modeDue === connection && this@ThreadSession.connection === connection && !stopRequested) delay(5) }
    return modeDue !== connection
  }

  /**
   * The agent says, with no turn running, that it is in the mode [modeId]. The thread's mode: nothing to do. Any
   * other mode is one nobody picked: the agent is put back in the thread's mode. One notice is written for a mode,
   * not one for each time the agent says it again.
   */
  private suspend fun modeAnnouncedBetweenTurns(connection: AgentConnection, modeId: String) {
    modeLock.withLock {
      // Of an agent that the session let go: it changes nothing of the one it has now. A change of agent writes under
      // this lock, so all of this is before it, or none.
      if (this.connection !== connection) return
      agentIsIn(connection, modeId)
      val current = store.get(threadId)?.permissionMode ?: return
      val ids = modeIdsNow()
      if (ids[current] == modeId) {
        lastMismatch = null
        return
      }
      outOfMode(connection)
      val said = lastMismatch == modeId
      lastMismatch = modeId
      val mode = ids.entries.firstOrNull { it.value == modeId }?.key
      val notice = when {
        said -> null
        agent.learnsModes && current !in ids -> "The agent says it is now in ${ownMode(modeId)}."
        mode == null -> "The agent says it is now in ${ownMode(modeId)}. This thread stays in ${current.label}, and the agent was told to go back to it."
        else -> "The agent says it is now in its ${mode.label} mode, which you did not pick. This thread stays in ${current.label}, and the agent was told to go back to it."
      }
      if (notice != null) {
        store.append(threadId, TranscriptItem.Notice("mode-${System.nanoTime()}", notice, isError = false))
        store.flush(threadId)
      }
    }
    if (this.connection === connection) applyMode(connection, atStart = false)
  }

  /**
   * The agent of [from] says which models and efforts it has and which it runs (part 46, #81). The picker shows the
   * newest list, and the thread's model and effort are the ones that run. In the order of the user's picks: a report
   * from before a pick changes nothing. The list is kept for threads of this agent that have not started. Off the
   * UI thread: it writes a small file.
   */
  private suspend fun modelsListed(from: AgentConnection, listed: j3.agents.ModelsListed) {
    var own = emptySet<String>()
    val (agentId, command, lists) = pickOrder.withLock {
      if (listed.outdated()) return
      // In one step with a drop of the connection: the lists of one that was dropped are not shown, and its agent is the one kept with them.
      val taken = synchronized(gate) {
        if (connection !== from) return
        val changed = (listed.models != null && listed.models != _models.value) || (listed.efforts != null && listed.efforts != _efforts.value)
        // A new row for the model that runs, alone or with its id as its name: the agent added it for this session
        // (`/model` with an id). A model of the agent that is taken for one joins the list at the next new session.
        val added = listed.models.orEmpty().filter { row -> _models.value.none { it.id == row.id } }
        val running = added.firstOrNull { it.id == listed.currentModelId }
        if (running != null && _models.value.isNotEmpty() && (added.size == 1 || running.label == running.id)) ownModels += running.id
        listed.models?.let { _models.value = it }
        listed.efforts?.let { _efforts.value = it }
        // As they are for this agent: another one can have the session before the list is kept.
        own = ownModels.toSet()
        Triple(agent.id, agent.custom?.command, (_models.value to _efforts.value).takeIf { changed })
      }
      if (store.get(threadId) == null) return
      store.update(threadId) {
        val model = listed.currentModelId ?: it.modelId
        // A list of no levels is of a model that has none. A list that was not named says nothing.
        val effort = if (listed.efforts == null) it.effortId else listed.currentEffortId
        val unlisted = unlisted(model, _models.value)
        if (connection !== from || (it.modelId == model && it.effortId == effort && it.modelUnlisted == unlisted)) it
        else it.copy(modelId = model, effortId = effort, modelUnlisted = unlisted)
      }
      taken
    }
    if (lists != null) keepListed(agentId, command, lists.first, lists.second, listed.currentModelId, currentEffort = null, chosenByAgent = !resumed && (agentsModel == null || agentsModel == listed.currentModelId), own = own)
  }

  /**
   * The models of this connection that are the thread's alone: the agent lists them because this session runs them,
   * or the user typed them. They are not offered for new threads.
   */
  private val ownModels: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

  /** The model that the agent took by itself in a new session; null for a session that was resumed. */
  @Volatile private var agentsModel: String? = null

  /** Whether [id] is a model that the agent does not list for a new session ([j3.threads.J3Thread.modelUnlisted]). */
  private fun unlisted(id: String?, models: List<ModelChoice>): Boolean =
    id != null && (id in ownModels || (models.isNotEmpty() && models.none { it.id == id }))

  /**
   * Keeps the lists of the agent [agentId] for its threads that have not started, without [ownModels]. The efforts
   * and the [current] model are kept only when the agent took that model by itself ([chosenByAgent]). [currentEffort]
   * is known at a start alone: a later word of the agent can be the user's own pick.
   */
  private suspend fun keepListed(agentId: String, command: List<String>?, models: List<ModelChoice>, efforts: List<ModelChoice>, current: String?, currentEffort: String?, chosenByAgent: Boolean, own: Set<String> = ownModels.toSet()) {
    val known = knownModels ?: return
    withContext(Dispatchers.IO) {
      try {
        val before = known.of(agentId, command)
        known.put(agentId, command, models.filter { it.id !in own }, if (chosenByAgent || before == null) efforts else before.efforts, current.takeIf { chosenByAgent }, currentEffort.takeIf { chosenByAgent })
      }
      catch (e: Exception) {
        rethrowControlFlowException(e)
      }
    }
  }

  /** For the dev commands: starts the thread's agent as its first turn would, and sends nothing. The connection, or null when it did not start. */
  internal suspend fun startForDev(): AgentConnection? {
    val pass = j3.agents.AGENT_GATE.enter(j3.agents.gateId(agent.id), j3.agents.GateUse.TURN) ?: return null
    try {
      return connect(TranscriptReducer(nextTurn(store.transcript(threadId))), approvedFor = null, closesBefore = closes.get())
    }
    finally {
      pass.leave(null)
    }
  }

  /** Remembers the model on the thread and, if the agent is already running, switches it now. */
  suspend fun selectModel(modelId: String, forAgent: String? = null) {
    // A pick made for the agent the thread had before ([forAgent]) is not the pick of the agent it has now.
    // One at a time with the start of the agent, which tells it what was picked before: the last pick is the last told.
    pickOrder.withLock {
      if (forAgent != null && store.get(threadId)?.agentId != forAgent) return
      // Stored only after the agent took it: the thread shows the model that runs.
      val live = connection
      val starts = newSession?.takeIf { it.connection === live }
      if (live != null && !takes(MODEL, modelId, _models.value, starts?.model ?: store.get(threadId)?.modelId) { live.selectModel(modelId) }) return
      // Before the start: what the agent listed last time. No list known says nothing of the model.
      val listed = if (live != null) _models.value
                   else withContext(Dispatchers.IO) { try { knownModels?.of(agent.id, agent.custom?.command)?.models } catch (_: Exception) { null } }.orEmpty()
      if (live == null) {
        modelPickedAtStart = true
        _refusedModel.value = null
      }
      else if (unlisted(modelId, listed)) ownModels += modelId
      // Its session is stored in a moment, with what it runs now.
      starts?.let { it.model = modelId; it.modelUnlisted = unlisted(modelId, listed) }
      endOffers()
      store.update(threadId) { if (forAgent != null && it.agentId != forAgent) it else it.copy(modelId = modelId, modelUnlisted = unlisted(modelId, listed)) }
    }
  }

  /**
   * Runs [tell], which gives the agent a model or an effort ([what]), and says whether the agent took it. A refusal
   * is a notice, not a failure: it names the choice, what the agent runs instead ([runs], by id), and the agent's reason.
   */
  private suspend fun takes(what: String, wanted: String, choices: List<ModelChoice>, runs: String?, tell: suspend () -> Unit): Boolean {
    try {
      tell()
      if (what == MODEL) _refusedModel.value = null
      return true
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      if (stopRequested) return false
      fun named(id: String) = choices.firstOrNull { it.id == id }?.label ?: id
      // One of the agent's own list needs no newer version.
      if (what == MODEL) _refusedModel.value = RefusedModel(j3.agents.gateId(agent.id), wanted, runs?.let(::named)).takeIf { choices.none { it.id == wanted } }
      val text = "${agent.name} did not take the $what ${named(wanted)}." + (runs?.let { " It runs ${named(it)}." } ?: "") + refusalReason(e)
      store.append(threadId, TranscriptItem.Notice("$what-refused-${System.nanoTime()}", text, isError = false))
      return false
    }
  }

  private val _refusedModel = MutableStateFlow<RefusedModel?>(null)

  /** The model that the user typed last and the agent did not take; null once it took one, or another one was picked. */
  val refusedModel: StateFlow<RefusedModel?> = _refusedModel

  /** ` It said: …` with the words of the agent's refusal [e] on one line; nothing when it gave none. */
  private fun refusalReason(e: Throwable): String {
    val said = e.message?.let(handoffMask(talk.secretsOf(threadId) + talkTools?.secrets?.invoke().orEmpty()))
      ?.replace(Regex("[\\p{Cntrl}\\s]+"), " ")?.trim()?.takeIf { it.isNotEmpty() } ?: return ""
    return " It said: " + if (said.length > REFUSAL_MAX) said.take(REFUSAL_MAX) + "…" else said
  }

  /**
   * The user picked a model, or an effort, while there was no connection to tell. The start tells the pick also when
   * the agent runs it already: a report that waits can be older than the pick. Guarded by [pickOrder].
   */
  private var modelPickedAtStart = false
  private var effortPickedAtStart = false

  /** Held while the agent is told a model or an effort, by a pick or by its start. */
  private val pickOrder = Mutex()

  /** Remembers the reasoning effort on the thread and, if the agent is already running, switches it now. */
  suspend fun selectEffort(effortId: String, forAgent: String? = null) {
    pickOrder.withLock {
      if (forAgent != null && store.get(threadId)?.agentId != forAgent) return
      val live = connection
      val starts = newSession?.takeIf { it.connection === live }
      if (live != null && !takes("effort", effortId, _efforts.value, starts?.effort ?: store.get(threadId)?.effortId) { live.selectEffort(effortId) }) return
      if (live == null) effortPickedAtStart = true
      starts?.effort = effortId
      store.update(threadId) { if (forAgent != null && it.agentId != forAgent) it else it.copy(effortId = effortId) }
    }
  }

  /** The pieces of other threads that go with a message of [text]: none with a command of the agent, which must stand at the start. */
  private fun quotesOf(text: String, quotes: List<ThreadQuote>): List<ThreadQuote> {
    if (quotes.isEmpty() || !takesSelection(text)) return emptyList()
    // Asked as the message is sent, whichever way it is sent: a block of another project than the thread is of now
    // never goes, and the box says that it was taken out. Counts only: no word of the block is said anywhere.
    val project = store.get(threadId)?.projectPath ?: return emptyList()
    val (own, other) = quotesOfProject(quotes, project)
    if (other.isNotEmpty()) quoteBoxes.dropped(threadId, other.map { it.id }, QUOTE_OTHER_PROJECT)
    return own
  }

  /** A message that was only quoted blocks, none of which goes ([quotesOf]): there is nothing to send. */
  private fun onlyOtherProjects(message: Message): Boolean =
    message.quotes.isNotEmpty() && message.text.isBlank() && message.attachments.isEmpty() && quotesOf(message.text, message.quotes).isEmpty()

  /**
   * Writes the lines that link this thread and each thread a piece of [quotes] came from, once the message [key] of
   * turn [turn] is the agent's: here where it came from, there where it went. Each with the id of the other thread,
   * for `Open`. A thread that is gone gets no line. Words of j3's only: no piece of either conversation.
   */
  private fun linkQuotes(quotes: List<ThreadQuote>, key: String, turn: Int) {
    if (quotes.isEmpty()) return
    val title = store.get(threadId)?.title.orEmpty()
    for (quote in quotes) try {
      store.append(threadId, TranscriptItem.Notice("$key-from-${quote.id}", quoteHead(quote.title, quote.turn, quote.plain), isError = false, link = quote.fromThread.takeIf { !quote.plain }))
      if (quote.fromThread != threadId && store.get(quote.fromThread) != null) {
        store.append(quote.fromThread, TranscriptItem.Notice("sent-${quote.id}", sentLine(title, quote.turn, turn), isError = false, link = threadId))
      }
    }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) {}
  }

  /** The files outside its folder that the thread's agent may write as it writes the folder: its notes. Names a path; reads nothing. */
  /**
   * What the rules of the thread's project and j3's allow rules for it say of a request of [kind] for [command]. Both
   * files are read now: a rule changed since the last request counts. Reads files: never on the UI thread.
   */
  private fun rulesVerdict(thread: j3.threads.J3Thread, kind: String, command: String?): j3.permissions.rules.RuleVerdict {
    val rules = projectRulesOf(thread.projectPath)
    // A review thread is read-only: j3's allow rules answer nothing in it.
    val allow = if (kind.equals("execute", ignoreCase = true) && !thread.isReview) allowRulesOf(thread.projectPath) else emptyList()
    val verdict = j3.permissions.rules.ruleVerdict(kind, command, rules, allow, j3.userHome())
    // A command that names j3.json is the user's in every project, with rules or none (ruling 4).
    return if (kind.equals("execute", ignoreCase = true) && verdict !is j3.permissions.rules.RuleVerdict.Never && j3.permissions.rules.namesRulesFile(command))
      j3.permissions.rules.RuleVerdict.Ask("") else verdict
  }

  /** The project's rules file, for `Open j3.json`. */
  private fun rulesFileOf(projectPath: String): String? = try { Path.of(projectPath, "j3.json").toString() } catch (_: Exception) { null }

  /** The notes tool checks the text for secrets before asking. This answer belongs to j3 alone, never to ACP. */
  internal suspend fun approveNotesEdit(prompt: Long, section: String, text: String, append: Boolean = false): Boolean {
    if (!keepsNotes || section !in j3.threads.NOTES_HEADINGS || browserTurn != prompt) return false
    val thread = store.get(threadId) ?: return false
    if (thread.isReview || thread.permissionMode !in setOf(PermissionMode.SUPERVISED, PermissionMode.AUTO)) return false
    val request = NotesApproval(prompt, thread.permissionMode)
    val words = java.util.ResourceBundle.getBundle("messages.J3Chat")
    val action = when {
      append -> "notes.append"
      text.isBlank() -> "notes.clear"
      else -> "notes.ask"
    }
    val title = java.text.MessageFormat.format(words.getString(action), section) + if (text.isBlank()) "" else "\n$text"
    val choices = listOf(
      PermissionChoice("allow", words.getString("notes.allow"), true),
      PermissionChoice("deny", words.getString("notes.deny"), false),
    )
    try {
      answerGate.withLock {
        if (pendingNotes != null || !request.current()) return false
        endOffers()
        pendingNotes = request
        store.append(threadId, TranscriptItem.Permission(request.key, "", title, choices, kind = "edit", paths = notesPaths()))
        store.flush(threadId)
        store.update(threadId) { it.copy(state = ThreadState.WAITING, waitingOn = request.key) }
        if (!request.current()) finishNotes(null)
      }
      return request.answer.await() == "allow" && request.current()
    }
    finally {
      if (pendingNotes === request) withContext(NonCancellable) {
        answerGate.withLock { if (pendingNotes === request) finishNotes(null) }
      }
    }
  }

  private fun NotesApproval.current(): Boolean = browserTurn == prompt && store.get(threadId)?.permissionMode == mode

  /** Under answerGate. A timeout, Stop or the end of the prompt dismisses the card. */
  private fun finishNotes(choice: String?) {
    val request = pendingNotes ?: return
    pendingNotes = null
    val given = choice.takeIf { request.current() }
    try {
      markResolved(request.key, given, automatic = false)
      workingIfNothingIsOpen()
    }
    finally {
      request.answer.complete(given)
    }
  }

  private fun notesPaths(): List<String> = if (!keepsNotes) emptyList() else try { listOf(store.notesFile(threadId).toString()) } catch (_: Exception) { emptyList() }

  /** [notesPaths], for a test. */
  internal fun notesPathsForTest(): List<String> = notesPaths()

  /**
   * What is said to the agent with the message [text]: where the notes of the thread are. Null for nothing. The notes
   * are made here when the agent was never told of them, and never touched afterwards. [anew] says the agent's session
   * began anew for a thread that has a history. Writes a file: called where the turn starts, off the UI thread.
   */
  private fun notesNote(text: String, anew: Boolean): NotesNote? {
    if (!keepsNotes) return null
    val thread = store.get(threadId) ?: return null
    val file = try { store.notesFile(threadId) } catch (_: Exception) { return null }
    if (Files.isSymbolicLink(file.parent)) return null
    if (!thread.notesTold && thread.continues == null) try { store.makeNotes(threadId) } catch (_: Exception) {}
    // A continuation creates its notes only after the agent accepts the attachments.
    val pending = thread.continues != null && Files.notExists(file, LinkOption.NOFOLLOW_LINKS)
    if (!pending && !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null
    val due = thread.notesDue ?: NOTES_DUE_RESUME.takeIf { anew && thread.notesTold }
    // Kept with the thread: a command of the agent's own takes nothing in front of it, and the next message does.
    if (due != null && thread.notesDue == null) store.update(threadId) { it.copy(notesDue = due) }
    val note = j3.threads.notesFor(text, file.toString(), thread.notesTold, due != null) ?: return null
    return NotesNote(note, if (!thread.notesTold) null else if (due == NOTES_DUE_SUMMARY) j3.threads.NOTES_AFTER_SUMMARY else j3.threads.NOTES_AFTER_RESUME)
  }

  /**
   * The user's press of Stop. While a subagent runs, the Stop ends it with the turn: then [confirm] is asked first, with
   * the words of [stopQuestion]. A press while the question is open does nothing more. A yes stops the turn that the
   * question was about, and no later one.
   */
  suspend fun stopAsUser(confirm: suspend (question: String) -> Boolean) {
    if (stopAsking.get()) return
    val turn = synchronized(gate) { turnNumber.takeIf { workerActive && running.get() && !stopRequested } }
    val question = if (turn == null) null else stopQuestion(runningSubagents(store.transcript(threadId), subagentTurn, followedTasks))
    if (question == null) return stop()
    if (!stopAsking.compareAndSet(false, true)) return
    try {
      if (confirm(question)) stop(turn, byUser = true)
    }
    finally {
      stopAsking.set(false)
    }
  }

  /** Whether the question of [stopAsUser] is open. */
  private val stopAsking = AtomicBoolean(false)

  suspend fun stop() = stop(null, byUser = true)

  /** A read-only snapshot for the starter. The stop checks again while holding the gate. */
  internal val canStopRunningTurn: Boolean get() = synchronized(gate) { stoppableUnderGate() }

  private fun stoppableUnderGate(): Boolean = workerActive && running.get() && !stopRequested

  /**
   * Stops the turn that runs now, without a question: the stop of the thread that started this one
   * ([j3.talk.TalkService.stop]). False, and nothing stopped, when no turn runs now or a Stop of it is under way. The
   * check and the mark of the Stop are one step under the gate, so the turn's outcome is STOPPED. A card of j3's
   * tools in this thread is withdrawn, as for the user's Stop. The agent is cancelled on the session's scope: this
   * does not wait for it.
   */
  fun stopRunningTurn(): Boolean {
    val turn = synchronized(gate) {
      if (!stoppableUnderGate()) return false
      stopSawRunning?.invoke()
      stops++
      starterStop = stops
      stopRequested = true
      preempt = false
      publishHold()
      turnNumber
    }
    val started = store.get(threadId)?.turnStartedAt
    talk.stopped(threadId, started)
    folderWait?.complete(Unit)
    scope.launch { cancelTurn(turn) }
    return true
  }

  /** Stops the turn that runs. With [only] it stops nothing when that turn is over. [byUser]: the user pressed Stop, and what other threads write waits for them. */
  private suspend fun stop(only: Long?, byUser: Boolean = false) {
    if (only != null && synchronized(gate) { turnNumber != only || !running.get() }) return
    // The user's own Stop, and not one of j3 for a change of agent or a deletion. Noted before the mark: nothing comes between the mark and the cancel.
    var noted = false
    var counted = false
    fun counts() { if (counted) stopping.decrementAndGet(); counted = false }
    val turn = try {
      if (byUser && synchronized(gate) { workerActive && !retired }) noteAnyway { now ->
        noted = !now.userStopped
        stopping.incrementAndGet()
        counted = true
        now.copy(userStopped = true)
      }
      // A card of j3's messaging tools that waits for the user is withdrawn first: the agent's call ends, and so can the turn.
      val started = store.get(threadId)?.turnStartedAt
      talk.stopped(threadId, started)
      synchronized(gate) {
        if (only != null && (turnNumber != only || !running.get())) return@synchronized null
        stops++
        counts()
        if (!workerActive) return
        // Also when no turn is running at this instant: between two queued turns this is what keeps the next from starting.
        stopRequested = true
        // An explicit Stop is the last word: a send-now that has not started yet waits like any other queued message.
        preempt = false
        publishHold()
        turnNumber
      }
    }
    finally {
      counts()
    }
    if (turn == null) {
      // The turn ended in between: nothing was stopped, and nothing is held for it.
      if (noted) noteAnyway { it.copy(userStopped = false) }
      // The worker that ended meanwhile left what waits for the user: that is said and kept no more, and it goes.
      val token = synchronized(gate) {
        publishHold()
        if (noted && !retired && !workerActive && !heldAll && leftBy == null && nextToGo() >= 0) claim() else null
      }
      token?.let { launchWorker(it) }
      return
    }
    // A turn that waits for its folder has no agent to cancel: its wait is ended.
    folderWait?.complete(Unit)
    cancelTurn(turn)
  }

  /** Stops what the agent is doing in turn [turn]. A no-op if that turn is already over. */
  private suspend fun cancelTurn(turn: Long) {
    transition.withLock {
      if (synchronized(gate) { turnNumber } != turn) return
      // Under the gate answers are given under: an answer is wholly before this, or refused.
      answerGate.withLock {
        finishNotes(null)
        pendingSetup?.let { (key, answer) -> if (answer.complete(null)) markResolved(key, null, automatic = false) }
      }
      if (running.get()) {
        // The turn waits for its agent's update, or has not come that far: the agent has nothing of it, and its work goes on.
        if (synchronized(gate) { noAgentYet }) return
        // An agent that is still starting has nothing to cancel: its start is ended.
        val connection = connection ?: return endStart()
        // Questions are closed before the agent is cancelled, not when its turn is over: an answer given while the
        // agent winds down would be recorded and never read.
        answerGate.withLock {
          val unanswered = closeOpenQuestions()
          workingIfNothingIsOpen()
          cancelQuestions(connection, unanswered)
        }
        // An agent that never answers the cancel must not hold the lock the next turn needs: after a while it is
        // given up on and its connection closed, which ends the turn it was in.
        // An own turn that has its end at the agent is read to that end. It gets no cancel.
        if (ownRead?.endedBy != null) return
        val answered = withTimeoutOrNull(cancelTimeoutMs) { connection.cancel() }
        if (answered == null) dropIfCurrent(connection)
        // An own turn has its own quiet period at the connection. Only prompts need this limit.
        else if (ownRead == null) watchCancelledTurn(turn, connection)
      }
    }
  }

  /** Delivery of a cancel does not mean the agent ended the prompt. Let Stop return while we wait for its end. */
  private fun watchCancelledTurn(turn: Long, agent: AgentConnection) {
    scope.launch(Dispatchers.IO) {
      delay(cancelTimeoutMs)
      // Keep a later turn from starting between the check and the close, even if it uses the same agent.
      transition.withLock {
        val stuck = synchronized(gate) {
          val waiting = turnNumber == turn && running.get() && stopRequested && agentEndedTurn != turn &&
                        connection === agent && ownRead == null
          if (waiting && agent.exited?.isCompleted != true) forcedStopTurn = turn
          waiting
        }
        if (stuck) dropIfCurrent(agent)
      }
    }
  }

  /**
   * Ends the session's conversation with the agent. An open question is shown as dismissed at once. Closing the
   * connection cancels it at the agent, as it dismisses an open permission request. A turn that waits for its folder
   * ends and starts no agent: the session is out of the registry by now, and its agent would be seen by no clean-up.
   */
  fun close() {
    // What waits is on disk before the close: nothing is written from there on. A write that is under way is waited for: it is
    // two small files, and takes the locks of the files, of the store and the gate only, which nobody holds who closes.
    synchronized(waitingWrites) {
      // Each change is tried once here, also when the disk refuses it.
      var tried = -1L
      do {
        if (synchronized(gate) { diskDue.also { tried = diskChanges } }) syncHeldOnDisk()
        // Counted before the wait is ended: the turn that wakes up finds the number changed. Under the gate an agent is
        // published under: a start sees the close, or its agent is published and taken below.
        val begun = synchronized(gate) {
          if (diskDue && diskChanges != tried) return@synchronized false
          // From here on the files belong to the next session: a write that was refused is not tried again after the close.
          diskWritten = diskChanges
          closing = true
          closes.incrementAndGet()
          browserPrompt = null
          endOffers()
          true
        }
      } while (!begun)
    }
    try {
      folderWait?.complete(Unit)
      try { writeTakenOut() }
      catch (e: java.io.IOException) { LOG.warn("j3: a message that was taken out of the queue could not be noted (${e.javaClass.simpleName})") }
      // Under the gate answers are given under: an answer is wholly before the close, and reaches the agent, or
      // after it, and is refused. Never recorded as given and then not delivered.
      // An answer stuck on its way is not waited for beyond a moment: whoever closes may be the UI.
      val held = answerGate.tryLock() || runBlocking { withTimeoutOrNull(CLOSE_WAIT_MS) { answerGate.lock() } != null }
      try {
        if (held) finishNotes(null) else pendingNotes?.answer?.complete(null)
        closeOpenQuestions()
        workingIfNothingIsOpen()
        dropConnection()
        codexTails.clear()
      }
      finally {
        if (held) answerGate.unlock()
      }
    }
    finally {
      synchronized(gate) { closing = false }
    }
  }

  /** The selections that go with a message of [text]: none with a command of the agent, which must stand at the start. */
  /**
   * And none that were taken in another [folder] than the thread works in now: a thread that has not started can be
   * moved to another project until the session has its message, and what was selected in the first is not its.
   */
  private fun selectionsOf(text: String, selections: List<SelectionPayload>, folder: String?): List<SelectionPayload> {
    if (selections.isEmpty() || !takesSelection(text)) return emptyList()
    if (folder == null) return selections
    val thread = store.get(threadId) ?: return emptyList()
    val here = folder.trimEnd('/')
    return if (here == thread.projectPath.trimEnd('/') || here == thread.worktreePath?.trimEnd('/')) selections else emptyList()
  }

  private fun refs(selections: List<SelectionPayload>) = selections.map {
    j3.threads.SelectionRef(it.path, it.startLine, it.endLine, revision = it.revision, unsaved = it.unsaved)
  }

  /** The thread whose conversation goes with a message: its [id] and [title], what it [shown] said and its [branch]; or that it is [gone]. */
  private class Continued(
    val id: String,
    val title: String,
    /** What was typed first in it: its title is cut from that. */
    val firstPrompt: String? = null,
    val shown: List<TranscriptItem> = emptyList(),
    val branch: String? = null,
    val context: Continuation? = null,
  ) {
    val gone: Boolean get() = context == null
  }

  /** Reads the thread this one continues; null when it continues none. Reads a transcript: off the UI thread. */
  private suspend fun readContinued(): Continued? {
    val thread = store.get(threadId) ?: return null
    val id = thread.continues ?: return null
    return withContext(Dispatchers.IO) {
      val source = store.get(id)
      // A thread of another project by now, and this thread itself, are not ones to continue.
      val same = source != null && id != threadId && source.projectPath.trimEnd('/') == thread.projectPath.trimEnd('/')
      val gone = Continued(id, thread.continuesTitle ?: source?.title ?: "The other thread")
      if (!same || source == null || j3.ui.threadOfLink(j3.ui.threadLink(id)) != id) return@withContext gone
      val shown = try {
        store.peekTranscriptOrNull(id)?.let(::visibleItems) ?: return@withContext gone
      }
      catch (e: Exception) {
        rethrowControlFlowException(e)
        return@withContext gone
      }
      val context = continuation(store, id, shown, keepsNotes)
      if (store.get(id)?.projectPath != source.projectPath) gone
      else Continued(id, source.title, source.firstPrompt, shown, source.branch, context)
    }
  }

  /** What came of making the worktree of a thread: the [worktree], or why there is none ([problem]); neither for a folder that is no repository. */
  private class WorktreeMade(val worktree: j3.worktrees.Worktree? = null, val problem: String? = null)

  /**
   * Makes the worktree of a thread that asked for one and has none, named after [text]. Null when none is due.
   * Nothing is written to the thread or its transcript here.
   */
  private suspend fun makeWorktree(text: String): WorktreeMade? {
    val thread = store.get(threadId) ?: return null
    if (!thread.wantsWorktree || thread.worktreePath != null) return null
    return try {
      withContext(Dispatchers.IO) {
        when (worktrees.repositoryRead(thread.projectPath)) {
          j3.worktrees.RepositoryRead.REPOSITORY -> WorktreeMade(worktrees.create(thread.projectPath, text, thread.baseBranch))
          j3.worktrees.RepositoryRead.NONE -> WorktreeMade()
          // Nobody knows whether the folder is a repository: the agent is not let into the folder itself.
          j3.worktrees.RepositoryRead.UNREAD -> WorktreeMade(problem = "The worktree could not be created: git could not be read in ${j3.shownFullPath(thread.projectPath)}. Nothing was sent to the agent.")
        }
      }
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (e: Exception) {
      val why = (e.message ?: e.javaClass.simpleName).trimEnd('.')
      WorktreeMade(problem = "The worktree could not be created: $why. Nothing was sent to the agent.")
    }
  }

  /**
   * Before a thread's first turn: gives it its worktree if it asked for one, and notes the commit it starts from.
   * A worktree is made here and not when the thread is created because only now is there a message to name it after.
   *
   * Returns false when the turn must not go on. A thread that asked for a worktree and could not get one does not fall
   * back to the project folder: the user asked for the work to be kept apart from their checkout, and an agent let
   * loose there instead is the opposite. The one exception is a folder that is not a repository at all, where there is
   * nothing to keep apart from.
   */
  private suspend fun prepareWorkspace(turn: Int, first: Boolean, reducer: TranscriptReducer, made: WorktreeMade?): Boolean {
    val thread = store.get(threadId) ?: return false
    // A worktree that was deleted outside j3: no agent is started where there is no folder. The tab offers to make it
    // again. Only a worktree is looked for here: it is the folder j3 made and knows must be there.
    val gone = thread.worktreePath?.takeIf { path -> withContext(Dispatchers.IO) { !java.nio.file.Files.isDirectory(java.nio.file.Path.of(path)) } }
    if (gone != null) {
      store.append(threadId, reducer.notice("This thread's folder is gone: ${j3.shownFullPath(gone)}. Nothing was sent to the agent.", isError = true))
      return false
    }
    if (made == null) {
      // A thread without a project has no repository to measure changes against, whatever is in its folder.
      if (first && thread.baseCommit == null && !Scratch.isScratch(thread.projectPath)) {
        val head = withContext(Dispatchers.IO) { runCatching { worktrees.headCommit(thread.projectPath) }.getOrNull() }
        if (head != null) store.update(threadId) { it.copy(baseCommit = head) }
      }
      return true
    }
    if (made.problem != null) {
      store.append(threadId, reducer.notice(made.problem, isError = true))
      return false
    }
    val worktree = made.worktree
    if (worktree == null) {
      store.update(threadId) { it.copy(wantsWorktree = false) }
      store.append(threadId, reducer.notice("${j3.shownFullPath(thread.projectPath)} is not a git repository, so this thread works in the folder itself.", isError = true))
      return true
    }
    // The branch that the worktree left is recorded once, here: Changes compares the thread's branch with it.
    store.update(threadId) {
      it.copy(worktreePath = worktree.path, branch = worktree.branch, baseCommit = worktree.baseCommit, baseBranch = worktree.baseBranch ?: it.baseBranch,
              baseRecorded = it.baseBranch == null && worktree.baseBranch != null)
    }
    store.append(threadId, reducer.notice("Working in a new worktree on branch ${worktree.branch}.", isError = false))

    // The files the project lists for its worktrees, which git does not carry: copied before anything runs in the
    // new folder. Only their names are said; nothing of them is read into the thread, logged or run.
    val copy = withContext(Dispatchers.IO) {
      try {
        copyPaths(thread.projectPath).takeIf { it.isNotEmpty() }?.let { j3.worktrees.copyToWorktree(java.nio.file.Path.of(thread.projectPath), java.nio.file.Path.of(worktree.path), it) }
      }
      catch (e: CancellationException) { throw e }
      catch (_: Exception) { j3.worktrees.CopyResult(refused = listOf(j3.actions.ProjectActions.FILE_NAME to j3.worktrees.NOT_COPIED)) }
    }
    // The worktree is made and what is copied is in it.
    filesChanged(worktree.path)
    if (copy != null) {
      j3.worktrees.copiedNotice(copy)?.let { store.append(threadId, reducer.notice(it, isError = false).copy(tip = j3.worktrees.shownNames(copy.copied))) }
      j3.worktrees.refusedNotice(copy)?.let { store.append(threadId, reducer.notice(it, isError = true)) }
    }

    if (stopRequested) return true
    // One reading of the file, before the user is asked: the commands that are shown, with what they need, are what runs.
    // The file is not read again after the answer. A file that cannot be read runs nothing.
    val (read, owner) = withContext(Dispatchers.IO) {
      (try { setup(thread.projectPath) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }) to
        runCatching { Path.of(thread.projectPath).toRealPath().form() }.getOrDefault(thread.projectPath)
    }
    if (read == null) {
      store.append(threadId, reducer.notice("The setup commands of this repository could not be read, so none was run.", isError = true))
      return true
    }
    val commands = read.commands
    val needs = read.needs
    if (commands.isEmpty() || !mayRunSetup(thread.projectPath, commands, turn, reducer)) return true
    // Each script is run even if an earlier one failed, so the user sees the state of all of them at once.
    for (command in commands) {
      if (stopRequested) return true
      val need = needs[command]
      if (need?.problem != null) {
        store.append(threadId, reducer.notice(need.problem, isError = true))
        continue
      }
      // `Stop <command>` in this thread, or the thread going: the holders stop the command through here. j3 stops it for nobody else.
      val stopThis = java.util.concurrent.atomic.AtomicBoolean()
      // Under a name of its own: the same script that the user runs from the thread is another command.
      val held = need?.let { j3.actions.setupCommandName(it.name) }
      if (need != null) {
        // The command waits its turn here: the thread shows the line of who waits, and the turn does not start.
        val turnCame = CompletableDeferred<Boolean>()
        val asked = holders.ask(owner, threadId, held!!, need.needs, start = { turnCame.complete(true) }, stop = { stopThis.set(true) }, cancelled = { turnCame.complete(false) }, single = true,
                                  title = store.get(threadId)?.title)
        if (asked == j3.actions.Asked.Same) {
          // A command the user gave this very name runs or waits in this thread: its run is not this command's, and nothing is waited for on its account.
          store.append(threadId, reducer.notice("Setup: $command — skipped: a command called “$held” runs or waits in this thread already.", isError = true))
          continue
        }
        while (!turnCame.isCompleted) {
          if (stopRequested) holders.cancel(owner, threadId, held)
          kotlinx.coroutines.withTimeoutOrNull(100) { turnCame.await() }
        }
        if (!turnCame.await()) {
          if (stopRequested) return true
          store.append(threadId, reducer.notice(j3.actions.setupSkipped(command, (asked as? j3.actions.Asked.Waiting)?.on ?: need.needs.first()), isError = false))
          continue
        }
      }
      // What the command holds is free when its process is gone, and the process says so itself: not the result of
      // the run, which a cancellation or a failure of the run can take away while the process lives.
      val process = java.util.concurrent.atomic.AtomicReference<Process?>()
      val result = try {
        // In the folder that j3 made, by what it was noted as then, not in whatever has its name now: the guard of the process looks itself.
        withContext(Dispatchers.IO) {
          setupRunner.run(command, worktree.real ?: worktree.path, worktree.real?.let { worktree.identity }, started = {
            process.set(it)
            j3.ui.web.PreviewRoots.started(threadId, it)
          }) { stopRequested || stopThis.get() }
        }
      }
      catch (e: CancellationException) {
        throw e
      }
      catch (_: Exception) {
        j3.worktrees.SetupResult(false, 0, "")
      }
      finally {
        filesChanged(worktree.path)
        // A process that was told to stop and still runs can write until it is gone.
        process.get()?.takeIf { it.isAlive }?.onExit()?.whenComplete { _, _ -> filesChanged(worktree.path) }
        if (held != null) {
          val ran = process.get()
          // No process, or one that has ended: free. One that still runs keeps what it holds: nobody is given it
          // before the process has ended, and who waits is told that it still stops.
          if (ran == null || !ran.isAlive) holders.ended(owner, threadId, held)
          else {
            holders.releasing(owner, threadId, held, overdue = true)
            ran.onExit().whenComplete { _, _ -> holders.ended(owner, threadId, held) }
          }
        }
      }
      if (stopRequested) return true
      val notice = if (!result.ran) reducer.notice(j3.worktrees.setupNotRun(command, result), isError = true)
                   else if (result.ok) reducer.notice("Setup: $command — done.", isError = false)
                   else reducer.notice("Setup: $command — failed.\n${result.tail}".trimEnd(), isError = true)
      store.append(threadId, notice)
    }
    return true
  }

  /**
   * Setup scripts come from the repository's `j3.json`, so they are commands someone else wrote. They run only in
   * Full access, or after the user has seen exactly these commands for this repository and said yes; that yes is
   * remembered until the commands change.
   */
  private suspend fun mayRunSetup(repository: String, commands: List<String>, turn: Int, reducer: TranscriptReducer): Boolean {
    val mode = store.get(threadId)?.permissionMode ?: return false
    if (mode == PermissionMode.FULL_ACCESS || setupApprovals.isApproved(repository, commands)) return true
    val key = "setup-t$turn"
    val title = "Run this repository's setup scripts in the new worktree?\n" + commands.joinToString("\n") { "`$it`" }
    val answer = CompletableDeferred<String?>()
    endOffers()
    pendingSetup = key to answer
    store.append(threadId, TranscriptItem.Permission(key, "", title, listOf(PermissionChoice("run", "Run", true), PermissionChoice("skip", "Skip", false))))
    store.flush(threadId)
    store.update(threadId) { it.copy(state = ThreadState.WAITING, question = true, waitingOn = key) }
    // A Stop that came before the question existed found nothing to dismiss. The question is registered first and
    // the flag read second, and Stop sets the flag first and looks for the question second: one of the two sees the other.
    if (stopRequested && answer.complete(null)) markResolved(key, null, automatic = false)
    val choice = try {
      answer.await()
    }
    finally {
      pendingSetup = null
      if (store.get(threadId) != null) store.update(threadId) { it.copy(question = false) }
    }
    if (running.get()) {
      setState(ThreadState.WORKING)
      if (!waitingForUser() && !closing && !stopRequested && !retired && synchronized(gate) { switching == null }) {
        heldLook.trySend(Unit)
      }
    }
    if (choice == "run") {
      setupApprovals.approve(repository, commands)?.let { store.append(threadId, reducer.notice(it, isError = true)) }
      return true
    }
    if (!stopRequested) store.append(threadId, reducer.notice("Setup scripts were skipped.", isError = false))
    return false
  }

  /** Why [connect] started no agent, when the message is to go back to the user; read and cleared by the turn that asked. */
  @Volatile private var startWaits: Unstarted? = null

  /**
   * The existing connection, or a newly started one. On failure writes an error notice and returns null. It is for a
   * message that was approved for [approvedFor], when that is given: another agent is not started for it.
   * With [starts] false no agent is started at all: null, and nothing is said, when the existing one cannot take it.
   * [closesBefore] is the number of closes when the turn began: a close since then starts no agent.
   * [carries]: the message can carry the conversation, so another version of the agent may start for it ([makesRoom]).
   */
  private suspend fun connect(reducer: TranscriptReducer, approvedFor: j3.threads.AgentIdentity?, closesBefore: Int, starts: Boolean = true, carries: Boolean = false): AgentConnection? {
    suspend fun retire() {
      connection?.let { awaitCodexExit(it) }
      dropConnection()
    }
    val thread = store.get(threadId) ?: return null
    if (currentAgent != null) {
      // The agent as the settings have it now. One that was changed is another program: the old one is let go.
      // One that was removed answers nothing, also in a session that was open.
      val now = currentAgent.invoke(thread.agentId)
      if (now !== agent) retire()
      if (now == null) {
        if (thread.opening) startWaits = unstarted(SwitchProblem.Kind.START, j3.agents.missingAgentNotice(thread.agentId))
        else reducer.apply(AgentEvent.Failed(j3.agents.missingAgentNotice(thread.agentId)))?.let { store.append(threadId, it) }
        return null
      }
      // Looked at once more: the settings can change between the look at the message and this start.
      changedTarget(thread, now)?.let {
        talk.programChanged(threadId)
        startWaits = Unstarted(switchWord("start.changed", it), SwitchProblem(SwitchProblem.Kind.CHANGED, thread.agentId))
        return null
      }
      changedSince(approvedFor, now)?.let {
        startWaits = it
        return null
      }
      // In a thread that never changed its agent, another program goes on unasked. What the user allowed the one before is over.
      if (identityOf(now) != identityOf(agent)) talk.programChanged(threadId)
      agent = now
    }
    // An agent stays in the folder it was started in. When the thread works in another folder by now, for one
    // because a clean-up took its worktree, that agent is let go: it must not work in a folder that can go away.
    if (connection != null && connectionFolder != thread.workDir) retire()
    // An agent belongs to the segment that it was started for: it takes no message of a later one, also when it is of the same agent.
    if (connection != null && connectionSegment != thread.segment) retire()
    // One that is told to go back to the mode of its review is waited for.
    connection?.let { backInMode(it) }
    // Replace an agent that exited between turns. Never retry a prompt that may have reached it.
    connection?.let {
      // Nor one that left the mode of its review.
      if (it.exited?.isCompleted != true && modeDue !== it) {
        // Refuse Supervised sends on an already-running learning agent that moved itself into accept-edits, auto or full.
        if (starts && agent.learnsModes && supervisedInAutomaticMode(thread.permissionMode, _reportedModes.value)) {
          val hasAsking = _reportedModes.value?.let { r -> PermissionMode.SUPERVISED in r.ids } == true
          if (hasAsking) {
            val settled = withTimeoutOrNull(modeWaitMs) {
              while (supervisedInAutomaticMode(store.get(threadId)?.permissionMode ?: return@withTimeoutOrNull false, _reportedModes.value) &&
                this@ThreadSession.connection === it && !stopRequested && agentModeOrder.isLocked) delay(5)
              if (supervisedInAutomaticMode(store.get(threadId)?.permissionMode ?: return@withTimeoutOrNull false, _reportedModes.value) &&
                this@ThreadSession.connection === it && !stopRequested) {
                applyMode(it, atStart = false, quietRefusal = true)
              }
              true
            }
            if (settled != true || supervisedInAutomaticMode(store.get(threadId)?.permissionMode ?: thread.permissionMode, _reportedModes.value)) {
              val words = supervisedBlockedWords(_reportedModes.value)
              store.append(threadId, TranscriptItem.Notice("mode-${System.nanoTime()}", words, isError = true))
              startWaits = unstarted(SwitchProblem.Kind.MODE, words)
              return null
            }
          }
          else {
            val words = supervisedBlockedWords(_reportedModes.value)
            store.append(threadId, TranscriptItem.Notice("mode-${System.nanoTime()}", words, isError = true))
            startWaits = unstarted(SwitchProblem.Kind.MODE, words)
            return null
          }
        }
        if (!starts || !carries || !makesRoom(it, closesBefore)) return it
        try { dropConnection() } finally { synchronized(gate) { replaced = null } }
      }
      else retire()
    }
    if (!starts) return null
    // Never beside the agent before: both would work in the same folder, and a session must not be opened twice.
    awaitClosings(closesBefore)?.let { still ->
      startWaits = unstarted(SwitchProblem.Kind.OLD_AGENT, still)
      return null
    }
    if (stopRequested) return stoppedBeforeStart(reducer)
    if (closes.get() != closesBefore) return closedBeforeStart(reducer)
    // The folder is noted before the agent is started in it, and until the session names it or the agent that did
    // not start is noted as ending: a clean-up never finds the folder without an agent in between.
    var before = thread
    try {
      while (true) {
        // Put in place before Stop and a close are asked about: either is seen below from here on, or ends the wait.
        val stopped = CompletableDeferred<Unit>()
        folderWait = stopped
        if (stopRequested) return stoppedBeforeStart(reducer)
        if (closes.get() != closesBefore) return closedBeforeStart(reducer, waitedForFolder = true)
        // Null: the wait was ended, by a Stop, by a close, or by a Stop that was meant for an earlier turn. Asked again above.
        val noted = folders.starting(before.workDir, stopped) ?: continue
        try {
          // Stopped or closed while a clean-up had the folder: the agent is not started.
          if (stopRequested) return stoppedBeforeStart(reducer)
          if (closes.get() != closesBefore) return closedBeforeStart(reducer, waitedForFolder = true)
          // A clean-up that had the folder can have taken it from the thread: the thread is read again.
          val now = store.get(threadId) ?: return null
          if (now.workDir == before.workDir) return startAdmitted(now, reducer, closesBefore)
          before = now
        }
        finally {
          folders.started(noted)
        }
      }
    }
    finally {
      folderWait = null
    }
  }

  /**
   * Whether the agent [kept] is closed now, because another version of its program is installed ([restartsForVersion]). Until
   * the last step it stays the agent of the thread, and all that it says counts. The last look at its work and its close
   * are one step under [transcriptOrder]: what it began, or said, before that keeps it, and it takes the message.
   */
  private suspend fun makesRoom(kept: AgentConnection, closesBefore: Int): Boolean {
    val (running, canResume) = synchronized(gate) { startedWith.takeIf { connection === kept } } ?: return false
    if (running == null || !canResume) return false
    val installed = try { j3.agents.AgentPrograms.installed(agent.id).second } catch (e: Exception) { rethrowControlFlowException(e); null }
    val takes = j3.agents.accepted(installed, j3.agents.minimumOf(agent.id))
    if (!anotherVersion(running, installed) || !takes) return false
    restartStep?.invoke(RestartStep.MARKED)
    // What the agent told of its background work is read first. When that takes long, the agent stays.
    withTimeoutOrNull(UPDATES_READ_MS) { kept.awaitCodexUpdates() } ?: return false
    return synchronized(transcriptOrder) {
      val facts = RestartFacts(running, installed, takes, canResume, _liveWork.value.live.size, isUnsettled(kept), fromUser = true, command = false)
      if (!restartsForVersion(facts)) return false
      // A Stop, a close, a deletion or a change of agent since: nothing is started for this message.
      val still = synchronized(gate) { (connection === kept && !stopRequested && closes.get() == closesBefore && !retired && switching == null).also { if (it) replaced = kept } }
      if (!still) return false
      kept.closeIfIdle().also { if (!it) synchronized(gate) { replaced = null } }
    }
  }

  /** Whether the agent of now is kept because work of it is still expected, or a turn of its own: also when nothing lives. Not for the UI thread. */
  fun waitsForWork(): Boolean = synchronized(transcriptOrder) { synchronized(gate) { connection }?.let(::isUnsettled) == true }

  /** Whether a start or an end of work of [agent] is still to come, or a turn of its own. To be called under [transcriptOrder]. */
  private fun isUnsettled(agent: AgentConnection): Boolean =
    synchronized(gate) { ownDue || ownAside.isNotEmpty() } || ownOpen != null || followedTasks.isNotEmpty() || _liveWork.value.pendingDone != null ||
    agentStepsEarly.isNotEmpty() || agentReportsEarly.values.any { it == ownerOf(agent) }

  /** The turn was stopped before its agent was started: says so, and gives no connection. */
  private fun stoppedBeforeStart(reducer: TranscriptReducer): AgentConnection? {
    store.append(threadId, reducer.notice("Stopped.", isError = false))
    return null
  }

  /**
   * The session was closed before its agent started: says that nothing was sent, and gives no connection. A turn that
   * [waitedForFolder] waited for a folder that a clean-up had, and is told so.
   */
  private fun closedBeforeStart(reducer: TranscriptReducer, waitedForFolder: Boolean = false): AgentConnection? {
    val text = if (waitedForFolder) "The folder was being cleaned up, so nothing was sent to the agent. Send the message again."
    else "The session was closed before the agent started. Nothing was sent."
    if (store.get(threadId) != null) store.append(threadId, reducer.notice(text, isError = true))
    return null
  }

  /**
   * The agent of [thread] failed to start as [e]: the message goes back with the reason, and no connection is given. One
   * that asks for a sign-in says so in the chat, with the way to sign in, unless the user changed to it. So does an
   * agent that j3 does not know.
   */
  private suspend fun didNotStart(e: Throwable, thread: j3.threads.J3Thread, reducer: TranscriptReducer, version: String? = null): AgentConnection? {
    // The kind of the failure only: its words can be an agent's.
    LOG.warn("j3: the agent ${agent.id} did not start (${e.javaClass.simpleName})")
    val inChat = when {
      thread.opening -> null
      j3.agents.needsSignIn(e) -> AgentEvent.Failed(j3.agents.SIGN_IN_NEEDED, signIn = true)
      e is j3.agents.AgentNotSetUp -> AgentEvent.Failed(e.message.orEmpty())
      else -> null
    }
    if (inChat != null) reducer.apply(inChat)?.let { store.append(threadId, it) }
    else startWaits = unstarted(e, version).let { if (e is j3.agents.ProgramProblem) Unstarted(it.words, it.problem?.let { said -> withUpdate(said, e) }) else it }
    return null
  }

  /** [said] of a program that is too old, with what the user can do: whether its updates are turned off, else whether it can update itself. */
  private suspend fun withUpdate(said: SwitchProblem, why: j3.agents.ProgramProblem): SwitchProblem {
    if (why.kind != j3.agents.ProgramProblem.Kind.TOO_OLD) return said
    val finder = j3.agents.AgentPrograms.finder
    return withContext(Dispatchers.IO) {
      if (finder.updatesOff(why.agentId) != null) said.copy(updatesOff = true)
      else said.copy(version = why.version, updates = why.program?.takeIf { program -> finder.cli(why.agentId, null)?.let { it.updates && it.program == program && it.version == why.version } == true })
    }
  }

  /**
   * The program of the agent [agentId] can be another one now. A thread whose line says that it is missing or too old says
   * what is true now, or nothing. It sends nothing: the message is where it is.
   */
  suspend fun programChanged(agentId: String) {
    val said = _switchProblem.value?.takeIf { it.kind.ofProgram && j3.agents.gateId(it.agentId) == agentId } ?: return
    val now = try {
      j3.agents.AgentPrograms.ready(agentId)
      null
    }
    catch (e: j3.agents.ProgramProblem) {
      unstarted(e, null).problem?.let { withUpdate(it, e) }?.copy(agentId = said.agentId, inQueue = said.inQueue, messageId = said.messageId)
    }
    // Not over what was said meanwhile.
    _switchProblem.compareAndSet(said, now)
  }

  /** The published agent that is not in the thread's mode yet: it takes no message, a steered one either. */
  @Volatile private var modeDue: AgentConnection? = null

  /** The segment of the thread that the connection was started for. */
  @Volatile private var connectionSegment = 0

  /** For the dev commands: whether the last agent that could be used took its session up, gets the conversation, or began a new one. */
  @Volatile internal var lastStartForDev: String? = null
    private set

  private val _ranVersion = MutableStateFlow<RanVersion?>(null)

  /** What the last agent of the session that could be used was started with. It stays when that agent is gone, until the next one is there. */
  val ranVersion: StateFlow<RanVersion?> = _ranVersion

  /** The version of the program that the connection was started with, and whether its agent can take up a session. Guarded by [gate]. */
  private var startedWith: Pair<String?, Boolean> = null to false

  /**
   * The session of an agent that starts ([connection]), from the moment the agent opened it until the thread has it: with
   * the model and the effort that it runs. Nothing of it is stored before it can be used, so a start that fails, or that
   * j3 does not live to see, leaves the thread its earlier session. Its picks are guarded by [pickOrder].
   */
  private class NewSession(val connection: AgentConnection, val info: j3.agents.SessionInfo, var model: String?, var modelUnlisted: Boolean, var effort: String?)

  @Volatile private var newSession: NewSession? = null

  /** The agent session of now: the one that starts, else the thread's. */
  private fun sessionIdNow(): String? = newSession?.info?.sessionId ?: store.get(threadId)?.sessionId

  /** Set when an earlier session was not taken up, until the chat said that the conversation went with a message instead. */
  @Volatile private var sessionLost = false

  /** j3's messaging tools of the connection, while it has them: released with it. */
  @Volatile private var talkTools: j3.agents.AgentTools? = null

  /**
   * Starts the agent of the thread [asked]. [closesBefore] is the number of closes when the start was asked for. The session has
   * the agent in [starting] from the moment it is made, and in [connection] once it is published. A Stop or a close
   * during the start ends it: the agent is closed once, it is never used, and the thread says why. Every other way
   * out lets go of an agent that the caller does not get ([takeOut]).
   */
  private suspend fun startAdmitted(asked: j3.threads.J3Thread, reducer: TranscriptReducer, closesBefore: Int): AgentConnection? {
    // A pick made before this is in the thread that is read now.
    val thread = pickOrder.withLock {
      modelPickedAtStart = false
      effortPickedAtStart = false
      store.get(threadId)?.takeIf { it.agentId == asked.agentId }?.let { now -> asked.copy(modelId = now.modelId, modelUnlisted = now.modelUnlisted, effortId = now.effortId) } ?: asked
    }
    val fresh = try {
      agent.connect(scope)
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      // An agent that cannot even be set up is reported like one that fails to start.
      return didNotStart(e, thread, reducer)
    }
    // The session's before anything suspends: a Stop, a close and a cancellation find it from here on.
    synchronized(gate) {
      starting = Starting(fresh, thread.workDir)
      noAgentYet = false
    }
    // The messaging tools, when the thread's project lets threads message each other: the socket opens first.
    var tools: j3.agents.AgentTools? = null
    // Set when the caller gets the agent: from then on it is the session's connection, and not let go here.
    var handedOver = false

    fun ended() = stopRequested || closes.get() != closesBefore

    /** The start was ended by a Stop or a close: the thread says which. */
    fun endedNotice(): AgentConnection? = if (stopRequested) stoppedBeforeStart(reducer) else closedBeforeStart(reducer)

    try {
      // Ask for the thread's earlier session back, so the agent still knows what was said before a restart.
      // Kept the moment the socket is open: a cancellation that ends this wait still finds them, and closes them.
      withContext(Dispatchers.IO) { talk.toolsFor(thread).also { tools = it; talkTools = it } }
      val said: (String) -> Unit = { status -> store.append(threadId, reducer.notice(status, isError = false)) }
      // The list that the picker shows now. Another thread of the agent can start meanwhile and bring a newer one.
      val shownBefore = withContext(Dispatchers.IO) { try { knownModels?.of(agent.id, agent.custom?.command)?.models } catch (_: Exception) { null } }.orEmpty()
      // A Stop or a close while the tools were made closed the agent already: it is not started.
      if (ended()) return endedNotice()
      // Without tools, the start as it always was: a connection that wraps another may know only that one.
      val codex = j3.threads.codexForms(agent.id, threadId)
      if (codex) fresh.enableCodexBackground()
      // Not in a review, nor in a thread that an agent started: nobody writes there, and each proposal can cost a request.
      val suggests = suggesting?.isOn == true && usersThread(thread)
      if (suggests) fresh.askForSuggestions { suggesting.isOn }
      fresh.steeringEnded {
        synchronized(gate) {
          if (connection === fresh) {
            _canSteer.value = false
            publishHold()
          }
        }
      }
      // After a stay in the terminal the conversation goes on there or not at all: a new one would not know what was said.
      if (visitToOpen(thread) != null) fresh.resumeOnly()
      val info = if (tools == null) fresh.start(Path.of(thread.workDir), thread.sessionId, said) else fresh.start(Path.of(thread.workDir), thread.sessionId, said, tools)
      if (fresh is j3.agents.acp.ProcessAgentConnection) {
        fresh.started?.process?.let { j3.ui.web.PreviewRoots.started(threadId, it, agent = true) }
      }
      if (ended()) return endedNotice()
      if (visitToOpen(thread) != null && !info.resumed) throw j3.agents.SessionNotResumed("The agent began another conversation.")
      resumed = info.resumed
      _models.value = info.models
      // What was offered before this start: a pick was made from it.
      val keptBefore = withContext(Dispatchers.IO) { try { knownModels?.of(agent.id, agent.custom?.command) } catch (_: Exception) { null } }
      ownModels.clear()
      agentsModel = info.currentModelId.takeUnless { info.resumed }
      // A resumed session lists the model that it runs, also when a new session would not.
      info.currentModelId?.takeIf { id ->
        keptBefore?.models?.none { it.id == id } != false && ((thread.modelUnlisted && id == thread.modelId) || (info.resumed && !keptBefore?.models.isNullOrEmpty()))
      }?.let { ownModels += it }
      // Kept for the picker of a thread of this agent that has not started. Ids and names only.
      keepListed(agent.id, agent.custom?.command, info.models, info.efforts, info.currentModelId, info.currentEffortId, chosenByAgent = !info.resumed)
      _promptCapabilities.value = info.prompt
      _canSteer.value = info.canSteer
      // An agent the user added is known by the modes this session offers. They are kept with the session.
      _reportedModes.value = if (!agent.learnsModes) null else ReportedModes(
        j3.agents.customModeIds(info.modeIds), info.modeNames, info.currentModeId?.takeIf { info.modeIds.isNotEmpty() },
      )
      // Which of j3's modes it has is known ahead of its next session then ([switchFit]).
      _reportedModes.value?.let { said ->
        withContext(Dispatchers.IO) { try { knownModels?.keepModes(agent.id, agent.custom?.command, said.ids.keys) } catch (e: Exception) { rethrowControlFlowException(e) } }
      }
      // Before anything is kept of this session: the thread asks for a mode that the session does not have.
      store.get(threadId)?.let(::missingMode)?.let {
        startWaits = it
        return null
      }
      val wanted = thread.modelId
      // A thread that ran on a model stays on it, also when the agent does not list it: the agent decides. A model of
      // the thread alone, and one that was on offer until this start, go to the agent too. Any other is one that
      // the picker named as gone, with what runs instead.
      fun offered(id: String, own: Boolean) =
        own || thread.sessionId != null || keptBefore == null || (info.models + keptBefore.models).any { it.id == id } ||
        // A full ID that the picker showed by the name of its row.
        listOf(info.models, keptBefore.models, shownBefore).any { j3.agents.listedModel(agent.id, id, it) != id }
      // A model the agent refuses is not a failed start: the agent runs the model it started with, and the thread says so.
      val model =
        if (wanted == null || (wanted != info.currentModelId && !offered(wanted, thread.modelUnlisted))) info.currentModelId
        else if (wanted == info.currentModelId || takes(MODEL, wanted, info.models, info.currentModelId) { fresh.selectModel(wanted) }) wanted
        else info.currentModelId
      _efforts.value = info.efforts
      val wantedEffort = thread.effortId?.takeIf { id -> info.efforts.any { it.id == id } }
      val effort =
        if (wantedEffort == null) info.currentEffortId
        else if (wantedEffort == info.currentEffortId || takes("effort", wantedEffort, info.efforts, info.currentEffortId) { fresh.selectEffort(wantedEffort) }) wantedEffort
        else info.currentEffortId
      val made = NewSession(fresh, info, model, unlisted(model, info.models), effort)
      newSession = made
      // Published before the mode is applied, so a mode picked from now on reaches this connection too.
      // What was picked before the connection was there to tell is told now, in one step with publishing it: a pick
      // made from here on waits, and is told after. A pick the agent does not list gives way to the agent's own.
      pickOrder.withLock {
      // In one step with a Stop and a close: they find the agent published, or they came first and it is not.
      val published = synchronized(gate) {
        (starting?.connection === fresh && !ended()).also {
          if (it) {
            publishing?.invoke()
            starting = null
            connectionFolder = thread.workDir
            connectionSegment = thread.segment
            startedWith = info.programVersion to info.canResume
            modeDue = fresh
            connection = fresh
            titleStateFor(fresh)
          }
        }
      }
      if (!published) return endedNotice()
      // A model or an effort picked while the agent started is kept: it is newer than what the start read.
      store.get(threadId)?.let { now ->
        val pickedModel = now.modelId?.takeIf { it != thread.modelId || modelPickedAtStart }
        if (pickedModel != null && offered(pickedModel, now.modelUnlisted) && takes(MODEL, pickedModel, info.models, model) { fresh.selectModel(pickedModel) }) {
          made.model = pickedModel
          made.modelUnlisted = now.modelUnlisted
        }
        val pickedEffort = now.effortId?.takeIf { it != thread.effortId || effortPickedAtStart }
        if (pickedEffort != null && info.efforts.any { it.id == pickedEffort } && takes("effort", pickedEffort, info.efforts, effort) { fresh.selectEffort(pickedEffort) }) made.effort = pickedEffort
      }
      }
      if (!applyMode(fresh, atStart = true)) {
        // Nothing has been sent yet, so this can still be refused cleanly: an agent left in the mode it started in
        // could act without asking while the thread shows a stricter one.
        dropConnection()
        return if (ended()) endedNotice() else null
      }
      restartStep?.invoke(RestartStep.STORING)
      if (!stored(made, thread, closesBefore)) return endedNotice()
      restartStep?.invoke(RestartStep.STORED)
      // Not before: an agent that refused its mode, or that nobody waits for, never takes a message.
      modeDue = null
      _ranVersion.value = RanVersion(agent.id, info.programVersion, info.canResume)
      lastStartForDev = if (made.info.resumed) "resumed" else if (store.get(threadId)?.handoffDue == true) "handed over" else "new"
      // A close since the publish took the agent and closed it: it is not used.
      if (connection !== fresh) return endedNotice()
      // Only send on connect when resuming an existing session; a new session gets its name after the first non-failure event of the turn.
      if (thread.sessionId != null && made.info.resumed) {
        val state = titleStateFor(fresh)
        synchronized(state.lock) { state.sentThisTurn = true }
        store.get(threadId)?.let { j3.threads.effectiveNameToSend(it) }?.let(::sendTitleIfActive)
      }
      // From here on: what the agent says about its mode before j3 put it in the thread's mode is not news.
      // The user can have said no while it started.
      val asks = suggests && fresh.asksSuggestions
      // In one step with a look at whether it is still the session's agent: a close comes before it, and finds nothing of it here, or
      // after it, and takes it back.
      val taken = synchronized(gate) {
        (connection === fresh).also {
          if (it && asks) {
            askedForSuggestions = fresh
            suggesting!!.asks(threadId, agent.id)
            proposals = scope.launch { fresh.suggestionUpdates.collect { said -> agentProposed(fresh, said) } }
          }
        }
      }
      if (!taken) return endedNotice()
      restartStep?.invoke(RestartStep.LISTENING)
      announcements = scope.launch { fresh.modeAnnouncements.collect { modeAnnouncedBetweenTurns(fresh, it.modeId) } }
      listings = scope.launch { fresh.modelAnnouncements.collect { modelsListed(fresh, it) } }
      ownQuietMs?.let { (fresh as? j3.agents.acp.AcpAgentConnection)?.ownQuietMs = it }
      ownSignals = scope.launch { fresh.ownTurnSignals.collect { ownTurnOpened(fresh) } }
      // The events and the numbers of the connection before this one are over.
      synchronized(transcriptOrder) {
        agentStepsOver.clear()
        agentStepOf.values.retainAll(agentSteps.keys)
        // The calls of the connection before are over: their asks and receipts are let go.
        stepStarts = j3.threads.BackgroundStarts()
      }
      if (codex) watchCodex(fresh)
      else agentStepsJob = scope.launch { fresh.backgroundSteps.collect { lateStep(fresh, it) } }
      // A close since the step above found none of these: nobody else ends them, and their agent says nothing more.
      if (connection !== fresh) {
        for (job in listOf(announcements, listings, ownSignals, agentStepsJob)) job?.cancel()
        return endedNotice()
      }
      handedOver = true
      return fresh
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      // A start that a Stop or a close ended fails as a closed agent does: the thread says why it ended instead.
      if (ended()) return endedNotice()
      if (e is j3.agents.SessionNotResumed) visitToOpen(thread)?.let { store.visitCannotReturn(threadId, it.id, elsewhere = e is j3.agents.SessionInUse) }
      return didNotStart(e, thread, reducer, fresh.programVersion)
    }
    finally {
      newSession = null
      if (!handedOver) {
        // Only when the session still has it: an agent that a Stop or a close took is closed already.
        val owned = takeOut(fresh)
        try {
          if (owned) {
            fresh.close()
            backgroundGone()
          }
        }
        finally {
          releaseTools(tools)
        }
      }
    }
  }

  /**
   * Gives the thread the session [made], which can be used now, in one write: a crash finds the earlier one or this one
   * whole. A disk that refuses it leaves the earlier one, also in memory. When the agent did not take up the session of
   * [before], the conversation is due with it. False when a Stop or a close ([closesBefore]) came first, or the agent is
   * not the session's any more: then the thread keeps what it had.
   */
  private suspend fun stored(made: NewSession, before: j3.threads.J3Thread, closesBefore: Int): Boolean = pickOrder.withLock {
    val lost = before.sessionId != null && !made.info.resumed
    var takes = false
    store.updateFlushed(threadId) {
      // One step with the write, which can wait for the store.
      takes = connection === made.connection && !stopRequested && closes.get() == closesBefore
      if (!takes) return@updateFlushed it
      // What a session cost and how full its context was belongs to that session. Account limits do not. In the write
      // that has the new session: a crash between two would count the old one twice when it is resumed after all.
      val nextOpeningAs = if (it.openingAs == null && (agent.custom != null || it.isReview)) identityOf(agent) else it.openingAs
      val nextNameToSend = if (lost && it.nameToSend == null) {
        j3.threads.nameFor(it, talk.secretsOf(threadId))?.let { m -> j3.threads.NameToSend(m, store.nextTitleNumber(threadId, it), it.title) }
      }
      else it.nameToSend
      it.copy(sessionId = made.info.sessionId, usage = if (made.info.resumed) it.usage else it.usage?.afterSession(), modelId = made.model, modelUnlisted = made.modelUnlisted,
              effortId = made.effort, visit = it.visit?.takeIf { visit -> visit.state.holds }, handoffDue = it.handoffDue || lost, openingAs = nextOpeningAs, nameToSend = nextNameToSend)
    }
    if (!takes) return false
    if (lost) sessionLost = true
    newSession = null
    true
  }

  /** An immediate reconnect must give the old process the same chance to deliver its last updates. */
  private suspend fun awaitCodexExit(owner: AgentConnection) {
    if (owner.exited?.isCompleted != true) return
    val watch = synchronized(transcriptOrder) { codexJob.takeIf { codexOwner === owner } } ?: return
    withTimeoutOrNull(CODEX_DRAIN_MS + 2_000) { watch.join() }
  }

  /** Observe only this connection. The process can exit before the last updates have left its pipe. */
  private fun watchCodex(fresh: AgentConnection) {
    synchronized(transcriptOrder) {
      if (connection !== fresh) return
      codexOwner = fresh
      codexExited = false
      codexJob = scope.launch(Dispatchers.IO) {
        val updates = launch { fresh.codexUpdates.collect { codexUpdate(fresh, it) } }
        val exit = fresh.exited ?: return@launch
        exit.await()
        withTimeoutOrNull(1_000) { updates.join() }
        // The pipe may be empty while a known end still waits for the prompt reader to install its rows.
        // Bound the wait in case the reader never returns. Neither wait holds the transcript lock.
        withTimeoutOrNull(CODEX_DRAIN_MS) { fresh.awaitCodexUpdates() }
        val left = synchronized(transcriptOrder) {
          if (codexOwner !== fresh) return@launch
          codexExited = true
          followedTasks
        }
        updates.cancel()
        for (id in left) endCodex(fresh, id, BackgroundState.GONE)
      }
    }
  }

  /** Install all the rows before the connection releases any end that already arrived. */
  private fun installCodexStarts(owner: AgentConnection, reducer: TranscriptReducer, starts: List<j3.threads.CodexStart>, reason: String? = null) {
    val lost = mutableListOf<String>()
    var child = false
    synchronized(transcriptOrder) {
      if (codexOwner !== owner || connection !== owner) return
      val sessionId = store.get(threadId)?.sessionId
      val secrets = talkTools?.secrets?.invoke().orEmpty()
      for (start in starts) {
        if (start.task.kind == BackgroundKind.COMMAND && (stopRequested || reason != "end_turn")) continue
        val toolKey = reducer.keyOf(start.callId)
        // A command ran since its call, and not since the turn that left it behind.
        val began = if (start.task.kind == BackgroundKind.COMMAND) (store.transcript(threadId).firstOrNull { it.key == toolKey } as? TranscriptItem.ToolCall)?.startedAt else null
        val item = start.codexItem(toolKey, sessionId, began ?: System.currentTimeMillis(), secrets)
        if (item.taskId in followedTasks) continue
        startedHere += startedKey(item.key)
        followedTasks = followedTasks + item.taskId
        val ownerOfStart = ownerOf(owner)
        live(LiveSignal.Started(liveEntry(item, ownerOfStart, LiveProvider.CODEX)))
        try {
          store.append(threadId, item)
        }
        catch (e: Exception) {
          followedTasks = followedTasks - item.taskId
          startedHere -= startedKey(item.key)
          live(LiveSignal.RecordEnded(item.key, ownerOfStart, LiveState.GONE, null, System.currentTimeMillis(), EndedBy.SESSION))
          throw e
        }
        if (start.task.kind == BackgroundKind.SUBAGENT) child = true
        else {
          codexCommands[item.taskId] = CodexCommand(item.key, item.toolKey)
          // Keep live commands and a bounded history for extra fields sent after the end.
          if (codexCommands.size > ENDED_AGENTS_MAX * 2) {
            codexCommands.keys.firstOrNull { it !in followedTasks }?.let { codexCommands.remove(it) }
          }
        }
        if (codexExited) lost += item.taskId
      }
    }
    if (child) agentsChanged()
    for (id in lost) endCodex(owner, id, BackgroundState.GONE)
  }

  /** A late update belongs to its original connection and to a task that it still follows. */
  private fun codexUpdate(owner: AgentConnection, update: j3.agents.CodexUpdate) {
    val secrets = synchronized(transcriptOrder) {
      if (codexOwner !== owner || codexExited) return
      update.toolResult?.let { result ->
        val key = missingCodexTools.remove(result.tool) ?: return
        val call = store.transcript(threadId).firstOrNull { it.key == key } as? TranscriptItem.ToolCall ?: return
        if (call.endedAt != null && !call.interrupted) return
        if (result.status != ToolStatus.DONE && result.status != ToolStatus.FAILED) return
        store.append(threadId, call.copy(status = result.status, endedAt = System.currentTimeMillis(), interrupted = false))
        return
      }
      talkTools?.secrets?.invoke().orEmpty()
    }
    val command = update.commandId
    if (command != null) {
      val id = codexTaskId(BackgroundKind.COMMAND, command, update.generation)
      val tail = update.output?.let { maskedCommandTail(it, secrets) }
      synchronized(transcriptOrder) {
        if (codexOwner !== owner || codexExited) return
        val tracked = codexCommands[id] ?: return@synchronized
        if (id in followedTasks) {
          if (update.exitCode != null) tracked.exit = update.exitCode
        }
        else if (update.exitCode != null) {
          try {
            codexExitCode(tracked.key, update.exitCode, ownerOf(owner))
          }
          catch (e: java.io.IOException) {
            LOG.warn("j3: a command exit code was not written (${e.javaClass.simpleName})")
          }
        }
        codexTails.update(tracked.key, tail)
        if (id !in followedTasks && (update.exitCode != null || tail != null)) retellCommandEnd(tracked.key)
        if (tail is TailRead.Text && id !in followedTasks) {
          val call = store.transcript(threadId).firstOrNull { it.key == tracked.toolKey } as? TranscriptItem.ToolCall
          if (call != null) {
            val evidence = j3.talk.runEvidence(call, tail.text)
            if (evidence != null && evidence != call.runEvidence) {
              try {
                store.appendFlushed(threadId, call.copy(runEvidence = evidence))
              }
              catch (e: java.io.IOException) {
                LOG.warn("j3: could not save late test results (${e.javaClass.simpleName})")
              }
            }
          }
        }
      }
    }
    for (end in update.ends) {
      val id = codexTaskId(end.kind, end.taskId, update.generation)
      val exit = if (end.kind == BackgroundKind.COMMAND) synchronized(transcriptOrder) {
        if (codexOwner !== owner) return
        codexCommands[id]?.exit
      } else null
      val answer = if (end.kind == BackgroundKind.SUBAGENT) j3.threads.codexAnswer(end.answer, secrets) else null
      // Gone, from the connection itself: what it took for a command was none, or its id has a new call. Nothing to tell.
      endCodex(owner, id, end.state, exit, answer, told = end.state != BackgroundState.GONE)
    }
  }

  private fun endCodex(owner: AgentConnection, id: String, state: BackgroundState, exit: Int? = null, answer: String? = null, told: Boolean = true) {
    try {
      backgroundEnded(id, state, exit, System.currentTimeMillis(), owner = owner, answer = answer, by = EndedBy.CODEX, from = owner, told = told)
    }
    catch (e: java.io.IOException) {
      LOG.warn("j3: a background task end was not written (${e.javaClass.simpleName})")
    }
  }

  /** A later packet can fill a missing exit code. The end time, state and notice key stay as they were. */
  private fun codexExitCode(key: String, exit: Int, owner: Owner) {
    val items = store.transcript(threadId)
    val row = items.firstOrNull { it.key == key } as? TranscriptItem.Background ?: return
    val state = j3.threads.backgroundState(row.state)
    if (row.exit != null || state != BackgroundState.FINISHED && state != BackgroundState.FAILED) return
    // The live work decides (#79 Call 3, CodexExit): the exit only, of this owner's ended command. An entry that a
    // new reply let go is the transcript's alone.
    // Decided first, published after the writes: a write that fails leaves the live work as the transcript is.
    val signal = LiveSignal.CodexExit(key, owner, exit)
    val inModel = _liveWork.value.entries.any { it.key == key }
    if (inModel && apply(_liveWork.value, signal).entries.firstOrNull { it.key == key }?.exit != exit) return
    val (ended, notice) = j3.threads.backgroundEnd(row, state, exit, row.endedAt)
    val call = items.firstOrNull { it.key == row.toolKey } as? TranscriptItem.ToolCall
    if (call != null && call.exitCode == null) store.append(threadId, call.copy(exitCode = exit))
    try {
      store.append(threadId, ended)
      store.append(threadId, notice)
      store.flush(threadId)
    }
    finally {
      // The live work follows what the transcript holds now, also after a write that failed half way.
      if (inModel && (store.transcript(threadId).firstOrNull { it.key == key } as? TranscriptItem.Background)?.exit == exit) live(signal)
    }
  }

  /** An exit code or output that came after the end of the command [key]: its message says it, when the agent does not have it yet. */
  private fun retellCommandEnd(key: String) {
    val item = store.transcript(threadId).firstOrNull { it.key == key } as? TranscriptItem.Background ?: return
    val message = j3.talk.commandEndMessage(item, j3.threads.backgroundState(item.state), item.exit, item.endedAt, codexTails.available.value[key]?.text) ?: return
    try {
      store.note(threadId) { j3.threads.retellWaiting(it, message) }
    }
    catch (e: java.io.IOException) {
      LOG.warn("j3: the message of a command's end was not written anew (${e.javaClass.simpleName})")
    }
  }

  /** Save the status and structured test results. Raw output stays in session memory. */
  private fun endCodexCommand(item: TranscriptItem.Background, state: BackgroundState, exit: Int?, at: Long?) {
    val call = store.transcript(threadId).firstOrNull { it.key == item.toolKey } as? TranscriptItem.ToolCall ?: return
    if (call.status != ToolStatus.RUNNING && call.status != ToolStatus.PENDING) return
    val ended = call.copy(
      status = if (state == BackgroundState.FINISHED) ToolStatus.DONE else ToolStatus.FAILED,
      interrupted = state == BackgroundState.GONE || state == BackgroundState.STOPPED,
      exitCode = exit, endedAt = at,
    )
    val evidence = codexTails.available.value[item.key]?.let { j3.talk.runEvidence(ended, it.text) }
    store.append(threadId, ended.copy(runEvidence = evidence))
  }

  /**
   * Starts the follower for a background task that [agent] started, when no follower runs. The follower reads
   * Claude's record of the agent session ([recordOfSession]). With no record, the task ends with its session. The
   * follower also sees the end of the process of [agent]. All file work is on [Dispatchers.IO].
   */
  private fun followBackground(agent: AgentConnection) = startFollower(agent)

  /**
   * Starts the follower for the own turn that the session reads now ([ownOpen]), when no follower runs. Only for a
   * thread of Claude: no other agent has such a record.
   */
  private fun followOwnTurn(agent: AgentConnection) {
    if (ownOpen != null) startFollower(agent)
  }

  /**
   * Claude's record of the agent session of the thread. Null when it is not found. The project folder comes from
   * the output path of a background task of this agent session. With no such task, [recordProject] looks for it
   * when the agent is Claude, and the name is kept for the session. A search that found nothing is done again after ten reads. The file
   * itself is proven by [recordFile] at each call. Reads the file system: not for the UI thread.
   */
  private fun recordOfSession(): Path? {
    val sessionId = store.get(threadId)?.sessionId ?: return null
    val config = claudeConfig()
    val named = store.transcript(threadId).asReversed().firstNotNullOfOrNull { item ->
      (item as? TranscriptItem.Background)?.takeIf { it.sessionId == sessionId }?.let { taskPlace(it.outputPath, it.taskId, it.sessionId)?.project }
    }
    val project = named ?: recordFound?.takeIf { it.first == sessionId }?.second ?: run {
      // Only Claude has such a record. For each other agent no folder is searched.
      if (agent.id != j3.agents.AgentDefinitions.claude.id) return null
      val now = System.nanoTime()
      val last = recordSearched
      if (last != null && last.first == sessionId && now - last.second < recordPollMs * 10 * 1_000_000) return null
      recordSearched = sessionId to now
      recordProject(config, sessionId)?.also { recordFound = sessionId to it }
    } ?: return null
    return recordFile(config, TaskPlace(project, sessionId, ""))
  }

  /**
   * Starts the reader of Claude's record of the session of [agent], when none runs. It follows the background tasks
   * of [followedTasks] and the own turn of [ownOpen]. It ends when there is none of the two, in one step with the
   * clearing of [follower]: a task or an own turn that starts after that step finds no follower, and starts one.
   */
  private fun startFollower(agent: AgentConnection) {
    val round = synchronized(followLock) { followRound }
    followerStart = scope.launch(Dispatchers.IO) {
      // The size now: what the record holds from before is not read, but for the look back.
      val size = try { recordOfSession()?.let { java.nio.file.Files.size(it) } ?: 0L } catch (_: java.io.IOException) { 0L }
      synchronized(followLock) {
        // The session ended while the record was looked for: its follower is not put in for a later session.
        if (round != followRound || follower?.job?.isActive == true) return@launch
        lateinit var made: BackgroundFollower
        made = BackgroundFollower(
          scope, recordPollMs, { recordOfSession() }, size,
          running = { followedTasks },
          exited = agent.exited,
          onEnd = { backgroundEnded(it.taskId, it.state, it.exit, System.currentTimeMillis(), from = agent) },
          // The process of the agent ended between turns, and the record was read once more. The connection stays:
          // the next turn finds it broken, as before.
          onExit = { backgroundGone(agent) },
          ownTurn = { ownOpen },
          onTurnEnd = { it.end("record") },
          // Only this follower is let go: a newer one stays.
          over = { synchronized(followLock) { (followedTasks.isEmpty() && ownOpen == null).also { if (it && follower === made) { follower = null; followerAgent = null } } } },
        )
        follower = made
        followerAgent = agent
      }
    }
  }

  /**
   * The agent session ended, or the process of its agent did: nothing can tell the end of its background tasks any
   * more. The follower is cancelled, and each task that was followed ends as gone. Never called under [gate].
   */
  private fun backgroundGone(from: AgentConnection? = null) {
    // The exit of an old connection's agent ends only that connection's work, and leaves a newer follower.
    val current = synchronized(followLock) { if (from == null || followerAgent === from) follower else null }
    // j3 let the agent go: its record is read once more, so an end that it wrote before is told as that end. Not on
    // the UI thread: then the rest ends as gone. The exit of the agent itself had that read in its follower.
    if (current != null && from == null && com.intellij.openapi.application.ApplicationManager.getApplication()?.isDispatchThread != true) {
      try {
        current.drainNow()
      }
      catch (e: Exception) {
        rethrowControlFlowException(e)
      }
    }
    synchronized(followLock) {
      if (from == null || followerAgent === from) {
        follower?.job?.cancel()
        follower = null
        followerAgent = null
        followRound++
      }
    }
    val now = System.currentTimeMillis()
    // A command whose own process j3 established and that still lives outlives its agent: it stays Running, and
    // the liveness check follows it (#79 Call 3).
    // On the UI thread no process is looked at: a command with an identity is kept, and the check (on IO) finds
    // whether it still lives.
    val onUi = com.intellij.openapi.application.ApplicationManager.getApplication()?.isDispatchThread == true
    // A start that the system does not give now proves no end either: such a command is kept for the check.
    fun mayLive(id: ProcIdentity) = processes.of(id.pid)?.takeIf { it.alive() }?.let { it.start == null || it.start == id.start } == true
    // After a step of Stop has recorded its signals ([stopSteps]), as every end of an entry. Read under the locks:
    // an identity that the check established meanwhile is in the snapshot.
    synchronized(stopSteps) {
      synchronized(transcriptOrder) {
        val outliving = _liveWork.value.live.filter { e -> e.identity?.let { onUi || mayLive(it) } == true }
        for ((owner, entries) in outliving.groupBy { it.owner }) {
          if (from == null || ownerOf(from) == owner) live(LiveSignal.AgentExited(owner, now, entries.mapNotNullTo(HashSet()) { it.identity }))
        }
      }
    }
    // A task id can be reused: an entry that outlives an earlier agent keeps no task of this one.
    val kept = _liveWork.value.live.groupBy { it.taskId }.filterValues { all -> all.none { it.agentAlive } }.keys
    for (taskId in followedTasks - kept) {
      try {
        backgroundEnded(taskId, j3.threads.BackgroundState.GONE, null, now, by = EndedBy.SESSION, from = from)
      }
      catch (e: java.io.IOException) {
        // The end could not be written. The session ends all the same, and the other tasks get their end. The task
        // is not followed any more: the sweep of the next session of the thread ends it. The kind of failure only.
        LOG.warn("j3: the end of a background command was not written (${e.javaClass.simpleName})")
      }
    }
  }

  /**
   * Ends as gone each background task that the thread keeps as running and that no session started in this run of
   * the app ([startedHere]).
   * Such a task is of a session that is over: nothing can tell its end, and j3 does not know when it ended. The
   * transcript is only peeked at, so a thread with no such task does not stay in memory. Reads a file: not for the
   * UI thread.
   */
  internal fun sweepBackground() {
    // A transcript that cannot be read is not one with nothing in it: the stored counts stay, and nothing is swept.
    val items = store.peekTranscriptOrNull(threadId) ?: return
    for (item in j3.threads.runningBackground(items)) {
      // A command whose kept identity still lives is found again (#79 Ruling 6): it reads Running, with no agent.
      if (restore(item)) continue
      backgroundEnded(item.taskId, j3.threads.BackgroundState.GONE, null, at = null, sweptKey = item.key, by = EndedBy.SESSION)
    }
    showEnds()
    // A count that no entry of this session has is not true: the thread's counts are the live work's.
    if (store.get(threadId)?.let { it.live != _liveWork.value.counts } == true) synchronized(transcriptOrder) {
      store.update(threadId) { if (it.live == _liveWork.value.counts) it else it.copy(live = _liveWork.value.counts) }
    }
  }

  /**
   * The agent's last words, for the row and Details, are of the last turn that is shown: after a rewind and after its
   * Undo. As at the end of a turn, one that did not end well has none.
   */
  private fun showLastWords() {
    val items = visibleItems(store.transcript(threadId))
    val starter = items.lastOrNull { j3.ui.chat.startsTurn(it) && !(it is TranscriptItem.UserMessage && it.stop) }
    val turn = starter?.let { j3.threads.turnNumberOf(it.key) }
    val said = turn?.let { j3.threads.outcomeOfTurn(items, it) }?.let { j3.ui.lastSaidOf(items, turn, it) }
    val durationMs = (starter as? TranscriptItem.UserMessage)?.seconds?.let { it * 1_000L }
    store.update(threadId) {
      if (it.lastSaid == said && it.turnDurationMs == durationMs) it
      else it.copy(lastSaid = said, turnDurationMs = durationMs)
    }
  }

  /**
   * Shows what ended in the last reply that the thread shows, as the transcript says it ([shownEnds]): at the start of
   * the session, whose live work knows no reply yet, and after a rewind or its Undo ([again]), which change what is
   * shown. An entry that the session has keeps what only the session knows of it. Reads a file: not for the UI thread.
   */
  private fun showEnds(again: Boolean = false) {
    synchronized(transcriptOrder) {
      // Read in the step that uses it: a command that was found again can end at any moment.
      val items = store.peekTranscriptOrNull(threadId) ?: return
      if (items.none { it is TranscriptItem.Background }) return
      if (!again && _liveWork.value.reply != null) return
      val shown = shownEnds(items)
      val had = _liveWork.value.entries.associateBy { it.key }
      val ended = shown.ended.map { item ->
        had[item.key]?.copy(correctable = false, cut = false) ?: liveEntry(
          item, RESTORED_OWNER.copy(sessionId = item.sessionId), if (item.codex) LiveProvider.CODEX else LiveProvider.RESTORED,
          call = items.firstOrNull { it.key == item.toolKey } as? TranscriptItem.ToolCall,
        ).copy(
          state = liveStateOf(j3.threads.backgroundState(item.state)), exit = item.exit, agentAlive = false,
          // An end with its session has no time, and its item shows none.
          endedAt = item.endedAt ?: item.startedAt, endedBy = item.endedBy?.let { by -> EndedBy.entries.firstOrNull { it.name == by } },
        )
      }
      // At the start a thread whose last reply left nothing looks as it did: no group.
      val turn = shown.turn?.takeIf { again || ended.isNotEmpty() || had.values.any { it.state.live } }
      // The start of a reply is not kept: no later than all that is shown of it.
      val since = (ended.mapNotNull { it.endedAt } + had.values.filter { it.state.live }.map { it.startedAt }).minOrNull() ?: 0L
      val reply = turn?.let { Reply(it, since, store.get(threadId)?.turnEnd?.takeUnless { shown.cut }, restored = it !in turnsHere) }
      live(LiveSignal.EndsShown(reply, ended, shown.hid))
    }
  }

  /**
   * Takes [item], a running command of an earlier run of the app, into the live work when the identity that its item
   * kept ([TranscriptItem.Background.pid], `pidStart`) is a living process of the same start and user now: the only
   * authority after a restart. A process that only writes the file gives none. True when it was taken.
   */
  private fun restore(item: TranscriptItem.Background): Boolean {
    if (j3.threads.backgroundKind(item.kind) != BackgroundKind.COMMAND || item.codex) return false
    val pid = item.pid ?: return false
    val start = item.pidStart?.let { runCatching { java.time.Instant.parse(it) }.getOrNull() } ?: return false
    val identity = ProcIdentity(pid, start)
    val handle = processes.of(pid)?.takeIf { it.alive() } ?: return false
    // A start that the system does not give now proves nothing: the entry is kept, and the check looks again. It
    // gives no authority until the start is the kept one (a signal compares it first).
    if (handle.start != null && (handle.start != start || !handle.sameUser())) return false
    if (handle.pid in forbiddenPids(processes, null)) return false
    return synchronized(transcriptOrder) {
      if (startedKey(item.key) in startedHere || _liveWork.value.entries.any { it.key == item.key }) return@synchronized true
      startedHere += startedKey(item.key)
      live(LiveSignal.Started(liveEntry(item, RESTORED_OWNER.copy(sessionId = item.sessionId), LiveProvider.RESTORED).copy(identity = identity, startUnknown = handle.start == null, agentAlive = false, before = ofAgentBefore(item))))
      true
    }
  }

  /** Whether the command [item] was started by an agent that the thread had before: it holds no Done of the one it has now. */
  private fun ofAgentBefore(item: TranscriptItem.Background): Boolean {
    val thread = store.get(threadId)?.takeIf { it.segment > 0 } ?: return false
    if (item.sessionId != null && item.sessionId == thread.sessionId) return false
    // The turns of this segment begin with the message that carried the conversation. Without one no turn is surely of it.
    val began = store.transcript(threadId).firstNotNullOfOrNull { row -> (row as? TranscriptItem.UserMessage)?.takeIf { it.handover?.segment == thread.segment }?.let { j3.threads.turnNumberOf(it.key) } } ?: return true
    val turn = j3.threads.turnNumberOf(item.toolKey) ?: return true
    return turn < began
  }

  /** A seam for tests: the background items of this thread are of an earlier run of the app from now on. */
  internal fun forgetStarts() {
    startedHere.removeIf { it.startsWith("$threadId/") }
  }

  /** The name of the background item [key] of this thread in [startedHere]. */
  private fun startedKey(key: String): String = "$threadId/$key"

  /**
   * The background task [taskId] ended in [state] at the time [at]; a null [at] means that the time is not known.
   * The item of the task gets its end, and the notice of the end is added to the conversation. A task that is not
   * running any more gets nothing: one task has one end and one notice.
   *
   * [sweptKey] is for the sweep: the key of the item that the sweep chose. Only that item gets the end, and only
   * when no session started it in this run of the app. The tasks that this session follows stay as they are: a live
   * task can have the same task id as the item.
   *
   * With [told] false the agent is not told of the end, also where nothing else wakes it ([tellCommandEnd]).
   */
  internal fun backgroundEnded(taskId: String, state: j3.threads.BackgroundState, exit: Int?, at: Long?, sweptKey: String? = null,
                               owner: AgentConnection? = null, answer: String? = null, by: EndedBy = EndedBy.RECORD, from: AgentConnection? = null,
                               check: LiveSignal.ProcessGone? = null, told: Boolean = true) {
    // How the count of the thread is told after this end. Null when the end changes no count.
    var agents: j3.threads.BackgroundState? = null
    var call: String? = null
    var wakes = false
    try {
      // After a step of Stop has recorded its signals: a record end that its SIGTERM caused reads Stopped.
      synchronized(stopSteps) { backgroundEndedOf(taskId, state, exit, at, sweptKey, owner, answer, by, from, check, { call = it }, told, { wakes = true }) { agents = it } }
    }
    finally {
      // After the task is not followed any more, and not under [transcriptOrder]. Also after a write that failed:
      // the task is not followed then, and the thread does not say Working for it.
      try {
        // A later step of this subagent is work as each other: the connection opens an own turn for it.
        call?.let { id ->
          val over = synchronized(transcriptOrder) { agentStepsOver[id] }
          connection?.backgroundAgentEnded(id) { last -> over?.until = last }
        }
      }
      finally {
        try {
          if (agents != null) agentsChanged()
        }
        finally {
          // Under no lock: it goes into the running turn, or starts one.
          if (wakes) drainDurableMessages()
        }
      }
    }
  }

  /**
   * Stores what the agent is told of the end of its background command [item]: Codex, whose program does not wake it. True when it may
   * start a turn.
   */
  private fun tellCommandEnd(item: TranscriptItem.Background, state: BackgroundState, exit: Int?, at: Long?): Boolean {
    if (!item.codex || item.kind != BackgroundKind.COMMAND.word) return false
    val message = j3.talk.commandEndMessage(item, state, exit, at, codexTails.available.value[item.key]?.text) ?: return false
    if (store.get(threadId) == null) return false
    // A rewind hid it while it ran: the agent does not know the command any more.
    if (visibleItems(store.transcript(threadId)).none { it.key == item.key }) return false
    var goes = false
    store.note(threadId) { now -> j3.threads.scheduleDurableMessage(now, message).also { goes = it.shouldDeliverNow }.thread }
    return goes
  }

  /**
   * The background subagent that the call [callId] started runs: [steps] writes its steps from now. The row of that
   * call has the key [toolKey]. A step that the reducer of a turn wrote before this moment is taken over: its row
   * is under [toolKey] in the transcript. A step that the connection gave too early is written now. To be called
   * under [transcriptOrder].
   */
  private fun followSteps(callId: String, toolKey: String, steps: TranscriptReducer, connection: AgentConnection) {
    agentSteps[callId] = steps
    agentStepsEnded -= callId
    val head = steps.keyOf("")
    for (item in store.transcript(threadId)) {
      if (item !is TranscriptItem.ToolCall || item.parent != toolKey || !item.key.startsWith(head)) continue
      val id = item.key.removePrefix(head)
      steps.know(id, item)
      agentStepOf[id] = callId
    }
    val early = agentStepsEarly.filter { (it as? AgentEvent.ToolCallStarted)?.parent == callId || (it as? AgentEvent.ToolCallUpdated)?.parent == callId }
    agentStepsEarly.removeAll(early)
    for (event in early) agentStep(event, connection)
  }

  /**
   * Writes [event] when it is a step of a running background subagent: a tool call, or an update of one, whose
   * parent is the call that started such a subagent, or whose id is that of a known step. The reducer of the
   * subagent writes it, so its key and the key of its parent have the head of the call that started the subagent.
   * A row that the transcript has under that key is changed, not made new. Null for each other event: it is work
   * of a turn. A step of a subagent that got its end a moment ago is taken too ([agentStepsOver]): its event was
   * sent before that end. Such a step never stays open. To be called under [transcriptOrder].
   */
  private fun agentStep(event: AgentEvent, connection: AgentConnection): TranscriptItem.ToolCall? {
    val (id, parent) = when (event) {
      is AgentEvent.ToolCallStarted -> event.id to event.parent
      is AgentEvent.ToolCallUpdated -> event.id to event.parent
      else -> return null
    }
    val wire = (event as? AgentEvent.ToolCallStarted)?.wire ?: (event as? AgentEvent.ToolCallUpdated)?.wire ?: 0
    // A new step after the end is of a subagent that the agent started again: it is work of the turn.
    val launcher = parent?.takeIf { it in agentSteps } ?: agentStepOf[id] ?: parent?.takeIf { p -> agentStepsOver[p]?.let { wire <= it.until } == true } ?: return null
    val reducer = agentSteps[launcher] ?: agentStepsOver[launcher]?.steps ?: return null
    if (agentStepOf.put(id, launcher) == null) {
      // The first event of this step here. A row of it that another reducer wrote under this key is taken over.
      val key = reducer.keyOf(id)
      (store.transcript(threadId).lastOrNull { it.key == key } as? TranscriptItem.ToolCall)?.let { reducer.know(id, it) }
    }
    // A Stop of a turn does not stop a background subagent: a step that fails after it is not marked as interrupted.
    val taken = reducer.applyInOrder(event) ?: return null
    // After the end of its subagent a step with no end of its own is closed. Its own end can still be read.
    val step = if (launcher in agentSteps) taken else reducer.close().firstOrNull { it.key == taken.key } ?: taken
    store.append(threadId, step)
    requestChanged(step.key)
    // A command that the subagent runs in the background gets an item of its own, under its subagent (#79 Ruling 8).
    if (event is AgentEvent.ToolCallUpdated) stepStarts.note(stepCall(connection, event.id), event.backgroundAsked, event.background)?.let { start ->
      if (start.kind == BackgroundKind.COMMAND) startStepCommand(step, start, connection)
    }
    return step
  }

  /**
   * The background command [start] that the step [step] of a subagent started: its item, under the row of its
   * subagent, and its entry, followed by the record as each command is. Once per call. To be called under [transcriptOrder].
   */
  private fun startStepCommand(step: TranscriptItem.ToolCall, start: j3.threads.BackgroundStart, connection: AgentConnection) {
    val background = j3.threads.backgroundItem(step, start, store.get(threadId)?.sessionId, System.currentTimeMillis())
    val owner = ownerOf(connection)
    // Once: the turn's path can have given it its item already, when its step came before its subagent was known.
    if (store.transcript(threadId).any { it.key == background.key } || _liveWork.value.entries.any { it.taskId == start.taskId && it.owner == owner }) return
    followedTasks = followedTasks + start.taskId
    startedHere += startedKey(background.key)
    live(LiveSignal.Started(liveEntry(background, owner, LiveProvider.CLAUDE, parentKey = step.parent, call = step)))
    try {
      store.append(threadId, background)
    }
    catch (e: Exception) {
      followedTasks = followedTasks - start.taskId
      startedHere -= startedKey(background.key)
      live(LiveSignal.RecordEnded(background.key, owner, LiveState.GONE, null, System.currentTimeMillis(), EndedBy.SESSION))
      throw e
    }
    followBackground(connection)
    // Its stop came before it: applied now, outside this step.
    stopEarly(owner, start.taskId)?.let { at -> scope.launch { backgroundEnded(start.taskId, BackgroundState.STOPPED, null, at, by = EndedBy.TOOL, from = connection) } }
  }

  /** The id under which [stepStarts] keeps the call [id] of [connection]: a reused id of another connection is another call. */
  private fun stepCall(connection: AgentConnection, id: String): String = "${ownerOf(connection).connection}:$id"

  /**
   * An event of [AgentConnection.backgroundSteps]: it came with no prompt open, and it opens no own turn. A step is
   * written under the row of its subagent. A step of a subagent that has its end is dropped. The report of a
   * subagent that the agent took ends that subagent, as in a turn.
   */
  private fun lateStep(from: AgentConnection, event: AgentEvent) {
    try {
      // The session let this agent go: its subagents have their end, and a step kept for later could be taken for one of the next agent.
      if (synchronized(gate) { connection !== from }) return
      if (event is AgentEvent.BackgroundReported) {
        val ends = synchronized(transcriptOrder) {
          // The start of this subagent was not read yet: its report is kept until then. A task with an item has its
          // start, so the report of a subagent that has its end is dropped.
          if (store.transcript(threadId).none { it is TranscriptItem.Background && it.taskId == event.taskId }) {
            agentReportsEarly[event.taskId] = ownerOf(from)
            while (agentReportsEarly.size > ENDED_AGENTS_MAX) agentReportsEarly.keys.iterator().let { ids -> ids.next(); ids.remove() }
          }
          event.taskId in followedTasks && followsSubagent(event.taskId)
        }
        if (ends) backgroundEnded(event.taskId, j3.threads.BackgroundState.FINISHED, null, System.currentTimeMillis(), by = EndedBy.SUBAGENT_RECORD, from = from)
        return
      }
      synchronized(transcriptOrder) { stopOf(from, event) }?.let { task -> toolStopped(from, task) }
      val step = synchronized(transcriptOrder) {
        if (synchronized(gate) { connection !== from }) return
        agentStep(event, from) ?: run {
          // The session has not read the start of the subagent of this step yet: the step is kept until then. A
          // step of a subagent that has its end is dropped.
          val parent = (event as? AgentEvent.ToolCallStarted)?.parent ?: (event as? AgentEvent.ToolCallUpdated)?.parent
          if (parent != null && parent !in agentStepsEnded && parent !in agentSteps) {
            agentStepsEarly.addLast(event)
            while (agentStepsEarly.size > EARLY_STEPS_MAX) agentStepsEarly.removeFirst()
          }
          null
        }
      } ?: return
      if (step.endedAt != null) store.flush(threadId)
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      // The thread was deleted, or the disk refused the row. The listener goes on. The kind of failure only.
      LOG.warn("j3: a step of a background subagent was not written (${e.javaClass.simpleName})")
    }
  }

  /**
   * [backgroundEnded]. It calls [counted] when the count of the running background subagents can be another now:
   * with [state] for a subagent that got its end, and with [j3.threads.BackgroundState.GONE] for a task that the
   * session followed and that has no running item. It calls [ofCall] with the agent's id of the call that started
   * a subagent that got its end here.
   */
  private fun backgroundEndedOf(
    taskId: String, state: j3.threads.BackgroundState, exit: Int?, at: Long?, sweptKey: String?, owner: AgentConnection?, answer: String?,
    by: EndedBy, from: AgentConnection?, check: LiveSignal.ProcessGone?, ofCall: (String) -> Unit, told: Boolean, wakes: () -> Unit,
    counted: (j3.threads.BackgroundState) -> Unit,
  ) {
    synchronized(transcriptOrder) {
      if (owner != null && (codexOwner !== owner || taskId !in followedTasks)) return
      val item = if (sweptKey != null) {
        if (startedKey(sweptKey) in startedHere) return
        store.transcript(threadId).firstOrNull { it.key == sweptKey } as? TranscriptItem.Background ?: return
      }
      else {
        // An end by the check names its entry, whose item is the one of its key: a newer command can have the task id.
        val found = (check?.let { c -> store.transcript(threadId).lastOrNull { it.key == c.key } }
                     ?: store.transcript(threadId).lastOrNull { it is TranscriptItem.Background && it.taskId == taskId }) as? TranscriptItem.Background
        if (found == null || j3.threads.backgroundState(found.state) != j3.threads.BackgroundState.RUNNING) {
          // Another reader told this end a moment ago. That end tells the count, and this one is nothing new.
          if (taskId !in followedTasks) return
          // A late check of an item that has its end changes nothing else: a newer entry can have the task id.
          if (check != null) return
          // An end by the liveness check that the record or the agent's tool corrects (#79 Call 3).
          if (found != null && correctEnd(found, taskId, state, exit, at, by, from)) return
          // An end of another owner ends nothing here: the task may be a newer connection's with the same id.
          val mine = _liveWork.value.live.filter { it.taskId == taskId }
          if (from != null && mine.any { it.owner != ownerOf(from) }) return
          followedTasks = followedTasks - taskId
          // Its entry ends with it: j3 does not know that the work finished.
          for (gone in mine) live(LiveSignal.RecordEnded(gone.key, gone.owner, LiveState.GONE, null, at ?: System.currentTimeMillis(), EndedBy.SESSION))
          // The item was taken out of the conversation, or has its end. j3 does not know that the work finished.
          counted(j3.threads.BackgroundState.GONE)
          return
        }
        found
      }
      if (j3.threads.backgroundState(item.state) != j3.threads.BackgroundState.RUNNING) return
      // The live work decides the end, by its rules: the item gets the state, exit and cause that it gives. An
      // item of an earlier run of the app (the sweep) has no entry: it ends as it is told.
      var endState = state
      var endExit = exit
      var endedBy: EndedBy? = by
      var correctable = false
      val entry = if (sweptKey == null) _liveWork.value.entries.firstOrNull { it.key == item.key } else null
      if (entry != null) {
        val owner = from?.let(::ownerOf) ?: entry.owner
        val signal = check ?: if (by == EndedBy.TOOL) LiveSignal.ToolStopped(item.key, owner, at ?: System.currentTimeMillis())
                     else LiveSignal.RecordEnded(item.key, owner, liveStateOf(state), exit, at ?: System.currentTimeMillis(), by)
        val now = live(signal).entries.first { it.key == item.key }
        // An end of another owner, or one that the rules refuse: nothing ends.
        if (now.state.live) return
        endState = backgroundStateOf(now.state)
        endExit = now.exit
        endedBy = now.endedBy
        // An end of the check stays followed: the record can still correct it.
        if (now.correctable) correctable = true
      }
      if (j3.threads.backgroundKind(item.kind) == j3.threads.BackgroundKind.SUBAGENT) counted(endState)
      val (ended, notice) = j3.threads.backgroundEnd((if (answer == null) item else item.copy(answer = answer)).copy(endedBy = endedBy?.name), endState, endExit, at)
      // The subagent has its end: no step of it stays running. The reducer of its steps is let go.
      // The sweep ends an item of a session that is over. It has no reducer here.
      if (sweptKey == null) item.callId?.let { callId ->
        ofCall(callId)
        agentStepsEnded += callId
        while (agentStepsEnded.size > ENDED_AGENTS_MAX) agentStepsEnded.iterator().let { ids -> ids.next(); ids.remove() }
        agentSteps.remove(callId)?.let { steps ->
          agentStepsOver[callId] = EndedSteps(steps)
          while (agentStepsOver.size > ENDED_STEPS_MAX) {
            val oldest = agentStepsOver.keys.first()
            agentStepsOver -= oldest
            agentStepOf.values.removeAll { it == oldest }
          }
          if (store.get(threadId) != null) j3.threads.storeEach(steps.close()) { store.append(threadId, it) }
        }
      }
      try {
        // Stored before the command reads as ended: when j3 ends in between, the next start finds the end told, or tells it.
        // Not one that j3 asked to stop, unless it says that it finished: Codex calls a stopped command failed, and gives its exit code later or never.
        val stopped = entry?.stop != null && endState == BackgroundState.FAILED
        if (told && !stopped && tellCommandEnd(item, endState, endExit, at)) wakes()
        // The notice first, and on the disk before the item has its end: an ended item never stands with no notice,
        // in memory or in the file. A notice with a running item is put right by the next end of that item.
        if (!store.appendFlushed(threadId, notice)) throw java.io.IOException("the notice of an end was not written")
        if (item.codex && item.kind == BackgroundKind.COMMAND.word) endCodexCommand(item, endState, endExit, at)
        store.append(threadId, ended)
        // What the agent says next stands after the notice, in a row of its own.
        steered = true
        store.flush(threadId)
      }
      finally {
        // After the item has its end: until then a reader finds the task followed, and reads it as running. Also
        // after a write that failed: the task is not followed any more, and a later sweep can end it.
        if (sweptKey == null && !correctable) followedTasks = followedTasks - taskId
        startedHere -= startedKey(item.key)
      }
    }
  }

  /**
   * The item [item] ended by the liveness check, and a later end of the record or of the agent's tool for it: the
   * model corrects state, exit and cause; the item and its notice are written again with the end time and the
   * notice key kept. True when it was such an end. To be called under [transcriptOrder].
   */
  private fun correctEnd(item: TranscriptItem.Background, taskId: String, state: j3.threads.BackgroundState, exit: Int?, at: Long?, by: EndedBy, from: AgentConnection?): Boolean {
    val entry = _liveWork.value.entries.firstOrNull { it.key == item.key && it.correctable } ?: return false
    if (by != EndedBy.RECORD && by != EndedBy.TOOL) return false
    val owner = from?.let(::ownerOf) ?: entry.owner
    val signal = if (by == EndedBy.TOOL) LiveSignal.ToolStopped(item.key, owner, at ?: System.currentTimeMillis())
                 else LiveSignal.RecordEnded(item.key, owner, liveStateOf(state), exit, at ?: System.currentTimeMillis(), by)
    val now = live(signal).entries.firstOrNull { it.key == item.key } ?: return true
    if (now == entry) return true
    val (ended, notice) = j3.threads.backgroundEnd(item.copy(endedBy = now.endedBy?.name), backgroundStateOf(now.state), now.exit, item.endedAt)
    try {
      if (store.appendFlushed(threadId, notice)) {
        store.append(threadId, ended)
        store.flush(threadId)
      }
    }
    finally {
      followedTasks = followedTasks - taskId
    }
    return true
  }

  /**
   * How many background subagents of the thread run now: the items of the kind subagent that are running and whose
   * task this session follows.
   */
  private fun runningAgents(): List<TranscriptItem.Background> {
    val live = _liveWork.value.live.filter { it.kind == LiveKind.SUBAGENT }.mapTo(HashSet()) { it.key }
    if (live.isEmpty()) return emptyList()
    return store.transcript(threadId).filterIsInstance<TranscriptItem.Background>().filter { it.key in live }
  }

  /**
   * Writes the child rows of the running background subagents, of every agent, to the thread. The counts are written by [live], in the
   * step of the start or the end, and the end time after the last end by [awaitDone]. Called after the item of a
   * subagent was written and after a subagent got its end. Never called under [gate].
   */
  private fun agentsChanged() {
    agentsWrite { before ->
      // Every agent's: a live subagent keeps its child row after the reply (#79 L1).
      val children = runningAgents().map {
        j3.threads.SubagentInfo(it.key, it.command, startedAt = it.startedAt)
      }
      val now = before.subagents.filter { !it.liveChild } + children
      if (now == before.subagents) before else before.copy(subagents = now)
    }
  }

  /** One write of the thread for [agentsChanged]. False for a thread that was deleted. A disk that refuses the write is logged by its kind only. */
  private fun agentsWrite(change: (j3.threads.J3Thread) -> j3.threads.J3Thread): Boolean {
    if (store.get(threadId) == null) return false
    try {
      store.update(threadId, change)
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      // Deleted in this moment: no thread says Working.
      if (store.get(threadId) == null) return false
      // The thread has the count in memory, and the next write puts it on the disk.
      LOG.warn("j3: the count of background subagents was not written (${e.javaClass.simpleName})")
    }
    return true
  }

  /** Whether the last background item of the task [taskId] is of a subagent. */
  private fun followsSubagent(taskId: String): Boolean =
    (store.transcript(threadId).lastOrNull { it is TranscriptItem.Background && it.taskId == taskId } as? TranscriptItem.Background)
      ?.let { j3.threads.backgroundKind(it.kind) } == j3.threads.BackgroundKind.SUBAGENT

  /** Closes the socket of [tools] (only that session's), and forgets them when they are the connection's. */
  private fun releaseTools(tools: j3.agents.AgentTools?) {
    if (tools == null) return
    if (talkTools === tools) talkTools = null
    try { tools.release() } catch (_: Exception) {}
  }

  /** [dropConnection], when [agent] is still the connection of the session. A newer connection stays. */
  private fun dropIfCurrent(agent: AgentConnection) {
    if (synchronized(gate) { connection === agent }) dropConnection(agent)
  }

  /** Lets the agent of the session go, and one that starts. With [only] it closes no other than that one. */
  private fun dropConnection(only: AgentConnection? = null) {
    announcements?.cancel()
    announcements = null
    proposals?.cancel()
    proposals = null
    listings?.cancel()
    listings = null
    ownSignals?.cancel()
    ownSignals = null
    agentStepsJob?.cancel()
    agentStepsJob = null
    // A step or a report that waited for the start of its subagent waits for nothing now.
    synchronized(transcriptOrder) {
      codexOwner = null
      codexCommands.clear()
      missingCodexTools.clear()
      codexJob?.cancel()
      codexJob = null
      agentStepsEarly.clear()
      agentReportsEarly.clear()
    }
    lastMismatch = null
    // The published agent, and one that is still starting: its start ends, and it is never published.
    val taken = synchronized(gate) { listOfNotNull(connection, starting?.connection).filter { (only == null || it === only) && takeOut(it) } }
    if (only != null && taken.isEmpty()) return
    // Again, now that the agent is out: a start can have begun to listen since they were ended above.
    if (taken.isNotEmpty()) for (job in listOf(announcements, listings, ownSignals, agentStepsJob)) job?.cancel()
    if (askedForSuggestions?.let { asked -> taken.any { it === asked } } == true) {
      askedForSuggestions = null
      suggesting?.asksNoMore(threadId)
      proposals?.cancel()
    }
    var kept = false
    for (agent in taken) {
      agent.close()
      // An own turn that no caller took is work that the agent did. The close gave it an end, and no turn opens
      // after the close. The session takes each such turn now, and a worker reads what it has.
      try {
        while (true) {
          val own = agent.takeOwnTurn() ?: break
          synchronized(gate) { ownAside.addLast(agent to own) }
          kept = true
        }
      }
      catch (_: Exception) {}
    }
    if (kept) ownTurnOpened()
    if (taken.isNotEmpty()) backgroundGone()
    _reportedModes.value = null
    // The agent's tools go with its session: a call still waiting in them delivers nothing.
    releaseTools(talkTools)
  }

  /** Closes the agent whose start runs, when one does: its start ends. */
  private fun endStart() {
    val agent = synchronized(gate) { starting?.connection?.takeIf { takeOut(it) } } ?: return
    agent.close()
  }

  /**
   * Takes [agent] out of the session when the session still has it, as the starting or the published agent. Notes it
   * as ending, before the folder is forgotten: its processes run for a while after the close. True: the caller has
   * it now, and closes it outside the gate. Under [gate], so only one caller ever gets it.
   */
  private fun takeOut(agent: AgentConnection): Boolean = synchronized(gate) {
    val folder = when {
      starting?.connection === agent -> starting?.folder.also { starting = null }
      connection === agent -> connectionFolder.also {
        connection = null
        connectionFolder = null
      }
      else -> return false
    }
    folder?.let { ending.note(it, agent.ended, threadId) }
    if (agent.ended != null) {
      val closing = Closing(this.agent.name, agent.ended, agent.exited, emptyList())
      letGo.removeAll(::hasEnded)
      letGo += closing
      if (switching != null || leaving || agent === replaced) closings += closing
    }
    true
  }

  /** Requests still open when a turn ends can no longer be answered; show them as dismissed. */
  private fun closeOpenPermissions() {
    // Copied with `ArrayList`, not `toList()`: that one reads the size and then the first key, and an answer that
    // comes in between takes the key away.
    val keys = ArrayList(openPermissions.keys)
    openPermissions.clear()
    for (key in keys) markResolved(key, null, automatic = false)
  }

  /**
   * Questions still open when a turn ends can no longer be answered: they are shown as dismissed.
   * Returns the agent's request ids, for [cancelQuestions].
   */
  private fun closeOpenQuestions(): List<String> {
    val unanswered = ArrayList<String>()
    for (key in ArrayList(openQuestions.keys)) {
      val requestId = openQuestions.remove(key) ?: continue
      unanswered += requestId
      markQuestion(key, null)
    }
    return unanswered
  }

  /**
   * Tells the agent that nobody answered. Always a cancel, never an answer. It also runs when the turn was cut off
   * from outside, and a connection that fails here must not keep the turn from being closed.
   */
  private suspend fun cancelQuestions(connection: AgentConnection?, requestIds: List<String>) {
    if (connection == null || requestIds.isEmpty()) return
    withContext(NonCancellable) {
      for (requestId in requestIds) try { connection.answerQuestion(requestId, null) } catch (_: Exception) {}
    }
  }

  /** Writes how a question ended: with [answers], or dismissed when they are null. */
  private fun markQuestion(key: String, answers: Map<String, List<String>>?) {
    val item = store.transcript(threadId).firstOrNull { it.key == key } as? TranscriptItem.Question ?: return
    store.append(threadId, item.copy(answers = answers, resolved = true, dismissed = answers == null))
    // A question that is closed says nothing more of an answer that did not go.
    _buildRefused.update { if (it?.key == key) null else it }
  }

  private fun markResolved(permissionKey: String, choiceId: String?, automatic: Boolean, mode: PermissionMode? = null) {
    // Read and written in one step with a relabelling of the card ([requestChanged]).
    synchronized(transcriptOrder) {
      val item = store.transcript(threadId).firstOrNull { it.key == permissionKey } as? TranscriptItem.Permission ?: return
      store.append(threadId, item.copy(chosenId = choiceId, resolved = true, automatic = automatic, mode = mode))
    }
    noteSubagents()
  }

  /**
   * Writes the running turn's subagents on the thread, for the thread list, when they are not what the thread has.
   * They change only when a subagent starts, ends, asks or is answered: the list counts its clocks itself.
   */
  private fun noteSubagents() {
    val prefix = subagentTurn ?: return
    if (!subagentsSeen || store.get(threadId) == null) return
    // Worked out in one step with the writing: two callers cannot write an older list over a newer one.
    store.update(threadId) {
      val now = j3.threads.subagentsOf(store.transcript(threadId), prefix) + it.subagents.filter { child -> child.liveChild }
      if (it.subagents == now) it else it.copy(subagents = now, checkedBy = j3.threads.checkedWith(it.checkedBy, store.transcript(threadId), prefix))
    }
  }

  private fun setState(state: ThreadState) {
    val current = store.get(threadId) ?: return
    // A thread the user settled stays settled; only the live states are this session's to change.
    if (current.state == state || (current.state == ThreadState.SETTLED && state == ThreadState.IDLE)) return
    store.update(threadId) { it.copy(state = state) }
  }

  private companion object {
    /** The owner of the commands found again after a restart: no connection of this run has the number 0. */
    val RESTORED_OWNER = Owner(0, null)

    /** The tools of the agent that stop a background task. */
    val STOP_TOOL_NAMES = setOf("TaskStop", "KillShell", "KillBash")

    /** The most calls of the stop tool that a session keeps. */
    const val STOP_CALLS_MAX = 256

    val LOG = com.intellij.openapi.diagnostic.Logger.getInstance(ThreadSession::class.java)
    /** How long a press waits for a turn that ended to let go of the session. */
    const val FINISHING_WAIT_MS = 5_000L
    const val REJECTED = "rejected"
    const val CLOSE_WAIT_MS = 500L

    /**
     * The background items that a session started in this run of the app and that have no end yet, each as the id
     * of its thread, `/`, and its key. It is one set for all sessions: a thread can get a second session while the
     * sweep of its first session is late, and that sweep must not end a task of the second. No clock is asked.
     */
    val startedHere: MutableSet<String> = ConcurrentHashMap.newKeySet()
    const val RETIRE_WAIT_MS = 15_000L

    /** How many steps of background subagents the session keeps for a subagent whose start it has not read yet. */
    const val EARLY_STEPS_MAX = 2_000

    private const val MODEL = "model"

    /** How many characters of an agent's reason for a refused model or effort the thread shows. */
    const val REFUSAL_MAX = 300

    /** Allow a slow prompt reader to release the updates that were already in the pipe at exit. */
    const val CODEX_DRAIN_MS = 30_000L

    /** How long a restart for a new version waits until what the agent told of its background work was read. */
    const val UPDATES_READ_MS = 1_000L

    /** How many calls of ended background subagents the session keeps, to drop their late steps. */
    const val ENDED_AGENTS_MAX = 200

    /** How many ended background subagents of a connection keep the reducer of their steps. */
    const val ENDED_STEPS_MAX = 20
    /** Why `Send now` left a message in the queue. */
    const val SEND_NOW_WAITS = "The message waits: sending it now would stop a running subagent. Press Stop to stop the turn."
    /** Why a message with a conversation went back to the queue: the text that goes is kept with it, and could not be. */
    const val HANDOVER_NOT_SAVED = "the conversation that goes with it could not be saved."
    /** How long the turns that an agent opened by itself are read after its connection closed, in milliseconds. */
    const val ASIDE_WAIT_MS = 2_000L
    /** What a start waits for an old agent longer than that agent's stop can take, in milliseconds. */
    const val CLOSING_MARGIN_MS = 1_000L
    const val NOT_WHILE_A_TURN_RUNS = "Not while a turn runs."
    /** How many files a notice names of the ones a restore left as they are. */
    private const val SKIPPED_NAMED = 5
    /** The answer of j3's own that refuses the plan of a review, for an agent that offers none: the agent is told that nobody answered. */
    private const val REVIEW_REFUSES = "j3-refuse"
    /** The least time that dropping old snapshots gets, in milliseconds. */
    private const val PRUNE_LEAST_MS = 2_000L
  }

  init {
    // Last: all that it needs of the session is there.
    takeUpVisit()
  }
}

/**
 * The live sessions, and which threads are being deleted. A thread that is being deleted gives out no session: the
 * question and the making of a session are one step, so no session is made behind a deletion's back.
 */
/**
 * The agents that sessions let go and that are not known to have ended, each with the folder it was started in.
 * An agent stays here until its stop is over and says that all of its processes ended.
 */
class EndingAgents {
  /** [ended] is the agent's own end, or [UNSURE] once that end is over and could not tell: no process is held then. */
  private class Entry(val folder: String, val threadId: String?, @Volatile var ended: java.util.concurrent.CompletableFuture<j3.agents.AgentEnd>)

  private val entries = ArrayList<Entry>()

  /** Notes an agent of the thread [threadId] that was started in [folder] and is let go now. Nothing is noted without [ended]. */
  fun note(folder: String, ended: java.util.concurrent.CompletableFuture<j3.agents.AgentEnd>?, threadId: String? = null) {
    if (ended == null) return
    val entry = Entry(folder, threadId, ended)
    synchronized(entries) {
      prune()
      entries += entry
    }
    // When the stop is over: an agent that has ended is dropped, and of one that the stop could not tell about
    // only the folder is kept.
    ended.whenComplete { end, _ ->
      synchronized(entries) {
        if (end != null && end.allEnded) entries.remove(entry)
        else if (end == null || end.unsure) entry.ended = UNSURE
      }
    }
  }

  /** Drops the agents whose stop left a process that has ended since. For a caller that holds [entries]. */
  private fun prune() {
    entries.removeAll { entry ->
      entry.ended.isDone && try { entry.ended.join().allEnded } catch (_: Exception) { false }
    }
  }

  /**
   * The agents that are not known to have ended. One is dropped only when its stop is over and says that all
   * ended. A stop that could not tell, or failed, keeps its agent here.
   */
  private fun open(): List<Entry> = synchronized(entries) {
    prune()
    ArrayList(entries)
  }

  /** How many agents are noted, without a look at any of them. */
  internal fun noted(): Int = synchronized(entries) { entries.size }

  /** The folders of the agents that are not known to have ended. */
  fun folders(): List<String> = open().map { it.folder }

  /** The ends of the agents that are not known to have ended and were started in a folder that [same] accepts. */
  fun endsIn(same: (folder: String) -> Boolean): List<java.util.concurrent.CompletableFuture<j3.agents.AgentEnd>> =
    open().filter { same(it.folder) }.map { it.ended }

  /** The ends of the agents of the thread [threadId] that are not known to have ended, whichever of its sessions let them go. */
  internal fun endsOf(threadId: String): List<java.util.concurrent.CompletableFuture<j3.agents.AgentEnd>> =
    open().filter { it.threadId == threadId }.map { it.ended }
}

/** Waits until all of [ends] are complete, for at most [limitMs] in all. False on a timeout, an interrupt, or a failed end. */
internal fun awaitAllEnds(ends: List<java.util.concurrent.CompletableFuture<j3.agents.AgentEnd>>, limitMs: Long): Boolean =
  try {
    java.util.concurrent.CompletableFuture.allOf(*ends.toTypedArray()).get(limitMs, java.util.concurrent.TimeUnit.MILLISECONDS)
    true
  }
  catch (e: InterruptedException) {
    Thread.currentThread().interrupt()
    false
  }
  catch (_: java.util.concurrent.TimeoutException) {
    false
  }
  catch (_: java.util.concurrent.ExecutionException) {
    false
  }

/** The end of an agent whose stop could not tell what is left of it. */
private val UNSURE: java.util.concurrent.CompletableFuture<j3.agents.AgentEnd> = java.util.concurrent.CompletableFuture.completedFuture(j3.agents.AgentEnd(unsure = true))

internal class SessionRegistry<S : Any>(private val make: (String) -> S) {
  private val sessions = HashMap<String, S>()
  /** Per thread that is being deleted, what its deletion holds: only the holder ends the deletion. */
  private val deleting = HashMap<String, Any>()

  /** The session of [id], made when there is none; null while the thread is being deleted. */
  @Synchronized fun get(id: String): S? = if (id in deleting) null else sessions.getOrPut(id) { make(id) }

  /** The session of [id] if one was made. */
  @Synchronized fun existing(id: String): S? = sessions[id]

  @Synchronized fun remove(id: String): S? = sessions.remove(id)

  /** Every session there is. They stay: a deletion that runs still finds its own. */
  @Synchronized fun all(): List<S> = ArrayList(sessions.values)

  /**
   * Notes that the thread [id] is being deleted, and gives what this deletion holds the thread with. Null when the
   * thread already is being deleted. In the same step [onExisting] gets the session the thread has, to shut it to new
   * work: nobody gets a message in between the two.
   */
  @Synchronized fun beginDeletion(id: String, onExisting: (S) -> Unit = {}): Any? {
    if (id in deleting) return null
    val token = Any()
    deleting[id] = token
    sessions[id]?.let(onExisting)
    return token
  }

  /**
   * The deletion of [id] that began with [token] is over. When it [deleted] the thread, its session is forgotten;
   * when not, [onKept] gets the session, to open it to work again. False, and nothing is done, when the thread is
   * not held with [token]: that deletion ended before, and another one may hold the thread by now.
   */
  @Synchronized fun endDeletion(id: String, token: Any, deleted: Boolean, onKept: (S) -> Unit = {}): Boolean {
    if (deleting[id] !== token) return false
    if (deleted) sessions.remove(id) else sessions[id]?.let(onKept)
    deleting.remove(id)
    return true
  }

  @Synchronized fun isDeleting(id: String): Boolean = id in deleting
}

/**
 * The rest of a deletion begun with [SessionRegistry.beginDeletion], which gave [token]. The session takes no more messages, its turn
 * is stopped and waited for, [waitMs] at most, and its agent is closed. Only then is the thread removed with
 * [delete]. When the session cannot be stopped or closed, or [delete] fails, the thread is in use again as it was,
 * and [notice] says so in it. The thread counts as being deleted until all of that is over. True when the thread
 * was removed.
 */
internal suspend fun deleteThread(
  registry: SessionRegistry<ThreadSession>, id: String, token: Any, delete: (String) -> Unit, notice: (String) -> Unit, waitMs: Long = 15_000,
): Boolean {
  var deleted = false
  val session = registry.existing(id)
  try {
    var problem = if (session == null) null else try {
      if (!session.retire(waitMs)) "its turn did not stop" else {
        session.close()
        null
      }
    }
    catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    }
    catch (e: Exception) {
      "its agent could not be closed (${e.message ?: e.javaClass.simpleName})"
    }
    if (problem == null) {
      try {
        delete(id)
        deleted = true
        session?.dropMessagesOfThreads()
        // The thread is gone: its live work is not looked at any more (its processes are not stopped either).
        session?.forgetLiveWork()
      }
      catch (e: Exception) {
        problem = "its records could not be removed (${e.message ?: e.javaClass.simpleName})"
      }
    }
    if (problem != null) {
      try { notice("The thread was not deleted: $problem. It is as it was. Delete it again to retry.") } catch (_: Exception) {}
    }
    return deleted
  }
  finally {
    // Also when this was cut off: a thread that stays takes work again. Only while this deletion holds the thread.
    registry.endDeletion(id, token, deleted) { it.revive() }
  }
}

/**
 * Deletes the thread [id] on the side, in [scope]. The thread is noted as being deleted and its session shut to new
 * work at once, on the caller's thread. Null when the thread is already being deleted. A deletion that never gets
 * to run, because [scope] is over, lets go of the thread.
 */
internal fun launchDeletion(
  scope: CoroutineScope, registry: SessionRegistry<ThreadSession>, id: String, delete: (String) -> Unit, notice: (String) -> Unit,
): Job? {
  val token = registry.beginDeletion(id) { it.refuseWork() } ?: return null
  val job = scope.launch(Dispatchers.IO) { deleteThread(registry, id, token, delete, notice) }
  // For a deletion that never ran. One that ran has let go already, and this changes nothing then.
  job.invokeOnCompletion { registry.endDeletion(id, token, false) { it.revive() } }
  return job
}

/** Closes every session, as when the app closes. They stay in [registry]: a deletion that runs at this moment still finds its session. */
internal fun closeEvery(registry: SessionRegistry<ThreadSession>) {
  for (session in registry.all()) session.close()
}
