package j3.code.rust

import j3.code.Lexed
import j3.code.Tok
import j3.code.TokKind

private val KEYWORDS = setOf(
  "as", "async", "await", "break", "const", "continue", "crate", "dyn", "else", "enum", "extern", "false", "fn", "for", "if", "impl", "in",
  "let", "loop", "match", "mod", "move", "mut", "pub", "ref", "return", "self", "Self", "static", "struct", "super", "trait", "true", "type",
  "unsafe", "use", "where", "while", "yield", "box", "try",
)

/** Rust's reserved words. `union`, `macro_rules` and `default` are words only where they stand before a name, and are not here. */
internal fun rustKeyword(word: String): Boolean = word in KEYWORDS

/**
 * The tokens of a Rust file, comments among them. A lifetime or a label (`'a`) is a [TokKind.TEXT]; a character or
 * byte literal a [TokKind.STRING]; a raw name (`r#type`) is an [TokKind.IDENT] that starts after its `r#`.
 */
fun rustTokens(text: String): List<Tok> = rustLex(text).tokens

private fun identStart(c: Char): Boolean = c == '_' || Character.isLetter(c)

private fun identPart(c: Char): Boolean = c == '_' || Character.isLetterOrDigit(c)

/**
 * Rust's tokens. Every step takes at least one character, so it ends on any text. A string or block comment that is
 * not closed runs to the end of the text and is said in [Lexed.open]. Block comments nest, as Rust's do.
 */
internal fun rustLex(text: String): Lexed {
  val out = ArrayList<Tok>(text.length / 5 + 8)
  val n = text.length
  var i = 0
  var open = false
  while (i < n) {
    val c = text[i]
    val start = i
    when {
      c == ' ' || c == '\t' || c == '\r' || c == '\n' -> i++
      c == '/' && i + 1 < n && text[i + 1] == '/' -> {
        i += 2
        while (i < n && text[i] != '\n') i++
        out += Tok(TokKind.COMMENT, start, i)
      }
      c == '/' && i + 1 < n && text[i + 1] == '*' -> {
        var depth = 1
        i += 2
        while (i < n && depth > 0) {
          if (text[i] == '/' && i + 1 < n && text[i + 1] == '*') {
            depth++
            i += 2
          }
          else if (text[i] == '*' && i + 1 < n && text[i + 1] == '/') {
            depth--
            i += 2
          }
          else i++
        }
        if (depth > 0) open = true
        if (i > n) i = n
        out += Tok(TokKind.COMMENT, start, i)
      }
      (c == 'r' || c == 'b' || c == 'c') && rawString(text, i) -> {
        // r"…", r#"…"#, br"…", cr#"…"#: no escapes, closed by the quote and as many hashes.
        var j = i
        while (text[j] != 'r') j++
        j++
        var hashes = 0
        while (j < n && text[j] == '#') {
          hashes++
          j++
        }
        j++
        val close = "\"" + "#".repeat(hashes)
        val end = text.indexOf(close, j)
        if (end < 0) {
          open = true
          i = n
        }
        else i = end + close.length
        out += Tok(TokKind.STRING, start, i)
      }
      c == 'r' && i + 2 < n && text[i + 1] == '#' && identStart(text[i + 2]) && (i == 0 || !identPart(text[i - 1])) -> {
        i += 2
        val from = i
        while (i < n && identPart(text[i])) i++
        out += Tok(TokKind.IDENT, from, i)
      }
      (c == 'b' || c == 'c') && i + 1 < n && text[i + 1] == '"' && (i == 0 || !identPart(text[i - 1])) -> {
        val close = quoted(text, i + 1, '"')
        if (close < 0) open = true
        i = if (close < 0) n else close
        out += Tok(TokKind.STRING, start, i)
      }
      c == 'b' && i + 1 < n && text[i + 1] == '\'' && (i == 0 || !identPart(text[i - 1])) -> {
        val close = character(text, i + 1)
        i = if (close < 0) i + 2 else close
        out += Tok(TokKind.STRING, start, i)
      }
      identStart(c) -> {
        i++
        while (i < n && identPart(text[i])) i++
        out += Tok(TokKind.IDENT, start, i)
      }
      c in '0'..'9' -> {
        i++
        val afterDot = start > 0 && text[start - 1] == '.'
        val hex = c == '0' && i < n && (text[i] == 'x' || text[i] == 'X')
        while (i < n) {
          val d = text[i]
          val sign = (d == '+' || d == '-') && !hex && (text[i - 1] == 'e' || text[i - 1] == 'E')
          if (identPart(d) || sign) i++
          // A fraction, never a range (`1..2`), a method (`1.max(2)`) or a tuple's field (`t.0.1`).
          else if (d == '.' && !afterDot && !hex && i + 1 < n && text[i + 1] in '0'..'9') i++
          else break
        }
        out += Tok(TokKind.NUMBER, start, i)
      }
      c == '"' -> {
        val close = quoted(text, i, '"')
        if (close < 0) open = true
        i = if (close < 0) n else close
        out += Tok(TokKind.STRING, start, i)
      }
      c == '\'' -> {
        val lifetime = i + 1 < n && identStart(text[i + 1]) && run(text, i + 1).let { it >= n || text[it] != '\'' }
        if (lifetime) {
          i = run(text, i + 1)
          out += Tok(TokKind.TEXT, start, i)
        }
        else {
          // A character: closed on its line and short, else the quote stands alone and is passed over.
          val close = character(text, i)
          i = if (close < 0) i + 1 else close
          out += Tok(TokKind.STRING, start, i)
        }
      }
      else -> {
        i += when {
          text.startsWith("..=", i) || text.startsWith("...", i) -> 3
          text.startsWith("::", i) || text.startsWith("->", i) || text.startsWith("=>", i) || text.startsWith("==", i) || text.startsWith("!=", i) ||
          text.startsWith("&&", i) || text.startsWith("||", i) || text.startsWith("<=", i) || text.startsWith("..", i) -> 2
          else -> 1
        }
        out += Tok(TokKind.PUNCT, start, i)
      }
    }
  }
  return Lexed(out, open)
}

