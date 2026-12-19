package j3.talk

import com.intellij.diagnostic.rethrowControlFlowException
import j3.ui.chat.pictureSize
import j3.ui.chat.pixelsAllowed
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.awt.AlphaComposite
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Base64
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream
import javax.imageio.stream.MemoryCacheImageOutputStream
import kotlin.math.roundToInt

private const val MAX_CAPTURE_PIXELS = 4_194_304
private const val PANEL_SIDE = 600

/** Compare the first frames in 8-bit ARGB. Apply a common scale only to the output image. */
internal fun comparePictures(
  before: ByteArray, after: ByteArray, mismatches: List<String>, unverified: List<String>, current: () -> Boolean,
): JsonObject {
  fun stale() = toolResult(ARTIFACT_UNAVAILABLE, true)
  fun unsupported() = toolResult("Use two readable raster pictures of at most 8 MiB and 4,194,304 pixels each.", true)
  try {
    if (!current()) return stale()
    val left = captureFrame(before) ?: return unsupported()
    if (!current()) return stale()
    val right = captureFrame(after) ?: return unsupported()
    val differences = buildList {
      addAll(mismatches)
      if (left.width != right.width) add("width")
      if (left.height != right.height) add("height")
    }
    val pixels = if (differences.isEmpty()) countChanges(left, right, current) ?: return stale() else null
    if (!current()) return stale()
    val summary = buildJsonObject {
      put("before", left.dimensions())
      put("after", right.dimensions())
      putJsonArray("mismatches") { differences.forEach { add(it) } }
      putJsonArray("unverified") { unverified.forEach { add(it) } }
      put("status", when (pixels?.count) {
        null -> "incompatible"
        0 -> "identical"
        else -> "changed"
      })
      if (pixels != null) {
        put("changed_pixels", pixels.count)
        put("total_pixels", left.width * left.height)
        if (pixels.count > 0) putJsonObject("bounds") {
          put("x", pixels.minX)
          put("y", pixels.minY)
          put("width", pixels.maxX - pixels.minX + 1)
          put("height", pixels.maxY - pixels.minY + 1)
        }
      }
    }
    val image = sideBySide(left, right) ?: return unsupported()
    if (!current()) return stale()
    return buildJsonObject {
      put("isError", false)
      putJsonArray("content") {
        addJsonObject {
          put("type", "text")
          put("text", summary.toString())
        }
        addJsonObject {
          put("type", "image")
          put("mimeType", "image/png")
          put("data", image)
        }
      }
    }
  }
  catch (e: Exception) {
    rethrowControlFlowException(e)
    return unsupported()
  }
}

private fun BufferedImage.dimensions() = buildJsonObject {
  put("width", width)
  put("height", height)
}

private fun captureFrame(bytes: ByteArray): BufferedImage? {
  if (bytes.size > 8 * 1024 * 1024) return null
  val (width, height) = pictureSize(bytes) ?: return null
  if (!pixelsAllowed(width, height) || width * height > MAX_CAPTURE_PIXELS) return null
  return MemoryCacheImageInputStream(bytes.inputStream()).use { input ->
    val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return null
    try {
      reader.setInput(input, true, true)
      if (reader.getWidth(0) != width || reader.getHeight(0) != height) return null
      reader.read(0)?.takeIf { it.width == width && it.height == height }
    }
    finally {
      reader.dispose()
    }
  }
}

private class PixelChanges {
  var count = 0
  var minX = Int.MAX_VALUE
  var maxX = 0
  var minY = Int.MAX_VALUE
  var maxY = 0
}

private fun countChanges(left: BufferedImage, right: BufferedImage, current: () -> Boolean): PixelChanges? {
  val changes = PixelChanges()
  val a = IntArray(left.width)
  val b = IntArray(left.width)
  for (y in 0 until left.height) {
    if (y % 64 == 0 && !current()) return null
    left.getRGB(0, y, a.size, 1, a, 0, a.size)
    right.getRGB(0, y, b.size, 1, b, 0, b.size)
    if (a.contentEquals(b)) continue
    changes.minY = minOf(changes.minY, y)
    changes.maxY = y
    for (x in a.indices) {
      if (a[x] == b[x]) continue
      changes.count++
      changes.minX = minOf(changes.minX, x)
      changes.maxX = maxOf(changes.maxX, x)
    }
  }
  return changes
}

private fun sideBySide(left: BufferedImage, right: BufferedImage): String? {
  val height = maxOf(left.height, right.height)
  val scale = PANEL_SIDE.toDouble() / maxOf(PANEL_SIDE, height, left.width, right.width)
  fun scaled(n: Int) = (n * scale).roundToInt().coerceAtLeast(1)
  val split = scaled(left.width)
  val preview = BufferedImage(split + scaled(right.width), scaled(height), BufferedImage.TYPE_INT_ARGB)
  val graphics = preview.createGraphics()
  try {
    graphics.composite = AlphaComposite.Src
    graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
    graphics.drawImage(left, 0, 0, split, scaled(left.height), null)
    graphics.drawImage(right, split, 0, scaled(right.width), scaled(right.height), null)
  }
  finally {
    graphics.dispose()
  }
  val png = ByteArrayOutputStream()
  MemoryCacheImageOutputStream(png).use { if (!ImageIO.write(preview, "png", it)) return null }
  if (png.size() > 3_000_000) return null
  return Base64.getEncoder().encodeToString(png.toByteArray())
}
