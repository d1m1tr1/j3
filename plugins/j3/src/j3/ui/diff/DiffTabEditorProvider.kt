package j3.ui.diff

import com.intellij.diff.util.FileEditorBase
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import j3.sessions.ThreadSessions
import javax.swing.JComponent

/** Shows the diff of a thread in an editor tab. */
internal class DiffTabEditor(project: Project, private val diffFile: DiffTabFile) : FileEditorBase() {
  val tab = DiffTab(project, diffFile)

  init {
    Disposer.register(this, tab)
  }

  override fun getComponent(): JComponent = tab
  override fun getPreferredFocusedComponent(): JComponent? = tab.focusTarget()
  override fun getName(): String = "Diff"
  override fun getFile(): VirtualFile = diffFile
}

internal class DiffTabEditorProvider : FileEditorProvider, DumbAware {
  // Not for a thread that is being deleted: nothing of it is shown any more.
  override fun accept(project: Project, file: VirtualFile): Boolean = file is DiffTabFile && !ThreadSessions.getInstance().isDeleting(file.threadId)
  override fun acceptRequiresReadAction(): Boolean = false
  override fun createEditor(project: Project, file: VirtualFile): FileEditor = DiffTabEditor(project, file as DiffTabFile)
  override fun getEditorTypeId(): String = "J3DiffTabEditor"
  override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_DEFAULT_EDITOR
}
