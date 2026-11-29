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

  private fun repo(root: String, project: String, kind: j3.repos.RepoKind, parent: String? = null, initialised: Boolean = true) =
    j3.repos.Repo(root, project, root.removePrefix(project).trim('/').ifEmpty { project.substringAfterLast('/') }, kind, parent, initialised)

  private val self = mapOf("/x/repo" to listOf(repo("/x/repo", "/x/repo", j3.repos.RepoKind.SELF)))
  private val idle = j3.threads.ThreadState.IDLE

  @Test
  fun `the worktree of a thread whose tab is open is wanted, whatever the thread does`() {
    val threads = listOf(thread("a", idle, "/w/a"), thread("b", j3.threads.ThreadState.WORKING, "/w/b"), thread("c", j3.threads.ThreadState.WAITING, "/w/c"))
    assertEquals(listOf("/x/repo", "/w/a", "/w/b", "/w/c"), wantedRoots(listOf("/x/repo"), threads, self, open = setOf("a", "b", "c")))
  }

  @Test
  fun `the worktree of a thread whose tab is closed is not wanted`() {
    val threads = listOf(thread("a", idle, "/w/a"), thread("b", j3.threads.ThreadState.WORKING, "/w/b"))
    assertEquals(listOf("/x/repo", "/w/b"), wantedRoots(listOf("/x/repo"), threads, self, open = setOf("b")))
    assertEquals(listOf("/x/repo"), wantedRoots(listOf("/x/repo"), threads, self, open = emptySet()))
  }

  @Test
  fun `a settled thread's worktree is never wanted, also while its tab is open`() {
    assertEquals(listOf("/x/repo"), wantedRoots(listOf("/x/repo"), listOf(thread("a", j3.threads.ThreadState.SETTLED, "/w/a")), self, open = setOf("a")))
  }

  @Test
  fun `a thread without a worktree adds nothing`() {
    assertEquals(listOf("/x/repo"), wantedRoots(listOf("/x/repo"), listOf(thread("a", idle, null)), self, open = setOf("a")))
  }

  @Test
  fun `the same worktree is listed once`() {
    val threads = listOf(thread("a", idle, "/w/a"), thread("b", idle, "/w/a/"))
    assertEquals(listOf("/x/repo", "/w/a"), wantedRoots(listOf("/x/repo", "/x/repo/"), threads, self, open = setOf("a", "b")))
  }

  @Test
  fun `scratch folders are never wanted as git roots`() = j3.withTempHome { home ->
    val scratch = home.resolve("scratch/2026-11-26-abc").toString()
    assertEquals(listOf("/x/repo"), wantedRoots(listOf("/x/repo", scratch), emptyList(), self, open = emptySet()))
  }

  @Test
  fun `a project folder of several repositories attaches each repository, and not the bare folder`() {
    val many = mapOf("/p/s" to listOf(repo("/p/s/backend", "/p/s", j3.repos.RepoKind.SIBLING), repo("/p/s/web", "/p/s", j3.repos.RepoKind.SIBLING)))
    assertEquals(listOf("/p/s/backend", "/p/s/web"), wantedRoots(listOf("/p/s"), emptyList(), many, open = emptySet()))
    // A project folder that is a repository itself and holds another: both.
    val nested = mapOf("/p/j3" to listOf(repo("/p/j3", "/p/j3", j3.repos.RepoKind.SELF), repo("/p/j3/platform", "/p/j3", j3.repos.RepoKind.SIBLING)))
    assertEquals(listOf("/p/j3", "/p/j3/platform"), wantedRoots(listOf("/p/j3"), emptyList(), nested, open = emptySet()))
    // A project where no repository was found attaches nothing.
    assertEquals(emptyList<String>(), wantedRoots(listOf("/p/plain"), emptyList(), mapOf("/p/plain" to emptyList()), open = emptySet()))
  }

  @Test
  fun `a submodule is wanted when it is initialised, and not when it is not`() {
    val backend = repo("/p/s/backend", "/p/s", j3.repos.RepoKind.SIBLING)
    val repos = mapOf("/p/s" to listOf(
      backend, repo("/p/s/backend/libs/proto", "/p/s", j3.repos.RepoKind.SUBMODULE, parent = backend.root),
      repo("/p/s/backend/libs/later", "/p/s", j3.repos.RepoKind.SUBMODULE, parent = backend.root, initialised = false),
    ))
    assertEquals(listOf("/p/s/backend", "/p/s/backend/libs/proto"), wantedRoots(listOf("/p/s"), emptyList(), repos, open = emptySet()))
  }

  @Test
  fun `the initialised submodules of the worktree of an open thread are wanted with it`() {
    val threads = listOf(thread("a", idle, "/w/a"), thread("b", idle, "/w/b"))
    val inWorktrees = mapOf(
      "a" to listOf(repo("/w/a", "/x/repo", j3.repos.RepoKind.SELF), repo("/w/a/libs/proto", "/x/repo", j3.repos.RepoKind.SUBMODULE, parent = "/w/a"),
                    repo("/w/a/libs/later", "/x/repo", j3.repos.RepoKind.SUBMODULE, parent = "/w/a", initialised = false)),
      "b" to listOf(repo("/w/b", "/x/repo", j3.repos.RepoKind.SELF), repo("/w/b/libs/proto", "/x/repo", j3.repos.RepoKind.SUBMODULE, parent = "/w/b")),
    )
    assertEquals(listOf("/x/repo", "/w/a", "/w/a/libs/proto"), wantedRoots(listOf("/x/repo"), threads, self, open = setOf("a"), worktreeRepos = inWorktrees))
  }

  @Test
  fun `a project that was not scanned yet is wanted as its own folder`() {
    assertEquals(listOf("/x/new"), wantedRoots(listOf("/x/new"), emptyList(), emptyMap(), open = emptySet()))
  }

  @Test
  fun `a trailing slash does not make a second root`() {
    assertEquals(RootPlan(emptyList(), emptyList()), plan(wanted = listOf("/a/"), attached = listOf("/a")))
  }
}
