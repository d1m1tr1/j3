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
    // A server can write anything before the colon: what names a credential there is cut like any line of git.
    return CloneProgress(safeLine(phase), percent, size)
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

  /**
   * Presses or releases `Start after clone` in the tab of the thread [by]. Only while the clone runs: after it is
   * done or failed there is nothing to wait for. A press makes [by] the one that starts. A release counts only from
   * the tab that owns the press.
   */
  fun setStartAfter(folder: String, on: Boolean, by: String? = null) = change(folder) {
    when {
      it.problem != null || it.done -> it
      on -> it.copy(startAfter = true, startBy = by)
      by != null && it.startBy != null && it.startBy != by -> it
      else -> it.copy(startAfter = false, startBy = null)
    }
  }

  /** The tab of [threadId] closed: its press of `Start after clone` is taken back. The press of another tab stays. */
  fun revokeStart(folder: String, threadId: String) = change(folder.trimEnd('/')) { if (it.startBy == threadId) it.copy(startAfter = false, startBy = null) else it }

  /** Takes back every press of `Start after clone` that [threadId] made, in whichever folder. */
  fun revokeStarts(threadId: String) = _state.value.keys.toList().forEach { revokeStart(it, threadId) }

  /**
   * Whether the thread of the finished clone into [folder] is to start now: true once, for the tab that pressed,
   * when the clone is done and `Start after clone` was on. A second tab of the same folder gets false. Whether the
   * tab is still open is the caller's to hold in the same step: it asks from inside its gate.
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


/** Whether `Start after clone` is pressed in the tab of [threadId]: only the tab that owns the press shows it. */
fun startPressedIn(clone: CloneTabState, threadId: String): Boolean = clone.startAfter && clone.startBy == threadId

private val CREDENTIALS = Regex("""((?:[A-Za-z][A-Za-z0-9+.-]*:)?//)[^/\s@]+@""")
private val TOKEN = Regex("""[A-Za-z0-9_\-]{32,}""")

/** A name that says its value is a credential: `token`, `access_token`, `api_key`, `client_secret`, `Authorization`. */
private const val SECRET_NAME = """[A-Za-z0-9_.-]*(?:token|password|passwd|secret|key|authorization|credential|cookie)[A-Za-z0-9_.-]*"""
private val QUERY_VALUE = Regex("""([?&]$SECRET_NAME=)[^&\s'"]*""", RegexOption.IGNORE_CASE)
private val AUTHORIZATION = Regex("""(\bauthorization\s*[:=]\s*)(?:[A-Za-z]+\s+)?[^\s'"]+""", RegexOption.IGNORE_CASE)
/** A header whose whole value is a credential, and the quote it stands in when it is an argument. */
private val HEADER = Regex("""(['"]?)(\b(?:set-cookie|cookie|proxy-authorization|authorization)\s*:[ \t]*)([^\r\n]*)""", RegexOption.IGNORE_CASE)
/** The first quote that is not escaped. */
private val CLOSING = Regex("""^(?:[^'"\\]|\\.)*(['"])""")
/** A value in quotes after a name that says credential: to its closing quote, with what is escaped in it, or to the end of the line. */
private val QUOTED_VALUE = Regex("""(\b$SECRET_NAME["']?\s*[:=]\s*)(?:"(?:[^"\\\r\n]|\\.)*("?)|'(?:[^'\\\r\n]|\\.)*('?))""", RegexOption.IGNORE_CASE)
private val FIELD_VALUE = Regex("""(\b$SECRET_NAME["']?\s*[:=]\s*["']?)[^\s&'"]+""", RegexOption.IGNORE_CASE)
private val WORD_VALUE = Regex("""(\b(?:access_token|token|password|passwd|secret)\s+)(\S+)""", RegexOption.IGNORE_CASE)

/** What git itself says after `password` or `token`: these words are no credential and stay. */
private val ORDINARY = setOf(
  "authentication", "is", "was", "has", "have", "had", "for", "not", "required", "expired", "invalid", "or", "and", "the", "a", "an", "to", "in", "of",
  "on", "with", "that", "this", "does", "did", "could", "cannot", "can", "may", "must", "should", "will", "be", "been", "are", "were", "verification",
  "helper", "prompt", "prompts", "file", "manager", "store", "type", "mismatch", "incorrect", "wrong", "rejected", "refused", "denied", "missing",
  "changed", "at", "from", "by", "if", "when", "it", "no", "provided", "given", "supplied", "entered", "access", "based", "field", "value", "failed",
  "…",
)

/**
 * [line] with the value of each header that carries a credential cut. As an argument in quotes a header ends at its
 * closing quote, and what follows is looked at again: it can hold another header. Anywhere else it ends with its line.
 */
private fun withoutHeaders(line: String): String {
  val out = StringBuilder()
  var from = 0
  while (true) {
    val found = HEADER.find(line, from) ?: break
    val (quote, name, value) = found.destructured
    out.append(line, from, found.range.first).append(quote).append(name.trimEnd()).append(" …")
    val closing = if (quote.isEmpty()) null else CLOSING.find(value)?.takeIf { it.groupValues[1] == quote }
    // The closing quote is kept, and the search goes on after it.
    from = if (closing == null) found.range.last + 1 else found.range.last + 1 - value.length + closing.range.last
    if (from >= line.length) break
  }
  return out.append(line, from.coerceAtMost(line.length), line.length).toString()
}

/**
 * A line of git as it may be shown. Cut out: the user and password of an address; the whole value of a `Cookie`,
 * `Set-Cookie` or `Authorization` header, to the end of its line; a quoted value after a name that says credential,
 * to its closing quote; the value of a field or of a part
 * of an address's query whose name says credential (`token`, `password`, `secret`, `key`, `access_token`,
 * `authorization` and names that hold one of them), whatever its length; the word after `token`, `password` or
 * `secret` unless it is one of git's own ordinary words; and anything as long as a token. git prints the address it
 * was given in its errors, and an error may quote what a server said.
 */
fun safeLine(text: String): String = TOKEN.replace(withoutNamedSecrets(text), "…")

/**
 * A path or the name of a file as [safeLine] gives it, but a long run of plain words stays ([isPlainWords]): a name such as
 * `2026-12-25-every-agent-design.md` is as long as a token. Nothing stays of a [text] that holds the known beginning of a key.
 */
internal fun safePath(text: String): String =
  if (j3.talk.TOKEN_SHAPE.containsMatchIn(text)) safeLine(text)
  else TOKEN.replace(withoutNamedSecrets(text)) { if (isPlainWords(it.value)) it.value else "…" }

private fun withoutNamedSecrets(text: String): String {
  var line = CREDENTIALS.replace(text) { it.groupValues[1] + "…@" }
  line = QUERY_VALUE.replace(line) { it.groupValues[1] + "…" }
  line = withoutHeaders(line)
  line = AUTHORIZATION.replace(line) { it.groupValues[1] + "…" }
  line = QUOTED_VALUE.replace(line) { found ->
    val double = found.value.substring(found.groupValues[1].length).startsWith('"')
    val quote = if (double) "\"" else "'"
    found.groupValues[1] + quote + "…" + (if (double) found.groupValues[2] else found.groupValues[3])
  }
  line = FIELD_VALUE.replace(line) { it.groupValues[1] + "…" }
  line = WORD_VALUE.replace(line) { found ->
    val word = found.groupValues[2].trimEnd('.', ',', ':', ';', '!', '?', ')', '\'', '"').lowercase()
    if (word in ORDINARY) found.value else found.groupValues[1] + "…"
  }
  return line
}
