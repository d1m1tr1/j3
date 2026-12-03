package j3.dev

import j3.agents.AgentDefinition
import j3.agents.VERSION
import j3.agents.acp.ProcessAgentConnection
import j3.agents.acp.errorForLog
import j3.git.Family
import j3.git.pidsInGroup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** What became of one start of an agent. Nothing in it is the agent's own text, but a name and a version of a plain shape. */
internal class AgentStartReport(
  val started: Boolean,
  /** The agent led a process group of its own: it was started through the group launcher. */
  val grouped: Boolean,
  /** The agent's name and version when the greeting and the new session worked; null when they did not. */
  val handshake: String?,
  /** Why the start failed, in j3's words; null when it worked. */
  val failure: String?,
  /** How long the agent and what it started took to be gone after the stop; null when something still ran at the time limit. */
  val stopMs: Long?,
  /** How many processes of the agent's family still ran at the end; null when the system could not say. */
  val alive: Int?,
  /** How many processes the family had before the stop, the agent among them. */
  val family: Int = 0,
  /** How long the stop was given. */
  val limitMs: Long = STOP_LIMIT_MS,
) {
  fun line(): String =
    "started=${yesNo(started)} group-launcher=${yesNo(grouped)} handshake=[${if (failure == null) "ok: $handshake" else "failed: $failure"}] " +
    (if (!started) "nothing to stop" else if (stopMs == null) "not stopped within $limitMs ms" else "family of $family stopped in $stopMs ms") + " alive-after=${alive ?: "not verified"}"
}

private fun yesNo(value: Boolean) = if (value) "yes" else "no"

private const val START_LIMIT_MS = 50_000L
private const val STOP_LIMIT_MS = 10_000L

/** A name as programs have them. Anything else an agent calls itself is not repeated. */
private val PLAIN_NAME = Regex("[A-Za-z0-9@][A-Za-z0-9@/._-]{0,63}")

/** The failures j3 words itself. Every other message can be the agent's. */
private val OWN_FAILURES = listOf("Agent process exited (code ", "Could not start the agent: ", "Codex needs Node.js")

/**
 * Starts [agent] in [folder] the way a thread does: the same connection, greeted and given a new session. No
 * message is sent to it. Then it is closed the way a thread closes it, and what is left of it is looked for: the
 * processes seen under it while it ran, and the members of its process group.
 *
 * For tests: [afterStart] runs when the session is open, [listGroup] lists the group in place of the system, and
 * [stopLimitMs] is how long the stop is given.
 */
internal suspend fun agentStart(
  agent: AgentDefinition, folder: Path, parent: CoroutineScope,
  afterStart: suspend () -> Unit = {}, listGroup: (leader: Long) -> Set<Long>? = { pidsInGroup(it) }, stopLimitMs: Long = STOP_LIMIT_MS,
): AgentStartReport {
  val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[kotlinx.coroutines.Job]))
  var failure: String? = null
  var process: j3.agents.acp.StartedAgent? = null
  var implementation: Pair<String, String>? = null
  var members: List<ProcessHandle> = emptyList()
  var from = System.nanoTime()
  // Closed whatever happens, a cancel of this command too: the agent is never left running.
  val connection = try { agent.connect(scope) } catch (e: Throwable) { scope.cancel(); throw e }
  try {
    try {
      withTimeout(START_LIMIT_MS) { connection.start(folder, null) }
    }
    catch (_: kotlinx.coroutines.TimeoutCancellationException) {
      failure = "no session within $START_LIMIT_MS ms"
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (e: Exception) {
      failure = e.message?.takeIf { message -> e is IllegalStateException && OWN_FAILURES.any { message.startsWith(it) } } ?: errorForLog(e)
    }
    // A built-in agent has a limit on its start around its process.
    val agentProcess = ((connection as? j3.agents.StartLimit)?.delegate ?: connection) as? ProcessAgentConnection
    process = agentProcess?.started
    implementation = agentProcess?.implementation
    if (failure == null) afterStart()
    // Looked at by a family of its own: the one that stops the agent sees what it would see in a thread.
    val family = process?.let { Family(it.process, it.grouped, it.began) }
    members = withContext(Dispatchers.IO) { family?.members() }.orEmpty()
  }
  finally {
    from = System.nanoTime()
    connection.close()
    scope.cancel()
  }
  val name = implementation?.first?.takeIf { PLAIN_NAME.matches(it) } ?: "an agent"
  val version = implementation?.second?.takeIf { VERSION.matches(it) } ?: "not shown"
  val started = process
  val leader = started?.process?.pid()
  var stopMs: Long? = null
  var alive: Int? = 0
  if (started != null) {
    while (true) {
      // A list that could not be made says nothing: the group is then not known to be empty.
      val inGroup = if (started.grouped && leader != null) withContext(Dispatchers.IO) { listGroup(leader) } else emptySet()
      alive = inGroup?.let { (members.filter { it.isAlive }.map { it.pid() } + it).toSet().size }
      val took = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - from)
      if (alive == 0) {
        stopMs = took
        break
      }
      if (took >= stopLimitMs) break
      delay(50)
    }
  }
  return AgentStartReport(started != null, started?.grouped == true, if (failure == null) "$name, version $version" else null, failure, stopMs, alive, members.size, stopLimitMs)
}
