package j3.talk

import j3.git.lineOf
import j3.git.quoted
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import j3.threads.TurnOutcome

/*
 * What one thread hands to another by the user's hand: a quote for the other thread's message box. Nothing here
 * sends anything. The text is another agent's: it stands in the box as a quote, every line behind `>`.
 */

private const val QUOTE_MIN = 400
private const val TITLE_SHOWN = 120
private const val CUT_LINE = "\n> [cut]"

/**
 * [text] of the thread called [fromTitle] as a block quote for a message box, headed `From "Fix paste" · turn 3`
 * (the turn left out when it is not known). Every line starts with `>`, whatever ends a line in the text, so
 * nothing in it can close the quote. At most [maxChars] characters (never under 400), cut at a line's end where
 * there is one, with `[cut]`.
 */
fun quoteFor(fromTitle: String, turn: Int?, text: String, maxChars: Int = 20_000): String {
  val max = maxOf(maxChars, QUOTE_MIN)
  val head = "> From \"" + lineOf(fromTitle.take(4 * TITLE_SHOWN), TITLE_SHOWN) + "\"" + (if (turn != null && turn > 0) " · turn $turn" else "") + "\n> \n"
  // Blanks before the text are no part of it: they must not use up what is read.
  var from = 0
  while (from < text.length && text[from].isWhitespace()) from++
  val taken = text.substring(from, minOf(text.length.toLong(), from.toLong() + max).toInt())
  val body = quoted(taken.trim())
  if (taken.isBlank()) return head + "> (nothing)"
  if (text.length - from <= max && head.length + body.length <= max) return head + body
  val room = max - head.length - CUT_LINE.length
  var kept = body.take(room)
  val lineEnd = kept.lastIndexOf('\n')
  if (lineEnd > room / 2) kept = kept.substring(0, lineEnd)
  if (kept.isNotEmpty() && kept.last().isHighSurrogate()) kept = kept.dropLast(1)
  return head + kept.trimEnd('\n') + CUT_LINE
}

private const val ANSWER_MAX = 200_000

/**
 * The agent's text of the last turn of [given] that ended: all it said in that turn, in order, with an empty line
 * between two messages; nothing a tool printed, no thought. Null when no turn ended yet or the last one that did
 * had no words. A turn that still runs is passed over: its text is not whole. At most 200,000 characters: of a longer
 * answer its start.
 *
 * The message of another thread's agent does not say whether its turn ended. The turn ended when a later turn
 * started, and when no turn runs ([running] is false).
 */
fun lastAnswer(given: List<TranscriptItem>, running: Boolean = true): String? {
  // A list that is walked to reach an item is copied once.
  val items = if (given is RandomAccess) given else ArrayList(given)
  var start = -1
  var newest = true
  for (k in items.indices.reversed()) {
    val item = items[k]
    if (!j3.ui.chat.startsTurn(item)) continue
    if (if (item is TranscriptItem.UserMessage) item.seconds != null else !newest || !running) {
      start = k
      break
    }
    newest = false
  }
  return if (start < 0) null else answerAfter(items, start)
}

/** All the agent said in the turn that the message at [start] of [items] began, as [lastAnswer] gives it. */
private fun answerAfter(items: List<TranscriptItem>, start: Int): String? {
  val out = StringBuilder()
  for (k in start + 1 until items.size) {
    val item = items[k]
    if (j3.ui.chat.startsTurn(item)) break
    if (item !is TranscriptItem.AgentMessage) continue
    val text = item.text.trim()
    if (text.isEmpty()) continue
    if (out.isNotEmpty()) {
      if (out.length + 2 >= ANSWER_MAX) break
      out.append("\n\n")
    }
    val room = ANSWER_MAX - out.length
    if (text.length <= room) out.append(text)
    else {
      // The start of what does not fit, never half of a character that takes two places.
      out.append(text, 0, if (text[room - 1].isHighSurrogate()) room - 1 else room)
      break
    }
  }
  return out.toString().ifEmpty { null }
}

/** One row of the `Send to thread…` list: a thread ([threadId]; null for the last row, a new thread), its [title] and the word of its state ([line]). */
data class Target(val threadId: String?, val title: String, val line: String)

const val NEW_THREAD_TARGET: String = "New thread…"

private const val TARGETS_MAX = 200

private fun stateWord(thread: J3Thread): String = when (thread.state) {
  ThreadState.WORKING -> "working"
  ThreadState.WAITING -> "waiting"
  ThreadState.SETTLED -> "settled"
  ThreadState.IDLE -> when (thread.outcome) {
    TurnOutcome.DONE -> "done"
    TurnOutcome.FAILED -> "failed"
    TurnOutcome.STOPPED -> "stopped"
    TurnOutcome.LIMITED -> "limit reached"
    null -> "idle"
  }
}

/**
 * Where a piece of the thread [self] can be sent by the user's hand: the threads of the same project that are not
 * settled or [archived] and not [self], newest first (at most 200), then `New thread…`. Threads of other projects
 * are not listed.
 */
fun sendTargets(threads: List<J3Thread>, self: J3Thread, archived: (J3Thread) -> Boolean = { false }): List<Target> =
  threads.asSequence()
    .filter { it.id != self.id && it.projectPath == self.projectPath && it.state != ThreadState.SETTLED && !archived(it) }
    .sortedByDescending { it.updatedAt }.take(TARGETS_MAX)
    .map { Target(it.id, lineOf(it.title.take(4 * TITLE_SHOWN), TITLE_SHOWN), stateWord(it)) }.toList() + Target(null, NEW_THREAD_TARGET, "")

/** A question the user sent from thread [from] to thread [to], which had [sinceTurn] turns then: the question is its next one. */
data class Asked(val from: String, val to: String, val sinceTurn: Int)

/**
 * What `Send answer back` offers for [asked]: all the other thread's agent said in the turn the question began,
 * once that turn ended ([toItems] is that thread's transcript). Null while that turn runs or was not begun, when
 * it ended without words, with nothing asked, and for a thread that is gone ([toItems] null; `goneNotice` has its
 * line). A later turn is never offered in its place.
 */
fun answerOffer(asked: Asked?, toItems: List<TranscriptItem>?): String? {
  if (asked == null || toItems == null) return null
  val items = if (toItems is RandomAccess) toItems else ArrayList(toItems)
  val wanted = maxOf(asked.sinceTurn, 0).toLong() + 1
  var turn = 0L
  for (k in items.indices) {
    val item = items[k]
    if (!j3.ui.chat.startsTurn(item)) continue
    if (++turn == wanted) return if ((item as? TranscriptItem.UserMessage)?.seconds == null) null else answerAfter(items, k)
  }
  return null
}
