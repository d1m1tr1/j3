package j3.threads

import kotlinx.serialization.Serializable

/** How many turns in a row go without a word of the user, whatever woke the thread, before j3 holds the next for `Continue`. */
const val AUTO_CONTINUE_LIMIT = 10

@Serializable
enum class DurableState {
  WRITTEN,
  WAITING,
  HANDED_OVER,
}

@Serializable
enum class DurableKind {
  /** User pressed a button (sent answers, card main button, Continue). Always starts a turn. */
  USER_PRESSED,

  /** End of a wait, a second opinion or a background command. The turn that it starts counts toward [AUTO_CONTINUE_LIMIT]. */
  AUTO_CONTINUATION,

  /** Cancel, Dismiss, or Stop waiting. Never starts a turn; goes with the next message. */
  PASSIVE_NOTE,
}

/**
 * A durable message from j3 to a thread with explicit 3-state tracking (#92):
 * [DurableState.WRITTEN] -> [DurableState.WAITING] -> [DurableState.HANDED_OVER].
 */
@Serializable
data class DurableMessage(
  val id: String,
  val text: String,
  val kind: DurableKind,
  val state: DurableState = DurableState.WRITTEN,
  val createdAt: Long = 0L,
  val deliveredCount: Int = 0,
  val sourceKey: String? = null,
  /** How often it was on its way and nobody noted that it arrived: j3 ended in between. It says so when it goes again. */
  val tries: Int = 0,
  /** It waited when the user pressed Stop: it goes with `Continue` or after a message of the user's. */
  val held: Boolean = false,
  /** The command of j3 whose end this message tells ([RunRecord.id]); null for any other. No [DurableKind] of its own: 0.1.8 could not read the thread. */
  val runId: String? = null,
)

/** One line for the user about the messages that wait. */
fun durableLabel(messages: List<DurableMessage>): String = messages.joinToString(" · ") { ownWordsLabel(it.text) }

/** The first line of [text], what j3 told an agent, that is not j3's own frame. */
fun ownWordsLabel(text: String): String = text.lineSequence().firstOrNull { it.isNotBlank() && !it.startsWith("[j3:") } ?: text.lineSequence().first()

/**
 * Dedicated envelope for durable j3 messages.
 * Unlike `wrapNote` (which is for child-thread notices and truncates at 2,000 chars), this preserves
 * the full text and closing markers verbatim and explicitly says whose words they are.
 */
fun formatDurableText(message: DurableMessage): String {
  val repeated = if (message.deliveredCount > 0 || message.tries > 0) " (delivered again; ignore if already handled)" else ""
  val origin = when (message.kind) {
    DurableKind.USER_PRESSED -> "j3 message from user action"
    DurableKind.AUTO_CONTINUATION -> "j3 message about a finished wait, review or command"
    DurableKind.PASSIVE_NOTE -> "j3 note"
  }
  return "[j3: $origin · id ${message.id}$repeated]\n${message.text}"
}

/** Result of persisting a durable message onto a thread (separate from delivery). */
data class DurableEnqueueResult(
  val thread: J3Thread,
  /** True when this message is newly waiting and eligible for delivery via `drainDurableMessages()`. */
  val shouldDeliverNow: Boolean,
  /** True when it was held for `Continue`. */
  val heldForContinue: Boolean,
  /** True when the message was rejected (archived/settled thread). */
  val rejected: Boolean = false,
  /** True when a message with the same id was already stored. */
  val duplicate: Boolean = false,
)

/**
 * Persist [message] once by its id (`WRITTEN -> WAITING`).
 * Does NOT increment [J3Thread.autoContinueCount]: that happens in [turnWithoutUser] when a turn goes to the agent.
 */
