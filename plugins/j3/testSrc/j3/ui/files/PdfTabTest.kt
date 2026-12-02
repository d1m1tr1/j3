package j3.ui.files

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.geom.Rectangle2D
import java.nio.file.Files
import java.nio.file.Path

/** M.4, board `Viewers` (2): a PDF in its own tab. */
class PdfTabTest {
  @Test
  fun `the PDFs j3 opens in its own tab`() {
    for (name in listOf("a.pdf", "B.PDF", "spec.v2.pdf")) assertTrue(isPdfName(name), name)
    for (name in listOf("pdf", ".pdf", "a.pdf.md", "a.png", "a.pdfx")) assertFalse(isPdfName(name), name)
  }

  @Test
  fun `the bar says the page and the count`() {
    assertEquals("Page 2 of 14", pdfPageLine(2, 14))
    assertEquals("Page 1 of 1", pdfPageLine(1, 1))
  }

  @Test
  fun `Fit width fits the widest page in the pane, and the zoom stays between its ends`() {
    // A letter page (612 pt) in a pane of 632 px with 10 px on each side: 100 %.
    assertEquals(100, fitWidthPercent(612f, 632))
    assertEquals(50, fitWidthPercent(1200f, 620))
    // Never past the ends of the zoom.
    assertEquals(PDF_MAX_PERCENT, fitWidthPercent(10f, 5000))
    assertEquals(PDF_MIN_PERCENT, fitWidthPercent(100000f, 300))
    assertEquals(PDF_MAX_PERCENT, pdfZoomStep(PDF_MAX_PERCENT, up = true))
    assertEquals(125, pdfZoomStep(100, up = true))
    assertEquals(75, pdfZoomStep(100, up = false))
  }

  @Test
  fun `a page is drawn at most at the cap of pixels, and the tab says when the cap holds`() {
    // A letter page at 100 % on a screen of scale 2: 1224 × 1584 pixels, under the cap.
    assertEquals(2.0, pdfRenderScale(612f, 792f, 100, 2.0), 1e-9)
    // At 400 % on scale 2 it would be 4896 × 6336: the scale is lowered to keep under the cap.
    val capped = pdfRenderScale(612f, 792f, 400, 2.0)
    assertTrue(capped < 8.0)
    assertTrue(612 * capped * 792 * capped <= PDF_MAX_PAGE_PIXELS + 1)
    assertNull(pdfCapLine(pages = 14, detailLowered = false))
    assertEquals("Only the first $PDF_MAX_PAGES of 1200 pages are shown.", pdfCapLine(pages = 1200, detailLowered = false))
    assertEquals("Pages are drawn with less detail at this zoom, to keep memory low.", pdfCapLine(pages = 14, detailLowered = true))
    assertEquals(PDF_MAX_PAGES, pdfShownPages(1200))
    assertEquals(14, pdfShownPages(14))
  }

  @Test
  fun `the drawn pages kept in memory stay under their cap, the oldest go first`() {
    val cache = PdfPageCache(maxBytes = 3 * 100 * 100 * 4L)
    fun image() = java.awt.image.BufferedImage(100, 100, java.awt.image.BufferedImage.TYPE_INT_RGB)
    cache.put(0, image())
    cache.put(1, image())
    cache.put(2, image())
    cache.get(0)
    cache.put(3, image())
    // Page 1 was the one looked at least lately.
    assertNull(cache.get(1))
    assertTrue(cache.get(0) != null && cache.get(2) != null && cache.get(3) != null)
    assertTrue(cache.bytes() <= 3 * 100 * 100 * 4L)
    // A page larger than the whole cap is not kept.
    cache.put(4, java.awt.image.BufferedImage(400, 400, java.awt.image.BufferedImage.TYPE_INT_RGB))
    assertNull(cache.get(4))
  }

