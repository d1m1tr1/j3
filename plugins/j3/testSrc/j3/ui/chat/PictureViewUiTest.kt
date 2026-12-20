package j3.ui.chat

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.kitValues
import j3.ui.kit.testTheme
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

@OptIn(ExperimentalTestApi::class)
class PictureViewUiTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      ImageBitmap(1, 1)
    }
  }

  @TempDir
  lateinit var dir: Path

  @AfterEach
  fun settle() {
    awaitSwingTimers()
  }

  private val png: ByteArray = java.io.ByteArrayOutputStream().also { out ->
    javax.imageio.ImageIO.write(java.awt.image.BufferedImage(3, 2, java.awt.image.BufferedImage.TYPE_INT_ARGB), "png", out)
  }.toByteArray()

  @Test
  fun aPictureOfTheProjectThatCannotBeDrawnOpensItsFileOnClick() = runComposeUiTest {
    val folder = Files.createDirectories(dir.toRealPath().resolve("project"))
    Files.writeString(folder.resolve("broken.png"), "not an image")
    val opened = mutableListOf<FileTarget>()
    val place = MarkdownPlace(folder, reveal = {}) { opened.add(it) }
    val kit = kitValues(KitMode.Dark)
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalMarkdownPlace provides place) {
          PictureView(PictureBlock("broken.png", "Broken screenshot"))
        }
      }
    }
    waitUntil(timeoutMillis = 5_000) { onAllNodes(androidx.compose.ui.test.hasText("Broken screenshot")).fetchSemanticsNodes().isNotEmpty() }
    onNodeWithText("Broken screenshot").performClick()
    runOnIdle { assertEquals(listOf(FileTarget("broken.png", null)), opened) }
  }

  @Test
  fun aPictureOutsideTheProjectIsReadOnlyWhenAsked() = runComposeUiTest {
    val folder = Files.createDirectories(dir.toRealPath().resolve("project"))
    val file = Files.write(dir.toRealPath().resolve("outside.png"), png)
    val revealed = mutableListOf<Path>()
    val place = MarkdownPlace(folder, reveal = { revealed.add(it) }) {}
    val kit = kitValues(KitMode.Dark)
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalMarkdownPlace provides place) {
          PictureView(PictureBlock(file.toString(), "Outside"))
        }
      }
    }
    onNodeWithText(file.toString()).assertExists()
    onNodeWithText("Reload image").assertDoesNotExist()
    onNodeWithText("Show location").performClick()
    runOnIdle { assertEquals(listOf(file), revealed) }
    onNodeWithText("Preview image").performClick()
    waitUntil(timeoutMillis = 5_000) { onAllNodes(androidx.compose.ui.test.hasText("Reload image")).fetchSemanticsNodes().isNotEmpty() }
    onNodeWithText("Could not preview this image. Check the file and its size (10 MB maximum).").assertDoesNotExist()
    assertTrue(revealed.size == 1)
  }

  @Test
  fun theSizeAnImageAsksDoesNotHideItsPathAndButtons() = runComposeUiTest {
    val folder = Files.createDirectories(dir.toRealPath().resolve("project"))
    val file = Files.write(dir.toRealPath().resolve("small.png"), png)
    val place = MarkdownPlace(folder, reveal = {}) {}
    val kit = kitValues(KitMode.Dark)
    setContent {
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalMarkdownPlace provides place) {
          androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.testTag("frame")) {
            PictureView(PictureBlock(file.toString(), "Small", height = 16))
          }
        }
      }
    }
    val frame = onNodeWithTag("frame").getBoundsInRoot()
    val button = onNodeWithText("Show location").getBoundsInRoot()
    assertTrue(button.bottom <= frame.bottom, "the buttons stand inside the picture's place: $button in $frame")
    assertTrue(frame.bottom - frame.top > 16.dp)
  }
}
