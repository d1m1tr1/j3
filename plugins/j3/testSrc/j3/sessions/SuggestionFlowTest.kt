package j3.sessions

import j3.agents.AgentEnd
import j3.agents.AgentEvent
import j3.agents.AgentGate
import j3.agents.Message
import j3.agents.agentTest
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** When a session makes a request of j3's for the next message, and what ends it (#91). The provider is a fake: nothing is started. */
class SuggestionFlowTest {
  private class Fake : SuggestionProvider {
    val prompts = CopyOnWriteArrayList<String>()
    val cancelled = AtomicInteger()
    @Volatile var answer: suspend () -> SuggestionAnswer? = { SuggestionAnswer.Said("Run the tests", 900) }
    /** Runs right before the look at whether it is still wanted. */
    @Volatile var before: suspend () -> Unit = {}
    override suspend fun ask(prompt: String, wanted: () -> Boolean, ended: (AgentEnd) -> Unit): SuggestionAnswer? {
      try {
        before()
        if (!wanted()) return null
        prompts += prompt
        return answer()
      }
      catch (e: kotlinx.coroutines.CancellationException) {
        cancelled.incrementAndGet()
        throw e
      }
      finally { ended(AgentEnd()) }
    }
  }

  private class Rig(val f: ThreadSessionOwnTurnTest.Fixture, val fake: Fake, val on: MutableStateFlow<Boolean>, val hub: SuggestionHub) {
    val now get() = f.session.replies.now.value
    val open = BoxView(shown = true, focused = true, empty = true)
    suspend fun says(text: String = "Round the totals", typed: String? = text) {
      f.session.submit(Message(text, typed = typed))
      f.awaitIdle()
      f.await("its end is known") { !f.session.busy }
    }
    fun decision() {
      val question = j3.threads.ThreadDecision("d1", "Which one?", listOf("A", "B"), null, 1L, 1)
      f.store.append(f.id, j3.threads.TranscriptItem.Notice("d1", "Which one?", isError = false, decision = question))
    }
    suspend fun settled() = f.await("the request is over") { now?.waits != true }
  }

  private var limits = emptyList<j3.usage.UsageLimit>()
  private var switch = true
  /** Runs when the limits are looked at, which is while the end of a reply is being told. */
  private var looked: () -> Unit = {}

  private fun rig(pauseMs: Long = 0, test: suspend CoroutineScope.(Rig) -> Unit) = withTempHome {
    agentTest { background ->
      val fake = Fake()
      val on = MutableStateFlow(true)
      val hub = SuggestionHub(on, SuggestionRequests(mapOf("scripted" to fake), { looked(); limits }, gate = AgentGate()), pauseMs) { switch }
      val f = ThreadSessionOwnTurnTest.fixture(background, folder = "/tmp", steers = true, suggesting = hub)
      val rig = Rig(f, fake, on, hub)
      try {
        f.session.boxSeen("box", rig.open)
        test(rig)
      }
      finally { f.session.close() }
    }
  }

  @Test
  fun `after a reply one request goes, with what the user typed and what the agent said, and its answer is offered`() = rig { r ->
    r.says("Comment: src/App.kt:3 val key = 1\nRound the totals", typed = "Round the totals")
    r.f.await("it is offered") { r.now?.texts == listOf("Run the tests") }
    assertEquals(false, r.now!!.waits)
    val prompt = r.fake.prompts.single()
    assertTrue("{\"user\":\"Round the totals\",\"reply\":\"started\"}" in prompt, prompt)
    assertFalse("val key" in prompt)
    delay(50)
    assertEquals(1, r.fake.prompts.size)
  }

