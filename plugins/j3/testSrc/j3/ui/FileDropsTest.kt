package j3.ui

import j3.ui.right.CUT_FLAVOR
import j3.ui.right.FilesTransferable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import java.awt.image.BufferedImage
import java.nio.file.Path

class FileDropsTest {
  private val both = setOf(DropKind.FILES, DropKind.PICTURE)
  private val picture = BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB)

  /** Data as another app gives it. */
  private fun data(vararg parts: Pair<DataFlavor, Any>) = object : Transferable {
    override fun getTransferDataFlavors() = parts.map { it.first }.toTypedArray()
    override fun isDataFlavorSupported(flavor: DataFlavor?) = parts.any { it.first == flavor }
    override fun getTransferData(flavor: DataFlavor?) = parts.first { it.first == flavor }.second
  }

  @Test
  fun `a drag of j3 carries files alone, and is told from one of another app`() {
    val files = listOf(Path.of("/a b"), Path.of("/c"))
    val own = FilesTransferable(files, null, dragged = true)
    assertEquals(Dropped.Files(files), dropped(own, both))
    // A field that takes text would write the paths.
    assertFalse(own.isDataFlavorSupported(DataFlavor.stringFlavor))
    assertFalse(own.isDataFlavorSupported(CUT_FLAVOR))
    assertTrue(ownDrag(own))
    assertFalse(ownDrag(FilesTransferable(files, null)))
    assertFalse(ownDrag(data(DataFlavor.javaFileListFlavor to files.map { it.toFile() })))
  }

  @Test
  fun `files win over the pixels of a picture, and words are no drop`() {
    val file = Path.of("/shot.png")
    val web = data(DataFlavor.imageFlavor to picture, DataFlavor.stringFlavor to "https://example.com/a.png")
    assertEquals(Dropped.Files(listOf(file)), dropped(data(DataFlavor.imageFlavor to picture, DataFlavor.javaFileListFlavor to listOf(file.toFile(), file.toFile())), both))
    assertEquals(Dropped.Picture(picture), dropped(web, both))
    assertTrue(offers(web, both))
    assertFalse(offers(web, setOf(DropKind.FILES)))
    assertNull(dropped(web, setOf(DropKind.FILES)))
    // An address or a path in words fetches and reads nothing.
    assertFalse(offers(StringSelection("/etc/hosts"), both))
    assertNull(dropped(StringSelection("/etc/hosts"), both))
  }
}
