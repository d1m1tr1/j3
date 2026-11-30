package j3.ui.files

import com.intellij.openapi.components.Service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.impl.EditorTabTitleProvider
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import j3.threads.NOTES_FILE
import j3.workspace.J3Workspace

/**
 * The id of the thread whose notes the file at [path] is, when it is the notes of a thread: `notes.md` directly in
 * a folder directly in [threads], the folder of the threads. Null for any other file. Reads nothing.
 */
fun notesThread(path: String, threads: String): String? {
  val root = threads.trimEnd('/')
  if (root.isEmpty() || !path.startsWith("$root/")) return null
  val parts = path.removePrefix("$root/").split('/')
  return if (parts.size == 2 && parts[1] == NOTES_FILE && parts[0].isNotEmpty() && parts[0] != "." && parts[0] != "..") parts[0] else null
}

/** What the tab of the notes of the thread called [title] is called: `Notes · Fix paste into the composer`. */
fun notesTabTitle(title: String): String {
  return "Notes · ${title.lineSequence().firstOrNull().orEmpty().trim().ifEmpty { "thread" }}"
}

private fun threadsFolder(): String? = try { j3.J3Paths.threads().toString() } catch (_: Exception) { null }

/** Names the tab of a thread's notes by the thread ([notesTabTitle]). Reads what is kept in memory. */
internal class NotesTabTitleProvider : EditorTabTitleProvider, DumbAware {
  override fun getEditorTabTitle(project: Project, file: VirtualFile): String? {
    if (!file.isInLocalFileSystem || file.name != NOTES_FILE || !J3Workspace.isWorkspace(project)) return null
    val id = notesThread(file.path, threadsFolder() ?: return null) ?: return null
    return j3.sessions.ThreadSessions.getInstance().store.get(id)?.let { notesTabTitle(it.title) }
  }
}

/**
 * Saves what the user typed into the notes of a thread when their tab is left or closed, as the platform saves any
 * file: the agent reads the file from the disk, and must not read it older than the user sees it. j3 writes no
 * word of its own. Made when notes are first opened.
 */
@Service(Service.Level.PROJECT)
internal class NotesTabs(project: Project) {
  init {
    project.messageBus.connect().subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun selectionChanged(event: FileEditorManagerEvent) {
        event.oldFile?.let(::save)
      }
    })
    project.messageBus.connect().subscribe(FileEditorManagerListener.Before.FILE_EDITOR_MANAGER, object : FileEditorManagerListener.Before {
      override fun beforeFileClosed(source: FileEditorManager, file: VirtualFile) = save(file)
    })
  }

  private fun save(file: VirtualFile) {
    if (!file.isInLocalFileSystem || file.name != NOTES_FILE || notesThread(file.path, threadsFolder() ?: return) == null) return
    val documents = FileDocumentManager.getInstance()
    documents.getCachedDocument(file)?.takeIf { documents.isDocumentUnsaved(it) }?.let { documents.saveDocument(it) }
  }
}
