package j3.ui.panel

import j3.threads.J3Thread
import j3.threads.ThreadState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** The Snapshots section of the Details tab. */
class SnapshotsTest {
  private val now = 10_000_000L
  private fun thread(worktree: String? = "/w/tree", state: ThreadState = ThreadState.IDLE) =
    J3Thread("id", "title", "/p/project", "replay", null, state, null, 0, 0, worktreePath = worktree, baseCommit = "abc1234")
  private fun facts(index: Int, label: String, secondsAgo: Long, changed: Int?) = SnapshotFacts(index, label, now - secondsAgo * 1000, changed)
  private val three = listOf(facts(0, "before turn 1", 58 * 60, null), facts(1, "after turn 1", 31 * 60, 2), facts(2, "after turn 2", 20, 1))
  private fun section(thread: J3Thread = thread(), snapshots: List<SnapshotFacts>? = three, scratch: Boolean = false, repository: Boolean = true) =
    snapshotsSection(thread, snapshots, now, scratch, repository)

  @Test
  fun `the newest is first, each with its age and the files that changed up to it`() {
    val section = section()!!
    assertEquals(listOf(SnapshotRow(2, "After turn 2", "now · 1 file"), SnapshotRow(1, "After turn 1", "31m · 2 files"), SnapshotRow(0, "Before the first message", "58m")), section.rows.map { it.copy(label = "", age = "") })
    assertEquals(0, section.older)
    assertNull(section.note)
    assertNull(section.whyNotCompare)
    assertNull(section.whyNotRestore)
    assertEquals("3h", section(snapshots = listOf(facts(4, "before restore", 3 * 3600 + 5, 0)))!!.rows.single().detail)
    assertEquals(SnapshotRow(5, "Before going back", "2d · 7 files"), section(snapshots = listOf(facts(5, "before going back", 2 * 86_400 + 5, 7)))!!.rows.single().copy(label = "", age = ""))
  }

  @Test
  fun `only the newest are listed, and the rest are counted`() {
    val many = (0 until 20).map { facts(it, "after turn $it", 100L * (20 - it), 1) }
    val section = section(snapshots = many)!!
    assertEquals((19 downTo 12).toList(), section.rows.map { it.index })
    assertEquals(12, section.older)
  }

  @Test
  fun `nothing is offered while a turn runs, and no restore for a thread in the project folder itself`() {
    for (state in listOf(ThreadState.WORKING, ThreadState.WAITING)) {
      val running = section(thread(state = state))!!
      assertEquals("Not while a turn runs.", running.whyNotCompare)
      assertEquals("Not while a turn runs.", running.whyNotRestore)
      assertEquals(3, running.rows.size)
    }
    val inProject = section(thread(worktree = null))!!
    assertNull(inProject.whyNotCompare)
    assertEquals("Restoring is only for threads that work in their own worktree.", inProject.whyNotRestore)
  }

  @Test
  fun `a thread without snapshots says why, and one that is not read yet has no section`() {
    assertEquals(SnapshotsSection(emptyList(), note = "Not for a thread without a project: it has no snapshots."), section(scratch = true, snapshots = null))
    assertEquals(SnapshotsSection(emptyList(), note = "This thread's folder is not a git repository, so it has no snapshots."), section(snapshots = emptyList(), repository = false))
    assertEquals(SnapshotsSection(emptyList(), note = "A snapshot of the folder is taken before the first message and when a turn ends."), section(snapshots = emptyList()))
    assertNull(section(snapshots = null))
  }

  @Test
  fun `the actions are for the snapshot that was picked while it is listed, the newest otherwise`() {
    val section = section()!!
    assertEquals(2, selectedSnapshot(section, null))
    assertEquals(1, selectedSnapshot(section, 1))
    assertEquals(2, selectedSnapshot(section, 9))
    assertNull(selectedSnapshot(section(snapshots = emptyList())!!, 1))
  }

  @Test
  fun `the question before a restore names the number of files and says what does not go back`() {
    assertEquals(
      "4 files return to how they were at “After turn 1”. The folder as it is now is kept as a snapshot first, so this can be taken back. " +
      "Only files in the thread's folder change: nothing the agent ran, committed or pushed is undone, and the conversation stays as it is.",
      restoreQuestion("After turn 1", 4))
    assertEquals(true, restoreQuestion("After turn 1", 1)!!.startsWith("1 file returns to how it was at “After turn 1”."))
    assertNull(restoreQuestion("After turn 1", 0))
  }

  @Test
  fun `a file that is on one side only has an empty other side, and one that cannot be read is not shown as empty`() {
    val text = j3.checkpoints.SnapshotText.Text("one\n")
    assertEquals("one\n" to "two\n", comparedSides(text, j3.checkpoints.SnapshotText.Text("two\n")))
    assertEquals("" to "one\n", comparedSides(j3.checkpoints.SnapshotText.Missing, text))
    assertEquals("one\n" to "", comparedSides(text, j3.checkpoints.SnapshotText.Missing))
    assertNull(comparedSides(j3.checkpoints.SnapshotText.Unreadable, text))
    assertNull(comparedSides(text, j3.checkpoints.SnapshotText.Unreadable))
  }
}
