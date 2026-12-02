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
import j3.ui.J3Palette
import j3.ui.Shade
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

/** Each place [query] stands in the texts of [pages], small and capital letters alike. Blank finds nothing. */
fun pdfFind(pages: List<String>, query: String): List<PdfHit> {
  if (query.isBlank()) return emptyList()
  val hits = ArrayList<PdfHit>()
  for ((page, text) in pages.withIndex()) {
    var from = 0
    while (true) {
      val at = text.indexOf(query, from, ignoreCase = true)
      if (at < 0) break
      hits += PdfHit(page, at, at + query.length)
      from = at + query.length
    }
  }
  return hits
}

/**
 * The text of a page and the box of each of its letters, in points from the top left of the page. A space or a line
 * break that the reader put in has no box (null).
 */
class PdfPageText(val text: String, val boxes: List<Rectangle2D.Float?>) {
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

/** The bytes of the PDF file [path], at most [max]; [PdfRead.Unread] for a link on the way or a file not read. */
fun readPdfFile(path: Path, max: Int): PdfRead = try {
  val whole = path.toAbsolutePath().normalize()
  // No link anywhere on the way: the path as written is the place it names.
  if (whole.toRealPath() != whole) PdfRead.Unread
  else java.nio.file.Files.newByteChannel(whole, java.nio.file.StandardOpenOption.READ, java.nio.file.LinkOption.NOFOLLOW_LINKS).use { channel ->
    val bytes = java.nio.channels.Channels.newInputStream(channel).readNBytes(max + 1)
    if (bytes.size > max) PdfRead.TooLarge else PdfRead.Bytes(bytes)
  }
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

private fun shade(shade: Shade): Color = Color(if (com.intellij.ui.JBColor.isBright()) shade.light else shade.dark)

/** The ground behind the pages (board: `#18191B`). */
private val PAGES_GROUND = Shade(0xE6E7EA, 0x18191B)

/** The outline of the page that is in front, among the small pictures (board: `#3574F0`). */
private val PICKED = Color(0x3574F0)

/** A word of the bar that is pressed: ‹, ›, −, +. */
private fun pressWord(text: String, tip: String, onPress: () -> Unit): JLabel = JLabel(text).apply {
  foreground = shade(J3Palette.dim)
  font = JBUI.Fonts.smallFont()
  toolTipText = tip
  cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
  addMouseListener(object : MouseAdapter() {
    override fun mouseClicked(e: MouseEvent) = onPress()
  })
}

/**
 * The reader of one PDF: every call to [document] runs on [reader], one at a time, since the library is not made
 * for more. What it gives is shown on the UI thread.
 */
internal class PdfReader(val document: PdfDocument, private val reader: ExecutorService) {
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
internal class PdfPagesPane(private val reader: PdfReader, private val shown: Int, private val onChange: () -> Unit) : JComponent(), Scrollable, UiDataProvider {
  private val sizes = (0 until shown).map { reader.document.pageSize(it) }
  private val cache = PdfPageCache(PDF_CACHE_BYTES)
  private val asked = HashSet<Pair<Int, Int>>()
  private val texts = HashMap<Int, PdfPageText>()
  private val failed = HashSet<Int>()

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
        val page = pageAt(e.y) ?: return
        dragFrom = page to pointOn(page, e.x, e.y)
        selection = null
        text(page) {}
        repaint()
      }

      override fun mouseDragged(e: MouseEvent) {
        val (page, from) = dragFrom ?: return
        val text = texts[page] ?: return
        selection = text.range(from, pointOn(page, e.x, e.y))?.let { page to it }
        repaint()
      }
    }
    addMouseListener(mouse)
    addMouseMotionListener(mouse)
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
    reader.ask({ it.text(page) }) { result -> result.onSuccess { texts[page] = it; then(it) } }
  }

  /** The texts of all shown pages, read on the reader; [then] with them. A page whose text fails has none. */
  fun allTexts(then: (List<String>) -> Unit) {
    if (texts.size == shown) { then((0 until shown).map { texts[it]!!.text }); return }
    val known = HashMap(texts)
    reader.ask({ document -> (0 until shown).map { known[it] ?: try { document.text(it) } catch (_: Exception) { PdfPageText("", emptyList()) } } }) { result ->
      result.onSuccess { all ->
        all.forEachIndexed { page, text -> texts[page] = text }
        then(all.map { it.text })
      }
    }
  }

