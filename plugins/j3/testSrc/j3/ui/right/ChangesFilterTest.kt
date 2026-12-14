package j3.ui.right

import j3.changes.ChangeKind
import j3.changes.FileChange
import j3.changes.RepoChanges
import j3.changes.ThreadChanges
import j3.git.CUT_OFF_REFUSAL
import j3.git.CommitSelection
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Issue #46: Changes lists one file or one folder alone, and its Commit takes only what it lists. */
class ChangesFilterTest {
  private fun change(path: String, committed: Boolean = false, untracked: Boolean = false) = FileChange(path, ChangeKind.MODIFIED, 1, 0, binary = false, committed = committed, untracked = untracked)
  private val file = ChangesFilter.Path("t1", "internal/pricing/feed.go", folder = false)
  private val docs = ChangesFilter.Path("t1", "docs", folder = true)

  @Test
  fun `a file filter lists that file alone, and a folder filter what lies below it`() {
    val all = listOf(change("internal/pricing/feed.go"), change("internal/pricing/feed.go.bak"), change("feed.go"), change("x/internal/pricing/feed.go"))
    assertEquals(listOf(change("internal/pricing/feed.go")), filterChanges(all, file))
    assertEquals(listOf(change("feed.go")), filterChanges(all, ChangesFilter.Path("t1", "feed.go", folder = false)))
    val tree = listOf(change("docs/a.md"), change("docs/x/b.md"), change("docs2/c.md"), change("docs"), change("src/docs/d.md"))
    assertEquals(listOf(change("docs/a.md"), change("docs/x/b.md")), filterChanges(tree, docs))
    // The top row: everything.
    assertEquals(tree, filterChanges(tree, ChangesFilter.Path("t1", "", folder = true)))
  }

  @Test
  fun `the selection of a path filter holds only the uncommitted files that the list shows`() {
    val changes = ThreadChanges(listOf(change("docs/a.md"), change("docs/new.md", untracked = true), change("docs/old.md", committed = true), change("src/x.kt"), change("notes.md", untracked = true)), null)
    val listed = filterChanges(changes.files, docs)
    assertEquals(CommitSelection(listOf("docs/a.md"), listOf("docs/new.md"), null), filteredSelection(listed, changes))
    // A path that the read does not have is never taken, even when handed in.
    assertEquals(CommitSelection(listOf("docs/a.md"), emptyList(), null), filteredSelection(listOf(change("docs/a.md"), change("docs/ghost.md")), changes))
    // A cut list refuses, a failed read takes nothing.
    assertEquals(CommitSelection(emptyList(), emptyList(), CUT_OFF_REFUSAL), filteredSelection(listed, changes.copy(notListed = 3)))
    assertEquals(CommitSelection(emptyList(), emptyList(), null), filteredSelection(listed, changes.copy(problem = "no")))
    assertEquals(CommitSelection(emptyList(), emptyList(), null), filteredSelection(listed, null))
  }

  @Test
  fun `in a repository beside, a path filter keeps that repository's files under the path, with no pointer`() {
    fun repo(root: String, vararg files: String) = RepoChanges(
      j3.repos.Repo(root, "/w", root.substringAfterLast('/'), j3.repos.RepoKind.entries.first()), "main", ThreadChanges(files.map { change(it) }, null),
      pointers = listOf(j3.changes.PointerMove("lib", "a", "b")),
    )
    val all = listOf(repo("/w/web", "src/feed.go", "src/other.go"), repo("/w/api", "src/feed.go"))
    val kept = filterRepoChanges(all, "/w", ChangesFilter.Path("t1", "web/src/feed.go", folder = false))
    assertEquals(listOf("/w/web"), kept.map { it.repo.root })
    assertEquals(listOf("src/feed.go"), kept.single().changes!!.files.map { it.path })
    assertTrue(kept.single().pointers.isEmpty())
    assertEquals(listOf("src/feed.go", "src/other.go"), filterRepoChanges(all, "/w", ChangesFilter.Path("t1", "web", folder = true)).single().changes!!.files.map { it.path })
  }

  @Test
  fun `Commit stays for a path filter, not for a turn, and the filter goes with its thread or the cross`() {
    assertTrue(commitShown(file))
    assertTrue(commitShown(null))
    assertFalse(commitShown(ChangesFilter.Turn("t1", 2, setOf("a.md"))))
    assertEquals(file, filterFor(file, "t1"))
    assertNull(filterFor(file, "t2"))
    assertNull(filterFor(file, null))
    assertNull(filterAfterScopePicked(file))
    assertNull(filterAfterScopePicked(ChangesFilter.Turn("t1", 2, setOf("a.md"))))
  }

