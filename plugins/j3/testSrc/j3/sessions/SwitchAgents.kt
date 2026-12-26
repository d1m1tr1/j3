package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEnd
import j3.agents.AgentEvent
import j3.agents.Dispatch
import j3.agents.Message
import j3.agents.ModelChoice
import j3.agents.OwnTurn
import j3.agents.SessionInfo
import j3.agents.SteerOutcome
import j3.permissions.PermissionMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Two agents for the tests of a change of agent: [claude], with a Plan mode, and [codex], without one. Each connection
 * of them is kept in [made] with controls of its own. What the next connections do is set with [next] before they start.
 */
internal class SwitchAgents(private val claudeId: String = "claude-test", private val codexId: String = "codex-test") {
  /** What the connections that are made from now on do. */
  class Plan {
    /** Runs in the start. It can wait, and it can throw what a start fails with. */
    @Volatile var onStart: suspend () -> Unit = {}
    /** Whether the agent takes the session that it is asked to resume. */
    @Volatile var resumes: (String) -> Boolean = { true }
    /** The answer to a message. It ends with the end of the turn, or with none when the agent dies. */
    @Volatile var answer: suspend (String) -> List<AgentEvent> = { listOf(AgentEvent.MessageChunk("done"), AgentEvent.TurnEnded("end_turn")) }
    /** Whether the turn of a message stays open after the events of [answer], which then have no end: until a cancel or [Connection.finish]. */
    @Volatile var holds: (String) -> Boolean = { false }
    /** Runs when the agent is given an answer, or is told that there is none. */
    @Volatile var onAnswer: suspend () -> Unit = {}
    /** The id of each new session of [claude]; null for one that no other has. */
    @Volatile var session: String? = null
    /** The process of the agent, in the table of the test; null for an agent with none. */
    @Volatile var process: ProcIdentity? = null
    /** Whether the processes of the agent are gone when it is closed. Else the test completes [Connection.ended]. */
    @Volatile var endsAtClose = true
    /** Whether a close ends the turn that is held open. */
    @Volatile var closeEndsTurn = true
    /** Whether a cancel ends the turn that is held open. */
    @Volatile var cancels = true
    /** Runs at a steered message before the claim. */
    @Volatile var onSteer: suspend () -> Unit = {}
    /** What the agent sends of its own while a message is still being made ready: before the claim. */
    @Volatile var before: List<AgentEvent> = emptyList()
    /** Whether the agent takes a mode it is told. */
    @Volatile var takesMode: (String) -> Boolean = { true }
    /** Whether the agent says itself that it is in a mode that it took. */
    @Volatile var confirms: (String) -> Boolean = { true }
    /** The ids of the modes that its session offers. */
    @Volatile var modes: List<String> = emptyList()
    @Volatile var models: List<ModelChoice> = emptyList()
    @Volatile var efforts: List<ModelChoice> = emptyList()
    @Volatile var canSteer = true
    /** The version of the program that it is started with, and whether it says that it can take up a session. */
    @Volatile var version: String? = null
    @Volatile var canResume = true
    /** Whether the agent is quiet when it is asked to close for that; it is asked at that moment. */
    @Volatile var quiet: () -> Boolean = { true }
    /** Runs when the agent is told a model. It can throw what the agent refuses it with. */
    @Volatile var onModel: (String) -> Unit = {}
  }

  @Volatile var next = Plan()
  val made = CopyOnWriteArrayList<Connection>()
  private val sessions = AtomicInteger()

  val claude = AgentDefinition(
    claudeId, "Claude Code", modeIds = mapOf(PermissionMode.PLAN to "plan", PermissionMode.SUPERVISED to "default", PermissionMode.AUTO to "auto"),
  ) { Connection(claudeId, next).also { made += it } }

  val codex = AgentDefinition(codexId, "Codex", modeIds = mapOf(PermissionMode.SUPERVISED to "read-only", PermissionMode.AUTO to "agent")) {
    Connection(codexId, next).also { made += it }
  }

  fun byId(id: String): AgentDefinition? = listOf(claude, codex).firstOrNull { it.id == id }

  /** The connections of the agent [id], the oldest first. */
  fun of(id: String): List<Connection> = made.filter { it.agentId == id }

  /** Every text that went out, to whichever agent, in order. */
  val claimed = CopyOnWriteArrayList<Pair<String, String>>()