  /** The box of [page] in this pane. */
  fun pageBox(page: Int): Rectangle {
    var y = JBUI.scale(PDF_PANE_PAD)
    for (i in 0 until page) y += shownHeight(i) + JBUI.scale(PDF_PANE_PAD)
    val w = shownWidth(page)
    return Rectangle(((width - w) / 2).coerceAtLeast(JBUI.scale(PDF_PANE_PAD)), y, w, shownHeight(page))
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
      g2.color = shade(PAGES_GROUND)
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
          g2.color = Color(0xF4F4F2)
          g2.fillRect(box.x, box.y, box.width, box.height)
          if (page in failed) {
            g2.color = Color(0x6C707E)
            g2.font = UIUtil.getLabelFont()
            val words = "This page cannot be drawn."
            g2.drawString(words, box.x + (box.width - g2.fontMetrics.stringWidth(words)) / 2, box.y + box.height / 2)
          }
        }
        val scale = pdfRenderScale(sizes[page].width, sizes[page].height, percent, screen)
        val pixels = Math.round(sizes[page].width * scale).toInt()
        if (page !in failed && (image == null || image.width != pixels)) draw(page, scale, pixels)
        marks(g2, page, box)
      }
    }
    finally {
      g2.dispose()
    }
  }

  /** The found passages and the selection on [page]. */
  private fun marks(g2: Graphics2D, page: Int, box: Rectangle) {
    val text = texts[page] ?: return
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
      fill(found.start until found.end, if (index == hit) Color(255, 150, 0, 140) else Color(255, 210, 0, 90))
    }
    selection?.takeIf { it.first == page }?.let { fill(it.second, Color(53, 116, 240, 90)) }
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
      result.onSuccess { image -> if (image != null) { cache.put(page, image); repaint(pageBox(page)) } }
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
  override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int = JBUI.scale(24)
  override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int =
    if (orientation == SwingConstants.VERTICAL) visibleRect.height - JBUI.scale(24) else visibleRect.width
  override fun getScrollableTracksViewportWidth(): Boolean = parent is javax.swing.JViewport && parent.width > preferredSize.width
  override fun getScrollableTracksViewportHeight(): Boolean = false
}

/** The small pictures of the pages at the left: 46 points wide, the page in front outlined. */
internal class PdfThumbnails(private val reader: PdfReader, private val shown: Int, private val onPick: (Int) -> Unit) : JComponent() {
  private val sizes = (0 until shown).map { reader.document.pageSize(it) }
  private val cache = PdfPageCache(PDF_CACHE_BYTES / 8)
  private val asked = HashSet<Int>()

  var picked: Int = 0
    set(value) {
      if (field == value) return
      field = value
      repaint()
      scrollRectToVisible(box(value).apply { grow(0, JBUI.scale(GAP)) })
    }

