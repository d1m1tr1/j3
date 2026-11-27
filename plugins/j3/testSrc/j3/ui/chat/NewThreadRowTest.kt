package j3.ui.chat

import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.ui.ProjectChoice
import j3.ui.SCRATCH_PROJECT
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class NewThreadRowTest {
  private fun thread(project: String = "/code/app", agent: String = "claude", worktree: Boolean = false, base: String? = null, createdAt: Long = 1) =
    J3Thread("t", "New thread", project, agent, null, ThreadState.IDLE, null, createdAt, createdAt, wantsWorktree = worktree, baseBranch = base)

  private val switcher = listOf(ProjectChoice(null, "All projects", 3), ProjectChoice("/code/app", "app", 2), ProjectChoice("/code/site", "site", 0), ProjectChoice(SCRATCH_PROJECT, "Scratch", 1))
  private val agents = listOf("claude" to "Claude Code", "replay" to "Replay")

  private fun choices(thread: J3Thread, hasMessages: Boolean = false, isRepository: Boolean = true, branches: List<String> = listOf("main", "release"), scratch: Boolean = false) =
    newThreadChoices(thread, hasMessages, switcher, isRepository, branches, scratch, agents)

  @Test
  fun `the row offers the switcher's projects without All projects, and No project`() {
    val row = choices(thread())
    assertEquals(listOf("/code/app" to "app", "/code/site" to "site", SCRATCH_PROJECT to "No project"), row.projects.map { it.path to it.name })
    assertEquals("/code/app", row.project)
    assertEquals(agents, row.agents)
    assertEquals("claude", row.agentId)
    assertEquals(false, row.locked)
    // A project the switcher does not know yet is still on the list: it is the one the thread has.
    val other = choices(thread(project = "/code/other/"))
    assertEquals("/code/other", other.project)
    assertEquals(listOf("app", "other", "site", "No project"), other.projects.map { it.name })
  }

  @Test
  fun `a folder that is not a repository is not offered a worktree, whatever the thread says`() {
    val row = choices(thread(worktree = true, base = "release"), isRepository = false, branches = emptyList())
    assertEquals(false, row.canWorktree)
    assertEquals(false, row.worktree)
    assertEquals(emptyList<String>(), row.baseBranches)
    assertEquals(null, row.baseBranch)
  }

  @Test
  fun `a repository offers a worktree and, for one, the branch to start from`() {
    val checkout = choices(thread())
    assertEquals(true to false, checkout.canWorktree to checkout.worktree)
    assertEquals(null, checkout.baseBranch)
    val worktree = choices(thread(worktree = true, base = "release"))
    assertEquals(true to true, worktree.canWorktree to worktree.worktree)
    assertEquals(listOf("main", "release"), worktree.baseBranches)
    assertEquals("release", worktree.baseBranch)
    // A branch that is gone is not shown as chosen: the worktree starts from where the checkout is.
    assertEquals(null, choices(thread(worktree = true, base = "deleted")).baseBranch)
  }

  @Test
  fun `a thread without a project shows No project and no worktree`() {
    val row = choices(thread(project = "/home/.j3/scratch/2026-11-27-abc", worktree = true), scratch = true)
    assertEquals(SCRATCH_PROJECT, row.project)
    assertEquals(false, row.canWorktree)
    assertEquals(false, row.worktree)
    assertEquals(listOf("app", "site", "No project"), row.projects.map { it.name })
  }

  @Test
  fun `the row is locked once the thread has a message`() {
    assertEquals(true, choices(thread(), hasMessages = true).locked)
  }

  @Test
  fun `a locked row reads as one line`() {
    assertEquals("app · This checkout · Claude Code", lockedRowText(choices(thread(), hasMessages = true)))
    assertEquals("app · New worktree from release · Claude Code", lockedRowText(choices(thread(worktree = true, base = "release"), hasMessages = true)))
    assertEquals("app · New worktree · Claude Code", lockedRowText(choices(thread(worktree = true), hasMessages = true)))
    assertEquals("No project · Replay", lockedRowText(choices(thread(project = "/s/x", agent = "replay"), hasMessages = true, scratch = true)))
    assertEquals("app · Claude Code", lockedRowText(choices(thread(), hasMessages = true, isRepository = false)))
  }

  @Test
  fun `what New carries over is checked against the folder as it is now`() {
    val carried = NewThreadDefaults("/code/site", "replay", true, "release")
    assertEquals(carried, checkedDefaults(carried, isRepository = true, branches = listOf("main", "release")))
    // The branch is gone: a worktree still, from where the checkout is.
    assertEquals(carried.copy(baseBranch = null), checkedDefaults(carried, isRepository = true, branches = listOf("main")))
    // No longer a repository: no worktree, and no branch to start one from.
    assertEquals(NewThreadDefaults("/code/site", "replay", false, null), checkedDefaults(carried, isRepository = false, branches = emptyList()))
    assertEquals(NewThreadDefaults(null, "replay", false, null), checkedDefaults(carried.copy(project = null), isRepository = true, branches = listOf("release")))
  }

  @Test
  fun `New starts where the switcher is, else where the last thread was, else with no project`() {
    val last = thread(project = "/code/site", agent = "replay", worktree = true, base = "release", createdAt = 9)
    val older = thread(project = "/code/app", agent = "claude", createdAt = 3)
    val all = listOf(older, last)
    val known = setOf("claude", "replay")
    // The switcher's choice wins; the worktree choice belongs to the project it was made for.
    assertEquals(NewThreadDefaults("/code/app", "replay", false, null), newThreadDefaults(all, "/code/app", known, isScratch = { false }))
    assertEquals(NewThreadDefaults("/code/site", "replay", true, "release"), newThreadDefaults(all, null, known, isScratch = { false }))
    assertEquals(NewThreadDefaults("/code/site", "replay", true, "release"), newThreadDefaults(all, "/code/site/", known, isScratch = { false }))
    assertEquals(NewThreadDefaults(null, "replay", false, null), newThreadDefaults(all, SCRATCH_PROJECT, known, isScratch = { false }))
    // The last thread had no project: neither has this one, in a folder of its own.
    assertEquals(NewThreadDefaults(null, "replay", false, null), newThreadDefaults(all, null, known, isScratch = { it == "/code/site" }))
    assertEquals(NewThreadDefaults(null, "claude", false, null), newThreadDefaults(emptyList(), null, known, isScratch = { false }))
    // An agent that no longer exists is not carried over.
    assertEquals("claude", newThreadDefaults(all, null, setOf("claude"), isScratch = { false }).agentId)
  }
}
