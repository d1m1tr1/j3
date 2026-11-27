package j3.ui.right

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import j3.ui.panel.ThreadPanelState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.FlowLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingConstants
import javax.swing.plaf.basic.BasicButtonUI

/** A button of a strip of choices: plain text, and an outline round the one that is shown. */
internal class StripButton(text: String) : JButton(text) {
  var shown: Boolean = false
    set(value) {
      field = value
      restyle()
    }

  init {
    isOpaque = false
    isContentAreaFilled = false
    isFocusPainted = false
    isRolloverEnabled = false
    restyle()
  }

  // The look and feel's own button is a filled one: this one stays plain when the theme changes.
  override fun updateUI() {
    setUI(BasicButtonUI())
    restyle()
  }

  private fun restyle() {
    val outline = if (shown) JBUI.Borders.customLine(JBColor.border(), 1, 1, 0, 1) else JBUI.Borders.empty(1, 1, 0, 1)
    border = JBUI.Borders.compound(outline, JBUI.Borders.empty(5, 11))
    foreground = if (shown) UIUtil.getLabelForeground() else UIUtil.getContextHelpForeground()
  }
}

/**
 * The panel at the right of the j3 window: a strip of tabs over one card per tab. It follows the thread in front
 * ([threadState]) and shows the tab [tabs] remembers for it. Made and used on the UI thread. What it starts ends
 * when it is disposed: whoever puts it into a tool window makes it the disposer of its content.
 */
internal class RightPanel(
  threadState: StateFlow<ThreadPanelState?>,
  private val tabs: RightPanelController,
  cards: Map<RightTab, JComponent>,
) : JPanel(BorderLayout()), Disposable {
  private val strip = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(2), 0)).apply {
    isOpaque = false
    border = JBUI.Borders.compound(JBUI.Borders.customLineBottom(JBColor.border()), JBUI.Borders.empty(6, 8, 0, 8))
  }
  private val layout = CardLayout()
  private val body = JPanel(layout)
  private var shown: RightPanelState? = null
  private val buttons = LinkedHashMap<RightTab, StripButton>()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT + ModalityState.any().asContextElement())

  init {
    for (tab in RightTab.entries) body.add(cards[tab] ?: placeholder(), tab.name)
    add(strip, BorderLayout.NORTH)
    add(body, BorderLayout.CENTER)
    scope.launch {
      combine(threadState, tabs.selection) { thread, _ ->
        rightPanelState(thread?.threadId, thread?.scratch == true, thread?.changes?.size ?: 0, tabs)
      }.distinctUntilChanged().collect { show(it) }
    }
  }

  override fun dispose() {
    scope.cancel()
    // Nothing of the panel is reachable from a listener or a card after this.
    strip.removeAll()
    buttons.clear()
    body.removeAll()
  }

  private fun placeholder(): JComponent = JBLabel("Coming in the next step", SwingConstants.CENTER).apply { foreground = UIUtil.getContextHelpForeground() }

  private fun show(state: RightPanelState) {
    val wanted = tabsFor(state)
    if (buttons.keys.toList() != wanted) {
      strip.removeAll()
      buttons.clear()
      for (tab in wanted) buttons[tab] = StripButton(tab.title).also { button ->
        button.addActionListener { pick(tab) }
        strip.add(button)
      }
    }
    for ((tab, button) in buttons) {
      button.text = tabTitle(tab, state)
      button.shown = tab == state.tab
    }
    if (shown?.tab != state.tab || shown == null) layout.show(body, state.tab.name)
    shown = state
    strip.revalidate()
    strip.repaint()
  }

  /** A click on a tab: remembered for the thread the panel shows now. */
  private fun pick(tab: RightTab) {
    shown?.threadId?.let { tabs.select(it, tab) }
  }
}
