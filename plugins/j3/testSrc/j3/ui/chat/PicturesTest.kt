package j3.ui.chat

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.jetbrains.jewel.markdown.InlineMarkdown
import org.jetbrains.jewel.markdown.MarkdownBlock
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections

class PicturesTest {
  private val processor = chatMarkdownProcessor()
  private fun blocks(text: String): List<MarkdownBlock> = parseMessage(text, processor).flatMap { if (it is MarkdownPart.Blocks) it.blocks else emptyList() }

  @TempDir
  lateinit var dir: Path

  private var server: HttpServer? = null

  @AfterEach
  fun stop() {
    server?.stop(0)
  }

  /** A stand-in server on 127.0.0.1 only, for the test: it answers [routes] and keeps the headers of each request. */
  private fun serve(routes: Map<String, Triple<Int, String, ByteArray>>, slow: Set<String> = emptySet(), heard: MutableList<Map<String, List<String>>> = Collections.synchronizedList(ArrayList())): String {
    val made = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    made.createContext("/") { exchange ->
      heard += exchange.requestHeaders.mapKeys { it.key.lowercase() }
      val path = exchange.requestURI.path
      if (path in slow) Thread.sleep(3_000)
      val (code, type, body) = routes[path] ?: Triple(404, "text/plain", "no".toByteArray())
      if (type.startsWith("redirect:")) exchange.responseHeaders.add("Location", type.removePrefix("redirect:"))
      else exchange.responseHeaders.add("Content-Type", type)
      exchange.responseHeaders.add("Set-Cookie", "seen=1")
      exchange.sendResponseHeaders(code, if (code in 300..399) -1 else body.size.toLong())
      if (code !in 300..399) exchange.responseBody.use { it.write(body) }
      exchange.close()
    }
    made.start()
    server = made
    return "http://127.0.0.1:${made.address.port}"
  }

  private val png: ByteArray = java.io.ByteArrayOutputStream().also { out ->
    javax.imageio.ImageIO.write(java.awt.image.BufferedImage(3, 2, java.awt.image.BufferedImage.TYPE_INT_ARGB), "png", out)
  }.toByteArray()

  @Test
  fun externalPreviewNeedsChatAndReadsOnlyAnImage() {
    val folder = dir.resolve("project")
    val file = Files.write(dir.toRealPath().resolve("preview image.png"), png)
    val link = file.toUri().toString()
    assertNull(MarkdownPlace(folder) {}.externalPath(link))
    val chat = MarkdownPlace(folder, reveal = {}) {}
    assertEquals(file, chat.externalPath(link))
    assertNull(chat.externalPath("../preview.png"))
    assertNull(chat.externalPath("file://remote/share.png"))
    assertTrue(png.contentEquals(readExternalPicture(file)))
    assertNull(readExternalPicture(Files.createSymbolicLink(file.resolveSibling("alias.png"), file)))
    Files.writeString(file, "not an image")
    assertNull(readExternalPicture(file))
  }

  @Test
  fun `a picture of the folder is drawn, one of the web asks first, anything else is its words`() {
    val folder = Path.of("/w/proj")
    assertEquals(PictureSource.Web("https://img.shields.io/badge/x.svg", "img.shields.io"), pictureSource("https://IMG.shields.io/badge/x.svg", folder))
    assertEquals(PictureSource.Local(FileTarget("docs/a.png", null)), pictureSource("docs/a.png", folder))
    assertEquals(PictureSource.Local(FileTarget("docs/a.png", null)), pictureSource("file:///w/proj/docs/a.png", folder))
    for (none in listOf("http://example.com/a.png", "data:image/png;base64,AAAA", "javascript:x", "../out.png", "/etc/x.png", "https://user:pw@host/a.png", "https:///nohost.png", "")) {
      assertEquals(PictureSource.None, pictureSource(none, folder), none)
    }
    // With no folder, as in a card that stands for no thread, only a web picture can be asked for.
    assertEquals(PictureSource.None, pictureSource("docs/a.png", null))
  }

  @Test
  fun `a picture that stands in a paragraph is a block of its own, between the words around it`() {
    val all = blocks("Before ![flow](docs/a.png) after.")
    assertEquals(listOf("Paragraph", "PictureBlock", "Paragraph"), all.map { it::class.simpleName })
    assertEquals(PictureBlock("docs/a.png", "flow"), all[1])
    assertEquals(listOf("PictureBlock"), blocks("![](https://e.com/a.png)").map { it::class.simpleName })
    val list = blocks("- see\n\n  ![x](a.png)").single() as MarkdownBlock.ListBlock
    assertTrue(list.children.single().children.any { it is PictureBlock })
    assertTrue(blocks("<img src=\"a.png\" alt=\"t\">").single() is PictureBlock)
  }

