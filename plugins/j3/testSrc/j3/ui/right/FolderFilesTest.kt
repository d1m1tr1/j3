package j3.ui.right

import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class FolderFilesTest {
  @Test
  fun `Codex on f7fdb39d4117 - a picture is not read as text, and a link with a picture name is judged by the file it leads to`(@TempDir dir: Path) {
    val folder = Files.createDirectories(dir.toRealPath().resolve("work"))
    val binary = ByteArray(64) { if (it % 2 == 0) 0 else 7 }
    Files.write(folder.resolve("shot.png"), binary)
    Files.write(folder.resolve("doc.pdf"), binary)
    Files.write(folder.resolve("data.bin"), binary)
    Files.writeString(folder.resolve("large.txt"), "x".repeat(200))
    Files.writeString(folder.resolve("a.kt"), "val a = 1")
    Files.createDirectories(folder.resolve("img"))
    Files.write(folder.resolve("img/b.JPG"), binary)
    // A picture and a PDF are opened by their own tab. Each other file keeps the rule for text.
    assertNull(notShownReason(folder, "shot.png", maxBytes = 100))
    assertNull(notShownReason(folder, "doc.pdf", maxBytes = 100))
    assertNull(notShownReason(folder, "img/b.JPG", maxBytes = 100))
    assertNull(notShownReason(folder, "a.kt", maxBytes = 100))
    assertEquals("Binary file", notShownReason(folder, "data.bin", maxBytes = 100))
    assertEquals("Too large to preview", notShownReason(folder, "large.txt", maxBytes = 100))
    // The tab opens the file that a link leads to. A picture name on the link does not let a text file or a binary file past the rule.
    Files.createSymbolicLink(folder.resolve("x.png"), folder.resolve("large.txt"))
    Files.createSymbolicLink(folder.resolve("y.png"), folder.resolve("data.bin"))
    assertEquals("Too large to preview", notShownReason(folder, "x.png", maxBytes = 100))
    assertEquals("Binary file", notShownReason(folder, "y.png", maxBytes = 100))
    // A link to a picture opens the picture, whatever the name of the link is.
    Files.createSymbolicLink(folder.resolve("picture.txt"), folder.resolve("shot.png"))
    assertNull(notShownReason(folder, "picture.txt", maxBytes = 100))
    // A path that is not in the folder is refused later, where the tab opens. It is not read here.
    assertNull(notShownReason(folder, "../outside.png", maxBytes = 100))
  }

  @org.junit.jupiter.api.Test
  fun `a look that fails is told from a path that is not inside the folder`() {
    val root = java.nio.file.Files.createTempDirectory("j3-inside").toRealPath()
    try {
      val folder = java.nio.file.Files.createDirectories(root.resolve("work"))
      java.nio.file.Files.writeString(folder.resolve("a.kt"), "a")
      org.junit.jupiter.api.Assertions.assertEquals(Inside.Found(FolderFile(folder.resolve("a.kt"), "a.kt")), lookInside(folder, "a.kt"))
      org.junit.jupiter.api.Assertions.assertEquals(Inside.Outside, lookInside(folder, "../x"))
      org.junit.jupiter.api.Assertions.assertEquals(Inside.Outside, lookInside(folder, ""))
      // A link that leads nowhere names nothing.
      java.nio.file.Files.createSymbolicLink(folder.resolve("nowhere"), folder.resolve("not-there"))
      org.junit.jupiter.api.Assertions.assertEquals(Inside.Outside, lookInside(folder, "nowhere"))
      // A link that leads to itself cannot be resolved: the disk did not say where it is.
      java.nio.file.Files.createSymbolicLink(folder.resolve("loop"), folder.resolve("loop"))
      org.junit.jupiter.api.Assertions.assertEquals(Inside.Failed, lookInside(folder, "loop"))
      org.junit.jupiter.api.Assertions.assertNull(insideFolder(folder, "loop"))
    }
    finally {
      root.toFile().deleteRecursively()
    }
  }

  /** A thread's folder with `src/a.kt` in it, and a file beside the folder that must stay out of reach. */
  private fun <T> withFolder(block: (folder: Path, outside: Path) -> T): T = withTempHome { home ->
    val folder = Files.createDirectories(home.toRealPath().resolve("thread"))
    Files.createDirectories(folder.resolve("src"))
    Files.writeString(folder.resolve("src/a.kt"), "fun a() = 1\n")
    val outside = home.toRealPath().resolve("secret.txt")
    Files.writeString(outside, "secret\n")
    block(folder, outside)
  }

  @Test
  fun `a path inside the folder is found, however it is written`() = withFolder { folder, _ ->
    val file = folder.resolve("src/a.kt")
    assertEquals(FolderFile(file, "src/a.kt"), insideFolder(folder, "src/a.kt"))
    assertEquals(FolderFile(file, "src/a.kt"), insideFolder(folder, file.toString()))
    assertEquals(FolderFile(file, "src/a.kt"), insideFolder(folder, "src/../src/./a.kt"))
    // A file that is not there yet, or no longer, is still a place inside the folder.
    assertEquals("src/gone.kt", insideFolder(folder, "src/gone.kt")?.relative)
    assertEquals("new/deep/b.kt", insideFolder(folder, "new/deep/b.kt")?.relative)
  }

  @Test
  fun `a path that leaves the folder is refused`() = withFolder { folder, outside ->
    assertNull(insideFolder(folder, outside.toString()))
    assertNull(insideFolder(folder, "../secret.txt"))
    assertNull(insideFolder(folder, "src/../../secret.txt"))
    assertNull(insideFolder(folder, "/etc/passwd"))
    // The folder itself is not a file in it, and neither is a path that cannot be one.
    assertNull(insideFolder(folder, "."))
    assertNull(insideFolder(folder, folder.toString()))
    assertNull(insideFolder(folder, ""))
    assertNull(insideFolder(folder, "a\u0000b"))
    // A folder whose name starts like the thread's is another folder.
    Files.createDirectories(folder.resolveSibling("thread-2"))
    Files.writeString(folder.resolveSibling("thread-2").resolve("x"), "x")
    assertNull(insideFolder(folder, folder.resolveSibling("thread-2").resolve("x").toString()))
  }

  @Test
  fun `a link that leads out of the folder is refused, and one that stays inside is the file it leads to`() = withFolder { folder, outside ->
    Files.createSymbolicLink(folder.resolve("leak.txt"), outside)
    Files.createSymbolicLink(folder.resolve("up"), folder.parent)
    Files.createSymbolicLink(folder.resolve("alias.kt"), folder.resolve("src/a.kt"))
    Files.createSymbolicLink(folder.resolve("dangling"), folder.resolve("nowhere"))
    assertNull(insideFolder(folder, "leak.txt"))
    assertNull(insideFolder(folder, "up/secret.txt"))
    assertNull(insideFolder(folder, "up/not-there-yet.txt"))
    assertEquals(FolderFile(folder.resolve("src/a.kt"), "src/a.kt"), insideFolder(folder, "alias.kt"))
    assertNull(insideFolder(folder, "dangling"))
    // The folder reached through a link is the same folder.
    val link = Files.createSymbolicLink(folder.resolveSibling("by-link"), folder)
    assertEquals(FolderFile(folder.resolve("src/a.kt"), "src/a.kt"), insideFolder(link, "src/a.kt"))
    assertEquals(FolderFile(folder.resolve("src/a.kt"), "src/a.kt"), insideFolder(link, link.resolve("src/a.kt").toString()))
  }

  /** Reads [path] of [folder] as the Files tab does: the path is checked first, then read. */
  private fun read(folder: Path, path: String, maxBytes: Long = MAX_SHOWN_BYTES): FileText = readText(folder, insideFolder(folder, path)!!, maxBytes)

  private fun <T> soon(block: () -> T): T = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(30), org.junit.jupiter.api.function.ThrowingSupplier { block() })

  @Test
  fun `text is read up to the limit, and a binary, a large or a missing file is named as such without being read whole`() = withFolder { folder, _ ->
    assertEquals(FileText.Text("fun a() = 1\n"), read(folder, "src/a.kt"))
    Files.write(folder.resolve("picture.bin"), byteArrayOf(1, 0, 2, 0))
    assertEquals(FileText.Binary, read(folder, "picture.bin"))
    Files.writeString(folder.resolve("big.txt"), "x".repeat(2_000))
    assertEquals(FileText.TooLarge, read(folder, "big.txt", maxBytes = 1_000))
    assertEquals(2_000, (read(folder, "big.txt", maxBytes = 2_000) as FileText.Text).text.length)
    // A large binary file is large first: its size is known without reading it.
    Files.write(folder.resolve("big.bin"), ByteArray(5_000))
    assertEquals(FileText.TooLarge, read(folder, "big.bin", maxBytes = 1_000))
    assertEquals(FileText.Missing, read(folder, "gone.txt"))
    assertEquals(FileText.Missing, read(folder, "src"))
    assertTrue(read(folder, "empty".also { Files.writeString(folder.resolve(it), "") }) == FileText.Text(""))
    // A link that stays inside the folder is the file it leads to, and that file is read by its own path.
    Files.createSymbolicLink(folder.resolve("alias.kt"), folder.resolve("src/a.kt"))
    assertEquals(FileText.Text("fun a() = 1\n"), read(folder, "alias.kt"))
    // The folder reached through a link is the same folder.
    val link = Files.createSymbolicLink(folder.resolveSibling("by-link"), folder)
    assertEquals(FileText.Text("fun a() = 1\n"), read(link, "src/a.kt"))
    // A file that was checked for another folder is no file of this one.
    val other = Files.createDirectories(folder.resolveSibling("other").resolve("src")).parent
    Files.writeString(other.resolve("src/a.kt"), "another folder's\n")
    assertEquals(FileText.Missing, readText(folder, insideFolder(other, "src/a.kt")!!))
    assertEquals(FileText.Missing, readText(folder, FolderFile(other.resolve("src/a.kt"), "src/a.kt")))
    assertEquals(FileText.Missing, readText(folder, FolderFile(folder.resolve("src/a.kt"), "../other/src/a.kt")))
  }

  @Test
  fun `a file that turns into a way out of the folder between the check and the read is not opened`() = withFolder { folder, outside ->
    val checked = insideFolder(folder, "src/a.kt")!!
    // The file itself is replaced by a link.
    Files.delete(folder.resolve("src/a.kt"))
    Files.createSymbolicLink(folder.resolve("src/a.kt"), outside)
    assertEquals(FileText.Missing, readText(folder, checked))
    // A folder on the way is replaced by a link to a folder that has a file of the same name.
    Files.delete(folder.resolve("src/a.kt"))
    Files.writeString(folder.resolve("src/a.kt"), "fun a() = 1\n")
    val elsewhere = Files.createDirectories(outside.resolveSibling("elsewhere"))
    Files.writeString(elsewhere.resolve("a.kt"), "secret\n")
    Files.move(folder.resolve("src"), folder.resolve("src-moved"))
    Files.createSymbolicLink(folder.resolve("src"), elsewhere)
    assertEquals(FileText.Missing, readText(folder, checked))
  }

  @Test
  fun `what a link leads to is never opened - a pipe behind it does not hold the read`() = withFolder { folder, outside ->
    val checked = insideFolder(folder, "src/a.kt")!!
    // A pipe that nobody writes to: whoever opens it waits for good.
    val elsewhere = Files.createDirectories(outside.resolveSibling("elsewhere"))
    check(ProcessBuilder("mkfifo", elsewhere.resolve("a.kt").toString()).start().waitFor() == 0)
    Files.move(folder.resolve("src"), folder.resolve("src-moved"))
    Files.createSymbolicLink(folder.resolve("src"), elsewhere)
    assertEquals(FileText.Missing, soon { readText(folder, checked) })
  }

  @Test
  fun `a pipe that takes the place of a file is not opened`() = withFolder { folder, _ ->
    val checked = insideFolder(folder, "src/a.kt")!!
    Files.delete(folder.resolve("src/a.kt"))
    check(ProcessBuilder("mkfifo", folder.resolve("src/a.kt").toString()).start().waitFor() == 0)
    assertEquals(FileText.Missing, soon { readText(folder, checked) })
  }

  @Test
  fun `a binary file is told by its first bytes`() = withFolder { folder, _ ->
    Files.write(folder.resolve("late.bin"), ByteArray(20_000) { if (it == 10) 0 else 65 })
    assertEquals(FileText.Binary, read(folder, "late.bin"))
    // A NUL far into the file does not make it binary: as for the lines git counts.
    Files.write(folder.resolve("late.bin"), ByteArray(20_000) { if (it == 15_000) 0 else 65 })
    assertTrue(read(folder, "late.bin") is FileText.Text)
  }

  @Test
  fun `the links among the listed paths are told with their targets as written, and nothing is followed`(@TempDir dir: Path) {
    val outside = Files.writeString(dir.resolve("secret.txt"), "secret")
    val folder = Files.createDirectories(dir.resolve("folder"))
    Files.writeString(folder.resolve("a.txt"), "a")
    Files.createSymbolicLink(folder.resolve("out"), outside)
    Files.createSymbolicLink(folder.resolve("near"), Path.of("a.txt"))
    Files.createSymbolicLink(folder.resolve("broken"), Path.of("nowhere"))
    assertEquals(
      mapOf("out" to outside.toString(), "near" to "a.txt", "broken" to "nowhere"),
      linksAmong(folder, listOf("a.txt", "out", "near", "broken", "gone.txt", "../secret.txt", "/etc/hosts")),
    )
  }

  @Test
  fun `a path through a folder that is a link is not looked at, the link on the way is what is told`(@TempDir dir: Path) {
    val outside = Files.createDirectories(dir.resolve("outside"))
    Files.writeString(dir.resolve("secret.txt"), "secret")
    Files.createSymbolicLink(outside.resolve("item"), dir.resolve("secret.txt"))
    val folder = Files.createDirectories(dir.resolve("folder"))
    Files.createSymbolicLink(folder.resolve("parent"), outside)
    Files.createDirectories(folder.resolve("real"))
    Files.createSymbolicLink(folder.resolve("real/near"), Path.of("x"))
    assertEquals(mapOf("parent" to outside.toString(), "real/near" to "x"), linksAmong(folder, listOf("parent/item", "parent", "real/near")))
  }

  @Test
  fun `what is gone is told from what the disk does not speak of`(@TempDir dir: Path) {
    val folder = Files.createDirectories(dir.resolve("folder"))
    Files.writeString(folder.resolve("a.txt"), "a")
    Files.writeString(folder.resolve("file"), "a file now")
    Files.createDirectories(folder.resolve("module"))
    Files.createSymbolicLink(folder.resolve("broken"), Path.of("nowhere"))
    val shut = Files.createDirectories(folder.resolve("shut"))
    Files.writeString(shut.resolve("b.txt"), "b")
    val open = Files.getPosixFilePermissions(shut)
    Files.setPosixFilePermissions(shut, emptySet())
    try {
      val look = lookAtPaths(folder, listOf("a.txt", "gone.txt", "gone/deep/b.txt", "file/c.txt", "module", "broken", "shut/b.txt", "caf�.txt", "../a.txt"))
      assertEquals(setOf("gone.txt", "gone/deep/b.txt", "file/c.txt"), look.gone)
      assertEquals(mapOf("broken" to "nowhere"), look.links)
    }
    finally {
      Files.setPosixFilePermissions(shut, open)
    }
  }

  @Test
  fun `a path behind a folder that is a link is neither gone nor a link`(@TempDir dir: Path) {
    val outside = Files.createDirectories(dir.resolve("outside"))
    val folder = Files.createDirectories(dir.resolve("folder"))
    Files.createSymbolicLink(folder.resolve("way"), outside)
    val look = lookAtPaths(folder, listOf("way/gone.txt", "way/deep/gone.txt", "way"))
    assertEquals(emptySet<String>(), look.gone)
    assertEquals(mapOf("way" to outside.toString()), look.links)
  }
}
