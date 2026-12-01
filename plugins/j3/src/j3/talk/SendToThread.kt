package j3.talk

import j3.git.lineOf
import j3.git.quoted
import j3.threads.TranscriptItem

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
  val taken = text.take(max)
  val body = quoted(taken.trim())
  if (taken.isBlank()) return head + "> (nothing)"
  if (text.length <= max && head.length + body.length <= max) return head + body
  val room = max - head.length - CUT_LINE.length
  var kept = body.take(room)
  val lineEnd = kept.lastIndexOf('\n')
  if (lineEnd > room / 2) kept = kept.substring(0, lineEnd)
  if (kept.isNotEmpty() && kept.last().isHighSurrogate()) kept = kept.dropLast(1)
  return head + kept.trimEnd('\n') + CUT_LINE
}

private const val ANSWER_MAX = 200_000

/**
 * The agent's text of the last turn of [items] that ended: all it said in that turn, in order, with an empty line
 * between two messages; nothing a tool printed, no thought. Null when no turn ended yet or the last one that did
 * had no words. A turn that still runs is passed over: its text is not whole. At most 200,000 characters.
 */
fun lastAnswer(items: List<TranscriptItem>): String? {
  var start = -1
  for (k in items.indices.reversed()) {
    val item = items[k]
    if (item is TranscriptItem.UserMessage && !item.steer && item.seconds != null) {
      start = k
      break
    }
  }
  if (start < 0) return null
  val out = StringBuilder()
  for (k in start + 1 until items.size) {
    val item = items[k]
    if (item is TranscriptItem.UserMessage && !item.steer) break
    if (item !is TranscriptItem.AgentMessage) continue
    val text = item.text.trim()
    if (text.isEmpty()) continue
    if (out.length + text.length + 2 > ANSWER_MAX) break
    if (out.isNotEmpty()) out.append("\n\n")
    out.append(text)
  }
  return out.toString().ifEmpty { null }
}
