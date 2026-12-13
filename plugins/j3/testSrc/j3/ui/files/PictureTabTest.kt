package j3.ui.files

import j3.ui.chat.PictureType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** M.3, board `Viewers` (1): a picture in its own tab. */
class PictureTabTest {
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
}
