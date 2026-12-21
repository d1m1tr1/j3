package j3.ui.windows

import com.intellij.openapi.actionSystem.Presentation
import j3.ui.right.HeaderTotals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import javax.swing.Icon
import javax.swing.JComponent

/**
 * The label of the totals is a `SimpleColoredComponent`. The test module does not see its supertype
 * `ColoredTextContainer`, so the test reads the label through its methods and does not name its type.
 */
class TotalsActionTest {
  private val totals = HeaderTotals("+12", "−2", "3 files")

  private fun made(action: TotalsAction): JComponent = action.createCustomComponent(Presentation(), "test")

  private fun icon(label: JComponent): Icon? = label.javaClass.getMethod("getIcon").invoke(label) as Icon?

  private fun words(label: JComponent): String = label.javaClass.getMethod("getCharSequence", Boolean::class.javaPrimitiveType).invoke(label, false).toString()

  @Test
  fun `the turning mark stays before the totals, and goes when the refresh ends`() {
    var turning = true
    val action = TotalsAction({ totals }) { turning }
    val label = made(action)
    // `clear` takes the icon away: the mark is set after it, so it is still there with the totals beside it.
    assertNotNull(icon(label), "the turning mark")
    assertEquals("+12 −2", words(label))
    action.refresh()
    assertNotNull(icon(label), "the turning mark after another fill")
    turning = false
    action.refresh()
    assertNull(icon(label))
    assertEquals("+12 −2", words(label))
  }

  @Test
  fun `the turning mark shows alone while nothing is read yet`() {
    val label = made(TotalsAction({ null }) { true })
    assertEquals(true, label.isVisible)
    assertNotNull(icon(label))
    assertEquals("", words(label))
  }

  @Test
  fun `the file count is the tooltip and the accessible description of the totals, and the name is the lines`() {
    val label = made(TotalsAction({ totals }))
    assertEquals("3 files", label.toolTipText)
    assertEquals("3 files", label.accessibleContext.accessibleDescription)
    assertEquals("+12 \u22122", label.accessibleContext.accessibleName)
  }

  @Test
  fun `while its ring shows, the totals say loading after their count`() {
    var turning = true
    val action = TotalsAction({ totals }) { turning }
    val label = made(action)
    assertEquals("3 files, loading", label.accessibleContext.accessibleDescription)
    assertEquals("3 files", label.toolTipText)
    assertEquals(j3.ui.kit.LiveRingIcon::class.java, icon(label)?.javaClass)
    turning = false
    action.refresh()
    assertEquals("3 files", label.accessibleContext.accessibleDescription)
    assertEquals("loading", made(TotalsAction({ null }) { true }).accessibleContext.accessibleDescription)
  }
}
