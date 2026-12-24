package j3.agents

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.io.path.deleteRecursively

/**
 * What is known of an agent on this machine. [signedIn] is null when it was not found out. [detail] says what was
 * not found out, or what went wrong.
 */
data class AgentState(val found: Boolean, val version: String?, val signedIn: Boolean?, val detail: String)

/** [state] in one line, with the [version] of the agent's own program: `Found · signed in`, `Found · 2.1.357 · sign-in not checked`, `Not installed`. */
fun agentStateLine(state: AgentState, version: String? = null): String {
  if (!state.found) return "Not installed"
  val sign = when (state.signedIn) {
    true -> "signed in"
    false -> "not signed in"
    null -> state.detail.ifEmpty { SIGN_IN_NOT_CHECKED }
  }
  return listOfNotNull("Found", version, sign).joinToString(" · ")
}

const val SIGN_IN_NOT_CHECKED = "sign-in not checked"

/** Whether [state] is of a program that is there and did not answer the handshake as an agent does. */
fun handshakeFailed(state: AgentState): Boolean =
  state.found && (state.detail in HANDSHAKE_FAILURES || state.detail.startsWith(EXITED_BEFORE) || state.detail.startsWith(ANSWERED_ERROR))

private const val DID_NOT_ANSWER = "did not answer in time"
private const val STOPPED_ANSWERING = "stopped answering"
private const val EXITED_BEFORE = "exited before it answered"
private const val ANSWERED_ERROR = "answered with an error"
private val HANDSHAKE_FAILURES = setOf(DID_NOT_ANSWER, STOPPED_ANSWERING, "did not answer as an agent does", NO_ACP_MODE, HELP_CHECK_FAILED)

/** How the state of an agent is found out. */
sealed interface ProbeWay {
  /** The agent is part of j3: there is nothing to look for. */
  data object BuiltIn : ProbeWay

  /**
   * The agent's program is started and asked who it is. [start] finds the installed program anew, with the programs
   * that a page of the settings holds (null: the stored ones count), and gives what is started; it fails with why there
   * is nothing to start ([ProgramProblem] when the program is missing or too old). It installs and downloads nothing,
   * and it names no program that fetches what it runs (`npx`, `uvx`): a check starts only what lies on the disk, and an
   * adapter that is not there yet is fetched when a thread starts. [later] is what the user is told then: the agent is there.
   */
  class Handshake(
    val later: String, val start: suspend (held: List<j3.settings.AgentProgram>?) -> ProbeStart,
    /**
     * Whether the program that is started offers the agent protocol, asked before the handshake; null: not asked. When
     * it says no, the check is [NO_ACP_MODE]; when it gives null, its help did not answer and the check is
     * [HELP_CHECK_FAILED]. Either way the program is not started with the command.
     */
    val offers: (suspend (env: Map<String, String>, command: List<String>) -> Boolean?)? = null,
    /**
     * Optional local sign-in status check run when `initialize` lacks `agentCapabilities.auth.status` (e.g. Antigravity's
     * `agy login --status`). Returns `true` when signed in, `false` when signed out, `null` when unknown.
     */
    val status: (suspend (env: Map<String, String>, command: List<String>) -> Boolean?)? = null,
  ) : ProbeWay

  /**
   * The agent's program is looked for and never started: an agent the user added runs only for a thread.
   * [problem] says why the program cannot be started, or null when it is there.
   */
  class Program(val problem: () -> String?) : ProbeWay
}

/** What a check starts: [command] in [env]. No [command]: the agent's adapter is not on the disk yet. */
class ProbeStart(val env: Map<String, String>, val command: List<String>?)

/**
 * Finds out the state of an agent. A [look] starts nothing in its agent mode. A handshake ([probe]), which only a
 * press of the user's asks for: the program is started in an empty folder and sent the `initialize` of the agent
 * protocol and, when the agent says it answers that, `auth/status`. Nothing else is sent: no session is opened and
 * no prompt is sent.
 *
 * Looking for the program and its answers have [limitMs] together. The program and what it started are then
 * stopped, which can take a few seconds more, before [probe] returns: also when the probe is cancelled.
 *
 * Nothing the program says in its own words is kept: not what it writes beside the protocol, and not the text of
 * an error. Such words could hold a key.
 */
