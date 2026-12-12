package j3.ui.right

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class RenameTest {
  private val there = setOf("feed.go", "README.md", "docs")

  @Test
  fun `a name that cannot be one is refused, and says why`() {
    assertEquals(RENAME_NO_NAME, renameRefusal("feed.go", "", there, ignoresCase = true))
    assertEquals(RENAME_NO_NAME, renameRefusal("feed.go", "   ", there, ignoresCase = true))
    assertEquals(RENAME_SPACE, renameRefusal("feed.go", " feed2.go", there, ignoresCase = true))
    assertEquals(RENAME_SLASH, renameRefusal("feed.go", "a/b.go", there, ignoresCase = true))
    assertEquals(RENAME_DOTS, renameRefusal("feed.go", ".", there, ignoresCase = true))
    assertEquals(RENAME_DOTS, renameRefusal("feed.go", "..", there, ignoresCase = true))
    assertEquals(WHY_GIT, renameRefusal("feed.go", ".git", there, ignoresCase = true))
    assertEquals(WHY_GIT, renameRefusal("feed.go", ".Git", there, ignoresCase = false))
    assertEquals(RENAME_CONTROL, renameRefusal("feed.go", "a\tb", there, ignoresCase = true))
    assertEquals(RENAME_LONG, renameRefusal("feed.go", "a".repeat(256), there, ignoresCase = true))
  }

  @Test
  fun `a taken name is refused, in another case only where the disk ignores case`() {
    assertEquals(RENAME_TAKEN, renameRefusal("feed.go", "README.md", there, ignoresCase = true))
    assertEquals(RENAME_TAKEN, renameRefusal("feed.go", "docs", there, ignoresCase = false))
    assertEquals(RENAME_TAKEN, renameRefusal("feed.go", "readme.md", there, ignoresCase = true))
    assertNull(renameRefusal("feed.go", "readme.md", there, ignoresCase = false))
  }

  @Test
  fun `the same name and a change of case alone are not refused`() {
    assertNull(renameRefusal("feed.go", "feed.go", there, ignoresCase = true))
    assertNull(renameRefusal("feed.go", "Feed.go", there, ignoresCase = true))
    assertNull(renameRefusal("feed.go", "FEED.GO", there, ignoresCase = false))
    assertNull(renameRefusal("feed.go", "book.go", there, ignoresCase = true))
  }

  @Test
  fun `the part before the ending is picked`() {
    assertEquals(4, pickedPart("feed.go", folder = false))
    assertEquals(10, pickedPart(".gitignore", folder = false))
    assertEquals(5, pickedPart("a.tar.gz", folder = false))
    assertEquals(8, pickedPart("Makefile", folder = false))
    assertEquals(6, pickedPart("my.app", folder = true))
  }

  @Test
  fun `the row of a chain renames its last folder alone`() {
    assertEquals("c", renamedName("a/b/c"))
    assertEquals("feed.go", renamedName("feed.go"))
    assertEquals("a/b/x", renamedPath("a/b/c", "x"))
    assertEquals("x", renamedPath("feed.go", "x"))
  }

  @Test
  fun `a change of case alone is made on the disk`(@TempDir dir: Path) {
    val folder = Files.createDirectories(dir.toRealPath().resolve("work"))
    Files.writeString(folder.resolve("Readme.md"), "r")
    val at = (lookAgain(FileTarget(FilesRoot("k", null, "p", "work", folder.toString()), "Readme.md", RowKind.FILE, false)) as Look.Found).at
    val end = FileActs(trash = { error("no Trash for a rename") }).rename(at, "README.md")
    assertNull(end.reason, end.toString())
    assertEquals(listOf("README.md"), Files.list(folder).use { s -> s.map { it.fileName.toString() }.toList() })
    assertEquals("r", Files.readString(folder.resolve("README.md")))
  }

  @Test
  fun `a rename that the disk cannot do in one step is refused, and copies nothing`(@TempDir dir: Path) {
    val folder = Files.createDirectories(dir.toRealPath().resolve("work"))
    Files.writeString(folder.resolve("a.md"), "a")
    val at = (lookAgain(FileTarget(FilesRoot("k", null, "p", "work", folder.toString()), "a.md", RowKind.FILE, false)) as Look.Found).at
    val end = FileActs(trash = { error("no Trash for a rename") }, rename = { _, _ -> Moved.NOT_HERE }).rename(at, "b.md")
    assertNotNull(end.reason)
    assertEquals(listOf("a.md"), Files.list(folder).use { s -> s.map { it.fileName.toString() }.toList() })
  }

  @Test
  fun `a file that another took the place of while the field was open is not renamed`(@TempDir dir: Path) {
    val folder = Files.createDirectories(dir.toRealPath().resolve("work"))
    Files.writeString(folder.resolve("a.md"), "seen")
    val target = FileTarget(FilesRoot("k", null, "p", "work", folder.toString()), "a.md", RowKind.FILE, false)
    val seen = keyOf(target)
    assertNotNull(seen)
    assertNull(changedSince(seen, (lookAgain(target) as Look.Found).at))
    Files.move(folder.resolve("a.md"), folder.resolve("old.md"))
    Files.writeString(folder.resolve("a.md"), "another")
    assertEquals("a.md is another file now: it is not renamed.", changedSince(seen, (lookAgain(target) as Look.Found).at))
    // A key that could not be read is no "same".
    assertNotNull(changedSince(null, (lookAgain(target) as Look.Found).at))
  }
}
