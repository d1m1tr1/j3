package j3.worktrees

import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists

class WorktreeCleanupTest {
  private val both = setOf(CleanupCause.SETTLED, CleanupCause.DELETED)
  private val clean = WorktreeLook(exists = true, link = false, linked = true, status = WorktreeStatus(true, 0, 0), ofRepository = true, head = "c1")

  /** [look] by path, on the branch the records name unless the look says another. */
  private fun onOwnBranch(look: (String) -> WorktreeLook): (MadeWorktree) -> WorktreeLook =
    { worktree -> look(worktree.path).let { if (it.exists && it.branch == null) it.copy(branch = worktree.branch) else it } }

  private fun thread(id: String, state: ThreadState, worktree: String?, project: String = "/src/app", turnStartedAt: Long? = null) =
    J3Thread(id, "Thread $id", project, "replay", null, state, null, 1, 1, worktreePath = worktree, branch = worktree?.let { "j3/$id" }, turnStartedAt = turnStartedAt)

  private fun left(id: String, path: String, project: String = "/src/app") = LeftWorktree(id, "Thread $id", project, path, "j3/$id")

  private fun plan(threads: List<J3Thread>, left: List<LeftWorktree>, projects: List<String> = listOf("/src/app"), look: (String) -> WorktreeLook = { clean }) =
    WorktreeCleanup.plan(threads, left, projects, both, onOwnBranch(look))

  // --- what is never removed --------------------------------------------------------------------------------------

  @Test
  fun `the worktree of a thread that is in use is never a candidate - idle, working, waiting, or settled with a turn running`() {
    val threads = listOf(
      thread("idle", ThreadState.IDLE, "/w/idle"), thread("working", ThreadState.WORKING, "/w/working"), thread("waiting", ThreadState.WAITING, "/w/waiting"),
      thread("turn", ThreadState.SETTLED, "/w/turn", turnStartedAt = 5),
    )
    assertEquals(emptyList<MadeWorktree>(), WorktreeCleanup.candidates(threads, emptyList(), both))
    assertEquals(emptyList<CleanupItem>(), plan(threads, emptyList()))
  }

  @Test
  fun `a folder that no record of j3 names is never a candidate, wherever it lies`() {
    // A worktree the user made by hand in the folder j3 makes its worktrees in, and the project itself.
    val threads = listOf(thread("a", ThreadState.SETTLED, null))
    val looked = ArrayList<String>()
    assertEquals(emptyList<CleanupItem>(), WorktreeCleanup.plan(threads, emptyList(), listOf("/src/app", "/w/by-hand"), both, { looked += it.path; clean }))
    // Nothing was even looked at: the plan goes by the records, never by what lies in a folder.
    assertEquals(emptyList<String>(), looked)
  }

  @Test
  fun `a worktree with uncommitted or untracked files is kept, and the plan says why`() {
    val item = plan(listOf(thread("a", ThreadState.SETTLED, "/w/a")), emptyList()) { clean.copy(status = WorktreeStatus(true, 2, 0)) }.single()
    assertEquals("2 uncommitted or untracked files", item.keep)
    val one = plan(emptyList(), listOf(left("d", "/w/d"))) { clean.copy(status = WorktreeStatus(true, 1, 0)) }.single()
    assertEquals("1 uncommitted or untracked file", one.keep)
  }

  @Test
  fun `a worktree with commits that exist nowhere else is kept`() {
    val item = plan(emptyList(), listOf(left("d", "/w/d"))) { clean.copy(status = WorktreeStatus(true, 0, 3)) }.single()
    assertEquals("3 commits that exist nowhere else", item.keep)
    val both = plan(emptyList(), listOf(left("d", "/w/d"))) { clean.copy(status = WorktreeStatus(true, 1, 1)) }.single()
    assertEquals("1 uncommitted or untracked file and 1 commit that exists nowhere else", both.keep)
  }

  @Test
  fun `a worktree git cannot answer for is kept`() {
    val item = plan(emptyList(), listOf(left("d", "/w/d"))) { clean.copy(status = null, problem = "it is not a git worktree") }.single()
    assertEquals("git could not say what is in it: it is not a git worktree", item.keep)
    assertEquals("git could not say what is in it", plan(emptyList(), listOf(left("d", "/w/d"))) { clean.copy(status = null) }.single().keep)
  }

  @Test
  fun `a path that is a project's folder, holds one, or lies in one is kept`() {
    fun keep(path: String, projects: List<String>, threads: List<J3Thread> = emptyList()) =
      WorktreeCleanup.plan(threads, listOf(left("d", path)), projects, both, onOwnBranch { clean }).single().keep
    assertEquals("It is the folder of the project /src/app.", keep("/src/app", listOf("/src/app")))
    assertEquals("It is the folder of the project /src/app.", keep("/src/app/", listOf("/src/app")))
    assertEquals("The project /src/app lies in it.", keep("/src", listOf("/src/app")))
    assertEquals("It lies in the project /src/app.", keep("/src/app/.trees/d", listOf("/src/app")))
    // Also the repository the record names, and the project of any thread, listed or not.
    assertEquals("It is the folder of the project /src/app.", keep("/src/app", emptyList()))
    assertEquals("It is the folder of the project /src/other.", keep("/src/other", emptyList(), listOf(thread("x", ThreadState.IDLE, null, project = "/src/other"))))
    // A name that only starts the same is another folder.
    assertNull(keep("/src/app-trees/d", listOf("/src/app")))
  }

  @Test
  fun `a path another thread works in is kept`() {
    val live = thread("live", ThreadState.IDLE, "/w/shared")
    assertEquals("The thread “Thread live” works in it.", plan(listOf(live), listOf(left("d", "/w/shared"))).single().keep)
    val settledToo = listOf(thread("a", ThreadState.SETTLED, "/w/shared"), thread("b", ThreadState.IDLE, "/w/shared"))
    assertEquals("The thread “Thread b” works in it.", plan(settledToo, emptyList()).single().keep)
  }

  @Test
  fun `a link, and a folder that is no worktree beside a repository, are kept`() {
    assertEquals("It is a link to another place.", plan(emptyList(), listOf(left("d", "/w/d"))) { clean.copy(link = true) }.single().keep)
    assertEquals("It is not a worktree of a repository: it may be the repository itself.", plan(emptyList(), listOf(left("d", "/w/d"))) { clean.copy(linked = false) }.single().keep)
  }

  @Test
  fun `a project that is the same folder under another name is still that folder`() {
    // The project is listed by a path through a link: /alias leads to /real.
    val real = { path: String -> path.replace("/alias", "/real") }
    val item = WorktreeCleanup.plan(emptyList(), listOf(left("d", "/real/trees/a")), listOf("/alias/trees/a"), both, onOwnBranch { clean }, real).single()
    assertEquals("It is the folder of the project /real/trees/a.", item.keep)
    val inProject = WorktreeCleanup.plan(emptyList(), listOf(left("d", "/alias/app/trees/a", project = "/src/app")), listOf("/real/app"), both, onOwnBranch { clean }, real).single()
    assertEquals("It lies in the project /real/app.", inProject.keep)
    // A path with `..` is the folder it leads to.
    assertEquals("/w/d", WorktreeCleanup.candidates(emptyList(), listOf(left("d", "/w/x/../d")), both).single().path)
    assertEquals("It is the folder of the project /src/app.", plan(emptyList(), listOf(left("d", "/src/x/../app"))).single().keep)
  }

