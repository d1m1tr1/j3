package j3.ui.right

import j3.changes.ChangeKind
import j3.changes.FileChange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class FilesTabTest {
  private fun change(path: String, kind: ChangeKind) = FileChange(path, kind, 1, 0, binary = false, committed = false)

  @Test
  fun `a file is previewed as text unless it is too large or binary`() {
    assertEquals(PreviewKind.TEXT, previewKind(0, false))
    assertEquals(PreviewKind.TEXT, previewKind(1_000_000, false))
    assertEquals(PreviewKind.TOO_LARGE, previewKind(1_000_001, false))
    assertEquals(PreviewKind.BINARY, previewKind(10, true))
    // Size is known without opening the file, so it is asked first.
    assertEquals(PreviewKind.TOO_LARGE, previewKind(5_000_000, true))
    assertEquals("Too large to preview", previewMessage(PreviewKind.TOO_LARGE))
    assertEquals("Binary file", previewMessage(PreviewKind.BINARY))
    assertNull(previewMessage(PreviewKind.TEXT))
  }

  @Test
  fun `a changed file carries the mark of its change`() {
    val changes = listOf(change("src/share/ShareLink.kt", ChangeKind.MODIFIED), change("db/0042.sql", ChangeKind.ADDED), change("old.txt", ChangeKind.DELETED))
    assertEquals("M", changeMark("src/share/ShareLink.kt", changes))
    assertEquals("A", changeMark("db/0042.sql", changes))
    assertEquals("D", changeMark("old.txt", changes))
    assertNull(changeMark("src/share/ShareToken.kt", changes))
    assertNull(changeMark("src/share", changes))
  }

  private fun names(nodes: List<FileNode>, depth: Int = 0): List<String> =
    nodes.flatMap { node -> listOf("  ".repeat(depth) + node.name + (if (node.folder) "/" else "") + (node.mark?.let { " $it" } ?: "")) + names(node.children, depth + 1) }

  @Test
  fun `paths become a tree with folders first, and a chain of single folders is one row`() {
    val paths = listOf("j3.json", "src/share/ShareLink.kt", "src/share/ShareToken.kt", "src/web/App.kt", "db/migrations/0042_share_links.sql", "README.md", ".gitignore")
    val changes = listOf(change("src/share/ShareLink.kt", ChangeKind.MODIFIED), change("db/migrations/0042_share_links.sql", ChangeKind.ADDED))
    assertEquals(
      listOf(
        "db/migrations/", "  0042_share_links.sql A",
        "src/", "  share/", "    ShareLink.kt M", "    ShareToken.kt", "  web/", "    App.kt",
        ".gitignore", "README.md", "j3.json",
      ),
      names(fileTree(paths, changes)),
    )
    val tree = fileTree(paths, changes)
    // Every row knows its path from the folder's top.
    assertEquals("db/migrations", tree[0].path)
    assertEquals("db/migrations/0042_share_links.sql", tree[0].children[0].path)
    assertEquals("src/share/ShareLink.kt", tree[1].children[0].children[0].path)
    assertEquals(emptyList<FileNode>(), fileTree(emptyList(), emptyList()))
  }

  @Test
  fun `a path with an empty or odd name does not break the tree`() {
    assertEquals(listOf("a/", "  b.txt", "c.txt"), names(fileTree(listOf("a//b.txt", "/c.txt", "", "a/b.txt"), emptyList())))
  }

  @Test
  fun `a filter gives the matching files as rows named by their paths`() {
    val paths = listOf("src/share/ShareLink.kt", "src/share/ShareToken.kt", "docs/sharing.md", "src/Main.kt")
    val found = filteredFiles(paths, "sharel", listOf(change("src/share/ShareLink.kt", ChangeKind.MODIFIED)))
    assertEquals(listOf("src/share/ShareLink.kt M"), names(found))
    assertEquals("src/share/ShareLink.kt", found.single().path)
    assertEquals(false, found.single().folder)
    assertEquals(emptyList<String>(), names(filteredFiles(paths, "zzz", emptyList())))
  }

  @Test
  fun `text is put into a draft at the caret, set off by spaces`() {
    assertEquals("@src/a.kt " to 10, insertIntoDraft("", 0, "@src/a.kt"))
    assertEquals("Look at @src/a.kt " to 18, insertIntoDraft("Look at ", 8, "@src/a.kt"))
    assertEquals("Look at @src/a.kt " to 18, insertIntoDraft("Look at", 7, "@src/a.kt"))
    assertEquals("Look @src/a.kt at" to 15, insertIntoDraft("Look at", 5, "@src/a.kt"))
    // A caret outside the text is taken as its end.
    assertEquals("a @b " to 5, insertIntoDraft("a", 99, "@b"))
    // A block goes on lines of its own.
    assertEquals("See:\n```\nx\n```\n" to 15, insertIntoDraft("See:", 4, "```\nx\n```\n"))
  }

  @Test
  fun `the folder is read only for the thread in front, while its Files tab is the one in sight`() {
    val seen = filesWork("A", "/work/a", RightTab.FILES, showing = true, selected = "src/a.kt", reads = 7)
    assertEquals(FilesList("A", "/work/a", 7), seen.list)
    assertEquals(FilesPreview("A", "/work/a", "src/a.kt", 7), seen.preview)
    assertEquals(FilesWork(FilesList("A", "/work/a", 7), null), filesWork("A", "/work/a", RightTab.FILES, true, null, 7))
    // Another tab in front, a hidden panel, or no thread: nothing is read and nothing is previewed.
    assertEquals(FilesWork(null, null), filesWork("A", "/work/a", RightTab.CHANGES, true, "src/a.kt", 7))
    assertEquals(FilesWork(null, null), filesWork("A", "/work/a", RightTab.FILES, false, "src/a.kt", 7))
    assertEquals(FilesWork(null, null), filesWork(null, null, RightTab.FILES, true, "src/a.kt", 7))
  }

  @Test
  fun `a preview is kept only for the same file of the same folder of the same thread`() {
    val wanted = FilesPreview("A", "/work/a", "src/a.kt", 8)
    assertEquals(true, samePreviewFile(FilesPreview("A", "/work/a", "src/a.kt", 7), wanted))
    assertEquals(false, samePreviewFile(FilesPreview("A", "/work/a", "src/b.kt", 7), wanted))
    assertEquals(false, samePreviewFile(FilesPreview("B", "/work/a", "src/a.kt", 7), wanted))
    // The first turn can move a thread into a worktree: the same path is another file then.
    assertEquals(false, samePreviewFile(FilesPreview("A", "/work/tree", "src/a.kt", 7), wanted))
    assertEquals(false, samePreviewFile(null, wanted))
    assertEquals(false, samePreviewFile(wanted, null))
  }
}
