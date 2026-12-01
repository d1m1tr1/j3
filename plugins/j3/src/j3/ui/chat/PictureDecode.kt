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
 * Drawn by j3 without scripts and without anything it refers to outside itself: no file and no address is read.
 */
fun svgPicture(bytes: ByteArray, scale: Float = 1f): BufferedImage? = try {
  val context = LoaderContext.builder().externalResourcePolicy(ResourcePolicy.DENY_EXTERNAL).build()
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
      val image = org.jetbrains.skia.Image.makeFromEncoded(bytes)
      Picture(image.toComposeImageBitmap(), image.width, image.height, type, bytes.size)
    }
  }
  catch (e: Exception) {
    null
  }
}
