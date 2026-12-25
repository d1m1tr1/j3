package j3.ui

import com.intellij.ui.SimpleColoredComponent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.FlowLayout
import javax.swing.JLayeredPane
import javax.swing.JPanel
import javax.swing.SwingUtilities

/** The field for a name on its tab (board `ThreadName`, N3), over a label as the platform's tabs have it. */
class TabNameFieldTest {
  private val tab = SimpleColoredComponent().apply { ipad = java.awt.Insets(0, 0, 0, 0); icon = com.intellij.util.ui.EmptyIcon.create(16); append("Totals") }
  private val next = SimpleColoredComponent().apply { append("Plan the release") }
  private val row = JPanel(FlowLayout(FlowLayout.LEFT, 10, 5)).apply { add(tab); add(next) }
  private val over = JLayeredPane().apply { add(row); setSize(800, 100) }
  private val ends = ArrayList<String>()
  private var showing = true
  private fun field(text: String = "Totals", automatic: String = "Round the totals") =
    TabNameField(tab, over, Renaming("t", text, automatic, RenamePlace.TAB), { ends += "keep $it" }, { ends += "leave $it" }, { showing })

  private fun lay() {
    row.setBounds(0, 20, 800, 40)
    row.doLayout()
  }

  /** The label was laid out: its listeners hear it later in the app, and here now. */
  private fun told() = tab.componentListeners.forEach { it.componentResized(java.awt.event.ComponentEvent(tab, java.awt.event.ComponentEvent.COMPONENT_RESIZED)) }

  private fun onUi(test: () -> Unit) = SwingUtilities.invokeAndWait { lay(); test() }

  @Test
  fun `it stands over the name, 240 wide, with the words in their place, and the tab after it moves`() = onUi {
    val before = next.x
    val pads = tab.ipad
    val field = field()
    field.open()
    lay()
    told()
    assertEquals(240 to 20, field.field.width to field.field.height)
    // The words begin where they stood: behind the badge, one edge and one inset into the field.
    val words = SwingUtilities.convertPoint(tab, 16 + tab.iconTextGap, 0, over).x
    assertEquals(words, field.field.x + field.field.insets.left)
    val nextAt = SwingUtilities.convertPoint(next, 0, 0, over).x
    assertTrue(nextAt >= field.field.x + 240, "nothing of the next tab is covered")
    assertTrue(next.x > before)
    assertEquals("Totals", field.field.selectedText)
    assertEquals("Name of the thread" to "Round the totals", field.field.accessibleContext.accessibleName to field.field.emptyText.text)
    field.end()
    lay()
    assertEquals(before to pads, next.x to tab.ipad)
    assertEquals(listOf(row), over.components.toList())
    assertEquals(listOf("leave false"), ends)
  }

  @Test
  fun `Enter keeps once, Esc leaves once, and no more goes in than a name holds`() = onUi {
    fun press(field: TabNameField, key: Int) = field.field.getActionForKeyStroke(javax.swing.KeyStroke.getKeyStroke(key, 0)).actionPerformed(null)
    val one = field().also { it.open() }
    one.field.text = "Cart\ntotals"
    press(one, java.awt.event.KeyEvent.VK_ENTER)
    one.end()
    assertEquals(listOf("keep Cart totals"), ends)
    val two = field().also { it.open() }
    two.field.text = "x".repeat(119)
    two.field.document.insertString(0, "abc", null)
    assertEquals(120, two.field.text.length)
    press(two, java.awt.event.KeyEvent.VK_ESCAPE)
    press(two, java.awt.event.KeyEvent.VK_ENTER)
    assertEquals(listOf("keep Cart totals", "leave true"), ends)
  }

  @Test
  fun `over a longer name the field covers all of it, with room for its edge and the caret - no letter is cut`() = onUi {
    tab.clear()
    tab.append("Round the totals per order, not per line, and keep the exact line prices for the three tax rates")
    lay()
    val field = field(text = tab.getCharSequence(false).toString())
    field.open()
    lay()
    told()
    assertTrue(field.field.width >= field.field.preferredSize.width, "${field.field.width} of ${field.field.preferredSize.width}")
    assertEquals(SwingUtilities.convertPoint(tab, tab.width, 0, over).x, field.field.x + field.field.width)
    field.end()
  }

  /** Linux measures the same words narrower in the label than in the field. */
  @Test
  fun `a field whose words are wider than those of the label is as wide as its own`() = onUi {
    val narrow = object : SimpleColoredComponent() {
      override fun getPreferredSize() = super.getPreferredSize().also { it.width -= 40 }
    }.apply { ipad = java.awt.Insets(0, 0, 0, 0); append("Round the totals per order, not per line, and keep the exact line prices for the three tax rates") }
    row.removeAll()
    row.add(narrow)
    lay()
    val field = TabNameField(narrow, over, Renaming("t", narrow.getCharSequence(false).toString(), "Round", RenamePlace.TAB), {}, {}, { true })
    field.open()
    lay()
    narrow.componentListeners.forEach { it.componentResized(java.awt.event.ComponentEvent(narrow, java.awt.event.ComponentEvent.COMPONENT_RESIZED)) }
    assertTrue(field.field.width >= field.field.preferredSize.width, "${field.field.width} of ${field.field.preferredSize.width}")
    field.end()
  }

  @Test
  fun `an empty field shows the automatic name also while it has the focus`() = onUi {
    val field = field(text = "").field
    val shows = field.getClientProperty(com.intellij.ui.components.TextComponentEmptyText.STATUS_VISIBLE_FUNCTION) as? java.util.function.Predicate<Any>
    assertEquals(true, shows?.test(field))
    field.text = "x"
    assertEquals(false, shows?.test(field))
  }

  @Test
  fun `one that is over before it opened does not open`() = onUi {
    val field = field()
    field.end()
    field.open()
    assertEquals(listOf(row), over.components.toList())
    assertEquals(listOf("leave false"), ends)
  }

  @Test
  fun `a tab that was closed before the field opened gets none`() = onUi {
    val field = field()
    showing = false
    field.open()
    assertEquals(listOf(row), over.components.toList())
    assertEquals(listOf("leave false"), ends)
  }

  @Test
  fun `a name that gets shorter meanwhile leaves the field its room`() = onUi {
    tab.clear()
    tab.append("Round the totals per order, not per line, and keep the exact line prices for the three tax rates")
    lay()
    val field = field()
    field.open()
    lay()
    told()
    tab.clear()
    tab.append("Totals")
    lay()
    told()
    lay()
    told()
    assertEquals(240, field.field.width)
    assertTrue(SwingUtilities.convertPoint(next, 0, 0, over).x >= field.field.x + 240, "nothing of the next tab is covered")
    field.end()
  }

  @Test
  fun `where the row of tabs cuts the tab, the field is cut too, and a tab out of sight has none`() = onUi {
    val field = field()
    field.open()
    lay()
    row.setSize(100, 40)
    told()
    assertEquals(100, field.field.x + field.field.width)
    row.setSize(0, 40)
    told()
    assertEquals(listOf(row), over.components.toList())
    assertEquals(listOf("leave false"), ends)
  }
}
