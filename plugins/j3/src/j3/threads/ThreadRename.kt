package j3.threads

import kotlinx.serialization.Serializable

/** Maximum length of a user-given thread name, in UTF-16 code units without splitting a surrogate pair. */
const val TITLE_MAX_CHARS: Int = 120

/**
 * A user-given thread name. [shown] is the exact [J3Thread.title] snapshot when the name was saved (so an older j3
 * that overwrites `title` causes [effectiveOwnName] to treat this as absent). [automatic] is the automatic title to
 * restore when the user clears their own name.
 */
@Serializable
data class OwnName(val shown: String, val automatic: String)

/**
 * A thread name queued to be sent to the agent's session (`session/set_title`). [text] is already masked of secrets.
 * [number] increases monotonically per thread so a late reply never clears a newer rename. [sourceTitle] is the
 * [J3Thread.title] snapshot when queued (if an older j3 changed `title`, [effectiveNameToSend] treats this as absent).
 */
@Serializable
data class NameToSend(val text: String, val number: Long, val sourceTitle: String)

/**
 * Normalizes a raw user-entered thread name: strips control characters, collapses line breaks and runs of whitespace
 * to a single space, trims ends, and caps at [TITLE_MAX_CHARS] without splitting a surrogate pair. Returns `null` when
 * blank (meaning: restore the automatic name).
 */
fun cleanTitle(raw: String): String? {
  val spaced = buildString(raw.length) {
    for (c in raw) {
      when {
        c == '\n' || c == '\r' || c == '\t' || c.isWhitespace() -> append(' ')
        c.isISOControl() -> Unit
        else -> append(c)
      }
    }
  }.replace(Regex(" +"), " ").trim()
  if (spaced.isEmpty()) return null
  if (spaced.length <= TITLE_MAX_CHARS) return spaced
  var cut = TITLE_MAX_CHARS
  if (cut > 0 && spaced[cut - 1].isHighSurrogate()) cut--
  return spaced.substring(0, cut).trimEnd()
}

/** Returns [J3Thread.ownName] when it still matches [J3Thread.title], else `null` (older j3 overwrote title). */
fun effectiveOwnName(thread: J3Thread): OwnName? = thread.ownName?.takeIf { it.shown == thread.title }

/** Returns [J3Thread.nameToSend] when it still matches [J3Thread.title], else `null`. */
fun effectiveNameToSend(thread: J3Thread): NameToSend? = thread.nameToSend?.takeIf { it.sourceTitle == thread.title }

/** The automatic title that clearing the user's own name restores. */
fun automaticNameOf(thread: J3Thread): String = effectiveOwnName(thread)?.automatic ?: thread.title

/**
 * Masks [raw] for sending to an agent session using [j3.sessions.titleWithoutSecrets]. Returns `null` if blank or
 * only ellipsis remains after masking.
 */
fun maskedSessionName(raw: String, firstPrompt: String?, secrets: Collection<String>): String? {
  val cleaned = cleanTitle(raw) ?: return null
  val masked = j3.sessions.titleWithoutSecrets(cleaned, firstPrompt, secrets).trim()
  if (masked.isEmpty() || masked.all { it == '…' || it == '.' || it.isWhitespace() }) return null
  return masked
}

/**
 * The name j3 should send to the agent's session for [thread], or `null` when nothing should be sent (reviews without
 * a user-given name, empty/placeholder `"New thread"`, threads whose first prompt is unknown/quote/attachment-only, or
 * titles that mask down to ellipsis).
 */
fun nameFor(thread: J3Thread, secrets: Collection<String> = emptyList()): String? {
  effectiveOwnName(thread)?.let { return maskedSessionName(it.shown, thread.firstPrompt, secrets) }
  if (thread.isReview) return null
  val candidate = when {
    thread.startedBy != null -> thread.title
    !thread.firstPrompt.isNullOrBlank() -> thread.title
    else -> return null
  }
  if (candidate.isBlank() || candidate == "New thread") return null
  return maskedSessionName(candidate, thread.firstPrompt, secrets)
}
