package j3.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class KeymapNameTest {
  @Test
  fun `the older set of keys for the Mac is named without the name of another product`() {
    assertEquals("macOS Classic", keymapNameShown("IntelliJ IDEA Classic"))
    assertEquals("macOS Classic (macOS)", keymapNameShown("IntelliJ IDEA Classic (macOS)"))
  }

  @Test
  fun `the other sets of keys keep the names the platform gives them`() {
    for (name in listOf("macOS", "Windows", "GNOME", "Emacs", "Sublime Text (macOS)")) assertEquals(name, keymapNameShown(name))
  }
}
