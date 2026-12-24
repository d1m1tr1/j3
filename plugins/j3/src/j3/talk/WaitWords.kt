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
