package j3.agents

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * What is known of an agent on this machine. [signedIn] is null when it was not found out. [detail] says what was
 * not found out, or what went wrong.
 */
data class AgentState(val found: Boolean, val version: String?, val signedIn: Boolean?, val detail: String)

/** [state] in one line: `Found · signed in`, `adapter 0.112.0 · sign-in not checked`, `Not installed`. */
fun agentStateLine(state: AgentState): String {
  if (!state.found) return "Not installed"
  val sign = when (state.signedIn) {
    true -> "signed in"
    false -> "not signed in"
    null -> state.detail.ifEmpty { SIGN_IN_NOT_CHECKED }
  }
  return "${state.version?.let { "adapter $it" } ?: "Found"} · $sign"
}

const val SIGN_IN_NOT_CHECKED = "sign-in not checked"

/** How the state of an agent is found out. */
sealed interface ProbeWay {
  /** The agent is part of j3: there is nothing to look for. */
  data object BuiltIn : ProbeWay

  /**
   * The agent's program is started and asked who it is. [command] gives the program and its arguments in the
   * environment [env], or null when the agent is not on this machine. It installs and downloads nothing.
   * [missing] is what the user is told then.
   */
  class Handshake(val env: () -> Map<String, String>, val missing: String, val command: suspend (env: Map<String, String>) -> List<String>?) : ProbeWay
}

/**
 * Finds out the state of an agent. For an agent with a program: the program is started in an empty folder and sent
 * the `initialize` of the agent protocol and, when the agent says it answers that, `auth/status`. Nothing else is
 * sent: no session is opened and no prompt is sent. The program
 * and what it started are stopped before [probe] returns, also when the probe is cancelled or the program does
 * not answer in [limitMs].
 */
class AgentProbe(private val limitMs: Long = 20_000) {
  suspend fun probe(definition: AgentDefinition): AgentState = when (val way = definition.probe) {
    ProbeWay.BuiltIn -> AgentState(true, null, null, "part of j3")
    is ProbeWay.Handshake -> handshake(way)
  }

  private suspend fun handshake(way: ProbeWay.Handshake): AgentState = withContext(Dispatchers.IO) {
    val env = way.env()
    val command = try {
      way.command(env)
    }
    catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    }
    catch (e: Exception) {
      return@withContext AgentState(false, null, null, e.message ?: way.missing)
    }
    if (command.isNullOrEmpty()) return@withContext AgentState(false, null, null, way.missing)
    val folder = Files.createTempDirectory("j3-probe")
    try {
      ask(command, env, folder)
    }
    finally {
      try { Files.deleteIfExists(folder) } catch (_: IOException) {}
    }
  }

  private suspend fun ask(command: List<String>, env: Map<String, String>, folder: Path): AgentState {
    val builder = ProcessBuilder(command).directory(folder.toFile())
    builder.environment().putAll(env)
    val process = try {
      builder.start()
    }
    catch (e: IOException) {
      val program = command.first()
      val why = if (!Files.exists(Path.of(program))) "$program was not found." else e.message
      return AgentState(false, null, null, "Could not start the agent: $why")
    }
    // What the program says beside the protocol: its first line is kept for the user, the rest is read and dropped.
    val said = CompletableDeferred<String>()
    val listening = thread(isDaemon = true, name = "j3-probe-stderr") {
      try {
        process.errorStream.bufferedReader().useLines { lines ->
          for (line in lines) if (!said.isCompleted && line.isNotBlank()) said.complete(clean(line))
        }
      }
      catch (_: IOException) {
      }
      said.complete("")
    }
    val answer = CompletableDeferred<JsonObject?>()
    val status = CompletableDeferred<JsonObject?>()
    // On a thread of its own: a read of a pipe is not given up when a coroutine is cancelled. It ends when the program does.
    thread(isDaemon = true, name = "j3-probe-stdout") {
      try {
        val lines = process.inputStream.bufferedReader().lineSequence().take(MAX_LINES).iterator()
        fun ask(id: Int, request: String): JsonObject? {
          process.outputStream.write((request + "\n").toByteArray())
          process.outputStream.flush()
          while (lines.hasNext()) answerIn(lines.next(), id)?.let { return it }
          return null
        }
        val first = ask(1, INITIALIZE)
        answer.complete(first)
        // Asked only of an agent that said it answers this.
        if (first != null && tellsSignIn(first)) status.complete(ask(2, AUTH_STATUS))
      }
      catch (_: IOException) {
      }
      answer.complete(null)
      status.complete(null)
    }
    try {
      val until = System.nanoTime() + limitMs * 1_000_000
      val message = withTimeoutOrNull(limitMs) { Result.success(answer.await()) }?.getOrNull()
      if (message == null) {
        if (!answer.isCompleted) return AgentState(true, null, null, "did not answer in time")
        // The program stopped talking: its exit code and what it said tell why, when they come at once.
        val code = withContext(NonCancellable) { if (process.waitFor(EXIT_NOTICED_MS, TimeUnit.MILLISECONDS)) process.exitValue() else null }
        val words = withTimeoutOrNull(EXIT_NOTICED_MS) { said.await() }.orEmpty()
        val how = if (code == null) "stopped answering" else "exited before it answered (code $code)"
        return AgentState(true, null, null, if (words.isEmpty()) how else "$how: $words")
      }
      // What is left of the time is for the sign-in. Without an answer the agent is there all the same.
      val signIn = withTimeoutOrNull(((until - System.nanoTime()) / 1_000_000).coerceAtLeast(1)) { status.await() }
      return stateOf(message, signIn)
    }
    finally {
      stop(process)
      listening.join(EXIT_NOTICED_MS)
    }
  }

  /** Stops the program and what it started, and waits until they are gone. */
  private fun stop(process: Process) {
    val children = process.descendants().toList()
    try { process.outputStream.close() } catch (_: IOException) {}
    for (child in children) child.destroy()
    process.destroy()
    if (!process.waitFor(STOP_GRACE_MS, TimeUnit.MILLISECONDS)) process.destroyForcibly()
    for (child in children) if (child.isAlive) child.destroyForcibly()
    process.waitFor(STOP_GRACE_MS, TimeUnit.MILLISECONDS)
  }

  private companion object {
    const val STOP_GRACE_MS = 2_000L
    const val EXIT_NOTICED_MS = 1_000L
    const val MAX_LINES = 2_000

    /** The first message of the agent protocol. j3 announces nothing it can do: the answer is all that is wanted. */
    /** Asks whether the user is signed in. It opens no session. */
    const val AUTH_STATUS = """{"jsonrpc":"2.0","id":2,"method":"auth/status","params":{}}"""

    const val INITIALIZE = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":1,"clientCapabilities":{}}}"""
  }
}

