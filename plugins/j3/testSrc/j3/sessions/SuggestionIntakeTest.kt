package j3.sessions

import j3.agents.AgentEvent
import j3.agents.Message
import j3.agents.QuestionField
import j3.agents.agentTest
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.delay
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** A suggestion that was taken and not changed is a message for the moment it was offered in, and for no other (#91). */
class SuggestionIntakeTest {
  /** What happens between the take and the step in which the session takes the message in. Each is over again when that comes. */
  private val between: Map<String, suspend (ThreadSessionOwnTurnTest.Fixture) -> Unit> = mapOf(
    "a turn of the agent's own" to { f ->
      val own = f.agent().wake()
      own.send(AgentEvent.MessageChunk("by itself"))
      f.await("it is read") { f.items().any { it is TranscriptItem.AgentMessage && it.text == "by itself" } }
      own.finish()
      f.awaitIdle()
    },
    "a turn of the user" to { f -> f.session.send("other words") },
    "a message of another thread" to { f ->
      f.session.deliverFromThread(j3.talk.ThreadFacts("other", "Tidy routes", "Codex", "/tmp", j3.threads.ThreadState.IDLE, null, false), "Which file?", onDropped = {})
      f.await("it is answered") { f.items().any { it is TranscriptItem.FromThread } }
      f.awaitIdle()
    },
  )

  @Test
  fun `a take that came too late is refused by the session itself, sends and queues nothing, and says why`() = withTempHome {
    agentTest { background ->
      for ((what, happens) in between) {
        val f = ThreadSessionOwnTurnTest.fixture(background, folder = "/tmp")
        try {
          f.session.send("go")
          val take = SuggestionTake(f.session.offers.value)
          happens(f)
          val rows = f.items().size
          var dropped = 0
          assertNull(f.session.submit(Message("Run the tests"), onDropped = { dropped++ }, take = take), what)
          assertEquals(true to 1, take.withdrawn to dropped, what)
          delay(50)
          assertEquals(rows, f.items().size, what)
          assertEquals(emptyList<QueuedMessage>(), f.session.queued.value, what)
        }
        finally { f.session.close() }
      }
    }
  }

  @Test
  fun `a take with nothing in between goes once, and the same take does not go again`() = withTempHome {
    agentTest { background ->
      val f = ThreadSessionOwnTurnTest.fixture(background, folder = "/tmp")
      try {
        f.session.send("go")
        val take = SuggestionTake(f.session.offers.value)
        assertNotNull(f.session.submit(Message("Run the tests"), take = take))
        f.awaitIdle()
        assertEquals(false, take.withdrawn)
        assertNull(f.session.submit(Message("Run the tests"), take = take))
        assertEquals(true, take.withdrawn)
        // The same words, typed: they are the user's.
        assertNotNull(f.session.submit(Message("Run the tests")))
        f.awaitIdle()
        assertEquals(listOf("go", "Run the tests", "Run the tests"), f.items().filterIsInstance<TranscriptItem.UserMessage>().map { it.text })
      }
      finally { f.session.close() }
    }
  }

  @Test
  fun `a message that waits, and a card, each end what was offered before them`() = withTempHome {
    agentTest { background ->
      val f = ThreadSessionOwnTurnTest.fixture(background, folder = "/tmp")
      try {
        f.session.send("go")
        val own = f.agent().wake()
        own.send(AgentEvent.MessageChunk("by itself"))
        f.await("it runs") { f.items().any { it is TranscriptItem.AgentMessage && it.text == "by itself" } }
        val running = f.session.offers.value
        f.session.submit("later")
        val queued = f.session.offers.value
        assertEquals(true, queued > running)
        own.send(AgentEvent.QuestionAsked("q1", null, "Which one?", listOf(QuestionField("a", "Which one?", freeText = true))))
        f.await("the question waits") { f.store.get(f.id)?.question == true }
        assertEquals(true, f.session.offers.value > queued)
        f.session.stop()
        own.finish()
        f.awaitIdle()
      }
      finally { f.session.close() }
    }
  }

  @Test
  fun `the session knows the reply that ended, who began it and how, and no other`() = withTempHome {
    agentTest { background ->
      val f = ThreadSessionOwnTurnTest.fixture(background, folder = "/tmp")
      try {
        assertNull(f.session.replies.now.value)
        f.session.send("go")
        val first = f.session.replies.now.value!!.reply
        assertEquals(EndedReply(f.session.offers.value, "scripted", j3.threads.TurnOutcome.DONE, "end_turn", folder = "/tmp"), first)
        // The end of work in the background writes another time of the end. It is no other reply.
        f.store.update(f.id) { it.copy(finishedAt = (it.finishedAt ?: 0) + 5_000, backgroundFinishedAt = (it.finishedAt ?: 0) + 5_000) }
        f.session.suggestionsDone(first.number)
        assertEquals(true, f.session.replies.now.value!!.over)
        val own = f.agent().wake()
        own.send(AgentEvent.MessageChunk("by itself"))
        f.await("it is read") { f.items().any { it is TranscriptItem.AgentMessage && it.text == "by itself" } }
        assertNull(f.session.replies.now.value)
        own.finish()
        f.awaitIdle()
        f.await("its end is known") { f.session.replies.now.value != null }
        val second = f.session.replies.now.value!!.reply
        assertEquals(false to true, second.byUser to (second.number > first.number))
      }
      finally { f.session.close() }
    }
  }

  @Test
  fun `a message that a Stop left in the queue blocks the suggestions, also once it is taken out`() = withTempHome {
    agentTest { background ->
      val f = ThreadSessionOwnTurnTest.fixture(background, folder = "/tmp")
      try {
        f.session.send("go")
        val own = f.agent().wake()
        own.send(AgentEvent.MessageChunk("by itself"))
        f.await("it runs") { f.items().any { it is TranscriptItem.AgentMessage && it.text == "by itself" } }
        val waits = f.session.submit("later")!!.message.id
        f.session.stop()
        own.finish()
        f.awaitIdle()
        assertNull(f.session.replies.now.value)
        f.session.removeQueued(waits)
        assertNull(f.session.replies.now.value)
      }
      finally { f.session.close() }
    }
  }

  @Test
  fun `the agent is asked in a thread of the user alone, and only while the switch is on`() = withTempHome {
    agentTest { background ->
      val on = kotlinx.coroutines.flow.MutableStateFlow(true)
      val review = j3.review.ReviewOf("other", "Other", "")
      for ((asks, given, change) in listOf<Triple<Boolean, Boolean, (j3.threads.J3Thread) -> j3.threads.J3Thread>>(
        Triple(true, true) { it }, Triple(false, false) { it }, Triple(false, true) { it.copy(reviewOf = review) },
        Triple(false, true) { it.copy(startedBy = j3.threads.StartedBy("other", "Other")) },
      )) {
        on.value = given
        val f = ThreadSessionOwnTurnTest.fixture(background, folder = "/tmp", suggesting = SuggestionHub(on))
        try {
          f.store.update(f.id, change)
          f.session.send("go")
          assertEquals(asks, f.agent().asked)
          // Off, and in a review: j3's own sentences are not offered either.
          assertEquals(given && !f.thread().isReview, f.session.replies.now.value != null)
          if (f.thread().isReview) {
            f.agent().proposals.send(j3.agents.Proposal(listOf("Fix them")))
            delay(50)
            assertEquals(null, f.session.replies.now.value)
          }
        }
        finally { f.session.close() }
      }
    }
  }

  @Test
  fun `what the agent proposes is checked, belongs to its last reply, and makes the box wait from then on`() = withTempHome {
    agentTest { background ->
      val hub = SuggestionHub(kotlinx.coroutines.flow.MutableStateFlow(true))
      val f = ThreadSessionOwnTurnTest.fixture(background, folder = "/tmp", suggesting = hub)
      try {
        f.session.send("go")
        fun texts() = f.session.replies.now.value?.texts
        // Nobody knows yet that this agent does it.
        assertEquals(false to false, f.session.replies.now.value!!.waits to hub.proposes("scripted"))
        f.agent().proposals.send(j3.agents.Proposal(listOf("/clear", "go", "Run  the\ntests", "x".repeat(121), "run the tests", "Commit it")))
        f.await("they are there") { texts()?.isNotEmpty() == true }
        assertEquals(listOf("Run the tests", "Commit it"), texts())
        assertEquals(true, hub.proposes("scripted"))
        f.agent().proposals.send(j3.agents.Proposal(emptyList()))
        f.await("they are withdrawn") { texts() == emptyList<String>() }
        f.session.send("again")
        assertEquals(true, f.session.replies.now.value!!.waits)
        // Settings can say that this one goes on until it starts again.
        assertEquals(mapOf(f.id to "scripted"), hub.asking.value)
        f.session.suggestionsOff()
        assertNull(f.session.replies.now.value)
        f.session.close()
        assertEquals(emptyMap<String, String>(), hub.asking.value)
      }
      finally { f.session.close() }
    }
  }

  @Test
  fun `Codex on 41b9fcb04dd2 - a no of the user while the agent starts is a no, and Settings does not say that it asks`() = withTempHome {
    agentTest { background ->
      val on = kotlinx.coroutines.flow.MutableStateFlow(true)
      val hub = SuggestionHub(on)
      val f = ThreadSessionOwnTurnTest.fixture(background, folder = "/tmp", suggesting = hub, starts = { it.greeting = { on.value = false } })
      try {
        f.session.send("go")
        assertEquals(false, f.agent().asked)
        assertEquals(emptyMap<String, String>(), hub.asking.value)
        assertNull(f.session.replies.now.value)
      }
      finally { f.session.close() }
    }
  }

  @Test
  fun `a close while the agent is being taken in leaves nothing registered that says it still asks`() = withTempHome {
    agentTest { background ->
      val hub = SuggestionHub(kotlinx.coroutines.flow.MutableStateFlow(true))
      var session: ThreadSession? = null
      // Asked right before it is registered: the close comes in that very moment.
      val f = ThreadSessionOwnTurnTest.fixture(background, folder = "/tmp", suggesting = hub, starts = { it.whenAsked = { session?.close() } })
      session = f.session
      f.session.submit("go")
      f.await("the agent was closed") { f.agentOrNull()?.closed == true }
      f.await("the turn is over") { !f.session.busy }
      assertEquals(emptyMap<String, String>(), hub.asking.value)
      assertEquals(0, f.agent().listening.get(), "nobody reads what a closed agent proposes")
    }
  }

  @Test
  fun `a close right after the agent was taken in leaves nobody listening to it`() = withTempHome {
    agentTest { background ->
      val f = ThreadSessionOwnTurnTest.fixture(background, folder = "/tmp")
      f.session.restartStep = { if (it == RestartStep.LISTENING) f.session.close() }
      f.session.submit("go")
      f.await("the agent was closed") { f.agentOrNull()?.closed == true }
      f.await("the turn is over") { !f.session.busy }
      delay(100)
      assertEquals(0, f.agent().hearing.get())
    }
  }
}
