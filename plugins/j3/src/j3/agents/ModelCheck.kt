package j3.agents

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** How long one attempt of a check of an agent's models may take (the options call, or the session), its close aside. */
const val MODEL_CHECK_LIMIT_MS = 20_000L

/** How long a check waits for the whole list of an agent that listed one model or none at `session/new`. */
const val MODEL_LIST_GRACE_MS = 5_000L

/** How long a check counts: the next one is due a day later, unless the agent's version changed. */
const val MODEL_CHECK_EVERY_MS = 24L * 60 * 60 * 1000

/** When a list is shorter than the rows seen in this run, the next check is due this much later. */
const val MODEL_RELIST_SHORT_MS = 5 * 60 * 1000L

/**
 * The agents whose session with no prompt leaves no conversation in their own history, proven with the real agents
 * on 2026-12-12 (plan of part 46, step 2): Codex wrote nothing to any of its places; Claude Code wrote no transcript,
 * only the empty folder of the working folder (so the check uses one fixed folder). Only these are checked.
 * Antigravity is checked by `agy models`, never by a session: its session leaves a conversation.
 */
private val CHECKED = setOf("claude", "codex", "antigravity")

/** The agents whose models come from a list command of their own program, not from a session. */
private val LISTED_BY_COMMAND = setOf("antigravity")

/** The agents whose session with no prompt was seen to leave a conversation: Antigravity saves one, also after `session/close`. */
private val LEAVES_HISTORY = setOf("antigravity")

/** Whether j3 learns the models of [agentId] before its first thread: by a session with no prompt, or by its list command. */
fun checksModels(agentId: String): Boolean = agentId in CHECKED

/** Whether j3 learns the models of [agentId] by the list command of its program (`agy models`), and never by a session. */
fun listsModelsByCommand(agentId: String): Boolean = agentId in LISTED_BY_COMMAND

/** Whether a session with no prompt of [agentId] was seen to leave a conversation in its history. */
fun checkLeavesHistory(agentId: String): Boolean = agentId in LEAVES_HISTORY

/**
 * Whether a check of an agent's models is due: never checked, a day after the [last] check, at once on a new
 * [version] of the agent or of the [adapter] that j3 starts it through, and [again] when the user asked for it. The
 * adapter can hold a program of its own, and that one lists the models. A version that is not known says nothing new.
 * A check is also due from [relistAt] on: the time set after a short list.
 */
fun modelCheckDue(last: ModelCheckMark?, version: String?, now: Long, again: Boolean, relistAt: Long? = null, adapter: String? = null): Boolean = when {
  again || last == null -> true
  now - last.at >= MODEL_CHECK_EVERY_MS -> true
  relistAt != null && now >= relistAt -> true
  adapter != null && adapter != last.adapter -> true
  else -> version != null && version != last.version
}

/** The `_meta` of a Claude Code check: the user's hooks do not run in it. */
private val CLAUDE_CHECK_META: JsonObject = buildJsonObject {
  putJsonObject("claudeCode") { putJsonObject("options") { putJsonObject("settings") { put("disableAllHooks", true) } } }
}

/** What a check of [agentId] sends as `_meta`: for Claude Code, its hooks off; null for any other agent. */
fun modelCheckMeta(agentId: String): JsonObject? = if (agentId == "claude") CLAUDE_CHECK_META else null

/** The result word of a check's log line for an options call that did not answer within the limit. */
private const val OPTIONS_TIMED_OUT = "timed out"

/**
 * Learns an agent's models. First it asks the agent for its session options in [folder] (a handshake and
 * `session/options`, no session). When the agent does not list models that way, it opens one session in [folder] (a
 * handshake and `session/new`, no tools and no prompt) and reads its models, its efforts and its own model. An agent
 * that lists one model or none at `session/new` is given [graceMs] more for a later list. Both ways send [meta] as
 * `_meta`. Each connection is closed in any case, and its end is waited for a few seconds.
 *
 * Null when j3 does not know: an attempt did not answer within [limitMs], or it failed. An options call that does
 * not answer in time, or that cannot start the agent, ends the check: the session way is not tried. [said] gets one line per
 * attempt, with the way, the result and the time; it holds no model name, path or agent words.
 */
