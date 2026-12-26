package j3.ui.right

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class NewFileTest {
  private val existing = setOf("README.md", "src/a.kt")

  @Test
  fun `a name is taken below the folder of the selected row`() {
    assertEquals(NewFileTarget.Ok("notes.txt"), newFileTarget("", "notes.txt", existing))
    assertEquals(NewFileTarget.Ok("src/b.kt"), newFileTarget("src", " b.kt ", existing))
    // Folders on the way are part of the name.
    assertEquals(NewFileTarget.Ok("src/deep/er/c.kt"), newFileTarget("src/", "deep/er/c.kt", existing))
    assertEquals(NewFileTarget.Ok("a/b.txt"), newFileTarget("", "a//./b.txt", existing))
    // Another case is another name.
    assertEquals(NewFileTarget.Ok("readme.md"), newFileTarget("", "readme.md", existing, windows = false))
  }

  @Test
  fun `each refusal says why`() {
    assertEquals(NewFileTarget.Refused("Type a name."), newFileTarget("", "", existing))
    assertEquals(NewFileTarget.Refused("Type a name."), newFileTarget("src", "   ", existing))
    assertEquals(NewFileTarget.Refused("A file with this name is already there."), newFileTarget("", "README.md", existing))
    assertEquals(NewFileTarget.Refused("A file with this name is already there."), newFileTarget("src", "a.kt", existing))
    assertEquals(NewFileTarget.Refused("The name leaves the thread's folder."), newFileTarget("src", "/etc/hosts", existing))
    assertEquals(NewFileTarget.Refused("The name leaves the thread's folder."), newFileTarget("src", "../x.txt", existing))
    assertEquals(NewFileTarget.Refused("The name leaves the thread's folder."), newFileTarget("", "a/../../x.txt", existing))
    assertEquals(NewFileTarget.Refused("The name leaves the thread's folder."), newFileTarget("", "~/x.txt", existing))
    assertEquals(NewFileTarget.Refused("A name cannot end in /."), newFileTarget("", "docs/", existing))
    // The folder git keeps is not written into.
    assertEquals(NewFileTarget.Refused("The name leaves the thread's folder."), newFileTarget("", ".git/hooks/pre-commit", existing))
    assertEquals(NewFileTarget.Refused("Type a name."), newFileTarget("", "a\u0000b", existing))
  }

  @Test
  fun `a new file is made empty, with the folders on the way, and never over a file`(@TempDir dir: Path) {
    val folder = Files.createDirectories(dir.resolve("work"))
    assertEquals(null, createNewFile(folder, "a/b/new.txt"))
    assertEquals(0L, Files.size(folder.resolve("a/b/new.txt")))
    Files.writeString(folder.resolve("kept.txt"), "mine")
    assertEquals("A file with this name is already there.", createNewFile(folder, "kept.txt"))
    assertEquals("mine", Files.readString(folder.resolve("kept.txt")))
  }

  @Test
  fun `a link on the way out of the folder refuses`(@TempDir dir: Path) {
    val folder = Files.createDirectories(dir.resolve("work"))
    val outside = Files.createDirectories(dir.resolve("outside"))
    Files.createSymbolicLink(folder.resolve("out"), outside)
    assertEquals("The name leaves the thread's folder.", createNewFile(folder, "out/x.txt"))
    assertFalse(Files.exists(outside.resolve("x.txt")))
    // A link that leads nowhere is not written through either.
    Files.createSymbolicLink(folder.resolve("dangling"), dir.resolve("nowhere/file.txt"))
    assertTrue(createNewFile(folder, "dangling") != null)
    assertFalse(Files.exists(dir.resolve("nowhere")))
  }

  @Test
  fun `a folder on the way that becomes a link while the file is made leads nowhere outside`(@TempDir dir: Path) {
    val folder = Files.createDirectories(dir.resolve("work"))
    val outside = Files.createDirectories(dir.resolve("outside"))
    Files.createDirectories(folder.resolve("d"))
    // The folder was looked at and found inside; then it is put away and a link to another place stands there.
    val refusal = createNewFile(folder, "d/sub/new.txt", afterLook = {
      Files.delete(folder.resolve("d"))
      Files.createSymbolicLink(folder.resolve("d"), outside)
    })
    assertEquals("The name leaves the thread's folder.", refusal)
    assertEquals(emptyList<Path>(), Files.list(outside).use { it.toList() })
  }

  @Test
  fun `a folder on the way that becomes a link after the folders were made is not written through`(@TempDir dir: Path) {
    val folder = Files.createDirectories(dir.resolve("work"))
    val outside = Files.createDirectories(dir.resolve("outside"))
    val refusal = createNewFile(folder, "d/new.txt", beforeWrite = {
      Files.delete(folder.resolve("d"))
      Files.createSymbolicLink(folder.resolve("d"), outside)
    })
    assertEquals("The name leaves the thread's folder.", refusal)
    assertEquals(emptyList<Path>(), Files.list(outside).use { it.toList() })
  }

  @Test
  fun `a new folder is refused for every reason a new file is, and where a file or a folder of that name is`() {
    for (typed in listOf("", "   ", "/etc", "../x", "~/x", ".git/hooks", "a\u0000b")) {
      assertEquals(newFileTarget("src", typed, existing), newFolderTarget("src", typed, existing), typed)
    }
    assertEquals(NewFileTarget.Ok("src/deep/er"), newFolderTarget("src", "deep/er", existing))
    // A slash at the end names the same folder.
    assertEquals(NewFileTarget.Ok("docs"), newFolderTarget("", "docs/", existing))
    assertEquals(NewFileTarget.Refused(NEW_FILE_THERE), newFolderTarget("", "README.md", existing))
    assertEquals(NewFileTarget.Refused(NEW_FOLDER_THERE), newFolderTarget("", "src", existing))
    // In another case: a disk that ignores case has it already.
    assertEquals(NewFileTarget.Refused(NEW_FOLDER_THERE), newFolderTarget("", "SRC", existing))
  }

  @Test
  fun `a new folder is made with the folders on the way, never over a file, a folder or a link`(@TempDir dir: Path) {
    val folder = Files.createDirectories(dir.resolve("work"))
    assertEquals(null, createNewFolder(folder, "a/b/new"))
    assertTrue(Files.isDirectory(folder.resolve("a/b/new")))
    assertEquals(NEW_FOLDER_THERE, createNewFolder(folder, "a/b/new"))
    Files.writeString(folder.resolve("kept.txt"), "mine")
    assertEquals(NEW_FILE_THERE, createNewFolder(folder, "kept.txt"))
    assertEquals("mine", Files.readString(folder.resolve("kept.txt")))
    val outside = Files.createDirectories(dir.resolve("outside"))
    Files.createSymbolicLink(folder.resolve("out"), outside)
    assertEquals(NEW_FILE_LEAVES, createNewFolder(folder, "out/x"))
    assertFalse(Files.exists(outside.resolve("x")))
  }

  @Test
  fun `a folder on the way that becomes a link meanwhile gets no new folder outside`(@TempDir dir: Path) {
    val folder = Files.createDirectories(dir.resolve("work"))
    val outside = Files.createDirectories(dir.resolve("outside"))
    Files.createDirectories(folder.resolve("d"))
    val refusal = createNewFolder(folder, "d/sub", afterLook = {
      Files.delete(folder.resolve("d"))
      Files.createSymbolicLink(folder.resolve("d"), outside)
    })
    assertEquals(NEW_FILE_LEAVES, refusal)
    assertEquals(emptyList<Path>(), Files.list(outside).use { it.toList() })
  }

  @Test
  fun `a folder on the way that becomes a link between two steps gets nothing outside`(@TempDir dir: Path) {
    val folder = Files.createDirectories(dir.resolve("work"))
    val outside = Files.createDirectories(dir.resolve("outside"))
    val refusal = createNewFolder(folder, "d/a/b", beforeMake = { made ->
      // "d" was made and looked at; before "d/a" is made a link to another place stands there.
      if (made == "d/a") {
        Files.delete(folder.resolve("d"))
        Files.createSymbolicLink(folder.resolve("d"), outside)
      }
    })
    assertEquals(NEW_FILE_LEAVES, refusal)
    assertEquals(emptyList<Path>(), Files.list(outside).use { it.toList() })
  }

  @Test
  fun `the folder the new one goes into must still be there`(@TempDir dir: Path) {
    val folder = Files.createDirectories(dir.resolve("work"))
    assertEquals("docs is not there any more.", createNewFolder(folder, "docs/new", base = "docs"))
    assertFalse(Files.exists(folder.resolve("docs")))
    Files.createDirectories(folder.resolve("docs"))
    assertEquals(null, createNewFolder(folder, "docs/new", base = "docs"))
  }

  @Test
  fun `an act looks at its row again, and a row that became a link or another kind is refused`(@TempDir dir: Path) {
    val folder = Files.createDirectories(dir.resolve("work"))
    Files.createDirectories(folder.resolve(".git"))
    Files.writeString(folder.resolve(".git/config"), "[core]")
    Files.createDirectories(folder.resolve("src"))
    Files.writeString(folder.resolve("src/a.kt"), "a")
    assertEquals(null, lookAgain(folder, "src/a.kt", RowKind.FILE))
    assertEquals(null, lookAgain(folder, "src", RowKind.FOLDER))
    assertEquals(null, lookAgain(folder, "", RowKind.TOP))
    assertEquals("src: It is another kind of file now.", lookAgain(folder, "src", RowKind.FILE))
    // The file is put away while the menu is open, and a link into what Git keeps stands there.
    Files.delete(folder.resolve("src/a.kt"))
    Files.createSymbolicLink(folder.resolve("src/a.kt"), folder.resolve(".git/config"))
    assertEquals("src/a.kt: It is a link now, and j3 does not follow it out.", lookAgain(folder, "src/a.kt", RowKind.FILE))
    Files.delete(folder.resolve("src/a.kt"))
    assertEquals("src/a.kt: It is gone.", lookAgain(folder, "src/a.kt", RowKind.FILE))
    // A folder on the way that became a link.
    Files.writeString(folder.resolve("src/b.kt"), "b")
    Files.move(folder.resolve("src"), folder.resolve("old"))
    Files.createSymbolicLink(folder.resolve("src"), folder.resolve(".git"))
    assertEquals("src/b.kt is not inside the folder.", lookAgain(folder, "src/b.kt", RowKind.FILE))
    assertEquals("src/config is not inside the folder.", lookAgain(folder, "src/config", RowKind.FILE))
  }
}
