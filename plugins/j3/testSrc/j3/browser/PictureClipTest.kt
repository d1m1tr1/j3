package j3.browser

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/** A picture of a page as the page shows it, cut out of a screenshot (#94). */
class PictureClipTest {
  private val view = Clip(0.0, 0.0, 600.0, 400.0)
  private fun quad(x: Double, y: Double, width: Double, height: Double) = listOf(x, y, x + width, y, x + width, y + height, x, y + height)

  @Test
  fun `a whole, a half and a picture out of sight`() {
    assertEquals(Clip(40.0, 60.0, 200.0, 100.0), pictureClip(quad(40.0, 60.0, 200.0, 100.0), view))
    assertEquals(Clip(60.0, 0.0, 200.0, 50.0), pictureClip(quad(60.0, -50.0, 200.0, 100.0), view))
    assertEquals(Clip(500.0, 350.0, 100.0, 50.0), pictureClip(quad(500.0, 350.0, 200.0, 100.0), view))
    for (out in listOf(quad(0.0, 400.0, 10.0, 10.0), quad(-200.0, 0.0, 200.5, 100.0), quad(5.0, 5.0, 0.0, 0.0))) assertNull(pictureClip(out, view))
  }

  @Test
  fun `a turned picture gives its outer box, and what is no box gives none`() {
    assertEquals(Clip(10.0, 20.0, 80.0, 60.0), pictureClip(listOf(50.0, 20.0, 90.0, 50.0, 50.0, 80.0, 10.0, 50.0), view))
    assertNull(pictureClip(listOf(1.0, 2.0), view))
    assertNull(pictureClip(listOf(Double.NaN, 0.0, 10.0, 0.0, 10.0, 10.0, 0.0, 10.0), view))
  }

  /** The page of the proof: four flat colours at 40, 60 in 200 by 100, on grey, drawn [factor] times as large. */
  private fun shot(factor: Double): ByteArray {
    val image = BufferedImage((600 * factor).toInt(), (400 * factor).toInt(), BufferedImage.TYPE_INT_RGB)
    val g = image.createGraphics()
    g.scale(factor, factor)
    g.color = Color.GRAY
    g.fillRect(0, 0, 600, 400)
    for ((index, color) in listOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW).withIndex()) {
      g.color = color
      g.fillRect(40 + index % 2 * 100, 60 + index / 2 * 50, 100, 50)
    }
    g.dispose()
    return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
  }

  @Test
  fun `the cut has the four corners of the picture in every zoom and on every screen`() {
    for (factor in listOf(1.0, 2.0, 3.0, 0.5)) {
      val cut = ImageIO.read(checkNotNull(cutPicture(shot(factor), Clip(40.0, 60.0, 200.0, 100.0), view)).inputStream())
      assertEquals(200 * factor to 100 * factor, cut.width.toDouble() to cut.height.toDouble())
      val (right, down) = cut.width - 2 to cut.height - 2
      assertEquals(listOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW), listOf(cut.getRGB(1, 1), cut.getRGB(right, 1), cut.getRGB(1, down), cut.getRGB(right, down)).map(::Color), "$factor")
    }
    assertNull(cutPicture(byteArrayOf(1, 2, 3), Clip(0.0, 0.0, 10.0, 10.0), view))
    // Rounded up, it stays inside of the screenshot.
    assertEquals(600, ImageIO.read(checkNotNull(cutPicture(shot(1.0), Clip(0.2, 0.0, 599.8, 400.0), view)).inputStream()).width)
  }
}
