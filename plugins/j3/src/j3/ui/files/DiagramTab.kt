package j3.ui.files

import com.intellij.icons.AllIcons
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.util.ui.UIUtil
import j3.diagram.BODY_SIZE
import j3.diagram.DiagramKind
import j3.diagram.Drawing
import j3.workspace.J3Workspace
import java.beans.PropertyChangeListener
import javax.swing.Icon
import javax.swing.JComponent

internal class DiagramFileType private constructor() : FileType {
  override fun getName(): String = "J3Diagram"
  override fun getDescription(): String = "j3 diagram"
  override fun getDefaultExtension(): String = ""
  override fun getIcon(): Icon = AllIcons.FileTypes.Diagram
  override fun isBinary(): Boolean = true
  override fun isReadOnly(): Boolean = true

  companion object {
    val INSTANCE = DiagramFileType()
  }
}

/** The drawing as it was when the user pressed Open. Later edits of the message or file do not replace it. */
internal class DiagramTabFile(
  val kind: DiagramKind,
  val code: String,
  val drawing: Drawing,
  val description: String,
  val family: String,
) : LightVirtualFile(kind.title, DiagramFileType.INSTANCE, "") {
  init {
    isWritable = false
  }
}

internal class DiagramFileEditor(private val file: DiagramTabFile) : UserDataHolderBase(), FileEditor {
  val picturePanel = PictureTabPanel(
    DiagramContent(file.drawing, file.family, UIUtil.getLabelFont().size2D.toDouble() / BODY_SIZE), "", file.description,
  ).apply {
    // Only as a tab of its own: as a preview beside the text it keeps its least size, which the divider stops at.
    // A tab that is not shown still counts toward the least width of its editor window: the bar and the line of
    // words of the picture would keep a split from giving this window less (#78).
    minimumSize = java.awt.Dimension(0, 0)
  }

  override fun getComponent(): JComponent = picturePanel
  override fun getPreferredFocusedComponent(): JComponent = picturePanel
  override fun getName(): String = "Diagram"
  override fun getFile(): VirtualFile = file
  override fun setState(state: FileEditorState) {}
  override fun isModified(): Boolean = false
  override fun isValid(): Boolean = file.isValid
  override fun addPropertyChangeListener(listener: PropertyChangeListener) {}
  override fun removePropertyChangeListener(listener: PropertyChangeListener) {}
  override fun dispose() {}
}

internal class DiagramFileEditorProvider : FileEditorProvider, DumbAware {
  override fun accept(project: Project, file: VirtualFile): Boolean = file is DiagramTabFile && J3Workspace.isWorkspace(project)
  override fun acceptRequiresReadAction(): Boolean = false
  override fun createEditor(project: Project, file: VirtualFile): FileEditor = DiagramFileEditor(file as DiagramTabFile)
  override fun getEditorTypeId(): String = "J3DiagramEditor"
  override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_OTHER_EDITORS
}

internal fun sameDiagram(open: List<VirtualFile>, kind: DiagramKind, code: String): DiagramTabFile? =
  open.firstNotNullOfOrNull { file ->
    (file as? DiagramTabFile)?.takeIf { it.isValid && it.kind == kind && it.code == code }
  }

/** Look up and open on the UI thread together so a second press focuses the tab that the first one opened. */
internal fun openDiagram(project: Project, kind: DiagramKind, code: String, drawing: Drawing, description: String, family: String) {
  if (project.isDisposed) return
  fun open() {
    if (project.isDisposed) return
    val manager = FileEditorManager.getInstance(project)
    val file = sameDiagram(manager.openFiles.toList(), kind, code) ?: DiagramTabFile(kind, code, drawing, description, family)
    manager.openFile(file, true)
  }
  val application = ApplicationManager.getApplication()
  if (application.isDispatchThread) open() else application.invokeLater { open() }
}
