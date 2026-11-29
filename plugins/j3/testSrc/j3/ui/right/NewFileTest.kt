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
    assertEquals(NewFileTarget.Ok("readme.md"), newFileTarget("", "readme.md", existing))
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
}
