package j3.ui.chat

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.github.weisj.jsvg.parser.LoaderContext
import com.github.weisj.jsvg.parser.SVGLoader
import com.github.weisj.jsvg.parser.resources.ResourcePolicy
import java.awt.RenderingHints
import java.awt.image.BufferedImage

/** The largest side an SVG is drawn at, in pixels: a picture says its own size, and a huge one would fill the memory. */
private const val SVG_SIDE_MAX = 4096

/**
 * [bytes] of an SVG drawn to a picture at its own size (300 × 150 when it says none), or null when it cannot be read.
 * Drawn by j3 without scripts and without anything it refers to: no file, no address and no embedded picture is read.
 */
fun svgPicture(bytes: ByteArray, scale: Float = 1f): BufferedImage? = try {
  // Nothing it refers to is read, not even a picture written into it: one could say a size that fills the memory.
  val context = LoaderContext.builder().externalResourcePolicy(ResourcePolicy.DENY_ALL).build()
  val document = SVGLoader().load(bytes.inputStream(), null, context)
  if (document == null) null
  else {
    val size = document.size()
    val width = ((if (size.width > 0) size.width else 300f) * scale).toInt().coerceIn(1, SVG_SIDE_MAX)
    val height = ((if (size.height > 0) size.height else 150f) * scale).toInt().coerceIn(1, SVG_SIDE_MAX)
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    val graphics = image.createGraphics()
    try {
      graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      graphics.scale(width / size.width.coerceAtLeast(1f).toDouble(), height / size.height.coerceAtLeast(1f).toDouble())
      document.render(null as java.awt.Component?, graphics, null)
    }
    finally {
      graphics.dispose()
    }
    image
  }
}
catch (e: Exception) {
  null
}

/** A picture j3 can draw: the bitmap, its size in pixels, and its kind. */
class Picture(val bitmap: ImageBitmap, val width: Int, val height: Int, val type: PictureType, val bytes: Int)

/** [bytes] as a picture to draw; null when they are not one of [PictureType] or cannot be read. Off the UI thread. */
fun decodePicture(bytes: ByteArray): Picture? {
  val type = pictureType(bytes) ?: return null
  return try {
    if (type == PictureType.SVG) svgPicture(bytes)?.let { Picture(it.toComposeImageBitmap(), it.width, it.height, type, bytes.size) }
    else {
      // Its size is read first: one too large is not drawn at all.
      val (width, height) = pictureSize(bytes) ?: return null
      if (!pixelsAllowed(width, height)) return null
      val image = org.jetbrains.skia.Image.makeFromEncoded(bytes)
      Picture(image.toComposeImageBitmap(), image.width, image.height, type, bytes.size)
    }
  }
  catch (e: Exception) {
    null
  }
}

/** The most pixels a picture may have, and the longest side: a small file can say a size that fills the memory. */
const val PICTURE_PIXELS_MAX = 25_000_000L
const val PICTURE_SIDE_MAX = 16_384

/**
 * The size a raster picture says it has, read from its header without drawing it (PNG, GIF, JPEG, WebP); null when
 * the header cannot be read.
 */
fun pictureSize(bytes: ByteArray): Pair<Int, Int>? {
  fun at(i: Int): Int = if (i in bytes.indices) bytes[i].toInt() and 0xFF else -1
  fun big16(i: Int) = (at(i) shl 8) or at(i + 1)
  fun big32(i: Int) = (big16(i).toLong() shl 16 or big16(i + 2).toLong()).toInt()
  fun little16(i: Int) = at(i) or (at(i + 1) shl 8)
  fun little24(i: Int) = at(i) or (at(i + 1) shl 8) or (at(i + 2) shl 16)
  if (bytes.size < 30) return null
  return when (pictureType(bytes)) {
    PictureType.PNG -> big32(16) to big32(20)
    PictureType.GIF -> little16(6) to little16(8)
    PictureType.WEBP -> when (String(bytes, 12, 4, Charsets.US_ASCII)) {
      "VP8X" -> (little24(24) + 1) to (little24(27) + 1)
      "VP8L" -> {
        val bits = at(21).toLong() or (at(22).toLong() shl 8) or (at(23).toLong() shl 16) or (at(24).toLong() shl 24)
        ((bits and 0x3FFF) + 1).toInt() to (((bits shr 14) and 0x3FFF) + 1).toInt()
      }
      "VP8 " -> (little16(26) and 0x3FFF) to (little16(28) and 0x3FFF)
      else -> null
    }
    PictureType.JPEG -> {
      // The first frame's header (SOF0 to SOF15, but DHT, JPG and DAC) says the size.
      var i = 2
      var size: Pair<Int, Int>? = null
      while (i + 9 < bytes.size && size == null) {
        if (at(i) != 0xFF) return null
        val marker = at(i + 1)
        if (marker == 0xFF) { i++; continue }
        if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) size = big16(i + 7) to big16(i + 5)
        else i += 2 + big16(i + 2)
      }
      size
    }
    else -> null
  }?.takeIf { it.first >= 0 && it.second >= 0 }
}

/** Whether a picture of [width] × [height] may be drawn: see [PICTURE_PIXELS_MAX]. */
fun pixelsAllowed(width: Int, height: Int): Boolean =
  width in 1..PICTURE_SIDE_MAX && height in 1..PICTURE_SIDE_MAX && width.toLong() * height <= PICTURE_PIXELS_MAX
