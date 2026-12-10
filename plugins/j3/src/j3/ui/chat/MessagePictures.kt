package j3.ui.chat

import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.graphics.toComposeImageBitmap
import j3.agents.Attachment

/*
 * A picture that was sent with a message (spec 2026-12-10, board `Pictures`): the pure rules. Which attachments
 * are pictures, how large each is shown, and at which size it is decoded.
 */

/** A width and a height. */
data class PictureBox(val width: Int, val height: Int)

/** The attachments of a sent message as they are drawn: the [pictures] first, then the [others] by their names. */
data class MessageAttachments(val pictures: List<Attachment>, val others: List<Attachment>)

/** Whether [a] is drawn as a picture under its message: its file is of a kind the picture tab opens. */
fun isMessagePicture(a: Attachment): Boolean {
  // The file is what is read and what the tab opens: the name it has on the disk says its kind.
  // A path that is no path names no file.
  val name = try { java.nio.file.Path.of(a.path).fileName?.toString() } catch (_: java.nio.file.InvalidPathException) { null }
  return name != null && j3.ui.files.isPictureName(name)
}

/** The [attachments] of a sent message in two parts, each in its order. */
fun messageAttachments(attachments: List<Attachment>): MessageAttachments = attachments.partition(::isMessagePicture).let { MessageAttachments(it.first, it.second) }

/**
 * The size a picture of [width] by [height] is shown at under a message with [count] pictures. One picture: at most
 * 240 wide and 160 high. More than one: each at most 240 wide and 120 high. Never larger than the picture, and the
 * shape is kept. Null for a picture with no size.
 */
fun messagePictureSize(width: Int, height: Int, count: Int): PictureBox? {
  if (width <= 0 || height <= 0) return null
  val high = if (count > 1) MESSAGE_PICTURE_HIGH_MANY else MESSAGE_PICTURE_HIGH_ONE
  // The smaller of the two ratios holds the picture in the box. A ratio above one would make it larger than it is.
  val ratio = minOf(1.0, MESSAGE_PICTURE_WIDE.toDouble() / width, high.toDouble() / height)
  return PictureBox(Math.round(width * ratio).toInt().coerceIn(1, MESSAGE_PICTURE_WIDE), Math.round(height * ratio).toInt().coerceIn(1, high))
}

const val MESSAGE_PICTURE_WIDE = 240
const val MESSAGE_PICTURE_HIGH_ONE = 160
const val MESSAGE_PICTURE_HIGH_MANY = 120

/** The size the picture of [width] by [height] is decoded at for [shown] on a screen of [scale]: never above its own size. */
fun messagePicturePixels(shown: PictureBox, scale: Float, width: Int, height: Int): PictureBox {
  // A scale that is no number, or not above zero, counts as one.
  val by = if (scale.isFinite() && scale > 0f) scale else 1f
  return PictureBox(Math.round(shown.width * by).coerceIn(1, width.coerceAtLeast(1)), Math.round(shown.height * by).coerceIn(1, height.coerceAtLeast(1)))
}

/** The accessible name of the picture of the file [name]. */
fun messagePictureName(name: String): String = "Picture $name"

/** The most decoded pictures of sent messages that are kept in memory. */
const val MESSAGE_PICTURES_KEPT = 64

/**
 * The decoded pictures that are kept, by a key: at most [max], and the oldest goes first. The age of a picture is
 * the time it was put. A read does not change it. Any thread can use it.
 */
class PictureStore<V : Any>(max: Int = MESSAGE_PICTURES_KEPT) {
  private val max = max.coerceAtLeast(1)

  // In the order they were put: the first is the oldest.
  private val kept = LinkedHashMap<String, V>()

  val size: Int get() = synchronized(kept) { kept.size }

  fun get(key: String): V? = synchronized(kept) { kept[key] }

  /** Keeps [value] for [key] as the youngest. A value that was there for [key] goes. */
  fun put(key: String, value: V) {
    synchronized(kept) {
      kept.remove(key)
      kept[key] = value
      val oldest = kept.keys.iterator()
      while (kept.size > max && oldest.hasNext()) {
        oldest.next()
        oldest.remove()
      }
    }
  }
}

/** A picture of a sent message, decoded: the [image] at the pixels it is drawn at, and the size it is [shown] at. */
class MessagePicture(val image: java.awt.image.BufferedImage, val shown: PictureBox)

