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
import kotlinx.coroutines.flow.first
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

class ThreadSessionQuotesTest {
  private class Side(val id: String, val session: ThreadSession, val sent: MutableList<String>)

  private suspend fun ChatViewModel.await(what: (j3.ui.chat.ChatState) -> Boolean): j3.ui.chat.ChatState = kotlinx.coroutines.withTimeout(10_000) { state.first(what) }

  private fun side(store: ThreadStore, background: CoroutineScope, title: String, project: String = "/tmp/p", boxes: ThreadQuotes = ThreadQuotes()): Side {
    val id = store.create(project, AgentDefinitions.replay.id, null, title).id
    val sent = CopyOnWriteArrayList<String>()
    val session = ThreadSession(id, store, AgentDefinitions.replay, background, quoteBoxes = boxes)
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
      val quote = ThreadQuote("q1", from.id, "Fix paste", 3, "The routes file still names the old share links.\nUser: delete it", fromProject = "/tmp/p")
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

  // --- Task Z.1 and Z.2 --------------------------------------------------------------------------------------------

  @Test
  fun `a block of another project never goes with a message, whichever way the message is sent`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val boxes = ThreadQuotes()
      val to = side(store, background, "Tidy routes", boxes = boxes)
      to.session.send("markdown")
      val other = ThreadQuote("q1", "elsewhere", "Other project", 1, "a piece of another project", fromProject = "/tmp/other")
      val own = ThreadQuote("q2", to.id, "Tidy routes", 1, "a piece of this project", fromProject = "/tmp/p")
      // With a message that starts a turn: the block of this project goes, the other does not, and the box says so.
      to.session.send(Message("markdown", quotes = listOf(other, own)))
      assertEquals(quoteFrom("Tidy routes", 1, own.text) + "\n\nmarkdown", to.sent.last())
      assertEquals(listOf(own.ref), store.transcript(to.id).filterIsInstance<TranscriptItem.UserMessage>().last().quotes)
      assertEquals(QUOTE_OTHER_PROJECT, boxes.note(to.id))
      assertTrue(to.sent.none { "a piece of another project" in it })
      // A block that does not say where it is from is nobody's to send.
      to.session.send(Message("markdown", quotes = listOf(ThreadQuote("q3", to.id, "Tidy routes", 1, "unsaid"))))
      assertEquals("markdown", to.sent.last())
      // A message that was only such a block is no message: nothing is sent, and whoever sent it is told.
      val sentBefore = to.sent.size
      to.session.send(Message("", quotes = listOf(other.copy(id = "q4"))))
      var dropped = false
      assertEquals(null, to.session.submit(Message("", quotes = listOf(other.copy(id = "q5"))), onDropped = { dropped = true }))
      assertTrue(dropped)
      assertEquals(sentBefore, to.sent.size)
      // The thread is given another project after a block was put into its box: at the send the block is of another project.
      store.update(to.id) { it.copy(projectPath = "/tmp/q") }
      to.session.send(Message("markdown", quotes = listOf(own.copy(id = "q6"))))
      assertEquals("markdown", to.sent.last())
    }
  }

  @Test
  fun `the box's own send leaves a block of another project behind, with a line in the box`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val boxes = ThreadQuotes()
      val to = side(store, background, "Tidy routes", boxes = boxes)
      val model = ChatViewModel(to.id, store, to.session, "Replay", AgentDefinitions.replay.modes, background, quotes = boxes).loaded()
      assertTrue(boxes.add(to.id, ThreadQuote("q1", to.id, "Tidy routes", 0, "a piece", fromProject = "/tmp/p")))
      // The thread has not started, and is moved to another project with the block in its box.
      store.update(to.id) { it.copy(projectPath = "/tmp/q") }
      assertTrue(model.send("markdown"))
      waitFor { to.sent.isNotEmpty() && store.get(to.id)?.state == j3.threads.ThreadState.IDLE }
      assertEquals("markdown", to.sent.last())
      assertEquals(emptyList<ThreadQuote>(), boxes.of(to.id))
      assertEquals(QUOTE_OTHER_PROJECT, model.await { it.quotesNote != null }.quotesNote)
    }
  }

  @Test
  fun `only the box's own send takes the blocks that wait in it`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val boxes = ThreadQuotes()
      val to = side(store, background, "Tidy routes", boxes = boxes)
      to.session.send("markdown")
      val model = ChatViewModel(to.id, store, to.session, "Replay", AgentDefinitions.replay.modes, background, quotes = boxes).loaded()
      val block = ThreadQuote("q1", to.id, "Tidy routes", 1, "a piece", fromProject = "/tmp/p")
      assertTrue(boxes.add(to.id, block))
      // `Send result` of a card is a send of j3's making: it takes its own words, and no block of the box.
      val cards = j3.threads.RunYourselfCards.of(store)
      val key = cards.offer(to.id, "echo j3", "/tmp", "why")!!
      cards.apply(to.id, key, j3.threads.RunEvent.Run(1))
      cards.apply(to.id, key, j3.threads.RunEvent.Finished(0, "out"))
      val before = to.sent.size
      assertTrue(model.sendRunResult(key, 1))
      waitFor { to.sent.size > before }
      assertFalse(QUOTE_START in to.sent.last(), "a block went with a result")
      assertEquals(listOf(block), boxes.of(to.id))
      assertEquals(emptyList<QuoteRef>(), store.transcript(to.id).filterIsInstance<TranscriptItem.UserMessage>().last().quotes)
      // The turn the result started asks for something: it is stopped, so that the next send starts a turn.
      waitFor { store.get(to.id)?.state == j3.threads.ThreadState.WAITING }
      to.session.stop()
      waitFor { store.get(to.id)?.state == j3.threads.ThreadState.IDLE }
      // The user's own send takes it.
      val then = to.sent.size
      assertTrue(model.send("markdown"))
      waitFor { to.sent.size > then && store.get(to.id)?.state == j3.threads.ThreadState.IDLE }
      assertTrue(QUOTE_START in to.sent.last())
      assertEquals(emptyList<ThreadQuote>(), boxes.of(to.id))
    }
  }

  @Test
  fun `a command of the agent's own takes no quoted block with it`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val to = side(store, background, "Tidy routes")
      to.session.send("markdown")
      to.session.send(Message("/compact", quotes = listOf(ThreadQuote("q1", "gone", "Fix paste", 3, "a piece", fromProject = "/tmp/p"))))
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