class AgentProbe(private val limitMs: Long = 20_000) {
  /** [held] are the located programs of a page of the settings that has not stored them: they stand in for the stored ones in this handshake alone. */
  suspend fun probe(definition: AgentDefinition, held: List<j3.settings.AgentProgram>? = null): AgentState = when (val way = definition.probe) {
    ProbeWay.BuiltIn -> AgentState(true, null, null, "part of j3")
    is ProbeWay.Handshake -> handshake(way, held)
    is ProbeWay.Program -> withContext(Dispatchers.IO) {
      val problem = way.problem()
      if (problem == null) AgentState(true, null, null, "not started until a thread uses it") else AgentState(false, null, null, problem)
    }
  }

  /**
   * What a page that opens finds out of an agent (part 20): whether its program is on the disk and accepted,
   * and whether its help names an agent mode. The program is not started in that mode: an agent's own program may
   * go online as it starts, and nobody asked for that by opening a page. The sign-in is then not checked. The
   * handshake is [probe]'s, after a press of the user's about that agent.
   */
  suspend fun look(definition: AgentDefinition, held: List<j3.settings.AgentProgram>? = null): AgentState = when (val way = definition.probe) {
    ProbeWay.BuiltIn, is ProbeWay.Program -> probe(definition, held)
    is ProbeWay.Handshake -> withContext(Dispatchers.IO) {
      // An adapter that is fetched later is no fault of the agent: its sign-in was not checked, and no more.
      looked(way, held).said?.takeIf { !it.found || it.detail != way.later } ?: AgentState(true, null, null, SIGN_IN_NOT_CHECKED)
    }
  }

  /**
   * The vendor's program of the built-in agent [agentId] ([j3.settings.cliName]; null for any other agent): the
   * program the user [located], else the first of that name on the `PATH` of [env]. A program that is there and
   * can be started is run with `--version` in an empty folder for [limitMs] at most, and of the first 4 KiB it
   * prints only a version-shaped word is kept ([j3.settings.versionIn]). A program that printed one is then run with
   * `--help` the same way, and only whether that lists an update command is kept ([offersUpdate]). It is sent nothing and opens no session.
   */
  suspend fun cli(agentId: String, env: Map<String, String>, located: String?, limitMs: Long = 5_000): j3.settings.CliInfo? = withContext(Dispatchers.IO) {
    if (j3.settings.cliName(agentId) == null) return@withContext null
    val program = when (val found = findProgram(agentId, env, located)) {
      ProgramFound.Missing -> return@withContext j3.settings.CliInfo(null, null, located = false)
      // A program that has gone, or is no executable file, is never started: the row says so.
      is ProgramFound.LocatedGone -> return@withContext j3.settings.CliInfo(found.path, null, located = true, gone = true)
      is ProgramFound.There -> found.program
    }
    val path = program.path
    val folder = Files.createTempDirectory("j3-probe")
    try {
      val own = programEnv(program, env)
      val version = printed(listOf(path, "--version"), own, folder, limitMs, CLI_OUTPUT_READ, withErrors = false)?.let { j3.settings.versionIn(it) }
      // Asked only of a program that answered with its version. A help that failed or did not come in time lists
      // nothing: no button, never a guessed command.
      val updates = version != null && offersUpdate(printed(listOf(path, "--help"), own, folder, limitMs, HELP_READ, withErrors = true))
      j3.settings.CliInfo(path, version, program.located, updates, program = program)
    }
    finally {
      @OptIn(kotlin.io.path.ExperimentalPathApi::class)
      try { folder.deleteRecursively() } catch (_: Exception) {}
    }
  }