suspend fun checkModels(
  connect: suspend (CoroutineScope) -> AgentConnection, scope: CoroutineScope, folder: Path, meta: JsonObject? = null,
  limitMs: Long = MODEL_CHECK_LIMIT_MS, graceMs: Long = MODEL_LIST_GRACE_MS, said: (String) -> Unit = {},
): Known? {
  val optionsBegan = System.nanoTime()
  // Null when the call did not answer in time or threw: then the check ends. A second start of the same program would fail too.
  val options = try {
    connected(connect, scope, limitMs) { made -> made.sessionOptions(folder, meta) }
      .also { if (it == null) said("way=options result=$OPTIONS_TIMED_OUT ms=${msSince(optionsBegan)}") }
  }
  catch (_: CancellationException) {
    // Only the caller's own cancellation goes on; any other is a failed call.
    currentCoroutineContext().ensureActive()
    said("way=options result=$OPTIONS_ERROR ms=${msSince(optionsBegan)}")
    null
  }
  catch (_: Exception) {
    said("way=options result=$OPTIONS_ERROR ms=${msSince(optionsBegan)}")
    null
  } ?: return null
  when (options) {
    is SessionOptions.Listed -> {
      said("way=options result=listed ms=${msSince(optionsBegan)}")
      return Known(options.models, options.efforts, options.current)
    }
    // Not learned is not "no models": the session way is asked.
    is SessionOptions.NotLearned -> said("way=options result=${options.why} ms=${msSince(optionsBegan)}")
  }
  val sessionBegan = System.nanoTime()
  val known = try {
    connected(connect, scope, limitMs) { made ->
      val info = made.startForCheck(folder, meta)
      var models = info.models
      var efforts = info.efforts
      var current = info.currentModelId
      if (models.size <= 1) {
        withTimeoutOrNull(graceMs) { made.modelAnnouncements.first { it.models != null && it.models.size > models.size } }?.let { later ->
          models = later.models ?: models
          efforts = later.efforts ?: efforts
          current = later.currentModelId ?: current
        }
      }
      Known(models, efforts, current)
    }
  }
  catch (e: CancellationException) {
    throw e
  }
  catch (_: Exception) {
    null
  }
  said("way=session result=${if (known != null) "listed" else "failed"} ms=${msSince(sessionBegan)}")
  return known
}

/**
 * Makes a new connection and runs [use] on it, both within [limitMs]; null when they took longer. Then it closes the
 * connection and waits a few seconds for its end, in any case. The close and the wait are not in the limit: an
 * answer that came in time is kept. A failure of [connect] or [use] goes to the caller.
 */
private suspend fun <T : Any> connected(connect: suspend (CoroutineScope) -> AgentConnection, scope: CoroutineScope, limitMs: Long, use: suspend (AgentConnection) -> T): T? {
  var connection: AgentConnection? = null
  try {
    return withTimeoutOrNull(limitMs) { use(connect(scope).also { connection = it }) }
  }
  finally {
    connection?.let { made ->
      withContext(NonCancellable + Dispatchers.IO) {
        made.close()
        // Told also when it does not end in that time: no update begins before it has.
        trackEnd(made.ended)
        try { made.ended?.get(5, java.util.concurrent.TimeUnit.SECONDS) } catch (_: Exception) {}
      }
    }
  }
}

private fun msSince(began: Long): Long = (System.nanoTime() - began) / 1_000_000

/**
 * The checks of the agents' models (part 46): at most one per agent at a time, only for [checksModels] agents,
 * when [modelCheckDue] says so. What a check finds goes into [known] with its mark; a check that fails keeps what is
 * kept and leaves no mark, so the next request tries again. [running] holds the agents checked now. The check runs in
 * [folder], one fixed folder: an agent may note each folder it was started in. Off the UI thread.
 *
 * An agent of [listsModelsByCommand] is checked by [list] alone, and never by [check]. A list with no row is not
 * learned. A list of models of which the file can keep none is not learned either, by either way; only a list of no
 * model is a list of none. A list shorter than the rows seen in this run makes the next check due [MODEL_RELIST_SHORT_MS] later.
 */
