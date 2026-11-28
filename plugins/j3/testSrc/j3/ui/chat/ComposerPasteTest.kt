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
  fun `a picture alone on the clipboard is a picture for the box`() {
    assertTrue(pastedFrom(clipboard(DataFlavor.imageFlavor to picture)) is Pasted.Picture)
  }

  @Test
  fun `text wins over a picture of it, and short text is not for the box at all`() {
    assertNull(pastedFrom(clipboard(DataFlavor.stringFlavor to "hello", DataFlavor.imageFlavor to picture)))
    assertTrue(pastedFrom(clipboard(DataFlavor.stringFlavor to "x".repeat(6000))) is Pasted.LongText)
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
