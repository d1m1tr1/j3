package j3.browser

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

class PageGroundTest {
  private fun png(vararg pixels: Int): ByteArray {
    val image = BufferedImage(pixels.size, 1, BufferedImage.TYPE_INT_ARGB)
    pixels.forEachIndexed { x, colour -> image.setRGB(x, 0, colour) }
    return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
  }

  @Test
  fun `a page that is see-through is seen on its ground`() {
    val seen = ImageIO.read(ByteArrayInputStream(onGround(png(0, Color.RED.rgb, Color.BLACK.rgb), WHITE_GROUND)))
    assertEquals(listOf(Color.WHITE.rgb, Color.RED.rgb, Color.BLACK.rgb), List(3) { seen.getRGB(it, 0) })
    assertEquals(DARK_GROUND.rgb, ImageIO.read(ByteArrayInputStream(onGround(png(0), DARK_GROUND))).getRGB(0, 0))
  }

  @Test
  fun `a page with a colour of its own stays as the engine drew it`() {
    val drawn = png(Color.BLUE.rgb, Color.WHITE.rgb)
    assertSame(drawn, onGround(drawn, WHITE_GROUND))
  }
}
