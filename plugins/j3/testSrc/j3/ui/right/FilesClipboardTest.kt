package j3.ui.right

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.datatransfer.DataFlavor
import java.nio.file.Files
import java.nio.file.Path

class FilesClipboardTest {
  private val shop = FilesRoot("shop", "t1", "/p/shop", "shop", "/w/shop")
  private val other = FilesRoot("other", "t2", "/p/other", "other", "/w/other")

  private fun row(root: FilesRoot, path: String, kind: RowKind = RowKind.FILE) = FileTarget(root, path, kind, ignored = false)

  @Test
  fun `a clipboard with no files has nothing to paste`() {
    assertEquals(PastePlan.Not(WHY_NO_FILES_TO_PASTE), pastePlan(null, null, null, row(shop, "docs", RowKind.FOLDER)))
    assertEquals(PastePlan.Not(WHY_NO_FILES_TO_PASTE), pastePlan(emptyList(), null, null, row(shop, "docs", RowKind.FOLDER)))
  }

  @Test
  fun `files of Finder are copied, a link among them too`() {
    val files = listOf(Path.of("/Users/x/a.txt"), Path.of("/Users/x/ln"))
    assertEquals(PastePlan.Copy(files), pastePlan(files, null, null, row(shop, "docs", RowKind.FOLDER)))
  }

  @Test
  fun `a cut that stands is moved, also into another project`() {
    val cut = CutMark(7, row(shop, "docs/plan.md"))
    val files = listOf(Path.of("/w/shop/docs/plan.md"))
    assertEquals(PastePlan.Move(cut.target), pastePlan(files, cut, cut, row(shop, "src", RowKind.FOLDER)))
    assertEquals(PastePlan.Move(cut.target), pastePlan(files, cut, cut, row(other, "", RowKind.TOP)))
  }

  @Test
  fun `a cut and a paste in the same folder do nothing`() {
    val cut = CutMark(7, row(shop, "docs/plan.md"))
    val files = listOf(Path.of("/w/shop/docs/plan.md"))
    assertEquals(PastePlan.Not(PASTE_SAME_FOLDER), pastePlan(files, cut, cut, row(shop, "docs", RowKind.FOLDER)))
    // A paste on a file goes into the folder of the file.
    assertEquals(PastePlan.Not(PASTE_SAME_FOLDER), pastePlan(files, cut, cut, row(shop, "docs/other.md")))
    val top = CutMark(8, row(shop, "README.md"))
    assertEquals(PastePlan.Not(PASTE_SAME_FOLDER), pastePlan(listOf(Path.of("/w/shop/README.md")), top, top, row(shop, "", RowKind.TOP)))
  }

  @Test
  fun `a cut that ended, or of another time, is a copy`() {
    val cut = CutMark(7, row(shop, "docs/plan.md"))
    val files = listOf(Path.of("/w/shop/docs/plan.md"))
    assertEquals(PastePlan.Copy(files), pastePlan(files, cut, null, row(shop, "src", RowKind.FOLDER)))
    assertEquals(PastePlan.Copy(files), pastePlan(files, cut, CutMark(9, row(shop, "x")), row(shop, "src", RowKind.FOLDER)))
  }

  @Test
  fun `a folder is not pasted into itself or below it`() {
    val cut = CutMark(7, row(shop, "docs", RowKind.FOLDER))
    val files = listOf(Path.of("/w/shop/docs"))
    assertTrue(pastePlan(files, cut, cut, row(shop, "docs/deep", RowKind.FOLDER)) is PastePlan.Not)
    assertTrue(pastePlan(files, cut, cut, row(shop, "docs/plan.md")) is PastePlan.Not)
  }