  @Test
  fun `no request goes, and the box waits for none, where nobody would see it or nothing is known`() {
    val cases = listOf<Pair<String, suspend (Rig) -> Unit>>(
      "not in sight" to { r -> r.f.session.boxSeen("box", r.open.copy(shown = false)); r.says() },
      "another app in front" to { r -> r.f.session.boxSeen("box", r.open.copy(focused = false)); r.says() },
      "words in the box" to { r -> r.f.session.boxSeen("box", r.open.copy(empty = false)); r.says() },
      "no box" to { r -> r.f.session.boxSeen("box", null); r.says() },
      "not known what was typed" to { r -> r.says(typed = null) },
      "only files" to { r -> r.says(typed = " ") },
      "the agent does it itself" to { r -> r.hub.proposedItself("scripted"); r.says() },
      "plan mode" to { r -> r.f.store.update(r.f.id) { it.copy(permissionMode = j3.permissions.PermissionMode.PLAN) }; r.says() },
      "a review" to { r -> r.f.store.update(r.f.id) { it.copy(startedBy = j3.threads.StartedBy("o", "Other")) }; r.says() },
      "switched off" to { r -> r.on.value = false; r.says() },
      "a decision that waits" to { r -> r.decision(); r.says() },
    )
    for ((what, happens) in cases) rig { r ->
      happens(r)
      // For an agent that proposes something itself the box waits, as it does for Claude Code: for that, and for no request.
      assertEquals(what == "the agent does it itself", r.now?.waits == true, what)
      delay(50)
      assertEquals(emptyList<String>(), r.fake.prompts.toList(), what)
    }
  }

  @Test
  fun `what comes in the pause stops it before the program starts, and what comes before the talk goes stops that`() {
    val events = listOf<Pair<String, suspend (Rig) -> Unit>>(
      "typing" to { r -> r.f.session.boxSeen("box", r.open.copy(empty = false)) },
      "another tab" to { r -> r.f.session.boxSeen("box", r.open.copy(shown = false)) },
      "Esc" to { r -> r.f.session.suggestionsDone(r.now!!.reply.number) },
      "the switch" to { r -> r.on.value = false; r.f.session.suggestionsOff() },
      "a turn of the agent's own" to { r -> r.f.agent().wake().let { it.send(AgentEvent.MessageChunk("x")); r.f.await("it runs") { r.now == null }; it.finish() } },
      "another model" to { r -> r.f.session.selectModel("other") },
      // Codex on 41b9fcb04dd2: the switch before anybody was told of it, another thread that finds that the agent does it itself, and
      // what the thread can come to need meanwhile.
      "the switch, not told yet" to { r -> switch = false },
      "the agent does it itself in another thread" to { r -> r.hub.proposedItself("scripted") },
      "Plan" to { r -> r.f.store.update(r.f.id) { it.copy(permissionMode = j3.permissions.PermissionMode.PLAN) } },
      "work in the background" to { r -> r.f.store.update(r.f.id) { it.copy(live = j3.threads.LiveCounts(commands = 1)) } },
      "an account that is full" to { r -> limits = listOf(j3.usage.UsageLimit("five_hour", null, 80.0, null)) },
      "a decision" to { r -> r.decision() },
    )
    for ((what, happens) in events) for (late in listOf(false, true)) rig(pauseMs = if (late) 0 else 150) { r ->
      limits = emptyList()
      switch = true
      val reached = CompletableDeferred<Unit>()
      val goes = CompletableDeferred<Unit>()
      if (late) r.fake.before = { reached.complete(Unit); goes.await() }
      r.says()
      if (late) reached.await() else assertEquals(true, r.now?.waits, what)
      happens(r)
      goes.complete(Unit)
      delay(300)
      assertEquals(emptyList<String>(), r.fake.prompts.toList(), "$what late=$late")
      assertEquals(emptyList<String>(), r.now?.texts.orEmpty(), "$what late=$late")
      assertEquals(false, r.now?.waits == true, "$what late=$late")
    }
  }

  @Test
  fun `a message in the queue between the pause and the prompt stops it, also a paused one of another thread`() = rig { r ->
    val reached = CompletableDeferred<Unit>()
    val goes = CompletableDeferred<Unit>()
    r.fake.before = { reached.complete(Unit); goes.await() }
    r.says()
    reached.await()
    val reservation = r.f.session.beginSwitch()!!
    r.f.session.deliverFromThread(j3.talk.ThreadFacts("other", "Tidy routes", "Codex", "/tmp", j3.threads.ThreadState.IDLE, null, false), "Which file?", onDropped = {})
    r.f.session.endSwitch(reservation, changed = false)
    assertEquals(1, r.f.session.queued.value.size)
    goes.complete(Unit)
    delay(200)
    assertEquals(emptyList<String>(), r.fake.prompts.toList())
    assertEquals(null, r.now)
  }

