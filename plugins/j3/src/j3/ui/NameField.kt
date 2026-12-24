package j3.ui

import com.intellij.ui.RoundedLineBorder
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import j3.ui.kit.KitColor
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSwing
import java.awt.Font
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyEvent
import javax.swing.JComponent
import javax.swing.KeyStroke

/**
 * The text field that stands in the place of a name while it is edited: over a row of Files, and over a tab. Enter is [onEnter]'s to decide;
 * Esc and a click elsewhere [leave], true for Esc. The end comes once. [padding] is the room at both sides of the words, in px at 100 %.
 * Made and used on the UI thread.
 */
internal class NameField(text: String, font: Font, padding: Int, private val onEnter: () -> Unit, private val leave: (byKey: Boolean) -> Unit) {
  var ended = false
    private set

  val field: JBTextField = JBTextField(text).apply {
    this.font = font
    border = JBUI.Borders.compound(RoundedLineBorder(KitSwing.color(KitColor.FocusRing), JBUI.scale(KitRadius.control * 2), 1), KitSwing.horizontalInsets(padding))
    background = KitSwing.color(KitColor.SurfaceIsland)
    foreground = KitSwing.color(KitColor.Ink)
    selectionColor = KitSwing.color(KitColor.Selection)
    selectedTextColor = KitSwing.color(KitColor.Ink)
    putClientProperty("JTextField.variant", null)
    registerKeyboardAction({ if (!ended) onEnter() }, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), JComponent.WHEN_FOCUSED)
    registerKeyboardAction({ end(byKey = true) }, KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_FOCUSED)
    addFocusListener(object : FocusAdapter() {
      override fun focusLost(e: FocusEvent) {
        // A click elsewhere leaves; a window of the system that takes the focus a moment does not.
        if (!e.isTemporary) end(byKey = false)
      }
    })
  }

  /** The field is over: its name is kept. No other end comes after it. False when it was over before. */
  fun close(): Boolean = !ended.also { ended = true }

  /** Leaves the field: nothing is renamed. */
  fun end(byKey: Boolean) {
    if (close()) leave(byKey)
  }
}
