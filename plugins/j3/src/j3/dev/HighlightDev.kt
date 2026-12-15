package j3.dev

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.intellij.ide.ui.LafManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.highlighter.EditorHighlighter
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

/*
 * The dev commands of part 16, `p16 <name>`: each runs in the dev home only and says one line, at its end.
 */

/** How many colours other than plain text one sample has in a chat block, in its file tab and in a diff of it. */
data class SampleColours(val chat: Int, val file: Int, val diff: Int)

/**
 * What is wrong with the [colours] of [sample], as words for the log: a sample with a grammar in fewer colours than
 * its least anywhere it is looked at (chat only when a fence names it), a sample without one coloured anywhere.
 */
fun highlightProblems(sample: HighlightSample, colours: SampleColours): List<String> {
  val places = listOfNotNull(if (sample.fence.isNotEmpty()) "chat" to colours.chat else null, "tab" to colours.file, "diff" to colours.diff)
  if (!sample.grammar) {
    val coloured = places.filter { it.second > 0 }
    return if (coloured.isEmpty()) emptyList() else listOf("${sample.name}: coloured with no grammar, " + coloured.joinToString(", ") { "${it.first} ${it.second}" })
  }
  return places.filter { it.second < sample.least }.map { "${sample.name}: ${it.first} ${it.second}" }
}

/** For each colour (`0xRRGGBB`) of [inSamples] under 4.5:1 on [ground]: `#RRGGBB on #RRGGBB 3.1:1 in A, B`. */
fun lowContrast(inSamples: Map<Int, List<String>>, ground: Int): List<String> = inSamples.entries
  .filter { j3.ui.contrast(it.key and 0xFFFFFF, ground and 0xFFFFFF) < j3.ui.TEXT_CONTRAST }
  .map { (color, names) -> "%s on %s %.2f:1 in %s".format(hex(color), hex(ground), j3.ui.contrast(color and 0xFFFFFF, ground and 0xFFFFFF), names.joinToString(", ")) }

private fun hex(color: Int) = "#%06X".format(color and 0xFFFFFF)

/**
 * Writes [bytes] to the file [name] of [folder], never through a link: a folder that is a link, a file that is one,
 * or a name with a folder in it is refused with an [java.io.IOException], and nothing is written.
 */
fun writeNoLink(folder: Path, name: String, bytes: ByteArray) {
  if (name.isEmpty() || name.contains('/') || name.contains('\\') || name == "." || name == "..") throw java.io.IOException("not a name: $name")
  if (Files.isSymbolicLink(folder) || !Files.isDirectory(folder, java.nio.file.LinkOption.NOFOLLOW_LINKS)) throw java.io.IOException("not a folder: $folder")
  Files.newOutputStream(folder.resolve(name), java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING,
                        java.nio.file.StandardOpenOption.WRITE, java.nio.file.LinkOption.NOFOLLOW_LINKS).use { it.write(bytes) }
}

/** [image] as a PNG in [folder], as [writeNoLink] writes. */
private fun writePicture(folder: Path, name: String, image: BufferedImage) {
  val bytes = java.io.ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
  writeNoLink(folder, name, bytes)
}

/** The id of the light theme j3 offers. */
private const val LIGHT_THEME = j3.ui.J3_LIGHT

/** The colours other than [plain] that [highlighter] gives [text], as `0xRRGGBB`. */
private fun coloursOf(highlighter: EditorHighlighter, text: String, plain: Int): Set<Int> {
  highlighter.setText(text)
  val iterator = highlighter.createIterator(0)
  val colours = HashSet<Int>()
  while (!iterator.atEnd()) {
    iterator.textAttributes?.foregroundColor?.rgb?.and(0xFFFFFF)?.takeIf { it != plain and 0xFFFFFF }?.let { colours += it }
    iterator.advance()
  }
  return colours
}

/**
 * [files] each opened in a real file tab, as the user opens a file, and closed again: the colours its editor draws
 * with, so what the platform makes for a tab is seen and not only what j3 asks for.
 */
