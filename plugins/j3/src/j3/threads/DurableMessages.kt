package j3.threads

import kotlinx.serialization.Serializable

/** Number of automatic wait/review continuation turns allowed before j3 holds for `Continue`. */
const val AUTO_CONTINUE_LIMIT = 3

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

  /** End of a wait or second opinion. Counts sequentially toward [AUTO_CONTINUE_LIMIT]. */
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
)

/** Format [message] for delivery to an agent. Repeated delivery includes the same id and says so on line 1. */
fun formatDurableText(message: DurableMessage): String {
  val header = if (message.deliveredCount > 0) {
    "[j3: message ${message.id} (delivered again; ignore if already handled)]"
  }
  else {
    "[j3: message ${message.id}]"
  }
  return "$header\n${message.text}"
}

/** Result of writing/scheduling a durable message onto a thread. */
data class DurableEnqueueResult(
  val thread: J3Thread,
  /** True when this message was newly written and should be queued through `mayGive()` now. */
  val shouldDeliverNow: Boolean,
  /** True when the 4th+ automatic continuation was held for `Continue`. */
  val heldForContinue: Boolean,
)

/**
 * Record [message] once by its id and decide whether it enters the queue now or waits for `Continue` / next message.
 * Simultaneous calls are serialized by `ThreadStore.update`.
 */
fun scheduleDurableMessage(thread: J3Thread, message: DurableMessage): DurableEnqueueResult {
  if (thread.archivedAt != null || thread.state == ThreadState.SETTLED) {
    return DurableEnqueueResult(thread, shouldDeliverNow = false, heldForContinue = false)
  }
  if (thread.durableMessages.any { it.id == message.id }) {
    return DurableEnqueueResult(thread, shouldDeliverNow = false, heldForContinue = false)
  }
  val waiting = message.copy(state = DurableState.WAITING)
  val updatedList = thread.durableMessages + waiting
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
      if (thread.autoContinueCount >= AUTO_CONTINUE_LIMIT || thread.continueWaiting) {
        DurableEnqueueResult(
          thread.copy(durableMessages = updatedList, continueWaiting = true),
          shouldDeliverNow = false,
          heldForContinue = true,
        )
      }
      else {
        DurableEnqueueResult(
          thread.copy(
            durableMessages = updatedList,
            autoContinueCount = thread.autoContinueCount + 1,
          ),
          shouldDeliverNow = true,
          heldForContinue = false,
        )
      }
    }
  }
}

/** Messages that must be re-delivered after a restart: `WAITING` only, never `HANDED_OVER`. */
fun pendingDurableAfterRestart(thread: J3Thread): List<DurableMessage> =
  thread.durableMessages.filter { it.state == DurableState.WAITING && it.kind != DurableKind.PASSIVE_NOTE && !thread.continueWaiting }

/** Mark the given durable message [ids] as handed over to the agent. */
fun markDurableHandedOver(thread: J3Thread, ids: Set<String>): J3Thread {
  if (ids.isEmpty()) return thread
  return thread.copy(
    durableMessages = thread.durableMessages.map { msg ->
      if (msg.id in ids) msg.copy(state = DurableState.HANDED_OVER, deliveredCount = msg.deliveredCount + 1)
      else msg
    },
  )
}

/** Reset the automatic continuation count after a user action (message, answers, card main button, Continue). */
fun resetAutoContinueOnUserAction(thread: J3Thread): J3Thread =
  thread.copy(autoContinueCount = 0, continueWaiting = false)

/** Collect all waiting passive notes (`Cancel`, `Dismiss`, `Stop waiting`) to ride with the next message. */
fun waitingPassiveNotes(thread: J3Thread): List<DurableMessage> =
  thread.durableMessages.filter { it.state == DurableState.WAITING && it.kind == DurableKind.PASSIVE_NOTE }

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
  val stillWaitingAuto = remaining.any { it.state == DurableState.WAITING && it.kind == DurableKind.AUTO_CONTINUATION }
  return thread.copy(
    durableMessages = remaining,
    continueWaiting = thread.continueWaiting && stillWaitingAuto,
  )
}

/** True when the thread should show the `Continue` strip over the message box. */
fun showsContinueStrip(thread: J3Thread): Boolean =
  thread.continueWaiting && thread.durableMessages.any { it.state == DurableState.WAITING && it.kind == DurableKind.AUTO_CONTINUATION }

/** The strip text shown when `Continue` holds automatic continuations (from `Words.md`). */
const val CONTINUE_AFTER_LIMIT_WORDS = "The agent has gone on by itself 3 times since your last message. Now it waits for you."
const val CONTINUE_AFTER_STOP_WORDS = "You stopped the agent. It goes on when you say so."