  /**
   * The version of the vendor's program of [agentId], found as [cli] finds it: run with `--version` alone, for
   * [limitMs] at most. Null for an agent with no such program, for one that is not there or cannot be started, and
   * for one that printed no version in time.
   */
  suspend fun version(agentId: String, env: Map<String, String>, located: String?, limitMs: Long = 5_000): String? = withContext(Dispatchers.IO) {
    val name = j3.settings.cliName(agentId) ?: return@withContext null
    val path = located ?: resolveCommand(name, env["PATH"] ?: System.getenv("PATH")) ?: return@withContext null
    if (j3.settings.programProblem(path) != null) return@withContext null
    versionOf(path, env, limitMs)
  }

  /** What the program at [path] says its version is, run with `--version` alone for [limitMs] at most; null for none. */
  suspend fun versionOf(path: String, env: Map<String, String>, limitMs: Long = 5_000): String? = withContext(Dispatchers.IO) {
    val folder = Files.createTempDirectory("j3-probe")
    try {
      printed(listOf(path, "--version"), env, folder, limitMs, CLI_OUTPUT_READ, withErrors = false)?.let { j3.settings.versionIn(it) }
    }
    finally {
      @OptIn(kotlin.io.path.ExperimentalPathApi::class)
      try { folder.deleteRecursively() } catch (_: Exception) {}
    }
  }

  /**
   * What `<agent's program> models` prints, run as [version] runs `--version`: no session, no prompt, [limitMs] at
   * most, 64 KiB at most. Its errors are not read. Null for an agent with no such program, for one that is not
   * there or cannot be started, for one that did not end in time, for one that did not end with 0, and for an output
   * longer than 64 KiB: the list of a failed run, or a part of the list, is not the list.
   */
  suspend fun modelsOf(agentId: String, env: Map<String, String>, located: String?, limitMs: Long = MODEL_CHECK_LIMIT_MS): String? =
    listedBy(agentId, listOf("models"), env, located, limitMs, whole = true)

  /**
   * What `<agent's program> conversations list` prints, run as [modelsOf] runs `models`, and null as for [modelsOf].
   * Only the dev command of issue #51 reads it, to compare the conversations of Antigravity before and after `agy models`.
   */
  suspend fun conversationsOf(agentId: String, env: Map<String, String>, located: String?, limitMs: Long = MODEL_CHECK_LIMIT_MS): String? =
    listedBy(agentId, listOf("conversations", "list"), env, located, limitMs, whole = true)

  /**
   * What the agent's program prints with [args], as [modelsOf] says. With [whole], also null when the output is longer
   * than 64 KiB or the program did not end with 0.
   */
  private suspend fun listedBy(agentId: String, args: List<String>, env: Map<String, String>, located: String?, limitMs: Long, whole: Boolean = false): String? = withContext(Dispatchers.IO) {
    val name = j3.settings.cliName(agentId) ?: return@withContext null
    val path = located ?: resolveCommand(name, env["PATH"] ?: System.getenv("PATH")) ?: return@withContext null
    if (j3.settings.programProblem(path) != null) return@withContext null
    val folder = Files.createTempDirectory("j3-probe")
    try {
      printed(listOf(path) + args, env, folder, limitMs, HELP_READ, withErrors = false, whole = whole)
    }
    finally {
      @OptIn(kotlin.io.path.ExperimentalPathApi::class)
      try { folder.deleteRecursively() } catch (_: Exception) {}
    }
  }

  /**
   * What [helpArgv] of [command] prints (`agy acp --help`, `gemini --help`), its errors with it (a usage often goes there), as [cli] runs `--version`: in an
   * empty folder, sent nothing, for [limitMs] at most, the first 64 KiB. Only [offersAcp] reads it; nothing of it is
   * kept or logged. Null for a program that did not start or did not answer in time.
   */
  suspend fun helpOf(command: List<String>, env: Map<String, String>, limitMs: Long = 5_000): String? = withContext(Dispatchers.IO) {
    if (command.isEmpty() || j3.settings.programProblem(command.first()) != null) return@withContext null
    val folder = Files.createTempDirectory("j3-probe")
    try {
      printed(helpArgv(command), env, folder, limitMs, HELP_READ, withErrors = true)
    }
    finally {
      @OptIn(kotlin.io.path.ExperimentalPathApi::class)
      try { folder.deleteRecursively() } catch (_: Exception) {}
    }
  }

