package j3.ui.windows

import j3.ui.right.ChangeScope
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WindowLayoutTest {
  @Test
  fun `the seven windows of the boards are placed on their stripes, in the order drawn`() {
    val layout = layoutFor(listOf("Threads", "Files", "j3.Terminal", "Version Control", "Changes", "Details", "Notifications", "Project", "Commit", "Terminal"))
    assertEquals(Placement(Anchor.LEFT, secondary = false, order = 0, visible = true, weight = 0.19f), layout["Threads"])
    assertEquals(Placement(Anchor.LEFT, secondary = false, order = 1, visible = false, weight = 0.19f), layout["Files"])
    // The bottom group of the left stripe.
    assertEquals(Placement(Anchor.BOTTOM, secondary = false, order = 0, visible = false, weight = 0.33f), layout["j3.Terminal"])
    assertEquals(Placement(Anchor.BOTTOM, secondary = false, order = 1, visible = false, weight = 0.33f), layout["Version Control"])
    assertEquals(Placement(Anchor.RIGHT, secondary = false, order = 0, visible = true, weight = 0.25f), layout["Changes"])
    assertEquals(Placement(Anchor.RIGHT, secondary = false, order = 1, visible = false, weight = 0.25f), layout["Details"])
    // The bottom group of the right stripe.
    assertEquals(Placement(Anchor.BOTTOM, secondary = true, order = 0, visible = false, weight = 0.33f), layout["Notifications"])
  }

  @Test
  fun `a platform window that the boards do not show has no place`() {
    val layout = layoutFor(listOf("Threads", "Project", "Commit", "Terminal", "Structure"))
    assertEquals(setOf("Threads", "Project", "Commit", "Terminal", "Structure"), layout.keys)
    for (id in listOf("Project", "Commit", "Terminal", "Structure")) assertNull(layout[id], id)
    // Only what was asked about is answered.
    assertEquals(setOf("Changes"), layoutFor(listOf("Changes")).keys)
  }

  @Test
  fun `a window without a place is taken away, except Commit, which stays off the stripe until j3 commits itself`() {
    assertEquals(WindowRule.PLACED, windowRule("Threads"))
    assertEquals(WindowRule.PLACED, windowRule("Version Control"))
    assertEquals(WindowRule.OFF_STRIPE, windowRule("Commit"))
    for (id in listOf("Project", "Terminal", "Structure", "Bookmarks", "Problems View", "Services", "Thread")) assertEquals(WindowRule.UNAVAILABLE, windowRule(id), id)
  }

  @Test
  fun `the windows have the titles of the boards`() {
    assertEquals(listOf("Threads", "Files", "Terminal", "Git log", "Changes", "Details", "Notifications"), J3Window.entries.map { it.title })
    assertEquals("j3.Terminal", J3Window.TERMINAL.id)
    assertEquals(J3Window.GIT_LOG, J3Window.of("Version Control"))
    assertNull(J3Window.of("Project"))
  }

  @Test
  fun `the bottom group of a stripe is numbered from the bottom up for the platform`() {
    assertEquals(listOf(0, 1), listOf(J3Window.THREADS, J3Window.FILES).map(::platformOrder))
    assertEquals(listOf(0, 1), listOf(J3Window.CHANGES, J3Window.DETAILS).map(::platformOrder))
    // Terminal is drawn above Git log.
    assertEquals(listOf(1, 0), listOf(J3Window.TERMINAL, J3Window.GIT_LOG).map(::platformOrder))
    assertEquals(0, platformOrder(J3Window.NOTIFICATIONS))
  }

  @Test
  fun `the layout is applied once per version`() {
    assertEquals(2, LAYOUT_VERSION)
    assertTrue(needsLayout(null))
    assertTrue(needsLayout(1))
    assertFalse(needsLayout(2))
    // A newer build wrote it: its layout is left alone.
    assertFalse(needsLayout(3))
  }

  @Test
  fun `a window that is registered later is placed when it comes, once`() {
    // First open after the update: everything that is there is placed.
    assertEquals(listOf("Threads", "Changes"), toPlace(saved = 1, placed = setOf("Threads"), registered = listOf("Threads", "Changes", "Project")))
    // The git log comes when a repository is attached.
    assertEquals(listOf("Version Control"), toPlace(saved = 2, placed = setOf("Threads", "Changes"), registered = listOf("Threads", "Changes", "Version Control")))
    // Placed once: the user's later changes are kept.
    assertEquals(emptyList<String>(), toPlace(saved = 2, placed = setOf("Threads", "Changes", "Version Control"), registered = listOf("Threads", "Changes", "Version Control")))
  }

  @Test
  fun `a hidden window reads nothing from git or the disk`() {
    val hidden = folderReads(ChangeScope.UNCOMMITTED, shown = emptySet())
    assertEquals(FolderReads(sinceStart = false, uncommitted = false, thisTurn = false, branchScope = false, branchBase = false, branch = false, scripts = false, snapshots = false), hidden)
    // Changes reads the list of its scope, the list since the start for the line "branch: N files", and how the branch stands.
    // It also reads which branch the scope Branch would compare with: the drop-down offers the scope by it.
    assertEquals(FolderReads(sinceStart = true, uncommitted = true, thisTurn = false, branchScope = false, branchBase = true, branch = true, scripts = false, snapshots = false, viewed = true),
                 folderReads(ChangeScope.UNCOMMITTED, setOf(J3Window.CHANGES)))
    assertEquals(FolderReads(sinceStart = true, uncommitted = false, thisTurn = true, branchScope = false, branchBase = true, branch = true, scripts = false, snapshots = false, viewed = true),
                 folderReads(ChangeScope.THIS_TURN, setOf(J3Window.CHANGES)))
    // The list of the branch is read only while its scope is picked.
    assertEquals(FolderReads(sinceStart = true, uncommitted = false, thisTurn = false, branchScope = true, branchBase = true, branch = true, scripts = false, snapshots = false, viewed = true),
                 folderReads(ChangeScope.BRANCH, setOf(J3Window.CHANGES)))
    // Files marks what changed since the start, and reads nothing else.
    assertEquals(FolderReads(sinceStart = true, uncommitted = false, thisTurn = false, branchScope = false, branchBase = false, branch = false, scripts = false, snapshots = false),
                 folderReads(ChangeScope.THIS_TURN, setOf(J3Window.FILES)))
    // Details has the scripts, the branch and the snapshots; the scope of a hidden Changes window costs nothing.
    assertEquals(FolderReads(sinceStart = false, uncommitted = false, thisTurn = false, branchScope = false, branchBase = false, branch = true, scripts = true, snapshots = true),
                 folderReads(ChangeScope.UNCOMMITTED, setOf(J3Window.DETAILS)))
    assertEquals(FolderReads(sinceStart = false, uncommitted = false, thisTurn = false, branchScope = false, branchBase = false, branch = true, scripts = true, snapshots = true),
                 folderReads(ChangeScope.BRANCH, setOf(J3Window.DETAILS)))
    // A hidden Changes window hashes no marked file: Files and Details do not show the marks.
    assertEquals(false, folderReads(ChangeScope.SINCE_START, setOf(J3Window.FILES, J3Window.DETAILS)).viewed)
    // The windows that are not about a folder read nothing.
    assertEquals(hidden, folderReads(ChangeScope.SINCE_START, setOf(J3Window.THREADS, J3Window.TERMINAL, J3Window.GIT_LOG, J3Window.NOTIFICATIONS)))
  }

  @Test
  fun `the list since the start is not read while Changes shows the branch and nothing else needs it`() {
    val changes = setOf(J3Window.CHANGES)
    assertEquals(false, readsSinceStart(ChangeScope.BRANCH, changes, branchBase = "main"))
    // The scope gives way to Since start when there is no branch to compare with.
    assertEquals(true, readsSinceStart(ChangeScope.BRANCH, changes, branchBase = null))
    // The line "branch: N files" of the other scopes, and the list itself.
    for (scope in listOf(ChangeScope.SINCE_START, ChangeScope.THIS_TURN, ChangeScope.UNCOMMITTED)) assertEquals(true, readsSinceStart(scope, changes, "main"), scope.name)
    // Files marks what changed since the start.
    assertEquals(true, readsSinceStart(ChangeScope.BRANCH, changes + J3Window.FILES, "main"))
    assertEquals(false, readsSinceStart(ChangeScope.SINCE_START, setOf(J3Window.DETAILS), "main"))
  }

  @Test
  fun `a diff tab on screen has the list of its thread read as Changes has, also while Changes is hidden`() {
    assertEquals(setOf(J3Window.CHANGES), windowsRead(emptySet(), diffTab = true))
    assertEquals(setOf(J3Window.FILES, J3Window.CHANGES), windowsRead(setOf(J3Window.FILES), diffTab = true))
    assertEquals(setOf(J3Window.FILES), windowsRead(setOf(J3Window.FILES), diffTab = false))
    assertEquals(true, folderReads(ChangeScope.BRANCH, windowsRead(emptySet(), diffTab = true)).let { it.branchScope && it.viewed })
    assertEquals(false, folderReads(ChangeScope.BRANCH, windowsRead(emptySet(), diffTab = false)).let { it.branchScope || it.viewed })
  }

  @Test
  fun `a shell's tab is named after the shell and the folder, as on the board`() {
    assertEquals("zsh · paste-fix", shellTabName("zsh", "/Users/me/j3/.j3-worktrees/paste-fix"))
    assertEquals("zsh · paste-fix", shellTabName("zsh", "/Users/me/j3/.j3-worktrees/paste-fix/"))
    assertEquals("zsh", shellTabName("zsh", "/"))
  }

  @Test
  fun `Changes says why it is empty`() {
    assertEquals("Open a thread of a project to see its changes.", changesEmptyText(thread = false, scratch = false))
    assertEquals("This thread has no repository.", changesEmptyText(thread = true, scratch = true))
    assertNull(changesEmptyText(thread = true, scratch = false))
  }

  @Test
  fun `the windows are about the thread in front, keep it under a file or a diff, and have none with no tab at all`() {
    assertEquals("B", threadAfterTabChange(before = "A", threadTab = "B", anyTab = true))
    assertEquals("B", threadAfterTabChange(before = null, threadTab = "B", anyTab = true))
    // A file or a diff that was opened from a thread: the windows stay with that thread, as board 3 draws it.
    assertEquals("A", threadAfterTabChange(before = "A", threadTab = null, anyTab = true))
    assertNull(threadAfterTabChange(before = null, threadTab = null, anyTab = true))
    // The last tab closed: the welcome page is in front, and nothing is about the thread that was.
    assertNull(threadAfterTabChange(before = "A", threadTab = null, anyTab = false))
  }

  @Test
  fun `a header shows a thread's title on one line, cut when it is long`() {
    assertEquals("Worktree cleanup", headerWords("Worktree cleanup"))
    assertEquals("Fix paste into composer", headerWords("  Fix paste\n into   composer "))
    assertEquals("Add expiring draft share li…", headerWords("Add expiring draft share links to posts"))
    assertEquals(28, headerWords("Add expiring draft share links to posts").length)
    assertEquals("", headerWords(" "))
  }

  @Test
  fun `a hidden Changes window asks for no diff`() {
    assertEquals("key", diffWanted(showing = true, key = "key"))
    assertNull(diffWanted(showing = false, key = "key"))
    assertNull(diffWanted<String>(showing = true, key = null))
  }
}