fun scheduleDurableMessage(thread: J3Thread, message: DurableMessage): DurableEnqueueResult {
  if (thread.archivedAt != null || thread.state == ThreadState.SETTLED) {
    return DurableEnqueueResult(thread, shouldDeliverNow = false, heldForContinue = false, rejected = true)
  }
  // One that was only announced is written now.
  if (thread.durableMessages.any { it.id == message.id && it.state != DurableState.WRITTEN }) {
    return DurableEnqueueResult(thread, shouldDeliverNow = false, heldForContinue = false, duplicate = true)
  }
  val waiting = message.copy(state = DurableState.WAITING)
  val updatedList = thread.durableMessages.filterNot { it.id == message.id } + waiting
  return when (message.kind) {
    DurableKind.PASSIVE_NOTE -> DurableEnqueueResult(
      thread.copy(durableMessages = updatedList),
      shouldDeliverNow = false,
      heldForContinue = false,
    )
    DurableKind.USER_PRESSED -> DurableEnqueueResult(
      thread.copy(durableMessages = updatedList),
      shouldDeliverNow = true,
      heldForContinue = false,
    )
    DurableKind.AUTO_CONTINUATION -> {
      val stopped = thread.stoppedByUser()
      if (thread.autoContinueCount >= AUTO_CONTINUE_LIMIT || thread.continueWaiting || stopped) {
        DurableEnqueueResult(
          thread.copy(
            // One that a Stop holds stays held when the count begins anew.
            durableMessages = if (stopped || thread.stopHeld) updatedList.map { if (it.id == message.id) it.copy(held = true) else it } else updatedList,
            continueWaiting = true, stopHeld = thread.stopHeld || stopped,
          ),
          shouldDeliverNow = false,
          heldForContinue = true,
        )
      }
      else {
        DurableEnqueueResult(
          thread.copy(durableMessages = updatedList),
          shouldDeliverNow = true,
          heldForContinue = false,
        )
      }
    }
  }
}

/** The last turn ended with a Stop of the user's, and nothing began since. Also one that failed with the Stop on its way: j3 ended before it. */
private fun J3Thread.stoppedByUser(): Boolean = (outcome == TurnOutcome.STOPPED || (outcome == TurnOutcome.FAILED && userStopped)) && state != ThreadState.WORKING && state != ThreadState.WAITING

/**
 * Notes that the message [id] is about to be written: what it tells is saved in the conversation next. When j3 ends in between,
 * the next start finds the thread by this and looks whether it was saved. It is never delivered as it is.
 */
fun announceDurable(thread: J3Thread, id: String, at: Long): J3Thread =
  if (thread.durableMessages.any { it.id == id }) thread
  else thread.copy(durableMessages = thread.durableMessages + DurableMessage(id, "", DurableKind.PASSIVE_NOTE, DurableState.WRITTEN, createdAt = at))

/** Takes back what [announceDurable] noted: nothing was saved. */
fun withdrawAnnounced(thread: J3Thread, ids: Set<String>): J3Thread =
  thread.copy(durableMessages = thread.durableMessages.filterNot { it.id in ids && it.state == DurableState.WRITTEN })

/** The user pressed Stop: all that waits for a turn of its own is held for `Continue`. */
fun holdDurableAfterStop(thread: J3Thread): J3Thread {
  if (thread.durableMessages.none { it.state == DurableState.WAITING && it.kind != DurableKind.PASSIVE_NOTE }) return thread
  return thread.copy(
    durableMessages = thread.durableMessages.map { if (it.state == DurableState.WAITING && it.kind != DurableKind.PASSIVE_NOTE) it.copy(held = true) else it },
    continueWaiting = true, stopHeld = true,
  )
}

/** The messages [ids] are on their way to the agent, or with [back] did not go after all. Written before they go. */
fun durableOnWay(thread: J3Thread, ids: Set<String>, back: Boolean = false): J3Thread =
  thread.copy(durableMessages = thread.durableMessages.map { if (it.id in ids && it.state == DurableState.WAITING) it.copy(tries = if (back) (it.tries - 1).coerceAtLeast(0) else it.tries + 1) else it })