  @Test
  fun `find goes over the pages, small and capital letters alike`() {
    val hits = pdfFind(listOf("The paste flow", "no match here", "Paste, then PASTE"), "paste")
    assertEquals(listOf(PdfHit(0, 4, 9), PdfHit(2, 0, 5), PdfHit(2, 12, 17)), hits)
    assertEquals(emptyList<PdfHit>(), pdfFind(listOf("abc"), ""))
    assertEquals(emptyList<PdfHit>(), pdfFind(listOf("abc"), "   "))
  }

  @Test
  fun `a drag over a page selects the letters between its two ends`() {
    // "ab cd" on one line, each letter 10 pt wide; the space has no box of its own here.
    val boxes = listOf(box(0f), box(10f), null, box(30f), box(40f))
    val text = PdfPageText("ab cd", boxes)
    assertEquals("b cd", text.selected(java.awt.geom.Point2D.Float(12f, 5f), java.awt.geom.Point2D.Float(48f, 5f)))
    // Backwards is the same passage.
    assertEquals("b cd", text.selected(java.awt.geom.Point2D.Float(48f, 5f), java.awt.geom.Point2D.Float(12f, 5f)))
    assertEquals("", PdfPageText("", emptyList()).selected(java.awt.geom.Point2D.Float(0f, 0f), java.awt.geom.Point2D.Float(5f, 5f)))
  }

  @Test
  fun `a PDF is read only from the file itself, never through a link, and never past the cap`(@TempDir dir: Path) {
    val dir = dir.toRealPath()
    val outside = Files.write(dir.resolve("outside.pdf"), byteArrayOf(1, 2, 3))
    val folder = Files.createDirectories(dir.resolve("thread"))
    val link = Files.createSymbolicLink(folder.resolve("spec.pdf"), outside)
    assertEquals(PdfRead.Unread, readPdfFile(link, 100))
    val linked = Files.createSymbolicLink(dir.resolve("via"), folder)
    Files.write(folder.resolve("own.pdf"), byteArrayOf(4, 5))
    assertEquals(PdfRead.Unread, readPdfFile(linked.resolve("own.pdf"), 100))
    assertEquals(listOf<Byte>(4, 5), (readPdfFile(folder.resolve("own.pdf"), 100) as PdfRead.Bytes).bytes.toList())
    assertEquals(PdfRead.TooLarge, readPdfFile(folder.resolve("own.pdf"), 1))
    assertEquals(PdfRead.Unread, readPdfFile(folder.resolve("missing.pdf"), 100))
  }

  @Test
  fun `a PDF opens with its pages, their sizes and their text`() {
    val opened = openPdf(samplePdf(pages = 3), "spec.pdf")
    val document = (opened as PdfOpened.Open).document
    try {
      assertEquals(3, document.pageCount)
      assertEquals(612f, document.pageSize(0).width, 0.5f)
      assertEquals(792f, document.pageSize(0).height, 0.5f)
      val text = document.text(1)
      assertTrue(text.text.contains("Page 2"), text.text)
      assertEquals(text.text.length, text.boxes.size)
      val image = document.render(0, 1.0)
      assertEquals(612, image.width)
      assertEquals(792, image.height)
      // Something is drawn on the white page: the words are dark.
      var dark = 0
      for (y in 0 until image.height step 2) for (x in 0 until image.width step 2) if ((image.getRGB(x, y) and 0xFF) < 128) dark++
      assertTrue(dark > 50, "dark pixels: $dark")
    }
    finally {
      document.close()
    }
  }