  @Test
  fun `a note with a path that is not whole removes nothing`() {
    val looked = ArrayList<String>()
    val item = WorktreeCleanup.plan(emptyList(), listOf(left("d", "trees/a")), listOf("/src/app"), both, { looked += it.path; clean }).single()
    assertEquals("Its path is not a whole path.", item.keep)
    assertEquals(emptyList<String>(), looked)
  }

  @Test
  fun `a folder that is not the checkout j3 made is kept - another branch, no branch, another repository`() {
    assertEquals("It is on the branch other. j3 made it on j3/d.", plan(emptyList(), listOf(left("d", "/w/d"))) { clean.copy(branch = "other") }.single().keep)
    assertEquals("It is on no branch. j3 made it on j3/d.", plan(emptyList(), listOf(left("d", "/w/d"))) { clean.copy(branch = "") }.single().keep)
    assertEquals("It is not a worktree of /src/app.", plan(emptyList(), listOf(left("d", "/w/d"))) { clean.copy(ofRepository = false) }.single().keep)
    // A note without a branch names no checkout.
    val noBranch = WorktreeCleanup.plan(emptyList(), listOf(LeftWorktree("d", "T", "/src/app", "/w/d", null)), emptyList(), both, { clean.copy(branch = "main") }).single()
    assertEquals("j3 has no note of the branch it made it on.", noBranch.keep)
  }

  @Test
  fun `a note is a candidate when its thread is gone or no longer names the worktree, and not while the thread names it`() {
    val named = thread("a", ThreadState.IDLE, "/w/a")
    val letGo = thread("b", ThreadState.IDLE, null)
    val elsewhere = thread("c", ThreadState.IDLE, "/w/other")
    val found = WorktreeCleanup.candidates(listOf(named, letGo, elsewhere), listOf(left("a", "/w/a"), left("b", "/w/b"), left("c", "/w/c"), left("d", "/w/d")), both)
    assertEquals(listOf("/w/b" to CleanupCause.LEFT, "/w/c" to CleanupCause.LEFT, "/w/d" to CleanupCause.DELETED), found.map { it.path to it.cause })
    // A thread that works in the folder keeps it, whatever the note says.
    val working = thread("b", ThreadState.IDLE, null, project = "/w/b")
    assertEquals("It is the folder of the project /w/b.", plan(listOf(working), listOf(left("b", "/w/b"))).single().keep)
  }

  @Test
  fun `only what the settings ask for is a candidate`() {
    val threads = listOf(thread("a", ThreadState.SETTLED, "/w/a"))
    val records = listOf(left("d", "/w/d"))
    assertEquals(listOf("/w/a"), WorktreeCleanup.candidates(threads, records, setOf(CleanupCause.SETTLED)).map { it.path })
    assertEquals(listOf("/w/d"), WorktreeCleanup.candidates(threads, records, setOf(CleanupCause.DELETED)).map { it.path })
    assertEquals(emptyList<String>(), WorktreeCleanup.candidates(threads, records, emptySet()).map { it.path })
    assertEquals(emptySet<CleanupCause>(), cleanupCauses(j3.settings.WorktreeSettings()))
    assertEquals(setOf(CleanupCause.DELETED), cleanupCauses(j3.settings.WorktreeSettings(cleanDeleted = true)))
    assertEquals(setOf(CleanupCause.SETTLED, CleanupCause.DELETED), cleanupCauses(j3.settings.WorktreeSettings(cleanSettled = true, cleanDeleted = true)))
  }

  // --- what is removed --------------------------------------------------------------------------------------------

  @Test
  fun `the clean worktree of a settled thread and of a deleted thread are to be removed, each once`() {
    val threads = listOf(thread("a", ThreadState.SETTLED, "/w/a"), thread("scratch", ThreadState.SETTLED, null))
    val items = plan(threads, listOf(left("d", "/w/d"), left("d2", "/w/d/")), look = { clean.copy(status = WorktreeStatus(true, 0, 0, ignoredEntries = 4)) })
    assertEquals(listOf("/w/a" to CleanupCause.SETTLED, "/w/d" to CleanupCause.DELETED), items.map { it.worktree.path to it.worktree.cause })
    assertTrue(items.all { it.keep == null && !it.gone && it.ignoredEntries == 4 })
  }

  @Test
  fun `a worktree that is no longer there is gone, not removed`() {
    val item = plan(emptyList(), listOf(left("d", "/w/d"))) { WorktreeLook(exists = false, link = false, linked = false, status = null) }.single()
    assertTrue(item.gone)
    assertNull(item.keep)
  }

  @Test
  fun `the lines for the user say what goes, what else is deleted with it, and what stays and why`() {
    val items = plan(
      listOf(thread("a", ThreadState.SETTLED, "/w/a")), listOf(left("d", "/w/d"), left("g", "/w/gone")),
      look = { path ->
        when (path) {
          "/w/a" -> clean.copy(status = WorktreeStatus(true, 0, 0, ignoredEntries = 1))
          "/w/d" -> clean.copy(status = WorktreeStatus(true, 3, 0))
          else -> WorktreeLook(false, false, false, null)
        }
      },
    )
    val lines = cleanupLines(items)
    assertEquals(listOf("/w/a — settled thread “Thread a”, branch j3/a is kept. 1 ignored file or folder is deleted with it."), lines.remove)
    assertEquals(listOf("/w/d — deleted thread “Thread d”: 3 uncommitted or untracked files"), lines.keep)
    val question = cleanupQuestion(lines)
    assertTrue(question.startsWith("This worktree is removed. Nothing in it is uncommitted or untracked, and no commit exists only there:\n\n/w/a"), question)
    assertTrue(question.contains("\n\nThis one stays:\n\n/w/d"), question)
    assertEquals("No worktree can be removed.", cleanupQuestion(CleanupLines(emptyList(), emptyList())))
    val results = listOf(CleanupResult(items[0], true), CleanupResult(items[1], false, "The thread is in use again."))
    assertEquals("Removed 1 worktree. The branches are kept.\n\nNot removed:\n/w/d: The thread is in use again.", cleanupSummary(results))
    // A removal that j3 could not note is said, not hidden behind the count.
    val half = cleanupSummary(listOf(CleanupResult(items[0], true, "It was removed, and j3 could not note that: disk full")))
    assertEquals("Removed 1 worktree. The branches are kept.\n\n/w/a: It was removed, and j3 could not note that: disk full", half)
  }

  // --- with git ---------------------------------------------------------------------------------------------------

  private class Fixture(val home: Path, val repo: Path) {
    val store = ThreadStore()
    val manager = WorktreeManager(home.resolve("worktrees"))
    val records = LeftWorktrees(home.resolve("left-worktrees.json"))
    val log = ArrayList<String>()
    val cleaner = WorktreeCleaner(store, records, { listOf(repo.toString()) }, manager, log = { log += it })