/** Next persisted durable message eligible to be drained through `mayGive()`, but for those [onWay] already. */
fun nextDurableToDrain(thread: J3Thread, onWay: Set<String> = emptySet()): DurableMessage? {
  if (thread.archivedAt != null || thread.state == ThreadState.SETTLED) return null
  return thread.durableMessages.firstOrNull { msg ->
    msg.id !in onWay && msg.state == DurableState.WAITING && !msg.held && when (msg.kind) {
      DurableKind.PASSIVE_NOTE -> false
      DurableKind.USER_PRESSED -> true
      DurableKind.AUTO_CONTINUATION -> !thread.continueWaiting && thread.autoContinueCount < AUTO_CONTINUE_LIMIT
    }
  }
}

/** Messages that must be re-delivered after a restart: `WAITING` only, never `HANDED_OVER`. */
fun pendingDurableAfterRestart(thread: J3Thread): List<DurableMessage> =
  thread.durableMessages.filter { it.state == DurableState.WAITING && it.kind != DurableKind.PASSIVE_NOTE && !thread.continueWaiting }

/**
 * One more turn went to the agent without a word of the user, however many messages it has. What j3 has to tell waits for
 * `Continue` from the last one that may ([AUTO_CONTINUE_LIMIT]).
 */
fun turnWithoutUser(thread: J3Thread): J3Thread {
  val count = thread.autoContinueCount + 1
  val waits = thread.durableMessages.any { it.state == DurableState.WAITING && it.kind == DurableKind.AUTO_CONTINUATION }
  return thread.copy(autoContinueCount = count, continueWaiting = thread.continueWaiting || (count >= AUTO_CONTINUE_LIMIT && waits))
}

/** Mark the given durable message [ids] as handed over to the agent. */
fun markDurableHandedOver(thread: J3Thread, ids: Set<String>): J3Thread {
  if (ids.isEmpty()) return thread
  val updated = thread.durableMessages.map { msg ->
    if (msg.id in ids && msg.state != DurableState.HANDED_OVER) {
      msg.copy(state = DurableState.HANDED_OVER, deliveredCount = msg.deliveredCount + 1)
    }
    else if (msg.id in ids) {
      msg.copy(deliveredCount = msg.deliveredCount + 1)
    }
    else {
      msg
    }
  }
  val hasWaitingAuto = updated.any { it.state == DurableState.WAITING && it.kind == DurableKind.AUTO_CONTINUATION }
  val stillHeld = hasWaitingAuto || updated.any { it.state == DurableState.WAITING && it.held }
  return thread.copy(
    durableMessages = updated,
    continueWaiting = (thread.continueWaiting && stillHeld) || (thread.autoContinueCount >= AUTO_CONTINUE_LIMIT && hasWaitingAuto),
    stopHeld = thread.stopHeld && stillHeld,
  )
}

/** What begins the id of a message that tells the end of a background command. */
internal const val COMMAND_END_ID: String = "end-"

/** The end that [message] tells is known better now: a message with its id that still waits, and is not on its way, says the new words. */
fun retellWaiting(thread: J3Thread, message: DurableMessage): J3Thread {
  fun old(it: DurableMessage) = it.id == message.id && it.state == DurableState.WAITING && it.tries == 0 && it.text != message.text
  return if (thread.durableMessages.none(::old)) thread
         else thread.copy(durableMessages = thread.durableMessages.map { if (old(it)) it.copy(text = message.text) else it })
}

/**
 * Lets the text of the ends of commands go that the agent has: it can be long, and the conversation has it by then. The id stays, so that
 * none is told twice. Of all, or of those in [ids]. Not of one that never starts a turn: the conversation does not show it.
 */
fun letCommandTextGo(thread: J3Thread, ids: Set<String>? = null): J3Thread {
  fun told(it: DurableMessage) = it.state == DurableState.HANDED_OVER && it.kind == DurableKind.AUTO_CONTINUATION && it.text.isNotEmpty() &&
                                 it.id.startsWith(COMMAND_END_ID) && (ids == null || it.id in ids)
  return if (thread.durableMessages.none(::told)) thread
         else thread.copy(durableMessages = thread.durableMessages.map { if (told(it)) it.copy(text = "") else it })
}

