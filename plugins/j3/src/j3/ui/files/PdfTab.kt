package j3.ui.files

import com.intellij.openapi.actionSystem.CommonShortcuts
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import j3.ui.kit.DocumentSurface
import j3.ui.kit.KitColor
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing
import j3.ui.kit.KitSwingType
import j3.workspace.J3Workspace
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.datatransfer.StringSelection
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import java.beans.PropertyChangeListener
import java.nio.file.Path
import java.util.concurrent.ExecutorService
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTextField
import javax.swing.KeyStroke
import javax.swing.Scrollable
import javax.swing.SwingConstants
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/*
 * A PDF in a tab of its own (board `Viewers`, 2): the pages under each other on a dark ground, small pictures of
 * the pages at the left, and `Page 2 of 14`, ‹ ›, − Fit width + at the right of the bar above. ⌘F finds words; a
 * drag over a page selects its text, and ⌘C copies it. Drawn by j3; nothing is sent anywhere.
 *
 * This file does not name the PDF library: only [PdfDocument] does. So the library is loaded when a PDF tab opens,
 * not when j3 starts.
 */

/** Whether a file of [name] opens in j3's PDF tab: by its ending `.pdf`. */
fun isPdfName(name: String): Boolean {
  val dot = name.lastIndexOf('.')
  return dot > 0 && name.substring(dot + 1).lowercase() == "pdf"
}

/** The words of the bar: `Page 2 of 14`. */
fun pdfPageLine(page: Int, count: Int): String = "Page $page of $count"

const val PDF_MIN_PERCENT: Int = 10
const val PDF_MAX_PERCENT: Int = 400
private val PDF_ZOOM_STEPS = listOf(10, 25, 33, 50, 67, 75, 100, 125, 150, 200, 300, 400)

/** The next zoom step above or below [percent], from wherever it stands. Stays at the ends. */
fun pdfZoomStep(percent: Int, up: Boolean): Int =
  if (up) PDF_ZOOM_STEPS.firstOrNull { it > percent } ?: PDF_ZOOM_STEPS.last() else PDF_ZOOM_STEPS.lastOrNull { it < percent } ?: PDF_ZOOM_STEPS.first()

/** The space around and between the pages, in points of the screen. */
const val PDF_PANE_PAD: Int = 10

/** The zoom at which a page [width] points wide fills a pane [paneWidth] wide, less [PDF_PANE_PAD] on each side. */
fun fitWidthPercent(width: Float, paneWidth: Int): Int {
  if (width <= 0f || paneWidth <= 0) return 100
  return ((paneWidth - 2 * PDF_PANE_PAD) / width * 100).toInt().coerceIn(PDF_MIN_PERCENT, PDF_MAX_PERCENT)
}

/** The most pixels a page is drawn with: about 64 MB for one page. */
const val PDF_MAX_PAGE_PIXELS: Long = 16_000_000L

/**
 * The pixels per point to draw a page of [width] × [height] points at [percent] on a screen of [screenScale]: as
 * many as the screen has, but never more than [PDF_MAX_PAGE_PIXELS] for the page.
 */
fun pdfRenderScale(width: Float, height: Float, percent: Int, screenScale: Double): Double {
  val wanted = percent / 100.0 * screenScale
  val pixels = width * wanted * height * wanted
  return if (pixels <= PDF_MAX_PAGE_PIXELS) wanted else Math.sqrt(PDF_MAX_PAGE_PIXELS / (width.toDouble() * height))
}

/** The width in pixels the library draws a page [width] points wide at [scale] pixels per point: it rounds down. */
fun pdfPixelWidth(width: Float, scale: Double): Int = Math.floor(width * scale).toInt().coerceAtLeast(1)

/**
 * [scale], lowered until a page [width] × [height] points drawn at it has at most [maxPixels] pixels, counted as the
 * library counts them (rounded down, one at least on each side); null when no scale keeps it under.
 */
fun pdfCappedScale(width: Float, height: Float, scale: Double, maxPixels: Long): Double? {
  if (!(width > 0f && height > 0f && width.isFinite() && height.isFinite() && scale > 0 && scale.isFinite())) return null
  fun pixels(s: Double) = pdfPixelWidth(width, s).toLong() * pdfPixelWidth(height, s)
  var s = scale
  repeat(4) {
    val now = pixels(s)
    if (now <= maxPixels) return s
    s *= Math.sqrt(maxPixels.toDouble() / now) * 0.999
  }
  return if (pixels(s) <= maxPixels) s else null
}

/** The widest and the highest page the tab lays out, in points: 200 inches, the most a PDF page can be. */
const val PDF_MAX_PAGE_POINTS: Float = 14400f

/** A page size a PDF gave, made sane: a size that is no number or not above 0 is a letter page; at most [PDF_MAX_PAGE_POINTS]. */
fun pdfSaneSize(width: Float, height: Float): PdfSize {
  fun sane(value: Float, otherwise: Float) = if (value.isNaN() || value <= 0f) otherwise else value.coerceIn(1f, PDF_MAX_PAGE_POINTS)
  return if (width.isNaN() || width <= 0f || height.isNaN() || height <= 0f) PdfSize(612f, 792f) else PdfSize(sane(width, 612f), sane(height, 792f))
}

/** The most pixels a small picture of a page is drawn with. */
const val PDF_MAX_THUMB_PIXELS: Long = 100_000L

/** The pixels per point of the small picture of a page: 46 points wide on a screen of [screenScale], within [PDF_MAX_THUMB_PIXELS]. */
fun pdfThumbScale(width: Float, height: Float, screenScale: Double): Double =
  minOf(46 * screenScale / width, Math.sqrt(PDF_MAX_THUMB_PIXELS / (width.toDouble() * height)))

