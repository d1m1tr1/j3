package j3.ui.right

import j3.changes.ChangeKind
import j3.changes.FileChange
import j3.changes.ThreadChanges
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
    val none = changesTabState(ChangeScope.SINCE_START, ThreadChanges(emptyList(), null), "src/Reverted.kt")
    assertNull(none.selected)
    assertEquals("src/Reverted.kt is not among the changes. No changes yet.", none.note)
  }

  @Test
  fun `no changes, changes not read yet and a problem each say what they are`() {
    val empty = changesTabState(ChangeScope.SINCE_START, ThreadChanges(emptyList(), null), null)
    assertEquals("No changes yet.", empty.note)
    assertEquals("", empty.totals)
    assertNull(empty.selected)
    assertEquals("Nothing is uncommitted.", changesTabState(ChangeScope.UNCOMMITTED, ThreadChanges(emptyList(), null), null).note)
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
  fun `a file's counts are written by its kind`() {
    assertEquals("+38 −4", changeTag(change("a", 38, 4)))
    assertEquals("new +11", changeTag(change("a", 11, 0, ChangeKind.ADDED)))
    assertEquals("deleted", changeTag(change("a", 0, 9, ChangeKind.DELETED)))
    assertEquals("binary", changeTag(change("a", 0, 0, binary = true)))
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
    val controller = RightPanelController()
    controller.choose("A") { it.copy(scope = ChangeScope.UNCOMMITTED, selected = "a.kt") }
    controller.showFile("A", "src/b.kt", null)
    assertEquals(ChangesChoice(ChangeScope.SINCE_START, "src/b.kt"), controller.choiceOf("A"))
    assertEquals(RightTab.CHANGES, controller.tabOf("A"))
    // A path that is refused keeps the selection and says why.
    controller.showFile("A", null, "/etc/passwd is not inside the thread's folder, so it is not shown.")
    assertEquals(ChangesChoice(ChangeScope.SINCE_START, "src/b.kt", "/etc/passwd is not inside the thread's folder, so it is not shown."), controller.choiceOf("A"))
    assertEquals("/etc/passwd is not inside the thread's folder, so it is not shown.", changesTabState(ChangeScope.SINCE_START, three, "src/share/ShareLink.kt", controller.choiceOf("A").notice).note)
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
}
