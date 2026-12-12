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
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** How long a check of an agent's models may take, its start and its close aside. */
const val MODEL_CHECK_LIMIT_MS = 20_000L

/** How long a check waits for the whole list of an agent that listed one model or none at `session/new`. */
const val MODEL_LIST_GRACE_MS = 5_000L

/** How long a check counts: the next one is due a day later, unless the agent's version changed. */
const val MODEL_CHECK_EVERY_MS = 24L * 60 * 60 * 1000

/**
 * The agents whose session with no prompt leaves no conversation in their own history, proven with the real agents
 * on 2026-12-12 (plan of part 46, step 2): Codex wrote nothing to any of its places; Claude Code wrote no transcript,
 * only the empty folder of the working folder (so the check uses one fixed folder). Only these are checked.
 */
private val CHECKED = setOf("claude", "codex")

/** The agents whose session with no prompt was seen to leave a conversation: Antigravity saves one, also after `session/close`. */
private val LEAVES_HISTORY = setOf("antigravity")

/** Whether j3 learns the models of [agentId] before its first thread, by a session with no prompt. */
fun checksModels(agentId: String): Boolean = agentId in CHECKED

/** Whether a session with no prompt of [agentId] was seen to leave a conversation in its history. */
fun checkLeavesHistory(agentId: String): Boolean = agentId in LEAVES_HISTORY

/**
 * Whether a check of an agent's models is due: never checked, a day after the [last] check, at once on a new
 * [version] of the agent, and [again] when the user asked for it. A version that cannot be read says nothing new.
 */
fun modelCheckDue(last: ModelCheckMark?, version: String?, now: Long, again: Boolean): Boolean = when {
  again || last == null -> true
  now - last.at >= MODEL_CHECK_EVERY_MS -> true
  else -> version != null && version != last.version
}

/**
 * Learns an agent's models: one session in [folder] (a handshake and `session/new`, no tools and no prompt), its
 * models, its efforts and its own model. An agent that lists one model or none is given [graceMs] more for a later
 * list. The session is closed in any case, and its end is waited for a few seconds. Null when the agent did not
 * answer within [limitMs] or failed: then j3 does not know, and what is kept stays.
 */
suspend fun checkModels(
  connect: suspend (CoroutineScope) -> AgentConnection, scope: CoroutineScope, folder: Path, limitMs: Long = MODEL_CHECK_LIMIT_MS, graceMs: Long = MODEL_LIST_GRACE_MS,
): Known? {
  var connection: AgentConnection? = null
  try {
    return withTimeoutOrNull(limitMs) {
      val made = connect(scope).also { connection = it }
      val info = made.start(folder, null) {}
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
    return null
  }
  finally {
    connection?.let { made ->
      withContext(NonCancellable + Dispatchers.IO) {
        made.close()
        try { made.ended?.get(5, java.util.concurrent.TimeUnit.SECONDS) } catch (_: Exception) {}
      }
    }
  }
}

/**
 * The checks of the agents' models (part 46): at most one per agent at a time, only for [checksModels] agents,
 * when [modelCheckDue] says so. What a check finds goes into [known] with its mark; a check that fails keeps what is
 * kept and leaves no mark, so the next request tries again. [running] holds the agents checked now. The check runs in
 * [folder], one fixed folder: an agent may note each folder it was started in. Off the UI thread.
 */
class ModelChecks(
  private val scope: CoroutineScope, private val known: KnownModels,
  /** The version of the agent's program now; it may run the program with `--version`, off the UI thread. */
  private val version: suspend (String) -> String?, private val now: () -> Long = System::currentTimeMillis,
  private val folder: () -> Path, private val check: suspend (String, Path) -> Known?,
) {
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
        val at = now()
        val agentVersion = try { version(agentId) } catch (_: Exception) { null }
        val last = try { known.lastCheck(agentId) } catch (_: Exception) { null }
        if (!modelCheckDue(last, agentVersion, at, again)) return@launch
        val place = ready(folder()) ?: return@launch
        val found = check(agentId, place) ?: return@launch
        // What the agent answered is its list now, also none: a list kept before is not offered any more.
        known.put(agentId, null, found.models, found.efforts, found.current)
        known.checked(agentId, at, agentVersion, listedNone = found.models.isEmpty())
      }
      finally {
        _running.update { it - agentId }
      }
    }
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
