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
import kotlinx.coroutines.launch
import com.intellij.openapi.application.EDT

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

/** How the last save of notes went, for a dev command: whether the notes hold the text, and whether the file was written on the UI thread. */
internal class NotesSaved(val saved: Boolean, val onUiThread: Boolean, val unsavedAfter: Boolean)

/**
 * Saves what the user typed into the notes of a thread when their tab is left or closed: the agent reads the file
 * from the disk, and must not read it older than the user sees it. The text is taken on the UI thread and written
 * off it ([j3.threads.saveNotes]: a new file beside the notes that takes their name in one move); the document
 * then counts as saved, so that the platform does not write it once more on the UI thread. Words typed while the
 * text was being written stay unsaved, and go with the next leave. j3 writes no word of its own. Made when notes
 * are first opened.
 */
@Service(Service.Level.PROJECT)
internal class NotesTabs(project: Project, private val scope: kotlinx.coroutines.CoroutineScope) {
  /** One save after the other: the later text is the one that stands. */
  private val writes = kotlinx.coroutines.Dispatchers.IO.limitedParallelism(1)

  @Volatile
  internal var lastSave: NotesSaved? = null

  init {
    project.messageBus.connect().subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun selectionChanged(event: FileEditorManagerEvent) {
        event.oldFile?.let(::save)
      }
    })
    project.messageBus.connect().subscribe(FileEditorManagerListener.Before.FILE_EDITOR_MANAGER, object : FileEditorManagerListener.Before {
      override fun beforeFileClosed(source: FileEditorManager, file: VirtualFile) { save(file) }
    })
  }

  /** On the UI thread: takes the text, and has it written off it. The job, or null when there is nothing to save. */
  internal fun save(file: VirtualFile): kotlinx.coroutines.Job? {
    if (!file.isInLocalFileSystem || file.name != NOTES_FILE || notesThread(file.path, threadsFolder() ?: return null) == null) return null
    val documents = FileDocumentManager.getInstance()
    val document = documents.getCachedDocument(file)?.takeIf { documents.isDocumentUnsaved(it) } ?: return null
    val text = document.text
    val stamp = document.modificationStamp
    val folder = java.nio.file.Path.of(file.path).parent ?: return null
    return scope.launch(writes) {
      val onUi = com.intellij.openapi.application.ApplicationManager.getApplication().isDispatchThread
      val saved = j3.threads.saveNotes(folder, text)
      kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.EDT) {
        if (saved) settled(file, document, stamp)
        lastSave = NotesSaved(saved, onUi, documents.isDocumentUnsaved(document))
      }
    }
  }

  /**
   * On the UI thread, after the notes were written off it: a document that still holds the text that was written
   * counts as saved (it is as new as its file, and the platform lets it go with nothing written), and the platform
   * is told to look at the file again. Until it has, a difference between the file and words typed meanwhile is
   * settled for the words: they are newer than the file, and are saved next.
   */
  private fun settled(file: VirtualFile, document: com.intellij.openapi.editor.Document, stamp: Long) {
    if (!file.isValid) return
    val documents = FileDocumentManager.getInstance()
    val keep = com.intellij.openapi.util.Disposer.newDisposable("j3 notes saved")
    documents.overrideConflictResolution(FileDocumentManager.ConflictResolution.KEEP_MEMORY_CHANGES, keep)
    try {
      if (document.modificationStamp == stamp && documents.isDocumentUnsaved(document)) {
        (document as? com.intellij.openapi.editor.ex.DocumentEx)?.setModificationStamp(file.modificationStamp)
        documents.saveDocument(document)
      }
    }
    finally {
      file.refresh(true, false) { com.intellij.openapi.util.Disposer.dispose(keep) }
    }
  }
}
