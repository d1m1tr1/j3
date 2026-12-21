package j3.ui.files

import androidx.compose.ui.graphics.toAwtImage
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import j3.ui.chat.PictureType
import j3.ui.kit.DocumentSurface
import j3.ui.kit.KitColor
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing
import j3.ui.kit.KitSwingType
import j3.workspace.J3Workspace
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Cursor
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.beans.PropertyChangeListener
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.SwingConstants

/*
 * A picture in a tab of its own (board `Viewers`, 1): Fit and 100 % as underlined tabs, − zoom + at the right of
 * the bar above, the picture on a checkered ground, and its size, kind and bytes in the bar under it. Drawn by j3;
 * nothing is sent anywhere. A changed picture in Changes shows its two sides with the same pane ([PicturePane]).
 */

private val PICTURE_ENDINGS = setOf("png", "jpg", "jpeg", "gif", "webp", "svg")

/** Whether a file of [name] opens in j3's picture tab: PNG, JPEG, GIF, WebP, SVG by its ending. */
fun isPictureName(name: String): Boolean {
  val dot = name.lastIndexOf('.')
  return dot > 0 && name.substring(dot + 1).lowercase() in PICTURE_ENDINGS
}

/** The bar under a picture: `1440 × 620 · PNG · 84 KB`. */
fun pictureSizeLine(width: Int, height: Int, type: PictureType, bytes: Long): String {
  val size = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${Math.round(bytes / 1024.0)} KB"
    else -> String.format(java.util.Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
  }
  return "$width × $height · ${type.label} · $size"
}

fun pictureSizeLine(width: Int, height: Int, type: PictureType, bytes: Int): String = pictureSizeLine(width, height, type, bytes.toLong())

/** The zoom, in percent, at which a picture of [width] × [height] fits a box of [boxWidth] × [boxHeight]; never above 100. */
fun fitPercent(width: Int, height: Int, boxWidth: Int, boxHeight: Int): Int {
  if (width <= 0 || height <= 0 || boxWidth <= 0 || boxHeight <= 0) return 100
  val scale = minOf(boxWidth.toDouble() / width, boxHeight.toDouble() / height, 1.0)
  return (scale * 100).toInt().coerceAtLeast(1)
}

private val ZOOM_STEPS = listOf(10, 25, 33, 50, 67, 75, 100, 125, 150, 200, 300, 400, 800)

/** The ends of the zoom of a picture, in percent: the first and the last of the steps. */
internal const val ZOOM_MIN = 10
internal const val ZOOM_MAX = 800

/** The least zoom of a pinch from [percent]: [ZOOM_MIN], and not above a Fit that shows the picture smaller. */
fun pictureZoomMin(percent: Int): Int = minOf(ZOOM_MIN, percent.coerceAtLeast(1))

/** The next zoom step above or below [percent]: from wherever it stands, a Fit of 42 % too. Stays at the ends. */
fun zoomStep(percent: Int, up: Boolean): Int =
  if (up) ZOOM_STEPS.firstOrNull { it > percent } ?: ZOOM_STEPS.last() else ZOOM_STEPS.lastOrNull { it < percent } ?: ZOOM_STEPS.first()

/**
 * The folders a file tab trusts as they are, links on the way to them too: j3's own folder and j3's projects, not the
 * whole home folder of the user. On macOS `/var`, `/tmp` and `/etc` are links into `/private`: a project there is
 * reached through one.
 */
internal fun trustedRoots(): List<java.nio.file.Path> =
  (listOfNotNull(runCatching { j3.J3Paths.home().toString() }.getOrNull()) + runCatching { j3.projects.J3Projects().list() }.getOrDefault(emptyList()))
    .mapNotNull { runCatching { java.nio.file.Path.of(it).toAbsolutePath().normalize() }.getOrNull() }

/** The pictures that the user attached to a message and opened from it in this run, by their path made normal. */
private val attached = java.util.concurrent.ConcurrentHashMap.newKeySet<java.nio.file.Path>()

/** Notes that [path] is a file the user attached to a message: the file tabs trust it where it lies ([attachedRoots]). */
fun trustAttachment(path: String) {
  runCatching { java.nio.file.Path.of(path).toAbsolutePath().normalize() }.getOrNull()?.let { attached.add(it) }
}