  /**
   * What [argv] prints, the first [read] bytes in whole words; null for a program that did not start and for one that
   * did not answer in [limitMs]. With [whole], also null when it printed more than [read] bytes, or did not end with 0
   * within the same [limitMs]. A cancellation of the caller stops the program at once.
   */
  private suspend fun printed(argv: List<String>, env: Map<String, String>, folder: Path, limitMs: Long, read: Int, withErrors: Boolean, whole: Boolean = false): String? {
    val (launch, grouped) = j3.git.inOwnGroup(argv)
    val builder = ProcessBuilder(launch).directory(folder.toFile())
    if (withErrors) builder.redirectErrorStream(true) else builder.redirectError(ProcessBuilder.Redirect.DISCARD)
    builder.environment().putAll(env)
    val process = try {
      builder.start()
    }
    catch (_: IOException) {
      return null
    }
    val family = j3.git.Family(process, grouped, process.info().startInstant().orElse(null))
    // Nothing is sent to it: its input ends at once.
    try { process.outputStream.close() } catch (_: IOException) {}
    // What the program starts is noted while it runs, as in the handshake: once it has ended, nothing says whose a process is.
    val watching = java.util.concurrent.atomic.AtomicBoolean(true)
    val watcher = thread(isDaemon = true, name = "j3-probe-family") {
      var pause = FIRST_LOOK_MS
      try {
        while (watching.get() && process.isAlive) {
          family.members()
          Thread.sleep(pause)
          pause = minOf(pause * 2, LOOK_MAX_MS)
        }
      }
      catch (_: InterruptedException) {
      }
    }
    val output = java.util.concurrent.atomic.AtomicReference<String?>(null)
    val over = java.util.concurrent.atomic.AtomicBoolean(false)
    val reader = thread(isDaemon = true, name = "j3-probe-version") {
      try {
        // The first bytes and one byte more, which says whether the output went on.
        val bytes = process.inputStream.readNBytes(read + 1)
        over.set(bytes.size > read)
        output.set(j3.settings.wholeWords(bytes, read))
      }
      catch (_: IOException) {
      }
    }
    var inTime = false
    var end = AgentEnd(unsure = true)
    val until = System.nanoTime() + limitMs * 1_000_000
    val job = currentCoroutineContext().job
    try {
      while (reader.isAlive && job.isActive && System.nanoTime() < until) reader.join(minOf(CANCEL_LOOK_MS, (until - System.nanoTime()) / 1_000_000 + 1))
      inTime = !reader.isAlive && job.isActive
      // With [whole], the end of the program is in the same limit as its output: an end that comes later is no answer.
      // Its exit value is read before it is stopped below.
      if (inTime && whole) {
        val left = maxOf(0L, until - System.nanoTime())
        inTime = !over.get() && process.waitFor(left, java.util.concurrent.TimeUnit.NANOSECONDS) && process.exitValue() == 0
      }
    }
    catch (_: InterruptedException) {
      Thread.currentThread().interrupt()
    }
    finally {
      // The program and what it started are stopped in any case: it may print and go on, or have ended and left something.
      family.members()
      watching.set(false)
      watcher.interrupt()
      stop(family)
      // What the program left in its group when it ended by itself: only what was seen while it ran, or began with it.
      val group = family.killGroup()
      end = endOf(family, group)
    }
    // An update waits for it.
    trackEnd(CompletableFuture.completedFuture(end))
    currentCoroutineContext().ensureActive()
    // What a program printed after its time was up, as it was stopped, is no answer.
    return if (inTime) output.get() else null
  }

  /** What is left of [family] after its stop. Its [group] says so for what the program left behind; null when that was not listed. */
  private fun endOf(family: j3.git.Family, group: j3.git.GroupEnd? = null): AgentEnd {
    val left = (family.held() + group?.left.orEmpty() + family.process.toHandle()).distinctBy { it.pid() }.filter { it.isAlive }
    return AgentEnd(left, unsure = group != null && family.leadsGroup && !(group.empty || group.whole))
  }

