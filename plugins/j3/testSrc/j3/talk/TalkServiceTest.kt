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
  fun `a project turned off is said once in the thread and refused at every call`() = run { store, talk, _, level, _ ->
    val a = talk.facts(store.create("/p", "replay", null, "A").id)!!
    level.set(Level.OFF)
    repeat(5) { assertEquals(REFUSED_OFF, talk.refusal(a)) }
    assertEquals(1, store.transcript(a.id).count { it is TranscriptItem.Notice && it.text == REFUSED_OFF })
    level.set(Level.ALLOWED)
    assertEquals(null, talk.refusal(a))
    level.set(Level.OFF)
    talk.refusal(a)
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
}
