package j3.ui.windows

import com.intellij.openapi.actionSystem.Presentation
import j3.ui.right.HeaderTotals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.event.ComponentEvent
import javax.swing.GroupLayout
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * The header of a tool window as the platform builds it: a row with the title and the tab toolbar in its middle,
 * which a layout keeps at its preferred width at most, and the totals and the buttons at its east. A toolbar gives the
 * select the width it asks for; the row cuts the middle when it is too narrow.
 */
class HeaderRowTest {
  /** Lays out every container under [c], parents first: what the window does after a revalidate. */
  private fun layoutAll(c: java.awt.Container) {
    c.doLayout()
    for (child in c.components) if (child is java.awt.Container) layoutAll(child)
  }

  private inner class Row(label: String) {
    val totals = TotalsAction({ HeaderTotals("+12", "−2", "3 files") })
    val scopes = HeaderScopes({ }, { })
    val totalsLabel: JComponent = totals.createCustomComponent(Presentation(), "test")
    val toolbar = object : JPanel(null) {
      override fun getPreferredSize() = Dimension(scopes.preferredSize.width, 24)
      override fun doLayout() = scopes.setBounds(0, 0, scopes.preferredSize.width, 24)
    }.apply { add(scopes) }
    val title = JPanel().apply { preferredSize = Dimension(60, 24) }
    val tabs = object : JPanel(null) {
      override fun getPreferredSize() = Dimension(title.preferredSize.width + toolbar.preferredSize.width, 24)
      override fun doLayout() {
        title.setBounds(0, 0, title.preferredSize.width, 24)
        toolbar.setBounds(title.preferredSize.width, 0, toolbar.preferredSize.width, 24)
      }
    }.apply { add(title); add(toolbar) }
    val west = JPanel().apply {
      val layout = GroupLayout(this)
      layout.setHorizontalGroup(layout.createSequentialGroup().addComponent(tabs, GroupLayout.DEFAULT_SIZE, GroupLayout.DEFAULT_SIZE, GroupLayout.PREFERRED_SIZE))
      layout.setVerticalGroup(layout.createParallelGroup().addComponent(tabs, GroupLayout.DEFAULT_SIZE, GroupLayout.DEFAULT_SIZE, Short.MAX_VALUE.toInt()))
      this.layout = layout
    }
    val east = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
      add(totalsLabel)
      repeat(4) { add(JPanel().apply { preferredSize = Dimension(24, 24) }) }
    }
    val row = JPanel(BorderLayout()).apply { add(west, BorderLayout.CENTER); add(east, BorderLayout.EAST) }

    init {
      scopes.choice.text = label
      scopes.choice.onTight = totals::hide
      scopes.choice.givenBack = totals::givenBack
      totals.refresh()
      scopes.choice.addNotify()
      resize(row.preferredSize.width)
    }

    /** The header gets [width] pixels: it is laid out, and the select hears of the new width as it does in the window. */
    fun resize(width: Int) {
      row.setSize(width, 24)
      layoutAll(row)
      for (listener in row.componentListeners) listener.componentResized(ComponentEvent(row, ComponentEvent.COMPONENT_RESIZED))
      // What the select did to the totals is laid out, as the toolbar does it after a revalidate.
      layoutAll(row)
    }
  }

  @Test
  fun `with room in the row the select is whole and the totals show, at the width the window has`() {
    for (label in listOf("This turn", "Since start", "Uncommitted", "Now")) {
      val header = Row(label)
      val room = header.row.preferredSize.width + 14
      header.resize(room)
      assertFalse(header.totals.hidden, "$label: the totals show")
      assertFalse(header.scopes.choice.tight, label)
      assertEquals(label, header.scopes.choice.fitNow().text, "$label: the select is whole")
      assertTrue(header.totalsLabel.isVisible, label)
    }
  }

  @Test
  fun `a row that is too narrow for both hides the totals and keeps the select whole`() {
    for (label in listOf("This turn", "Since start", "Now")) {
      val header = Row(label)
      val full = header.row.preferredSize.width
      header.resize(full - 6)
      assertTrue(header.totals.hidden, "$label: the totals gave way")
      assertEquals(label, header.scopes.choice.fitNow().text, "$label: the select is whole")
    }
  }

  @Test
  fun `the same header made wider again shows the totals again, also with a short label`() {
    for (label in listOf("This turn", "Since start", "Now")) {
      val header = Row(label)
      val full = header.row.preferredSize.width
      header.resize(full - 6)
      assertTrue(header.totals.hidden, label)
      // Wider, but by less than the totals need: they stay away.
      header.resize(full - 1)
      assertTrue(header.totals.hidden, "$label: not yet room for both")
      header.resize(full + 20)
      assertFalse(header.totals.hidden, "$label: the totals are back")
      assertTrue(header.totalsLabel.isVisible, label)
      assertFalse(header.scopes.choice.tight, label)
      assertEquals(label, header.scopes.choice.fitNow().text, label)
    }
  }

  @Test
  fun `a row with no width yet decides nothing`() {
    val header = Row("Since start")
    header.row.setSize(0, 0)
    assertEquals(null, header.scopes.choice.spare())
  }

  @Test
  fun `hidden totals ask for no width, also when the toolbar makes the component visible again`() {
    val header = Row("This turn")
    val full = header.row.preferredSize.width
    header.resize(full - 6)
    assertTrue(header.totals.hidden)
    // The toolbar sets the visibility from the action's presentation, which says visible always.
    header.totalsLabel.isVisible = true
    assertEquals(0, header.totalsLabel.preferredSize.width)
    assertEquals(0, header.totalsLabel.minimumSize.width)
    header.resize(full - 6)
    assertEquals(full - header.totals.givenBack(), header.row.preferredSize.width, "the east lost the width of the totals")
    // Room for both: the totals are back with their own width, and the select is not tight.
    header.resize(full + 30)
    assertFalse(header.totals.hidden)
    assertTrue(header.totalsLabel.preferredSize.width > 0)
    assertFalse(header.scopes.choice.tight)
  }
}
