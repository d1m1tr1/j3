package j3.ui.diff

import j3.changes.ChangeKind
import j3.changes.FileChange
import j3.ui.right.ChangeScope
import j3.ui.right.changeTree
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class DiffTabStateTest {
  private fun change(path: String) = FileChange(path, ChangeKind.MODIFIED, 1, 0, false, committed = true)

  @Test
  fun `the tab is named after the scope and the file`() {
    assertEquals("Branch diff · Composer.kt", diffTabTitle(ChangeScope.BRANCH, "src/j3/ui/chat/Composer.kt"))
    assertEquals("Turn diff · Composer.kt", diffTabTitle(ChangeScope.THIS_TURN, "Composer.kt"))
    assertEquals("Thread diff · Composer.kt", diffTabTitle(ChangeScope.SINCE_START, "a/Composer.kt"))
    assertEquals("Uncommitted diff · Composer.kt", diffTabTitle(ChangeScope.UNCOMMITTED, "a/Composer.kt"))
    assertEquals("Branch diff", diffTabTitle(ChangeScope.BRANCH, null))
    assertEquals("Thread diff", diffTabTitle(ChangeScope.SINCE_START, "odd/"))
  }

  @Test
  fun `the position says the change and the file, the file alone, or nothing`() {
    assertEquals("change 1 of 2 · file 1 of 18", positionText(1, 2, 1, 18))
    assertEquals("change 2 of 2 · file 18 of 18", positionText(2, 2, 18, 18))
    // No change to step through: a binary file, or two sides that are the same.
    assertEquals("file 1 of 18", positionText(null, 0, 1, 18))
    assertEquals("file 3 of 18", positionText(1, 0, 3, 18))
    // The file is not in the list.
    assertEquals("", positionText(1, 2, null, 18))
    assertEquals("", positionText(null, 0, null, 0))
  }

  @Test
  fun `the change at the caret is the last that begins at or above it`() {
    val starts = listOf(5, 40, 90)
    assertEquals(1, changeAt(starts, 0))
    assertEquals(1, changeAt(starts, 5))
    assertEquals(1, changeAt(starts, 39))
    assertEquals(2, changeAt(starts, 40))
    assertEquals(3, changeAt(starts, 500))
    assertNull(changeAt(emptyList(), 3))
  }

  @Test
  fun `the labels name what stands on each side, for each scope`() {
    fun labels(scope: ChangeScope, kind: ChangeKind = ChangeKind.MODIFIED, branch: String? = "j3/paste-fix", uncommitted: Boolean = false) =
      revisionLabels(scope, kind, "main", "608e29d0aa11bb22", branch, "74145a5", uncommitted)
    assertEquals("main · 608e29d" to "j3/paste-fix · 74145a5", labels(ChangeScope.BRANCH))
    assertEquals("thread start · 608e29d" to "j3/paste-fix · 74145a5", labels(ChangeScope.SINCE_START))
    assertEquals("before this turn" to "now", labels(ChangeScope.THIS_TURN))
    assertEquals("last commit · 608e29d" to "uncommitted", labels(ChangeScope.UNCOMMITTED))
    // Work that is not committed is said where the right side is a commit.
    assertEquals("main · 608e29d" to "j3/paste-fix · 74145a5 + uncommitted", labels(ChangeScope.BRANCH, uncommitted = true))
    assertEquals("thread start · 608e29d" to "j3/paste-fix · 74145a5 + uncommitted", labels(ChangeScope.SINCE_START, uncommitted = true))
    assertEquals("before this turn" to "now", labels(ChangeScope.THIS_TURN, uncommitted = true))
    assertEquals("last commit · 608e29d" to "uncommitted", labels(ChangeScope.UNCOMMITTED, uncommitted = true))
    // A checkout on no branch.
    assertEquals("main · 608e29d" to "HEAD · 74145a5", labels(ChangeScope.BRANCH, branch = null))
    // An added and a deleted file.
    assertEquals("New file" to "j3/paste-fix · 74145a5", labels(ChangeScope.BRANCH, ChangeKind.ADDED))
    assertEquals("main · 608e29d" to "Deleted", labels(ChangeScope.BRANCH, ChangeKind.DELETED))
    assertEquals("New file" to "now", labels(ChangeScope.THIS_TURN, ChangeKind.ADDED))
    // What is not known is left out.
    assertEquals("base" to "HEAD", revisionLabels(ChangeScope.BRANCH, ChangeKind.MODIFIED, null, null, null, null, false))
    assertEquals("main · 608e29d → j3/paste-fix · 74145a5", unifiedLabel(labels(ChangeScope.BRANCH)))
  }

  private val files = listOf("tools/dev.sh", "src/j3/ui/chat/Composer.kt", "src/j3/ui/ClipboardImage.kt", "README.md").map { change(it) }

  @Test
  fun `the next file is the next in the order Changes draws, closed groups included`() {
    // Drawn: src/j3/ui { chat/Composer.kt, ClipboardImage.kt }, tools { dev.sh }, README.md.
    val rows = changeTree(files, grouped = true, collapsed = emptySet(), viewed = emptySet())
    assertEquals("src/j3/ui/ClipboardImage.kt", nextFile(rows, "src/j3/ui/chat/Composer.kt", forward = true))
    assertEquals("tools/dev.sh", nextFile(rows, "src/j3/ui/ClipboardImage.kt", forward = true))
    assertEquals("README.md", nextFile(rows, "tools/dev.sh", forward = true))
    // The last file has none after it, and the first none before it.
    assertNull(nextFile(rows, "README.md", forward = true))
    assertNull(nextFile(rows, "src/j3/ui/chat/Composer.kt", forward = false))
    assertEquals("tools/dev.sh", nextFile(rows, "README.md", forward = false))
    // A file that is gone from the list goes to an end of it.
    assertEquals("src/j3/ui/chat/Composer.kt", nextFile(rows, "gone.kt", forward = true))
    assertEquals("README.md", nextFile(rows, null, forward = false))
    assertNull(nextFile(emptyList(), "a", forward = true))
    // Not grouped, the order is that list's.
    val flat = changeTree(files, grouped = false, collapsed = emptySet(), viewed = emptySet())
    assertEquals("src/j3/ui/chat/Composer.kt", nextFile(flat, "src/j3/ui/ClipboardImage.kt", forward = true))
    assertEquals(1 to 4, fileNumber(rows, "src/j3/ui/chat/Composer.kt") to fileNumber(rows, "README.md"))
    assertNull(fileNumber(rows, "gone.kt"))
  }

  @Test
  fun `the tab says a plain sentence when it has no diff to show`() {
    fun says(thread: Boolean = true, settled: Boolean = false, path: String? = "src/a.kt", read: Boolean = true, problem: String? = null, listed: Boolean = true) =
      diffTabSentence(thread, settled, path, read, problem, listed)
    assertNull(says())
    assertEquals("The thread of this diff is gone.", says(thread = false))
    assertEquals("This thread is settled, so its changes are not shown here.", says(settled = true))
    assertEquals("No file is chosen. Choose a file in Changes.", says(path = null))
    // While the list is read nothing is said, and nothing of before is shown.
    assertEquals("", says(read = false))
    assertEquals("git was not found, so changes cannot be listed.", says(problem = "git was not found, so changes cannot be listed.", listed = false))
    assertEquals("a.kt is not among these changes now.", says(listed = false))
  }

  @Test
  fun `the key of the next thread goes to the next file only while a diff tab has the focus`() {
    assertEquals(true, keyGoesToFile(focusInDiffTab = true))
    assertEquals(false, keyGoesToFile(focusInDiffTab = false))
  }

  @Test
  fun `the diff on screen stays only while it is the diff of what is chosen`() {
    fun stays(path: String? = "src/a.kt", scope: ChangeScope = ChangeScope.BRANCH, base: String? = "608e29d") =
      diffStays("src/a.kt", ChangeScope.BRANCH, "608e29d", path, scope, base)
    // The folder was read again, or the list is on its way: the same file in the same scope stays, with its scroll position.
    assertEquals(true, stays())
    assertEquals(true, stays(base = null))
    // Another file, another scope, or another commit to compare with: the diff of before is taken off at once.
    assertEquals(false, stays(path = "src/b.kt"))
    assertEquals(false, stays(path = null))
    assertEquals(false, stays(scope = ChangeScope.UNCOMMITTED))
    assertEquals(false, stays(scope = ChangeScope.UNCOMMITTED, base = null))
    assertEquals(false, stays(base = "74145a5"))
    // Nothing is on screen: nothing stays.
    assertEquals(false, diffStays(null, null, null, "src/a.kt", ChangeScope.BRANCH, "608e29d"))
  }

  @Test
  fun `the layout is side by side at first, and what was kept after that`() {
    assertEquals(DiffLayout.SIDE_BY_SIDE, diffLayout(null))
    assertEquals(DiffLayout.SIDE_BY_SIDE, diffLayout("nonsense"))
    assertEquals(DiffLayout.UNIFIED, diffLayout("UNIFIED"))
    assertEquals(listOf("Side by side", "Unified"), DiffLayout.entries.map { it.label })
  }

  @Test
  fun `a toolbar with too little room gives up Ignore whitespace first, then the long words of the position, then the position`() {
    // What the dev build measured: 760 for everything, 116 for the button, 76 saved by the short words.
    fun fit(width: Int) = toolbarFit(width, full = 760, whitespace = 116, shortSaves = 76)
    assertEquals(ToolbarFit(whitespace = true, position = PositionShown.FULL), fit(760))
    assertEquals(ToolbarFit(whitespace = true, position = PositionShown.FULL), fit(1200))
    // One pixel less and the button would go to a second line: it is an entry of Diff options instead.
    assertEquals(ToolbarFit(whitespace = false, position = PositionShown.FULL), fit(759))
    assertEquals(ToolbarFit(whitespace = false, position = PositionShown.FULL), fit(644))
    assertEquals(ToolbarFit(whitespace = false, position = PositionShown.SHORT), fit(643))
    assertEquals(ToolbarFit(whitespace = false, position = PositionShown.SHORT), fit(568))
    // At 560 the toolbar is still one line: the position gives way.
    assertEquals(ToolbarFit(whitespace = false, position = PositionShown.NONE), fit(560))
    // A tab that is not laid out yet says nothing about room.
    assertEquals(ToolbarFit(whitespace = true, position = PositionShown.FULL), fit(0))
  }

  @Test
  fun `the short words of the position are numbers alone`() {
    assertEquals("1/2 · 1/18", positionShort(1, 2, 1, 18))
    assertEquals("3/18", positionShort(null, 0, 3, 18))
    assertEquals("", positionShort(1, 2, null, 18))
  }

  @Test
  fun `the buttons of a comment stay in one line, smaller in a narrow box, and Cancel goes to the corner below 260`() {
    assertEquals(CommentRow(compact = false, cancelInCorner = false), commentRow(400))
    assertEquals(CommentRow(compact = false, cancelInCorner = false), commentRow(COMMENT_ROW_FULL))
    assertEquals(CommentRow(compact = true, cancelInCorner = false), commentRow(COMMENT_ROW_FULL - 1))
    assertEquals(CommentRow(compact = true, cancelInCorner = false), commentRow(260))
    assertEquals(CommentRow(compact = true, cancelInCorner = true), commentRow(259))
    assertEquals(CommentRow(compact = false, cancelInCorner = false), commentRow(0))
  }

  private val self = j3.repos.Repo("/p/app", "/p/app", "app", j3.repos.RepoKind.SELF)
  private val lib = j3.repos.Repo("/p/app/libs/x", "/p/app", "libs/x", j3.repos.RepoKind.SUBMODULE, parent = "/p/app")
  private fun open(path: String) = FileChange(path, ChangeKind.MODIFIED, 1, 0, false, committed = false)
  private val ownList = j3.changes.ThreadChanges(listOf(change("src/a.kt"), change("libs/readme.md")), null, base = "base1")
  private val inLib = j3.changes.RepoChanges(lib, null, j3.changes.ThreadChanges(listOf(open("proto.txt"), open("src/a.kt")), null, base = "head2"), head = "3f2a9c1")

  @Test
  fun `a file of the own repository opens the diff tab in the scope in front`() {
    assertEquals(
      DiffSource("/p/app", change("src/a.kt"), ChangeScope.SINCE_START, "base1", own = true),
      diffSource("src/a.kt", "/p/app", ChangeScope.SINCE_START, ownList, listOf(inLib)),
    )
    assertEquals(ChangeScope.BRANCH, diffSource("libs/readme.md", "/p/app", ChangeScope.BRANCH, ownList, listOf(inLib))?.scope)
  }

  @Test
  fun `a file of a submodule opens the diff tab in Uncommitted for that submodule`() {
    assertEquals(
      DiffSource("/p/app/libs/x", open("proto.txt"), ChangeScope.UNCOMMITTED, "head2", own = false),
      diffSource("libs/x/proto.txt", "/p/app", ChangeScope.SINCE_START, ownList, listOf(inLib)),
    )
    // The same name in the submodule and in the repository are two files.
    assertEquals("/p/app/libs/x", diffSource("libs/x/src/a.kt", "/p/app", ChangeScope.BRANCH, ownList, listOf(inLib))?.root)
  }

  @Test
  fun `a file of a repository in a bare folder opens in Uncommitted for its repository, and the deepest repository has it`() {
    val backend = j3.repos.Repo("/p/s/backend", "/p/s", "backend", j3.repos.RepoKind.SIBLING)
    val proto = j3.repos.Repo("/p/s/backend/libs/proto", "/p/s", "backend/libs/proto", j3.repos.RepoKind.SUBMODULE, parent = backend.root)
    val inBackend = j3.changes.RepoChanges(backend, "main", j3.changes.ThreadChanges(listOf(open("server.kt")), null, base = "b1"))
    val inProto = j3.changes.RepoChanges(proto, null, j3.changes.ThreadChanges(listOf(open("p.txt")), null, base = "p1"))
    assertEquals(DiffSource(backend.root, open("server.kt"), ChangeScope.UNCOMMITTED, "b1", own = false), diffSource("backend/server.kt", "/p/s", ChangeScope.UNCOMMITTED, null, listOf(inBackend, inProto)))
    assertEquals(DiffSource(proto.root, open("p.txt"), ChangeScope.UNCOMMITTED, "p1", own = false), diffSource("backend/libs/proto/p.txt", "/p/s", ChangeScope.UNCOMMITTED, null, listOf(inBackend, inProto)))
  }

  @Test
  fun `a file that no list has, no file, and a repository that is not read give no diff`() {
    assertNull(diffSource("gone.kt", "/p/app", ChangeScope.SINCE_START, ownList, listOf(inLib)))
    assertNull(diffSource(null, "/p/app", ChangeScope.SINCE_START, ownList, listOf(inLib)))
    assertNull(diffSource("libs/x/proto.txt", "/p/app", ChangeScope.SINCE_START, ownList, listOf(inLib.copy(changes = null))))
    // A repository that is not below the folder of the thread is none of its files.
    assertNull(diffSource("proto.txt", "/p/other", ChangeScope.UNCOMMITTED, null, listOf(inLib)))
  }

  @Test
  fun `the diff on screen does not stay for the same path in another repository`() {
    org.junit.jupiter.api.Assertions.assertTrue(diffStays("lib/a", ChangeScope.UNCOMMITTED, "c1", "lib/a", ChangeScope.UNCOMMITTED, "c1", shownRoot = "/p/app/lib", root = "/p/app/lib"))
    org.junit.jupiter.api.Assertions.assertFalse(diffStays("lib/a", ChangeScope.UNCOMMITTED, "c1", "lib/a", ChangeScope.UNCOMMITTED, "c1", shownRoot = "/p/app/lib", root = "/p/app"))
    // While the list is read again the repository is not known: the diff stays.
    org.junit.jupiter.api.Assertions.assertTrue(diffStays("lib/a", ChangeScope.UNCOMMITTED, "c1", "lib/a", ChangeScope.UNCOMMITTED, null, shownRoot = "/p/app/lib", root = null))
  }

  @Test
  fun `a path that another repository of the place lists is once among the files, as a file of that repository`() {
    val nested = j3.repos.Repo("/p/app/lib", "/p/app", "lib", j3.repos.RepoKind.SIBLING)
    val inNested = j3.changes.RepoChanges(nested, "main", j3.changes.ThreadChanges(listOf(open("a")), null, base = "n1"))
    val own = j3.changes.ThreadChanges(listOf(change("lib/a"), change("lib/b"), change("src/a.kt")), null, base = "c1")
    assertEquals(listOf("lib/b", "src/a.kt"), withoutShadowed(own, "/p/app", listOf(inNested))?.files?.map { it.path })
    assertEquals(own, withoutShadowed(own, "/p/app", emptyList()))
    assertNull(withoutShadowed(null, "/p/app", listOf(inNested)))
  }
}
