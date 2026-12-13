package j3.checkpoints

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

class FolderOpsTest {
  private fun key(folder: Path): Any = Files.readAttributes(folder, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).fileKey()

  private fun unix() = System.getProperty("os.name").let { it.startsWith("Mac") || it.startsWith("Linux") }

  @Test
  fun `a rename moves a file to a free name in another folder`(@TempDir dir: Path) {
    if (!unix()) return
    val a = Files.createDirectories(dir.toRealPath().resolve("a"))
    val b = Files.createDirectories(dir.toRealPath().resolve("b"))
    Files.writeString(a.resolve("x.txt"), "x")
    assertEquals(NativeFolders.Renamed.DONE, NativeFolders.renameExclusive(a, key(a), "x.txt", b, key(b), "y.txt"))
    assertEquals("x", Files.readString(b.resolve("y.txt")))
    assertFalse(Files.exists(a.resolve("x.txt"), LinkOption.NOFOLLOW_LINKS))
  }

  @Test
  fun `a taken name gives FileAlreadyExistsException and both files keep their bytes`(@TempDir dir: Path) {
    if (!unix()) return
    val a = dir.toRealPath()
    Files.writeString(a.resolve("x.txt"), "x")
    Files.writeString(a.resolve("y.txt"), "y")
    assertThrows<FileAlreadyExistsException> { NativeFolders.renameExclusive(a, key(a), "x.txt", a, key(a), "y.txt") }
    assertEquals("x", Files.readString(a.resolve("x.txt")))
    assertEquals("y", Files.readString(a.resolve("y.txt")))
    // An empty folder at the name is taken too.
    Files.createDirectory(a.resolve("empty"))
    assertThrows<FileAlreadyExistsException> { NativeFolders.renameExclusive(a, key(a), "x.txt", a, key(a), "empty") }
    assertEquals("x", Files.readString(a.resolve("x.txt")))
  }

  @Test
  fun `a name that is taken in the last moment is not written over`(@TempDir dir: Path) {
    if (!unix()) return
    val a = dir.toRealPath()
    Files.writeString(a.resolve("x.txt"), "x")
    assertThrows<FileAlreadyExistsException> {
      NativeFolders.renameExclusive(a, key(a), "x.txt", a, key(a), "y.txt") { Files.writeString(a.resolve("y.txt"), "came meanwhile") }
    }
    assertEquals("came meanwhile", Files.readString(a.resolve("y.txt")))
    assertEquals("x", Files.readString(a.resolve("x.txt")))
  }

  @Test
  fun `a folder that is not the folder it was refuses, and a link in its place is not followed`(@TempDir dir: Path) {
    if (!unix()) return
    val top = dir.toRealPath()
    val a = Files.createDirectories(top.resolve("a"))
    Files.writeString(a.resolve("x.txt"), "x")
    val aKey = key(a)
    val b = Files.createDirectories(top.resolve("b"))
    val bKey = key(b)
    // b is now another folder with the same name; the old b is kept, so its number is not reused.
    val old = Files.move(b, top.resolve("b-old"))
    Files.createDirectories(b)
    assertThrows<IOException> { NativeFolders.renameExclusive(a, aKey, "x.txt", b, bKey, "x.txt") }
    // b is now a link to the old b: followed, it would be the folder the key names.
    Files.delete(b)
    Files.createSymbolicLink(b, old)
    assertThrows<IOException> { NativeFolders.renameExclusive(a, aKey, "x.txt", b, bKey, "x.txt") }
    assertEquals(emptyList<Path>(), Files.list(old).use { it.toList() })
    assertEquals("x", Files.readString(a.resolve("x.txt")))
  }

  @Test
  fun `a link in the last place is renamed as a link`(@TempDir dir: Path) {
    if (!unix()) return
    val a = dir.toRealPath()
    Files.writeString(a.resolve("target.txt"), "t")
    Files.createSymbolicLink(a.resolve("ln"), Path.of("target.txt"))
    assertEquals(NativeFolders.Renamed.DONE, NativeFolders.renameExclusive(a, key(a), "ln", a, key(a), "ln2"))
    assertTrue(Files.isSymbolicLink(a.resolve("ln2")))
    assertEquals("t", Files.readString(a.resolve("target.txt")))
  }

  @Test
  fun `a change of case alone works, also on a disk that ignores case`(@TempDir dir: Path) {
    if (!unix()) return
    val a = dir.toRealPath()
    Files.writeString(a.resolve("Readme.md"), "r")
    assertEquals(NativeFolders.Renamed.DONE, NativeFolders.renameExclusive(a, key(a), "Readme.md", a, key(a), "README.md"))
    assertEquals(listOf("README.md"), Files.list(a).use { s -> s.map { it.fileName.toString() }.toList() })
    assertEquals("r", Files.readString(a.resolve("README.md")))
  }

  @Test
  fun `names that are not one name refuse`(@TempDir dir: Path) {
    if (!unix()) return
    val a = dir.toRealPath()
    Files.writeString(a.resolve("x.txt"), "x")
    for (bad in listOf("", ".", "..", "a/b")) assertThrows<IOException> { NativeFolders.renameExclusive(a, key(a), "x.txt", a, key(a), bad) }
    assertEquals("x", Files.readString(a.resolve("x.txt")))
  }
}
