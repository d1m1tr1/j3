package j3.talk

import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withHome
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/** The talk service's counts and cards without sessions: a delivery is recorded, nothing is sent. Codex round 2 on 69d62fa6ee. */
@OptIn(ExperimentalPathApi::class)
class TalkServiceTest {
  private val home: Path = Files.createTempDirectory(Path.of("/tmp"), "j3t")

  @AfterEach
  fun after() {
    home.deleteRecursively()
  }

  private fun run(block: (store: ThreadStore, talk: TalkService, clock: AtomicLong, level: AtomicReference<Level>, delivered: MutableList<String>) -> Unit) = withHome(home.toString()) {
    val store = ThreadStore()
    val clock = AtomicLong(1_000_000_000L)
    val level = AtomicReference(Level.ALLOWED)
    val delivered = CopyOnWriteArrayList<String>()
    val talk = TalkService(store, home, agentName = { "Replay" }, deliverer = { to, _, text, _ -> delivered += "$to:$text"; false },
                           levels = { level.get() }, clock = { clock.get() })
    try {
      block(store, talk, clock, level, delivered)
    }
    finally {
      talk.close()
    }
  }

  @Test
  fun `a pause stands when the hops that made it are long gone, until the user's word`() = run { store, talk, clock, _, delivered ->
    val a = talk.facts(store.create("/p", "replay", null, "A").id)!!
    val b = talk.facts(store.create("/p", "replay", null, "B").id)!!
    repeat(3) {
      clock.addAndGet(600_000)
      talk.send(a, b, "ping")
      clock.addAndGet(600_000)
      talk.send(b, a, "pong")
    }
    assertEquals(6, delivered.size)
    // Two days on: every hop is evicted, the pause is not.
    clock.addAndGet(2 * 86_400_000L)
    assertEquals(pausedNotice("B"), talk.send(a, b, "again"))
    assertEquals(6, delivered.size)
    talk.userSpoke(b.id)
    assertEquals(delivered("B"), talk.send(a, b, "after the user"))
  }

  @Test
  fun `a send admitted on an old session's socket delivers nothing once the thread's tools were opened anew`() = run { store, talk, _, _, delivered ->
    val thread = store.create("/p", "replay", null, "A")
    val a = talk.facts(thread.id)!!
    val b = talk.facts(store.create("/p", "replay", null, "B").id)!!
    val tools = talk.toolsFor(thread)!!
    val old = talk.generationOf(a.id)!!
    val renewed = tools.renew!!.invoke()!!
    assertTrue(renewed.env[TALK_SECRET_ENV] != tools.env[TALK_SECRET_ENV], "a fresh secret")
    assertEquals(TOOLS_CLOSED, talk.send(a, b, "late", generation = old))
    assertTrue(delivered.isEmpty())
    assertEquals(delivered("B"), talk.send(a, b, "now", generation = talk.generationOf(a.id)))
    // The release of the renewed tools closes the socket; that of the first, late, closes nothing more.
    renewed.release()
    assertEquals(null, talk.generationOf(a.id))
  }

  @Test
  fun `released tools open no socket again, and every secret they had stays known for redaction`() = run { store, talk, _, _, _ ->
    val thread = store.create("/p", "replay", null, "A")
    val tools = talk.toolsFor(thread)!!
    val first = tools.env[TALK_SECRET_ENV]!!
    val renewed = tools.renew!!.invoke()!!
    tools.release()
    assertEquals(null, talk.generationOf(thread.id))
    assertEquals(null, tools.renew!!.invoke(), "a released lease opens nothing")
    assertEquals(null, talk.generationOf(thread.id))
    assertTrue(first in renewed.secrets() && renewed.env[TALK_SECRET_ENV]!! in renewed.secrets())
  }

  @Test
  fun `a message that was not taken gives its place in the turn back`() = withHome(home.toString()) {
    val store = ThreadStore()
    var takes = false
    val talk = TalkService(store, home, agentName = { "Replay" }, deliverer = { _, _, _, _ -> if (takes) false else null }, levels = { Level.ALLOWED })
    try {
      val a = talk.facts(store.create("/p", "replay", null, "A").id)!!
      val b = talk.facts(store.create("/p", "replay", null, "B").id)!!
      store.update(a.id) { it.copy(turnStartedAt = 1L) }
      repeat(3) { assertEquals(notDelivered("B"), talk.send(a, b, "x")) }
      takes = true
      assertEquals(delivered("B"), talk.send(a, b, "taken"))
    }
    finally {
      talk.close()
    }
  }