  init {
    isOpaque = false
    addMouseListener(object : MouseAdapter() {
      override fun mouseClicked(e: MouseEvent) {
        (0 until shown).firstOrNull { box(it).apply { grow(JBUI.scale(GAP), JBUI.scale(GAP) / 2) }.contains(e.point) }?.let(onPick)
      }
    })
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
    Dimension(JBUI.scale(COLUMN), (0 until shown).sumOf { heightOf(it) + JBUI.scale(GAP) } + JBUI.scale(GAP))

  override fun paintComponent(g: Graphics) {
    val g2 = g.create() as Graphics2D
    try {
      g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
      val clip = (g2.clipBounds ?: Rectangle(0, 0, width, height)).apply { grow(0, JBUI.scale(4)) }
      val screen = com.intellij.ui.scale.JBUIScale.sysScale(this).toDouble()
      for (page in 0 until shown) {
        val box = box(page)
        if (!box.intersects(clip)) continue
        // The board: the page in front at 0.9, the others at 0.5.
        g2.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, if (page == picked) 0.9f else 0.5f)
        val image = cache.get(page)
        if (image != null) g2.drawImage(image, box.x, box.y, box.width, box.height, null)
        else {
          g2.color = Color(0xDFE1E5)
          g2.fillRect(box.x, box.y, box.width, box.height)
          draw(page, JBUI.scale(WIDTH) * screen / sizes[page].width)
        }
        g2.composite = AlphaComposite.SrcOver
        if (page == picked) {
          g2.color = PICKED
          g2.stroke = BasicStroke(JBUI.scale(2).toFloat())
          val o = JBUI.scale(1)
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
    reader.ask({ document -> document.render(page, scale) }) { result ->
      result.onSuccess { cache.put(page, it); repaint() }
    }
  }

  private companion object {
    const val WIDTH = 46
    const val GAP = 8
    const val COLUMN = 80
  }
}

/** The PDF tab's panel: the bar, the small pictures at the left, the pages, and the cap line when a cap holds. */
internal class PdfTabPanel(private val reader: PdfReader) : JPanel(BorderLayout()) {
  private val count = reader.document.pageCount
  private val shown = pdfShownPages(count)
  val pages = PdfPagesPane(reader, shown) { said() }
  val thumbnails = PdfThumbnails(reader, shown) { go(it) }
  private val scroll = JBScrollPane(pages).apply { border = JBUI.Borders.empty() }
  private val pageLine = JLabel(pdfPageLine(1, count)).apply { foreground = shade(J3Palette.dim); font = JBUI.Fonts.smallFont() }
  private val zoom = pressWord("Fit width", "Fit width") { fitWidth() }
  private val capLine = JLabel().apply {
    foreground = shade(J3Palette.dim)
    font = JBUI.Fonts.smallFont()
    border = JBUI.Borders.compound(JBUI.Borders.customLineTop(shade(J3Palette.hover)), JBUI.Borders.empty(4, 10))
  }
  val findField = JTextField(16).apply { isVisible = false; toolTipText = "Find in the PDF" }
  private val findCount = JLabel().apply { foreground = shade(J3Palette.dim); font = JBUI.Fonts.smallFont(); isVisible = false }

  /** Whether the zoom follows the width of the tab. */
  var fit: Boolean = true
    private set

  init {
    background = shade(J3Palette.panel)
    val gap = JBUI.scale(10)
    val arrows = JPanel(FlowLayout(FlowLayout.CENTER, JBUI.scale(6), 0)).apply {
      isOpaque = false
      add(pressWord("‹", "Page before") { go(current() - 1) })
      add(pressWord("›", "Page after") { go(current() + 1) })
    }
    val bar = JPanel(FlowLayout(FlowLayout.RIGHT, gap, JBUI.scale(4))).apply {
      isOpaque = false
      border = JBUI.Borders.customLineBottom(shade(J3Palette.hover))
      add(findField)
      add(findCount)
      add(pageLine)
      add(arrows)
      add(pressWord("−", "Zoom out") { step(up = false) })
      add(zoom)
      add(pressWord("+", "Zoom in") { step(up = true) })
    }
    val left = JBScrollPane(thumbnails).apply {
      border = JBUI.Borders.customLineRight(shade(J3Palette.hover))
      viewport.isOpaque = false
      isOpaque = false
      horizontalScrollBarPolicy = JBScrollPane.HORIZONTAL_SCROLLBAR_NEVER
      preferredSize = Dimension(JBUI.scale(80), 0)
    }
    scroll.viewport.background = shade(PAGES_GROUND)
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

  /** Finds [query] on the shown pages; the first passage comes into sight. [then] when the passages are known. */
  fun find(query: String, then: () -> Unit = {}) {
    pages.allTexts { texts ->
      if (findField.text != query && findField.isVisible) return@allTexts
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
    findCount.text = when {
      findField.text.isBlank() -> ""
      hits.isEmpty() -> "Not found"
      else -> "${pages.hit + 1} of ${hits.size}"
    }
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
    background = shade(J3Palette.panel)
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
      val made = (opened as? PdfOpened.Open)?.let { PdfReader(it.document, executor) }
      reader = made
      // A tab closed while the file was read: [dispose] saw no reader, or sees this one; it is closed once.
      if (disposed) {
        made?.close()
        return@execute
      }
      ApplicationManager.getApplication().invokeLater {
        if (disposed) return@invokeLater
        panel.removeAll()
        panel.add(if (made != null) PdfTabPanel(made) else words((opened as PdfOpened.Problem).words), BorderLayout.CENTER)
        panel.revalidate()
        panel.repaint()
      }
    }
  }

  private fun words(text: String) = JLabel(text, SwingConstants.CENTER).apply { foreground = shade(J3Palette.dim) }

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
