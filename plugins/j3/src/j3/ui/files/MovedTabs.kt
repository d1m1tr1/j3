package j3.ui.files

import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.FileEditorOpenOptions
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile

/** [open] at its new place when [from] went to [to]: the file itself, or a file below the folder [from]; null for any other file. */
internal fun movedPath(open: String, from: String, to: String): String? = when {
  open == from -> to
  open.startsWith("$from/") -> to + open.substring(from.length)
  else -> null
}

/**
 * The tabs of the files at or below one path, as they were right before a rename, to be opened again at the new
 * path: the same window and place, pinned, the tab of a click, the line of the caret, unlocked for editing, and
 * whom the tab was opened for. The platform closes the old tabs when it sees that their files are gone. Made and
 * used on the UI thread.
 */
internal class MovedTabs private constructor(private val project: Project, private val tabs: List<Tab>, private val locked: List<VirtualFile>) {
  private class Tab(
    val window: EditorWindow, val index: Int, val file: VirtualFile, val pinned: Boolean, val preview: Boolean, val selected: Boolean, val line: Int?,
    val unlocked: Boolean, val owner: Owner?,
  )

  companion object {
    /**
     * Saves the text of each file at or below [path] that has changes not on the disk, and takes what is needed to
     * open its tabs again. Null when a text could not be saved: then nothing is renamed. On the UI thread.
     */
    fun take(project: Project, path: String): MovedTabs? {
      val documents = FileDocumentManager.getInstance()
      for (document in documents.unsavedDocuments) {
        val file = documents.getFile(document) ?: continue
        if (movedPath(file.path, path, path) == null) continue
        documents.saveDocument(document)
        if (documents.isDocumentUnsaved(document)) return null
      }
      val unlocked = UnlockedFiles.of(project).unlocked.files()
      // Until the files are at their new place they are only read: a word typed now would go with the old tab, unsaved.
      val locked = unlocked.filter { movedPath(it.path, path, path) != null }
      for (file in locked) UnlockedFiles.of(project).unlocked.closed(file)
      val tabs = ArrayList<Tab>()
      for (window in FileEditorManagerEx.getInstanceEx(project).windows) {
        for ((index, file) in window.fileList.withIndex()) {
          if (movedPath(file.path, path, path) == null) continue
          val composite = window.getComposite(file)
          val line = composite?.allEditors?.filterIsInstance<TextEditor>()?.firstOrNull()?.editor?.caretModel?.logicalPosition?.line
          tabs += Tab(window, index, file, window.isFilePinned(file), composite?.isPreview == true, window.selectedFile == file, line, file in unlocked, file.getUserData(OWNER))
        }
      }
      return MovedTabs(project, tabs, locked)
    }
  }

  /** The act did not happen: the files that were unlocked for editing are so again. On the UI thread. */
  fun putBack() {
    for (file in locked) if (file.isValid) UnlockedFiles.of(project).unlock(file)
  }

  /** The paths of the files of the tabs, to be found at their new place off the UI thread. */
  val paths: List<String> get() = tabs.map { it.file.path }.distinct()

  /** Opens each tab again at its new place. [found] gives the file at the new place by the old path. On the UI thread. */
  fun reopen(found: Map<String, VirtualFile>) {
    val manager = FileEditorManagerEx.getInstanceEx(project)
    for (tab in tabs.sortedBy { it.index }) {
      val moved = found[tab.file.path] ?: continue
      tab.owner?.let { moved.putUserData(OWNER, it) }
      if (tab.unlocked) UnlockedFiles.of(project).unlock(moved)
      // The window can be gone: its last tab closed when the platform saw that the old file was gone.
      val window = tab.window.takeUnless { it.isDisposed }
      val options = FileEditorOpenOptions(selectAsCurrent = tab.selected, usePreviewTab = tab.preview, pin = tab.pinned, index = if (window != null) tab.index else -1)
      val opened = manager.openFile(moved, window, options)
      tab.line?.let { line ->
        opened.allEditors.filterIsInstance<TextEditor>().firstOrNull()?.editor?.let { editor ->
          editor.caretModel.moveToLogicalPosition(LogicalPosition(line.coerceAtMost((editor.document.lineCount - 1).coerceAtLeast(0)), 0))
          if (tab.selected) editor.scrollingModel.scrollToCaret(ScrollType.CENTER)
        }
      }
      if (window != null && !window.isDisposed && window.isFileOpen(tab.file) && !tab.file.isValid) window.closeFile(tab.file)
    }
  }
}
