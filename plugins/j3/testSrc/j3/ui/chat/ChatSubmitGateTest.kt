package j3.ui.chat

import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.projects.CloneTabs
import j3.projects.FirstSteps
import j3.sessions.ThreadSession
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import j3.worktrees.gitRepo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** A press of Send and a start by itself at the view: each order of the two, and a tab that closes meanwhile. */
class ChatSubmitGateTest {
  private class Fixture(val store: ThreadStore, val id: String, val model: ChatViewModel, val session: ThreadSession)

  private fun fixture(background: CoroutineScope, home: Path, clone: CloneTabs = CloneTabs()): Fixture {
    val app = gitRepo(home.toRealPath().resolve("app"))
    val store = ThreadStore()
    val id = store.create(app.toString(), "replay", null, "New thread").id
    val session = ThreadSession(id, store, AgentDefinitions.replay, background)
    val model = ChatViewModel(id, store, session, AgentDefinitions.replay.name, AgentDefinitions.replay.modes, background,
                              firstSteps = FirstSteps(home.resolve("first-steps.json")), cloneTabs = clone).loaded()
    return Fixture(store, id, model, session)
  }

  /** What the user said in the thread, once nothing runs and nothing waits. A second message would wait behind the first. */
  private suspend fun Fixture.userMessages(): List<String> {
    val waiting = session.queued.value.map { it.text }
    val done = withTimeout(20_000) { model.state.first { s -> !s.running && s.queued.isEmpty() && s.items.lastOrNull() is TranscriptItem.AgentMessage } }
    assertEquals(emptyList<String>(), waiting)
    return done.items.filterIsInstance<TranscriptItem.UserMessage>().map { it.text }
  }

  /** Waits, without a sleep, until [thread] stands at a lock. */
  private fun awaitBlocked(thread: Thread) {
    val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
    while (thread.state != Thread.State.BLOCKED) {
      check(System.nanoTime() < end) { "The thread did not reach the gate: ${thread.state}" }
      Thread.onSpinWait()
    }
  }