/** The folder of an attachment at [path], as a root that a file tab trusts with links on the way to it; none for any other file. */
fun attachedRoots(path: java.nio.file.Path): List<java.nio.file.Path> =
  // A copy in j3's folder gets no root of its own: it is read strictly below j3's folder.
  runCatching { path.toAbsolutePath().normalize() }.getOrNull()?.takeIf { it in attached && !j3.ui.chat.inJ3Folder(it.toString()) }?.parent?.let { listOf(it) } ?: emptyList()

/** The folder of the attachment [path] of a sent message: the user picked the file, so it is trusted where it lies. */
fun attachedFolder(path: String): List<java.nio.file.Path> =
  runCatching { java.nio.file.Path.of(path).toAbsolutePath().normalize().parent }.getOrNull()?.let { listOf(it) } ?: emptyList()

/**
 * Up to [limit] bytes of the file [path], read strictly below a trusted root: the deepest of [roots] it lies in is
 * resolved once, and below it each folder is opened from the one above, no link followed — a folder swapped for a
 * link after the look leads nowhere. A path under no root must have no link on the way at all. Throws when it cannot be read.
 */
internal fun readBelowRoot(path: java.nio.file.Path, limit: Int, roots: List<java.nio.file.Path>, afterLook: () -> Unit = {}): ByteArray {
  val whole = path.toAbsolutePath().normalize()
  val root = roots.filter { whole.startsWith(it) && whole != it }.maxByOrNull { it.nameCount }
  val (top, below) = if (root != null) root.toRealPath() to root.relativize(whole).joinToString("/")
    else {
      // No link anywhere on the way: the path as written is the place it names.
      if (whole.toRealPath() != whole) throw java.nio.file.NoSuchFileException(whole.toString())
      whole.root to whole.root.relativize(whole).joinToString("/")
    }
  afterLook()
  return j3.changes.readInside(top, below, strict = true, rootIsReal = true) { channel -> java.nio.channels.Channels.newInputStream(channel).readNBytes(limit) }
}

/** The bytes of the picture file [path], at most [max]; null for a link on the way below a trusted root, a file past [max], or one that cannot be read. */
fun readPictureFile(
  path: java.nio.file.Path, max: Int, roots: List<java.nio.file.Path> = trustedRoots(),
  /** For a test: what happens between the look at the path and the read. */ afterLook: () -> Unit = {},
): ByteArray? = try {
  readBelowRoot(path, max + 1, roots, afterLook).takeIf { it.size <= max }
}
catch (_: Exception) {
  null
}

/** [bytes] as a picture j3 draws, with what the bar says of it; null when they are no picture j3 reads. */
internal fun pictureImage(bytes: ByteArray): Pair<BufferedImage, j3.ui.chat.Picture>? {
  val picture = j3.ui.chat.decodePicture(bytes) ?: return null
  return picture.bitmap.toAwtImage() to picture
}

private fun shade(shade: j3.ui.Shade): Color = JBColor(shade.light, shade.dark)

/** A picture or diagram at its natural size. The pane supplies its position and zoomed size. */
internal interface PaneContent {
  val width: Int
  val height: Int
  val checkered: Boolean
  fun draw(g: Graphics2D, x: Int, y: Int, w: Int, h: Int)
}

internal class ImageContent(val image: BufferedImage) : PaneContent {
  override val width = image.width
  override val height = image.height
  override val checkered = true

  override fun draw(g: Graphics2D, x: Int, y: Int, w: Int, h: Int) {
    val filter = if (w < width || h < height) RenderingHints.VALUE_INTERPOLATION_BILINEAR
    else RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, filter)
    g.drawImage(image, x, y, w, h, null)
  }
}

