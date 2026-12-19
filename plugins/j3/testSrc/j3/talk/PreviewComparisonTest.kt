package j3.talk

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.Base64
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageOutputStream

class PreviewComparisonTest {
  private fun png(width: Int = 3, height: Int = 2, draw: BufferedImage.() -> Unit = {}): ByteArray {
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB).apply(draw)
    val out = ByteArrayOutputStream()
    MemoryCacheImageOutputStream(out).use { check(ImageIO.write(image, "png", it)) }
    return out.toByteArray()
  }

  private fun compare(
    before: ByteArray, after: ByteArray, mismatches: List<String> = emptyList(), unverified: List<String> = emptyList(),
  ): Pair<JsonObject, BufferedImage> {
    val reply = comparePictures(before, after, mismatches, unverified) { true }
    assertEquals(JsonPrimitive(false), reply["isError"])
    val content = reply.getValue("content").jsonArray
    assertEquals(2, content.size)
    assertEquals(JsonPrimitive("text"), content.first().jsonObject["type"])
    val summary = Json.parseToJsonElement(content.first().jsonObject.getValue("text").jsonPrimitive.content).jsonObject
    val picture = content.last().jsonObject
    assertEquals(JsonPrimitive("image"), picture["type"])
    assertEquals(JsonPrimitive("image/png"), picture["mimeType"])
    val bytes = Base64.getDecoder().decode(picture.getValue("data").jsonPrimitive.content)
    assertTrue(bytes.size <= 3_000_000)
    return summary to ImageIO.read(bytes.inputStream())
  }

  @Test
  fun countChangesAndPreserveTheOrderOfTheFrames() {
    val before = png { setRGB(1, 0, 0xff112233.toInt()) }
    val after = png {
      setRGB(1, 0, 0xfe112233.toInt())
      setRGB(2, 1, 0xff445566.toInt())
    }
    val (summary, preview) = compare(before, after)
    assertEquals(JsonPrimitive("changed"), summary["status"])
    assertEquals(JsonPrimitive(2), summary["changed_pixels"])
    assertEquals(JsonPrimitive(6), summary["total_pixels"])
    assertEquals(Json.parseToJsonElement("""{"x":1,"y":0,"width":2,"height":2}"""), summary["bounds"])
    assertEquals(6, preview.width)
    assertEquals(2, preview.height)
    assertEquals(0xff112233.toInt(), preview.getRGB(1, 0))
    assertEquals(0xfe112233.toInt(), preview.getRGB(4, 0))
    assertEquals(0xff445566.toInt(), preview.getRGB(5, 1))
  }

  @Test
  fun missingMetadataIsExplicitAndIdenticalFramesHaveNoBounds() {
    val source = png()
    val (summary, _) = compare(source, source, unverified = listOf("theme", "scale"))
    assertEquals(JsonPrimitive("identical"), summary["status"])
    assertEquals(JsonPrimitive(0), summary["changed_pixels"])
    assertEquals(Json.parseToJsonElement("""["theme","scale"]"""), summary["unverified"])
    assertFalse("bounds" in summary)
  }

  @Test
  fun differentThemeOrScaleStopsPixelComparisonEvenWhenTheImagesMatch() {
    val source = png()
    for (field in listOf("theme", "scale")) {
      val (summary, _) = compare(source, source, listOf(field))
      assertEquals(JsonPrimitive("incompatible"), summary["status"])
      assertEquals(JsonPrimitive(field), summary.getValue("mismatches").jsonArray.single())
      assertFalse("changed_pixels" in summary)
      assertFalse("total_pixels" in summary)
      assertFalse("bounds" in summary)
    }
  }

  @Test
  fun listAllMismatchesAndUseOneScaleForBothImages() {
    val (summary, preview) = compare(png(1200, 100), png(600, 300), listOf("theme"))
    assertEquals(JsonPrimitive("incompatible"), summary["status"])
    assertEquals(Json.parseToJsonElement("""{"width":1200,"height":100}"""), summary["before"])
    assertEquals(Json.parseToJsonElement("""{"width":600,"height":300}"""), summary["after"])
    assertEquals(Json.parseToJsonElement("""["theme","width","height"]"""), summary["mismatches"])
    assertFalse("changed_pixels" in summary)
    assertEquals(900, preview.width)
    assertEquals(150, preview.height)
  }

  @Test
  fun countOneOriginalPixelAtTheFarEdgeBeforeScaling() {
    val (summary, preview) = compare(png(900, 900), png(900, 900) { setRGB(899, 899, -1) })
    assertEquals(JsonPrimitive(1), summary["changed_pixels"])
    assertEquals(JsonPrimitive(810000), summary["total_pixels"])
    assertEquals(Json.parseToJsonElement("""{"x":899,"y":899,"width":1,"height":1}"""), summary["bounds"])
    assertEquals(1200, preview.width)
    assertEquals(600, preview.height)
  }

  @Test
  fun refuseCorruptAndOversizedPictures() {
    val source = png()
    val tooManyPixels = source.copyOf().also { ByteBuffer.wrap(it).putInt(16, 2048).putInt(20, 2049) }
    for (bad in listOf("text".toByteArray(), source.copyOf(40), tooManyPixels, source.copyOf(8 * 1024 * 1024 + 1))) {
      val reply = comparePictures(source, bad, emptyList(), emptyList()) { true }
      assertEquals(JsonPrimitive(true), reply["isError"])
      assertEquals(1, reply.getValue("content").jsonArray.size)
    }
  }

  @Test
  fun discardResultsWhenAccessExpiresDuringTheComparison() {
    val source = png(8, 1024)
    var checks = 0
    val reply = comparePictures(source, source, emptyList(), emptyList()) { ++checks < 5 }
    assertEquals(JsonPrimitive(true), reply["isError"])
    assertEquals(JsonPrimitive(ARTIFACT_UNAVAILABLE), reply.getValue("content").jsonArray.single().jsonObject["text"])
  }
}
