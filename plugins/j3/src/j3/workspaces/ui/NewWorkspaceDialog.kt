package j3.workspaces.ui

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import j3.ui.kit.KitColor
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing
import j3.ui.kit.KitSwingType
import j3.workspaces.Workspace
import j3.workspaces.WorkspacesService
import j3.workspaces.nameProblem
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel

/**
 * `New Workspace…` (board `WorkspaceNew`, 1): a name only. `Create` makes the workspace with no project; [made] is
 * it then. The caller opens it.
 */
internal class NewWorkspaceDialog(project: Project?) : DialogWrapper(project, true) {
  private val nameField = JBTextField(24)

  /** The workspace made by `Create`; null before. */
  var made: Workspace? = null
    private set

  init {
    title = "New Workspace"
    setOKButtonText("Create")
    init()
  }

  override fun createCenterPanel(): JComponent = JPanel().apply {
    layout = BoxLayout(this, BoxLayout.Y_AXIS)
    border = JBUI.Borders.empty(KitSpace.s1, 0)
    add(JLabel("Name").apply {
      font = KitSwingType().secondary
      foreground = KitSwing.color(KitColor.InkMuted)
      alignmentX = java.awt.Component.LEFT_ALIGNMENT
      border = JBUI.Borders.emptyBottom(KitSpace.s1)
    })
    add(nameField.apply { alignmentX = java.awt.Component.LEFT_ALIGNMENT })
  }

  override fun getPreferredFocusedComponent(): JComponent = nameField

  override fun doValidate(): ValidationInfo? =
    nameProblem(nameField.text, WorkspacesService.getInstance().all().map { it.name })?.let { ValidationInfo(it, nameField) }

  override fun doOKAction() {
    val wanted = nameField.text
    // The store writes files: off the UI thread, with the dialog's own wait.
    made = try {
      com.intellij.openapi.progress.ProgressManager.getInstance().runProcessWithProgressSynchronously<Workspace, IllegalArgumentException>(
        { WorkspacesService.getInstance().let { service -> service.store.create(wanted).also { service.reload() } } }, "Creating the workspace", false, null,
      )
    }
    catch (e: IllegalArgumentException) {
      setErrorText(e.message, nameField)
      return
    }
    super.doOKAction()
  }
}
