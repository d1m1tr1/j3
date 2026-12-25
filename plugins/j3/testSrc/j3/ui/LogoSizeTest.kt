package j3.ui

import com.intellij.openapi.util.IconLoader
import com.intellij.ui.JreHiDpiUtil
import com.intellij.ui.scale.ScaleContext
import com.intellij.ui.scale.ScaleType
import com.intellij.ui.svg.renderSvg
import com.intellij.util.ui.ImageUtil
import j3.ui.kit.j3PluginFolder
import java.net.URLClassLoader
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

  @Test
  fun `the icon that a button gets is as large on a sharp screen as on a normal one`() {
    val resources = j3PluginFolder()!!.toRealPath().parent.parent.resolve("community-resources/resources")
    URLClassLoader(arrayOf(resources.toUri().toURL()), null).use { loader ->
      IconLoader.activate()
      try {
        // Without the scale of the system, as on a Linux with no sharp screen, there is no second size to ask for.
        for (scale in if (JreHiDpiUtil.isJreHiDPIEnabled()) listOf(1.0, 2.0) else listOf(1.0)) {
          val icon = IconLoader.getIcon("/j3_16.svg", loader)
          val image = IconLoader.toImage(icon, ScaleContext.create(ScaleType.SYS_SCALE.of(scale)))!!
          val pixels = (16 * scale).toInt()
          assertEquals(pixels to pixels, ImageUtil.getRealWidth(image) to ImageUtil.getRealHeight(image), "at $scale")
        }
      }
      finally {
        IconLoader.deactivate()
      }
    }
  }
}
