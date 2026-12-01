package j3.code.swift

import j3.code.Lexed
import j3.code.Tok
import j3.code.TokKind
import j3.code.namePart
import j3.code.nameStart

/** The words after which the next line still belongs to the statement. */
private val CONTINUING = setOf("else", "where", "catch", "as", "is", "in", "throws", "rethrows")

/** The characters an operator is made of, the angle brackets and the dot apart: those are tokens by themselves. */
private fun operatorChar(c: Char): Boolean = c == '=' || c == '!' || c == '+' || c == '-' || c == '*' || c == '/' || c == '%' || c == '&' || c == '|' || c == '^' || c == '~' || c == '?'

/** A string that an interpolation stands in: how many `#` delimit it, whether it is one of three quotes, and how many parentheses are open inside the interpolation. */
private class OpenString(val hashes: Int, val multi: Boolean) {
  var depth = 0
}

/** The tokens of a Swift file, comments among them. A statement's end, written or implied by the end of a line, is a [TokKind.SEMI]. */
fun swiftTokens(text: String): List<Tok> = swiftLex(text).tokens

/**
 * Swift's tokens. A string is a [TokKind.STRING] for each stretch of its text; what stands in `\( … )` is lexed as
 * code between a `(` and a `)` of its own, however deep strings and interpolations nest. A line `#if …`, `#elseif …`,
 * `#else` or `#endif` is one [TokKind.TEXT]; any other `#word` one punctuation token. Comments nest. Every step
 * takes at least one character, so it ends on any text; a string or comment that is not closed is said in [Lexed.open].
 */
