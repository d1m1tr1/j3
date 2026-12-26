package j3.ui.chat

import j3.sessions.HandOver
import j3.sessions.VisitRefusal
import j3.threads.J3Thread
import j3.threads.TranscriptItem
import j3.threads.VisitState
import java.text.MessageFormat
import java.util.Locale
import java.util.ResourceBundle

private val words by lazy { ResourceBundle.getBundle("messages.J3Visit") }

/** The words [key] of a stay in the agent's terminal program (#30), with [values] in their places. */
internal fun visitWord(key: String, vararg values: Any): String = words.getString(key).let { if (values.isEmpty()) it else MessageFormat(it, Locale.ROOT).format(values) }

/** How long [ms] is, as a line says it: `12 min`, `1 h 5 min`. Null for less than a minute, which is not said. */
internal fun visitTime(ms: Long): String? {
  val minutes = ms / 60_000
  return when {
    minutes < 1 -> null
    minutes < 60 -> visitWord("time.minutes", minutes)
    else -> visitWord("time.hours", minutes / 60, minutes % 60)
  }
}

/** The entry `Continue in Terminal` of a thread's menu: it can be pressed, or [why] says why not. */
data class VisitEntry(val why: String?)

/**
 * The entry for a thread that [refused] says cannot go now, whose agent is [agentName]; null where nothing the user does in the
 * thread makes it go: no agent whose program j3 knows, a program that is not [installed], a folder that is gone, a
 * return that failed, which has its own line over the box.
 */
internal fun visitEntry(refused: VisitRefusal?, agentName: String, installed: Boolean = true): VisitEntry? = when {
  !installed -> null
  refused == null -> VisitEntry(null)
  refused == VisitRefusal.AGENT || refused == VisitRefusal.FOLDER || refused == VisitRefusal.NOT_BACK || refused == VisitRefusal.CLOSED -> null
  else -> VisitEntry(refusalWords(refused, agentName))
}

/** Why a thread whose agent is [agentName] cannot go now, in a few words. */
internal fun refusalWords(refused: VisitRefusal, agentName: String): String = when (refused) {
  VisitRefusal.WORKING -> visitWord("menu.finish")
  VisitRefusal.QUESTION -> visitWord("menu.question")
  VisitRefusal.WAITING -> visitWord("menu.waiting")
  VisitRefusal.BACKGROUND -> visitWord("menu.background")
  VisitRefusal.SWITCHING -> visitWord("menu.switching", agentName)
  VisitRefusal.PLAN -> visitWord("menu.plan")
  VisitRefusal.AWAY -> visitWord("menu.there")
  VisitRefusal.FOLDER -> visitWord("menu.folder")
  VisitRefusal.REVIEW -> visitWord("menu.review")
  VisitRefusal.NO_SESSION -> visitWord("menu.none")
  VisitRefusal.AGENT, VisitRefusal.NOT_BACK, VisitRefusal.CLOSED -> visitWord("menu.closed")
}

/** What the user can press in the line over the box about a stay in the terminal. */
enum class VisitLinkWord(private val key: String) {
  SHOW("strip.show"), END("strip.end"), AGAIN("strip.again"), NEW("strip.new");

  val words: String get() = visitWord(key)
}

/**
 * The line over the box of a thread that is in the terminal, or could not go there or come back. While it is there, [since]
 * says from when; else the line [warns], and [tip] says more under the pointer. [locked]: the box takes no words.
 */
data class VisitStripState(val text: String, val links: List<VisitLinkWord>, val locked: Boolean, val warns: Boolean = false, val since: Long? = null, val tip: String? = null) {
  /** The words at the time [nowMs]. */
  fun textAt(nowMs: Long): String = since?.let { visitTime(nowMs - it) }?.let { visitWord("strip.thereFor", it) } ?: text
}

/** The line of [thread], whose agent is [agentName]; [failed] is what came of the last try to go when that started no program. */
internal fun visitStrip(thread: J3Thread, agentName: String, failed: HandOver?): VisitStripState? {
  val visit = thread.visit
  return when {
    visit?.state == VisitState.IN_TERMINAL -> VisitStripState(visitWord("strip.there"), listOf(VisitLinkWord.SHOW, VisitLinkWord.END), locked = true, since = visit.startedAt)
    // A moment: what was said there is read.
    visit?.state == VisitState.RETURNING -> VisitStripState(visitWord("strip.there"), emptyList(), locked = true, since = visit.startedAt)
    visit?.state == VisitState.CANNOT_RETURN ->
      if (visit.elsewhere) VisitStripState(visitWord("strip.elsewhere", agentName), listOf(VisitLinkWord.AGAIN), locked = true, warns = true)
      else VisitStripState(visitWord("strip.notOpened", agentName), listOf(VisitLinkWord.AGAIN, VisitLinkWord.NEW), locked = true, warns = true)
    failed is HandOver.NotStarted -> VisitStripState(visitWord("strip.notStarted", agentName), listOf(VisitLinkWord.SHOW, VisitLinkWord.AGAIN), locked = false, warns = true, tip = failed.why)
    failed is HandOver.NotClosed -> VisitStripState(visitWord("strip.notClosed", agentName), listOf(VisitLinkWord.AGAIN), locked = false, warns = true)
    else -> null
  }
}

/** The line that the stay [visit] left in the conversation: how long it was, when j3 saw its end, and how many files changed. */
internal fun visitLine(visit: TranscriptItem.Visit): String = listOfNotNull(
  visitWord("line.went"), visit.endedAt?.let { visitTime(it - visit.startedAt) }, visit.files?.takeIf { it > 0 }?.let { visitWord("line.files", it) },
).joinToString(" · ")

/** Whether the line of [visit] can show what changed: something did, and both snapshots were taken. */
internal fun showsChanges(visit: TranscriptItem.Visit): Boolean = (visit.files ?: 0) > 0 && visit.before != null && visit.after != null