    fun settledThread(title: String): J3Thread {
      val worktree = manager.create(repo.toString(), title)
      val created = store.create(repo.toString(), "replay", null, title, wantsWorktree = true)
      return store.update(created.id) { it.copy(state = ThreadState.SETTLED, worktreePath = worktree.path, branch = worktree.branch, baseCommit = worktree.baseCommit) }
    }
  }

  private fun <T> withFixture(block: Fixture.() -> T): T = withTempHome { home ->
    val real = home.toRealPath()
    Fixture(real, gitRepo(real.resolve("src").resolve("postplan"))).block()
  }

  @Test
  fun `cleaning keeps a worktree with an untracked file and one with a commit of its own, and removes nothing by force`() = withFixture {
    val untracked = settledThread("Untracked")
    Files.writeString(Path.of(untracked.worktreePath!!, "notes.txt"), "mine\n")
    val committed = settledThread("Committed")
    Files.writeString(Path.of(committed.worktreePath!!, "more.txt"), "x\n")
    git(Path.of(committed.worktreePath!!), "add", "-A")
    git(Path.of(committed.worktreePath!!), "commit", "-q", "-m", "only here")
    val results = cleaner.clean(both)
    assertEquals(emptyList<String>(), results.filter { it.removed }.map { it.item.worktree.path })
    assertTrue(Path.of(untracked.worktreePath!!, "notes.txt").exists())
    assertTrue(Path.of(committed.worktreePath!!, "more.txt").exists())
    assertEquals(untracked.worktreePath, store.get(untracked.id)?.worktreePath)
    assertEquals(setOf("1 uncommitted or untracked file", "1 commit that exists nowhere else"), results.mapNotNull { it.item.keep }.toSet())
    // A worktree that was put on no branch is not the checkout j3 made.
    val detached = settledThread("Detached")
    git(Path.of(detached.worktreePath!!), "checkout", "-q", "--detach")
    assertEquals("It is on no branch. j3 made it on j3/detached.", cleaner.clean(both).single { it.item.worktree.threadId == detached.id }.item.keep)
    assertTrue(Path.of(detached.worktreePath!!).exists())
  }

  @Test
  fun `cleaning removes the clean worktree of a settled thread with git, keeps its branch, and the thread says so`() = withFixture {
    val thread = settledThread("Clean one")
    val results = cleaner.clean(both)
    assertEquals(listOf(thread.worktreePath), results.filter { it.removed }.map { it.item.worktree.path })
    assertFalse(Path.of(thread.worktreePath!!).exists())
    assertTrue(git(repo, "branch", "--list", "j3/clean-one").contains("j3/clean-one"))
    // git knows the worktree is gone: it was removed by git, not by deleting the folder.
    assertEquals(1, git(repo, "worktree", "list").lines().size)
    val now = store.get(thread.id)!!
    assertNull(now.worktreePath)
    assertFalse(now.wantsWorktree)
    assertTrue(store.transcript(thread.id).any { it is j3.threads.TranscriptItem.Notice && "worktree folder was removed" in it.text })
    assertTrue(log.single().contains(thread.worktreePath!!), log.toString())
    assertEquals(emptyList<LeftWorktree>(), records.list())
    assertTrue(repo.resolve("README.md").exists())
  }

  @Test
  fun `a deleted thread leaves a record, and cleaning removes its clean worktree and the record`() = withFixture {
    val thread = settledThread("To delete")
    store.update(thread.id) { it.copy(state = ThreadState.IDLE) }
    deleteRecording(store, records, thread.id)
    assertNull(store.get(thread.id))
    assertEquals(listOf(thread.worktreePath), records.list().map { it.path })
    // Only what the user saw is removed when a list was shown.
    assertEquals(emptyList<String>(), cleaner.clean(both, only = setOf("/somewhere/else")).filter { it.removed }.map { it.item.worktree.path })
    assertTrue(Path.of(thread.worktreePath!!).exists())
    val results = cleaner.clean(setOf(CleanupCause.DELETED))
    assertEquals(listOf(thread.worktreePath), results.filter { it.removed }.map { it.item.worktree.path })
    assertFalse(Path.of(thread.worktreePath!!).exists())
    assertEquals(emptyList<LeftWorktree>(), records.list())
  }

  @Test
  fun `a record that names the repository itself, or a folder j3 did not make a worktree in, removes nothing`() = withFixture {
    records.add(LeftWorktree("x", "Forged", repo.toString(), repo.toString(), "main"))
    val plain = Files.createDirectories(home.resolve("plain"))
    Files.writeString(plain.resolve("keep.txt"), "x")
    records.add(LeftWorktree("y", "Plain", repo.toString(), plain.toString(), null))
    val results = cleaner.clean(both)
    assertEquals(emptyList<Boolean>(), results.filter { it.removed }.map { it.removed })
    assertTrue(repo.resolve("README.md").exists())
    assertTrue(plain.resolve("keep.txt").exists())
    assertEquals(2, records.list().size)
  }

  @Test
  fun `a thread that was brought back between the look and the removal keeps its worktree`() = withFixture {
    val thread = settledThread("Back again")
    val reopening = WorktreeCleaner(store, records, { listOf(repo.toString()) }, manager, log = {}, beforeRemove = { store.update(thread.id) { it.copy(state = ThreadState.IDLE) } })
    val results = reopening.clean(both)
    assertEquals(emptyList<String>(), results.filter { it.removed }.map { it.item.worktree.path })
    assertEquals("The thread is in use again.", results.single().problem)
    assertTrue(Path.of(thread.worktreePath!!).exists())
    assertEquals(thread.worktreePath, store.get(thread.id)?.worktreePath)
  }

