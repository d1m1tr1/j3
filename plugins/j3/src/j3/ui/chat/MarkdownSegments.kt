package j3.ui.chat

/** A stretch of an agent's message: markdown prose, or one fenced block of code. */
sealed interface MarkdownSegment {
  data class Prose(val text: String) : MarkdownSegment

  /** [closed] is false when the fence is still open at the end of the text, as it is while a message is arriving. */
  data class Code(val language: String, val code: String, val closed: Boolean) : MarkdownSegment
}

/**
 * Splits a message at its fenced code blocks, so that code can be drawn by j3 (with its language and a copy button)
 * and everything else by the markdown renderer. A fence is three or more backticks or tildes at the start of a line,
 * indented by at most three spaces; it ends at a line holding only the same character, at least as many times. A
 * fence never closed runs to the end: a half-received message shows its code as code.
 */
fun markdownSegments(text: String): List<MarkdownSegment> {
  val segments = ArrayList<MarkdownSegment>()
  val prose = ArrayList<String>()
  val code = ArrayList<String>()
  var fence: Fence? = null

  fun flushProse() {
    // Blank lines around a block go; indentation at the start stays, because in markdown it means something.
    val joined = prose.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }.joinToString("\n").trimEnd()
    if (joined.isNotBlank()) segments += MarkdownSegment.Prose(joined)
    prose.clear()
  }

  for (raw in text.split('\n')) {
    val line = raw.removeSuffix("\r")
    val open = fence
    if (open == null) {
      val start = fenceStart(line)
      if (start == null) {
        prose += line
      }
      else {
        flushProse()
        fence = start
      }
    }
    else if (closes(line, open)) {
      segments += MarkdownSegment.Code(open.language, code.joinToString("\n"), closed = true)
      code.clear()
      fence = null
    }
    else {
      code += line
    }
  }
  fence?.let { segments += MarkdownSegment.Code(it.language, code.joinToString("\n"), closed = false) } ?: flushProse()
  return segments
}

private class Fence(val char: Char, val length: Int, val language: String)

private fun indentOf(line: String): Int = line.indexOfFirst { it != ' ' }.let { if (it < 0) line.length else it }

/** The fence a line opens, or null. Backticks later in the line mean it is inline code, not a fence. */
private fun fenceStart(line: String): Fence? {
  val indent = indentOf(line)
  if (indent > 3 || indent >= line.length) return null
  val char = line[indent]
  if (char != '`' && char != '~') return null
  var end = indent
  while (end < line.length && line[end] == char) end++
  val length = end - indent
  if (length < 3) return null
  val info = line.substring(end).trim()
  if (char == '`' && '`' in info) return null
  return Fence(char, length, info.substringBefore(' ').substringBefore('\t'))
}

private fun closes(line: String, fence: Fence): Boolean {
  val indent = indentOf(line)
  if (indent > 3) return false
  val rest = line.substring(indent).trimEnd()
  return rest.length >= fence.length && rest.all { it == fence.char }
}
