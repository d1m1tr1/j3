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

  /** What each open tab showed when it was last refreshed, so a tab is refreshed only when its title or its mark changed. */
  private val shown = HashMap<String, TabLook>()

  fun file(threadId: String): ThreadVirtualFile = files.computeIfAbsent(threadId) { ThreadVirtualFile(it) }

  fun close(threadId: String) {
    val file = files.remove(threadId) ?: return
    synchronized(shown) { shown.remove(threadId) }
    FileEditorManager.getInstance(project).closeFile(file)
  }

  /**
   * Refreshes each open tab whose title or mark changed. The mark follows the thread's agent and state.
   * A tab that did not change is not touched, so nothing repaints.
   */
  fun refreshMarks() {
    val manager = FileEditorManager.getInstance(project)
    val store = ThreadSessions.getInstance().store
    for (file in files.values) {
      if (!manager.isFileOpen(file)) {
        synchronized(shown) { shown.remove(file.threadId) }
        continue
      }
      val thread = store.get(file.threadId)
      val look = TabLook(thread?.title?.ifBlank { "Thread" }, thread?.let { tabMarkOf(it) })
      if (synchronized(shown) { shown.changed(file.threadId, look) }) manager.updateFilePresentation(file)
    }
  }

  /** Tab titles come from the thread's title, which changes after the first message. */
  fun refreshTitles() {
    refreshMarks()
    // The line of a thread's colour label under its tab follows the thread too.
    com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater({ if (!project.isDisposed) project.getService(ThreadTabLines::class.java).show() }, com.intellij.openapi.application.ModalityState.any())
  }
}

/** What a thread's tab shows: its [title] and its [mark]. */
internal data class TabLook(val title: String?, val mark: TabMark?)

/** Records [look] for [id] and says whether it differs from the one recorded before. The first look of a tab is a change. */
internal fun MutableMap<String, TabLook>.changed(id: String, look: TabLook): Boolean = put(id, look) != look

/** The most characters a tab of j3 shows of its title. */
internal const val TAB_TITLE_MOST = 40

/**
 * What a tab of j3 says of [title]: all of it up to [TAB_TITLE_MOST] characters, else its start and "…". The width
 * of the first tab counts toward the least width of its editor window, so a long title would keep a split from
 * giving that window less than the whole title. The tab's tooltip has the whole title.
 */
internal fun cutTabTitle(title: String): String {
  if (title.codePointCount(0, title.length) <= TAB_TITLE_MOST) return title
  return title.substring(0, title.offsetByCodePoints(0, TAB_TITLE_MOST - 1)).trimEnd() + "…"
}

/** What a thread's tab says of [title] ([cutTabTitle]); "Thread" for a blank one. */
internal fun threadTabTitle(title: String): String = cutTabTitle(title.ifBlank { "Thread" })

internal class ThreadTabTitleProvider : EditorTabTitleProvider {
  private fun titleOf(file: VirtualFile): String? =
    (file as? ThreadVirtualFile)?.let { ThreadSessions.getInstance().store.get(it.threadId) }?.title?.ifBlank { "Thread" }

  override fun getEditorTabTitle(project: Project, file: VirtualFile): String? = titleOf(file)?.let(::threadTabTitle)

  /** The whole title, which the tab may cut. */
  override fun getEditorTabTooltipHtml(project: Project, virtualFile: VirtualFile): com.intellij.openapi.util.text.HtmlChunk? =
    titleOf(virtualFile)?.let { com.intellij.openapi.util.text.HtmlChunk.text(it) }
}
