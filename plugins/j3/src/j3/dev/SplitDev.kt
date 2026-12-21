package j3.dev

import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Splitter
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.WindowManager
import com.intellij.ui.tabs.impl.JBTabsImpl
import com.intellij.util.ui.UIUtil
import j3.J3Paths
import j3.agents.AgentDefinitions
import j3.sessions.ThreadSessions
import j3.ui.chat.ThreadFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.awt.Component
import java.awt.image.BufferedImage
import java.nio.file.Files
import javax.imageio.ImageIO
import javax.swing.JComponent
import javax.swing.JSplitPane
import javax.swing.SwingUtilities

/*
 * The dev command `split-halves` (#78): Split Right and Split Down of a thread tab and Split Right of a text file
 * tab, through the platform's own split of an editor window. Each step says the proportion, the sizes and the least
 * sizes of both halves and of each tab in them, then sets the proportion to 0.3 and to 0.7 and says the sizes again.
 * It runs only on editors that are not split: each case ends with the editors as one window again. The frame is
 * painted in-process, never captured from the screen: `dev-split-<case>.png` in the dev home.
 */

private const val LONG_TITLE = "Look into why the split halves of the editor come out uneven and why the divider between them cannot be dragged at all"

internal suspend fun splitHalves(project: Project, remember: (String) -> Unit): List<String> {
  val said = ArrayList<String>()
  if (withContext(Dispatchers.EDT) { FileEditorManagerEx.getInstanceEx(project).windows.size } > 1) return listOf("j3 dev split-halves: refused, the editors are split already")
  val store = ThreadSessions.getInstance().store
  val files = project.service<ThreadFiles>()
  val long = store.create(J3Paths.workspace().toString(), AgentDefinitions.replay.id, null, LONG_TITLE).also { remember(it.id) }
  val short = store.create(J3Paths.workspace().toString(), AgentDefinitions.replay.id, null, "Split B").also { remember(it.id) }
  val text = withContext(Dispatchers.IO) {
    val path = J3Paths.home().resolve("split-halves.txt")
    Files.writeString(path, (1..60).joinToString("\n") { "line $it of a plain text file that is split to the right" })
    LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)
  } ?: return listOf("j3 dev split-halves: no text file")
  val manager = FileEditorManagerEx.getInstanceEx(project)
  suspend fun open(file: VirtualFile) {
    withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).openFile(file, true) }
    delay(1200)
  }
  try {
    open(files.file(long.id))
    open(files.file(short.id))
    said += case(project, "thread-right", JSplitPane.HORIZONTAL_SPLIT, files.file(short.id))
    said += case(project, "thread-down", JSplitPane.VERTICAL_SPLIT, files.file(short.id))
    open(text)
    said += case(project, "file-right", JSplitPane.HORIZONTAL_SPLIT, text)
  }
  finally {
    withContext(kotlinx.coroutines.NonCancellable + Dispatchers.EDT) {
      manager.currentWindow?.unsplitAll()
      FileEditorManager.getInstance(project).closeFile(text)
    }
  }
  return said
}

private fun JComponent.words() = "${width}x$height min=${minimumSize.width}x${minimumSize.height}"

/** Each tab of [window]: its title cut to 24, the least size of its component, whether it is shown, and the width its label wants. */
private fun tabsOf(window: EditorWindow): String {
  val tabs = window.tabbedPane.tabs as JBTabsImpl
  val each = tabs.tabs.joinToString(", ") { info ->
    val c = info.component
    "'${info.text.take(24)}' min=${c.minimumSize.width}x${c.minimumSize.height} shown=${c.isShowing} label=${tabs.getTabLabel(info)?.preferredSize?.width}"
  }
  return "tabs min=${tabs.minimumSize.width}x${tabs.minimumSize.height} [$each]"
}

private suspend fun case(project: Project, name: String, orientation: Int, file: VirtualFile): String {
  val manager = FileEditorManagerEx.getInstanceEx(project)
  val frame = WindowManager.getInstance().getFrame(project) ?: return "j3 dev split-halves $name: no window"
  val (window, before) = withContext(Dispatchers.EDT) {
    val window = manager.currentWindow!!
    window.setSelectedComposite(file, true)
    window to "before: ${tabsOf(window)}"
  }
  delay(800)
  val newWindow = withContext(Dispatchers.EDT) { window.split(orientation, true, file, true) } ?: return "j3 dev split-halves $name: no split"
  delay(1500)
  val vertical = orientation == JSplitPane.VERTICAL_SPLIT
  fun halves(splitter: Splitter): String {
    val first = splitter.firstComponent
    val second = splitter.secondComponent
    val along = if (vertical) splitter.height else splitter.width
    val a = if (vertical) first.height else first.width
    val b = if (vertical) second.height else second.width
    return "proportion=${"%.3f".format(splitter.proportion)} splitter=$along first=${first.words()} second=${second.words()} share=${"%.3f".format(a.toDouble() / (a + b).coerceAtLeast(1))}/${"%.3f".format(b.toDouble() / (a + b).coerceAtLeast(1))}"
  }
  return withContext(Dispatchers.EDT) {
    val splitter = generateSequence(newWindow.component as Component) { it.parent }.firstOrNull { it is Splitter } as? Splitter
                   ?: return@withContext "j3 dev split-halves $name: no splitter"
    val split = halves(splitter)
    val left = tabsOf(window)
    val right = tabsOf(newWindow)
    val surface = UIUtil.uiTraverser(newWindow.component).filter(JComponent::class.java).firstOrNull { it.javaClass.name.contains("JewelComposePanelWrapper") && it.isShowing }
    val inHalf = surface?.let { val at = SwingUtilities.convertPoint(it, 0, 0, newWindow.component); "surface=${at.x},${at.y} ${it.width}x${it.height} of half ${newWindow.component.width}x${newWindow.component.height}" } ?: "surface=none"
    paint(frame, "dev-split-$name.png")
    splitter.proportion = 0.3f
    splitter.revalidate()
    splitter.validate()
    val moved = halves(splitter)
    paint(frame, "dev-split-$name-03.png")
    splitter.proportion = 0.7f
    splitter.revalidate()
    splitter.validate()
    val other = halves(splitter)
    "j3 dev split-halves $name: $before | after split: $split | new $inHalf | first $left | second $right | at 0.3: $moved | at 0.7: $other"
  }.also {
    withContext(Dispatchers.EDT) { manager.currentWindow?.unsplitAll() }
    delay(800)
  }
}

private fun paint(frame: java.awt.Frame, name: String) {
  frame.validate()
  val image = BufferedImage(frame.width.coerceAtLeast(1), frame.height.coerceAtLeast(1), BufferedImage.TYPE_INT_RGB)
  val g = image.createGraphics()
  frame.paint(g)
  g.dispose()
  ImageIO.write(image, "png", J3Paths.home().resolve(name).toFile())
}
