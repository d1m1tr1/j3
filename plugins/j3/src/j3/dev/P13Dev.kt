package j3.dev

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.intellij.openapi.application.EDT
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Path
import javax.imageio.ImageIO

/*
 * The dev commands of part 13a, `p13 <name>`: each runs in the dev home only and says one line, at its end.
 */

/**
 * `p13 markdown` (M.1, board `Markdown`): [j3.ui.chat.MARKDOWN_SAMPLE] drawn as an agent's message, 760 wide on the
 * ground of a thread's tab, to `p13-markdown.png`. The line says the parts and the blocks the text was read into.
 */
internal suspend fun p13Markdown(pictures: Path): String {
  val text = j3.ui.chat.taskMarks(j3.ui.chat.MARKDOWN_SAMPLE)
  val parts = withContext(Dispatchers.Default) { j3.ui.chat.parseMessage(text, j3.ui.chat.chatMarkdownProcessor()) }
  // Parsed here, so the picture shows the drawn text and not the text as it is while it is read.
  j3.ui.chat.ParsedMessages.put(text, parts)
  val blocks = parts.flatMap { if (it is j3.ui.chat.MarkdownPart.Blocks) it.blocks.map { block -> block::class.simpleName } else listOf("Code") }
  val image = withContext(Dispatchers.EDT) {
    StatesSheet.compose(760, 1800) {
      j3.ui.chat.ProvideChatMarkdown {
        Box(Modifier.fillMaxWidth().background(j3.ui.shadeColor(j3.ui.J3Palette.panel)).padding(horizontal = 32.dp, vertical = 24.dp)) {
          j3.ui.chat.MarkdownMessage(j3.ui.chat.MARKDOWN_SAMPLE, card = false)
        }
      }
    }
  }
  withContext(Dispatchers.IO) { ImageIO.write(image, "png", pictures.resolve("p13-markdown.png").toFile()) }
  return "parts=${parts.size} blocks=$blocks size=${image.width}x${image.height} picture=p13-markdown.png"
}
