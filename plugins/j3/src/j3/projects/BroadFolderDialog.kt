package j3.projects

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.event.ActionEvent
import javax.swing.AbstractAction
import javax.swing.Action
import javax.swing.JComponent

/** What the user answered to the question about a [broadFolder]. */
enum class BroadAnswer { CHOOSE_INSIDE, ADD_ANYWAY, KEEP }

/**
 * The question about [path], a folder of the kind [broad] (board `HomeProject`): when it is added, or once for a
 * project that j3 has already ([existing]). Its title says why the folder is a poor project; the list says what j3
 * does with it. `Choose a Folder Inside…` is the default button. Reads nothing from the disk.
 */
internal class BroadFolderDialog(project: Project?, path: String, broad: Broad, private val existing: Boolean, home: String = System.getProperty("user.home")) :
  DialogWrapper(project, false) {
  private val question = broadQuestion(path, broad, home, existing)

  /** The answer, once the dialog is closed; [BroadAnswer.KEEP] for Cancel, Keep It and Esc. */
  var answer: BroadAnswer = BroadAnswer.KEEP
    private set

  private val addAnyway = object : AbstractAction(ADD_ANYWAY) {
    override fun actionPerformed(e: ActionEvent) {
      answer = BroadAnswer.ADD_ANYWAY
      close(NEXT_USER_EXIT_CODE)
    }
  }

  init {
    title = if (existing) "j3" else "Add Project"
    okAction.putValue(Action.NAME, CHOOSE_INSIDE)
    cancelAction.putValue(Action.NAME, if (existing) KEEP_IT else "Cancel")
    init()
  }

  override fun createCenterPanel(): JComponent = panel {
    row { label(question.title).applyToComponent { font = JBUI.Fonts.label().asBold() } }
    row { text(question.text, 70) }
    if (question.limitsHead.isNotEmpty()) row { label(question.limitsHead).applyToComponent { foreground = UIUtil.getContextHelpForeground() } }
    for (limit in question.limits) row { label("·  $limit") }
  }

  override fun createSouthAdditionalPanel(): javax.swing.JPanel = javax.swing.JPanel(java.awt.BorderLayout()).apply {
    add(com.intellij.ui.components.JBLabel(question.footer).apply { foreground = UIUtil.getContextHelpForeground() }, java.awt.BorderLayout.WEST)
  }

  override fun createActions(): Array<Action> = if (existing) arrayOf(cancelAction, okAction) else arrayOf(cancelAction, addAnyway, okAction)

  override fun doOKAction() {
    answer = BroadAnswer.CHOOSE_INSIDE
    super.doOKAction()
  }
}
