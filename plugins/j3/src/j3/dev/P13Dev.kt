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

/**
 * `p13 pictures` (M.2, board `Markdown`, PICTURES): in a folder of the dev home, a message with a picture of the
 * folder (drawn at once) and one from the web (the card: nothing is fetched, no button is pressed), drawn to
 * `p13-pictures.png`; then Settings › Appearance with one remembered host, drawn to `p13-picture-hosts.png`. The
 * host is forgotten and the folder removed afterwards. The line says what each picture became.
 */
internal suspend fun p13Pictures(project: com.intellij.openapi.project.Project, pictures: Path): String {
  val folder = pictures.resolve("p13-pictures")
  val text = "The flow:\n\n![The paste flow](docs/paste-flow.png)\n\nAnd the badge: ![build: passing](https://img.shields.io/badge/build-passing-green.svg)"
  withContext(Dispatchers.IO) {
    java.nio.file.Files.createDirectories(folder.resolve("docs"))
    val image = java.awt.image.BufferedImage(360, 120, java.awt.image.BufferedImage.TYPE_INT_RGB)
    val graphics = image.createGraphics()
    graphics.paint = java.awt.GradientPaint(0f, 0f, java.awt.Color(0x2B3A55), 360f, 120f, java.awt.Color(0x3B2B55))
    graphics.fillRect(0, 0, 360, 120)
    graphics.color = java.awt.Color(0x9DA0A8)
    graphics.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    graphics.drawString("docs/paste-flow.png", 120, 64)
    graphics.dispose()
    ImageIO.write(image, "png", folder.resolve("docs/paste-flow.png").toFile())
  }
  try {
    val parts = withContext(Dispatchers.Default) { j3.ui.chat.parseMessage(text, j3.ui.chat.chatMarkdownProcessor()) }
    j3.ui.chat.ParsedMessages.put(text, parts)
    val blocks = parts.flatMap { (it as? j3.ui.chat.MarkdownPart.Blocks)?.blocks.orEmpty() }.filterIsInstance<j3.ui.chat.PictureBlock>()
    val sources = blocks.map { j3.ui.chat.pictureSource(it.address, folder) }
    // Read and drawn here, as the view does off the UI thread, so the picture holds it.
    withContext(Dispatchers.IO) {
      j3.ui.chat.readLocalPicture(folder, "docs/paste-flow.png")?.let { j3.ui.chat.decodePicture(it) }?.let { j3.ui.chat.PictureCache.put("file:" + folder.resolve("docs/paste-flow.png"), it) }
    }
    val place = j3.ui.chat.MarkdownPlace(folder, project = folder.toString()) {}
    val image = withContext(Dispatchers.EDT) {
      StatesSheet.compose(760, 900) {
        j3.ui.chat.ProvideChatMarkdown {
          androidx.compose.runtime.CompositionLocalProvider(j3.ui.chat.LocalMarkdownPlace provides place) {
            Box(Modifier.fillMaxWidth().background(j3.ui.shadeColor(j3.ui.J3Palette.panel)).padding(horizontal = 32.dp, vertical = 24.dp)) {
              j3.ui.chat.MarkdownMessage(text, card = false)
            }
          }
        }
      }
    }
    withContext(Dispatchers.IO) { ImageIO.write(image, "png", pictures.resolve("p13-pictures.png").toFile()) }
    val hosts = j3.ui.chat.PictureHosts.shared
    withContext(Dispatchers.IO) { hosts.remember(folder.toString(), "img.shields.io") }
    val rows = try {
      withContext(Dispatchers.EDT) {
        val page = j3.settings.j3SettingsPages(project).first { (it as? com.intellij.openapi.options.SearchableConfigurable)?.id == j3.settings.SettingsPage.APPEARANCE.id }
        val component = page.createComponent()!!
        kotlinx.coroutines.delay(800)
        val drawn = StatesSheet.swing(component, 720)
        page.disposeUIResources()
        ImageIO.write(drawn.getSubimage(0, maxOf(0, drawn.height - 260), drawn.width, minOf(260, drawn.height)), "png", pictures.resolve("p13-picture-hosts.png").toFile())
        com.intellij.util.ui.UIUtil.uiTraverser(component).mapNotNull { (it as? javax.swing.JLabel)?.text ?: (it as? javax.swing.AbstractButton)?.text }.filter { it == "img.shields.io" || it == "Remove" }.toList()
      }
    }
    finally {
      withContext(Dispatchers.IO) { hosts.forget(folder.toString(), "img.shields.io") }
    }
    return "pictures=${sources.map { it::class.simpleName }} hosts-page=${rows.joinToString("|")} fetched=0 picture=p13-pictures.png hosts-picture=p13-picture-hosts.png"
  }
  finally {
    withContext(Dispatchers.IO) { folder.toFile().deleteRecursively() }
  }
}