  @Test
  fun `the chip names the file or the folder with a slash, and its tooltip the whole path`() {
    assertEquals("feed.go", filterChip(file))
    assertEquals("docs/", filterChip(docs))
    assertEquals("shop/", filterChip(ChangesFilter.Path("t1", "", folder = true), top = "shop"))
    assertEquals("internal/pricing/feed.go", filterTip(file))
    assertEquals("docs/", filterTip(docs))
    assertNull(filterTip(ChangesFilter.Turn("t1", 2, setOf("a.md"))))
    assertEquals("Documents of turn 2 · 1", filterChip(ChangesFilter.Turn("t1", 2, setOf("a.md"))))
  }

  @Test
  fun `the list says when nothing under the chip is uncommitted`() {
    assertEquals("feed.go has no uncommitted change.", filterEmpty(file))
    assertEquals("Nothing in docs has an uncommitted change.", filterEmpty(docs))
    // Another scope than Uncommitted: the words of the scope that is shown.
    assertEquals("feed.go is not among these changes.", filterEmpty(file, uncommitted = false))
    assertEquals("Nothing in docs is among these changes.", filterEmpty(docs, uncommitted = false))
  }

  @Test
  fun `the line under Commit names what a commit takes`() {
    assertEquals("Commits feed.go alone, on j3/paste-fix.", pathCommitLine(file, 1, "j3/paste-fix"))
    assertEquals("Commits feed.go alone.", pathCommitLine(file, 1, null))
    assertEquals("Commits 7 files in docs/, on j3/paste-fix.", pathCommitLine(docs, 7, "j3/paste-fix"))
    assertEquals("Commits 1 file in docs/, on main.", pathCommitLine(docs, 1, "main"))
    assertEquals("Commits 7 files in docs/.", pathCommitLine(docs, 7, null))
    // A name with a line break stays on one line.
    assertFalse(pathCommitLine(ChangesFilter.Path("t1", "a\nb.go", folder = false), 1, "main").contains('\n'))
    // The line comes after the area's other notes.
    val selection = CommitSelection(listOf("docs/a.md"), emptyList(), null)
    val line = "Commits 1 file in docs/, on main."
    assertEquals(line, commitAreaState(ChangeScope.UNCOMMITTED, false, selection, "m", false, null, turnRuns = false, branch = "main", state = j3.git.CommitState.Idle, pathLine = line).note)
    assertEquals(TURN_RUNS_NOTE, commitAreaState(ChangeScope.UNCOMMITTED, false, selection, "m", false, null, turnRuns = true, branch = "main", state = j3.git.CommitState.Idle, pathLine = line).note)
  }

  @Test
  fun `the count line of a path filter says 1 of 4, as the board draws it`() {
    assertEquals("1 of 4", filteredSummary(listOf(change("a")), 4, counted = false, unit = false).files)
    assertEquals("4 of 6 files", filteredSummary(List(4) { change("$it") }, 6, counted = false).files)
  }

  private val root = FilesRoot("k", "t1", "shop", "shop", "/work/shop")
  private val noThread = FilesRoot("k", null, "shop", "shop", "/work/shop")

  @Test
  fun `Commit File and Commit Folder open Changes with that row alone, or say that a thread is needed`() {
    val feed = FileTarget(root, "internal/pricing/feed.go", RowKind.FILE, ignored = false)
    assertEquals(ChangesAsk.Open(ChangesFilter.Path("t1", "internal/pricing/feed.go", folder = false, workDir = "/work/shop"), commit = true), changesAsk(FileAct.COMMIT, feed))
    assertEquals(ChangesAsk.Say("Open a thread to commit this file."), changesAsk(FileAct.COMMIT, feed.copy(root = noThread)))
    val docs = FileTarget(root, "docs", RowKind.FOLDER, ignored = false)
    assertEquals(ChangesAsk.Open(ChangesFilter.Path("t1", "docs", folder = true, workDir = "/work/shop"), commit = true), changesAsk(FileAct.COMMIT, docs))
    assertEquals(ChangesAsk.Say("Open a thread to commit this folder."), changesAsk(FileAct.COMMIT, docs.copy(root = noThread)))
    // A folder's Show Changes keeps the scope and the focus in the list.
    assertEquals(ChangesAsk.Open(ChangesFilter.Path("t1", "docs", folder = true, workDir = "/work/shop"), commit = false), changesAsk(FileAct.CHANGES, docs))
    assertEquals(ChangesAsk.Say("Open a thread to see its changes."), changesAsk(FileAct.CHANGES, docs.copy(root = noThread)))
    // The top row: everything, as today's Commit.
    assertEquals(ChangesAsk.Open(ChangesFilter.Path("t1", "", folder = true, workDir = "/work/shop"), commit = true), changesAsk(FileAct.COMMIT, FileTarget(root, "", RowKind.TOP, ignored = false)))
    // A file's Show Changes stays as today: no filter.
    assertNull(changesAsk(FileAct.CHANGES, feed))
  }

