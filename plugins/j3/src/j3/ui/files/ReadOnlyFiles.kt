package j3.ui.files

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.WritingAccessProvider
import j3.threads.J3Thread
import j3.ui.right.relativeInFolder
import j3.workspace.J3Workspace
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * Whether [file] is only read in the j3 window: every file on disk is, unless it is among [unlocked], the files
 * the user asked to edit. A file is whatever stands for it and stays the same when the file is renamed.
 */
fun <F> readOnlyHere(file: F, unlocked: Set<F>): Boolean = file !in unlocked

/** What the bottom bar says of the [file] in front: `read-only` for a file on disk that is not unlocked, else nothing. */
fun <F> readOnlyText(localFile: Boolean, file: F?, unlocked: Set<F>): String =
  if (localFile && file != null && readOnlyHere(file, unlocked)) "read-only" else ""

/**
 * The files that the user asked to edit. In memory only. Safe to use from several threads at once. A file is kept
 * as what stands for it, not as its name: a file that is renamed stays the one that was unlocked, and another file
 * that gets its old name is not.
 */
class Unlocked<F> {
  private val _files = MutableStateFlow<Set<F>>(emptySet())
  val flow: StateFlow<Set<F>> = _files

  fun files(): Set<F> = _files.value

  fun unlock(file: F) = _files.update { it + file }

  /** The last tab of [file] closed: the file is only read again when it is opened next. Says whether it had been unlocked. */
  fun closed(file: F): Boolean {
    var was = false
    _files.update { all ->
      was = file in all
      if (was) all - file else all
    }
    return was
  }
}

/**
 * Whom a file tab belongs to: the thread it was opened for ([threadId], null for a file opened for a project with
 * no thread in front), its [project] and the [folder] the file was opened in.
 */
data class Owner(val threadId: String?, val project: String, val folder: String)

/**
 * The owner of the file at [path]: the one it was [opened] for while its thread exists; else the one thread among
 * [threads] whose folder holds the file; else none. A file opened for a project with no thread stays the project's.
 */
fun ownerOf(path: String, opened: Owner?, threads: List<J3Thread>): Owner? {
  if (opened != null && (opened.threadId == null || threads.any { it.id == opened.threadId })) return opened
  val holding = threads.filter { relativeInFolder(path, it.workDir) != null }
  return holding.singleOrNull()?.let { Owner(it.id, it.projectPath, it.workDir) }
}

/** What "Add file to message" does for a file. */
sealed interface AddToMessage {
  /** The mention of [relative], from the top of the thread's folder, goes into the draft of [threadId]. */
  data class Ok(val threadId: String, val relative: String) : AddToMessage

  /** Nothing is added, and [reason] says why and what would change it. */
  data class No(val reason: String) : AddToMessage
}

const val NO_THREAD_FOR_FILE = "This file belongs to no thread: open it from the Files window of a thread."
const val NOT_IN_THREAD_FOLDER = "This file is not inside the thread's folder."

/** Whether the file at [path] can be added to the message of its [owner]'s thread, and as what. The disk is not read. */
fun addFileToMessage(path: String, owner: Owner?): AddToMessage {
  val threadId = owner?.threadId ?: return AddToMessage.No(NO_THREAD_FOR_FILE)
  val relative = relativeInFolder(path, owner.folder) ?: return AddToMessage.No(NOT_IN_THREAD_FOLDER)
  return AddToMessage.Ok(threadId, relative)
}

/** Whom the tab of this file was opened for. */
internal val OWNER: Key<Owner> = Key.create("j3.file.owner")

/** The files of the j3 window that the user asked to edit. A file leaves the set when its last tab closes. */
@Service(Service.Level.PROJECT)
internal class UnlockedFiles(private val project: Project) {
  val unlocked = Unlocked<VirtualFile>()

  init {
    project.messageBus.connect().subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun fileClosed(source: FileEditorManager, file: VirtualFile) {
        // The same file may still be open in another split of the window.
        if (file.isInLocalFileSystem && !source.isFileOpen(file) && unlocked.closed(file)) forgetUndo(file)
      }
    })
  }

  /** Lets [file] be changed, and has its editors and the bars look at it again. On the UI thread. */
  fun unlock(file: VirtualFile) {
    unlocked.unlock(file)
    com.intellij.openapi.fileEditor.FileDocumentManager.getInstance().getCachedDocument(file)?.let { document ->
      // An editor that was told once that it may not write asks again.
      com.intellij.openapi.editor.EditorFactory.getInstance().getEditors(document, project).forEach { (it as? com.intellij.openapi.editor.ex.EditorEx)?.isViewer = false }
    }
    com.intellij.ui.EditorNotifications.getInstance(project).updateNotifications(file)
  }

  /**
   * What was typed into [file] while it was unlocked cannot be undone or done again once it is only read: undo asks
   * the disk alone whether a file may change, and would change this one.
   */
  private fun forgetUndo(file: VirtualFile) {
    val undo = com.intellij.openapi.command.undo.UndoManager.getInstance(project) as? com.intellij.openapi.command.impl.UndoManagerImpl ?: return
    undo.invalidateActionsFor(com.intellij.openapi.command.undo.DocumentReferenceManager.getInstance().create(file))
  }

  /** Whether [file] is a file on disk that is only read here. */
  fun locked(file: VirtualFile): Boolean = file.isInLocalFileSystem && !file.isDirectory && readOnlyHere(file, unlocked.files())

  companion object {
    fun of(project: Project): UnlockedFiles = project.service()
  }
}

/**
 * In the j3 window a file on disk is read, not edited: its editor takes no typing, no paste, and nothing that
 * rewrites the file. "Edit File" unlocks one file ([UnlockedFiles]). Other projects are left alone.
 */
internal class J3WritingAccessProvider(private val project: Project) : WritingAccessProvider() {
  private fun locked(file: VirtualFile): Boolean = J3Workspace.isWorkspace(project) && UnlockedFiles.of(project).locked(file)

  override fun requestWriting(files: Collection<VirtualFile>): Collection<VirtualFile> = files.filter { locked(it) }

  override fun isPotentiallyWritable(file: VirtualFile): Boolean = !locked(file)

  override fun getReadOnlyMessage(): String = "This file is open to be read. Choose Edit File in the tab's options to change it."
}

/**
 * In the j3 window the one rule about writing is j3's. The platform's own rule for files outside a project asks its
 * question in a window of its own before j3's rule is heard, and again after Edit File: it is taken out of this
 * project. Other projects keep it.
 */
internal fun ownWriteRule(project: Project) {
  if (!J3Workspace.isWorkspace(project)) return
  WritingAccessProvider.EP.getPoint(project).unregisterExtension(com.intellij.openapi.fileEditor.impl.NonProjectFileWritingAccessProvider::class.java)
}
