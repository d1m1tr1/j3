package j3.ui

import j3.ui.kit.j3PluginFolder
import j3.ui.kit.stripCommentsAndStrings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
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
    val names = listOf("J3Palette", "ThemeKeys", "shadeColor", "themeColor", "statusColor", "JewelTheme.globalColors", "Shade(")
    for (file in listOf("ThreadsPanel.kt", "ThreadsPanelState.kt", "RowMenu.kt", "ThreadMarks.kt", "ThreadsToolWindowFactory.kt")) {
      val code = source(file)
      assertEquals(emptyList<String>(), names.filter { it in code }, file)
      assertEquals(emptyList<String>(), Regex("""(?<![\w.])Color\(""").findAll(code).map { it.value }.toList(), "$file: Color(…)")
      assertEquals(emptyMap<String, Int>(), j3.ui.kit.literalsIn(code), file)
    }
  }
}