  @Test
  fun `the folder of a paste is the folder of the row`() {
    assertEquals("docs", pasteBase(row(shop, "docs/plan.md")))
    assertEquals("docs", pasteBase(row(shop, "docs", RowKind.FOLDER)))
    assertEquals("", pasteBase(row(shop, "", RowKind.TOP)))
    assertEquals("", pasteBase(row(shop, "README.md")))
    assertEquals("", pasteBase(row(shop, "ln", RowKind.LINK)))
  }

  @Test
  fun `a repository, or a folder that holds one, is not cut`() {
    val repos = listOf("vendor/lib", "tools")
    assertNotNull(cutRefusal(row(shop, "tools", RowKind.FOLDER), repos))
    assertNotNull(cutRefusal(row(shop, "vendor", RowKind.FOLDER), repos))
    assertNull(cutRefusal(row(shop, "vendor/lib/a.c"), repos))
    assertNull(cutRefusal(row(shop, "src", RowKind.FOLDER), repos))
    assertNull(cutRefusal(row(shop, "tool", RowKind.FOLDER), repos))
    assertEquals(WHY_TOP_STAYS, cutRefusal(row(shop, "", RowKind.TOP), repos))
  }

  @Test
  fun `the clipboard has the files, their paths as text, and the cut for j3 alone`() {
    val files = listOf(Path.of("/w/shop/a.txt"), Path.of("/w/shop/b c.txt"))
    val cut = CutMark(3, row(shop, "a.txt"))
    val both = FilesTransferable(files, cut)
    assertEquals(files.map { it.toFile() }, both.getTransferData(DataFlavor.javaFileListFlavor))
    assertEquals("/w/shop/a.txt\n/w/shop/b c.txt", both.getTransferData(DataFlavor.stringFlavor))
    assertEquals(cut, both.getTransferData(CUT_FLAVOR))
    assertEquals(DataFlavor.javaJVMLocalObjectMimeType, CUT_FLAVOR.mimeType.substringBefore(';'))
    assertFalse(FilesTransferable(files, null).isDataFlavorSupported(CUT_FLAVOR))
  }

  @Test
  fun `the line says what was done and what was not`() {
    assertEquals("Pasted plan 2.md.", actLine(FileAct.COPY, ActEnd(listOf("plan.md"), emptyList(), null, "docs/plan 2.md")))
    assertEquals("Moved plan.md to src/plan.md.", actLine(FileAct.CUT, ActEnd(listOf("docs/plan.md"), emptyList(), null, "src/plan.md")))
    assertEquals("Pasted 2 files.", actLine(FileAct.COPY, ActEnd(listOf("a", "b"), emptyList(), null, "b")))
    assertEquals(
      "Pasted docs 2, but docs/key.pem was not copied whole.",
      actLine(FileAct.COPY, ActEnd(listOf("docs"), listOf("docs/key.pem"), "docs/key.pem was not copied whole.", "docs 2")),
    )
    assertEquals(
      "Pasted docs 2, but 5 files were not copied whole: docs/a, docs/b, docs/c and 2 more.",
      actLine(FileAct.COPY, ActEnd(listOf("docs"), listOf("docs/a", "docs/b", "docs/c", "docs/d", "docs/e"), "5 files were not copied whole.", "docs 2")),
    )
    // Nothing was made: the reason alone.
    assertEquals("There is no free name for x in docs.", actLine(FileAct.COPY, ActEnd(emptyList(), listOf("x"), "There is no free name for x in docs.")))
    assertEquals("x is already there. Nothing was done.", actLine(FileAct.CUT, ActEnd(emptyList(), listOf("x"), "x is already there. Nothing was done.")))
  }