  /** Presses Send or Steer as the box does, on a thread of its own, and says where the review comments were read. */
  private fun pressFromBox(f: Fixture, steer: Boolean): Pair<Boolean, List<String>> {
    val ui = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "the box").apply { isDaemon = true } }
    try {
      val caller = java.util.concurrent.atomic.AtomicReference<Thread>()
      val inGate = AtomicBoolean(false)
      val reads = java.util.concurrent.CopyOnWriteArrayList<String>()
      val real = f.model.takeComments
      f.model.takeComments = {
        reads += if (Thread.currentThread() === caller.get()) "on the caller's thread" else if (inGate.get()) "in the gate" else "before the gate, off the caller's thread"
        real()
      }
      f.model.whileSubmitting = { inGate.set(true) }
      val sent = kotlinx.coroutines.runBlocking(ui.asCoroutineDispatcher()) {
        caller.set(Thread.currentThread())
        f.model.sendFromBox("count", steer = steer)
      }
      assertTrue(inGate.get())
      return sent to reads
    }
    finally {
      ui.shutdown()
    }
  }

  @Test
  fun `a press of Send in the box reads the review comments off its thread, before the gate`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home)
      val (sent, reads) = pressFromBox(f, steer = false)
      assertTrue(sent)
      assertEquals(listOf("before the gate, off the caller's thread"), reads)
      assertEquals(listOf("count"), f.userMessages())
    }
  }

  @Test
  fun `a press of Steer in the box reads the review comments off its thread, before the gate`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home)
      val (sent, reads) = pressFromBox(f, steer = true)
      assertTrue(sent)
      assertEquals(listOf("before the gate, off the caller's thread"), reads)
    }
  }

  @Test
  fun `words typed between a press in the box and the gate are not sent in its place, and nothing leaves`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home)
      val real = f.model.takeComments
      // The user types on while the comments are read.
      f.model.takeComments = { f.model.saveDraft("count"); real() }
      assertFalse(kotlinx.coroutines.runBlocking { f.model.sendFromBox("cou") })
      assertTrue(f.store.transcript(f.id).isEmpty())
      // The next press sends what the box holds then.
      f.model.takeComments = real
      assertTrue(kotlinx.coroutines.runBlocking { f.model.sendFromBox("count") })
      assertEquals(listOf("count"), f.userMessages())
    }
  }

  @Test
  fun `a box that goes away with the words that left does not write them back as a draft`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home)
      f.model.flushDraft("count").join()
      assertTrue(kotlinx.coroutines.runBlocking { f.model.sendFromBox("count") })
      // The tab closed before the box was emptied: it still holds what left.
      assertNull(f.model.closeDraft("count"))
      DraftWrites.await(f.id)
      assertEquals("", f.model.draft())
      assertEquals(listOf("count"), f.userMessages())
    }
  }

  @Test
  fun `words the box held at a press that never reached the gate are written when the box goes away`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home)
      f.model.flushDraft("cou").join()
      // The tab closes while the press is on its way: nothing is handed over.
      f.model.takeComments = { throw java.util.concurrent.CancellationException("the tab closed") }
      val thrown = runCatching { kotlinx.coroutines.runBlocking { f.model.sendFromBox("count") } }.exceptionOrNull()
      assertTrue(thrown is java.util.concurrent.CancellationException, "$thrown")
      val write = f.model.closeDraft("count")
      assertTrue(write != null, "the newest words were not written")
      write!!.join()
      assertEquals("count", f.model.draft())
      assertTrue(f.store.transcript(f.id).isEmpty())
    }
  }

  @Test
  fun `a box that goes away with the words that left by themselves does not write them back`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home)
      f.model.flushDraft("count").join()
      val (revision, read) = f.model.draftNow()
      assertTrue(f.model.startWith(revision, read!!))
      assertNull(f.model.closeDraft("count"))
      // Nor after a press on the same writing, which sends nothing more.
      assertTrue(f.model.send("count"))
      assertNull(f.model.closeDraft("count"))
      f.userMessages()
    }
  }

  @Test
  fun `the same words in a box that was read anew after a message left are a draft to write`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home)
      assertTrue(kotlinx.coroutines.runBlocking { f.model.sendFromBox("count") })
      f.userMessages()
      DraftWrites.await(f.id)
      // Another box of the thread reads the draft, which is empty, and the same words are typed in it.
      f.model.fullDraft()
      assertTrue(f.model.closeDraft("count") != null)
    }
  }

  @Test
  fun `the prompt as the view knows it is the one of the press that never reached the gate, with its own revision`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home)
      f.model.flushDraft("cou").join()
      f.model.takeComments = { throw java.util.concurrent.CancellationException("the tab closed") }
      runCatching { kotlinx.coroutines.runBlocking { f.model.sendFromBox("count") } }
      val (_, known) = f.model.draftNow()
      assertEquals("count", known?.text)
    }
  }

  @Test
  fun `a press with an attachment that is gone sends nothing and says why`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home)
      val gone = j3.agents.Attachment(home.resolve("gone.txt").toString(), "gone.txt", j3.agents.AttachmentKind.FILE)
      val press = kotlinx.coroutines.runBlocking { f.model.pressFromBox("count", listOf(gone)) }
      assertFalse(press.sent)
      assertTrue(press.problem != null)
      assertTrue(f.store.transcript(f.id).isEmpty())
      assertNull(f.store.get(f.id)!!.sessionId)
    }
  }

  @Test
  fun `the tab closes between the check and the handing over, and nothing is sent`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home)
      f.model.flushDraft("count").join()
      val (revision, read) = f.model.draftNow()
      val checked = CountDownLatch(1)
      val go = CountDownLatch(1)
      // The start has looked at the thread and the prompt, and has not handed the message over.
      f.model.beforeSubmit = { checked.countDown(); go.await() }
      val started = AtomicBoolean(true)
      val starter = thread(isDaemon = true) { started.set(f.model.startWith(revision, read!!)) }
      assertTrue(checked.await(20, TimeUnit.SECONDS))
      f.model.closed()
      go.countDown()
      starter.join()
      assertFalse(started.get())
      assertTrue(f.store.transcript(f.id).isEmpty())
      assertNull(f.store.get(f.id)!!.sessionId)
      assertEquals("count", f.model.draft())
    }
  }

  @Test
  fun `a start by itself and then a press of Send of the same words send one message`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home)
      f.model.flushDraft("count").join()
      val (revision, read) = f.model.draftNow()
      val inside = CountDownLatch(1)
      val go = CountDownLatch(1)
      val first = AtomicBoolean(true)
      // Only the start waits in the gate: the press comes while it is there.
      f.model.whileSubmitting = { if (first.getAndSet(false)) { inside.countDown(); go.await() } }
      val started = AtomicBoolean(false)
      val starter = thread(isDaemon = true) { started.set(f.model.startWith(revision, read!!)) }
      assertTrue(inside.await(20, TimeUnit.SECONDS))
      val sender = thread(isDaemon = true) { f.model.send("count") }
      awaitBlocked(sender)
      go.countDown()
      starter.join()
      sender.join()
      assertTrue(started.get())
      assertEquals(listOf("count"), f.userMessages())
      assertEquals(1, f.store.transcript(f.id).count { it is TranscriptItem.UserMessage })
    }
  }

  @Test
  fun `a press of Send and then a start by itself of the same words send one message`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home)
      f.model.flushDraft("count").join()
      val (revision, read) = f.model.draftNow()
      val inside = CountDownLatch(1)
      val go = CountDownLatch(1)
      val first = AtomicBoolean(true)
      f.model.whileSubmitting = { if (first.getAndSet(false)) { inside.countDown(); go.await() } }
      val sent = AtomicBoolean(false)
      val sender = thread(isDaemon = true) { sent.set(f.model.send("count")) }
      assertTrue(inside.await(20, TimeUnit.SECONDS))
      val started = AtomicBoolean(true)
      val starter = thread(isDaemon = true) { started.set(f.model.startWith(revision, read!!)) }
      awaitBlocked(starter)
      go.countDown()
      sender.join()
      starter.join()
      assertTrue(sent.get())
      assertFalse(started.get())
      assertEquals(listOf("count"), f.userMessages())
      assertEquals(1, f.store.transcript(f.id).count { it is TranscriptItem.UserMessage })
    }
  }

  @Test
  fun `Send of what the box still holds after it left by itself sends nothing more, and the box is emptied`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home)
      f.model.flushDraft("count").join()
      val (revision, read) = f.model.draftNow()
      assertTrue(f.model.startWith(revision, read!!))
      // The box was not emptied yet: the press sends the writing that left already. It counts as sent.
      assertTrue(f.model.send("count"))
      assertEquals(listOf("count"), f.userMessages())
      assertEquals(1, f.store.transcript(f.id).count { it is TranscriptItem.UserMessage })
    }
  }

  @Test
  fun `the same words typed again after a message are a new message`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home)
      assertTrue(f.model.send("count"))
      f.userMessages()
      assertTrue(f.model.send("count"))
      withTimeout(20_000) { f.model.state.first { s -> !s.running && s.items.count { it is TranscriptItem.UserMessage } == 2 } }
    }
  }

  @Test
  fun `a press that nothing took can be pressed again`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home)
      f.model.flushDraft("  ").join()
      assertFalse(f.model.send("  "))
      assertFalse(f.model.send("  "))
      f.model.saveDraft("count")
      assertTrue(f.model.send("count"))
      assertEquals(listOf("count"), f.userMessages())
    }
  }

  @Test
  fun `nothing is sent from a tab that closed`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home)
      f.model.closed()
      assertFalse(f.model.send("count"))
      assertFalse(f.model.steer("count"))
      assertTrue(f.store.transcript(f.id).isEmpty())
    }
  }

  @Test
  fun `the same words typed again after the box was emptied for a start by itself are a new message`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home)
      f.model.flushDraft("count").join()
      val (revision, read) = f.model.draftNow()
      assertTrue(f.model.startWith(revision, read!!))
      f.userMessages()
      // The box was emptied for the message that left, and the same words were typed before the view was told of either.
      f.model.boxEmptied()
      assertTrue(f.model.send("count"))
      withTimeout(20_000) { f.model.state.first { s -> !s.running && s.queued.isEmpty() && s.items.count { it is TranscriptItem.UserMessage } == 2 } }
    }
  }

  @Test
  fun `a press that sent nothing more leaves the next words of the box a new writing`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home)
      f.model.flushDraft("count").join()
      val (revision, read) = f.model.draftNow()
      assertTrue(f.model.startWith(revision, read!!))
      f.userMessages()
      // The press on the writing that left: counted as sent, the box is emptied by the caller.
      assertTrue(f.model.send("count"))
      assertEquals(1, f.store.transcript(f.id).count { it is TranscriptItem.UserMessage })
      // Typed again after that: a message.
      assertTrue(f.model.send("count"))
      withTimeout(20_000) { f.model.state.first { s -> !s.running && s.queued.isEmpty() && s.items.count { it is TranscriptItem.UserMessage } == 2 } }
    }
  }
}
