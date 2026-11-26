package j3.ui.chat

enum class InlineStyle { PLAIN, BOLD, CODE }

data class InlineSpan(val text: String, val style: InlineStyle)

/**
 * The small part of Markdown that agents use inside a sentence: `**bold**` and `` `code` ``. A marker with no
 * closing partner is shown as typed, which is what a half-streamed message looks like most of the time.
 */
fun inlineSpans(text: String): List<InlineSpan> {
  val spans = ArrayList<InlineSpan>()
  val plain = StringBuilder()
  fun flush() {
    if (plain.isNotEmpty()) { spans += InlineSpan(plain.toString(), InlineStyle.PLAIN); plain.setLength(0) }
  }
  var i = 0
  while (i < text.length) {
    val marker = when {
      text[i] == '`' -> "`"
      text.startsWith("**", i) -> "**"
      else -> null
    }
    val end = if (marker == null) -1 else text.indexOf(marker, i + marker.length)
    if (marker == null || end < 0 || end == i + marker.length) {
      plain.append(text[i])
      i++
      continue
    }
    flush()
    spans += InlineSpan(text.substring(i + marker.length, end), if (marker == "`") InlineStyle.CODE else InlineStyle.BOLD)
    i = end + marker.length
  }
  flush()
  return spans
}
