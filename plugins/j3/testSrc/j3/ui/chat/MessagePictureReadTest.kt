package j3.ui.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

class MessagePictureReadTest {
  @TempDir
  lateinit var dir: Path

  private fun picture(width: Int, height: Int, format: String = "png"): ByteArray {
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    val g = image.createGraphics()
    g.color = Color(0x2060C0)
    g.fillRect(0, 0, width, height)
    g.dispose()
    return ByteArrayOutputStream().also { ImageIO.write(image, format, it) }.toByteArray()
  }

  private fun box(picture: MessagePicture?) = picture?.let { PictureBox(it.image.width, it.image.height) }

  @Test
  fun `a large picture is decoded at the size it is shown at times the scale, not at its full size`() {
    val read = decodeMessagePicture(picture(1920, 496), count = 1, scale = 2f)
    assertEquals(PictureBox(240, 62), read?.shown)
    assertEquals(PictureBox(480, 124), box(read))
    assertEquals(PictureBox(240, 62), box(decodeMessagePicture(picture(1920, 496), count = 1, scale = 1f)))
    // The colour of the picture is the colour of the small one.
    assertEquals(0x2060C0, read!!.image.getRGB(200, 60) and 0xFFFFFF)
  }

  @Test
  fun `one of several pictures is at most 120 high`() {
    val read = decodeMessagePicture(picture(1500, 1200), count = 2, scale = 2f)
    assertEquals(PictureBox(150, 120), read?.shown)
    assertEquals(PictureBox(300, 240), box(read))
  }

  @Test
  fun `a small picture is not made larger`() {
    val read = decodeMessagePicture(picture(100, 40), count = 1, scale = 2f)
    assertEquals(PictureBox(100, 40), read?.shown)
    assertEquals(PictureBox(100, 40), box(read))
  }

  @Test
  fun `a JPEG and a GIF are read as a PNG is`() {
    assertEquals(PictureBox(240, 120), box(decodeMessagePicture(picture(800, 400, "jpg"), count = 1, scale = 1f)))
    assertEquals(PictureBox(240, 120), box(decodeMessagePicture(picture(800, 400, "gif"), count = 1, scale = 1f)))
  }

  @Test
  fun `an SVG is drawn at the size it is shown at`() {
    val svg = """<svg xmlns="http://www.w3.org/2000/svg" width="480" height="200"><rect width="480" height="200" fill="#2060C0"/></svg>""".toByteArray()
    val read = decodeMessagePicture(svg, count = 1, scale = 2f)
    assertEquals(PictureBox(240, 100), read?.shown)
    assertEquals(PictureBox(480, 200), box(read))
  }

  @Test
  fun `bytes that are no picture, and a picture that says a size too large, give nothing`() {
    assertNull(decodeMessagePicture("not a picture".toByteArray(), 1, 1f))
    assertNull(decodeMessagePicture(ByteArray(0), 1, 1f))
    // The head of a PNG that says 60000 by 60000: it is not decoded at all.
    val huge = picture(64, 64).also { bytes ->
      for ((at, value) in listOf(16 to 0, 17 to 0, 18 to 0xEA, 19 to 0x60, 20 to 0, 21 to 0, 22 to 0xEA, 23 to 0x60)) bytes[at] = value.toByte()
    }
    assertNull(decodeMessagePicture(huge, 1, 1f))
    // A picture cut in the middle.
    assertNull(decodeMessagePicture(picture(400, 400).copyOf(60), 1, 1f))
  }

