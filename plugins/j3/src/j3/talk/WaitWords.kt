package j3.talk

import java.text.MessageFormat
import java.util.ResourceBundle

/*
 * What j3 says of something that a thread waits for on GitHub (#92; board FluentTools, F3): in the chat, in Details, in the thread's row and to the agent.
 */

private val words by lazy { ResourceBundle.getBundle("messages.J3Waits") }

internal fun waitWord(key: String, vararg args: Any): String = if (args.isEmpty()) words.getString(key) else MessageFormat(words.getString(key), java.util.Locale.ROOT).format(args.map { "$it" }.toTypedArray())

/** What is waited for, inside a sentence: `release.yml`, `the checks of PR #45`, `the release 0.1.8`. */
internal fun waitTarget(wait: ThreadWait): String = when (wait.kind) {
  WaitKind.RUN -> wait.name ?: waitWord("wait.runNumber", wait.targetId)
  WaitKind.CHECKS -> waitWord("wait.checks", wait.targetId)
  WaitKind.RELEASE -> waitWord("wait.release", wait.targetId)
}

/** The same where a sentence begins. */
private fun waitStart(wait: ThreadWait): String = when (wait.kind) {
  WaitKind.RUN -> waitTarget(wait)
  WaitKind.CHECKS -> waitWord("wait.checks.start", wait.targetId)
  WaitKind.RELEASE -> waitWord("wait.release.start", wait.targetId)
}

/** A time of a wait: `40s`, `4m`, `1h`, `1h 5m`. */
internal fun waitTime(ms: Long): String {
  val s = (ms / 1000).coerceAtLeast(0)
  val m = s % 3600 / 60
  return when {
    s < 60 -> "${s}s"
    s < 3600 -> "${s / 60}m"
    m == 0L -> "${s / 3600}h"
    else -> "${s / 3600}h ${m}m"
  }
}

/** The line of a wait that goes on, at [now]. [clock] writes a time of day. */
internal fun waitLiveWords(wait: ThreadWait, now: Long, clock: (Long) -> String): String {
  val target = waitTarget(wait)
  val time = waitTime(now - wait.startedAt)
  return when {
    wait.lastErrorAt != null -> waitWord("live.offline", target, clock(wait.lastErrorAt))
    wait.closedMs > 0 -> waitWord("live.closed", target, time, waitTime(wait.closedMs))
    else -> waitWord(if (wait.kind == WaitKind.RUN) "live.run" else "live.other", target, time, waitTime(wait.endsAt - wait.startedAt))
  }
}

/** The line of a wait that ended. */
internal fun waitEndWords(wait: ThreadWait): String {
  val target = waitTarget(wait)
  val start = waitStart(wait)
  val time = waitTime((wait.endedAt ?: wait.startedAt) - wait.startedAt)
  val release = wait.kind == WaitKind.RELEASE
  return when (wait.outcome) {
    WaitOutcome.PASSED -> when {
      release -> if (wait.whileClosed) waitWord("end.outClosed", start) else waitWord("end.out", start, time)
      wait.whileClosed -> waitWord("end.passedClosed", start)
      else -> waitWord("end.passed", start, time)
    }
    WaitOutcome.FAILED -> when {
      wait.whileClosed -> waitWord("end.failedClosed", start)
      wait.failedCount != null && wait.total != null -> waitWord(if (wait.kind == WaitKind.CHECKS) "end.failedChecks" else "end.failedJobs", start, wait.failedCount, wait.total, time)
      else -> waitWord("end.failed", start, time)
    }
    WaitOutcome.CANCELLED -> waitWord("end.cancelled", start, time)
    WaitOutcome.RERUN -> waitWord("end.rerun", start)
    WaitOutcome.NEW_COMMIT -> waitWord("end.newCommit", wait.targetId)
    WaitOutcome.TIMED_OUT -> waitWord(if (release) "end.timeRelease" else "end.time", start, waitTime(wait.endsAt - wait.startedAt))
    WaitOutcome.STOPPED -> waitWord("end.stopped", target)
    WaitOutcome.NOT_KNOWN, null -> waitWord(if (release) "end.notKnownRelease" else "end.notKnown", target)
  }
}

/** Whether [thread] waits for something on GitHub: it stands under Working, and is not said to be finished. */
internal fun isWaiting(thread: j3.threads.J3Thread): Boolean = thread.waits.any { it.outcome == null }

/** What the row of [thread] says of GitHub: what the user is asked, else of its waits: what ended while `Continue` is offered, else what it waits for. Null for neither. */
internal fun waitRowWords(thread: j3.threads.J3Thread): String? {
  asksOnGitHub(thread)?.let { return it }
  if (j3.threads.showsContinueStrip(thread)) {
    // Not a note, which goes with it and needs no `Continue`.
    val ids = thread.durableMessages.filter { it.state == j3.threads.DurableState.WAITING && it.kind != j3.threads.DurableKind.PASSIVE_NOTE }.mapTo(HashSet()) { it.id }
    val ended = thread.waits.filter { it.outcome != null && it.messageId in ids }.maxByOrNull { it.endedAt ?: 0 }
    // The result of a review that the agent asked for (#92) says what it is itself.
    val result = thread.durableMessages.lastOrNull { it.id in ids && it.id.startsWith(j3.review.RESULT_ID) }
    val name = if (result != null && result.createdAt >= (ended?.endedAt ?: 0)) j3.threads.ownWordsLabel(result.text) else ended?.let(::waitShortEnd)
    return waitWord("row.press", name ?: waitWord(if (thread.threadsHeld && ids.isEmpty()) "row.thread" else "row.answers"))
  }
  val waits = thread.waits.filter { it.outcome == null }
  val first = waits.firstOrNull() ?: return null
  val target = if (waits.size == 1) waitTarget(first) else waitWord("row.more", waitTarget(first), waits.size - 1)
  return waitWord(if (waits.all { it.kind == WaitKind.RUN }) "row.line" else "row.lineOther", target)
}

/** `release.yml passed`: the end of [wait] without its time. */
private fun waitShortEnd(wait: ThreadWait): String = waitEndWords(wait).substringBefore(" · ").substringBefore(". ").trimEnd('.')
