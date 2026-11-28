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

private const val PLAIN_LINE_SCAN = 4_000
private val LINE_START = Regex("^(#{1,6}\\s+|>\\s?|[-*+]\\s+(\\[[ xX]]\\s+)?|\\d+[.)]\\s+(\\[[ xX]]\\s+)?)+")
private val LINK = Regex("!?\\[([^\\]]*)]\\([^)\\s]*\\)")
private val STRONG = Regex("(\\*\\*|__)(?=\\S)(.+?)(?<=\\S)\\1")
private val STRUCK = Regex("~~(?=\\S)(.+?)(?<=\\S)~~")
private val CODE = Regex("`([^`]+)`")
private val EMPHASIS = Regex("(?<![\\w*_])([*_])(?=\\S)(.+?)(?<=\\S)\\1(?![\\w*_])")

/**
 * Text from an agent or a file for a place that has one line: a row of a list, a tab's title, the bottom bar. The
 * first line that says something, without the marks of Markdown: the signs of a heading, a quote and a list item
 * at its start, and round bold, emphasis, struck text, code and links. A sign that marks nothing stays. Only the
 * start of a long text is looked at.
 */
fun plainLine(markdown: String): String {
  val head = if (markdown.length > PLAIN_LINE_SCAN) markdown.substring(0, PLAIN_LINE_SCAN) else markdown
  var line = head.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: return ""
  line = LINE_START.replace(line, "")
  line = LINK.replace(line) { it.groupValues[1] }
  line = CODE.replace(line) { it.groupValues[1] }
  line = STRONG.replace(line) { it.groupValues[2] }
  line = STRUCK.replace(line) { it.groupValues[1] }
  line = EMPHASIS.replace(line) { it.groupValues[2] }
  return line
}

private val TASK_ITEM = Regex("^(\\s*(?:[-*+]|\\d+[.)])\\s+)\\[([ xX])]\\s+")

/**
 * [markdown] with the boxes of its task lists (`- [ ] open`, `- [x] done`) written as `☐` and `☑`: the renderer
 * draws a list item and has no box of its own. Lines of a fenced block of code are left as they are. The very
 * text when it has no such item.
 */
fun taskMarks(markdown: String): String {
  if (!markdown.contains("[ ]") && !markdown.contains("[x]") && !markdown.contains("[X]")) return markdown
  var fence: String? = null
  return markdown.split('\n').joinToString("\n") { line ->
    val start = line.trimStart()
    val mark = if (start.startsWith("```")) "```" else if (start.startsWith("~~~")) "~~~" else null
    when {
      fence != null -> { if (mark == fence) fence = null; line }
      mark != null -> { fence = mark; line }
      else -> TASK_ITEM.replace(line) { found -> found.groupValues[1] + (if (found.groupValues[2] == " ") "☐ " else "☑ ") }
    }
  }
}

/** The agent's list of what it will do, as a task list in Markdown: what each entry says is drawn as Markdown. */
fun planMarkdown(entries: List<j3.agents.PlanEntry>): String =
  entries.joinToString("\n") { entry -> "- [${if (entry.done) "x" else " "}] " + entry.text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ") }
