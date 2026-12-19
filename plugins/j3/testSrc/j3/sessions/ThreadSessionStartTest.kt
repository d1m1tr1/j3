package j3.sessions

import j3.agents.AgentDefinitions
import j3.agents.AgentTools
import j3.agents.ToolStatus
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.talk.Level
import j3.talk.TalkLink
import j3.talk.TalkService
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.TurnOutcome
import j3.withHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/**
 * Issue #25 through the whole way: a Replay thread starts, hears and stops a thread through j3's real tool server.
 * The Replay agent is handed the bridge over the protocol and calls `start_thread` and `stop_thread` as an agent
 * does (`talk: <tool> <JSON>`); the tool server, the rules, the real [ThreadStarter] and the sessions do the rest.
 * No real agent gets a prompt. The home is under `/tmp`: a socket's path must be short.
 */
@OptIn(ExperimentalPathApi::class)
class ThreadSessionStartTest {
  private val home: Path = Files.createTempDirectory(Path.of("/tmp"), "j3s")

  @AfterEach
  fun after() {
    home.deleteRecursively()
  }

  private class Fixture(
    val store: ThreadStore, val talk: TalkService, val registry: SessionRegistry<ThreadSession>, val project: String,
    val startLevel: AtomicReference<Level>, val heard: ConcurrentHashMap<String, CopyOnWriteArrayList<String>>,
    /** The tools each thread's session was given last, as the agent got them. */
    val given: ConcurrentHashMap<String, AgentTools>,
  ) {
    fun session(id: String): ThreadSession = registry.get(id)!!
    fun items(id: String) = store.transcript(id)
    fun from(id: String) = items(id).filterIsInstance<TranscriptItem.FromThread>()
    fun cards(id: String) = items(id).filterIsInstance<TranscriptItem.TalkStart>()
    fun tools(id: String) = items(id).filterIsInstance<TranscriptItem.ToolCall>().filter { it.title.startsWith("j3 · ") }
    fun startedBy(id: String): List<J3Thread> = store.list().filter { it.startedBy?.threadId == id }

    /** A thread of the project that has spoken before: its title stays what it is. */
    fun thread(title: String, mode: PermissionMode = PermissionMode.SUPERVISED, model: String? = null): String {
      val id = store.create(project, "replay", model, title, permissionMode = mode).id
      store.append(id, TranscriptItem.UserMessage("t0-u", "earlier"))
      return id
    }

    suspend fun until(what: String, check: () -> Boolean) {
      try {
        withTimeout(20_000) { while (!check()) delay(20) }
      }
      catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        throw AssertionError("Not reached: $what", e)
      }
    }

    suspend fun idle(id: String) = until("$id idle") { !session(id).busy && store.get(id)?.state != ThreadState.WORKING }

