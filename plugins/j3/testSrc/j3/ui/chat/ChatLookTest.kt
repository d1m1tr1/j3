package j3.ui.chat

import org.junit.jupiter.api.Assertions.assertEquals
import androidx.compose.ui.unit.sp
import j3.ui.kit.KitMode
import j3.ui.kit.kitValues
import org.junit.jupiter.api.Test

class ChatLookTest {
  @Test
  fun `the bubble is 80 percent of the column and at most 520`() {
    assertEquals(520, bubbleMaxWidth(720))
    assertEquals(320, bubbleMaxWidth(400))
  }

  @Test
  fun `an answer uses chat and notes and cards use body at every Appearance size`() {
    for (base in listOf(13, 15, 18)) {
      val kit = kitValues(KitMode.Light, base)
      assertEquals(kit.text.chat, kit.text.markdownText(inCard = false))
      assertEquals(kit.text.body, kit.text.markdownText(inCard = true))
      assertEquals((base - 1).sp, kit.text.code.fontSize)
    }
    val styles = kitValues(KitMode.Dark).text
    assertEquals(14.sp, styles.markdownText(false).fontSize)
    assertEquals(22.sp, styles.markdownText(false).lineHeight)
    assertEquals(13.sp, styles.markdownText(true).fontSize)
    assertEquals(18.sp, styles.markdownText(true).lineHeight)
    assertEquals(18.sp, styles.code.lineHeight)
  }
}
