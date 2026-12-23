package j3.sessions

import j3.agents.agentTest
import j3.checkpoints.SnapshotText
import j3.checkpoints.checkpointTest
import j3.checkpoints.userView
import j3.worktrees.gitRepo
import j3.sessions.ThreadSessionCheckpointsTest.Companion.fixture
import j3.threads.TranscriptItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import kotlin.io.path.exists

/** What the Details tab does with a snapshot: compare it with the folder now, and put the files back to it. */
class ThreadSessionSnapshotsTest {
  private suspend fun ThreadSessionCheckpointsTest.Fixture.twoTurns(scope: kotlinx.coroutines.CoroutineScope) {
    turnWith(scope) { Files.writeString(folder().resolve("a.txt"), "first turn\n") }
    turnWith(scope) { Files.writeString(folder().resolve("b.txt"), "second turn\n") }
  }
  private fun ThreadSessionCheckpointsTest.Fixture.notices() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>()

  @Test
  fun `comparing with now lists what differs from the snapshot, with files no snapshot has had yet`() = checkpointTest { home ->
    agentTest { background ->
      val f = fixture(background, home)
      f.twoTurns(this)
      Files.writeString(f.project.resolve("new.txt"), "made since, and not known to git\n")
      Files.writeString(f.project.resolve("a.txt"), "changed since\n")
      val view = userView(f.project)
      val first = f.checkpoints().list().first()
      val compared = f.session.compareWithNow(first.index)!!
      assertEquals(first, compared.from)
      assertEquals(listOf("a.txt", "b.txt", "new.txt"), compared.paths.sorted())
      // Looking changes nothing the user sees, also in a thread that works in the project folder itself.
      assertEquals(view, userView(f.project))
      // Both sides are read from the two snapshots: what happens in the folder afterwards is in neither.
      Files.writeString(f.project.resolve("a.txt"), "changed again, after the comparison\n")
      Files.write(f.project.resolve("picture.bin"), byteArrayOf(1, 0, 2, 0, 3))
      val changed = userView(f.project)
      val snapshots = f.checkpoints()
      assertEquals(SnapshotText.Missing, snapshots.text(compared.from, "a.txt"))
      assertEquals(SnapshotText.Text("changed since\n"), snapshots.text(compared.now, "a.txt"))
      assertEquals(SnapshotText.Text("j3 test repository\n".let { Files.readString(f.project.resolve("README.md")) }), snapshots.text(compared.from, "README.md"))
      assertEquals(SnapshotText.Missing, snapshots.text(compared.from, "new.txt"))
      assertEquals(SnapshotText.Missing, snapshots.text(compared.now, "no such file.txt"))
      // What is not text, or too much of it, is not shown as an empty file.
      val later = f.session.compareWithNow(first.index)!!
      assertEquals(SnapshotText.Unreadable, snapshots.text(later.now, "picture.bin"))
      assertEquals(SnapshotText.Unreadable, snapshots.text(later.now, "a.txt", maxBytes = 5))
      assertEquals(SnapshotText.Text("changed again, after the comparison\n"), snapshots.text(later.now, "a.txt"))
      assertEquals(changed, userView(f.project))
      assertEquals(0, f.session.compareWithNow(f.checkpoints().list().last().index)!!.paths.size)
      assertNull(f.session.compareWithNow(99))
    }
  }

