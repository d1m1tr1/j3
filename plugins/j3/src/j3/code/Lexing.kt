package j3.code

/** What the lexers tell apart. [SEMI] is the end of a statement (written or implied), [TEXT] is what is not code. */
enum class TokKind { IDENT, NUMBER, STRING, COMMENT, PUNCT, SEMI, REGEX, TEMPLATE, TEXT, VARIABLE }

/** A token: the characters from [start] to before [end]. */
data class Tok(val kind: TokKind, val start: Int, val end: Int)

/** A lexer's result: the tokens, and whether a string or a comment was still open at the end of the text. */
internal class Lexed(val tokens: List<Tok>, val open: Boolean)

/** The lines of a text: which line an offset is on, and the declaring line of an offset. */
internal class Lines(private val text: String) {
  private val starts: IntArray

  init {
    var count = 1
    for (c in text) if (c == '\n') count++
    val found = IntArray(count)
    var at = 1
    for (i in text.indices) if (text[i] == '\n') found[at++] = i + 1
    starts = found
  }

  /** The line of [offset], counted from 1. */
  fun lineOf(offset: Int): Int {
    var low = 0
    var high = starts.size - 1
    while (low < high) {
      val middle = (low + high + 1) ushr 1
      if (starts[middle] <= offset) low = middle else high = middle - 1
    }
    return low + 1
  }

  /** The line that holds [offset], trimmed, at most [HEAD_MAX] characters. A line that starts with a wall of blanks gives "". */
  fun head(offset: Int): String {
    var from = starts[lineOf(offset) - 1]
    val stop = minOf(text.length, from + HEAD_SEARCH)
    while (from < stop && (text[from] == ' ' || text[from] == '\t')) from++
    var to = from
    val limit = minOf(text.length, from + HEAD_MAX)
    while (to < limit && text[to] != '\n' && text[to] != '\r') to++
    return text.substring(from, to).trimEnd()
  }
}

internal const val HEAD_MAX = 200
private const val HEAD_SEARCH = 5_000

/** Whether a name can start with [c] in the languages j3 parses (`$` is PHP's and JavaScript's). */
internal fun nameStart(c: Char): Boolean = c == '_' || c == '$' || Character.isLetter(c)

internal fun namePart(c: Char): Boolean = c == '_' || c == '$' || Character.isLetterOrDigit(c)

/** [name] with its ASCII letters made small: how PHP compares the names of classes, functions and namespaces. Other letters stay as they are. */
internal fun asciiLower(name: String): String {
  var at = 0
  while (at < name.length && name[at] !in 'A'..'Z') at++
  if (at == name.length) return name
  val out = StringBuilder(name.length)
  for (c in name) out.append(if (c in 'A'..'Z') c + 32 else c)
  return out.toString()
}

/** Whether two names are one in a language that takes no note of the case of ASCII letters. */
internal fun sameAsciiCase(a: String, b: String): Boolean {
  if (a.length != b.length) return false
  for (i in a.indices) {
    val x = a[i]
    val y = b[i]
    if (x != y && (if (x in 'A'..'Z') x + 32 else x) != (if (y in 'A'..'Z') y + 32 else y)) return false
  }
  return true
}
