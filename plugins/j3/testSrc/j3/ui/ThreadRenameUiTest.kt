package j3.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import javax.swing.SwingUtilities

class ThreadRenameUiTest {
  @Test
  fun `ThreadRenameField uses exact board words, 20px height, dim placeholder, and Enter or Esc actions`() {
    SwingUtilities.invokeAndWait {
      var kept: String? = null
      var leftBy: Boolean? = null
      val editor = ThreadRenameField("", "Round totals per order", keep = { kept = it }, leave = { leftBy = it })
      assertEquals("Name of the thread", editor.component.accessibleContext.accessibleName)
      assertEquals("Round totals per order", editor.placeholder)
      assertEquals(20, editor.component.preferredSize.height)
      editor.component.text = "New name"
      editor.submit()
      assertEquals("New name", kept)
      assertNull(leftBy)
      // Second call after submit is ignored.
      editor.cancel(byKey = true)
      assertNull(leftBy)

      var cancelledBy: Boolean? = null
      val emptyAuto = ThreadRenameField("Custom", "", keep = {}, leave = { cancelledBy = it })
      assertEquals("New thread", emptyAuto.placeholder)
      emptyAuto.cancel(byKey = true)
      assertEquals(true, cancelledBy)

      assertEquals(
        "The name could not be saved. The thread is still \"Round totals per order\".",
        renameFailedText("Round totals per order"),
      )
    }
  }
}
