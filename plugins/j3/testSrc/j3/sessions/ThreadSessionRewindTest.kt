package j3.sessions

import j3.agents.agentTest
import j3.checkpoints.checkpointTest
import j3.checkpoints.userView
import j3.sessions.ThreadSessionCheckpointsTest.Companion.fixture
import j3.threads.TranscriptItem
import j3.threads.visibleItems
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.exists

/** Going back to before a message: the conversation is cut, the files go back when asked, and the agent starts anew. */
class ThreadSessionRewindTest {
  private fun ThreadSessionCheckpointsTest.Fixture.shown() = visibleItems(store.transcript(id))
  private fun ThreadSessionCheckpointsTest.Fixture.cut() = store.transcript(id).filterIsInstance<TranscriptItem.Cut>().last()
  private fun ThreadSessionCheckpointsTest.Fixture.answers() = shown().filterIsInstance<TranscriptItem.AgentMessage>().map { it.text.trim() }
  private fun ThreadSessionCheckpointsTest.Fixture.notices() = shown().filterIsInstance<TranscriptItem.Notice>().map { it.text }

  /** Two turns in a worktree of the thread's own: the first makes `a.txt`, the second `b.txt`. */
  private suspend fun ThreadSessionCheckpointsTest.Fixture.twoTurns(scope: kotlinx.coroutines.CoroutineScope) {
    turnWith(scope) { Files.writeString(folder().resolve("a.txt"), "first turn\n") }
    turnWith(scope) { Files.writeString(folder().resolve("b.txt"), "second turn\n") }
  }

