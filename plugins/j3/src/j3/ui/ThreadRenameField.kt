package j3.ui

import com.intellij.ui.RoundedLineBorder
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import j3.ui.kit.KitColor
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing
import j3.ui.kit.KitSwingType
import java.awt.Dimension
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyEvent
import java.text.MessageFormat
import java.util.ResourceBundle
import javax.swing.JComponent
import javax.swing.KeyStroke

private val renameWords by lazy { ResourceBundle.getBundle("messages.J3Rename") }

internal fun renameWord(key: String, vararg parts: Any): String =
  if (parts.isEmpty()) renameWords.getString(key) else MessageFormat.format(renameWords.getString(key), *parts)

/** Exact N5 footer message when renaming fails on disk. */
internal fun renameFailedText(keptTitle: String): String = renameWord("rename.failed", keptTitle)

/**
 * Shared inline rename field for thread rows and tabs (board `ThreadName`, frames N2–N4).
 * Height 20 px, dim placeholder showing the automatic name (or `"New thread"`), Enter saves, Esc or focus loss cancels.
 */
internal class ThreadRenameField(
  currentTitle: String,
  automaticName: String,
  private val keep: (String) -> Unit,
  private val leave: (byKey: Boolean) -> Unit,
) {
  private var ended = false

  val placeholder: String = automaticName.ifBlank { renameWord("rename.empty.default") }

  val field: JBTextField = JBTextField(currentTitle).apply {
    emptyText.text = placeholder
    font = KitSwingType().secondary
    preferredSize = Dimension(preferredSize.width, KitSwing.space(KitSpace.s4 + KitSpace.s1))
    minimumSize = Dimension(KitSwing.space(KitSpace.s6 * 2 + KitSpace.s3), KitSwing.space(KitSpace.s4 + KitSpace.s1))
    border = JBUI.Borders.compound(
      RoundedLineBorder(KitSwing.color(KitColor.FocusRing), JBUI.scale(KitRadius.control * 2), 1),
      KitSwing.horizontalInsets(KitSpace.s1_5),
    )
    background = KitSwing.color(KitColor.SurfaceIsland)
    foreground = KitSwing.color(KitColor.Ink)
    selectionColor = KitSwing.color(KitColor.Selection)
    selectedTextColor = KitSwing.color(KitColor.Ink)
    accessibleContext.accessibleName = renameWord("rename.field.a11y")
    putClientProperty("JTextField.variant", null)
    selectAll()
  }

  val component: javax.swing.JTextField get() = this.field

  init {
    field.registerKeyboardAction({ submit() }, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), JComponent.WHEN_FOCUSED)
    field.registerKeyboardAction({ cancel(byKey = true) }, KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_FOCUSED)
    field.addFocusListener(object : FocusAdapter() {
      override fun focusLost(e: FocusEvent) {
        if (!e.isTemporary) cancel(byKey = false)
      }
    })
  }

  fun submit() {
    if (ended) return
    ended = true
    keep(field.text)
  }

  fun cancel(byKey: Boolean) {
    if (ended) return
    ended = true
    leave(byKey)
  }
}
