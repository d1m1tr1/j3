package j3.usage

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import j3.agents.AGENT_GATE
import j3.agents.AgentEnd
import j3.agents.AgentGate
import j3.agents.AgentPrograms
import j3.agents.ProgramProblem
import j3.agents.gateId
import j3.sessions.ThreadSessions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import kotlin.io.path.deleteRecursively

private val LOG = logger<AccountUsageService>()

/**
 * Waits until every one of [handles] has ended, for at most [timeoutMs] in all. True when all of them have.
 * An interrupt does not end the wait with an exception: whoever calls this is cleaning up and has more to do. The
 * interrupt is put back before returning.
 */
fun awaitGone(handles: List<ProcessHandle>, timeoutMs: Long): Boolean {
  val deadline = System.nanoTime() + timeoutMs * 1_000_000
  var interrupted = Thread.interrupted()
  try {
    while (handles.any { it.isAlive }) {
      val left = deadline - System.nanoTime()
      if (left <= 0) return false
      try {
        Thread.sleep(minOf(20L, left / 1_000_000 + 1))
      }
      catch (_: InterruptedException) {
        interrupted = true
      }
    }
    return true
  }
  finally {
    if (interrupted) Thread.currentThread().interrupt()
  }
}

/** The limits of the installed Codex ([readCodexLimits]). Nothing is started when it is missing or too old. */
suspend fun installedCodexLimits(gate: AgentGate = AGENT_GATE): List<UsageLimit>? = gate.check(gateId("codex")) { track ->
  try {
    val ready = AgentPrograms.ready("codex")
    // An update cuts it off: the read is interrupted, and ends its program first.
    runInterruptible(Dispatchers.IO) { readCodexLimits(ready.program.path, ready.env, ended = { track(java.util.concurrent.CompletableFuture.completedFuture(it)) }) }
  }
  catch (_: ProgramProblem) { null }
}

/**
 * Asks the Codex at [codex] for the account's limits the way its own programs do: `codex app-server`, one question, and the process
 * is stopped. It uses the sign-in Codex already has, and no prompt is sent. Null when Codex is not there, not signed
 * in, or does not answer in time. [ended] is told what of it still runs at the end, and whether that is certain.
 */
fun readCodexLimits(codex: String, env: Map<String, String>, timeoutMs: Long = 15_000, ended: (AgentEnd) -> Unit = {},
                    /** The processes that a process started; it throws when the system does not list them. */
                    startedBy: (Process) -> List<ProcessHandle> = { it.descendants().toList() }): List<UsageLimit>? {
  val builder = ProcessBuilder(codex, "app-server").redirectError(ProcessBuilder.Redirect.DISCARD)
  builder.environment().putAll(env)
  val process = try {
    builder.start()
  }
  catch (e: Exception) {
    return null
  }
  // Whatever the process started is remembered as it is seen: once the parent is gone its children can no longer be
  // found. `codex` is a launcher that starts the real program a moment later, so one look right after the start is
  // usually too early; it is taken again after the questions are written and after the wait.
  val children = LinkedHashSet<ProcessHandle>()
  // A listing that failed can have missed one: then nobody can tell whether all have ended.
  var unsure = false
  fun remember() {
    try {
      children.addAll(startedBy(process))
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      unsure = true
    }
  }
  remember()
  val reader = process.inputStream.bufferedReader()
  try {
    process.outputStream.bufferedWriter().apply {
      write("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"clientInfo":{"name":"j3","title":"j3","version":"1"}}}""" + "\n")
      write("""{"jsonrpc":"2.0","method":"initialized"}""" + "\n")
      write("""{"jsonrpc":"2.0","id":$QUESTION,"method":"account/rateLimits/read"}""" + "\n")
      flush()
    }
    remember()
    // The read is on another thread so that a process that says nothing cannot hold this one past the deadline.
    val answer = java.util.concurrent.CompletableFuture.supplyAsync {
      generateSequence { runCatching { reader.readLine() }.getOrNull() }.firstOrNull { isAnswerTo(it, QUESTION) }
    }
    val line = try {
      answer.get(timeoutMs, TimeUnit.MILLISECONDS)
    }
    catch (e: InterruptedException) {
      // Whoever interrupted still has to hear of it; the cleanup below runs all the same and puts the flag back.
      Thread.currentThread().interrupt()
      null
    }
    catch (e: Exception) {
      null
    }
    remember()
    return line?.let { codexLimits(it) }?.takeIf { it.isNotEmpty() }
  }
  catch (e: Exception) {
    return null
  }
  finally {
    // Each step on its own: none of them may keep the next from running.
    runCatching { remember() }
    val all = children + process.toHandle()
    all.forEach { runCatching { it.destroy() } }
    // Anything that ignored the polite request is killed, parent and children alike, and waited for alike.
    if (!awaitGone(all.toList(), 2_000)) {
      all.filter { it.isAlive }.forEach { runCatching { it.destroyForcibly() } }
      awaitGone(all.toList(), 2_000)
    }
    ended(AgentEnd(all.filter { it.isAlive }, unsure))
    // Only now the pipes, and the raw ones: closing the BufferedReader can wait for ever on the thread that sits in
    // readLine() on it. With every process dead that thread sees the end of the stream by itself.
    runCatching { process.inputStream.close() }
    runCatching { process.outputStream.close() }
  }
}

