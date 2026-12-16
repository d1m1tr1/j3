package j3.ui

import j3.ui.kit.j3PluginFolder
import j3.ui.kit.stripCommentsAndStrings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.io.path.readText

/** The thread list's files on the kit (#47): what they may not hold. */
class ThreadListOnKitTest {
  private fun source(name: String): String {
    val plugin = j3PluginFolder()
    assertNotNull(plugin, "the j3 plugin folder")
    return stripCommentsAndStrings(plugin!!.resolve("src/j3/ui/$name").readText())
  }

  @Test
  fun `the model builder reads no file`() {
    val code = source("ThreadsPanelState.kt")
    val found = listOf("Scratch.", "Files.", "toRealPath", "java.io.File", "peekTranscript").filter { it in code }
    assertEquals(emptyList<String>(), found)
  }

  @Test
  fun `the list's five files hold no raw size or colour and no name of the old palette`() {
    val names = listOf("J3Palette", "ThemeKeys", "shadeColor", "themeColor", "statusColor", "JewelTheme.globalColors")
    for (file in listOf("ThreadsPanel.kt", "ThreadsPanelState.kt", "RowMenu.kt", "ThreadMarks.kt", "ThreadsToolWindowFactory.kt")) {
      val code = source(file)
      assertEquals(emptyList<String>(), names.filter { it in code }, file)
      assertEquals(emptyList<String>(), OLD_CALLS.findAll(code).map { it.value }.toList(), "$file: Color(…), Shade(…)")
      assertEquals(emptyMap<String, Int>(), j3.ui.kit.literalsIn(code), file)
    }
  }

  @Test
  fun `Codex on 6f3f5e9 - the scan finds a colour or a shade made by a call, qualified or spaced`() {
    for (call in listOf("androidx.compose.ui.graphics.Color(it)", "Color (value)", "Color(0xFF000000)", "Shade (1, 2)", "j3.ui.Shade(1, 2)", "java.awt.Color(1, 2, 3)")) {
      assertTrue(OLD_CALLS.containsMatchIn(call), call)
    }
    for (other in listOf("kitColor(it)", "Color.Transparent", "colors.ink", "labelColour(name)", "ShadeOf(x)")) assertEquals(false, OLD_CALLS.containsMatchIn(other), other)
  }
}

/** A call that makes a colour or a shade, by any qualifier and with any space before its parenthesis. */
private val OLD_CALLS = Regex("""(?<!\w)(Color|Shade)\s*\(""")