/** The letters of one page that are kept for find and copy. */
const val PDF_MAX_PAGE_LETTERS: Int = 200_000

/** The letters of all pages that a tab reads for find, and keeps. */
const val PDF_MAX_FIND_LETTERS: Int = 2_000_000

/** The passages find marks, at most. */
const val PDF_MAX_HITS: Int = 1000

/** The count of found passages: `3 of 42`, `1 of 1000+` at the cap; it says when not all pages, or not all of a page, were read. */
fun pdfFindLine(hit: Int, hits: Int, searched: Int, shown: Int, cut: Boolean = false): String {
  val count = if (hits >= PDF_MAX_HITS) "$PDF_MAX_HITS+" else "$hits"
  val words = if (hits == 0) "Not found" else "${hit + 1} of $count"
  return when {
    searched < shown -> "$words in the first $searched pages"
    cut -> "$words; long pages were read in part"
    else -> words
  }
}

/** The layout of a PDF, read on the reader: the count of its pages and the sane size of each page shown. */
class PdfLayout(val count: Int, val sizes: List<PdfSize>)

/**
 * The folder where the PDF library keeps its list of the fonts of this computer: [current] when it is a folder that
 * can be written, else `cache/pdfbox` of the j3 home ([home]), else a new temporary folder; null when none can be
 * written. Never the user's own folder: the library writes there when its folder cannot be written.
 */
fun pdfFontCacheFolder(current: String?, home: () -> Path): Path? {
  fun writable(path: Path) = java.nio.file.Files.isDirectory(path) && java.nio.file.Files.isWritable(path)
  current?.let { runCatching { Path.of(it) }.getOrNull() }?.takeIf(::writable)?.let { return it }
  runCatching { home().resolve("cache").resolve("pdfbox").also { java.nio.file.Files.createDirectories(it) } }.getOrNull()?.takeIf(::writable)?.let { return it }
  return runCatching { java.nio.file.Files.createTempDirectory("j3-pdfbox") }.getOrNull()?.takeIf(::writable)
}

/** The most pages the tab shows. */
const val PDF_MAX_PAGES: Int = 300

/** The pages the tab shows of a PDF of [count] pages. */
fun pdfShownPages(count: Int): Int = minOf(count, PDF_MAX_PAGES)

/** The line under the pages when a cap holds: too many pages, or less detail at this zoom. Null when none holds. */
fun pdfCapLine(pages: Int, detailLowered: Boolean): String? {
  val words = listOfNotNull(
    if (pages > PDF_MAX_PAGES) "Only the first $PDF_MAX_PAGES of $pages pages are shown." else null,
    if (detailLowered) "Pages are drawn with less detail at this zoom, to keep memory low." else null,
  )
  return words.takeIf { it.isNotEmpty() }?.joinToString(" ")
}

/** The largest PDF file j3 opens. */
const val PDF_MAX_BYTES: Int = 64 * 1024 * 1024

/** The drawn pages a tab keeps in memory, at most. */
const val PDF_CACHE_BYTES: Long = 160L * 1024 * 1024

/** Drawn pages by their place, the one looked at least lately going first when [maxBytes] would be passed. */
class PdfPageCache(private val maxBytes: Long) {
  private val images = LinkedHashMap<Int, BufferedImage>(16, 0.75f, true)
  private var bytes = 0L

  @Synchronized
  fun get(page: Int): BufferedImage? = images[page]

  @Synchronized
  fun put(page: Int, image: BufferedImage) {
    images.remove(page)?.let { bytes -= size(it) }
    val size = size(image)
    if (size > maxBytes) return
    images[page] = image
    bytes += size
    val oldest = images.entries.iterator()
    while (bytes > maxBytes && oldest.hasNext()) {
      val entry = oldest.next()
      bytes -= size(entry.value)
      oldest.remove()
    }
  }

  @Synchronized
  fun clear() {
    images.clear()
    bytes = 0
  }

  @Synchronized
  fun bytes(): Long = bytes

  private fun size(image: BufferedImage): Long = image.width.toLong() * image.height * 4
}

/** A found passage: on [page] (from 0), the letters [start] to [end] (not included) of its text. */
data class PdfHit(val page: Int, val start: Int, val end: Int)

/** Each place [query] stands in the texts of [pages], small and capital letters alike, at most [maxHits]. Blank finds nothing. */
fun pdfFind(pages: List<String>, query: String, maxHits: Int = PDF_MAX_HITS): List<PdfHit> {
  if (query.isBlank()) return emptyList()
  val hits = ArrayList<PdfHit>()
  for ((page, text) in pages.withIndex()) {
    var from = 0
    while (hits.size < maxHits) {
      val at = text.indexOf(query, from, ignoreCase = true)
      if (at < 0) break
      hits += PdfHit(page, at, at + query.length)
      from = at + query.length
    }
  }
  return hits
}

/**
 * The text of a page and the box of each of its letters, in points from the top left of the page as it is shown. A
 * space or a line break that the reader put in has no box (null). [cut]: the page had more letters than were kept.
 */
class PdfPageText(val text: String, val boxes: List<Rectangle2D.Float?>, val cut: Boolean = false) {
  /** The place of the letter nearest to [point]; null for a page with no letters. */
  fun nearest(point: Point2D): Int? {
    var best: Int? = null
    var distance = Double.MAX_VALUE
    for ((index, box) in boxes.withIndex()) {
      if (box == null) continue
      val dx = maxOf(box.x - point.x, 0.0, point.x - (box.x + box.width))
      val dy = maxOf(box.y - point.y, 0.0, point.y - (box.y + box.height))
      // A line away counts more than a letter away: the letters of the same line come first.
      val d = dx + dy * 4
      if (d < distance) {
        distance = d
        best = index
      }
    }
    return best
  }

