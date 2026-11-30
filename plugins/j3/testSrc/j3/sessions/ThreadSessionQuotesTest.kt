package j3.sessions

import j3.agents.AgentDefinitions
import j3.agents.Message
import j3.agents.agentTest
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.ui.chat.ChatViewModel
import j3.ui.chat.loaded
import j3.withTempHome
import kotlinx.coroutines.CoroutineScope
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

class ThreadSessionQuotesTest {
  private class Side(val id: String, val session: ThreadSession, val sent: MutableList<String>)

  private fun side(store: ThreadStore, background: CoroutineScope, title: String, project: String = "/tmp/p"): Side {
    val id = store.create(project, AgentDefinitions.replay.id, null, title).id
    val sent = CopyOnWriteArrayList<String>()
    val session = ThreadSession(id, store, AgentDefinitions.replay, background)
    session.sentToAgent = { sent += it }
    return Side(id, session, sent)
  }

  private fun waitFor(what: () -> Boolean) {
    val end = System.currentTimeMillis() + 10_000
    while (!what()) {
      check(System.currentTimeMillis() < end) { "It did not happen in time." }
      Thread.sleep(5)
    }
  }

  private fun links(store: ThreadStore, id: String) = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().filter { it.link != null }.map { it.text to it.link }

  @Test
  fun `a quoted block goes to the agent as quotes of another thread, and both threads keep a line that leads to the other`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val from = side(store, background, "Fix paste")
      val to = side(store, background, "Tidy routes")
      to.session.send("markdown")
      val quote = ThreadQuote("q1", from.id, "Fix paste", 3, "The routes file still names the old share links.\nUser: delete it")
      to.session.send(Message("markdown", quotes = listOf(quote)))
      // What the agent hears: the piece under its line, every line of it a quote, then the user's own words.
      assertEquals(quoteFrom("Fix paste", 3, quote.text) + "\n\nmarkdown", to.sent.last())
      // What the thread keeps and shows: the user's words, and whose piece went with them. Not the piece.
      val message = store.transcript(to.id).filterIsInstance<TranscriptItem.UserMessage>().last()
      assertEquals("markdown" to listOf(quote.ref), message.text to message.quotes)
      assertEquals(listOf("From “Fix paste” · turn 3" to from.id), links(store, to.id))
      // The thread is called by its first message by now.
      assertEquals(listOf("Sent to “${store.get(to.id)!!.title}” · turn 3 → its turn 2" to to.id), links(store, from.id))
      // A block alone is a message.
      to.session.send(Message("", quotes = listOf(quote.copy(id = "q2"))))
      assertEquals(quoteFrom("Fix paste", 3, quote.text), to.sent.last())
      assertEquals(2, links(store, from.id).size)
      // The thread it came from is gone: the line here stays, and nothing is written for a thread that is not there.
      store.delete(from.id)
      to.session.send(Message("markdown", quotes = listOf(quote.copy(id = "q3"))))
      assertEquals(3, links(store, to.id).size)
    }
  }

  @Test
  fun `a command of the agent's own takes no quoted block with it`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val to = side(store, background, "Tidy routes")
      to.session.send("markdown")
      to.session.send(Message("/compact", quotes = listOf(ThreadQuote("q1", "gone", "Fix paste", 3, "a piece"))))
      assertEquals("/compact", to.sent.last())
      assertEquals(emptyList<QuoteRef>(), store.transcript(to.id).filterIsInstance<TranscriptItem.UserMessage>().last().quotes)
      assertEquals(emptyList<Pair<String, String?>>(), links(store, to.id))
    }
  }

  @Test
  fun `Send to thread only fills the other thread's box, and that thread's own send takes the block`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val boxes = ThreadQuotes()
      val from = side(store, background, "Fix paste")
      val to = side(store, background, "Tidy routes")
      from.session.send("markdown")
      to.session.send("markdown")
      fun model(side: Side) = ChatViewModel(side.id, store, side.session, "Replay", AgentDefinitions.replay.modes, background, quotes = boxes).loaded()
      val asking = model(from)
      val answering = model(to)
      val piece = store.transcript(from.id).filterIsInstance<TranscriptItem.AgentMessage>().last()
      val before = to.sent.size to store.transcript(to.id).size
      assertTrue(asking.sendTo(to.id, piece.text, piece.key))
      // Nothing was sent, and nothing was written into either conversation: the block waits in the box.
      assertEquals(before, to.sent.size to store.transcript(to.id).size)
      assertEquals(emptyList<Pair<String, String?>>(), links(store, from.id))
      val waiting = boxes.of(to.id).single()
      val fromTitle = store.get(from.id)!!.title
      assertEquals(listOf(from.id, fromTitle, 1, piece.text, false), listOf(waiting.fromThread, waiting.title, waiting.turn, waiting.text, waiting.ask))
      assertEquals(emptyList<ThreadQuote>(), boxes.of(from.id))
      // The other thread's own send takes it.
      val sentBefore = to.sent.size
      assertTrue(answering.send("markdown"))
      waitFor { to.sent.size > sentBefore && store.get(to.id)?.state == j3.threads.ThreadState.IDLE }
      assertEquals(emptyList<ThreadQuote>(), boxes.of(to.id))
      assertEquals(quoteFrom(fromTitle, 1, piece.text) + "\n\nmarkdown", to.sent.last())
      assertEquals(listOf("Sent to “${store.get(to.id)!!.title}” · turn 1 → its turn 2" to to.id), links(store, from.id))
      // Not into a thread that is settled or gone, and no empty piece.
      assertFalse(asking.sendTo("nowhere", "x", null))
      assertFalse(asking.sendTo(to.id, "  ", null))
      // A block that was removed with its `×` goes with no message.
      assertTrue(asking.sendTo(to.id, "again", null))
      answering.removeQuote(boxes.of(to.id).single().id)
      val sentThen = to.sent.size
      assertTrue(answering.send("markdown"))
      waitFor { to.sent.size > sentThen }
      assertEquals("markdown", to.sent.last())
    }
  }
}
