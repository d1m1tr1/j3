package j3.usage

import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TurnOutcome
import java.time.Instant
import java.time.format.DateTimeFormatter
import j3.threads.ThreadStore
import java.time.ZoneId

/** The word sent into a thread that the user asked to go on at reset. */
const val CONTINUE = "continue"

/**
 * When a thread a limit just stopped goes on by itself: at the reset ([limitedUntil], seconds since 1970) when the
 * user chose "Resume at reset" and the reset is known; null for "Pause and ask" or an unknown reset.
 */
fun continueOnLimit(choice: j3.settings.OnLimit, limitedUntil: Long?): Long? =
  if (choice == j3.settings.OnLimit.RESUME_AT_RESET) limitedUntil else null

/**
 * Notes the wish to go on at the reset on a thread a limit just stopped, as a press of "Continue at reset" notes it,
 * when the user's [choice] (as stored before the limit was written) is "Resume at reset". [written] is the thread
 * as the step that wrote the limit left it: a Dismiss, a Cancel or any other change after that step came first, and
 * nothing is noted.
 */
fun noteOnLimit(store: ThreadStore, written: J3Thread, choice: j3.settings.OnLimit) {
  if (written.outcome != TurnOutcome.LIMITED) return
  // The user already took back a wish on this very limit, written or not: noting one now would bring it back.
  if (store.continueWithdrawn(written.id, written.updatedAt)) return
  continueOnLimit(choice, written.limitedUntil)?.let { store.setContinueAt(written.id, it, seenUpdatedAt = written.updatedAt, unlessWithdrawn = true) }
}

/** The note over the composer of a thread whose last turn a limit ended. */
data class LimitBanner(val text: String, val canContinueAtReset: Boolean, val scheduled: Boolean)

/** Whether the thread's last turn was ended by a limit that has not reset at [now] (seconds since 1970). */
fun isLimited(thread: J3Thread, now: Long): Boolean =
  thread.state == ThreadState.IDLE && thread.outcome == TurnOutcome.LIMITED && (thread.limitedUntil == null || thread.limitedUntil > now)

/** `Claude's 5-hour limit is reached · resets in 1h 12m`. Null for a thread that is not limited, or whose note was closed. */
fun limitBanner(thread: J3Thread, agentName: String, now: Long): LimitBanner? {
  if (!isLimited(thread, now) || thread.limitDismissed) return null
  val until = thread.limitedUntil
  // The window that ended the turn: the rejected one that resets when the thread says its limit does.
  val kind = thread.usage?.limits?.firstOrNull { it.status == "rejected" && it.resetsAt == until }?.kind
  val name = if (kind == null) "usage limit" else limitLabel(kind).let { if (it == "Limit") "usage limit" else it.replaceFirstChar(Char::lowercaseChar) }
  val text = "$agentName's $name is reached" + (until?.let { " · resets in ${duration(it - now)}" } ?: "")
  return LimitBanner(text, canContinueAtReset = until != null, scheduled = thread.continueAt != null)
}

/** `Will continue at 14:30`; null when the user did not ask for it. */
fun continueLabel(thread: J3Thread, zone: ZoneId = ZoneId.systemDefault()): String? =
  thread.continueAt?.let { "Will continue at " + CLOCK.format(Instant.ofEpochSecond(it).atZone(zone)) }

private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")

/** Whether [thread] is still as it was when its wish to continue, asked at [askedAt], was found due. */
fun asFound(thread: J3Thread, askedAt: Long?): Boolean =
  thread.state == ThreadState.IDLE && thread.outcome == TurnOutcome.LIMITED && askedAt != null && thread.updatedAt <= askedAt

/** What the scheduler should do now for a thread: nothing, wait until a time, send, or forget the request. */
sealed interface ContinueStep {
  data object None : ContinueStep
  data class Wait(val untilSeconds: Long) : ContinueStep
  data object Send : ContinueStep
  data object Forget : ContinueStep
}

fun continueStep(thread: J3Thread, now: Long): ContinueStep {
  val at = thread.continueAt ?: return ContinueStep.None
  return when {
    // Running, waiting for an answer, or settled: the thread is not where the user left it.
    thread.state != ThreadState.IDLE -> ContinueStep.Forget
    // Another turn ended since, some other way.
    thread.outcome != TurnOutcome.LIMITED -> ContinueStep.Forget
    // Anything that changed the thread after the request: the user acted first.
    thread.continueAskedAt == null || thread.updatedAt > thread.continueAskedAt -> ContinueStep.Forget
    now < at -> ContinueStep.Wait(at)
    else -> ContinueStep.Send
  }
}

/**
 * Sends `continue` into the threads whose user asked for it, when their limit has reset. It holds no timer: each
 * [tick] asks [continueStep] about every thread with the time as it is then, so a machine that slept or a clock that
 * was set cannot make it send twice or never. [send] returns false when the thread turned out to be busy; it is to
 * start the turn only if the thread, as it is in that moment, passes the check it is given, and to call the last
 * argument when a turn it took is dropped without that check (removed from the queue, or failed before it).
 */
class ContinueAtReset(
  private val store: ThreadStore,
  private val now: () -> Long = { System.currentTimeMillis() / 1000 },
  /** Whether the thread's project was taken out of j3 (issue #10): such a thread does not go on by itself; its wish is kept. */
  private val hidden: (J3Thread) -> Boolean = { false },
  private val send: (threadId: String, asFound: (J3Thread) -> Boolean, dropped: () -> Unit) -> Boolean,
) {
  @Synchronized
  fun tick() {
    val time = now()
    for (thread in store.list()) {
      if (thread.continueAt == null || hidden(thread)) continue
      // The wish is taken off the thread before anything is sent, in one step with deciding: sent at most once,
      // whatever happens to the sending.
      // Between that step and the start of the turn the user can still act. The thread is looked at once more in the
      // step that marks it as working, against the moment the wish was made: taking the wish off does not move it.
      val askedAt = thread.continueAskedAt
      // In that look, a Cancel or Dismiss the user pressed counts at once, also before it is written to the thread.
      if (store.takeContinue(thread.id, time) == ContinueStep.Send) {
        // This take, by its own mark: a late word about it does not let go of a later one for the same thread.
        val take = store.continueTaken(thread.id)
        var handed = false
        try {
          val id = thread.id
          handed = send(id, { found ->
            try {
              // Its project can have been taken out of j3 while the turn waited.
              asFound(found, askedAt) && !hidden(found) && !store.continueWithdrawn(found.id, askedAt)
            }
            finally {
              // The step that starts the turn, or refuses it: from here on nothing of this wish is on its way.
              store.continueSent(found.id, take)
            }
          }, {
            // Dropped before that step (taken out of the queue, or failed before it): nothing is on its way either.
            store.continueSent(id, take)
          })
        }
        finally {
          // Not handed over: the turn never comes to that step. Handed over: it is on its way until it does.
          if (!handed) store.continueSent(thread.id, take)
        }
      }
    }
  }
}
