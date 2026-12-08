package j3.ui.chat

import j3.threads.J3Thread
import j3.threads.ThreadState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ThreadTabRefreshTest {
  private fun thread(agent: String = "claude", state: ThreadState = ThreadState.IDLE) = J3Thread("t1", "Title", "/x/alpha", agent, null, state, "s", 0, 0)

  @Test
  fun `the mark of a thread follows its agent and its state`() {
    assertEquals("C", tabMarkOf(thread())?.letter)
    assertEquals(j3.ui.StateTone.GREEN, tabMarkOf(thread(state = ThreadState.WORKING))?.tone)
    assertNull(tabMarkOf(thread(agent = "")))
  }

  @Test
  fun `a limit that runs out with no change of the store takes the red dot off at the next look`() {
    val limited = thread().copy(outcome = j3.threads.TurnOutcome.LIMITED, finishedAt = 5, readAt = 0, limitedUntil = 1_000L)
    val before = TabLook("Title", tabMarkOf(limited, nowMs = 999_000L))
    val after = TabLook("Title", tabMarkOf(limited, nowMs = 1_001_000L))
    assertEquals(j3.ui.StateTone.RED, before.mark?.tone)
    assertNull(after.mark?.tone)
    val seen = HashMap<String, TabLook>()
    assertEquals(true, seen.changed("t1", before))
    assertEquals(true, seen.changed("t1", after))
    assertEquals(false, seen.changed("t1", TabLook("Title", tabMarkOf(limited, nowMs = 1_002_000L))))
  }

  @Test
  fun `a tab is refreshed when its title or its mark changed, and not otherwise`() {
    val seen = HashMap<String, TabLook>()
    val idle = TabLook("Title", tabMarkOf(thread()))
    assertEquals(true, seen.changed("t1", idle))
    assertEquals(false, seen.changed("t1", idle))
    assertEquals(false, seen.changed("t1", TabLook("Title", tabMarkOf(thread()))))
    assertEquals(true, seen.changed("t1", TabLook("Title", tabMarkOf(thread(state = ThreadState.WORKING)))))
    assertEquals(true, seen.changed("t1", TabLook("Other", tabMarkOf(thread(state = ThreadState.WORKING)))))
    assertEquals(true, seen.changed("t1", TabLook("Other", null)))
    assertEquals(false, seen.changed("t1", TabLook("Other", null)))
  }
}
