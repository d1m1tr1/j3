package j3.permissions.rules

/** In a word's text: where the shell would put any run of characters (`*`, a brace list), any one character (`?`, `[…]`), what a substitution gives, a control character. No pattern holds any of them. */
internal const val ANY_RUN = '\u0001'
internal const val ANY_ONE = '\u0002'
internal const val SUBSTITUTED = '\u0003'
internal const val CONTROL = '\u0004'

internal const val COMMAND_MAX = 200_000
private const val SEGMENTS_MAX = 5_000
private const val LEVELS_MAX = 32
private const val LOOK_AHEAD = 200

/** One word of a command as the shell would hand it on: without its quotes and escapes. [spaced] says it holds white space (so it was quoted), [wild] that it holds a wildcard written outside quotes. */
internal class ShellWord(val text: String, val spaced: Boolean, val wild: Boolean)

internal class ShellSegment(val words: List<ShellWord>)

/**
 * A command as far as j3 follows it: every simple command it holds ([segments]) — those between `;`, `&&`, `||`,
 * `|`, `&` and line breaks, and those inside `$(…)`, backticks and brackets — and whether all of it was followed
 * ([followed]). It was not when it holds a substitution (`$x`, `$(…)`, backticks: what they give is not known), a
 * here-document, a quote or bracket left open, a function, a control character, or more than j3 goes through.
 * [comments] are the texts after a `#` that starts a word, each to the end of its line: no part of the command to most
 * shells, and read apart, so that a quote in one opens nothing.
 */
internal class ShellScan(val segments: List<ShellSegment>, val followed: Boolean, val comments: List<String> = emptyList())

private class Level(val close: Char, val substitution: Boolean) {
  val words = ArrayList<ShellWord>()
  val word = StringBuilder()
  var started = false
  var spaced = false
  var wild = false
  var quoted = false
  var skipNext = false
}

/** What ends the look ahead for the end of `[…]` or `{…}`: with a substitution, a quote or an escape inside, the list is not passed over but read character by character. */
private fun notInList(q: Char): Boolean =
  q == ' ' || q == '\t' || q == '\n' || q == '\r' || q == ';' || q == '&' || q == '|' || q == '$' || q == '`' || q == '\'' || q == '"' || q == '\\' || q == '(' || q == ')' || q == '<' || q == '>'