  @Test
  fun `a locked or broken PDF gets a plain sentence`() {
    assertEquals("spec.pdf is locked with a password, so j3 cannot show it.", (openPdf(samplePdf(pages = 1, password = "secret"), "spec.pdf") as PdfOpened.Problem).words)
    assertEquals("spec.pdf is no PDF j3 can read.", (openPdf("not a pdf at all".toByteArray(), "spec.pdf") as PdfOpened.Problem).words)
    assertEquals("spec.pdf is no PDF j3 can read.", (openPdf("%PDF-1.7\n1 0 obj << /Type /Catalog >> broken".toByteArray(), "spec.pdf") as PdfOpened.Problem).words)
    // A cut file is mended as far as the library can: it opens or it gets its sentence, and nothing is thrown.
    val whole = samplePdf(pages = 2)
    when (val cut = openPdf(whole.copyOf(whole.size / 3), "spec.pdf")) {
      is PdfOpened.Open -> cut.document.close()
      is PdfOpened.Problem -> assertTrue(cut.words.startsWith("spec.pdf "), cut.words)
    }
    assertEquals("spec.pdf cannot be read.", pdfReadWords("spec.pdf", PdfRead.Unread))
    assertEquals("spec.pdf is larger than 64 MB, so j3 does not open it.", pdfReadWords("spec.pdf", PdfRead.TooLarge))
  }

  @Test
  fun `only the reader of PDFs names the library, so it is loaded when a PDF tab opens and not at start`() {
    for (type in listOf(PdfFileEditorProvider::class.java, PdfFileEditor::class.java, PdfTabPanel::class.java, Class.forName("j3.ui.files.PdfTabKt"))) {
      val name = type.name.replace('.', '/') + ".class"
      val bytes = type.classLoader.getResourceAsStream(name)!!.use { it.readAllBytes() }
      assertFalse(String(bytes, Charsets.ISO_8859_1).contains("org/apache/pdfbox"), type.name)
    }
  }

  @Test
  fun `the library keeps what it learns of the fonts in the j3 home, before any PDF is made or opened`() {
    System.clearProperty("pdfbox.fontcache")
    samplePdf(pages = 1)
    val folder = System.getProperty("pdfbox.fontcache")
    org.junit.jupiter.api.Assertions.assertNotNull(folder)
    assertTrue(Path.of(folder).startsWith(j3.J3Paths.home()), folder)
    assertTrue(Files.isDirectory(Path.of(folder)), folder)
  }

  @Test
  fun `Codex on 6ac4dab9c7 - the width a page is asked at is the width the library draws, so a drawn page is not asked again`() {
    val document = (openPdf(samplePdf(pages = 1), "spec.pdf") as PdfOpened.Open).document
    try {
      for (scale in listOf(0.33, 0.5, 0.67, 1.25, 2.0)) assertEquals(pdfPixelWidth(612f, scale), document.render(0, scale).width, "scale $scale")
      // The library never draws past the cap of pixels, whatever it is asked.
      val large = document.render(0, 50.0)
      assertTrue(large.width.toLong() * large.height <= PDF_MAX_PAGE_PIXELS, "${large.width} x ${large.height}")
    }
    finally {
      document.close()
    }
  }

  @Test
  fun `Codex on 6ac4dab9c7 - the sizes of the pages are read on the reader, and a page of no sane size gets one`() {
    val document = (openPdf(samplePdf(pages = 3), "spec.pdf") as PdfOpened.Open).document
    try {
      val layout = document.layout()
      assertEquals(3, layout.count)
      assertEquals(listOf(PdfSize(612f, 792f)), layout.sizes.distinct())
    }
    finally {
      document.close()
    }
    assertEquals(PdfSize(PDF_MAX_PAGE_POINTS, 1f), pdfSaneSize(1e9f, 0.001f))
    assertEquals(PdfSize(612f, 792f), pdfSaneSize(Float.NaN, -3f))
  }

  @Test
  fun `Codex on 6ac4dab9c7 - a small picture of a page stays small, also for a long thin page`() {
    val screen = 2.0
    assertEquals(46 * 2.0 / 612, pdfThumbScale(612f, 792f, screen), 1e-9)
    val thin = pdfThumbScale(10f, 14400f, screen)
    assertTrue(10 * thin * 14400 * thin <= PDF_MAX_THUMB_PIXELS + 1)
  }

