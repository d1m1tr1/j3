package j3.sessions

import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.SteerOutcome
import j3.agents.agentTest
import j3.talk.Level
import j3.talk.REFUSED_OFF
import j3.talk.REFUSED_TURN
import j3.talk.TalkService
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/** What `send_message` tells the sender of its message, and how the sender changes one that still waits (#120). */
@OptIn(ExperimentalPathApi::class)
class SendMessageAnswerTest {
  private val home: Path = Files.createTempDirectory(Path.of("/tmp"), "j3a")

  @AfterEach
  fun after() = home.deleteRecursively()

  private inner class Rig(scope: CoroutineScope, private val steers: Boolean) {
    val store = ThreadStore()
    val agents = CopyOnWriteArrayList<HeldAgent>()
    val sessions = HashMap<String, ThreadSession>()
    @Volatile var level = Level.ALLOWED
    private val clock = AtomicLong(1_000_000_000L)
    val talk = TalkService(store, home, remind = { false }, agentName = { "Held" }, deliverer = sessionDeliverer { sessions[it] }, levels = { level }, clock = { clock.addAndGet(1_000) })
    val a = store.create("/tmp", "held", null, "A").id
    val c = store.create("/tmp", "held", null, "C").id
    val b = store.create("/tmp", "held", null, "B").id.also { id ->
      val definition = AgentDefinition("held", "Held") { HeldAgent(steers, listOf(AgentEvent.MessageChunk("on it"))).also { agents += it } }
      sessions[id] = ThreadSession(id, store, definition, scope, claudeConfig = { Path.of("/nonexistent-j3-test-config") }, talk = talk).also { it.heldPollMs = 5 }
    }
    val session get() = sessions.getValue(b)
    val agent get() = agents.last()

    fun send(text: String, from: String = a, replaces: String? = null) = talk.send(talk.facts(from)!!, talk.facts(b)!!, text, replaces = replaces)
    fun waiting() = session.queued.value.map { it.text }
    suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) {
      try { while (!condition()) delay(5) }
      catch (e: kotlinx.coroutines.TimeoutCancellationException) { throw AssertionError("Waited too long for: $what, waiting ${waiting()}", e) }
    }
    suspend fun works() {
      session.submit("first")
      await("the turn runs") { store.transcript(b).any { it is TranscriptItem.AgentMessage } }
      store.update(b) { it.copy(title = "B") }
    }
  }

  private fun run(steers: Boolean = true, body: suspend Rig.() -> Unit) = withHome(home.toString()) {
    agentTest { scope ->
      val rig = Rig(scope, steers)
      try { rig.body() } finally { rig.talk.close() }
    }
  }

  /** The id that ends an answer, and the answer without it. */
  private fun split(answer: String): Pair<String, String> {
    val at = answer.lastIndexOf(" Id: ")
    assertTrue(at > 0 && answer.endsWith("."), answer)
    return answer.substring(0, at) to answer.substring(at + 5).removeSuffix(".")
  }

  @Test
  fun `a message to a thread that does nothing starts a turn`() = run {
    val (words, id) = split(send("hello"))
    assertEquals("Delivered to \"B\".", words)
    assertTrue(j3.talk.LISTED_ID.matches(id), id)
  }

  @Test
  fun `a message that the running turn took says so`() = run {
    works()
    assertEquals("Handed to the running turn of \"B\".", split(send("hello")).first)
    assertEquals(1, agent.steered.size)
  }

  @Test
  fun `a message that the agent did not take, or can not take, waits with the others`() = run {
    works()
    agent.onSteer = { SteerOutcome.NO_RUNNING_TURN }
    assertEquals("Waits in \"B\": it goes to the agent when the turn ends.", split(send("one")).first)
    session.submit("the user's")
    assertEquals("Waits in \"B\": it goes to the agent with 2 others when the turn ends.", split(send("two", from = c)).first)
  }

  @Test
  fun `the sender changes its message while it waits, and it goes once, in its place`() = run(steers = false) {
    works()
    val (_, id) = split(send("wrong"))
    split(send("other", from = c))
    val (words, same) = split(send("right", replaces = id))
    assertEquals("Changed. Waits in \"B\": it goes to the agent with 1 other when the turn ends.", words)
    assertEquals(id, same)
    assertEquals(listOf("right", "other"), waiting())
    // Another thread does not change it, and no other id is one.
    val none = "Not changed: no message of yours with this id waits in \"B\". It went to the agent, or it was removed. Send a new message if it is still needed."
    assertEquals(none, send("mine now", from = c, replaces = id))
    assertEquals(none, send("x", replaces = "nothing"))
    agent.end()
    await("they went") { agent.prompts.size == 2 }
    assertTrue("> right" in agent.prompts[1] && "wrong" !in agent.prompts[1], agent.prompts[1])
    assertEquals(none, send("too late", replaces = id))
  }

  @Test
  fun `a change is no message of the three of a turn, and is refused where messages are off`() = run(steers = false) {
    works()
    store.update(a) { it.copy(turnStartedAt = 1L) }
    val ids = (1..3).map { split(send("m$it")).second }
    assertEquals(REFUSED_TURN, send("m4"))
    assertTrue(send("new 1", replaces = ids[0]).startsWith("Changed."))
    assertEquals(listOf("new 1", "m2", "m3"), waiting())
    assertEquals(REFUSED_TURN, send("m4"))
    level = Level.OFF
    assertEquals(REFUSED_OFF, send("new 2", replaces = ids[1]))
    assertEquals(listOf("new 1", "m2", "m3"), waiting())
  }

  @Test
  fun `a message that waits behind a Stop is held, and says so`() = run(steers = false) {
    works()
    val (_, id) = split(send("one"))
    session.stop()
    await("the turn is over") { !session.busy }
    assertEquals("Changed. Held: the user stopped \"B\". The message waits there until the user goes on.", split(send("two", replaces = id)).first)
  }
}
