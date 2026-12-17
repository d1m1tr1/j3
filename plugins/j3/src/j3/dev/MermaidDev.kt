package j3.dev

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.intellij.ide.ui.LafManager
import com.intellij.notification.Notification
import com.intellij.notification.NotificationsManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.JBColor
import j3.J3Paths
import j3.diagram.DiagramLanguage
import j3.diagram.DiagramResult
import j3.ui.J3_DARK
import j3.ui.J3_LIGHT
import j3.ui.chat.Diagrams
import j3.ui.chat.MERMAID_FLOW_SAMPLE
import j3.ui.chat.MERMAID_SEQUENCE_SAMPLE
import j3.ui.chat.MarkdownMessage
import j3.ui.chat.ParsedMessages
import j3.ui.chat.ProvideChatMarkdown
import j3.ui.chat.SourceChoices
import j3.ui.chat.cardLook
import j3.ui.chat.chatMarkdownProcessor
import j3.ui.chat.diagramKey
import j3.ui.chat.parseMessage
import j3.ui.chat.taskMarks
import j3.ui.files.DiagramContent
import j3.ui.files.DiagramFileEditor
import j3.ui.files.DiagramLayout
import j3.ui.files.DiagramTabFile
import j3.ui.files.DiagramTextEditor
import j3.ui.files.MarkdownFileEditor
import j3.ui.files.PreviewLayout
import j3.ui.files.UnlockedFiles
import j3.ui.files.openDiagram
import j3.ui.files.sameDiagram
import j3.ui.kit.KitSpace
import j3.ui.kit.LocalKit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.awt.Component
import java.awt.Container
import java.awt.event.KeyEvent
import java.nio.file.Files
import javax.accessibility.AccessibleContext
import javax.accessibility.AccessibleState
import javax.imageio.ImageIO

private const val OTHER = """classDiagram
  class Thread {
    +String title
    +send(message)
  }
  Thread --> Session"""
private const val MISTAKE = """flowchart TD
  A[Paste] --> B{Has pictures?
  B -->|yes| C[Attach]"""

private fun fenced(code: String) = "```mermaid\n$code\n```"

/** Board Mermaid, frames 1 to 6, the narrow cards, the Markdown preview and the diagram tab. Dev home only. */
internal suspend fun mermaidShots(project: Project, frame: suspend (String) -> Unit): String {
  devHomeProblem(System.getProperty("j3.home"), System.getProperty("user.home"))?.let { return it }
  val laf = LafManager.getInstance()
  val before = withContext(Dispatchers.EDT) { laf.currentUIThemeLookAndFeel }
  // The top-down sample fits even at 200. Show the same graph left-to-right to exercise scrolling too.
  val wide = MERMAID_FLOW_SAMPLE.replaceFirst("flowchart TD", "flowchart LR")
  val choices = listOf(MERMAID_FLOW_SAMPLE, MERMAID_SEQUENCE_SAMPLE, wide).associateWith(SourceChoices::shown)
  val results = mutableListOf<String>()
  try {
    for ((theme, name) in listOf(J3_LIGHT to "light", J3_DARK to "dark")) {
      withContext(Dispatchers.EDT) {
        laf.setCurrentLookAndFeel(laf.installedThemes.first { it.id == theme }, false)
        laf.updateUI()
        val notices = NotificationsManager.getNotificationsManager()
        for (owner in listOf(project, null)) notices.getNotificationsOfType(Notification::class.java, owner).forEach { it.hideBalloon() }
      }
      delay(3000)
      for (code in choices.keys) SourceChoices.set(code, false)
      val keys = withContext(Dispatchers.EDT) {
        listOf(MERMAID_FLOW_SAMPLE, MERMAID_SEQUENCE_SAMPLE, OTHER, MISTAKE).map {
          diagramKey(DiagramLanguage.MERMAID, it, !JBColor.isBright())
        }
      }
      val samples = keys.map { Diagrams.result(it) }
      Diagrams.result(keys.first().copy(code = wide))
      if (name == "light") {
        results += samples.joinToString("/") { cardLook(false, it).head }
        results += samples.filterIsInstance<DiagramResult.Drawn>().map { it.description }
      }
      val flow = fenced(MERMAID_FLOW_SAMPLE)
      val sequence = fenced(MERMAID_SEQUENCE_SAMPLE)
      sheet("flow-$name", "The paste now reads the pictures first:\n\n$flow")
      sheet("sequence-$name", sequence)
      SourceChoices.set(MERMAID_FLOW_SAMPLE, true)
      sheet("source-$name", flow)
      SourceChoices.set(MERMAID_FLOW_SAMPLE, false)
      sheet("other-$name", fenced(OTHER))
      sheet("mistake-$name", fenced(MISTAKE))
      sheet("narrow-$name", flow, wide = fenced(wide))
      results += diagramFrames(project, name, "$flow\n\n$sequence", samples.first() as DiagramResult.Drawn, keys.first().font, frame)
      diagramFileFrame(project, name, frame)
    }
  }
  finally {
    for ((code, shown) in choices) SourceChoices.set(code, shown)
    withContext(NonCancellable + Dispatchers.EDT) {
      if (before != null) {
        laf.setCurrentLookAndFeel(before, false)
        laf.updateUI()
      }
    }
  }
  return results.joinToString(" ") + " restored=" + withContext(Dispatchers.EDT) { laf.currentUIThemeLookAndFeel?.id }
}

