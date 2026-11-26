package j3.usage

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.util.EnvironmentUtil
import j3.agents.resolveCommand
import j3.sessions.ThreadSessions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

private val LOG = logger<AccountUsageService>()

/**
 * Asks Codex for the account's limits the way its own programs do: `codex app-server`, one question, and the process
 * is stopped. It uses the sign-in Codex already has, and no prompt is sent. Null when Codex is not there, not signed
 * in, or does not answer in time.
 */
fun readCodexLimits(env: Map<String, String>, timeoutMs: Long = 15_000): List<UsageLimit>? {
  val codex = resolveCommand("codex", env["PATH"]) ?: return null
  val builder = ProcessBuilder(codex, "app-server").redirectError(ProcessBuilder.Redirect.DISCARD)
  builder.environment().putAll(env)
  val process = try {
    builder.start()
  }
  catch (e: Exception) {
    return null
  }
  // Whatever the process started is remembered now: once the parent is gone its children can no longer be found.
  val children = process.descendants().toList()
  val reader = process.inputStream.bufferedReader()
  try {
    process.outputStream.bufferedWriter().apply {
      write("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"clientInfo":{"name":"j3","title":"j3","version":"1"}}}""" + "\n")
      write("""{"jsonrpc":"2.0","method":"initialized"}""" + "\n")
      write("""{"jsonrpc":"2.0","id":$QUESTION,"method":"account/rateLimits/read"}""" + "\n")
      flush()
    }
    // The read is on another thread so that a process that says nothing cannot hold this one past the deadline.
    val answer = java.util.concurrent.CompletableFuture.supplyAsync {
      generateSequence { runCatching { reader.readLine() }.getOrNull() }.firstOrNull { isAnswerTo(it, QUESTION) }
    }
    val line = try {
      answer.get(timeoutMs, TimeUnit.MILLISECONDS)
    }
    catch (e: Exception) {
      null
    } ?: return null
    return codexLimits(line).takeIf { it.isNotEmpty() }
  }
  catch (e: Exception) {
    return null
  }
  finally {
    val all = (children + process.descendants().toList()).distinct()
    all.forEach { it.destroy() }
    process.destroy()
    // Closing the pipes ends the reading thread whatever the process does.
    runCatching { process.outputStream.close() }
    runCatching { reader.close() }
    if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly()
    // Anything that ignored the polite request is killed, parent and children alike.
    all.filter { it.isAlive }.forEach { it.destroyForcibly() }
    process.waitFor(2, TimeUnit.SECONDS)
  }
}

private const val QUESTION = 2

/**
 * What j3 knows about each agent's account limits. Claude's come with its turns and are read from its threads;
 * Codex sends none, so it is asked now and then, whenever Codex is installed.
 */
@OptIn(FlowPreview::class)
@Service(Service.Level.APP)
class AccountUsageService(private val scope: CoroutineScope) {
  private val _usage = MutableStateFlow<List<AgentLimits>>(emptyList())
  val usage: StateFlow<List<AgentLimits>> = _usage

  @Volatile private var codex: AgentLimits? = null
  private val reading = Mutex()

  init {
    scope.launch(Dispatchers.IO) {
      // Claude's numbers change when a thread does.
      ThreadSessions.getInstance().store.revision.sample(5_000).onStart { emit(0L) }.collect { publish() }
    }
    scope.launch(Dispatchers.IO) {
      while (true) {
        refreshCodex()
        delay(CODEX_EVERY_MS)
      }
    }
  }

  /** Asks Codex again now. Does nothing when Codex is not installed. */
  suspend fun refreshCodex() {
    if (resolveCommand("codex", EnvironmentUtil.getEnvironmentMap()["PATH"]) == null) return
    reading.withLock {
      val limits = withContext(Dispatchers.IO) { readCodexLimits(EnvironmentUtil.getEnvironmentMap()) }
      val now = System.currentTimeMillis() / 1000
      if (limits != null) {
        codex = AgentLimits("Codex", limits, now)
      }
      else {
        LOG.info("j3 usage: Codex gave no limits")
        codex = afterFailedRead(codex, now)
      }
    }
    publish()
  }

  fun refresh() {
    scope.launch { refreshCodex() }
  }

  // One at a time: two publishers reading at different moments must not leave the older reading on show.
  @Synchronized
  private fun publish() {
    _usage.value = listOfNotNull(reportedLimits(ThreadSessions.getInstance().store.list(), "claude", "Claude"), codex)
  }

  companion object {
    private const val CODEX_EVERY_MS = 5 * 60_000L
    fun getInstance(): AccountUsageService = service()
  }
}
