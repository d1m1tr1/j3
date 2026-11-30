package j3.code.php

import j3.code.Lexed
import j3.code.Tok
import j3.code.TokKind

/** Whether a PHP name can start with [c]: a letter, `_`, or any character beyond ASCII. */
internal fun phpNameStart(c: Char): Boolean = c == '_' || c in 'a'..'z' || c in 'A'..'Z' || c.code >= 0x80

internal fun phpNamePart(c: Char): Boolean = phpNameStart(c) || c in '0'..'9'

/**
 * The tokens of a PHP file, comments among them. What lies outside `<?php … ?>` and `<?= … ?>` is one
 * [TokKind.TEXT]; a `?>` ends a statement and is a [TokKind.SEMI]. A name with its namespace (`\App\Store\Repo`) is
 * one [TokKind.IDENT], `$name` a [TokKind.VARIABLE]. A heredoc and a nowdoc are one string; in a heredoc and between
 * double quotes a plain `$name` is a variable of its own between the pieces of the string.
 */
fun phpTokens(text: String): List<Tok> = phpLex(text).tokens

private val LONG = listOf("?->", "...", "===", "!==", "<=>", "**=", "??=", "<<=", ">>=")
private val PAIRS = listOf("->", "::", "=>", "==", "!=", "<>", "<=", ">=", "&&", "||", "??", "+=", "-=", "*=", "/=", ".=", "%=", "|=", "&=", "^=", "++", "--", "**", "<<", ">>")

/**
 * PHP's tokens. Every step takes at least one character, so it ends on any text. A string, a comment or a heredoc
 * that is not closed ends where the text ends and is said in [Lexed.open].
 */
internal fun phpLex(text: String): Lexed {
  val out = ArrayList<Tok>(text.length / 5 + 8)
  val n = text.length
  var i = 0
  var open = false
  var code = false

  /** A string with variables in it, from [start]; [from] is where its text begins, [close] ends it (0: [until] does). Gives the index after it. */
  fun pieces(start: Int, from: Int, close: Char, until: Int): Int {
    var piece = start
    var j = from
    val stop = if (close == 0.toChar()) until else n
    while (j < stop && (close == 0.toChar() || text[j] != close)) {
      val c = text[j]
      if (c == '\\') j = minOf(stop, j + 2)
      else if (c == '$' && j + 1 < stop && phpNameStart(text[j + 1])) {
        if (j > piece) out += Tok(TokKind.STRING, piece, j)
        val name = j
        j += 2
        while (j < stop && phpNamePart(text[j])) j++
        out += Tok(TokKind.VARIABLE, name, j)
        piece = j
      }
      else j++
    }
    if (close != 0.toChar()) {
      if (j < n) j++ else open = true
    }
    if (j > piece) out += Tok(TokKind.STRING, piece, j)
    return j
  }

  while (i < n) {
    if (!code) {
      var at = text.indexOf("<?", i)
      while (at >= 0 && !(text.startsWith("<?php", at) || text.startsWith("<?=", at))) at = text.indexOf("<?", at + 2)
      val stop = if (at < 0) n else at
      if (stop > i) out += Tok(TokKind.TEXT, i, stop)
      if (at < 0) break
      i = at + if (text[at + 2] == '=') 3 else 5
      code = true
      continue
    }
    val c = text[i]
    val start = i
    val next = if (i + 1 < n) text[i + 1] else ' '
    when {
      c == ' ' || c == '\t' || c == '\n' || c == '\r' -> i++
      c == '?' && next == '>' -> {
        i += 2
        out += Tok(TokKind.SEMI, start, i)
        code = false
      }
      c == '#' && next == '[' -> {
        i += 2
        out += Tok(TokKind.PUNCT, start, i)
      }
      c == '#' || (c == '/' && next == '/') -> {
        while (i < n && text[i] != '\n' && !(text[i] == '?' && i + 1 < n && text[i + 1] == '>')) i++
        out += Tok(TokKind.COMMENT, start, i)
      }
      c == '/' && next == '*' -> {
        val close = text.indexOf("*/", i + 2)
        if (close < 0) {
          open = true
          i = n
        }
        else i = close + 2
        out += Tok(TokKind.COMMENT, start, i)
      }
      c == '$' && phpNameStart(next) && i + 1 < n -> {
        i += 2
        while (i < n && phpNamePart(text[i])) i++
        out += Tok(TokKind.VARIABLE, start, i)
      }
      phpNameStart(c) || (c == '\\' && i + 1 < n && phpNameStart(next)) -> {
        i += if (c == '\\') 2 else 1
        while (i < n) {
          if (phpNamePart(text[i])) i++
          else if (text[i] == '\\' && i + 1 < n && phpNameStart(text[i + 1])) i += 2
          else break
        }
        out += Tok(TokKind.IDENT, start, i)
      }
      c in '0'..'9' || (c == '.' && next in '0'..'9' && i + 1 < n) -> {
        i++
        while (i < n) {
          val d = text[i]
          val sign = (d == '+' || d == '-') && (text[i - 1] == 'e' || text[i - 1] == 'E')
          if (!(d in '0'..'9' || d in 'a'..'z' || d in 'A'..'Z' || d == '_' || sign || (d == '.' && i + 1 < n && text[i + 1] in '0'..'9'))) break
          i++
        }
        out += Tok(TokKind.NUMBER, start, i)
      }
      c == '\'' -> {
        i++
        while (i < n && text[i] != '\'') i += if (text[i] == '\\') 2 else 1
        if (i < n) i++
        else {
          open = true
          i = n
        }
        out += Tok(TokKind.STRING, start, i)
      }
      c == '"' || c == '`' -> i = pieces(start, i + 1, c, n)
      c == '<' && text.startsWith("<<<", i) -> {
        // <<<LABEL, <<<"LABEL" or <<<'LABEL' (a nowdoc), then the end of the line.
        var j = i + 3
        while (j < n && (text[j] == ' ' || text[j] == '\t')) j++
        val quote = if (j < n && (text[j] == '\'' || text[j] == '"')) text[j++] else 0.toChar()
        val label = j
        if (j < n && phpNameStart(text[j])) while (j < n && phpNamePart(text[j])) j++
        val labelEnd = j
        if (quote != 0.toChar() && j < n && text[j] == quote) j++
        if (j < n && text[j] == '\r') j++
        if (labelEnd == label || labelEnd - label > 200 || j >= n || text[j] != '\n') {
          i += 3
          out += Tok(TokKind.PUNCT, start, i)
        }
        else {
          // The body ends at the line that starts, after blanks, with the label.
          val word = text.substring(label, labelEnd)
          var line = j + 1
          var end = -1
          while (line <= n) {
            var k = line
            while (k < n && (text[k] == ' ' || text[k] == '\t')) k++
            if (text.startsWith(word, k) && (k + word.length >= n || !phpNamePart(text[k + word.length]))) {
              end = k + word.length
              break
            }
            val nl = text.indexOf('\n', line)
            if (nl < 0) break
            line = nl + 1
          }
          if (end < 0) {
            open = true
            end = n
          }
          if (quote == '\'') out += Tok(TokKind.STRING, start, end) else pieces(start, j, 0.toChar(), end)
          i = end
        }
      }
      c == ';' -> {
        i++
        out += Tok(TokKind.SEMI, start, i)
      }
      else -> {
        i += when {
          LONG.any { text.startsWith(it, i) } -> 3
          PAIRS.any { text.startsWith(it, i) } -> 2
          else -> 1
        }
        out += Tok(TokKind.PUNCT, start, i)
      }
    }
  }
  return Lexed(out, open)
}