  @Test
  fun `going back pressed when the thread says idle and the session has not let go of the turn yet waits for it, and runs`() = checkpointTest { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true)
      f.twoTurns(this)
      // The session holds on to the third turn after the thread already says it is idle.
      val letGo = kotlinx.coroutines.CompletableDeferred<Unit>()
      f.session.betweenTurns = suspend { letGo.await() }
      val third = launch { f.session.send("pwd") }
      kotlinx.coroutines.withTimeout(10_000) {
        while (f.thread().state != j3.threads.ThreadState.IDLE || f.store.transcript(f.id).none { it.key.startsWith("t3-") && it is TranscriptItem.AgentMessage }) delay(10)
      }
      assertTrue(f.session.busy)
      var changed: Int? = -1
      var back: String? = null
      val press = launch {
        changed = f.session.changedSince("t2-u")
        back = f.session.rewind("t2-u", restoreFiles = false)
      }
      delay(300)
      letGo.complete(Unit)
      press.join()
      third.join()
      // Not read as a snapshot that is gone, and not refused: both waited for the session.
      assertNotNull(changed)
      assertEquals("two-asks", back)
      assertEquals("t2-u", f.cut().fromKey)
    }
  }

  @Test
  fun `going back without the files hides the later turns and keeps every file`() = checkpointTest { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true)
      f.twoTurns(this)
      val session = f.thread().sessionId
      assertNotNull(session)
      assertEquals("two-asks", f.session.rewind("t2-u", restoreFiles = false))
      assertTrue(f.folder().resolve("a.txt").exists() && f.folder().resolve("b.txt").exists())
      val shown = f.shown()
      assertEquals(listOf("t1-u"), shown.filterIsInstance<TranscriptItem.UserMessage>().map { it.key })
      assertTrue(shown.none { it.key.startsWith("t2-") })
      val cut = f.cut()
      assertEquals("t2-u", cut.fromKey)
      assertFalse(cut.filesRestored)
      assertNull(cut.safetyCheckpoint)
      assertEquals(listOf(cut.key, "${cut.key}-n"), shown.takeLast(2).map { it.key })
      assertEquals(NEW_SESSION_NOTICE, f.notices().last())
      // The agent's session is over: the next message starts a new one.
      assertNull(f.thread().sessionId)
      assertTrue(f.thread().handoffDue)
      // Everything is still in the file.
      assertTrue(j3.threads.ThreadStore().transcript(f.id).any { it.key == "t2-u" })
      assertTrue(f.checkpoints().list().none { it.label == "before restore" })
    }
  }

  @Test
  fun `going back with the files puts them back and notes the snapshot of what was left`() = checkpointTest { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true)
      f.twoTurns(this)
      Files.writeString(f.project.resolve("mine.txt"), "the user's own, in the project folder\n")
      // Made by the user after the last turn: no snapshot has it yet.
      Files.writeString(f.folder().resolve("c.txt"), "since the last turn\n")
      val view = userView(f.project)
      assertEquals("two-asks", f.session.rewind("t2-u", restoreFiles = true))
      assertTrue(f.folder().resolve("a.txt").exists())
      assertFalse(f.folder().resolve("b.txt").exists())
      assertFalse(f.folder().resolve("c.txt").exists())
      val cut = f.cut()
      assertTrue(cut.filesRestored)
      // The folder as it was left is snapshotted first: it has what no earlier snapshot had.
      val safety = f.checkpoints().list().single { it.index == cut.safetyCheckpoint }
      assertEquals("before restore", safety.label)
      assertEquals(listOf("b.txt", "c.txt"), f.checkpoints().changedPaths(f.checkpoints().list().first { it.index == f.messages().first { m -> m.key == "t2-u" }.checkpoint }, safety).sorted())
      // The project folder is another checkout: nothing of it changed.
      assertEquals(view, userView(f.project))
      assertEquals("the user's own, in the project folder\n", Files.readString(f.project.resolve("mine.txt")))
      // Nothing is said about a restore that went well, beside the cut.
      assertTrue(f.notices().none { "did not finish" in it })
    }
  }

  @Test
  fun `the next message goes to a new agent session, with the kept conversation as text exactly once`() = checkpointTest { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true)
      f.session.send("pwd")
      f.session.send("count")
      assertEquals("2", f.answers().last())
      assertEquals("count", f.session.rewind("t2-u", restoreFiles = false))
      f.session.send("echo")
      val heard = f.answers().last()
      assertEquals(1, Regex(Regex.escape(HANDOFF_START)).findAll(heard).count(), heard)
      assertTrue("User: pwd" in heard && heard.trimEnd().endsWith("echo"), heard)
      // What was cut is not handed over.
      assertFalse("User: count" in heard, heard)
      assertFalse(f.thread().handoffDue)
      // A new session: it has seen one message. And the second message to it carries no conversation.
      f.session.send("count")
      assertEquals("2", f.answers().last())
      f.session.send("echo")
      assertEquals("echo", f.answers().last())
      assertEquals(1, f.notices().count { it == NEW_SESSION_NOTICE })
      assertTrue(f.notices().none { "does not remember" in it }, f.notices().toString())
      // The message is shown as the user wrote it.
      assertEquals(listOf("pwd", "echo", "count", "echo"), f.shown().filterIsInstance<TranscriptItem.UserMessage>().map { it.text })
    }
  }

  @Test
  fun `undo brings the conversation back, and the files when they had been put back`() = checkpointTest { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true)
      f.twoTurns(this)
      val before = f.shown().map { it.key }
      f.session.rewind("t2-u", restoreFiles = true)
      assertFalse(f.folder().resolve("b.txt").exists())
      // Nothing had changed since the snapshot after the last turn: that one is the way back, and no other was made.
      assertEquals("after turn 2", f.checkpoints().list().single { it.index == f.cut().safetyCheckpoint }.label)
      assertTrue(f.session.undoRewind(f.cut().key))
      assertEquals("second turn\n", Files.readString(f.folder().resolve("b.txt")))
      assertTrue(f.store.transcript(f.id).none { it is TranscriptItem.Cut })
      val shown = f.shown()
      assertEquals(before, shown.map { it.key }.take(before.size))
      // The agent's session did not come back with it, and the thread says so once.
      assertEquals(listOf(NEW_SESSION_NOTICE), shown.drop(before.size).map { (it as TranscriptItem.Notice).text })
      assertNull(f.thread().sessionId)
      assertTrue(f.thread().handoffDue)
      f.session.send("echo")
      val heard = f.answers().last()
      assertEquals(1, Regex(Regex.escape(HANDOFF_START)).findAll(heard).count(), heard)
      assertEquals(2, Regex("User: two-asks").findAll(heard).count(), heard)
    }
  }

  @Test
  fun `a cut cannot be undone after a new message, and an unknown one not at all`() = checkpointTest { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true)
      f.session.send("pwd")
      f.session.send("pwd")
      f.session.rewind("t2-u", restoreFiles = false)
      assertFalse(f.session.undoRewind("cut-0"))
      assertFalse(f.session.undoRewind("t1-u"))
      f.session.send("pwd")
      assertFalse(f.session.undoRewind(f.cut().key))
      assertEquals(1, f.store.transcript(f.id).count { it is TranscriptItem.Cut })
    }
  }

  @Test
  fun `nothing goes back while a turn runs`() = checkpointTest { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true)
      f.session.send("pwd")
      f.session.send("pwd")
      f.session.rewind("t2-u", restoreFiles = false)
      val cut = f.cut().key
      val turn = launch { f.session.send("two-asks") }
      while (f.store.transcript(f.id).none { it is TranscriptItem.Permission && !it.resolved }) delay(10)
      Files.writeString(f.folder().resolve("made.txt"), "by the agent, in the running turn\n")
      assertNull(f.session.rewind("t1-u", restoreFiles = true))
      assertNull(f.session.rewind("t1-u", restoreFiles = false))
      assertFalse(f.session.undoRewind(cut))
      assertTrue(f.folder().resolve("made.txt").exists())
      assertEquals(1, f.store.transcript(f.id).count { it is TranscriptItem.Cut })
      f.session.stop()
      turn.join()
      f.session.awaitSnapshots()
    }
  }

  @Test
  fun `the files are not put back for a thread that works in the project folder itself`() = checkpointTest { home ->
    agentTest { background ->
      val f = fixture(background, home)
      f.turnWith(this) { Files.writeString(f.project.resolve("a.txt"), "first turn\n") }
      f.turnWith(this) { Files.writeString(f.project.resolve("b.txt"), "second turn\n") }
      Files.writeString(f.project.resolve("mine.txt"), "the user's own work beside the agent's\n")
      val items = f.store.transcript(f.id)
      assertNull(f.session.rewind("t2-u", restoreFiles = true))
      assertTrue(f.project.resolve("b.txt").exists() && f.project.resolve("mine.txt").exists())
      assertEquals(items, f.store.transcript(f.id))
      assertTrue(f.checkpoints().list().none { it.label == "before restore" })
      assertNotNull(f.thread().sessionId)
      // The conversation alone can go back.
      assertEquals("two-asks", f.session.rewind("t2-u", restoreFiles = false))
      assertTrue(f.project.resolve("b.txt").exists())
    }
  }

  @Test
  fun `a message without a snapshot, a steered one and a hidden one are refused, and the thread stays as it is`() = checkpointTest { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true)
      f.session.send("pwd")
      f.session.send("pwd")
      f.session.send("pwd")
      // As a thread from before snapshots has it.
      f.store.append(f.id, (f.store.transcript(f.id).first { it.key == "t1-u" } as TranscriptItem.UserMessage).copy(checkpoint = null))
      assertNull(f.session.rewind("t1-u", restoreFiles = true))
      assertNull(f.session.rewind("t1-m0", restoreFiles = false))
      assertNull(f.session.rewind("none", restoreFiles = false))
      assertTrue(f.store.transcript(f.id).none { it is TranscriptItem.Cut })
      assertNotNull(f.thread().sessionId)
      f.session.rewind("t2-u", restoreFiles = false)
      assertNull(f.session.rewind("t3-u", restoreFiles = false))
      assertEquals(1, f.store.transcript(f.id).count { it is TranscriptItem.Cut })
    }
  }

  @Test
  fun `a restore that does not finish cuts nothing, and the thread says where the folder as it was is kept`() = checkpointTest { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true)
      f.turnWith(this) {
        Files.createDirectories(f.folder().resolve("sub"))
        Files.writeString(f.folder().resolve("sub/a.txt"), "first turn\n")
      }
      f.turnWith(this) { Files.writeString(f.folder().resolve("sub/a.txt"), "second turn\n") }
      // The folder cannot be written into: the file cannot be made anew.
      Files.setPosixFilePermissions(f.folder().resolve("sub"), PosixFilePermissions.fromString("r-xr-xr-x"))
      try {
        assertNull(f.session.rewind("t2-u", restoreFiles = true))
      }
      finally {
        Files.setPosixFilePermissions(f.folder().resolve("sub"), PosixFilePermissions.fromString("rwxr-xr-x"))
      }
      assertTrue(f.store.transcript(f.id).none { it is TranscriptItem.Cut })
      assertNotNull(f.thread().sessionId)
      val safety = f.checkpoints().list().last()
      val said = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Notice>().last()
      assertTrue(said.isError)
      assertTrue("did not finish" in said.text && "#${safety.index}" in said.text, said.text)
    }
  }

  @Test
  fun `a restore that leaves a file as it is cuts nothing, and the thread names the file and the snapshot`() = checkpointTest { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true)
      f.turnWith(this) {
        Files.createDirectories(f.folder().resolve("sub"))
        Files.writeString(f.folder().resolve("sub/a.txt"), "first turn\n")
      }
      f.turnWith(this) {
        Files.writeString(f.folder().resolve("sub/b.txt"), "second turn\n")
        Files.writeString(f.folder().resolve("sub/c\n\u202Ed.txt"), "second turn\n")
      }
      // The folder cannot be written into: the files of the second turn cannot be removed.
      Files.setPosixFilePermissions(f.folder().resolve("sub"), PosixFilePermissions.fromString("r-xr-xr-x"))
      try {
        assertNull(f.session.rewind("t2-u", restoreFiles = true))
      }
      finally {
        Files.setPosixFilePermissions(f.folder().resolve("sub"), PosixFilePermissions.fromString("rwxr-xr-x"))
      }
      assertTrue(f.folder().resolve("sub/b.txt").exists())
      assertTrue(f.store.transcript(f.id).none { it is TranscriptItem.Cut })
      assertNotNull(f.thread().sessionId)
      val safety = f.checkpoints().list().last()
      val said = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Notice>().last()
      assertTrue(said.isError)
      assertTrue("did not finish" in said.text && "sub/b.txt" in said.text && "#${safety.index}" in said.text, said.text)
      // A name with a line break or a character that turns the writing round is shown without them.
      assertTrue("sub/c\uFFFD\uFFFDd.txt" in said.text && '\n' !in said.text && '\u202E' !in said.text, said.text)
    }
  }

  @Test
  fun `an undo that leaves a file as it is keeps the cut, and the thread names the file`() = checkpointTest { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true)
      f.twoTurns(this)
      f.session.rewind("t2-u", restoreFiles = true)
      assertFalse(f.folder().resolve("b.txt").exists())
      // Ignored from here on, and the user's own: the undo must not write over it.
      Files.createDirectories(f.project.resolve(".git/info"))
      Files.writeString(f.project.resolve(".git/info/exclude"), "b.txt\n")
      Files.writeString(f.folder().resolve("b.txt"), "the user's own now\n")
      val cut = f.cut().key
      assertFalse(f.session.undoRewind(cut))
      assertEquals("the user's own now\n", Files.readString(f.folder().resolve("b.txt")))
      assertEquals(cut, f.cut().key)
      val said = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Notice>().last()
      assertTrue(said.isError)
      assertTrue("did not finish" in said.text && "b.txt" in said.text, said.text)
    }
  }

  @Test
  fun `messages that wait after a stop are not sent because the user looked at going back, or went back`() = checkpointTest { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true)
      f.session.send("pwd")
      val turn = launch { f.session.send("two-asks") }
      while (f.store.transcript(f.id).none { it is TranscriptItem.Permission && !it.resolved }) delay(10)
      f.session.queue("count")
      f.session.stop()
      turn.join()
      f.session.awaitSnapshots()
      assertEquals(listOf("count"), f.session.queued.value.map { it.text })
      f.session.changedSince("t1-u")
      delay(300)
      assertEquals(listOf("count"), f.session.queued.value.map { it.text })
      assertEquals("two-asks", f.session.rewind("t2-u", restoreFiles = false))
      delay(300)
      assertEquals(listOf("count"), f.session.queued.value.map { it.text })
      assertTrue(f.store.transcript(f.id).none { it is TranscriptItem.UserMessage && it.text == "count" })
      f.session.awaitSnapshots()
    }
  }

  @Test
  fun `a caller that goes away while the files are put back still leaves the cut that says so`() = checkpointTest { home ->
    agentTest { background ->
      val real = home.toRealPath()
      val project = real.resolve("src").resolve("postplan")
      j3.worktrees.gitRepo(project)
      val store = j3.threads.ThreadStore()
      val id = store.create(project.toString(), "replay", null, "New thread", true).id
      val caller = java.util.concurrent.atomic.AtomicReference<kotlinx.coroutines.Job>()
      val session = ThreadSession(id, store, j3.agents.AgentDefinitions.replay, background, j3.worktrees.WorktreeManager(real.resolve("worktrees")),
                                  checkpoints = { folder -> j3.checkpoints.Checkpoints(id, java.nio.file.Path.of(folder)).also { made -> made.beforeChange = { caller.get()?.cancel() } } })
      val f = ThreadSessionCheckpointsTest.Fixture(store, id, session, project)
      f.twoTurns(this)
      // The tab that asked is closed in the middle of the restore.
      caller.set(launch(kotlinx.coroutines.Dispatchers.Default, start = kotlinx.coroutines.CoroutineStart.LAZY) { session.rewind("t2-u", restoreFiles = true) })
      caller.get().start()
      caller.get().join()
      assertTrue(caller.get().isCancelled)
      assertFalse(f.folder().resolve("b.txt").exists())
      val cut = f.cut()
      assertTrue(cut.filesRestored)
      assertNotNull(cut.safetyCheckpoint)
      assertNull(f.thread().sessionId)
    }
  }

  @Test
  fun `what the ended session used is no longer shown after going back, and the account's limits are`() = checkpointTest { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true)
      f.session.send("pwd")
      f.session.send("usage")
      val before = f.thread().usage!!
      assertTrue(before.cost != null && before.used > 0 && before.limits.isNotEmpty())
      f.session.rewind("t2-u", restoreFiles = false)
      val after = f.thread().usage!!
      assertNull(after.cost)
      assertEquals(0L, after.used)
      assertEquals(before.limits, after.limits)
      f.session.awaitSnapshots()
    }
  }
}