  @Test
  fun `Codex on 6ac4dab9c7 - find keeps to its budgets of letters and passages`() {
    val document = (openPdf(samplePdf(pages = 2), "spec.pdf") as PdfOpened.Open).document
    try {
      val cut = document.text(0, maxLetters = 10)
      assertEquals(10, cut.text.length)
      assertTrue(cut.cut)
      assertFalse(document.text(0).cut)
    }
    finally {
      document.close()
    }
    val hits = pdfFind(listOf("a".repeat(50)), "a", maxHits = 7)
    assertEquals(7, hits.size)
  }

  @Test
  fun `Codex on 6ac4dab9c7 - the font list goes to a folder that can be written, never to the user's own`(@TempDir dir: Path) {
    val home = dir.resolve("home")
    val expected = home.resolve("cache").resolve("pdfbox")
    assertEquals(expected, pdfFontCacheFolder(dir.resolve("missing").toString()) { home })
    assertEquals(expected, pdfFontCacheFolder(null) { home })
    assertTrue(Files.isDirectory(expected))
    val own = Files.createDirectories(dir.resolve("own"))
    assertEquals(own, pdfFontCacheFolder(own.toString()) { home })
    val locked = Files.createDirectories(dir.resolve("locked"))
    locked.toFile().setWritable(false)
    try {
      assertEquals(expected, pdfFontCacheFolder(locked.toString()) { home })
    }
    finally {
      locked.toFile().setWritable(true)
    }
  }

  @Test
  fun `Codex on 6ac4dab9c7 - on a turned page the letters are where the page shows them`() {
    val document = (openPdf(samplePdf(pages = 1, turned = 90), "spec.pdf") as PdfOpened.Open).document
    try {
      assertEquals(PdfSize(792f, 612f), document.pageSize(0))
      val text = document.text(0)
      val first = text.boxes[text.text.indexOf("Paste")]!!
      // The heading stood at the top left; turned a quarter to the right it stands at the top right.
      assertTrue(first.x > 792 / 2, "x ${first.x}")
      assertTrue(first.y < 612 / 2, "y ${first.y}")
      for (box in text.boxes.filterNotNull()) assertTrue(box.x >= 0 && box.maxX <= 792 && box.y >= 0 && box.maxY <= 612, "$box")
    }
    finally {
      document.close()
    }
  }

  @Test
  fun `Codex on 267f91b497 - the cap counts the pixels the library will make, a pixel at least on each side`() {
    // A page of 100 000 000 × 0.001 points: at least 1 pixel high, so no scale keeps it under the cap.
    assertNull(pdfCappedScale(1e8f, 0.001f, 1.0, PDF_MAX_PAGE_PIXELS))
    val scale = pdfCappedScale(612f, 792f, 50.0, PDF_MAX_PAGE_PIXELS)!!
    assertTrue(pdfPixelWidth(612f, scale).toLong() * pdfPixelWidth(792f, scale) <= PDF_MAX_PAGE_PIXELS)
    assertEquals(2.0, pdfCappedScale(612f, 792f, 2.0, PDF_MAX_PAGE_PIXELS)!!, 1e-9)
    val document = (openPdf(samplePdf(pages = 1), "spec.pdf") as PdfOpened.Open).document
    try {
      val small = document.render(0, 10.0, PDF_MAX_THUMB_PIXELS)
      assertTrue(small.width.toLong() * small.height <= PDF_MAX_THUMB_PIXELS, "${small.width} x ${small.height}")
    }
    finally {
      document.close()
    }
  }

  @Test
  fun `Codex on 267f91b497 - find says when it read only a part`() {
    assertEquals("2 of 5", pdfFindLine(1, 5, searched = 14, shown = 14, cut = false))
    assertEquals("Not found in the first 3 pages", pdfFindLine(-1, 0, searched = 3, shown = 14, cut = false))
    assertEquals("Not found; long pages were read in part", pdfFindLine(-1, 0, searched = 14, shown = 14, cut = true))
    assertEquals("1 of 1000+", pdfFindLine(0, PDF_MAX_HITS, searched = 14, shown = 14, cut = false))
  }

  private fun box(x: Float) = Rectangle2D.Float(x, 0f, 10f, 10f)
}