/** [line] as the answer to the request number [to] of a probe; null for anything else an agent's program may print. */
internal fun answerIn(line: String, to: Int = 1): JsonObject? {
  val message = try { Json.parseToJsonElement(line) as? JsonObject } catch (_: Exception) { null } ?: return null
  val id = (message["id"] as? JsonPrimitive)?.content
  if (id != to.toString() || "method" in message) return null
  return message.takeIf { it["result"] is JsonObject || it["error"] is JsonObject }
}

/** Whether the agent that gave [answer] to `initialize` says it can be asked for its sign-in: `agentCapabilities.auth.status`. */
internal fun tellsSignIn(answer: JsonObject): Boolean {
  val auth = ((answer["result"] as? JsonObject)?.get("agentCapabilities") as? JsonObject)?.get("auth") as? JsonObject
  return when (val status = auth?.get("status")) {
    is JsonObject -> true
    is JsonPrimitive -> !status.isString && status.content == "true"
    else -> false
  }
}

/**
 * What an agent's [answer] to `initialize` says of it, and its answer [signIn] to `auth/status` when it gave one.
 * The Codex adapter answers `{"state": ...}` (seen 2026-11-27: `unknown` before a session is open). Only the two
 * states that say it plainly are taken as an answer.
 */
internal fun stateOf(answer: JsonObject, signIn: JsonObject? = null): AgentState {
  val error = answer["error"] as? JsonObject
  if (error != null) {
    val why = (error["message"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
    return AgentState(true, null, null, "answered with an error" + if (why.isBlank()) "" else ": ${clean(why)}")
  }
  val result = answer["result"] as? JsonObject
  val version = ((result?.get("agentInfo") as? JsonObject)?.get("version") as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { clean(it).take(40) }?.ifEmpty { null }
  val signedIn = when (((signIn?.get("result") as? JsonObject)?.get("state") as? JsonPrimitive)?.takeIf { it.isString }?.content) {
    "authenticated" -> true
    "unauthenticated" -> false
    else -> null
  }
  return AgentState(true, version, signedIn, if (signedIn == null) SIGN_IN_NOT_CHECKED else "")
}

/** One line of an agent's own words, short and without characters that are not shown. */
private fun clean(text: String): String =
  text.trim().take(200).map { if (it.isISOControl() || it.category == CharCategory.FORMAT) ' ' else it }.joinToString("").trim()
