package j3.browser

import java.io.ByteArrayOutputStream
import java.io.IOException
import javax.imageio.ImageIO
import kotlin.math.roundToInt

/** A box in px of the page, from the corner of what is in sight. */
data class Clip(val x: Double, val y: Double, val width: Double, val height: Double)

/**
 * The part in sight of a picture whose corners are [quad] (x and y of each), as the box around them: a turned picture gets its
 * outer box. Null when less than 1 px of it is in the [viewport].
 */
fun pictureClip(quad: List<Double>, viewport: Clip): Clip? {
  if (quad.size != 8 || !quad.all(Double::isFinite)) return null
  val (across, down) = quad.chunked(2).map { it[0] } to quad.chunked(2).map { it[1] }
  val left = maxOf(across.min(), viewport.x)
  val top = maxOf(down.min(), viewport.y)
  val width = minOf(across.max(), viewport.x + viewport.width) - left
  val height = minOf(down.max(), viewport.y + viewport.height) - top
  return if (width < 1 || height < 1) null else Clip(left, top, width, height)
}

/**
 * [clip] cut out of the screenshot [png], which shows all of the [viewport]. The zoom of the page and the scale of the screen
 * are in the width of the screenshot: the engine's own cut takes the zoom for nothing and gives another part of the page.
 */
fun cutPicture(png: ByteArray, clip: Clip, viewport: Clip): ByteArray? {
  val shot = try { ImageIO.read(png.inputStream()) } catch (_: IOException) { null } ?: return null
  val factor = shot.width / viewport.width
  val left = ((clip.x - viewport.x) * factor).roundToInt().coerceIn(0, shot.width - 1)
  val top = ((clip.y - viewport.y) * factor).roundToInt().coerceIn(0, shot.height - 1)
  val width = (clip.width * factor).roundToInt().coerceIn(1, shot.width - left)
  val height = (clip.height * factor).roundToInt().coerceIn(1, shot.height - top)
  return ByteArrayOutputStream().also { ImageIO.write(shot.getSubimage(left, top, width, height), "png", it) }.toByteArray()
}
