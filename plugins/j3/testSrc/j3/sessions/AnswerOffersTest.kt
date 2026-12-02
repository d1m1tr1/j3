package j3.sessions

import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class AnswerOffersTest {
  private val ask = QuoteRef("q1", "asker", "Fix paste", 3, ask = true)
  private val sent = QuoteRef("q2", "asker", "Fix paste", 3, ask = false)
  private val items = listOf<TranscriptItem>(
    TranscriptItem.UserMessage("t1-u", "first"), TranscriptItem.AgentMessage("t1-m1", "one"),
    TranscriptItem.UserMessage("t2-u", "what about this?", quotes = listOf(ask, sent)), TranscriptItem.AgentMessage("t2-m1", "Looking."),
    TranscriptItem.UserMessage("t2-s1", "and this", steer = true, quotes = listOf(QuoteRef("q3", "other", "Review", 1, ask = true), ask)),
    TranscriptItem.AgentMessage("t2-m2", "The routes are **fine**."), TranscriptItem.AgentMessage("t2-m3", "  "),
    TranscriptItem.UserMessage("t3-u", "third"),
  )

  @Test
  fun `the answer of a turn is the last thing the agent said in it`() {
    assertEquals("The routes are **fine**.", answerOfTurn(items, 2))
    assertEquals("one", answerOfTurn(items, 1))
    assertNull(answerOfTurn(items, 3))
    assertNull(answerOfTurn(items, 9))
  }

  @Test
  fun `the questions of a turn are the blocks that asked, of its message and of what was steered into it, each once`() {
    assertEquals(listOf("q1", "q3"), asksOfTurn(items, 2).map { it.id })
    assertEquals(emptyList<QuoteRef>(), asksOfTurn(items, 1))
    assertEquals(emptyList<QuoteRef>(), asksOfTurn(items, 3))
  }

  @Test
  fun `an offer says who answered what, and what became of it`() {
    val offer = answerOffer(ask, "answerer", "Tidy routes", 9, "The routes are fine.")
    assertEquals(TranscriptItem.AnswerOffer("offer-q1", "answerer", "Tidy routes", 9, "The routes are fine.", "Fix paste"), offer)
    assertEquals("/p/a", answerOffer(ask, "answerer", "Tidy routes", 9, "The routes are fine.", project = "/p/a").project)
    assertEquals("“Tidy routes” answered your question from “Fix paste”" to " · turn 9", offerWords(offer))
    assertEquals("Puts the answer into the message box of “Fix paste” as a quoted block. You send it there.", offerNote(offer))
    assertNull(offerOutcome(offer))
    assertEquals("“Tidy routes” answered your question from “Fix paste” · turn 9 · put into the message box", offerOutcome(offer.copy(state = OFFER_USED)))
    assertEquals("“Tidy routes” answered your question from “Fix paste” · turn 9 · dismissed", offerOutcome(offer.copy(state = OFFER_DISMISSED)))
    // The answer goes back as a piece of the thread that gave it.
    assertEquals(ThreadQuote("answer-offer-q1", "answerer", "Tidy routes", 9, "The routes are fine."), answerQuote(offer))
    // An answer of any length is kept bounded.
    assertEquals(QUOTE_MAX_CHARS, answerOffer(ask, "a", "T", 1, "x".repeat(QUOTE_MAX_CHARS + 10)).answer.length)
  }

  // --- Codex on Ask another thread ---------------------------------------------------------------------------------

  @Test
  fun `a turn is found by the key of its message, also after a turn before it was cut away`() {
    // Turn 2 was cut: the next turn is the third the thread ever had, and the second it shows.
    val shown = listOf<TranscriptItem>(
      TranscriptItem.UserMessage("t1-u", "first"), TranscriptItem.AgentMessage("t1-m1", "one"),
      TranscriptItem.UserMessage("t3-u", "asked", quotes = listOf(ask)), TranscriptItem.AgentMessage("t3-m1", "the answer"),
    )
    assertEquals(listOf("q1"), asksOfTurn(shown, 3).map { it.id })
    assertEquals("the answer", answerOfTurn(shown, 3))
    assertEquals(emptyList<QuoteRef>(), asksOfTurn(shown, 2))
    assertNull(answerOfTurn(shown, 2))
  }

  @Test
  fun `an answer is never cut through a character`() {
    val cut = answerOffer(ask, "a", "T", 1, "x".repeat(QUOTE_MAX_CHARS - 2) + "😀" + "x").answer
    assertEquals("x".repeat(QUOTE_MAX_CHARS - 2) + "…", cut)
  }

  // --- Codex on Task Z.1 and Z.6 -----------------------------------------------------------------------------------

  @Test
  fun `an answer is of the project its thread was of when it answered, whatever became of the two threads since`() = j3.withTempHome {
    val store = j3.threads.ThreadStore()
    val boxes = ThreadQuotes()
    val asker = store.create("/tmp/p", "replay", null, "Fix paste").id
    // The offer says the project of the thread that answered. That thread is gone, and the asking thread was moved.
    store.append(asker, answerOffer(ask.copy(id = "q1"), "gone", "Tidy routes", 2, "The routes are fine.", project = "/tmp/p"))
    store.append(asker, answerOffer(ask.copy(id = "q2"), "gone", "Tidy routes", 3, "An older offer.").copy(project = null))
    store.update(asker) { it.copy(projectPath = "/tmp/q") }
    assertEquals(OfferSettled.DONE, settleOfferSaid(store, boxes, asker, "offer-q1", used = true))
    assertEquals(OfferSettled.DONE, settleOfferSaid(store, boxes, asker, "offer-q2", used = true))
    // Never the project of the thread that receives it: the first is of the project it came from, the second of none, and neither goes with a message here.
    assertEquals(listOf("/tmp/p", null), boxes.of(asker).map { it.fromProject })
    assertEquals(emptyList<ThreadQuote>(), quotesOfProject(boxes.of(asker), "/tmp/q") { false }.first)
  }

  @Test
  fun `the questions a thread was asked and did not answer, for when it is deleted`() {
    // q1 is asked twice (with the message and with a steer), q3 once, q2 asks for nothing.
    assertEquals(listOf("q1", "q3"), unansweredAsks(items) { false }.map { it.id })
    assertEquals(listOf("q3"), unansweredAsks(items) { it.id == "q1" }.map { it.id })
    assertEquals("\"Tidy routes\" is no longer there.", askedGoneNotice("Tidy routes"))
    assertEquals("\"a b\" is no longer there.", askedGoneNotice("a\nb"))
  }

  @Test
  fun `a thread that is deleted before it answers tells each thread that asked it, once the deletion went through`() = j3.withTempHome {
    val store = j3.threads.ThreadStore()
    val asker = store.create("/tmp/p", "replay", null, "Fix paste").id
    val answered = store.create("/tmp/p", "replay", null, "Answered asker").id
    val asked = store.create("/tmp/p", "replay", null, "Tidy routes").id
    val open = QuoteRef("qa", asker, "Fix paste", 2, ask = true)
    val done = QuoteRef("qb", answered, "Answered asker", 1, ask = true)
    store.append(asked, TranscriptItem.UserMessage("t1-u", "which file?", quotes = listOf(open, done, QuoteRef("qc", asker, "Fix paste", 2, ask = false))))
    store.append(answered, TranscriptItem.AnswerOffer(offerKey("qb"), asked, "Tidy routes", 1, "routes.go", "Answered asker"))
    // A deletion that fails tells nobody.
    val failing = tellingAskers(store) { throw IllegalStateException("disk") }
    org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException::class.java) { failing(asked) }
    assertEquals(0, store.transcript(asker).size)
    tellingAskers(store) { store.delete(it) }(asked)
    assertNull(store.get(asked))
    assertEquals(listOf("\"Tidy routes\" is no longer there."), store.transcript(asker).filterIsInstance<TranscriptItem.Notice>().map { it.text })
    // The thread whose question was answered already hears nothing more.
    assertEquals(1, store.transcript(answered).size)
  }

  @Test
  fun `Codex on ed5f965e66 - one asker that cannot be read keeps no other from being told, and another project is told nothing`() = j3.withTempHome {
    val broken = java.util.concurrent.atomic.AtomicReference<String?>(null)
    val store = object : j3.threads.ThreadStore() {
      override fun transcript(id: String): List<TranscriptItem> = if (id == broken.get()) throw java.io.UncheckedIOException(java.io.IOException("disk")) else super.transcript(id)
    }
    val unreadable = store.create("/tmp/p", "replay", null, "Unreadable").id
    val readable = store.create("/tmp/p", "replay", null, "Readable").id
    val elsewhere = store.create("/tmp/other", "replay", null, "Elsewhere").id
    val asked = store.create("/tmp/p", "replay", null, "Tidy routes").id
    store.append(asked, TranscriptItem.UserMessage("t1-u", "which file?", quotes = listOf(
      QuoteRef("q1", unreadable, "Unreadable", 1, ask = true), QuoteRef("q2", readable, "Readable", 1, ask = true), QuoteRef("q3", elsewhere, "Elsewhere", 1, ask = true))))
    broken.set(unreadable)
    tellingAskers(store) { store.delete(it) }(asked)
    broken.set(null)
    assertEquals(listOf("\"Tidy routes\" is no longer there."), store.transcript(readable).filterIsInstance<TranscriptItem.Notice>().map { it.text })
    // Whether it was answered could not be read: it is told all the same.
    assertEquals(1, store.transcript(unreadable).filterIsInstance<TranscriptItem.Notice>().size)
    assertEquals(0, store.transcript(elsewhere).size)
  }
}