/** Reset the count of turns without the user after a user action (message, steering, answers, card main button, Continue). */
fun resetAutoContinueOnUserAction(thread: J3Thread): J3Thread =
  // Nothing to begin anew: the thread as it is, so that nothing is written.
  if (thread.autoContinueCount == 0 && !thread.continueWaiting && !thread.threadsHeld && !thread.userStopped && !thread.stopHeld && thread.durableMessages.none { it.held }) thread
  else thread.copy(
    autoContinueCount = 0, continueWaiting = false, threadsHeld = false, userStopped = false, stopHeld = false,
    durableMessages = if (thread.durableMessages.any { it.held }) thread.durableMessages.map { it.copy(held = false) } else thread.durableMessages,
  )

/** The user sent answers: the count of automatic continuations begins anew. What a Stop holds stays held: only `Continue` and a message of the user's let it go. */
fun resetAutoContinueOnAnswers(thread: J3Thread): J3Thread =
  if (!thread.stopHeld) resetAutoContinueOnUserAction(thread).copy(userStopped = thread.userStopped) else thread.copy(autoContinueCount = 0, threadsHeld = false)

/** A settled or archived thread is told nothing more: what still waits goes with it. */
fun dropDurableOfSettled(thread: J3Thread): J3Thread =
  if (thread.archivedAt == null && thread.state != ThreadState.SETTLED) thread
  else thread.copy(durableMessages = thread.durableMessages.filter { it.state == DurableState.HANDED_OVER }, continueWaiting = false, threadsHeld = false, stopHeld = false)

/** Collect all waiting passive notes (`Cancel`, `Dismiss`, `Stop waiting`) to ride with the next message. */
fun waitingPassiveNotes(thread: J3Thread): List<DurableMessage> =
  thread.durableMessages.filter { it.state == DurableState.WAITING && it.kind == DurableKind.PASSIVE_NOTE }

/** Format all waiting passive notes as a prefix for the next outgoing message, returning their ids. */
fun consumePassiveNotesPrefix(thread: J3Thread): Pair<Set<String>, String?> {
  val notes = waitingPassiveNotes(thread)
  if (notes.isEmpty()) return emptySet<String>() to null
  val ids = notes.mapTo(LinkedHashSet()) { it.id }
  val prefix = notes.joinToString("\n\n") { formatDurableText(it) }
  return ids to prefix
}

/** Combine all waiting durable messages into one payload for `Continue`. */
fun combinedContinuePayload(thread: J3Thread): Pair<Set<String>, String>? {
  val waiting = thread.durableMessages.filter { it.state == DurableState.WAITING }
  if (waiting.isEmpty()) return null
  val ids = waiting.mapTo(LinkedHashSet()) { it.id }
  val body = waiting.joinToString("\n\n") { formatDurableText(it) }
  return ids to body
}

/** Remove waiting durable messages whose originating transcript key was rewound. */
fun dropRewoundDurableMessages(thread: J3Thread, removedKeys: Set<String>): J3Thread {
  if (removedKeys.isEmpty()) return thread
  val remaining = thread.durableMessages.filterNot { it.state == DurableState.WAITING && it.sourceKey != null && it.sourceKey in removedKeys }
  val stillWaitingAuto = remaining.any { it.state == DurableState.WAITING && (it.held || it.kind == DurableKind.AUTO_CONTINUATION) }
  return thread.copy(
    durableMessages = remaining,
    continueWaiting = thread.continueWaiting && stillWaitingAuto,
    stopHeld = thread.stopHeld && stillWaitingAuto,
  )
}

/** True when the thread should show the `Continue` strip over the message box. */
fun showsContinueStrip(thread: J3Thread): Boolean =
  thread.threadsHeld || (thread.continueWaiting && thread.durableMessages.any { it.state == DurableState.WAITING && (it.held || it.kind == DurableKind.AUTO_CONTINUATION) })