  /** The letters between [from] and [to], both ends taken in, in the order of the text. */
  fun range(from: Point2D, to: Point2D): IntRange? {
    val a = nearest(from) ?: return null
    val b = nearest(to) ?: return null
    return minOf(a, b)..maxOf(a, b)
  }

  /** The passage between [from] and [to]. */
  fun selected(from: Point2D, to: Point2D): String = range(from, to)?.let { text.substring(it.first, it.last + 1) } ?: ""
}

/** What reading a PDF file gave. */
sealed interface PdfRead {
  class Bytes(val bytes: ByteArray) : PdfRead
  data object TooLarge : PdfRead
  data object Unread : PdfRead
}

/** The bytes of the PDF file [path], at most [max]; [PdfRead.Unread] for a link on the way below a trusted root ([readBelowRoot]) or a file not read. */
fun readPdfFile(path: Path, max: Int, roots: List<Path> = trustedRoots()): PdfRead = try {
  val bytes = readBelowRoot(path, max + 1, roots)
  if (bytes.size > max) PdfRead.TooLarge else PdfRead.Bytes(bytes)
}
catch (_: Exception) {
  PdfRead.Unread
}

/** The sentence for a PDF [name] that was not read. */
fun pdfReadWords(name: String, read: PdfRead): String = when (read) {
  PdfRead.TooLarge -> "$name is larger than ${PDF_MAX_BYTES / (1024 * 1024)} MB, so j3 does not open it."
  else -> "$name cannot be read."
}

/** What opening a PDF gave: the document, or the sentence that says why there is none. */
sealed interface PdfOpened {
  class Open(val document: PdfDocument) : PdfOpened
  class Problem(val words: String) : PdfOpened
}

private val PAGES_GROUND = KitSwing.color(KitColor.SurfaceFrame)
private val PICKED = KitSwing.color(KitColor.Accent)

/** A word of the bar that is pressed: ‹, ›, −, +. */
private fun pressWord(text: String, tip: String, onPress: () -> Unit): JLabel = JLabel(text).apply {
  foreground = KitSwing.color(KitColor.InkMuted)
  font = KitSwingType().secondary
  toolTipText = tip
  cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
  addMouseListener(j3.ui.ReleaseClick(j3.ui.ReleaseClick.slop(), at = { Unit }) { _, _ -> onPress() })
}

/**
 * The reader of one PDF: every call to [document] runs on [reader], one at a time, since the library is not made
 * for more. What it gives is shown on the UI thread.
 */
internal class PdfReader(private val document: PdfDocument, private val reader: ExecutorService) {
  private val ended = java.util.concurrent.atomic.AtomicBoolean()

  val closed: Boolean get() = ended.get()

  /**
   * [work] on the reader; [then] with its result on the UI thread, unless the tab was closed meanwhile. A broken
   * page can fail in the library in any way: that is a failed result, never an error of the tab.
   */
  fun <T> ask(work: (PdfDocument) -> T, then: (Result<T>) -> Unit) {
    if (closed) return
    try {
      reader.execute {
        if (closed) return@execute
        val result = try { Result.success(work(document)) } catch (e: Exception) { Result.failure(e) } catch (e: StackOverflowError) { Result.failure(e) }
        ApplicationManager.getApplication().invokeLater { if (!closed) then(result) }
      }
    }
    catch (_: java.util.concurrent.RejectedExecutionException) {
    }
  }

  /** Closes the document on the reader, after what it is doing now; once. */
  fun close() {
    if (!ended.compareAndSet(false, true)) return
    try {
      reader.execute { document.close() }
      reader.shutdown()
    }
    catch (_: java.util.concurrent.RejectedExecutionException) {
      document.close()
    }
  }
}

/** The pages of a PDF, under each other and in the middle, at [percent] of their size. */
internal class PdfPagesPane(private val reader: PdfReader, private val sizes: List<PdfSize>, private val onChange: () -> Unit) : JComponent(), Scrollable, UiDataProvider {
  private val shown = sizes.size
  private val cache = PdfPageCache(PDF_CACHE_BYTES)
  private val asked = HashSet<Pair<Int, Int>>()
  private val failed = HashSet<Int>()

  /** The width in pixels each kept page was asked at: what the library gives can be less, at its cap. */
  private val drawnAt = HashMap<Int, Int>()

  /** The texts read, the one used least lately going first past [PDF_MAX_FIND_LETTERS] letters in all. */
  private val texts = LinkedHashMap<Int, PdfPageText>(16, 0.75f, true)
  private var textLetters = 0
  private val textAsked = HashSet<Int>()

  private fun keep(page: Int, text: PdfPageText) {
    texts.remove(page)?.let { textLetters -= it.text.length }
    texts[page] = text
    textLetters += text.text.length
    val oldest = texts.entries.iterator()
    while (textLetters > PDF_MAX_FIND_LETTERS && texts.size > 1 && oldest.hasNext()) {
      val entry = oldest.next()
      if (entry.key == page) continue
      textLetters -= entry.value.text.length
      oldest.remove()
    }
  }

  var percent: Int = 100
    set(value) {
      field = value.coerceIn(PDF_MIN_PERCENT, PDF_MAX_PERCENT)
      revalidate()
      repaint()
    }

  /** The found passages, and the one in front. */
  var hits: List<PdfHit> = emptyList()
    set(value) { field = value; repaint() }
  var hit: Int = -1
    set(value) { field = value; repaint() }

  /** The selected passage: its page and its letters. */
  private var selection: Pair<Int, IntRange>? = null
  private var dragFrom: Pair<Int, Point2D>? = null

