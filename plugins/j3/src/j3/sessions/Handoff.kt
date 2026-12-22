package j3.sessions

import j3.threads.TranscriptItem

/** The line that begins the conversation handed to a new agent session, and the line that ends it. */
const val HANDOFF_START = "[j3: the conversation so far]"
const val HANDOFF_END = "[j3: end of the conversation so far]"

/** What the thread says where its agent starts a new session with the conversation handed over. */
const val NEW_SESSION_NOTICE = "The agent starts a new session from here; it is given the conversation above as text."

/** What a handoff says before the conversation of the thread itself. */
const val HANDOFF_HEAD = "You are in a new session and have not seen this conversation. j3 gives it to you as text. " +
                         "The files of the folder may have changed since: read them before you rely on what is said here."

/**
 * What a handoff says before the conversation of another thread, called [title]. [branch] is the branch of that
 * thread, when the folder of this one was started from it.
 */
fun continueHead(title: String, branch: String?): String =
  // One line whatever the title holds: a title is the start of a message, and a line of it must not stand by itself.
  "You are in a new session. This is the conversation of another j3 thread, “${title.replace(LINE_END, " ")}”, given to you as text." +
  (if (branch == null) "" else " Its work is on the branch ${branch.replace(LINE_END, " ")}, which this folder was started from.") +
  " The files of the folder may have changed since: read them before you rely on what is said here."

/** What the thread says under the message that the conversation of the thread called [title] went with. */
fun continuedNotice(title: String): String = "The agent was given the conversation of “$title” as text."

/** What is said when the thread called [title], whose conversation was to be handed over, is gone at Start. */
fun continueGone(title: String): String = "“$title” is no longer there, so nothing was handed over. Nothing was sent to the agent."

/** The most characters of conversation a handoff carries. */
const val HANDOFF_MAX_CHARS = 20_000

/** Everything that ends a line, for an agent as for an editor. */
private val LINE_END = Regex("\r\n|[\n\r\u000B\u000C\u0085\u2028\u2029]")

/**
 * [entry] with every line of it as a quote (`> `): whatever the conversation says, no line of it is a line of j3's
 * own, so nothing in it can end the frame or stand after it as the user's words.
 */
internal fun quoted(entry: String): String = entry.split(LINE_END).joinToString("\n") { if (it.isEmpty()) ">" else "> $it" }

/**
 * The mask of a text that is handed to an agent session: [secrets], which are those of j3's own tools, then private
 * key blocks, then what looks like a secret ([j3.talk.maskValues]), each as `…`. It is for a whole field, before
 * anything is cut from it: a part of a secret is not known as one. It finds the shapes that j3 knows, and no others.
 */
internal fun handoffMask(secrets: Collection<String>): (String) -> String =
  { text -> j3.talk.maskValues(j3.talk.maskKeyBlocks(j3.talk.withoutSecrets(text, secrets, "…"))) }

/** The end of [entry] behind `…`, as a quote of at most [room] characters, with no half of a character; null when nothing fits. */
private fun quotedEnd(entry: String, room: Int): String? {
  /** The last [take] characters as a quote, without the half of a character at their start. */
  fun made(take: Int): String? {
    var end = entry.takeLast(take)
    if (end.isNotEmpty() && end[0].isLowSurrogate()) end = end.drop(1)
    return if (end.isEmpty()) null else quoted("…$end")
  }
  // A longer end is never a shorter quote: the longest that fits is found by halving. `> ` and `…` take three.
  var low = 1
  var high = minOf(entry.length, room - 3)
  var best: String? = null
  while (low <= high) {
    val middle = (low + high) ushr 1
    val quote = made(middle)
    if (quote == null || quote.length <= room) {
      if (quote != null) best = quote
      low = middle + 1
    }
    else high = middle - 1
  }
  return best
}

/**
 * The conversation in [shown], as text for an agent session that has not seen it: the user's messages and the
 * agent's answers, in order, each line of them a quote, between [HANDOFF_START] and [HANDOFF_END]. Over [maxChars]
 * the oldest go and the text says so. Null when [shown] has no message: there is nothing to hand over.
 *
 * [shown] is the transcript as the thread shows it: without what a cut hides. [mask] takes the secrets out of each
 * whole message ([handoffMask]).
 */
fun handoffText(shown: List<TranscriptItem>, mask: (String) -> String, maxChars: Int = HANDOFF_MAX_CHARS, head: String = HANDOFF_HEAD): String? {
  // The newest are kept: they say where the work stands. No message older than the first that does not fit is read.
  val kept = ArrayDeque<String>()
  var length = 0
  var cut = false
  for (item in shown.asReversed()) {
    val entry = when (item) {
      is TranscriptItem.UserMessage -> mask(item.text).trim().takeIf { it.isNotEmpty() }?.let { "User: $it" }
      is TranscriptItem.AgentMessage -> mask(item.text).trim().takeIf { it.isNotEmpty() }?.let { "Agent: $it" }
      else -> null
    } ?: continue
    val room = maxChars - length
    val made = quoted(entry)
    if (made.length + 2 <= room) {
      kept.addFirst(made)
      length += made.length + 2
      continue
    }
    cut = true
    // The newest entry alone is too long: its end is kept, with the sign of the cut inside the cap.
    if (kept.isEmpty()) quotedEnd(entry, room)?.let { kept.addFirst(it) }
    break
  }
  if (kept.isEmpty() && !cut) return null
  return (listOf(HANDOFF_START, head) + (if (cut) listOf("(The start of the conversation is left out.)") else emptyList()) + kept + HANDOFF_END).joinToString("\n\n")
}

/** [text] as it goes to an agent that is handed [handoff] with it; [text] alone when there is nothing to hand over. */
fun withHandoff(handoff: String?, text: String): String = if (handoff == null) text else "$handoff\n\n$text"
