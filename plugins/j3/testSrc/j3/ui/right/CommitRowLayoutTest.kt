package j3.ui.right

import j3.ui.diff.OutlineButton
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.FlowLayout
import javax.swing.JPanel

class CommitRowLayoutTest {
  @Test
  fun `the row wraps when Generate and the buttons do not fit side by side`() {
    assertFalse(commitRowWraps(60, 200, 8, 268))
    assertTrue(commitRowWraps(60, 200, 8, 267))
    assertFalse(commitRowWraps(60, 200, 8, 1000))
  }

  private fun row(): Triple<JPanel, OutlineButton, JPanel> {
    val generate = OutlineButton("Generate", small = true, bare = true)
    val buttons = JPanel(FlowLayout(FlowLayout.RIGHT, 0, 0)).apply {
      add(OutlineButton(commitLabel(false)))
      add(OutlineButton("Commit and Push…", inverse = true))
    }
    val panel = JPanel(CommitRowLayout(8, 4)).apply { add(generate); add(buttons) }
    return Triple(panel, generate, buttons)
  }

  @Test
  fun `at a narrow width the buttons take a row under Generate and nothing overlaps`() {
    val (panel, generate, buttons) = row()
    val need = generate.preferredSize.width + 8 + buttons.preferredSize.width
    panel.setSize(need - 20, 200)
    panel.doLayout()
    assertFalse(generate.bounds.intersects(buttons.bounds), "${generate.bounds} ${buttons.bounds}")
    assertTrue(buttons.y >= generate.y + generate.height, "the buttons are under Generate")
    assertEquals(panel.width, buttons.x + buttons.width, "right aligned")
    assertEquals(generate.preferredSize.height + 4 + buttons.preferredSize.height, panel.preferredSize.height)
    // The order of the children, and so of Tab, is Generate and then the buttons.
    assertEquals(listOf(generate, buttons), panel.components.toList())
  }

  @Test
  fun `at a wide width Generate is at the left and the buttons at the right on one row`() {
    val (panel, generate, buttons) = row()
    panel.setSize(generate.preferredSize.width + 8 + buttons.preferredSize.width + 50, 200)
    panel.doLayout()
    assertEquals(0, generate.x)
    assertEquals(panel.width, buttons.x + buttons.width)
    assertFalse(generate.bounds.intersects(buttons.bounds))
    assertEquals(maxOf(generate.preferredSize.height, buttons.preferredSize.height), panel.preferredSize.height)
  }
}
