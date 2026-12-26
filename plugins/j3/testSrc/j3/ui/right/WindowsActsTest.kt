package j3.ui.right

import j3.changes.GitignoreWrite
import j3.changes.addToGitignore
import j3.disk.ShellAnswer
import j3.disk.junction
import j3.disk.recycle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** The acts of Files on Windows: which names are refused, the bin, and what only the system itself can answer. */
class WindowsActsTest {
  private val existing = setOf("README.md", "src/a.kt")

  private fun refusal(target: NewFileTarget): String? = (target as? NewFileTarget.Refused)?.reason

  @Test
  fun `a new file or folder of a name that Windows cannot hold is refused with the reason`() {
    for ((name, why) in listOf(
      "aux.txt" to "aux.txt is the name of a device on Windows.",
      "docs/what?.md" to "what?.md has a character that a name on Windows cannot have.",
      "a\\b.txt" to "a\\b.txt has a character that a name on Windows cannot have.",
      "notes." to "notes. ends in a dot or a blank, which Windows does not keep.",
    )) {
      assertEquals(why, refusal(newFileTarget("src", name, existing, windows = true)))
      assertEquals(why, refusal(newFolderTarget("src", name, existing, windows = true)))
      assertNull(refusal(newFileTarget("src", name, existing, windows = false)))
    }
    assertEquals(NEW_FILE_LEAVES, refusal(newFileTarget("", "git~1/config", existing, windows = true)))
    assertEquals(NEW_FILE_THERE, refusal(newFileTarget("SRC", "A.kt", existing, windows = true)))
    assertEquals(NewFileTarget.Ok("src/b.kt"), newFileTarget("src", "b.kt", existing, windows = true))
  }

  @Test
  fun `a rename to a name that Windows cannot hold is refused with the reason`() {
    fun why(typed: String, windows: Boolean) = renameRefusal("feed.go", typed, setOf("feed.go", "other.go"), ignoresCase = windows, windows = windows)
    assertEquals("con is the name of a device on Windows.", why("con", true))
    assertEquals("a:b has a character that a name on Windows cannot have.", why("a:b", true))
    assertEquals(WHY_GIT, why("git~1", true))
    assertEquals(RENAME_TAKEN, why("OTHER.go", true))
    assertNull(why("Feed.go", true))
    for (name in listOf("con", "a:b", "git~1", "OTHER.go")) assertNull(why(name, false))
  }

  @Test
  fun `every spelling of the repository's own folder is known on Windows`() {
    for (path in listOf(".git", "a/.GIT/config", "git~1/config", ".git./config", ".git::\$INDEX_ALLOCATION/config")) assertTrue(touchesGit(path, windows = true), path)
    assertFalse(touchesGit("git~1/config", windows = false))
    assertFalse(touchesGit(".gitignore", windows = true))
  }

  @Test
  fun `the bin is asked so that nothing is erased unasked, and an answer that is no yes fails`() {
    val file = Path.of("/work/a.txt")
    var flags = 0
    recycle(file) { path, how -> assertEquals(file.toString(), path); flags = how; ShellAnswer(0, aborted = false) }
    assertEquals(0x4000 or 0x40, flags and (0x4000 or 0x40))
    assertThrows(IOException::class.java) { recycle(file) { _, _ -> ShellAnswer(0x78, aborted = false) } }
    assertThrows(IOException::class.java) { recycle(file) { _, _ -> ShellAnswer(0, aborted = true) } }
    assertThrows(IOException::class.java) { recycle(Path.of("/" + "a/".repeat(140) + "b")) { _, _ -> error("the shell was asked") } }
  }

  private fun target(folder: Path, path: String, kind: RowKind) = FileTarget(FilesRoot("k", null, "p", "work", folder.toString()), path, kind, ignored = false)

  private fun found(folder: Path, path: String, kind: RowKind): OnDisk = (lookAgain(target(folder, path, kind)) as Look.Found).at

