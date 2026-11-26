package j3.ui

import j3.threads.J3Thread
import j3.threads.ThreadState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ThreadsPanelStateTest {
  private fun thread(id: String, project: String, state: ThreadState, updatedAt: Long = 0) =
    J3Thread(id, "Title $id", project, "replay", null, state, null, 0, updatedAt)

  @Test
  fun `threads are grouped working first, then by project, then settled`() {
    val state = threadsPanelState(listOf(
      thread("A", "/x/alpha", ThreadState.WORKING),
      thread("B", "/x/alpha", ThreadState.IDLE),
      thread("C", "/x/beta", ThreadState.IDLE),
      thread("D", "/x/beta", ThreadState.SETTLED),
      thread("E", "/x/beta", ThreadState.WAITING),
    ))
    assertEquals(listOf("Working", "alpha", "beta", "Settled"), state.groups.map { it.title })
    assertEquals(listOf("A", "E"), state.groups[0].rows.map { it.threadId })
    assertEquals(listOf("Working", "Waiting"), state.groups[0].rows.map { it.state })
    assertEquals(listOf("B"), state.groups[1].rows.map { it.threadId })
    assertEquals(listOf("D"), state.groups[3].rows.map { it.threadId })
    assertEquals("Settled", state.groups[3].rows.single().state)
    assertEquals("", state.groups[1].rows.single().state)
  }

  @Test
  fun `rows show the title and the agent's name`() {
    val row = threadsPanelState(listOf(thread("A", "/x/alpha", ThreadState.IDLE))).groups.single().rows.single()
    assertEquals("Title A", row.title)
    assertEquals("Replay", row.subtitle)
  }

  @Test
  fun `working rows say which project they belong to`() {
    val row = threadsPanelState(listOf(thread("A", "/x/alpha", ThreadState.WORKING))).groups.single().rows.single()
    assertEquals("alpha · Replay", row.subtitle)
  }

  @Test
  fun `threads without a project are grouped as scratch after the projects`() = j3.withTempHome { home ->
    val scratch = home.resolve("scratch/2026-11-26-abc").toString()
    val state = threadsPanelState(listOf(
      thread("S", scratch, ThreadState.IDLE),
      thread("W", scratch, ThreadState.WORKING),
      thread("B", "/x/beta", ThreadState.IDLE),
      thread("D", scratch, ThreadState.SETTLED),
    ))
    assertEquals(listOf("Working", "beta", "Scratch", "Settled"), state.groups.map { it.title })
    assertEquals(listOf("S"), state.groups[2].rows.map { it.threadId })
    // Where a row is not under its project's heading it says where it belongs; for a scratch thread that is "Scratch".
    assertEquals("Scratch · Replay", state.groups[0].rows.single().subtitle)
    assertEquals("Scratch · Replay", state.groups[3].rows.single().subtitle)
  }

  @Test
  fun `no threads gives no groups`() {
    assertTrue(threadsPanelState(emptyList()).groups.isEmpty())
  }
}
