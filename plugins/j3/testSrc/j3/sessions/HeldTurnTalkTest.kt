package j3.sessions

import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.Message
import j3.agents.SteerOutcome
import j3.agents.agentTest
import j3.talk.Level
import j3.talk.REFUSED_TURN
import j3.talk.TalkService
import j3.talk.pausedNotice
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/** Two threads whose agents write to each other while only subagents hold their turns (#103): the limits of the messages count as ever. */
@OptIn(ExperimentalPathApi::class)
class HeldTurnTalkTest {
  private val home: Path = Files.createTempDirectory(Path.of("/tmp"), "j3h")

  @AfterEach
  fun after() = home.deleteRecursively()

  private inner class Pair(scope: CoroutineScope) {
    val store = ThreadStore()
    val made = HashMap<String, CopyOnWriteArrayList<HeldAgent>>()
    val sessions = HashMap<String, ThreadSession>()
    val clock = java.util.concurrent.atomic.AtomicLong(1_000_000_000L)
    val talk = TalkService(store, home, remind = { false }, agentName = { "Held" }, deliverer = sessionDeliverer { sessions[it] }, levels = { Level.ALLOWED }, clock = { clock.addAndGet(1_000) })
    val a = thread("A", scope)
    val b = thread("B", scope)

    private fun thread(title: String, scope: CoroutineScope): String {
      val id = store.create("/tmp", "held", null, title).id
      val agents = CopyOnWriteArrayList<HeldAgent>().also { made[id] = it }
      val definition = AgentDefinition("held", "Held") { HeldAgent(true, OPEN_SUBAGENT + AgentEvent.MessageChunk("I wait")).also { agents += it } }
      sessions[id] = ThreadSession(id, store, definition, scope, claudeConfig = { Path.of("/nonexistent-j3-test-config") }, talk = talk).also {
        it.heldQuietMs = 30
        it.heldPollMs = 10
      }
      return id
    }

    fun agent(id: String) = made.getValue(id).last()
    fun rows(id: String) = store.transcript(id).filterIsInstance<TranscriptItem.FromThread>()
    fun send(from: String, to: String, text: String) = talk.send(talk.facts(from)!!, talk.facts(to)!!, text)
    /** The sender is in another turn of its own from now on, as the limit of a turn counts them. */
    fun newTurn(id: String) = store.update(id) { it.copy(turnStartedAt = clock.addAndGet(60_000)) }

    suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) {
      try { while (!condition()) delay(5) }
      catch (e: kotlinx.coroutines.TimeoutCancellationException) { throw AssertionError("Waited too long for: $what. A ${rows(a).map { it.text }}, B ${rows(b).map { it.text }}", e) }
    }

    suspend fun hold() {
      for (id in listOf(a, b)) {
        sessions.getValue(id).submit("first")
        await("the turn runs") { store.transcript(id).any { it is TranscriptItem.AgentMessage } }
      }
      // The first message named them.
      for ((id, title) in listOf(a to "A", b to "B")) store.update(id) { it.copy(title = title) }
    }
  }

  private fun run(test: suspend Pair.() -> Unit) = withHome(home.toString()) {
    agentTest { scope ->
      val pair = Pair(scope)
      try {
        pair.hold()
        pair.test()
      }
      finally {
        pair.talk.close()
      }
    }
  }

  @Test
  fun `six messages without the user pause both threads, also when they went into held turns, one was refused first and a note came between`() = run {
    for (n in 1..6) {
      val (from, to) = if (n % 2 == 1) a to b else b to a
      if (n == 4) {
        // This one is not taken into the turn: it goes by the next, as an ordinary message.
        agent(to).onSteer = { SteerOutcome.NO_RUNNING_TURN }
        val before = agent(to).steered.size
        send(from, to, "m$n")
        await("the agent is asked") { agent(to).steered.size > before }
        agent(to).end()
      }
      else send(from, to, "m$n")
      await("m$n is written") { rows(to).any { it.text == "m$n" } }
      if (n == 2) {
        sessions.getValue(a).deliverFromThread(talk.facts(b)!!, "\"B\" has ended.", onDropped = {}, note = true)
        await("the note is written") { rows(a).any { it.note } }
      }
      newTurn(from)
    }
    assertEquals(3, rows(b).size)
    assertEquals(3, rows(a).count { !it.note })
    assertEquals(pausedNotice("B"), send(a, b, "m7"))
    assertEquals(pausedNotice("A"), send(b, a, "m7"))
    delay(100)
    assertEquals(0, (rows(a) + rows(b)).count { it.text == "m7" })
    // The user's own word in one of the two ends the pause.
    sessions.getValue(b).submit(Message("go on"))
    await("the user's word is there") { store.transcript(b).any { it is TranscriptItem.UserMessage && it.text == "go on" } }
    send(a, b, "m8")
    await("it is delivered again") { rows(b).any { it.text == "m8" } }
  }

  @Test
  fun `the fourth message of a turn is refused, and a delivery into a held turn gives none of the three back`() = run {
    newTurn(a)
    for (n in 1..3) {
      send(a, b, "m$n")
      await("m$n is written") { rows(b).any { it.text == "m$n" } }
    }
    assertEquals(REFUSED_TURN, send(a, b, "m4"))
    delay(100)
    assertEquals(listOf("m1", "m2", "m3"), rows(b).map { it.text })
    assertEquals(3, agent(b).steered.size)
  }

  @Test
  fun `the twenty-first message of an hour is refused, with the user's words between them, and one is let go an hour later`() = run {
    for (n in 1..20) {
      if (n % 5 == 1) {
        // The user's own word, so that the six in a row are never reached.
        sessions.getValue(b).submit(Message("go on $n"))
        await("the user's word is there") { store.transcript(b).any { it is TranscriptItem.UserMessage && it.text == "go on $n" } }
      }
      newTurn(a)
      send(a, b, "m$n")
      await("m$n is written") { rows(b).any { it.text == "m$n" } }
    }
    sessions.getValue(b).submit(Message("and on"))
    await("the user's word is there") { store.transcript(b).any { it is TranscriptItem.UserMessage && it.text == "and on" } }
    newTurn(a)
    assertEquals(j3.talk.REFUSED_HOUR, send(a, b, "m21"))
    delay(100)
    assertEquals((1..20).map { "m$it" }, rows(b).map { it.text })
    clock.addAndGet(3_600_000)
    newTurn(a)
    send(a, b, "m22")
    await("it goes again") { rows(b).any { it.text == "m22" } }
  }
}
