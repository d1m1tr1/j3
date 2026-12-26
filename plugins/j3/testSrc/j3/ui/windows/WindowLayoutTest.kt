package j3.ui.windows

import j3.ui.right.ChangeScope
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WindowLayoutTest {
  @Test
  fun `the terminal window with no terminal names the folder a shell starts in, never j3's own folder`() {
    assertEquals("No terminal yet. Press + to start a shell in /work/alpha.", noTerminalText("/work/alpha", ownFolder = false))
    assertEquals("No terminal yet. Press + to start a shell.", noTerminalText("/Users/u/.j3/workspace", ownFolder = true))
    assertEquals("No terminal yet. Press + to start a shell.", noTerminalText(null, ownFolder = false))
    assertEquals("New terminal in /work/alpha", newTerminalTip("/work/alpha", ownFolder = false))
    assertEquals("New terminal", newTerminalTip("/Users/u/.j3/workspace", ownFolder = true))
    // Told by how the path is written: no disk is asked on the UI thread.
    assertTrue(writtenIn("/Users/u/.j3/workspace", "/Users/u/.j3/workspace"))
    assertTrue(writtenIn("/Users/u/.j3/workspace/a/", "/Users/u/.j3/workspace/"))
    assertFalse(writtenIn("/Users/u/.j3/workspace2", "/Users/u/.j3/workspace"))
    assertFalse(writtenIn("/work/alpha", "/Users/u/.j3/workspace"))
  }

  @Test
  fun `the seven windows of the boards are placed on their stripes, in the order drawn`() {
    val layout = layoutFor(listOf("Threads", "Files", "j3.Terminal", "Version Control", "Changes", "Details", "Notifications", "Project", "Commit", "Terminal"))
    assertEquals(Placement(Anchor.LEFT, secondary = false, order = 0, visible = true, weight = 0.19f), layout["Threads"])
    assertEquals(Placement(Anchor.LEFT, secondary = false, order = 1, visible = false, weight = 0.19f), layout["Files"])
    // The bottom group of the left stripe.
    assertEquals(Placement(Anchor.BOTTOM, secondary = false, order = 0, visible = false, weight = 0.33f), layout["j3.Terminal"])
    assertEquals(Placement(Anchor.BOTTOM, secondary = false, order = 1, visible = false, weight = 0.33f), layout["Version Control"])
    assertEquals(Placement(Anchor.RIGHT, secondary = false, order = 0, visible = true, weight = 0.25f), layout["Changes"])
    // After the Plan window, which stands between the two.
    assertEquals(Placement(Anchor.RIGHT, secondary = false, order = 2, visible = false, weight = 0.25f), layout["Details"])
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
    assertEquals(listOf("Threads", "Files", "Artifacts", "Pull requests", "Terminal", "Git log", "Usages", "Changes", "Plan", "Details", "Notifications"), J3Window.entries.map { it.title })
    assertEquals("j3.Terminal", J3Window.TERMINAL.id)
    assertEquals(J3Window.GIT_LOG, J3Window.of("Version Control"))
    assertNull(J3Window.of("Project"))
  }

  @Test
  fun `the Pull requests window stands on the left stripe after Artifacts, off until opened, and comes to a layout applied before it`() {
    val pulls = J3Window.of("j3.Pulls")!!
    assertEquals("Pull requests", pulls.title)
    assertEquals(Placement(Anchor.LEFT, secondary = false, order = 3, visible = false, weight = 0.19f), pulls.placement)
    assertEquals(J3Window.ARTIFACTS, pulls.drawnAfter)
    assertEquals(WindowRule.PLACED, windowRule("j3.Pulls"))
    assertEquals(listOf("j3.Pulls"), toPlace(LAYOUT_VERSION, setOf("Threads", "Files", "Artifacts", "Changes"), listOf("Threads", "Files", "Artifacts", "j3.Pulls", "Changes")))
  }

  @Test
  fun `the Artifacts window stands on the left stripe after Files, hidden, and comes to a layout that was applied before it`() {
    val artifacts = J3Window.of("Artifacts")!!
    assertEquals(Placement(Anchor.LEFT, secondary = false, order = 2, visible = false, weight = 0.19f), artifacts.placement)
    assertEquals(J3Window.FILES, artifacts.drawnAfter)
    assertEquals(WindowRule.PLACED, windowRule("Artifacts"))
    // A layout of this version that was applied without it: it alone is placed, right behind Files where the user has that one.
    assertEquals(listOf("Artifacts"), toPlace(LAYOUT_VERSION, setOf("Threads", "Files", "Changes"), listOf("Threads", "Files", "Artifacts", "Changes")))
    val standing = mapOf("Threads" to Standing(Anchor.LEFT, false, 0), "Files" to Standing(Anchor.RIGHT, false, 1), "Changes" to Standing(Anchor.RIGHT, false, 0), "Details" to Standing(Anchor.RIGHT, false, 2))
    assertEquals(LaterPlace(Anchor.RIGHT, false, mapOf("Artifacts" to 2, "Details" to 3)), laterPlace(artifacts, standing))
  }

  @Test
  fun `the bottom group of a stripe is numbered from the bottom up for the platform`() {
    assertEquals(listOf(0, 1), listOf(J3Window.THREADS, J3Window.FILES).map(::platformOrder))
    assertEquals(listOf(0, 1, 2), listOf(J3Window.CHANGES, J3Window.PLAN, J3Window.DETAILS).map(::platformOrder))
    // Terminal is drawn above Git log.
    assertEquals(listOf(2, 1, 0), listOf(J3Window.TERMINAL, J3Window.GIT_LOG, J3Window.USAGES).map(::platformOrder))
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
    // With a project chosen, the text names it.
    assertEquals("Open a thread of sintick to see its changes.", changesEmptyText(thread = false, scratch = false, project = "sintick"))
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

  @Test
  fun `the tab of a terminal says the shell and the thread in two words, or the project of a terminal that has no thread`() {
    assertEquals("zsh · Fix paste", terminalTabName("zsh", "Fix paste into the composer", null))
    assertEquals("zsh · paste-fix", terminalTabName("zsh", "  paste-fix ", "j3"))
    assertEquals("zsh · sintick", terminalTabName("zsh", null, "/p/sintick"))
    assertEquals("zsh", terminalTabName("zsh", null, null))
    assertEquals("zsh", terminalTabName("zsh", "   ", null))
  }

  @Test
  fun `the window lists the terminals of the thread in front, and with All threads those of every owner by project and thread`() {
    val owners = listOf("t2", "t1", projectOwner("/p/s"), "t3")
    val projects = mapOf("t1" to "/p/j3", "t2" to "/p/s", "t3" to "/p/j3")
    fun project(owner: String) = ownerProject(owner) ?: projects[owner]
    assertEquals(listOf("t1"), shownOwners(owners, front = "t1", all = false, ::project))
    assertEquals(emptyList<String>(), shownOwners(owners, front = "t9", all = false, ::project))
    assertEquals(listOf(projectOwner("/p/s")), shownOwners(owners, front = projectOwner("/p/s"), all = false, ::project))
    assertEquals(emptyList<String>(), shownOwners(owners, front = null, all = false, ::project))
    // Every terminal that is open: those of a project together, the projects in the order of their first terminal, the project's own after its threads.
    assertEquals(listOf("t2", projectOwner("/p/s"), "t1", "t3"), shownOwners(owners, front = "t1", all = true, ::project))
    assertEquals("/p/s", ownerProject(projectOwner("/p/s")))
    assertNull(ownerProject("t1"))
  }

  @Test
  fun `the colour dot of the project is drawn only when the terminals are of more than one project`() {
    assertFalse(terminalDots(listOf("/p/j3", "/p/j3", null)))
    assertTrue(terminalDots(listOf("/p/j3", "/p/s")))
    assertFalse(terminalDots(emptyList()))
  }

  private val backend = j3.repos.Repo("/p/s/backend", "/p/s", "backend", j3.repos.RepoKind.SIBLING)
  private val later = j3.repos.Repo("/p/s/backend/libs/later", "/p/s", "backend/libs/later", j3.repos.RepoKind.SUBMODULE, parent = backend.root, initialised = false)
  private val web = j3.repos.Repo("/p/s/web", "/p/s", "web", j3.repos.RepoKind.SIBLING)
  private val repos = mapOf("/p/s" to listOf(backend, later, web), "/p/j3" to listOf(j3.repos.Repo("/p/j3", "/p/j3", "j3", j3.repos.RepoKind.SELF)))

  @Test
  fun `a new terminal starts in the folder of the thread in front, with the repositories of a folder of several to choose from`() {
    assertEquals(listOf(NewTerminal("/w/fix", "t1", "/w/fix")), newTerminals(TerminalFront("t1", "/w/fix", "/p/j3", worktree = true), null, listOf("/p/j3", "/p/s"), repos))
    assertEquals(listOf(NewTerminal("/p/j3", "t1", "/p/j3")), newTerminals(TerminalFront("t1", "/p/j3", "/p/j3", worktree = false), "/p/s", listOf("/p/j3", "/p/s"), repos))
    assertEquals(
      listOf(NewTerminal("/p/s", "t2", "s"), NewTerminal("/p/s/backend", "t2", "backend"), NewTerminal("/p/s/web", "t2", "web")),
      newTerminals(TerminalFront("t2", "/p/s", "/p/s", worktree = false), null, listOf("/p/j3", "/p/s"), repos),
    )
  }

  @Test
  fun `with no thread in front a new terminal is of the project of the filter, and with no filter of a project to choose`() {
    assertEquals(
      listOf(NewTerminal("/p/s", projectOwner("/p/s"), "s"), NewTerminal("/p/s/backend", projectOwner("/p/s"), "backend"), NewTerminal("/p/s/web", projectOwner("/p/s"), "web")),
      newTerminals(null, "/p/s", listOf("/p/j3", "/p/s"), repos),
    )
    assertEquals(listOf(NewTerminal("/p/j3", projectOwner("/p/j3"), "/p/j3")), newTerminals(null, "/p/j3", listOf("/p/j3", "/p/s"), repos))
    assertEquals(listOf(NewTerminal("/p/j3", projectOwner("/p/j3"), "j3"), NewTerminal("/p/s", projectOwner("/p/s"), "s")), newTerminals(null, null, listOf("/p/j3", "/p/s"), repos))
    // A filter that is no project, and no project at all: there is no folder to start in.
    assertEquals(emptyList<NewTerminal>(), newTerminals(null, "no project", listOf("/p/j3"), repos))
    assertEquals(emptyList<NewTerminal>(), newTerminals(null, null, emptyList(), repos))
  }

  @Test
  fun `with All threads the tab the user chose stays in front, and without it the terminal of the thread in front comes`() {
    // One thread's terminals: the one it shows comes to the front.
    assertEquals(2, terminalToFront(all = false, selected = 1, wanted = 2, listed = listOf(1, 2)))
    assertNull(terminalToFront(all = false, selected = 2, wanted = 2, listed = listOf(1, 2)))
    // Every thread's terminals: the user stands on the terminal of another owner, and stays there.
    assertNull(terminalToFront(all = true, selected = 7, wanted = 2, listed = listOf(1, 2, 7)))
    // The user asked for this one by its name.
    assertEquals(2, terminalToFront(all = true, selected = 7, wanted = 1, listed = listOf(1, 2, 7), asked = 2))
    assertNull(terminalToFront(all = true, selected = 2, wanted = 1, listed = listOf(1, 2, 7), asked = 2))
    assertEquals(1, terminalToFront(all = false, selected = 7, wanted = 1, listed = listOf(1), asked = 2))
    // The tab the user stood on is gone, or none was in front: the terminal of the thread in front comes.
    assertEquals(2, terminalToFront(all = true, selected = 9, wanted = 2, listed = listOf(1, 2, 7)))
    assertEquals(2, terminalToFront(all = true, selected = null, wanted = 2, listed = listOf(1, 2, 7)))
    assertNull(terminalToFront(all = true, selected = null, wanted = null, listed = listOf(7)))
    assertNull(terminalToFront(all = false, selected = 1, wanted = 5, listed = listOf(1)))
  }

  @Test
  fun `the selection of a terminal goes to the message of its own thread alone, and only while that thread is in front`() {
    assertTrue(selectionGoesTo(owner = "t1", front = "t1"))
    assertFalse(selectionGoesTo(owner = "t2", front = "t1"))
    assertFalse(selectionGoesTo(owner = projectOwner("/p/s"), front = "t1"))
    assertFalse(selectionGoesTo(owner = null, front = "t1"))
    assertFalse(selectionGoesTo(owner = "t1", front = null))
  }

  @Test
  fun `the Plan window stands between Changes and Details, hidden, and is placed when it comes without the others being placed again`() {
    val layout = layoutFor(listOf("Changes", "Plan", "Details"))
    assertEquals(Placement(Anchor.RIGHT, secondary = false, order = 0, visible = true, weight = 0.25f), layout["Changes"])
    // It never opens by itself.
    assertEquals(Placement(Anchor.RIGHT, secondary = false, order = 1, visible = false, weight = 0.25f), layout["Plan"])
    assertEquals(Placement(Anchor.RIGHT, secondary = false, order = 2, visible = false, weight = 0.25f), layout["Details"])
    assertEquals(WindowRule.PLACED, windowRule("Plan"))
    assertEquals("Plan", J3Window.PLAN.title)
    // A layout that was applied before the window existed: it alone is placed, once. The user's places of the others are kept.
    val before = setOf("Threads", "Files", "j3.Terminal", "Version Control", "Changes", "Details", "Notifications")
    assertEquals(listOf("Plan"), toPlace(LAYOUT_VERSION, before, (before + "Plan").toList()))
    assertEquals(emptyList<String>(), toPlace(LAYOUT_VERSION, before + "Plan", (before + "Plan").toList()))
    // It goes right after the window the boards draw before it, wherever the user has that one, and what stands behind moves one on.
    assertEquals("Changes", J3Window.PLAN.drawnAfter?.id)
    assertNull(J3Window.CHANGES.drawnAfter)
    assertEquals(mapOf("Plan" to 1, "Details" to 2), insertedOrders(mapOf("Changes" to 0, "Details" to 1), "Plan", "Changes", 1))
    // The user's own order of the others is kept: Details before Changes stays before it.
    assertEquals(mapOf("Plan" to 2), insertedOrders(mapOf("Details" to 0, "Changes" to 1), "Plan", "Changes", 1))
    assertEquals(mapOf("Plan" to 6, "Details" to 8, "Other" to 10), insertedOrders(mapOf("Changes" to 5, "Details" to 7, "Other" to 9, "First" to 1), "Plan", "Changes", 1))
    // Changes was moved to another stripe: the window takes its number of the boards, and what is there or behind moves on.
    assertEquals(mapOf("Plan" to 1, "Details" to 2), insertedOrders(mapOf("Details" to 1), "Plan", "Changes", 1))
    assertEquals(mapOf("Plan" to 1), insertedOrders(mapOf("Details" to 0), "Plan", "Changes", 1))
    assertEquals(mapOf("Plan" to 1), insertedOrders(emptyMap(), "Plan", null, 1))
    // Only a layout that is applied for the first time, or anew, says how wide the stripes' windows are: a window that comes later leaves the user's width.
    assertTrue(setsStripeWidth(null) && setsStripeWidth(LAYOUT_VERSION - 1))
    assertFalse(setsStripeWidth(LAYOUT_VERSION))
  }

  @Test
  fun `a window that comes later stands beside the window the boards draw before it, on the stripe where the user has that one`() {
    fun right(order: Int) = Standing(Anchor.RIGHT, false, order)
    fun left(order: Int) = Standing(Anchor.LEFT, false, order)
    // As the boards have it: behind Changes on the right, and Details moves one on.
    assertEquals(LaterPlace(Anchor.RIGHT, false, mapOf("Plan" to 1, "Details" to 2)),
                 laterPlace(J3Window.PLAN, mapOf("Changes" to right(0), "Details" to right(1), "Threads" to left(0), "Files" to left(1))))
    // The user's own order on the stripe is kept: Details before Changes stays before it.
    assertEquals(LaterPlace(Anchor.RIGHT, false, mapOf("Plan" to 2)), laterPlace(J3Window.PLAN, mapOf("Details" to right(0), "Changes" to right(1))))
    // Changes was moved to the left stripe, behind Files: the Plan window goes there, behind it, and the right stripe is left as it is.
    assertEquals(LaterPlace(Anchor.LEFT, false, mapOf("Plan" to 3)),
                 laterPlace(J3Window.PLAN, mapOf("Changes" to left(2), "Details" to right(1), "Threads" to left(0), "Files" to left(1))))
    // Moved to the front of the left stripe: what stands behind it there moves one on, each keeping its order.
    assertEquals(LaterPlace(Anchor.LEFT, false, mapOf("Plan" to 1, "Threads" to 2, "Files" to 3)),
                 laterPlace(J3Window.PLAN, mapOf("Changes" to left(0), "Threads" to left(1), "Files" to left(2), "Details" to right(1))))
    // Moved to the other group of its stripe: the window follows it there.
    assertEquals(LaterPlace(Anchor.RIGHT, true, mapOf("Plan" to 1)), laterPlace(J3Window.PLAN, mapOf("Changes" to Standing(Anchor.RIGHT, true, 0), "Details" to right(1))))
    // Moved to a bottom group, which the platform counts from the bottom up: drawn behind Changes is the number of Changes, and Changes and what is above move on.
    assertEquals(LaterPlace(Anchor.BOTTOM, false, mapOf("Plan" to 1, "Changes" to 2, "Version Control" to 3)),
                 laterPlace(J3Window.PLAN, mapOf("Changes" to Standing(Anchor.BOTTOM, false, 1), "j3.Terminal" to Standing(Anchor.BOTTOM, false, 0), "Version Control" to Standing(Anchor.BOTTOM, false, 2),
                                                 "Notifications" to Standing(Anchor.BOTTOM, true, 0), "Details" to right(1))))
    // Changes stands nowhere the j3 window has a stripe: the window takes its own stripe and its number of the boards.
    assertEquals(LaterPlace(Anchor.RIGHT, false, mapOf("Plan" to 1, "Details" to 2)), laterPlace(J3Window.PLAN, mapOf("Details" to right(1), "Threads" to left(0))))
    assertEquals(LaterPlace(Anchor.RIGHT, false, mapOf("Plan" to 1)), laterPlace(J3Window.PLAN, emptyMap()))
    // The first window of a stripe has none before it: its own stripe, its number of the boards, and the others move on.
    assertEquals(LaterPlace(Anchor.RIGHT, false, mapOf("Changes" to 0, "Details" to 2)), laterPlace(J3Window.CHANGES, mapOf("Details" to right(1), "Threads" to left(0))))
    // A window of a bottom group: its number as the platform counts it, and nothing else moves.
    assertEquals(LaterPlace(Anchor.BOTTOM, false, mapOf("j3.Terminal" to platformOrder(J3Window.TERMINAL))),
                 laterPlace(J3Window.TERMINAL, mapOf("Version Control" to Standing(Anchor.BOTTOM, false, 0), "Changes" to right(0))))
  }

  @Test
  fun `the windows of a workspace other than Default keep their layout each, Default the one it had`() {
    org.junit.jupiter.api.Assertions.assertTrue(layoutPerWindow("work"))
    org.junit.jupiter.api.Assertions.assertFalse(layoutPerWindow(j3.workspaces.DEFAULT_ID))
    org.junit.jupiter.api.Assertions.assertFalse(layoutPerWindow(null))
  }
}