private suspend fun realTabs(project: Project, files: Map<HighlightSample, VirtualFile?>): String {
  val seen = ArrayList<String>()
  for ((sample, file) in files) {
    if (file == null) continue
    val manager = com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project)
    var colours = -1
    try {
      // Opened inside the scope that closes it: a tab opened while the command is cancelled is closed too.
      val opened = withContext(Dispatchers.EDT) { manager.openFile(file, false) }
      // A tab's editor is made in the background: its colours are looked at until they come, for 5 seconds at most.
      for (attempt in 1..25) {
        colours = withContext(Dispatchers.EDT) {
          (opened.firstOrNull { it is com.intellij.openapi.fileEditor.TextEditor } as? com.intellij.openapi.fileEditor.TextEditor)?.editor?.let { j3.ui.diff.textColours(it) } ?: -1
        }
        if (colours > 1) break
        delay(200)
      }
    }
    finally {
      withContext(kotlinx.coroutines.NonCancellable + Dispatchers.EDT) { manager.closeFile(file) }
    }
    seen += "${sample.file}=$colours"
  }
  return seen.joinToString(" ")
}

/** One scheme's look at every sample: the line for the log and the colours each file tab drew. */
private class SchemeLook(val line: String, val problems: List<String>)

/**
 * `p16 highlight`: each of [HIGHLIGHT_SAMPLES] is written to `p16-highlight/` in the dev home and coloured under the
 * editor schemes of j3 Dark and of the light theme: as a chat block colours it, as a file tab colours the file, and
 * as a diff of j3 colours a side. One line per scheme says what is wrong and which colours are under 4.5:1; the
 * pictures `p16-chat-<theme>.png` and `p16-files-<theme>.png` show the blocks and the files.
 */
internal suspend fun p16Highlight(project: Project, home: Path): String {
  val folder = home.resolve("p16-highlight")
  val files = withContext(Dispatchers.IO) {
    if (!Files.isSymbolicLink(folder)) Files.createDirectories(folder)
    HIGHLIGHT_SAMPLES.associateWith { sample -> folder.resolve(sample.file).also { writeNoLink(folder, sample.file, (sample.code + "\n").toByteArray()) } }
  }
  val virtual = withContext(Dispatchers.IO) {
    files.mapValues { (_, path) -> LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path) }
  }
  val laf = LafManager.getInstance()
  val themes = listOfNotNull(
    laf.installedThemes.firstOrNull { it.id == j3.ui.J3_DARK }?.let { "dark" to it },
    laf.installedThemes.firstOrNull { it.id == LIGHT_THEME }?.let { "light" to it },
  )
  val lines = ArrayList<String>()
  for ((name, theme) in themes) {
    val scheme = EditorColorsManager.getInstance().getScheme(theme.editorSchemeId ?: continue) ?: continue
    val look = look(project, scheme, virtual)
    lines += "$name(${scheme.name}): ${look.line}"
  }
  val tabs = realTabs(project, virtual.filterKeys { it.fence.isEmpty() && (it.code.startsWith("#!") || it.file.contains('.') && it.file.startsWith("Dockerfile")) })
  val pictures = pictures(project, home, themes.map { it.first to it.second.id }, virtual)
  return lines.joinToString(" || ") + " real-tabs=[$tabs] pictures=$pictures"
}

