package j3.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class SettingsHeadTest {
  @Test
  fun `a head over a group of settings is in sentence case, 12, not bold`() {
    val head = settingsHead(NEW_THREADS_HEAD)
    assertEquals("New threads", head.text)
    assertEquals(com.intellij.util.ui.JBUI.scaleFontSize(12f), head.font.size)
    assertFalse(head.font.isBold)
  }
}
