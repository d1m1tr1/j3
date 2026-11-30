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
  /** The thread whose tab pressed `Start after clone`: only that thread starts. */
  val startBy: String? = null,
)

/** What `Cancel` in the tab leaves: the prompt stays, and the line says so with Try again. */
const val CLONE_CANCELLED = "The clone was cancelled."

/**
 * The clones the tabs know of, by the folder each makes, and what is said about each. A clone that failed keeps its
 * line while another one runs. Changed from any thread.
 */
class CloneTabs {
  private val lock = Any()
  private val _state = MutableStateFlow<Map<String, CloneTabState>>(emptyMap())
  val state: StateFlow<Map<String, CloneTabState>> = _state

  /** The clone into [folder]; null when there is none to say. */
  fun of(folder: String): CloneTabState? = _state.value[folder.trimEnd('/')]

  /** A clone of [url] into [folder] begins. What was pressed for an earlier clone of the same folder stays. */
  fun begin(folder: String, url: String) = synchronized(lock) {
    val before = _state.value[folder]
    _state.value = _state.value + (folder to CloneTabState(folder, url, startAfter = before?.startAfter ?: false))
  }

  fun progress(folder: String, progress: CloneProgress) = change(folder) { if (it.problem == null && !it.done) it.copy(progress = progress) else it }

  fun done(folder: String) = change(folder) { it.copy(done = true, problem = null) }

  /** The clone failed for [reason]: the thread does not start by itself any more. */
  fun failed(folder: String, reason: String) = change(folder) { it.copy(problem = safeLine(reason), startAfter = false, progress = null) }

  /** Presses or releases `Start after clone`. Only while the clone runs: after it is done or failed there is nothing to wait for. */
  fun setStartAfter(folder: String, on: Boolean, by: String? = null) = change(folder) { if (it.problem == null && !it.done) it.copy(startAfter = on, startBy = if (on) by else null) else it }

  /**
   * Whether the thread of the finished clone into [folder] is to start now: true once, for the first tab that asks,
   * when the clone is done and `Start after clone` was on. A second tab of the same folder gets false.
   */
  fun claimStart(folder: String, threadId: String): Boolean = synchronized(lock) {
    val now = _state.value[folder] ?: return false
    if (!now.done || !now.startAfter || now.startBy != threadId) return false
    _state.value += folder to now.copy(startAfter = false)
    true
  }

  /** Nothing more to say about the clone into [folder]. */
  fun forget(folder: String) = synchronized(lock) { _state.value -= folder }

  private fun change(folder: String, how: (CloneTabState) -> CloneTabState) = synchronized(lock) {
    val now = _state.value[folder] ?: return@synchronized
    _state.value += folder to how(now)
  }
}


private val CREDENTIALS = Regex("""([A-Za-z][A-Za-z0-9+.-]*://)[^/\s@]+@""")
private val TOKEN = Regex("""[A-Za-z0-9_\-]{32,}""")

/**
 * A line of git as it may be shown: the user and password of an address are cut out, and anything as long as a token
 * is. git prints the address it was given in its errors, and an error may quote what a server said.
 */
fun safeLine(text: String): String = TOKEN.replace(CREDENTIALS.replace(text) { it.groupValues[1] + "…@" }, "…")
