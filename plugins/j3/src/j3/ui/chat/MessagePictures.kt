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
fun messagePictureSize(width: Int, height: Int, count: Int): PictureBox? = messagePictureSize(width.toDouble(), height.toDouble(), count)

/** [messagePictureSize] for a picture whose sides are no whole numbers, as a drawing can say them. */
fun messagePictureSize(width: Double, height: Double, count: Int): PictureBox? {
  if (!width.isFinite() || !height.isFinite() || width <= 0.0 || height <= 0.0) return null
  val high = if (count > 1) MESSAGE_PICTURE_HIGH_MANY else MESSAGE_PICTURE_HIGH_ONE
  // The smaller of the two ratios holds the picture in the box. A ratio above one would make it larger than it is.
  val ratio = minOf(1.0, MESSAGE_PICTURE_WIDE / width, high / height)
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

  /** Takes the value of [key] out. */
  fun remove(key: String) {
    synchronized(kept) { kept.remove(key) }
  }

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
    PictureType.SVG -> svgFitted(bytes, count, scale)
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

private const val SVG_SCALE_MAX = 4f

/**
 * The SVG in [bytes] drawn at the pixels it is shown at, and at no larger size: its shape is the shape it says. A
 * drawing has no points of its own, so the scale of the screen counts in full. Nothing it refers to is read, as in [svgPicture].
 */
private fun svgFitted(bytes: ByteArray, count: Int, scale: Float): MessagePicture? {
  val context = com.github.weisj.jsvg.parser.LoaderContext.builder().externalResourcePolicy(com.github.weisj.jsvg.parser.resources.ResourcePolicy.DENY_ALL).build()
  val document = com.github.weisj.jsvg.parser.SVGLoader().load(bytes.inputStream(), null, context) ?: return null
  val size = document.size()
  // 300 by 150 when it says no size, as [svgPicture] has it.
  val width = size.width.takeIf { it.isFinite() && it > 0f } ?: 300f
  val height = size.height.takeIf { it.isFinite() && it > 0f } ?: 150f
  val shown = messagePictureSize(width.toDouble(), height.toDouble(), count) ?: return null
  // No screen has more than a few pixels a unit: a scale above [SVG_SCALE_MAX] makes no larger picture.
  val pixels = messagePicturePixels(shown, scale.coerceAtMost(SVG_SCALE_MAX), Int.MAX_VALUE, Int.MAX_VALUE)
  val image = java.awt.image.BufferedImage(pixels.width, pixels.height, java.awt.image.BufferedImage.TYPE_INT_ARGB)
  val graphics = image.createGraphics()
  try {
    graphics.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
    graphics.scale(pixels.width / width.toDouble(), pixels.height / height.toDouble())
    document.render(null as java.awt.Component?, graphics, null)
  }
  finally {
    graphics.dispose()
  }
  return MessagePicture(image, shown)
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

/** What a file was when its picture was read: its size in [bytes], the time it was last [changed] in nanoseconds, and which [file] of the disk it is, when the system says so. */
data class PictureStamp(val bytes: Long, val changed: Long, val file: String?)

/** The stamp of the file [path] as the disk has it now; null for a file that is gone, a link, a folder, or no path. Off the UI thread. */
fun messagePictureStamp(path: String): PictureStamp? = try {
  if (path.isEmpty()) null
  else {
    // The file itself is looked at, not what a link leads to.
    val facts = java.nio.file.Files.readAttributes(java.nio.file.Path.of(path), java.nio.file.attribute.BasicFileAttributes::class.java, java.nio.file.LinkOption.NOFOLLOW_LINKS)
    if (facts.isRegularFile) PictureStamp(facts.size(), facts.lastModifiedTime().to(java.util.concurrent.TimeUnit.NANOSECONDS), facts.fileKey()?.toString()) else null
  }
}
catch (_: java.io.IOException) {
  null
}
catch (_: RuntimeException) {
  // No path, or a look that is not allowed: j3 does not know the file, and shows its name.
  null
}

/** Whether the picture that was read at [kept] is still the picture of a file that is [now]. */
fun keptPictureGood(kept: PictureStamp?, now: PictureStamp?): Boolean = kept != null && kept == now

/**
 * A read of a file with the stamp the file had before it and after it: [read] is kept only when [stamp] says the
 * same both times. A file that changed while it was read is read once more. Null for a file with no stamp, a read
 * that gives nothing, and a file that keeps changing.
 */
fun <T : Any> steadyRead(stamp: () -> PictureStamp?, read: () -> T?): Pair<T, PictureStamp>? {
  var before = stamp() ?: return null
  repeat(2) {
    val value = read()
    val after = stamp() ?: return null
    if (after == before) return value?.let { it to after }
    before = after
  }
  return null
}
