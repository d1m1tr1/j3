package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.markdown.extensions.markdownProcessor
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.ide.CopyPasteManager
import java.awt.datatransfer.StringSelection
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.intui.markdown.bridge.ProvideMarkdownStyling
import org.jetbrains.jewel.intui.markdown.bridge.create
import org.jetbrains.jewel.intui.markdown.bridge.styling.create
import org.jetbrains.jewel.intui.markdown.bridge.styling.extensions.github.tables.create
import org.jetbrains.jewel.markdown.Markdown
import org.jetbrains.jewel.markdown.extensions.github.strikethrough.GitHubStrikethroughRendererExtension
import org.jetbrains.jewel.markdown.extensions.github.tables.GfmTableStyling
import org.jetbrains.jewel.markdown.extensions.github.tables.GitHubTableRendererExtension
import org.jetbrains.jewel.markdown.rendering.MarkdownBlockRenderer
import org.jetbrains.jewel.markdown.rendering.MarkdownStyling
import org.jetbrains.jewel.ui.component.Text

/** Puts the copied text on the system clipboard. */
fun copyToClipboard(text: String) {
  CopyPasteManager.getInstance().setContents(StringSelection(text))
}

/**
 * Sets up markdown drawing for everything inside: the platform's renderer with tables, strikethrough and bare links.
 * Images are not loaded and embedded HTML is not interpreted: drawing a message never fetches or runs anything.
 */
@OptIn(ExperimentalJewelApi::class)
@Composable
fun ProvideChatMarkdown(content: @Composable () -> Unit) {
  val dark = JewelTheme.isDark
  val styling = remember(JewelTheme.instanceUuid, dark) {
    val quote = quoteColors(dark)
    // A quote and a rule in j3's own colours: the renderer's are those of a light page. The bar is 3 wide, the text
    // stands 10 from it, and nothing is drawn behind a quote. A quote in a quote has one more bar and the same text.
    MarkdownStyling.create(
      blockQuote = MarkdownStyling.BlockQuote(
        padding = androidx.compose.foundation.layout.PaddingValues(start = 13.dp), lineWidth = 3.dp,
        lineColor = androidx.compose.ui.graphics.Color(0xFF000000L or quote.bar.toLong()), pathEffect = null,
        strokeCap = androidx.compose.ui.graphics.StrokeCap.Butt, textColor = androidx.compose.ui.graphics.Color(0xFF000000L or quote.text.toLong()),
      ),
      thematicBreak = MarkdownStyling.ThematicBreak(androidx.compose.foundation.layout.PaddingValues(), 1.dp, androidx.compose.ui.graphics.Color(0xFF000000L or quote.bar.toLong())),
    )
  }
  val processor = remember { chatMarkdownProcessor() }
  val renderer = remember(styling) {
    MarkdownBlockRenderer.create(
      styling,
      rendererExtensions = listOf(GitHubTableRendererExtension(GfmTableStyling.create(), styling), GitHubStrikethroughRendererExtension),
    )
  }
  ProvideMarkdownStyling(markdownStyling = styling, markdownProcessor = processor, markdownBlockRenderer = renderer, content = content)
}

/**
 * An agent's message. It is parsed off the UI thread; until the first parse is in, the text is shown as it is, so a
 * message is never blank. Top-level code blocks are drawn by j3, everything else by the markdown renderer. Must be
 * inside [ProvideChatMarkdown].
 */
@OptIn(ExperimentalJewelApi::class)
@Composable
fun MarkdownMessage(markdown: String, modifier: Modifier = Modifier) {
  // The boxes of task lists as marks: see [taskMarks]. What is copied from a message is the text as the agent wrote it.
  val text = remember(markdown) { taskMarks(markdown) }
  val processor = JewelTheme.markdownProcessor
  var parts by remember { mutableStateOf(ParsedMessages.get(text)) }
  LaunchedEffect(text) {
    // While a message is arriving the last parse stays on screen until the next one is ready.
    parts = ParsedMessages.get(text) ?: try {
      withContext(Dispatchers.Default) { parseMessage(text, processor) }.also { ParsedMessages.put(text, it) }
    }
    catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    }
    catch (e: Exception) {
      // Text the parser cannot take is shown as it is. Never an earlier version of the message in its place.
      null
    }
  }
  val shown = parts
  if (shown == null) {
    Text(text, modifier)
    return
  }
  Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
    for (part in shown) {
      when (part) {
        // A link is followed only when it is clicked, and then only a web link, in the browser.
        is MarkdownPart.Blocks -> Markdown(part.blocks, text, onUrlClick = { url -> if (url.startsWith("http://") || url.startsWith("https://")) BrowserUtil.browse(url) })
        is MarkdownPart.Code -> CodeBlock(part)
      }
    }
  }
}

@Composable
private fun CodeBlock(block: MarkdownPart.Code) {
  val colors = JewelTheme.globalColors
  val shape = RoundedCornerShape(8.dp)
  Column(Modifier.fillMaxWidth().clip(shape).border(1.dp, colors.borders.normal, shape)) {
    Row(
      Modifier.fillMaxWidth().background(colors.borders.normal.copy(alpha = 0.35f)).padding(horizontal = 10.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(block.language.ifEmpty { "text" }, color = colors.text.info, fontSize = 12.sp, modifier = Modifier.weight(1f))
      Text("Copy", color = colors.text.info, fontSize = 12.sp, modifier = Modifier.clickable { copyToClipboard(block.code) })
    }
    Text(
      block.code, fontFamily = FontFamily.Monospace, fontSize = 12.sp, softWrap = false,
      modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 10.dp),
    )
  }
}
