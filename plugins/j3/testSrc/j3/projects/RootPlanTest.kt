package j3.projects

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RootPlanTest {
  private fun plan(wanted: List<String>, attached: List<String>, missing: Set<String> = emptySet(), notGit: Set<String> = emptySet()) =
    rootPlan(wanted, attached, exists = { it !in missing }, isGitRepo = { it !in notGit })

  @Test
  fun `a wanted repository that is not attached is attached`() {
    assertEquals(RootPlan(attach = listOf("/a"), detach = emptyList()), plan(wanted = listOf("/a"), attached = emptyList()))
  }

  @Test
  fun `a wanted folder that is not a git repository is left alone`() {
    assertEquals(RootPlan(emptyList(), emptyList()), plan(wanted = listOf("/a"), attached = emptyList(), notGit = setOf("/a")))
  }

  @Test
  fun `a wanted folder that does not exist is not attached`() {
    assertEquals(RootPlan(emptyList(), emptyList()), plan(wanted = listOf("/a"), attached = emptyList(), missing = setOf("/a")))
  }

  @Test
  fun `an attached folder that no longer exists is detached`() {
    assertEquals(RootPlan(emptyList(), listOf("/a")), plan(wanted = listOf("/a"), attached = listOf("/a"), missing = setOf("/a")))
  }

  @Test
  fun `an attached folder nobody wants any more is detached`() {
    assertEquals(RootPlan(emptyList(), listOf("/b")), plan(wanted = listOf("/a"), attached = listOf("/a", "/b")))
  }

  @Test
  fun `nothing changes when attached already matches wanted`() {
    assertEquals(RootPlan(emptyList(), emptyList()), plan(wanted = listOf("/a", "/b"), attached = listOf("/b", "/a")))
  }

  private fun thread(id: String, state: j3.threads.ThreadState, worktree: String?) =
    j3.threads.J3Thread(id, "T", "/x/repo", "replay", null, state, null, 0, 0, worktreePath = worktree)

  @Test
  fun `a working or idle thread's worktree is wanted`() {
    val threads = listOf(thread("a", j3.threads.ThreadState.IDLE, "/w/a"), thread("b", j3.threads.ThreadState.WORKING, "/w/b"),
                         thread("c", j3.threads.ThreadState.WAITING, "/w/c"))
    assertEquals(listOf("/x/repo", "/w/a", "/w/b", "/w/c"), wantedRoots(listOf("/x/repo"), threads))
  }

  @Test
  fun `a settled thread's worktree is not wanted`() {
    assertEquals(listOf("/x/repo"), wantedRoots(listOf("/x/repo"), listOf(thread("a", j3.threads.ThreadState.SETTLED, "/w/a"))))
  }

  @Test
  fun `a thread without a worktree adds nothing`() {
    assertEquals(listOf("/x/repo"), wantedRoots(listOf("/x/repo"), listOf(thread("a", j3.threads.ThreadState.IDLE, null))))
  }

  @Test
  fun `the same worktree is listed once`() {
    val threads = listOf(thread("a", j3.threads.ThreadState.IDLE, "/w/a"), thread("b", j3.threads.ThreadState.IDLE, "/w/a/"))
    assertEquals(listOf("/x/repo", "/w/a"), wantedRoots(listOf("/x/repo", "/x/repo/"), threads))
  }

  @Test
  fun `scratch folders are never wanted as git roots`() = j3.withTempHome { home ->
    val scratch = home.resolve("scratch/2026-11-26-abc").toString()
    assertEquals(listOf("/x/repo"), wantedRoots(listOf("/x/repo", scratch), emptyList()))
  }

  @Test
  fun `a trailing slash does not make a second root`() {
    assertEquals(RootPlan(emptyList(), emptyList()), plan(wanted = listOf("/a/"), attached = listOf("/a")))
  }
}