  @Test
  fun `while it answers, all but another window in front ends it, and its answer is dropped`() {
    for (what in listOf("typing", "a message", "the agent's own", "focus")) rig { r ->
      val answers = CompletableDeferred<SuggestionAnswer?>()
      r.fake.answer = { answers.await() }
      r.says()
      r.f.await("it is asked") { r.fake.prompts.size == 1 }
      when (what) {
        "typing" -> r.f.session.boxSeen("box", r.open.copy(empty = false))
        "a message" -> { r.fake.answer = { awaitCancellation() }; r.says("again") }
        "the agent's own" -> r.f.session.replies.proposed(listOf("Commit it"))
        else -> r.f.session.boxSeen("box", r.open.copy(focused = false))
      }
      if (what == "focus") {
        delay(50)
        answers.complete(SuggestionAnswer.Said("Run the tests", 900))
        r.settled()
        assertEquals(listOf("Run the tests") to 0, r.now!!.texts to r.fake.cancelled.get())
      }
      else {
        r.f.await("it is cancelled after $what") { r.fake.cancelled.get() == 1 }
        assertFalse("Run the tests" in r.now?.texts.orEmpty(), what)
        if (what == "the agent's own") assertEquals(ReplyOffers(r.now!!.reply, listOf("Commit it")), r.now)
      }
    }
  }

  @Test
  fun `an answer that does not pass the checks is not there, and the fixed sentences come`() {
    for (bad in listOf("NONE", "I'll run the tests", "Round the totals", "/clear", "two\nlines")) rig { r ->
      r.fake.answer = { SuggestionAnswer.Said(bad, 900) }
      r.says()
      r.f.await("it is asked") { r.fake.prompts.size == 1 }
      r.settled()
      assertEquals(emptyList<String>(), r.now!!.texts, bad)
    }
  }

  @Test
  fun `one that is taken starts the count of the unused again, and one of the agent does not`() = rig { r ->
    repeat(19) { r.hub.requests!!.shown("scripted") }
    r.says()
    r.f.await("it is offered") { r.now?.texts == listOf("Run the tests") }
    r.f.session.suggestionTaken("Commit it")
    assertFalse(r.hub.requests!!.due("scripted"))
    r.f.session.suggestionTaken("Run the tests")
    repeat(3) { assertTrue(r.hub.requests!!.due("scripted")) }
  }

  @Test
  fun `Codex on 41b9fcb04dd2 - what the agent proposes ends a request of another thread that runs`() = rig { r ->
    r.fake.answer = { awaitCancellation() }
    r.says()
    r.f.await("it is asked") { r.fake.prompts.size == 1 }
    r.hub.proposedItself("scripted")
    r.f.await("it is cancelled") { r.fake.cancelled.get() == 1 }
    r.settled()
  }

  @Test
  fun `Codex on 41b9fcb04dd2 - what ends the offers while the end of a reply is being told ends them for that reply too`() = rig { r ->
    looked = { looked = {}; r.f.session.suggestionsOff() }
    r.says()
    delay(100)
    assertEquals(null, r.now)
    assertEquals(emptyList<String>(), r.fake.prompts.toList())
  }

  @Test
  fun `second review - a reply that also answers another thread, or something that the user did not type, goes nowhere`() {
    for (what in listOf("a thread", "a note", "words not known to be typed")) rig { r ->
      // The first reply is of the user alone, and is asked for.
      r.says()
      r.f.await("it is asked") { r.fake.prompts.size == 1 }
      r.settled()
      val gate = CompletableDeferred<Unit>()
      r.f.agent().promptGate = gate
      r.f.session.submit(Message("Tidy it", typed = "Tidy it"))
      // The thread works a moment before its message is written: a steered one written in between would be of the reply before.
      r.f.await("its message is written") { r.f.store.transcript(r.f.id).any { it is j3.threads.TranscriptItem.UserMessage && it.text == "Tidy it" } }
      val steered = when (what) {
        "words not known to be typed" -> j3.threads.TranscriptItem.UserMessage("t2-s1", "src/App.kt:3 val key = 1", steer = true)
        else -> j3.threads.TranscriptItem.FromThread("t2-s1", "other", "Tidy routes", "Codex", "Which key?", note = what == "a note", steer = true)
      }
      r.f.store.append(r.f.id, steered)
      gate.complete(Unit)
      r.f.awaitIdle()
      delay(100)
      assertEquals(1, r.fake.prompts.size, what)
      assertEquals(false, r.now?.waits == true, what)
    }
  }

