package j3.ui.right

import j3.git.CommitResult
import j3.git.CommitSelection
import j3.git.CommitState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CommitAreaStateTest {
  private val two = CommitSelection(listOf("a.kt"), listOf("new.kt"), null)
  private val none = CommitSelection(emptyList(), emptyList(), null)

  private fun area(
    scope: ChangeScope = ChangeScope.THIS_TURN, scratch: Boolean = false, selection: CommitSelection = two, message: String = "fix", amend: Boolean = false,
    amendRefusal: String? = null, turnRuns: Boolean = false, branch: String? = "j3/paste-fix", state: CommitState = CommitState.Idle,
  ) = commitAreaState(scope, scratch, selection, message, amend, amendRefusal, turnRuns, branch, state)

  @Test
  fun `the area is drawn in every scope but Branch, and not for a thread with no project`() {
    for (scope in listOf(ChangeScope.THIS_TURN, ChangeScope.SINCE_START, ChangeScope.UNCOMMITTED)) assertTrue(area(scope).shown, scope.name)
    assertFalse(area(ChangeScope.BRANCH).shown)
    assertFalse(area(scratch = true).shown)
    assertFalse(area(ChangeScope.BRANCH).commit)
  }

  @Test
  fun `a message and a file make a commit`() {
    assertEquals(CommitAreaState(shown = true, commit = true, pushShown = true, amend = true, note = null, problem = false, running = false), area())
  }

  @Test
  fun `a blank message makes none, and the button says so`() {
    val blank = area(message = " \n")
    assertFalse(blank.commit)
    assertNull(blank.note)
    assertEquals("Commit: write a commit message first", blank.whyNot)
  }

  @Test
  fun `a list with nothing uncommitted makes none, unless Amend is ticked`() {
    val empty = area(selection = none)
    assertEquals(listOf(false, "Nothing to commit.", false, "Commit: nothing to commit. No listed file has an uncommitted change"), listOf(empty.commit, empty.note, empty.problem, empty.whyNot))
    val amended = area(selection = none, amend = true)
    assertEquals(listOf<Any?>(true, null), listOf(amended.commit, amended.note))
  }

  @Test
  fun `a list that is cut off makes none, and says why`() {
    val cut = area(selection = CommitSelection(emptyList(), emptyList(), "The list is cut off, so j3 does not commit from it. Commit in a terminal."))
    assertEquals(listOf(false, "The list is cut off, so j3 does not commit from it. Commit in a terminal.", true), listOf(cut.commit, cut.note, cut.problem))
  }

  @Test
  fun `a last commit that is not amended is said only while Amend is ticked`() {
    val refusal = "The last commit is already on a remote, so j3 does not amend it."
    assertEquals(listOf(false, refusal, true, "Commit: $refusal"), area(amend = true, amendRefusal = refusal).let { listOf(it.commit, it.note, it.problem, it.whyNot) })
    assertEquals(listOf<Any?>(true, null), area(amend = false, amendRefusal = refusal).let { listOf(it.commit, it.note) })
  }

  @Test
  fun `a running turn does not turn the commit off, and the note says the files may still change`() {
    val during = area(turnRuns = true)
    assertEquals(listOf(true, "A turn is running: files may still change.", false), listOf(during.commit, during.note, during.problem))
    // A reason the buttons are off comes before it.
    assertEquals("Nothing to commit.", area(turnRuns = true, selection = none).note)
  }

  @Test
  fun `while a commit runs the buttons and Amend are off, and the note says so`() {
    val running = area(state = CommitState.Running)
    assertEquals(CommitAreaState(true, commit = false, pushShown = true, amend = false, note = "Committing…", problem = false, running = true, whyNot = "Commit: a commit of this thread is running. Wait until it ends, or stop it"), running)
  }

  @Test
  fun `what the last commit did comes first in the note`() {
    assertEquals("Committed 2 files to j3/paste-fix as 74145a5." to false, area(state = CommitState.Done("Committed 2 files to j3/paste-fix as 74145a5."), selection = none).let { it.note to it.problem })
    assertEquals("The commit was refused. git or a hook said:\nno" to true, area(state = CommitState.Failed("The commit was refused. git or a hook said:\nno"), turnRuns = true).let { it.note to it.problem })
    // A failed commit can be tried again.
    assertTrue(area(state = CommitState.Failed("x")).commit)
  }

  @Test
  fun `Commit and Push is drawn only for a thread with a branch of its own`() {
    assertTrue(area(branch = "j3/paste-fix").pushShown)
    assertFalse(area(branch = null).pushShown)
  }

  @Test
  fun `the buttons say what they do with their keys, and why they cannot`() {
    assertEquals("Commit the selected changes (⌘K)" to "Commit, then choose where to push (⌥⌘K)", commitTooltips(area(), "⌘K", "⌥⌘K"))
    assertEquals("Commit the selected changes" to "Commit, then choose where to push", commitTooltips(area(), "", ""))
    assertEquals("Commit: write a commit message first" to "Commit and Push: write a commit message first", commitTooltips(area(message = ""), "⌘K", "⌥⌘K"))
  }

  @Test
  fun `a push is asked for only after a commit that was made with Commit and Push`() {
    val done = CommitResult.Done("74145a5", "j3/paste-fix", 2)
    assertTrue(afterCommit(done, andPush = true, branch = "j3/paste-fix"))
    assertFalse(afterCommit(done, andPush = false, branch = "j3/paste-fix"))
    assertFalse(afterCommit(done, andPush = true, branch = null))
    assertFalse(afterCommit(CommitResult.Refused("no"), andPush = true, branch = "j3/paste-fix"))
    assertFalse(afterCommit(null, andPush = true, branch = "j3/paste-fix"))
  }

  @Test
  fun `the menu has the push only for a thread with a branch of its own`() {
    assertEquals(listOf("Push…", "Show Git Log", "Open Commit Window"), commitMenu("j3/paste-fix"))
    assertEquals(listOf("Show Git Log", "Open Commit Window"), commitMenu(null))
  }

  @Test
  fun `the message of the last commit fills the box only while Amend is ticked and the box is empty`() {
    val drafts = RightPanelController()
    drafts.draftCommit("t", CommitDraft("", amend = true))
    assertTrue(drafts.fillCommitMessage("t", "the last message"))
    assertEquals(CommitDraft("the last message", amend = true), drafts.commitDraftOf("t"))
    // Words typed while git was asked stay.
    drafts.draftCommit("t", CommitDraft("typed meanwhile", amend = true))
    assertFalse(drafts.fillCommitMessage("t", "the last message"))
    assertEquals(CommitDraft("typed meanwhile", amend = true), drafts.commitDraftOf("t"))
    // Amend unticked while git was asked: nothing is filled.
    drafts.draftCommit("t", CommitDraft("", amend = false))
    assertFalse(drafts.fillCommitMessage("t", "the last message"))
    assertEquals(CommitDraft(), drafts.commitDraftOf("t"))
  }
}