private fun run(text: String, from: Int): Int {
  var i = from
  while (i < text.length && identPart(text[i])) i++
  return i
}

/** Whether a raw string starts at [i]: `r"`, `r#…#"`, `br…`, `cr…`, the letter before not part of a name. */
private fun rawString(text: String, i: Int): Boolean {
  if (i > 0 && identPart(text[i - 1])) return false
  var j = i
  if (text[j] == 'b' || text[j] == 'c') j++
  if (j >= text.length || text[j] != 'r') return false
  j++
  var hashes = 0
  while (j < text.length && text[j] == '#' && hashes < 256) {
    hashes++
    j++
  }
  return j < text.length && text[j] == '"'
}

/** The index after a character literal whose quote is at [at]: closed within a few characters on its line, else -1. Never looks further. */
private fun character(text: String, at: Int): Int {
  var i = at + 1
  val stop = minOf(text.length, at + CHARACTER_MAX)
  while (i < stop) {
    val c = text[i]
    if (c == '\\') i += 2
    else if (c == '\'') return i + 1
    else if (c == '\n') return -1
    else i++
  }
  return -1
}

private const val CHARACTER_MAX = 16

/** The index after the closing [quote] of the literal whose opening quote is at [at], or -1 when it is not closed (a character: on its line). */
private fun quoted(text: String, at: Int, quote: Char): Int {
  var i = at + 1
  val n = text.length
  while (i < n) {
    val c = text[i]
    if (c == '\\') i += 2
    else if (c == quote) return i + 1
    else if (quote == '\'' && c == '\n') return -1
    else i++
  }
  return -1
}
