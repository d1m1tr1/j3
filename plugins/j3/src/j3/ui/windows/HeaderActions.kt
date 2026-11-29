package j3.ui.windows

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.ex.CustomComponentAction
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.impl.content.ToolWindowContentUi
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import j3.ui.J3Colors
import j3.ui.right.ChangeScope
import j3.ui.right.ScopeMenu
import j3.ui.right.scopeLabel
import java.awt.Cursor
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.SwingConstants

/** The boards draw the icons of a header always, not only under the pointer. */
internal fun keepHeaderIcons(toolWindow: ToolWindow) {
  toolWindow.component.putClientProperty(ToolWindowContentUi.DONT_HIDE_TOOLBAR_IN_HEADER, true)
}

/** A choice in a header as the boards draw it: small text and a chevron in a thin rounded outline. A click runs [onClick]. */
internal class HeaderChoice(private val onClick: (JComponent) -> Unit) : JBLabel() {
  init {
    icon = AllIcons.General.ChevronDown
    horizontalTextPosition = SwingConstants.LEFT
    iconTextGap = JBUI.scale(4)
    font = JBUI.Fonts.smallFont()
    border = JBUI.Borders.empty(1, 8)
    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    // As a button is: reached with Tab, opened with Space, Enter or the down arrow.
    isFocusable = true
    for (key in listOf(java.awt.event.KeyEvent.VK_SPACE, java.awt.event.KeyEvent.VK_ENTER, java.awt.event.KeyEvent.VK_DOWN)) {
      registerKeyboardAction({ if (isEnabled) onClick(this) }, javax.swing.KeyStroke.getKeyStroke(key, 0), WHEN_FOCUSED)
    }
    addFocusListener(object : java.awt.event.FocusAdapter() {
      override fun focusGained(e: java.awt.event.FocusEvent) = repaint()
      override fun focusLost(e: java.awt.event.FocusEvent) = repaint()
    })
    addMouseListener(object : MouseAdapter() {
      override fun mousePressed(e: MouseEvent) {
        if (isEnabled) onClick(this@HeaderChoice)
      }
    })
  }

  override fun paintComponent(g: Graphics) {
    val g2 = g.create() as Graphics2D
    try {
      g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      g2.color = if (isFocusOwner) JBUI.CurrentTheme.Focus.focusColor() else J3Colors.line
      val arc = JBUI.scale(6) * 2
      g2.drawRoundRect(0, 0, width - 1, height - 1, arc, arc)
    }
    finally {
      g2.dispose()
    }
    super.paintComponent(g)
  }
}

/** The scope of Changes as a drop-down beside the window's title: `This turn ▾`. */
internal class ScopeAction(
  private val menu: () -> ScopeMenu?, private val shown: () -> ChangeScope?, private val pick: (ChangeScope) -> Unit,
  /** What the chip says under the pointer. */
  private val tip: () -> String = { "Which changes are listed" },
) : DumbAwareAction(), CustomComponentAction {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {
    val now = menu()
    // A thread with no repository has no scopes, and neither has no thread.
    e.presentation.isEnabledAndVisible = now != null
    e.presentation.text = now?.label.orEmpty()
    e.presentation.description = tip()
  }

  override fun actionPerformed(e: AnActionEvent) {}

  /** The chips that were made for this action. A chip that is gone is forgotten. */
  private val chips = java.util.Collections.newSetFromMap(java.util.WeakHashMap<HeaderChoice, Boolean>())

  /**
   * Says the scope of the list in every chip now. The toolbar asks [update] only now and then: a chip that waited
   * for it said the scope of the list before.
   */
  fun refresh() {
    val now = menu()
    for (chip in chips) {
      if (now != null && chip.text != now.label) {
        chip.text = now.label
        chip.revalidate()
        chip.repaint()
      }
      chip.isVisible = now != null
      chip.toolTipText = tip()
    }
  }

  override fun createCustomComponent(presentation: Presentation, place: String): JComponent = HeaderChoice { component ->
    val now = menu() ?: return@HeaderChoice
    val group = DefaultActionGroup()
    for (scope in now.entries) group.add(object : DumbAwareToggleAction(scopeLabel(scope, now.base)) {
      override fun getActionUpdateThread() = ActionUpdateThread.EDT
      override fun isSelected(e: AnActionEvent) = shown() == scope
      override fun setSelected(e: AnActionEvent, state: Boolean) {
        // Every press asks for its scope, also a press on the entry that is ticked: the tick is of the list as it
        // is drawn, and a pick that is on its way may be another.
        pick(scope)
      }
    })
    val context = com.intellij.ide.DataManager.getInstance().getDataContext(component)
    JBPopupFactory.getInstance().createActionGroupPopup(null, group, context, JBPopupFactory.ActionSelectionAid.SPEEDSEARCH, false).showUnderneathOf(component)
  }.apply { text = presentation.text }.also { chips += it }

  override fun updateCustomComponent(component: JComponent, presentation: Presentation) {
    (component as? HeaderChoice)?.let {
      it.text = presentation.text
      it.isVisible = presentation.isVisible
    }
  }
}

/** Words beside a window's title, dim: the thread the window is about. */
internal class DimTitleAction(private val words: () -> String?) : DumbAwareAction(), CustomComponentAction {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {
    val now = words()
    e.presentation.isVisible = !now.isNullOrBlank()
    e.presentation.isEnabled = false
    e.presentation.text = now.orEmpty()
  }

  override fun actionPerformed(e: AnActionEvent) {}

  override fun createCustomComponent(presentation: Presentation, place: String): JComponent =
    JBLabel(headerWords(presentation.text.orEmpty())).apply {
      foreground = J3Colors.dim
      border = JBUI.Borders.emptyLeft(4)
    }

  override fun updateCustomComponent(component: JComponent, presentation: Presentation) {
    (component as? JBLabel)?.let {
      it.text = headerWords(presentation.text.orEmpty())
      it.toolTipText = presentation.text
      it.isVisible = presentation.isVisible
    }
  }
}
