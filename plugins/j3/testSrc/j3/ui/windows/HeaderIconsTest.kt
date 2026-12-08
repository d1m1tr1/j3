package j3.ui.windows

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import javax.accessibility.AccessibleRole

class HeaderIconsTest {
  private val ICON = javax.swing.ImageIcon()

  private fun button(presses: IntArray): HeaderIconButton = HeaderIconButton { presses[0]++ }.apply {
    show(HeaderIconLook(ICON, "More", "More tip", description = "More entries"))
    setSize(22, 22)
  }

  private fun mouse(button: HeaderIconButton, id: Int, which: Int, mask: Int) =
    button.dispatchEvent(MouseEvent(button, id, System.currentTimeMillis(), mask, 5, 5, 1, false, which))

  @Test
  fun `the icon button is an accessible push button with a name, a description and a click action`() {
    val presses = intArrayOf(0)
    val button = button(presses)
    val context = button.accessibleContext
    assertEquals(AccessibleRole.PUSH_BUTTON, context.accessibleRole)
    assertEquals("More", context.accessibleName)
    assertEquals("More entries", context.accessibleDescription)
    val action = context.accessibleAction ?: throw AssertionError("no accessible action")
    assertEquals(1, action.accessibleActionCount)
    assertEquals(true, action.doAccessibleAction(0))
    assertEquals(1, presses[0])
  }

  @Test
  fun `a left click runs the button, a right click and a middle click do not`() {
    val presses = intArrayOf(0)
    val button = button(presses)
    mouse(button, MouseEvent.MOUSE_PRESSED, MouseEvent.BUTTON3, InputEvent.BUTTON3_DOWN_MASK)
    mouse(button, MouseEvent.MOUSE_RELEASED, MouseEvent.BUTTON3, InputEvent.BUTTON3_DOWN_MASK)
    mouse(button, MouseEvent.MOUSE_PRESSED, MouseEvent.BUTTON2, InputEvent.BUTTON2_DOWN_MASK)
    mouse(button, MouseEvent.MOUSE_RELEASED, MouseEvent.BUTTON2, InputEvent.BUTTON2_DOWN_MASK)
    assertEquals(0, presses[0])
    mouse(button, MouseEvent.MOUSE_PRESSED, MouseEvent.BUTTON1, InputEvent.BUTTON1_DOWN_MASK)
    mouse(button, MouseEvent.MOUSE_RELEASED, MouseEvent.BUTTON1, 0)
    assertEquals(1, presses[0])
  }

  @Test
  fun `a button that cannot be pressed does not run`() {
    val presses = intArrayOf(0)
    val button = button(presses)
    button.show(HeaderIconLook(ICON, "More", "tip", enabled = false))
    button.click()
    assertEquals(0, presses[0])
  }
}