  init {
    isOpaque = true
    cursor = Cursor.getPredefinedCursor(Cursor.TEXT_CURSOR)
    val mouse = object : MouseAdapter() {
      override fun mousePressed(e: MouseEvent) {
        requestFocusInWindow()
        // The menu of the pages keeps the selection: it acts on it.
        if (e.isPopupTrigger || !javax.swing.SwingUtilities.isLeftMouseButton(e)) return
        val page = pageAt(e.y) ?: return
        dragFrom = page to pointOn(page, e.x, e.y)
        selection = null
        text(page) {}
        repaint()
      }

      override fun mouseDragged(e: MouseEvent) {
        if (!javax.swing.SwingUtilities.isLeftMouseButton(e)) return
        val (page, from) = dragFrom ?: return
        val text = texts[page] ?: return
        selection = text.range(from, pointOn(page, e.x, e.y))?.let { page to it }
        repaint()
      }
    }
    addMouseListener(mouse)
    addMouseMotionListener(mouse)
    // The menu of a read-only text tab, for the passage: Copy, and Add Selection to Message.
    addMouseListener(object : com.intellij.ui.PopupHandler() {
      override fun invokePopup(comp: java.awt.Component, x: Int, y: Int) {
        val group = com.intellij.openapi.actionSystem.ActionManager.getInstance().getAction(PDF_POPUP_GROUP) as? com.intellij.openapi.actionSystem.ActionGroup ?: return
        com.intellij.openapi.actionSystem.ActionManager.getInstance().createActionPopupMenu("J3PdfPages", group).component.show(comp, x, y)
      }
    })
    isFocusable = true
  }

  /** The widest page, in points. */
  fun widest(): Float = sizes.maxOfOrNull { it.width } ?: 0f

  /** Whether a page is drawn with less detail than the screen has at this zoom. */
  fun detailLowered(): Boolean {
    val screen = screenScale()
    return sizes.any { pdfRenderScale(it.width, it.height, percent, screen) < percent / 100.0 * screen - 1e-9 }
  }

  /** The text of the page [page], read once; [then] when it is there. */
  fun text(page: Int, then: (PdfPageText) -> Unit) {
    texts[page]?.let { then(it); return }
    if (!textAsked.add(page)) return
    reader.ask({ it.text(page) }) { result ->
      textAsked.remove(page)
      result.onSuccess { keep(page, it); then(it) }
    }
  }

  /**
   * The texts of the shown pages from the first on, read on the reader until [PDF_MAX_FIND_LETTERS] letters are read;
   * [then] with them, one for each page read. A page whose text fails has none.
   */
  fun allTexts(then: (List<String>, Boolean) -> Unit) {
    val known = HashMap(texts)
    reader.ask({ document ->
      val read = ArrayList<PdfPageText>()
      var letters = 0
      for (page in 0 until shown) {
        val left = PDF_MAX_FIND_LETTERS - letters
        if (left <= 0) break
        val text = known[page]?.takeIf { it.text.length <= left }
          ?: try { document.text(page, minOf(PDF_MAX_PAGE_LETTERS, left)) } catch (_: Exception) { PdfPageText("", emptyList()) } catch (_: StackOverflowError) { PdfPageText("", emptyList()) }
        letters += text.text.length
        read += text
      }
      read
    }) { result ->
      // A find always ends: with no texts when the reader failed.
      val read = result.getOrNull().orEmpty()
      read.forEachIndexed { page, text -> keep(page, text) }
      then(read.map { it.text }, read.any { it.cut })
    }
  }

  /** The count of shown pages. */
  val pageCount: Int get() = shown

  /** The box of [page] in this pane. */
  fun pageBox(page: Int): Rectangle = pageBox(page, width)

  /** The box of the page [page] in a pane [paneWidth] wide, at the zoom of now. */
  fun pageBox(page: Int, paneWidth: Int): Rectangle {
    var y = JBUI.scale(PDF_PANE_PAD)
    for (i in 0 until page) y += shownHeight(i) + JBUI.scale(PDF_PANE_PAD)
    val w = shownWidth(page)
    return Rectangle(((paneWidth - w) / 2).coerceAtLeast(JBUI.scale(PDF_PANE_PAD)), y, w, shownHeight(page))
  }

  /** The page at the height [y] of this pane, or the one above the gap there. */
  fun pageAt(y: Int): Int? {
    if (shown == 0) return null
    var top = JBUI.scale(PDF_PANE_PAD)
    for (i in 0 until shown) {
      val bottom = top + shownHeight(i)
      if (y < bottom + JBUI.scale(PDF_PANE_PAD)) return i
      top = bottom + JBUI.scale(PDF_PANE_PAD)
    }
    return shown - 1
  }

  private fun shownWidth(page: Int) = (sizes[page].width * percent / 100f).toInt().coerceAtLeast(1)
  private fun shownHeight(page: Int) = (sizes[page].height * percent / 100f).toInt().coerceAtLeast(1)
  private fun screenScale(): Double = com.intellij.ui.scale.JBUIScale.sysScale(this).toDouble()

  private fun pointOn(page: Int, x: Int, y: Int): Point2D {
    val box = pageBox(page)
    val scale = percent / 100.0
    return Point2D.Double((x - box.x) / scale, (y - box.y) / scale)
  }

  override fun getPreferredSize(): Dimension {
    val pad = JBUI.scale(PDF_PANE_PAD)
    val w = (0 until shown).maxOfOrNull { shownWidth(it) } ?: 0
    val h = (0 until shown).sumOf { shownHeight(it) + pad }
    return Dimension(w + 2 * pad, h + pad)
  }

