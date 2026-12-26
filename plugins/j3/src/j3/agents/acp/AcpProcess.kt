package j3.agents.acp

import com.agentclientprotocol.transport.StdioTransport
import com.agentclientprotocol.transport.Transport
import j3.agents.AgentConnection
import j3.agents.AgentEnd
import j3.agents.AgentEvent
import j3.agents.AgentLaunch
import j3.agents.BoundedLines
import j3.agents.Message
import j3.agents.ModelsListed
import j3.agents.SteerOutcome
import j3.agents.SessionInfo
import j3.agents.SessionOptions
import j3.agents.OPTIONS_ERROR
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** A dev observer of one connection. It never receives the lines of a different scope. */
internal class ProcessWire(val inbound: (String) -> Unit, val outbound: (String) -> Unit) :
  AbstractCoroutineContextElement(Key) {
  companion object Key : CoroutineContext.Key<ProcessWire>
}

/**
 * The process of an agent that was started: whether it leads a process group of its own, and when it began.
 * [ended] completes when the stop of the agent is over.
 */
class StartedAgent(
  val process: Process, val grouped: Boolean, val began: java.time.Instant?,
  val ended: CompletableFuture<AgentEnd> = CompletableFuture(),
)

/** The longest line the agent may send. A longer one ends the connection. */
const val AGENT_LINE_MAX_BYTES = 64 * 1024 * 1024

/** What the user is told when the agent sends a line longer than [AGENT_LINE_MAX_BYTES]. */
internal const val AGENT_LINE_TOO_LONG = "The agent sent a line longer than 64 MB. j3 stopped the connection."

/**
 * Starts an agent as a child process and returns a transport over its standard input and output.
 * The process is killed when [scope] ends. A line longer than [lineMaxBytes] stops it, after [onLineTooLong] was called.
 * [onExit] is called once with the exit code, however the process ends.
 */
fun startAgentProcess(
  scope: CoroutineScope, command: List<String>, cwd: Path, env: Map<String, String>, onStarted: (StartedAgent) -> Unit = {},
  lineMaxBytes: Int = AGENT_LINE_MAX_BYTES, onLineTooLong: () -> Unit = {}, pipe: PipeWatch? = null, onExit: (Int) -> Unit,
): Transport {
  if (!Files.isDirectory(cwd)) throw j3.agents.AgentStartProblem("Could not start the agent: the folder $cwd does not exist.")
  // In a process group of its own: the group holds what the agent started, also a helper that is no longer its
  // descendant. Only for a program named by its whole path that the system can start: every other command is
  // started as it is, and fails as it did.
  val program = command.firstOrNull()?.let { runCatching { Path.of(it) }.getOrNull() }
  val whole = program != null && program.isAbsolute && Files.isRegularFile(program) && Files.isExecutable(program)
  val (launch, grouped) = if (whole) j3.git.inOwnGroup(command) else command to false
  val builder = ProcessBuilder(launch).directory(cwd.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD)
  builder.environment().putAll(env)
  val process = try {
    builder.start()
  }
  catch (e: IOException) {
    val program = command.first()
    if (!Files.exists(Path.of(program))) throw j3.agents.AgentStartProblem("Could not start the agent: $program was not found.")
    throw j3.agents.AgentStartProblem("Could not start the agent: ${e.message}")
  }
  val ended = CompletableFuture<AgentEnd>()
  lateinit var family: j3.git.Family
  lateinit var started: StartedAgent
  try {
    // The exit is reported through the process itself, not from a coroutine in [scope]: a coroutine blocked waiting for
    // the process would keep the scope from ever finishing, and the process would then never be told to stop.
    process.onExit().thenAccept { onExit(it.exitValue()) }
    // Asked now: a process that has ended does not say when it began.
    val began = process.info().startInstant().orElse(null)
    family = j3.git.Family(process, grouped, began)
    started = StartedAgent(process, grouped, began, ended)
    onStarted(started)
    // Undispatched: the clean-up is in place before this returns, also for a scope that ends before any coroutine of it runs.
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
      try {
        awaitCancellation()
      }
      finally {
        withContext(NonCancellable) { stop(family, started.ended) }
      }
    }
  }
  catch (e: Throwable) {
    // No clean-up is in place for the process: nothing stops it later.
    endUnstopped(process, ended)
    throw e
  }

  val wire = scope.coroutineContext[ProcessWire]
  val lines: Flow<String> = callbackFlow {
    val reader = pipe?.over(process.inputStream) ?: process.inputStream
    launch(Dispatchers.IO) {
      try {
        val bounded = BoundedLines(reader, lineMaxBytes, Long.MAX_VALUE, Int.MAX_VALUE)
        while (true) {
          val line = bounded.next() ?: break
          if (wire == null) AcpWireTap.inbound?.invoke(line) else wire.inbound(line)
          pipe?.line()
          send(normaliseIncoming(line))
        }
        if (bounded.gaveUp) {
          // Told before the stop, so the exit that follows is reported as this and not as a crash.
          onLineTooLong()
          withContext(NonCancellable) { stop(family, started.ended) }
        }
      }
      catch (_: IOException) {
        // The process went away; the exit code is reported through onExit.
      }
      close()
    }
    awaitClose { runCatching { reader.close() } }
  }.flowOn(Dispatchers.IO)
  // A line that waits here is not handled yet: the agent is not quiet.
  val handled = if (pipe == null) lines else kotlinx.coroutines.flow.flow {
    lines.collect {
      emit(it)
      pipe.handled()
    }
  }

  val writer = process.outputStream.bufferedWriter()
  return StdioTransport(scope, Dispatchers.IO, handled, { line ->
    withContext(Dispatchers.IO) {
      if (wire == null) AcpWireTap.outbound?.invoke(line) else wire.outbound(line)
      writer.write(line)
      writer.write("\n")
      writer.flush()
    }
  }, "j3-agent-process")
}