  @Test
  fun `second review - to settle, to delete and to close ends the offers and a request on its way, for good`() {
    val ends = listOf<Pair<String, suspend (Rig) -> Unit>>(
      "settled" to { r -> r.f.store.update(r.f.id) { it.copy(state = j3.threads.ThreadState.SETTLED) } },
      "archived" to { r -> r.f.store.update(r.f.id) { it.copy(state = j3.threads.ThreadState.SETTLED, archivedAt = 1L) } },
      "deleted" to { r -> r.f.session.refuseWork() },
      "closed" to { r -> r.f.session.close() },
    )
    for ((what, happens) in ends) for (when_ in listOf("pause", "answer", "offered")) rig(pauseMs = if (when_ == "pause") 150 else 0) { r ->
      if (when_ == "answer") r.fake.answer = { awaitCancellation() }
      r.says()
      when (when_) {
        "answer" -> r.f.await("it is asked") { r.fake.prompts.size == 1 }
        "offered" -> r.f.await("it is offered") { r.now?.texts == listOf("Run the tests") }
      }
      happens(r)
      r.f.await("$what at $when_ ends it") { r.now == null }
      if (when_ == "answer") r.f.await("it is cancelled") { r.fake.cancelled.get() == 1 }
      if (what == "settled") r.f.store.update(r.f.id) { it.copy(state = j3.threads.ThreadState.IDLE) }
      delay(250)
      assertEquals(null, r.now, "$what at $when_")
      assertEquals(if (when_ == "pause") 0 else 1, r.fake.prompts.size, "$what at $when_")
    }
  }

  @Test
  fun `second review - what happens in the pause ends the request, also when it is over before the pause is`() {
    val events = listOf<Pair<String, suspend (Rig) -> Unit>>(
      // With nothing between the two: no look from outside sees the box hidden.
      "hidden" to { r -> r.f.session.boxSeen("box", r.open.copy(shown = false)); r.f.session.boxSeen("box", r.open) },
      "typed and emptied" to { r -> r.f.session.boxSeen("box", r.open.copy(empty = false)); r.f.session.boxSeen("box", r.open) },
      "gone and back" to { r -> r.f.session.boxSeen("box", null); r.f.session.boxSeen("box", r.open) },
      // With nothing between the two, as the user's own press does it.
      "Plan and back" to { r -> for (mode in listOf(j3.permissions.PermissionMode.PLAN, j3.permissions.PermissionMode.SUPERVISED)) r.f.session.selectPermissionMode(mode) },
      "Plan" to { r -> for (mode in listOf(j3.permissions.PermissionMode.PLAN, j3.permissions.PermissionMode.SUPERVISED)) { r.f.store.update(r.f.id) { it.copy(permissionMode = mode) }; delay(60) } },
      "work in the background" to { r -> for (count in listOf(1, 0)) { r.f.store.update(r.f.id) { it.copy(live = j3.threads.LiveCounts(commands = count)) }; delay(60) } },
    )
    for ((what, happens) in events) rig(pauseMs = 400) { r ->
      r.says()
      assertEquals(true, r.now?.waits, what)
      happens(r)
      r.f.await("$what ends the wait") { r.now?.waits != true }
      delay(600)
      assertEquals(emptyList<String>(), r.fake.prompts.toList(), what)
    }
    // Another app in front for a moment is none of these.
    rig(pauseMs = 200) { r ->
      r.says()
      r.f.session.boxSeen("box", r.open.copy(focused = false))
      r.f.session.boxSeen("box", r.open)
      r.f.await("it is asked") { r.fake.prompts.size == 1 }
    }
  }
}
