package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.talk.ShownArtifact
import j3.talk.ShownFileState
import j3.threads.TranscriptItem
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.kitValues
import j3.ui.kit.testTheme
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

@OptIn(ExperimentalTestApi::class)
class FileNoticeRowUiTest {
  companion object {
    @BeforeAll
    @JvmStatic
    fun startSkia() {
      ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() = awaitSwingTimers()

  @Test
  fun rendersAllThreeKindsAndStatesInLightAndDarkAndAt320() {
    val ok = ShownFileState.Ok(ShownArtifact("/repo", "/repo", "docs/cart/cart.html"))
    val pageNotice = TranscriptItem.Notice("n1", "Cart page", isError = false, artifactId = "file-1", shownPath = "docs/cart/cart.html", shownStamp = "s1", shownKind = "page")
    val picNotice = TranscriptItem.Notice("n2", "Cart, before and after", isError = false, artifactId = "file-2", shownPath = "docs/cart/cart.png", shownStamp = "s2", shownKind = "picture")
    val docNotice = TranscriptItem.Notice("n3", "How totals are rounded", isError = false, artifactId = "file-3", shownPath = "docs/cart/totals.md", shownStamp = "s3", shownKind = "document")
    val textNotice = TranscriptItem.Notice("n4", "Cart page", isError = false, artifactId = "file-4", shownPath = "docs/cart/cart.html", shownStamp = "s4", shownKind = "page")
    val missingNotice = TranscriptItem.Notice("n5", "Cart page", isError = false, artifactId = "file-5", shownPath = "docs/cart/cart.html", shownStamp = "s5", shownKind = "page")
    val changedNotice = TranscriptItem.Notice("n6", "Cart page", isError = false, artifactId = "file-6", shownPath = "docs/cart/cart.html", shownStamp = "s6", shownKind = "page")

    val outDir = Path.of("/tmp/j3-f1-shots")
    Files.createDirectories(outDir)

    for (mode in listOf(KitMode.Light, KitMode.Dark)) {
      val kit = kitValues(mode)
      for (width in listOf(520, 320)) {
        runComposeUiTest {
          setContent {
            JewelTheme(testTheme(kit), swingCompatMode = false) {
              CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
                Column(
                  Modifier.testTag("root").width(width.dp).background(kit.colors.surfaceIsland).padding(16.dp),
                  verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                  FileNoticeRow(pageNotice, ok, pageBrowserOn = true) {}
                  FileNoticeRow(picNotice, ok, pageBrowserOn = true) {}
                  FileNoticeRow(docNotice, ok, pageBrowserOn = true) {}
                  FileNoticeRow(textNotice, ok, pageBrowserOn = false) {}
                  FileNoticeRow(missingNotice, ShownFileState.Missing, pageBrowserOn = true) {}
                  FileNoticeRow(changedNotice, ShownFileState.Changed, pageBrowserOn = true) {}
                }
              }
            }
          }
          waitForIdle()
          onAllNodesWithText("docs/cart/cart.html · page").assertCountEquals(3)
          onNodeWithText("docs/cart/cart.png · picture").assertExists()
          onNodeWithText("docs/cart/totals.md · document").assertExists()
          onNodeWithText("docs/cart/cart.html · page · opens as text, the browser is off").assertExists()
          onNodeWithText("The file is not there any more").assertExists()
          onNodeWithText("The file has changed since").assertExists()
          val map = onNodeWithTag("root").captureToImage().toPixelMap()
          val img = BufferedImage(map.width, map.height, BufferedImage.TYPE_INT_ARGB)
          for (y in 0 until map.height) for (x in 0 until map.width) {
            val c = map[x, y]
            val a = (c.alpha * 255f).toInt().coerceIn(0, 255)
            val r = (c.red * 255f).toInt().coerceIn(0, 255)
            val g = (c.green * 255f).toInt().coerceIn(0, 255)
            val b = (c.blue * 255f).toInt().coerceIn(0, 255)
            img.setRGB(x, y, (a shl 24) or (r shl 16) or (g shl 8) or b)
          }
          val suffix = if (mode == KitMode.Dark) "dark" else "light"
          val wSuffix = if (width == 320) "-320" else ""
          ImageIO.write(img, "png", outDir.resolve("FileNoticeRow-$suffix$wSuffix.png").toFile())
        }
      }
    }
  }
}