/**
 * Ends a process that was started and that no stop was put in place for, and what it started. A listed process
 * that cannot be tied to it is left alone, by the rule of [j3.git.Family.killGroup]: the number of a process that
 * has ended can have passed to another program by now. [ended] completes in every case and names what was left
 * alone. It does not say that all ended: what the process started was listed once, and not while a stop watched it.
 */
internal fun endUnstopped(process: Process, ended: CompletableFuture<AgentEnd>) {
  val own = try { process.toHandle() } catch (_: Exception) { null }
  // A process that has ended does not say when it began: nothing can be tied to it then.
  val began = try { process.info().startInstant().orElse(null) } catch (_: Exception) { null }
  val (started, other) = try { j3.git.Family(process, began = began).below() } catch (_: Exception) { emptyList<ProcessHandle>() to emptyList() }
  if (other.isNotEmpty()) LOG.info("j3 agent start: ${other.size} ${if (other.size == 1) "process" else "processes"} not ended: could not be tied to the agent")
  val handles = started + listOfNotNull(own)
  for (handle in handles) try { handle.destroyForcibly() } catch (_: Exception) {}
  try {
    // For a process that gave no handle. Its streams are closed by this too.
    if (own == null) process.destroyForcibly()
    CompletableFuture.allOf(*(handles.map { it.onExit() } + process.onExit()).toTypedArray()).get(STOP_KILLED_MS, TimeUnit.MILLISECONDS)
  }
  catch (e: Exception) {
    if (e is InterruptedException) Thread.currentThread().interrupt()
  }
  ended.complete(AgentEnd((handles + other).filter { try { it.isAlive } catch (_: Exception) { true } }, unsure = true))
  for (stream in listOf(process.outputStream, process.inputStream, process.errorStream)) try { stream.close() } catch (_: Exception) {}
}

/**
 * Stops an agent and whatever it started. Agents run helper programs of their own, which do not die with their
 * parent. What the agent started is asked for while the agent still runs: its descendants, and the processes of the
 * group it leads. All of them are asked to end and have one time limit for it. While the agent ends, what it
 * starts is noted. What still runs at the limit is killed, and so is what the group holds by then and is tied to
 * the agent. A process that cannot be tied to the agent is left alone: see [j3.git.Family.killGroup].
 *
 * The family is listed on the IO dispatcher: the listing runs programs and waits for them. The rest runs on a
 * thread of its own. Nobody has to wait for it: [ended] completes when it is over, at most [STOP_LIMIT_MS] after
 * this was called, and says what still runs.
 *
 * A step that throws does not skip the steps after it. The agent's own process is killed and its streams are
 * closed in every case. [ended] names that process when it still runs after that.
 *
 * [ended] does not say that all ended when a listing of what the agent started failed. The one exception: the
 * agent leads a group, and the whole group was listed at the end.
 */