  override fun paintComponent(g: Graphics) {
    val g2 = g.create() as Graphics2D
    try {
      g2.color = PAGES_GROUND
      val clip = g2.clipBounds ?: Rectangle(0, 0, width, height)
      g2.fillRect(clip.x, clip.y, clip.width, clip.height)
      g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
      g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      val screen = screenScale()
      seen = visibleRect
      seenPercent = percent
      for (page in 0 until shown) {
        val box = pageBox(page)
        if (!box.intersects(clip)) continue
        val image = cache.get(page)
        if (image != null) g2.drawImage(image, box.x, box.y, box.width, box.height, null)
        else {
          g2.color = KitSwing.color(KitColor.SurfaceSunken)
          g2.fillRect(box.x, box.y, box.width, box.height)
          if (page in failed) {
            g2.color = KitSwing.color(KitColor.InkMuted)
            g2.font = UIUtil.getLabelFont()
            val words = "This page cannot be drawn."
            g2.drawString(words, box.x + (box.width - g2.fontMetrics.stringWidth(words)) / 2, box.y + box.height / 2)
          }
        }
        val scale = pdfRenderScale(sizes[page].width, sizes[page].height, percent, screen)
        val pixels = pdfPixelWidth(sizes[page].width, scale)
        if (page !in failed && (image == null || drawnAt[page] != pixels)) draw(page, scale, pixels)
        marks(g2, page, box)
      }
    }
    finally {
      g2.dispose()
    }
  }

  /** The found passages and the selection on [page]. */
  private fun marks(g2: Graphics2D, page: Int, box: Rectangle) {
    val marked = hits.any { it.page == page } || selection?.first == page
    val text = texts[page] ?: run {
      // A text let go of for the budget is read again when its marks come into sight.
      if (marked) text(page) { repaint(pageBox(page)) }
      return
    }
    val scale = percent / 100.0
    fun fill(range: IntRange, color: Color) {
      g2.color = color
      for (i in range) {
        val letter = text.boxes.getOrNull(i) ?: continue
        g2.fill(Rectangle2D.Double(box.x + letter.x * scale, box.y + letter.y * scale, letter.width * scale, letter.height * scale))
      }
    }
    for ((index, found) in hits.withIndex()) {
      if (found.page != page) continue
      fill(found.start until found.end, if (index == hit) DocumentSurface.activeMatch else DocumentSurface.match)
    }
    selection?.takeIf { it.first == page }?.let { fill(it.second, DocumentSurface.selection) }
  }

  /** Draws [page] on the reader at [scale] pixels per point, once for each width it is asked at. */
  private fun draw(page: Int, scale: Double, pixels: Int) {
    if (!asked.add(page to pixels)) return
    val box = pageBox(page)
    val asOf = percent
    reader.ask({ document ->
      // A page that went out of sight, or whose zoom changed, while it waited is not drawn.
      val seen = seen
      if (seenPercent != asOf || !box.intersects(Rectangle(seen.x, seen.y - seen.height, seen.width, seen.height * 3))) null
      else document.render(page, scale)
    }) { result ->
      asked.remove(page to pixels)
      result.onSuccess { image ->
        if (image != null) {
          cache.put(page, image)
          drawnAt[page] = pixels
          repaint(pageBox(page))
        }
      }
      result.onFailure { failed += page; repaint(pageBox(page)) }
    }
  }

  /** What was in sight at the last drawing, and at which zoom: read on the reader. */
  @Volatile
  private var seen = Rectangle()

  @Volatile
  private var seenPercent = 0

  /** Whether [page] is drawn and kept; for the dev command. */
  fun drawn(page: Int): Boolean = cache.get(page) != null

  /** The selected passage, as the page reads. */
  fun selectedText(): String {
    val (page, range) = selection ?: return ""
    val text = texts[page] ?: return ""
    return text.text.substring(range.first, range.last + 1)
  }

  /** The selected passage with its page; null when nothing is selected. */
  fun selectedPassage(): PdfPassage? = selection?.first?.let { page -> selectedText().takeIf { it.isNotEmpty() }?.let { PdfPassage(page, it) } }

  /** For a dev run: selects the letters [letters] of [page], as a drag over them does, once the page's text is read. */
  internal fun selectForDev(page: Int, letters: IntRange, then: () -> Unit) {
    text(page) { read ->
      val last = read.text.length - 1
      if (last >= 0) selection = page to (letters.first.coerceIn(0, last)..letters.last.coerceIn(0, last))
      repaint()
      then()
    }
  }

  /** Scrolls so that [page] stands at the top; with [letters], so that they are in sight. */
  fun show(page: Int, letters: IntRange? = null) {
    val box = pageBox(page)
    val letter = letters?.let { texts[page]?.boxes?.getOrNull(it.first) }
    val target = if (letter == null) Rectangle(box.x, box.y - JBUI.scale(PDF_PANE_PAD), 1, visibleRect.height)
    else Rectangle(box.x, (box.y + letter.y * percent / 100.0).toInt() - visibleRect.height / 3, 1, visibleRect.height)
    scrollRectToVisible(target)
    onChange()
  }

  override fun uiDataSnapshot(sink: DataSink) {
    selectedPassage()?.let { sink[PDF_PASSAGE] = it }
    sink[PlatformDataKeys.COPY_PROVIDER] = object : com.intellij.ide.CopyProvider {
      override fun getActionUpdateThread() = com.intellij.openapi.actionSystem.ActionUpdateThread.EDT
      override fun isCopyEnabled(dataContext: com.intellij.openapi.actionSystem.DataContext) = selectedText().isNotEmpty()
      override fun isCopyVisible(dataContext: com.intellij.openapi.actionSystem.DataContext) = true
      override fun performCopy(dataContext: com.intellij.openapi.actionSystem.DataContext) {
        CopyPasteManager.getInstance().setContents(StringSelection(selectedText()))
      }
    }
  }

