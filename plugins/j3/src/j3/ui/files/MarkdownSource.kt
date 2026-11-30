package j3.ui.files

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a stretch of the source of a Markdown file is, for its colour: the line of a heading, or code. */
enum class SourceKind { HEADING, CODE }

/** [start] until [end] of the text is [kind]. */
data class SourceSpan(val start: Int, val end: Int, val kind: SourceKind)

/** The source is coloured in at most this many stretches: a file with more keeps the rest plain. */
const val SOURCE_MAX_SPANS = 4_000

/**
 * The stretches of the source [text] of a Markdown file that the boards colour: the whole line of a heading
 * (`#` to `######`, then a space or the end), code between backticks on one line, and a fenced block from its first
 * line to its last. In order, none over another. Only the first [max] characters are looked at, and no more than
 * [SOURCE_MAX_SPANS] stretches are told: the preview draws that much too.
 */
fun markdownSourceSpans(text: CharSequence, max: Int = PREVIEW_MAX_CHARS): List<SourceSpan> {
  val spans = ArrayList<SourceSpan>()
  val limit = minOf(text.length, max)
  var at = 0
  // Inside a fenced block: where it began, and the mark and the length of its fence.
  var fenceStart = -1
  var fenceMark = ' '
  var fenceLength = 0
  var lastEnd = 0
  while (at < limit && spans.size < SOURCE_MAX_SPANS) {
    var end = at
    while (end < limit && text[end] != '\n') end++
    // The line without the return that some files end theirs with.
    val stop = if (end > at && text[end - 1] == '\r') end - 1 else end
    var first = at
    while (first < stop && first - at < 4 && text[first] == ' ') first++
    val indent = first - at
    val mark = if (first < stop) text[first] else ' '
    var run = first
    while (run < stop && text[run] == mark) run++
    val marks = run - first
    if (fenceStart >= 0) {
      lastEnd = stop
      // The fence closes with as many of its marks or more, and nothing after them.
      if (indent < 4 && mark == fenceMark && marks >= fenceLength && (run until stop).all { text[it] == ' ' || text[it] == '\t' }) {
        spans += SourceSpan(fenceStart, stop, SourceKind.CODE)
        fenceStart = -1
      }
    }
    else if (indent < 4 && (mark == '`' || mark == '~') && marks >= 3 && (mark == '~' || (run until stop).none { text[it] == '`' })) {
      fenceStart = at + indent
      fenceMark = mark
      fenceLength = marks
      lastEnd = stop
    }
    else if (indent < 4 && mark == '#' && marks in 1..6 && (run == stop || text[run] == ' ' || text[run] == '\t')) {
      spans += SourceSpan(at, stop, SourceKind.HEADING)
    }
    else {
      inlineCode(text, at, stop, spans, SOURCE_MAX_SPANS)
    }
    at = end + 1
  }
  // A fence that nothing closes runs to the end of what was looked at.
  if (fenceStart in 0 until lastEnd && spans.size < SOURCE_MAX_SPANS) spans += SourceSpan(fenceStart, lastEnd, SourceKind.CODE)
  return if (spans.size > SOURCE_MAX_SPANS) spans.subList(0, SOURCE_MAX_SPANS) else spans
}

/**
 * The code between backticks from [from] until [until], one line: a run of marks opens, the next run as long closes.
 * It stops when [spans] holds [cap]: a line of nothing but marks makes no more of them than are drawn.
 */
private fun inlineCode(text: CharSequence, from: Int, until: Int, spans: MutableList<SourceSpan>, cap: Int) {
  var at = from
  while (at < until && spans.size < cap) {
    if (text[at] != '`') {
      at++
      continue
    }
    var open = at
    while (open < until && text[open] == '`') open++
    val length = open - at
    // The run that closes is as long, exactly.
    var look = open
    var close = -1
    while (look < until) {
      if (text[look] != '`') {
        look++
        continue
      }
      var run = look
      while (run < until && text[run] == '`') run++
      if (run - look == length) {
        close = run
        break
      }
      look = run
    }
    if (close < 0) {
      at = open
      continue
    }
    spans += SourceSpan(at, close, SourceKind.CODE)
    at = close
  }
}

/**
 * Whether colours worked out for the text at [stampThen] may be put on the editor now: the text is still that text
 * ([stampNow]) and the editor is still there. Colours of an older text would sit on the wrong letters.
 */
fun coloursFit(stampThen: Long, stampNow: Long, disposed: Boolean): Boolean = !disposed && stampThen == stampNow

/**
 * Colours the source of a Markdown file in [editor] as the boards do: a heading in the colour of a keyword, code in
 * the colour of a string, both from the colours of the editor, so they follow the theme. Worked out off the UI
 * thread a moment after the last key, and put on only if the text is still the one they were worked out for.
 * Ends with [parent].
 */
internal class MarkdownSourceColours(private val editor: Editor, parent: Disposable) : Disposable {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val changes = MutableStateFlow(0L)
  private var shown: List<RangeHighlighter> = emptyList()

  init {
    com.intellij.openapi.util.Disposer.register(parent, this)
    editor.document.addDocumentListener(object : DocumentListener {
      override fun documentChanged(event: DocumentEvent) {
        changes.value = event.document.modificationStamp
      }
    }, this)
    @OptIn(FlowPreview::class)
    scope.launch {
      colour()
      changes.debounce(150).collectLatest { colour() }
    }
  }

  private suspend fun colour() {
    val document = editor.document
    // The text and its stamp are taken together, on the UI thread, where the text changes.
    val (text, stamp) = withContext(Dispatchers.EDT) { document.immutableCharSequence to document.modificationStamp }
    val spans = markdownSourceSpans(text)
    withContext(Dispatchers.EDT) {
      if (!coloursFit(stamp, document.modificationStamp, editor.isDisposed)) return@withContext
      val markup = editor.markupModel
      shown.forEach { markup.removeHighlighter(it) }
      shown = spans.map { span ->
        val key = if (span.kind == SourceKind.HEADING) DefaultLanguageHighlighterColors.KEYWORD else DefaultLanguageHighlighterColors.STRING
        markup.addRangeHighlighter(key, span.start, span.end, HighlighterLayer.ADDITIONAL_SYNTAX, HighlighterTargetArea.EXACT_RANGE)
      }
    }
  }

  /** How many stretches are coloured now: for whoever checks the tab without looking at it. */
  fun count(): Int = shown.size

  override fun dispose() {
    scope.cancel()
  }
}

/** How many stretches of code [inlineCode] tells from [from] until [until] when it may tell [cap] at most. */
internal fun inlineCodeCount(text: CharSequence, from: Int, until: Int, cap: Int): Int = ArrayList<SourceSpan>().also { inlineCode(text, from, until, it, cap) }.size