/** Replacing the drawing in the same pane keeps its zoom and the viewport's scroll position. */
internal class PicturePane(
  content: PaneContent?,
  private val missing: String = "",
  private val onContentChanged: () -> Unit = {},
) : JComponent() {
  // A missing image uses the nullable content constructor, so PicturePane(null, message) is unambiguous.
  constructor(image: BufferedImage, missing: String = "") : this(ImageContent(image), missing)

  var checkeredWhenEmpty = true
  var content: PaneContent? = content
    set(value) {
      field = value
      revalidate()
      repaint()
      onContentChanged()
    }
  var fit = true
    set(value) { field = value; revalidate(); repaint() }
  var percent = 100
    set(value) { field = value; revalidate(); repaint() }

  /** The zoom the picture is drawn at now. */
  fun shownPercent(): Int {
    val item = content ?: return percent
    return if (fit) fitPercent(item.width, item.height, width - 2 * PAD, height - 2 * PAD) else percent
  }

  /**
   * Zooms by [scale] about the point [at] of the pane, and gives where that point of the picture stands afterwards.
   * The zoom leaves Fit. With no picture, nothing changes.
   */
  fun zoomAt(scale: Double, at: java.awt.Point): java.awt.Point {
    val item = content ?: return at
    val before = shownPercent()
    val after = pinchPercent(before, scale, pictureZoomMin(before), ZOOM_MAX)
    val box = parent?.size ?: size
    // The pane is as large as its picture with the pad round it, and as its viewport at least.
    fun origin(pane: Int, side: Int, percent: Int) = pictureOrigin(maxOf(pane, drawn(side, percent) + 2 * PAD), drawn(side, percent), PAD)
    val moved = java.awt.Point(
      pinchPoint(at.x, pictureOrigin(width, drawn(item.width, before), PAD), origin(box.width, item.width, after), before, after),
      pinchPoint(at.y, pictureOrigin(height, drawn(item.height, before), PAD), origin(box.height, item.height, after), before, after),
    )
    fit = false
    percent = after
    return moved
  }

  private fun drawn(side: Int, percent: Int): Int =
    (side.toLong() * percent / 100).coerceIn(1L, Int.MAX_VALUE.toLong() - 2 * PAD).toInt()

  override fun getPreferredSize(): java.awt.Dimension {
    val item = content
    if (item == null || fit) {
      val minimum = java.awt.Dimension(KitSwing.space(DocumentSurface.previewMinWidth), KitSwing.space(DocumentSurface.previewMinHeight))
      // Fit stops at 1%. The viewport must still be able to scroll to the far edge of a large drawing.
      if (item != null) {
        minimum.width = maxOf(minimum.width, drawn(item.width, 1) + 2 * PAD)
        minimum.height = maxOf(minimum.height, drawn(item.height, 1) + 2 * PAD)
      }
      return minimum
    }
    return java.awt.Dimension(drawn(item.width, percent) + 2 * PAD, drawn(item.height, percent) + 2 * PAD)
  }

  override fun paintComponent(g: Graphics) {
    val g2 = g.create() as Graphics2D
    try {
      val item = content
      if (item?.checkered ?: checkeredWhenEmpty) paintChecks(g2)
      else {
        g2.color = shade(j3.ui.kit.DiagramShades.ground)
        g2.fillRect(0, 0, width, height)
      }
      if (item == null) {
        g2.color = KitSwing.color(KitColor.InkMuted)
        g2.font = UIUtil.getLabelFont()
        val words = g2.fontMetrics.stringWidth(missing)
        g2.drawString(missing, (width - words) / 2, height / 2)
        return
      }
      val shown = shownPercent()
      val w = drawn(item.width, shown)
      val h = drawn(item.height, shown)
      item.draw(g2, ((width - w) / 2).coerceAtLeast(PAD), ((height - h) / 2).coerceAtLeast(PAD), w, h)
    }
    finally {
      g2.dispose()
    }
  }

  private fun paintChecks(g2: Graphics2D) {
    val square = JBUI.scale(KitSpace.s2)
    val a = KitSwing.color(KitColor.SurfaceControl)
    val b = KitSwing.color(KitColor.SurfaceIsland)
    // Only what is to be painted: a picture zoomed far in is a large pane.
    val clip = g2.clipBounds ?: java.awt.Rectangle(0, 0, width, height)
    val fromX = clip.x / square * square
    val fromY = clip.y / square * square
    for (y in fromY until minOf(height, clip.y + clip.height) step square) {
      for (x in fromX until minOf(width, clip.x + clip.width) step square) {
        g2.color = if (((x / square) + (y / square)) % 2 == 0) a else b
        g2.fillRect(x, y, square, square)
      }
    }
  }

  private companion object {
    val PAD = JBUI.scale(KitSpace.s3)
  }
}