  inner class Connection(val agentId: String, val plan: Plan) : AgentConnection {
    /** The texts for which the claim was given: what this agent got. */
    val prompts = CopyOnWriteArrayList<String>()
    /** The texts that the session gave this connection, also those whose claim was refused. */
    val offered = CopyOnWriteArrayList<String>()
    val steered = CopyOnWriteArrayList<String>()
    val modes = CopyOnWriteArrayList<String>()
    val cancels = AtomicInteger()
    @Volatile private var open: CompletableDeferred<AgentEvent>? = null
    /** Completed when a turn is held open. */
    val holding = CompletableDeferred<Unit>()
    /** Ends the turn that is held open. */
    fun finish(event: AgentEvent = AgentEvent.TurnEnded("end_turn")) { open?.complete(event) }
    @Volatile var askedToResume: String? = null
    @Volatile var session: String? = null
    @Volatile var closed = false

    /** Completed by the test when the process of the agent exits. */
    override val exited = CompletableDeferred<Int>()
    /** Completed when the processes of the agent are gone: at the close, or by the test ([Plan.endsAtClose]). */
    override val ended = CompletableFuture<AgentEnd>()

    override val agentProcess: AgentProcess? get() = plan.process?.let { AgentProcess(it) }

    private val modeSaid = Channel<AgentEvent.ModeChanged>(Channel.UNLIMITED)
    override val modeAnnouncements: Flow<AgentEvent.ModeChanged> = modeSaid.receiveAsFlow()
    /** The mode that the agent said last that it is in. */
    private val ownWord = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    fun saysMode(id: String) {
      ownWord.value = id
      modeSaid.trySend(AgentEvent.ModeChanged(id))
    }
    /** Runs when the agent is asked for its word, before the answer. */
    @Volatile var asked: () -> Unit = {}
    override fun isInMode(modeId: String): Boolean = ownWord.value == modeId
    override suspend fun confirmsMode(modeId: String): Boolean = kotlinx.coroutines.withTimeoutOrNull(300) { ownWord.first { it == modeId } }.also { asked() } != null

    private val waiting = ConcurrentLinkedQueue<OwnTurn>()
    private val signals = Channel<Unit>(Channel.UNLIMITED)
    override val ownTurnSignals: Flow<Unit> = signals.receiveAsFlow()
    override fun takeOwnTurn(): OwnTurn? = waiting.poll()

    /** The agent starts a turn by itself. */
    fun wakes(turn: OwnTurn, signals: Boolean = true) {
      waiting += turn
      if (signals) this.signals.trySend(Unit)
    }

    private val steps = Channel<AgentEvent>(Channel.UNLIMITED)
    override val backgroundSteps: Flow<AgentEvent> = steps.receiveAsFlow()
    /** An event of the background work that comes with no turn. */
    fun step(event: AgentEvent) { steps.trySend(event) }

    /** How often the agent was asked to close if it is quiet, and whether it did. */
    val asksToClose = CopyOnWriteArrayList<Boolean>()

    override fun closeIfIdle(): Boolean {
      // As the real one: an own turn that nobody took keeps it.
      val quiet = !closed && waiting.isEmpty() && plan.quiet()
      asksToClose += quiet
      if (quiet) close()
      return quiet
    }

    /** Whether the session said that it wants the session it names, and no other. */
    @Volatile var onlyResume = false
    override fun resumeOnly() { onlyResume = true }

    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit): SessionInfo {
      askedToResume = resumeSessionId
      plan.onStart()
      if (onlyResume && (resumeSessionId == null || !plan.resumes(resumeSessionId))) throw j3.agents.SessionNotResumed("not opened")
      val resumed = resumeSessionId != null && plan.resumes(resumeSessionId)
      val id = if (resumed) resumeSessionId!! else plan.session?.takeIf { agentId == claudeId } ?: "$agentId-${sessions.incrementAndGet()}"
      session = id
      ownWord.value = plan.modes.firstOrNull()
      return SessionInfo(id, plan.models, null, plan.efforts, resumed = resumed, canSteer = plan.canSteer, modeIds = plan.modes, currentModeId = plan.modes.firstOrNull(),
                         programVersion = plan.version, canResume = plan.canResume)
    }

    override fun prompt(text: String): Flow<AgentEvent> = prompt(Message(text), Dispatch.ALWAYS)
    override fun prompt(message: Message): Flow<AgentEvent> = prompt(message, Dispatch.ALWAYS)
    override fun prompt(message: Message, dispatch: Dispatch): Flow<AgentEvent> = flow {
      offered += message.text
      for (event in plan.before) emit(event)
      if (!dispatch.claim()) return@flow
      // Before anybody can see that the message is here: an end that the test gives from then on is this turn's.
      val end = if (plan.holds(message.text)) CompletableDeferred<AgentEvent>().also { open = it } else null
      prompts += message.text
      claimed += agentId to message.text
      for (event in plan.answer(message.text)) {
        if (event is AgentEvent.ModeChanged) ownWord.value = event.modeId
        emit(event)
      }
      if (end != null) {
        holding.complete(Unit)
        emit(end.await())
      }
    }

    override suspend fun steer(message: Message): SteerOutcome = steer(message, Dispatch.ALWAYS)
    override suspend fun steer(message: Message, dispatch: Dispatch): SteerOutcome {
      plan.onSteer()
      if (!dispatch.claim()) return SteerOutcome.NO_RUNNING_TURN
      steered += message.text
      claimed += agentId to message.text
      return SteerOutcome.INJECTED
    }

    override suspend fun answerPermission(requestId: String, choiceId: String?) {}
    override suspend fun answerQuestion(requestId: String, answers: Map<String, List<String>>?) = plan.onAnswer()
    override suspend fun selectModel(modelId: String) = plan.onModel(modelId)
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String): Boolean {
      modes += modeId
      return plan.takesMode(modeId).also { if (it && plan.confirms(modeId)) ownWord.value = modeId }
    }
    override suspend fun cancel() {
      cancels.incrementAndGet()
      if (plan.cancels) finish(AgentEvent.TurnEnded("cancelled"))
    }
    override fun close() {
      closed = true
      if (plan.endsAtClose) ended.complete(AgentEnd())
      // An agent that is gone gives no end.
      if (plan.closeEndsTurn) finish(AgentEvent.Failed("The agent stopped."))
    }
  }
}

/** The files of [home] as they are at this moment, in a folder of their own: what a crash at this moment leaves. */
internal fun filesAtCrash(home: Path, to: Path): Path {
  home.toFile().copyRecursively(to.toFile(), overwrite = true)
  return to
}
