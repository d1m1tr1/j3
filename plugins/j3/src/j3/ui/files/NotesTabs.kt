package j3.ui.files

import com.intellij.openapi.components.Service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.impl.EditorTabTitleProvider
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.HtmlChunk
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
  return "Notes · ${j3.threads.notesDisplayText(title.lineSequence().firstOrNull().orEmpty().trim()).ifEmpty { "thread" }}"
}

private fun threadsFolder(): String? = try { j3.J3Paths.threads().toString() } catch (_: Exception) { null }

/** Names the tab of a thread's notes by the thread ([notesTabTitle]). Reads what is kept in memory. */
internal class NotesTabTitleProvider : EditorTabTitleProvider, DumbAware {
  private fun wholeTitle(project: Project, file: VirtualFile): String? {
    if (!file.isInLocalFileSystem || file.name != NOTES_FILE || !J3Workspace.isWorkspace(project)) return null
    val id = notesThread(file.path, threadsFolder() ?: return null) ?: return null
    return notesTabTitle(j3.sessions.ThreadSessions.getInstance().store.get(id)?.title.orEmpty())
  }

  override fun getEditorTabTitle(project: Project, file: VirtualFile): String? = wholeTitle(project, file)?.let { j3.ui.chat.cutTabTitle(it) }

  override fun getEditorTabTooltipHtml(project: Project, virtualFile: VirtualFile): HtmlChunk? =
    wholeTitle(project, virtualFile)?.let { HtmlChunk.text(it) }
}

/** How the last save of notes went, for a dev command: whether the notes hold the text, whether the file was written on the UI thread, whether the document still counts as unsaved, and whether other notes were found on the disk than the editor took its text from. */
internal class NotesSaved(val saved: Boolean, val onUiThread: Boolean, val unsavedAfter: Boolean, val changedOnDisk: Boolean = false)

/**
 * Saves what the user typed into the notes of a thread when their tab is left or closed: the agent reads the file
 * from the disk, and must not read it older than the user sees it. The text is taken on the UI thread, as the bytes
 * the file is to hold (its line ends, its encoding and its mark of byte order kept), and written off it
 * ([j3.threads.saveNotesIfSame]: a new file beside the notes that takes their name in one move). Then the platform is told
 * to look at the file, off the UI thread too, and a document that still holds the text that was written counts as
 * saved, so that the platform does not write it once more on the UI thread.
 *
 * A save never writes over notes the editor did not take its text from. What the notes held when the editor took
 * them is remembered ([bases]: when the document was loaded or loaded again, saved by the platform, or written by
 * this save), and compared with the notes on the disk right before the move. Other notes there, the agent's: nothing
 * is written; a tab with nothing of the user's in it shows the disk again, and any other gets a strip
 * ([j3.threads.NOTES_CHANGED]) with `Keep mine` (the text is written over the notes as they are then) and `Take the
 * agent's` (the tab shows the disk). While a save of j3's is under way and until the user has answered, the platform
 * saves these notes neither ([NotesSaveVetoer]): when the app quits meanwhile, the agent's text stands. A document
 * counts as saved only while the disk still holds what was written, asked after the platform has looked at the file. Notes whose file holds line ends of
 * two kinds read as changed at their first save: the strip then asks once.
 *
 * From the moment the text is taken until the platform has looked at the file, and while a strip is shown in an
 * open tab, a difference between a file and words in memory is settled for the words, with no question of the
 * platform's ([FileDocumentManager.overrideConflictResolution]). That holds for every file of the window for those
 * moments, and is given back when the notes are renamed, moved or deleted meanwhile ([noLonger]). A window or an
 * app that closes with a strip unanswered writes what was typed beside the notes ([keepTyped]). Words typed while the text was being written stay unsaved, and go with the next leave. Left as it is: the
 * platform's own save of notes that no save of j3's has looked at yet does not compare. j3 writes no word of its
 * own. Made when notes are first opened.
 */
@Service(Service.Level.PROJECT)
internal class NotesTabs(private val project: Project, private val scope: kotlinx.coroutines.CoroutineScope) : com.intellij.openapi.Disposable {
  /** One save after the other: the later text is the one that stands. */
  private val writes = kotlinx.coroutines.Dispatchers.IO.limitedParallelism(1)

