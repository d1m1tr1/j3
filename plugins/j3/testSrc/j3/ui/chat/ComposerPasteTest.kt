package j3.ui.chat

import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.awt.image.BufferedImage
import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ComposerPasteTest {
  private fun clipboard(vararg data: Pair<DataFlavor, Any>) = object : Transferable {
    override fun getTransferDataFlavors() = data.map { it.first }.toTypedArray()
    override fun isDataFlavorSupported(flavor: DataFlavor) = data.any { it.first == flavor }
    override fun getTransferData(flavor: DataFlavor): Any = data.firstOrNull { it.first == flavor }?.second ?: throw UnsupportedFlavorException(flavor)
  }

  private val picture = BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB)

  @Test
  fun `a pasted picture over 40 megapixels is refused, also one that is already buffered`() {
    assertTrue(buffered(picture) === picture)
    val large = BufferedImage(7_000, 6_000, BufferedImage.TYPE_BYTE_BINARY)
    assertNull(buffered(large))
    val drawn = object : java.awt.Image() {
      override fun getWidth(observer: java.awt.image.ImageObserver?) = 8_000
      override fun getHeight(observer: java.awt.image.ImageObserver?) = 5_001
      override fun getSource(): java.awt.image.ImageProducer = throw UnsupportedOperationException()
      override fun getGraphics(): java.awt.Graphics = throw UnsupportedOperationException()
      override fun getProperty(name: String?, observer: java.awt.image.ImageObserver?): Any? = null
    }
    assertNull(buffered(drawn))
    val limit = BufferedImage(8_000, 5_000, BufferedImage.TYPE_BYTE_BINARY)
    assertTrue(buffered(limit) === limit)
  }

  @Test
  fun `a picture alone on the clipboard is a picture for the box`() {
    assertTrue(pastedFrom(clipboard(DataFlavor.imageFlavor to picture)) is Pasted.Picture)
  }

  @Test
  fun `text wins over a picture of it, and short text is not for the box at all`() {
    assertNull(pastedFrom(clipboard(DataFlavor.stringFlavor to "hello", DataFlavor.imageFlavor to picture)))
    assertTrue(pastedFrom(clipboard(DataFlavor.stringFlavor to "x".repeat(6000))) is Pasted.LongText)
    // A text of many lines is for the box too, and wins over a picture of it as any text does.
    val trace = (1..42).joinToString("\n") { "at j3.Composer.paste(Composer.kt:$it)" }
    assertEquals(trace, (pastedFrom(clipboard(DataFlavor.stringFlavor to trace, DataFlavor.imageFlavor to picture)) as Pasted.LongText).text)
    assertNull(pastedFrom(clipboard(DataFlavor.stringFlavor to (1..20).joinToString("\n") { "l" })))
  }

  @Test
  fun `a long paste goes to a file when the agent takes files, and into the box when it does not or the file could not be written`() {
    assertEquals(LongPaste.CHIP, longPaste(agentTakesFiles = true, saved = true))
    assertEquals(LongPaste.TEXT_WITH_NOTE, longPaste(agentTakesFiles = true, saved = false))
    assertEquals(LongPaste.TEXT, longPaste(agentTakesFiles = false, saved = false))
    assertEquals(LongPaste.TEXT, longPaste(agentTakesFiles = false, saved = true))
  }

  @Test
  fun `copied files are files for the box`() {
    val pasted = pastedFrom(clipboard(DataFlavor.javaFileListFlavor to listOf(File("/tmp/a.txt")), DataFlavor.stringFlavor to "/tmp/a.txt"))
    assertEquals(listOf("/tmp/a.txt"), (pasted as Pasted.Files).files.map { it.toString() })
  }

  @Test
  fun `nothing, or something that cannot be read, is nothing for the box`() {
    assertNull(pastedFrom(null))
    assertNull(pastedFrom(object : Transferable {
      override fun getTransferDataFlavors() = arrayOf(DataFlavor.imageFlavor)
      override fun isDataFlavorSupported(flavor: DataFlavor) = true
      override fun getTransferData(flavor: DataFlavor): Any = throw java.io.IOException("gone")
    }))
  }

  @Test
  fun `a paste the box takes does not also paste text, and one it does not take pastes text once`() {
    var text = 0
    pasteInBox(takenByBox = { true }, pasteText = { text++ })
    assertEquals(0, text)
    pasteInBox(takenByBox = { false }, pasteText = { text++ })
    assertEquals(1, text)
  }
}
