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
  // What stands in code is shown as it is: the marks are taken off the text between the pieces of code only.
  val out = StringBuilder(line.length)
  var plainFrom = 0
  var at = 0
  while (at < line.length) {
    if (line[at] != '`') {
      at++
      continue
    }
    // A run of ticks is one sign: it is closed by the next run of as many, and by nothing else.
    val open = tickRun(line, at)
    var close = at + open
    var found = -1
    while (close < line.length) {
      if (line[close] != '`') {
        close++
        continue
      }
      val run = tickRun(line, close)
      if (run == open) {
        found = close
        break
      }
      close += run
    }
    if (found < 0) {
      at += open
      continue
    }
    out.append(unmarked(line.substring(plainFrom, at))).append(line.substring(at + open, found).trim())
    at = found + open
    plainFrom = at
  }
  return out.append(unmarked(line.substring(plainFrom))).toString()
}

/** How many ticks stand at [from], one after the other. */
private fun tickRun(line: String, from: Int): Int {
  var end = from
  while (end < line.length && line[end] == '`') end++
  return end - from
}

private fun unmarked(text: String): String {
  var line = LINK.replace(text) { it.groupValues[1] }
  line = STRONG.replace(line) { it.groupValues[2] }
  line = STRUCK.replace(line) { it.groupValues[1] }
  return EMPHASIS.replace(line) { it.groupValues[2] }
}

private val TASK_ITEM = Regex("^(\\s*(?:[-*+]|\\d+[.)])\\s+)\\[([ xX])]\\s+")

/** List markers before a fence on the same line, including a list inside another list. */
private val BEFORE_FENCE = Regex("^\\s*(?:(?:[-*+]|\\d{1,9}[.)])\\s{1,4})++(?=[`~])")

/**
 * [markdown] with the boxes of its task lists (`- [ ] open`, `- [x] done`) written as `☐` and `☑`: the renderer
 * draws a list item and has no box of its own. Lines of a fenced block of code are left as they are. The very
 * text when it has no such item.
 */
fun taskMarks(markdown: String): String {
  if (!markdown.contains("[ ]") && !markdown.contains("[x]") && !markdown.contains("[X]")) return markdown
  // The fence that is open: its sign and how many of it. It ends at a line of that sign alone, at least as many.
  var fence: Pair<Char, Int>? = null
  var listIndent = 0
  // Whether the lines stand under an item of a list: there, four spaces in is an item of the list and not code.
  var inList = false
  var blankBefore = false
  return markdown.split('\n').joinToString("\n") { line ->
    val start = line.trimStart()
    val indent = line.length - start.length
    // A fence at the start of a list item also ends when a nonblank line leaves that item.
    if (fence != null && start.isNotEmpty() && indent < listIndent) fence = null
    val open = fence
    val marker = if (open == null) BEFORE_FENCE.find(line) else null
    val content = if (marker == null) start else line.substring(marker.range.last + 1)
    val sign = content.firstOrNull()?.takeIf { it == '`' || it == '~' }
    val run = if (sign == null) 0 else content.takeWhile { it == sign }.length
    when {
      open != null -> {
        if (sign == open.first && run >= open.second && start.substring(run).isBlank()) fence = null
        line
      }
      run >= 3 && (indent < 4 || inList) && (sign != '`' || content.indexOf('`', run) == -1) -> {
        fence = sign!! to run
        listIndent = marker?.value?.length ?: 0
        if (marker != null) inList = true
        line
      }
      start.isEmpty() -> {
        blankBefore = true
        line
      }
      else -> {
        val item = TASK_ITEM.containsMatchIn(line) || LIST_ITEM.containsMatchIn(line)
        // A line at the margin that is no item, after an empty line, ends the list.
        if (indent == 0 && !item && blankBefore) inList = false
        blankBefore = false
        val code = indent >= 4 && !inList
        if (item && !code) inList = true
        if (code) line else TASK_ITEM.replace(line) { found -> found.groupValues[1] + (if (found.groupValues[2] == " ") "☐ " else "☑ ") }
      }
    }
  }
}

private val LIST_ITEM = Regex("^\\s*(?:[-*+]|\\d+[.)])\\s+")

/**
 * The agent's list of what it will do, as a task list in Markdown: what each entry says is drawn as Markdown. The
 * lines of an entry after its first stand under its box, set in as a list item's lines are.
 */
fun planMarkdown(entries: List<j3.agents.PlanEntry>): String = entries.joinToString("\n") { entry ->
  val lines = entry.text.trim().split('\n').map { it.trimEnd() }
  val first = lines.first().ifEmpty { "(nothing)" }
  "- [${if (entry.done) "x" else " "}] " + (listOf(first) + lines.drop(1).map { if (it.isEmpty()) "" else "  $it" }).joinToString("\n")
}