/** Make the seventh line a real edit so the picture must survive the failed read. */
private suspend fun diagramFileFrame(project: Project, name: String, frame: suspend (String) -> Unit) {
  val manager = FileEditorManager.getInstance(project)
  val folder = withContext(Dispatchers.IO) { Files.createTempDirectory(J3Paths.home(), "mermaid-") }
  val path = folder.resolve("paste-flow.mmd")
  try {
    val file = withContext(Dispatchers.IO) {
      Files.writeString(path, MERMAID_FLOW_SAMPLE)
      requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path))
    }
    try {
      withContext(Dispatchers.EDT) {
        val editor = manager.openFile(file, true).filterIsInstance<DiagramTextEditor>().first()
        editor.showAs(DiagramLayout.BOTH)
        val picture = editor.panel.picture
        withTimeout(5000) {
          while (picture.pane.content !is DiagramContent) delay(100)
        }
        val good = picture.pane.content
        check(manager.selectedEditor === editor)
        UnlockedFiles.of(project).unlock(file)
        val document = editor.editor.document
        WriteCommandAction.runWriteCommandAction(project) {
          document.insertString(document.textLength, "\n  E --> F[Send")
        }
        editor.editor.caretModel.moveToOffset(document.textLength)
        withTimeout(5000) {
          while (!picture.statusLine.text.startsWith("Line 7:")) delay(100)
        }
        check(picture.statusLine.text.endsWith("The drawing is the last one that was read."))
        check(picture.pane.content === good && manager.selectedEditor === editor)
      }
      frame("mermaid-mmd-$name")
    }
    finally {
      withContext(NonCancellable + Dispatchers.EDT) { if (!project.isDisposed) manager.closeFile(file) }
    }
  }
  finally {
    withContext(NonCancellable + Dispatchers.IO) {
      Files.deleteIfExists(path)
      Files.deleteIfExists(folder)
    }
  }
}

private suspend fun sheet(name: String, message: String, wide: String? = null) {
  withContext(Dispatchers.Default) {
    for (sample in listOfNotNull(message, wide)) {
      val text = taskMarks(sample)
      ParsedMessages.put(text, parseMessage(text, chatMarkdownProcessor()))
    }
  }
  val image = withContext(Dispatchers.EDT) {
    StatesSheet.compose(if (wide != null) 300 else 624) {
      ProvideChatMarkdown {
        Column(Modifier.fillMaxWidth().background(LocalKit.current.colors.surfaceIsland), Arrangement.spacedBy(KitSpace.dp.s3)) {
          MarkdownMessage(message, card = false)
          if (wide != null) {
            Box(Modifier.width(NARROW_WIDTH.dp)) { MarkdownMessage(message, card = false) }
            Box(Modifier.width(NARROW_WIDTH.dp)) { MarkdownMessage(wide, card = false) }
          }
        }
      }
    }
  }
  withContext(Dispatchers.IO) { ImageIO.write(image, "png", J3Paths.home().resolve("dev-mermaid-$name.png").toFile()) }
}

private const val NARROW_WIDTH = 200

