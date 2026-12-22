package j3.review

import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.agents.replay.ReplayAgent
import j3.sessions.ThreadSession
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.ui.chat.ChatState
import j3.ui.chat.ChatViewModel
import j3.withTempHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SendCommentsTest {
  @Test
  fun `a message that is refused lets its comments go once, also when another message was promised them since`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val agents = j3.sessions.SwitchAgents()
      val id = store.create("/tmp", agents.claude.id, null, "Totals").id
      val session = ThreadSession(id, store, agents.claude, background, currentAgent = agents::byId, claudeConfig = { java.nio.file.Path.of("/nonexistent-j3-test-config") })
      val comments = ReviewComments()
      session.send("first")
      for (steer in listOf(false, true)) {
        val old = session.changeMark - 1
        val comment = comments.add(id, "a.txt", 3, 3, "x", "rename this")
        var other: TakenComments? = null
        val sent = sendTaken(session, comments, id, takePending(comments, id), "two", steer = steer, dropped = { other = takePending(comments, id) }, pressedAt = old)
        assertEquals(Sent.NOTHING, sent)
        assertEquals(setOf(comment.id), other!!.ids.toSet())
        // They are the other message's still.
        assertEquals(emptyList<String>(), takePending(comments, id).ids.toList())
        comments.release(other!!.ids)
        comments.clear(id, other!!.ids)
      }
    }
  }

  @Test
  fun `a queued message that does not start before its comments are let go gives them back, once`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val agents = j3.sessions.SwitchAgents()
      val id = store.create("/tmp", agents.claude.id, null, "Totals").id
      val session = ThreadSession(id, store, agents.claude, background, currentAgent = agents::byId, claudeConfig = { java.nio.file.Path.of("/nonexistent-j3-test-config") })
      val comments = ReviewComments()
      session.send("first")
      assertEquals(j3.sessions.SwitchResult.Done, session.switchAgent(agents.codex, session.switchSeen(agents.codex)!!))
      val starts = kotlinx.coroutines.CompletableDeferred<Unit>()
      agents.next.onStart = { starts.await(); throw IllegalStateException("no") }
      session.submit(j3.agents.Message("one"), onNotStarted = {})
      val comment = comments.add(id, "a.txt", 3, 3, "x", "rename this")
      val later = ArrayList<() -> Unit>()
      val back = java.util.concurrent.CopyOnWriteArrayList<String?>()
      assertEquals(Sent.WAITING, sendTaken(session, comments, id, takePending(comments, id), "two", later = { later += it }, notStarted = { _, whole -> back += whole }))
      starts.complete(Unit)
      withTimeout(10_000) { while (session.busy) kotlinx.coroutines.delay(10) }
      session.sendNow(session.queued.value.single().id).join()
      withTimeout(10_000) { while (back.isEmpty()) kotlinx.coroutines.delay(10) }
      // The file work of the press comes only now.
      later.forEach { it() }
      assertEquals(listOf<String?>(null), back.toList())
      assertEquals(listOf(comment.id), comments.pending(id).map { it.id })
    }
  }

  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val comments: ReviewComments, val background: CoroutineScope) {
    /** A tab of the thread: each tab has a model of its own on the one session. */
    fun tab() = ChatViewModel(id, store, session, "Replay", AgentDefinitions.replay.modes, background, comments)
  }

  private fun fixture(background: CoroutineScope, model: String? = null): Fixture {
    val store = ThreadStore()
    val id = store.create("/tmp", "replay", model, "New thread").id
    return Fixture(store, id, ThreadSession(id, store, AgentDefinitions.replay, background), ReviewComments(), background)
  }

  private suspend fun ChatViewModel.await(what: (ChatState) -> Boolean): ChatState = withTimeout(10_000) { state.first(what) }

  @Test
  fun `one comment is sent alone, and the other comments and the draft stay as they were`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val tab = f.tab()
      tab.saveDraft("still typing")
      val kept = f.comments.add(f.id, "a.txt", 3, 3, "x", "for the next message")
      val now = f.comments.add(f.id, "b.txt", 7, 8, "y\nz", "send this one")
      val expected = formatReview(listOf(now), "")
      assertEquals(Sent.STARTED, sendPending(f.session, f.comments, f.id, text = "", only = setOf(now.id)))
      val sent = tab.await { s -> s.items.any { it is TranscriptItem.UserMessage } }
      assertEquals(expected, (sent.items.first { it is TranscriptItem.UserMessage } as TranscriptItem.UserMessage).text)
      // The comment that was sent is gone when the agent has it; the other one waits.
      withTimeout(10_000) { while (f.comments.list(f.id).size != 1) delay(10) }
      assertEquals(listOf(kept), f.comments.list(f.id))
      assertEquals(listOf(kept.id), f.comments.pending(f.id).map { it.id })
      // The Replay agent has no end for such a text: the turn is stopped.
      tab.stop()
      tab.await { !it.running }
      // What was typed is still the draft.
      withTimeout(10_000) { while (tab.draft() != "still typing") delay(20) }
      assertEquals("still typing", tab.draft())
      // An id that is no comment of the thread sends nothing.
      assertEquals(Sent.NOTHING, sendPending(f.session, f.comments, f.id, text = "", only = setOf("no-such-comment")))
      assertEquals(listOf(kept), f.comments.list(f.id))
    }
  }

  @Test
  fun `a comment sent while a turn runs waits behind the turn, and no other tab sends it again`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, ReplayAgent.SLOW)
      val first = f.tab()
      val second = f.tab()
      first.send("long")
      first.await { s -> s.running && s.items.any { it is TranscriptItem.AgentMessage } }
      val comment = f.comments.add(f.id, "a.txt", 3, 3, "x", "made during the turn")
      val expected = formatReview(listOf(comment), "")
      assertEquals(Sent.WAITING, sendPending(f.session, f.comments, f.id, text = "", only = setOf(comment.id)))
      assertEquals(listOf(expected), first.await { it.queued.isNotEmpty() }.queued.map { it.text })
      // The comment is part of the waiting message: it is gone from the file, and nobody is promised it any more.
      assertEquals(emptyList<ReviewComment>(), f.comments.list(f.id))
      // The same press again, and a message from another tab of the thread: the comment is in neither.
      assertEquals(Sent.NOTHING, sendPending(f.session, f.comments, f.id, text = "", only = setOf(comment.id)))
      second.send("from the other tab")
      assertEquals(listOf(expected, "from the other tab"), second.await { it.queued.size == 2 }.queued.map { it.text })
      assertEquals(1, f.store.transcript(f.id).count { it is TranscriptItem.UserMessage })
      first.stop()
      first.await { !it.running }
      withTimeout(10_000) { while (f.store.get(f.id)!!.state == ThreadState.WORKING) delay(20) }
    }
  }

  @Test
  fun `without only every waiting comment goes with the text, as a message from the box does`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val tab = f.tab()
      f.comments.add(f.id, "a.txt", 3, 3, "x", "one")
      f.comments.add(f.id, "b.txt", 4, 4, "y", "two")
      val expected = formatReview(f.comments.list(f.id), "and this")
      assertEquals(Sent.STARTED, sendPending(f.session, f.comments, f.id, text = "and this"))
      val sent = tab.await { s -> s.items.any { it is TranscriptItem.UserMessage } }
      assertEquals(expected, (sent.items.first { it is TranscriptItem.UserMessage } as TranscriptItem.UserMessage).text)
      withTimeout(10_000) { while (f.comments.list(f.id).isNotEmpty()) delay(10) }
      tab.stop()
      tab.await { !it.running }
      assertEquals(Sent.NOTHING, sendPending(f.session, f.comments, f.id, text = "  "))
    }
  }

  @Test
  fun `a comment of the diff is saved first, and sent only when asked and only to a thread that takes a message`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val tab = f.tab()
      val target = CommentTarget("a.txt", 3, 4, "x\ny")
      // Add to message: saved, and nothing is sent.
      assertEquals("Added. It goes to the agent with your next message.", saveComment(f.comments, f.id, target, "keep", sendNow = false, takes = { true }) { f.session })
      // Send now for a thread that takes no message: saved for the next message, and said so.
      assertEquals("The comment was not sent. It waits for your next message.", saveComment(f.comments, f.id, target, "not now", sendNow = true, takes = { false }) { f.session })
      assertEquals(listOf("keep", "not now"), f.comments.list(f.id).map { it.text })
      assertEquals(0, f.store.transcript(f.id).count { it is TranscriptItem.UserMessage })
      // Send now: this one comment goes, alone.
      assertEquals("Sent to the agent.", saveComment(f.comments, f.id, target, "now", sendNow = true, takes = { true }) { f.session })
      val sent = tab.await { s -> s.items.any { it is TranscriptItem.UserMessage } }
      val text = (sent.items.first { it is TranscriptItem.UserMessage } as TranscriptItem.UserMessage).text
      assertEquals(true, text.endsWith("now") && "keep" !in text)
      withTimeout(10_000) { while (f.comments.list(f.id).size != 2) delay(10) }
      assertEquals(listOf("keep", "not now"), f.comments.list(f.id).map { it.text })
      tab.stop()
      tab.await { !it.running }
      // A comment that cannot be saved is said, and nothing is sent for it.
      val broken = ReviewComments(java.nio.file.Files.writeString(java.nio.file.Files.createTempFile("j3-not-a-folder", ""), "x"))
      assertEquals("The comment could not be saved.", saveComment(broken, f.id, target, "lost", sendNow = true, takes = { true }) { f.session })
      assertEquals(1, f.store.transcript(f.id).count { it is TranscriptItem.UserMessage })
    }
  }

  @Test
  fun `the chip says how many comments are ready`() {
    assertNull(readyText(0))
    assertNull(readyText(-1))
    assertEquals("1 comment ready for the next message", readyText(1))
    assertEquals("3 comments ready for the next message", readyText(3))
  }

  @Test
  fun `the box says what became of a comment that was sent now`() {
    assertEquals("Sent to the agent.", sentNote(Sent.STARTED))
    assertEquals("It waits behind the turn that runs, and goes to the agent after it.", sentNote(Sent.WAITING))
    assertEquals("The comment was not sent. It waits for your next message.", sentNote(Sent.NOTHING))
  }
}
