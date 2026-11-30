package j3.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

class J3ThemeTest {
  @Test
  fun `a fresh j3 gets its own dark theme, once`() {
    assertEquals(J3_DARK, themeToApply("Islands Dark", userChose = false, applied = false))
    // Before the platform has said which theme is on.
    assertEquals(J3_DARK, themeToApply(null, userChose = false, applied = false))
    // Done once: a user who went back to the platform's theme afterwards keeps it.
    assertEquals(null, themeToApply("Islands Dark", userChose = false, applied = true))
    assertEquals(null, themeToApply(J3_DARK, userChose = false, applied = false))
  }

  @Test
  fun `a user who chose a theme keeps it`() {
    assertEquals(null, themeToApply("Islands Light", userChose = true, applied = false))
    assertEquals(null, themeToApply("High Contrast", userChose = true, applied = true))
  }

  @Test
  fun `a theme other than the platform's default one, or one that follows the system, was chosen by the user`() {
    assertEquals(false, userChoseTheme("Islands Dark", "Islands Dark", followsSystem = false))
    assertEquals(false, userChoseTheme(null, "Islands Dark", followsSystem = false))
    assertEquals(true, userChoseTheme("Islands Light", "Islands Dark", followsSystem = false))
    assertEquals(true, userChoseTheme("Islands Dark", "Islands Dark", followsSystem = true))
    // j3's own theme is not a choice against it.
    assertEquals(false, userChoseTheme(J3_DARK, "Islands Dark", followsSystem = false))
  }

  @Test
  fun `the theme file names the platform's islands dark theme as its parent and has the values of the boards`() {
    val file = javaClass.getResource("/themes/j3Dark.theme.json")
    assertNotNull(file)
    val text = file!!.readText()
    fun value(key: String) = Regex("\"${Regex.escape(key)}\"\\s*:\\s*\"?([^\",\\n]+)").find(text)?.groupValues?.get(1)?.trim()
    assertEquals(J3_DARK, value("name"))
    assertEquals("Islands Dark", value("parentTheme"))
    assertEquals(
      listOf("#131416", "#1E1F22", "#2B2D30", "#393B40", "#4E5157", "#3574F0", "#2E436E", "#9DA0A8", "#B4B8BF"),
      listOf("main-window-bg", "layer-0-bg", "layer-1-bg", "layer-0-border", "control-border", "accent-brand-bg", "selection-bg-active", "text-secondary", "text-muted").map(::value),
    )
    // A radius of 10 and a gap of 6: the theme counts the corner by its whole width.
    assertEquals(listOf("20", "6"), listOf(value("arc"), value("borderWidth")))
  }

  @Test
  fun `the colours j3 names itself for the list are the values of the boards`() {
    assertEquals(0x2E436E, J3Palette.selection.dark)
    assertEquals(0xB4B8BF, J3Palette.soft.dark)
    assertEquals(0xC4C8D0, J3Palette.onSelection.dark)
    assertEquals(0x4A3D1C, J3Palette.amberGround.dark)
    assertEquals(0x131416, J3Palette.window.dark)
  }

  @Test
  fun `the change counts as done only when the theme that was wanted is on, or none was wanted`() {
    assertEquals(true, themeDecided(wanted = null, now = "Islands Light"))
    assertEquals(true, themeDecided(wanted = J3_DARK, now = J3_DARK))
    // The platform did not put the theme on: it is tried again at the next start.
    assertEquals(false, themeDecided(wanted = J3_DARK, now = "Islands Dark"))
    assertEquals(false, themeDecided(wanted = J3_DARK, now = null))
  }

  @Test
  fun `the button of an open tool window has the selection colour of the boards, stated in the theme`() {
    val text = javaClass.getResource("/themes/j3Dark.theme.json")!!.readText()
    assertEquals("#2E436E", Regex("\"ToolWindow.Button.selectedBackground\"\\s*:\\s*\"([^\"]+)\"").find(text)?.groupValues?.get(1))
  }

  @Test
  fun `the line round a popup is the line of a select's list, stated in the theme`() {
    val text = javaClass.getResource("/themes/j3Dark.theme.json")!!.readText()
    val line = selectLook(focused = false, open = true, enabled = true, placeholder = false, dark = true).list.line
    assertEquals("#%06X".format(line), Regex("\"Popup.borderColor\"\\s*:\\s*\"([^\"]+)\"").find(text)?.groupValues?.get(1))
  }
}