  private fun work(dir: Path): Path {
    val folder = Files.createDirectories(dir.toRealPath().resolve("work"))
    Files.writeString(Files.createDirectories(folder.resolve("src/deep")).resolve("b.kt"), "b")
    Files.writeString(folder.resolve("src/a.kt"), "a")
    return folder
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `a file and a folder are made, copied, renamed and moved`(@TempDir dir: Path) {
    val folder = work(dir)
    assertNull(createNewFile(folder, "new/one.txt"))
    assertEquals(NEW_FILE_THERE, createNewFile(folder, "new/one.txt"))
    assertNull(createNewFolder(folder, "docs/deep"))
    val acts = FileActs(trash = { throw IOException("not here") })
    val top = (intoAgain(folder, "") as IntoLook.Found).into
    val copied = acts.copy(folder.resolve("src"), RowKind.FOLDER, top, namesToTry("src", folder = true))
    assertNull(copied.reason)
    assertEquals("src 2", copied.made)
    assertEquals("b", Files.readString(folder.resolve("src 2/deep/b.kt")))
    assertNull(acts.rename(found(folder, "src/a.kt", RowKind.FILE), "A.kt").reason)
    assertEquals(listOf("A.kt", "deep"), Files.list(folder.resolve("src")).use { all -> all.map { it.fileName.toString() }.sorted().toList() })
    assertNull(acts.move(found(folder, "src 2", RowKind.FOLDER), (intoAgain(folder, "docs") as IntoLook.Found).into, "src").reason)
    assertTrue(Files.exists(folder.resolve("docs/src/a.kt")))
    assertNotNull(acts.move(found(folder, "src/A.kt", RowKind.FILE), top, "nul").reason)
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `a junction is not gone through`(@TempDir dir: Path) {
    val folder = work(dir)
    val outside = Files.createDirectories(folder.resolveSibling("outside"))
    Files.createDirectories(outside.resolve(".git"))
    Files.writeString(outside.resolve("mine.txt"), "mine")
    junction(folder.resolve("src/lead"), outside)
    assertTrue(lookAgain(target(folder, "src/lead/mine.txt", RowKind.FILE)) is Look.Refused)
    assertTrue(lookAgain(target(folder, "src/lead", RowKind.FOLDER)) is Look.Refused)
    assertTrue(intoAgain(folder, "src/lead") is IntoLook.Refused)
    assertEquals(NEW_FILE_LEAVES, createNewFile(folder, "src/lead/x.txt"))
    assertEquals(NEW_FILE_LEAVES, createNewFolder(folder, "src/lead/x"))
    assertEquals(false, holdsRepository(folder.resolve("src")))
    assertEquals(3, readTrashFacts(found(folder, "src", RowKind.FOLDER), null, busy = false).files)
    assertEquals(listOf(".git", "mine.txt"), Files.list(outside).use { all -> all.map { it.fileName.toString() }.sorted().toList() })
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `a row goes to the bin`(@TempDir dir: Path) {
    val folder = work(dir)
    var problem: Exception? = null
    val end = moveToTrash(target(folder, "src/a.kt", RowKind.FILE), { file -> try { systemTrash(file) } catch (e: Exception) { problem = e; throw e } })
    assertNull(end, "$problem")
    assertFalse(Files.exists(folder.resolve("src/a.kt"), LinkOption.NOFOLLOW_LINKS))
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `lines are added to the ignore file`(@TempDir dir: Path) {
    val folder = work(dir)
    assertEquals(GitignoreWrite.Added(1), addToGitignore(folder, listOf("*.orig")))
    assertEquals(GitignoreWrite.Added(1), addToGitignore(folder, listOf("*.orig", "*.rej")))
    assertEquals("*.orig\n*.rej\n", Files.readString(folder.resolve(".gitignore")))
    assertEquals(GitignoreWrite.FolderLink, addToGitignore(junction(folder.resolveSibling("lead"), folder), listOf("*.x")))
  }
}