  @Test
  fun `a copy into the same folder takes a number, into another folder the name`(@TempDir dir: Path) {
    val folder = Files.createDirectories(dir.toRealPath().resolve("work"))
    Files.createDirectories(folder.resolve("docs"))
    Files.createDirectories(folder.resolve("src"))
    Files.writeString(folder.resolve("docs/plan.md"), "p")
    val acts = FileActs(trash = { error("no Trash for a copy") })
    fun into(base: String) = (intoAgain(folder, base) as IntoLook.Found).into
    val from = folder.resolve("docs/plan.md")
    assertEquals("docs/plan 2.md", acts.copy(from, RowKind.FILE, into("docs"), namesToTry("plan.md", false)).made)
    assertEquals("docs/plan 3.md", acts.copy(from, RowKind.FILE, into("docs"), namesToTry("plan.md", false)).made)
    assertEquals("src/plan.md", acts.copy(from, RowKind.FILE, into("src"), namesToTry("plan.md", false)).made)
  }

  @Test
  fun `a cut file that is gone or is another kind now is not moved`(@TempDir dir: Path) {
    val folder = Files.createDirectories(dir.toRealPath().resolve("work"))
    val root = FilesRoot("k", null, "p", "work", folder.toString())
    Files.createDirectories(folder.resolve("docs"))
    assertTrue(lookAgain(FileTarget(root, "docs/plan.md", RowKind.FILE, false)) is Look.Refused)
    Files.createDirectories(folder.resolve("docs/plan.md"))
    assertTrue(lookAgain(FileTarget(root, "docs/plan.md", RowKind.FILE, false)) is Look.Refused)
  }

  @Test
  fun `a copy in j3 carries its row for j3 alone`() {
    val source = row(shop, "a.txt")
    val copied = FilesTransferable(listOf(Path.of("/w/shop/a.txt")), null, source)
    assertEquals(source, copied.getTransferData(SOURCE_FLAVOR))
    assertEquals(DataFlavor.javaJVMLocalObjectMimeType, SOURCE_FLAVOR.mimeType.substringBefore(';'))
    assertFalse(FilesTransferable(listOf(Path.of("/w/shop/a.txt")), null).isDataFlavorSupported(SOURCE_FLAVOR))
  }

  @Test
  fun `rows dragged in the tree are not dropped where they are, nor a folder into itself`() {
    val file = row(shop, "docs/plan.md")
    val docs = row(shop, "docs", RowKind.FOLDER)
    assertEquals(PASTE_SAME_FOLDER, dropRefusal(listOf(file), docs))
    // Beside another file of the same folder: easily made by a small move of the pointer.
    assertEquals(PASTE_SAME_FOLDER, dropRefusal(listOf(file), row(shop, "docs/other.md")))
    assertEquals(PASTE_SAME_FOLDER, dropRefusal(listOf(row(shop, "README.md")), row(shop, "", RowKind.TOP)))
    assertEquals(PASTE_INTO_ITSELF, dropRefusal(listOf(docs), docs))
    assertEquals(PASTE_INTO_ITSELF, dropRefusal(listOf(file, docs), row(shop, "docs/deep/x.md")))
    assertEquals(null, dropRefusal(listOf(docs), row(shop, "docs-old", RowKind.FOLDER)))
    assertEquals(null, dropRefusal(listOf(file), row(other, "docs", RowKind.FOLDER)))
    assertEquals(null, dropRefusal(listOf(file, row(shop, "README.md")), docs))
    assertEquals(WHY_GIT, dropRefusal(emptyList(), row(shop, ".git/hooks", RowKind.FOLDER)))
    assertEquals(null, dropRefusal(emptyList(), docs))
  }

  @Test
  fun `a file of another app is in the folder already by the names of the disk`(@TempDir dir: Path) {
    val docs = java.nio.file.Files.createDirectories(dir.resolve("docs"))
    val plan = java.nio.file.Files.writeString(docs.resolve("plan.md"), "x")
    val door = java.nio.file.Files.createSymbolicLink(dir.resolve("door"), docs)
    assertTrue(inFolder(plan, docs))
    assertTrue(inFolder(door.resolve("plan.md"), docs))
    assertFalse(inFolder(plan, dir))
    assertFalse(inFolder(dir.resolve("gone/plan.md"), docs))
  }
}
