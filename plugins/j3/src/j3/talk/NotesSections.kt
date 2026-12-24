package j3.talk

import j3.threads.NOTES_HEADINGS
import j3.threads.NOTES_MAX_BYTES

private data class Heading(val name: String, val start: Int, val end: Int)

/** Keep the offsets in the original text. A fenced example cannot start or end a section. */
private fun headings(text: String): List<Heading>? {
  if (text.length > NOTES_MAX_BYTES || !Charsets.UTF_8.newEncoder().canEncode(text)) return null
  if (text.toByteArray().size > NOTES_MAX_BYTES) return null
  if (text.any { it.isISOControl() && it != '\t' && it != '\r' && it != '\n' }) return null
  val result = ArrayList<Heading>()
  var fence: String? = null
  var start = if (text.startsWith('\uFEFF')) 1 else 0
  while (start < text.length) {
    val lf = text.indexOf('\n', start).let { if (it < 0) text.length else it }
    val end = if (lf < text.length && lf > start && text[lf - 1] == '\r') lf - 1 else lf
    val line = text.substring(start, end)
    if ('\r' in line || '\uFEFF' in line) return null
    val content = line.trimStart(' ')
    if (line.length - content.length <= 3) {
      val marker = content.firstOrNull()
      if (marker == '`' || marker == '~') {
        val run = content.takeWhile { it == marker }
        val rest = content.drop(run.length)
        if (fence == null && run.length >= 3 && (marker != '`' || '`' !in rest)) fence = run
        else if (fence != null && run.startsWith(fence) && rest.isBlank()) fence = null
      }
      else if (marker == '#' && fence == null) {
        val level = content.takeWhile { it == '#' }.length
        if (level <= 6 && content.getOrNull(level)?.isWhitespace() != false) {
          val title = content.trimEnd()
          val name = NOTES_HEADINGS.firstOrNull { "## $it" == title } ?: return null
          if (result.any { it.name == name }) return null
          result += Heading(name, start, end)
        }
      }
    }
    start = lf + 1
  }
  return result.takeIf { fence == null }
}

private data class Section(val start: Int, val end: Int, val body: String, val separator: String)

private fun sections(text: String): Map<String, Section>? {
  val labels = headings(text) ?: return null
  if (labels.size != NOTES_HEADINGS.size) return null
  val fallback = if (text.substringBefore('\n').endsWith('\r')) "\r\n" else "\n"
  val sections = LinkedHashMap<String, Section>()
  for ((index, label) in labels.withIndex()) {
    val end = labels.getOrNull(index + 1)?.start ?: text.length
    val raw = text.substring(label.end, end)
    val separator = when {
      raw.startsWith("\r\n") -> "\r\n"
      raw.startsWith('\n') -> "\n"
      else -> fallback
    }
    val body = raw.removePrefix(separator).trimEnd('\r', '\n')
    val stop = if (body.isEmpty()) label.end else label.end + separator.length + body.length
    sections[label.name] = Section(label.end, stop, body.replace("\r\n", "\n"), separator)
  }
  return sections
}

/** Return the four bodies with LF line breaks. An ambiguous file stays read-only. */
internal fun notesSections(text: String): Map<String, String>? = sections(text)?.mapValues { it.value.body }

/** True when [text] is valid notes body text: no headings, no open code fences, no control chars, valid UTF-8, within [NOTES_MAX_BYTES]. */
internal fun isValidNotesLine(text: String): Boolean = !text.startsWith('\uFEFF') && headings(text)?.isEmpty() == true

/** Replace one body. Keep the heading, blank separators and all unrelated bytes. */
internal fun replaceNotesSection(text: String, section: String, body: String): String? {
  val slot = sections(text)?.get(section) ?: return null
  if (body.startsWith('\uFEFF') || headings(body)?.isEmpty() != true) return null
  val normalized = body.replace("\r\n", "\n").trimEnd('\n')
  if (normalized == slot.body) return text
  val value = if (normalized.isEmpty()) "" else slot.separator + normalized.replace("\n", slot.separator)
  val updated = text.replaceRange(slot.start, slot.end, value)
  return updated.takeIf { it.toByteArray().size <= NOTES_MAX_BYTES }
}
