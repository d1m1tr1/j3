package j3.talk

import j3.permissions.PermissionMode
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
    val talk = TalkService(store, home, agentName = { "Replay" }, deliverer = { to, _, text, _, _ -> delivered += "$to:$text"; false },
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
    // Also with no tools at hand, by the thread: open, renewed and let go, and of a later session.
    val later = talk.toolsFor(thread)!!.env[TALK_SECRET_ENV]!!
    assertEquals(setOf(first, renewed.env[TALK_SECRET_ENV]!!, later), talk.secretsOf(thread.id).toSet())
    assertEquals(emptyList<String>(), talk.secretsOf("another"))
  }

  @Test
  fun `a message that was not taken gives its place in the turn back`() = withHome(home.toString()) {
    val store = ThreadStore()
    var takes = false
    val talk = TalkService(store, home, agentName = { "Replay" }, deliverer = { _, _, _, _, _ -> if (takes) false else null }, levels = { Level.ALLOWED })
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
    // One answer to b is free, and it gives none of the three back.
    assertEquals(delivered("B"), talk.send(a, b, "the answer"))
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
    val talk = TalkService(store, home, agentName = { "Replay" }, deliverer = { to, _, text, _, _ -> delivered += "$to:$text"; false },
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
    val messagingTools = setOf(
      TOOL_LIST, TOOL_SEND, TOOL_READ, TOOL_CONTEXT, TOOL_HISTORY, TOOL_UPDATES, TOOL_SCOPE, TOOL_CLAIM, TOOL_TURN_DIFF,
      TOOL_LIST_RUNS, TOOL_RUN_RESULT,
    )
    fun service(starting: Boolean) = TalkService(store, home, agentName = { "Replay" }, deliverer = { _, _, _, _, _ -> false },
                                                levels = { messaging.get() }, startLevels = { starts.get() }, starting = starting)
    val talk = service(starting = true)
    try {
      val thread = store.create("/p", "replay", null, "A")
      val a = talk.facts(thread.id)!!
      assertEquals(emptySet<String>(), talk.tools(a))
      assertEquals(null, talk.toolsFor(thread), "both Off: no tool server")
      starts.set(Level.ASK)
      assertEquals(setOf(TOOL_START, TOOL_STOP, TOOL_LIST_STARTED), talk.tools(a))
      val tools = talk.toolsFor(thread)
      assertTrue(tools != null, "starting on alone gives a tool server")
      tools!!.release()
      // read_thread is a tool of messaging (ruling R5): with messaging Off it is refused as the other two.
      for (tool in messagingTools) assertEquals(REFUSED_OFF, talk.refusal(a, tool))
      assertEquals(null, talk.refusal(a, TOOL_START))
      // Codex on a3cf1bd: a name that is no tool of j3's gets messaging's Off, as before starting was there.
      assertEquals(REFUSED_OFF, talk.refusal(a, "merge_pull_request"))
      assertEquals(1, store.transcript(a.id).count { it is TranscriptItem.Notice && it.text == REFUSED_OFF }, "the notice of messaging, once")
      messaging.set(Level.ALLOWED)
      starts.set(Level.OFF)
      assertEquals(messagingTools, talk.tools(a))
      assertEquals(REFUSED_START_OFF, talk.refusal(a, TOOL_START))
      assertEquals(REFUSED_START_OFF, talk.refusal(a, TOOL_STOP))
      assertEquals(REFUSED_START_OFF, talk.refusal(a, TOOL_LIST_STARTED))
      assertEquals(null, talk.refusal(a, TOOL_READ))
      assertEquals(0, store.transcript(a.id).count { it is TranscriptItem.Notice && it.text == REFUSED_START_OFF }, "no notice for starting")
      starts.set(Level.ALLOWED)
      assertEquals(messagingTools + setOf(TOOL_START, TOOL_STOP, TOOL_LIST_STARTED), talk.tools(a))
    }
    finally {
      talk.close()
    }
    // Not yet on for users: without starting, the starting tools are never given and the tool server follows messaging alone.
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
      assertEquals(messagingTools, before.tools(b))
    }
    finally {
      before.close()
    }
  }

  @Test
  fun `issue 25 - the production switch lists the start tools to a project with messaging Off and starting Ask, and none to a project with both Off`() = withHome(home.toString()) {
    val store = ThreadStore()
    val messaging = AtomicReference(Level.OFF)
    val starts = AtomicReference(Level.ASK)
    val talk = TalkService(store, home, agentName = { "Replay" }, deliverer = { _, _, _, _, _ -> false },
                           levels = { messaging.get() }, startLevels = { starts.get() }, starting = AGENTS_START_THREADS)
    try {
      val thread = store.create("/p", "replay", null, "A")
      val a = talk.facts(thread.id)!!
      assertEquals(setOf(TOOL_START, TOOL_STOP, TOOL_LIST_STARTED), talk.tools(a))
      val tools = talk.toolsFor(thread)
      assertTrue(tools != null, "starting on gives a tool server while messaging is Off")
      tools!!.release()
      starts.set(Level.OFF)
      assertEquals(emptySet<String>(), talk.tools(a))
      assertEquals(null, talk.toolsFor(thread), "both Off: no tool server")
    }
    finally {
      talk.close()
    }
  }

  /** One delivery of the service: to [to], of the thread [from], [text], and whether it is j3's [note]. */
  private data class Handed(val to: String, val from: String, val text: String, val note: Boolean)

  /** A start's world: a fake [Starter] that makes the thread in the store, and what it was asked for. */
  private class Starts(val store: ThreadStore, val talk: TalkService, val clock: AtomicLong, val level: AtomicReference<Level>, val project: String) {
    /** The lock that a write of the start level holds, as the file of levels has one. */
    val levelLock = Any()

    /** Writes the start level [to] as the settings do: under [levelLock], after [hold] ms in it. */
    fun writeLevel(to: Level, hold: Long, held: java.util.concurrent.CountDownLatch): Thread = Thread {
      synchronized(levelLock) {
        held.countDown()
        Thread.sleep(hold)
        level.set(to)
      }
    }.apply { start() }

    /** The level of messaging of the project: Off unless a test turns it on. */
    val messaging = AtomicReference(Level.OFF)

    /** How often the start level was turned Off, as the file of levels counts it. */
    val offs = AtomicLong()

    /** Whether a note handed over is written into the starter at once; false keeps it in the starter's queue. */
    @Volatile var writes = true

    /** Writes j3's note [text] about [from] into [to], as the starter's session does when it takes it. */
    fun writeNote(to: String, from: ThreadFacts, text: String) {
      store.append(to, TranscriptItem.FromThread("t-note-${java.util.UUID.randomUUID()}", from.id, from.title, from.agent, text, note = true))
    }

    /** What writes the notes that the starter keeps in its queue, when the test lets them through. */
    val heldNotes = CopyOnWriteArrayList<() -> Unit>()

    /** What the service handed to a session: messages and notes. */
    val handed = CopyOnWriteArrayList<Handed>()

    /** What the receiving session says of a delivery: false starts a turn, true waits, null takes none. */
    @Volatile var takes: Boolean? = false

    /** The notes handed to [id]. */
    fun notes(id: String) = handed.filter { it.to == id && it.note }

    /** A thread started by [from] under Allowed, as the store has it now. */
    fun started(from: ThreadFacts, title: String): j3.threads.J3Thread {
      assertTrue(talk.start(from, StartAsk("Look at $title.", title, null, null)).startsWith("Started"))
      return store.list().single { it.title == title && it.startedBy != null }
    }

    /** The modes the fake was asked to make threads in, one per call that reached it. */
    val asked = CopyOnWriteArrayList<PermissionMode>()

    /** What the fake does after it was reached, before it makes the thread: null makes it. */
    @Volatile var before: () -> Started? = { null }

    /** Whether the fake says its first message was taken. */
    @Volatile var taken = true

    /** What the fake does in the step that makes the thread, before it makes it. */
    @Volatile var making: () -> Unit = {}

    /** What the fake does after it made the thread. */
    @Volatile var after: () -> Unit = {}

    /** The call of the last start that reached the fake. */
    @Volatile var call: StartCall? = null

    /** What the fake foresees for a card: null foresees as the default does. */
    @Volatile var foreseen: (() -> Foreseen?) = { null }

    fun starter() = object : Starter {
      override fun start(from: ThreadFacts, ask: StartAsk, mode: PermissionMode, call: StartCall): Started {
        asked += mode
        this@Starts.call = call
        before()?.let { return it }
        // As the real one: the socket is asked, and the thread made, in one step.
        val made = call.ifLive {
          making()
          // As the real one: the starter is looked at last in the store's own step that makes the thread.
          val (made, refusal) = store.createIf(from.id, call::lastLook, from.project, "replay", null, ask.title, permissionMode = mode)
          made?.also { made ->
            after()
            store.update(made.id) { it.copy(startedBy = j3.threads.StartedBy(from.id, from.title)) }
          } ?: refusal
        } ?: return Started.Not(TOOLS_CLOSED)
        if (made is String) return Started.Not(made)
        made as j3.threads.J3Thread
        return Started.Made(made.id, made.title, taken)
      }

      override fun foresee(from: ThreadFacts, ask: StartAsk, mode: PermissionMode): Foreseen =
        foreseen() ?: Foreseen.Would("Codex", "codex", startPlace(from.project, true, "main"), mode, ask)
    }

    fun thread(title: String, mode: PermissionMode = PermissionMode.SUPERVISED): ThreadFacts = talk.facts(store.create(project, "replay", null, title, permissionMode = mode).id)!!
    fun made(): List<String> = store.list().filter { it.startedBy != null }.map { it.title }
    fun lines(id: String) = store.transcript(id).filterIsInstance<TranscriptItem.TalkStart>()

    /** The start cards of [id] as they stand now: the last word of each key. */
    fun cards(id: String) = lines(id).groupBy { it.key }.map { it.value.last() }

    /** Calls `start_thread` of [from] on a thread of its own; the reply comes in the reference. */
    fun asking(from: ThreadFacts, title: String, generation: Long? = null): Pair<Thread, AtomicReference<String>> {
      val reply = AtomicReference<String>()
      val before = cards(from.id).size
      val caller = Thread { reply.set(talk.start(from, StartAsk("Look at $title.", title, null, null), generation)) }.apply { start() }
      val until = System.currentTimeMillis() + 10_000
      while (cards(from.id).size == before && caller.isAlive && System.currentTimeMillis() < until) Thread.sleep(5)
      return caller to reply
    }

    /** The card of [title] in [id] as it stands now. */
    fun card(id: String, title: String) = cards(id).single { it.title == title }

    /** The threads the fake stopper was asked to stop, in order. */
    val stopped = CopyOnWriteArrayList<String>()

    /** What the fake stopper says of a thread: true when a turn of it ran, and was stopped. */
    @Volatile var stops: (String) -> Boolean = { true }

    /** [id] as the store has it while a turn of it runs: working, or waiting with its turn. */
    fun running(id: String, state: j3.threads.ThreadState = j3.threads.ThreadState.WORKING) {
      store.update(id) { it.copy(state = state, turnStartedAt = clock.get()) }
    }

    fun stoppedBy(id: String) = store.transcript(id).filterIsInstance<TranscriptItem.StoppedBy>()
    fun startedStopped(id: String) = store.transcript(id).filterIsInstance<TranscriptItem.StartedStopped>()
  }

  private fun starts(scratch: Boolean = false, starting: Boolean = true, askLimitMs: Long = 10 * 60_000L, storeOf: () -> ThreadStore = { ThreadStore() },
                     block: (Starts) -> Unit) = withHome(home.toString()) {
    val store = storeOf()
    val clock = AtomicLong(1_000_000_000L)
    val level = AtomicReference(Level.ALLOWED)
    val project = Files.createDirectories(home.resolve("shop")).toString()
    lateinit var world: Starts
    val talk = TalkService(store, home, agentName = { "Replay" }, deliverer = object : Deliverer {
                             override fun deliver(to: String, from: ThreadFacts, text: String, onDropped: () -> Unit, note: Boolean): Boolean? {
                               world.handed += Handed(to, from.id, text, note)
                               return world.takes
                             }

                             override fun deliverNote(to: String, from: ThreadFacts, text: String, onWritten: () -> Unit): Boolean? {
                               val took = deliver(to, from, text, {}, note = true)
                               // As the session: the note stands in the starter's transcript, then it says so.
                               val write = { world.writeNote(to, from, text); onWritten() }
                               if (took != null) { if (world.writes) write() else world.heldNotes += write }
                               return took
                             }
                           },
                           levels = { world.messaging.get() }, clock = { clock.get() },
                           startLevels = { level.get() }, startLevelLock = { world.levelLock }, startLevelOffs = { world.offs.get() }, starting = starting, askLimitMs = askLimitMs,
                           starter = object : Starter {
                             override fun start(from: ThreadFacts, ask: StartAsk, mode: PermissionMode, call: StartCall) = world.starter().start(from, ask, mode, call)
                             override fun foresee(from: ThreadFacts, ask: StartAsk, mode: PermissionMode) = world.starter().foresee(from, ask, mode)
                           },
                           isScratch = { scratch },
                           stopper = { id -> world.stopped += id; world.stops(id) })
    world = Starts(store, talk, clock, level, project)
    try {
      block(world)
    }
    finally {
      talk.close()
    }
  }

  private fun ask(title: String) = StartAsk("Look at $title.", title, null, null)

  @Test
  fun `issue 25 - under Allowed a start makes one thread, in a stricter mode than Full access, and writes the line in the starter`() = starts { s ->
    val a = s.thread("Alpha", PermissionMode.FULL_ACCESS)
    s.store.update(a.id) { it.copy(turnStartedAt = s.clock.get()) }
    val reply = s.talk.start(a, ask("Review the price feed"))
    val made = s.store.list().single { it.startedBy != null }
    assertEquals(startedReply("Review the price feed", made.id), reply)
    assertEquals("Started \"Review the price feed\" (id ${made.id}). One note comes when its first turn ends.", reply)
    assertEquals(listOf(PermissionMode.SUPERVISED), s.asked.toList())
    assertEquals(j3.threads.StartedBy(a.id, "Alpha"), made.startedBy)
    val line = s.lines(a.id).single()
    assertEquals(listOf("allowed", made.id, s.clock.get(), 2, "Replay", "Review the price feed", "Look at Review the price feed."),
                 listOf(line.state, line.newThread, line.at, line.left, line.agent, line.title, line.text))
    assertEquals("shop · this folder", line.place)
    assertEquals(PermissionMode.SUPERVISED.name, line.mode)
  }

  @Test
  fun `issue 25 - the fourth start in a turn and the eleventh in an hour are refused and make nothing`() = starts { s ->
    val a = s.thread("Alpha")
    var turn = 0
    fun newTurn() {
      s.clock.addAndGet(60_000)
      s.store.update(a.id) { it.copy(turnStartedAt = s.clock.get()) }
      turn++
    }
    newTurn()
    repeat(3) { assertTrue(s.talk.start(a, ask("T$turn-$it")).startsWith("Started"), "start $it") }
    assertEquals(REFUSED_START_TURN, s.talk.start(a, ask("fourth")))
    assertEquals(3, s.made().size)
    newTurn()
    repeat(3) { s.talk.start(a, ask("T$turn-$it")) }
    newTurn()
    repeat(3) { s.talk.start(a, ask("T$turn-$it")) }
    newTurn()
    assertTrue(s.talk.start(a, ask("tenth")).startsWith("Started"))
    assertEquals(REFUSED_START_HOUR, s.talk.start(a, ask("eleventh")))
    assertEquals(10, s.made().size)
    // An hour after the first ones: the oldest no longer count.
    s.clock.addAndGet(3_600_000L - 4 * 60_000L + 1)
    newTurn()
    assertTrue(s.talk.start(a, ask("later")).startsWith("Started"))
    assertEquals(11, s.made().size)
  }

  @Test
  fun `issue 25 - two starts at once with 2 left make 2, with 1 left make 1`() = starts { s ->
    val a = s.thread("Alpha")
    s.store.update(a.id) { it.copy(turnStartedAt = s.clock.get()) }
    s.talk.start(a, ask("first"))
    // Both must be inside the starter at the same time: neither holds the other back while it makes its thread.
    val both = java.util.concurrent.CountDownLatch(2)
    s.before = { both.countDown(); assertTrue(both.await(10, java.util.concurrent.TimeUnit.SECONDS), "both at once"); null }
    val replies = CopyOnWriteArrayList<String>()
    val callers = List(2) { i -> Thread { replies += s.talk.start(a, ask("at once $i")) }.apply { start() } }
    callers.forEach { it.join(15_000) }
    assertEquals(2, replies.count { it.startsWith("Started") }, replies.toString())
    assertEquals(REFUSED_START_TURN, s.talk.start(a, ask("fourth")))
    // A new turn with 2 taken: the one in the starter holds its count, so the second call cannot pass the limit.
    s.clock.addAndGet(1_000)
    s.store.update(a.id) { it.copy(turnStartedAt = s.clock.get()) }
    s.before = { null }
    s.talk.start(a, ask("n1"))
    s.talk.start(a, ask("n2"))
    val inside = java.util.concurrent.CountDownLatch(1)
    val release = java.util.concurrent.CountDownLatch(1)
    s.before = { inside.countDown(); release.await(10, java.util.concurrent.TimeUnit.SECONDS); null }
    val reply = AtomicReference<String>()
    val caller = Thread { reply.set(s.talk.start(a, ask("n3"))) }.apply { start() }
    assertTrue(inside.await(10, java.util.concurrent.TimeUnit.SECONDS))
    assertEquals(REFUSED_START_TURN, s.talk.start(a, ask("n4")))
    release.countDown()
    caller.join(15_000)
    assertTrue(reply.get().startsWith("Started"), reply.get())
    assertEquals(6, s.made().size)
  }

  @Test
  fun `issue 25 - a thread that an agent started asks before it starts one, also under Allowed, and counts nothing`() = starts(askLimitMs = 50) { s ->
    val a = s.thread("Alpha")
    s.store.update(a.id) { it.copy(turnStartedAt = s.clock.get(), startedBy = j3.threads.StartedBy("t-0", "Root")) }
    repeat(4) { assertEquals(START_NOT_ANSWERED, s.talk.start(a, ask("chained $it"))) }
    assertEquals(listOf("gone", "gone", "gone", "gone"), s.cards(a.id).map { it.state })
    assertTrue(s.asked.isEmpty(), "the starter was never reached")
    assertEquals(1, s.store.list().size, "no thread made")
    s.store.update(a.id) { it.copy(startedBy = null) }
    repeat(3) { val r = s.talk.start(a, ask("own $it")); assertTrue(r.startsWith("Started"), r) }
  }

  @Test
  fun `issue 25 - a start the starter could not make gives its count back`() = starts { s ->
    val a = s.thread("Alpha")
    s.store.update(a.id) { it.copy(turnStartedAt = s.clock.get()) }
    s.before = { Started.Not("Refused: the project folder is gone.") }
    repeat(5) { assertEquals("Refused: the project folder is gone.", s.talk.start(a, ask("not $it"))) }
    assertTrue(s.lines(a.id).isEmpty())
    s.before = { null }
    repeat(3) { assertTrue(s.talk.start(a, ask("made $it")).startsWith("Started")) }
    assertEquals(REFUSED_START_TURN, s.talk.start(a, ask("fourth")))
  }

  @Test
  fun `issue 25 - a thread made whose first message was not taken stays, failed and noted, and its start counts`() = starts { s ->
    val a = s.thread("Alpha")
    s.store.update(a.id) { it.copy(turnStartedAt = s.clock.get()) }
    s.taken = false
    val reply = s.talk.start(a, ask("Lost"))
    val made = s.store.list().single { it.startedBy != null }
    assertEquals(notTakenReply("Lost", made.id), reply)
    assertEquals(j3.threads.TurnOutcome.FAILED, made.outcome)
    assertEquals(FIRST_NOT_TAKEN, made.problem)
    assertTrue(made.firstTurnNoted, "no second note comes at the end of a turn")
    assertEquals(made.id, s.lines(a.id).single().newThread)
    repeat(2) { s.talk.start(a, ask("more $it")) }
    assertEquals(REFUSED_START_TURN, s.talk.start(a, ask("fourth")))
  }

  @Test
  fun `issue 25 - a start over an old socket, by a settled thread, off, or with no project starts nothing`() {
    starts { s ->
      val thread = s.thread("Alpha")
      val tools = s.talk.toolsFor(s.store.get(thread.id)!!)!!
      val old = s.talk.generationOf(thread.id)!!
      tools.renew!!.invoke()!!
      assertEquals(TOOLS_CLOSED, s.talk.start(thread, ask("late"), generation = old))
      assertTrue(s.talk.start(thread, ask("now"), generation = s.talk.generationOf(thread.id)).startsWith("Started"))
      val settled = s.thread("Settled")
      s.store.update(settled.id) { it.copy(state = j3.threads.ThreadState.SETTLED) }
      assertEquals(REFUSED_SENDER_SETTLED, s.talk.start(s.talk.facts(settled.id)!!, ask("x")))
      // Settled after the facts were read: the store's word at the start counts.
      val late = s.thread("Late")
      s.store.update(late.id) { it.copy(state = j3.threads.ThreadState.SETTLED) }
      assertEquals(REFUSED_SENDER_SETTLED, s.talk.start(late, ask("x")))
      s.level.set(Level.OFF)
      assertEquals(REFUSED_START_OFF, s.talk.start(thread, ask("off")))
      s.level.set(Level.ALLOWED)
      assertEquals(1, s.asked.size)
    }
    starts(scratch = true) { s -> assertEquals(REFUSED_NO_PROJECT, s.talk.start(s.thread("Scratch"), ask("x"))); assertTrue(s.asked.isEmpty()) }
    starts(starting = false) { s -> assertEquals(REFUSED_START_OFF, s.talk.start(s.thread("Before"), ask("x"))); assertTrue(s.asked.isEmpty()) }
  }

  @Test
  fun `Codex on 6664f59 - a socket opened anew while a start is under way makes nothing and gives the count back`() = starts { s ->
    val a = s.thread("Alpha")
    s.store.update(a.id) { it.copy(turnStartedAt = s.clock.get()) }
    val tools = s.talk.toolsFor(s.store.get(a.id)!!)!!
    val old = s.talk.generationOf(a.id)!!
    val inside = java.util.concurrent.CountDownLatch(1)
    val release = java.util.concurrent.CountDownLatch(1)
    s.before = { inside.countDown(); release.await(10, java.util.concurrent.TimeUnit.SECONDS); null }
    val reply = AtomicReference<String>()
    val caller = Thread { reply.set(s.talk.start(a, ask("late"), generation = old)) }.apply { start() }
    assertTrue(inside.await(10, java.util.concurrent.TimeUnit.SECONDS))
    tools.renew!!.invoke()!!
    release.countDown()
    caller.join(15_000)
    assertEquals(TOOLS_CLOSED, reply.get())
    assertTrue(s.made().isEmpty())
    s.before = { null }
    repeat(3) { val r = s.talk.start(a, ask("new $it"), generation = s.talk.generationOf(a.id)); assertTrue(r.startsWith("Started"), r) }
  }

  @Test
  fun `Codex on 6664f59 - a first message dropped after it was taken marks the thread failed and noted, once`() = starts { s ->
    val a = s.thread("Alpha")
    assertTrue(s.talk.start(a, ask("Dropped later")).startsWith("Started"))
    val made = s.store.list().single { it.startedBy != null }
    assertEquals(null, made.outcome)
    // Codex on aeac2a6: a drop can be told on the UI thread, so the mark is written on another one.
    val writers = CopyOnWriteArrayList<Thread>()
    val written = java.util.concurrent.CountDownLatch(1)
    s.store.onThread = { _, now ->
      if (now.id == made.id && now.firstTurnNoted) {
        writers += Thread.currentThread()
        written.countDown()
      }
    }
    s.call!!.notTaken(made.id)
    // The store shows the change before it tells its listener: the wait is for the listener.
    assertTrue(written.await(10, java.util.concurrent.TimeUnit.SECONDS), "the mark was written")
    assertEquals(1, writers.size)
    assertTrue(writers.single() != Thread.currentThread(), "not written on the thread that told the drop")
    s.store.onThread = null
    val now = s.store.get(made.id)!!
    assertEquals(listOf(j3.threads.TurnOutcome.FAILED, FIRST_NOT_TAKEN, true), listOf(now.outcome, now.problem, now.firstTurnNoted))
    // One path, once: a second drop and an end already noted change nothing.
    assertEquals(false, s.talk.firstMessageNotTaken(made.id))
    assertEquals(now, s.store.get(made.id))
    // A thread that is gone: nothing throws.
    s.store.delete(made.id)
    assertEquals(false, s.talk.firstMessageNotTaken(made.id))
  }

  @Test
  fun `Codex on 6664f59 - a starter that fails after it made the thread keeps the count`() = starts { s ->
    val a = s.thread("Alpha")
    s.store.update(a.id) { it.copy(turnStartedAt = s.clock.get()) }
    s.after = { throw IllegalStateException("after the thread was made") }
    org.junit.jupiter.api.assertThrows<IllegalStateException> { s.talk.start(a, ask("made, then failed")) }
    s.after = {}
    repeat(2) { assertTrue(s.talk.start(a, ask("more $it")).startsWith("Started")) }
    assertEquals(REFUSED_START_TURN, s.talk.start(a, ask("fourth")))
  }

  @Test
  fun `Codex on aeac2a6 - a socket opened anew waits for a making under way, and the old socket makes nothing after it`() = starts { s ->
    val a = s.thread("Alpha")
    val tools = s.talk.toolsFor(s.store.get(a.id)!!)!!
    val old = s.talk.generationOf(a.id)!!
    val renewal = AtomicReference<Thread>()
    s.making = {
      // Inside the step that checked the socket: a renewal now cannot end before the thread is made.
      val renewing = Thread { tools.renew!!.invoke() }.apply { start() }
      renewal.set(renewing)
      renewing.join(300)
      assertTrue(renewing.isAlive, "the renewal waits for the making")
      assertEquals(old, s.talk.generationOf(a.id))
    }
    assertTrue(s.talk.start(a, ask("in the gap"), generation = old).startsWith("Started"))
    renewal.get().join(10_000)
    assertTrue(s.talk.generationOf(a.id) != old)
    s.making = {}
    assertEquals(TOOLS_CLOSED, s.talk.start(a, ask("after"), generation = old))
    assertEquals(listOf("in the gap"), s.made())
  }

  @Test
  fun `issue 25 task 5 - under Ask nothing starts before Start, and Start makes the thread the card showed`() = starts { s ->
    s.level.set(Level.ASK)
    val a = s.thread("Alpha")
    s.store.update(a.id) { it.copy(turnStartedAt = s.clock.get()) }
    val (caller, reply) = s.asking(a, "Review the price feed")
    val card = s.card(a.id, "Review the price feed")
    assertEquals(listOf("asked", "Codex", "codex", "shop · worktree of its own, from main", PermissionMode.SUPERVISED.name, PermissionMode.SUPERVISED.name, 2, "Look at Review the price feed."),
                 listOf(card.state, card.agent, card.agentId, card.place, card.mode, card.starterMode, card.left, card.text))
    assertTrue(s.talk.isAsking(card.key))
    Thread.sleep(100)
    assertTrue(s.made().isEmpty(), "nothing before the answer")
    assertTrue(s.asked.isEmpty(), "the starter was not reached")
    s.clock.addAndGet(5_000)
    s.talk.answerStart(a.id, card.key, start = true)
    caller.join(10_000)
    val made = s.store.list().single { it.startedBy != null }
    assertEquals(startedReply("Review the price feed", made.id), reply.get())
    val after = s.card(a.id, "Review the price feed")
    assertEquals(listOf("started", made.id, s.clock.get()), listOf(after.state, after.newThread, after.at))
    assertEquals(1, s.cards(a.id).size, "the card turned, no second line")
    assertTrue(!s.talk.isAsking(card.key))
    // A second press on a card that waits no more starts nothing.
    s.talk.answerStart(a.id, card.key, start = true)
    assertEquals(1, s.made().size)
    assertEquals("started", s.card(a.id, "Review the price feed").state)
  }

  @Test
  fun `issue 25 task 5 - Don't start makes none and the agent reads that the user said no`() = starts { s ->
    s.level.set(Level.ASK)
    val a = s.thread("Alpha")
    val (caller, reply) = s.asking(a, "No")
    s.talk.answerStart(a.id, s.card(a.id, "No").key, start = false)
    caller.join(10_000)
    assertEquals(START_DENIED, reply.get())
    assertEquals("denied", s.card(a.id, "No").state)
    assertTrue(s.made().isEmpty())
    // A no counts nothing: three more can start in the turn.
    s.level.set(Level.ALLOWED)
    repeat(3) { assertTrue(s.talk.start(a, ask("after $it")).startsWith("Started")) }
  }

  @Test
  fun `issue 25 task 5 - no answer in the limit starts nothing, and a late Start neither`() = starts(askLimitMs = 200) { s ->
    s.level.set(Level.ASK)
    val a = s.thread("Alpha")
    val (caller, reply) = s.asking(a, "Late")
    caller.join(10_000)
    assertEquals(START_NOT_ANSWERED, reply.get())
    assertEquals("gone", s.card(a.id, "Late").state)
    s.talk.answerStart(a.id, s.card(a.id, "Late").key, start = true)
    assertTrue(s.made().isEmpty())
    assertEquals("gone", s.card(a.id, "Late").state)
  }

  @Test
  fun `issue 25 task 5 - a Stop of the starter while the card waits withdraws it, and Start after it starts nothing`() = starts { s ->
    s.level.set(Level.ASK)
    val a = s.thread("Alpha")
    val (caller, reply) = s.asking(a, "Stopped")
    val key = s.card(a.id, "Stopped").key
    s.talk.stopped(a.id)
    s.talk.answerStart(a.id, key, start = true)
    caller.join(10_000)
    assertEquals(START_NOT_ANSWERED, reply.get())
    assertEquals("gone", s.card(a.id, "Stopped").state)
    assertTrue(s.made().isEmpty())
    assertTrue(s.asked.isEmpty())
  }

  @Test
  fun `issue 25 task 5 - Start after the project was turned Off, or after the socket was opened anew, starts nothing`() = starts { s ->
    s.level.set(Level.ASK)
    val a = s.thread("Alpha")
    val (caller, reply) = s.asking(a, "Off")
    s.level.set(Level.OFF)
    s.talk.answerStart(a.id, s.card(a.id, "Off").key, start = true)
    caller.join(10_000)
    assertEquals(REFUSED_START_OFF, reply.get())
    assertEquals(listOf("refused", REFUSED_START_OFF), s.card(a.id, "Off").let { listOf(it.state, it.reason) })
    s.level.set(Level.ASK)
    val tools = s.talk.toolsFor(s.store.get(a.id)!!)!!
    val old = s.talk.generationOf(a.id)!!
    val (late, lateReply) = s.asking(a, "Old socket", generation = old)
    tools.renew!!.invoke()!!
    s.talk.answerStart(a.id, s.card(a.id, "Old socket").key, start = true)
    late.join(10_000)
    assertEquals(TOOLS_CLOSED, lateReply.get())
    assertTrue(s.made().isEmpty())
    assertTrue(s.asked.isEmpty())
  }

  @Test
  fun `issue 25 task 5 - with three started in the turn while a card waits, its Start is refused`() = starts { s ->
    s.level.set(Level.ASK)
    val a = s.thread("Alpha")
    s.store.update(a.id) { it.copy(turnStartedAt = s.clock.get()) }
    val waiting = (1..4).map { s.asking(a, "card $it") }
    assertEquals(4, s.cards(a.id).count { it.state == "asked" })
    for (i in 1..3) {
      s.talk.answerStart(a.id, s.card(a.id, "card $i").key, start = true)
      waiting[i - 1].first.join(10_000)
      assertTrue(waiting[i - 1].second.get().startsWith("Started"), waiting[i - 1].second.get())
    }
    s.talk.answerStart(a.id, s.card(a.id, "card 4").key, start = true)
    waiting[3].first.join(10_000)
    assertEquals(REFUSED_START_TURN, waiting[3].second.get())
    assertEquals(3, s.made().size)
    assertEquals("refused", s.card(a.id, "card 4").state)
  }

  @Test
  fun `issue 25 task 5 - Start makes the thread no wider than the card said, and what cannot start asks nobody`() = starts { s ->
    s.level.set(Level.ASK)
    val a = s.thread("Alpha")
    s.store.update(a.id) { it.copy(turnStartedAt = s.clock.get()) }
    val (caller, reply) = s.asking(a, "Narrow")
    assertEquals(PermissionMode.SUPERVISED.name, s.card(a.id, "Narrow").mode)
    // Codex on 35d5bd2: the thread was given another mode while the card waited. Nothing starts, and nothing counts.
    s.store.update(a.id) { it.copy(permissionMode = PermissionMode.AUTO_ACCEPT_EDITS) }
    s.talk.answerStart(a.id, s.card(a.id, "Narrow").key, start = true)
    caller.join(10_000)
    assertEquals(START_CHANGED, reply.get())
    assertEquals(listOf("refused", START_CHANGED), s.card(a.id, "Narrow").let { listOf(it.state, it.reason) })
    assertTrue(s.asked.isEmpty())
    s.level.set(Level.ALLOWED)
    repeat(3) { assertTrue(s.talk.start(a, ask("after $it")).startsWith("Started")) }
    s.level.set(Level.ASK)
    s.clock.addAndGet(1_000)
    s.store.update(a.id) { it.copy(turnStartedAt = s.clock.get()) }
    s.foreseen = { Foreseen.Not(noSuchAgent(listOf("Replay"))) }
    assertEquals(noSuchAgent(listOf("Replay")), s.talk.start(a, ask("Nobody")))
    assertTrue(s.cards(a.id).none { it.title == "Nobody" }, "no card for what cannot start")
  }

  @Test
  fun `Codex on 35d5bd2 - a Stop while the card is foreseen asks nobody and starts nothing`() = starts { s ->
    s.level.set(Level.ASK)
    val a = s.thread("Alpha")
    s.foreseen = { s.talk.stopped(a.id); null }
    assertEquals(START_NOT_ANSWERED, s.talk.start(a, ask("Slow")))
    assertTrue(s.cards(a.id).isEmpty(), "no card after the Stop")
    assertTrue(s.made().isEmpty())
  }

  @Test
  fun `Codex on 35d5bd2 - a Stop or Off after Start, before the making, makes nothing and counts nothing`() = starts { s ->
    s.level.set(Level.ASK)
    val a = s.thread("Alpha")
    s.store.update(a.id) { it.copy(turnStartedAt = s.clock.get()) }
    val (stopped, stoppedReply) = s.asking(a, "Stopped")
    s.before = { s.talk.stopped(a.id); null }
    s.talk.answerStart(a.id, s.card(a.id, "Stopped").key, start = true)
    stopped.join(10_000)
    assertEquals(START_NOT_ANSWERED, stoppedReply.get())
    assertEquals("gone", s.card(a.id, "Stopped").state)
    val (off, offReply) = s.asking(a, "Off")
    s.before = { s.level.set(Level.OFF); null }
    s.talk.answerStart(a.id, s.card(a.id, "Off").key, start = true)
    off.join(10_000)
    assertEquals(REFUSED_START_OFF, offReply.get())
    assertEquals("refused", s.card(a.id, "Off").state)
    // Under Allowed the same: turned Off while the thread was about to be made.
    s.level.set(Level.ALLOWED)
    s.before = { s.level.set(Level.OFF); null }
    assertEquals(REFUSED_START_OFF, s.talk.start(a, ask("allowed, then off")))
    assertTrue(s.made().isEmpty())
    s.before = { null }
    s.level.set(Level.ALLOWED)
    repeat(3) { assertTrue(s.talk.start(a, ask("after $it")).startsWith("Started")) }
  }

  @Test
  fun `Codex on 35d5bd2 - a press for a card of another thread does nothing`() = starts { s ->
    s.level.set(Level.ASK)
    val a = s.thread("Alpha")
    val b = s.thread("Beta")
    val (caller, reply) = s.asking(a, "Mine")
    val key = s.card(a.id, "Mine").key
    s.talk.answerStart(b.id, key, start = true)
    Thread.sleep(100)
    assertEquals("asked", s.card(a.id, "Mine").state)
    assertTrue(s.talk.isAsking(key))
    s.talk.answerStart(a.id, key, start = false)
    caller.join(10_000)
    assertEquals(START_DENIED, reply.get())
  }

  @Test
  fun `Codex on 99b21b3 - Off written while the thread is about to be made makes nothing`() = starts { s ->
    val a = s.thread("Alpha")
    s.store.update(a.id) { it.copy(turnStartedAt = s.clock.get()) }
    // The write of Off holds the level's lock in the gap before the making, and sets Off only after a while.
    s.before = {
      val held = java.util.concurrent.CountDownLatch(1)
      s.writeLevel(Level.OFF, hold = 300, held = held)
      assertTrue(held.await(10, java.util.concurrent.TimeUnit.SECONDS))
      null
    }
    assertEquals(REFUSED_START_OFF, s.talk.start(a, ask("in the gap")))
    assertTrue(s.made().isEmpty())
    s.before = { null }
    s.level.set(Level.ALLOWED)
    repeat(3) { assertTrue(s.talk.start(a, ask("after $it")).startsWith("Started")) }
  }

  @Test
  fun `Codex on 99b21b3 - a mode changed before the making starts nothing, after a card and under Allowed`() = starts { s ->
    s.level.set(Level.ASK)
    val a = s.thread("Alpha", PermissionMode.AUTO_ACCEPT_EDITS)
    s.store.update(a.id) { it.copy(turnStartedAt = s.clock.get()) }
    val (caller, reply) = s.asking(a, "Edits")
    assertEquals(PermissionMode.AUTO_ACCEPT_EDITS.name, s.card(a.id, "Edits").mode)
    // After the decision, while the starter reads git: the user sets the thread to Supervised.
    s.before = { s.store.update(a.id) { it.copy(permissionMode = PermissionMode.SUPERVISED) }; null }
    s.talk.answerStart(a.id, s.card(a.id, "Edits").key, start = true)
    caller.join(10_000)
    assertEquals(START_CHANGED, reply.get())
    assertEquals("refused", s.card(a.id, "Edits").state)
    s.store.update(a.id) { it.copy(permissionMode = PermissionMode.AUTO_ACCEPT_EDITS) }
    s.level.set(Level.ALLOWED)
    assertEquals(START_MODE_CHANGED, s.talk.start(a, ask("allowed")))
    assertTrue(s.made().isEmpty())
    s.before = { null }
    repeat(3) { assertTrue(s.talk.start(a, ask("after $it")).startsWith("Started")) }
  }

  @Test
  fun `Codex on 950fdd9 - a mode written after the last check of the service, before the making, makes nothing`() = starts { s ->
    s.level.set(Level.ASK)
    val a = s.thread("Alpha", PermissionMode.AUTO_ACCEPT_EDITS)
    s.store.update(a.id) { it.copy(turnStartedAt = s.clock.get()) }
    val (caller, reply) = s.asking(a, "Edits")
    // In the step that makes the thread, after the service looked: the user sets the thread to Supervised.
    s.making = { s.store.update(a.id) { it.copy(permissionMode = PermissionMode.SUPERVISED) } }
    s.talk.answerStart(a.id, s.card(a.id, "Edits").key, start = true)
    caller.join(10_000)
    assertEquals(START_CHANGED, reply.get())
    assertEquals("refused", s.card(a.id, "Edits").state)
    s.store.update(a.id) { it.copy(permissionMode = PermissionMode.AUTO_ACCEPT_EDITS) }
    s.level.set(Level.ALLOWED)
    assertEquals(START_MODE_CHANGED, s.talk.start(a, ask("allowed")))
    assertTrue(s.made().isEmpty())
    s.making = {}
    repeat(3) { assertTrue(s.talk.start(a, ask("after $it")).startsWith("Started")) }
  }

  @Test
  fun `issue 25 task 6 - a first turn that ends gives one note in the starter, with its outcome, and a second turn none`() = starts { s ->
    val a = s.thread("Alpha")
    val made = s.started(a, "Review the price feed")
    // The answer of the started thread is in its transcript: the note carries nothing of it.
    // Words that no id can hold: an id is hex, and "42" was in one (Codex on 39dc073).
    s.store.append(made.id, TranscriptItem.AgentMessage("t1-a", "The answer is zebra-quilt."))
    s.talk.turnEnded(made.id, j3.threads.TurnOutcome.DONE)
    val note = s.notes(a.id).single()
    assertEquals(Handed(a.id, made.id, noteText("Review the price feed", made.id, j3.threads.TurnOutcome.DONE, canRead = false), note = true), note)
    assertEquals("Started thread \"Review the price feed\" (id ${made.id}) ended its first turn: finished.", note.text)
    assertTrue("zebra" !in note.text && "quilt" !in note.text, note.text)
    assertTrue(s.store.get(made.id)!!.firstTurnNoted)
    // A second turn, and the same end told twice: no second note.
    s.talk.turnEnded(made.id, j3.threads.TurnOutcome.DONE)
    s.talk.turnEnded(made.id, j3.threads.TurnOutcome.FAILED)
    assertEquals(1, s.handed.size)
    // A thread that no agent started gets no note, and is not marked.
    s.talk.turnEnded(a.id, j3.threads.TurnOutcome.DONE)
    assertEquals(1, s.handed.size)
    assertTrue(!s.store.get(a.id)!!.firstTurnNoted)
  }

  @Test
  fun `issue 25 task 6 - the words of failed, stopped and a usage limit, and Read it only with messaging on`() = starts { s ->
    val a = s.thread("Alpha")
    s.store.update(a.id) { it.copy(turnStartedAt = s.clock.get()) }
    val outcomes = listOf(j3.threads.TurnOutcome.FAILED, j3.threads.TurnOutcome.STOPPED, j3.threads.TurnOutcome.LIMITED)
    val made = outcomes.map { s.started(a, "T $it") }
    s.messaging.set(Level.ASK)
    for ((thread, outcome) in made.zip(outcomes)) s.talk.turnEnded(thread.id, outcome)
    assertEquals(listOf("failed", "stopped", "failed (usage limit)"), s.notes(a.id).map { noteParts(it.text)!!.second })
    assertTrue(s.notes(a.id).all { it.text.endsWith(" Read it with read_thread.") }, s.notes(a.id).toString())
  }

  @Test
  fun `issue 25 task 6 - the note comes also with messaging and starting Off after the start`() = starts { s ->
    s.messaging.set(Level.ALLOWED)
    val a = s.thread("Alpha")
    val made = s.started(a, "Later off")
    s.level.set(Level.OFF)
    s.messaging.set(Level.OFF)
    s.talk.turnEnded(made.id, j3.threads.TurnOutcome.DONE)
    assertEquals(listOf(noteText("Later off", made.id, j3.threads.TurnOutcome.DONE, canRead = false)), s.notes(a.id).map { it.text })
  }

  @Test
  fun `issue 25 task 6 - no note to a starter that is gone, settled or archived, and nothing throws`() = starts { s ->
    val gone = s.thread("Gone")
    val settled = s.thread("Settled")
    val archived = s.thread("Archived")
    val toGone = s.started(gone, "of gone")
    val toSettled = s.started(settled, "of settled")
    val toArchived = s.started(archived, "of archived")
    s.store.delete(gone.id)
    s.store.update(settled.id) { it.copy(state = j3.threads.ThreadState.SETTLED) }
    s.store.update(archived.id) { it.copy(state = j3.threads.ThreadState.SETTLED, archivedAt = s.clock.get()) }
    for (thread in listOf(toGone, toSettled, toArchived)) s.talk.turnEnded(thread.id, j3.threads.TurnOutcome.DONE)
    assertTrue(s.handed.isEmpty(), s.handed.toString())
    // Told once: the starter back from settled gets no late note.
    s.store.update(settled.id) { it.copy(state = j3.threads.ThreadState.IDLE) }
    s.talk.turnEnded(toSettled.id, j3.threads.TurnOutcome.DONE)
    assertTrue(s.handed.isEmpty())
    // A started thread that is gone itself, and a starter's session that throws: nothing throws.
    s.talk.turnEnded("no-such-thread", j3.threads.TurnOutcome.DONE)
    val a = s.thread("Alpha")
    val made = s.started(a, "Throws")
    s.takes = null
    s.talk.turnEnded(made.id, j3.threads.TurnOutcome.DONE)
    assertEquals(1, s.notes(a.id).size)
  }

  @Test
  fun `issue 25 task 6 - the note makes no hop and counts against no limit of messages`() = starts { s ->
    s.messaging.set(Level.ALLOWED)
    val a = s.thread("Alpha")
    val b = s.thread("Bravo")
    s.store.update(a.id) { it.copy(turnStartedAt = s.clock.get()) }
    val made = s.started(a, "Counted")
    s.talk.turnEnded(made.id, j3.threads.TurnOutcome.DONE)
    assertEquals(1, s.notes(a.id).size)
    assertTrue(s.talk.hops().isEmpty(), s.talk.hops().toString())
    assertTrue(s.store.get(a.id)!!.talked.isEmpty())
    assertTrue(s.store.get(made.id)!!.talked.isEmpty())
    // The starter still has its three messages of the turn.
    repeat(3) { assertEquals(delivered("Bravo"), s.talk.send(s.talk.facts(a.id)!!, b, "m$it")) }
    assertEquals(REFUSED_TURN, s.talk.send(s.talk.facts(a.id)!!, b, "fourth"))
  }

  @Test
  fun `issue 25 task 6 - a first message not taken gives its note at once, once, and a later end none`() = starts { s ->
    val a = s.thread("Alpha")
    s.taken = false
    assertTrue(s.talk.start(a, ask("Lost")).contains("but its first message was not taken"))
    val made = s.store.list().single { it.startedBy != null }
    assertEquals(listOf(notTakenNoteText("Lost", made.id, canRead = false)), s.notes(a.id).map { it.text })
    assertEquals(made.id, s.notes(a.id).single().from)
    s.talk.turnEnded(made.id, j3.threads.TurnOutcome.DONE)
    assertEquals(false, s.talk.firstMessageNotTaken(made.id))
    assertEquals(1, s.handed.size)
    // Taken, then dropped later: the note comes from the thread that writes the mark.
    s.taken = true
    val later = s.started(a, "Dropped later")
    s.call!!.notTaken(later.id)
    val until = System.currentTimeMillis() + 10_000
    // The note is written by the thread of the marks, and told after it: waited for, so nothing writes after the test.
    while ((s.notes(a.id).size < 2 || s.store.get(later.id)?.firstTurnNoted != true) && System.currentTimeMillis() < until) Thread.sleep(5)
    assertEquals(notTakenNoteText("Dropped later", later.id, canRead = false), s.notes(a.id).last().text)
    s.talk.turnEnded(later.id, j3.threads.TurnOutcome.DONE)
    assertEquals(2, s.handed.size)
  }

  @Test
  fun `issue 25 task 7 - a running thread that this thread started is stopped, and both threads say so`() = starts { s ->
    val a = s.thread("Alpha")
    val made = s.started(a, "Review the price feed")
    s.running(made.id)
    s.clock.set(1_000_060_000L)
    assertEquals("Stopped \"Review the price feed\".", s.talk.stop(a, made.id))
    assertEquals(listOf(made.id), s.stopped.toList())
    val by = s.stoppedBy(made.id).single()
    assertEquals(listOf(a.id, "Alpha", 1_000_060_000L), listOf(by.byThread, by.byTitle, by.at))
    val line = s.startedStopped(a.id).single()
    assertEquals(listOf(made.id, "Review the price feed", 1_000_060_000L), listOf(line.thread, line.title, line.at))
    // Nothing is deleted. Waiting with a turn also runs.
    assertTrue(s.store.get(made.id) != null)
    s.running(made.id, j3.threads.ThreadState.WAITING)
    assertEquals(stoppedReply("Review the price feed"), s.talk.stop(a, made.id))
    assertEquals(2, s.stopped.size)
  }

  @Test
  fun `issue 25 task 7 - a thread it did not start, one its started thread started, and itself are refused`() = starts { s ->
    val a = s.thread("Alpha")
    val other = s.thread("Other")
    val ofOther = s.started(other, "Of other")
    val plain = s.thread("Plain")
    val child = s.started(a, "Child")
    // A thread that the started thread started (its own start asks the user, so it is made here as it would be).
    val grandchild = s.store.get(s.thread("Grandchild").id)!!
    s.store.update(grandchild.id) { it.copy(startedBy = j3.threads.StartedBy(child.id, "Child")) }
    for (id in listOf(ofOther.id, plain.id, grandchild.id, a.id)) {
      s.running(id)
      assertEquals(REFUSED_NOT_STARTER, s.talk.stop(a, id))
    }
    assertTrue(s.stopped.isEmpty())
    assertTrue(listOf(ofOther.id, plain.id, grandchild.id, a.id).all { s.stoppedBy(it).isEmpty() })
    assertTrue(s.startedStopped(a.id).isEmpty())
  }

  @Test
  fun `issue 25 task 7 - an own thread that is idle, settled, archived or waiting with no turn is not running`() = starts { s ->
    val a = s.thread("Alpha")
    val idle = s.started(a, "Idle")
    assertEquals(REFUSED_NOT_RUNNING, s.talk.stop(a, idle.id))
    val settled = s.started(a, "Settled")
    s.store.update(settled.id) { it.copy(state = j3.threads.ThreadState.SETTLED, turnStartedAt = s.clock.get()) }
    assertEquals(REFUSED_NOT_RUNNING, s.talk.stop(a, settled.id))
    val archived = s.started(a, "Archived")
    // Only a settled thread is archived: the store takes the archive back from any other.
    s.store.update(archived.id) { it.copy(state = j3.threads.ThreadState.SETTLED, archivedAt = s.clock.get(), turnStartedAt = s.clock.get()) }
    assertEquals(REFUSED_NOT_RUNNING, s.talk.stop(a, archived.id))
    // A turn of its own starts 3 at most: the fourth is of a new turn.
    s.clock.addAndGet(1_000)
    s.store.update(a.id) { it.copy(turnStartedAt = s.clock.get()) }
    val waiting = s.started(a, "Waiting")
    s.store.update(waiting.id) { it.copy(state = j3.threads.ThreadState.WAITING, turnStartedAt = null) }
    assertEquals(REFUSED_NOT_RUNNING, s.talk.stop(a, waiting.id))
    assertTrue(s.stopped.isEmpty())
    assertTrue(s.startedStopped(a.id).isEmpty())
  }

  @Test
  fun `issue 25 task 7 - a turn that ended before the stopper reached it is not running, and nobody says it was stopped`() = starts { s ->
    val a = s.thread("Alpha")
    val made = s.started(a, "Ended")
    s.running(made.id)
    s.stops = { false }
    assertEquals(REFUSED_NOT_RUNNING, s.talk.stop(a, made.id))
    assertEquals(listOf(made.id), s.stopped.toList())
    assertTrue(s.stoppedBy(made.id).isEmpty())
    assertTrue(s.startedStopped(a.id).isEmpty())
  }

  @Test
  fun `Codex on 2a6c05b - Off written after the tool server's look and before stop stops nothing`() = starts { s ->
    val a = s.thread("Alpha")
    val made = s.started(a, "Running")
    s.running(made.id)
    // The tool server looked while starting was on; the user's Off comes before stop() is entered.
    s.level.set(Level.OFF)
    assertEquals(REFUSED_START_OFF, s.talk.stop(a, made.id))
    assertTrue(s.stopped.isEmpty(), "the child keeps running")
    assertTrue(s.stoppedBy(made.id).isEmpty())
    assertTrue(s.startedStopped(a.id).isEmpty())
  }

  @Test
  fun `issue 25 task 7 - an unknown id and a thread of another project are no such thread`() = starts { s ->
    val a = s.thread("Alpha")
    assertEquals("No such thread.", s.talk.stop(a, "t-none"))
    val elsewhere = s.store.create(java.nio.file.Files.createDirectories(home.resolve("other")).toString(), "replay", null, "Elsewhere")
    s.store.update(elsewhere.id) { it.copy(startedBy = j3.threads.StartedBy(a.id, "Alpha"), state = j3.threads.ThreadState.WORKING, turnStartedAt = s.clock.get()) }
    assertEquals("No such thread.", s.talk.stop(a, elsewhere.id))
    assertTrue(s.stopped.isEmpty())
  }

  @Test
  fun `issue 25 task 7 - a stop over an old socket acts on nothing`() = starts { s ->
    val a = s.thread("Alpha")
    val made = s.started(a, "Running")
    s.running(made.id)
    val tools = s.talk.toolsFor(s.store.get(a.id)!!)!!
    val old = s.talk.generationOf(a.id)!!
    tools.renew!!.invoke()!!
    assertEquals(TOOLS_CLOSED, s.talk.stop(a, made.id, generation = old))
    assertTrue(s.stopped.isEmpty())
    assertTrue(s.stoppedBy(made.id).isEmpty())
    assertEquals(stoppedReply("Running"), s.talk.stop(a, made.id, generation = s.talk.generationOf(a.id)))
  }

  @Test
  fun `Codex on the whole - an Allowed start stopped while it is prepared makes nothing and counts nothing`() = starts { s ->
    val a = s.thread("Alpha")
    s.store.update(a.id) { it.copy(turnStartedAt = s.clock.get()) }
    s.before = { s.talk.stopped(a.id); null }
    assertEquals(START_STOPPED, s.talk.start(a, ask("stopped meanwhile")))
    assertTrue(s.made().isEmpty())
    s.before = { null }
    repeat(3) { assertTrue(s.talk.start(a, ask("after $it")).startsWith("Started")) }
  }

  @Test
  fun `Codex on the whole - Off and on again while a card waits, or while an Allowed start is prepared, starts nothing`() = starts { s ->
    s.level.set(Level.ASK)
    val a = s.thread("Alpha")
    val (caller, reply) = s.asking(a, "Waits")
    // The user turns the project Off and then back to Ask while the card waits.
    s.level.set(Level.OFF); s.offs.incrementAndGet(); s.level.set(Level.ASK)
    s.talk.answerStart(a.id, s.card(a.id, "Waits").key, start = true)
    caller.join(10_000)
    assertEquals(START_SETTING_CHANGED, reply.get())
    assertEquals(listOf("refused", START_SETTING_CHANGED), s.card(a.id, "Waits").let { listOf(it.state, it.reason) })
    s.level.set(Level.ALLOWED)
    s.before = { s.offs.incrementAndGet(); null }
    assertEquals(START_SETTING_CHANGED, s.talk.start(a, ask("allowed")))
    assertTrue(s.made().isEmpty())
  }

  @Test
  fun `Codex on the whole - a note counts as told only once it is written in the starter, and a restart gives a lost one once`() = starts { s ->
    val a = s.thread("Alpha")
    s.writes = false
    val made = s.started(a, "Queued")
    // As the session writes it at the end of the turn, before it tells the service.
    s.store.update(made.id) { it.copy(outcome = j3.threads.TurnOutcome.DONE) }
    s.talk.turnEnded(made.id, j3.threads.TurnOutcome.DONE)
    assertEquals(1, s.notes(a.id).size)
    assertTrue(!s.store.get(made.id)!!.firstTurnNoted, "the note waits in the starter's queue: not told yet")
    // In the same run no second note, whatever ends. Codex on ddf230d: the second turn fails, and the note keeps the first one's outcome.
    s.store.update(made.id) { it.copy(outcome = j3.threads.TurnOutcome.FAILED) }
    s.talk.turnEnded(made.id, j3.threads.TurnOutcome.FAILED)
    s.talk.noteMissed()
    assertEquals(1, s.notes(a.id).size)
    // j3 quits before the starter took it. In the next run the note comes once.
    val handed = CopyOnWriteArrayList<Handed>()
    val next = TalkService(s.store, home, agentName = { "Replay" }, deliverer = object : Deliverer {
      override fun deliver(to: String, from: ThreadFacts, text: String, onDropped: () -> Unit, note: Boolean): Boolean? {
        handed += Handed(to, from.id, text, note)
        return false
      }

      override fun deliverNote(to: String, from: ThreadFacts, text: String, onWritten: () -> Unit): Boolean? {
        deliver(to, from, text, {}, note = true)
        s.writeNote(to, from, text)
        onWritten()
        return false
      }
    }, levels = { Level.OFF })
    try {
      next.noteMissed()
      next.noteMissed()
      assertEquals(listOf(noteText("Queued", made.id, j3.threads.TurnOutcome.DONE, canRead = false)), handed.map { it.text })
      assertTrue(s.store.get(made.id)!!.firstTurnNoted)
      // A first turn that a restart found cut off (failed), and a thread whose turn did not end: as the store says.
      val cut = s.started(a, "Cut off")
      s.store.update(cut.id) { it.copy(outcome = j3.threads.TurnOutcome.FAILED, problem = "j3 was closed while this turn was running.") }
      val running = s.started(a, "Running")
      s.store.update(running.id) { it.copy(state = j3.threads.ThreadState.WORKING) }
      val ofSettled = s.thread("Settled")
      val quiet = s.started(ofSettled, "Of settled")
      s.store.update(quiet.id) { it.copy(outcome = j3.threads.TurnOutcome.DONE) }
      s.store.update(ofSettled.id) { it.copy(state = j3.threads.ThreadState.SETTLED) }
      handed.clear()
      next.noteMissed()
      assertEquals(listOf(noteText("Cut off", cut.id, j3.threads.TurnOutcome.FAILED, canRead = false)), handed.map { it.text })
    }
    finally {
      next.close()
    }
  }

  @Test
  fun `Codex on ddf230d - a note is told by what the starter's transcript holds`() = starts { s ->
    val a = s.thread("Alpha")
    // The first run lost this note: it waited in the starter's queue when j3 quit.
    s.writes = false
    val lost = s.started(a, "Said taken")
    s.store.update(lost.id) { it.copy(outcome = j3.threads.TurnOutcome.DONE) }
    s.talk.turnEnded(lost.id, j3.threads.TurnOutcome.DONE)
    // The note was saved, and j3 failed before it set the mark: the next run sends no second copy, and marks it.
    val saved = s.started(a, "Saved")
    s.store.update(saved.id) { it.copy(outcome = j3.threads.TurnOutcome.DONE) }
    s.writeNote(a.id, s.talk.facts(saved.id)!!, noteText("Saved", saved.id, j3.threads.TurnOutcome.DONE, canRead = false))
    val handed = CopyOnWriteArrayList<String>()
    val next = TalkService(s.store, home, agentName = { "Replay" }, deliverer = { _, _, text, _, _ -> handed += text; false }, levels = { Level.OFF })
    try {
      next.noteMissed()
      assertTrue(s.store.get(saved.id)!!.firstTurnNoted)
      assertEquals(listOf(noteText("Said taken", lost.id, j3.threads.TurnOutcome.DONE, canRead = false)), handed.toList(), "only the note that is not in the starter")
      // This session says it took the note but writes none: no note stands in the starter, so it is not told.
      assertTrue(!s.store.get(lost.id)!!.firstTurnNoted, "handed, never written: not told")
    }
    finally {
      next.close()
    }
  }

  /** A store whose flush fails while [flushFails], and whose first read of a transcript fails while [readFails]. */
  private class Failing : ThreadStore() {
    @Volatile var flushFails = false
    @Volatile var readFails = false

    override fun flush(id: String) {
      if (flushFails) throw java.io.IOException("disk full")
      super.flush(id)
    }

    override fun transcript(id: String): List<TranscriptItem> {
      if (readFails) throw java.io.IOException("not readable now")
      return super.transcript(id)
    }
  }

  @Test
  fun `Codex on d04924c - a note is told only when its flush worked, and an unread transcript sends no second note`() {
    lateinit var failing: Failing
    starts(storeOf = { Failing().also { failing = it } }) { s ->
      val a = s.thread("Alpha")
      val made = s.started(a, "Flush fails")
      s.store.update(made.id) { it.copy(outcome = j3.threads.TurnOutcome.DONE) }
      failing.flushFails = true
      s.talk.turnEnded(made.id, j3.threads.TurnOutcome.DONE)
      assertEquals(1, s.notes(a.id).size)
      assertTrue(!s.store.get(made.id)!!.firstTurnNoted, "the note is in memory only: not told")
      failing.flushFails = false
      // The next start of j3 cannot read A's transcript: it sends nothing and decides at a later start.
      failing.readFails = true
      val handed = CopyOnWriteArrayList<String>()
      val next = TalkService(s.store, home, agentName = { "Replay" }, deliverer = { _, _, text, _, _ -> handed += text; false }, levels = { Level.OFF })
      try {
        next.noteMissed()
        assertTrue(handed.isEmpty(), handed.toString())
        assertTrue(!s.store.get(made.id)!!.firstTurnNoted)
        // Codex on df60966: in that run another turn of the started thread ends. It stays held: no second note.
        failing.readFails = false
        next.turnEnded(made.id, j3.threads.TurnOutcome.DONE)
        assertTrue(handed.isEmpty(), handed.toString())
        assertTrue(!s.store.get(made.id)!!.firstTurnNoted)
      }
      finally {
        next.close()
      }
      // A later start reads it: the note stands, so it is only marked.
      failing.readFails = false
      val later = TalkService(s.store, home, agentName = { "Replay" }, deliverer = { _, _, text, _, _ -> handed += text; false }, levels = { Level.OFF })
      try {
        later.noteMissed()
        assertTrue(handed.isEmpty(), handed.toString())
        assertTrue(s.store.get(made.id)!!.firstTurnNoted)
      }
      finally {
        later.close()
      }
    }
  }
}