private const val QUESTION = 2

/** The limits of the installed Antigravity (`agy usage --json`). Nothing is started when it is missing or too old, or when [wanted] turns false while waiting at [gate]. */
suspend fun installedAntigravityLimits(
  gate: AgentGate = AGENT_GATE,
  wanted: () -> Boolean = { true },
  read: suspend (ended: (AgentEnd) -> Unit) -> List<UsageLimit>? = { ended ->
    try {
      val ready = AgentPrograms.ready("antigravity")
      // An update cuts it off: the read is interrupted, and ends its program first.
      runInterruptible(Dispatchers.IO) { readAntigravityLimits(ready.program.path, ready.env, ended = ended) }
    }
    catch (_: ProgramProblem) { null }
  },
): List<UsageLimit>? = gate.check(gateId("antigravity")) { track ->
  if (!wanted()) return@check null
  read { track(java.util.concurrent.CompletableFuture.completedFuture(it)) }
}

/**
 * Runs `<agy> usage --json` in an empty temp folder with stderr discarded, no prompt, and no conversation entry,
 * inside its own process group watched by [j3.agents.runInOwnGroup]. Only parsed numbers for known bucket ids are kept;
 * nothing printed is logged. Returns `null` on failure/timeout, or `emptyList()` for a successful response with no values.
 */
fun readAntigravityLimits(agy: String, env: Map<String, String>, timeoutMs: Long = 15_000, ended: (AgentEnd) -> Unit = {}): List<UsageLimit>? {
  val folder = java.nio.file.Files.createTempDirectory("j3-agy-usage")
  var end = AgentEnd(unsure = true)
  return try {
    val result = j3.agents.runInOwnGroup(
      argv = listOf(agy, "usage", "--json"),
      env = env,
      folder = folder,
      discardOutput = false,
      threadName = "j3-agy-usage-family",
      onEnd = { end = it },
    ) { process ->
      val answer = java.util.concurrent.CompletableFuture.supplyAsync {
        runCatching { process.inputStream.readNBytes(256 * 1024 + 1) }.getOrNull()
      }
      val bytes = try {
        answer.get(timeoutMs, TimeUnit.MILLISECONDS)
      }
      catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        null
      }
      catch (_: Exception) {
        null
      }
      if (bytes == null || bytes.size > 256 * 1024) return@runInOwnGroup null
      val ok = runCatching { process.waitFor(2, TimeUnit.SECONDS) && process.exitValue() == 0 }.getOrDefault(false)
      if (!ok) return@runInOwnGroup null
      antigravityLimits(bytes.toString(Charsets.UTF_8))
    }
    result
  }
  finally {
    ended(end)
    @OptIn(kotlin.io.path.ExperimentalPathApi::class)
    try { folder.deleteRecursively() } catch (_: Exception) {}
  }
}

/**
 * What j3 knows about each agent's account limits. Claude's come with its turns and are read from its threads.
 * Codex sends none, so it is asked: when the user opens the popup of the bottom bar or presses its `Refresh`, and
 * every five minutes while a thread of Codex works ([askWhileWorking]). At no other time: an app that is only open
 * starts no program of Codex. What was last learned stays on show, with its age in the tooltip and in the popup.
 */
@OptIn(FlowPreview::class)
@Service(Service.Level.APP)
class AccountUsageService(private val scope: CoroutineScope) {
  private val _usage = MutableStateFlow<List<AgentLimits>>(emptyList())
  val usage: StateFlow<List<AgentLimits>> = _usage

  @Volatile private var codex: AgentLimits? = null
  @Volatile private var antigravity: AgentLimits? = null
  /** Cached off the UI thread so [j3.ui.UsagePopup] knows whether to show Antigravity without blocking the EDT. */
  @Volatile var antigravityInstalled: Boolean = false
    private set
  private val reading = Mutex()
  private val readingAntigravity = Mutex()