  /** What is found of [way]'s program without starting it in its agent mode: what is wrong with it ([said]), or the [command] a handshake starts. */
  private class Looked(val said: AgentState?, val command: List<String> = emptyList(), val env: Map<String, String> = emptyMap())

  /**
   * Looks for the program of [way] on the disk and asks its help whether it has an agent mode ([ProbeWay.Handshake.offers]):
   * nothing is started in that mode, nothing is fetched and no session is opened.
   */
  private suspend fun looked(way: ProbeWay.Handshake, held: List<j3.settings.AgentProgram>?): Looked {
    val start = try {
      withTimeoutOrNull(limitMs) { way.start(held) } ?: return Looked(AgentState(false, null, null, "was not found in time"))
    }
    catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    }
    catch (e: Exception) {
      return Looked(AgentState(false, null, null, e.message ?: "could not be checked"))
    }
    val (env, command) = start.env to start.command
    if (command.isNullOrEmpty()) return Looked(AgentState(true, null, null, way.later))
    val offered = if (way.offers == null) true else try { way.offers.invoke(env, command) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
    // A help that did not answer says nothing of an ACP mode: the check failed, and no update is said to add one.
    if (offered == null) return Looked(AgentState(true, null, null, HELP_CHECK_FAILED))
    if (!offered) return Looked(AgentState(true, null, null, NO_ACP_MODE))
    return Looked(null, command, env)
  }

  /**
   * Runs a local sign-in status command (such as `agy login --status`) in an empty folder with stdout/stderr discarded
   * and stdin closed. Returns `true` for exit 0, `false` for exit 1, and `null` for timeout, other exit codes, or error.
   * Nothing printed by the program is kept or logged.
   */
  suspend fun statusOf(argv: List<String>, env: Map<String, String>, limitMs: Long = 5_000): Boolean? = withContext(Dispatchers.IO) {
    if (argv.isEmpty() || j3.settings.programProblem(argv.first()) != null) return@withContext null
    val folder = Files.createTempDirectory("j3-probe")
    val job = currentCoroutineContext().job
    var end = AgentEnd(unsure = true)
    val ended = try {
      runInOwnGroup(
        argv = argv,
        env = env,
        folder = folder,
        discardOutput = true,
        threadName = "j3-probe-status-family",
        onEnd = { end = it },
      ) { process ->
        val until = System.nanoTime() + limitMs * 1_000_000
        while (process.isAlive && job.isActive && System.nanoTime() < until) {
          process.waitFor(minOf(CANCEL_LOOK_MS, ((until - System.nanoTime()) / 1_000_000).coerceAtLeast(1)), TimeUnit.MILLISECONDS)
        }
        if (!process.isAlive && job.isActive) process.exitValue() else null
      }
    }
    finally {
      @OptIn(kotlin.io.path.ExperimentalPathApi::class)
      try { folder.deleteRecursively() } catch (_: Exception) {}
    }
    trackEnd(CompletableFuture.completedFuture(end))
    currentCoroutineContext().ensureActive()
    when (ended) {
      0 -> true
      1 -> false
      else -> null
    }
  }

  private suspend fun handshake(way: ProbeWay.Handshake, held: List<j3.settings.AgentProgram>?): AgentState = withContext(Dispatchers.IO) {
    val until = System.nanoTime() + limitMs * 1_000_000
    val found = looked(way, held)
    found.said?.let { return@withContext it }
    val (command, env) = found.command to found.env
    val folder = Files.createTempDirectory("j3-probe")
    try {
      val state = ask(command, env, folder, until)
      if (state.found && state.signedIn == null && state.detail == SIGN_IN_NOT_CHECKED && way.status != null) {
        val left = ((until - System.nanoTime()) / 1_000_000).coerceAtLeast(1)
        val signed = try {
          withTimeoutOrNull(minOf(left, 5_000L)) { way.status.invoke(env, command) }
        }
        catch (e: kotlinx.coroutines.CancellationException) {
          throw e
        }
        catch (_: Exception) {
          null
        }
        if (signed != null) return@withContext state.copy(signedIn = signed, detail = "")
      }
      state
    }
    finally {
      // With what the program left in it. A link in it is removed, not followed.
      @OptIn(kotlin.io.path.ExperimentalPathApi::class)
      try { folder.deleteRecursively() } catch (_: Exception) {}
    }
  }

