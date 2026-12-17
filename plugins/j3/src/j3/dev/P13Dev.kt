package j3.dev

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.intellij.openapi.application.EDT
import com.intellij.ui.JBColor
import j3.diagram.diagramLanguage
import j3.ui.chat.Diagrams
import j3.ui.chat.MarkdownPart
import j3.ui.chat.diagramKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Path
import javax.imageio.ImageIO

/*
 * The dev commands of part 13a, `p13 <name>`: each runs in the dev home only and says one line, at its end.
 */

/**
 * `p13 markdown` (M.1, board `Markdown`): [j3.ui.chat.MARKDOWN_SAMPLE] and a sequence diagram, 760 wide on the
 * ground of a thread's tab, to `p13-markdown.png`. The line says the parts and the blocks the text was read into.
 */
internal suspend fun p13Markdown(pictures: Path): String {
  val sample = j3.ui.chat.MARKDOWN_SAMPLE + """

```mermaid
sequenceDiagram
  You->>j3: Send a message
  j3->>+Agent: Prompt
  Agent-->>j3: May I run the tests?
  Note over You,j3: Approval card
  You->>j3: Approve once
  j3->>Agent: Allowed
  deactivate Agent
  Agent-->>You: Answer
```
"""
  val text = j3.ui.chat.taskMarks(sample)
  val parts = withContext(Dispatchers.Default) { j3.ui.chat.parseMessage(text, j3.ui.chat.chatMarkdownProcessor()) }
  // Parsed here, so the picture shows the drawn text and not the text as it is while it is read.
  j3.ui.chat.ParsedMessages.put(text, parts)
  val keys = withContext(Dispatchers.EDT) {
    parts.filterIsInstance<MarkdownPart.Code>().filterNot { it.arriving }.mapNotNull { block ->
      diagramLanguage(block.language)?.let { diagramKey(it, block.code, !JBColor.isBright()) }
    }
  }
  for (key in keys) Diagrams.result(key)
  val blocks = parts.flatMap { if (it is j3.ui.chat.MarkdownPart.Blocks) it.blocks.map { block -> block::class.simpleName } else listOf("Code") }
  val image = withContext(Dispatchers.EDT) {
    StatesSheet.compose(760, 3200) {
      j3.ui.chat.ProvideChatMarkdown {
        Box(Modifier.fillMaxWidth().background(j3.ui.shadeColor(j3.ui.J3Palette.panel)).padding(horizontal = 32.dp, vertical = 24.dp)) {
          j3.ui.chat.MarkdownMessage(sample, card = false)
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
internal fun drawnAt(component: javax.swing.JComponent, width: Int, height: Int): java.awt.image.BufferedImage {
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

/** Whether the class [name] was loaded by [loader] yet; null when the JVM does not let it be asked. */
private fun loadedYet(loader: ClassLoader, name: String): Boolean? = try {
  val find = ClassLoader::class.java.getDeclaredMethod("findLoadedClass", String::class.java)
  find.isAccessible = true
  find.invoke(loader, name) != null
}
catch (_: Exception) {
  null
}

/**
 * `p13 pdf-tab` (M.4, board `Viewers`, 2): `spec.pdf` (14 pages) of a folder of the dev home opens in the window as
 * a tab, goes to page 2, and is drawn as it stands to `p13c-pdf-tab.png`; then `paste` is found, drawn to
 * `p13c-pdf-find.png`. A locked PDF opens to its sentence. The tabs are closed and the folder removed afterwards.
 * The line says whether the library was loaded before the first tab, the time to read and open the file, the time
 * from the tab's opening to its first page drawn (the library loaded cold), the bar, the passages found and the
 * sentence.
 */
internal suspend fun p13PdfTab(project: com.intellij.openapi.project.Project, pictures: Path): String {
  val folder = pictures.resolve("p13-pdf-tab")
  val loader = j3.ui.files.PdfFileEditor::class.java.classLoader
  val before = loadedYet(loader, "org.apache.pdfbox.pdmodel.PDDocument")
  val (file, lockedPath) = withContext(Dispatchers.IO) {
    java.nio.file.Files.createDirectories(folder)
    // Written without the library, so that the tab is the first to load it, as for the user.
    java.nio.file.Files.write(folder.resolve("spec.pdf"), plainPdf(14, "Paste flow"))
    val files = com.intellij.openapi.vfs.LocalFileSystem.getInstance()
    files.refreshAndFindFileByNioFile(folder.resolve("spec.pdf"))
  } to folder.resolve("locked.pdf")
  if (file == null) return "not run: the PDF was not found"
  val manager = com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project)
  var lockedFile: com.intellij.openapi.vfs.VirtualFile? = null
  try {
    val start = System.nanoTime()
    val editor = withContext(Dispatchers.EDT) { manager.openFile(file, true).firstOrNull() } as? j3.ui.files.PdfFileEditor
      ?: return "not run: the PDF did not open in the PDF tab"
    var panel: j3.ui.files.PdfTabPanel? = null
    for (i in 0 until 1000) {
      panel = withContext(Dispatchers.EDT) { editor.pdfPanel }
      if (panel != null) break
      kotlinx.coroutines.delay(10)
    }
    if (panel == null) return "not run: the PDF tab showed '${withContext(Dispatchers.EDT) { editor.shownWords }}'"
    for (i in 0 until 1000) {
      if (withContext(Dispatchers.EDT) { panel.pages.drawn(0) }) break
      kotlinx.coroutines.delay(10)
    }
    val firstPage = (System.nanoTime() - start) / 1_000_000
    withContext(Dispatchers.EDT) { panel.go(1) }
    for (i in 0 until 100) {
      if (withContext(Dispatchers.EDT) { panel.pages.drawn(1) && panel.thumbnails.drawn(0) && panel.thumbnails.drawn(2) }) break
      kotlinx.coroutines.delay(100)
    }
    kotlinx.coroutines.delay(300)
    val bar = withContext(Dispatchers.EDT) {
      ImageIO.write(drawnAt(panel, panel.width, panel.height), "png", pictures.resolve("p13c-pdf-tab.png").toFile())
      com.intellij.util.ui.UIUtil.uiTraverser(panel).filterIsInstance<javax.swing.JLabel>().filter { it.isShowing && it.text.isNotBlank() }.map { it.text }.toList()
    }
    val found = kotlinx.coroutines.CompletableDeferred<Int>()
    withContext(Dispatchers.EDT) {
      panel.openFind()
      panel.findField.text = "paste"
      panel.find("paste") { found.complete(panel.pages.hits.size) }
    }
    val hits = kotlinx.coroutines.withTimeoutOrNull(10_000) { found.await() } ?: -1
    kotlinx.coroutines.delay(800)
    withContext(Dispatchers.EDT) { ImageIO.write(drawnAt(panel, panel.width, panel.height), "png", pictures.resolve("p13c-pdf-find.png").toFile()) }
    lockedFile = withContext(Dispatchers.IO) {
      java.nio.file.Files.write(lockedPath, j3.ui.files.samplePdf(pages = 1, password = "secret"))
      com.intellij.openapi.vfs.LocalFileSystem.getInstance().refreshAndFindFileByNioFile(lockedPath)
    } ?: return "not run: the locked PDF was not found"
    val lockedEditor = withContext(Dispatchers.EDT) { manager.openFile(lockedFile, false).firstOrNull() } as? j3.ui.files.PdfFileEditor
    var sentence: String? = null
    for (i in 0 until 50) {
      sentence = withContext(Dispatchers.EDT) { lockedEditor?.shownWords?.takeIf { it != "Reading…" } }
      if (sentence != null) break
      kotlinx.coroutines.delay(100)
    }
    return "pdfbox-before-open=$before open-ms=${editor.openMillis} first-page-ms=$firstPage bar=${bar.joinToString("|")} found=$hits locked='$sentence' pictures=p13c-pdf-tab.png,p13c-pdf-find.png"
  }
  finally {
    withContext(Dispatchers.EDT) {
      manager.closeFile(file)
      lockedFile?.let { manager.closeFile(it) }
    }
    withContext(Dispatchers.IO) { folder.toFile().deleteRecursively() }
  }
}

/**
 * A PDF of [pages] letter pages, each with a heading and a few lines in Helvetica, written byte by byte: no library
 * is touched to make it.
 */
internal fun plainPdf(pages: Int, title: String): ByteArray {
  val out = java.io.ByteArrayOutputStream()
  val offsets = ArrayList<Int>()
  fun write(text: String) = out.write(text.toByteArray(Charsets.ISO_8859_1))
  fun obj(body: String) {
    offsets += out.size()
    write("${offsets.size} 0 obj\n$body\nendobj\n")
  }
  val lines = listOf(
    "The composer dropped the name when the clipboard held both a file and a bitmap.",
    "Read the file list first, then fall back to image.png for a bitmap alone.",
    "A pasted folder still drops its name; that is the next step.",
  )
  write("%PDF-1.4\n")
  // 1 catalog, 2 pages, 3 and 4 fonts, then a page and its content for each page.
  val kids = (0 until pages).joinToString(" ") { "${5 + 2 * it} 0 R" }
  obj("<< /Type /Catalog /Pages 2 0 R >>")
  obj("<< /Type /Pages /Kids [$kids] /Count $pages >>")
  obj("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>")
  obj("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>")
  for (n in 1..pages) {
    val text = buildString {
      append("BT /F1 20 Tf 72 720 Td ($title \\267 Page $n) Tj /F2 11 Tf 16 TL T* T*")
      for (line in lines) append(" ($line) Tj T*")
      append(" ET")
    }
    obj("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 3 0 R /F2 4 0 R >> >> /Contents ${6 + 2 * (n - 1)} 0 R >>")
    obj("<< /Length ${text.length} >>\nstream\n$text\nendstream")
  }
  val xref = out.size()
  write("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n")
  for (offset in offsets) write(String.format(java.util.Locale.ROOT, "%010d 00000 n \n", offset))
  write("trailer\n<< /Size ${offsets.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
  return out.toByteArray()
}
