package j3.ui.files

import org.apache.pdfbox.io.MemoryUsageSetting
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.encryption.AccessPermission
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream

/*
 * The one place that names the PDF library (Apache PDFBox 2.0.24, Apache-2.0). Nothing here is reached before a PDF
 * tab opens, so the library is not loaded at start.
 */

/** The memory the library may use for the streams of one PDF, beside its bytes. */
private const val PDF_SCRATCH_BYTES: Long = 128L * 1024 * 1024

/** The width and the height of a page, in points, as it is shown (turned when the page says so). */
data class PdfSize(val width: Float, val height: Float)

/**
 * An open PDF. Not for two threads at once: the tab asks it from one reader thread ([PdfReader]).
 */
/**
 * [box], in points from the top left of a page [width] × [height] that is not turned, where the page shows it when it
 * is turned [turn] degrees to the right (0, 90, 180, 270).
 */
private fun shown(box: Rectangle2D.Float, width: Float, height: Float, turn: Int): Rectangle2D.Float = when (turn) {
  90 -> Rectangle2D.Float(height - box.y - box.height, box.x, box.height, box.width)
  180 -> Rectangle2D.Float(width - box.x - box.width, height - box.y - box.height, box.width, box.height)
  270 -> Rectangle2D.Float(box.y, width - box.x - box.width, box.height, box.width)
  else -> box
}

class PdfDocument internal constructor(private val document: PDDocument) {
  private val renderer = PDFRenderer(document)
  private var closed = false

  val pageCount: Int get() = document.numberOfPages

  /** Whether the PDF lets its text be copied. A PDF opened with no password can say it does not. */
  val textAllowed: Boolean get() = document.currentAccessPermission.canExtractContent()

  /** The size of page [index] as it is shown: turned when the page says so. As the PDF gives it; see [layout]. */
  fun pageSize(index: Int): PdfSize {
    val page = document.getPage(index)
    val box = page.cropBox
    return if (page.rotation % 180 != 0) PdfSize(box.height, box.width) else PdfSize(box.width, box.height)
  }

  /** The count of pages and the sane size of each page the tab shows. */
  fun layout(): PdfLayout {
    val count = pageCount
    return PdfLayout(count, (0 until pdfShownPages(count)).map { pageSize(it).let { size -> pdfSaneSize(size.width, size.height) } })
  }

  /**
   * The page [index] drawn at [scale] pixels per point, on white; at a lower scale when [scale] would pass
   * [maxPixels] for the page as the PDF gives it. A page that no scale keeps under fails.
   */
  fun render(index: Int, scale: Double, maxPixels: Long = PDF_MAX_PAGE_PIXELS): BufferedImage {
    val size = pageSize(index)
    val capped = pdfCappedScale(size.width, size.height, scale, maxPixels) ?: throw java.io.IOException("page ${index + 1} is too large to draw")
    // The library multiplies in floats: lowered by the least step while its count of pixels would pass the cap.
    var f = capped.toFloat()
    fun pixels(f: Float) = maxOf(Math.floor((size.width * f).toDouble()), 1.0) * maxOf(Math.floor((size.height * f).toDouble()), 1.0)
    while (pixels(f) > maxPixels && f > 0f) f = Math.nextDown(f)
    return renderer.renderImage(index, f, ImageType.RGB)
  }

  /**
   * The text of page [index] and the box of each letter, at most [maxLetters] of them; none when the PDF does not let
   * its text be copied. The boxes are where the page shows the letters: turned with the page.
   */
  fun text(index: Int, maxLetters: Int = PDF_MAX_PAGE_LETTERS): PdfPageText {
    if (!textAllowed) return PdfPageText("", emptyList())
    val page = document.getPage(index)
    val crop = page.cropBox
    val turn = ((page.rotation % 360) + 360) % 360
    val letters = StringBuilder()
    val boxes = ArrayList<Rectangle2D.Float?>()
    var cut = false
    fun add(letter: Char, box: Rectangle2D.Float?) {
      if (letters.length >= maxLetters) {
        cut = true
        return
      }
      letters.append(letter)
      boxes += box
    }
    var positions = 0
    val stripper = object : PDFTextStripper() {
      // The budget holds before the library gathers the letters of the page, not only for what it gives back.
      override fun processTextPosition(text: TextPosition) {
        if (positions >= maxLetters) {
          cut = true
          return
        }
        positions++
        super.processTextPosition(text)
      }

      override fun writeString(text: String, textPositions: List<TextPosition>) {
        for (position in textPositions) {
          val unicode = position.unicode ?: continue
          val height = position.heightDir.coerceAtLeast(1f)
          // From the top left of the page as it is drawn, not turned; then turned as the page is shown.
          val box = shown(Rectangle2D.Float(position.xDirAdj, position.yDirAdj - height, position.widthDirAdj, height), crop.width, crop.height, turn)
          for (letter in unicode) add(letter, box)
        }
      }

      override fun writeWordSeparator() = add(' ', null)

      override fun writeLineSeparator() = add('\n', null)
    }
    stripper.sortByPosition = true
    stripper.startPage = index + 1
    stripper.endPage = index + 1
    stripper.getText(document)
    return PdfPageText(letters.toString(), boxes, cut)
  }

