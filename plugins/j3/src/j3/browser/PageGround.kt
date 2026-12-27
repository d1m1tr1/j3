package j3.browser

import j3.ui.kit.PageGrounds
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/*
 * What is behind a page that has no colour of its own. The engine draws off screen, and there it leaves such a page see-through: without
 * this the ground of j3 is behind black words. No setting of the engine changes it.
 */

/** As every browser has it. */
val WHITE_GROUND: Color = PageGrounds.white

/** What Chromium puts behind a page that says it is dark: its words are white then. */
val DARK_GROUND: Color = PageGrounds.dark

/** Asked in the page: whether it says that it is dark, by `color-scheme` in its styles or in its head. */
const val PAGE_SAYS_DARK: String =
  "(() => { const said = getComputedStyle(document.documentElement).colorScheme;" +
  " const words = (said && said !== 'normal' ? said : document.querySelector('meta[name=\"color-scheme\"]')?.content ?? '').toLowerCase().split(/\\s+/);" +
  " return words.includes('dark') && (!words.includes('light') || matchMedia('(prefers-color-scheme: dark)').matches) })()"

/** The picture [png] of a page as it is seen on [ground]. The very same bytes when nothing in it is see-through. */
fun onGround(png: ByteArray, ground: Color): ByteArray {
  val image = ImageIO.read(ByteArrayInputStream(png)) ?: return png
  if (!image.colorModel.hasAlpha()) return png
  val row = IntArray(image.width)
  val seeThrough = (0 until image.height).any { y -> image.getRGB(0, y, image.width, 1, row, 0, image.width).any { it ushr 24 != 255 } }
  if (!seeThrough) return png
  val flat = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB)
  val g = flat.createGraphics()
  try {
    g.drawImage(image, 0, 0, ground, null)
  }
  finally {
    g.dispose()
  }
  return ByteArrayOutputStream().also { ImageIO.write(flat, "png", it) }.toByteArray()
}