  @Test
  fun `a session's secret and the variable that holds it are never shown`() {
    val secret = "ab12".repeat(16)
    assertEquals("start failed: env [secret] and J3_TALK_SECRET=[secret] x", withoutSecrets("start failed: env $secret and J3_TALK_SECRET=zz9 x", listOf(secret)))
    assertEquals("plain", withoutSecrets("plain", listOf(secret)))
    // As programs write an environment out: JSON of a map, and the protocol's list of names and values.
    assertEquals("{\"J3_TALK_SECRET\":\"[secret]\"}", withoutSecrets("{\"J3_TALK_SECRET\":\"zz9\"}", emptyList()))
    assertEquals("{\"name\":\"J3_TALK_SECRET\",\"value\":\"[secret]\"}", withoutSecrets("{\"name\":\"J3_TALK_SECRET\",\"value\":\"zz9\"}", emptyList()))
  }

  @Test
  fun `a turn longer than the hops are kept still counts its three`() = run { store, talk, clock, _, delivered ->
    val a = talk.facts(store.create("/p", "replay", null, "A").id)!!
    val b = talk.facts(store.create("/p", "replay", null, "B").id)!!
    store.update(a.id) { it.copy(turnStartedAt = clock.get()) }
    repeat(3) { clock.addAndGet(1_000); talk.send(a, b, "m$it") }
    assertEquals(3, delivered.size)
    // A day and more later, in the same turn: another thread's message prunes the old hops.
    clock.addAndGet(30 * 3_600_000L)
    talk.send(b, a, "from b")
    assertEquals(REFUSED_TURN, talk.send(a, b, "fourth"))
  }

  @Test
  fun `a project turned off is said once in the thread and refused at every call`() = run { store, talk, _, level, _ ->
    val a = talk.facts(store.create("/p", "replay", null, "A").id)!!
    level.set(Level.OFF)
    repeat(5) { assertEquals(REFUSED_OFF, talk.refusal(a, TOOL_SEND)) }
    assertEquals(1, store.transcript(a.id).count { it is TranscriptItem.Notice && it.text == REFUSED_OFF })
    level.set(Level.ALLOWED)
    assertEquals(null, talk.refusal(a, TOOL_SEND))
    level.set(Level.OFF)
    talk.refusal(a, TOOL_SEND)
    assertEquals(2, store.transcript(a.id).count { it is TranscriptItem.Notice && it.text == REFUSED_OFF })
  }

  @Test
  fun `Send once pressed in the moment of a Stop sends nothing`() = run { store, talk, _, level, delivered ->
    level.set(Level.ASK)
    val a = talk.facts(store.create("/p", "replay", null, "A").id)!!
    val b = talk.facts(store.create("/p", "replay", null, "B").id)!!
    val reply = AtomicReference<String>()
    val sender = Thread { reply.set(talk.send(a, b, "hello")) }.apply { start() }
    while (store.transcript(a.id).none { it is TranscriptItem.TalkAsk }) Thread.sleep(10)
    val card = store.transcript(a.id).filterIsInstance<TranscriptItem.TalkAsk>().single()
    talk.stopped(a.id)
    talk.answerAsk(a.id, card.key, send = true)
    sender.join(5_000)
    assertEquals(NOT_ANSWERED, reply.get())
    assertTrue(delivered.isEmpty())
    assertEquals("gone", (store.transcript(a.id).last { it.key == card.key } as TranscriptItem.TalkAsk).state)
  }