  @Test
  fun `a record whose worktree is gone is dropped, and a records file that cannot be read is left as it is`() = withFixture {
    records.add(LeftWorktree("x", "Gone", repo.toString(), home.resolve("worktrees/postplan/gone").toString(), "j3/gone"))
    cleaner.clean(both)
    assertEquals(emptyList<LeftWorktree>(), records.list())
    Files.writeString(home.resolve("left-worktrees.json"), "{ not a list")
    // Whoever wanted the note is told that it was not written.
    org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException::class.java) { records.add(LeftWorktree("y", "New", repo.toString(), "/w/new", null)) }
    assertEquals("{ not a list", Files.readString(home.resolve("left-worktrees.json")))
  }

  @Test
  fun `a note whose folder is missing is kept while git lists the worktree, whatever its parent looks like`() = withFixture {
    val reach = home.resolve("volume/x")
    git(repo, "worktree", "add", "-q", "-b", "j3/volume", reach.toString())
    records.add(LeftWorktree("v", "Volume", repo.toString(), reach.toString(), "j3/volume"))
    Files.move(reach, home.resolve("moved"))
    // The parent is there, as a mount point is.
    cleaner.clean(both)
    assertEquals(listOf(reach.toString()), records.list().map { it.path })
    assertTrue(git(repo, "worktree", "list", "--porcelain").contains(reach.toString()))
    // Git no longer lists it: the note goes.
    git(repo, "worktree", "prune")
    cleaner.clean(both)
    assertEquals(emptyList<LeftWorktree>(), records.list())
  }

  @Test
  fun `another worktree that was made where a deleted thread's worktree lay is not removed`() = withFixture {
    val thread = settledThread("Old one")
    store.update(thread.id) { it.copy(state = ThreadState.IDLE) }
    deleteRecording(store, records, thread.id)
    // The user removed the worktree by hand and made another one in its place, for work of their own.
    git(repo, "worktree", "remove", thread.worktreePath!!)
    git(repo, "worktree", "add", "-q", "-b", "my-own", thread.worktreePath!!)
    val results = cleaner.clean(both)
    assertEquals(emptyList<String>(), results.filter { it.removed }.map { it.item.worktree.path })
    assertEquals("It is on the branch my-own. j3 made it on j3/old-one.", results.single().item.keep)
    assertTrue(Path.of(thread.worktreePath!!, "README.md").exists())
    // And a worktree of another repository at a path that a note names.
    val other = gitRepo(home.resolve("src").resolve("other"))
    val elsewhere = home.resolve("worktrees/elsewhere")
    git(other, "worktree", "add", "-q", "-b", "j3/x", elsewhere.toString())
    records.add(LeftWorktree("gone", "Forged", repo.toString(), elsewhere.toString(), "j3/x"))
    val kept = cleaner.clean(both).single { it.item.worktree.path == elsewhere.toString() }
    assertEquals("It is not a worktree of $repo.", kept.item.keep)
    assertTrue(elsewhere.resolve("README.md").exists())
  }

  @Test
  fun `a worktree that is a project under a linked name is kept`() = withFixture {
    val thread = settledThread("Aliased")
    // The user works in the worktree as a project, and reached it through a link to the folder above it.
    val alias = Files.createSymbolicLink(home.resolve("alias"), Path.of(thread.worktreePath!!).parent)
    val aliased = WorktreeCleaner(store, records, { listOf(alias.resolve(Path.of(thread.worktreePath!!).fileName).toString()) }, manager)
    val result = aliased.clean(both).single()
    assertFalse(result.removed)
    assertEquals("It is the folder of the project ${thread.worktreePath}.", result.item.keep)
    assertTrue(Path.of(thread.worktreePath!!).exists())
  }

  @Test
  fun `a thread brought back while git removes its worktree works in the project, not in a folder that goes away`() = withFixture {
    val thread = settledThread("Raced")
    var seen: J3Thread? = null
    val racing = WorktreeCleaner(store, records, { listOf(repo.toString()) }, manager, beforeGit = {
      // By now the thread no longer names the worktree: whoever brings it back gets the project folder.
      seen = store.get(thread.id)
      store.update(thread.id) { it.copy(state = ThreadState.IDLE) }
    })
    val result = racing.clean(both).single()
    // The thread was looked at: without that, nothing below says what it named then.
    assertTrue(seen != null)
    assertNull(seen?.worktreePath)
    assertEquals(ThreadState.IDLE, store.get(thread.id)?.state)
    assertTrue(result.removed)
    assertFalse(Path.of(thread.worktreePath!!).exists())
    assertNull(store.get(thread.id)?.worktreePath)
    assertEquals(repo.toString(), store.get(thread.id)?.workDir)
  }

  @Test
  fun `a worktree that git refuses at the last moment goes back to its thread`() = withFixture {
    val thread = settledThread("Refused")
    val refusing = WorktreeCleaner(store, records, { listOf(repo.toString()) }, manager, beforeGit = {
      Files.writeString(Path.of(thread.worktreePath!!, "late.txt"), "written after the look\n")
    })
    val result = refusing.clean(both).single()
    assertFalse(result.removed)
    assertTrue(result.problem.orEmpty().contains("uncommitted"), result.problem)
    assertTrue(Path.of(thread.worktreePath!!, "late.txt").exists())
    assertEquals(thread.worktreePath, store.get(thread.id)?.worktreePath)
    assertTrue(store.get(thread.id)!!.wantsWorktree)
    // The thread names the worktree again: no note of it is left.
    assertEquals(emptyList<LeftWorktree>(), records.list())
  }

  @Test
  fun `a worktree that was put on another branch between the look and the removal stays with its thread`() = withFixture {
    val thread = settledThread("Switched")
    val switching = WorktreeCleaner(store, records, { listOf(repo.toString()) }, manager, beforeGit = {
      git(Path.of(thread.worktreePath!!), "checkout", "-q", "-b", "late-branch")
    })
    val result = switching.clean(both).single()
    assertFalse(result.removed)
    assertTrue(result.problem.orEmpty().contains("It is on the branch late-branch"), result.problem)
    assertTrue(Path.of(thread.worktreePath!!).exists())
    assertEquals(thread.worktreePath, store.get(thread.id)?.worktreePath)
  }

  @Test
  fun `of two worktrees that could go, only the one that was asked about is removed`() = withFixture {
    val asked = settledThread("Asked about")
    val other = settledThread("Not asked about")
    val results = cleaner.clean(setOf(CleanupCause.SETTLED), only = setOf(asked.worktreePath!! + "/"))
    assertEquals(listOf(asked.worktreePath), results.filter { it.removed }.map { it.item.worktree.path })
    assertFalse(Path.of(asked.worktreePath!!).exists())
    assertTrue(Path.of(other.worktreePath!!).exists())
    assertEquals(other.worktreePath, store.get(other.id)?.worktreePath)
  }

  @Test
  fun `a worktree whose branch was moved to another commit between the look and the removal stays`() = withFixture {
    val thread = settledThread("Moved")
    val folder = Path.of(thread.worktreePath!!)
    Files.writeString(folder.resolve("more.txt"), "x\n")
    git(folder, "add", "-A")
    git(folder, "commit", "-q", "-m", "second")
    // Another branch has the commit too: it does not exist only here, and the worktree can go.
    git(repo, "branch", "also", "j3/moved")
    val moving = WorktreeCleaner(store, records, { listOf(repo.toString()) }, manager, beforeGit = {
      // Clean, on the branch j3 made, with no commit of its own: and not the commit that was looked at.
      git(folder, "reset", "-q", "--hard", "HEAD~1")
    })
    val result = moving.clean(both).single()
    assertFalse(result.removed)
    assertEquals("It changed since j3 looked at it.", result.problem)
    assertTrue(folder.exists())
    assertEquals(thread.worktreePath, store.get(thread.id)?.worktreePath)
  }

  @Test
  fun `the last look and the removal are one turn of the folder - no other git of j3 runs in it between them`() = withFixture {
    val thread = settledThread("Gated")
    val entered = java.util.concurrent.atomic.AtomicBoolean()
    var during: Boolean? = null
    var other: Thread? = null
    val gated = WorktreeCleaner(store, records, { listOf(repo.toString()) }, manager, beforeGit = {
      other = Thread { j3.git.oneGitAtATime(thread.worktreePath!!) { entered.set(true) } }.also { it.start() }
      other!!.join(300)
      during = entered.get()
    })
    assertTrue(gated.clean(both).single().removed)
    other!!.join(5_000)
    assertEquals(false, during)
    assertTrue(entered.get())
  }

  @Test
  fun `a path is the folder it leads to - a link is followed before the step up after it`() = withFixture {
    val target = Files.createDirectories(home.resolve("elsewhere/deep"))
    Files.createDirectories(home.resolve("a"))
    Files.createSymbolicLink(home.resolve("a/link"), target)
    // Up from the link's target, not from the link.
    assertEquals(home.resolve("elsewhere/x").toString(), realFolder(home.resolve("a/link/../x").toString()))
    assertEquals(home.resolve("elsewhere").toString(), realFolder(home.resolve("a/link/..").toString()))
    // What is not there has no links: its steps up are taken as written.
    assertEquals(home.resolve("a/y").toString(), realFolder(home.resolve("a/missing/../y").toString()))
    val note = left("d", home.resolve("a/link/../x").toString())
    assertEquals(home.resolve("elsewhere/x").toString(), WorktreeCleanup.candidates(emptyList(), listOf(note), both, ::realFolder).single().path)
    // A plain path stays as the records have it.
    assertEquals(home.resolve("a/link").toString(), WorktreeCleanup.candidates(emptyList(), listOf(left("d", home.resolve("a/link/").toString())), both, ::realFolder).single().path)
    // A path that is not whole is not made whole: the rule keeps it for that.
    assertEquals("a", WorktreeCleanup.candidates(emptyList(), listOf(left("d", "trees/../a")), both, ::realFolder).single().path)
  }

  @Test
  fun `a thread whose record cannot be written when its worktree is taken keeps the worktree`() = withFixture {
    val thread = settledThread("Disk full")
    val blocker = home.resolve("threads").resolve(thread.id).resolve("thread.json.tmp")
    val failing = WorktreeCleaner(store, records, { listOf(repo.toString()) }, manager, beforeRemove = { Files.createDirectories(blocker.resolve("x")) })
    val result = failing.clean(both).single()
    assertFalse(result.removed)
    assertTrue(result.problem != null)
    assertTrue(Path.of(thread.worktreePath!!).exists())
    assertEquals(thread.worktreePath, store.get(thread.id)?.worktreePath)
    assertTrue(store.get(thread.id)!!.wantsWorktree)
    Files.delete(blocker.resolve("x"))
    Files.delete(blocker)
    assertEquals(thread.worktreePath, ThreadStore().get(thread.id)?.worktreePath)
    assertEquals(emptyList<LeftWorktree>(), records.list())
  }

  @Test
  fun `the session of a thread whose worktree was taken is closed, also when the thread's record could not be written`() = withFixture {
    val thread = settledThread("Disk full, session open")
    val blocker = home.resolve("threads").resolve(thread.id).resolve("thread.json.tmp")
    val closed = ArrayList<String>()
    val failing = WorktreeCleaner(
      store, records, { listOf(repo.toString()) }, manager, beforeRemove = { Files.createDirectories(blocker.resolve("x")) }, closeSession = { closed += it },
    )
    assertFalse(failing.clean(both).single().removed)
    Files.delete(blocker.resolve("x"))
    Files.delete(blocker)
    // The thread was without its worktree for a moment: a connection that runs in the worktree is not used again.
    assertEquals(listOf(thread.id), closed)
  }

  @Test
  fun `a noted worktree that a session still runs in is kept`() = withFixture {
    val thread = settledThread("Left, agent inside")
    val path = thread.worktreePath!!
    records.add(LeftWorktree(thread.id, thread.title, repo.toString(), path, thread.branch))
    store.update(thread.id) { it.copy(state = ThreadState.IDLE, worktreePath = null) }
    var inside = true
    val watching = WorktreeCleaner(store, records, { listOf(repo.toString()) }, manager, sessionIn = { folder -> inside && folder == path })
    val kept = watching.clean(both).single()
    assertEquals(listOf(false, WorktreeCleaner.AGENT_INSIDE), listOf(kept.removed, kept.problem))
    assertTrue(Path.of(path).exists())
    assertEquals(listOf(path), records.list().map { it.path })
    // The session is over: the worktree goes.
    inside = false
    assertTrue(watching.clean(both).single().removed)
    assertFalse(Path.of(path).exists())
  }

  /** A clean worktree for each cause: of a settled thread, of a deleted thread, and one that its thread no longer names. */
  private fun Fixture.worktreeFor(cause: CleanupCause): J3Thread {
    val thread = settledThread("Agent ending ${cause.name.lowercase()}")
    when (cause) {
      CleanupCause.SETTLED -> {}
      CleanupCause.DELETED -> {
        store.update(thread.id) { it.copy(state = ThreadState.IDLE) }
        deleteRecording(store, records, thread.id)
      }
      CleanupCause.LEFT -> {
        records.add(LeftWorktree(thread.id, thread.title, repo.toString(), thread.worktreePath!!, thread.branch))
        store.update(thread.id) { it.copy(state = ThreadState.IDLE, worktreePath = null) }
      }
    }
    return thread
  }

  @Test
  fun `a worktree is not looked at or removed before the agent that is ending in it has ended`() = withFixture {
    for (cause in CleanupCause.entries) {
      val thread = worktreeFor(cause)
      val path = thread.worktreePath!!
      val end = java.util.concurrent.CompletableFuture<j3.agents.AgentEnd>()
      val asked = java.util.concurrent.CountDownLatch(1)
      val closed = ArrayList<String>()
      val order = java.util.concurrent.CopyOnWriteArrayList<String>()
      val waiting = WorktreeCleaner(
        store, records, { listOf(repo.toString()) }, manager, closeSession = { closed += it },
        beforeGit = { order += if (end.isDone) "git after the end" else "git before the end" },
        ending = { folder ->
          // The session of a settled thread is closed first: only then is its agent ending.
          order += "asked with ${closed.size} closed"
          asked.countDown()
          if (folder == path) listOf(end) else emptyList()
        },
      )
      val results = java.util.concurrent.CompletableFuture.supplyAsync { waiting.clean(both) }
      assertTrue(asked.await(10, java.util.concurrent.TimeUnit.SECONDS), "$cause: the cleaner did not ask for the agents that are ending")
      Thread.sleep(300)
      assertEquals(listOf(false, true), listOf(results.isDone, Path.of(path).exists()), "$cause")
      end.complete(j3.agents.AgentEnd())
      assertEquals(listOf(true), results.get(20, java.util.concurrent.TimeUnit.SECONDS).map { it.removed }, "$cause")
      assertEquals(listOf("asked with ${if (cause == CleanupCause.SETTLED) 1 else 0} closed", "git after the end"), order.toList(), "$cause")
      assertFalse(Path.of(path).exists(), "$cause")
    }
  }

  @Test
  fun `a worktree stays when the stop of the agent in it left a process, and goes when that process has ended`() = withFixture {
    for (cause in CleanupCause.entries) {
      val thread = worktreeFor(cause)
      val path = thread.worktreePath!!
      val process = ProcessBuilder("/bin/sleep", "60").start()
      try {
        val end = java.util.concurrent.CompletableFuture.completedFuture(j3.agents.AgentEnd(listOf(process.toHandle())))
        var git = 0
        val keeping = WorktreeCleaner(store, records, { listOf(repo.toString()) }, manager, beforeGit = { git++ }, ending = { listOf(end) })
        val kept = keeping.clean(both).single()
        assertEquals(listOf(false, WorktreeCleaner.AGENT_INSIDE, 0), listOf(kept.removed, kept.problem, git), "$cause")
        assertTrue(Path.of(path).exists(), "$cause")
        // Still in j3's records: with its thread again, or in the notes.
        if (cause == CleanupCause.SETTLED) assertEquals(listOf(path, emptyList<String>()), listOf(store.get(thread.id)?.worktreePath, records.list().map { it.path }))
        else assertEquals(listOf(path), records.list().map { it.path }, "$cause")
        process.destroyForcibly().onExit().get(5, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(listOf(true), keeping.clean(both).map { it.removed }, "$cause")
        assertFalse(Path.of(path).exists(), "$cause")
      }
      finally {
        process.destroyForcibly()
      }
    }
  }

  @Test
  fun `a worktree stays when the agent in it has not ended within the time a stop takes`() = withFixture {
    for (cause in CleanupCause.entries) {
      val thread = worktreeFor(cause)
      val never = java.util.concurrent.CompletableFuture<j3.agents.AgentEnd>()
      val waiting = WorktreeCleaner(store, records, { listOf(repo.toString()) }, manager, ending = { listOf(never) }, endWaitMs = 200)
      val kept = waiting.clean(both).single()
      assertEquals(listOf(false, WorktreeCleaner.AGENT_INSIDE), listOf(kept.removed, kept.problem), "$cause")
      assertTrue(Path.of(thread.worktreePath!!).exists(), "$cause")
      never.complete(j3.agents.AgentEnd())
      assertEquals(listOf(true), waiting.clean(both).map { it.removed }, "$cause")
    }
  }

  @Test
  fun `a worktree stays when the stop of the agent in it could not tell what is left`() = withFixture {
    val thread = worktreeFor(CleanupCause.DELETED)
    val unsure = java.util.concurrent.CompletableFuture.completedFuture(j3.agents.AgentEnd(unsure = true))
    val kept = WorktreeCleaner(store, records, { listOf(repo.toString()) }, manager, ending = { listOf(unsure) }).clean(both).single()
    assertEquals(listOf(false, WorktreeCleaner.AGENT_INSIDE), listOf(kept.removed, kept.problem))
    assertTrue(Path.of(thread.worktreePath!!).exists())
  }

  @Test
  fun `a worktree stays when an agent is being started in it while the cleaner waits for the end of another`() = withFixture {
    for (cause in CleanupCause.entries) {
      val thread = worktreeFor(cause)
      val path = thread.worktreePath!!
      val folders = AgentFolders()
      val end = java.util.concurrent.CompletableFuture<j3.agents.AgentEnd>()
      val asked = java.util.concurrent.CountDownLatch(1)
      var git = 0
      val waiting = WorktreeCleaner(
        store, records, { listOf(repo.toString()) }, manager, beforeGit = { git++ }, folders = folders,
        ending = {
          asked.countDown()
          listOf(end)
        },
      )
      val results = java.util.concurrent.CompletableFuture.supplyAsync { waiting.clean(both) }
      assertTrue(asked.await(10, java.util.concurrent.TimeUnit.SECONDS), "$cause")
      // A session notes the folder: its agent is not started yet, and no session names the folder yet.
      val start = kotlinx.coroutines.runBlocking { folders.starting(path) }!!
      end.complete(j3.agents.AgentEnd())
      val kept = results.get(20, java.util.concurrent.TimeUnit.SECONDS).single()
      assertEquals(listOf(false, WorktreeCleaner.AGENT_INSIDE, 0), listOf(kept.removed, kept.problem, git), "$cause")
      assertTrue(Path.of(path).exists(), "$cause")
      if (cause == CleanupCause.SETTLED) assertEquals(listOf(path, emptyList<String>()), listOf(store.get(thread.id)?.worktreePath, records.list().map { it.path }))
      else assertEquals(listOf(path), records.list().map { it.path }, "$cause")
      // The start is over and no agent runs: the worktree goes.
      folders.started(start)
      assertEquals(listOf(true), waiting.clean(both).map { it.removed }, "$cause")
    }
  }

  @Test
  fun `the start of an agent in a worktree that is being removed waits, and finds the folder gone`() = withFixture {
    for (cause in CleanupCause.entries) {
      val thread = worktreeFor(cause)
      val path = thread.worktreePath!!
      val folders = AgentFolders()
      // What the start found when it could go on: whether the folder was there.
      val found = java.util.concurrent.CompletableFuture<Boolean>()
      var passedInTime: Boolean? = null
      val asking = java.util.concurrent.CountDownLatch(1)
      val removing = WorktreeCleaner(
        store, records, { listOf(repo.toString()) }, manager, folders = folders,
        beforeGit = {
          Thread({
            try {
              asking.countDown()
              val start = kotlinx.coroutines.runBlocking { folders.starting(path) }!!
              found.complete(Path.of(path).exists())
              folders.started(start)
            }
            catch (e: Throwable) {
              found.completeExceptionally(e)
            }
          }, "start in $cause").start()
          // The start is on its way before the removal goes on.
          asking.await(10, java.util.concurrent.TimeUnit.SECONDS)
          Thread.sleep(300)
          passedInTime = found.isDone
        },
      )
      assertEquals(listOf(true), removing.clean(both).map { it.removed }, "$cause")
      assertEquals(listOf<Any?>(false, false), listOf(passedInTime, found.get(10, java.util.concurrent.TimeUnit.SECONDS)), "$cause")
      // The folder is free again: a start in it does not wait.
      assertEquals(true, kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeoutOrNull(5_000) { folders.starting(path) } } != null, "$cause")
    }
  }

  @Test
  fun `a thread that works in the worktree by the end of the cleaner's wait keeps it`() = withFixture {
    val thread = worktreeFor(CleanupCause.LEFT)
    val path = thread.worktreePath!!
    val end = java.util.concurrent.CompletableFuture<j3.agents.AgentEnd>()
    var git = 0
    val waiting = WorktreeCleaner(
      store, records, { listOf(repo.toString()) }, manager, beforeGit = { git++ },
      ending = {
        // While the cleaner waits, the thread takes the worktree back.
        store.update(thread.id) { it.copy(worktreePath = path) }
        end.complete(j3.agents.AgentEnd())
        listOf(end)
      },
    )
    val kept = waiting.clean(both).single()
    assertEquals(listOf(false, WorktreeCleaner.IN_USE, 0), listOf(kept.removed, kept.problem, git))
    assertTrue(Path.of(path).exists())
  }

  @Test
  fun `a clean-up that is stopped does not wait for an agent any longer and looks at no further worktree`() = withFixture {
    val first = settledThread("Stopped one")
    val second = settledThread("Stopped two")
    val never = java.util.concurrent.CompletableFuture<j3.agents.AgentEnd>()
    val stopped = java.util.concurrent.CompletableFuture<Unit>()
    val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
    val waiting = WorktreeCleaner(
      store, records, { listOf(repo.toString()) }, manager, endWaitMs = 60_000, stopped = stopped,
      ending = {
        asked += it
        listOf(never)
      },
    )
    val results = java.util.concurrent.CompletableFuture.supplyAsync { waiting.clean(both) }
    val until = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(20)
    while (asked.isEmpty() && System.nanoTime() < until) Thread.sleep(20)
    Thread.sleep(300)
    assertEquals(listOf(1, false), listOf(asked.size, results.isDone))
    val from = System.nanoTime()
    stopped.complete(Unit)
    val failure = org.junit.jupiter.api.Assertions.assertThrows(java.util.concurrent.ExecutionException::class.java) { results.get(10, java.util.concurrent.TimeUnit.SECONDS) }
    assertTrue(failure.cause is java.util.concurrent.CancellationException, failure.cause.toString())
    assertTrue(java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - from) < 5_000)
    assertEquals(1, asked.size)
    // Both worktrees are there, each with its thread, and nothing is left in the notes.
    assertEquals(listOf(first.worktreePath, second.worktreePath), listOf(store.get(first.id)?.worktreePath, store.get(second.id)?.worktreePath))
    assertTrue(Path.of(first.worktreePath!!).exists() && Path.of(second.worktreePath!!).exists())
    assertEquals(emptyList<String>(), records.list().map { it.path })
  }

  @Test
  fun `the file of the notes goes with its last note`() = withFixture {
    val file = home.resolve("left-worktrees.json")
    records.add(LeftWorktree("a", "A", repo.toString(), "/w/a", "j3/a"))
    records.add(LeftWorktree("b", "B", repo.toString(), "/w/b", "j3/b"))
    records.remove("/w/a")
    assertEquals(listOf(true, listOf("/w/b")), listOf(file.exists(), records.list().map { it.path }))
    records.remove("/w/b")
    assertEquals(listOf(false, emptyList<String>()), listOf(file.exists(), records.list().map { it.path }))
    // A note after that makes the file anew.
    assertTrue(records.add(LeftWorktree("c", "C", repo.toString(), "/w/c", "j3/c")))
    assertEquals(listOf("/w/c"), records.list().map { it.path })
  }

  @Test
  fun `a worktree that goes back to its thread in the running app only stays in j3's notes`() = withFixture {
    val thread = settledThread("Half back")
    val blocker = home.resolve("threads").resolve(thread.id).resolve("thread.json.tmp")
    val failing = WorktreeCleaner(store, records, { listOf(repo.toString()) }, manager, beforeGit = {
      // The thread's file says by now that it has no worktree. git refuses the removal, and the file cannot be written again.
      Files.writeString(Path.of(thread.worktreePath!!, "late.txt"), "x\n")
      Files.createDirectories(blocker.resolve("x"))
    })
    assertFalse(failing.clean(both).single().removed)
    assertEquals(thread.worktreePath, store.get(thread.id)?.worktreePath)
    Files.delete(blocker.resolve("x"))
    Files.delete(blocker)
    // After a restart the thread does not name the worktree: the note does.
    assertNull(ThreadStore().get(thread.id)?.worktreePath)
    assertEquals(listOf(thread.worktreePath), records.list().map { it.path })
  }

  @Test
  fun `a session that cannot be closed leaves the worktree with its thread`() = withFixture {
    val thread = settledThread("Stuck session")
    val stuck = WorktreeCleaner(store, records, { listOf(repo.toString()) }, manager, closeSession = { error("its agent did not stop") })
    val result = stuck.clean(both).single()
    assertFalse(result.removed)
    assertTrue(result.problem.orEmpty().contains("its agent did not stop"), result.problem)
    assertTrue(Path.of(thread.worktreePath!!).exists())
    assertEquals(thread.worktreePath, store.get(thread.id)?.worktreePath)
  }

  @Test
  fun `a worktree that was not removed and whose thread is in use or gone by then stays in j3's notes`() = withFixture {
    val reopened = settledThread("Reopened")
    val reopening = WorktreeCleaner(store, records, { listOf(repo.toString()) }, manager, beforeGit = {
      Files.writeString(Path.of(reopened.worktreePath!!, "late.txt"), "x\n")
      store.update(reopened.id) { it.copy(state = ThreadState.IDLE) }
    })
    assertFalse(reopening.clean(both).single().removed)
    assertNull(store.get(reopened.id)?.worktreePath)
    assertEquals(listOf(reopened.worktreePath), records.list().map { it.path })
    assertEquals(listOf(reopened.id to "j3/reopened"), records.list().map { it.threadId to it.branch })
    // The thread is there and no longer names the worktree: the note is what lists it, also after a restart.
    assertEquals(listOf(reopened.worktreePath to CleanupCause.LEFT), cleaner.plan(both).map { it.worktree.path to it.worktree.cause })
    assertTrue(cleaner.plan(both).single().keep.orEmpty().contains("uncommitted or untracked file"))
    val restarted = WorktreeCleaner(ThreadStore(), LeftWorktrees(home.resolve("left-worktrees.json")), { listOf(repo.toString()) }, manager)
    assertEquals(listOf(reopened.worktreePath), restarted.plan(setOf(CleanupCause.DELETED)).map { it.worktree.path })
    assertEquals(emptyList<String>(), restarted.plan(setOf(CleanupCause.SETTLED)).map { it.worktree.path })
    // Once nothing in it would be lost it is removed, with the thread still there, and the note goes.
    Files.delete(Path.of(reopened.worktreePath!!, "late.txt"))
    val again = settledThread("Left clean")
    val leaving = WorktreeCleaner(store, records, { listOf(repo.toString()) }, manager, beforeGit = {
      Files.writeString(Path.of(again.worktreePath!!, "late.txt"), "x\n")
      store.update(again.id) { it.copy(state = ThreadState.IDLE) }
    })
    assertEquals(listOf(true, false), leaving.clean(both).sortedBy { it.item.worktree.path != reopened.worktreePath }.map { it.removed })
    assertFalse(Path.of(reopened.worktreePath!!).exists())
    assertEquals(listOf(again.worktreePath), records.list().map { it.path })
    Files.delete(Path.of(again.worktreePath!!, "late.txt"))
    assertEquals(listOf(true), cleaner.clean(both).map { it.removed })
    assertEquals(emptyList<LeftWorktree>(), records.list())
    assertTrue(store.get(reopened.id) != null && store.get(again.id) != null)
    store.delete(reopened.id)
    store.delete(again.id)

    val deleted = settledThread("Deleted meanwhile")
    val deleting = WorktreeCleaner(store, records, { listOf(repo.toString()) }, manager, beforeGit = {
      Files.writeString(Path.of(deleted.worktreePath!!, "late.txt"), "x\n")
      store.delete(deleted.id)
    })
    assertFalse(deleting.clean(setOf(CleanupCause.SETTLED)).single().removed)
    assertEquals(listOf(deleted.worktreePath), records.list().map { it.path })
    // It is the worktree of a deleted thread now: a clean-up lists it, and keeps it for what is in it.
    assertEquals(listOf(deleted.worktreePath to CleanupCause.DELETED), cleaner.plan(both).map { it.worktree.path to it.worktree.cause })
    assertTrue(cleaner.plan(both).single().keep != null)
  }

  @Test
  fun `a worktree is not taken from its thread when j3 cannot note it first`() = withFixture {
    val thread = settledThread("No note")
    Files.writeString(home.resolve("left-worktrees.json"), "{ not a list")
    val result = cleaner.clean(both).single()
    assertFalse(result.removed)
    assertTrue(result.problem != null)
    assertTrue(Path.of(thread.worktreePath!!).exists())
    assertEquals(thread.worktreePath, store.get(thread.id)?.worktreePath)
    assertEquals("{ not a list", Files.readString(home.resolve("left-worktrees.json")))
  }

  @Test
  fun `a thread with a worktree is not deleted when the note of the worktree cannot be written`() = withFixture {
    val thread = settledThread("Keep me")
    Files.writeString(home.resolve("left-worktrees.json"), "{ not a list")
    val failure = org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException::class.java) { deleteRecording(store, records, thread.id) }
    assertTrue(failure.message.orEmpty().contains("worktree"), failure.message)
    assertEquals(thread.worktreePath, store.get(thread.id)?.worktreePath)
    assertTrue(home.resolve("threads").resolve(thread.id).resolve("thread.json").exists())
  }

  @Test
  fun `the note of a deleted thread's worktree is written before the thread goes, and taken back when the deletion fails`() = withFixture {
    var atMove: List<String>? = null
    val failing = ThreadStore(root = home.resolve("threads2"), moveFolder = { _, _ ->
      atMove = records.list().map { it.path }
      throw java.io.IOException("the disk refused")
    })
    val created = failing.create(repo.toString(), "replay", null, "Stays", wantsWorktree = true)
    failing.update(created.id) { it.copy(worktreePath = "/w/stays", branch = "j3/stays") }
    org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException::class.java) { deleteRecording(failing, records, created.id) }
    assertEquals(listOf("/w/stays"), atMove)
    assertEquals("/w/stays", failing.get(created.id)?.worktreePath)
    assertEquals(emptyList<LeftWorktree>(), records.list())
  }

  // --- settling by hand goes by the same rule -------------------------------------------------------------------------

  @Test
  fun `a settled thread's worktree that the rule lets go is asked about`() {
    val threads = listOf(thread("a", ThreadState.SETTLED, "/w/a"), thread("b", ThreadState.SETTLED, "/w/b"))
    val items = plan(threads, emptyList()) { clean.copy(status = WorktreeStatus(true, 0, 0, ignoredEntries = 2)) }
    val offer = settleOffer(items, "a")
    assertTrue(offer is SettleOffer.Ask, offer.toString())
    val item = (offer as SettleOffer.Ask).item
    assertEquals("/w/a", item.worktree.path)
    assertEquals(
      "The worktree of \u201cThread a\u201d has nothing uncommitted and no commits that exist only there. Remove its folder? The branch j3/a is kept." +
      "\n\n2 ignored files or folders in it (build output, or local files such as .env) will be deleted with it.",
      settleQuestion(item),
    )
    assertEquals(
      "The worktree of \u201cThread a\u201d has nothing uncommitted and no commits that exist only there. Remove its folder? The branch j3/a is kept.",
      settleQuestion(item.copy(ignoredEntries = 0)),
    )
  }

  @Test
  fun `a settled thread's worktree that the rule keeps is not asked about, and the reason is given`() {
    // Clean, and still kept: the older checks of the settle question would have offered each of these.
    val used = listOf(thread("a", ThreadState.SETTLED, "/w/a"), thread("b", ThreadState.IDLE, "/w/a"))
    assertEquals(SettleOffer.Kept("The thread \u201cThread b\u201d works in it."), settleOffer(plan(used, emptyList()), "a"))
    val settled = listOf(thread("a", ThreadState.SETTLED, "/w/a"))
    assertEquals(SettleOffer.Kept("It is on the branch main. j3 made it on j3/a."), settleOffer(plan(settled, emptyList()) { clean.copy(branch = "main") }, "a"))
    assertEquals(SettleOffer.Kept("It is the folder of the project /w/a."), settleOffer(plan(settled, emptyList(), projects = listOf("/src/app", "/w/a")), "a"))
    assertEquals(SettleOffer.Kept("It is a link to another place."), settleOffer(plan(settled, emptyList()) { clean.copy(link = true) }, "a"))
    assertEquals(
      SettleOffer.Kept("2 uncommitted or untracked files"),
      settleOffer(plan(settled, emptyList()) { clean.copy(status = WorktreeStatus(true, 2, 0)) }, "a"),
    )
  }

  @Test
  fun `nothing is asked or said when the thread has no worktree to look at`() {
    // A turn runs: the thread is no candidate.
    assertEquals(SettleOffer.None, settleOffer(plan(listOf(thread("a", ThreadState.SETTLED, "/w/a", turnStartedAt = 5)), emptyList()), "a"))
    // The folder is gone.
    assertEquals(SettleOffer.None, settleOffer(plan(listOf(thread("a", ThreadState.SETTLED, "/w/a")), emptyList()) { clean.copy(exists = false) }, "a"))
    // Another thread's worktree, and the note of a deleted thread with the same id, are not this thread's.
    assertEquals(SettleOffer.None, settleOffer(plan(listOf(thread("b", ThreadState.SETTLED, "/w/b")), listOf(left("a", "/w/a"))), "a"))
  }

  // --- issue 10: a project taken out of j3 ---------------------------------------------------------------------

  @Test
  fun `issue 10 - the clean-up knows the removed folders as projects too`() {
    assertEquals(listOf("/src/app", "/w/shop"), cleanupProjects(listOf("/src/app"), listOf("/w/shop", "/src/app/")))
  }

  @Test
  fun `issue 10 - a settled thread of a removed project has its clean worktree removed, as with the project in j3`() {
    val threads = listOf(thread("a", ThreadState.SETTLED, "/w/.trees/a", project = "/w/shop"))
    val inJ3 = plan(threads, emptyList(), projects = listOf("/w/shop")).single()
    val removed = plan(threads, emptyList(), projects = cleanupProjects(emptyList(), listOf("/w/shop"))).single()
    assertNull(inJ3.keep)
    assertEquals(inJ3, removed)
  }

  @Test
  fun `issue 10 - with an uncommitted file it is kept for the same reason`() {
    val threads = listOf(thread("a", ThreadState.SETTLED, "/w/.trees/a", project = "/w/shop"))
    val dirty = { _: String -> clean.copy(status = WorktreeStatus(true, 1, 0)) }
    val inJ3 = plan(threads, emptyList(), listOf("/w/shop"), dirty).single()
    val removed = plan(threads, emptyList(), cleanupProjects(emptyList(), listOf("/w/shop")), dirty).single()
    assertEquals("1 uncommitted or untracked file", removed.keep)
    assertEquals(inJ3, removed)
  }

  @Test
  fun `issue 10 - a worktree in a removed folder that has no thread now is kept, as it was before the removal`() {
    val record = left("d", "/w/shop/.trees/d", project = "/src/other")
    val before = WorktreeCleanup.plan(emptyList(), listOf(record), listOf("/w/shop"), both, onOwnBranch { clean }).single().keep
    val after = WorktreeCleanup.plan(emptyList(), listOf(record), cleanupProjects(emptyList(), listOf("/w/shop")), both, onOwnBranch { clean }).single().keep
    assertEquals("It lies in the project /w/shop.", after)
    assertEquals(before, after)
  }
}
