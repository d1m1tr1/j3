package j3.ui.files

import com.intellij.ui.JBColor
import j3.ui.kit.KitColor
import j3.ui.chat.PictureType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.BorderLayout
import java.awt.Graphics2D
import java.awt.Point
import java.awt.Rectangle
import java.awt.image.BufferedImage
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JViewport
import javax.swing.SwingUtilities

/** M.3, board `Viewers` (1): a picture in its own tab. */
class PictureTabTest {
  private class RecordingContent(override val width: Int = 200, override val height: Int = 100) : PaneContent {
    override val checkered = false
    var drawn: Rectangle? = null

    override fun draw(g: Graphics2D, x: Int, y: Int, w: Int, h: Int) {
      drawn = Rectangle(x, y, w, h)
    }
  }

  private fun paint(pane: PicturePane): BufferedImage {
    val image = BufferedImage(pane.width, pane.height, BufferedImage.TYPE_INT_ARGB)
    val graphics = image.createGraphics()
    try {
      pane.paint(graphics)
    }
    finally {
      graphics.dispose()
    }
    return image
  }

  @Test
  fun `an open picture follows both theme changes without resetting zoom`() = SwingUtilities.invokeAndWait {
    val originalDark = !JBColor.isBright()
    try {
      JBColor.setDark(false)
      val tab = PictureTabPanel(RecordingContent(), "", "200 × 100 · PNG")
      tab.pick(1)
      tab.step(up = true)
      val bar = (tab.layout as BorderLayout).getLayoutComponent(BorderLayout.NORTH) as JComponent
      val labels = bar.components.filterIsInstance<JLabel>()
      fun divider(part: JComponent, y: Int): Int {
        val image = BufferedImage(80, 24, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        try {
          part.border.paintBorder(part, g, 0, 0, image.width, image.height)
        }
        finally {
          g.dispose()
        }
        return image.getRGB(40, y)
      }
      for (dark in listOf(false, true, false)) {
        JBColor.setDark(dark)
        SwingUtilities.updateComponentTreeUI(tab)
        assertEquals(java.awt.Color(KitColor.SurfaceIsland.of(dark)).rgb, tab.background.rgb)
        assertEquals(listOf("−", "125 %", "+"), labels.map { it.text })
        for (label in labels + tab.statusLine) assertEquals(java.awt.Color(KitColor.InkMuted.of(dark)).rgb, label.foreground.rgb)
        assertEquals(java.awt.Color(KitColor.Border.of(dark)).rgb, divider(bar, 23))
        assertEquals(java.awt.Color(KitColor.Border.of(dark)).rgb, divider(tab.statusLine, 0))
        assertEquals(125, tab.pane.shownPercent())
      }
    }
    finally {
      JBColor.setDark(originalDark)
    }
  }

  @Test
  fun `fit centres content at no more than full size and pinch leaves fit`() = SwingUtilities.invokeAndWait {
    val content = RecordingContent()
    val pane = PicturePane(content)
    pane.setSize(400, 400)
    assertEquals(100, pane.shownPercent())
    val padding = com.intellij.util.ui.JBUI.scale(12)
    pane.setSize(100 + 2 * padding, 400)
    assertEquals(50, pane.shownPercent())
    val image = paint(pane)
    assertEquals(Rectangle(padding, 175, 100, 50), content.drawn)
    assertEquals(image.getRGB(0, 0), image.getRGB(com.intellij.util.ui.JBUI.scale(8), 0))

    pane.setSize(400, 400)
    pane.zoomAt(2.0, Point(0, 0))
    assertFalse(pane.fit)
    assertEquals(200, pane.shownPercent())
  }

  @Test
  fun `a new drawing keeps the zoom and viewport and paints at its own size`() = SwingUtilities.invokeAndWait {
    val pane = PicturePane(RecordingContent())
    pane.fit = false
    pane.percent = 200
    val viewport = JViewport()
    viewport.setSize(120, 80)
    viewport.view = pane
    viewport.doLayout()
    viewport.viewPosition = Point(80, 40)
    val replacement = RecordingContent(250, 120)
    pane.content = replacement
    viewport.doLayout()
    assertEquals(Point(80, 40), viewport.viewPosition)
    assertFalse(pane.fit)
    assertEquals(200, pane.shownPercent())
    paint(pane)
    assertEquals(500, replacement.drawn?.width)
    assertEquals(240, replacement.drawn?.height)
  }

  @Test
  fun `fit lets the viewport reach both ends when one percent is still too large`() = SwingUtilities.invokeAndWait {
    val pane = PicturePane(RecordingContent(50_000, 60_000))
    val viewport = JViewport()
    viewport.setSize(300, 300)
    viewport.view = pane
    viewport.doLayout()
    val padding = com.intellij.util.ui.JBUI.scale(12)
    assertTrue(pane.fit)
    assertEquals(1, pane.shownPercent())
    assertEquals(500 + 2 * padding, pane.width)
    assertEquals(600 + 2 * padding, pane.height)
    val end = Point(pane.width - viewport.width, pane.height - viewport.height)
    viewport.viewPosition = end
    viewport.doLayout()
    assertEquals(end, viewport.viewPosition)
    pane.content = RecordingContent()
    viewport.doLayout()
    assertEquals(Point(0, 0), viewport.viewPosition)
    assertEquals(100, pane.shownPercent())
  }

  @Test
  fun `an image still paints on a checkered ground`() = SwingUtilities.invokeAndWait {
    val image = BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB)
    image.setRGB(1, 1, java.awt.Color.RED.rgb)
    val pane = PicturePane(image)
    pane.setSize(100, 100)
    val painted = paint(pane)
    assertEquals(java.awt.Color.RED.rgb, painted.getRGB(50, 50))
    assertTrue(painted.getRGB(0, 0) != painted.getRGB(com.intellij.util.ui.JBUI.scale(8), 0))
  }

