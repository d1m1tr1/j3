package j3.ui.kit

import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import org.jetbrains.jewel.foundation.BorderColors
import org.jetbrains.jewel.foundation.DisabledAppearanceValues
import org.jetbrains.jewel.foundation.GlobalColors
import org.jetbrains.jewel.foundation.GlobalMetrics
import org.jetbrains.jewel.foundation.OutlineColors
import org.jetbrains.jewel.foundation.TextColors
import org.jetbrains.jewel.foundation.theme.ThemeColorPalette
import org.jetbrains.jewel.foundation.theme.ThemeDefinition
import org.jetbrains.jewel.foundation.theme.ThemeIconData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue

internal fun testTheme(kit: KitValues): ThemeDefinition {
  val c = kit.colors
  return ThemeDefinition(
    name = kit.mode.name, isDark = kit.mode == KitMode.Dark,
    globalColors = GlobalColors(
      BorderColors(c.border, c.focusRing, c.border),
      OutlineColors(c.focusRing, c.warning, c.danger, c.warning, c.danger),
      TextColors(c.ink, c.ink, c.inkSubtle, c.inkOnSelectionMuted, c.inkMuted, c.danger, c.warning),
      c.surfaceIsland, c.surfaceIsland,
    ),
    globalMetrics = GlobalMetrics(outlineWidth = 1.dp, rowHeight = kit.size.row1.dp),
    defaultTextStyle = kit.text.body, editorTextStyle = kit.text.code, consoleTextStyle = kit.text.terminal,
    contentColor = c.ink, colorPalette = ThemeColorPalette.Empty, iconData = ThemeIconData.Empty,
    disabledAppearanceValues = DisabledAppearanceValues(brightness = 33, contrast = -35, alpha = 100), isIslands = true,
  )
}

@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.capturePanel(tag: String, name: String, width: Int, height: Int, group: String = "chat") {
  waitForIdle()
  val panel = onNodeWithTag(tag)
  assertEquals(width.dp, panel.getBoundsInRoot().let { it.right - it.left })
  assertEquals(height.dp, panel.getBoundsInRoot().let { it.bottom - it.top })
  if (System.getenv("J3_${group.uppercase()}_SHOTS") != "1") return
  val dir = Path.of(System.getenv("TEST_UNDECLARED_OUTPUTS_DIR") ?: "/tmp/j3-48-preview").resolve(group)
  Files.createDirectories(dir)
  val image = panel.captureToImage()
  assertEquals(width, image.width)
  assertEquals(height, image.height)
  val pixels = image.toPixelMap()
  val png = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_ARGB)
  val row = IntArray(image.width)
  for (y in 0 until image.height) {
    for (x in row.indices) row[x] = pixels[x, y].toArgb()
    png.setRGB(0, y, image.width, 1, row, 0, image.width)
  }
  assertTrue(ImageIO.write(png, "png", dir.resolve("$name.png").toFile()))
}