  override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
  override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int = JBUI.scale(KitSpace.s6)
  override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int =
    if (orientation == SwingConstants.VERTICAL) visibleRect.height - JBUI.scale(KitSpace.s6) else visibleRect.width
  override fun getScrollableTracksViewportWidth(): Boolean = parent is javax.swing.JViewport && parent.width > preferredSize.width
  override fun getScrollableTracksViewportHeight(): Boolean = false
}

private const val PDF_THUMB_COLUMN = 80

/** The small pictures of the pages at the left: 46 points wide, the page in front outlined. */
internal class PdfThumbnails(private val reader: PdfReader, private val sizes: List<PdfSize>, private val onPick: (Int) -> Unit) : JComponent() {
  private val shown = sizes.size
  private val cache = PdfPageCache(PDF_CACHE_BYTES / 8)
  private val asked = HashSet<Int>()
  private val failed = HashSet<Int>()

  var picked: Int = 0
    set(value) {
      if (field == value) return
      field = value
      repaint()
      scrollRectToVisible(box(value).apply { grow(0, JBUI.scale(GAP)) })
    }

  init {
    isOpaque = false
    addMouseListener(j3.ui.ReleaseClick(j3.ui.ReleaseClick.slop(), at = { point -> (0 until shown).firstOrNull { box(it).apply { grow(JBUI.scale(GAP), JBUI.scale(GAP) / 2) }.contains(point) } }) { page, _ -> onPick(page) })
    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
  }

  /** Whether the small picture of [page] is drawn; for the dev command. */
  fun drawn(page: Int): Boolean = cache.get(page) != null

  private fun heightOf(page: Int): Int = (JBUI.scale(WIDTH) * sizes[page].height / sizes[page].width).toInt().coerceAtLeast(1)

  fun box(page: Int): Rectangle {
    var y = JBUI.scale(GAP)
    for (i in 0 until page) y += heightOf(i) + JBUI.scale(GAP)
    return Rectangle((width - JBUI.scale(WIDTH)) / 2, y, JBUI.scale(WIDTH), heightOf(page))
  }

  override fun getPreferredSize(): Dimension =
    Dimension(JBUI.scale(PDF_THUMB_COLUMN), (0 until shown).sumOf { heightOf(it) + JBUI.scale(GAP) } + JBUI.scale(GAP))

  override fun paintComponent(g: Graphics) {
    val g2 = g.create() as Graphics2D
    try {
      g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
      val clip = (g2.clipBounds ?: Rectangle(0, 0, width, height)).apply { grow(0, JBUI.scale(KitSpace.s1)) }
      val screen = com.intellij.ui.scale.JBUIScale.sysScale(this).toDouble()
      for (page in 0 until shown) {
        val box = box(page)
        if (!box.intersects(clip)) continue
        // The board: the page in front at 0.9, the others at 0.5.
        g2.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, if (page == picked) 0.9f else 0.5f)
        val image = cache.get(page)
        if (image != null) g2.drawImage(image, box.x, box.y, box.width, box.height, null)
        else {
          g2.color = KitSwing.color(KitColor.SurfaceControl)
          g2.fillRect(box.x, box.y, box.width, box.height)
          if (page !in failed) draw(page, pdfThumbScale(sizes[page].width, sizes[page].height, screen * com.intellij.ui.scale.JBUIScale.scale(1f)))
        }
        g2.composite = AlphaComposite.SrcOver
        if (page == picked) {
          g2.color = PICKED
          g2.stroke = BasicStroke(JBUI.scale(KitSpace.s0_5).toFloat())
          val o = JBUI.scale(KitSpace.s0_5) / 2
          g2.drawRect(box.x - o, box.y - o, box.width + 2 * o - 1, box.height + 2 * o - 1)
        }
      }
    }
    finally {
      g2.dispose()
    }
  }

  private fun draw(page: Int, scale: Double) {
    if (!asked.add(page)) return
    // A page that fails stays grey here; the pane says it cannot be drawn.
    reader.ask({ document -> document.render(page, scale, PDF_MAX_THUMB_PIXELS) }) { result ->
      asked.remove(page)
      result.onSuccess { cache.put(page, it); repaint() }
      result.onFailure { failed += page }
    }
  }

  private companion object {
    const val WIDTH = 46
    const val GAP = KitSpace.s2
  }
}

/** The PDF tab's panel: the bar, the small pictures at the left, the pages, and the cap line when a cap holds. */
internal class PdfTabPanel(reader: PdfReader, layout: PdfLayout) : JPanel(BorderLayout()) {
  private val count = layout.count
  private val shown = layout.sizes.size
  val pages = PdfPagesPane(reader, layout.sizes) { said() }
  val thumbnails = PdfThumbnails(reader, layout.sizes) { go(it) }
  private val scroll = JBScrollPane(pages).apply { border = JBUI.Borders.empty() }
  private val pageLine = JLabel(pdfPageLine(1, count)).apply { foreground = KitSwing.color(KitColor.InkMuted); font = KitSwingType().secondary }
  private val zoom = pressWord("Fit width", "Fit width") { fitWidth() }
  private val capLine = JLabel().apply {
    foreground = KitSwing.color(KitColor.InkMuted)
    font = KitSwingType().secondary
    border = JBUI.Borders.compound(JBUI.Borders.customLineTop(KitSwing.color(KitColor.Border)), JBUI.Borders.empty(KitSpace.s1, KitSpace.s3))
  }
  val findField = JTextField(16).apply { isVisible = false; toolTipText = "Find in the PDF" }
  private val findCount = JLabel().apply { foreground = KitSwing.color(KitColor.InkMuted); font = KitSwingType().secondary; isVisible = false }

  /** Whether the zoom follows the width of the tab. */
  var fit: Boolean = true
    private set

