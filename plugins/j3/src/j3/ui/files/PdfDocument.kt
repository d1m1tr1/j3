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
class PdfDocument internal constructor(private val document: PDDocument) {
  private val renderer = PDFRenderer(document)
  private var closed = false

  val pageCount: Int get() = document.numberOfPages

  /** Whether the PDF lets its text be copied. A PDF opened with no password can say it does not. */
  val textAllowed: Boolean get() = document.currentAccessPermission.canExtractContent()

  fun pageSize(index: Int): PdfSize {
    val page = document.getPage(index)
    val box = page.cropBox
    return if (page.rotation % 180 != 0) PdfSize(box.height, box.width) else PdfSize(box.width, box.height)
  }

  /** The page [index] drawn at [scale] pixels per point, on white. */
  fun render(index: Int, scale: Double): BufferedImage = renderer.renderImage(index, scale.toFloat(), ImageType.RGB)

  /** The text of page [index] and the box of each letter; none when the PDF does not let its text be copied. */
  fun text(index: Int): PdfPageText {
    if (!textAllowed) return PdfPageText("", emptyList())
    val letters = StringBuilder()
    val boxes = ArrayList<Rectangle2D.Float?>()
    val stripper = object : PDFTextStripper() {
      override fun writeString(text: String, textPositions: List<TextPosition>) {
        for (position in textPositions) {
          val unicode = position.unicode ?: continue
          val height = position.heightDir.coerceAtLeast(1f)
          val box = Rectangle2D.Float(position.xDirAdj, position.yDirAdj - height, position.widthDirAdj, height)
          for (letter in unicode) {
            letters.append(letter)
            boxes += box
          }
        }
      }

      override fun writeWordSeparator() {
        letters.append(' ')
        boxes += null
      }

      override fun writeLineSeparator() {
        letters.append('\n')
        boxes += null
      }
    }
    stripper.sortByPosition = true
    stripper.startPage = index + 1
    stripper.endPage = index + 1
    stripper.getText(document)
    return PdfPageText(letters.toString(), boxes)
  }

  fun close() {
    if (closed) return
    closed = true
    document.close()
  }
}

/**
 * Where the library keeps what it learned of the fonts of this computer: in the j3 home. Asked before the library
 * is first touched; without a folder it would write `.pdfbox.cache` into the user's own folder.
 */
private fun fontCacheIn() {
  if (System.getProperty("pdfbox.fontcache") != null) return
  val folder = try {
    j3.J3Paths.home().resolve("cache").resolve("pdfbox").also { java.nio.file.Files.createDirectories(it) }
  }
  catch (_: Exception) {
    java.nio.file.Files.createTempDirectory("j3-pdfbox")
  }
  System.setProperty("pdfbox.fontcache", folder.toString())
}

/** [bytes] of the PDF [name] opened; a plain sentence for one that is locked or broken. */
fun openPdf(bytes: ByteArray, name: String): PdfOpened {
  fontCacheIn()
  return try {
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
 * [password] it is locked: it opens only with that password.
 */
internal fun samplePdf(pages: Int, password: String? = null, title: String = "Paste flow"): ByteArray {
  fontCacheIn()
  PDDocument().use { document ->
    for (n in 1..pages) {
      val page = PDPage(PDRectangle.LETTER)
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
