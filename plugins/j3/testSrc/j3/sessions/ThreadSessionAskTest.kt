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

class ThreadSessionAskTest {
  private class Side(val id: String, val session: ThreadSession, val sent: MutableList<String>)

  private fun side(store: ThreadStore, background: CoroutineScope, title: String): Side {
    val id = store.create("/tmp/p", AgentDefinitions.replay.id, null, title).id
    val sent = CopyOnWriteArrayList<String>()
    val session = ThreadSession(id, store, AgentDefinitions.replay, background)
    session.sentToAgent = { sent += it }
    return Side(id, session, sent)
  }

  private fun offers(store: ThreadStore, id: String) = store.transcript(id).filterIsInstance<TranscriptItem.AnswerOffer>()

  @Test
  fun `the answer of the other thread's next turn is offered to the thread that asked, once, and nothing is sent by itself`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val boxes = ThreadQuotes()
      val asker = side(store, background, "Fix paste")
      val other = side(store, background, "Tidy routes")
      asker.session.send("markdown")
      other.session.send("markdown")
      val askerSent = asker.sent.size
      val ask = ThreadQuote("q1", asker.id, "Fix paste", 1, "Do the routes still name the old links?", ask = true)
      other.session.send(Message("markdown", quotes = listOf(ask)))
      // The turn ended: its answer stands in the asking thread as an offer. The asking thread's agent heard nothing.
      val offer = offers(store, asker.id).single()
      val answer = store.transcript(other.id).filterIsInstance<TranscriptItem.AgentMessage>().last().text
      assertEquals(TranscriptItem.AnswerOffer("offer-q1", other.id, store.get(other.id)!!.title, 2, answer, "Fix paste"), offer)
      assertEquals(askerSent, asker.sent.size)
      assertEquals(emptyList<ThreadQuote>(), boxes.of(asker.id))
      // A later turn of the other thread offers nothing more, and a block that only was sent asks for nothing.
      other.session.send("markdown")
      other.session.send(Message("markdown", quotes = listOf(ask.copy(id = "q2", ask = false))))
      assertEquals(1, offers(store, asker.id).size)
      // `Send answer back` puts the answer into the asking thread's box, unsent, and the offer is used: once.
      val model = ChatViewModel(asker.id, store, asker.session, "Replay", AgentDefinitions.replay.modes, background, quotes = boxes).loaded()
      assertTrue(model.settleOffer("offer-q1", used = true))
      assertEquals(listOf(ThreadQuote("answer-offer-q1", other.id, offer.fromTitle, 2, answer)), boxes.of(asker.id))
      assertEquals(OFFER_USED, offers(store, asker.id).single().state)
      assertEquals(askerSent, asker.sent.size)
      assertFalse(model.settleOffer("offer-q1", used = true))
      assertFalse(model.settleOffer("offer-q1", used = false))
      assertEquals(1, boxes.of(asker.id).size)
      // The same question answered again by a turn does not bring a used offer back.
      other.session.send(Message("markdown", quotes = listOf(ask)))
      assertEquals(OFFER_USED, offers(store, asker.id).single().state)
    }
  }

  @Test
  fun `an offer can be dismissed, and a thread that is gone is offered nothing`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val boxes = ThreadQuotes()
      val asker = side(store, background, "Fix paste")
      val other = side(store, background, "Tidy routes")
      asker.session.send("markdown")
      other.session.send(Message("markdown", quotes = listOf(ThreadQuote("q1", asker.id, "Fix paste", 1, "a question", ask = true))))
      val model = ChatViewModel(asker.id, store, asker.session, "Replay", AgentDefinitions.replay.modes, background, quotes = boxes).loaded()
      assertTrue(model.settleOffer("offer-q1", used = false))
      assertEquals(OFFER_DISMISSED, offers(store, asker.id).single().state)
      assertEquals(emptyList<ThreadQuote>(), boxes.of(asker.id))
      assertFalse(model.settleOffer("offer-q1", used = true))
      assertFalse(model.settleOffer("nothing", used = true))
      // The thread that asked is gone: the turn ends as any other, and nothing is written anywhere.
      val gone = side(store, background, "Gone")
      store.delete(gone.id)
      other.session.send(Message("markdown", quotes = listOf(ThreadQuote("q9", gone.id, "Gone", 1, "a question", ask = true))))
      assertEquals(j3.threads.ThreadState.IDLE, store.get(other.id)?.state)
    }
  }

  // --- Codex on Ask another thread ---------------------------------------------------------------------------------

  @Test
  fun `an answer goes back only to a thread of the same project, and an offer is on the disk when it is made and when it is settled`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val asker = side(store, background, "Fix paste")
      val other = side(store, background, "Tidy routes")
      asker.session.send("markdown")
      // The thread that answers was given another project after the question was put into its box.
      store.update(other.id) { it.copy(projectPath = "/tmp/elsewhere") }
      other.session.send(Message("markdown", quotes = listOf(ThreadQuote("q1", asker.id, "Fix paste", 1, "a question", ask = true))))
      assertEquals(emptyList<TranscriptItem.AnswerOffer>(), offers(store, asker.id))
      // In the same project: offered, and read back by a store that starts anew, as after a crash.
      store.update(other.id) { it.copy(projectPath = "/tmp/p") }
      other.session.send(Message("markdown", quotes = listOf(ThreadQuote("q2", asker.id, "Fix paste", 1, "a question", ask = true))))
      assertEquals(listOf(OFFER_OFFERED), ThreadStore().transcript(asker.id).filterIsInstance<TranscriptItem.AnswerOffer>().map { it.state })
      assertTrue(settleOffer(store, ThreadQuotes(), asker.id, "offer-q2", used = false))
      assertEquals(listOf(OFFER_DISMISSED), ThreadStore().transcript(asker.id).filterIsInstance<TranscriptItem.AnswerOffer>().map { it.state })
    }
  }
}
