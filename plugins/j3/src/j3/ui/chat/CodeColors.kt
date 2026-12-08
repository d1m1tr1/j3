package j3.ui.chat

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.colors.EditorColorsListener
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.awt.Font
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The tokens of the platform's own highlighter for a file name, under [scheme]: the lexer and the colours a file
 * tab has, so chat and files never disagree. No file is opened: the name only picks the highlighter.
 */
internal class PlatformTokens(private val scheme: EditorColorsScheme) : CodeTokens {
  override fun tokens(text: String, fileName: String): List<CodeToken>? {
    val highlighter = EditorHighlighterFactory.getInstance().createEditorHighlighter(scheme, fileName, null)
    highlighter.setText(text)
    val iterator = highlighter.createIterator(0)
    val tokens = ArrayList<CodeToken>()
    while (!iterator.atEnd()) {
      val attributes = iterator.textAttributes
      val font = attributes?.fontType ?: Font.PLAIN
      tokens += CodeToken(iterator.start, iterator.end, attributes?.foregroundColor?.rgb, font and Font.BOLD != 0, font and Font.ITALIC != 0)
      iterator.advance()
    }
    return tokens
  }
}

/** The spans of [code] under the editor's colour scheme as it is now. Not for the UI thread. */
internal fun platformSpans(code: String, fileName: String): List<Span> {
  val scheme = EditorColorsManager.getInstance().globalScheme
  val spans = highlightSpans(code, fileName, scheme.defaultForeground.rgb, PlatformTokens(scheme))
  if (!namesFunctions(fileName) || !highlightable(code)) return spans
  // In the colour a file tab gives the name of a function where it is declared.
  val color = scheme.getAttributes(com.intellij.openapi.editor.DefaultLanguageHighlighterColors.FUNCTION_DECLARATION)?.foregroundColor?.rgb
  if (color == null || color == scheme.defaultForeground.rgb) return spans
  return withSpans(spans, declaredFunctions(code).map { Span(it.first, it.last + 1, color, bold = false, italic = false) })
}

/**
 * What a code block stands on, all as `0xAARRGGBB`. The [ground] is the code area. The [text] is the colour of words
 * with no token colour. The [added] and the [removed] are the grounds of the lines of a diff, null where the scheme has none.
 */
internal data class CodeGrounds(val ground: Int, val text: Int, val added: Int?, val removed: Int?)

/** The grounds of a code block under [scheme]. The UI theme plays no part: tokens and ground come from one scheme. */
internal fun codeGrounds(scheme: EditorColorsScheme): CodeGrounds {
  fun ground(key: String) = scheme.getAttributes(TextAttributesKey.find(key))?.backgroundColor?.rgb
  return CodeGrounds(scheme.defaultBackground.rgb, scheme.defaultForeground.rgb, ground(DIFF_ADDED_KEY), ground(DIFF_REMOVED_KEY))
}

/** The grounds of a code block under the editor's colour scheme as it is now. */
internal fun codeGrounds(): CodeGrounds = codeGrounds(EditorColorsManager.getInstance().globalScheme)

/**
 * What the code blocks of the chat share: the colours worked out so far, and [generation], which goes up each time
 * the editor's colour scheme changes. A block is coloured again when it does.
 */
internal object CodeColors {
  val cache = HighlightCache()
  private val changes = MutableStateFlow(0)
  private val watching = AtomicBoolean()

  val generation: StateFlow<Int>
    get() {
      // Once, for as long as the application runs.
      if (watching.compareAndSet(false, true)) {
        ApplicationManager.getApplication().messageBus.connect().subscribe(EditorColorsManager.TOPIC, EditorColorsListener {
          cache.clear()
          changes.update { it + 1 }
        })
      }
      return changes
    }
}