  private suspend fun ask(command: List<String>, env: Map<String, String>, folder: Path, until: Long): AgentState {
    // What the program says beside the protocol is not read.
    val program = command.first()
    // Asked first: the launcher below starts in any case, and a program that cannot be started would look like one that exited.
    val file = if ('/' in program) program else resolveCommand(program, env["PATH"] ?: System.getenv("PATH"))
    if (file == null || !Files.exists(Path.of(file))) return AgentState(false, null, null, "Could not start the agent: $program was not found.")
    if (!Files.isRegularFile(Path.of(file)) || !Files.isExecutable(Path.of(file))) return AgentState(false, null, null, "Could not start the agent: the system did not start it.")
    // In a process group of its own: the group holds what the program started, also a helper that is no longer its descendant.
    val (launch, grouped) = j3.git.inOwnGroup(command)
    val builder = ProcessBuilder(launch).directory(folder.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD)
    builder.environment().putAll(env)
    val process = try {
      builder.start()
    }
    catch (e: IOException) {
      val why = if (!Files.exists(Path.of(program))) "$program was not found." else "the system did not start it."
      return AgentState(false, null, null, "Could not start the agent: $why")
    }
    // Asked now: a process that has ended does not say when it began.
    val family = j3.git.Family(process, grouped, process.info().startInstant().orElse(null))
    var reader: Thread? = null
    // What the program starts is noted while it runs: once it has ended, nothing says whose a process is.
    val watching = java.util.concurrent.atomic.AtomicBoolean(true)
    val watcher = thread(isDaemon = true, name = "j3-probe-family") {
      var pause = FIRST_LOOK_MS
      try {
        while (watching.get() && process.isAlive) {
          family.members()
          Thread.sleep(pause)
          pause = minOf(pause * 2, LOOK_MAX_MS)
        }
      }
      catch (_: InterruptedException) {
      }
    }
    try {
      val answer = CompletableDeferred<JsonObject?>()
      val status = CompletableDeferred<JsonObject?>()
      /** The program wrote more than an agent writes in a handshake, or a line longer than an answer is. */
      val tooMuch = java.util.concurrent.atomic.AtomicBoolean()
      // On a thread of its own: a read of a pipe is not given up when a coroutine is cancelled. It ends when the program does.
      reader = thread(isDaemon = true, name = "j3-probe-stdout") {
        try {
          val lines = BoundedLines(process.inputStream, MAX_LINE_BYTES, MAX_BYTES, MAX_LINES)
          fun ask(id: Int, request: String): JsonObject? {
            process.outputStream.write((request + "\n").toByteArray())
            process.outputStream.flush()
            while (true) answerIn(lines.next() ?: return null, id)?.let { return it }
          }
          val first = ask(1, INITIALIZE)
          tooMuch.set(lines.gaveUp)
          answer.complete(first)
          // Asked only of an agent that said it answers this.
          if (first != null && tellsSignIn(first)) status.complete(ask(2, AUTH_STATUS))
        }
        catch (_: IOException) {
        }
        answer.complete(null)
        status.complete(null)
      }
      fun left() = ((until - System.nanoTime()) / 1_000_000).coerceAtLeast(1)
      val message = withTimeoutOrNull(left()) { Result.success(answer.await()) }?.getOrNull()
      if (message == null) {
        if (!answer.isCompleted) return AgentState(true, null, null, DID_NOT_ANSWER)
        if (tooMuch.get()) return AgentState(true, null, null, NOT_AN_AGENT)
        // The program stopped talking: its exit code tells how, when it comes at once.
        val code = withContext(NonCancellable) { if (process.waitFor(EXIT_NOTICED_MS, TimeUnit.MILLISECONDS)) process.exitValue() else null }
        return AgentState(true, null, null, if (code == null) STOPPED_ANSWERING else "$EXITED_BEFORE (code $code)")
      }
      // What is left of the time is for the sign-in. Without an answer the agent is there all the same.
      val signIn = withTimeoutOrNull(left()) { status.await() }
      return stateOf(message, signIn)
    }
    finally {
      watching.set(false)
      watcher.interrupt()
      watcher.join(EXIT_NOTICED_MS)
      stop(family)
      withContext(NonCancellable) { trackEnd(CompletableFuture.completedFuture(endOf(family))) }
      // Its pipe is closed now: the read ends.
      reader?.join(EXIT_NOTICED_MS)
    }
  }

