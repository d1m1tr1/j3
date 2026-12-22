package j3.ui.chat

import j3.agents.AgentEvent
import j3.agents.agentTest
import j3.review.ReviewComments
import j3.sessions.SelectionPayload
import j3.sessions.SwitchAgents
import j3.sessions.SwitchProblem
import j3.sessions.SwitchResult
import j3.sessions.ThreadQuote
import j3.sessions.ThreadQuotes
import j3.sessions.ThreadSession
import j3.sessions.withQuotes
import j3.sessions.withSelections
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.ui.files.LiveSelection
import j3.ui.files.LiveSelections
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

/** A message that the new agent did not take is in the box again, whole, and what the user typed since is behind it (#82). */
class SwitchBackInBoxTest {
  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val model: ChatViewModel, val agents: SwitchAgents,
                        val comments: ReviewComments, val selections: LiveSelections, val quotes: ThreadQuotes) {
    fun draft() = Drafts().readDraft(id)
    fun users() = store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>().map { it.text }
    suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) {
      try { while (!condition()) delay(5) }
      catch (e: kotlinx.coroutines.TimeoutCancellationException) { throw AssertionError("Waited too long for: $what", e) }
    }
    /** The message is not under way any more, and the draft is written. */
    suspend fun over() { await("the session is idle") { !session.busy }; DraftWrites.await(id) }
  }

  /** A thread with one turn of Claude Code, changed to Codex. */
  private suspend fun switched(scope: CoroutineScope): Fixture {
    val store = ThreadStore()
    val agents = SwitchAgents()
    val id = store.create("/tmp", agents.claude.id, null, "Totals").id
    val session = ThreadSession(id, store, agents.claude, scope, currentAgent = agents::byId, claudeConfig = { java.nio.file.Path.of("/nonexistent-j3-test-config") })
    val (comments, selections, quotes) = Triple(ReviewComments(), LiveSelections(), ThreadQuotes())
    session.send("first")
    assertEquals(SwitchResult.Done, session.switchAgent(agents.codex, session.switchSeen(agents.codex)!!))
    val model = ChatViewModel(id, store, session, "Claude Code", agents.claude.modes, scope, comments, selections = selections, quotes = quotes).loaded()
    return Fixture(store, id, session, model, agents, comments, selections, quotes)
  }

  @Test
  fun `text, files, comments, selections and quotes all come back, at the start and after a refusal in the prompt`() = withTempHome { home ->
    agentTest { scope ->
      for (atStart in listOf(true, false)) {
        val f = switched(scope)
        if (atStart) f.agents.next.onStart = { throw IllegalStateException("no") }
        else f.agents.next.answer = { listOf(AgentEvent.Failed("Sign in", signIn = true)) }
        val file = Files.writeString(home.resolve("notes.txt"), "some notes")
        val attached = j3.agents.Attachment(file.toString(), "notes.txt", j3.agents.AttachmentKind.FILE)
        val comment = f.comments.add(f.id, "a.txt", 3, 3, "x", "rename this")
        val sel = LiveSelection(f.id, "src/a.kt", 3, 3)
        f.selections.set("editor", sel, folder = "/tmp") { "val a = 1" }
        val quote = ThreadQuote("q", "other", "Other thread", 1, "Check this", fromProject = "/tmp")
        assertTrue(f.quotes.add(f.id, quote))
        f.await("the view has them") { f.model.state.value.let { it.comments.isNotEmpty() && it.selection != null } }
        assertTrue(f.model.send("go on", listOf(attached)))
        f.over()
        val draft = f.draft()
        val whole = j3.review.formatReview(listOf(comment), "go on")
        // A comment is beside the box again, or in the words when it was let go already: never both, and never neither.
        assertEquals(if (atStart) "go on" to listOf(comment.id) else whole to emptyList(), draft.text to f.comments.list(f.id).map { it.id })
        assertEquals(listOf(attached.path), draft.attachments.map { it.path })
        assertEquals(sel.key, f.selections.shown(f.id)?.key)
        assertEquals(listOf("first"), f.users())
        assertEquals(if (atStart) SwitchProblem.Kind.START else SwitchProblem.Kind.SIGN_IN, f.session.switchProblem.value?.kind)
        // Sent again, all of it goes, once.
        f.agents.next = SwitchAgents.Plan()
        assertTrue(f.model.send(draft.text, draft.attachments))
        f.over()
        val sent = f.agents.claimed.last().second
        assertTrue(sent.endsWith(withQuotes(listOf(quote), withSelections(listOf(SelectionPayload("src/a.kt", 3, 3, "val a = 1")), whole))), sent)
      }
    }
  }

  @Test
  fun `what the user typed meanwhile stays, behind the message that came back`() = withTempHome {
    agentTest { scope ->
      val f = switched(scope)
      val (starts, goOn) = CompletableDeferred<Unit>() to CompletableDeferred<Unit>()
      f.agents.next.onStart = { starts.complete(Unit); goOn.await(); throw IllegalStateException("no") }
      assertTrue(f.model.send("go on"))
      f.model.boxEmptied()
      starts.await()
      f.model.saveDraft("and the tests")
      goOn.complete(Unit)
      f.over()
      assertEquals("go on\n\nand the tests", f.draft().text)
      assertEquals(listOf("first"), f.users())
    }
  }

  @Test
  fun `a message that waited in the queue comes back to the box, in front of what is typed there`() = withTempHome {
    agentTest { scope ->
      val f = switched(scope)
      val (starts, goOn) = CompletableDeferred<Unit>() to CompletableDeferred<Unit>()
      f.agents.next.onStart = { starts.complete(Unit); goOn.await(); throw IllegalStateException("no") }
      assertTrue(f.model.send("one"))
      f.model.boxEmptied()
      starts.await()
      assertTrue(f.model.send("two"))
      f.model.boxEmptied()
      goOn.complete(Unit)
      f.over()
      assertEquals("one" to listOf("two"), f.draft().text to f.session.queued.value.map { it.text })
      f.session.sendNow(f.session.queued.value.single().id).join()
      f.over()
      assertEquals("two\n\none" to emptyList<String>(), f.draft().text to f.session.queued.value.map { it.text })
    }
  }

  @Test
  fun `a start that fails before the press is over keeps the message in the draft`() = withTempHome {
    agentTest { scope ->
      // The message waits for the end of the press, and a press that takes too long does not clear the draft any more.
      for ((steer, limit) in listOf(false to 5_000L, true to 5_000L, false to 50L, true to 50L)) {
        val f = switched(scope)
        f.model.pressLimitMs = limit
        f.agents.next.onStart = { throw IllegalStateException("no") }
        f.model.afterHanded = { Thread.sleep(300) }
        assertTrue(if (steer) f.model.steer("go on") else f.model.send("go on"))
        f.over()
        assertEquals("go on", f.draft().text)
      }
    }
  }

  @Test
  fun `with the tab closed it is in the draft on the disk`() = withTempHome {
    agentTest { scope ->
      val f = switched(scope)
      val (starts, goOn) = CompletableDeferred<Unit>() to CompletableDeferred<Unit>()
      f.agents.next.onStart = { starts.complete(Unit); goOn.await(); throw IllegalStateException("no") }
      assertTrue(f.model.send("go on"))
      f.model.boxEmptied()
      starts.await()
      f.model.closed()
      DraftWrites.await(f.id)
      Drafts().write(f.id, "newer words")
      goOn.complete(Unit)
      f.over()
      assertEquals("go on\n\nnewer words", f.draft().text)
    }
  }
}
