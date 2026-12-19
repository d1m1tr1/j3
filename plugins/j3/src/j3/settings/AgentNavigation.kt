package j3.settings

import j3.ui.J3ComboBox
import j3.ui.J3Tabs
import j3.ui.TabWord
import java.awt.Dimension
import javax.swing.JPanel

/** The navigation stays above the page. A single selector replaces the tabs when their labels do not fit. */
internal class AgentNavigation(onPick: (AgentTab) -> Unit) : JPanel(null) {
  private val tabs = J3Tabs { onPick(AgentTab.entries[it]) }
  private val selector = J3ComboBox<String>()

  init {
    isOpaque = false
    tabs.show(AgentTab.entries.map { TabWord(it.title) }, AgentTab.SETUP.ordinal)
    selector.isVisible = false
    selector.accessibleContext.accessibleName = SettingsPage.AGENTS.title
    AgentTab.entries.forEach { selector.addItem(it.title) }
    selector.addActionListener {
      val index = selector.selectedIndex
      if (index != tabs.picked) AgentTab.entries.getOrNull(index)?.let(onPick)
    }
    add(tabs)
    add(selector)
  }

  fun select(tab: AgentTab) {
    tabs.picked = tab.ordinal
    selector.selectedIndex = tab.ordinal
  }

  override fun getPreferredSize(): Dimension {
    val size = tabs.preferredSize
    return Dimension(size.width, maxOf(size.height, selector.preferredSize.height))
  }

  override fun getMinimumSize(): Dimension = Dimension(0, preferredSize.height)

  override fun doLayout() {
    val wide = width >= tabs.preferredSize.width
    val shown = if (wide) tabs else selector
    val hidden = if (wide) selector else tabs
    val transfer = hidden.isFocusOwner
    if (wide && selector.isPopupVisible) selector.hidePopup()
    hidden.isVisible = false
    shown.isVisible = true
    shown.setBounds(0, 0, minOf(width, shown.preferredSize.width), height)
    if (transfer) shown.requestFocusInWindow()
  }
}