/** [component] drawn at [width] × [height]; one that is in no window is laid out at that size first. On the UI thread. */
private fun drawnAt(component: javax.swing.JComponent, width: Int, height: Int): java.awt.image.BufferedImage {
  if (component.parent == null) {
    component.setSize(width, height)
    com.intellij.util.ui.UIUtil.uiTraverser(component).forEach { it.doLayout() }
  }
  val image = java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_INT_RGB)
  val graphics = image.createGraphics()
  graphics.color = java.awt.Color(j3.ui.J3Palette.panel.dark)
  graphics.fillRect(0, 0, width, height)
  graphics.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
  component.paint(graphics)
  graphics.dispose()
  return image
}

/** A picture for `p13 picture-tab`: [width] × [height], a gradient of the board with words on it. */
private fun boardPicture(width: Int, height: Int, words: String, from: Int, to: Int): ByteArray {
  val image = java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_INT_RGB)
  val graphics = image.createGraphics()
  graphics.paint = java.awt.GradientPaint(0f, 0f, java.awt.Color(from), width.toFloat(), height.toFloat(), java.awt.Color(to))
  graphics.fillRect(0, 0, width, height)
  graphics.color = java.awt.Color(0xDFE1E5)
  graphics.font = graphics.font.deriveFont(48f)
  graphics.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
  graphics.drawString(words, width / 3, height / 2)
  graphics.dispose()
  return java.io.ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
}

/**
 * `p13 picture-tab` (M.3, board `Viewers`, 1): `paste-flow.png` (1440 × 620) of a folder of the dev home opens in
 * the window as a tab, which is drawn 760 × 360 to `p13b-picture-tab.png`; then a changed picture as Changes shows
 * it, Before and After, drawn 760 × 320 to `p13b-picture-diff.png`. The tab is closed and the folder removed
 * afterwards. The line says the tab's editor, its zoom, its size line and the sides.
 */
internal suspend fun p13PictureTab(project: com.intellij.openapi.project.Project, pictures: Path): String {
  val folder = pictures.resolve("p13-picture-tab")
  val after = boardPicture(1440, 620, "paste flow", 0x2B3A55, 0x3B2B55)
  val before = boardPicture(1440, 620, "old flow", 0x553A2B, 0x2B3B55)
  val file = withContext(Dispatchers.IO) {
    java.nio.file.Files.createDirectories(folder)
    java.nio.file.Files.write(folder.resolve("paste-flow.png"), after)
    com.intellij.openapi.vfs.LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folder.resolve("paste-flow.png"))
  } ?: return "not run: the picture was not found"
  val manager = com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project)
  val editor = withContext(Dispatchers.EDT) { manager.openFile(file, true).firstOrNull() }
  kotlinx.coroutines.delay(1200)
  val (tab, line) = withContext(Dispatchers.EDT) {
    val panel = (editor as? j3.ui.files.PictureFileEditor)?.picturePanel
    // As it stands in the window, at its own size.
    val image = panel?.takeIf { it.width > 0 && it.height > 0 }?.let { drawnAt(it, it.width, it.height) }
    if (image != null) ImageIO.write(image, "png", pictures.resolve("p13b-picture-tab.png").toFile())
    val words = panel?.let { "fit=${it.pane.fit} zoom=${it.pane.shownPercent()}%" }
    (editor?.javaClass?.simpleName to words)
  }
  val sides = withContext(Dispatchers.EDT) {
    val pair = j3.ui.diff.PicturePair(before, after).drawn()
    val shown = j3.ui.diff.beforeAfter(pair, "paste-flow.png")
    ImageIO.write(drawnAt(shown, 760, 320), "png", pictures.resolve("p13b-picture-diff.png").toFile())
    (shown as java.awt.Container).componentCount
  }
  withContext(Dispatchers.EDT) { manager.closeFile(file) }
  withContext(Dispatchers.IO) { folder.toFile().deleteRecursively() }
  val size = j3.ui.files.pictureSizeLine(1440, 620, j3.ui.chat.PictureType.PNG, after.size)
  return "tab=$tab $line size='$size' sides=$sides pictures=p13b-picture-tab.png,p13b-picture-diff.png"
}
