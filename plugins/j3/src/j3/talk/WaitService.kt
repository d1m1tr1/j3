package j3.talk

import j3.threads.DurableKind
import j3.threads.DurableMessage
import j3.threads.ThreadStore
import j3.threads.scheduleDurableMessage
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.util.UUID

internal const val TOOL_WAIT_FOR = "wait_for"
internal const val TOOL_STOP_WAITING = "stop_waiting"
internal val waitToolNames = setOf(TOOL_WAIT_FOR, TOOL_STOP_WAITING)

internal const val MAX_WAITS_PER_THREAD = 3
internal const val WAIT_MINUTES_DEFAULT = 60
internal const val WAIT_MINUTES_MIN = 1
internal const val WAIT_MINUTES_MAX = 1_440
internal const val POLL_RUN_CHECKS_MS = 30_000L
internal const val POLL_RELEASE_MS = 60_000L
internal const val POLL_BACKOFF_MAX_MS = 300_000L
internal const val MAX_FAILED_NAMES = 10

/** A shorter time without a look is not said as `j3 was closed`. */
private const val CLOSED_FROM_MS = 60_000L

@Serializable
enum class WaitKind {
  RUN, CHECKS, RELEASE;

  companion object {
    fun parse(raw: String?): WaitKind? = when (raw?.lowercase()) {
      "run" -> RUN
      "checks" -> CHECKS
      "release" -> RELEASE
      else -> null
    }
  }
}

@Serializable
enum class WaitOutcome {
  PASSED, FAILED, CANCELLED, NEW_COMMIT, RERUN, TIMED_OUT, NOT_KNOWN, STOPPED,
}

@Serializable
data class ThreadWait(
  val id: String,
  val kind: WaitKind,
  val targetId: String,
  val repo: String,
  val boundTo: String,
  val startedAt: Long,
  val endsAt: Long,
  val outcome: WaitOutcome? = null,
  val url: String? = null,
  val failedNames: List<String> = emptyList(),
  val messageId: String? = null,
  val lastErrorAt: Long? = null,
  val sourceKey: String? = null,
  /** What GitHub calls it: the file of a run (`release.yml`). Null: [targetId] names it. */
  val name: String? = null,
  /** When it ended, or j3 stopped waiting. */
  val endedAt: Long? = null,
  /** Of a run or checks that failed: how many jobs or checks failed, of how many. Null: not known. */
  val failedCount: Int? = null,
  val total: Int? = null,
  /** When j3 last looked at it, and for how long j3 was closed since the wait began. */
  val checkedAt: Long? = null,
  val closedMs: Long = 0,
  /** It ended while j3 was closed. */
  val whileClosed: Boolean = false,
)

sealed interface WaitProbe {
  data class StillRunning(val boundTo: String, val url: String? = null, val name: String? = null) : WaitProbe
  data class Completed(
    val outcome: WaitOutcome, val url: String? = null, val failedNames: List<String> = emptyList(), val failedCount: Int? = null, val total: Int? = null, val name: String? = null,
  ) : WaitProbe
  data class Changed(val outcome: WaitOutcome, val url: String? = null) : WaitProbe
  data object NetworkError : WaitProbe
  data class AuthLost(val reason: String) : WaitProbe
  data class Deleted(val reason: String) : WaitProbe
}

/** Polling interval for [kind], doubling on each consecutive failure up to [POLL_BACKOFF_MAX_MS] (5 minutes). */
fun nextPollDelayMs(kind: WaitKind, consecutiveFailures: Int): Long {
  val base = if (kind == WaitKind.RELEASE) POLL_RELEASE_MS else POLL_RUN_CHECKS_MS
  var delay = base
  repeat(consecutiveFailures.coerceIn(0, 10)) {
    delay = (delay * 2).coerceAtMost(POLL_BACKOFF_MAX_MS)
  }
  return delay
}

private fun maskedLine(text: String): String = j3.projects.safeLine(maskSecrets(maskBearer(withoutSecrets(text, emptyList()))))

/**
 * What the agent is told of the end of [wait]: what it waited for, how it ended and after how long, the link, and the names of the jobs or
 * checks that failed, which GitHub gave. [reason]: why it is not known.
 */