    /** The reply of the [n]th call of j3's tools in [id] (1 for the first), once it is there. */
    suspend fun reply(id: String, n: Int): TranscriptItem.ToolCall {
      until("reply $n in $id") { tools(id).size >= n && tools(id)[n - 1].output != null }
      return tools(id)[n - 1]
    }
  }

  private fun fixture(background: CoroutineScope, level: Level, startLevel: Level): Fixture {
    val project = Files.createDirectories(home.resolve("p")).toString()
    val store = ThreadStore()
    val heard = ConcurrentHashMap<String, CopyOnWriteArrayList<String>>()
    val given = ConcurrentHashMap<String, AgentTools>()
    val starts = AtomicReference(startLevel)
    lateinit var registry: SessionRegistry<ThreadSession>
    // Starting is on here, as the app will have it: the level per project decides.
    val talk = TalkService(store, home, agentName = { "Replay" }, deliverer = sessionDeliverer { registry.get(it) },
                           levels = { level }, startLevels = { starts.get() }, starting = true,
                           starter = ThreadStarter(store, session = { registry.get(it) }, offered = { listOf("replay" to "Replay") }, defaults = { null }),
                           stopper = { id -> registry.get(id)?.stopRunningTurn() ?: false },
                           browserTurn = { registry.existing(it)?.browserTurn }, canStop = { registry.existing(it)?.canStopRunningTurn == true })
    // The session's link is j3's own; it only keeps a copy of the tools each session was given.
    val link = object : TalkLink by talk {
      override fun toolsFor(thread: J3Thread): AgentTools? = talk.toolsFor(thread)?.also { given[thread.id] = it }
    }
    registry = SessionRegistry { id ->
      ThreadSession(id, store, AgentDefinitions.replay, background, talk = link).also { it.sentToAgent = { text -> heard.getOrPut(id) { CopyOnWriteArrayList() } += text } }
    }
    return Fixture(store, talk, registry, project, starts, heard, given)
  }

  private fun run(level: Level, startLevel: Level, block: suspend (Fixture) -> Unit) = withHome(home.toString()) {
    agentTest { background ->
      val f = fixture(background, level, startLevel)
      try {
        block(f)
      }
      finally {
        f.talk.close()
      }
    }
  }

  private fun startLine(text: String, title: String): String = "talk: start_thread " + buildJsonObject {
    put("text", JsonPrimitive(text)); put("title", JsonPrimitive(title))
  }

  private fun stopLine(id: String): String = "talk: stop_thread " + buildJsonObject { put("id", JsonPrimitive(id)) }

  /** The id in the reply of `start_thread`, as the agent reads it: `Started "<title>" (id <id>). …`. */
  private fun idIn(reply: String): String = Regex("^Started \"[^\"]*\" \\(id ([^)\\s]+)\\)").find(reply)?.groupValues?.get(1) ?: throw AssertionError("No id in: $reply")

  /** The names that `tools/list` of the bridge [tools] gives, asked as an agent asks. */
  private fun listed(tools: AgentTools): List<String> {
    val process = ProcessBuilder(tools.command).redirectError(ProcessBuilder.Redirect.DISCARD)
      .also { builder -> builder.environment().putAll(tools.env) }.start()
    try {
      val output = process.outputStream
      for (line in listOf(
        """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18"}}""",
        """{"jsonrpc":"2.0","method":"notifications/initialized"}""",
        """{"jsonrpc":"2.0","id":2,"method":"tools/list"}""",
      )) output.write((line + "\n").toByteArray(Charsets.UTF_8))
      output.flush()
      val reader = BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8))
      val answer = CompletableFuture.supplyAsync {
        generateSequence { reader.readLine() }.mapNotNull { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
          .firstOrNull { (it["id"] as? JsonPrimitive)?.content == "2" }
      }.get(20, TimeUnit.SECONDS) ?: throw AssertionError("tools/list was not answered")
      val list = (answer["result"] as JsonObject)["tools"] as JsonArray
      return list.map { ((it as JsonObject)["name"] as JsonPrimitive).content }
    }
    finally {
      val tree = process.descendants().toList()
      runCatching { process.outputStream.close() }
      process.destroy()
      tree.forEach { it.destroy() }
      if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly()
      tree.forEach { if (it.isAlive) it.destroyForcibly() }
    }
  }

  @Test
  fun `under Allowed a thread starts one through the bridge, the reply names its id, and one note comes when its first turn ends`() = run(Level.ALLOWED, Level.ALLOWED) { f ->
    val a = f.thread("Alpha", PermissionMode.FULL_ACCESS)
    f.session(a).start(startLine("count", "Review the price feed"))
    val reply = f.reply(a, 1)
    val b = f.startedBy(a).single()
    assertEquals(j3.talk.startedReply("Review the price feed", b.id), reply.output)
    assertEquals(ToolStatus.DONE, reply.status)
    assertEquals(b.id, idIn(reply.output!!))
    // The new thread: of the starter's project, never in Full access, its title as asked.
    assertEquals(listOf(f.project, "Review the price feed", PermissionMode.SUPERVISED, "Alpha"), listOf(b.projectPath, b.title, b.permissionMode, b.startedBy!!.title))
    // Its first item is the starter's message, never the user's.
    f.until("B's first message") { f.items(b.id).isNotEmpty() }
    val first = f.items(b.id).first() as TranscriptItem.FromThread
    assertEquals(listOf(a, "Alpha", "count", false), listOf(first.fromThread, first.fromTitle, first.text, first.note))
    assertTrue(f.items(b.id).none { it is TranscriptItem.UserMessage })
    // In the starter, the step line of Allowed names the thread made.
    val line = f.cards(a).single()
    assertEquals(listOf("allowed", b.id, "Review the price feed", "count"), listOf(line.state, line.newThread, line.title, line.text))
    // B's first turn ends: one note in A, as j3's note, with the outcome.
    f.until("B's first turn over") { f.store.get(b.id)?.firstTurnNoted == true && !f.session(b.id).busy }
    assertEquals(TurnOutcome.DONE, f.store.get(b.id)!!.outcome)
    f.until("the note in A") { f.from(a).isNotEmpty() }
    f.idle(a)
    // Replay takes the note in silence, as the drawing's starter shows it: nothing of its own after the note.
    assertTrue(f.items(a).dropWhile { it !is TranscriptItem.FromThread }.drop(1).none { it is TranscriptItem.AgentMessage || it is TranscriptItem.ToolCall })
    val note = f.from(a).single()
    assertEquals(listOf(b.id, "Review the price feed", true), listOf(note.fromThread, note.fromTitle, note.note))
    assertEquals("Started thread \"Review the price feed\" (id ${b.id}) ended its first turn: finished. Read it with read_thread.", note.text)
    // A later turn of B gives no second note.
    f.session(b.id).send("count")
    f.idle(b.id)
    delay(300)
    assertEquals(1, f.from(a).size)
  }

  @Test
  fun `under Ask each time the card waits, Don't start makes nothing, and Start makes the thread`() = run(Level.ALLOWED, Level.ASK) { f ->
    assertEquals(listOf("Don't start", "Start"), listOf(j3.talk.DONT_START, j3.talk.START_BUTTON))
    val a = f.thread("Alpha")
    f.session(a).start(startLine("count", "Review the price feed"))
    f.until("the card in A") { f.cards(a).any { it.state == "asked" } }
    val denied = f.cards(a).single()
    assertEquals(listOf("Replay", "p · this folder", PermissionMode.SUPERVISED.name, "Review the price feed", "count"),
                 listOf(denied.agent, denied.place, denied.mode, denied.title, denied.text))
    delay(300)
    assertTrue(f.startedBy(a).isEmpty(), "nothing is made before the answer")
    f.talk.answerStart(a, denied.key, start = false)
    assertEquals(j3.talk.START_DENIED, f.reply(a, 1).output)
    f.idle(a)
    assertEquals("denied", f.cards(a).last { it.key == denied.key }.state)
    assertTrue(f.startedBy(a).isEmpty())
    // Asked again: Start makes it, and the agent reads the id.
    f.session(a).start(startLine("count", "Review the price feed"))
    f.until("the second card") { f.cards(a).count { it.state == "asked" } == 1 && f.cards(a).size == 2 }
    val card = f.cards(a).last()
    delay(300)
    assertTrue(f.startedBy(a).isEmpty())
    f.talk.answerStart(a, card.key, start = true)
    val reply = f.reply(a, 2).output!!
    val b = f.startedBy(a).single()
    assertEquals(j3.talk.startedReply("Review the price feed", b.id), reply)
    assertEquals(b.id, idIn(reply))
    val started = f.cards(a).last { it.key == card.key }
    assertEquals(listOf("started", b.id), listOf(started.state, started.newThread))
    f.until("B's first message") { f.items(b.id).isNotEmpty() }
    assertEquals(a, (f.items(b.id).first() as TranscriptItem.FromThread).fromThread)
    f.until("the note in A") { f.from(a).isNotEmpty() }
    f.session(a).stop()
    f.idle(a)
    assertEquals(j3.talk.noteText("Review the price feed", b.id, TurnOutcome.DONE, canRead = true), f.from(a).single().text)
  }

  @Test
  fun `under Off the session's tools have no start_thread, and a call of it is refused`() = run(Level.ALLOWED, Level.OFF) { f ->
    val a = f.thread("Alpha")
    f.session(a).send("talk: list_threads")
    val messaging = listOf(
      "list_threads", "send_message", "read_thread", "list_runs", "run_result", "turn_diff", "work_scope", "claim_work",
      "thread_context", "search_history",
    )
    assertEquals(messaging + "task_updates", listed(f.given[a]!!))
    f.session(a).send(startLine("count", "Review the price feed"))
    assertEquals(listOf(j3.talk.REFUSED_START_OFF, ToolStatus.FAILED), f.tools(a).last().let { listOf(it.output, it.status) })
    f.session(a).send(stopLine(a))
    assertEquals(j3.talk.REFUSED_START_OFF, f.tools(a).last().output)
    assertTrue(f.startedBy(a).isEmpty())
    assertTrue(f.cards(a).isEmpty())
    // On again: the next session lists the starting tools.
    f.startLevel.set(Level.ALLOWED)
    f.session(a).close()
    f.session(a).send("talk: list_threads")
    assertEquals(messaging + listOf("start_thread", "stop_thread", "list_started_threads", "task_updates"), listed(f.given[a]!!))
  }

  @Test
  fun `a parent can check a waiting child and then stop it with messaging off`() = run(Level.OFF, Level.ALLOWED) { f ->
    val a = f.thread("Alpha")
    f.session(a).start(startLine("two-asks", "Long work"))
    val id = idIn(f.reply(a, 1).output!!)
    f.idle(a)
    f.until("the child waits for approval") {
      f.store.get(id)?.state == ThreadState.WAITING && f.session(id).canStopRunningTurn
    }
    f.session(a).start("talk: list_started_threads")
    val report = Json.parseToJsonElement(f.reply(a, 2).output!!) as JsonObject
    val child = (report["threads"] as JsonArray).single() as JsonObject
    assertEquals(JsonPrimitive(id), child["id"])
    assertEquals(JsonPrimitive("waiting"), child["state"])
    assertEquals(JsonPrimitive(true), child["stoppable"])
    assertEquals(JsonPrimitive(false), report["read_thread"])
    assertEquals(JsonPrimitive(false), report["send_message"])
    f.idle(a)
    f.session(a).start(stopLine(id))
    assertEquals(j3.talk.stoppedReply("Long work"), f.reply(a, 3).output)
    f.until("the child stopped") { f.store.get(id)?.outcome == TurnOutcome.STOPPED && !f.session(id).canStopRunningTurn }
  }

  @Test
  fun `the starter stops the thread it started with the id of its reply, Stopped by stands in it, and a second stop finds it not running`() = run(Level.ALLOWED, Level.ALLOWED) { f ->
    // The started thread's turn asks for an approval that nobody answers: it runs, held, until the stop comes.
    val a = f.thread("Alpha")
    f.session(a).start(startLine("two-asks", "Long work"))
    val id = idIn(f.reply(a, 1).output!!)
    f.idle(a)
    val b = f.startedBy(a).single()
    assertEquals(b.id, id)
    f.until("B waits for its approval") {
      f.heard[id]?.isNotEmpty() == true && f.items(id).any { it is TranscriptItem.Permission && !it.resolved } &&
        f.store.get(id)?.let { it.state == ThreadState.WAITING && it.turnStartedAt != null } == true
    }
    // The second prompt carries the id read from the first reply.
    f.session(a).start(stopLine(id))
    assertEquals(j3.talk.stoppedReply("Long work"), f.reply(a, 2).output)
    f.until("B's turn over") { f.store.get(id)?.firstTurnNoted == true && !f.session(id).busy }
    assertEquals(TurnOutcome.STOPPED, f.store.get(id)!!.outcome)
    assertEquals(listOf(a to "Alpha"), f.items(id).filterIsInstance<TranscriptItem.StoppedBy>().map { it.byThread to it.byTitle })
    assertEquals(listOf(id to "Long work"), f.items(a).filterIsInstance<TranscriptItem.StartedStopped>().map { it.thread to it.title })
    f.until("the note in A") { f.from(a).isNotEmpty() }
    f.session(a).stop()
    f.idle(a)
    assertEquals(j3.talk.noteText("Long work", id, TurnOutcome.STOPPED, canRead = true), f.from(a).single().text)
    // Over now: a second stop finds nothing that runs, and nothing is deleted.
    f.session(a).start(stopLine(id))
    assertEquals(j3.talk.REFUSED_NOT_RUNNING, f.reply(a, 3).output)
    f.idle(a)
    assertNotNull(f.store.get(id))
    assertEquals(1, f.items(id).filterIsInstance<TranscriptItem.StoppedBy>().size)
  }

  @Test
  fun `a started thread's own start under Allowed shows a card, and nothing starts before the answer`() = run(Level.ALLOWED, Level.ALLOWED) { f ->
    val a = f.thread("Alpha")
    // The started thread's first message is itself a call: its agent asks to start one of its own.
    f.session(a).start(startLine(startLine("count", "Grand"), "Child"))
    val b = idIn(f.reply(a, 1).output!!)
    f.until("the card in B") { f.cards(b).any { it.state == "asked" } }
    val card = f.cards(b).single()
    assertEquals(listOf("Grand", "count", "Replay"), listOf(card.title, card.text, card.agent))
    delay(300)
    assertTrue(f.startedBy(b).isEmpty(), "nothing is made before the answer")
    assertTrue(f.store.list().none { it.title == "Grand" })
    // The starter of the chain has only its own step line; no card of B's.
    assertEquals(listOf("allowed"), f.cards(a).map { it.state })
    f.talk.answerStart(b, card.key, start = false)
    assertEquals(j3.talk.START_DENIED, f.reply(b, 1).output)
    f.until("B's first turn over") { f.store.get(b)?.firstTurnNoted == true && !f.session(b).busy }
    assertTrue(f.store.list().none { it.title == "Grand" })
    f.until("the note in A") { f.from(a).isNotEmpty() }
    f.session(a).stop()
    f.idle(a)
  }
}
