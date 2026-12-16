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
}