  @Test
  fun `the files go back to a snapshot, the thread says so, and the folder as it was is kept`() = checkpointTest { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true)
      f.twoTurns(this)
      Files.writeString(f.folder().resolve("c.txt"), "since the last turn\n")
      val items = f.store.transcript(f.id).size
      val session = f.thread().sessionId
      val target = f.checkpoints().list().first { it.label == "after turn 1" }
      assertEquals(2, f.session.changedFromSnapshot(target.index))
      val before = f.changed.size
      assertNull(f.session.restoreSnapshot(target.index))
      // Whoever lists the folder is told that its files changed.
      assertEquals(listOf(f.folder().toString()), f.changed.drop(before))
      assertTrue(f.folder().resolve("a.txt").exists())
      assertFalse(f.folder().resolve("b.txt").exists() || f.folder().resolve("c.txt").exists())
      val safety = f.checkpoints().list().last()
      val said = f.notices().last()
      assertFalse(said.isError)
      assertEquals("Files put back to snapshot #${target.index} (after turn 1): 2 removed. The folder as it was before is kept as snapshot #${safety.index}.", said.text)
      // The conversation and the agent's session are as they were.
      assertEquals(items + 1, f.store.transcript(f.id).size)
      assertEquals(session, f.thread().sessionId)
      assertFalse(f.thread().handoffDue)
      // And back again: the snapshot of what was left has everything.
      assertNull(f.session.restoreSnapshot(safety.index))
      assertEquals("since the last turn\n", Files.readString(f.folder().resolve("c.txt")))
      assertEquals("second turn\n", Files.readString(f.folder().resolve("b.txt")))
    }
  }

  @Test
  fun `send now while a restore runs sends when the restore is done`() = checkpointTest { home ->
    agentTest { background ->
      val real = home.toRealPath()
      val project = real.resolve("src").resolve("postplan")
      gitRepo(project)
      val store = j3.threads.ThreadStore()
      val id = store.create(project.toString(), "replay", null, "New thread", true).id
      val inRestore = java.util.concurrent.CountDownLatch(1)
      val letGo = java.util.concurrent.CountDownLatch(1)
      val holding = java.util.concurrent.atomic.AtomicBoolean(false)
      val session = ThreadSession(
        id, store, j3.agents.AgentDefinitions.replay, background, j3.worktrees.WorktreeManager(real.resolve("worktrees")),
        checkpoints = { folder ->
          if (holding.get()) {
            inRestore.countDown()
            letGo.await()
          }
          j3.checkpoints.Checkpoints(id, java.nio.file.Path.of(folder))
        },
      )
      session.send("pwd")
      session.awaitSnapshots()
      holding.set(true)
      val restore = launch(kotlinx.coroutines.Dispatchers.IO) { session.restoreSnapshot(99) }
      kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO) { inRestore.await() }
      holding.set(false)
      val queued = session.queue("count")
      session.sendNow(queued.id).join()
      letGo.countDown()
      restore.join()
      kotlinx.coroutines.withTimeout(10_000) {
        while (session.queued.value.isNotEmpty() || store.transcript(id).filterIsInstance<TranscriptItem.AgentMessage>().size < 2) delay(20)
      }
      assertEquals(listOf("pwd", "count"), store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>().map { it.text })
    }
  }

  @Test
  fun `no restore and no comparison while a turn runs`() = checkpointTest { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true)
      f.twoTurns(this)
      val first = f.checkpoints().list().first()
      val count = f.checkpoints().list().size
      val turn = launch { f.session.send("two-asks") }
      while (f.store.transcript(f.id).none { it is TranscriptItem.Permission && !it.resolved }) delay(10)
      assertEquals("Not while a turn runs.", f.session.restoreSnapshot(first.index))
      assertNull(f.session.compareWithNow(first.index))
      assertNull(f.session.changedFromSnapshot(first.index))
      assertTrue(f.folder().resolve("a.txt").exists() && f.folder().resolve("b.txt").exists())
      // One more at most: the one before the running turn, which changed nothing.
      assertEquals(count, f.checkpoints().list().size)
      f.session.stop()
      turn.join()
      f.session.awaitSnapshots()
    }
  }

  @Test
  fun `no restore for a thread that works in the project folder itself, and none to a snapshot that is not there`() = checkpointTest { home ->
    agentTest { background ->
      val f = fixture(background, home)
      f.turnWith(this) { Files.writeString(f.project.resolve("a.txt"), "first turn\n") }
      Files.writeString(f.project.resolve("mine.txt"), "the user's own work beside the agent's\n")
      val items = f.store.transcript(f.id)
      val snapshots = f.checkpoints().list()
      assertEquals("Restoring is only for threads that work in their own worktree.", f.session.restoreSnapshot(snapshots.first().index))
      assertNull(f.session.changedFromSnapshot(snapshots.first().index))
      assertTrue(f.project.resolve("a.txt").exists() && f.project.resolve("mine.txt").exists())
      assertEquals(items, f.store.transcript(f.id))
      assertEquals(snapshots, f.checkpoints().list())
      val own = fixture(background, home.resolve("other").also { Files.createDirectories(it) }, wantsWorktree = true)
      own.turnWith(this) { Files.writeString(own.folder().resolve("a.txt"), "first turn\n") }
      assertEquals("Snapshot #99 is no longer kept.", own.session.restoreSnapshot(99))
      assertNotNull(own.thread().sessionId)
    }
  }

  @Test
  fun `a thread says once that files with names that are no text are not in its snapshot, and a restore says that it left them`() = checkpointTest { home ->
    agentTest { background ->
      val real = home.toRealPath()
      val project = j3.worktrees.gitRepo(real.resolve("src").resolve("postplan"))
      val store = j3.threads.ThreadStore()
      val id = store.create(project.toString(), "replay", null, "New thread", true).id
      // As on a disk that holds a file of any name: here git names such files, and none can lie in the folder.
      val session = ThreadSession(id, store, j3.agents.AgentDefinitions.replay, background, j3.worktrees.WorktreeManager(real.resolve("worktrees")), checkpoints = {
        j3.checkpoints.Checkpoints(id, java.nio.file.Path.of(it)).also { snapshots -> snapshots.holdsEveryName = true }
      })
      val f = ThreadSessionCheckpointsTest.Fixture(store, id, session, project)
      f.turnWith(this) { Files.writeString(f.folder().resolve("a.txt"), "first turn\n") }
      val folder = f.folder().toString()
      val blob = j3.git.runGit(folder, "rev-parse", "HEAD:README.md").output
      fun entry(byte: Int) = "100644 $blob\tbad".toByteArray() + byte.toByte() + ".txt".toByteArray() + 0
      assertTrue(j3.git.runGit(folder, "update-index", "-z", "--index-info", stdin = entry(0xff) + entry(0xfe)).ok)
      val note = "2 files with names j3 cannot show are not in this snapshot."
      assertEquals(0, f.notices().count { it.text == note })
      f.turnWith(this) { Files.writeString(f.folder().resolve("b.txt"), "second turn\n") }
      f.turnWith(this) { Files.writeString(f.folder().resolve("c.txt"), "third turn\n") }
      // Once, before the turn that first met them. The message still has its snapshot.
      assertEquals(listOf("t2-unnamed"), f.notices().filter { it.text == note }.map { it.key })
      assertFalse(f.notices().single { it.text == note }.isError)
      assertTrue(f.messages().all { it.checkpoint != null })
      val target = f.checkpoints().list().first { it.label == "after turn 1" }
      assertNull(f.session.restoreSnapshot(target.index))
      val safety = f.checkpoints().list().last()
      assertEquals(
        "Files put back to snapshot #${target.index} (after turn 1): 2 removed. 2 files with names j3 cannot show were left as they are. " +
        "The folder as it was before is kept as snapshot #${safety.index}.",
        f.notices().last().text,
      )
    }
  }

  @Test
  fun `what a thread said of the files in a snapshot is said again after an agent that did not start`() = checkpointTest { home ->
    agentTest { background ->
      val real = home.toRealPath()
      val project = j3.worktrees.gitRepo(real.resolve("src").resolve("postplan"))
      val store = j3.threads.ThreadStore()
      val agents = SwitchAgents()
      val id = store.create(project.toString(), agents.claude.id, null, "New thread").id
      val session = ThreadSession(id, store, agents.claude, background, checkpoints = {
        j3.checkpoints.Checkpoints(id, java.nio.file.Path.of(it)).also { snapshots -> snapshots.holdsEveryName = true }
      }, currentAgent = agents::byId, claudeConfig = { java.nio.file.Path.of("/nonexistent-j3-test-config") })
      val blob = j3.git.runGit(project.toString(), "rev-parse", "HEAD:README.md").output
      val entry = "100644 $blob\tbad".toByteArray() + 0xff.toByte() + ".txt".toByteArray() + 0
      assertTrue(j3.git.runGit(project.toString(), "update-index", "-z", "--index-info", stdin = entry).ok)
      fun said() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.key }
      agents.next.onStart = { throw j3.agents.ProgramProblem.notInstalled(agents.claude.id, "Claude Code") }
      session.send("go on")
      assertEquals(emptyList<String>(), said())
      agents.next = SwitchAgents.Plan()
      session.sendNow(session.queued.value.single().id).join()
      assertEquals(listOf("t1-unnamed"), said())
    }
  }

  @Test
  fun `a file with a name that is no text that a turn made is said to be missing after that turn`() = checkpointTest { home ->
    agentTest { background ->
      val real = home.toRealPath()
      val project = j3.worktrees.gitRepo(real.resolve("src").resolve("postplan"))
      val store = j3.threads.ThreadStore()
      val id = store.create(project.toString(), "replay", null, "New thread").id
      val session = ThreadSession(id, store, j3.agents.AgentDefinitions.replay, background, j3.worktrees.WorktreeManager(real.resolve("worktrees")), checkpoints = {
        j3.checkpoints.Checkpoints(id, java.nio.file.Path.of(it)).also { snapshots -> snapshots.holdsEveryName = true }
      })
      val f = ThreadSessionCheckpointsTest.Fixture(store, id, session, project)
      f.turnWith(this) {
        val blob = j3.git.runGit(project.toString(), "rev-parse", "HEAD:README.md").output
        val entry = "100644 $blob\tbad".toByteArray() + 0xff.toByte() + ".txt".toByteArray() + 0
        assertTrue(j3.git.runGit(project.toString(), "update-index", "-z", "--index-info", stdin = entry).ok)
      }
      val note = "1 file with a name j3 cannot show is not in this snapshot."
      assertEquals(listOf("t1-unnamed-after"), f.notices().filter { it.text == note }.map { it.key })
      // The next turn has nothing new to say.
      f.turnWith(this) {}
      assertEquals(1, f.notices().count { it.text == note })
    }
  }

  @Test
  fun `an own turn takes no snapshot before it, and one more after it`() = checkpointTest { home ->
    agentTest { background ->
      val project = gitRepo(home.toRealPath().resolve("src").resolve("own"))
      val f = ThreadSessionOwnTurnTest.fixture(background, folder = project.toString())
      val snapshots = j3.checkpoints.Checkpoints(f.id, project)
      f.session.send("go")
      // The folder did not change in the turn of the prompt: the snapshot before it is also the one after it.
      f.awaitIdle()
      delay(300)
      val before = snapshots.list()
      assertEquals(listOf("before turn 1"), before.map { it.label })
      val message = f.items().first() as TranscriptItem.UserMessage
      assertEquals(before.single().index, message.checkpoint)
      // The agent edits a file in a turn of its own.
      val own = f.agent().wake()
      own.send(wakeEvents().first())
      f.await("the call of the own turn") { "t1-o1-tool-wake-1" in f.keys() }
      Files.writeString(project.resolve("woke.txt"), "woke\n")
      // The turn runs: no snapshot was taken at its start.
      assertEquals(before, snapshots.list())
      own.send(*wakeEvents().drop(1).toTypedArray())
      own.finish()
      f.awaitIdle()
      kotlinx.coroutines.withTimeout(10_000) { while (snapshots.list().size < 2) delay(20) }
      val after = snapshots.list()
      assertEquals(listOf("before turn 1", "after turn 1"), after.map { it.label })
      assertEquals(before.single(), after.first())
      assertEquals(SnapshotText.Text("woke\n"), snapshots.text(after.last(), "woke.txt"))
      // The message of the turn keeps its snapshot.
      assertEquals(message.checkpoint, (f.items().first() as TranscriptItem.UserMessage).checkpoint)
    }
  }
}