  @Test
  fun `a file tab trusts j3's folder and the projects, not the whole home folder`() = j3.withTempHome { home ->
    val project = java.nio.file.Files.createDirectories(home.resolve("code").resolve("app"))
    j3.projects.J3Projects().add(project.toString())
    val roots = trustedRoots()
    assertTrue(home.toAbsolutePath().normalize() in roots, roots.toString())
    assertTrue(project.toAbsolutePath().normalize() in roots, roots.toString())
    assertFalse(java.nio.file.Path.of(System.getProperty("user.home")).toAbsolutePath().normalize() in roots, roots.toString())
    assertEquals(2, roots.size, roots.toString())
  }

  @Test
  fun `a picture that was attached to a message opens in the tab wherever it lies, also through a linked folder`() {
    val dir = java.nio.file.Files.createTempDirectory("j3-attached")
    try {
      val real = java.nio.file.Files.createDirectories(dir.resolve("real"))
      java.nio.file.Files.write(real.resolve("shot.png"), byteArrayOf(1, 2, 3))
      val linked = java.nio.file.Files.createSymbolicLink(dir.resolve("linked"), real).resolve("shot.png")
      // Not an attachment: below no root, a link on the way is refused.
      assertEquals(null, readPictureFile(linked, 100, roots = emptyList()))
      trustAttachment(linked.toString())
      assertTrue(byteArrayOf(1, 2, 3).contentEquals(readPictureFile(linked, 100, roots = attachedRoots(linked))))
      assertEquals(listOf(linked.parent.toAbsolutePath().normalize()), attachedRoots(linked))
      assertEquals(emptyList<java.nio.file.Path>(), attachedRoots(real.resolve("other.png")))
    }
    finally {
      dir.toFile().deleteRecursively()
    }
  }

  @Test
  fun `a copy in j3's folder opened from a message gets no root of its own`() = j3.withTempHome { home ->
    val copy = home.resolve("threads/t1/attachments/copied-1-1/shot.png")
    trustAttachment(copy.toString())
    assertEquals(emptyList<java.nio.file.Path>(), attachedRoots(copy))
  }

