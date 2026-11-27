package j3.sessions

import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.checkpoints.Checkpoints
import j3.checkpoints.userView
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.checkpoints.checkpointTest
import j3.worktrees.WorktreeManager
import j3.worktrees.git
import j3.worktrees.gitRepo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** The snapshots a turn takes of the thread's folder. */
class ThreadSessionCheckpointsTest {
  internal class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val project: Path) {
    fun thread() = store.get(id)!!
    fun folder(): Path = Path.of(thread().workDir)
    fun messages() = store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>()
    fun checkpoints() = Checkpoints(id, folder())

    /** A turn in which [during] happens while the agent waits for an approval, as an agent's own edit would. */
    suspend fun turnWith(scope: CoroutineScope, during: () -> Unit) {
      val turn = scope.launch { session.send("two-asks") }
      var done = false
      while (turn.isActive) {
        val open = store.transcript(id).filterIsInstance<TranscriptItem.Permission>().firstOrNull { !it.resolved }
        if (open != null) {
          if (!done) during()
          done = true
          session.answer(open.key, "allow")
        }
        delay(10)
      }
      turn.join()
      session.awaitSnapshots()
    }
  }

  internal companion object {
    fun fixture(background: CoroutineScope, home: Path, repository: Boolean = true, wantsWorktree: Boolean = false): Fixture {
      val real = home.toRealPath()
      val project = real.resolve("src").resolve("postplan")
      if (repository) gitRepo(project) else Files.createDirectories(project)
      val store = ThreadStore()
      val id = store.create(project.toString(), "replay", null, "New thread", wantsWorktree).id
      return Fixture(store, id, ThreadSession(id, store, AgentDefinitions.replay, background, WorktreeManager(real.resolve("worktrees"))), project)
    }
  }

  @Test
  fun `a message carries the snapshot taken before it, and a second one follows the turn`() = checkpointTest { home ->
    agentTest { background ->
      val f = fixture(background, home)
      Files.writeString(f.project.resolve("mine.txt"), "the user's own, not committed\n")
      val view = userView(f.project)
      f.turnWith(this) { Files.writeString(f.project.resolve("made.txt"), "by the agent\n") }
      assertEquals(listOf(0), f.messages().map { it.checkpoint })
      val taken = f.checkpoints().list()
      assertEquals(listOf("before turn 1", "after turn 1"), taken.map { it.label })
      assertEquals(listOf("made.txt"), f.checkpoints().changedPaths(taken[0], taken[1]))
      assertEquals("the user's own, not committed", git(f.project, "cat-file", "blob", "${taken[0].commit}:mine.txt"))
      // On disk too, with the time the turn took.
      val read = ThreadStore().transcript(f.id).filterIsInstance<TranscriptItem.UserMessage>().single()
      assertEquals(0, read.checkpoint)
      assertTrue(read.seconds != null)
      Files.delete(f.project.resolve("made.txt"))
      assertEquals(view, userView(f.project))
    }
  }

  @Test
  fun `a turn that changes nothing adds no snapshot, and what the user changes between turns is in the next one`() = checkpointTest { home ->
    agentTest { background ->
      val f = fixture(background, home)
      f.session.send("pwd")
      f.session.awaitSnapshots()
      assertEquals(listOf("before turn 1"), f.checkpoints().list().map { it.label })
      Files.writeString(f.project.resolve("README.md"), "edited by hand\n")
      f.session.send("pwd")
      f.session.awaitSnapshots()
      assertEquals(listOf(0, 1), f.messages().map { it.checkpoint })
      assertEquals(listOf("before turn 1", "before turn 2"), f.checkpoints().list().map { it.label })
    }
  }

  @Test
  fun `a thread in its own worktree is snapshotted there, and the project folder is left alone`() = checkpointTest { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true)
      f.session.send("pwd")
      f.session.awaitSnapshots()
      val view = userView(f.project)
      f.turnWith(this) { Files.writeString(f.folder().resolve("made.txt"), "by the agent\n") }
      assertEquals(listOf(0, 0), f.messages().map { it.checkpoint })
      assertEquals(listOf("before turn 1", "after turn 2"), f.checkpoints().list().map { it.label })
      assertEquals(view, userView(f.project))
    }
  }

  @Test
  fun `a folder that is not a repository has no snapshots, and nothing is said about it`() = checkpointTest { home ->
    agentTest { background ->
      val f = fixture(background, home, repository = false)
      f.session.send("pwd")
      f.session.awaitSnapshots()
      assertNull(f.messages().single().checkpoint)
      assertTrue(f.store.transcript(f.id).none { it is TranscriptItem.Notice })
    }
  }

  @Test
  fun `a snapshot that is still being taken when the thread is deleted does not bring its refs back`() = checkpointTest { home ->
    agentTest { background ->
      val real = home.toRealPath()
      val project = gitRepo(real.resolve("src").resolve("postplan"))
      val store = ThreadStore()
      val id = store.create(project.toString(), "replay", null, "New thread").id
      // A snapshot that takes its time to start, as git does on a large folder.
      val session = ThreadSession(id, store, AgentDefinitions.replay, background, WorktreeManager(real.resolve("worktrees")), checkpoints = {
        slow.incrementAndGet().let { n -> if (n > 1) Thread.sleep(400) }
        Checkpoints(id, Path.of(it))
      })
      session.send("pwd")
      Files.writeString(project.resolve("made.txt"), "changed after the turn began to end\n")
      assertTrue(session.retire())
      store.delete(id)
      delay(900)
      assertEquals("", git(project, "for-each-ref", "refs/j3"))
    }
  }

  private val slow = java.util.concurrent.atomic.AtomicInteger()

  @Test
  fun `the snapshot after a turn is taken also when the session's scope is over`() = checkpointTest { home ->
    agentTest { background ->
      val f = fixture(background, home)
      val turn = launch { try { f.session.send("two-asks") } catch (_: Exception) {} }
      while (f.store.transcript(f.id).none { it is TranscriptItem.Permission && !it.resolved }) delay(10)
      Files.writeString(f.project.resolve("made.txt"), "by the agent\n")
      // The app closes, or whatever owns the session ends: the turn is cut off.
      background.cancel()
      turn.cancel()
      turn.join()
      f.session.awaitSnapshots()
      assertEquals(listOf("before turn 1", "after turn 1"), f.checkpoints().list().map { it.label })
      assertEquals("by the agent", git(f.project, "cat-file", "blob", "${f.checkpoints().list().last().commit}:made.txt"))
    }
  }

  @Test
  fun `deleting a thread removes its snapshots from the repository`() = checkpointTest { home ->
    agentTest { background ->
      val f = fixture(background, home)
      f.turnWith(this) { Files.writeString(f.project.resolve("made.txt"), "by the agent\n") }
      assertEquals(2, git(f.project, "for-each-ref", "refs/j3").lines().size)
      f.store.delete(f.id)
      assertEquals("", git(f.project, "for-each-ref", "refs/j3"))
    }
  }
}