internal suspend fun stop(family: j3.git.Family, ended: CompletableFuture<AgentEnd> = CompletableFuture()): CompletableFuture<AgentEnd> {
  val process = family.process
  // A step that throws is noted and does not skip the steps after it.
  fun step(what: String, run: () -> Unit): Boolean =
    try {
      run()
      true
    }
    catch (e: Exception) {
      if (e is InterruptedException) Thread.currentThread().interrupt()
      LOG.warning("j3 agent stop: $what failed: ${e.message ?: e.javaClass.simpleName}")
      false
    }
  var held: List<ProcessHandle> = emptyList()
  var end: j3.git.GroupEnd? = null
  // A listing of what the agent started failed: a process of the agent can run that the stop does not know of.
  val unlisted = java.util.concurrent.atomic.AtomicBoolean(false)
  fun list(what: String, run: () -> Unit) {
    if (!step(what, run)) unlisted.set(true)
  }
  // Always runs, whatever was thrown before it. The agent's own process is ended through the handle j3 started it by.
  fun finish() {
    // The signal alone: the kill of a process as a whole also closes its streams, and that can wait for a writer.
    step("the kill of the agent") {
      if (process.isAlive) {
        val own = try { process.toHandle() } catch (_: UnsupportedOperationException) { null }
        // A process that gives no handle of itself is killed as a whole: there is no other way to end it.
        if (own != null) own.destroyForcibly() else process.destroyForcibly()
      }
    }
    // A killed process takes a moment to go.
    step("the wait for the agent") {
      try {
        CompletableFuture.allOf(*(held.map { it.onExit() } + process.onExit()).toTypedArray()).get(STOP_KILLED_MS, TimeUnit.MILLISECONDS)
      }
      catch (_: java.util.concurrent.TimeoutException) {
      }
    }
    val group = end
    // A group that was not listed to its end: what it holds is not known, whatever became of the processes that are known.
    // Without a group, nothing lists at the end what a failed listing missed.
    val unsure = if (family.leadsGroup) group == null || !(group.empty || group.whole) else unlisted.get()
    val result = try {
      val left = (held + group?.left.orEmpty()).filter { it.isAlive }.distinctBy { it.pid() }.filter { it.pid() != process.pid() } +
                 listOfNotNull(process.toHandle().takeIf { process.isAlive })
      AgentEnd(left, unsure)
    }
    catch (_: Exception) {
      // Not even the agent's own process could be asked about.
      AgentEnd(try { listOf(process.toHandle()) } catch (_: Exception) { emptyList() }, unsure = true)
    }
    ended.complete(result)
    // After the completion: a close can wait for a read of the stream that is under way.
    step("the close of the agent's input") { process.outputStream.close() }
    step("the close of the agent's output") { process.inputStream.close() }
    step("the close of the agent's errors") { process.errorStream.close() }
  }
  try {
    val members = try {
      withContext(Dispatchers.IO) { family.members() }
    }
    catch (e: Exception) {
      LOG.warning("j3 agent stop: the listing of the agent's processes failed: ${e.message ?: e.javaClass.simpleName}")
      unlisted.set(true)
      try { listOf(process.toHandle()) } catch (_: Exception) { emptyList() }
    }
    for (member in members) step("the request to end ${member.pid()}") { member.destroy() }
    Thread({
      try {
        try {
          val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(STOP_GRACE_MS)
          while (System.nanoTime() < until && members.any { it.isAlive }) {
            list("a look at the agent's processes") { family.look() }
            list("a look at the agent's processes") { family.lookUnder() }
            Thread.sleep(STOP_LOOK_MS)
          }
        }
        catch (_: InterruptedException) {
        }
        // Once more, before anything is killed: what the agent or a helper started is tied through it only.
        list("a look at the agent's processes") { family.look() }
        list("a look at the agent's processes") { family.lookUnder() }
        held = members
        list("the list of the agent's processes") { held = family.held() }
        for (member in held) step("the kill of ${member.pid()}") { if (member.isAlive) member.destroyForcibly() }
        step("the end of the agent's group") {
          val group = family.killGroup()
          end = group
          if (group.untied > 0) LOG.info("j3 agent stop: ${group.untied} ${if (group.untied == 1) "process" else "processes"} not ended: could not be tied to the agent")
        }
      }
      finally {
        finish()
      }
    }, "j3-agent-stop").apply { isDaemon = true }.start()
  }
  catch (e: Throwable) {
    // The thread that ends the agent did not start.
    finish()
    throw e
  }
  return ended
}