  init {
    scope.launch(Dispatchers.IO) {
      antigravityInstalled = runCatching { AgentPrograms.installed("antigravity").first is j3.agents.ProgramFound.There }.getOrDefault(false)
      publish()
    }
    scope.launch(Dispatchers.IO) {
      // Claude's numbers change when a thread does.
      ThreadSessions.getInstance().store.revision.sample(5_000).onStart { emit(0L) }.collect { publish() }
    }
    scope.launch(Dispatchers.IO) {
      val store = ThreadSessions.getInstance().store
      askWhileWorking(store.revision.sample(2_000).onStart { emit(0L) }.map { codexWorking(store.list()) }, CODEX_EVERY_MS, { askedAt }, System::currentTimeMillis) {
        // Asked again once it is this ask's turn: a thread that ended while another ask ran starts no program.
        refreshCodex { codexAutoAskDue(codexWorking(store.list()), askedAt, System.currentTimeMillis()) }
      }
    }
    scope.launch(Dispatchers.IO) {
      val store = ThreadSessions.getInstance().store
      askWhileWorking(store.revision.sample(2_000).onStart { emit(0L) }.map { antigravityWorking(store.list()) }, CODEX_EVERY_MS, { antigravityAskedAt }, System::currentTimeMillis) {
        refreshAntigravity(
          wanted = { codexAutoAskDue(antigravityWorking(store.list()), antigravityAskedAt, System.currentTimeMillis()) },
          // Rechecked inside the gate right before starting agy, without tripping on antigravityAskedAt.
          stillWanted = { antigravityWorking(store.list()) },
        )
      }
    }
  }

  /** When Codex was last asked, by the user or for a working thread; null for never in this run. */
  @Volatile private var askedAt: Long? = null

  /** When Antigravity was last asked, by the user or for a working thread; null for never in this run. */
  @Volatile private var antigravityAskedAt: Long? = null

  /**
   * Asks Codex again now, when [wanted] still says so once it is this ask's turn. Codex not installed is a read that
   * gave nothing: numbers read earlier are let go like after any failed read. Waiting for its turn can be cancelled;
   * an ask that has started is finished and its answer taken, whoever stopped waiting for it.
   */
  suspend fun refreshCodex(wanted: () -> Boolean = { true }) {
    reading.withLock {
      if (!wanted()) return
      askedAt = System.currentTimeMillis()
      // On the scope of the app: an ask that waits for an update ends with j3, and with nobody else.
      val ask = scope.async {
        val limits = installedCodexLimits()
        if (limits == null && codex != null) LOG.info("j3 usage: Codex gave no limits")
        codex = afterCodexRead(codex, limits, System.currentTimeMillis() / 1000)
      }
      withContext(kotlinx.coroutines.NonCancellable) { ask.await() }
    }
    publish()
  }

  /** Asks Antigravity (`agy usage --json`) again now, when [wanted] still says so once it is this ask's turn and [stillWanted] still says so inside the gate. */
  suspend fun refreshAntigravity(wanted: () -> Boolean = { true }, stillWanted: () -> Boolean = { true }) {
    readingAntigravity.withLock {
      if (!wanted()) return
      antigravityAskedAt = System.currentTimeMillis()
      var ran = false
      val ask = scope.async {
        antigravityInstalled = runCatching { AgentPrograms.installed("antigravity").first is j3.agents.ProgramFound.There }.getOrDefault(false)
        val limits = installedAntigravityLimits(wanted = { stillWanted().also { if (it) ran = true } })
        if (!ran) return@async
        if (limits == null && antigravity != null) LOG.info("j3 usage: Antigravity gave no limits")
        antigravity = afterAntigravityRead(antigravity, limits, System.currentTimeMillis() / 1000)
      }
      withContext(kotlinx.coroutines.NonCancellable) { ask.await() }
    }
    publish()
  }

  /** Asks again, off the caller's thread. The job is over when the answer, or its absence, is on show. */
  fun refresh(): Job = scope.launch {
    val c = async { refreshCodex() }
    val a = async { refreshAntigravity() }
    c.await()
    a.await()
  }

  // One at a time: two publishers reading at different moments must not leave the older reading on show.
  @Synchronized
  private fun publish() {
    _usage.value = listOfNotNull(reportedLimits(ThreadSessions.getInstance().store.list(), "claude", "Claude"), codex, antigravity)
  }

  companion object {
    fun getInstance(): AccountUsageService = service()
  }
}