/** Every sample under [scheme]: the colours in chat, in a tab and in a diff, what is wrong, and the colours too faint. */
private suspend fun look(project: Project, scheme: EditorColorsScheme, files: Map<HighlightSample, VirtualFile?>): SchemeLook {
  val plain = scheme.defaultForeground.rgb
  val problems = ArrayList<String>()
  val types = ArrayList<String>()
  val inTabs = LinkedHashMap<Int, MutableList<String>>()
  val inChat = LinkedHashMap<Int, MutableList<String>>()
  val counts = ArrayList<String>()
  // A script pasted in a block with no word after its fence: coloured by its shebang.
  val scripts = ArrayList<String>()
  for ((sample, file) in files) {
    if (sample.fence.isEmpty() && sample.code.startsWith("#!")) {
      val named = j3.ui.chat.blockFile("", sample.code)
      val colours = named?.let { withContext(Dispatchers.Default) { (j3.ui.chat.highlightSpans(sample.code, it, plain, j3.ui.chat.PlatformTokens(scheme)).map { span -> span.color and 0xFFFFFF }.toSet() - (plain and 0xFFFFFF)).size } } ?: 0
      scripts += "${sample.name}=${j3.ui.chat.blockLabel("", sample.code)}/$colours"
    }
    val chat = withContext(Dispatchers.Default) {
      sample.chat?.let { name -> j3.ui.chat.highlightSpans(sample.code, name, plain, j3.ui.chat.PlatformTokens(scheme)).map { it.color and 0xFFFFFF }.toSet() - (plain and 0xFFFFFF) }.orEmpty()
    }
    val (tab, diff, type) = readAction {
      val tab = file?.let { coloursOf(EditorHighlighterFactory.getInstance().createEditorHighlighter(it, scheme, project), sample.code, plain) }.orEmpty()
      // As the Changes tab names a side: by the file's name, or by what its first line says.
      val named = j3.ui.diff.highlightFile(j3.ui.chat.colourName(sample.file, j3.ui.chat.firstLineOf(sample.code)))
      val diff = coloursOf(EditorHighlighterFactory.getInstance().createEditorHighlighter(named, scheme, project), sample.code, plain)
      Triple(tab, diff, file?.fileType?.name ?: "none")
    }
    problems += highlightProblems(sample, SampleColours(chat.size, tab.size, diff.size))
    counts += "${sample.name}=${chat.size}/${tab.size}/${diff.size}"
    types += "${sample.file}=$type"
    for (colour in tab) inTabs.getOrPut(colour) { ArrayList() } += sample.name
    for (colour in chat) inChat.getOrPut(colour) { ArrayList() } += sample.name
  }
  val dark = j3.ui.luminance(scheme.defaultBackground.rgb and 0xFFFFFF) < 0.2
  val chatGround = if (dark) j3.ui.J3Palette.panel.dark else j3.ui.J3Palette.panel.light
  val faintTabs = lowContrast(inTabs, scheme.defaultBackground.rgb)
  val faintChat = lowContrast(inChat, chatGround)
  val line = "samples=${files.size} problems=${problems.size} [${problems.joinToString("; ")}] " +
             "faint-in-tabs=${faintTabs.size} [${faintTabs.joinToString("; ")}] faint-in-chat=${faintChat.size} [${faintChat.joinToString("; ")}] " +
             "unfenced-scripts=[${scripts.joinToString(" ")}] colours(chat/tab/diff)=[${counts.joinToString("; ")}] types=[${types.joinToString(" ")}]"
  return SchemeLook(line, problems)
}

/**
 * The pictures of every theme in [themes] (name to id): the chat blocks and the file tabs, each turned on in its
 * turn and the theme that was on put back at the end. The names of the pictures.
 */
private suspend fun pictures(project: Project, home: Path, themes: List<Pair<String, String>>, files: Map<HighlightSample, VirtualFile?>): List<String> {
  val laf = LafManager.getInstance()
  val was = laf.currentUIThemeLookAndFeel?.id
  val names = ArrayList<String>()
  try {
    for ((name, id) in themes) {
      withContext(Dispatchers.EDT) { switchTheme(id) }
      delay(1500)
      val chat = chatPicture()
      val tabs = withContext(Dispatchers.EDT) { filesPicture(project, files) }
      withContext(Dispatchers.IO) {
        writePicture(home, "p16-chat-$name.png", chat)
        writePicture(home, "p16-files-$name.png", tabs)
      }
      names += "p16-chat-$name.png"
      names += "p16-files-$name.png"
    }
  }
  finally {
    // Also when the command is cancelled: the theme that was on is put back.
    if (was != null) withContext(kotlinx.coroutines.NonCancellable + Dispatchers.EDT) { switchTheme(was) }
  }
  return names
}

private fun switchTheme(id: String) {
  val laf = LafManager.getInstance()
  val theme = laf.installedThemes.firstOrNull { it.id == id } ?: return
  if (laf.currentUIThemeLookAndFeel?.id == id) return
  laf.setCurrentLookAndFeel(theme, false)
  laf.updateUI()
}

