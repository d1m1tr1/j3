package j3.ui

import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TurnOutcome
import j3.ui.panel.ThreadPanelState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TitleBarTest {
  private val now = 10_000_000L

  private fun thread(id: String = "A", state: ThreadState = ThreadState.IDLE, title: String = "Fix paste into composer") =
    J3Thread(id, title, "/x/j3", "replay", null, state, sessionId = "s", createdAt = 1, updatedAt = 1)

  private fun panel(branch: String? = null, head: String? = null, worktree: Boolean = false, scratch: Boolean = false) = ThreadPanelState(
    threadId = "A", title = "Fix paste into composer", folderLabel = if (worktree) "Worktree" else "Project folder", folder = "/x/j3", branch = branch,
    scripts = emptyList(), problem = null, worktreeNote = null, scratch = scratch, headBranch = head, worktree = worktree,
  )

  @Test
  fun `the branch widget names the branch of the thread in front, and marks a worktree j3 made`() {
    assertEquals(BranchWidget("j3/paste-fix", worktree = true), branchWidget(panel(branch = "j3/paste-fix", head = "j3/paste-fix", worktree = true)))
    // A thread in the checkout itself: the branch the folder is on.
    assertEquals(BranchWidget("main", worktree = false), branchWidget(panel(head = "main")))
  }

  @Test
  fun `there is no branch widget with no thread, for a thread with no project, and while the branch is not known`() {
    assertNull(branchWidget(null))
    assertNull(branchWidget(panel(head = "main", scratch = true)))
    assertNull(branchWidget(panel()))
  }

  @Test
  fun `the popup of the branch widget says the folder, the branch and what it started from`() {
    assertEquals(listOf("/x/j3", "j3/paste-fix · from main"), branchPopupLines(panel(branch = "j3/paste-fix", worktree = true).copy(baseBranch = "main")))
    assertEquals(listOf("/x/j3", "main"), branchPopupLines(panel(head = "main")))
    assertEquals(listOf("/x/j3", "main"), branchPopupLines(panel(head = "main").copy(baseBranch = "main")))
    assertEquals(listOf("/x/j3"), branchPopupLines(panel()))
  }

  @Test
  fun `the popup of the branch widget has each line as a row of its own, above Copy Path`() {
    assertEquals(
      listOf(BranchPopupRow("/x/j3", info = true), BranchPopupRow("j3/paste-fix · from main", info = true), BranchPopupRow("Copy Path", info = false), BranchPopupRow("Show Git Log", info = false)),
      branchPopupRows(panel(branch = "j3/paste-fix", worktree = true).copy(baseBranch = "main")),
    )
    assertEquals(listOf(BranchPopupRow("/x/j3", info = true), BranchPopupRow("Copy Path", info = false), BranchPopupRow("Show Git Log", info = false)), branchPopupRows(panel()))
  }

  @Test
  fun `a running time is said in its largest units`() {
    assertEquals("48s", runElapsed(48))
    assertEquals("6m", runElapsed(6 * 60 + 12))
    assertEquals("1h 5m", runElapsed(3600 + 5 * 60 + 59))
    assertEquals("0s", runElapsed(-3))
  }

  @Test
  fun `no thread gives no run widget`() {
    assertNull(runWidget(null, now))
  }

  @Test
  fun `a thread that waits for a yes or no needs approval, and its turn can be stopped`() {
    assertEquals(RunWidget("Fix paste into composer", "needs approval", Tone.AMBER, stoppable = true), runWidget(thread(state = ThreadState.WAITING), now))
  }

  @Test
  fun `a thread with an open question says question`() {
    assertEquals(RunWidget("Fix paste into composer", "question", Tone.AMBER, stoppable = true), runWidget(thread(state = ThreadState.WAITING).copy(question = true), now))
  }

  @Test
  fun `a working thread says for how long`() {
    val working = thread(state = ThreadState.WORKING).copy(turnStartedAt = now - 6 * 60_000 - 12_000)
    assertEquals(RunWidget("Fix paste into composer", "working · 6m", Tone.GREEN, stoppable = true), runWidget(working, now))
    assertEquals("working · 48s", runWidget(working.copy(turnStartedAt = now - 48_000), now)!!.status)
    assertEquals("working", runWidget(working.copy(turnStartedAt = null), now)!!.status)
  }

  @Test
  fun `a thread whose turn ended is done, also when it was not looked at`() {
    val done = thread().copy(outcome = TurnOutcome.DONE, finishedAt = 50, readAt = 0)
    assertEquals(RunWidget("Fix paste into composer", "done", Tone.DIM, stoppable = false), runWidget(done, now))
  }

  @Test
  fun `a thread that had no message yet is not started`() {
    assertEquals(RunWidget("New thread", "not started", Tone.DIM, stoppable = false), runWidget(thread(title = "New thread").copy(sessionId = null), now))
  }

  @Test
  fun `a turn that a limit ended says limited until the limit resets`() {
    val limited = thread().copy(outcome = TurnOutcome.LIMITED, finishedAt = 50, limitedUntil = now / 1000 + 600)
    assertEquals(RunWidget("Fix paste into composer", "limited", Tone.DIM, stoppable = false), runWidget(limited, now))
  }

  @Test
  fun `a failed turn says failed`() {
    assertEquals(RunWidget("Fix paste into composer", "failed", Tone.DIM, stoppable = false), runWidget(thread().copy(outcome = TurnOutcome.FAILED, finishedAt = 50), now))
  }

  @Test
  fun `a stopped turn and a settled thread say so`() {
    assertEquals("stopped", runWidget(thread().copy(outcome = TurnOutcome.STOPPED, finishedAt = 50), now)!!.status)
    assertEquals(RunWidget("Fix paste into composer", "settled", Tone.DIM, stoppable = false), runWidget(thread(state = ThreadState.SETTLED), now))
  }

  @Test
  fun `the popup lists the threads that need the user, then the ones that work`() {
    val threads = listOf(
      thread("W", ThreadState.WORKING, "Worktree cleanup").copy(turnStartedAt = now - 360_000),
      thread("I", ThreadState.IDLE, "Idle"),
      thread("A", ThreadState.WAITING, "Fix paste into composer"),
      thread("F", ThreadState.IDLE, "Broken").copy(outcome = TurnOutcome.FAILED, finishedAt = 50, readAt = 0),
      thread("S", ThreadState.SETTLED, "Old"),
    )
    assertEquals(
      listOf(
        RunRow("A", "Fix paste into composer", "needs approval", Tone.AMBER),
        RunRow("F", "Broken", "failed", Tone.AMBER),
        RunRow("W", "Worktree cleanup", "working · 6m", Tone.GREEN),
      ),
      runMenu(threads, now),
    )
    assertEquals(emptyList<RunRow>(), runMenu(listOf(thread("I"), thread("S", ThreadState.SETTLED)), now))
  }

  @Test
  fun `what the windows know is used for the bar only while it is about the thread that is selected`() {
    val state = panel(head = "main")
    assertEquals(state, panelFor(state, "A"))
    // Another thread was selected a moment ago, or the last tab closed: the branch of the thread before is not shown.
    assertNull(panelFor(state, "B"))
    assertNull(panelFor(state, null))
    assertNull(panelFor(null, "A"))
  }

  @Test
  fun `a long title is cut in the run widget, so the bar keeps its other parts`() {
    assertEquals("Fix paste into composer", barTitle("Fix paste into composer"))
    val long = barTitle("Find out why pasting an image into the composer does nothing and fix it")
    assertEquals("Find out why pasting an image into the…", long)
    assertEquals(true, long.length <= 40)
    assertEquals("one line", barTitle("one\nline"))
  }

  @Test
  fun `a thread whose background subagent runs says working with no time, and has no turn to stop`() {
    val behind = thread(title = "Build the parser").copy(outcome = TurnOutcome.DONE, finishedAt = 50, readAt = 0, backgroundAgents = 1)
    assertEquals(RunWidget("Build the parser", "working", Tone.GREEN, stoppable = false), runWidget(behind, now))
    // In the popup once, as a thread that works.
    assertEquals(listOf(RunRow("A", "Build the parser", "working", Tone.GREEN)), runMenu(listOf(behind, thread("I", ThreadState.IDLE, "Idle")), now))
    // A failure needs the user, also with a subagent that runs: once, in amber.
    val failed = behind.copy(outcome = TurnOutcome.FAILED)
    assertEquals(listOf(RunRow("A", "Build the parser", "failed", Tone.AMBER)), runMenu(listOf(failed), now))
    assertEquals(emptyList<RunRow>(), runMenu(listOf(behind.copy(backgroundAgents = 0)), now))
  }
}
