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
  fun `a picture and a PDF open in a tab of their own kind, by the ending of the name`() {
    for (name in listOf("shot.png", "a.JPG", "b.jpeg", "c.gif", "d.webp", "icon.svg", "doc.pdf", "Doc.PDF", "a.b.png")) {
      assertEquals(true, opensInOwnTab(name), name)
      assertEquals(j3.ui.files.isPictureName(name) || j3.ui.files.isPdfName(name), opensInOwnTab(name), name)
    }
    for (name in listOf("a.kt", "archive.zip", "png", "pdf", ".png", "shot.png.txt", "notes.md", "")) assertEquals(false, opensInOwnTab(name), name)
  }

  @Test
  fun `the menu of a picture and of a PDF has no Edit File, and each other file has it`() {
    assertEquals(listOf("Open", "Edit File", "Add File to Message", "Copy Path"), fileMenu("a.kt"))
    assertEquals(listOf("Open", "Edit File", "Add File to Message", "Copy Path"), fileMenu("archive.zip"))
    for (name in listOf("shot.png", "doc.pdf", "icon.svg")) assertEquals(listOf("Open", "Add File to Message", "Copy Path"), fileMenu(name), name)
  }

  @Test
  fun `a changed file carries the status of its change, and a deleted one none`() {
    val changes = listOf(change("src/share/ShareLink.kt", ChangeKind.MODIFIED), change("db/0042.sql", ChangeKind.ADDED), change("old.txt", ChangeKind.DELETED))
    val tree = fileTree(listOf("src/share/ShareLink.kt", "db/0042.sql", "old.txt", "plain.txt"), changes)
    fun status(path: String): FileStatus? = generateSequence(tree) { rows -> rows.flatMap { it.children }.takeIf { it.isNotEmpty() } }.flatten().first { it.path == path }.status
    assertEquals(FileStatus.MODIFIED, status("src/share/ShareLink.kt"))
    assertEquals(FileStatus.ADDED, status("db/0042.sql"))
    assertNull(status("old.txt"))
    assertNull(status("plain.txt"))
    assertNull(status("src/share"))
  }

  private fun names(nodes: List<FileNode>, depth: Int = 0): List<String> =
    nodes.flatMap { node -> listOf("  ".repeat(depth) + node.name + (if (node.folder) "/" else "") + (node.status?.let { " ${it.name.first()}" } ?: "")) + names(node.children, depth + 1) }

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
  fun `the folder is read only for the thread in front, while the Files window is on screen`() {
    val seen = filesWork("A", "/work/a", showing = true, selected = "src/a.kt", reads = 7)
    assertEquals(FilesList("A", "/work/a", 7), seen.list)
    assertEquals(FilesPreview("A", "/work/a", "src/a.kt", 7), seen.preview)
    assertEquals(FilesWork(FilesList("A", "/work/a", 7), null), filesWork("A", "/work/a", true, null, 7))
    // A hidden window, or no thread: nothing is read and nothing is previewed.
    assertEquals(FilesWork(null, null), filesWork("A", "/work/a", false, "src/a.kt", 7))
    assertEquals(FilesWork(null, null), filesWork(null, null, true, "src/a.kt", 7))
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

  @Test
  fun `the switch names All, Changed with its count, and This thread`() {
    assertEquals(listOf(FilesShow.ALL to "All", FilesShow.CHANGED to "Changed 18", FilesShow.THREAD to "This thread"), showLabels(18, true))
    assertEquals(listOf(FilesShow.ALL to "All", FilesShow.CHANGED to "Changed 0", FilesShow.THREAD to "This thread"), showLabels(0, true))
    // A folder that is no repository has no Changed, and a thread that touched no file has no This thread.
    assertEquals(listOf(FilesShow.ALL to "All", FilesShow.THREAD to "This thread"), showLabels(null, true))
    assertEquals(listOf(FilesShow.ALL to "All", FilesShow.CHANGED to "Changed 2"), showLabels(2, false))
    assertEquals(listOf(FilesShow.ALL to "All"), showLabels(null, false))
    assertEquals(listOf("All", "Changed", "This thread"), FilesShow.entries.map { it.label })
  }

  @Test
  fun `the switch is a row of tabs - the count of Changed stands beside its word, not in it`() {
    assertEquals(
      listOf(FilesShow.ALL to j3.ui.TabWord("All"), FilesShow.CHANGED to j3.ui.TabWord("Changed", 18), FilesShow.THREAD to j3.ui.TabWord("This thread")),
      showTabs(18, true),
    )
    assertEquals(listOf(FilesShow.ALL to j3.ui.TabWord("All"), FilesShow.CHANGED to j3.ui.TabWord("Changed", 0)), showTabs(0, false))
    assertEquals(listOf(FilesShow.ALL to j3.ui.TabWord("All")), showTabs(null, false))
  }

  @Test
  fun `each Show value picks its paths from the same list`() {
    val paths = listOf("a.kt", "b.kt", "c.kt", "docs/d.md")
    val changes = listOf(change("b.kt", ChangeKind.MODIFIED), change("docs/d.md", ChangeKind.ADDED), change("gone.kt", ChangeKind.DELETED), change("new-but-gone.kt", ChangeKind.ADDED))
    val touched = setOf("c.kt", "a.kt", "was-here.kt")
    assertEquals(paths, shownPaths(FilesShow.ALL, paths, changes, touched))
    // A deleted change has no row, and neither has a change whose file is not listed.
    assertEquals(listOf("b.kt", "docs/d.md"), shownPaths(FilesShow.CHANGED, paths, changes, touched))
    // A touched file that is gone has no row.
    assertEquals(listOf("a.kt", "c.kt"), shownPaths(FilesShow.THREAD, paths, changes, touched))
    assertEquals(2, changedCount(paths, changes))
  }

  private fun tool(key: String, kind: String, paths: List<String> = emptyList(), status: j3.agents.ToolStatus = j3.agents.ToolStatus.DONE, diff: String? = null, parent: String? = null) =
    j3.threads.TranscriptItem.ToolCall(key, "t", kind, status, paths = paths, diff = diff?.let { j3.agents.FileDiff(it, null, "x") }, parent = parent)

  @Test
  fun `the files of a thread are what its calls read, edited and moved`() {
    val items = listOf(
      tool("1", "read", listOf("/work/a/src/A.kt")),
      tool("2", "edit", diff = "/work/a/src/B.kt"),
      tool("3", "edit", listOf("/work/a/failed.kt"), status = j3.agents.ToolStatus.FAILED),
      tool("4", "read", listOf("docs/sub.md"), parent = "9"),
      tool("5", "read", listOf("/elsewhere/x.kt", "/work/ab/y.kt")),
      tool("6", "move", listOf("a/../../b", "src/../top.txt", "/work/a/src/../up.kt")),
      tool("7", "execute", listOf("/work/a/ran.sh")),
      tool("8", "delete", listOf("/work/a/removed.kt")),
      tool("10", "read", listOf("/work/a", "", "..")),
    )
    assertEquals(setOf("src/A.kt", "src/B.kt", "docs/sub.md", "top.txt", "up.kt", "removed.kt"), threadFiles(items, "/work/a"))
    assertEquals(setOf("src/A.kt"), threadFiles(listOf(tool("1", "read", listOf("/work/a/src/A.kt"))), "/work/a/"))
  }

  @Test
  fun `every file has a type mark`() {
    assertEquals(TypeMark("M↓", MarkTone.BLUE), typeMark("notes.md"))
    assertEquals(TypeMark("M↓", MarkTone.BLUE), typeMark("README.MARKDOWN"))
    assertEquals(TypeMark("K", MarkTone.VIOLET), typeMark("Composer.kt"))
    assertEquals(TypeMark("kts", MarkTone.GREEN), typeMark("settings.gradle.kts"))
    assertEquals(TypeMark("{}", MarkTone.AMBER), typeMark("j3.json"))
    assertEquals(TypeMark(".gi", MarkTone.GREY), typeMark(".gitignore"))
    assertEquals(TypeMark("mak", MarkTone.GREY), typeMark("Makefile"))
    assertEquals(TypeMark("yam", MarkTone.GREY), typeMark("a.YAML"))
    assertEquals(TypeMark("c", MarkTone.GREY), typeMark("main.c"))
    assertEquals(TypeMark("loc", MarkTone.GREY), typeMark(".env.local"))
    assertEquals(TypeMark("a", MarkTone.GREY), typeMark("a."))
  }

  @Test
  fun `a folder is toned by its last name`() {
    assertEquals(FolderTone.SOURCE, treeFolderTone("src"))
    assertEquals(FolderTone.SOURCE, treeFolderTone("app/main"))
    for (name in listOf("test", "tests", "testSrc", "__tests__", "plugins/j3/testSrc")) assertEquals(FolderTone.TEST, treeFolderTone(name), name)
    assertEquals(FolderTone.OTHER, treeFolderTone("docs/superpowers"))
    assertEquals(FolderTone.OTHER, treeFolderTone("srcs"))
  }

  @Test
  fun `the root row names the project and its folder from home`() {
    assertEquals(RootRow("j3", "~/XcodeProjects/j3"), rootRow("j3", "/Users/me/XcodeProjects/j3", "/Users/me"))
    assertEquals(RootRow("j3", "~"), rootRow("j3", "/Users/me", "/Users/me"))
    assertEquals(RootRow("tool", "/opt/tool"), rootRow("tool", "/opt/tool", "/Users/me"))
    assertEquals(RootRow("x", "/Users/meme/x"), rootRow("x", "/Users/meme/x", "/Users/me"))
  }

  @Test
  fun `ignored files are rows, and an ignored folder is one row with nothing in it`() {
    val tree = fileTree(listOf("src/a.kt", "README.md"), emptyList(), listOf("build/", "debug.log", "src/gen/", "src/x.tmp", "deep/only/cache/"))
    assertEquals(
      listOf("build/ I", "deep/only/", "  cache/ I", "src/", "  gen/ I", "  a.kt", "  x.tmp I", "README.md", "debug.log I"),
      names(tree),
    )
    assertEquals("build", tree[0].path)
    assertEquals(emptyList<FileNode>(), tree[0].children)
  }

  @Test
  fun `the Show choice is each thread's own`() {
    val controller = RightPanelController()
    assertEquals(FilesShow.ALL, controller.showOf("A"))
    controller.show("A", FilesShow.CHANGED)
    controller.show("B", FilesShow.THREAD)
    assertEquals(FilesShow.CHANGED, controller.showOf("A"))
    controller.retain(setOf("B"))
    assertEquals(FilesShow.ALL, controller.showOf("A"))
    assertEquals(FilesShow.THREAD, controller.showOf("B"))
  }

  @Test
  fun `what was read of one folder is not shown for another`() {
    assertEquals(true, samePlace("A", "/work/a", "A", "/work/a"))
    // Another thread, and the same thread in another folder: nothing of what was shown stays.
    assertEquals(false, samePlace("A", "/work/a", "B", "/work/a"))
    assertEquals(false, samePlace("A", "/work/a", "A", "/trees/a"))
    assertEquals(false, samePlace("A", "/work/a", null, null))
    assertEquals(true, samePlace(null, null, null, null))
  }

  @Test
  fun `the folders on the way to open rows are found without asking every row about every other`() {
    assertEquals(setOf("a", "a/b", "a/b/c", "x"), withFoldersAbove(setOf("a/b/c", "x")))
    assertEquals(emptySet<String>(), withFoldersAbove(emptySet()))
  }

  @Test
  fun `the tree is built again only when what it is built from is another`() {
    val paths = listOf("a.kt")
    val key = TreeKey(paths, emptyList(), emptyList(), FilesShow.ALL, "", RootRow("j3", "~/j3"), emptySet())
    assertEquals(key, TreeKey(paths, emptyList(), emptyList(), FilesShow.ALL, "", RootRow("j3", "~/j3"), emptySet()))
    assertEquals(false, key == key.copy(show = FilesShow.CHANGED))
    assertEquals(false, key == key.copy(changes = listOf(change("a.kt", ChangeKind.MODIFIED))))
    assertEquals(false, key == key.copy(query = "a"))
  }

  @Test
  fun `a link is a row that says where it leads`() {
    val tree = fileTree(listOf("leak", "src/a.kt", "src/to-a"), emptyList(), links = mapOf("leak" to "/etc/hosts", "src/to-a" to "a.kt"))
    fun node(path: String) = generateSequence(tree) { rows -> rows.flatMap { it.children }.takeIf { it.isNotEmpty() } }.flatten().first { it.path == path }
    assertEquals("/etc/hosts", node("leak").link)
    assertEquals("a.kt", node("src/to-a").link)
    assertNull(node("src/a.kt").link)
    assertEquals("/etc/hosts", filteredFiles(listOf("leak", "src/a.kt"), "leak", emptyList(), links = mapOf("leak" to "/etc/hosts")).single().link)
  }

  @Test
  fun `the words under the pointer name the target of a link as it is written`() {
    assertEquals("Link to /etc/hosts", linkTip("/etc/hosts"))
    assertEquals("Link to ../shared/notes.md", linkTip("../shared/notes.md"))
    // A target that could not be read is said, not guessed.
    assertEquals("Link: where it leads could not be read", linkTip(""))
    // Nothing in a target is taken as markup, a character that is not drawn is shown by its number, and a long one is cut.
    assertEquals("Link to &lt;html&gt;&lt;b&gt;x", linkTip("<html><b>x"))
    assertEquals("Link to a⟨U+202E⟩b", linkTip("a\u202Eb"))
    assertEquals("Link to " + "a".repeat(200) + "…", linkTip("a".repeat(500)))
  }

  @Test
  fun `the name of the first row asks for the weight between regular and bold`() {
    val font = mediumWeight(java.awt.Font("Dialog", java.awt.Font.PLAIN, 13))
    assertEquals(java.awt.font.TextAttribute.WEIGHT_MEDIUM, font.attributes[java.awt.font.TextAttribute.WEIGHT])
    assertEquals(13, font.size)
    assertEquals(false, font.isBold)
  }
}