/** Reads [command] once, in time in proportion to its length. Never throws. */
internal fun scanShell(command: String): ShellScan {
  if (command.length > COMMAND_MAX) return ShellScan(emptyList(), false)
  val n = command.length
  val segments = ArrayList<ShellSegment>()
  val comments = ArrayList<String>()
  var followed = true
  val levels = ArrayList<Level>()
  var level = Level(0.toChar(), false)
  levels += level

  fun endWord() {
    if (!level.started) return
    val text = level.word.toString()
    if (level.skipNext) level.skipNext = false
    else level.words += ShellWord(text, level.spaced, level.wild)
    level.word.setLength(0)
    level.started = false
    level.spaced = false
    level.wild = false
  }

  fun endSegment() {
    endWord()
    level.skipNext = false
    if (level.words.isEmpty()) return
    if (segments.size < SEGMENTS_MAX) segments += ShellSegment(ArrayList(level.words)) else followed = false
    level.words.clear()
  }

  fun put(c: Char) {
    level.word.append(c)
    level.started = true
  }

  fun open(close: Char, substitution: Boolean): Boolean {
    if (levels.size >= LEVELS_MAX) {
      followed = false
      return false
    }
    level = Level(close, substitution)
    levels += level
    return true
  }

  fun close() {
    if (level.quoted) followed = false
    endSegment()
    val inner = levels.removeAt(levels.size - 1)
    level = levels[levels.size - 1]
    if (inner.substitution) put(SUBSTITUTED)
  }

  var i = 0
  while (i < n) {
    val c = command[i]
    if ((c < ' ' && c != '\n' && c != '\r' && c != '\t') || c == '\u007f') {
      followed = false
      put(CONTROL)
      i++
      continue
    }
    if (c == '`') {
      followed = false
      if (level.close == '`') close() else if (!open('`', true)) put(SUBSTITUTED)
      i++
      continue
    }
    if (c == '$') {
      val next = if (i + 1 < n) command[i + 1] else ' '
      when {
        next == '(' -> {
          followed = false
          if (!open(')', true)) put(SUBSTITUTED)
          i += 2
        }
        next == '{' -> {
          followed = false
          val end = command.indexOf('}', i + 2)
          put(SUBSTITUTED)
          i = if (end < 0) n else end + 1
        }
        next.isLetterOrDigit() || next == '_' || next in "@*#?\$!-" -> {
          followed = false
          put(SUBSTITUTED)
          i += 2
          if (next.isLetter() || next == '_') while (i < n && (command[i].isLetterOrDigit() || command[i] == '_')) i++
        }
        next == '\'' || next == '"' -> {
          // `$'…'` is read with escapes of its own, which are not followed.
          followed = false
          put(SUBSTITUTED)
          i++
        }
        else -> {
          put('$')
          i++
        }
      }
      continue
    }
    if (level.quoted) {
      when (c) {
        '"' -> level.quoted = false
        '\\' -> {
          if (i + 1 >= n) followed = false
          else {
            val next = command[i + 1]
            if (next == '\n') Unit
            else if (next == '$' || next == '`' || next == '"' || next == '\\') put(next)
            else {
              put('\\')
              i--
            }
            i++
          }
        }
        else -> {
          put(c)
          if (c == ' ' || c == '\t' || c == '\n' || c == '\r') level.spaced = true
        }
      }
      i++
      continue
    }
    when (c) {
      '\'' -> {
        val end = command.indexOf('\'', i + 1)
        val stop = if (end < 0) n else end
        if (end < 0) followed = false
        level.started = true
        for (k in i + 1 until stop) {
          val q = command[k]
          if ((q < ' ' && q != '\n' && q != '\r' && q != '\t') || q == '\u007f') {
            followed = false
            level.word.append(CONTROL)
          }
          else {
            level.word.append(q)
            if (q == ' ' || q == '\t' || q == '\n' || q == '\r') level.spaced = true
          }
        }
        i = stop
      }
      '"' -> {
        level.quoted = true
        level.started = true
      }
      '\\' -> {
        if (i + 1 >= n) followed = false
        else {
          val next = command[i + 1]
          if (next != '\n') {
            if ((next < ' ' && next != '\t') || next == '\u007f') {
              followed = false
              put(CONTROL)
            }
            else {
              put(next)
              if (next == ' ' || next == '\t') level.spaced = true
            }
          }
          i++
        }
      }
      ' ', '\t' -> endWord()
      '\n', '\r', ';', '|' -> endSegment()
      '&' -> {
        if (i + 1 < n && command[i + 1] == '>') {
          // `&>file`: both outputs to a file.
          endWord()
          level.skipNext = true
          i++
          while (i + 1 < n && command[i + 1] == '>') i++
        }
        else endSegment()
      }
      '<', '>' -> {
        // A number before it is the output's, not a word of the command.
        if (level.started && !level.spaced && !level.wild && level.word.isNotEmpty() && level.word.all { it in '0'..'9' }) {
          level.word.setLength(0)
          level.started = false
        }
        endWord()
        var k = i + 1
        if (c == '<' && k < n && command[k] == '<') followed = false
        while (k < n && (command[k] == '<' || command[k] == '>' || command[k] == '&' || command[k] == '|')) k++
        if (k < n && command[k] == '(') followed = false
        else level.skipNext = true
        i = k - 1
      }
      '(' -> {
        var k = i + 1
        while (k < n && (command[k] == ' ' || command[k] == '\t')) k++
        // `name()` declares a function: what runs when it is called is not followed.
        if (k < n && command[k] == ')') followed = false
        if (open(')', false)) Unit else endSegment()
      }
      ')' -> {
        if (level.close == ')') close()
        else {
          followed = false
          endSegment()
        }
      }
      '*' -> {
        put(ANY_RUN)
        level.wild = true
      }
      '?' -> {
        put(ANY_ONE)
        level.wild = true
      }
      '[' -> {
        var k = i + 1
        var end = -1
        while (k < n && k - i < LOOK_AHEAD) {
          val q = command[k]
          if (q == ']' && k > i + 1) {
            end = k
            break
          }
          if (notInList(q)) break
          k++
        }
        if (end < 0) put('[')
        else {
          put(ANY_ONE)
          level.wild = true
          i = end
        }
      }
      '{' -> {
        var k = i + 1
        var end = -1
        var list = false
        var depth = 1
        while (k < n && k - i < LOOK_AHEAD) {
          val q = command[k]
          if (notInList(q)) break
          if (q == ',' || (q == '.' && k + 1 < n && command[k + 1] == '.')) list = true
          if (q == '{') depth++
          if (q == '}' && --depth == 0) {
            end = k
            break
          }
          k++
        }
        if (end < 0 || !list) put('{')
        else {
          put(ANY_RUN)
          level.wild = true
          i = end
        }
      }
      '#' -> {
        // At the start of a word the rest of the line is a comment to most shells: the command ends here, and the line's rest is kept to be read apart.
        if (level.started) put(c)
        else {
          endSegment()
          var end = i + 1
          while (end < n && command[end] != '\n' && command[end] != '\r') end++
          if (end > i + 1 && comments.size < SEGMENTS_MAX) comments += command.substring(i + 1, end)
          i = end - 1
        }
      }
      else -> put(c)
    }
    i++
  }
  if (level.quoted || levels.size > 1) followed = false
  while (true) {
    endSegment()
    if (levels.size == 1) break
    levels.removeAt(levels.size - 1)
    level = levels[levels.size - 1]
  }
  return ShellScan(segments, followed, comments)
}

