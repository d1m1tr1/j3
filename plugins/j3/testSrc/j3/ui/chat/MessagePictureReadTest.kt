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
  companion object {
    /** The drawing library starts a thread of its own with its first picture, and keeps it: started before any test, it is no leak of one. */
    @JvmStatic
    @org.junit.jupiter.api.BeforeAll
    fun drawingLibraryStarted() {
      decodePicture(ByteArrayOutputStream().also { ImageIO.write(BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray())
    }
  }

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
  fun `a picture outside j3's folder is read by itself, as an attachment that the user trusts, also through a linked folder above it`() {
    val home = Files.createDirectories(dir.resolve("home"))
    val outside = Files.createDirectories(dir.resolve("Desktop")).resolve("shot.png").also { Files.write(it, picture(480, 200)) }
    assertEquals(PictureBox(240, 100), currentMessagePicture(messagePictureKey(outside.toString() + "#outside", 1, 1f), outside.toString(), 1, 1f, home)?.shown)
    // The folder of the attachment is reached through a link: the attachment opens all the same.
    val linked = dir.resolve("Linked")
    Files.createSymbolicLink(linked, outside.parent)
    assertEquals(PictureBox(240, 100), currentMessagePicture(messagePictureKey("linked#outside", 1, 1f), linked.resolve("shot.png").toString(), 1, 1f, home)?.shown)
    // The file itself a link: not followed. A file that is gone: nothing.
    Files.createSymbolicLink(outside.parent.resolve("link.png"), outside)
    assertNull(currentMessagePicture(messagePictureKey("leaf#outside", 1, 1f), outside.parent.resolve("link.png").toString(), 1, 1f, home))
    assertNull(currentMessagePicture(messagePictureKey("gone#outside", 1, 1f), outside.parent.resolve("gone.png").toString(), 1, 1f, home))
  }

  @Test
  fun `a picture in j3's folder is read by itself, and not through a link`() {
    val home = Files.createDirectories(dir.resolve("home"))
    val folder = Files.createDirectories(home.resolve("threads/t1/attachments/copied-1-1"))
    val copy = folder.resolve("shot.png").also { Files.write(it, picture(480, 200)) }
    assertEquals(PictureBox(240, 100), currentMessagePicture(messagePictureKey(copy.toString() + "#inside", 1, 1f), copy.toString(), 1, 1f, home)?.shown)
    val elsewhere = Files.createDirectories(dir.resolve("Desktop"))
    Files.write(elsewhere.resolve("other.png"), picture(480, 200))
    val linked = home.resolve("threads/t1/attachments/linked")
    Files.createSymbolicLink(linked, elsewhere)
    assertNull(currentMessagePicture(messagePictureKey("linked#inside", 1, 1f), linked.resolve("other.png").toString(), 1, 1f, home))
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
    val stamp = PictureStamp(100, 5, "f1")
    assertEquals(true, keptPictureGood(stamp, PictureStamp(100, 5, "f1")))
    assertEquals(false, keptPictureGood(stamp, PictureStamp(100, 6, "f1")))
    assertEquals(false, keptPictureGood(stamp, PictureStamp(101, 5, "f1")))
    // Another file of the same size and time under the same name.
    assertEquals(false, keptPictureGood(stamp, PictureStamp(100, 5, "f2")))
    // The file is gone, or cannot be looked at: the kept picture is not shown for it.
    assertEquals(false, keptPictureGood(stamp, null))
    assertEquals(false, keptPictureGood(null, stamp))
  }

  @Test
  fun `the stamp of a file has its time in full and says which file it is`() {
    val file = dir.resolve("shot.png").also { Files.write(it, picture(40, 40)) }
    Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.from(java.time.Instant.parse("2026-12-10T10:00:00.000001Z")))
    val first = messagePictureStamp(file.toString())
    // Less than a millisecond later, and the same size.
    Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.from(java.time.Instant.parse("2026-12-10T10:00:00.000002Z")))
    assertEquals(false, first == messagePictureStamp(file.toString()))
    // Another file takes the name, with the same size and the same time.
    val second = messagePictureStamp(file.toString())
    val other = dir.resolve("other.png").also { Files.write(it, picture(40, 40)) }
    Files.setLastModifiedTime(other, java.nio.file.attribute.FileTime.from(java.time.Instant.parse("2026-12-10T10:00:00.000002Z")))
    Files.move(other, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    assertEquals(false, second == messagePictureStamp(file.toString()))
  }

  @Test
  fun `a read is kept only when the file was the same before it and after it`() {
    val a = PictureStamp(1, 1, "f")
    val b = PictureStamp(2, 2, "f")
    // The file did not change: one read.
    var reads = 0
    assertEquals("p1" to a, steadyRead({ a }) { reads++; "p$reads" })
    assertEquals(1, reads)
    // The file changed while it was read: the read is thrown away, and the next one is of the new file.
    val stamps = ArrayDeque(listOf(a, b, b, b))
    reads = 0
    assertEquals("p2" to b, steadyRead({ stamps.removeFirst() }) { reads++; "p$reads" })
    assertEquals(2, reads)
    // The file changes all the time: nothing is kept, and the reads end.
    var n = 0L
    reads = 0
    assertNull(steadyRead({ PictureStamp(n++, 0, "f") }) { reads++; "p" })
    assertEquals(2, reads)
    // The file is gone at the start: no read. It goes while it is read: nothing.
    reads = 0
    assertNull(steadyRead({ null }) { reads++; "p" })
    assertEquals(0, reads)
    val going = ArrayDeque<PictureStamp?>(listOf(a, null))
    assertNull(steadyRead({ going.removeFirst() }) { "p" })
    // The file cannot be read as a picture: nothing, after one read.
    reads = 0
    assertNull(steadyRead<String>({ a }) { reads++; null })
    assertEquals(1, reads)
  }

  @Test
  fun `an SVG with sizes that are no whole numbers, or huge, keeps its shape, and a huge scale makes no huge picture`() {
    fun svg(width: String, height: String) = """<svg xmlns="http://www.w3.org/2000/svg" width="$width" height="$height"><rect width="100%" height="100%" fill="#2060C0"/></svg>""".toByteArray()
    assertEquals(PictureBox(240, 24), decodeMessagePicture(svg("10000000000", "1000000000"), 1, 1f)?.shown)
    // 0.5 by 0.25: two to one, and at least one point.
    assertEquals(PictureBox(1, 1), decodeMessagePicture(svg("0.5", "0.25"), 1, 1f)?.shown)
    assertEquals(PictureBox(240, 96), decodeMessagePicture(svg("600.5", "240.2"), 1, 1f)?.shown)
    val huge = decodeMessagePicture(svg("480", "200"), 1, 1_000_000f)
    assertEquals(PictureBox(960, 400), box(huge))
  }
}