  @Test
  fun `Changes opens for a row only in the folder and through the path the menu saw`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
    val folder = dir.toRealPath()
    java.nio.file.Files.createDirectories(folder.resolve("internal/pricing"))
    java.nio.file.Files.writeString(folder.resolve("internal/pricing/feed.go"), "x")
    java.nio.file.Files.writeString(folder.resolve("other.go"), "y")
    fun resolved(path: String) = if (path.isEmpty()) "" else insideFolder(folder, path)?.relative
    val f = folder.toString()
    assertNull(pathTargetRefusal(f, f, resolved("internal/pricing/feed.go"), "internal/pricing/feed.go", "feed.go"))
    assertNull(pathTargetRefusal(f, "$f/", resolved(""), "", "shop"))
    assertEquals("The thread works in another folder now.", pathTargetRefusal("/trees/shop/fix", f, resolved("other.go"), "other.go", "other.go"))
    // The file became a link to another file of the folder.
    java.nio.file.Files.delete(folder.resolve("internal/pricing/feed.go"))
    java.nio.file.Files.createSymbolicLink(folder.resolve("internal/pricing/feed.go"), folder.resolve("other.go"))
    assertEquals("feed.go is a link now, so j3 does not commit it.", pathTargetRefusal(f, f, resolved("internal/pricing/feed.go"), "internal/pricing/feed.go", "feed.go"))
    assertEquals("feed.go is a link now, so j3 does not show its changes.", pathTargetRefusal(f, f, resolved("internal/pricing/feed.go"), "internal/pricing/feed.go", "feed.go", commit = false))
    // A file that is gone opens Changes, which lists its deletion; a path outside the folder does not.
    assertNull(pathTargetRefusal(f, f, resolved("gone.go"), "gone.go", "gone.go"))
    assertEquals("x is not inside the thread's folder.", pathTargetRefusal(f, f, resolved("../x"), "../x", "x"))
  }

  @Test
  fun `Codex on issue 46 - a path in a repository whose read failed is not said to have no change`() {
    fun repo(root: String, changes: ThreadChanges?) = RepoChanges(j3.repos.Repo(root, "/w", root.substringAfterLast('/'), j3.repos.RepoKind.entries.first()), "main", changes)
    val ok = repo("/w/web", ThreadChanges(emptyList(), null))
    val failed = repo("/w/api", ThreadChanges(emptyList(), "git failed"))
    val unread = repo("/w/libs", null)
    val all = listOf(ok, failed, unread)
    assertFalse(pathNotRead(ChangesFilter.Path("t1", "web/a.go", folder = false), "/w", all))
    assertTrue(pathNotRead(ChangesFilter.Path("t1", "api/a.go", folder = false), "/w", all))
    assertTrue(pathNotRead(ChangesFilter.Path("t1", "libs", folder = true), "/w", all))
    // The thread's own repository: its read says itself.
    assertFalse(pathNotRead(ChangesFilter.Path("t1", "src/a.go", folder = false), "/w", all))
  }

  @Test
  fun `Codex on issue 46 - Changes shows the filter only for the thread, the folder and the press that asked`() {
    val filter = ChangesFilter.Path("t1", "docs", folder = true)
    assertNull(showRefusal(filter, front = "t1", workDir = "/w/shop/", folder = "/w/shop"))
    assertEquals("The thread works in another folder now.", showRefusal(filter, front = "t1", workDir = "/trees/shop/fix", folder = "/w/shop"))
    assertEquals("The thread is gone.", showRefusal(filter, front = "t1", workDir = null, folder = "/w/shop"))
    assertEquals("Another thread is in front now: nothing was opened.", showRefusal(filter, front = "t2", workDir = "/w/shop", folder = "/w/shop"))
    // Only the last press acts.
    val asks = LatestAsk()
    val first = asks.next()
    val second = asks.next()
    assertFalse(asks.isLatest(first))
    assertTrue(asks.isLatest(second))
  }

  @Test
  fun `a path filter says that nothing is uncommitted only after the scope was read`() {
    val path = ChangesFilter.Path("t1", "feed.go", folder = false)
    assertFalse(filterEmptySaid(path, anyChange = false, read = false))
    assertTrue(filterEmptySaid(path, anyChange = false, read = true))
    assertFalse(filterEmptySaid(ChangesFilter.Turn("t1", 1, setOf("a.md")), anyChange = false, read = true))
    assertTrue(filterEmptySaid(ChangesFilter.Turn("t1", 1, setOf("a.md")), anyChange = true, read = true))
  }

  @Test
  fun `Codex on issue 46 - a path filter is of the folder it was made for, and goes when the thread works in another`() {
    val made = ChangesFilter.Path("t1", "internal/pricing/feed.go", folder = false, workDir = "/w/shop")
    assertEquals(made, filterFor(made, "t1", "/w/shop/"))
    assertNull(filterFor(made, "t1", "/trees/shop/fix"))
    // Commit File… makes it with the folder of the row.
    val feed = FileTarget(root, "internal/pricing/feed.go", RowKind.FILE, ignored = false)
    assertEquals("/work/shop", ((changesAsk(FileAct.COMMIT, feed) as ChangesAsk.Open).filter).workDir)
  }
}