private const val STOP_LOOK_MS = 10L
private const val STOP_KILLED_MS = 1_000L
private val LOG: java.util.logging.Logger = java.util.logging.Logger.getLogger("j3.agents.acp")
private const val STOP_GRACE_MS = 2_000L

/** The time a stop takes at most, from its call to the completion of the stop. */
internal const val STOP_LIMIT_MS = j3.git.MEMBERS_LIMIT_MS + STOP_GRACE_MS + j3.git.GROUP_END_LIMIT_MS + STOP_KILLED_MS
private const val EXIT_NOTICED_MS = 1_000L

/**
 * An [AgentConnection] to an agent that runs as a child process. [command] is resolved when the connection starts,
 * which is where a missing agent gets installed; whatever it throws is what the user is told.
 *
 * A process that dies does not always close the conversation cleanly, so its exit is watched separately and turned
 * into a failure straight away instead of leaving the thread waiting for an answer that will never come.
 */
class ProcessAgentConnection(
  private val scope: CoroutineScope,
  private val lineMaxBytes: Int = AGENT_LINE_MAX_BYTES,
  /** Told each time the agent opened a session. */
  private val onSession: () -> Unit = {},
  /** What is started, resolved at the start and not when the connection is made. */
  private val resolve: suspend (cwd: Path, onStatus: (String) -> Unit) -> AgentLaunch,
) : AgentConnection {
  /** An agent whose environment is known ahead, and whose version is not. */
  constructor(scope: CoroutineScope, env: Map<String, String>, lineMaxBytes: Int = AGENT_LINE_MAX_BYTES, command: suspend (cwd: Path, onStatus: (String) -> Unit) -> List<String>) :
    this(scope, lineMaxBytes, {}, { cwd, onStatus -> AgentLaunch(command(cwd, onStatus), env, null) })

  /** Of the program that this start found; also when the start fails after that. */
  @Volatile
  override var programVersion: String? = null
    private set

  private val exit = CompletableDeferred<Int>()

  /** Completes with the exit code when the agent's process ends, by itself or by a stop. */
  override val exited: kotlinx.coroutines.Deferred<Int> get() = exit
  @Volatile private var lineTooLong = false

  private fun exitMessage(code: Int) = if (lineTooLong) AGENT_LINE_TOO_LONG else "Agent process exited (code $code)"
  @Volatile private var delegate: AcpAgentConnection? = null
  @Volatile private var codex = false

  override fun enableCodexBackground() { codex = true }

  override val canSetTitle: Boolean get() = !closed && delegate?.canSetTitle == true

  override suspend fun setTitle(title: String): Boolean = if (closed) false else delegate?.setTitle(title) ?: false

  @Volatile private var onlyResume = false

  override fun resumeOnly() { onlyResume = true }

  @Volatile private var suggests: (() -> Boolean)? = null

  override fun askForSuggestions(wanted: () -> Boolean) { suggests = wanted }

  @Volatile private var secondPrompts: (() -> Boolean)? = null

  override fun takeSecondPrompts(wanted: () -> Boolean) { secondPrompts = wanted }

  /** For tests: the time after which a second prompt is not known to be taken. */
  internal var secondPromptMs: Long
    get() = delegate!!.secondPromptMs
    set(value) { delegate!!.secondPromptMs = value }

  /** For tests: [AcpAgentConnection.answerRead]. */
  internal var answerRead: (() -> Unit)?
    get() = delegate!!.answerRead
    set(value) { delegate!!.answerRead = value }

  override val asksSuggestions: Boolean get() = delegate?.asksSuggestions == true

  /** Of the started agent. Empty for a connection that was not started when this is collected. */
  override val suggestionUpdates: Flow<j3.agents.Proposal> = kotlinx.coroutines.flow.flow { delegate?.suggestionUpdates?.let { emitAll(it) } }

  override val codexUpdates: Flow<j3.agents.CodexUpdate> = kotlinx.coroutines.flow.flow {
    delegate?.codexUpdates?.let { emitAll(it) }
  }

  override fun codexStartsInstalled() { delegate?.codexStartsInstalled() }

  override suspend fun awaitCodexUpdates() { delegate?.awaitCodexUpdates() }

  /** Completed by [close]. A close while the command is resolved, as during a download, ends that wait, and no process starts. */
  private val closing = CompletableDeferred<Unit>()
  private val closed: Boolean get() = closing.isCompleted

  /** The agent's process, once it was started. */
  @Volatile
  internal var started: StartedAgent? = null
    private set

  /** The name and the version the agent gave of itself: its own words. */
  internal val implementation: Pair<String, String>? get() = delegate?.implementation

  /** Of the agent's process. Null while no process was started. */
  override val ended: CompletableFuture<AgentEnd>? get() = started?.ended

  /** The agent's process and its start as the runtime gave it at the start (#79 Call 5). Null with no start. */
  override val agentProcess: j3.sessions.AgentProcess?
    get() = started?.let { s -> s.began?.let { j3.sessions.AgentProcess(j3.sessions.ProcIdentity(s.process.pid(), it)) } }

  /** Of the started agent. Empty for a connection that was not started when this is collected. */
  override val modeAnnouncements: Flow<AgentEvent.ModeChanged> = kotlinx.coroutines.flow.flow { delegate?.modeAnnouncements?.let { emitAll(it) } }

  /** Model and effort lists from the running process. */
  override val modelAnnouncements: Flow<ModelsListed> = kotlinx.coroutines.flow.flow { delegate?.modelAnnouncements?.let { emitAll(it) } }

  /** Of the started agent. Empty for a connection that was not started when this is collected. */
  override val ownTurnSignals: Flow<Unit> = kotlinx.coroutines.flow.flow { delegate?.ownTurnSignals?.let { emitAll(it) } }

  /** Of the started agent. Empty for a connection that was not started when this is collected. */
  override val backgroundSteps: Flow<AgentEvent> = kotlinx.coroutines.flow.flow { delegate?.backgroundSteps?.let { emitAll(it) } }

  override fun backgroundAgentEnded(callId: String, last: (Long) -> Unit) {
    delegate?.backgroundAgentEnded(callId, last)
  }

  /**
   * The own turn of the started agent. Its events end with a failure when the process of the agent ends before
   * the turn has its end. The events that the turn has at that moment are given before the failure. Then
   * [j3.agents.OwnTurn.endedBy] is [OWN_ENDED_BY_EXIT].
   */
  override fun takeOwnTurn(): j3.agents.OwnTurn? {
    val turn = delegate?.takeOwnTurn() ?: return null
    return object : j3.agents.OwnTurn by turn {
      override val events: Flow<AgentEvent> = channelFlow {
        var ended = false
        val reading = launch {
          turn.events.collect {
            // The end that the exit of the process gave to the turn is no end of the agent: the failure stands for it.
            if (it is AgentEvent.TurnEnded && turn.endedBy == OWN_ENDED_BY_EXIT) return@collect
            send(it)
            // After the send: an end that the exit of the process cut off on its way was not given.
            if (it is AgentEvent.TurnEnded || it is AgentEvent.Failed) ended = true
          }
        }
        val died = launch {
          val code = exit.await()
          // The turn gets its end now, so the read gives each event that the turn has, and then completes.
          turn.end(OWN_ENDED_BY_EXIT)
          reading.join()
          // A turn that had its end before the process ended did not fail.
          if (!ended) send(AgentEvent.Failed(exitMessage(code)))
        }
        reading.join()
        // A turn without an end: the conversation closed, and the exit of the process may be a moment behind it.
        if (!ended) withTimeoutOrNull(EXIT_NOTICED_MS) { died.join() }
        if (!exit.isCompleted) died.cancel()
      }
    }
  }

  override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit): SessionInfo = start(cwd, resumeSessionId, onStatus, null)

  override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit, tools: j3.agents.AgentTools?): SessionInfo {
    val connection = launch(cwd, onStatus)
    return whileRunning { connection.start(cwd, resumeSessionId, {}, tools) }.copy(programVersion = programVersion).also { onSession() }
  }

  /**
   * Starts the agent's process and asks it for its session options, as [AcpAgentConnection.sessionOptions] does. A
   * process that ends before it answers gives "not learned". A close while the command is resolved fails as [start] does.
   */
  override suspend fun sessionOptions(cwd: Path, meta: kotlinx.serialization.json.JsonObject?): SessionOptions {
    val connection = launch(cwd) {}
    return try {
      whileRunning { connection.sessionOptions(cwd, meta) }
    }
    catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    }
    catch (e: Exception) {
      // The message is j3's own: the exit code of the process. The delegate keeps each failure of the agent to itself.
      LOG.info("j3 agent options: no answer: ${e.message ?: e.javaClass.simpleName}")
      SessionOptions.NotLearned(OPTIONS_ERROR)
    }
  }

  /** Starts the agent's process and a session for a model check, as [AcpAgentConnection.startForCheck] does. It fails as [start] does. */
  override suspend fun startForCheck(cwd: Path, meta: kotlinx.serialization.json.JsonObject?): SessionInfo {
    val connection = launch(cwd) {}
    return whileRunning { connection.startForCheck(cwd, meta) }.copy(programVersion = programVersion)
  }

  /**
   * Resolves the command and makes the connection to the agent's process, which starts with the first request.
   * A close while the command is resolved, or before the connection was set, fails with [CLOSED_BEFORE_START].
   */
  private suspend fun launch(cwd: Path, onStatus: (String) -> Unit): AcpAgentConnection {
    // The wait for the command ends with a close. What the command waits for, as a download, may go on.
    val resolved = coroutineScope {
      val resolving = async { resolve(cwd, onStatus) }
      select {
        resolving.onAwait { it }
        closing.onJoin {
          resolving.cancel()
          throw j3.agents.AgentStartProblem(CLOSED_BEFORE_START)
        }
      }
    }
    if (closed) throw j3.agents.AgentStartProblem(CLOSED_BEFORE_START)
    programVersion = resolved.version
    val pipe = PipeWatch()
    val connection = AcpAgentConnection(scope, pipe) { connectionScope ->
      startAgentProcess(connectionScope, resolved.command, cwd, resolved.env, { started = it }, lineMaxBytes, { lineTooLong = true }, pipe) { exit.complete(it) }
    }
    if (codex) connection.enableCodexBackground()
    if (onlyResume) connection.resumeOnly()
    suggests?.let(connection::askForSuggestions)
    secondPrompts?.let(connection::takeSecondPrompts)
    delegate = connection
    // A close that came before the delegate was set did not close it.
    if (closed) {
      connection.close()
      throw j3.agents.AgentStartProblem(CLOSED_BEFORE_START)
    }
    return connection
  }

  /**
   * The result of [work], or a failure that names the exit code when the agent's process ends first. A failure of
   * [work] is passed on, or the exit code when the process ends a moment after it.
   */
  private suspend fun <T> whileRunning(work: suspend () -> T): T = coroutineScope {
    // Caught where it happens: a failed start must not end this scope before the process's exit has been asked about.
    val running = async {
      try {
        Result.success(work())
      }
      catch (e: kotlinx.coroutines.CancellationException) {
        // The protocol library reports a closed conversation as a cancellation. Only a cancel of this work is one.
        if (!isActive) throw e
        Result.failure(IllegalStateException(e.message ?: "The agent closed the conversation.", e))
      }
      catch (e: Exception) {
        Result.failure(e)
      }
    }
    select {
      running.onAwait { result ->
        result.getOrElse { failure ->
          // A process that died closes the conversation too, and that can be noticed first. The exit code says
          // more than "closed", so it is waited for a moment before the failure is passed on as it is.
          val code = withTimeoutOrNull(EXIT_NOTICED_MS) { exit.await() }
          throw if (code != null) IllegalStateException(exitMessage(code)) else failure
        }
      }
      exit.onAwait { code ->
        running.cancelAndJoin()
        throw j3.agents.AgentStartProblem(exitMessage(code))
      }
    }
  }

  override fun prompt(text: String): Flow<AgentEvent> = prompt(Message(text))

  override suspend fun check(message: Message): String? = delegate?.check(message)

  override suspend fun steer(message: Message): SteerOutcome = steer(message, j3.agents.Dispatch.ALWAYS)

  override suspend fun steer(message: Message, dispatch: j3.agents.Dispatch): SteerOutcome = delegate?.steer(message, dispatch) ?: SteerOutcome.UNSUPPORTED

  override fun prompt(message: Message): Flow<AgentEvent> = prompt(message, j3.agents.Dispatch.ALWAYS)

  override fun prompt(message: Message, dispatch: j3.agents.Dispatch): Flow<AgentEvent> = channelFlow {
    val connection = delegate
    if (connection == null) {
      send(AgentEvent.Failed("The agent is not connected."))
      return@channelFlow
    }
    val ended = AtomicBoolean()
    val queued = AtomicBoolean()
    // The message was taken back before it went: no end comes, and none is waited for.
    val refused = AtomicBoolean()
    val turn = launch {
      connection.prompt(message, { dispatch.claim().also { if (!it) refused.set(true) } }) { queued.set(true) }.collect {
        // Claim the reply before send can suspend for a slow reader.
        if ((it is AgentEvent.TurnEnded || it is AgentEvent.Failed) && !ended.compareAndSet(false, true)) return@collect
        send(it)
      }
    }
    val died = launch {
      val code = exit.await()
      // The exit can reach us before the last reply in the pipe.
      withTimeoutOrNull(EXIT_NOTICED_MS) { turn.join() }
      // The reply may be waiting behind earlier chunks. Only this prompt's successful send sets queued.
      if (!queued.get() && ended.compareAndSet(false, true)) {
        turn.cancelAndJoin()
        send(AgentEvent.Failed(exitMessage(code)))
      }
    }
    turn.join()
    // A turn without an end: the conversation closed, and the exit of the process may be a moment behind it.
    if (!ended.get() && !refused.get()) withTimeoutOrNull(EXIT_NOTICED_MS) { died.join() }
    if (!exit.isCompleted || refused.get()) died.cancel()
  }

  override suspend fun answerPermission(requestId: String, choiceId: String?) {
    delegate?.answerPermission(requestId, choiceId)
  }

  override suspend fun answerQuestion(requestId: String, answers: Map<String, List<String>>?) {
    delegate?.answerQuestion(requestId, answers)
  }

  override suspend fun deliverPermission(requestId: String, choiceId: String?): Boolean = delegate?.deliverPermission(requestId, choiceId) ?: false

  override suspend fun deliverQuestion(requestId: String, answers: Map<String, List<String>>?): Boolean = delegate?.deliverQuestion(requestId, answers) ?: false

  override suspend fun selectModel(modelId: String) {
    delegate?.selectModel(modelId)
  }

  override suspend fun selectMode(modeId: String): Boolean = delegate?.selectMode(modeId) ?: false

  override suspend fun confirmsMode(modeId: String): Boolean = delegate?.confirmsMode(modeId) ?: false

  override fun isInMode(modeId: String): Boolean = delegate?.isInMode(modeId) ?: false

  override suspend fun selectEffort(effortId: String) {
    delegate?.selectEffort(effortId)
  }

  override suspend fun cancel() {
    delegate?.cancel()
  }

  override fun closeIfIdle(): Boolean {
    if (delegate?.closeIfIdle() != true) return false
    closing.complete(Unit)
    return true
  }

  override fun close() {
    closing.complete(Unit)
    delegate?.close()
  }
}

/** What [j3.agents.OwnTurn.endedBy] says for an own turn that was open when the process of its agent ended. */
internal const val OWN_ENDED_BY_EXIT = "exit"

/** What the start of a [ProcessAgentConnection] that was closed before its process started fails with. */
internal const val CLOSED_BEFORE_START = "The agent was closed before it started."

/**
 * For the dev commands only: each line that an agent writes ([inbound]) and that j3 writes to it ([outbound]), while
 * set. Null in the app. An outbound line can hold the secret of the tools: a tap keeps no word of it but its method.
 */
internal object AcpWireTap {
  @Volatile var inbound: ((String) -> Unit)? = null
  @Volatile var outbound: ((String) -> Unit)? = null
}
