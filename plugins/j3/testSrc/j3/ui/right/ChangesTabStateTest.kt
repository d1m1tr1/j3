package j3.ui.right

import j3.changes.ChangeKind
import j3.changes.FileChange
import j3.changes.SNAPSHOT_GONE
import j3.changes.ThreadChanges
import j3.changes.TurnSnapshot
import j3.changes.turnSnapshot
import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ChangesTabStateTest {
  private fun change(path: String, added: Int = 1, removed: Int = 0, kind: ChangeKind = ChangeKind.MODIFIED, binary: Boolean = false) =
    FileChange(path, kind, added, removed, binary, committed = false)

  private val three = ThreadChanges(listOf(change("src/share/ShareLink.kt", 38, 4), change("db/0042.sql", 11, 0, ChangeKind.ADDED), change("test/ShareLinkTest.kt", 12, 0)), null, base = "abc")

  @Test
  fun `the files are listed with their totals, and the first is selected when none was picked`() {
    val state = changesTabState(ChangeScope.SINCE_START, three, null)
    assertEquals(three.files, state.files)
    assertEquals("+61 −4", state.totals)
    assertEquals("src/share/ShareLink.kt", state.selected)
    assertNull(state.note)
    assertEquals(false, state.problem)
    assertEquals("test/ShareLinkTest.kt", changesTabState(ChangeScope.SINCE_START, three, "test/ShareLinkTest.kt").selected)
  }

  @Test
  fun `a selected file that is gone gives way to the first, and the tab says so`() {
    val state = changesTabState(ChangeScope.SINCE_START, three, "src/Reverted.kt")
    assertEquals("src/share/ShareLink.kt", state.selected)
    assertEquals("src/Reverted.kt is not among the changes.", state.note)
    // Also when nothing is left to fall back to.
    val none = changesTabState(ChangeScope.SINCE_START, ThreadChanges(emptyList(), null), "src/Reverted.kt", project = "j3")
    assertNull(none.selected)
    assertEquals("src/Reverted.kt is not among the changes. No changes in j3.", none.note)
  }

  @Test
  fun `no changes, changes not read yet and a problem each say what they are`() {
    // Board `FilesStates` (section 4): the same words as Files › Changed, `No changes in <project>.`
    val empty = changesTabState(ChangeScope.SINCE_START, ThreadChanges(emptyList(), null), null, project = "j3")
    assertEquals("No changes in j3.", empty.note)
    assertEquals("", empty.totals)
    assertNull(empty.selected)
    // A scope narrower than the thread's whole work is named: the project may well have other changes.
    assertEquals("No uncommitted changes in j3.", changesTabState(ChangeScope.UNCOMMITTED, ThreadChanges(emptyList(), null), null, project = "j3").note)
    val unread = changesTabState(ChangeScope.UNCOMMITTED, null, "a.kt")
    assertEquals(ChangesTabState(ChangeScope.UNCOMMITTED, emptyList(), "", null, null), unread)
    val broken = changesTabState(ChangeScope.SINCE_START, ThreadChanges(emptyList(), "git was not found, so changes cannot be listed."), "a.kt")
    assertEquals("git was not found, so changes cannot be listed.", broken.note)
    assertEquals(true, broken.problem)
    assertNull(broken.selected)
  }

  @Test
  fun `a list that was cut off says how many files are missing from it`() {
    val state = changesTabState(ChangeScope.SINCE_START, three.copy(notListed = 37), null)
    assertEquals("Only the first 3 files are listed: 37 more are not shown.", state.note)
    // The totals of a part would read as the totals of the whole.
    assertEquals("", state.totals)
  }

  @Test
  fun `the comment button names the lines`() {
    assertEquals("Comment on line 41", commentRange(41, 41))
    assertEquals("Comment on lines 41–42", commentRange(41, 42))
    assertEquals("Comment on lines 41–42", commentRange(42, 41))
  }

  @Test
  fun `selected lines of the diff are lines of the file as it is now, unless only removed lines are selected`() {
    // Each selected line of the one-column diff as (line before, line now), -1 where the line is not on that side.
    assertEquals(CommentLines(now = true, first = 38, last = 41), commentLines(listOf(38 to 38, 40 to -1, -1 to 40, -1 to 41)))
    assertEquals(CommentLines(now = true, first = 40, last = 41), commentLines(listOf(40 to -1, -1 to 40, -1 to 41)))
    assertEquals(CommentLines(now = true, first = 7, last = 7), commentLines(listOf(7 to 7)))
    assertEquals(CommentLines(now = false, first = 40, last = 42), commentLines(listOf(40 to -1, 41 to -1, 42 to -1)))
    assertNull(commentLines(emptyList()))
    assertNull(commentLines(listOf(-1 to -1)))
  }

  @Test
  fun `the scope and the file are remembered per thread, and a thread that is gone is forgotten`() {
    val controller = RightPanelController()
    assertEquals(ChangesChoice(), controller.choiceOf("A"))
    assertEquals(ChangeScope.SINCE_START, controller.choiceOf("A").scope)
    controller.choose("A") { it.copy(scope = ChangeScope.UNCOMMITTED, selected = "a.kt") }
    controller.choose("B") { it.copy(selected = "b.kt") }
    assertEquals(ChangesChoice(ChangeScope.UNCOMMITTED, "a.kt"), controller.choiceOf("A"))
    assertEquals(ChangesChoice(ChangeScope.SINCE_START, "b.kt"), controller.choiceOf("B"))
    controller.pickFile("A", "src/a.kt")
    controller.pickFile("B", "src/b.kt")
    assertEquals("src/a.kt", controller.fileOf("A"))
    controller.retain(setOf("B"))
    assertEquals(null, controller.fileOf("A"))
    assertEquals("src/b.kt", controller.fileOf("B"))
    assertEquals(ChangesChoice(), controller.choiceOf("A"))
    assertEquals("b.kt", controller.choiceOf("B").selected)
  }

  @Test
  fun `a file asked for from the chat is shown since the start, with a notice when it cannot be`() {
    var shown = 0
    val controller = RightPanelController { shown++ }
    controller.choose("A") { it.copy(scope = ChangeScope.UNCOMMITTED, selected = "a.kt") }
    assertEquals(0, shown)
    controller.showFile("A", "src/b.kt", null)
    assertEquals(ChangesChoice(ChangeScope.SINCE_START, "src/b.kt"), controller.choiceOf("A"))
    // The Changes window is brought up for it.
    assertEquals(1, shown)
    // A path that is refused keeps the selection and says why.
    controller.showFile("A", null, "/etc/passwd is not inside the thread's folder, so it is not shown.")
    assertEquals(ChangesChoice(ChangeScope.SINCE_START, "src/b.kt", "/etc/passwd is not inside the thread's folder, so it is not shown."), controller.choiceOf("A"))
    assertEquals("/etc/passwd is not inside the thread's folder, so it is not shown.", changesTabState(ChangeScope.SINCE_START, three, "src/share/ShareLink.kt", controller.choiceOf("A").notice).note)
  }

  @Test
  fun `a file asked for from the menu of Files is shown in the scope it was asked in`() {
    val controller = RightPanelController()
    controller.choose("A") { it.copy(scope = ChangeScope.UNCOMMITTED) }
    controller.showFile("A", "src/b.kt", null, ChangeScope.UNCOMMITTED)
    assertEquals(ChangesChoice(ChangeScope.UNCOMMITTED, "src/b.kt"), controller.choiceOf("A"))
  }

  @Test
  fun `every line about a push names the branch, the remote and its address`() {
    val target = j3.git.PushTarget("origin", "https://github.com/o/r.git", "j3/work")
    assertNull(pushLine(j3.git.PushState.Idle))
    val asking = pushLine(j3.git.PushState.Asking(target))!!
    assertEquals("Push the branch j3/work to origin (https://github.com/o/r.git)? Nothing is forced.", asking.text)
    assertEquals(true, asking.confirm)
    assertEquals("Cancel", asking.dismiss)
    val running = pushLine(j3.git.PushState.Running(target))!!
    assertEquals("Pushing the branch j3/work to origin (https://github.com/o/r.git)…", running.text)
    assertEquals(false, running.confirm)
    assertNull(running.dismiss)
    val pushed = pushLine(j3.git.PushState.Pushed(target, "https://github.com/o/r/compare/j3/work?expand=1"))!!
    assertEquals("Pushed the branch j3/work to origin (https://github.com/o/r.git).", pushed.text)
    assertEquals("https://github.com/o/r/compare/j3/work?expand=1", pushed.link)
    assertEquals(false, pushed.confirm)
    // Only a push that is done offers the pull request page, and only when there is one.
    assertNull(pushLine(j3.git.PushState.Pushed(target, null))!!.link)
    assertNull(asking.link)
    val failed = pushLine(j3.git.PushState.Failed("This repository has no remote named origin. j3 does not add one."))!!
    assertEquals("Not pushed. This repository has no remote named origin. j3 does not add one.", failed.text)
    assertEquals(true, failed.problem)
    assertEquals(false, failed.confirm)
  }

  @Test
  fun `the scopes are Since start, This turn, Uncommitted and Branch vs main, in that order`() {
    assertEquals(listOf("Since start", "This turn", "Uncommitted", "Branch vs main"), ChangeScope.entries.map { scopeLabel(it, "main") })
    assertEquals(ChangeScope.entries.toList(), scopesFor(TurnSnapshot.Taken(3), "main"))
    // The snapshot of a turn that has just started is on its way: the scope stays.
    assertEquals(ChangeScope.entries.toList(), scopesFor(TurnSnapshot.Pending, "main"))
  }

  @Test
  fun `the branch scope names the base of the thread`() {
    assertEquals("Branch vs develop", scopeLabel(ChangeScope.BRANCH, "develop"))
    assertEquals("Branch vs release/1.2", scopeLabel(ChangeScope.BRANCH, "release/1.2"))
    // The other scopes say the same for every base.
    assertEquals("Since start", scopeLabel(ChangeScope.SINCE_START, "develop"))
    assertEquals("This turn", scopeLabel(ChangeScope.THIS_TURN, null))
    assertEquals("Uncommitted", scopeLabel(ChangeScope.UNCOMMITTED, "develop"))
  }

  @Test
  fun `the base of a thread is its recorded branch while that is a local branch`() {
    assertEquals("develop", branchBase("develop", "j3/paste-fix", "main", setOf("develop", "main")))
    // The project's checkout is not asked: the recorded branch answers.
    assertEquals("develop", branchBase("develop", "j3/paste-fix", null, setOf("develop")))
  }

  @Test
  fun `a recorded base that was deleted gives way to the branch of the project's checkout`() {
    assertEquals("main", branchBase("develop", "j3/paste-fix", "main", setOf("main")))
    // Neither is a branch: there is nothing to compare with.
    assertNull(branchBase("develop", "j3/paste-fix", "main", emptySet()))
    assertNull(branchBase("develop", "j3/paste-fix", null, emptySet()))
  }

  @Test
  fun `a thread with no recorded base is compared with the branch its project is on`() {
    assertEquals("main", branchBase(null, "j3/paste-fix", "main", setOf("main")))
    // The project's checkout is on no branch.
    assertNull(branchBase(null, "j3/paste-fix", null, setOf("main")))
  }

  @Test
  fun `a branch is not compared with itself, and a thread with no branch of its own has no base from its project`() {
    // The project's checkout is on the thread's own branch.
    assertNull(branchBase(null, "j3/paste-fix", "j3/paste-fix", setOf("j3/paste-fix")))
    // A thread that works in the checkout itself: the checkout's branch is its own.
    assertNull(branchBase(null, null, "main", setOf("main")))
  }

  @Test
  fun `Branch vs main is offered last, and only to a thread with a base`() {
    assertEquals(listOf(ChangeScope.SINCE_START, ChangeScope.THIS_TURN, ChangeScope.UNCOMMITTED, ChangeScope.BRANCH), scopesFor(TurnSnapshot.Taken(1), "main"))
    assertEquals(listOf(ChangeScope.SINCE_START, ChangeScope.UNCOMMITTED, ChangeScope.BRANCH), scopesFor(TurnSnapshot.None, "main"))
    assertEquals(listOf(ChangeScope.SINCE_START, ChangeScope.THIS_TURN, ChangeScope.UNCOMMITTED), scopesFor(TurnSnapshot.Taken(1), null))
    assertEquals(listOf(ChangeScope.SINCE_START, ChangeScope.UNCOMMITTED), scopesFor(TurnSnapshot.None, null))
    assertEquals(ChangeScope.BRANCH, scopeShown(ChangeScope.BRANCH, TurnSnapshot.None, "main"))
    // The base was deleted since the scope was picked: the tab is the tab of since start.
    assertEquals(ChangeScope.SINCE_START, scopeShown(ChangeScope.BRANCH, TurnSnapshot.Taken(1), null))
    assertEquals(ScopeMenu("Branch vs develop", listOf(ChangeScope.SINCE_START, ChangeScope.UNCOMMITTED, ChangeScope.BRANCH), "develop"), scopeMenu(ChangeScope.BRANCH, TurnSnapshot.None, "develop"))
    assertEquals(ScopeMenu("Since start", listOf(ChangeScope.SINCE_START, ChangeScope.UNCOMMITTED)), scopeMenu(ChangeScope.BRANCH, TurnSnapshot.None, null))
  }

  @Test
  fun `the line of the branch scope counts the files and the commits ahead`() {
    assertEquals("18 files · 30 commits ahead", branchSummary(18, 30))
    assertEquals("1 file · 1 commit ahead", branchSummary(1, 1))
    assertEquals("0 files · 0 commits ahead", branchSummary(0, 0))
    assertEquals("2 files · 0 commits ahead", branchSummary(2, 0))
    // The commits could not be counted.
    assertEquals("18 files", branchSummary(18, null))
    assertEquals("1 file", branchSummary(1, null))
  }

  @Test
  fun `with the filter of a turn on, the line counts the files that are listed among all`() {
    val listed = (1..4).map { change("docs/d$it.md", 3, 1) }
    assertEquals(ChangesSummary("4 of 6 files", "+12", "−4", null), filteredSummary(listed, 6, counted = true))
    // Each file once: `web/app.js` is listed by the project folder and by the repository `web` beside it. The list
    // shows it under `web`, so the folder counts 3 shown files and not 4, and `web` counts its 2.
    assertEquals(5, filteredTotal(shown = 3, notListed = 0, unnamed = 0, beside = 2))
    // What a reading did not list or could not name changed too.
    assertEquals(8, filteredTotal(shown = 3, notListed = 2, unnamed = 1, beside = 2))
    assertEquals("5 of 8 files", filteredSummary(listed + listed.first(), filteredTotal(3, 2, 1, 2), counted = false).files)
    // Lines that could not all be counted are not said, and one file is one file.
    assertEquals(ChangesSummary("1 of 1 file", null, null, null), filteredSummary(listed.take(1), 1, counted = false))
    assertEquals(ChangesSummary("0 of 6 files", null, null, null), filteredSummary(emptyList(), 6, counted = true))
  }

  @Test
  fun `the branch scope has its line, does not say the branch twice, and says when nothing differs`() {
    val since = ThreadChanges((1..4).map { change("f$it.kt") }, null, base = "abc")
    val branch = ThreadChanges((1..18).map { change("f$it.kt", 2, 1) }, null, base = "abc", ahead = 30)
    assertEquals(ChangesSummary("18 files · 30 commits ahead", "+36", "−18", null), changesSummary(ChangeScope.BRANCH, branch, since))
    assertEquals(ChangesSummary("18 files", "+36", "−18", null), changesSummary(ChangeScope.BRANCH, branch.copy(ahead = null), since))
    // A list that is cut counts every file and gives no lines.
    assertEquals(ChangesSummary("58 files · 30 commits ahead", null, null, null), changesSummary(ChangeScope.BRANCH, branch.copy(notListed = 40), since))
    assertEquals("No changes in j3 against develop.", changesTabState(ChangeScope.BRANCH, ThreadChanges(emptyList(), null, base = "abc", ahead = 0), null, base = "develop", project = "j3").note)
    assertEquals("No changes in j3 against main.", changesTabState(ChangeScope.BRANCH, ThreadChanges(emptyList(), null, base = "abc"), null, base = "main", project = "j3").note)
    assertEquals("No changes in j3 against the base branch.", changesTabState(ChangeScope.BRANCH, ThreadChanges(emptyList(), null, base = "abc"), null, project = "j3").note)
    // A problem is said as it is, in place of the list.
    val gone = changesTabState(ChangeScope.BRANCH, ThreadChanges(emptyList(), "The branch main is gone, so there is nothing to compare with."), "a.kt", base = "main")
    assertEquals(ChangesTabState(ChangeScope.BRANCH, emptyList(), "", null, "The branch main is gone, so there is nothing to compare with.", problem = true, base = "main"), gone)
    assertNull(changesSummary(ChangeScope.BRANCH, gone.let { ThreadChanges(emptyList(), it.note) }, since))
  }

  @Test
  fun `This turn is not offered without a snapshot, and a thread that had picked it shows since start`() {
    assertEquals(listOf(ChangeScope.SINCE_START, ChangeScope.UNCOMMITTED), scopesFor(TurnSnapshot.None))
    assertEquals(ChangeScope.SINCE_START, scopeShown(ChangeScope.THIS_TURN, TurnSnapshot.None))
    assertEquals(ChangeScope.UNCOMMITTED, scopeShown(ChangeScope.UNCOMMITTED, TurnSnapshot.None))
    assertEquals(ChangeScope.THIS_TURN, scopeShown(ChangeScope.THIS_TURN, TurnSnapshot.Taken(0)))
    assertEquals(ChangeScope.THIS_TURN, scopeShown(ChangeScope.THIS_TURN, TurnSnapshot.Pending))
    // Nothing of a problem: the tab is the tab of since start.
    val state = changesTabState(scopeShown(ChangeScope.THIS_TURN, TurnSnapshot.None), three, null)
    assertEquals(ChangeScope.SINCE_START, state.scope)
    assertEquals(false, state.problem)
    assertNull(state.note)
  }

  @Test
  fun `a snapshot that is gone is one line and no files`() {
    val state = changesTabState(ChangeScope.THIS_TURN, ThreadChanges(emptyList(), SNAPSHOT_GONE), "a.kt")
    assertEquals(ChangesTabState(ChangeScope.THIS_TURN, emptyList(), "", null, "The snapshot from before this turn is gone.", problem = true), state)
  }

  @Test
  fun `This turn has its totals and says when the turn changed nothing`() {
    assertEquals("+61 −4", changesTabState(ChangeScope.THIS_TURN, three, null).totals)
    assertEquals("No changes in j3 in this turn.", changesTabState(ChangeScope.THIS_TURN, ThreadChanges(emptyList(), null), null, project = "j3").note)
    // Not read yet, as while the snapshot of a turn is on its way.
    assertEquals(ChangesTabState(ChangeScope.THIS_TURN, emptyList(), "", null, null), changesTabState(ChangeScope.THIS_TURN, null, "a.kt"))
  }

  private fun user(turn: Int, checkpoint: Int?, steer: Boolean = false) = TranscriptItem.UserMessage(if (steer) "t$turn-s" else "t$turn-u", "do it", steer = steer, checkpoint = checkpoint)
  private fun said(turn: Int) = TranscriptItem.AgentMessage("t$turn-a", "done")

  @Test
  fun `the snapshot of this turn is the one before the last message that started a turn`() {
    assertEquals(TurnSnapshot.None, turnSnapshot(emptyList(), turnRuns = false))
    assertEquals(TurnSnapshot.Taken(0), turnSnapshot(listOf(user(1, 0), said(1)), turnRuns = false))
    // The base moves when a turn starts, also while that turn runs.
    assertEquals(TurnSnapshot.Taken(2), turnSnapshot(listOf(user(1, 0), said(1), user(2, 2)), turnRuns = true))
    assertEquals(TurnSnapshot.Taken(2), turnSnapshot(listOf(user(1, 0), said(1), user(2, 2), said(2)), turnRuns = false))
    // A message sent into a running turn started no turn.
    assertEquals(TurnSnapshot.Taken(2), turnSnapshot(listOf(user(1, 0), said(1), user(2, 2), user(2, null, steer = true), said(2)), turnRuns = true))
  }

  @Test
  fun `a turn without a snapshot has none, and one that has just started may still get it`() {
    val notice = TranscriptItem.Notice("t2-n", "Working in a new worktree on branch j3/x.", isError = false)
    val setup = TranscriptItem.Permission("setup-t2", "", "Run this repository's setup scripts in the new worktree?", emptyList())
    // The turn before had one: it is not the snapshot of this turn.
    assertEquals(TurnSnapshot.Pending, turnSnapshot(listOf(user(1, 0), said(1), user(2, null)), turnRuns = true))
    assertEquals(TurnSnapshot.Pending, turnSnapshot(listOf(user(1, 0), said(1), user(2, null), notice, setup), turnRuns = true))
    // The notice of a background command that ended, and the item of the command, are j3's own lines.
    val ended = TranscriptItem.CommandEnded("bg-end-t1-tool-1", "npm run dev", "finished", 0, 41)
    val command = TranscriptItem.Background("bg-t1-tool-1", "task", "t1-tool-1", "npm run dev", "/tmp/p/s/tasks/task.output", startedAt = 5_000, state = "finished")
    assertEquals(TurnSnapshot.Pending, turnSnapshot(listOf(user(1, 0), said(1), user(2, null), ended), turnRuns = true))
    assertEquals(TurnSnapshot.Pending, turnSnapshot(listOf(user(1, 0), said(1), user(2, null), notice, command, ended), turnRuns = true))
    // The agent works: the snapshot would have been taken before.
    assertEquals(TurnSnapshot.None, turnSnapshot(listOf(user(1, 0), said(1), user(2, null), notice, said(2)), turnRuns = true))
    assertEquals(TurnSnapshot.None, turnSnapshot(listOf(user(1, 0), said(1), user(2, null)), turnRuns = false))
    assertEquals(TurnSnapshot.None, turnSnapshot(listOf(user(1, null), said(1)), turnRuns = false))
    // A thread that never had a snapshot, as in a folder that is no repository, is not waited for.
    assertEquals(TurnSnapshot.None, turnSnapshot(listOf(user(1, null)), turnRuns = true))
    assertEquals(TurnSnapshot.None, turnSnapshot(listOf(user(1, null), said(1), user(2, null)), turnRuns = true))
  }

  @Test
  fun `after the conversation was cut back, this turn is the turn that is last now`() {
    val items = listOf(user(1, 0), said(1), user(2, 3), said(2), TranscriptItem.Cut("cut-1", "t2-u", 1L))
    assertEquals(TurnSnapshot.Taken(0), turnSnapshot(items, turnRuns = false))
    // The cut is undone: the turn is back.
    assertEquals(TurnSnapshot.Taken(3), turnSnapshot(items.dropLast(1), turnRuns = false))
    assertEquals(TurnSnapshot.Taken(5), turnSnapshot(items + user(3, 5), turnRuns = true))
  }

  @Test
  fun `files with names that cannot be shown are counted in the note, and the totals are not given`() {
    assertEquals("1 file with a name j3 cannot show is left out.", changesTabState(ChangeScope.SINCE_START, three.copy(unnamed = 1), null).note)
    val state = changesTabState(ChangeScope.SINCE_START, three.copy(unnamed = 2), null)
    assertEquals("2 files with names j3 cannot show are left out.", state.note)
    assertEquals("", state.totals)
    // Nothing else changed: the note does not say that nothing did.
    assertEquals("2 files with names j3 cannot show are left out.", changesTabState(ChangeScope.THIS_TURN, ThreadChanges(emptyList(), null, base = "abc", unnamed = 2), null).note)
  }

  // --- the header of the Changes window -----------------------------------------------------------------------------

  @Test
  fun `the scope drop-down says the scope that is shown and offers the scopes of the thread`() {
    val taken = TurnSnapshot.Taken(3)
    assertEquals(ScopeMenu("This turn", listOf(ChangeScope.SINCE_START, ChangeScope.THIS_TURN, ChangeScope.UNCOMMITTED)), scopeMenu(ChangeScope.THIS_TURN, taken))
    assertEquals("Uncommitted", scopeMenu(ChangeScope.UNCOMMITTED, taken).label)
    assertEquals("Since start", scopeMenu(ChangeScope.SINCE_START, taken).label)
    // A thread whose last turn has no snapshot has no "This turn": the drop-down says what is shown in its place.
    assertEquals(ScopeMenu("Since start", listOf(ChangeScope.SINCE_START, ChangeScope.UNCOMMITTED)), scopeMenu(ChangeScope.THIS_TURN, TurnSnapshot.None))
  }

  @Test
  fun `the line under the header counts the files and the lines, and says how many files the branch changed`() {
    val branch = ThreadChanges((1..18).map { change("f$it.kt") }, null, base = "abc")
    val two = ThreadChanges(listOf(change("src/Composer.kt", 14, 2), change("test/ComposerPasteTest.kt", 88, 0, ChangeKind.ADDED)), null, base = "abc")
    assertEquals(ChangesSummary("2 files", "+102", "−2", "branch: 18 files"), changesSummary(ChangeScope.THIS_TURN, two, branch))
    val one = ThreadChanges(listOf(change("a.kt", 3, 1)), null, base = "abc")
    assertEquals(ChangesSummary("1 file", "+3", "−1", "branch: 1 file"), changesSummary(ChangeScope.UNCOMMITTED, one, one))
    // Nothing changed: no counts of lines.
    assertEquals(ChangesSummary("0 files", null, null, "branch: 18 files"), changesSummary(ChangeScope.THIS_TURN, ThreadChanges(emptyList(), null, base = "abc"), branch))
    // Since start is the branch: it is not said twice.
    assertEquals(ChangesSummary("18 files", "+18", "−0", null), changesSummary(ChangeScope.SINCE_START, branch, branch))
    // The branch is not read yet, or cannot be read.
    assertEquals(ChangesSummary("2 files", "+102", "−2", null), changesSummary(ChangeScope.THIS_TURN, two, null))
    assertEquals(ChangesSummary("2 files", "+102", "−2", null), changesSummary(ChangeScope.THIS_TURN, two, ThreadChanges(emptyList(), "not a git repository")))
  }

  @Test
  fun `the line counts the files that are not listed, and gives no line totals for a list that is cut`() {
    val cut = ThreadChanges(listOf(change("a.kt", 3, 1), change("b.kt", 1, 0)), null, notListed = 40, base = "abc", unnamed = 1)
    assertEquals(ChangesSummary("43 files", null, null, null), changesSummary(ChangeScope.SINCE_START, cut, cut))
    assertEquals(ChangesSummary("1 file", "+3", "−1", "branch: 43 files"), changesSummary(ChangeScope.THIS_TURN, ThreadChanges(listOf(change("a.kt", 3, 1)), null), cut))
    // Not read yet, or a problem: the line is not there, and the note says the problem.
    assertNull(changesSummary(ChangeScope.THIS_TURN, null, cut))
    assertNull(changesSummary(ChangeScope.THIS_TURN, ThreadChanges(emptyList(), SNAPSHOT_GONE), cut))
  }

  @Test
  fun `the line gives no line totals when the lines of a new file could not be counted`() {
    val uncounted = ThreadChanges(listOf(change("big.txt", 0, 0, ChangeKind.ADDED)), null, uncounted = 1, base = "abc")
    assertEquals(ChangesSummary("1 file", null, null, null), changesSummary(ChangeScope.SINCE_START, uncounted, uncounted))
  }

  @Test
  fun `the chip of the header says the scope whose files are listed`() {
    val listed = changesTabState(ChangeScope.UNCOMMITTED, three, null, base = "main")
    assertEquals("Uncommitted", listed.scopeLabel)
    assertEquals(ScopeMenu("Uncommitted", listOf(ChangeScope.SINCE_START, ChangeScope.UNCOMMITTED, ChangeScope.BRANCH), "main"), scopeMenu(listed, TurnSnapshot.None))
    assertEquals("Branch vs main", scopeMenu(changesTabState(ChangeScope.BRANCH, three, null, base = "main"), TurnSnapshot.None).label)
    // Nothing is read yet: the chip still says the scope of the list.
    assertEquals("This turn", scopeMenu(changesTabState(ChangeScope.THIS_TURN, null, null), TurnSnapshot.Pending).label)
  }

  private val self = j3.repos.Repo("/p/app", "/p/app", "app", j3.repos.RepoKind.SELF)
  private val lib = j3.repos.Repo("/p/app/libs/x", "/p/app", "libs/x", j3.repos.RepoKind.SUBMODULE, parent = "/p/app")
  private val backend = j3.repos.Repo("/p/s/backend", "/p/s", "backend", j3.repos.RepoKind.SIBLING)
  private val web = j3.repos.Repo("/p/s/web", "/p/s", "web", j3.repos.RepoKind.SIBLING)

  @Test
  fun `a repository with a submodule keeps four scopes`() {
    assertEquals(ChangeScope.entries.toList(), scopesIn("/p/app", listOf(self, lib), TurnSnapshot.Taken(2), "main"))
    assertEquals("Which changes are listed", scopeTip("/p/app", listOf(self, lib)))
    // As a thread in one repository has them: no snapshot, no turn scope, and no base, no branch scope.
    assertEquals(listOf(ChangeScope.SINCE_START, ChangeScope.UNCOMMITTED), scopesIn("/p/app", listOf(self, lib), TurnSnapshot.None, null))
    assertEquals(scopesFor(TurnSnapshot.Taken(1), "main"), scopesIn("/p/app", listOf(self), TurnSnapshot.Taken(1), "main"))
  }

  @Test
  fun `a bare folder with two repositories offers Uncommitted only, and the chip says why`() {
    assertEquals(listOf(ChangeScope.UNCOMMITTED), scopesIn("/p/s", listOf(backend, web), TurnSnapshot.Taken(2), "main"))
    assertEquals("Since start needs one repository", scopeTip("/p/s", listOf(backend, web)))
    // A folder with no repository at all is as it was.
    assertEquals(scopesFor(TurnSnapshot.None), scopesIn("/p/plain", emptyList(), TurnSnapshot.None, null))
  }

  @Test
  fun `the totals stand in the header, the count of files is their tooltip, and the line under it keeps the branch`() {
    val summary = ChangesSummary("18 files", "+40", "−12", "branch: 20 files")
    assertEquals(HeaderTotals("+40", "−12", "18 files"), headerTotals(summary))
    assertNull(headerTotals(null))
    assertEquals(listOf("branch: 20 files"), belowHeader(summary, busy = false))
    // A refresh is the header's turning mark (board `FilesStates`), no word of the line.
    assertEquals(emptyList<String>(), belowHeader(null, busy = true))
    assertEquals(listOf("branch: 20 files"), belowHeader(summary, busy = true))
    // Nothing else to show: the line goes.
    assertEquals(emptyList<String>(), belowHeader(ChangesSummary("2 files", "+3", "−1", null), busy = false))
    assertEquals(HeaderTotals(null, null, "2 files"), headerTotals(ChangesSummary("2 files", null, null, null)))
  }

  @Test
  fun `the tooltip of the totals says the count of files`() {
    assertEquals("1 file", totalsTip(1))
    assertEquals("4 files", totalsTip(4))
    assertEquals("0 files", totalsTip(0))
  }

  @Test
  fun `the tooltip of Review is its words, and the reason when it cannot be pressed`() {
    assertEquals("Review", reviewTooltip("Review", enabled = true, reason = "Ask Codex to review 3 files (Uncommitted). Starts a read-only thread."))
    assertEquals("Review: Nothing to review", reviewTooltip("Review", enabled = false, reason = "Nothing to review"))
    assertEquals("Open the review", reviewTooltip("Open the review", enabled = true, reason = "Open the review"))
  }

  @Test
  fun `P15C Codex - a place of several repositories none of which was read has no count`() {
    assertNull(severalSummary(anyRead = false, count = 0, added = null, removed = null))
    assertEquals(ChangesSummary("0 files", null, null, null), severalSummary(anyRead = true, count = 0, added = null, removed = null))
    assertEquals(ChangesSummary("1 file", "+3", "−1", null), severalSummary(anyRead = true, count = 1, added = "+3", removed = "−1"))
  }

  @Test
  fun `the empty words name the project as Files does, and a scope only where the list is narrower than the thread's work`() {
    assertEquals("No changes in j3.", emptyChangesWords(ChangeScope.SINCE_START, "j3", null))
    assertEquals("No uncommitted changes in j3.", emptyChangesWords(ChangeScope.UNCOMMITTED, "j3", null))
    assertEquals("No changes in j3 in this turn.", emptyChangesWords(ChangeScope.THIS_TURN, "j3", null))
    assertEquals("No changes in j3 against main.", emptyChangesWords(ChangeScope.BRANCH, "j3", "main"))
    // The name is kept to one line and cut, as Files keeps it.
    assertEquals("No changes in a b.", emptyChangesWords(ChangeScope.SINCE_START, "a\nb", null))
    assertEquals("No changes in ${"x".repeat(80)}.", emptyChangesWords(ChangeScope.SINCE_START, "x".repeat(500), null))
    assertEquals("No changes in j3 against a b.", emptyChangesWords(ChangeScope.BRANCH, "j3", "a\nb"))
    // Codex on e150f2beac: no name says no name, and no base is the base branch.
    assertEquals("No changes.", emptyChangesWords(ChangeScope.SINCE_START, " ", null))
    assertEquals("No uncommitted changes.", emptyChangesWords(ChangeScope.UNCOMMITTED, "", null))
    assertEquals("No changes in this turn.", emptyChangesWords(ChangeScope.THIS_TURN, "", null))
    assertEquals("No changes in j3 against the base branch.", emptyChangesWords(ChangeScope.BRANCH, "j3", " "))
  }

  @Test
  fun `the filter's words are for changes it leaves out, and an empty read says the empty words`() {
    // Codex on e150f2beac: with the filter on and nothing changed at all, the list says what an empty read says.
    val filter = ChangesFilter.Turn("t1", 2, setOf("a.md"))
    assertEquals("No changes in j3.", filteredNote(filter, listedEmpty = true, anyChange = false, note = "No changes in j3."))
    assertEquals(filterEmpty(filter), filteredNote(filter, listedEmpty = true, anyChange = true, note = null))
    assertEquals("note", filteredNote(filter, listedEmpty = false, anyChange = true, note = "note"))
    assertEquals("note", filteredNote(null, listedEmpty = true, anyChange = true, note = "note"))
  }
}
