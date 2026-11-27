package j3.sessions

import j3.agents.agentTest
import j3.checkpoints.checkpointTest
import j3.checkpoints.userView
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
      assertEquals(first.commit, compared.commit)
      assertEquals(listOf("a.txt", "b.txt", "new.txt"), compared.paths.sorted())
      // Looking changes nothing the user sees, also in a thread that works in the project folder itself.
      assertEquals(view, userView(f.project))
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
      assertNull(f.session.restoreSnapshot(target.index))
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
}