  fun close() {
    if (closed) return
    closed = true
    document.close()
  }
}

/**
 * Gives the library a folder for its list of the fonts of this computer ([pdfFontCacheFolder]); false when there is
 * none. Asked before the library is first touched: without a folder it writes `.pdfbox.cache` into the user's own.
 */
private fun fontCacheIn(): Boolean {
  val folder = pdfFontCacheFolder(System.getProperty("pdfbox.fontcache")) { j3.J3Paths.home() } ?: return false
  System.setProperty("pdfbox.fontcache", folder.toString())
  return true
}

/** [bytes] of the PDF [name] opened; a plain sentence for one that is locked or broken. */
fun openPdf(bytes: ByteArray, name: String): PdfOpened {
  return try {
    if (!fontCacheIn()) return PdfOpened.Problem("j3 has no folder for the list of fonts, so it cannot show $name.")
    val document = PDDocument.load(bytes, "", null, null, MemoryUsageSetting.setupMainMemoryOnly(PDF_SCRATCH_BYTES))
    if (document.numberOfPages == 0) {
      document.close()
      PdfOpened.Problem("$name has no pages.")
    }
    else PdfOpened.Open(PdfDocument(document))
  }
  catch (_: InvalidPasswordException) {
    PdfOpened.Problem("$name is locked with a password, so j3 cannot show it.")
  }
  catch (e: Exception) {
    if (e.message.orEmpty().contains("Maximum allowed scratch file memory")) PdfOpened.Problem("$name needs more memory than j3 gives a PDF.")
    else PdfOpened.Problem("$name is no PDF j3 can read.")
  }
  catch (_: StackOverflowError) {
    PdfOpened.Problem("$name is no PDF j3 can read.")
  }
}

/**
 * A PDF of [pages] letter pages, each with a heading `Page n` and lines of text, for tests and the dev command. With
 * [password] it is locked: it opens only with that password. [turned]: the pages are shown turned that many degrees.
 */
internal fun samplePdf(pages: Int, password: String? = null, title: String = "Paste flow", turned: Int = 0): ByteArray {
  check(fontCacheIn()) { "no folder for the list of fonts" }
  PDDocument().use { document ->
    for (n in 1..pages) {
      val page = PDPage(PDRectangle.LETTER)
      page.rotation = turned
      document.addPage(page)
      PDPageContentStream(document, page).use { stream ->
        stream.beginText()
        stream.setFont(PDType1Font.HELVETICA_BOLD, 20f)
        stream.newLineAtOffset(72f, 720f)
        stream.showText("$title · Page $n")
        stream.setFont(PDType1Font.HELVETICA, 11f)
        stream.setLeading(16f)
        stream.newLine()
        stream.newLine()
        for (line in SAMPLE_LINES) {
          stream.showText(line)
          stream.newLine()
        }
        stream.endText()
      }
    }
    if (password != null) {
      val policy = StandardProtectionPolicy(password + "-owner", password, AccessPermission())
      policy.encryptionKeyLength = 128
      document.protect(policy)
    }
    return ByteArrayOutputStream().also { document.save(it) }.toByteArray()
  }
}

private val SAMPLE_LINES = listOf(
  "The composer dropped the name when the clipboard held both a file and a bitmap.",
  "Read the file list first, then fall back to image.png for a bitmap alone.",
  "A pasted folder still drops its name; that is the next step.",
  "Each paste keeps the name of the file, so the agent sees what it was given.",
  "The test covers a clipboard with a file, a bitmap, and both at once.",
)
