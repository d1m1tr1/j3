package j3.review

import j3.agents.AgentEvent
import j3.agents.agentTest
import j3.checkpoints.Checkpoints
import j3.checkpoints.ComparisonResult
import j3.checkpoints.HeadSeen
import j3.checkpoints.TakeResult
import j3.checkpoints.checkpointTest
import j3.sessions.ThreadSessionOwnTurnTest
import j3.sessions.subagentEvents
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.worktrees.git
import j3.worktrees.gitRepo
import kotlinx.coroutines.CoroutineScope
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** What j3 finds in the folder after a message to a reviewer, and what it says of it (#93). */
class ReviewComparisonTest {
  // --- the words ---------------------------------------------------------------------------------------------------------

  private fun changed(vararg paths: String, gap: LookGap? = null, moved: Boolean = false, others: List<LookOther> = emptyList()) =
    FolderLook(0, 1, paths.toList(), paths.size, moved, others, gap, looked = true)

  @Test
  fun `each thing that was found has its sentence, in one order, and nothing found says nothing`() {
    assertEquals(null, lookLine(FolderLook(0, looked = true)))
    assertEquals("Files changed during this review: Totals.kt. j3 cannot tell who changed them.", lookLine(changed("src/Totals.kt")))
    assertEquals("Files changed during this review: Cart.kt, Totals.kt. j3 cannot tell who changed them.", lookLine(changed("src/Cart.kt", "src/Totals.kt")))
    assertEquals("Files changed during this review: a/Totals.kt, b/Totals.kt. j3 cannot tell who changed them.", lookLine(changed("a/Totals.kt", "b/Totals.kt")))
    assertEquals("3 files changed during this review. j3 cannot tell who changed them.", lookLine(changed("a", "b", "c")))
    val plan = LookOther("t", "Plan the release")
    assertEquals(
      "Files changed during this review: a. j3 cannot tell who changed them. The thread “Plan the release” worked in this folder too. The folder is at another commit or branch than before this review. j3 could not check to the end.",
      lookLine(changed("a", gap = LookGap.TIME, moved = true, others = listOf(plan))),
    )
    assertEquals("The folder is at another commit or branch than before this review.", lookLine(changed(moved = true)))
    assertEquals("Files changed during this review: a. j3 cannot tell who changed them. 2 other threads worked in this folder too.", lookLine(changed("a", others = listOf(plan, LookOther("u", "Totals")))))
    assertEquals(null, lookLine(changed(others = listOf(plan))), "another thread is of no interest where nothing differs")
    val start = "j3 could not check whether files changed during this review: "
    assertEquals(start + "it took too long.", lookLine(FolderLook(gap = LookGap.TIME)))
    assertEquals(start + "j3 keeps no snapshots of this folder.", lookLine(FolderLook(gap = LookGap.NO_SNAPSHOTS)))
    assertEquals(start + "j3 was closed meanwhile.", lookLine(FolderLook(gap = LookGap.CLOSED)))
    assertEquals(start + "the folder could not be compared.", lookLine(FolderLook(gap = LookGap.FAILED)))
    assertEquals("j3 could not check to the end whether files changed during this review.", lookLine(changed(gap = LookGap.FAILED)))
  }

  @Test
  fun `a later look adds and takes nothing away, and no more than 50 paths are kept`() {
    val first = lookAdded(FolderLook(0), LookFound(listOf("a"), false, 1), setOf("a"), emptyList())
    // It is as before again: what was seen stays said, with the snapshot that shows it.
    val second = lookAdded(first, LookFound(emptyList(), true, 2), setOf("a"), listOf(LookOther("t", "T")))
    assertEquals(FolderLook(0, 1, listOf("a"), 1, true, listOf(LookOther("t", "T")), looked = true), second)
    val many = List(70) { "f$it" }
    val third = lookAdded(second, LookFound(many, false, 3), many.toSet() + "a", listOf(LookOther("t", "T")))
    assertEquals(listOf(71, 50, 3, 1), listOf(third.count, third.paths.size, third.to, third.others.size))
  }

  // --- the folder ---------------------------------------------------------------------------------------------------------

  private fun Checkpoints.taken(label: String) = (tryTake(label) as TakeResult.Done).taken.snapshot

  /** What a comparison says after [change] in a repository with the files `kept.txt` and `old.txt`, tracked, and an ignored `.env`. */
  private fun differs(change: (Path) -> Unit): Set<String> {
    var paths: Set<String>? = null
    checkpointTest { home ->
      val repo = gitRepo(home.toRealPath().resolve("repo"))
      Files.writeString(repo.resolve(".gitignore"), ".env\nbuild/\n")
      Files.writeString(repo.resolve(".env"), "A=1\n")
      Files.writeString(repo.resolve("kept.txt"), "one\n")
      Files.writeString(repo.resolve("old.txt"), "old\n")
      git(repo, "add", "-A"); git(repo, "commit", "-q", "-m", "second")
      val checkpoints = Checkpoints("t-1", repo)
      val before = checkpoints.taken("before")
      change(repo)
      paths = (checkpoints.compare(before, checkpoints.taken("after")) as ComparisonResult.Done).paths.toSet()
    }
    return paths!!
  }

  @Test
  fun `what counts as changed, and what does not`() {
    assertEquals(emptySet<String>(), differs {})
    assertEquals(setOf("kept.txt"), differs { Files.writeString(it.resolve("kept.txt"), "two\n") })
    assertEquals(setOf("new.txt"), differs { Files.writeString(it.resolve("new.txt"), "n\n") })
    assertEquals(setOf("old.txt"), differs { Files.delete(it.resolve("old.txt")) })
    assertEquals(setOf("old.txt", "moved.txt"), differs { Files.move(it.resolve("old.txt"), it.resolve("moved.txt")) }, "a renamed file is two paths")
    assertEquals(setOf("kept.txt"), differs { it.resolve("kept.txt").toFile().setExecutable(true) })
    assertEquals(emptySet<String>(), differs { Files.writeString(it.resolve(".env"), "A=2\n") }, "git ignores it")
    assertEquals(setOf("old.txt"), differs { Files.delete(it.resolve("old.txt")); Files.createDirectory(it.resolve("old.txt")) }, "an empty folder in its place is not the file")
    // Out of git's sight and still there: not changed. The file that says so is.
    assertEquals(setOf(".gitignore"), differs { Files.writeString(it.resolve(".gitignore"), ".env\nold.txt\n"); git(it, "rm", "-q", "--cached", "old.txt") })
    // Seen by git for the first time: j3 cannot know that it was there.
    assertEquals(setOf(".gitignore", ".env"), differs { Files.writeString(it.resolve(".gitignore"), "build/\n") })
  }

  @Test
  fun `the commit and the branch are read apart, and a failure is never an empty answer`() = checkpointTest { home ->
    val repo = home.toRealPath().resolve("repo")
    Files.createDirectories(repo)
    git(repo, "init", "-q", "-b", "main")
    val checkpoints = Checkpoints("t-1", repo)
    assertEquals(HeadSeen("refs/heads/main", null), checkpoints.head(), "no commit yet")
    gitRepo(repo)
    val first = checkpoints.head()!!
    assertEquals("refs/heads/main", first.branch)
    git(repo, "checkout", "-q", "-b", "other")
    assertEquals(HeadSeen("refs/heads/other", first.commit), checkpoints.head(), "another branch at the same commit")
    git(repo, "checkout", "-q", "--detach")
    assertEquals(HeadSeen(null, first.commit), checkpoints.head())
    val plain = Files.createDirectories(home.resolve("plain"))
    assertEquals(null, Checkpoints("t-1", plain).head())
    assertEquals(TakeResult.Unavailable, Checkpoints("t-1", plain).tryTake("x"))
    // Two snapshots of which git knows one no more.
    val one = checkpoints.taken("one")
    val gone = one.copy(commit = "0123456789012345678901234567890123456789")
    assertEquals(ComparisonResult.Failed, checkpoints.compare(one, gone))
    // Over the limit of names.
    repeat(40) { Files.writeString(repo.resolve("file-$it.txt"), "x") }
    assertEquals(ComparisonResult.Failed, checkpoints.compare(one, checkpoints.taken("two"), maxBytes = 200))
  }

  // --- a review in a session -------------------------------------------------------------------------------------------------

  private val ended = listOf(AgentEvent.MessageChunk("done"), AgentEvent.TurnEnded("end_turn"))

  private class Rig(val f: ThreadSessionOwnTurnTest.Fixture, val repo: Path) {
    val line get() = looked()?.text
    fun looked() = f.items().filterIsInstance<TranscriptItem.Notice>().lastOrNull { it.look != null }
    fun lines() = f.items().filterIsInstance<TranscriptItem.Notice>().filter { it.look != null }
    fun write(name: String, text: String = "changed\n") { Files.writeString(repo.resolve(name), text) }
    suspend fun says(text: String) {
      f.session.send(text)
      f.session.awaitSnapshots()
    }
  }

  private fun review(repository: Boolean = true, isReview: Boolean = true, turn: (Rig, String) -> List<AgentEvent> = { _, _ -> ended }, test: suspend CoroutineScope.(Rig) -> Unit) = checkpointTest { home ->
    agentTest { background ->
      val repo = home.toRealPath().resolve("repo").also { if (repository) gitRepo(it) else Files.createDirectories(it) }
      lateinit var rig: Rig
      val f = ThreadSessionOwnTurnTest.fixture(background, folder = repo.toString(), turn = { turn(rig, it) })
      rig = Rig(f, repo)
      if (isReview) f.store.update(f.id) { it.copy(reviewOf = ReviewOf("other", "Totals", "")) }
      try { test(rig) } finally { f.session.close() }
    }
  }

  @Test
  fun `a review in which nothing changed says nothing, and one in which a file did has one line under the reply`() {
    review { r ->
      r.says("review")
      assertEquals(null, r.line)
      assertEquals(null, r.f.thread().lookDue)
    }
    review(turn = { r, _ -> r.write("Totals.kt"); ended }) { r ->
      r.says("review")
      assertEquals("Files changed during this review: Totals.kt. j3 cannot tell who changed them.", r.line)
      assertEquals(r.looked(), r.f.items().last())
      assertTrue(r.looked()!!.look!!.shows)
      // Kept with the thread, and a second message has a line of its own.
      assertEquals(r.looked(), ThreadStore().transcript(r.f.id).last { (it as? TranscriptItem.Notice)?.look != null })
      r.write("mine.txt")
      r.says("again")
      assertEquals(1, r.lines().size, "the user's change between two messages is of no review, and the agent wrote the same bytes")
    }
    // A thread that is no review says nothing of the kind.
    review(isReview = false, turn = { r, _ -> r.write("Totals.kt"); ended }) { r ->
      r.says("go")
      assertEquals(emptyList<TranscriptItem.Notice>(), r.lines())
    }
  }

  @Test
  fun `a commit with the same files, a folder without snapshots and one that takes too long have their lines`() {
    review(turn = { r, _ -> git(r.repo, "commit", "-q", "--allow-empty", "-m", "more"); ended }) { r ->
      r.says("review")
      assertEquals("The folder is at another commit or branch than before this review.", r.line)
      assertEquals(false, r.looked()!!.look!!.shows)
    }
    review(repository = false) { r ->
      r.says("review")
      assertEquals("j3 could not check whether files changed during this review: j3 keeps no snapshots of this folder.", r.line)
    }
    review { r ->
      r.f.session.snapshotLimitMs = 0
      r.says("review")
      assertEquals("j3 could not check whether files changed during this review: it took too long.", r.line)
    }
  }

  @Test
  fun `another thread that worked in the folder is named, one that did not is not`() = review(turn = { r, _ ->
    r.write("Totals.kt")
    fun thread(title: String, folder: String, change: (j3.threads.J3Thread) -> j3.threads.J3Thread) = r.f.store.update(r.f.store.create(folder, "claude", null, title).id, change)
    thread("Plan the release", r.repo.toString()) { it.copy(finishedAt = System.currentTimeMillis()) }
    thread("Quiet", r.repo.toString()) { it.copy(finishedAt = 5) }
    thread("Elsewhere", "/tmp") { it.copy(finishedAt = System.currentTimeMillis()) }
    ended
  }) { r ->
    r.says("review")
    assertEquals("Files changed during this review: Totals.kt. j3 cannot tell who changed them. The thread “Plan the release” worked in this folder too.", r.line)
  }

  @Test
  fun `a turn that the agent begins by itself is looked at beside the same first snapshot, and what was seen stays said`() = review(turn = { r, _ -> r.write("a.txt"); ended }) { r ->
    r.says("review")
    assertEquals("Files changed during this review: a.txt. j3 cannot tell who changed them.", r.line)
    val own = r.f.agent().wake()
    own.send(AgentEvent.MessageChunk("more"))
    r.f.await("it runs") { r.f.thread().lookDue != null }
    Files.delete(r.repo.resolve("a.txt"))
    r.write("b.txt")
    own.finish()
    r.f.awaitIdle()
    r.f.session.awaitSnapshots()
    assertEquals("Files changed during this review: a.txt, b.txt. j3 cannot tell who changed them.", r.line)
    assertEquals(1, r.lines().size)
    assertEquals(null, r.f.thread().lookDue)
  }

  @Test
  fun `work in the background is looked at when it has ended, and the reply waits for none of it`() = review(turn = { _, _ -> subagentEvents() + ended }) { r ->
    r.says("review")
    assertEquals(null, r.line)
    assertEquals(LookDue(1, again = true), r.f.thread().lookDue)
    r.write("late.txt")
    r.f.agent().stepsRead(AgentEvent.BackgroundReported(j3.threads.TRIAL_AGENT))
    r.f.await("it is looked at") { r.f.thread().lookDue == null }
    r.f.session.awaitSnapshots()
    assertEquals("Files changed during this review: late.txt. j3 cannot tell who changed them.", r.line)
  }

  @Test
  fun `the next message ends the time of the one before, whose work still runs`() = review(turn = { _, text -> if (text == "review") subagentEvents() + ended else ended }) { r ->
    r.says("review")
    r.write("late.txt")
    r.says("and this")
    assertEquals(listOf("t1-looked"), r.lines().map { it.key })
    assertEquals("Files changed during this review: late.txt. j3 cannot tell who changed them.", r.line)
  }

  @Test
  fun `a next message that never went leaves the work of the one before to be looked at`() = review(turn = { _, _ -> subagentEvents() + ended }) { r ->
    r.says("review")
    val looks = j3.sessions.ReviewLooks(r.f.id, r.f.store, { Checkpoints(r.f.id, Path.of(it)) })
    val checkpoints = Checkpoints(r.f.id, r.repo)
    looks.begin(1, r.repo.toString(), checkpoints.tryTake("before turn 1"))
    looks.look(1, checkpoints.tryTake("after turn 1"), runs = true)
    looks.look(1, checkpoints.tryTake("before turn 2"), runs = true)
    looks.begin(2, r.repo.toString(), checkpoints.tryTake("before turn 2"))
    assertEquals(2, looks.open)
    assertEquals(1, looks.forget(2))
    assertEquals(1 to LookDue(1, again = true), looks.open to r.f.thread().lookDue)
    r.write("late.txt")
    looks.look(1, checkpoints.tryTake("after the work"), runs = false)
    assertEquals("Files changed during this review: late.txt. j3 cannot tell who changed them.", r.line)
    // One that went ends the time of the one before for good.
    looks.reopen(1)
    looks.begin(2, r.repo.toString(), checkpoints.tryTake("before turn 2"))
    looks.look(2, checkpoints.tryTake("after turn 2"), runs = false)
    assertEquals(null, looks.forget(2))
  }

  /** A message with a file that the agent does not take: it waits in the queue again. */
  private suspend fun Rig.refused(meanwhile: suspend () -> Unit = {}) {
    f.agent().checks = { meanwhile(); "This agent does not take this file." }
    val file = Files.writeString(repo.resolveSibling("note.txt"), "x")
    f.session.submit(j3.agents.Message("and this", listOf(j3.agents.Attachment(file.toString(), "note.txt", j3.agents.AttachmentKind.FILE))), onWaiting = {})
    f.await("it is refused") { f.items().any { it is TranscriptItem.Notice && it.isError } && !f.session.busy }
    f.session.awaitSnapshots()
  }

  private fun Rig.labels() = Checkpoints(f.id, repo).list().map { it.label }

  @Test
  fun `a next message whose file the agent refuses leaves the work of the one before to be looked at`() = review(turn = { _, _ -> subagentEvents() + ended }) { r ->
    r.says("review")
    r.refused()
    assertEquals(LookDue(1, again = true), r.f.thread().lookDue)
    r.write("late.txt")
    r.f.agent().stepsRead(AgentEvent.BackgroundReported(j3.threads.TRIAL_AGENT))
    r.f.await("it is looked at") { r.f.thread().lookDue == null }
    r.f.session.awaitSnapshots()
    assertEquals(listOf("t1-looked" to "Files changed during this review: late.txt. j3 cannot tell who changed them."), r.lines().map { it.key to it.text })
    assertEquals(1, r.labels().count { it == "after the work of turn 1" })
  }

  @Test
  fun `work that ends while a message is refused is looked at once`() = review(turn = { _, _ -> subagentEvents() + ended }) { r ->
    r.says("review")
    r.refused {
      r.write("late.txt")
      r.f.agent().stepsRead(AgentEvent.BackgroundReported(j3.threads.TRIAL_AGENT))
      r.f.await("the work has ended") { r.f.thread().liveWork == 0 }
    }
    r.f.await("it is looked at") { r.f.thread().lookDue == null }
    r.f.session.awaitSnapshots()
    assertEquals(listOf("t1-looked"), r.lines().map { it.key })
    assertEquals(1, r.labels().count { it == "after the work of turn 1" })
  }

  @Test
  fun `one end of the work has one look, whoever comes first`() = review { r ->
    val looks = j3.sessions.ReviewLooks(r.f.id, r.f.store, { Checkpoints(r.f.id, Path.of(it)) })
    val checkpoints = Checkpoints(r.f.id, r.repo)
    looks.begin(1, r.repo.toString(), checkpoints.tryTake("before turn 1"))
    assertEquals(false, looks.claim(1), "nothing was left running")
    looks.look(1, checkpoints.tryTake("after turn 1"), runs = true)
    looks.begin(2, r.repo.toString(), checkpoints.tryTake("before turn 2"))
    assertEquals(false, looks.claim(1), "another message is on its way")
    looks.forget(2)
    assertEquals(listOf(true, false), listOf(looks.claim(1), looks.claim(1)))
  }

  @Test
  fun `work whose end nobody told is said, also when its agent went before the look`() = review(turn = { _, _ -> subagentEvents() + ended }) { r ->
    r.says("review")
    r.f.session.close()
    r.f.await("it is looked at") { r.line != null }
    assertEquals("j3 could not check to the end whether files changed during this review.", r.line)
  }

  @Test
  fun `a look that takes too long is said, and the next message does not wait for it`() = review { r ->
    r.f.session.lookLimitMs = 0
    r.says("review")
    assertEquals("j3 could not check whether files changed during this review: it took too long.", r.line)
  }

  @Test
  fun `the two snapshots of a line are kept when old ones are dropped`() = review(turn = { r, _ -> r.write("a.txt"); ended }) { r ->
    r.says("review")
    val look = r.looked()!!.look!!
    val checkpoints = Checkpoints(r.f.id, r.repo)
    repeat(3) { r.write("more-$it.txt"); checkpoints.snapshot("more $it") }
    val keep = j3.sessions.ReviewLooks(r.f.id, r.f.store, { checkpoints }).referred(r.f.items())
    assertEquals(setOf(look.from, look.to), keep)
    checkpoints.prune(keep, cap = 1)
    assertTrue(checkpoints.list().map { it.index }.containsAll(listOf(look.from, look.to)))
    assertEquals(listOf("a.txt"), r.f.session.compareLook(look)!!.paths)
  }

  @Test
  fun `after j3 was closed in the middle there is no second look, and the line says so once`() = checkpointTest { home ->
    agentTest { background ->
      for (again in listOf(false, true)) {
        val repo = gitRepo(home.toRealPath().resolve("repo-$again"))
        val f = ThreadSessionOwnTurnTest.fixture(background, folder = repo.toString())
        f.store.update(f.id) { it.copy(reviewOf = ReviewOf("other", "Totals", "")) }
        f.store.append(f.id, TranscriptItem.UserMessage("t1-u", "review"))
        f.store.setLookDue(f.id, LookDue(1, again))
        fun session() = j3.sessions.ThreadSession(f.id, f.store, j3.agents.AgentDefinitions.replay, background)
        repeat(2) { session().also { it.awaitSnapshots() }.close() }
        val lines = f.notices().filter { it.look != null }
        assertEquals(listOf(if (again) "j3 could not check to the end whether files changed during this review." else "j3 could not check whether files changed during this review: j3 was closed meanwhile."), lines.map { it.text })
        assertEquals(null, f.thread().lookDue)
      }
    }
  }

  @Test
  fun `a line whose snapshots went loses its link and stays`() = review(turn = { r, _ -> r.write("a.txt", r.f.items().size.toString()); ended }) { r ->
    r.says("review")
    val line = r.line
    assertTrue(r.looked()!!.look!!.shows)
    r.says("again")
    // Newer ones are there, and its two are gone, as when a thread has more than it can keep.
    for (index in 0..1) git(r.repo, "update-ref", "-d", "refs/j3/${r.f.id}/$index")
    r.says("once more")
    val first = r.f.items().first { it.key == "t1-looked" } as TranscriptItem.Notice
    assertEquals(line to false, first.text to first.look!!.shows)
  }
}