private fun formatWaitOutcomeMessage(wait: ThreadWait, endedAt: Long, reason: String? = null): String = buildString {
  append("[j3: wait ${wait.id}]\n")
  append(maskedLine(waitEndWords(wait.copy(endedAt = wait.endedAt ?: endedAt))))
  if (!reason.isNullOrBlank()) append(" ${maskedLine(reason)}")
  if (!wait.url.isNullOrBlank()) append("\nLink: ${maskedLine(wait.url)}")
  if (wait.failedNames.isNotEmpty()) append("\nFailed, as GitHub names them: ").append(wait.failedNames.take(MAX_FAILED_NAMES).joinToString(", ", transform = ::maskedLine))
}

private val SAFE_TARGET_ID = Regex("^[A-Za-z0-9._-]{1,128}$")

/** Start a new wait or deduplicate an existing active wait for the same target. */
internal fun waitForCall(
  store: ThreadStore,
  threadId: String,
  args: JsonObject,
  repo: String?,
  probe: (repo: String, kind: WaitKind, targetId: String, boundTo: String?) -> WaitProbe,
  now: Long,
  sourceKey: String? = null,
  valid: () -> Boolean,
): JsonObject {
  fun err(msg: String) = toolResult(msg, true)
  if (!valid()) return err("Waiting is unavailable for this thread or turn.")
  val thread = store.get(threadId) ?: return err("Waiting is unavailable for this thread or turn.")
  if (thread.isReview) return err("Review threads cannot wait for GitHub.")
  if (repo.isNullOrBlank()) return err("This project has no GitHub repository on origin.")
  if (args.keys.any { it !in setOf("kind", "id", "minutes") }) return err("Supply kind, id and optional minutes.")
  val kind = WaitKind.parse((args["kind"] as? JsonPrimitive)?.takeIf { it.isString }?.content)
    ?: return err("Supply kind as run, checks or release.")
  val targetId = (args["id"] as? JsonPrimitive)?.takeIf { it.isString && SAFE_TARGET_ID.matches(it.content) }?.content
    ?: return err("Supply a valid run id, pull request number or release tag.")
  val minutes = if ("minutes" in args) {
    (args["minutes"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it in WAIT_MINUTES_MIN..WAIT_MINUTES_MAX }
      ?: return err("Supply minutes between $WAIT_MINUTES_MIN and $WAIT_MINUTES_MAX.")
  }
  else WAIT_MINUTES_DEFAULT

  // Deduplicate same active wait on this thread; keep its original endsAt.
  thread.waits.firstOrNull { it.outcome == null && it.kind == kind && it.targetId == targetId && it.repo == repo }?.let { existing ->
    return toolResult(buildJsonObject {
      put("waiting", true)
      put("id", existing.id)
      put("ends_at_ms", existing.endsAt)
    }.toString(), false)
  }

  val activeCount = thread.waits.count { it.outcome == null }
  if (activeCount >= MAX_WAITS_PER_THREAD) {
    return err("You can have at most $MAX_WAITS_PER_THREAD waits in one thread.")
  }

  val initial = probe(repo, kind, targetId, null)
  fun maskOut(s: String) = j3.projects.safeLine(maskSecrets(maskBearer(withoutSecrets(s, emptyList()))))
  return when (initial) {
    is WaitProbe.Completed -> toolResult(buildJsonObject {
      put("waiting", false)
      put("outcome", initial.outcome.name.lowercase())
      if (initial.url != null) put("url", maskOut(initial.url))
      if (initial.failedNames.isNotEmpty()) {
        putJsonArray("failed") { initial.failedNames.take(MAX_FAILED_NAMES).forEach { add(maskOut(it)) } }
      }
    }.toString(), false)
    is WaitProbe.Changed -> toolResult(buildJsonObject {
      put("waiting", false)
      put("outcome", initial.outcome.name.lowercase())
      if (initial.url != null) put("url", maskOut(initial.url))
    }.toString(), false)
    WaitProbe.NetworkError -> err("GitHub could not be reached. Try again later.")
    is WaitProbe.AuthLost -> err("gh is not signed in. Sign in and try again.")
    is WaitProbe.Deleted -> err(initial.reason.ifBlank { "The target could not be found on GitHub." })
    is WaitProbe.StillRunning -> {
      if (!valid()) return err("Waiting is unavailable for this thread or turn.")
      val candidate = ThreadWait(
        id = UUID.randomUUID().toString(),
        kind = kind,
        targetId = targetId,
        repo = repo,
        boundTo = initial.boundTo,
        startedAt = now,
        endsAt = now + minutes * 60_000L,
        url = initial.url,
        sourceKey = sourceKey,
        name = initial.name?.let(::maskedLine),
        checkedAt = now,
      )
      var stored: ThreadWait? = null
      var tooMany = false
      store.update(threadId) { current ->
        val existing = current.waits.firstOrNull { it.outcome == null && it.kind == kind && it.targetId == targetId && it.repo == repo }
        if (existing != null) {
          stored = existing
          return@update current
        }
        if (current.waits.count { it.outcome == null } >= MAX_WAITS_PER_THREAD) {
          tooMany = true
          return@update current
        }
        stored = candidate
        current.copy(waits = current.waits + candidate)
      }
      if (tooMany) return err("You can have at most $MAX_WAITS_PER_THREAD waits in one thread.")
      val saved = stored ?: return err("Waiting is unavailable for this thread or turn.")
      toolResult(buildJsonObject {
        put("waiting", true)
        put("id", saved.id)
        put("ends_at_ms", saved.endsAt)
      }.toString(), false)
    }
  }
}

/**
 * Ends the wait [waitId] of [threadId]. [byUser]: `Stop waiting` was pressed. Then the chat says so, and the agent hears of it with the next message.
 * An agent that stopped it itself knows. Null when there is no such wait.
 */
internal fun stopWait(store: ThreadStore, threadId: String, waitId: String, now: Long, byUser: Boolean): ThreadWait? {
  var stopped: ThreadWait? = null
  store.update(threadId) { current ->
    val target = current.waits.firstOrNull { it.id == waitId && it.outcome == null } ?: return@update current
    val msgId = "wait-${target.id}"
    val done = target.copy(outcome = WaitOutcome.STOPPED, messageId = msgId, endedAt = now)
    stopped = done
    val withWait = current.copy(waits = current.waits.map { if (it.id == waitId) done else it })
    if (!byUser) return@update withWait
    scheduleDurableMessage(withWait, DurableMessage(msgId, formatWaitOutcomeMessage(done, now), DurableKind.PASSIVE_NOTE, createdAt = now, sourceKey = done.sourceKey)).thread
  }
  stopped?.takeIf { byUser }?.let { writeWaitEnd(store, threadId, it) }
  return stopped
}

/** Writes the end of [wait] into the conversation, once: the same wait is the same line. */
private fun writeWaitEnd(store: ThreadStore, threadId: String, wait: ThreadWait) =
  store.append(threadId, j3.threads.TranscriptItem.Notice("wait-end-${wait.id}", maskedLine(waitEndWords(wait)), isError = false, waitEnd = wait))

/** `stop_waiting` of the agent. It starts no turn. */
internal fun stopWaitingCall(
  store: ThreadStore,
  threadId: String,
  args: JsonObject,
  now: Long,
): JsonObject {
  fun err(msg: String) = toolResult(msg, true)
  if (args.keys != setOf("id")) return err("Supply the id of the wait to stop.")
  val waitId = (args["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return err("Supply the id of the wait to stop.")
  val result = stopWait(store, threadId, waitId, now, byUser = false) ?: return err("No active wait with that id was found.")
  return toolResult(buildJsonObject {
    put("stopped", true)
    put("id", result.id)
  }.toString(), false)
}

/** Cancel active waits whose originating transcript key was hidden by a rewind. */
internal fun dropRewoundWaits(thread: j3.threads.J3Thread, removedKeys: Set<String>): j3.threads.J3Thread {
  if (removedKeys.isEmpty() || thread.waits.isEmpty()) return thread
  val updated = thread.waits.map { wait ->
    if (wait.sourceKey != null && wait.sourceKey in removedKeys && (wait.outcome == null || wait.messageId == null)) {
      wait.copy(outcome = wait.outcome ?: WaitOutcome.STOPPED, messageId = "wait-rewound-${wait.id}")
    }
    else {
      wait
    }
  }
  return thread.copy(waits = updated)
}

/**
 * Lifecycle-bound background poller for `wait_for`.
 * Runs ONE `gh` probe at a time, applies exponential backoff up to [POLL_BACKOFF_MAX_MS],
 * pauses cleanly when no active waits exist, and stops immediately on [close].
 */
internal class WaitPoller(
  private val store: ThreadStore,
  private val probe: (repo: String, kind: WaitKind, targetId: String, boundTo: String) -> WaitProbe,
  private val clock: () -> Long = System::currentTimeMillis,
  private val onDurableWaiting: (threadId: String) -> Unit = {},
) : AutoCloseable {
  private val executor = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { run ->
    Thread(run, "j3-wait-poller").apply { isDaemon = true }
  }
  @Volatile private var closed = false
  @Volatile private var scheduled = false
  private var consecutiveFailures = 0

  /** j3 has started: each wait is asked for once, at once, and what was stored of one that ended goes to its thread. */
  @Synchronized fun resume() {
    if (closed || scheduled) return
    scheduled = true
    executor.execute { runOnce(afterStart = true) }
  }

  @Synchronized fun wake() {
    if (closed || scheduled) return
    val hasWork = store.list().any { t ->
      t.archivedAt == null && t.waits.any { it.outcome == null || it.messageId == null }
    }
    if (!hasWork) return
    scheduled = true
    val kind = store.list().flatMap { it.waits }.firstOrNull { it.outcome == null }?.kind ?: WaitKind.RUN
    val delayMs = nextPollDelayMs(kind, consecutiveFailures)
    executor.schedule({ runOnce() }, delayMs, java.util.concurrent.TimeUnit.MILLISECONDS)
  }

  private fun runOnce(afterStart: Boolean = false) {
    if (closed) return
    val hadNetworkError = java.util.concurrent.atomic.AtomicBoolean(false)
    val notifiedThreads = LinkedHashSet<String>()
    try {
      pollWaitsOnce(store, { repo, kind, targetId, boundTo ->
        val res = probe(repo, kind, targetId, boundTo)
        if (res is WaitProbe.NetworkError) hadNetworkError.set(true)
        res
      }, clock(), afterStart)
      for (t in store.list()) {
        if (t.archivedAt == null && t.durableMessages.any { it.state == j3.threads.DurableState.WAITING && it.kind != DurableKind.PASSIVE_NOTE }) {
          notifiedThreads += t.id
        }
      }
      consecutiveFailures = if (hadNetworkError.get()) (consecutiveFailures + 1).coerceAtMost(10) else 0
    }
    catch (e: Exception) {
      com.intellij.diagnostic.rethrowControlFlowException(e)
      consecutiveFailures = (consecutiveFailures + 1).coerceAtMost(10)
    }
    finally {
      synchronized(this) { scheduled = false }
      if (!closed) {
        notifiedThreads.forEach { runCatching { onDurableWaiting(it) } }
        wake()
      }
    }
  }

  override fun close() {
    closed = true
    executor.shutdownNow()
  }
}

/** The threads that have something stored for their agent which an earlier run of j3 did not deliver, or was about to write. Reads no transcript. */
internal fun threadsWithStoredMessages(store: ThreadStore): List<String> = store.list().filter { thread ->
  thread.archivedAt == null && (j3.threads.nextDurableToDrain(thread) != null || thread.durableMessages.any { it.state == j3.threads.DurableState.WRITTEN })
}.map { it.id }

private data class ProbeKey(val repo: String, val kind: WaitKind, val targetId: String, val boundTo: String)

/**
 * Poll all active waits across threads once, sharing a single probe call per identical target.
 * Also recovers any wait whose outcome was saved before its durable message was written.
 */
internal fun pollWaitsOnce(
  store: ThreadStore,
  probe: (repo: String, kind: WaitKind, targetId: String, boundTo: String) -> WaitProbe,
  now: Long,
  /** The first look since j3 started: the time since the last look before was one in which j3 was closed. */
  afterStart: Boolean = false,
) {
  val threads = store.list()
  val cache = HashMap<ProbeKey, WaitProbe>()
  for (thread in threads) {
    if (thread.waits.none { it.outcome == null || it.messageId == null }) continue
    if (thread.archivedAt != null || thread.state == j3.threads.ThreadState.SETTLED) {
      // Settled: its waits end with it, and nobody is told.
      store.update(thread.id) { now -> if (now.archivedAt == null && now.state != j3.threads.ThreadState.SETTLED) now else now.copy(waits = now.waits.map { if (it.outcome == null) it.copy(outcome = WaitOutcome.STOPPED, messageId = "wait-${it.id}") else it }) }
      continue
    }
    var changed = false
    val updatedWaits = ArrayList<ThreadWait>(thread.waits.size)
    val toSchedule = ArrayList<DurableMessage>()
    for (wait in thread.waits) {
      // Restart recovery: outcome stored with no messageId yet.
      if (wait.outcome != null) {
        if (wait.messageId == null) {
          val msgId = "wait-${wait.id}"
          val kind = if (wait.outcome == WaitOutcome.STOPPED) DurableKind.PASSIVE_NOTE else DurableKind.AUTO_CONTINUATION
          updatedWaits += wait.copy(messageId = msgId)
          toSchedule += DurableMessage(msgId, formatWaitOutcomeMessage(wait, now), kind, createdAt = now, sourceKey = wait.sourceKey)
          changed = true
        }
        else {
          updatedWaits += wait
        }
        continue
      }

      val key = ProbeKey(wait.repo, wait.kind, wait.targetId, wait.boundTo)
      val res = cache.getOrPut(key) { probe(wait.repo, wait.kind, wait.targetId, wait.boundTo) }
      val timedOut = now >= wait.endsAt
      val away = if (afterStart) (now - (wait.checkedAt ?: now)).takeIf { it >= CLOSED_FROM_MS } ?: 0 else 0
      val looked = wait.copy(checkedAt = now, closedMs = wait.closedMs + away)
      fun ends(outcome: WaitOutcome, url: String? = null, reason: String? = null, from: ThreadWait = looked) {
        val done = from.copy(outcome = outcome, url = url ?: wait.url, messageId = "wait-${wait.id}", endedAt = now, whileClosed = away > 0)
        updatedWaits += done
        toSchedule += DurableMessage("wait-${wait.id}", formatWaitOutcomeMessage(done, now, reason), DurableKind.AUTO_CONTINUATION, createdAt = now, sourceKey = done.sourceKey)
        changed = true
      }
      when (res) {
        is WaitProbe.Completed -> ends(res.outcome, res.url, from = looked.copy(
          failedNames = res.failedNames.take(MAX_FAILED_NAMES), lastErrorAt = null, failedCount = res.failedCount, total = res.total, name = wait.name ?: res.name?.let(::maskedLine),
        ))
        is WaitProbe.Changed -> ends(res.outcome, res.url, from = looked.copy(lastErrorAt = null))
        is WaitProbe.AuthLost -> ends(WaitOutcome.NOT_KNOWN, reason = res.reason)
        is WaitProbe.Deleted -> ends(WaitOutcome.NOT_KNOWN, reason = res.reason)
        WaitProbe.NetworkError ->
          if (timedOut) ends(WaitOutcome.NOT_KNOWN, reason = "GitHub could not be reached when the wait time ended.", from = looked.copy(lastErrorAt = wait.lastErrorAt ?: now))
          else {
            // Not a look: when j3 is closed now, the time counts from the last answer.
            updatedWaits += wait.copy(lastErrorAt = wait.lastErrorAt ?: now, closedMs = looked.closedMs, checkedAt = now)
            changed = true
          }
        is WaitProbe.StillRunning ->
          if (timedOut) ends(WaitOutcome.TIMED_OUT, res.url, from = looked.copy(lastErrorAt = null))
          else {
            updatedWaits += looked.copy(lastErrorAt = null, url = res.url ?: wait.url, name = wait.name ?: res.name?.let(::maskedLine))
            changed = true
          }
      }
    }
    if (changed) {
      val byId = updatedWaits.associateBy { it.id }
      val msgByWaitId = toSchedule.associateBy { it.id.removePrefix("wait-") }
      // In the conversation first: when j3 ends in between, the next look finds the wait open and writes the same line again.
      for (each in updatedWaits) if (each.id in msgByWaitId && thread.waits.any { it.id == each.id && it.outcome == null }) writeWaitEnd(store, thread.id, each)
      // What this look found counts for a wait that nobody ended meanwhile.
      val taken = HashSet<String>()
      store.update(thread.id) { current ->
        taken.clear()
        val mergedWaits = current.waits.map { live ->
          val polled = byId[live.id] ?: return@map live
          // Never overwrite a wait that was concurrently stopped or updated while probing.
          if (live.outcome != null && live.messageId != null) live
          else if (live.outcome != null && polled.outcome != live.outcome) live
          else polled.also { taken += it.id }
        }
        var next = current.copy(waits = mergedWaits)
        for (live in mergedWaits) {
          val msg = msgByWaitId[live.id] ?: continue
          if (live.id in taken && live.messageId == msg.id) {
            next = scheduleDurableMessage(next, msg).thread
          }
        }
        next
      }
      // Stopped in this moment: the line says that when the user did it, and goes when the agent did.
      for (live in store.get(thread.id)?.waits.orEmpty()) if (live.id in msgByWaitId && live.id !in taken) {
        val byUser = store.get(thread.id)?.durableMessages?.any { it.id == live.messageId } == true
        if (byUser) writeWaitEnd(store, thread.id, live) else store.remove(thread.id, "wait-end-${live.id}")
      }
    }
  }
}