/** A word of the bar that is pressed: `−`, `+`. */
private fun pressWord(text: String, tip: String, onPress: () -> Unit): JLabel = JLabel(text).apply {
  foreground = KitSwing.color(KitColor.InkMuted)
  font = KitSwingType().secondary
  toolTipText = tip
  cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
  addMouseListener(j3.ui.ReleaseClick(j3.ui.ReleaseClick.slop(), at = { Unit }) { _, _ -> onPress() })
}

/** The picture tab's panel: the bar with Fit / 100 % and the zoom, the picture, and the size line under it. */
internal class PictureTabPanel(content: PaneContent?, missing: String, line: String) : JPanel(BorderLayout()) {
  constructor(read: Pair<BufferedImage, j3.ui.chat.Picture>?, missing: String) : this(
    read?.first?.let(::ImageContent), missing, read?.second?.let { pictureSizeLine(it.width, it.height, it.type, it.bytes) }.orEmpty(),
  )

  val pane = PicturePane(content, missing) { said() }
  val statusLine = JLabel(line)
  private val tabs = j3.ui.J3Tabs { pick(it) }
  private val zoom = JLabel("100 %").apply { foreground = KitSwing.color(KitColor.InkMuted); font = KitSwingType().secondary }

  init {
    background = KitSwing.color(KitColor.SurfaceIsland)
    val bar = JPanel(FlowLayout(FlowLayout.RIGHT, JBUI.scale(KitSpace.s3), JBUI.scale(KitSpace.s1))).apply {
      isOpaque = false
      border = JBUI.Borders.customLineBottom(KitSwing.color(KitColor.Border))
      add(tabs)
      add(pressWord("−", "Zoom out") { step(up = false) })
      add(zoom)
      add(pressWord("+", "Zoom in") { step(up = true) })
    }
    statusLine.apply {
      foreground = KitSwing.color(KitColor.InkMuted)
      font = KitSwingType().secondary
      horizontalAlignment = SwingConstants.LEFT
      border = JBUI.Borders.compound(JBUI.Borders.customLineTop(KitSwing.color(KitColor.Border)), JBUI.Borders.empty(KitSpace.s1, KitSpace.s3))
    }
    add(bar, BorderLayout.NORTH)
    add(com.intellij.ui.components.JBScrollPane(pane).apply { border = JBUI.Borders.empty() }, BorderLayout.CENTER)
    add(statusLine, BorderLayout.SOUTH)
    pick(0)
    // A pinch on the trackpad, and the wheel with the zoom key.
    installZoom(pane) { scale, at -> pane.zoomAt(scale, at).also { said() } }
    pane.addComponentListener(object : java.awt.event.ComponentAdapter() {
      override fun componentResized(e: java.awt.event.ComponentEvent) = said()
    })
  }

  /** Fit (0) or 100 % (1). */
  fun pick(index: Int) {
    pane.fit = index == 0
    if (index == 1) pane.percent = 100
    said()
  }

  fun step(up: Boolean) {
    val next = zoomStep(pane.shownPercent(), up)
    pane.fit = false
    pane.percent = next
    said()
  }

  private fun said() {
    tabs.show(listOf(j3.ui.TabWord("Fit"), j3.ui.TabWord("100 %")), if (pane.fit) 0 else if (pane.percent == 100) 1 else -1)
    zoom.text = "${pane.shownPercent()} %"
  }
}

/** The words of a picture that was not read ([bytes] null) or is no picture j3 draws. */
internal fun pictureMissing(name: String, read: Boolean): String = if (!read) "$name cannot be read." else "$name is no picture j3 can draw."

/**
 * The tab of a picture file. The file is read ([pictureFileBytes]: at most [j3.ui.chat.PICTURE_MAX_BYTES], through no link) and drawn
 * off the UI thread; the tab says `Reading…` until then.
 */
