package j3.sessions

import j3.agents.AgentDefinition
import j3.agents.Message
import j3.agents.acp.ProcessAgentConnection
import j3.agents.agentTest
import j3.talk.answerQuestionSet
import j3.talk.dismissQuestionSet
import j3.talk.threadsWithStoredMessages
import j3.threads.AskedQuestion
import j3.threads.DurableKind
import j3.threads.DurableMessage
import j3.threads.DurableState
import j3.threads.QuestionAnswer
import j3.threads.QuestionSet
import j3.threads.QuestionSetReply
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.TurnOutcome
import j3.threads.scheduleDurableMessage
import j3.threads.showsContinueStrip
import j3.withTempHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** What j3 tells an agent by itself, through a real agent process: answers of the user, ends of waits and notes (#92). Another session on the same store is a new start of j3. */
class JsMessagesTest {
  /** What the agent got: [how] is `prompt` or `steer`. */
  private data class Got(val how: String, val text: String)

  private class App(val scope: CoroutineScope, val home: Path) {
    val store = ThreadStore()
    val id = store.create("$home", "fake", null, "New thread").id
    val log: Path = home.resolve("got.jsonl")
    val go: Path = home.resolve("go")
    @Volatile var steers = true
    @Volatile var starts = true
    val spoke = CopyOnWriteArrayList<String>()

    private val program = home.resolve("agent.py").also {
      Files.writeString(it, """
        import json, os, sys, threading, time
        log, go, steers = sys.argv[1], sys.argv[2], sys.argv[3] == "true"
        lock = threading.Lock()
        def out(x):
            with lock: print(json.dumps(x), flush=True)
        def note(how, params):
            text = "\n".join(p.get("text", "") for p in params.get("prompt", []))
            with open(log, "a") as f: f.write(json.dumps({"how": how, "text": text}) + "\n")
            return text
        cancelled = threading.Event()
        def end(mid, sid, text):
            why = "end_turn"
            if "hold" in text:
                while not os.path.exists(go):
                    if cancelled.is_set():
                        why = "cancelled"
                        break
                    time.sleep(0.01)
            if "limit " in text and "the conversation so far" not in text:
                info = {"status": "rejected", "rateLimitType": "five_hour", "resetsAt": int(text.split("limit ")[1].split()[0]), "utilization": 1.0}
                out({"jsonrpc": "2.0", "method": "session/update", "params": {"sessionId": sid, "update": {"sessionUpdate": "usage_update", "used": 1, "size": 10, "_meta": {"_claude/rateLimit": info}}}})
                out({"jsonrpc": "2.0", "id": mid, "result": {"stopReason": "refusal"}})
                return
            if "breaks" in text:
                out({"jsonrpc": "2.0", "id": mid, "error": {"code": -32603, "message": "broken"}})
                return
            if why == "end_turn":
                out({"jsonrpc": "2.0", "method": "session/update", "params": {"sessionId": sid, "update": {"sessionUpdate": "agent_message_chunk", "content": {"type": "text", "text": "done"}}}})
            out({"jsonrpc": "2.0", "id": mid, "result": {"stopReason": why}})
        for line in sys.stdin:
            m = json.loads(line)
            mid, method, p = m.get("id"), m.get("method"), m.get("params") or {}
            if method == "initialize":
                out({"jsonrpc": "2.0", "id": mid, "result": {"protocolVersion": 1, "agentCapabilities": {"_meta": {"steering": {"supported": steers}}}}})
            elif method == "session/new":
                out({"jsonrpc": "2.0", "id": mid, "result": {"sessionId": "s", "modes": {"currentModeId": "default", "availableModes": [{"id": "default", "name": "Default"}]}}})
            elif method == "session/prompt":
                cancelled.clear()
                text = note("prompt", p)
                threading.Thread(target=end, args=(mid, p.get("sessionId"), text), daemon=True).start()
            elif method == "_session/steering":
                note("steer", p)
                out({"jsonrpc": "2.0", "id": mid, "result": {"outcome": "injected"}})
            elif method == "session/cancel":
                cancelled.set()
            elif mid is not None:
                out({"jsonrpc": "2.0", "id": mid, "result": {}})
      """.trimIndent() + "\n")
    }

    private val agents = java.util.concurrent.ConcurrentHashMap<String, AgentDefinition>()
    fun agent(id: String): AgentDefinition = agents.computeIfAbsent(id) { define(it) }
    private fun define(id: String) = AgentDefinition(id, id, modeIds = mapOf(j3.permissions.PermissionMode.SUPERVISED to "default")) { s ->
      if (!starts) error("no program")
      ProcessAgentConnection(s, System.getenv()) { _, _ -> listOf("/usr/bin/python3", "$program", "$log", "$go", "$steers") }
    }

    fun session(): ThreadSession = ThreadSession(id, store, agent("fake"), scope, currentAgent = { agent(it) }, claudeConfig = { home.resolve("none") }, talk = object : j3.talk.TalkLink by j3.talk.TalkLink.NONE {
      override fun userSpoke(threadId: String) { spoke += threadId }
    })

    fun got(): List<Got> = if (!Files.exists(log)) emptyList()
      else Files.readAllLines(log).map { line -> Json.parseToJsonElement(line).jsonObject.let { Got(it.getValue("how").jsonPrimitive.content, it.getValue("text").jsonPrimitive.content) } }
    fun thread() = store.get(id)!!
    fun items() = store.transcript(id)
    fun state(message: String) = thread().durableMessages.single { it.id == message }.state

    suspend fun await(what: String, done: () -> Boolean) {
      withTimeoutOrNull(10_000) { while (!done()) delay(5) }
      check(done()) { "$what: ${got()} ${thread().durableMessages}" }
    }
    suspend fun idle(session: ThreadSession) = await("idle") { !session.busy }
    /** Time for a message that must not come. */
    suspend fun quiet(count: Int) { delay(300); assertEquals(count, got().size, "${got()}") }

    fun wait(n: Int) = DurableMessage("wait-$n", "[j3: wait $n]\nrelease.yml passed", DurableKind.AUTO_CONTINUATION, createdAt = n.toLong())
    fun store(message: DurableMessage) = store.update(id) { scheduleDurableMessage(it, message).thread }

    val set = QuestionSet("q", listOf(AskedQuestion("q1", "Which layout?", listOf("A", "B")), AskedQuestion("q2", "Where does it go?")), askedAt = 1)
    fun asks() = store.append(id, TranscriptItem.Notice("qset-q", "2 questions", isError = false, questionSet = set))
  }

  private fun app(body: suspend App.() -> Unit) = withTempHome { home -> agentTest { scope -> App(scope, home.toRealPath()).body() } }

  @Test
  fun `what was stored and not delivered goes out when the thread has a session again, once`() = app {
    asks()
    assertTrue(answerQuestionSet(store, id, set, listOf(QuestionAnswer("q1", "B")), 2))
    assertEquals(DurableState.WAITING, state("qans-q"))
    val session = session()
    session.deliverStored()
    await("the answers") { got().size == 1 }
    idle(session)
    assertEquals(DurableState.HANDED_OVER, state("qans-q"))
    val text = got().single().text
    // With the question beside each, and said to be j3's.
    for (part in listOf("Which layout?", "The user answered: B", "Where does it go?", "The user did not answer.", "id qans-q")) assertTrue(part in text, text)
    assertFalse("delivered again" in text, text)
    session().deliverStored()
    session.deliverStored()
    quiet(1)
  }

  @Test
  fun `answers that were saved when j3 ended, before their message was, go out at the next start`() = app {
    asks()
    // The reply stands in the conversation, and nothing else.
    store.update(id) { j3.threads.announceDurable(it, "qans-q", 2) }
    store.append(id, TranscriptItem.Notice("qset-reply-q", "2 questions · your answers", isError = false, questionSetReply = QuestionSetReply("q", listOf(QuestionAnswer("q1", "A")), 2)))
    assertEquals(listOf(id), threadsWithStoredMessages(store))
    session().deliverStored()
    await("the answers") { got().size == 1 }
    assertTrue("The user answered: A" in got().single().text)
    await("noted") { state("qans-q") == DurableState.HANDED_OVER }
    assertEquals(emptyList<String>(), threadsWithStoredMessages(store))
  }

  @Test
  fun `answers that were never saved leave nothing behind`() = app {
    asks()
    store.update(id) { j3.threads.announceDurable(it, "qans-q", 2) }
    session().deliverStored()
    quiet(0)
    assertTrue(thread().durableMessages.isEmpty())
  }

  @Test
  fun `one that went when j3 ended before it was noted goes again, and says so with the same id`() = app {
    store(wait(1))
    store.update(id) { thread -> thread.copy(durableMessages = thread.durableMessages.map { it.copy(tries = 1) }) }
    session().deliverStored()
    await("the message") { got().size == 1 }
    val first = got().single().text.lineSequence().first()
    assertTrue("wait-1" in first && "delivered again" in first, first)
  }

  @Test
  fun `what j3 tells stays out of the user's words, in the chat, in the title and for the suggestion`() = app {
    asks()
    assertTrue(dismissQuestionSet(store, id, set, 2))
    val session = session()
    session.submit(Message("Round the totals", typed = "Round the totals"))
    await("the message") { got().size == 1 }
    idle(session)
    assertEquals("Round the totals", items().filterIsInstance<TranscriptItem.UserMessage>().single().text)
    assertEquals("Round the totals", thread().title)
    assertEquals("Round the totals", thread().firstPrompt)
    val text = got().single().text
    assertTrue(text.indexOf("You dismissed 2 questions.") in 0 until text.indexOf("Round the totals"), text)
    assertEquals(DurableState.HANDED_OVER, state("qdismiss-q"))
    session.submit(Message("Again"))
    await("the next") { got().size == 2 }
    assertFalse("dismissed" in got()[1].text)
  }

  @Test
  fun `a command of the agent goes alone, and the note with the message after it`() = app {
    asks()
    dismissQuestionSet(store, id, set, 2)
    val session = session()
    session.submit(Message("/compact"))
    await("the command") { got().size == 1 }
    idle(session)
    assertEquals("/compact", got().single().text)
    session.submit(Message("Go on"))
    await("the next") { got().size == 2 }
    assertTrue("You dismissed 2 questions." in got()[1].text)
  }

  @Test
  fun `a note goes into the running turn with a message that the user steers`() = app {
    asks()
    val session = session()
    session.submit(Message("hold it"))
    await("it runs") { got().size == 1 && session.canSteer.value }
    dismissQuestionSet(store, id, set, 2)
    session.steer(Message("Look at the tests")).join()
    await("steered") { got().size == 2 }
    assertTrue(got()[1].how == "steer" && "You dismissed 2 questions." in got()[1].text && "Look at the tests" in got()[1].text, "${got()}")
    assertEquals("Look at the tests", items().filterIsInstance<TranscriptItem.UserMessage>().last().text)
    assertEquals(DurableState.HANDED_OVER, state("qdismiss-q"))
    Files.writeString(go, "")
  }

  @Test
  fun `answers go into the running turn at once, and the end of a wait does too and is no turn without the user`() = app {
    val session = session()
    session.submit(Message("hold it"))
    await("it runs") { got().size == 1 && session.canSteer.value }
    asks()
    answerQuestionSet(store, id, set, listOf(QuestionAnswer("q1", "B")), 2)
    session.drainDurableMessages()
    await("the answers") { got().size == 2 }
    store(wait(1))
    session.drainDurableMessages()
    await("the wait") { got().size == 3 }
    assertEquals(listOf("prompt", "steer", "steer"), got().map { it.how })
    assertEquals(0, thread().autoContinueCount)
    Files.writeString(go, "")
    idle(session)
    quiet(3)
  }

  @Test
  fun `an agent that cannot be steered gets it after the turn`() = app {
    steers = false
    val session = session()
    session.submit(Message("hold it"))
    await("it runs") { got().size == 1 }
    store(wait(1))
    session.drainDurableMessages()
    quiet(1)
    Files.writeString(go, "")
    await("after the turn") { got().size == 2 }
    assertEquals("prompt", got()[1].how)
    idle(session)
    assertEquals(DurableState.HANDED_OVER, state("wait-1"))
  }

  @Test
  fun `what ends after the last turn without the user waits for Continue, which gives all that waits as one message`() = app {
    val session = session()
    store.update(id) { it.copy(autoContinueCount = j3.threads.AUTO_CONTINUE_LIMIT - 1) }
    store(wait(3))
    session.drainDurableMessages()
    await("the last turn") { got().size == 1 }
    idle(session)
    for (n in 4..5) store(wait(n))
    session.drainDurableMessages()
    quiet(1)
    assertTrue(showsContinueStrip(thread()))
    assertEquals(j3.threads.AUTO_CONTINUE_LIMIT, thread().autoContinueCount)
    assertTrue(session.continueFromHold())
    await("the rest") { got().size == 2 }
    idle(session)
    assertTrue("wait-4" in got()[1].text && "wait-5" in got()[1].text)
    assertFalse(showsContinueStrip(thread()))
    assertEquals(0, thread().autoContinueCount)
  }

  @Test
  fun `after a Stop the end of a wait starts nothing, and a message of the user lets it go`() = app {
    val session = session()
    session.submit(Message("hold it"))
    await("it runs") { got().size == 1 }
    session.stop()
    idle(session)
    assertEquals(TurnOutcome.STOPPED, thread().outcome)
    store(wait(1))
    session.drainDurableMessages()
    quiet(1)
    assertTrue(showsContinueStrip(thread()) && thread().stopHeld)
    // Also after a new start of j3.
    session().deliverStored()
    quiet(1)
    session.submit(Message("Go on"))
    await("both") { got().size == 3 }
    assertEquals("Go on", got()[1].text)
    assertFalse(showsContinueStrip(thread()) || thread().stopHeld)
  }

  @Test
  fun `what waits in the queue when the user presses Stop is held for Continue, too`() = app {
    steers = false
    val session = session()
    session.submit(Message("hold it"))
    await("it runs") { got().size == 1 }
    store(wait(1))
    session.drainDurableMessages()
    await("it is in the queue") { session.queued.value.size == 1 }
    session.stop()
    idle(session)
    quiet(1)
    assertTrue(session.queued.value.isEmpty() && showsContinueStrip(thread()))
    assertTrue(session.continueFromHold())
    await("it goes") { got().size == 2 }
  }

  @Test
  fun `answers after a Stop start a turn, and free no message that the Stop holds back`() = app {
    steers = false
    val session = session()
    session.submit(Message("hold it"))
    await("it runs") { got().size == 1 }
    session.submit(Message("behind it"))
    session.stop()
    idle(session)
    asks()
    answerQuestionSet(store, id, set, listOf(QuestionAnswer("q1", "B")), 2)
    session.drainDurableMessages()
    await("the answers") { got().size == 2 }
    idle(session)
    quiet(2)
    assertEquals(listOf("behind it"), session.queued.value.map { it.text })
  }

  @Test
  fun `a message of another thread, of the user and of j3 keep their order`() = app {
    steers = false
    val session = session()
    session.submit(Message("hold it"))
    await("it runs") { got().size == 1 }
    val from = j3.talk.ThreadFacts("other", "Tidy routes", "Codex", "$home", ThreadState.IDLE, null, false)
    session.deliverFromThread(from, "thread-words", {})
    store(wait(1))
    session.drainDurableMessages()
    session.submit(Message("user-words"))
    Files.writeString(go, "")
    await("all") { got().size == 2 }
    idle(session)
    val words = listOf("thread-words", "[j3: wait 1]", "user-words")
    val text = got().last().text
    assertTrue(words.all { it in text }, text)
    assertEquals(words, words.sortedBy { text.indexOf(it) })
  }

  @Test
  fun `j3's own message is not the user's - no word for a pause between threads, no title and no message of a thread`() = app {
    store(wait(1))
    val session = session()
    session.deliverStored()
    await("the message") { got().size == 1 }
    idle(session)
    assertTrue(spoke.isEmpty(), "$spoke")
    val item = items().first { j3.ui.chat.startsTurn(it) } as TranscriptItem.FromThread
    assertTrue(item.j3 && item.text == "[j3: wait 1]\nrelease.yml passed", "$item")
    assertNull(thread().firstPrompt)
    assertEquals("New thread", thread().title)
    session.submit(Message("Mine"))
    await("mine") { got().size == 2 }
    assertEquals(listOf(id), spoke.distinct())
  }

  @Test
  fun `an agent that does not start leaves the message where it was, and the next start of j3 delivers it`() = app {
    starts = false
    store(wait(1))
    val session = session()
    session.deliverStored()
    await("it is in the queue") { session.queued.value.size == 1 && !session.busy }
    assertEquals(DurableState.WAITING, state("wait-1"))
    assertEquals(0, thread().autoContinueCount)
    starts = true
    session().deliverStored()
    await("the message") { got().size == 1 }
    assertFalse("delivered again" in got().single().text)
  }

  @Test
  fun `after a change of agent the answers wait for the user's first message and then go to the new one`() = app {
    val session = session()
    session.submit(Message("hello"))
    await("it answered") { got().size == 1 }
    idle(session)
    asks()
    val other = agent("other")
    assertEquals(SwitchResult.Done, session.switchAgent(other, session.switchSeen(other)!!))
    answerQuestionSet(store, id, set, listOf(QuestionAnswer("q1", "B")), 2)
    session.drainDurableMessages()
    quiet(1)
    assertEquals(DurableState.WAITING, state("qans-q"))
    session.submit(Message("Go on"))
    await("both") { got().size == 3 }
    assertTrue("Go on" in got()[1].text)
    assertTrue("Which layout?" in got()[2].text && "The user answered: B" in got()[2].text)
  }

  @Test
  fun `a settled thread gets nothing, also not when it is opened again`() = app {
    store(wait(1))
    store.update(id) { it.copy(state = ThreadState.SETTLED) }
    session().deliverStored()
    quiet(0)
    store.update(id) { it.copy(state = ThreadState.IDLE) }
    session().deliverStored()
    quiet(0)
  }

  // Codex on e4e42a95e2d4.

  @Test
  fun `answers free nothing that a Stop holds for Continue, and begin the count anew`() = app {
    val session = session()
    session.submit(Message("hold it"))
    await("it runs") { got().size == 1 }
    session.stop()
    idle(session)
    store(wait(1))
    store.update(id) { it.copy(autoContinueCount = 3) }
    asks()
    answerQuestionSet(store, id, set, listOf(QuestionAnswer("q1", "B")), 2)
    assertEquals(0, thread().autoContinueCount)
    session.drainDurableMessages()
    await("the answers") { got().size == 2 }
    idle(session)
    quiet(2)
    assertTrue("The user answered: B" in got()[1].text && "wait-1" !in got()[1].text)
    assertTrue(showsContinueStrip(thread()) && thread().stopHeld)
  }

  @Test
  fun `two messages of j3 go one after the other, before what a Stop holds in the queue`() = app {
    steers = false
    val session = session()
    session.submit(Message("hold it"))
    await("it runs") { got().size == 1 }
    session.submit(Message("behind it"))
    session.stop()
    idle(session)
    fun answer(n: Int) = DurableMessage("qans-$n", "answer $n hold", DurableKind.USER_PRESSED, createdAt = n.toLong())
    store(answer(1))
    session.drainDurableMessages()
    await("the first") { got().size == 2 }
    store(answer(2))
    session.drainDurableMessages()
    await("the second waits in the queue") { session.queued.value.size == 2 }
    Files.writeString(go, "")
    await("the second") { got().size == 3 }
    idle(session)
    quiet(3)
    assertEquals(listOf("behind it"), session.queued.value.map { it.text })
    assertEquals(DurableState.HANDED_OVER, state("qans-2"))
  }

  @Test
  fun `a rewind that takes a wait away leaves Continue for the answers that a Stop holds`() = app {
    store(DurableMessage("qans-1", "answer", DurableKind.USER_PRESSED))
    store(wait(1).copy(sourceKey = "t2-u"))
    store.update(id) { j3.threads.holdDurableAfterStop(it) }
    store.update(id) { j3.threads.dropRewoundDurableMessages(it, setOf("t2-u")) }
    assertTrue(showsContinueStrip(thread()))
  }

  @Test
  fun `a dismissal that was saved when j3 ended goes with the next message after a start`() = app {
    asks()
    store.update(id) { j3.threads.announceDurable(it, "qdismiss-q", 2) }
    store.append(id, TranscriptItem.Notice("qset-reply-q", "You dismissed 2 questions.", isError = false, questionSetReply = QuestionSetReply("q", emptyList(), 2, dismissed = true)))
    assertEquals(listOf(id), threadsWithStoredMessages(store))
    val session = session()
    session.deliverStored()
    session.submit(Message("Go on"))
    await("the message") { got().size == 1 }
    assertTrue("You dismissed 2 questions." in got().single().text)
  }

  @Test
  fun `answers that are found after a start count as the user's act`() = app {
    asks()
    store.update(id) { j3.threads.announceDurable(it, "qans-q", 2).copy(autoContinueCount = 3) }
    store.append(id, TranscriptItem.Notice("qset-reply-q", "2 questions · your answers", isError = false, questionSetReply = QuestionSetReply("q", listOf(QuestionAnswer("q1", "A")), 2)))
    session().deliverStored()
    await("the answers") { got().size == 1 }
    assertEquals(0, thread().autoContinueCount)
  }

  @Test
  fun `a message that j3 sends by itself at the reset of a limit is no act of the user`() = app {
    store.update(id) { it.copy(autoContinueCount = j3.threads.AUTO_CONTINUE_LIMIT) }
    store(wait(1))
    assertTrue(showsContinueStrip(thread()))
    val session = session()
    assertTrue(session.submitIfIdle("Continue"))
    await("it went") { got().size == 1 }
    idle(session)
    quiet(1)
    assertTrue(showsContinueStrip(thread()))
    assertEquals(j3.threads.AUTO_CONTINUE_LIMIT, thread().autoContinueCount)
  }

  @Test
  fun `many looks at once send each message once`() = app {
    val session = session()
    for (n in 1..3) store(DurableMessage("qans-$n", "answer $n", DurableKind.USER_PRESSED, createdAt = n.toLong()))
    val threads = List(12) { Thread { repeat(200) { session.drainDurableMessages() } }.apply { start() } }
    await("all") { got().size >= 3 }
    threads.forEach { it.join() }
    idle(session)
    quiet(3)
    assertEquals(listOf(1, 2, 3), got().map { each -> (1..3).single { "id qans-$it" in each.text } })
  }

  // Codex on d5d3d6109f26 and e2116001be64.

  @Test
  fun `a dismissal goes with one of many messages that are steered at once`() = app {
    val session = session()
    session.submit(Message("hold it"))
    await("it runs") { got().size == 1 && session.canSteer.value }
    for (n in 1..20) store(DurableMessage("qdismiss-$n", "You dismissed question <$n>.", DurableKind.PASSIVE_NOTE, createdAt = n.toLong()))
    val gate = java.util.concurrent.CountDownLatch(1)
    session.steerPicked = { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { gate.await() } }
    repeat(12) { session.steer(Message("more $it")) }
    delay(100)
    gate.countDown()
    await("all") { got().size == 13 }
    for (n in 1..20) assertEquals(1, got().count { "<$n>" in it.text }, "note $n")
    Files.writeString(go, "")
    idle(session)
  }

  @Test
  fun `behind a turn that failed the next answer waits in the queue, on show, and goes after the user's next message`() = app {
    steers = false
    val session = session()
    for (n in 1..2) store(DurableMessage("qans-$n", if (n == 1) "answer 1 hold breaks" else "answer 2", DurableKind.USER_PRESSED, createdAt = n.toLong()))
    session.drainDurableMessages()
    await("the second is in the queue") { got().size == 1 && session.queued.value.size == 1 }
    Files.writeString(go, "")
    idle(session)
    assertEquals(TurnOutcome.FAILED, thread().outcome)
    quiet(1)
    assertEquals(listOf("answer 2"), session.queued.value.map { it.text })
    session.submit(Message("Go on"))
    await("both") { got().size == 3 }
    assertTrue("Go on" in got()[1].text && "answer 2" in got()[2].text)
  }

  @Test
  fun `Continue while a message still comes back from the agent of a stopped turn lets it go`() = app {
    val session = session()
    session.submit(Message("hold it"))
    await("it runs") { got().size == 1 && session.canSteer.value }
    val taken = java.util.concurrent.CountDownLatch(1)
    val on = java.util.concurrent.CountDownLatch(1)
    session.heldStep = { if (it == ThreadSession.HeldStep.TAKEN) { taken.countDown(); kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { on.await() } } }
    store(DurableMessage("qans-1", "answer 1", DurableKind.USER_PRESSED))
    session.drainDurableMessages()
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { taken.await() }
    session.stop()
    await("the Stop holds it") { thread().stopHeld }
    session.continueFromHold()
    on.countDown()
    await("it goes") { got().size == 2 }
    assertTrue("answer 1" in got()[1].text)
    idle(session)
    assertFalse(showsContinueStrip(thread()) || thread().stopHeld)
  }

  @Test
  fun `a message that a Stop held in the last moment does not start its turn`() = app {
    steers = false
    val session = session()
    session.submit(Message("hold it"))
    await("it runs") { got().size == 1 }
    store(wait(1))
    session.drainDurableMessages()
    await("it is in the queue") { session.queued.value.size == 1 }
    session.betweenTurns = { store.update(id) { j3.threads.holdDurableAfterStop(it) } }
    Files.writeString(go, "")
    idle(session)
    quiet(1)
    assertEquals(DurableState.WAITING, state("wait-1"))
    assertTrue(showsContinueStrip(thread()))
    assertEquals(TurnOutcome.DONE, thread().outcome)
    session.betweenTurns = null
    assertTrue(session.continueFromHold())
    await("it goes") { got().size == 2 }
    assertTrue("release.yml passed" in got()[1].text)
  }

  @Test
  fun `a message of the user that never went frees nothing that a Stop holds`() = app {
    val first = session()
    first.submit(Message("hold it"))
    await("it runs") { got().size == 1 }
    first.stop()
    idle(first)
    store(wait(1))
    store.update(id) { it.copy(autoContinueCount = 2) }
    starts = false
    val session = session()
    session.submit(Message("Go on"))
    idle(session)
    quiet(1)
    assertTrue(showsContinueStrip(thread()) && thread().stopHeld, "${thread()}")
    assertEquals(2, thread().autoContinueCount)
  }

  @Test
  fun `while a limit holds the thread nothing of j3's goes, and after its reset it does`() = app {
    val session = session()
    val reset = System.currentTimeMillis() / 1000 + 2
    store.update(id) { it.copy(outcome = TurnOutcome.LIMITED, limitedUntil = reset) }
    store(wait(1))
    session.drainDurableMessages()
    quiet(0)
    await("after the reset") { got().size == 1 }
    assertTrue(System.currentTimeMillis() / 1000 >= reset)
  }

  @Test
  fun `a thread that is settled keeps nothing that waits - no wait, no message, no question`() = app {
    steers = false
    val session = session()
    session.submit(Message("hold breaks"))
    await("it runs") { got().size == 1 }
    store(wait(1))
    session.drainDurableMessages()
    await("it is in the queue") { session.queued.value.size == 1 }
    Files.writeString(go, "")
    idle(session)
    asks()
    store.update(id) { it.copy(waits = listOf(j3.talk.ThreadWait("w", j3.talk.WaitKind.RUN, "7", "acme/shop", "1", 0, 60_000))) }
    j3.ui.settleInStore(store, id, settle = true)
    session.dropOwnThatEnded()
    assertTrue(session.queued.value.isEmpty())
    assertEquals(j3.talk.WaitOutcome.STOPPED, thread().waits.single().outcome)
    assertTrue(thread().durableMessages.none { it.state == DurableState.WAITING })
    j3.ui.settleInStore(store, id, settle = false)
    assertNull(j3.talk.openQuestionSet(items(), thread().questionsEndedAt))
    session.submit(Message("Again"))
    await("only the user's") { got().size == 2 }
    idle(session)
    quiet(2)
  }

  @Test
  fun `taking a message of j3 out of the queue writes no file on the thread that asks`() = app {
    steers = false
    val session = session()
    session.submit(Message("hold it"))
    await("it runs") { got().size == 1 }
    store(wait(1))
    session.drainDurableMessages()
    await("it is in the queue") { session.queued.value.size == 1 }
    // The disk is slow: another write holds the store.
    val holds = java.util.concurrent.CountDownLatch(1)
    val slow = java.util.concurrent.CountDownLatch(1)
    val other = Thread { store.update(id) { holds.countDown(); slow.await(3, java.util.concurrent.TimeUnit.SECONDS); it } }.apply { start() }
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { holds.await() }
    val from = System.nanoTime()
    assertTrue(session.removeQueued(session.queued.value.single().id))
    assertTrue(System.nanoTime() - from < 1_000_000_000, "it waited for the disk")
    slow.countDown()
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { other.join() }
    await("noted") { state("wait-1") == DurableState.HANDED_OVER }
    Files.writeString(go, "")
    idle(session)
    quiet(1)
  }

  @Test
  fun `another answer after a rewind reaches the agent, and one to a question that a rewind took away does not`() = app {
    val session = session()
    asks()
    session.send("Something else")
    assertTrue(answerQuestionSet(store, id, set, listOf(QuestionAnswer("q1", "A")), 2))
    session.drainDurableMessages()
    await("the first answers") { got().size == 2 }
    idle(session)
    val from = items().last { it is TranscriptItem.UserMessage }.key
    store.append(id, TranscriptItem.Cut("cut-1", from, 3))
    assertEquals(set, j3.talk.openQuestionSet(items()))
    assertTrue(answerQuestionSet(store, id, set, listOf(QuestionAnswer("q1", "B")), 4))
    assertNull(j3.talk.openQuestionSet(items()))
    session.drainDurableMessages()
    await("the other answers") { got().size == 3 }
    assertTrue("The user answered: B" in got()[2].text)
    idle(session)
    // Now the question itself is gone.
    store.append(id, TranscriptItem.Cut("cut-2", "qset-q", 5))
    assertFalse(answerQuestionSet(store, id, set, listOf(QuestionAnswer("q1", "A")), 6))
    assertFalse(dismissQuestionSet(store, id, set, 6))
    session.drainDurableMessages()
    quiet(3)
    assertTrue(thread().durableMessages.none { it.state != DurableState.HANDED_OVER })
  }

  @Test
  fun `what j3 notes of its messages is no update of the thread, only their turn is`() = app {
    asks()
    var at = thread().updatedAt
    fun still(step: String) = assertEquals(at, thread().updatedAt, step)
    assertTrue(dismissQuestionSet(store, id, set, 2))
    still("a dismissal")
    store.update(id) { j3.threads.holdDurableAfterStop(scheduleDurableMessage(it, wait(1)).thread) }
    at = thread().updatedAt
    val session = session()
    session.deliverStored()
    still("a start of j3")
    delay(20)
    assertTrue(session.continueFromHold())
    await("it went") { got().size == 1 }
    idle(session)
    // The update is the end of the turn: what is noted of the message comes with it or before.
    val ended = thread().updatedAt
    assertTrue(ended > at)
    session.drainDurableMessages()
    delay(100)
    assertEquals(ended, thread().updatedAt)
    assertTrue(thread().durableMessages.all { it.state == DurableState.HANDED_OVER })
  }

  // Codex on 4079542519e5..fcc386bada18.

  @Test
  fun `an answer that went away with a settled thread does not come back at a start`() = app {
    asks()
    assertTrue(answerQuestionSet(store, id, set, listOf(QuestionAnswer("q1", "A")), 2))
    j3.ui.settleInStore(store, id, settle = true)
    j3.ui.settleInStore(store, id, settle = false)
    store(wait(1))
    session().deliverStored()
    await("the wait") { got().size == 1 }
    quiet(1)
    assertTrue("release.yml" in got().single().text && "Which layout?" !in got().single().text)
  }

  @Test
  fun `an answer that is given while a rewind goes on is hidden by it, and does not reach the agent`() = app {
    val session = session()
    session.send("First")
    session.send("Second")
    asks()
    var answered: Boolean? = null
    // The rewind ends the session of the agent before it writes its cut.
    store.onThread = { _, _ -> if (answered == null) { answered = false; answered = answerQuestionSet(store, id, set, listOf(QuestionAnswer("q1", "A")), 2) } }
    val from = items().last { it is TranscriptItem.UserMessage }.key
    assertEquals("Second", session.rewind(from, restoreFiles = false))
    store.onThread = null
    assertEquals(true, answered)
    assertTrue(thread().durableMessages.none { it.state == DurableState.WAITING }, "${thread().durableMessages}")
    session.drainDurableMessages()
    quiet(2)
  }

  @Test
  fun `a Stop is saved together with what it holds back`() = app {
    steers = false
    val session = session()
    session.submit(Message("hold it"))
    await("it runs") { got().size == 1 }
    store(wait(1))
    session.drainDurableMessages()
    await("it is in the queue") { session.queued.value.size == 1 }
    val saved = CopyOnWriteArrayList<Boolean>()
    store.onThread = { _, now -> if (now.outcome == TurnOutcome.STOPPED) saved += now.durableMessages.single().held && now.stopHeld }
    session.stop()
    idle(session)
    store.onThread = null
    assertEquals(true, saved.first(), "$saved")
  }

  @Test
  fun `a message that was taken out of the queue stays out when j3 ends at once`() = app {
    steers = false
    val session = session()
    session.submit(Message("hold it"))
    await("it runs") { got().size == 1 }
    store(wait(1))
    session.drainDurableMessages()
    await("it is in the queue") { session.queued.value.size == 1 }
    // The app ends its coroutines before they run.
    session.writesLater = false
    assertTrue(session.removeQueued(session.queued.value.single().id))
    assertEquals(DurableState.WAITING, state("wait-1"))
    session.close()
    assertEquals(DurableState.HANDED_OVER, ThreadStore().get(id)!!.durableMessages.single().state)
  }

  @Test
  fun `what waits when a turn meets a limit goes at the reset`() = app {
    steers = false
    val session = session()
    val reset = System.currentTimeMillis() / 1000 + 3
    session.submit(Message("hold limit $reset"))
    await("it runs") { got().size == 1 }
    store(wait(1))
    session.drainDurableMessages()
    await("it is in the queue") { session.queued.value.size == 1 }
    Files.writeString(go, "")
    idle(session)
    assertEquals(TurnOutcome.LIMITED to reset, thread().outcome to thread().limitedUntil)
    quiet(1)
    await("after the reset") { got().size == 2 }
    assertTrue(System.currentTimeMillis() / 1000 >= reset)
    assertTrue("release.yml passed" in got()[1].text)
  }

  @Test
  fun `a limit that is over before its turn has ended holds nothing back`() = app {
    steers = false
    val session = session()
    session.submit(Message("hold limit ${System.currentTimeMillis() / 1000}"))
    await("it runs") { got().size == 1 }
    store(wait(1))
    session.drainDurableMessages()
    await("it is in the queue") { session.queued.value.size == 1 }
    delay(1_100)
    Files.writeString(go, "")
    await("it goes") { got().size == 2 }
    assertTrue("release.yml passed" in got()[1].text)
  }
}
