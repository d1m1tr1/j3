package j3.projects

import j3.projects.Tone.GOES
import j3.projects.Tone.STAYS
import j3.threads.J3Thread
import j3.threads.ThreadState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Issue #10, Task 5: what a removal takes, what it leaves, and when it must wait (drawing frames 2 and 3). */
class RemovalWordsTest {
  private fun thread(id: String, project: String, state: ThreadState = ThreadState.IDLE, worktree: String? = null, background: Int = 0, title: String = "Title $id") =
    J3Thread(id, title, project, "replay", null, state, null, 0, 0, worktreePath = worktree, live = j3.threads.LiveCounts(subagents = background))

  @Test
  fun `a thread of the project that works or waits makes it busy`() {
    assertEquals(ProjectBusy(listOf("Fix the price feed"), "a", command = false),
                 projectBusy("/w/shop", listOf(thread("a", "/w/shop", ThreadState.WORKING, title = "Fix the price feed")), emptySet(), emptySet()))
    assertEquals(ProjectBusy(listOf("Title b"), "b", command = false),
                 projectBusy("/w/shop", listOf(thread("b", "/w/shop/", ThreadState.WAITING)), emptySet(), emptySet()))
  }

  @Test
  fun `removal and update warnings and the folder ask count a thread with a live command`() {
    val live = thread("d", "/w/shop").copy(live = j3.threads.LiveCounts(commands = 1))
    assertEquals(listOf("Title d"), projectBusy("/w/shop", listOf(live), emptySet(), emptySet())?.threads)
    assertEquals(true, j3.update.worksNow(live))
  }

  @Test
  fun `a settled thread with a subagent in the background makes it busy`() {
    assertEquals(listOf("Title c"), projectBusy("/w/shop", listOf(thread("c", "/w/shop", ThreadState.SETTLED, background = 1)), emptySet(), emptySet())?.threads)
  }

  @Test
  fun `a thread at work in a worktree of the project makes it busy, one of another folder of the same start does not`() {
    val inWorktree = thread("d", "/w/shop", ThreadState.WORKING, worktree = "/w/.wt/shop-d")
    assertEquals(listOf("Title d"), projectBusy("/w/shop", listOf(inWorktree), emptySet(), emptySet())?.threads)
    assertNull(projectBusy("/w/shop", listOf(thread("e", "/w/shop-2", ThreadState.WORKING)), emptySet(), emptySet()))
    assertNull(projectBusy("/w/shop", listOf(thread("f", "/w/shop")), emptySet(), emptySet()))
  }

  @Test
  fun `a command in a sub-folder or a terminal in a worktree of its threads makes it busy`() {
    assertEquals(ProjectBusy(emptyList(), null, command = true), projectBusy("/w/shop", emptyList(), setOf("/w/shop/web"), emptySet()))
    val idle = thread("g", "/w/shop", worktree = "/w/.wt/shop-g")
    assertEquals(ProjectBusy(emptyList(), null, command = true), projectBusy("/w/shop", listOf(idle), emptySet(), setOf("/w/.wt/shop-g")))
    assertNull(projectBusy("/w/shop", listOf(idle), setOf("/w/shop-2"), setOf("/w/other")))
  }

  @Test
  fun `the refusal names the first thread at work, says how many, or names a command`() {
    assertEquals(Triple("shop cannot be removed now", "1 thread is working in it: Fix the price feed. Stop it or let it finish first.", "Show thread"),
                 busyWords("shop", ProjectBusy(listOf("Fix the price feed"), "a", command = false)))
    assertEquals(Triple("shop cannot be removed now", "3 threads are working in it: Fix the price feed and 2 more. Stop them or let them finish first.", "Show thread"),
                 busyWords("shop", ProjectBusy(listOf("Fix the price feed", "B", "C"), "a", command = false)))
    assertEquals(Triple("shop cannot be removed now", "A command of j3 runs in it. Stop it or let it finish first.", "Show terminal"),
                 busyWords("shop", ProjectBusy(emptyList(), null, command = true)))
    assertEquals(Triple("shop cannot be removed now", "1 thread is working in it: Fix the price feed. A command of j3 runs in it too. Stop them or let them finish first.", "Show thread"),
                 busyWords("shop", ProjectBusy(listOf("Fix the price feed"), "a", command = true)))
  }

