package j3.ui.chat

import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.markup.TextAttributes
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color
import java.lang.reflect.Proxy

class CodeGroundTest {
  /** A scheme with the two default colours and the diff grounds in [attributes]; nothing else is asked of it. */
  private fun scheme(background: Int, foreground: Int, attributes: Map<String, Int> = emptyMap()): EditorColorsScheme =
    Proxy.newProxyInstance(javaClass.classLoader, arrayOf(EditorColorsScheme::class.java)) { _, method, args ->
      when (method.name) {
        "getDefaultBackground" -> Color(background)
        "getDefaultForeground" -> Color(foreground)
        "getAttributes" -> attributes[(args[0] as TextAttributesKey).externalName]?.let { TextAttributes().apply { backgroundColor = Color(it) } }
        else -> throw UnsupportedOperationException(method.name)
      }
    } as EditorColorsScheme

  @Test
  fun `a code block takes the ground and the text of the scheme and not of the UI theme`() {
    val grounds = codeGrounds(scheme(0xFFFFFF, 0x000000))
    assertEquals(0xFFFFFF, grounds.ground and 0xFFFFFF)
    assertEquals(0x000000, grounds.text and 0xFFFFFF)
    assertNull(grounds.added)
    assertNull(grounds.removed)
  }

  @Test
  fun `the grounds of added and removed lines come from the scheme`() {
    val grounds = codeGrounds(scheme(0x191A1C, 0xBCBEC4, mapOf(DIFF_ADDED_KEY to 0x253A2B, DIFF_REMOVED_KEY to 0x402A2C)))
    assertEquals(0x253A2B, grounds.added!! and 0xFFFFFF)
    assertEquals(0x402A2C, grounds.removed!! and 0xFFFFFF)
  }

  @Test
  fun `text with no token colour is 4·5 to 1 at least on the ground in the dark and the light scheme`() {
    // The default colours of Islands Dark (the editor ground and the text of Darcula) and of the light scheme.
    for ((background, foreground) in listOf(0x191A1C to 0xBCBEC4, 0xFFFFFF to 0x080808)) {
      val grounds = codeGrounds(scheme(background, foreground))
      assertTrue(j3.ui.contrast(grounds.text and 0xFFFFFF, grounds.ground and 0xFFFFFF) >= j3.ui.TEXT_CONTRAST, "%06X on %06X".format(foreground, background))
    }
  }
}
