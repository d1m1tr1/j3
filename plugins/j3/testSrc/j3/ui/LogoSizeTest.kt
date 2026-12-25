package j3.ui

import com.intellij.ui.svg.renderSvg
import j3.ui.kit.j3PluginFolder
import java.nio.file.Files
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

/** The small logo stands in rows and tool bars, such as Project in the window that chooses a folder. */
class LogoSizeTest {
  @Test
  fun `the small logo is 16 points wide on a normal screen and on a sharp one`() {
    val plugin = j3PluginFolder()
    assertNotNull(plugin, "the checkout is not found")
    // The folder `plugins` can be a link into the checkout, so its real place leads to the other source folders.
    val resources = plugin!!.toRealPath().parent.parent.resolve("community-resources/resources")
    for ((name, scale) in listOf("j3_16.svg" to 1f, "j3_16@2x.svg" to 2f)) {
      val image = Files.newInputStream(resources.resolve(name)).use { renderSvg(it, scale, name) }
      assertEquals(16 * scale.toInt(), image.width, name)
      assertEquals(16 * scale.toInt(), image.height, name)
    }
  }
}
