package j3.repos

import j3.threads.J3Thread
import j3.threads.ThreadState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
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
  fun `the chooser wins over a thread of another project - the place is the chosen project, whatever tab is in front`() {
    // A thread of j3 in front, the chooser on sintick: Files, Git log, Details, Terminal's + and the empty state of Changes are about sintick.
    val front = thread("a", "/p/j3")
    assertEquals(Place.Project("/p/sintick", listOf(backend, proto, later, web)), placeOf(front, "/p/sintick", repos, emptyMap()))
    assertFalse(frontIsPlace(ThreadRef("a", "/p/j3"), "/p/sintick"))
    // In a worktree too, and a thread with no project while a project is chosen.
    assertEquals(Place.Project("/p/sintick", listOf(backend, proto, later, web)), placeOf(thread("a", "/p/j3", worktree = "/w/paste-fix"), "/p/sintick", repos, emptyMap()))
    assertEquals(Place.Project("/p/j3", listOf(j3)), placeOf(thread("a", "/s/x"), "/p/j3", repos, emptyMap(), scratch = true))
    assertFalse(frontIsPlace(ThreadRef("a", NO_PROJECT_FILTER), "/p/j3"))
  }

  @Test
  fun `the thread in front is the place when no project is chosen, and when it belongs to the chosen one`() {
    val front = thread("a", "/p/j3")
    assertEquals(Place.Thread("a", "/p/j3", "/p/j3", listOf(j3)), placeOf(front, null, repos, emptyMap()))
    assertEquals(Place.Thread("a", "/p/j3", "/p/j3", listOf(j3)), placeOf(front, "/p/j3", repos, emptyMap()))
    // The folder of the thread written with a slash at its end is the same project.
    assertEquals(Place.Thread("a", "/p/j3/", "/p/j3/", emptyList()), placeOf(thread("a", "/p/j3/"), "/p/j3", repos, emptyMap()))
    assertTrue(frontIsPlace(ThreadRef("a", "/p/j3"), null))
    assertTrue(frontIsPlace(ThreadRef("a", "/p/j3"), "/p/j3"))
    assertFalse(frontIsPlace(null, null))
    // A thread with no project, with the chooser on the threads with no project.
    assertEquals(Place.Thread("a", null, "/s/x", emptyList()), placeOf(thread("a", "/s/x"), NO_PROJECT_FILTER, repos, emptyMap(), scratch = true))
    assertEquals(NO_PROJECT_FILTER, projectKeyOf("/s/x", scratch = true))
    assertEquals("/p/j3", projectKeyOf("/p/j3/", scratch = false))
  }

  @Test
  fun `choosing a project brings its most recently used open thread to the front, and then the place is that thread`() {
    val open = listOf(ThreadRef("a", "/p/j3"), ThreadRef("b1", "/p/sintick"), ThreadRef("b2", "/p/sintick"))
    assertEquals("b1", afterFilterChange("/p/sintick", open, front = "a"))
    val place = placeOf(thread("b1", "/p/sintick"), "/p/sintick", repos, emptyMap())
    assertEquals(Place.Thread("b1", "/p/sintick", "/p/sintick", listOf(backend, proto, later, web)), place)
    // A thread of the chosen project is in front already: nothing moves, also when another one of it was used later.
    assertNull(afterFilterChange("/p/sintick", open, front = "b2"))
    // The project has no open thread: the front tab stays, and the windows show the project.
    assertNull(afterFilterChange("/p/other", open, front = "a"))
    // No thread tab in front at all: the project's open thread still comes forward.
    assertEquals("b1", afterFilterChange("/p/sintick", open, front = null))
  }

  @Test
  fun `a choice made with a thread in front is not taken back when the news of that thread comes late`() {
    val a = ThreadRef("a", "/p/j3")
    // The tab of a came to the front, and the user chose another project before that was looked at: the choice stays.
    assertFalse(chooserFollows(a, last = null, frontAtChoice = "a"))
    assertFalse(chooserFollows(a, last = ThreadRef("c", "/p/x"), frontAtChoice = "a"))
    // A tab that comes to the front after the choice moves the chooser.
    assertTrue(chooserFollows(a, last = ThreadRef("c", "/p/x"), frontAtChoice = "c"))
    assertTrue(chooserFollows(a, last = null, frontAtChoice = null))
    // The thread in front got another project: the chooser follows, whenever the choice was made.
    assertTrue(chooserFollows(ThreadRef("a", "/p/sintick"), last = a, frontAtChoice = "a"))
    // Nothing new in front: nothing to follow.
    assertFalse(chooserFollows(a, last = a, frontAtChoice = null))
  }

  @Test
  fun `an action acts on the thread of the windows only while that was worked out for the tab and the chooser as they are`() {
    assertEquals("a", actionThread("a", "a" to null, tab = "a", filter = null))
    // The tab changed a moment ago: not the thread before, and not the new one before it is worked out.
    assertNull(actionThread("a", "a" to null, tab = "b", filter = null))
    // The chooser changed a moment ago.
    assertNull(actionThread("a", "a" to null, tab = "a", filter = "/p/sintick"))
    assertNull(actionThread(null, "a" to "/p/sintick", tab = "a", filter = "/p/sintick"))
    assertNull(actionThread("a", null, tab = "a", filter = null))
  }

  @Test
  fun `All projects moves no tab, and the thread in front is the place again`() {
    val open = listOf(ThreadRef("a", "/p/j3"), ThreadRef("b1", "/p/sintick"))
    assertNull(afterFilterChange(null, open, front = "a"))
    assertEquals(Place.Thread("a", "/p/j3", "/p/j3", listOf(j3)), placeOf(thread("a", "/p/j3"), null, repos, emptyMap()))
  }

  @Test
  fun `a tab of another project that comes to the front moves the chooser to its project, and All projects stays`() {
    assertEquals("/p/j3", filterAfterFront(ThreadRef("a", "/p/j3"), "/p/sintick"))
    assertEquals("/p/j3", filterAfterFront(ThreadRef("a", "/p/j3"), "/p/j3"))
    assertNull(filterAfterFront(ThreadRef("a", "/p/j3"), null))
    // A thread with no project moves the chooser to the threads with no project.
    assertEquals(NO_PROJECT_FILTER, filterAfterFront(ThreadRef("s", NO_PROJECT_FILTER), "/p/j3"))
    // A tab that is no thread's leaves the chooser as it is.
    assertEquals("/p/sintick", filterAfterFront(null, "/p/sintick"))
    // After the move the header and the chooser agree: the thread is the place.
    val moved = filterAfterFront(ThreadRef("a", "/p/j3"), "/p/sintick")
    assertTrue(frontIsPlace(ThreadRef("a", "/p/j3"), moved))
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
    assertEquals(Place.Thread("a", null, "/s/x", emptyList()), placeOf(thread("a", "/s/x"), null, repos, emptyMap(), scratch = true))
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
    // The submodule that is not initialised is counted, as Details counts it.
    assertEquals("sintick · 4 repositories", placeTitle(Place.Project("/p/sintick", listOf(backend, proto, later, web)), null))
    assertEquals("sintick · 4 repositories", placeTitle(Place.Thread("a", "/p/sintick", "/p/sintick", listOf(backend, proto, later, web)), "main"))
    assertEquals(4, repoCount(listOf(backend, proto, later, web)))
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