/** [pattern] with `*` for any run of characters, everything else literal, against all of [text]: in time in proportion to the two, for the patterns people write. */
internal fun starMatches(pattern: String, text: String): Boolean {
  val first = pattern.indexOf('*')
  if (first < 0) return pattern == text
  if (!text.startsWith(pattern.substring(0, first))) return false
  val last = pattern.lastIndexOf('*')
  val tail = pattern.substring(last + 1)
  var at = first
  val end = text.length - tail.length
  if (end < at || !text.endsWith(tail)) return false
  var p = first + 1
  while (p <= last) {
    val next = pattern.indexOf('*', p)
    val piece = pattern.substring(p, next)
    if (piece.isNotEmpty()) {
      val found = text.indexOf(piece, at)
      if (found < 0 || found + piece.length > end) return false
      at = found + piece.length
    }
    p = next + 1
  }
  return true
}

/** Whether some text fits both [pattern] (`*` any run) and [text], in which [ANY_RUN] stands for any run and [ANY_ONE] for any one character: whether what the shell makes of a word with wildcards may be what the pattern names. */
internal fun mayMatch(pattern: String, text: String): Boolean {
  val n = pattern.length
  val m = text.length
  // Most texts differ from a pattern in their first letters: said before anything is set up.
  var k = 0
  while (k < n && k < m && pattern[k] != '*' && text[k] != ANY_RUN) {
    if (text[k] != ANY_ONE && text[k] != pattern[k]) return false
    k++
  }
  var now = BooleanArray(m + 1)
  var next = BooleanArray(m + 1)
  now[0] = true
  for (i in 0..n) {
    next.fill(false)
    val star = i < n && pattern[i] == '*'
    var any = false
    for (j in 0..m) {
      if (!now[j]) continue
      any = true
      if (i == n && j == m) return true
      val run = j < m && text[j] == ANY_RUN
      // The text's run takes nothing, or the pattern's next character.
      if (run) {
        now[j + 1] = true
        if (i < n) next[j] = true
      }
      if (star) {
        // The pattern's star takes nothing, or the text's next character.
        next[j] = true
        if (j < m) now[j + 1] = true
      }
      else if (i < n && j < m && !run && (text[j] == ANY_ONE || text[j] == pattern[i])) next[j + 1] = true
    }
    if (!any) return false
    val swap = now
    now = next
    next = swap
  }
  return false
}