internal fun swiftLex(text: String): Lexed {
  val out = ArrayList<Tok>(text.length / 5 + 8)
  val n = text.length
  var i = 0
  var open = false
  val strings = ArrayList<OpenString>()
  // Whether the last token could end a statement, and where the line ended after it (-1: no line has ended since).
  var ends = false
  var lineEnd = -1
  // Whether a condition's line goes on after a comment in it: what stands there is the condition's, not code.
  var condition = false

  fun emit(kind: TokKind, start: Int, end: Int, continues: Boolean, endsAfter: Boolean) {
    if (kind != TokKind.COMMENT) {
      if (lineEnd >= 0 && !continues) out += Tok(TokKind.SEMI, lineEnd, lineEnd)
      lineEnd = -1
      ends = endsAfter
    }
    out += Tok(kind, start, end)
  }

  /** Reads a string's text from [from] on; gives where the lexing goes on. Stops before an interpolation, which is then open. */
  fun stringText(from: Int, start: Int, state: OpenString): Int {
    var k = from
    while (k < n) {
      val c = text[k]
      if (c == '\n' && !state.multi) {
        open = true
        emit(TokKind.STRING, start, k, true, true)
        return k
      }
      if (c == '\\') {
        var h = k + 1
        var hashes = 0
        while (hashes < state.hashes && h < n && text[h] == '#') {
          h++
          hashes++
        }
        if (hashes == state.hashes) {
          if (h < n && text[h] == '(') {
            if (k > start) emit(TokKind.STRING, start, k, true, false)
            emit(TokKind.PUNCT, h, h + 1, true, false)
            strings += state
            state.depth = 0
            return h + 1
          }
          // An escaped character is not what ends the string; a line's end still ends a string of one line.
          k = if (h < n && text[h] != '\n') h + 1 else h
          continue
        }
        k++
        continue
      }
      if (c == '"') {
        val quotes = if (state.multi) 3 else 1
        if (!state.multi || text.startsWith("\"\"\"", k)) {
          var h = k + quotes
          var hashes = 0
          while (hashes < state.hashes && h < n && text[h] == '#') {
            h++
            hashes++
          }
          if (hashes == state.hashes) {
            emit(TokKind.STRING, start, h, true, true)
            return h
          }
        }
      }
      k++
    }
    open = true
    emit(TokKind.STRING, start, n, true, true)
    return n
  }

  while (i < n) {
    val c = text[i]
    val start = i
    if (condition && c != '\n' && !(c == '/' && i + 1 < n && (text[i + 1] == '/' || text[i + 1] == '*'))) {
      i++
      continue
    }
    when {
      c == '\n' -> {
        condition = false
        if (ends && lineEnd < 0) lineEnd = i
        i++
      }
      c == ' ' || c == '\t' || c == '\r' -> i++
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
          else {
            if (text[i] == '\n') condition = false
            if (text[i] == '\n' && ends && lineEnd < 0) lineEnd = i
            i++
          }
        }
        if (depth > 0) open = true
        out += Tok(TokKind.COMMENT, start, i)
      }
      c == '"' || (c == '#' && rawStringAt(text, i)) -> {
        var hashes = 0
        while (text[i] == '#') {
          i++
          hashes++
        }
        val multi = text.startsWith("\"\"\"", i)
        if (lineEnd >= 0) {
          out += Tok(TokKind.SEMI, lineEnd, lineEnd)
          lineEnd = -1
        }
        i = stringText(i + (if (multi) 3 else 1), start, OpenString(hashes, multi))
      }
      c == '#' -> {
        // A run of `#` that opens no raw string is passed in one step, so that it is looked through once.
        while (i + 1 < n && text[i + 1] == '#') i++
        i++
        while (i < n && namePart(text[i])) i++
        val word = if (i - start > 24) "" else text.substring(start + 1, i)
        if (word == "if" || word == "elseif" || word == "else" || word == "endif") {
          // To the end of the line, or to a comment on it: that one may go on over the lines that follow.
          while (i < n && text[i] != '\n' && !(text[i] == '/' && i + 1 < n && (text[i + 1] == '*' || text[i + 1] == '/'))) i++
          condition = i < n && text[i] != '\n'
          emit(TokKind.TEXT, start, i, false, false)
          // What follows a condition starts a statement of its own.
          lineEnd = -1
        }
        else emit(TokKind.PUNCT, start, i, false, word.isNotEmpty())
      }
      c == '`' -> {
        // A name written in backticks is that name, whatever word of the language it is.
        var k = i + 1
        while (k < n && namePart(text[k])) k++
        if (k > i + 1 && k < n && text[k] == '`') {
          emit(TokKind.IDENT, i + 1, k, false, true)
          i = k + 1
        }
        else {
          emit(TokKind.PUNCT, i, i + 1, false, false)
          i++
        }
      }
      nameStart(c) -> {
        i++
        while (i < n && namePart(text[i])) i++
        emit(TokKind.IDENT, start, i, i - start <= 8 && text.substring(start, i) in CONTINUING, true)
      }
      c in '0'..'9' -> {
        i++
        while (i < n) {
          val d = text[i]
          if (d.isLetterOrDigit() || d == '_') i++
          else if (d == '.' && i + 1 < n && text[i + 1] in '0'..'9') i++
          else if ((d == '+' || d == '-') && (text[i - 1] == 'e' || text[i - 1] == 'E' || text[i - 1] == 'p' || text[i - 1] == 'P') && !text.startsWith("0x", start)) i++
          else break
        }
        emit(TokKind.NUMBER, start, i, false, true)
      }
      c == '(' || c == '[' || c == '{' -> {
        if (c == '(' && strings.isNotEmpty()) strings.last().depth++
        // A brace on the next line is the body of what stands before it.
        emit(TokKind.PUNCT, i, i + 1, c == '{', false)
        i++
      }
      c == ')' && strings.isNotEmpty() && strings.last().depth == 0 -> {
        // The interpolation ends and the string goes on.
        val state = strings.removeAt(strings.size - 1)
        emit(TokKind.PUNCT, i, i + 1, true, false)
        i = stringText(i + 1, i + 1, state)
      }
      c == ')' || c == ']' || c == '}' -> {
        if (c == ')' && strings.isNotEmpty()) strings.last().depth--
        emit(TokKind.PUNCT, i, i + 1, c != '}', true)
        i++
      }
      c == ';' -> {
        lineEnd = -1
        ends = false
        out += Tok(TokKind.SEMI, i, i + 1)
        i++
      }
      c == '.' -> {
        if (text.startsWith("...", i) || text.startsWith("..<", i)) i += 3 else i++
        // A line that starts with a dot goes on with the chain before it.
        emit(TokKind.PUNCT, start, i, true, i - start == 3 && text[start + 2] == '.')
      }
      c == '-' && i + 1 < n && text[i + 1] == '>' -> {
        i += 2
        emit(TokKind.PUNCT, start, i, true, false)
      }
      c == '<' || c == '>' -> {
        i++
        if (i < n && text[i] == '=') i++
        val spaced = i < n && (text[i] == ' ' || text[i] == '\n' || text[i] == '\t')
        emit(TokKind.PUNCT, start, i, spaced, c == '>' && i - start == 1)
      }
      operatorChar(c) -> {
        i++
        while (i < n && operatorChar(text[i]) && !(text[i] == '/' && i + 1 < n && (text[i + 1] == '/' || text[i + 1] == '*'))) i++
        // An operator with a blank after it joins two sides; without one it stands before a value, which starts a statement.
        val spaced = i >= n || text[i] == ' ' || text[i] == '\n' || text[i] == '\t' || text[i] == '\r'
        val postfix = i - start == 1 && (c == '?' || c == '!') && start > 0 && !text[start - 1].isWhitespace()
        emit(TokKind.PUNCT, start, i, spaced || postfix, postfix)
      }
      c == ',' || c == ':' -> {
        emit(TokKind.PUNCT, i, i + 1, true, false)
        i++
      }
      else -> {
        emit(TokKind.PUNCT, i, i + 1, false, false)
        i++
      }
    }
  }
  if (strings.isNotEmpty()) open = true
  return Lexed(out, open)
}

/** Whether a raw string starts at the `#` at [at]: `#"`, `##"`, with any number of `#`. A run that opens none is passed whole by the caller, so no run is looked through twice. */
private fun rawStringAt(text: String, at: Int): Boolean {
  var k = at
  while (k < text.length && text[k] == '#') k++
  return k < text.length && text[k] == '"'
}