  init {
    background = KitSwing.color(KitColor.SurfaceIsland)
    // A pinch on the trackpad, and the wheel with the zoom key.
    installZoom(pages) { scale, at -> zoomAt(scale, at) }
    val gap = JBUI.scale(KitSpace.s3)
    val arrows = JPanel(FlowLayout(FlowLayout.CENTER, JBUI.scale(KitSpace.s1_5), 0)).apply {
      isOpaque = false
      add(pressWord("‹", "Page before") { go(current() - 1) })
      add(pressWord("›", "Page after") { go(current() + 1) })
    }
    val bar = JPanel(FlowLayout(FlowLayout.RIGHT, gap, JBUI.scale(KitSpace.s1))).apply {
      isOpaque = false
      border = JBUI.Borders.customLineBottom(KitSwing.color(KitColor.Border))
      add(findField)
      add(findCount)
      add(pageLine)
      add(arrows)
      add(pressWord("−", "Zoom out") { step(up = false) })
      add(zoom)
      add(pressWord("+", "Zoom in") { step(up = true) })
    }
    val left = JBScrollPane(thumbnails).apply {
      border = JBUI.Borders.customLineRight(KitSwing.color(KitColor.Border))
      viewport.isOpaque = false
      isOpaque = false
      horizontalScrollBarPolicy = JBScrollPane.HORIZONTAL_SCROLLBAR_NEVER
      preferredSize = Dimension(JBUI.scale(PDF_THUMB_COLUMN), 0)
    }
    scroll.viewport.background = PAGES_GROUND
    scroll.viewport.addChangeListener { said() }
    scroll.addComponentListener(object : java.awt.event.ComponentAdapter() {
      override fun componentResized(e: java.awt.event.ComponentEvent) {
        if (fit) fitWidth()
      }
    })
    add(bar, BorderLayout.NORTH)
    add(left, BorderLayout.WEST)
    add(scroll, BorderLayout.CENTER)
    add(capLine, BorderLayout.SOUTH)
    finding()
    said()
  }

  /** ⌘F opens the find field; Enter goes to the next passage, ⇧Enter to the one before, Escape closes it. */
  private fun finding() {
    DumbAwareAction.create { openFind() }.registerCustomShortcutSet(CommonShortcuts.getFind(), this)
    DumbAwareAction.create { closeFind() }.registerCustomShortcutSet(CommonShortcuts.ESCAPE, findField)
    DumbAwareAction.create { nextHit(1) }.registerCustomShortcutSet(CustomShortcutSet(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0)), findField)
    DumbAwareAction.create { nextHit(-1) }.registerCustomShortcutSet(CustomShortcutSet(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, KeyEvent.SHIFT_DOWN_MASK)), findField)
    findField.document.addDocumentListener(object : DocumentListener {
      override fun insertUpdate(e: DocumentEvent) = find(findField.text)
      override fun removeUpdate(e: DocumentEvent) = find(findField.text)
      override fun changedUpdate(e: DocumentEvent) = find(findField.text)
    })
  }

  fun openFind() {
    findField.isVisible = true
    findCount.isVisible = true
    revalidate()
    findField.requestFocusInWindow()
    findField.selectAll()
  }

  private fun closeFind() {
    findField.isVisible = false
    findCount.isVisible = false
    pages.hits = emptyList()
    pages.hit = -1
    revalidate()
    pages.requestFocusInWindow()
  }

  /** A find that runs, and whether the words changed meanwhile: then it runs once more, for the words as they are. */
  private var finding = false
  private var findAgain = false
  private var findThen: () -> Unit = {}
  private var searched = 0
  private var searchedCut = false

  /**
   * Finds [query] on the shown pages; the first passage comes into sight. [then] when the passages are known. While
   * a find runs, a new one waits for it and then finds the words of the field.
   */
  fun find(query: String, then: () -> Unit = {}) {
    if (finding) {
      findAgain = true
      findThen = then
      return
    }
    finding = true
    pages.allTexts { texts, cut ->
      finding = false
      if (findAgain) {
        findAgain = false
        val next = findThen
        findThen = {}
        find(findField.text) { then(); next() }
        return@allTexts
      }
      searched = texts.size
      searchedCut = cut
      pages.hits = pdfFind(texts, query)
      pages.hit = if (pages.hits.isEmpty()) -1 else 0
      showHit()
      then()
    }
  }

  private fun nextHit(by: Int) {
    if (pages.hits.isEmpty()) return
    pages.hit = (pages.hit + by).mod(pages.hits.size)
    showHit()
  }

  private fun showHit() {
    val hits = pages.hits
    findCount.text = if (findField.text.isBlank()) "" else pdfFindLine(pages.hit, hits.size, searched, shown, searchedCut)
    hits.getOrNull(pages.hit)?.let { pages.show(it.page, it.start until it.end) }
  }

  /** The page in front: the one at a third of the height of the tab. */
  fun current(): Int {
    val view = scroll.viewport.viewRect
    return pages.pageAt(view.y + view.height / 3) ?: 0
  }

  fun go(page: Int) {
    if (shown == 0) return
    pages.show(page.coerceIn(0, shown - 1))
  }

  fun fitWidth() {
    fit = true
    val width = scroll.viewport.width.takeIf { it > 0 } ?: return said()
    // The pad of the pane is scaled with the IDE's zoom; [fitWidthPercent] takes it unscaled.
    pages.percent = fitWidthPercent(pages.widest(), width - 2 * JBUI.scale(PDF_PANE_PAD) + 2 * PDF_PANE_PAD)
    said()
  }

  fun step(up: Boolean) {
    fit = false
    pages.percent = pdfZoomStep(pages.percent, up)
    said()
  }

  /**
   * Zooms by [scale] about the point [at] of the pages, and gives where that point stands afterwards. The zoom
   * leaves Fit width. The point is followed through the box of its own page: the pads between the pages do not
   * grow with the zoom, and a page stands in the middle of the pane.
   */
  fun zoomAt(scale: Double, at: java.awt.Point): java.awt.Point {
    val before = pages.percent
    val after = pinchPercent(before, scale, PDF_MIN_PERCENT, PDF_MAX_PERCENT)
    val page = pages.pageAt(at.y)
    if (after == before || page == null) return at
    val old = pages.pageBox(page)
    fit = false
    pages.percent = after
    said()
    // The pane is as wide as its widest page with the pads, and as its viewport at least.
    val now = pages.pageBox(page, maxOf(scroll.viewport.width, pages.preferredSize.width))
    return java.awt.Point(boxPoint(at.x, old.x, old.width, now.x, now.width), boxPoint(at.y, old.y, old.height, now.y, now.height))
  }

  private fun said() {
    val page = current()
    pageLine.text = pdfPageLine(page + 1, count)
    thumbnails.picked = page
    zoom.text = if (fit) "Fit width" else "${pages.percent} %"
    val cap = pdfCapLine(count, pages.detailLowered())
    capLine.text = cap ?: ""
    capLine.isVisible = cap != null
  }
}

