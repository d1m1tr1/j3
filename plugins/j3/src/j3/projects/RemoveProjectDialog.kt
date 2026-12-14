package j3.projects

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.util.ui.JBUI
import j3.ui.J3Colors
import java.awt.Component
import java.awt.Font
import javax.swing.Action
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel

/**
 * The question before a project is taken out of j3 (issue #10, drawing frame 2): the folder, then what goes and what
 * stays, each line marked `Goes` in amber or `Stays` in green and read by a screen reader as `Goes: …`. `Cancel` has
 * the focus and is what Enter does; `Remove` is drawn blue. [modal] false is for a dev run that draws it.
 */
internal class RemoveProjectDialog(project: Project?, private val question: RemovalQuestion, modal: Boolean = true) :
  DialogWrapper(project, true, if (modal) IdeModalityType.IDE else IdeModalityType.MODELESS) {
  init {
    title = "Remove from j3"
    setOKButtonText("Remove")
    init()
  }

  override fun createActions(): Array<Action> {
    // No default button: Cancel is not drawn blue. Enter presses the button with the focus, Cancel unless the user moved it.
    okAction.putValue(DEFAULT_ACTION, null)
    cancelAction.putValue(DEFAULT_ACTION, null)
    return arrayOf(cancelAction, okAction)
  }

  override fun createSouthPanel(): JComponent = super.createSouthPanel().also {
    blueButton(getButton(okAction))
    rootPane?.defaultButton = null
    rootPane?.registerKeyboardAction(
      { if (getButton(okAction)?.isFocusOwner == true) doOKAction() else doCancelAction() },
      javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ENTER, 0), JComponent.WHEN_IN_FOCUSED_WINDOW,
    )
  }

  override fun getPreferredFocusedComponent(): JComponent? = getButton(cancelAction)

  override fun createCenterPanel(): JComponent = column().apply {
    add(titleLabel(question.title))
    add(row(JBUI.Borders.empty(10, 0, 8, 0)).apply {
      add(JLabel("Folder").apply { foreground = J3Colors.dim; border = JBUI.Borders.emptyRight(28) })
      add(JLabel(question.folder).apply { font = Font(Font.MONOSPACED, Font.PLAIN, JBUI.scaleFontSize(12f)) })
      accessibleContext.accessibleName = "Folder: ${question.folder}"
    })
    for (line in question.lines) add(questionLine(line))
  }
}

/**
 * The refusal while something works in the project (issue #10, drawing frame 3): `Close`, and [button] (`Show Thread`
 * or `Show Terminal`) in blue. `showAndGet` is true for the button.
 */
internal class ProjectBusyDialog(project: Project?, private val words: Triple<String, String, String>, private val thread: String?, modal: Boolean = true) :
  DialogWrapper(project, true, if (modal) IdeModalityType.IDE else IdeModalityType.MODELESS) {
  init {
    title = "Remove from j3"
    setOKButtonText(words.third)
    setCancelButtonText("Close")
    init()
  }

  override fun createActions(): Array<Action> {
    okAction.putValue(DEFAULT_ACTION, true)
    return arrayOf(cancelAction, okAction)
  }

  override fun createCenterPanel(): JComponent = column().apply {
    add(titleLabel(words.first))
    // The first thread at work in bold, as the drawing has it.
    val line = escape(words.second).let { text -> thread?.let { escape(it) }?.takeIf { it.isNotEmpty() && it in text }?.let { text.replaceFirst(it, "<b>$it</b>") } ?: text }
    add(JLabel("<html><body style='width: 420px'>$line</body></html>").apply {
      border = JBUI.Borders.emptyTop(10)
      alignmentX = Component.LEFT_ALIGNMENT
      accessibleContext.accessibleName = words.second
    })
  }
}

private fun escape(text: String) = com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(text)

private fun column() = JPanel().apply {
  layout = BoxLayout(this, BoxLayout.Y_AXIS)
  border = JBUI.Borders.empty(4, 0)
}

private fun row(border: javax.swing.border.Border) = JPanel().apply {
  layout = BoxLayout(this, BoxLayout.X_AXIS)
  this.border = border
  alignmentX = Component.LEFT_ALIGNMENT
  isOpaque = false
}

private fun titleLabel(text: String) = JLabel(text).apply {
  font = JBUI.Fonts.label(13f).asBold()
  alignmentX = Component.LEFT_ALIGNMENT
}

/** A line of the question: the tone's word in its colour, then the words; one name for a screen reader. */
private fun questionLine(line: QuestionLine): JComponent = row(JBUI.Borders.empty(2, 0, 3, 0)).apply {
  val tone = if (line.tone == Tone.GOES) "Goes" else "Stays"
  add(JLabel(tone).apply {
    foreground = if (line.tone == Tone.GOES) J3Colors.amber else J3Colors.green
    border = JBUI.Borders.emptyRight(6)
    alignmentY = Component.TOP_ALIGNMENT
  })
  add(JLabel("<html><body style='width: 400px'>${escape(line.words)}</body></html>").apply { alignmentY = Component.TOP_ALIGNMENT })
  isFocusable = false
  accessibleContext.accessibleName = "$tone: ${line.words}"
}

/** [button] drawn as the blue one, while Enter stays with the default action. */
private fun blueButton(button: javax.swing.JButton?) {
  button?.putClientProperty(com.intellij.ide.ui.laf.darcula.ui.DarculaButtonUI.DEFAULT_STYLE_KEY, true)
}