  @Test
  fun `the bar says the size, the kind and the bytes`() {
    assertEquals("1440 × 620 · PNG · 84 KB", pictureSizeLine(1440, 620, PictureType.PNG, 84 * 1024))
    assertEquals("16 × 16 · SVG · 900 B", pictureSizeLine(16, 16, PictureType.SVG, 900))
    assertEquals("4000 × 3000 · JPEG · 2.4 MB", pictureSizeLine(4000, 3000, PictureType.JPEG, (2.4 * 1024 * 1024).toLong()))
  }

  @Test
  fun `Fit fits the picture in the tab and never makes it larger than it is`() {
    assertEquals(50, fitPercent(2000, 1000, 1000, 800))
    assertEquals(100, fitPercent(200, 100, 1000, 800))
    assertEquals(25, fitPercent(1000, 4000, 1000, 1000))
  }

  @Test
  fun `minus and plus go from step to step, from wherever the zoom stands`() {
    assertEquals(125, zoomStep(100, up = true))
    assertEquals(75, zoomStep(100, up = false))
    // From a Fit of 42 %: the next step above, the next below.
    assertEquals(50, zoomStep(42, up = true))
    assertEquals(33, zoomStep(42, up = false))
    // At the ends it stays.
    assertEquals(800, zoomStep(800, up = true))
    assertEquals(10, zoomStep(10, up = false))
  }

  @Test
  fun `the pictures j3 opens in its own tab`() {
    for (name in listOf("a.png", "b.JPG", "c.jpeg", "d.gif", "e.webp", "f.svg")) assertTrue(isPictureName(name), name)
    for (name in listOf("a.txt", "png", "a.pdf", "a.png.md")) assertFalse(isPictureName(name), name)
  }