/** Open only this command's temporary file and leave an already open diagram tab alone. */
private suspend fun diagramFrames(
  project: Project, name: String, text: String, drawn: DiagramResult.Drawn, family: String, frame: suspend (String) -> Unit,
): String {
  val manager = FileEditorManager.getInstance(project)
  val existing = withContext(Dispatchers.EDT) { sameDiagram(manager.openFiles.toList(), drawn.kind, MERMAID_FLOW_SAMPLE) }
  // Use a fresh Fit tab to preserve the zoom and scroll position of any matching tab.
  val separate = existing?.let { DiagramTabFile(drawn.kind, MERMAID_FLOW_SAMPLE, drawn.drawing, drawn.description, family) }
  val folder = withContext(Dispatchers.IO) { Files.createTempDirectory(J3Paths.home(), "mermaid-") }
  val path = folder.resolve("mermaid.md")
  try {
    val file = withContext(Dispatchers.IO) {
      Files.writeString(path, text)
      requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path))
    }
    try {
      val page = withContext(Dispatchers.EDT) {
        val editor = manager.openFile(file, true).filterIsInstance<MarkdownFileEditor>().first()
        editor.showAs(PreviewLayout.PREVIEW)
        editor.previewEditor.component
      }
      delay(1600)
      frame("mermaid-file-$name")
      val keys = if (name == "light") diagramKeys(page, manager) else ""
      SourceChoices.set(MERMAID_FLOW_SAMPLE, false)
      withContext(Dispatchers.EDT) {
        if (separate != null) manager.openFile(separate, true)
        else openDiagram(project, drawn.kind, MERMAID_FLOW_SAMPLE, drawn.drawing, drawn.description, family)
      }
      delay(900)
      val zoom = withContext(Dispatchers.EDT) {
        val editor = manager.selectedEditor as DiagramFileEditor
        val pane = editor.picturePanel.pane
        check(pane.fit && (separate == null || editor.file === separate))
        val label = if (name == "light") editor.javaClass.simpleName else ""
        "$label Fit=${pane.shownPercent()}%"
      }
      frame("mermaid-tab-$name")
      return listOf(name, keys, zoom.trim()).filter { it.isNotEmpty() }.joinToString(" ")
    }
    finally {
      withContext(NonCancellable + Dispatchers.EDT) {
        (separate ?: sameDiagram(manager.openFiles.toList(), drawn.kind, MERMAID_FLOW_SAMPLE))?.let { manager.closeFile(it) }
        manager.closeFile(file)
      }
    }
  }
  finally {
    withContext(NonCancellable + Dispatchers.IO) {
      Files.deleteIfExists(path)
      Files.deleteIfExists(folder)
    }
  }
}

/** Only this preview receives keys. Never activate Copy, even if focus takes an unexpected route. */
private suspend fun diagramKeys(page: Component, manager: FileEditorManager): String {
  fun focused(at: AccessibleContext?, depth: Int = 0): String? {
    if (at == null || depth > 60) return null
    for (index in 0 until at.accessibleChildrenCount) {
      focused(at.getAccessibleChild(index)?.accessibleContext, depth + 1)?.let { return it }
    }
    return if (at.accessibleStateSet.contains(AccessibleState.FOCUSED)) at.accessibleName else null
  }
  fun listening(at: Component): Component? =
    at.takeIf { it.keyListeners.isNotEmpty() } ?: (at as? Container)?.components?.firstNotNullOfOrNull { listening(it) }
  suspend fun press(code: Int, char: Char, expected: String? = null): String? {
    withContext(Dispatchers.EDT) {
      if (expected != null && focused(page.accessibleContext) != expected) return@withContext
      val target = listening(page) ?: return@withContext
      val now = System.currentTimeMillis()
      for (listener in target.keyListeners) listener.keyPressed(KeyEvent(target, KeyEvent.KEY_PRESSED, now, 0, code, char))
      for (listener in target.keyListeners) listener.keyReleased(KeyEvent(target, KeyEvent.KEY_RELEASED, now, 0, code, char))
    }
    delay(350)
    return withContext(Dispatchers.EDT) { focused(page.accessibleContext) }
  }
  // The preview's own scroll area may take the first Tab before the card.
  var source: String? = null
  for (attempt in 1..6) {
    source = press(KeyEvent.VK_TAB, '\t')
    if (source == "Source") break
  }
  val space = press(KeyEvent.VK_SPACE, ' ', "Source")
  val shown = SourceChoices.shown(MERMAID_FLOW_SAMPLE)
  val copy = press(KeyEvent.VK_TAB, '\t')
  val open = press(KeyEvent.VK_TAB, '\t')
  press(KeyEvent.VK_ENTER, '\n', "Open")
  val entered = withContext(Dispatchers.EDT) { manager.selectedEditor is DiagramFileEditor }
  return "keys=$source/$copy/$open space=$space shown=$shown enter=$entered"
}