  @Test
  fun `the file of a picture is read, one that is gone or too large is not, and no link is followed`() {
    val folder = Files.createDirectories(dir.resolve("attachments"))
    val file = folder.resolve("shot.png").also { Files.write(it, picture(480, 200)) }
    val roots = listOf(dir)
    assertEquals(PictureBox(240, 100), loadMessagePicture(file.toString(), 1, 1f, roots)?.shown)
    assertNull(loadMessagePicture(folder.resolve("gone.png").toString(), 1, 1f, roots))
    assertNull(loadMessagePicture(file.toString(), 1, 1f, roots, maxBytes = 100))
    assertNull(loadMessagePicture("", 1, 1f, roots))
    assertNull(loadMessagePicture("\u0000", 1, 1f, roots))
    val link = folder.resolve("link.png")
    Files.createSymbolicLink(link, file)
    assertNull(loadMessagePicture(link.toString(), 1, 1f, roots))
    val linked = dir.resolve("linked")
    Files.createSymbolicLink(linked, folder)
    assertNull(loadMessagePicture(linked.resolve("shot.png").toString(), 1, 1f, roots))
    assertNotNull(loadMessagePicture(file.toString(), 2, 2f, roots))
  }

  @Test
  fun `the key of a kept picture names the file, one or many, and the scale`() {
    assertEquals(messagePictureKey("/t/a.png", 2, 2f), messagePictureKey("/t/a.png", 5, 2f))
    assertEquals(false, messagePictureKey("/t/a.png", 1, 2f) == messagePictureKey("/t/a.png", 2, 2f))
    assertEquals(false, messagePictureKey("/t/a.png", 1, 2f) == messagePictureKey("/t/a.png", 1, 1f))
    assertEquals(false, messagePictureKey("/t/a.png", 1, 2f) == messagePictureKey("/t/b.png", 1, 2f))
  }

  @Test
  fun `a wide SVG keeps its shape, and a small SVG is drawn sharp at the scale of the screen`() {
    fun svg(width: Int, height: Int) = """<svg xmlns="http://www.w3.org/2000/svg" width="$width" height="$height"><rect width="$width" height="$height" fill="#2060C0"/></svg>""".toByteArray()
    // 10000 by 1000 is over the largest side an SVG is drawn at. It is drawn at the shown size, not cut to a square.
    val wide = decodeMessagePicture(svg(10_000, 1_000), count = 1, scale = 2f)
    assertEquals(PictureBox(240, 24), wide?.shown)
    assertEquals(PictureBox(480, 48), box(wide))
    val small = decodeMessagePicture(svg(100, 40), count = 1, scale = 2f)
    assertEquals(PictureBox(100, 40), small?.shown)
    assertEquals(PictureBox(200, 80), box(small))
    assertEquals(0x2060C0, small!!.image.getRGB(100, 40) and 0xFFFFFF)
  }

  @Test
  fun `the stamp of a file changes when the file changes, and a file that is gone or a link has none`() {
    val file = dir.resolve("shot.png").also { Files.write(it, picture(40, 40)) }
    val first = messagePictureStamp(file.toString())
    assertNotNull(first)
    assertEquals(first, messagePictureStamp(file.toString()))
    Files.write(file, picture(80, 40))
    Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5_000))
    assertEquals(false, first == messagePictureStamp(file.toString()))
    assertNull(messagePictureStamp(dir.resolve("gone.png").toString()))
    assertNull(messagePictureStamp(dir.toString()))
    assertNull(messagePictureStamp(""))
    assertNull(messagePictureStamp("\u0000"))
    val link = dir.resolve("link.png")
    Files.createSymbolicLink(link, file)
    assertNull(messagePictureStamp(link.toString()))
  }

  @Test
  fun `a kept picture is good while the stamp of its file is the one it was read with`() {
    val stamp = PictureStamp(100, 5)
    assertEquals(true, keptPictureGood(stamp, PictureStamp(100, 5)))
    assertEquals(false, keptPictureGood(stamp, PictureStamp(100, 6)))
    assertEquals(false, keptPictureGood(stamp, PictureStamp(101, 5)))
    // The file is gone, or cannot be looked at: the kept picture is not shown for it.
    assertEquals(false, keptPictureGood(stamp, null))
    assertEquals(false, keptPictureGood(null, stamp))
  }
}