  @Test
  fun `M3 Codex - a picture is read only from the file itself, never through a link, and never past the cap`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
    val dir = dir.toRealPath()
    val outside = java.nio.file.Files.write(dir.resolve("outside.png"), byteArrayOf(1, 2, 3))
    val folder = java.nio.file.Files.createDirectories(dir.resolve("thread"))
    val link = java.nio.file.Files.createSymbolicLink(folder.resolve("shot.png"), outside)
    org.junit.jupiter.api.Assertions.assertNull(readPictureFile(link, 100))
    // A folder on the way that is a link is no way either.
    val linked = java.nio.file.Files.createSymbolicLink(dir.resolve("via"), folder)
    java.nio.file.Files.write(folder.resolve("own.png"), byteArrayOf(4, 5))
    org.junit.jupiter.api.Assertions.assertNull(readPictureFile(linked.resolve("own.png"), 100))
    assertEquals(listOf<Byte>(4, 5), readPictureFile(folder.resolve("own.png"), 100)?.toList())
    org.junit.jupiter.api.Assertions.assertNull(readPictureFile(folder.resolve("own.png"), 1))
  }

  @Test
  fun `a folder swapped for a link between the look and the read leads nowhere`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
    val dir = dir.toRealPath()
    val outside = java.nio.file.Files.createDirectories(dir.resolve("outside"))
    java.nio.file.Files.write(outside.resolve("a.png"), byteArrayOf(9, 9))
    val screens = java.nio.file.Files.createDirectories(dir.resolve("work/screens"))
    java.nio.file.Files.write(screens.resolve("a.png"), byteArrayOf(1))
    // Right after the path was looked at, the folder becomes a link out of it.
    val read = readPictureFile(screens.resolve("a.png"), 100) {
      java.nio.file.Files.delete(screens.resolve("a.png"))
      java.nio.file.Files.delete(screens)
      java.nio.file.Files.createSymbolicLink(screens, outside)
    }
    org.junit.jupiter.api.Assertions.assertNull(read, "read ${read?.toList()} through the link")
  }

  @Test
  fun `follow-up 1 - a project reached through a linked folder shows its pictures, and nothing below it may be a link`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
    val dir = dir.toRealPath()
    val project = java.nio.file.Files.createDirectories(dir.resolve("real/project/screens"))
    java.nio.file.Files.write(project.resolve("a.png"), byteArrayOf(7))
    // As /var and /tmp are on macOS: the folder the project is reached by is a link.
    val linked = java.nio.file.Files.createSymbolicLink(dir.resolve("link"), dir.resolve("real"))
    val root = linked.resolve("project")
    assertEquals(listOf<Byte>(7), readPictureFile(root.resolve("screens/a.png"), 100, roots = listOf(root))?.toList())
    // Without that root it is a link on the way, as before.
    org.junit.jupiter.api.Assertions.assertNull(readPictureFile(root.resolve("screens/a.png"), 100, roots = emptyList()))
    // Below the root, a folder swapped for a link after the look leads nowhere.
    val outside = java.nio.file.Files.createDirectories(dir.resolve("outside"))
    java.nio.file.Files.write(outside.resolve("a.png"), byteArrayOf(9))
    val read = readPictureFile(root.resolve("screens/a.png"), 100, roots = listOf(root)) {
      java.nio.file.Files.delete(project.resolve("a.png"))
      java.nio.file.Files.delete(project)
      java.nio.file.Files.createSymbolicLink(project, outside)
    }
    org.junit.jupiter.api.Assertions.assertNull(read)
    // A PDF of the same project, the same way.
    java.nio.file.Files.createDirectories(dir.resolve("real/project/docs"))
    java.nio.file.Files.write(dir.resolve("real/project/docs/a.pdf"), byteArrayOf(1, 2))
    assertTrue(readPdfFile(root.resolve("docs/a.pdf"), 100, roots = listOf(root)) is PdfRead.Bytes)
    assertEquals(PdfRead.Unread, readPdfFile(root.resolve("docs/a.pdf"), 100, roots = emptyList()))
  }

  @Test
  fun `follow-up Codex - a trusted root swapped for a link after it was resolved leads nowhere`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
    val dir = dir.toRealPath()
    val project = java.nio.file.Files.createDirectories(dir.resolve("real/project"))
    java.nio.file.Files.write(project.resolve("a.png"), byteArrayOf(1))
    val outside = java.nio.file.Files.createDirectories(dir.resolve("outside"))
    java.nio.file.Files.write(outside.resolve("a.png"), byteArrayOf(9))
    val linked = java.nio.file.Files.createSymbolicLink(dir.resolve("link"), dir.resolve("real"))
    val root = linked.resolve("project")
    val read = readPictureFile(root.resolve("a.png"), 100, roots = listOf(root)) {
      // The project itself becomes a link out, after the root was resolved.
      java.nio.file.Files.delete(project.resolve("a.png"))
      java.nio.file.Files.delete(project)
      java.nio.file.Files.createSymbolicLink(project, outside)
    }
    org.junit.jupiter.api.Assertions.assertNull(read, "read ${read?.toList()}")
  }

  // Issue #49: a picture of a commit, as the Git log hands it to the diff or to Open Repository Version, carries its own bytes.
  private val svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"4\" height=\"2\"><rect width=\"4\" height=\"2\"/></svg>".toByteArray()

  private class Revision(private val path: String, private val bytes: ByteArray) : com.intellij.openapi.vcs.changes.ByteBackedContentRevision {
    override fun getContentAsBytes(): ByteArray = bytes
    override fun getContent(): String = bytes.decodeToString()
    override fun getFile(): com.intellij.openapi.vcs.FilePath = com.intellij.openapi.vcs.LocalFilePath(path, false)
    override fun getRevisionNumber(): com.intellij.openapi.vcs.history.VcsRevisionNumber = com.intellij.openapi.vcs.history.VcsRevisionNumber.NULL
  }

  /** A file of no file system j3 knows, with bytes of its own: what a diff marks as its temporary side. */
  private class Marked(private val name: String, private val bytes: ByteArray, private val local: Boolean = false) : com.intellij.openapi.vfs.VirtualFile() {
    override fun isInLocalFileSystem(): Boolean = local
    override fun getName(): String = name
    // A file system that is not the local one.
    override fun getFileSystem(): com.intellij.openapi.vfs.VirtualFileSystem = com.intellij.testFramework.BinaryLightVirtualFile("x").fileSystem
    override fun getPath(): String = "/mem/$name"
    override fun isWritable(): Boolean = false
    override fun isDirectory(): Boolean = false
    override fun isValid(): Boolean = true
    override fun getParent(): com.intellij.openapi.vfs.VirtualFile? = null
    override fun getChildren(): Array<com.intellij.openapi.vfs.VirtualFile> = emptyArray()
    override fun getOutputStream(requestor: Any?, newModificationStamp: Long, newTimeStamp: Long): java.io.OutputStream = throw java.io.IOException("read only")
    override fun contentsToByteArray(): ByteArray = bytes
    override fun getTimeStamp(): Long = 0
    override fun getLength(): Long = bytes.size.toLong()
    override fun refresh(asynchronous: Boolean, recursive: Boolean, postRunnable: Runnable?) {}
    override fun getInputStream(): java.io.InputStream = bytes.inputStream()
  }

  @Test
  fun `issue 49 - the tab takes a picture of a commit that carries its own bytes, in a workspace and in the diff's default project`() {
    val light = com.intellij.testFramework.BinaryLightVirtualFile("logo.svg", svg)
    val version = com.intellij.openapi.vcs.vfs.ContentRevisionVirtualFile.create(Revision("/repo/pics/logo.svg", svg))
    val marked = Marked("dot.png", byteArrayOf(1)).also { it.putUserData(com.intellij.diff.util.DiffUtil.TEMP_FILE_KEY, true) }
    for (file in listOf(light, version, marked)) {
      assertTrue(pictureTabTakes(file, workspace = { true }, defaultProject = false), file.javaClass.simpleName)
      // The diff of a log with no project of its own asks the default project.
      assertTrue(pictureTabTakes(file, workspace = { false }, defaultProject = true), file.javaClass.simpleName)
      assertFalse(pictureTabTakes(file, workspace = { false }, defaultProject = false), file.javaClass.simpleName)
    }
  }

  @Test
  fun `issue 49 - a file of a commit that is no picture, or a file of no known kind, is still refused`() {
    assertFalse(pictureTabTakes(com.intellij.testFramework.BinaryLightVirtualFile("notes.txt", svg), workspace = { true }, defaultProject = true))
    assertFalse(pictureTabTakes(com.intellij.openapi.vcs.vfs.ContentRevisionVirtualFile.create(Revision("/repo/Main.kt", svg)), workspace = { true }, defaultProject = false))
    // Not a light file, no revision, no mark: neither its bytes nor its path are taken.
    assertFalse(pictureTabTakes(Marked("dot.png", byteArrayOf(1)), workspace = { true }, defaultProject = true))
  }

  @Test
  fun `Codex on 87ba201 - a marked diff file on the disk is read as a file on the disk, never by its bytes`() {
    // The diff also marks real temporary files: such a file goes through the checked reader, with its cap and its look at links.
    val marked = Marked("dot.png", byteArrayOf(1, 2, 3), local = true).also { it.putUserData(com.intellij.diff.util.DiffUtil.TEMP_FILE_KEY, true) }
    assertFalse(carriesOwnBytes(marked))
    org.junit.jupiter.api.Assertions.assertNull(pictureFileBytes(marked, 100))
    assertFalse(pictureTabTakes(marked, workspace = { false }, defaultProject = true))
    assertTrue(pictureTabTakes(marked, workspace = { true }, defaultProject = false))
  }

  @Test
  fun `issue 49 - a picture of a commit is read from its own bytes, never from the disk, and not past the cap`() {
    val light = com.intellij.testFramework.BinaryLightVirtualFile("logo.svg", svg)
    assertTrue(svg.contentEquals(pictureFileBytes(light, 1000)))
    val version = com.intellij.openapi.vcs.vfs.ContentRevisionVirtualFile.create(Revision("/nowhere-on-disk/logo.svg", svg))
    assertTrue(svg.contentEquals(pictureFileBytes(version, 1000)))
    org.junit.jupiter.api.Assertions.assertNull(pictureFileBytes(light, svg.size - 1))
    org.junit.jupiter.api.Assertions.assertNull(pictureFileBytes(version, svg.size - 1))
    // What the tab gets is a picture j3 draws, never the words of a file that cannot be read.
    assertEquals(PictureType.SVG, j3.ui.chat.pictureType(pictureFileBytes(version, 1000)!!))
  }
}
