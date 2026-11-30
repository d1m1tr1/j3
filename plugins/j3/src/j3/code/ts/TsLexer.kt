package j3.code.ts

import j3.code.Tok
import j3.code.TokKind

/** What a token is inside JSX: the name of a tag, an attribute of a component, anything else inside a tag, a brace around code. */
internal const val MARK_TAG: Byte = 1
internal const val MARK_ATTR: Byte = 2
internal const val MARK_IN_TAG: Byte = 3
internal const val MARK_BRACE: Byte = 4

/** A lexer's result: the tokens, whether a string, comment, template or JSX element was still open at the end, and each token's mark in JSX (0 outside it). */
internal class TsLexed(val tokens: List<Tok>, val open: Boolean, val marks: ByteArray)

/**
 * The tokens of a TypeScript or JavaScript file, comments among them; [jsx] says whether `<Tag>` may stand where a
 * value may (`.tsx`, `.jsx`, `.js`). A regular expression is told from a division by what stands before it, a
 * template string is its pieces of text with the code of each `${…}` between them, the text between JSX tags is a
 * [TokKind.TEXT]. A statement's end is a [TokKind.SEMI], written or implied by the end of a line.
 */
fun tsTokens(text: String, jsx: Boolean): List<Tok> = tsLex(text, jsx).tokens

private fun nameStart(c: Char): Boolean = c == '_' || c == '$' || c in 'a'..'z' || c in 'A'..'Z' || (c.code >= 0x80 && Character.isLetter(c))
private fun namePart(c: Char): Boolean = nameStart(c) || c in '0'..'9' || (c.code >= 0x80 && Character.isLetterOrDigit(c))

/** The words after which a slash starts a regular expression and `<` a JSX tag, and which do not end a statement. */
private val BEFORE_VALUE = setOf("return", "typeof", "case", "in", "of", "delete", "void", "throw", "new", "else", "do", "instanceof", "yield", "await", "default", "extends")

/** The words a statement does not end with, so the end of a line after them ends nothing. */
private val NO_END = BEFORE_VALUE - "void" + setOf(
  "const", "let", "var", "function", "class", "import", "export", "from", "as", "if", "for", "while", "switch", "try", "catch", "finally", "interface", "type", "enum",
  "namespace", "module", "declare", "abstract", "public", "private", "protected", "static", "readonly", "async", "get", "set", "implements", "keyof", "infer", "is",
  "satisfies", "accessor", "override",
)

/** The words a statement does not start with: a line that starts with one goes on with the one before it. */
private val CONTINUES = setOf("in", "of", "instanceof", "as", "satisfies", "extends", "implements", "else", "catch", "finally", "from")

private val LONG = listOf("...", "===", "!==", "&&=", "||=", "??=", "**=")
private val PAIRS = listOf("=>", "?.", "==", "!=", "<=", ">=", "&&", "||", "??", "++", "--", "+=", "-=", "*=", "/=", "%=", "|=", "&=", "^=", "**")

private const val TEMPLATE = 1
private const val CODE = 2
private const val TAG = 3
private const val CHILDREN = 4
private const val CLOSING = 1
private const val SLASH = 2
private const val COMPONENT = 4
private const val NAMED = 8
private const val REGEX_MAX = 400

/**
 * The tokens. Every step takes at least one character, so it ends on any text; a regular expression is looked for
 * only a bounded way ahead and never past its line.
 */