/**
 * The tab of a PDF file. The file is read (at most [PDF_MAX_BYTES], through no link), opened and drawn off the UI
 * thread; the tab says `Reading…` until then, and a sentence when it cannot show the PDF.
 */
internal class PdfFileEditor(private val file: VirtualFile) : UserDataHolderBase(), FileEditor {
  private val panel = JPanel(BorderLayout()).apply {
    background = KitSwing.color(KitColor.SurfaceIsland)
    // A tab that is not shown still counts toward the least width of its editor window: a long sentence of a PDF it
    // cannot show would keep a split from giving this window less (#78).
    minimumSize = java.awt.Dimension(0, 0)
    add(words("Reading…"), BorderLayout.CENTER)
  }
  private val executor = AppExecutorUtil.createBoundedApplicationPoolExecutor("j3 PDF", 1)

  @Volatile
  private var reader: PdfReader? = null

  @Volatile
  private var disposed = false

  /** How long the file took to be read and opened, in milliseconds; for the dev command. */
  @Volatile
  var openMillis: Long = -1
    private set

  init {
    executor.execute {
      val start = System.nanoTime()
      val read = try { readPdfFile(file.toNioPath(), PDF_MAX_BYTES) } catch (_: Exception) { PdfRead.Unread }
      val opened = if (read is PdfRead.Bytes) openPdf(read.bytes, file.name) else PdfOpened.Problem(pdfReadWords(file.name, read))
      openMillis = (System.nanoTime() - start) / 1_000_000
      // The layout is read here, on the reader: a page tree that fails gives the tab its sentence, not an error.
      var problem = (opened as? PdfOpened.Problem)?.words
      val layout = (opened as? PdfOpened.Open)?.let { open ->
        try { open.document.layout() }
        catch (_: Exception) { null }
        catch (_: StackOverflowError) { null }
          ?: run {
            open.document.close()
            problem = "${file.name} is no PDF j3 can read."
            null
          }
      }
      val made = if (layout != null) PdfReader((opened as PdfOpened.Open).document, executor) else null
      reader = made
      // A tab closed while the file was read: [dispose] saw no reader, or sees this one; it is closed once.
      if (disposed) {
        made?.close()
        return@execute
      }
      ApplicationManager.getApplication().invokeLater {
        if (disposed) return@invokeLater
        panel.removeAll()
        panel.add(if (made != null && layout != null) PdfTabPanel(made, layout) else words(problem.orEmpty()), BorderLayout.CENTER)
        panel.revalidate()
        panel.repaint()
      }
    }
  }

  private fun words(text: String) = JLabel(text, SwingConstants.CENTER).apply { foreground = KitSwing.color(KitColor.InkMuted) }

  /** The PDF panel once the file is open; null before, and for a PDF that is not shown. For the dev command. */
  val pdfPanel: PdfTabPanel? get() = panel.components.firstOrNull() as? PdfTabPanel

  /** The words the tab shows in place of the PDF; for the dev command and tests. */
  val shownWords: String? get() = (panel.components.firstOrNull() as? JLabel)?.text

  override fun getComponent(): JComponent = panel
  override fun getPreferredFocusedComponent(): JComponent = pdfPanel?.pages ?: panel
  override fun getName(): String = "PDF"
  override fun getFile(): VirtualFile = file
  override fun setState(state: FileEditorState) {}
  override fun isModified(): Boolean = false
  override fun isValid(): Boolean = file.isValid
  override fun addPropertyChangeListener(listener: PropertyChangeListener) {}
  override fun removePropertyChangeListener(listener: PropertyChangeListener) {}
  override fun getTabActions() = fileTabActions()
  override fun dispose() {
    disposed = true
    val made = reader
    if (made != null) made.close() else executor.shutdown()
  }
}

/** PDF files of the j3 window open in [PdfFileEditor]. */
internal class PdfFileEditorProvider : FileEditorProvider, DumbAware {
  override fun accept(project: Project, file: VirtualFile): Boolean =
    file.isInLocalFileSystem && !file.isDirectory && isPdfName(file.name) && J3Workspace.isWorkspace(project)

  override fun acceptRequiresReadAction(): Boolean = false
  override fun createEditor(project: Project, file: VirtualFile): FileEditor = PdfFileEditor(file)
  override fun getEditorTypeId(): String = "J3PdfEditor"
  // No other editor of the platform opens a PDF beside this one, nor reads it past j3's cap.
  override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_OTHER_EDITORS
}