  /**
   * Stops the program and what it started, and waits until they are gone, for a few seconds at most.
   *
   * The program is killed and not asked to stop: a program that is asked can start a helper on its way out, and
   * once the program has ended nothing says whose such a helper is. What it started goes first, while the program
   * still leads its group and the group can be listed. A helper that left the group is not found, and neither is
   * one of a program that ended before it was looked at once.
   */
  private fun stop(family: j3.git.Family) = stopFamily(family)

  private companion object {
    /** How much of what a program prints for `--version` is read. */
    const val CLI_OUTPUT_READ = 4_096

    /** How much of what a program prints for `--help` is read. */
    const val HELP_READ = 65_536

    const val FIRST_LOOK_MS = 5L
    const val LOOK_MAX_MS = 200L
    const val EXIT_NOTICED_MS = 1_000L

    /** How often a wait for what a program prints asks whether its caller is still there. */
    const val CANCEL_LOOK_MS = 50L
    const val MAX_LINE_BYTES = 1_000_000
    const val MAX_BYTES = 4_000_000L
    const val MAX_LINES = 2_000

    /** Asks whether the user is signed in. It opens no session. */
    const val AUTH_STATUS = """{"jsonrpc":"2.0","id":2,"method":"auth/status","params":{}}"""

    /** The first message of the agent protocol. j3 announces nothing it can do: the answer is all that is wanted. */
    const val INITIALIZE = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":1,"clientCapabilities":{}}}"""
  }
}

private const val FAMILY_STOP_ROUNDS = 3
private const val FAMILY_STOP_LIMIT_MS = 1_500L
private const val FAMILY_FIRST_LOOK_MS = 5L
private const val FAMILY_LOOK_MAX_MS = 200L

internal fun stopFamily(family: j3.git.Family) {
  val process = family.process
  val leader = process.toHandle()
  val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(FAMILY_STOP_LIMIT_MS)
  rounds@ for (round in 1..FAMILY_STOP_ROUNDS) {
    if (!process.isAlive) break
    val started = family.members().filter { it != leader && it.isAlive }
    if (started.isEmpty()) break
    for (handle in started) handle.destroyForcibly()
    for (handle in started) {
      val left = until - System.nanoTime()
      if (left <= 0) break@rounds
      try {
        handle.onExit().get(left, TimeUnit.NANOSECONDS)
      }
      catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        break@rounds
      }
      catch (_: Exception) {
      }
    }
  }
  j3.git.killAndWait(family)
  try { process.outputStream.close() } catch (_: IOException) {}
}

internal fun endOfFamily(family: j3.git.Family, group: j3.git.GroupEnd? = null): AgentEnd {
  val left = (family.held() + group?.left.orEmpty() + family.process.toHandle()).distinctBy { it.pid() }.filter { it.isAlive }
  return AgentEnd(left, unsure = group != null && family.leadsGroup && !(group.empty || group.whole))
}

/**
 * Starts [argv] in [folder] inside its own process group with a watcher thread tracking descendants while it runs,
 * closes stdin unless [writes], discards stderr, and optionally discards stdout ([discardOutput]). Always stops the full process group
 * and reports any surviving or uncertain processes to [onEnd].
 */
