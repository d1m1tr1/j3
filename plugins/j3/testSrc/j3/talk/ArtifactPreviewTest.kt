package j3.talk

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import javax.imageio.ImageIO

class ArtifactPreviewTest {
  private fun content(reply: JsonObject): JsonObject {
    assertEquals(JsonPrimitive(false), reply["isError"], reply.toString().take(200))
    return reply.getValue("content").jsonArray.single().jsonObject
  }

  private fun page(reply: JsonObject) =
    Json.parseToJsonElement(content(reply).getValue("text").jsonPrimitive.content).jsonObject

  private fun refused(reply: JsonObject) {
    assertEquals(JsonPrimitive(true), reply["isError"])
  }

  @Test
  fun redactBeforePagingAndPreserveWholeCharacters(@TempDir root: Path) {
    val file = Files.writeString(root.resolve("board.md"), "a📝b\nBearer private-value\nprivate-id")
    val stamp = checkNotNull(artifactStamp(root, file))
    assertEquals(stamp, artifactStamp(root, file.fileName))
    assertEquals(Files.size(file), stamp.size)
    fun read(offset: Int, limit: Int) = artifactPreview(root, file, stamp, false, offset, limit) { it.replace("private-id", "[secret]") }
    val first = page(read(0, 2))
    assertEquals(JsonPrimitive("a"), first["text"])
    assertEquals(JsonPrimitive(1), first["nextOffset"])
    val rest = page(read(1, 100))
    assertTrue(rest.getValue("text").jsonPrimitive.content.startsWith("📝b"))
    assertEquals(JsonPrimitive(true), rest["redacted"])
    assertFalse("private" in rest.toString())
    assertNull(rest["nextOffset"])
    refused(read(1, 1))
    refused(read(2, 10))
    refused(read(-1, 2))
    refused(read(Int.MAX_VALUE, 1))
    refused(read(0, 16_385))
  }

  @Test
  fun rejectTraversalDeletedFilesAndLinksAtAnyDepth(@TempDir home: Path) {
    val root = Files.createDirectory(home.resolve("root"))
    val dir = Files.createDirectory(root.resolve("boards"))
    val file = Files.writeString(dir.resolve("test.md"), "safe")
    val outside = Files.createDirectory(home.resolve("outside"))
    val other = Files.writeString(outside.resolve("test.md"), "private")
    val stamp = checkNotNull(artifactStamp(root, file))
    assertNull(artifactStamp(root, other))
    assertNull(artifactStamp(root, root.resolve("boards/../boards/test.md")))
    assertNull(artifactStamp(root, dir))
    Files.delete(file)
    refused(artifactPreview(root, file, stamp, false, 0, 10) { it })
    Files.createSymbolicLink(file, other)
    assertNull(artifactStamp(root, file))
    Files.delete(file)
    Files.delete(dir)
    Files.createSymbolicLink(dir, outside)
    assertNull(artifactStamp(root, file))
    refused(artifactPreview(root, file, stamp, false, 0, 10) { it })
    assertNull(artifactStamp(dir, file))
  }

  @Test
  fun replacingOrEditingTheFileInvalidatesThePreview(@TempDir root: Path) {
    val file = Files.writeString(root.resolve("board.md"), "abcd")
    val old = checkNotNull(artifactStamp(root, file))
    val time = Files.getLastModifiedTime(file)
    Files.move(file, root.resolve("backup"))
    Files.writeString(file, "efgh")
    Files.setLastModifiedTime(file, time)
    val current = checkNotNull(artifactStamp(root, file))
    assertNotEquals(old, current)
    refused(artifactPreview(root, file, old, false, 0, 10) { it })
    refused(artifactPreview(root, file, current, false, 0, 10) {
      Files.writeString(file, "concurrent edit")
      it
    })
  }

  @Test
  fun refuseInvalidTextAndOversizeInput(@TempDir root: Path) {
    val file = root.resolve("board.md")
    for (bytes in listOf(byteArrayOf(0), byteArrayOf(-1), ByteArray(1_048_577) { 65 })) {
      Files.write(file, bytes)
      refused(artifactPreview(root, file, checkNotNull(artifactStamp(root, file)), false, 0, 20) { it })
    }
  }

  @Test
  fun boundTheRasterAndRejectAnOversizedHeader(@TempDir root: Path) {
    val file = root.resolve("board.png")
    val image = BufferedImage(2_048, 1_024, BufferedImage.TYPE_INT_ARGB)
    Files.newOutputStream(file).use { assertTrue(ImageIO.write(image, "png", it)) }
    fun read() = artifactPreview(root, file, checkNotNull(artifactStamp(root, file)), true, 0, 1_024) { it }
    val result = content(read())
    assertEquals(JsonPrimitive("image"), result["type"])
    assertEquals(JsonPrimitive("image/png"), result["mimeType"])
    val thumbnail = ImageIO.read(Base64.getDecoder().decode(result.getValue("data").jsonPrimitive.content).inputStream())
    assertTrue(thumbnail.width in 1..768 && thumbnail.height in 1..768)
    val bytes = Files.readAllBytes(file)
    bytes[16] = 1
    Files.write(file, bytes)
    refused(read())
    Files.writeString(file, "<svg><image href='https://example.invalid/image'/></svg>")
    refused(read())
  }
}
