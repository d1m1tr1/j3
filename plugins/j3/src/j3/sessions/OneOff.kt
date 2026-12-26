package j3.sessions

import j3.agents.AGENT_GATE
import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.GateUse
import j3.agents.SessionInfo
import j3.agents.customModeIds
import j3.agents.gateId
import j3.agents.said
import j3.git.shownLine
import j3.permissions.PermissionMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

/*
 * One question to an agent outside any thread (plan phase 11, ruling 9): what `Generate` of the commit message
 * asks. The thread's own conversation is not spent on it and stays free while it runs.
 *
 * A session of its own, in the agent's Plan mode, else its Supervised one (an agent with neither is not asked), in
 * an empty folder of its own that is removed afterwards. Everything the agent asks for (a permission, a question,
 * a plan review) is cancelled, never answered: the session can change nothing. One prompt, one answer, then the
 * session is closed, also when it fails or runs over its time.
 */

/** What came of [askOnce]. [Failed.reason] is words for the user, after `No message was generated: `. */
sealed interface OneOffAnswer {
  /** The agent's words, as it said them. */
  data class Said(val text: String) : OneOffAnswer

  data class Failed(val reason: String) : OneOffAnswer
}

const val ONE_OFF_NO_MODE: String = "the agent has no mode in which it asks first"
const val ONE_OFF_NOTHING: String = "the agent answered with nothing"
const val ONE_OFF_NO_FOLDER: String = "no empty folder could be made for it"
const val ONE_OFF_NOT_STARTED: String = "the agent could not be started"
const val ONE_OFF_AGENT_FAILED: String = "the agent failed"
const val ONE_OFF_LEFT_MODE: String = "the agent left the mode it was asked in"

/** The most of an answer that is kept. A commit message is far shorter. */
private const val ANSWER_MAX = 64 * 1024

/** How long the agent's processes are given to end after the close, before the folder is removed anyway. */
private const val END_WAIT_MS = 5_000L

/** `60 s`, `0.4 s`: a time limit for the user. */
fun limitWords(limitMs: Long): String =
  if (limitMs % 1000 == 0L) "${limitMs / 1000} s" else String.format(Locale.ROOT, "%.1f s", limitMs / 1000.0)

/** `the agent did not answer in 60 s` for a limit of a minute. */
fun noAnswerIn(limitMs: Long): String = "the agent did not answer in ${limitWords(limitMs)}"

/**
 * The agent's own mode the one-off session runs in: Plan, else Supervised; null when it has neither. An agent the
 * user added is known by the modes its session offers ([info]).
 */
internal fun askingMode(agent: AgentDefinition, info: SessionInfo): String? =
  if (agent.learnsModes) info.modeIds.firstOrNull { it == "plan" } ?: customModeIds(info.modeIds)[PermissionMode.SUPERVISED]
  else agent.modeIds[PermissionMode.PLAN] ?: agent.modeIds[PermissionMode.SUPERVISED]

/**
 * Asks [agent] [prompt] once, in a session of its own, and gives its answer; at most [limitMs] from the start of
 * the agent to the end of its answer. The folder the session works in is made empty under [tempRoot] and removed
 * afterwards. Never throws but for the caller's own cancellation. Not for the UI thread.
 */
suspend fun askOnce(
  agent: AgentDefinition, prompt: String, limitMs: Long = 60_000, tempRoot: Path = Path.of(System.getProperty("java.io.tmpdir")),
): OneOffAnswer = withContext(Dispatchers.IO) {
  // An update of the agent's program is waited for, and is no part of the limit. None begins before the agent of this request has ended.
  val pass = AGENT_GATE.enter(gateId(agent.id), GateUse.ONE_OFF) ?: return@withContext OneOffAnswer.Failed(ONE_OFF_NOT_STARTED)
  val run = Run()
  try {
    askOnce(run, agent, prompt, limitMs, tempRoot)
  }
  finally {
    pass.leave(run.ended)
  }
}