internal fun tsLex(text: String, jsx: Boolean): TsLexed {
  val out = ArrayList<Tok>(text.length / 5 + 8)
  var marks = ByteArray(text.length / 5 + 8)
  val n = text.length
  var i = 0
  var open = false
  // The places code is nested in: a template's `${`, a JSX brace, a tag, the children of an element. For code, how many braces are open in it; for a tag, its flags.
  var kinds = IntArray(16)
  var state = IntArray(16)
  var top = 0
  var newline = false
  // Of the token before: whether a value may follow it (so `/` is a regular expression, `<` a tag) and whether a statement may end with it.
  var valueNext = true
  var ends = false
  var afterDot = false

  fun push(kind: Int, value: Int) {
    if (top == kinds.size) {
      kinds = kinds.copyOf(top * 2)
      state = state.copyOf(top * 2)
    }
    kinds[top] = kind
    state[top] = value
    top++
  }

  fun add(kind: TokKind, start: Int, end: Int, mark: Byte) {
    if (out.size == marks.size) marks = marks.copyOf(marks.size * 2)
    marks[out.size] = mark
    out += Tok(kind, start, end)
  }

  /** A token of code: before it the end of a statement where a line ended and the token before could end one and this can start one. */
  fun code(kind: TokKind, start: Int, end: Int, mark: Byte = 0) {
    if (kind == TokKind.COMMENT) {
      add(kind, start, end, 0)
      return
    }
    var word: String? = null
    if (kind == TokKind.IDENT && end - start <= 10) word = text.substring(start, end)
    if (newline && ends && mark.toInt() == 0) {
      val starts = when (kind) {
        TokKind.IDENT -> word == null || word !in CONTINUES
        TokKind.NUMBER, TokKind.STRING -> true
        TokKind.PUNCT -> text[start] == '@'
        else -> false
      }
      if (starts) {
        add(TokKind.SEMI, start, start, 0)
        valueNext = true
      }
    }
    newline = false
    add(kind, start, end, mark)
    val first = text[start]
    when (kind) {
      TokKind.IDENT -> {
        val keyword = word != null && !afterDot
        valueNext = keyword && word in BEFORE_VALUE
        ends = !(keyword && word in NO_END)
      }
      TokKind.PUNCT -> {
        val closes = end - start == 1 && (first == ')' || first == ']')
        val steps = end - start == 2 && (first == '+' || first == '-') && text[start + 1] == first
        valueNext = !closes && !steps
        // `>` too: far more often the end of a type (`Promise<void>`) than a comparison that goes on in the next line.
        ends = closes || steps || (end - start == 1 && (first == '}' || first == '>'))
      }
      TokKind.SEMI -> {
        valueNext = true
        ends = false
      }
      TokKind.TEMPLATE -> {
        valueNext = false
        ends = text[end - 1] == '`' && end - start > 0
      }
      else -> {
        valueNext = false
        ends = true
      }
    }
    afterDot = kind == TokKind.PUNCT && (first == '.' && end - start == 1 || (first == '?' && end - start == 2 && text[start + 1] == '.'))
  }

  /** The text of a template from [from] on, to its end or to the next `${`. [start] is where the piece's token begins. */
  fun template(start: Int, from: Int) {
    var j = from
    while (j < n) {
      val c = text[j]
      if (c == '\\') j = minOf(n, j + 2)
      else if (c == '`') {
        code(TokKind.TEMPLATE, start, j + 1)
        i = j + 1
        return
      }
      else if (c == '$' && j + 1 < n && text[j + 1] == '{') {
        if (j > start) code(TokKind.TEMPLATE, start, j)
        code(TokKind.PUNCT, j, j + 2)
        push(TEMPLATE, 0)
        i = j + 2
        return
      }
      else j++
    }
    open = true
    if (n > start) code(TokKind.TEMPLATE, start, n)
    ends = false
    i = n
  }

  /** Back in code after an element ended: what was written is a value. */
  fun elementEnded() {
    if (top == 0 || kinds[top - 1] == TEMPLATE || kinds[top - 1] == CODE) {
      valueNext = false
      ends = true
      afterDot = false
      newline = false
    }
  }

  while (i < n) {
    val mode = if (top == 0) 0 else kinds[top - 1]
    val c = text[i]
    val start = i
    if (mode == CHILDREN) {
      if (c == '{') {
        add(TokKind.PUNCT, i, i + 1, MARK_BRACE)
        push(CODE, 0)
        valueNext = true
        ends = false
        newline = false
        i++
      }
      else if (c == '<') {
        add(TokKind.PUNCT, i, i + 1, MARK_IN_TAG)
        i++
        if (i < n && text[i] == '/') {
          add(TokKind.PUNCT, i, i + 1, MARK_IN_TAG)
          i++
          push(TAG, CLOSING)
        }
        else push(TAG, 0)
      }
      else {
        while (i < n && text[i] != '<' && text[i] != '{') i++
        add(TokKind.TEXT, start, i, 0)
      }
      continue
    }
    if (mode == TAG) {
      val flags = state[top - 1]
      when {
        c == ' ' || c == '\t' || c == '\n' || c == '\r' -> i++
        c == '>' -> {
          add(TokKind.PUNCT, i, i + 1, MARK_IN_TAG)
          i++
          top--
          if (flags and CLOSING != 0) {
            if (top > 0 && kinds[top - 1] == CHILDREN) top--
            elementEnded()
          }
          else if (flags and SLASH != 0) elementEnded()
          else push(CHILDREN, 0)
        }
        c == '/' -> {
          add(TokKind.PUNCT, i, i + 1, MARK_IN_TAG)
          i++
          if (flags and CLOSING == 0) state[top - 1] = flags or SLASH
        }
        c == '{' -> {
          add(TokKind.PUNCT, i, i + 1, MARK_BRACE)
          i++
          push(CODE, 0)
          valueNext = true
          ends = false
          newline = false
        }
        c == '"' || c == '\'' -> {
          val close = text.indexOf(c, i + 1)
          if (close < 0) {
            open = true
            i = n
          }
          else i = close + 1
          add(TokKind.STRING, start, i, MARK_IN_TAG)
        }
        nameStart(c) -> {
          i++
          while (i < n && (namePart(text[i]) || text[i] == '-')) i++
          if (flags and NAMED == 0) {
            add(TokKind.IDENT, start, i, MARK_TAG)
            state[top - 1] = flags or NAMED or (if (c in 'A'..'Z') COMPONENT else 0)
          }
          else add(TokKind.IDENT, start, i, if (flags and COMPONENT != 0) MARK_ATTR else MARK_IN_TAG)
        }
        c == '.' && flags and NAMED != 0 && (out.isNotEmpty() && marks[out.size - 1] == MARK_TAG) -> {
          // <ui.Row>: a name with a dot is a component's, and what follows the dot is the tag's name still.
          add(TokKind.PUNCT, i, i + 1, MARK_IN_TAG)
          i++
          state[top - 1] = (flags or COMPONENT) and NAMED.inv()
        }
        else -> {
          add(TokKind.PUNCT, i, i + 1, MARK_IN_TAG)
          i++
        }
      }
      continue
    }
    val next = if (i + 1 < n) text[i + 1] else ' '
    when {
      c == '\n' -> {
        newline = true
        i++
      }
      c == ' ' || c == '\t' || c == '\r' || c == '﻿' -> i++
      c == '/' && next == '/' -> {
        i += 2
        while (i < n && text[i] != '\n') i++
        code(TokKind.COMMENT, start, i)
      }
      c == '/' && next == '*' -> {
        val close = text.indexOf("*/", i + 2)
        if (close < 0) {
          open = true
          i = n
        }
        else i = close + 2
        for (k in start until i) if (text[k] == '\n') {
          newline = true
          break
        }
        code(TokKind.COMMENT, start, i)
      }
      nameStart(c) || (c == '#' && nameStart(next) && i + 1 < n) -> {
        i++
        while (i < n && namePart(text[i])) i++
        code(TokKind.IDENT, start, i)
      }
      c in '0'..'9' || (c == '.' && next in '0'..'9' && i + 1 < n) -> {
        i++
        while (i < n) {
          val d = text[i]
          val sign = (d == '+' || d == '-') && (text[i - 1] == 'e' || text[i - 1] == 'E')
          if (!(d in '0'..'9' || d in 'a'..'z' || d in 'A'..'Z' || d == '_' || sign || (d == '.' && i + 1 < n && text[i + 1] in '0'..'9'))) break
          i++
        }
        code(TokKind.NUMBER, start, i)
      }
      c == '"' || c == '\'' -> {
        i++
        while (i < n && text[i] != c && text[i] != '\n') i += if (text[i] == '\\') 2 else 1
        if (i < n && text[i] == c) i++
        else {
          open = true
          if (i > n) i = n
        }
        code(TokKind.STRING, start, i)
      }
      c == '`' -> template(start, i + 1)
      c == '/' && valueNext -> {
        // A regular expression: to the slash that is not in a class and not escaped, on this line and not far.
        var j = i + 1
        val limit = minOf(n, i + REGEX_MAX)
        var inClass = false
        var found = false
        var ended = false
        while (j < limit) {
          val d = text[j]
          if (d == '\n') {
            ended = true
            break
          }
          if (d == '\\') {
            j += 2
            continue
          }
          if (d == '[') inClass = true
          else if (d == ']') inClass = false
          else if (d == '/' && !inClass) {
            found = true
            break
          }
          j++
        }
        if (found) {
          i = j + 1
          while (i < n && text[i] in 'a'..'z') i++
          code(TokKind.REGEX, start, i)
        }
        else if (!ended && j < n) {
          // Longer than is looked for: whether it ends is not known, so the rest of its line is not read as code.
          i = j
          while (i < n && text[i] != '\n') i++
          code(TokKind.REGEX, start, i)
        }
        else {
          i += if (next == '=') 2 else 1
          code(TokKind.PUNCT, start, i)
        }
      }
      c == '<' && jsx && valueNext && tagStarts(text, i) -> {
        add(TokKind.PUNCT, i, i + 1, MARK_IN_TAG)
        i++
        newline = false
        if (text[i] == '>') {
          add(TokKind.PUNCT, i, i + 1, MARK_IN_TAG)
          i++
          push(CHILDREN, 0)
        }
        else if (text[i] == '/') {
          add(TokKind.PUNCT, i, i + 1, MARK_IN_TAG)
          i++
          push(TAG, CLOSING)
        }
        else push(TAG, 0)
      }
      c == '{' -> {
        if (top > 0) state[top - 1]++
        i++
        code(TokKind.PUNCT, start, i)
      }
      c == '}' -> {
        i++
        if (top > 0 && state[top - 1] == 0) {
          val closed = kinds[--top]
          if (closed == TEMPLATE) {
            code(TokKind.PUNCT, start, i)
            template(i, i)
          }
          else add(TokKind.PUNCT, start, i, MARK_BRACE)
        }
        else {
          if (top > 0) state[top - 1]--
          code(TokKind.PUNCT, start, i)
        }
      }
      c == ';' -> {
        i++
        code(TokKind.SEMI, start, i)
      }
      else -> {
        i += when {
          LONG.any { text.startsWith(it, i) } -> 3
          PAIRS.any { text.startsWith(it, i) } -> 2
          else -> 1
        }
        code(TokKind.PUNCT, start, i)
      }
    }
  }
  if (top > 0) open = true
  return TsLexed(out, open, marks)
}

/** Whether the `<` at [at], standing where a value may, opens a JSX tag: before a name, `>` or `/`, and not the type parameters of an arrow function (`<T,>`, `<T extends U>`). */
private fun tagStarts(text: String, at: Int): Boolean {
  val n = text.length
  if (at + 1 >= n) return false
  val c = text[at + 1]
  if (c == '>') return true
  if (c == '/') return at + 2 < n && (nameStart(text[at + 2]) || text[at + 2] == '>')
  if (!nameStart(c)) return false
  var j = at + 2
  while (j < n && namePart(text[j]) && j - at < 200) j++
  while (j < n && (text[j] == ' ' || text[j] == '\t')) j++
  if (j < n && text[j] == ',') return false
  if (text.startsWith("extends", j) && (j + 7 >= n || !namePart(text[j + 7]))) return false
  return true
}
