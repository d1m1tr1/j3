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
import androidx.compose.runtime.remember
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
import org.jetbrains.jewel.markdown.extensions.autolink.AutolinkProcessorExtension
import org.jetbrains.jewel.markdown.extensions.github.strikethrough.GitHubStrikethroughProcessorExtension
import org.jetbrains.jewel.markdown.extensions.github.strikethrough.GitHubStrikethroughRendererExtension
import org.jetbrains.jewel.markdown.extensions.github.tables.GfmTableStyling
import org.jetbrains.jewel.markdown.extensions.github.tables.GitHubTableProcessorExtension
import org.jetbrains.jewel.markdown.extensions.github.tables.GitHubTableRendererExtension
import org.jetbrains.jewel.markdown.processing.MarkdownProcessor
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
  val styling = remember(JewelTheme.instanceUuid) { MarkdownStyling.create() }
  val processor = remember {
    MarkdownProcessor(extensions = listOf(GitHubTableProcessorExtension, GitHubStrikethroughProcessorExtension(), AutolinkProcessorExtension))
  }
  val renderer = remember(styling) {
    MarkdownBlockRenderer.create(
      styling,
      rendererExtensions = listOf(GitHubTableRendererExtension(GfmTableStyling.create(), styling), GitHubStrikethroughRendererExtension),
    )
  }
  ProvideMarkdownStyling(markdownStyling = styling, markdownProcessor = processor, markdownBlockRenderer = renderer, content = content)
}

/**
 * An agent's message. Prose is drawn by the markdown renderer; fenced code by j3, with its language and a copy
 * button. Must be inside [ProvideChatMarkdown].
 */
@OptIn(ExperimentalJewelApi::class)
@Composable
fun MarkdownMessage(text: String, modifier: Modifier = Modifier) {
  // Splitting is one pass over the lines; the parsing of each prose piece happens off the UI thread, in the renderer.
  val segments = remember(text) { markdownSegments(text) }
  Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
    for (segment in segments) {
      when (segment) {
        // A link is followed only when it is clicked, and then in the browser.
        is MarkdownSegment.Prose -> Markdown(segment.text, onUrlClick = { url -> if (url.startsWith("http://") || url.startsWith("https://")) BrowserUtil.browse(url) })
        is MarkdownSegment.Code -> CodeBlock(segment)
      }
    }
  }
}

@Composable
private fun CodeBlock(block: MarkdownSegment.Code) {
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