  /** What notes held when their editor took its text; [seen] is null for a text taken from no file. */
  private class Base(val seen: j3.threads.NotesSeen?)

  /** By the path of the notes. Written where the platform loads a document, which is any thread. */
  private val bases = java.util.concurrent.ConcurrentHashMap<String, Base>()

  /** The notes whose user has not answered the strip yet. */
  private val asked: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

  /** What holds the platform's own question back while a strip is shown, by the notes: only while a tab of them is open. On the UI thread. */
  private val held = HashMap<String, com.intellij.openapi.Disposable>()

  /** The notes a save of j3's is under way for, with how many: the platform saves none of them meanwhile. */
  private val saving = java.util.concurrent.ConcurrentHashMap<String, Int>()

  /** One save or reading at a time, from its look at what is known of the notes to what it does in the tab. */
  private val turn = kotlinx.coroutines.sync.Mutex()

  /** The strips that are shown, by the editor each is in. On the UI thread. */
  private val strips = java.util.WeakHashMap<com.intellij.openapi.fileEditor.FileEditor, javax.swing.JComponent>()

  @Volatile
  internal var lastSave: NotesSaved? = null

  init {
    project.messageBus.connect(this).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun selectionChanged(event: FileEditorManagerEvent) {
        event.oldFile?.let(::save)
      }

      // Notes that are opened again while their strip waits show it again.
      override fun fileOpened(source: FileEditorManager, file: VirtualFile) {
        if (!isNotes(file)) return
        took(file)
        if (file.path in asked) ask(file)
      }

      // The last tab of notes that wait for an answer is closed: the platform's own question is held back no longer. The platform still saves nothing of them.
      override fun fileClosed(source: FileEditorManager, file: VirtualFile) {
        if (isNotes(file) && !source.isFileOpen(file)) held.remove(file.path)?.let { com.intellij.openapi.util.Disposer.dispose(it) }
      }
    })
    project.messageBus.connect(this).subscribe(FileEditorManagerListener.Before.FILE_EDITOR_MANAGER, object : FileEditorManagerListener.Before {
      override fun beforeFileClosed(source: FileEditorManager, file: VirtualFile) { save(file) }
    })
    // Whenever the platform says a document is as its file: that is what the editor took its text from.
    com.intellij.openapi.application.ApplicationManager.getApplication().messageBus.connect(this).subscribe(com.intellij.openapi.fileEditor.FileDocumentManagerListener.TOPIC, object : com.intellij.openapi.fileEditor.FileDocumentManagerListener {
      override fun fileContentLoaded(file: VirtualFile, document: com.intellij.openapi.editor.Document) = asFile(file, document)
      override fun fileContentReloaded(file: VirtualFile, document: com.intellij.openapi.editor.Document) = asFile(file, document)
      override fun afterDocumentSaved(document: com.intellij.openapi.editor.Document) {
        FileDocumentManager.getInstance().getFile(document)?.let { asFile(it, document) }
      }
    })
    // Notes that are renamed, moved or deleted while their strip waits are no notes any more: what was held back for them is given back.
    com.intellij.openapi.application.ApplicationManager.getApplication().messageBus.connect(this).subscribe(com.intellij.openapi.vfs.VirtualFileManager.VFS_CHANGES, object : com.intellij.openapi.vfs.newvfs.BulkFileListener {
      override fun before(events: List<com.intellij.openapi.vfs.newvfs.events.VFileEvent>) {
        if (asked.isEmpty() && held.isEmpty()) return
        val gone = events.mapNotNull { event ->
          when (event) {
            is com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent, is com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent -> event.file
            is com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent -> event.file.takeIf { event.isRename }
            else -> null
          }?.takeIf { it.isInLocalFileSystem }
        }
        if (gone.isEmpty()) return
        val application = com.intellij.openapi.application.ApplicationManager.getApplication()
        // Asked before the change: the paths are the ones the notes had.
        val paths = gone.map { it.path }
        if (application.isDispatchThread) paths.forEach(::noLonger) else application.invokeLater({ paths.forEach(::noLonger) }, com.intellij.openapi.application.ModalityState.any())
      }
    })
    // The window or the app closes while a strip waits: what was typed is kept in a file of its own beside the notes.
    com.intellij.openapi.application.ApplicationManager.getApplication().messageBus.connect(this).subscribe(com.intellij.openapi.project.ProjectManager.TOPIC, object : com.intellij.openapi.project.ProjectManagerListener {
      override fun projectClosing(closing: Project) { if (closing === project) keepTyped() }
    })
    com.intellij.openapi.application.ApplicationManager.getApplication().messageBus.connect(this).subscribe(com.intellij.ide.AppLifecycleListener.TOPIC, object : com.intellij.ide.AppLifecycleListener {
      override fun appWillBeClosed(isRestart: Boolean) = keepTyped()
    })
  }

  override fun dispose() {}

  /**
   * On the UI thread: the file or folder at [path] is renamed, moved or deleted. Notes at or under it whose strip
   * waits are no notes any more ([j3.threads.notesNoLonger]): the platform's own question is held back for them no
   * longer, their strip goes, and nothing is asked about them: notes that come to that path later are other notes.
   */
  internal fun noLonger(path: String) {
    for (notes in j3.threads.notesNoLonger(asked + held.keys, path)) {
      held.remove(notes)?.let { com.intellij.openapi.util.Disposer.dispose(it) }
      asked.remove(notes)
      bases.remove(notes)
      yours.remove(notes)
      if (project.isDisposed) continue
      val file = com.intellij.openapi.vfs.LocalFileSystem.getInstance().findFileByPath(notes) ?: continue
      val manager = FileEditorManager.getInstance(project)
      for (editor in manager.getAllEditors(file)) strips.remove(editor)?.let { manager.removeTopComponent(editor, it) }
    }
  }

  /** Whether the platform's own question is held back for the notes at [path]: for a dev command. On the UI thread. */
  internal fun holdsBack(path: String): Boolean = path in held

  /** What was last written beside notes as the user's text ([keepTyped]), by the notes. */
  private val yours = java.util.concurrent.ConcurrentHashMap<String, j3.threads.NotesSeen>()

  /**
   * The window or the app closes. For each notes whose strip still waits, what the user typed is written into a
   * file of its own beside them ([j3.threads.saveYours]: `notes (yours).md`, never over a file), once for a text
   * ([j3.threads.writesYours]): the platform saves nothing of such notes, and the words would be gone with the
   * tab. The notes stay the agent's. Written where it is called, which is the thread that closes: a text of notes
   * is small, and nothing runs after a close.
   */
  internal fun keepTyped() {
    val documents = FileDocumentManager.getInstance()
    for (path in asked.toList()) {
      val file = com.intellij.openapi.vfs.LocalFileSystem.getInstance().findFileByPath(path)?.takeIf { it.isValid && isNotes(it) } ?: continue
      val document = documents.getCachedDocument(file) ?: continue
      val bytes = j3.threads.notesBytes(document.text, documents.getLineSeparator(file, null), file.charset, file.bom)
      val seen = bytes?.let { j3.threads.notesSeenOf(it) }
      if (!j3.threads.writesYours(waiting = true, unsaved = documents.isDocumentUnsaved(document), text = seen, written = yours[path]) || bytes == null || seen == null) continue
      val folder = j3.checkpoints.jdkFileSystem().getPath(path).parent ?: continue
      if (j3.threads.saveYours(folder, bytes) == null) {
        // Nothing of the notes, their place or their text is said.
        com.intellij.openapi.diagnostic.Logger.getInstance(NotesTabs::class.java).warn("j3 notes: what was typed could not be written beside the notes at the close")
        continue
      }
      yours[path] = seen
    }
  }

  private fun isNotes(file: VirtualFile): Boolean = file.isInLocalFileSystem && file.name == NOTES_FILE && notesThread(file.path, threadsFolder() ?: return false) != null

  /** What the text of [document] is as the notes [file]; null for a text the file's encoding cannot say. Reads nothing. */
  private fun seenOf(document: com.intellij.openapi.editor.Document, file: VirtualFile): j3.threads.NotesSeen? =
    j3.threads.notesBytes(document.text, FileDocumentManager.getInstance().getLineSeparator(file, null), file.charset, file.bom)?.let { j3.threads.notesSeenOf(it) }

  /** The platform says [document] holds what [file] holds: remembered, and a strip about these notes is over. */
  private fun asFile(file: VirtualFile, document: com.intellij.openapi.editor.Document) {
    if (!isNotes(file)) return
    bases[file.path] = Base(seenOf(document, file) ?: return)
    val application = com.intellij.openapi.application.ApplicationManager.getApplication()
    if (application.isDispatchThread) settled(file) else application.invokeLater({ settled(file) }, com.intellij.openapi.application.ModalityState.any())
  }

  /** On the UI thread: notes whose document nothing was typed into are known as their editor took them, when nothing is known of them yet. */
  internal fun took(file: VirtualFile) {
    if (!isNotes(file) || bases.containsKey(file.path)) return
    val documents = FileDocumentManager.getInstance()
    val document = documents.getCachedDocument(file)?.takeIf { !documents.isDocumentUnsaved(it) } ?: return
    seenOf(document, file)?.let { bases.putIfAbsent(file.path, Base(it)) }
  }

  /** Whether the user has not answered yet what is to become of the notes at [path]: the platform does not save them meanwhile. */
  internal fun waits(path: String): Boolean = path in asked

  /** Whether the platform may save the notes at [path] itself now ([j3.threads.platformMaySaveNotes]). */
  internal fun platformMaySave(path: String): Boolean = j3.threads.platformMaySaveNotes(saving.containsKey(path), path in asked)

  /** For a dev command: how many strips are shown for [file]. On the UI thread. */
  internal fun stripsOf(file: VirtualFile): Int = FileEditorManager.getInstance(project).getAllEditors(file).count { strips[it]?.isShowing == true }

  /** On the UI thread: the strip in every tab of [file], with its two answers. */
  private fun strip(file: VirtualFile) {
    val manager = FileEditorManager.getInstance(project)
    for (editor in manager.getAllEditors(file)) {
      if (strips.containsKey(editor)) continue
      val panel = com.intellij.ui.EditorNotificationPanel(com.intellij.ui.EditorNotificationPanel.Status.Warning).text(j3.threads.NOTES_CHANGED)
      panel.createActionLabel(j3.threads.NOTES_KEEP_MINE) { save(file, keepMine = true) }
      panel.createActionLabel(j3.threads.NOTES_TAKE_AGENTS) { takeFromDisk(file) }
      strips[editor] = panel
      manager.addTopComponent(editor, panel)
    }
  }

  /** On the UI thread: nothing is asked about [file] any more. */
  private fun settled(file: VirtualFile) {
    asked.remove(file.path)
    yours.remove(file.path)
    held.remove(file.path)?.let { com.intellij.openapi.util.Disposer.dispose(it) }
    if (project.isDisposed) return
    val manager = FileEditorManager.getInstance(project)
    for (editor in manager.getAllEditors(file)) strips.remove(editor)?.let { manager.removeTopComponent(editor, it) }
  }

  /** On the UI thread: the user is asked about [file], once, and while a tab of it is open the platform asks nothing of its own. */
  private fun ask(file: VirtualFile) {
    // A save or a reading that was under way when the notes were renamed or moved ends here: the file it holds is no notes any more, and nothing is asked about it.
    if (!file.isValid || !isNotes(file)) return
    asked += file.path
    if (project.isDisposed || !FileEditorManager.getInstance(project).isFileOpen(file)) return
    held.computeIfAbsent(file.path) {
      com.intellij.openapi.util.Disposer.newDisposable(this, "j3 notes changed on the disk").also {
        FileDocumentManager.getInstance().overrideConflictResolution(FileDocumentManager.ConflictResolution.KEEP_MEMORY_CHANGES, it)
      }
    }
    strip(file)
  }

  private fun began(path: String) { saving.merge(path, 1, Int::plus) }
  private fun ended(path: String) { saving.computeIfPresent(path) { _, count -> if (count <= 1) null else count - 1 } }

  /**
   * On the UI thread: the tab of [file] shows the notes of the disk, read off it; what was typed is given up, by
   * the user's `Take the agent's` or because nothing was typed. Words typed while the disk is read are not given
   * up: the strip asks then. The job.
   */
  internal fun takeFromDisk(file: VirtualFile): kotlinx.coroutines.Job? {
    if (!isNotes(file)) return null
    val documents = FileDocumentManager.getInstance()
    val document = documents.getCachedDocument(file) ?: return null
    val folder = j3.checkpoints.jdkFileSystem().getPath(file.path).parent ?: return null
    val stamp = document.modificationStamp
    val keep = com.intellij.openapi.util.Disposer.newDisposable(this, "j3 notes taken from the disk")
    documents.overrideConflictResolution(FileDocumentManager.ConflictResolution.KEEP_MEMORY_CHANGES, keep)
    began(file.path)
    return scope.launch(writes) {
      turn.lock()
      try {
        val bytes = try { java.nio.file.Files.newInputStream(folder.resolve(NOTES_FILE), java.nio.file.LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(j3.threads.NOTES_MAX_BYTES + 1) } } catch (_: java.io.IOException) { null }
        // Notes that are gone, or are no notes any more, are not taken: the strip stays or comes.
        if (bytes == null || bytes.size > j3.threads.NOTES_MAX_BYTES || java.nio.file.Files.isSymbolicLink(folder)) {
          kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.EDT) { if (file.isValid && !project.isDisposed) ask(file) }
          return@launch
        }
        if (file.isValid) com.intellij.openapi.vfs.VfsUtil.markDirtyAndRefresh(false, false, false, file)
        val read = j3.threads.notesSeenOf(bytes)
        // Asked after the platform has looked: the stamp the document is given below is the stamp of these bytes.
        val still = j3.threads.notesSeen(folder) == read
        // The encoding and the mark are the file's as the platform knows it, asked off the UI thread.
        val charset = file.charset
        val bom = file.bom?.takeIf { mark -> bytes.size >= mark.size && bytes.copyOf(mark.size).contentEquals(mark) }
        val text = com.intellij.openapi.util.text.StringUtil.convertLineSeparators(String(bytes, bom?.size ?: 0, bytes.size - (bom?.size ?: 0), charset))
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.EDT) {
          if (!file.isValid || project.isDisposed) return@withContext
          when (j3.threads.notesAfterRead(typedSince = document.modificationStamp != stamp, diskStill = still)) {
            j3.threads.NotesStep.RELOAD -> {
              com.intellij.openapi.command.WriteCommandAction.runWriteCommandAction(project) { document.setText(text) }
              bases[file.path] = Base(read)
              // As new as its file: the platform lets it go with nothing written.
              (document as? com.intellij.openapi.editor.ex.DocumentEx)?.setModificationStamp(file.modificationStamp)
              documents.saveDocument(document)
              settled(file)
            }
            else -> ask(file)
          }
        }
      }
      finally {
        turn.unlock()
      }
    }.also { job -> job.invokeOnCompletion { ended(file.path); com.intellij.openapi.util.Disposer.dispose(keep) } }
  }

  /**
   * On the UI thread: takes the text, and has it written off it, over the notes its editor took it from and no
   * others; with [keepMine], the user's answer to the strip, over the notes as they are at that moment. What is
   * known of the notes is asked when the save's turn has come, after every save before it. The job, or null when
   * there is nothing to save.
   */
  internal fun save(file: VirtualFile, keepMine: Boolean = false): kotlinx.coroutines.Job? {
    if (!isNotes(file)) return null
    val documents = FileDocumentManager.getInstance()
    val document = documents.getCachedDocument(file)?.takeIf { documents.isDocumentUnsaved(it) } ?: return null
    // The user has not answered the strip: leaving the tab once more writes nothing and asks nothing new.
    if (!keepMine && file.path in asked) return null
    // Through the file system of the JDK itself: a folder opened through the app's own cannot be held open, and nothing would be saved.
    val folder = j3.checkpoints.jdkFileSystem().getPath(file.path).parent ?: return null
    // A text the file's encoding cannot say is left to the platform, which asks the user about it.
    val bytes = j3.threads.notesBytes(document.text, documents.getLineSeparator(file, null), file.charset, file.bom) ?: return null
    val stamp = document.modificationStamp
    // Held from here until the platform has looked at the file, and let go whatever happens in between, at the latest with the window.
    val keep = com.intellij.openapi.util.Disposer.newDisposable(this, "j3 notes being saved")
    documents.overrideConflictResolution(FileDocumentManager.ConflictResolution.KEEP_MEMORY_CHANGES, keep)
    // From here the platform saves nothing of these notes: its save does not compare.
    began(file.path)
    return scope.launch(writes) {
      turn.lock()
      try {
        // Saved by the platform since the text was taken: what is on the disk is newer than this text.
        if (!kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.EDT) { documents.isDocumentUnsaved(document) }) return@launch
        val onUi = com.intellij.openapi.application.ApplicationManager.getApplication().isDispatchThread
        // What the editor took its text from, as it is known now that every save before this one has ended.
        val known = bases[file.path]
        // `Keep mine`: over the notes as they are now, which the user was told of. Nothing known of what the editor took: other notes, as far as j3 can tell.
        val base = if (keepMine) Base(j3.threads.notesSeen(folder)) else known
        val result = if (base == null) j3.threads.NotesSave.Changed else j3.threads.saveNotesIfSame(folder, bytes, base.seen)
        val saved = result is j3.threads.NotesSave.Saved
        // Said to be changed, and looked at now: the platform knows the file as it is before the document is touched.
        if (saved && file.isValid) com.intellij.openapi.vfs.VfsUtil.markDirtyAndRefresh(false, false, false, file)
        // Asked after the platform has looked: a document counts as saved only while the disk holds what was written.
        val after = if (saved) j3.threads.notesSeen(folder) else null
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.EDT) {
          if (result is j3.threads.NotesSave.Saved) {
            bases[file.path] = Base(result.now)
            settled(file)
          }
          if (file.isValid && !project.isDisposed) {
            val typed = document.modificationStamp != stamp
            when (j3.threads.notesAfterSave(result, after, typed, if (typed) null else j3.threads.notesSeenOf(bytes), known?.seen)) {
              j3.threads.NotesStep.MARK_SAVED -> if (documents.isDocumentUnsaved(document)) {
                // As new as its file: the platform lets it go with nothing written.
                (document as? com.intellij.openapi.editor.ex.DocumentEx)?.setModificationStamp(file.modificationStamp)
                documents.saveDocument(document)
              }
              // Nothing of the user's in the tab that the disk does not hold or held: it shows the disk again.
              j3.threads.NotesStep.RELOAD -> takeFromDisk(file)
              // Both texts are somebody's, and the user says which stands.
              j3.threads.NotesStep.ASK -> ask(file)
              j3.threads.NotesStep.LEAVE -> {}
            }
          }
          lastSave = NotesSaved(saved, onUi, documents.isDocumentUnsaved(document), result == j3.threads.NotesSave.Changed)
        }
      }
      finally {
        turn.unlock()
      }
    }.also { job ->
      // Let go when the save is over, however it ended, also when it never began.
      job.invokeOnCompletion { ended(file.path); com.intellij.openapi.util.Disposer.dispose(keep) }
    }
  }
}

/** While a save of j3's compares a thread's notes with the disk, and while the user has not said which text of them stands ([NotesTabs]), the platform does not write them either. */
internal class NotesSaveVetoer : com.intellij.openapi.fileEditor.FileDocumentSynchronizationVetoer() {
  override fun maySaveDocument(document: com.intellij.openapi.editor.Document, isSaveExplicit: Boolean): Boolean {
    val file = FileDocumentManager.getInstance().getFile(document)?.takeIf { it.isInLocalFileSystem && it.name == NOTES_FILE } ?: return true
    return com.intellij.openapi.project.ProjectManager.getInstance().openProjects.all { it.getServiceIfCreated(NotesTabs::class.java)?.platformMaySave(file.path) != false }
  }
}
