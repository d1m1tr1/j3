package j3.review

import j3.agents.Attachment
import j3.agents.Message
import j3.sessions.ThreadSession

/** What [sendPending] did with the message. */
enum class Sent {
  /** There was nothing to send, or the session took nothing. */
  NOTHING,

  /** Handed to the agent for the turn it is in. What becomes of it is the session's to say. */
  STEERING,

  /** A turn started with it. */
  STARTED,

  /** It waits behind the turn that runs. */
  WAITING,
}

// Taking the pending comments and promising them to a message is one step, for every tab and every thread: two
// messages never get the same comments.
private val takeLock = Any()

/** The comments of a thread that were promised to one message: nobody else takes them until they are sent or given back. */
class TakenComments internal constructor(internal val pending: List<ReviewComment>) {
  internal val ids: List<String> get() = pending.map { it.id }
}

/**
 * Takes the comments of [threadId] that wait, and promises them to one message. With [only] it takes just the
 * comments of those ids. Hand the result to [sendTaken], or give the comments back with [giveBack]. Reads the
 * comments from disk: not for the UI thread, and not while a lock of a view is held.
 */
fun takePending(comments: ReviewComments, threadId: String, only: Set<String>? = null): TakenComments =
  // Comments already promised to a message that is on its way are not offered to this one.
  synchronized(takeLock) {
    TakenComments(comments.pending(threadId).filter { only == null || it.id in only }.also { found -> comments.reserve(found.map { it.id }) })
  }

/** The message of [taken] does not leave: its comments wait again. */
fun giveBack(comments: ReviewComments, taken: TakenComments) = comments.release(taken.ids)

/**
 * Sends [text] and [attachments] to the thread [threadId] together with its review comments that wait, as one
 * message. With [only] it takes just the comments of those ids, and leaves the others waiting. Comments alone are
 * a message; nothing at all is none.
 *
 * The comments are promised to the message before it is formatted, so no other message takes them. They are
 * deleted when the agent gets them, or at once when they are part of a waiting message, and they are handed back
 * when the turn ends before the agent got anything. With [steer] the message goes into the turn that runs;
 * else it starts a turn, or waits behind the one that runs. Reads the comments from disk: not for the UI thread
 * when [steer] is set.
 */
fun sendPending(
  session: ThreadSession, comments: ReviewComments, threadId: String, text: String, attachments: List<Attachment> = emptyList(),
  steer: Boolean = false, only: Set<String>? = null,
): Sent = sendTaken(session, comments, threadId, takePending(comments, threadId, only), text, attachments, steer)

/**
 * [sendPending] with the comments [taken] before. Reads no file. Whatever comes of it, the promise of [taken] is
 * settled here. With [later], the file work that is due at once is handed to it and not done here: the caller runs
 * it when it holds no lock.
 */