  @Test
  fun `issue 10 - a thread of a removed project is in no list of the tool, cannot be read or sent to, and is refused as a project turned off`() = withHome(home.toString()) {
    val store = ThreadStore()
    val removed = AtomicReference(emptySet<String>())
    val fresh = AtomicReference(emptySet<String>())
    val delivered = CopyOnWriteArrayList<String>()
    val talk = TalkService(store, home, agentName = { "Replay" }, deliverer = { to, _, text, _ -> delivered += "$to:$text"; false },
                           levels = { Level.ALLOWED }, removed = { removed.get() }, removedNow = { removed.get() + fresh.get() })
    try {
      val shopThread = store.create("/w/shop", "replay", null, "In shop")
      val race = talk.facts(store.create("/w/race", "replay", null, "Race").id)!!
      val other = talk.facts(store.create("/w/shop-2", "replay", null, "Elsewhere").id)!!
      removed.set(setOf("/w/shop"))
      assertEquals(setOf("Elsewhere", "Race"), talk.all().map { it.title }.toSet())
      // Its own agent: refused with the words of a project turned off, and given no tools.
      val self = talk.facts(shopThread.id)!!
      assertEquals(REFUSED_OFF, talk.refusal(self, TOOL_LIST))
      assertEquals(null, talk.toolsFor(shopThread))
      assertEquals(null, talk.refusal(other, TOOL_READ))
      // Named from a list given before the removal: no read, no message.
      assertEquals(GONE_FROM_J3, talk.read(self, 5))
      assertEquals(GONE_FROM_J3, talk.send(other, self, "hello"))
      assertTrue(delivered.isEmpty())
      // Codex on 1e34a9dc7559: a removal a moment ago, not yet in the kept list, counts for a read and a message.
      fresh.set(setOf("/w/race"))
      assertEquals(GONE_FROM_J3, talk.read(race, 5))
      assertEquals(GONE_FROM_J3, talk.send(other, race, "hello"))
      assertTrue(delivered.isEmpty())
      fresh.set(emptySet())
      // Added again: as before.
      removed.set(emptySet())
      assertEquals(3, talk.all().size)
      assertEquals(null, talk.refusal(self, TOOL_LIST))
    }
    finally {
      talk.close()
    }
  }

  @Test
  fun `issue 25 - each level gives its tools, both off give no tool server, and Off refuses its own tools at once`() = withHome(home.toString()) {
    val store = ThreadStore()
    val messaging = AtomicReference(Level.OFF)
    val starts = AtomicReference(Level.OFF)
    fun service(starting: Boolean) = TalkService(store, home, agentName = { "Replay" }, deliverer = { _, _, _, _ -> false },
                                                levels = { messaging.get() }, startLevels = { starts.get() }, starting = starting)
    val talk = service(starting = true)
    try {
      val thread = store.create("/p", "replay", null, "A")
      val a = talk.facts(thread.id)!!
      assertEquals(emptySet<String>(), talk.tools(a))
      assertEquals(null, talk.toolsFor(thread), "both Off: no tool server")
      starts.set(Level.ASK)
      assertEquals(setOf(TOOL_START, TOOL_STOP), talk.tools(a))
      val tools = talk.toolsFor(thread)
      assertTrue(tools != null, "starting on alone gives a tool server")
      tools!!.release()
      // read_thread is a tool of messaging (ruling R5): with messaging Off it is refused as the other two.
      for (tool in listOf(TOOL_LIST, TOOL_SEND, TOOL_READ)) assertEquals(REFUSED_OFF, talk.refusal(a, tool))
      assertEquals(null, talk.refusal(a, TOOL_START))
      // Codex on a3cf1bd: a name that is no tool of j3's gets messaging's Off, as before starting was there.
      assertEquals(REFUSED_OFF, talk.refusal(a, "merge_pull_request"))
      assertEquals(1, store.transcript(a.id).count { it is TranscriptItem.Notice && it.text == REFUSED_OFF }, "the notice of messaging, once")
      messaging.set(Level.ALLOWED)
      starts.set(Level.OFF)
      assertEquals(setOf(TOOL_LIST, TOOL_SEND, TOOL_READ), talk.tools(a))
      assertEquals(REFUSED_START_OFF, talk.refusal(a, TOOL_START))
      assertEquals(REFUSED_START_OFF, talk.refusal(a, TOOL_STOP))
      assertEquals(null, talk.refusal(a, TOOL_READ))
      assertEquals(0, store.transcript(a.id).count { it is TranscriptItem.Notice && it.text == REFUSED_START_OFF }, "no notice for starting")
      starts.set(Level.ALLOWED)
      assertEquals(setOf(TOOL_LIST, TOOL_SEND, TOOL_READ, TOOL_START, TOOL_STOP), talk.tools(a))
    }
    finally {
      talk.close()
    }
    // Not yet on for users: without starting, the two tools are never given and the tool server follows messaging alone.
    val before = service(starting = false)
    try {
      val thread = store.create("/p", "replay", null, "B")
      val b = before.facts(thread.id)!!
      messaging.set(Level.OFF)
      starts.set(Level.ALLOWED)
      assertEquals(emptySet<String>(), before.tools(b))
      assertEquals(null, before.toolsFor(thread))
      assertEquals(REFUSED_START_OFF, before.refusal(b, TOOL_START))
      messaging.set(Level.ASK)
      assertEquals(setOf(TOOL_LIST, TOOL_SEND, TOOL_READ), before.tools(b))
    }
    finally {
      before.close()
    }
  }
}