private suspend fun askOnce(run: Run, agent: AgentDefinition, prompt: String, limitMs: Long, tempRoot: Path): OneOffAnswer {
  val folder = try {
    Files.createTempDirectory(tempRoot, "j3-ask-", *j3.ownerOnly(tempRoot, folder = true))
  }
  catch (_: Exception) {
    return OneOffAnswer.Failed(ONE_OFF_NO_FOLDER)
  }
  val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
  return try {
    withTimeoutOrNull(limitMs) { run.ask(agent, prompt, folder, scope) } ?: OneOffAnswer.Failed(noAnswerIn(limitMs))
  }
  catch (e: CancellationException) {
    throw e
  }
  catch (e: Exception) {
    // What the agent said is not passed on: it can name the account.
    OneOffAnswer.Failed(ONE_OFF_NOT_STARTED)
  }
  finally {
    withContext(NonCancellable) {
      run.end()
      scope.cancel()
      removeTree(folder)
    }
  }
}

/** One run of [askOnce]: the connection, while there is one, and whether its turn is still open. */
private class Run {
  @Volatile private var connection: AgentConnection? = null
  @Volatile private var turnOpen = false

  /** The end of the processes of the agent; null when it has none. */
  val ended: java.util.concurrent.CompletableFuture<j3.agents.AgentEnd>? get() = connection?.ended

  suspend fun ask(agent: AgentDefinition, prompt: String, folder: Path, scope: CoroutineScope): OneOffAnswer {
    val connection = agent.connect(scope)
    this.connection = connection
    val info = connection.start(folder)
    val mode = askingMode(agent, info) ?: return OneOffAnswer.Failed(ONE_OFF_NO_MODE)
    if (!connection.selectMode(mode)) return OneOffAnswer.Failed(ONE_OFF_NO_MODE)
    val text = StringBuilder()
    var answer: OneOffAnswer? = null
    turnOpen = true
    connection.prompt(prompt).takeWhile { event ->
      when (event) {
        is AgentEvent.MessageChunk -> if (text.length < ANSWER_MAX) text.append(event.text, 0, minOf(event.text.length, ANSWER_MAX - text.length))
        // Cancelled: the agent is told that nobody answered.
        is AgentEvent.PermissionAsked -> connection.deliverPermission(event.requestId, null)
        is AgentEvent.QuestionAsked -> connection.deliverQuestion(event.requestId, null)
        // A session that left the mode it was put in is not trusted to change nothing.
        is AgentEvent.ModeChanged -> if (event.modeId != mode) answer = OneOffAnswer.Failed(ONE_OFF_LEFT_MODE)
        is AgentEvent.TurnEnded -> {
          turnOpen = false
          answer = when {
            event.reason != "end_turn" -> OneOffAnswer.Failed("the agent stopped (${shownLine(event.reason.take(40))})")
            text.isBlank() -> OneOffAnswer.Failed(ONE_OFF_NOTHING)
            else -> OneOffAnswer.Said(text.toString())
          }
        }
        is AgentEvent.Failed -> {
          turnOpen = false
          answer = OneOffAnswer.Failed(ONE_OFF_AGENT_FAILED)
        }
        else -> {}
      }
      answer == null
    }.collect {}
    return answer ?: OneOffAnswer.Failed(ONE_OFF_NOTHING)
  }

  /** Stops a turn that is still open, closes the connection, and waits a while for the agent's processes to end. */
  suspend fun end() {
    val connection = connection ?: return
    if (turnOpen) try { withTimeoutOrNull(END_WAIT_MS) { connection.cancel() } } catch (_: Exception) {}
    try { connection.close() } catch (_: Exception) {}
    try { connection.ended?.let { ended -> withTimeoutOrNull(END_WAIT_MS) { ended.said() } } } catch (_: Exception) {}
  }
}

/** Removes [folder] and what is in it; a link is removed, never followed. */
private fun removeTree(folder: Path) {
  try {
    if (j3.agents.ON_WINDOWS) return j3.disk.deleteWhole(folder)
    Files.walk(folder).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.deleteIfExists(it) } } }
  }
  catch (_: Exception) {
  }
}
