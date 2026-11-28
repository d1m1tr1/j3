package j3.ui

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import javax.swing.JLabel

class StatusBarPlaceTest {
  @Test
  fun `the place is j3's while the bar keeps j3's words for it, shown or hidden`() {
    val words = JLabel("j3")
    // The platform hides the place by taking the words out of the window: they have no parent then, and are still the bar's.
    assertTrue(words.parent == null)
    assertTrue(holdsPlace(inPlace = words, own = words))
  }

  @Test
  fun `the place is not j3's when the bar keeps nothing or another component for it`() {
    val words = JLabel("j3")
    assertFalse(holdsPlace(inPlace = null, own = words))
    assertFalse(holdsPlace(inPlace = JLabel("j3"), own = words))
  }
}
