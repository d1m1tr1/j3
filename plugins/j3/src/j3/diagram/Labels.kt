package j3.diagram

/** The width of [text] at the text size [size], in units. It is passed in, so the layout needs no screen. */
fun interface Measure {
  fun width(text: String, size: Int): Float
}

/** True when the work must stop: the time is over or the job is cancelled. */
fun interface Stop {
  fun now(): Boolean
}

/** Thrown by [check] when the work must stop. It has no stack trace, as it is no fault. */
class Stopped : RuntimeException(null, null, false, false)

/** Throws [Stopped] when [Stop.now] is true. */
fun Stop.check() {
  if (now()) throw Stopped()
}

/** The most mistakes a reading gives. The reading stops after them. */
const val MISTAKES_SHOWN = 3

/** The most characters of a diagram's text. A longer text is not read. */
const val TEXT_MAX = 65_536

/** The most boxes of a flowchart, and the most participants of a sequence diagram. */
const val NODES_MAX = 400

/** The most arrows of a flowchart, and the most messages and notes of a sequence diagram. */
const val EDGES_MAX = 800

/** The deepest a subgraph or a block can be. */
const val DEPTH_MAX = 16

/** The most characters of one label. */
const val LABEL_MAX = 2_000

/** The words for a text over [TEXT_MAX]. */
const val OVER_SIZE = "This diagram is over 64 KB."

/** The words for a label over [LABEL_MAX]. */
const val LABEL_LONG = "a label is over 2 000 characters."

/** The words for a diagram that takes too long or needs too many points to lay out. It is no mistake of the writer. */
const val TOO_LARGE = "This diagram is too large for j3 to lay out."

/** The most characters of a mistake's text. */
private const val MISTAKE_LENGTH = 120

/** A mistake in a text. [line] is from 1, or null for a mistake of the whole text. */
data class Mistake(val line: Int?, val words: String) {
  /** `Line N: words`, or the words alone. At most 120 characters: a longer text ends with `…`. */
  val text: String
    get() {
      val whole = if (line == null) words else "Line $line: $words"
      return if (whole.length <= MISTAKE_LENGTH) whole else takeWhole(whole, MISTAKE_LENGTH - 1) + "…"
    }
}

/** What a reader gives: the model, or the mistakes. */
sealed interface Read<out T> {
  data class Ok<T>(val value: T, val leftOut: Boolean = false) : Read<T>
  data class Bad(val mistakes: List<Mistake>) : Read<Nothing>
}

/**
 * The text of a label as it is shown. It is trimmed, and one pair of double quotes at its ends is taken off. `<br>`,
 * `<br/>` and `<br />` in any case are line breaks. Each other character below U+0020 is a space. Any other tag stays
 * as its text.
 */
fun labelText(raw: String): String {
  var text = raw.trim()
  if (text.length >= 2 && text.first() == '"' && text.last() == '"') text = text.substring(1, text.length - 1)
  val out = StringBuilder(text.length)
  var i = 0
  while (i < text.length) {
    val c = text[i]
    if (c == '<') {
      val end = breakEnd(text, i)
      if (end > 0) {
        out.append('\n')
        i = end
        continue
      }
    }
    out.append(if (c < ' ') ' ' else c)
    i++
  }
  return out.toString()
}

/** The index after a `<br>`, `<br/>` or `<br />` that begins at [start], or -1. */
private fun breakEnd(text: String, start: Int): Int {
  if (start + 3 >= text.length) return -1
  if (!text[start + 1].equals('b', ignoreCase = true) || !text[start + 2].equals('r', ignoreCase = true)) return -1
  var i = start + 3
  while (i < text.length && text[i] == ' ') i++
  if (i < text.length && text[i] == '/') i++
  while (i < text.length && text[i] == ' ') i++
  return if (i < text.length && text[i] == '>') i + 1 else -1
}

/** The widest a line of a label is, in units. */
const val WRAP_MAX = 220f

/**
 * The lines of [text] at [size], each at most [max] wide. Each line of the text is split at spaces, and many spaces
 * count as one. A word joins the line while the line with it is at most [max] wide. A word wider than [max] stands on
 * a line of its own, cut to its longest start that fits with `…` after it. The rest of the word is dropped. An empty
 * text gives one empty line.
 */
fun wrap(text: String, size: Int, measure: Measure, max: Float = WRAP_MAX): List<String> {
  val lines = ArrayList<String>()
  for (part in text.split('\n')) {
    val words = part.split(' ').filter { it.isNotEmpty() }
    if (words.isEmpty()) {
      lines.add("")
      continue
    }
    var line = ""
    for (word in words) {
      if (line.isEmpty()) {
        if (measure.width(word, size) <= max) line = word else lines.add(cut(word, size, measure, max))
        continue
      }
      val longer = "$line $word"
      if (measure.width(longer, size) <= max) {
        line = longer
        continue
      }
      lines.add(line)
      line = ""
      if (measure.width(word, size) <= max) line = word else lines.add(cut(word, size, measure, max))
    }
    if (line.isNotEmpty()) lines.add(line)
  }
  return lines
}

/** The longest start of [word] that fits in [max] with `…` after it, with the `…`. Found by halving, not one by one. */
internal fun cut(word: String, size: Int, measure: Measure, max: Float): String {
  var low = 0
  var high = word.length
  while (low < high) {
    val middle = (low + high + 1) / 2
    if (measure.width(word.take(middle) + "…", size) <= max) low = middle else high = middle - 1
  }
  return takeWhole(word, low) + "…"
}

/** The first [count] characters of [text], one less when the cut would split a character of two UTF-16 units. */
internal fun takeWhole(text: String, count: Int): String {
  if (count >= text.length) return text
  if (count <= 0) return ""
  return if (text[count - 1].isHighSurrogate() && text[count].isLowSurrogate()) text.substring(0, count - 1) else text.substring(0, count)
}
