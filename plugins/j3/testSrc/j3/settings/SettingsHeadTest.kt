package j3.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class SettingsHeadTest {
  @Test
  fun `a head over a group of settings is in sentence case, secondary, not bold`() {
    val head = settingsHead(NEW_THREADS_HEAD)
    assertEquals("New threads", head.text)
    assertEquals(j3.ui.kit.KitSwingType().secondary, head.font)
    assertFalse(head.font.isBold)
  }
}
