package j3.settings

import j3.ui.J3ComboBox
import j3.ui.J3Tabs
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.event.ActionEvent
import java.awt.event.KeyEvent
import javax.swing.KeyStroke
import javax.swing.SwingUtilities

class AgentNavigationTest {
  @Test
  fun `a resize keeps the selection and keyboard navigation starts at the current tab`() {
    val picks = mutableListOf<AgentTab>()
    SwingUtilities.invokeAndWait {
      lateinit var nav: AgentNavigation
      nav = AgentNavigation { picks += it; nav.select(it) }
      val tabs = nav.components.filterIsInstance<J3Tabs>().single()
      val selector = nav.components.filterIsInstance<J3ComboBox<*>>().single()
      val width = tabs.preferredSize.width
      val height = nav.preferredSize.height
      fun resize(to: Int) {
        nav.setSize(to, height)
        nav.doLayout()
        assertEquals(1, nav.components.count { it.isVisible })
        assertTrue(nav.components.single { it.isVisible }.width <= to)
      }
      resize(width)
      assertTrue(tabs.isVisible)
      assertEquals(AgentTab.SETUP.ordinal, tabs.picked)
      nav.select(AgentTab.ACCESS)
      resize(width - 1)
      assertTrue(selector.isVisible)
      assertEquals(AgentTab.ACCESS.title, selector.selectedItem)
      assertTrue(picks.isEmpty())
      selector.selectedIndex = AgentTab.DEFAULTS.ordinal
      resize(width)
      assertEquals(AgentTab.DEFAULTS.ordinal, tabs.picked)
      val right = tabs.getActionForKeyStroke(KeyStroke.getKeyStroke(KeyEvent.VK_RIGHT, 0))
      right.actionPerformed(ActionEvent(tabs, ActionEvent.ACTION_PERFORMED, ""))
      resize(width / 3)
      assertEquals(AgentTab.ACCESS.title, selector.selectedItem)
    }
    assertEquals(listOf(AgentTab.DEFAULTS, AgentTab.ACCESS), picks)
  }
}
