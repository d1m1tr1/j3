package j3.ui.chat

import com.intellij.icons.AllIcons
import com.intellij.openapi.components.Service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.impl.EditorTabTitleProvider
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import j3.sessions.ThreadSessions
import java.util.concurrent.ConcurrentHashMap
import javax.swing.Icon

internal class ThreadFileType private constructor() : FileType {
  override fun getName(): String = "J3Thread"
  override fun getDescription(): String = "j3 thread"
  override fun getDefaultExtension(): String = ""
  override fun getIcon(): Icon = AllIcons.Toolwindows.ToolWindowMessages
  override fun isBinary(): Boolean = true
  override fun isReadOnly(): Boolean = true

  companion object {
    val INSTANCE = ThreadFileType()
  }
}

/** Stands for a thread in the editor area, so a thread opens as a tab next to diffs and files. It has no content of its own. */
internal class ThreadVirtualFile(val threadId: String) : LightVirtualFile("thread-$threadId", ThreadFileType.INSTANCE, "") {
  init {
    isWritable = false
  }
}

/** One [ThreadVirtualFile] per thread in this window, so opening a thread twice focuses its tab instead of adding another. */
@Service(Service.Level.PROJECT)
internal class ThreadFiles(private val project: Project) {
  private val files = ConcurrentHashMap<String, ThreadVirtualFile>()

  fun file(threadId: String): ThreadVirtualFile = files.computeIfAbsent(threadId) { ThreadVirtualFile(it) }

  fun close(threadId: String) {
    val file = files.remove(threadId) ?: return
    FileEditorManager.getInstance(project).closeFile(file)
  }

  /** Tab titles come from the thread's title, which changes after the first message. */
  fun refreshTitles() {
    val manager = FileEditorManager.getInstance(project)
    for (file in files.values) if (manager.isFileOpen(file)) manager.updateFilePresentation(file)
    // The line of a thread's colour label under its tab follows the thread too.
    com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater({ if (!project.isDisposed) project.getService(ThreadTabLines::class.java).show() }, com.intellij.openapi.application.ModalityState.any())
  }
}

internal class ThreadTabTitleProvider : EditorTabTitleProvider {
  override fun getEditorTabTitle(project: Project, file: VirtualFile): String? {
    val thread = (file as? ThreadVirtualFile)?.let { ThreadSessions.getInstance().store.get(it.threadId) } ?: return null
    return thread.title.ifBlank { "Thread" }
  }
}