  @Test
  fun `a picture inside a link, a heading or a table stays a link that says its words`() {
    val linked = (blocks("[![build](https://e.com/b.svg)](https://e.com)").single() as MarkdownBlock.Paragraph).inlineContent
    assertTrue(linked.none { it is InlineMarkdown.Image }, "$linked")
    val heading = (blocks("# T ![a](a.png)").single() as MarkdownBlock.Heading).inlineContent
    assertTrue(heading.any { it is InlineMarkdown.Link } && heading.none { it is InlineMarkdown.Image }, "$heading")
  }

  @Test
  fun `the kind of a picture is read from its first bytes, not from its name`() {
    assertEquals(PictureType.PNG, pictureType(png))
    assertEquals(PictureType.JPEG, pictureType(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0)))
    assertEquals(PictureType.GIF, pictureType("GIF89a....".toByteArray()))
    assertEquals(PictureType.WEBP, pictureType("RIFF\u0000\u0000\u0000\u0000WEBPVP8 ".toByteArray()))
    assertEquals(PictureType.SVG, pictureType("<?xml version=\"1.0\"?>\n<svg xmlns=\"http://www.w3.org/2000/svg\"/>".toByteArray()))
    assertEquals(PictureType.SVG, pictureType("  <svg width=\"1\"></svg>".toByteArray()))
    assertNull(pictureType("<html><body>no</body></html>".toByteArray()))
    assertNull(pictureType(ByteArray(0)))
  }

  @Test
  fun `issue 49 - an svg is known after a licence comment of more than 1 KiB, up to the bound of its head`() {
    val licence = "<!--\n" + "  Licensed under the terms of the licence; a line of the notice.\n".repeat(40) + "-->\n"
    assertTrue(licence.length > 1024)
    assertEquals(PictureType.SVG, pictureType("<?xml version=\"1.0\"?>\n$licence<svg xmlns=\"http://www.w3.org/2000/svg\"/>".toByteArray()))
    assertEquals(PictureType.SVG, pictureType("$licence<!-- two -->\n<svg/>".toByteArray()))
    // A doctype with entities that runs past 1 KiB.
    val doctype = "<!DOCTYPE svg PUBLIC \"-//W3C//DTD SVG 1.1//EN\" \"http://www.w3.org/Graphics/SVG/1.1/DTD/svg11.dtd\" [\n" +
                  (1..40).joinToString("") { "  <!ENTITY e$it \"entity number $it of the document\">\n" } + "]>\n"
    assertEquals(PictureType.SVG, pictureType("<?xml version=\"1.0\"?>\n$doctype<svg/>".toByteArray()))
    // Still no picture: another document after a long comment, or a comment that never ends within the bound.
    assertNull(pictureType("$licence<html><body>no</body></html>".toByteArray()))
    val endless = "<!--" + "x".repeat(SVG_HEAD_BYTES) + "-->\n<svg/>"
    assertNull(pictureType(endless.toByteArray()))
  }

  @Test
  fun `Codex on 8750b8d - many short comments before svg are passed without running out of stack`() {
    assertEquals(PictureType.SVG, pictureType(("<!---->".repeat(9000) + "<svg/>").toByteArray()))
    assertEquals(PictureType.SVG, pictureType(("<?xml version=\"1.0\"?>" + "<!-- a -->\n".repeat(5000) + "<svg/>").toByteArray()))
    // A comment that is not closed is no picture.
    assertNull(pictureType("<!-- a --><!-- not closed <svg/>".toByteArray()))
  }

  @Test
  fun `Codex on 8750b8d - the head of an svg ends exactly at its bound, also within a letter of more than one byte`() {
    val svg = "<svg/>"
    fun withComment(length: Int) = "<!--" + "x".repeat(length - 7) + "-->" + svg
    // The `<svg` must start within the bound: its last byte in the bound is enough to see `<svg`, one past is not.
    assertEquals(PictureType.SVG, pictureType(withComment(SVG_HEAD_BYTES - 4).toByteArray()))
    assertNull(pictureType(withComment(SVG_HEAD_BYTES - 3).toByteArray()))
    // Letters of three bytes in the comment, and the bound cut through one of them.
    val wide = "<!--" + "€".repeat(SVG_HEAD_BYTES / 3) + "-->" + svg
    assertTrue(wide.toByteArray().size > SVG_HEAD_BYTES)
    assertNull(pictureType(wide.toByteArray()))
    assertEquals(PictureType.SVG, pictureType(("<!--" + "€".repeat(1000) + "-->" + svg).toByteArray()))
  }

  @Test
  fun `a picture of the folder is read only inside it, and only up to the limit`() {
    val folder = Files.createDirectories(dir.resolve("proj"))
    Files.write(folder.resolve("a.png"), png)
    Files.write(dir.resolve("secret.png"), png)
    Files.createSymbolicLink(folder.resolve("link.png"), dir.resolve("secret.png"))
    assertTrue(readLocalPicture(folder, "a.png")!!.contentEquals(png))
    assertNull(readLocalPicture(folder, "link.png"), "a link out of the folder")
    assertNull(readLocalPicture(folder, "../secret.png"))
    assertNull(readLocalPicture(folder, "a.png", maxBytes = 10))
    Files.writeString(folder.resolve("fake.png"), "not a picture")
    assertNull(readLocalPicture(folder, "fake.png"))
  }

  @Test
  fun `only an https address is fetched`() {
    assertTrue(fetchable("https://e.com/a.png", requireHttps = true))
    assertFalse(fetchable("http://e.com/a.png", requireHttps = true))
    assertFalse(fetchable("file:///etc/passwd", requireHttps = false))
    assertFalse(fetchable("ftp://e.com/a.png", requireHttps = false))
  }

  @Test
  fun `a fetch takes a picture, sends no cookie and no referrer, and follows no address but a fetchable one`() = runBlocking {
    val heard = Collections.synchronizedList(ArrayList<Map<String, List<String>>>())
    val base = serve(mapOf("/a.png" to Triple(200, "image/png", png), "/moved" to Triple(302, "redirect:/a.png", ByteArray(0)), "/away" to Triple(302, "redirect:file:///etc/passwd", ByteArray(0))), heard = heard)
    val fetch = PictureFetch(requireHttps = false)
    val first = fetch.fetch("$base/a.png")
    assertTrue(first is Fetched.Picture && first.bytes.contentEquals(png), "$first")
    val second = fetch.fetch("$base/moved")
    assertTrue(second is Fetched.Picture, "$second")
    assertTrue(fetch.fetch("$base/away") is Fetched.Failed)
    assertTrue(heard.size >= 3)
    for (headers in heard) {
      assertFalse(headers.containsKey("cookie"), "$headers")
      assertFalse(headers.containsKey("referer"), "$headers")
    }
  }

  @Test
  fun `a fetch refuses what is no picture, what is too large and what is too slow`() = runBlocking {
    val base = serve(
      mapOf(
        "/page" to Triple(200, "text/html", "<html></html>".toByteArray()),
        "/liar" to Triple(200, "image/png", "<html></html>".toByteArray()),
        "/big" to Triple(200, "image/png", png + ByteArray(5_000)),
        "/slow" to Triple(200, "image/png", png),
        "/gone" to Triple(404, "image/png", png),
      ),
      slow = setOf("/slow"),
    )
    val fetch = PictureFetch(requireHttps = false, maxBytes = 2_000, timeoutMs = 1_000)
    for (path in listOf("/page", "/liar", "/big", "/slow", "/gone")) {
      val got = fetch.fetch("$base$path")
      assertTrue(got is Fetched.Failed, "$path: $got")
    }
    assertTrue(PictureFetch().fetch("$base/a.png") is Fetched.Failed, "plain http in the app")
  }

  @Test
  fun `an svg is drawn without what it refers to outside itself`() {
    val heard = Collections.synchronizedList(ArrayList<Map<String, List<String>>>())
    val base = serve(mapOf("/x.png" to Triple(200, "image/png", png)), heard = heard)
    val svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\" width=\"20\" height=\"10\">" +
              "<script>alert(1)</script><image href=\"$base/x.png\" width=\"10\" height=\"10\"/><image xlink:href=\"$base/x.png\" width=\"10\" height=\"10\"/>" +
              "<rect width=\"20\" height=\"10\" fill=\"red\"/></svg>"
    val drawn = svgPicture(svg.toByteArray())
    assertEquals(20 to 10, drawn!!.width to drawn.height)
    assertTrue(heard.isEmpty(), "the svg asked the server: $heard")
  }

  @Test
  fun `remembered hosts are kept per project, can be removed, and survive a restart`() {
    val file = dir.resolve("picture-hosts.json")
    val hosts = PictureHosts(file)
    hosts.remember("/w/a", "img.shields.io")
    hosts.remember("/w/a", "IMG.SHIELDS.IO")
    hosts.remember("/w/b", "e.com")
    assertEquals(setOf("img.shields.io"), hosts.hosts("/w/a"))
    assertEquals(setOf("e.com"), hosts.hosts("/w/b"))
    assertEquals(emptySet<String>(), hosts.hosts("/w/c"))
    assertEquals(mapOf("/w/a" to listOf("img.shields.io"), "/w/b" to listOf("e.com")), PictureHosts(file).all())
    hosts.forget("/w/a", "img.shields.io")
    assertEquals(mapOf("/w/b" to listOf("e.com")), PictureHosts(file).all())
    // A host that is no host is not kept.
    hosts.remember("/w/a", "evil/../x")
    hosts.remember("/w/a", "")
    assertEquals(emptySet<String>(), hosts.hosts("/w/a"))
    Files.writeString(file, "{ not json")
    assertEquals(emptyMap<String, List<String>>(), PictureHosts(file).all())
  }

  /** [png] with its header saying [width] × [height], its check sum made again. */
  private fun pngSaying(width: Int, height: Int): ByteArray {
    val bytes = png.copyOf()
    java.nio.ByteBuffer.wrap(bytes, 16, 8).putInt(width).putInt(height)
    val crc = java.util.zip.CRC32().apply { update(bytes, 12, 17) }.value.toInt()
    java.nio.ByteBuffer.wrap(bytes, 29, 4).putInt(crc)
    return bytes
  }

  @Test
  fun `a picture whose pixels would not fit is not drawn (Codex on 78392a80ef)`() {
    assertEquals(3 to 2, pictureSize(png))
    assertEquals(100_000 to 100_000, pictureSize(pngSaying(100_000, 100_000)))
    assertTrue(pixelsAllowed(4_000, 3_000))
    assertFalse(pixelsAllowed(100_000, 100_000))
    assertFalse(pixelsAllowed(70_000, 10))
  }

  @Test
  fun `a fetch moves only on the same host, and a broken answer is a failure (Codex on 78392a80ef)`() = runBlocking {
    lateinit var base: String
    val made = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    made.createContext("/") { exchange ->
      when (exchange.requestURI.path) {
        "/elsewhere" -> { exchange.responseHeaders.add("Location", base.replace("127.0.0.1", "localhost") + "/a.png"); exchange.sendResponseHeaders(302, -1) }
        "/cut" -> { exchange.responseHeaders.add("Content-Type", "image/png"); exchange.sendResponseHeaders(200, 10_000); exchange.responseBody.write(png); exchange.responseBody.flush() }
        else -> { exchange.responseHeaders.add("Content-Type", "image/png"); exchange.sendResponseHeaders(200, png.size.toLong()); exchange.responseBody.write(png) }
      }
      exchange.close()
    }
    made.start()
    server = made
    base = "http://127.0.0.1:${made.address.port}"
    val fetch = PictureFetch(requireHttps = false, timeoutMs = 3_000)
    assertTrue(fetch.fetch("$base/a.png") is Fetched.Picture)
    val moved = fetch.fetch("$base/elsewhere")
    assertTrue(moved is Fetched.Failed && "another host" in moved.why, "$moved")
    assertTrue(fetch.fetch("$base/cut") is Fetched.Failed)
  }

  @Test
  fun `the cache of pictures holds its budget, also when it must drop the oldest (Codex on 78392a80ef)`() {
    val cache = SizedCache<String>(maxBytes = 10) { it.length.toLong() }
    cache.put("a", "1234")
    cache.put("b", "1234")
    cache.get("a")
    cache.put("c", "1234")
    assertEquals(null, cache.get("b"))
    assertEquals("1234", cache.get("a"))
    cache.put("huge", "x".repeat(11))
    assertEquals(null, cache.get("huge"))
    assertTrue(cache.held <= 10)
  }

  @Test
  fun `a picture behind a folder that is a link is not read, wherever the link leads (Codex on e2f9414b41)`() {
    val folder = Files.createDirectories(dir.resolve("proj"))
    Files.createDirectories(folder.resolve("real"))
    Files.write(folder.resolve("real/a.png"), png)
    Files.createSymbolicLink(folder.resolve("linked"), folder.resolve("real"))
    assertTrue(readLocalPicture(folder, "real/a.png")!!.contentEquals(png))
    // Each folder on the way is opened from the one above it, and a link is never followed: so no swap can lead out.
    assertNull(readLocalPicture(folder, "linked/a.png"))
  }

  @Test
  fun `a picture of the folder is never read by its path, also where folders cannot be opened one from another (Codex on 3255a8edce)`() {
    val folder = Files.createDirectories(dir.resolve("proj"))
    Files.write(folder.resolve("a.png"), png)
    assertTrue(readLocalPicture(folder, "a.png")!!.contentEquals(png))
    assertNull(readLocalPicture(folder, "a.png", secure = false))
  }
}
