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

  @Test
  fun `a trailing slash does not make a second root`() {
    assertEquals(RootPlan(emptyList(), emptyList()), plan(wanted = listOf("/a/"), attached = listOf("/a")))
  }
}