fun sendTaken(
  session: ThreadSession, comments: ReviewComments, threadId: String, taken: TakenComments, text: String, attachments: List<Attachment> = emptyList(),
  steer: Boolean = false, later: ((() -> Unit) -> Unit)? = null,
  /**
   * Called with the reason when the message was to start the thread, or an agent the user changed to, and that did
   * not start. `whole` is the
   * message with its comments in it, when they are part of it by then and kept nowhere else; null while the
   * comments wait beside it again.
   */
  notStarted: ((reason: String, whole: String?) -> Unit)? = null,
  /** What was selected in files and goes with the message; [dropped] is called when the message will never reach the agent. */
  selections: List<j3.sessions.SelectionPayload> = emptyList(),
  dropped: () -> Unit = {},
  /** The folder the thread worked in when [selections] were taken. */
  selectionsFolder: String? = null,
  /** The card whose result the message carries, and which run of it: kept with the message while it waits. */
  runCard: j3.threads.RunRef? = null,
  /** The pieces of other threads that go with the message; given back by [dropped] when it will never reach the agent. */
  quotes: List<j3.sessions.ThreadQuote> = emptyList(),
  /** [ThreadSession.changeMark] at the press: a message for an agent that the thread has no more is not taken. */
  pressedAt: Long? = null,
  /** The text is a suggestion that the user took and did not change. Not for a message that is steered. */
  take: j3.sessions.SuggestionTake? = null,
  /** What of [text] the user wrote; null when that is not known. */
  typed: String? = null,
): Sent {
  val pending = taken.pending
  if (text.isBlank() && pending.isEmpty() && attachments.isEmpty() && quotes.isEmpty()) return Sent.NOTHING
  val ids = taken.ids
  val message = Message(
    formatReview(pending, text), attachments, selections, selectionsFolder, runCard, quotes, typed = typed,
    comments = pending, rawText = text.takeIf { pending.isNotEmpty() },
  )
  // Let go once: another message can have been promised them since.
  val released = java.util.concurrent.atomic.AtomicBoolean()
  val release = { if (released.compareAndSet(false, true)) comments.release(ids) }
  // The session says whether the message is waiting or going out. Whatever happens to the file, the promise ends
  // there: a comment that could not be deleted shows up again instead of staying hidden for good.
  // Decided once, by who comes first: the comments are in the text of the message and go from the file, or the message
  // is back and they wait beside it. The file work of a message that waits can come after the message is back.
  val settled = java.util.concurrent.atomic.AtomicReference<Boolean?>(null)
  val gone = {
    if (settled.compareAndSet(null, true) || settled.get() == true) try { comments.clear(threadId, ids) } catch (_: Exception) {} finally { release() }
  }
  /** The message as it comes back to the box: whole when the comments are in it and nowhere else, else null. */
  val whole = { message.text.takeIf { pending.isNotEmpty() && !settled.compareAndSet(null, false) && settled.get() == true } }
  val back = {
    release()
    dropped()
  }
  if (steer) {
    // It reaches the agent now, or is queued.
    var refused = false
    session.steer(message, onAccepted = gone, onDropped = back, onWaiting = gone, onNotStarted = notStarted?.let { tell -> { reason -> tell(reason, whole()) } }, pressedAt = pressedAt, onRefused = { refused = true })
    if (refused) {
      back()
      return Sent.NOTHING
    }
    return Sent.STEERING
  }
  // Sent to start at once and waiting after all (stopped first, or an attachment that cannot go): the comments
  // are in its text, as for any waiting message, and are not kept beside it.
  val submitted = session.submit(message, onAccepted = gone, onDropped = back, onWaiting = gone, onNotStarted = notStarted?.let { tell -> { reason -> tell(reason, whole()) } }, pressedAt = pressedAt, take = take)
  if (submitted == null) {
    release()
    return Sent.NOTHING
  }
  // Part of a waiting message from here on. If that message is removed, the comments went with it.
  if (submitted.waiting) later?.invoke(gone) ?: gone()
  return if (submitted.waiting) Sent.WAITING else Sent.STARTED
}

/** The chip of the footer of a diff tab: how many comments wait for the next message. Null when none does. */
fun readyText(count: Int): String? = when {
  count <= 0 -> null
  count == 1 -> "1 comment ready for the next message"
  else -> "$count comments ready for the next message"
}

/** What the box of a comment says of a comment that was sent with Send now. */
fun sentNote(sent: Sent): String = when (sent) {
  Sent.STARTED, Sent.STEERING -> "Sent to the agent."
  Sent.WAITING -> "It waits behind the turn that runs, and goes to the agent after it."
  Sent.NOTHING -> "The comment was not sent. It waits for your next message."
}

/**
 * Saves a comment on [target] for the thread [threadId] and says what became of it. With [sendNow] the comment
 * then goes to the agent at once, alone ([sendPending] with this one id): the other comments that wait stay.
 * [takes] is asked after the comment is saved, and says whether the thread takes a message now. A thread that
 * takes none keeps the comment for its next message. A comment that could not be saved is never sent.
 * Writes a file and may start a turn: not for the UI thread.
 */
fun saveComment(comments: ReviewComments, threadId: String, target: CommentTarget, text: String, sendNow: Boolean, takes: () -> Boolean, session: () -> ThreadSession): String {
  val added = try {
    comments.add(threadId, target.path, target.startLine, target.endLine, target.quote, text)
  }
  catch (_: Exception) {
    return "The comment could not be saved."
  }
  if (!sendNow) return "Added. It goes to the agent with your next message."
  val sent = try {
    if (!takes()) Sent.NOTHING else sendPending(session(), comments, threadId, text = "", only = setOf(added.id))
  }
  catch (_: Exception) {
    Sent.NOTHING
  }
  return sentNote(sent)
}