/** Every sample a fence names as a chat block, in three columns, in the theme that is on. */
private suspend fun chatPicture(): BufferedImage {
  val named = HIGHLIGHT_SAMPLES.filter { it.fence.isNotEmpty() }
  val columns = named.chunked((named.size + 2) / 3).map { part ->
    settledCompose(560, 4000) {
      j3.ui.chat.ProvideChatMarkdown {
        Column(Modifier.fillMaxWidth().background(j3.ui.shadeColor(j3.ui.J3Palette.panel)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
          for (sample in part) j3.ui.chat.CodeBlock(j3.ui.chat.MarkdownPart.Code(sample.fence, sample.code))
        }
      }
    }
  }
  return StatesSheet.beside(columns)
}

/**
 * [content] drawn off screen, [width] wide and as tall as it comes, after what it started has had time to finish:
 * a code block colours itself off the UI thread, and the picture is taken when the colours are in.
 */
@OptIn(org.jetbrains.jewel.foundation.ExperimentalJewelApi::class)
private suspend fun settledCompose(width: Int, maxHeight: Int, content: @Composable () -> Unit): BufferedImage {
  var height = 0
  var made: androidx.compose.ui.ImageComposeScene? = null
  try {
    // Made where it is closed: a scene made while the command is cancelled is closed too.
    val scene = withContext(Dispatchers.EDT) {
      androidx.compose.ui.ImageComposeScene(width, maxHeight, Density(1f)) {
        org.jetbrains.jewel.bridge.theme.SwingBridgeTheme {
          j3.ui.kit.ProvideKit { Box(Modifier.fillMaxWidth().onGloballyPositioned { height = it.size.height }) { content() } }
        }
      }.also { made = it }
    }
    var image = withContext(Dispatchers.EDT) { scene.render(0) }
    for (frame in 1..12) {
      delay(250)
      image = withContext(Dispatchers.EDT) { scene.render(frame * 250_000_000L) }
    }
    val bytes = image.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)?.bytes ?: return BufferedImage(width, 1, BufferedImage.TYPE_INT_RGB)
    val drawn = ImageIO.read(java.io.ByteArrayInputStream(bytes))
    return drawn.getSubimage(0, 0, width, height.coerceIn(1, maxHeight))
  }
  finally {
    made?.let { scene -> withContext(kotlinx.coroutines.NonCancellable + Dispatchers.EDT) { scene.close() } }
  }
}

/**
 * Every sample as a file tab draws it: an editor of the file's text with the highlighter the platform makes for the
 * file, under the scheme that is on, in three columns, each under its file's name. On the UI thread.
 */
private fun filesPicture(project: Project, files: Map<HighlightSample, VirtualFile?>): BufferedImage {
  val factory = EditorFactory.getInstance()
  val scheme = EditorColorsManager.getInstance().globalScheme
  val drawn = ArrayList<Pair<String, BufferedImage>>()
  for ((sample, file) in files) {
    val document = factory.createDocument(sample.code)
    val editor = factory.createViewer(document, project) as EditorEx
    try {
      editor.colorsScheme = scheme
      if (file != null) editor.highlighter = EditorHighlighterFactory.getInstance().createEditorHighlighter(file, scheme, project)
      editor.settings.isLineNumbersShown = false
      editor.settings.isFoldingOutlineShown = false
      editor.settings.additionalLinesCount = 0
      val lines = sample.code.lines().size
      val height = editor.lineHeight * lines + 8
      drawn += "${sample.file} · ${file?.fileType?.name}" to drawnAt(editor.component, 560, height)
    }
    finally {
      factory.releaseEditor(editor)
    }
  }
  val columns = drawn.chunked((drawn.size + 2) / 3).map { part -> StatesSheet.stack(part.map { it.second }, part.map { it.first }) }
  return StatesSheet.beside(columns)
}

/** The dev commands of part 16, by [command]: the line each says. */
internal suspend fun p16(project: Project, command: String): String {
  val name = command.substringBefore(' ')
  return "$name: " + try {
    if (devHomeProblem(System.getProperty("j3.home"), System.getProperty("user.home")) != null) "not the dev home, nothing was done"
    else when (name) {
      "highlight" -> p16Highlight(project, j3.J3Paths.home())
      else -> "no such command"
    }
  }
  catch (e: kotlinx.coroutines.CancellationException) {
    throw e
  }
  catch (e: Exception) {
    "failed: ${e.javaClass.simpleName}" + e.stackTrace.firstOrNull { it.className.startsWith("j3.") }?.let { " at ${it.fileName}:${it.lineNumber}" }.orEmpty()
  }
}
