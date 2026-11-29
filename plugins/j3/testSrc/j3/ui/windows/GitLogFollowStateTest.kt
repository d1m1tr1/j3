package j3.ui.windows

import j3.repos.Place
import j3.repos.Repo
import j3.repos.RepoKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class GitLogFollowStateTest {
  private val j3 = Repo("/p/j3", "/p/j3", "j3", RepoKind.SELF)
  private val backend = Repo("/p/s/backend", "/p/s", "backend", RepoKind.SIBLING)
  private val web = Repo("/p/s/web", "/p/s", "web", RepoKind.SIBLING)
  private val later = Repo("/p/s/backend/libs/later", "/p/s", "backend/libs/later", RepoKind.SUBMODULE, parent = backend.root, initialised = false)
  private val all = mapOf("/p/j3" to listOf(j3), "/p/s" to listOf(backend, later, web))
  private val tree = Repo("/w/fix", "/p/j3", "j3", RepoKind.SELF)
  private val worktrees = mapOf("/w/fix" to "/p/j3", "/w/other" to "/p/j3", "/w/web-thing" to "/p/s")
  private val attached = setOf("/p/j3", "/p/s/backend", "/p/s/web", "/w/fix", "/w/other", "/w/web-thing")
  private val inTree = Place.Thread("a", "/p/j3", "/w/fix", listOf(tree))
  private val sintick = Place.Project("/p/s", listOf(backend, later, web))

  private fun roots(place: Place, allProjects: Boolean = false, picked: Set<String>? = null, threadBranches: Boolean = false, attached: Set<String> = this.attached) =
    logRoots(place, allProjects, picked, threadBranches, attached, all, worktrees)

  @Test
  fun `a thread shows its own repository, and a project its repositories that are attached`() {
    assertEquals(setOf("/w/fix"), roots(inTree))
    assertEquals(setOf("/p/s/backend", "/p/s/web"), roots(sintick))
    assertEquals(setOf("/p/j3"), roots(Place.Thread("b", "/p/j3", "/p/j3", listOf(j3))))
  }

  @Test
  fun `with nothing in front every project is shown, and no worktree of a thread`() {
    assertEquals(setOf("/p/j3", "/p/s/backend", "/p/s/web"), roots(Place.All(listOf(j3, backend, later, web))))
  }

  @Test
  fun `the switch All projects shows every project without changing the place`() {
    assertEquals(setOf("/p/j3", "/p/s/backend", "/p/s/web", "/w/fix"), roots(inTree, allProjects = true))
    assertEquals(setOf("/p/j3", "/p/s/backend", "/p/s/web"), roots(sintick, allProjects = true))
  }

  @Test
  fun `the worktrees of other threads are shown only with Show thread branches, and those of the place alone`() {
    assertEquals(setOf("/p/s/backend", "/p/s/web", "/w/web-thing"), roots(sintick, threadBranches = true))
    assertEquals(setOf("/p/j3", "/p/s/backend", "/p/s/web", "/w/fix", "/w/other", "/w/web-thing"), roots(Place.All(listOf(j3, backend, web)), threadBranches = true))
    // A thread shows its repository: the branches of the other threads of its project come with the switch.
    assertEquals(setOf("/w/fix", "/w/other"), roots(inTree, threadBranches = true))
  }

  @Test
  fun `the chooser narrows what is shown, and a pick that holds nothing of the place does not count`() {
    assertEquals(setOf("/p/s/web"), roots(sintick, picked = setOf("/p/s/web")))
    // The repository that was picked was detached, or belongs to another place.
    assertEquals(setOf("/p/s/backend", "/p/s/web"), roots(sintick, picked = setOf("/p/gone")))
    assertEquals(setOf("/p/s/web"), roots(sintick, picked = setOf("/p/gone", "/p/s/web")))
  }

  @Test
  fun `a place with nothing attached falls back to its project, and then to everything`() {
    // The worktree of the thread is not attached: settled, or its folder is gone.
    assertEquals(setOf("/p/j3"), roots(inTree, attached = attached - "/w/fix"))
    assertEquals(setOf("/p/s/backend", "/p/s/web"), roots(inTree, attached = setOf("/p/s/backend", "/p/s/web")))
    assertEquals(setOf("/p/j3"), roots(Place.Thread("s", null, "/scratch/x", emptyList()), attached = setOf("/p/j3")))
    assertEquals(emptySet<String>(), roots(inTree, attached = emptySet()))
  }

  @Test
  fun `a repository that is not initialised is never shown`() {
    assertEquals(setOf("/p/s/backend"), roots(sintick, attached = setOf("/p/s/backend", "/p/s/backend/libs/later")))
  }

  @Test
  fun `the chooser lists the repositories by project, submodules under their repository, and one that is not initialised without a box`() {
    val proto = Repo("/p/s/backend/libs/proto", "/p/s", "backend/libs/proto", RepoKind.SUBMODULE, parent = backend.root)
    val rows = chooserRows(mapOf("/p/j3" to listOf(j3), "/p/s" to listOf(backend, proto, later, web)), shown = setOf("/p/s/backend", "/p/s/web"), attached = attached + proto.root - "/p/j3")
    assertEquals(
      listOf(
        ChooserRow.Head("j3", "/p/j3"),
        ChooserRow.Item("/p/j3", "j3", indent = 0, ticked = false, enabled = false, note = "not attached"),
        ChooserRow.Head("s", "/p/s"),
        ChooserRow.Item("/p/s/backend", "backend", indent = 0, ticked = true, enabled = true, note = null),
        ChooserRow.Item("/p/s/backend/libs/proto", "libs/proto", indent = 1, ticked = false, enabled = true, note = null),
        ChooserRow.Item("/p/s/backend/libs/later", "libs/later", indent = 1, ticked = false, enabled = false, note = "not initialised"),
        ChooserRow.Item("/p/s/web", "web", indent = 0, ticked = true, enabled = true, note = null),
      ),
      rows,
    )
    // A project with no repository is not a group.
    assertEquals(emptyList<ChooserRow>(), chooserRows(mapOf("/p/plain" to emptyList()), emptySet(), emptySet()))
  }

  @Test
  fun `a tick in the chooser adds a repository to what is shown, and the last one cannot be taken off`() {
    assertEquals(setOf("/a", "/b"), pickedAfter(setOf("/a"), "/b", on = true))
    assertEquals(setOf("/a"), pickedAfter(setOf("/a", "/b"), "/b", on = false))
    assertEquals(setOf("/a"), pickedAfter(setOf("/a"), "/a", on = false))
  }

  @Test
  fun `the branch filter of a thread names its branch and its base, and there is none without both`() {
    assertEquals(listOf("j3/fix", "main"), logBranches(Place.Thread("a", "/p/j3", "/w/fix", listOf(tree)), "j3/fix", "main"))
    assertEquals(emptyList<String>(), logBranches(Place.Thread("a", "/p/j3", "/w/fix", listOf(tree)), "j3/fix", null))
    assertEquals(emptyList<String>(), logBranches(Place.Thread("a", "/p/j3", "/p/j3", listOf(j3)), null, "main"))
    assertEquals(emptyList<String>(), logBranches(sintick, "j3/fix", "main"))
    // A thread whose own repository is not shown has no branch to filter by.
    assertEquals(emptyList<String>(), logBranches(Place.Thread("a", "/p/j3", "/w/fix", listOf(j3)), "j3/fix", "main"))
  }

  @Test
  fun `a place is the same place after a rescan, and another thread or project is another`() {
    assertEquals(placeKey(sintick), placeKey(Place.Project("/p/s", listOf(backend))))
    assertEquals(placeKey(inTree), placeKey(inTree.copy(repos = listOf(j3))))
    org.junit.jupiter.api.Assertions.assertNotEquals(placeKey(inTree), placeKey(inTree.copy(threadId = "b")))
    org.junit.jupiter.api.Assertions.assertNotEquals(placeKey(sintick), placeKey(Place.Project("/p/j3", listOf(j3))))
    org.junit.jupiter.api.Assertions.assertNotEquals(placeKey(sintick), placeKey(Place.All(emptyList())))
  }

  @Test
  fun `the branch filter is set and taken off only while it is the one that j3 put there`() {
    val thread = listOf("j3/fix", "main")
    // Nothing is there: the branches of the thread go in, and are j3's.
    assertEquals(BranchFilter(set = thread, installed = thread), branchFilterAfter(now = emptyList(), installed = emptyList(), wanted = thread))
    // j3's own filter goes when the place is no thread any more.
    assertEquals(BranchFilter(set = emptyList(), installed = emptyList()), branchFilterAfter(now = thread, installed = thread, wanted = emptyList()))
    // The user's filter stays, also when it names the very branches of the thread: j3 did not put it there.
    assertEquals(BranchFilter(set = null, installed = emptyList()), branchFilterAfter(now = thread, installed = emptyList(), wanted = thread))
    assertEquals(BranchFilter(set = null, installed = emptyList()), branchFilterAfter(now = thread, installed = emptyList(), wanted = emptyList()))
    assertEquals(BranchFilter(set = null, installed = emptyList()), branchFilterAfter(now = listOf("release"), installed = thread, wanted = listOf("j3/other", "main")))
    // Nothing is wanted and nothing is there: nothing is touched.
    assertEquals(BranchFilter(set = null, installed = emptyList()), branchFilterAfter(now = emptyList(), installed = emptyList(), wanted = emptyList()))
  }

  @Test
  fun `the root filter is none when every root of the log is wanted, and is set again when the log has another root`() {
    assertEquals(null, rootFilterFor(setOf("/a"), known = setOf("/a")))
    assertEquals(setOf("/a"), rootFilterFor(setOf("/a"), known = setOf("/a", "/b")))
    assertEquals(setOf("/a"), rootFilterFor(setOf("/a", "/gone"), known = setOf("/a", "/b")))
  }

  @Test
  fun `the log names the repository of each row only while it shows more than one`() {
    org.junit.jupiter.api.Assertions.assertTrue(rootNamesShown(setOf("/p/a", "/p/b")))
    org.junit.jupiter.api.Assertions.assertFalse(rootNamesShown(setOf("/p/a")))
    org.junit.jupiter.api.Assertions.assertFalse(rootNamesShown(emptySet()))
  }

  @Test
  fun `the names of the repositories are set when other roots are shown or the log is a new one, and a choice by hand stays until then`() {
    org.junit.jupiter.api.Assertions.assertTrue(rootNamesDue(lastRoots = null, roots = setOf("/a", "/b"), sameLog = true))
    org.junit.jupiter.api.Assertions.assertTrue(rootNamesDue(lastRoots = setOf("/a"), roots = setOf("/a", "/b"), sameLog = true))
    org.junit.jupiter.api.Assertions.assertTrue(rootNamesDue(lastRoots = setOf("/a", "/b"), roots = setOf("/a", "/b"), sameLog = false))
    org.junit.jupiter.api.Assertions.assertFalse(rootNamesDue(lastRoots = setOf("/a", "/b"), roots = setOf("/a", "/b"), sameLog = true))
  }
}
