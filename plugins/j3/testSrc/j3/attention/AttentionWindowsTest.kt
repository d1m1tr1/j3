package j3.attention

import j3.settings.NotifySettings
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TurnOutcome
import j3.workspaces.Workspace
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Task 1b: attention is the app's, over every open window. */
class AttentionWindowsTest {
  private val now = 1_800_000_000_000L

  private fun failed(id: String) = J3Thread(id, "T $id", "/x/alpha", "replay", null, ThreadState.IDLE, null, 0, 0).copy(finishedAt = now, outcome = TurnOutcome.FAILED)

  @Test
  fun `a thread in front of either window is seen, for the badge and for a notification`() {
    val threads = listOf(failed("A"), failed("B"), failed("C"))
    // Window 1 shows A, window 2 shows B.
    assertEquals(1, badgeCount(threads, setOf("A", "B"), appActive = true, now))
    assertEquals(3, badgeCount(threads, setOf("A", "B"), appActive = false, now))
    assertEquals(3, badgeCount(threads, emptySet(), appActive = true, now))
    val settings = NotifySettings().copy(whileActive = false)
    val event = AttentionEvent("B", AttentionKind.FINISHED, "T B", "done")
    assertFalse(shouldNotify(event, setOf("A", "B"), appActive = true, settings))
    assertTrue(shouldNotify(event, setOf("A"), appActive = true, settings))
    assertTrue(shouldNotify(event, setOf("A", "B"), appActive = false, settings))
  }

  @Test
  fun `open thread goes to the front window that shows it, else the window used last that shows it, else a workspace`() {
    val home = Workspace("home", "Home", listOf("/x/alpha"), 50)
    val work = Workspace("work", "Work", listOf("/x/alpha", "/x/beta"), 90)
    val default = Workspace("default", "Default", emptyList(), 10)
    val all = listOf(default, home, work)
    val front = AttentionWindow("w1", front = true, lastUsed = 5, shows = true)
    val back = AttentionWindow("w2", front = false, lastUsed = 9, shows = true)
    val elsewhere = AttentionWindow("w3", front = false, lastUsed = 20, shows = false)
    assertEquals(OpenThreadIn.Window("w1"), openThreadIn(listOf(back, front, elsewhere), "/x/alpha", all))
    // Only a window behind shows it: the one used last of those.
    assertEquals(OpenThreadIn.Window("w2"), openThreadIn(listOf(front.copy(shows = false), back, back.copy(key = "w4", lastUsed = 3), elsewhere), "/x/alpha", all))
    // No open window shows it: the workspace used last that shows it.
    assertEquals(OpenThreadIn.Workspace("work"), openThreadIn(listOf(elsewhere), "/x/alpha", all))
    assertEquals(OpenThreadIn.Workspace("work"), openThreadIn(emptyList(), "/x/beta", all))
    // A project in no workspace: Default.
    assertEquals(OpenThreadIn.Workspace("default"), openThreadIn(emptyList(), "/x/gamma", all))
    // A thread with no project shows in every workspace: the one used last.
    assertEquals(OpenThreadIn.Workspace("work"), openThreadIn(emptyList(), null, all))
  }
}
