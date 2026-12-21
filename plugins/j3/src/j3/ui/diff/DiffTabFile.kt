package j3.ui.diff

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.impl.EditorTabTitleProvider
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import j3.ui.panel.ThreadPanelController
import j3.ui.right.scopeShown
import java.util.concurrent.ConcurrentHashMap
import javax.swing.Icon

internal class DiffTabFileType private constructor() : FileType {
  override fun getName(): String = "J3Diff"
  override fun getDescription(): String = "j3 diff"
  override fun getDefaultExtension(): String = ""
  override fun getIcon(): Icon = j3.ui.windows.J3Icons.Diff
  override fun isBinary(): Boolean = true
  override fun isReadOnly(): Boolean = true

  companion object {
    val INSTANCE = DiffTabFileType()
  }
}

/**
 * Stands for the diff of a thread in the editor area: one tab for each thread, which shows the file that is chosen
 * in Changes. It has no content of its own. [shownPath] is the file the tab shows now, from the top of the thread's
 * folder: the bottom bar says where the user is by it.
 */
internal class DiffTabFile(val threadId: String) : LightVirtualFile("diff-$threadId", DiffTabFileType.INSTANCE, "") {
  @Volatile
  var shownPath: String? = null

  /** What the tab is called now. Set by the tab itself, on the UI thread. */
  @Volatile
  var title: String = "Diff"

  init {
    isWritable = false
  }
}

/** One [DiffTabFile] per thread in this window: a file of a thread opens in the tab the thread has. */
@Service(Service.Level.PROJECT)
internal class DiffTabs(private val project: Project) {
  private val files = ConcurrentHashMap<String, DiffTabFile>()

  fun file(threadId: String): DiffTabFile = files.computeIfAbsent(threadId) { DiffTabFile(it) }

  /** Brings the diff tab of the thread to the front, and makes it when there is none. On the UI thread. */
  fun open(threadId: String, focus: Boolean = true) {
    if (project.isDisposed) return
    FileEditorManager.getInstance(project).openFile(file(threadId), focus)
  }

  /** Closes the diff tab of a thread that is gone. On the UI thread. */
  fun close(threadId: String) {
    val file = files.remove(threadId) ?: return
    FileEditorManager.getInstance(project).closeFile(file)
  }

  /** The tab of the thread when it is open, else null. */
  fun tab(threadId: String): DiffTab? {
    val file = files[threadId] ?: return null
    return FileEditorManager.getInstance(project).getEditors(file).firstNotNullOfOrNull { (it as? DiffTabEditor)?.tab }
  }

  /** The diff tab that is in front in the editor area, or null. */
  fun front(): DiffTab? = (FileEditorManager.getInstance(project).selectedEditor as? DiffTabEditor)?.tab

  /** The title of the tab follows the file and the scope. */
  fun retitle(file: DiffTabFile, title: String) {
    if (file.title == title) return
    file.title = title
    val manager = FileEditorManager.getInstance(project)
    if (manager.isFileOpen(file)) manager.updateFilePresentation(file)
  }
}

internal class DiffTabTitleProvider : EditorTabTitleProvider {
  override fun getEditorTabTitle(project: Project, file: VirtualFile): String? = wholeTitle(project, file)?.let { j3.ui.chat.cutTabTitle(it) }

  override fun getEditorTabTooltipHtml(project: Project, virtualFile: VirtualFile): com.intellij.openapi.util.text.HtmlChunk? =
    wholeTitle(project, virtualFile)?.let { com.intellij.openapi.util.text.HtmlChunk.text(it) }

  private fun wholeTitle(project: Project, file: VirtualFile): String? {
    val diff = file as? DiffTabFile ?: return null
    // Before the tab has drawn itself: from what is chosen for the thread.
    if (diff.title != "Diff") return diff.title
    val controller = project.service<ThreadPanelController>()
    val choice = controller.right.choiceOf(diff.threadId)
    val state = controller.state.value?.takeIf { it.threadId == diff.threadId }
    val scope = if (state == null) choice.scope else scopeShown(choice.scope, state.turnSnapshot, state.branchBase)
    return diffTabTitle(scope, choice.selected)
  }
}
