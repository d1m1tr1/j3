package j3.projects

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** How far a clone is, as git says it: the [phase] (`Receiving objects`), its [percent] and the [size] received so far. */
data class CloneProgress(val phase: String, val percent: Int?, val size: String?) {
  /** `Receiving objects · 62% · 18 MB`. */
  val text: String get() = listOfNotNull(phase, percent?.let { "$it%" }, size).joinToString(" · ")
}

private val PROGRESS = Regex("""^([A-Za-z][A-Za-z ]*?):\s+(\d{1,3})%(.*)$""")
private val SIZE = Regex("""([\d.]+) (KiB|MiB|GiB)""")

/**
 * The newest progress line in what git wrote so far ([errors]: git writes its progress to the error stream, each
 * update ended by a carriage return). Null when there is none. Only the phase, the percentage and the size are
 * taken: nothing else of what git wrote is shown.
 */
fun cloneProgress(errors: String): CloneProgress? {
  for (line in errors.split('\r', '\n').asReversed()) {
    val match = PROGRESS.matchEntire(line.trim().removePrefix("remote: ").trim()) ?: continue
    val phase = match.groupValues[1].trim()
    val percent = match.groupValues[2].toInt().coerceIn(0, 100)
    val size = SIZE.find(match.groupValues[3])?.let { "${it.groupValues[1].toDouble().let { n -> if (n >= 10) n.toInt().toString() else "%.1f".format(java.util.Locale.ROOT, n) }} ${it.groupValues[2].replace("i", "")}" }
    return CloneProgress(phase, percent, size)
  }
  return null
}

/**
 * The clone a new-thread tab is about, as the tab draws it: where it goes, how far it is, why it failed, whether the
 * thread starts by itself when it is done ([startAfter], off until pressed), and whether it is [done].
 */
data class CloneTabState(
  val folder: String, val url: String, val progress: CloneProgress? = null, val problem: String? = null, val startAfter: Boolean = false, val done: Boolean = false,
)

/** What `Cancel` in the tab leaves: the prompt stays, and the line says so with Try again. */
const val CLONE_CANCELLED = "The clone was cancelled."

/** The one clone the tabs know of, and what is said about it. Changed from any thread. */
class CloneTabs {
  private val lock = Any()
  private val _state = MutableStateFlow<CloneTabState?>(null)
  val state: StateFlow<CloneTabState?> = _state

  /** A clone of [url] into [folder] begins. What was pressed for the clone before it, if it was of the same folder, stays. */
  fun begin(folder: String, url: String) = synchronized(lock) {
    val before = _state.value?.takeIf { it.folder == folder }
    _state.value = CloneTabState(folder, url, startAfter = before?.startAfter ?: false)
  }

  fun progress(folder: String, progress: CloneProgress) = change(folder) { if (it.problem == null && !it.done) it.copy(progress = progress) else it }

  fun done(folder: String) = change(folder) { it.copy(done = true, problem = null) }

  /** The clone failed for [reason]: the thread does not start by itself any more. */
  fun failed(folder: String, reason: String) = change(folder) { it.copy(problem = reason, startAfter = false, progress = null) }

  /** Presses or releases `Start after clone`. Only while the clone runs: after it is done or failed there is nothing to wait for. */
  fun setStartAfter(folder: String, on: Boolean) = change(folder) { if (it.problem == null && !it.done) it.copy(startAfter = on) else it }

  /** The tab has taken the clone that is done: nothing more to say about it. */
  fun forget(folder: String) = synchronized(lock) { if (_state.value?.folder == folder) _state.value = null }

  private fun change(folder: String, how: (CloneTabState) -> CloneTabState) = synchronized(lock) {
    val now = _state.value ?: return@synchronized
    if (now.folder == folder) _state.value = how(now)
  }
}
