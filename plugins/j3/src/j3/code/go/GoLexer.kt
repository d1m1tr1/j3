package j3.code.go

import j3.code.Lexed
import j3.code.Tok
import j3.code.TokKind

private val KEYWORDS = setOf(
  "break", "case", "chan", "const", "continue", "default", "defer", "else", "fallthrough", "for", "func", "go", "goto", "if", "import",
  "interface", "map", "package", "range", "return", "select", "struct", "switch", "type", "var",
)

/** The keywords after which a line's end still ends the statement. */
private val ENDING = setOf("break", "continue", "fallthrough", "return")

internal fun goKeyword(word: String): Boolean = word in KEYWORDS

/** The tokens of a Go file, comments among them. A statement's end, written or implied by the end of a line, is a [TokKind.SEMI]. */
fun goTokens(text: String): List<Tok> = goLex(text).tokens

/**
 * Go's tokens. Every step takes at least one character, so it ends on any text. A string or comment that is not
 * closed ends where its line or the text ends and is said in [Lexed.open].
 */
internal fun goLex(text: String): Lexed {
  val out = ArrayList<Tok>(text.length / 5 + 8)
  val n = text.length
  var i = 0
  var open = false
  // Whether the end of the line would end a statement here (Go's rule of the implied semicolon).
  var ends = false
  while (i < n) {
    val c = text[i]
    val start = i
    when {
      c == '\n' -> {
        if (ends) out += Tok(TokKind.SEMI, i, i)
        ends = false
        i++
      }
      c == ' ' || c == '\t' || c == '\r' -> i++
      c == '/' && i + 1 < n && text[i + 1] == '/' -> {
        i += 2
        while (i < n && text[i] != '\n') i++
        out += Tok(TokKind.COMMENT, start, i)
      }
      c == '/' && i + 1 < n && text[i + 1] == '*' -> {
        val close = text.indexOf("*/", i + 2)
        if (close < 0) {
          open = true
          i = n
        }
        else i = close + 2
        out += Tok(TokKind.COMMENT, start, i)
        if (ends && newlineIn(text, start, i)) {
          out += Tok(TokKind.SEMI, i, i)
          ends = false
        }
      }
      Character.isLetter(c) || c == '_' -> {
        i++
        while (i < n && (Character.isLetterOrDigit(text[i]) || text[i] == '_')) i++
        out += Tok(TokKind.IDENT, start, i)
        ends = if (i - start in 2..11 && c in 'a'..'z') text.substring(start, i).let { it !in KEYWORDS || it in ENDING } else true
      }
      c in '0'..'9' || (c == '.' && i + 1 < n && text[i + 1] in '0'..'9') -> {
        i++
        while (i < n) {
          val d = text[i]
          val sign = (d == '+' || d == '-') && text[i - 1].let { it == 'e' || it == 'E' || it == 'p' || it == 'P' }
          if (!(Character.isLetterOrDigit(d) || d == '.' || d == '_' || sign)) break
          // `1..` is not a number going on: Go has no such form, but a half-written line may.
          if (d == '.' && i + 1 < n && text[i + 1] == '.') break
          i++
        }
        out += Tok(TokKind.NUMBER, start, i)
        ends = true
      }
      c == '"' || c == '\'' -> {
        i++
        while (i < n && text[i] != c && text[i] != '\n') i += if (text[i] == '\\' && i + 1 < n && text[i + 1] != '\n') 2 else 1
        if (i < n && text[i] == c) i++ else open = true
        if (i > n) i = n
        out += Tok(TokKind.STRING, start, i)
        ends = true
      }
      c == '`' -> {
        val close = text.indexOf('`', i + 1)
        if (close < 0) {
          open = true
          i = n
        }
        else i = close + 1
        out += Tok(TokKind.STRING, start, i)
        ends = true
      }
      c == ';' -> {
        i++
        out += Tok(TokKind.SEMI, start, i)
        ends = false
      }
      else -> {
        i += when {
          text.startsWith("...", i) -> 3
          text.startsWith(":=", i) || text.startsWith("++", i) || text.startsWith("--", i) || text.startsWith("<-", i) -> 2
          else -> 1
        }
        out += Tok(TokKind.PUNCT, start, i)
        ends = c == ')' || c == ']' || c == '}' || (i - start == 2 && (c == '+' || c == '-'))
      }
    }
  }
  if (ends) out += Tok(TokKind.SEMI, n, n)
  return Lexed(out, open)
}

private fun newlineIn(text: String, from: Int, to: Int): Boolean {
  for (i in from until to) if (text[i] == '\n') return true
  return false
}