internal fun <T> runInOwnGroup(
  argv: List<String>,
  env: Map<String, String>,
  folder: Path,
  discardOutput: Boolean,
  threadName: String,
  onEnd: (AgentEnd) -> Unit = {},
  /** [body] writes to the program: its input stays open. */
  writes: Boolean = false,
  body: (Process) -> T?,
): T? {
  val (launch, grouped) = j3.git.inOwnGroup(argv)
  val builder = ProcessBuilder(launch).directory(folder.toFile())
    .redirectError(ProcessBuilder.Redirect.DISCARD)
  if (discardOutput) builder.redirectOutput(ProcessBuilder.Redirect.DISCARD)
  builder.environment().putAll(env)
  val process = try {
    builder.start()
  }
  catch (_: IOException) {
    onEnd(AgentEnd())
    return null
  }
  val family = j3.git.Family(process, grouped, process.info().startInstant().orElse(null))
  if (!writes) try { process.outputStream.close() } catch (_: IOException) {}
  val watching = java.util.concurrent.atomic.AtomicBoolean(true)
  val watcher = thread(isDaemon = true, name = threadName) {
    var pause = FAMILY_FIRST_LOOK_MS
    try {
      while (watching.get() && process.isAlive) {
        family.members()
        Thread.sleep(pause)
        pause = minOf(pause * 2, FAMILY_LOOK_MAX_MS)
      }
    }
    catch (_: InterruptedException) {
    }
  }
  return try {
    body(process)
  }
  catch (_: InterruptedException) {
    Thread.currentThread().interrupt()
    null
  }
  finally {
    // A thread that was interrupted cannot wait: the end of the program would not be seen, and an update held back for it.
    val interrupted = Thread.interrupted()
    family.members()
    watching.set(false)
    watcher.interrupt()
    stopFamily(family)
    val group = family.killGroup()
    onEnd(endOfFamily(family, group))
    runCatching { process.inputStream.close() }
    if (interrupted) Thread.currentThread().interrupt()
  }
}

/**
 * The lines of [input], one at a time, without keeping more than one. After a line longer than [maxLine] bytes,
 * [maxTotal] bytes in all, or [maxLines] lines, there are no more lines and [gaveUp] is true.
 */
internal class BoundedLines(input: java.io.InputStream, private val maxLine: Int, private val maxTotal: Long, private val maxLines: Int) {
  private val input = input.buffered()
  private var total = 0L
  private var lines = 0
  var gaveUp = false
    private set

  fun next(): String? {
    if (gaveUp) return null
    if (++lines > maxLines) {
      gaveUp = true
      return null
    }
    val line = java.io.ByteArrayOutputStream()
    while (true) {
      val byte = input.read()
      if (byte < 0) return if (line.size() == 0) null else line.toString(Charsets.UTF_8)
      if (byte == '\n'.code) return line.toString(Charsets.UTF_8)
      if (line.size() >= maxLine || ++total > maxTotal) {
        gaveUp = true
        return null
      }
      line.write(byte)
    }
  }
}

private const val NOT_AN_AGENT = "did not answer as an agent does"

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
    // The code and not the words: the words are the program's own.
    val code = (error["code"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()
    return AgentState(true, null, null, ANSWERED_ERROR + if (code == null) "" else " (code $code)")
  }
  val result = answer["result"] as? JsonObject
  if (result == null || "protocolVersion" !in result) return AgentState(true, null, null, NOT_AN_AGENT)
  val version = ((result["agentInfo"] as? JsonObject)?.get("version") as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { VERSION.matches(it) }
  val signedIn = when (((signIn?.get("result") as? JsonObject)?.get("state") as? JsonPrimitive)?.takeIf { it.isString }?.content) {
    "authenticated" -> true
    "unauthenticated" -> false
    else -> null
  }
  return AgentState(true, version, signedIn, if (signedIn == null) SIGN_IN_NOT_CHECKED else "")
}

/**
 * What a version looks like: up to four numbers with dots between them, and after them at most a short word in
 * small letters with a number, as in `2.12.1-beta.3`. Anything else is not shown: a word alone could be a key.
 */
internal val VERSION = Regex("\\d{1,6}(\\.\\d{1,6}){0,3}(-[a-z]{1,12}(\\.\\d{1,4})?)?")