/** The key a decoded picture is kept by: the [path] of its file, whether it is one of several ([count]), and the [scale] of the screen. */
fun messagePictureKey(path: String, count: Int, scale: Float): String = "${if (count > 1) "many" else "one"}|$scale|$path"

/**
 * [bytes] as the picture of a message with [count] pictures, on a screen of [scale]; null when they are no picture
 * j3 draws. The picture is read at a part of its points and made as small as it is shown. Off the UI thread.
 */
fun decodeMessagePicture(bytes: ByteArray, count: Int, scale: Float): MessagePicture? = try {
  when (pictureType(bytes)) {
    null -> null
    // A drawing has no points to leave out: it is drawn at its own size, and made small.
    PictureType.SVG -> svgPicture(bytes)?.let { drawn -> fitted(drawn, drawn.width, drawn.height, count, scale) }
    else -> {
      // The size is read from the head first: a picture too large is not decoded at all.
      val size = pictureSize(bytes)
      if (size == null || !pixelsAllowed(size.first, size.second)) null
      else {
        val pixels = messagePictureSize(size.first, size.second, count)?.let { messagePicturePixels(it, scale, size.first, size.second) }
        pixels?.let { sampled(bytes, size.first, size.second, it) }?.let { fitted(it, size.first, size.second, count, scale) }
      }
    }
  }
}
catch (_: Exception) {
  // Whatever the read fails with, the name of the file stays: a message never breaks on a picture.
  null
}

/** [read], the picture of [width] by [height] or a part of its points, at the pixels it is drawn at. */
private fun fitted(read: java.awt.image.BufferedImage, width: Int, height: Int, count: Int, scale: Float): MessagePicture? {
  val shown = messagePictureSize(width, height, count) ?: return null
  val pixels = messagePicturePixels(shown, scale, width, height)
  if (read.width == pixels.width && read.height == pixels.height) return MessagePicture(read, shown)
  val small = java.awt.image.BufferedImage(pixels.width, pixels.height, java.awt.image.BufferedImage.TYPE_INT_ARGB)
  val graphics = small.createGraphics()
  try {
    graphics.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
    graphics.drawImage(read, 0, 0, pixels.width, pixels.height, null)
  }
  finally {
    graphics.dispose()
  }
  return MessagePicture(small, shown)
}

/**
 * The raster picture in [bytes], of [width] by [height], read at as few of its points as still fill [pixels]
 * ([thumbnailSampling]). A kind that only the drawing library reads (WebP) is read whole: its size is in the limit.
 */
private fun sampled(bytes: ByteArray, width: Int, height: Int, pixels: PictureBox): java.awt.image.BufferedImage? {
  // The bytes are in memory: no file is written for the read.
  val read = javax.imageio.stream.MemoryCacheImageInputStream(bytes.inputStream()).use { input ->
    val readers = javax.imageio.ImageIO.getImageReaders(input)
    if (!readers.hasNext()) return@use null
    val reader = readers.next()
    try {
      reader.input = input
      val sampling = thumbnailSampling(width, height, pixels.width, pixels.height) ?: return null
      reader.read(0, reader.defaultReadParam.apply { setSourceSubsampling(sampling, sampling, 0, 0) })
    }
    finally {
      reader.dispose()
    }
  }
  return read ?: org.jetbrains.skia.Image.makeFromEncoded(bytes).use { it.toComposeImageBitmap().toAwtImage() }
}

/**
 * The picture of the file [path]: read as the picture tab reads it, through no link and at most [maxBytes], and
 * decoded by [decodeMessagePicture]. Null for a file that is gone, too large, behind a link, or no picture. Off the UI thread.
 */
fun loadMessagePicture(
  path: String, count: Int, scale: Float, roots: List<java.nio.file.Path> = j3.ui.files.trustedRoots(), maxBytes: Int = PICTURE_MAX_BYTES,
): MessagePicture? {
  if (path.isEmpty()) return null
  val file = try { java.nio.file.Path.of(path) } catch (_: java.nio.file.InvalidPathException) { return null }
  val bytes = j3.ui.files.readPictureFile(file, maxBytes, roots) ?: return null
  return decodeMessagePicture(bytes, count, scale)
}
