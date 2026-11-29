package j3.repos

import j3.threads.J3Thread
import j3.threads.ThreadState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PlaceTest {
  private fun thread(id: String, project: String, worktree: String? = null, state: ThreadState = ThreadState.IDLE) =
    J3Thread(id, "T", project, "replay", null, state, null, 0, 0, worktreePath = worktree, branch = worktree?.let { "j3/paste-fix" })

  private val j3 = Repo("/p/j3", "/p/j3", "j3", RepoKind.SELF)
  private val backend = Repo("/p/sintick/backend", "/p/sintick", "backend", RepoKind.SIBLING)
  private val web = Repo("/p/sintick/web", "/p/sintick", "web", RepoKind.SIBLING)
  private val proto = Repo("/p/sintick/backend/libs/proto", "/p/sintick", "backend/libs/proto", RepoKind.SUBMODULE, parent = backend.root)
  private val later = Repo("/p/sintick/backend/libs/later", "/p/sintick", "backend/libs/later", RepoKind.SUBMODULE, parent = backend.root, initialised = false)
  private val repos = mapOf("/p/j3" to listOf(j3), "/p/sintick" to listOf(backend, proto, later, web))
  private val tree = Repo("/w/paste-fix", "/p/j3", "j3", RepoKind.SELF)
  private val treeSub = Repo("/w/paste-fix/libs/x", "/p/j3", "libs/x", RepoKind.SUBMODULE, parent = "/w/paste-fix")

  @Test
  fun `the thread in front is the place, before the project filter`() {
    val front = thread("a", "/p/j3")
    assertEquals(Place.Thread("a", "/p/j3", "/p/j3", listOf(j3)), placeOf(front, "/p/sintick", repos, emptyMap()))
  }

  @Test
  fun `with no thread in front the project of the filter is the place, and with neither all projects are`() {
    assertEquals(Place.Project("/p/sintick", listOf(backend, proto, later, web)), placeOf(null, "/p/sintick", repos, emptyMap()))
    assertEquals(Place.All(listOf(j3, backend, proto, later, web)), placeOf(null, null, repos, emptyMap()))
    // A filter that is no project, such as the one for threads with no project, has no repositories.
    assertEquals(Place.Project("no project", emptyList()), placeOf(null, "no project", repos, emptyMap()))
  }

  @Test
  fun `a thread in a worktree has the worktree and its submodules as its repositories`() {
    val front = thread("a", "/p/j3", worktree = "/w/paste-fix")
    assertEquals(Place.Thread("a", "/p/j3", "/w/paste-fix", listOf(tree, treeSub)), placeOf(front, null, repos, mapOf("a" to listOf(tree, treeSub))))
    // Before the worktree was read, it is its one repository.
    assertEquals(Place.Thread("a", "/p/j3", "/w/paste-fix", listOf(tree)), placeOf(front, null, repos, emptyMap()))
  }

  @Test
  fun `a thread in the project folder has the repositories of the project`() {
    val front = thread("a", "/p/sintick")
    assertEquals(Place.Thread("a", "/p/sintick", "/p/sintick", listOf(backend, proto, later, web)), placeOf(front, null, repos, emptyMap()))
  }

  @Test
  fun `a thread whose worktree is not attached, settled or with its folder gone, has the repositories of its project`() {
    val settled = thread("a", "/p/j3", worktree = "/w/paste-fix", state = ThreadState.SETTLED)
    assertEquals(Place.Thread("a", "/p/j3", "/w/paste-fix", listOf(j3)), placeOf(settled, null, repos, mapOf("a" to listOf(tree))))
    val gone = thread("a", "/p/j3", worktree = "/w/paste-fix")
    assertEquals(Place.Thread("a", "/p/j3", "/w/paste-fix", listOf(j3)), placeOf(gone, null, repos, mapOf("a" to listOf(tree)), attached = setOf("/p/j3")))
    assertEquals(Place.Thread("a", "/p/j3", "/w/paste-fix", listOf(tree)), placeOf(gone, null, repos, mapOf("a" to listOf(tree)), attached = setOf("/p/j3", "/w/paste-fix")))
  }

  @Test
  fun `a thread with no project has no repositories`() {
    assertEquals(Place.Thread("a", null, "/s/x", emptyList()), placeOf(thread("a", "/s/x"), "/p/j3", repos, emptyMap(), scratch = true))
  }

  @Test
  fun `the title says the project and the branch of a thread in its own repository`() {
    assertEquals("j3 · j3/paste-fix", placeTitle(Place.Thread("a", "/p/j3", "/w/paste-fix", listOf(tree, treeSub)), "j3/paste-fix"))
    assertEquals("j3 · main", placeTitle(Place.Thread("a", "/p/j3", "/p/j3", listOf(j3)), "main"))
    // The branch is not known: the project alone.
    assertEquals("j3", placeTitle(Place.Thread("a", "/p/j3", "/p/j3", listOf(j3)), null))
  }

  @Test
  fun `the title counts the repositories of a project of several, and of a thread in its folder`() {
    assertEquals("sintick · 3 repositories", placeTitle(Place.Project("/p/sintick", listOf(backend, proto, later, web)), null))
    assertEquals("sintick · 3 repositories", placeTitle(Place.Thread("a", "/p/sintick", "/p/sintick", listOf(backend, proto, later, web)), "main"))
    assertEquals("j3 · main", placeTitle(Place.Project("/p/j3", listOf(j3)), "main"))
    assertEquals("j3", placeTitle(Place.Project("/p/j3", listOf(j3)), null))
    assertEquals("plain · no repository", placeTitle(Place.Project("/p/plain", emptyList()), null))
  }

  @Test
  fun `the title of a thread whose repository is gone counts the repositories of its project`() {
    assertEquals("j3 · 1 repository", placeTitle(Place.Thread("a", "/p/j3", "/w/paste-fix", listOf(j3)), "j3/paste-fix"))
  }

  @Test
  fun `the title of everything, and of a thread with no project`() {
    assertEquals("All projects", placeTitle(Place.All(listOf(j3, backend)), null))
    assertEquals("No project", placeTitle(Place.Thread("a", null, "/s/x", emptyList()), null))
  }
}