internal class PictureFileEditor(private val file: VirtualFile) : UserDataHolderBase(), FileEditor {
  private val panel = JPanel(BorderLayout()).apply {
    background = KitSwing.color(KitColor.SurfaceIsland)
    // A tab that is not shown still counts toward the least width of its editor window: the bar and the line of
    // words of the picture would keep a split from giving this window less (#78).
    minimumSize = java.awt.Dimension(0, 0)
    add(JLabel("Reading…", SwingConstants.CENTER).apply { foreground = KitSwing.color(KitColor.InkMuted) }, BorderLayout.CENTER)
  }

  init {
    com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread {
      val bytes = pictureFileBytes(file)
      val drawn = bytes?.let { pictureImage(it) }
      val missing = pictureMissing(file.name, bytes != null)
      com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater {
        panel.removeAll()
        panel.add(PictureTabPanel(drawn, missing), BorderLayout.CENTER)
        panel.revalidate()
        panel.repaint()
      }
    }
  }

  /** The picture panel once the file is read; null before. For the dev command. */
  val picturePanel: PictureTabPanel? get() = panel.components.firstOrNull() as? PictureTabPanel

  override fun getComponent(): JComponent = panel
  override fun getPreferredFocusedComponent(): JComponent = panel
  override fun getName(): String = "Picture"
  override fun getFile(): VirtualFile = file
  override fun setState(state: FileEditorState) {}
  override fun isModified(): Boolean = false
  override fun isValid(): Boolean = file.isValid
  override fun addPropertyChangeListener(listener: PropertyChangeListener) {}
  override fun removePropertyChangeListener(listener: PropertyChangeListener) {}
  override fun getTabActions() = fileTabActions()
  override fun dispose() {}
}

/**
 * Whether [file] holds its bytes itself and is no file on the disk: a side of a diff, or a version of a commit that
 * the Git log opens. Such bytes come from git, so no root is asked for them. The diff also marks a real temporary file
 * as its side: a file of the local file system is always read as a file on the disk.
 */
internal fun carriesOwnBytes(file: VirtualFile): Boolean =
  file is com.intellij.testFramework.LightVirtualFileBase || file is com.intellij.openapi.vcs.vfs.ContentRevisionVirtualFile ||
  (file.getUserData(com.intellij.diff.util.DiffUtil.TEMP_FILE_KEY) == true && !file.isInLocalFileSystem)

/**
 * Whether the picture tab opens [file]: a picture by its name, of the j3 window ([workspace]). A picture that carries
 * its own bytes ([carriesOwnBytes]) is also taken for the default project, which the diff asks when its window gives
 * it no project. A file on the disk must be in the local file system; any other file is refused.
 */
internal fun pictureTabTakes(file: VirtualFile, workspace: () -> Boolean, defaultProject: Boolean): Boolean {
  if (file.isDirectory || !isPictureName(file.name)) return false
  if (carriesOwnBytes(file)) return defaultProject || workspace()
  return file.isInLocalFileSystem && workspace()
}

/**
 * The bytes of the picture [file], at most [max]; null for a file past [max], or one that cannot be read. A file that
 * carries its own bytes gives them; a file on the disk is read as [readPictureFile] reads it. Off the UI thread.
 */
internal fun pictureFileBytes(file: VirtualFile, max: Int = j3.ui.chat.PICTURE_MAX_BYTES): ByteArray? = try {
  if (carriesOwnBytes(file)) {
    if (file.length > max) null else file.contentsToByteArray().takeIf { it.isNotEmpty() && it.size <= max }
  }
  else file.toNioPath().let { readPictureFile(it, max, trustedRoots() + attachedRoots(it)) }
}
catch (_: Exception) {
  null
}

/** PNG, JPEG, GIF, WebP and SVG files of the j3 window, also those of a commit, open in [PictureFileEditor]. */
internal class PictureFileEditorProvider : FileEditorProvider, DumbAware {
  override fun accept(project: Project, file: VirtualFile): Boolean =
    pictureTabTakes(file, workspace = { J3Workspace.isWorkspace(project) }, defaultProject = project.isDefault)

  override fun acceptRequiresReadAction(): Boolean = false
  override fun createEditor(project: Project, file: VirtualFile): FileEditor = PictureFileEditor(file)
  override fun getEditorTypeId(): String = "J3PictureEditor"
  // No other editor of the platform opens a picture beside this one, nor reads it past j3's cap.
  override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_OTHER_EDITORS
}
