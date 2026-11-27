package j3.ui.right

import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

class FolderFilesTest {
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

  @Test
  fun `text is read up to the limit, and a binary, a large or a missing file is named as such without being read whole`() = withFolder { folder, _ ->
    assertEquals(FileText.Text("fun a() = 1\n"), readText(folder.resolve("src/a.kt")))
    Files.write(folder.resolve("picture.bin"), byteArrayOf(1, 0, 2, 0))
    assertEquals(FileText.Binary, readText(folder.resolve("picture.bin")))
    Files.writeString(folder.resolve("big.txt"), "x".repeat(2_000))
    assertEquals(FileText.TooLarge, readText(folder.resolve("big.txt"), maxBytes = 1_000))
    assertEquals(2_000, (readText(folder.resolve("big.txt"), maxBytes = 2_000) as FileText.Text).text.length)
    // A large binary file is large first: its size is known without opening it.
    Files.write(folder.resolve("big.bin"), ByteArray(5_000))
    assertEquals(FileText.TooLarge, readText(folder.resolve("big.bin"), maxBytes = 1_000))
    assertEquals(FileText.Missing, readText(folder.resolve("gone.txt")))
    assertEquals(FileText.Missing, readText(folder.resolve("src")))
    assertTrue(readText(folder.resolve("empty").also { Files.writeString(it, "") }) == FileText.Text(""))
  }

  @Test
  fun `a file that turns into a way out of the folder between the check and the read is not shown`() = withFolder { folder, outside ->
    val checked = insideFolder(folder, "src/a.kt")!!
    // The file itself is replaced by a link.
    assertEquals(FileText.Missing, readText(checked.file, betweenLooks = {
      Files.delete(folder.resolve("src/a.kt"))
      Files.createSymbolicLink(folder.resolve("src/a.kt"), outside)
    }))
    assertEquals(FileText.Missing, readText(folder.resolve("src/a.kt")))
    // A folder on the way is replaced by a link to a folder that has a file of the same name.
    Files.delete(folder.resolve("src/a.kt"))
    Files.writeString(folder.resolve("src/a.kt"), "fun a() = 1\n")
    val elsewhere = Files.createDirectories(outside.resolveSibling("elsewhere"))
    Files.writeString(elsewhere.resolve("a.kt"), "secret\n")
    assertEquals(FileText.Missing, readText(checked.file, betweenLooks = {
      Files.move(folder.resolve("src"), folder.resolve("src-moved"))
      Files.createSymbolicLink(folder.resolve("src"), elsewhere)
    }))
  }

  @Test
  fun `a binary file is told by its first bytes`() = withFolder { folder, _ ->
    val file = folder.resolve("late.bin")
    Files.write(file, ByteArray(20_000) { if (it == 10) 0 else 65 })
    assertEquals(FileText.Binary, readText(file))
    // A NUL far into the file does not make it binary: as for the lines git counts.
    Files.write(file, ByteArray(20_000) { if (it == 15_000) 0 else 65 })
    assertTrue(readText(file) is FileText.Text)
  }
}