class ModelChecks(
  private val scope: CoroutineScope, private val known: KnownModels,
  /** The version of the agent's program now; it may run the program with `--version`, off the UI thread. */
  private val version: suspend (String) -> String?, private val now: () -> Long = System::currentTimeMillis,
  private val folder: () -> Path, private val check: suspend (String, Path) -> Known?,
  /** The rows of the agent's list command; null when it did not answer. It may run the program, off the UI thread. */
  private val list: suspend (String) -> List<ModelChoice>? = { null },
  /** The version of the adapter that j3 starts the agent through; null when there is none. */
  private val adapter: (String) -> String? = { null },
  /** An update of the agent cuts a check off, and the check runs again after it. */
  private val gate: AgentGate = AGENT_GATE,
  /** Whether the adapter of the agent is on the disk; true for an agent that has none. It can read the disk, off the UI thread. */
  private val adapterThere: (String) -> Boolean = { true },
  /** False for an agent whose adapter is part of j3: its list never waits for a download. */
  private val adapterFetched: (String) -> Boolean = { true },
) {
  /** Per agent: the time from which a check is due again, after a short list. In memory only, for this run. */
  private val relistAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

  private val _running = MutableStateFlow<Set<String>>(emptySet())

  /** The agents whose models are checked now, by id. */
  val running: StateFlow<Set<String>> = _running

  private val lock = Any()

  /** Checks the models of [agentId] when that is due, or at once with [again]. The job of the check; null when none starts. */
  fun request(agentId: String, again: Boolean = false): Job? {
    if (!checksModels(agentId)) return null
    synchronized(lock) {
      if (agentId in _running.value) return null
      _running.update { it + agentId }
    }
    return scope.launch(Dispatchers.IO) {
      try {
        gate.check(gateId(agentId)) { run(agentId, again) }
      }
      finally {
        _running.update { it - agentId }
      }
    }
  }

  /** As [request], once the check of [agentId] that runs now has ended: it can have begun before the adapter was there. */
  fun requestAfter(agentId: String): Job = scope.launch {
    _running.first { agentId !in it }
    request(agentId)?.join()
  }

  /** Whether the list that was checked with [mark] came from another adapter than the one that j3 fetches for [agentId]. */
  fun isOfOtherAdapter(agentId: String, mark: ModelCheckMark?): Boolean = mark != null && adapterFetched(agentId) && adapter(agentId).let { it != null && it != mark.adapter }

  /** Whether the list of [mark] is an older one that waits for the adapter of [agentId] to come. Off the UI thread. */
  fun waitsForAdapter(agentId: String, mark: ModelCheckMark?): Boolean = isOfOtherAdapter(agentId, mark) && !adapterThere(agentId)

  private suspend fun run(agentId: String, again: Boolean) {
    val at = now()
    val agentVersion = try { version(agentId) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    val last = try { known.lastCheck(agentId) } catch (_: Exception) { null }
    val adapterVersion = adapter(agentId)
    if (!modelCheckDue(last, agentVersion, at, again, relistAt[agentId], adapterVersion)) return
    if (listsModelsByCommand(agentId)) {
      listed(agentId, at, agentVersion)
      return
    }
    // A check downloads no adapter: it runs when the adapter came ([requestAfter]), and leaves no mark now.
    if (!adapterThere(agentId)) return
    val place = ready(folder()) ?: return
    val found = check(agentId, place) ?: return
    // Models that the file cannot keep are no models: a list of only such models is not learned. Only a list of none is none.
    if (found.models.isNotEmpty() && known.keepable(found.models).isEmpty()) return
    // What the agent answered is its list now, also none: a list kept before is not offered any more.
    known.put(agentId, null, found.models, found.efforts, found.current)
    known.checked(agentId, at, agentVersion, listedNone = found.models.isEmpty(), adapter = adapterVersion)
  }

  /**
   * Checks [agentId] by its list command. No row that can be kept, or no answer, is not learned: what is kept stays,
   * and no mark is written. Rows are kept with the efforts and the agent's own model of before, and the check is marked.
   */
  private suspend fun listed(agentId: String, at: Long, agentVersion: String?) {
    val rows = try {
      list(agentId)
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (_: Exception) {
      null
    }
    // Rows that the file cannot keep are no rows: an answer of only such rows is not learned.
    val keepable = known.keepable(rows.orEmpty())
    if (keepable.isEmpty()) return
    val shorter = known.putListed(agentId, keepable)
    known.checked(agentId, at, agentVersion, listedNone = false)
    if (shorter) relistAt[agentId] = at + MODEL_RELIST_SHORT_MS else relistAt.remove(agentId)
  }

  /** [place] as a folder of its own, made when it is not there; null when something else stands there, a link too. */
  private fun ready(place: Path): Path? = try {
    if (!Files.exists(place, LinkOption.NOFOLLOW_LINKS)) Files.createDirectories(place)
    place.takeIf { Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }
  }
  catch (_: Exception) {
    null
  }
}
