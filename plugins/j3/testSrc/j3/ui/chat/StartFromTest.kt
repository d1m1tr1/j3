package j3.ui.chat

import j3.threads.J3Thread
import j3.threads.ThreadState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class StartFromTest {
  private fun thread(id: String, project: String = "/code/app", updated: Long = 1, title: String = "New thread", branch: String? = null) =
    J3Thread(id, title, project, "claude", null, ThreadState.IDLE, null, 1, updated, branch = branch)

  @Test
  fun `the thread to continue is the one of the same project that was updated last, never itself, never one without a message`() {
    val self = thread("self", updated = 99)
    val old = thread("old", updated = 5)
    val newest = thread("newest", updated = 9)
    val empty = thread("empty", updated = 50)
    val elsewhere = thread("elsewhere", project = "/code/site", updated = 70)
    val all = listOf(old, self, empty, newest, elsewhere)
    val said = setOf("old", "newest", "elsewhere", "self")
    assertEquals(newest, continueCandidate(all, self, { it in said }, scratch = false))
    // The same folder, written with a slash at its end.
    assertEquals(newest, continueCandidate(all, self.copy(projectPath = "/code/app/"), { it in said }, scratch = false))
    assertNull(continueCandidate(listOf(self, empty, elsewhere), self, { it in said }, scratch = false))
    assertNull(continueCandidate(listOf(self), self, { true }, scratch = false))
    // A thread without a project continues none.
    assertNull(continueCandidate(all, self, { it in said }, scratch = true))
  }

  @Test
  fun `the card names the thread, and the branch only while the repository has it`() {
    val source = thread("s", title = "Fix paste into composer", branch = "j3/paste-fix")
    assertEquals(StartCard("Continue “Fix paste into composer”", "Hands over the conversation and the branch j3/paste-fix", chosen = false), continueCard(source, branchThere = true, chosen = false))
    assertEquals(StartCard("Continue “Fix paste into composer”", "Hands over the conversation", chosen = true), continueCard(source, branchThere = false, chosen = true))
    assertEquals(StartCard("Continue “Notes”", "Hands over the conversation", chosen = false), continueCard(thread("n", title = "Notes"), branchThere = true, chosen = false))
  }
}
