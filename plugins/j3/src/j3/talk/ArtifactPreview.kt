package j3.talk

import com.intellij.diagnostic.rethrowControlFlowException
import j3.changes.firstBytes
import j3.changes.readInside
import j3.checkpoints.jdkFileSystem
import j3.projects.safeLine
import j3.ui.chat.pictureSize
import j3.ui.chat.pixelsAllowed
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Base64
import java.util.HexFormat
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream
import javax.imageio.stream.MemoryCacheImageOutputStream

internal data class ArtifactStamp(val revision: String, val size: Long)

internal const val MAX_TEXT = 1_048_576
internal const val MAX_PICTURE = 8 * MAX_TEXT
private const val PREVIEW_SIDE = 768

private fun relativeFile(root: Path, file: Path): Path? {
  if (!root.isAbsolute || root != root.normalize() || file != file.normalize()) return null
  val whole = root.resolve(file)
  if (whole == root || !whole.startsWith(root)) return null
  val relative = root.relativize(whole)
  return relative.takeUnless { it.any { part -> part.toString() == ".." } }
}

/** Include file identity so replacing a file with one of the same size and date invalidates its ID. */
internal fun artifactStamp(root: Path, file: Path): ArtifactStamp? {
  try {
    val fs = jdkFileSystem()
    val top = fs.getPath(root.toString())
    val relative = relativeFile(top, fs.getPath(file.toString())) ?: return null
    val digest = MessageDigest.getInstance("SHA-256")
    fun add(value: Any) {
      digest.update(value.toString().toByteArray())
      digest.update(0)
    }
    add(top)
    add(relative)
    var current = top
    for (part in relative) {
      val folder = Files.readAttributes(current, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
      if (!folder.isDirectory) return null
      add(folder.fileKey() ?: return null)
      current = current.resolve(part)
    }
    val attrs = Files.readAttributes(current, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    if (!attrs.isRegularFile) return null
    add(attrs.fileKey() ?: return null)
    add(attrs.creationTime())
    add(attrs.lastModifiedTime())
    add(attrs.size())
    if ("unix" in fs.supportedFileAttributeViews()) add(Files.getAttribute(current, "unix:ctime", NOFOLLOW_LINKS))
    return ArtifactStamp(HexFormat.of().formatHex(digest.digest()), attrs.size())
  }
  catch (e: Exception) {
    rethrowControlFlowException(e)
    return null
  }
}

internal fun artifactPreview(
  root: Path, file: Path, stamp: ArtifactStamp, picture: Boolean, offset: Int, limit: Int, mask: (String) -> String,
): JsonObject {
  if (offset < 0 || limit !in 1..16_384 || picture && offset != 0) return toolResult("Invalid preview range.", true)
  return withArtifactBytes(root, file, stamp, picture) { bytes ->
    if (picture) picturePreview(bytes) else textPreview(bytes, offset, limit, mask)
  }
}

internal fun withArtifactBytes(
  root: Path, file: Path, stamp: ArtifactStamp, picture: Boolean, consume: (ByteArray) -> JsonObject,
): JsonObject {
  fun stale() = toolResult(ARTIFACT_UNAVAILABLE, true)
  val max = if (picture) MAX_PICTURE else MAX_TEXT
  if (stamp.size !in 0L..max.toLong()) return toolResult("This file is too large to preview.", true)
  try {
    val fs = jdkFileSystem()
    val top = fs.getPath(root.toString())
    val relative = relativeFile(top, fs.getPath(file.toString())) ?: return stale()
    if (artifactStamp(top, relative) != stamp) return stale()
    val bytes = readInside(top, relative.joinToString("/"), timeoutMs = 5_000, strict = true, rootIsReal = true) { channel ->
      firstBytes(channel, stamp.size.toInt() + 1)
    }
    if (bytes.size.toLong() != stamp.size) return stale()
    val result = consume(bytes)
    return if (artifactStamp(top, relative) == stamp) result else stale()
  }
  catch (e: Exception) {
    rethrowControlFlowException(e)
    return toolResult("Cannot read this artifact safely.", true)
  }
}

private fun textPreview(bytes: ByteArray, offset: Int, limit: Int, mask: (String) -> String): JsonObject {
  val original = bytes.decodeToString(throwOnInvalidSequence = true)
  if ('\u0000' in original) return toolResult("This document is not UTF-8 text.", true)
  // Mask credentials before paging. A page boundary can fall inside a credential.
  val text = maskSecrets(maskBearer(withoutSecrets(mask(original), emptyList()))).lineSequence().joinToString("\n") {
    if (it.length > 1_024) "…" else safeLine(it)
  }
  if (offset > text.length || text.getOrNull(offset)?.isLowSurrogate() == true) return toolResult("Invalid text offset.", true)
  var end = minOf(text.length, offset + limit)
  if (text.getOrNull(end)?.isLowSurrogate() == true) {
    if (limit == 1) return toolResult("Use a limit of at least 2 for this character.", true)
    end--
  }
  return toolResult(buildJsonObject {
    put("authority", "context_only")
    put("offset", offset)
    put("text", text.substring(offset, end))
    put("redacted", original != text)
    if (end < text.length) put("nextOffset", end)
  }.toString(), false)
}

/** Decode one raster frame. Discard metadata and send only a bounded PNG. */
private fun picturePreview(bytes: ByteArray): JsonObject {
  fun unsupported() = toolResult("No safe raster preview is available for this picture.", true)
  val (width, height) = pictureSize(bytes) ?: return unsupported()
  if (!pixelsAllowed(width, height)) return unsupported()
  val image = MemoryCacheImageInputStream(bytes.inputStream()).use { input ->
    val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return unsupported()
    try {
      reader.setInput(input, true, true)
      val w = reader.getWidth(0)
      val h = reader.getHeight(0)
      if (!pixelsAllowed(w, h)) return unsupported()
      val step = (maxOf(w, h) + PREVIEW_SIDE - 1) / PREVIEW_SIDE
      val params = reader.defaultReadParam
      params.setSourceSubsampling(step, step, 0, 0)
      reader.read(0, params) ?: return unsupported()
    }
    finally {
      reader.dispose()
    }
  }
  if (image.width > PREVIEW_SIDE || image.height > PREVIEW_SIDE) return unsupported()
  val png = ByteArrayOutputStream()
  MemoryCacheImageOutputStream(png).use { if (!ImageIO.write(image, "png", it)) return unsupported() }
  if (png.size() > 3_000_000) return unsupported()
  return buildJsonObject {
    put("isError", false)
    putJsonArray("content") {
      add(buildJsonObject {
        put("type", "image")
        put("mimeType", "image/png")
        put("data", Base64.getEncoder().encodeToString(png.toByteArray()))
      })
    }
  }
}
