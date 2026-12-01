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

/** How the last save of notes went, for a dev command: whether the notes hold the text, whether the file was written on the UI thread, and whether the document still counts as unsaved. */
internal class NotesSaved(val saved: Boolean, val onUiThread: Boolean, val unsavedAfter: Boolean)

/**
 * Saves what the user typed into the notes of a thread when their tab is left or closed: the agent reads the file
 * from the disk, and must not read it older than the user sees it. The text is taken on the UI thread, as the bytes
 * the file is to hold (its line ends, its encoding and its mark of byte order kept), and written off it
 * ([j3.threads.saveNotes]: a new file beside the notes that takes their name in one move). Then the platform is told
 * to look at the file, off the UI thread too, and a document that still holds the text that was written counts as
 * saved, so that the platform does not write it once more on the UI thread.
 *
 * From the moment the text is taken until the platform has looked at the file, a difference between a file and
 * words in memory is settled for the words, with no question to the user ([FileDocumentManager.overrideConflictResolution]):
 * the file j3 wrote is older than anything typed since. That holds for every file of the window for those moments.
 * Words typed while the text was being written stay unsaved, and go with the next leave, or when the platform saves
 * what is open. Notes that the platform saved itself meanwhile are not written over with the older text. Left as it
 * is: the platform's own save between that last look and the write (a few instructions apart) would be written over
 * by the older text until the next save. j3 writes no word of its own. Made when notes are first opened.
 */
@Service(Service.Level.PROJECT)
internal class NotesTabs(project: Project, private val scope: kotlinx.coroutines.CoroutineScope) : com.intellij.openapi.Disposable {
  /** One save after the other: the later text is the one that stands. */
  private val writes = kotlinx.coroutines.Dispatchers.IO.limitedParallelism(1)

  @Volatile
  internal var lastSave: NotesSaved? = null

  init {
    project.messageBus.connect(this).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun selectionChanged(event: FileEditorManagerEvent) {
        event.oldFile?.let(::save)
      }
    })
    project.messageBus.connect(this).subscribe(FileEditorManagerListener.Before.FILE_EDITOR_MANAGER, object : FileEditorManagerListener.Before {
      override fun beforeFileClosed(source: FileEditorManager, file: VirtualFile) { save(file) }
    })
  }

  override fun dispose() {}

  /** On the UI thread: takes the text, and has it written off it. The job, or null when there is nothing to save. */
  internal fun save(file: VirtualFile): kotlinx.coroutines.Job? {
    if (!file.isInLocalFileSystem || file.name != NOTES_FILE || notesThread(file.path, threadsFolder() ?: return null) == null) return null
    val documents = FileDocumentManager.getInstance()
    val document = documents.getCachedDocument(file)?.takeIf { documents.isDocumentUnsaved(it) } ?: return null
    // Through the file system of the JDK itself: a folder opened through the app's own cannot be held open, and nothing would be saved.
    val folder = j3.checkpoints.jdkFileSystem().getPath(file.path).parent ?: return null
    // A text the file's encoding cannot say is left to the platform, which asks the user about it.
    val bytes = j3.threads.notesBytes(document.text, documents.getLineSeparator(file, null), file.charset, file.bom) ?: return null
    val stamp = document.modificationStamp
    // Held from here until the platform has looked at the file, and let go whatever happens in between, at the latest with the window.
    val keep = com.intellij.openapi.util.Disposer.newDisposable(this, "j3 notes being saved")
    documents.overrideConflictResolution(FileDocumentManager.ConflictResolution.KEEP_MEMORY_CHANGES, keep)
    return scope.launch(writes) {
      run {
        // Saved by the platform since the text was taken: what is on the disk is newer than this text.
        if (!kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.EDT) { documents.isDocumentUnsaved(document) }) return@launch
        val onUi = com.intellij.openapi.application.ApplicationManager.getApplication().isDispatchThread
        val saved = j3.threads.saveNotes(folder, bytes)
        // Said to be changed, and looked at now: the platform knows the file as it is before the document is touched.
        if (saved && file.isValid) com.intellij.openapi.vfs.VfsUtil.markDirtyAndRefresh(false, false, false, file)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.EDT) {
          if (saved && file.isValid && document.modificationStamp == stamp && documents.isDocumentUnsaved(document)) {
            // As new as its file: the platform lets it go with nothing written.
            (document as? com.intellij.openapi.editor.ex.DocumentEx)?.setModificationStamp(file.modificationStamp)
            documents.saveDocument(document)
          }
          lastSave = NotesSaved(saved, onUi, documents.isDocumentUnsaved(document))
        }
      }
    }.also { job ->
      // Let go when the save is over, however it ended, also when it never began.
      job.invokeOnCompletion { com.intellij.openapi.util.Disposer.dispose(keep) }
    }
  }
}