  @Test
  fun `the question of the drawing, word for word`() {
    val question = removalQuestion("shop", "/Users/me/work/shop", "/Users/me", threads = 12, worktrees = 2, cleanSettled = false, agentNames = listOf("Claude Code"))
    assertEquals("Remove shop from j3?", question.title)
    assertEquals("~/work/shop", question.folder)
    assertEquals(listOf(
      QuestionLine(GOES, "the project, from all workspaces and lists"),
      QuestionLine(GOES, "its 12 threads, out of sight"),
      QuestionLine(STAYS, "the folder and every file in it"),
      QuestionLine(STAYS, "the threads, in j3’s own data. They are back when you add the folder again"),
      QuestionLine(STAYS, "2 worktrees of its threads"),
      QuestionLine(STAYS, "what Claude Code keeps of this folder in its own history. j3 does not delete it."),
    ), question.lines)
  }

  @Test
  fun `the second question of the drawing, with the clean-up on and two agents`() {
    val question = removalQuestion("shop", "/Users/me/work/shop", "/Users/me", threads = 12, worktrees = 2, cleanSettled = true, agentNames = listOf("Claude Code", "Codex"))
    assertEquals(QuestionLine(STAYS, "2 worktrees of its threads, unless the clean-up of worktrees removes them"), question.lines[4])
    assertEquals(QuestionLine(STAYS, "what Claude Code and Codex keep of this folder in their own history. j3 does not delete it."), question.lines[5])
  }

  @Test
  fun `one thread, one worktree, no thread, no agent of a history of its own`() {
    val one = removalQuestion("shop", "/w/shop", "/Users/me", threads = 1, worktrees = 1, cleanSettled = true, agentNames = emptyList())
    assertEquals(listOf(
      QuestionLine(GOES, "the project, from all workspaces and lists"),
      QuestionLine(GOES, "its 1 thread, out of sight"),
      QuestionLine(STAYS, "the folder and every file in it"),
      QuestionLine(STAYS, "the thread, in j3’s own data. It is back when you add the folder again"),
      QuestionLine(STAYS, "1 worktree of its threads, unless the clean-up of worktrees removes it"),
    ), one.lines)
    // A folder outside the home is shown whole.
    assertEquals("/w/shop", one.folder)
    val none = removalQuestion("shop", "/w/shop", "/Users/me", threads = 0, worktrees = 0, cleanSettled = false, agentNames = emptyList())
    assertEquals(listOf(QuestionLine(GOES, "the project, from all workspaces and lists"), QuestionLine(STAYS, "the folder and every file in it")), none.lines)
  }

  @Test
  fun `names and folders are one line, cut at 80 characters`() {
    val question = removalQuestion("sh\nop", "/w/a\nb", "/Users/me", threads = 0, worktrees = 0, cleanSettled = false, agentNames = emptyList())
    assertEquals("Remove sh op from j3?", question.title)
    assertEquals("/w/a b", question.folder)
    val long = "n".repeat(100)
    assertEquals("Remove ${"n".repeat(79)}… from j3?", removalQuestion(long, "/w", "/h", 0, 0, false, emptyList()).title)
    assertEquals("${"n".repeat(79)}… cannot be removed now", busyWords(long, ProjectBusy(emptyList(), null, true)).first)
  }

  @Test
  fun `the agents named are those of its threads that keep a history of their own, in the catalogue's order`() {
    assertEquals(listOf("Claude Code", "Codex"), historyAgents(listOf("codex", "replay", "claude", "codex")))
    assertEquals(emptyList<String>(), historyAgents(listOf("replay", "my-agent")))
  }

  @Test
  fun `the line after a removal`() {
    assertEquals("Removed shop from j3. Its folder was not touched.", removedLine("shop"))
  }

  @Test
  fun `Codex on ee7475c61999 - a terminal above the folder does not hold it, a thread of another project inside it does`() {
    assertNull(projectBusy("/w/shop", emptyList(), setOf("/w"), setOf("/Users/me")))
    val foreign = thread("h", "/w/other", ThreadState.WORKING, worktree = "/w/shop/sub")
    assertEquals(listOf("Title h"), projectBusy("/w/shop", listOf(foreign), emptySet(), emptySet())?.threads)
    val ownIdle = thread("i", "/w/shop", worktree = "/w/.wt/shop-i")
    val inOwnWorktree = thread("j", "/w/other", ThreadState.WORKING, worktree = "/w/.wt/shop-i/x")
    assertEquals(listOf("Title j"), projectBusy("/w/shop", listOf(ownIdle, inOwnWorktree), emptySet(), emptySet())?.threads)
  }

  @Test
  fun `Codex on ee7475c61999 - a cut never splits a character of two code units`() {
    val name = "n".repeat(78) + "\uD83D\uDE00" + "more"
    val title = removalQuestion(name, "/w", "/h", 0, 0, false, emptyList()).title
    assertEquals("Remove ${"n".repeat(78)}\u2026 from j3?", title)
  }
}
