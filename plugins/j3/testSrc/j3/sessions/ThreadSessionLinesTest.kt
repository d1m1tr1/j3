package j3.sessions

import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.threads.ThreadStore
import j3.withTempHome
import j3.worktrees.WorktreeManager
import j3.worktrees.gitRepo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/** The added and removed lines a turn leaves on its thread, for the thread list. */
class ThreadSessionLinesTest {
  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val project: Path) {
    fun lines() = store.get(id)!!.let { thread -> thread.linesAdded?.let { added -> thread.linesRemoved?.let { removed -> added to removed } } }
    suspend fun awaitLines(wanted: Pair<Int, Int>?) = withTimeout(10_000) { while (lines() != wanted) delay(10) }
  }

  private fun fixture(background: CoroutineScope, home: Path, repository: Boolean): Fixture {
    val real = home.toRealPath()
    val project = real.resolve("src").resolve("postplan")
    if (repository) gitRepo(project) else Files.createDirectories(project)
    val store = ThreadStore()
    val id = store.create(project.toString(), "replay", null, "New thread").id
    return Fixture(store, id, ThreadSession(id, store, AgentDefinitions.replay, background, WorktreeManager(real.resolve("worktrees"))), project)
  }

  @Test
  fun `a turn leaves the added and removed lines since the thread started on the thread`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, repository = true)
      f.session.send("pwd")
      f.awaitLines(0 to 0)
      // What an agent would do in its turn: Replay writes no files, so the test does, while the turn waits for an answer.
      // Between two turns the files would be of neither, once the snapshot after the first is taken.
      val turn = background.launch { f.session.send("showcase") }
      withTimeout(10_000) { while (f.store.get(f.id)!!.state != j3.threads.ThreadState.WAITING) delay(10) }
      Files.writeString(f.project.resolve("README.md"), "hello again\nand more\n")
      Files.writeString(f.project.resolve("notes.txt"), "one\ntwo\nthree\n")
      val asked = f.store.transcript(f.id).filterIsInstance<j3.threads.TranscriptItem.Permission>().single { !it.resolved }
      f.session.answer(asked.key, asked.choices.first { !it.allows }.id, asked.revision)
      turn.join()
      val updatedAt = f.store.get(f.id)!!.updatedAt
      f.awaitLines(5 to 1)
      // On disk too.
      assertEquals(5 to 1, ThreadStore().get(f.id)!!.let { it.linesAdded to it.linesRemoved })
      // The document that the turn changed is kept with it too, a moment later or before (#100).
      kotlinx.coroutines.withTimeout(10_000) { while (f.store.get(f.id)!!.turnArtifacts.none { record -> record.files.any { it.path == "README.md" } }) delay(10) }
      assertEquals(f.store.get(f.id)!!.turnArtifacts, ThreadStore().get(f.id)!!.turnArtifacts)
      // Neither is something that happened to the thread: its last update is still the end of the turn.
      assertEquals(updatedAt, f.store.get(f.id)!!.updatedAt)
    }
  }

  @Test
  fun `a folder that is not a repository leaves no counts, and nothing is said about it in the thread`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, repository = false)
      f.session.send("pwd")
      delay(300)
      assertNull(f.lines())
      assertEquals(emptyList<Any>(), f.store.transcript(f.id).filterIsInstance<j3.threads.TranscriptItem.Notice>())
    }
  }

  @OptIn(ExperimentalPathApi::class)
  @Test
  fun `counts are taken off a thread whose folder stopped being a repository, or is gone`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, repository = true)
      f.session.send("pwd")
      f.awaitLines(0 to 0)
      f.project.resolve(".git").deleteRecursively()
      f.session.send("pwd")
      f.awaitLines(null)
    }
  }

  @Test
  fun `a count that is running when the session's scope ends is stopped and writes nothing`() = withTempHome { home ->
    agentTest { background ->
      val real = home.toRealPath()
      val project = gitRepo(real.resolve("src").resolve("postplan"))
      val store = ThreadStore()
      val id = store.create(project.toString(), "replay", null, "New thread").id
      val scope = CoroutineScope(kotlinx.coroutines.Dispatchers.Default + kotlinx.coroutines.SupervisorJob())
      val counting = kotlinx.coroutines.CompletableDeferred<Unit>()
      val interrupted = kotlinx.coroutines.CompletableDeferred<Boolean>()
      val session = ThreadSession(id, store, AgentDefinitions.replay, scope, WorktreeManager(real.resolve("worktrees")), countLines = { _, _ ->
        counting.complete(Unit)
        // Stands in for a git that takes its time.
        try { Thread.sleep(30_000); interrupted.complete(false) } catch (e: InterruptedException) { interrupted.complete(true); throw e }
        3 to 3
      })
      session.send("pwd")
      withTimeout(10_000) { counting.await() }
      scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
      assertEquals(true, withTimeout(5_000) { interrupted.await() })
      assertNull(store.get(id)!!.linesAdded)
    }
  }

  @Test
  fun `a count that ends after a newer turn is not written - the thread is counted once more`() = withTempHome { home ->
    agentTest { background ->
      val real = home.toRealPath()
      val project = gitRepo(real.resolve("src").resolve("postplan"))
      val store = ThreadStore()
      val id = store.create(project.toString(), "replay", null, "New thread").id
      // The first count is slow: the second turn ends while it runs.
      val calls = java.util.concurrent.atomic.AtomicInteger()
      val slow = kotlinx.coroutines.CompletableDeferred<Unit>()
      val firstStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
      val secondStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
      val second = kotlinx.coroutines.CompletableDeferred<Unit>()
      val session = ThreadSession(id, store, AgentDefinitions.replay, background, WorktreeManager(real.resolve("worktrees")), countLines = { _, _ ->
        if (calls.incrementAndGet() == 1) { firstStarted.complete(Unit); kotlinx.coroutines.runBlocking { slow.await() }; 1 to 1 }
        else { secondStarted.complete(Unit); kotlinx.coroutines.runBlocking { second.await() }; 7 to 2 }
      })
      session.send("pwd")
      withTimeout(10_000) { firstStarted.await() }
      session.send("pwd")
      assertEquals(1, calls.get())
      slow.complete(Unit)
      // The second count has started, so the first is over: what it counted was not written.
      withTimeout(10_000) { secondStarted.await() }
      assertNull(store.get(id)!!.linesAdded)
      second.complete(Unit)
      withTimeout(10_000) { while (store.get(id)!!.linesAdded != 7) delay(10) }
      assertEquals(7 to 2, store.get(id)!!.let { it.linesAdded to it.linesRemoved })
      assertEquals(2, calls.get())
    }
  }

  @Test
  fun `turns that end while a count runs make one more count, not one each`() = withTempHome { home ->
    agentTest { background ->
      val real = home.toRealPath()
      val project = gitRepo(real.resolve("src").resolve("postplan"))
      val store = ThreadStore()
      val id = store.create(project.toString(), "replay", null, "New thread").id
      val calls = java.util.concurrent.atomic.AtomicInteger()
      val running = java.util.concurrent.atomic.AtomicInteger()
      val most = java.util.concurrent.atomic.AtomicInteger()
      val slow = kotlinx.coroutines.CompletableDeferred<Unit>()
      val firstStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
      val session = ThreadSession(id, store, AgentDefinitions.replay, background, WorktreeManager(real.resolve("worktrees")), countLines = { _, _ ->
        most.accumulateAndGet(running.incrementAndGet(), ::maxOf)
        val call = calls.incrementAndGet()
        if (call == 1) { firstStarted.complete(Unit); kotlinx.coroutines.runBlocking { slow.await() } }
        running.decrementAndGet()
        call to 0
      })
      session.send("pwd")
      withTimeout(10_000) { firstStarted.await() }
      repeat(4) { session.send("pwd") }
      assertEquals(1, calls.get())
      slow.complete(Unit)
      withTimeout(10_000) { while (store.get(id)!!.linesAdded != 2) delay(10) }
      delay(300)
      assertEquals(2, calls.get())
      assertEquals(1, most.get())
      // A turn after that is counted again.
      session.send("pwd")
      withTimeout(10_000) { while (store.get(id)!!.linesAdded != 3) delay(10) }
    }
  }

  @Test
  fun `a count that takes longer than its limit is stopped and leaves no numbers`() = withTempHome { home ->
    agentTest { background ->
      val real = home.toRealPath()
      val project = gitRepo(real.resolve("src").resolve("postplan"))
      val store = ThreadStore()
      val id = store.create(project.toString(), "replay", null, "New thread").id
      val calls = java.util.concurrent.atomic.AtomicInteger()
      val interrupted = kotlinx.coroutines.CompletableDeferred<Boolean>()
      val session = ThreadSession(id, store, AgentDefinitions.replay, background, WorktreeManager(real.resolve("worktrees")), countLines = { _, _ ->
        if (calls.incrementAndGet() == 2) {
          try { Thread.sleep(30_000); interrupted.complete(false) } catch (e: InterruptedException) { interrupted.complete(true); throw e }
        }
        4 to 4
      })
      session.countLimitMs = 300
      session.send("pwd")
      withTimeout(10_000) { while (store.get(id)!!.linesAdded != 4) delay(10) }
      session.send("pwd")
      assertEquals(true, withTimeout(5_000) { interrupted.await() })
      withTimeout(10_000) { while (store.get(id)!!.linesAdded != null) delay(10) }
      // The next turn is counted as usual.
      session.send("pwd")
      withTimeout(10_000) { while (store.get(id)!!.linesAdded != 4) delay(10) }
    }
  }

  @Test
  fun `changes that git lists at more than the cap give no numbers`() = withTempHome { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    val base = j3.worktrees.git(repo, "rev-parse", "HEAD")
    for (n in 1..200) Files.writeString(repo.resolve("a-new-file-with-a-long-name-$n.txt"), "x\n")
    assertEquals(200 to 0, j3.changes.lineTotals(j3.changes.ChangesReader().read(repo.toString(), base)))
    val capped = j3.changes.ChangesReader(maxOutputBytes = 500).read(repo.toString(), base)
    assertEquals(true, capped.problem != null)
    assertNull(j3.changes.lineTotals(capped))
  }
}
