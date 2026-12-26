package j3.agents.acp

import j3.agents.AgentConnection
import j3.agents.AgentEvent
import j3.agents.Message
import j3.agents.SteerOutcome
import j3.agents.agentTest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Antigravity takes a message into its running turn as a second prompt, and answers the first one as it takes it (#120). Over a real pipe. */
class AcpSecondPromptTest {
  @TempDir lateinit var folder: Path

  /**
   * An agent that does what its prompts say. The words of a prompt are what happens when it comes:
   * `end N` answers the prompt number N with `end_turn`, `cancelled N` with `cancelled`, `refuse N` with an error, `say X` says X, `exit` ends the
   * process, `wait` goes on when the test made the file `go`. `stop:` begins what happens at the next cancel. The prompts are numbered from 1.
   */
  private val agent = """
    import json, os, sys, threading, time
    name, version, folder = sys.argv[1:4]
    lock = threading.Lock()
    prompts, at_stop = [], []
    def out(x):
        with lock: print(json.dumps(dict({"jsonrpc": "2.0"}, **x)), flush=True)
    def do(steps):
        for step in steps:
            word, _, rest = step.strip().partition(" ")
            if word == "end": out({"id": prompts[int(rest) - 1], "result": {"stopReason": "end_turn"}})
            elif word == "cancelled": out({"id": prompts[int(rest) - 1], "result": {"stopReason": "cancelled"}})
            elif word == "refuse": out({"id": prompts[int(rest) - 1], "error": {"code": -32603, "message": "no"}})
            elif word == "say": out({"method": "session/update", "params": {"sessionId": "s", "update": {"sessionUpdate": "agent_message_chunk", "content": {"type": "text", "text": rest}}}})
            elif word == "exit": os._exit(3)
            elif word == "wait":
                while not os.path.exists(folder + "/go"): time.sleep(0.005)
    for line in sys.stdin:
        with open(folder + "/got.jsonl", "a") as f: f.write(line)
        m = json.loads(line)
        mid, method, p = m.get("id"), m.get("method"), m.get("params") or {}
        if method == "initialize":
            out({"id": mid, "result": {"protocolVersion": 1, "agentCapabilities": {}, "agentInfo": {"name": name, "version": version}}})
        elif method == "session/new": out({"id": mid, "result": {"sessionId": "s"}})
        elif method == "session/prompt":
            prompts.append(mid)
            now, _, later = p["prompt"][0]["text"].partition("stop:")
            if later: at_stop = later.split(";")
            threading.Thread(target=do, args=(now.split(";"),), daemon=True).start()
        elif method == "session/cancel": do(at_stop)
  """.trimIndent()

  /** Plays the lines of a trial: it waits where the client spoke, and gives the ids of this client. */
  private val player = """
    import json, sys
    ids = {}
    for line in open(sys.argv[1]):
        step = json.loads(line)
        m = step["m"]
        if step["d"] == ">":
            got = json.loads(sys.stdin.readline())
            assert got.get("method") == m.get("method"), (got, m)
            if "method" in m and "id" in m: ids[m["id"]] = got["id"]
        else:
            if "method" not in m: m["id"] = ids[m["id"]]
            print(json.dumps(m), flush=True)
    sys.stdin.read()
  """.trimIndent()

  private fun python(program: String, vararg arguments: String): List<String> {
    val file = Files.writeString(folder.resolve("agent.py"), program)
    return listOf("/usr/bin/python3", "$file") + arguments
  }

  /** How often a connection said that it takes no more second prompts. */
  private val ended = AtomicInteger()

  private fun process(scope: CoroutineScope, command: List<String>) =
    ProcessAgentConnection(scope, mapOf("PATH" to "/usr/bin:/bin")) { _, _ -> command }.also { it.steeringEnded { ended.incrementAndGet() } }

  private fun antigravity(version: String = "1.6.4") = python(agent, "Antigravity ACP Server", version, "$folder")

  private fun sent(method: String): Int = Files.readAllLines(folder.resolve("got.jsonl")).count { "\"$method\"" in it }

  private fun says(events: List<AgentEvent>) = events.mapNotNull { (it as? AgentEvent.MessageChunk)?.text }
  private fun ends(events: List<AgentEvent>) = events.mapNotNull { event -> (event as? AgentEvent.TurnEnded)?.reason ?: (event as? AgentEvent.Failed)?.let { "failed" } }

  /** The events of the turn of [text]. The turn runs on while [during] does. */
  private suspend fun CoroutineScope.turn(connection: AgentConnection, text: String, during: suspend (List<AgentEvent>) -> Unit): List<AgentEvent> {
    val events = CopyOnWriteArrayList<AgentEvent>()
    val turn = async { connection.prompt(text).collect { events += it } }
    withTimeout(20_000) {
      during(events)
      turn.await()
    }
    return events
  }

  private suspend fun until(condition: () -> Boolean) = withTimeout(20_000) { while (!condition()) delay(5) }

  private fun go() { Files.writeString(folder.resolve("go"), "") }

  private suspend fun CoroutineScope.steered(connection: AgentConnection, events: List<AgentEvent>, text: String): SteerOutcome {
    until { "on it" in says(events) }
    return connection.steer(Message(text))
  }

  @Test
  fun `the lines of the trial - the message goes into the turn, which ends once, with the answer to the last prompt`() = agentTest { scope ->
    val c = process(scope, python(player, trial("steered")))
    val own = CopyOnWriteArrayList<Unit>()
    try {
      assertTrue(c.start(folder).canSteer)
      scope.launch { c.ownTurnSignals.collect { own += it } }
      var outcome: SteerOutcome? = null
      val events = turn(c, "go") { events ->
        allow(c, events)
        outcome = c.steer(Message("The extra word is PLUM."))
      }
      assertEquals(SteerOutcome.INJECTED, outcome)
      assertEquals(listOf("end_turn"), ends(events))
      assertTrue(events.last() is AgentEvent.TurnEnded, "${events.last()}")
      assertTrue("FIRST PLUM" in says(events).joinToString(""), says(events).toString())
      delay(100)
      assertEquals(0, own.size)
    }
    finally { c.close() }
  }

  @Test
  fun `the lines of the trial - a Stop ends the turn with both prompts`() = agentTest { scope ->
    val c = process(scope, python(player, trial("stopped")))
    try {
      c.start(folder)
      var outcome: SteerOutcome? = null
      val events = turn(c, "go") { events ->
        allow(c, events)
        outcome = c.steer(Message("Say the word PEAR."))
        c.cancel()
      }
      assertEquals(SteerOutcome.INJECTED, outcome)
      assertEquals(listOf("cancelled"), ends(events))
    }
    finally { c.close() }
  }

  /** Allows the command of the trial, and waits until the agent goes on with it: the lines of the trial are in this order. */
  private suspend fun allow(connection: AgentConnection, events: List<AgentEvent>) {
    until { events.any { it is AgentEvent.PermissionAsked } }
    val before = events.size
    val asked = events.filterIsInstance<AgentEvent.PermissionAsked>().first()
    connection.answerPermission(asked.requestId, asked.choices.first().id)
    until { events.size > before }
  }

  private fun trial(name: String): String {
    val file = folder.resolve("$name.jsonl")
    AcpSecondPromptTest::class.java.getResourceAsStream("/j3/agents/antigravity/$name.jsonl")!!.use { Files.copy(it, file) }
    return "$file"
  }

  private fun withAgent(test: suspend CoroutineScope.(ProcessAgentConnection) -> Unit) = agentTest { scope ->
    val c = process(scope, antigravity())
    try {
      c.start(folder)
      test(c)
    }
    finally { c.close() }
  }

  @Test
  fun `two messages go into one turn, one after the other, and the next turn is a turn of its own`() = withAgent { c ->
    val outcomes = CopyOnWriteArrayList<SteerOutcome>()
    val events = turn(c, "say on it") { events ->
      outcomes += steered(c, events, "end 1;say second")
      until { "second" in says(events) }
      outcomes += c.steer(Message("end 2;say third;end 3"))
    }
    assertEquals(listOf(SteerOutcome.INJECTED, SteerOutcome.INJECTED), outcomes)
    assertEquals(listOf("on it", "second", "third"), says(events))
    assertEquals(listOf("end_turn"), ends(events))
    val next = turn(c, "say again;end 4") {}
    assertEquals(listOf("again") to listOf("end_turn"), says(next) to ends(next))
  }

  @Test
  fun `a refused second prompt was not taken, and the turn goes on under the first`() = withAgent { c ->
    var outcome: SteerOutcome? = null
    val events = turn(c, "say on it;wait;say more;end 1") { events ->
      outcome = steered(c, events, "refuse 2")
      go()
    }
    assertEquals(SteerOutcome.NO_RUNNING_TURN, outcome)
    assertEquals(listOf("on it", "more") to listOf("end_turn"), says(events) to ends(events))
  }

  @Test
  fun `with no answer to the first prompt it is not known whether the message was taken, and the last answer ends the turn`() = withAgent { c ->
    c.secondPromptMs = 200
    var outcome: SteerOutcome? = null
    val events = turn(c, "say on it") { events ->
      outcome = steered(c, events, "wait;end 1;say late;end 2")
      go()
    }
    assertEquals(SteerOutcome.UNKNOWN, outcome)
    assertEquals(listOf("on it", "late") to listOf("end_turn"), says(events) to ends(events))
  }

  @Test
  fun `a failure of the first prompt is no sign that the second was taken, and it does not end the turn`() = withAgent { c ->
    c.secondPromptMs = 200
    var outcome: SteerOutcome? = null
    val events = turn(c, "say on it") { events ->
      outcome = steered(c, events, "refuse 1;wait;say second;end 2")
      go()
    }
    assertEquals(SteerOutcome.UNKNOWN, outcome)
    assertEquals(listOf("on it", "second") to listOf("end_turn"), says(events) to ends(events))
  }

  @Test
  fun `a Stop that the agent answers on the first prompt only ends the turn, and the next turn works`() = withAgent { c ->
    val outcome = CompletableDeferred<SteerOutcome>()
    val events = turn(c, "say on it;stop:cancelled 1") { events ->
      val steer = async { steered(c, events, "say second") }
      until { "second" in says(events) }
      c.cancel()
      outcome.complete(steer.await())
    }
    assertEquals(SteerOutcome.UNKNOWN, outcome.await())
    assertEquals(listOf("cancelled"), ends(events))
    // The late answer to the forgotten prompt belongs to no turn.
    val next = turn(c, "end 2;say again;end 3") {}
    assertEquals(listOf("again") to listOf("end_turn"), says(next) to ends(next))
  }

  @Test
  fun `an agent that ends with two prompts open ends the turn at once, and the message is not known to be taken`() = withAgent { c ->
    var outcome: SteerOutcome? = null
    val events = turn(c, "say on it") { events -> outcome = withTimeout(5_000) { steered(c, events, "exit") } }
    assertEquals(SteerOutcome.UNKNOWN, outcome)
    assertEquals(listOf("failed"), ends(events))
  }

  @Test
  fun `the agent is not idle while the turn goes on under the second prompt`() = withAgent { c ->
    val events = turn(c, "say on it") { events ->
      assertEquals(SteerOutcome.INJECTED, steered(c, events, "end 1;wait;end 2"))
      delay(QUIET_MS + 100)
      assertFalse(c.closeIfIdle())
      go()
    }
    assertEquals(listOf("end_turn"), ends(events))
  }

  @Test
  fun `a message that comes as the last answer is read is not given to the turn that ends`() = withAgent { c ->
    c.secondPromptMs = 200
    val outcomes = CopyOnWriteArrayList<SteerOutcome>()
    val events = turn(c, "say on it;wait;end 1") { events ->
      until { "on it" in says(events) }
      c.answerRead = {
        c.answerRead = null
        outcomes += kotlinx.coroutines.runBlocking { c.steer(Message("say lost")) }
      }
      go()
    }
    assertEquals(listOf(SteerOutcome.NO_RUNNING_TURN), outcomes.toList())
    assertEquals(listOf("end_turn"), ends(events))
    assertEquals(1, sent("session/prompt"))
  }

  @Test
  fun `without a turn and after a Stop nothing goes to the agent`() = withAgent { c ->
    assertEquals(SteerOutcome.NO_RUNNING_TURN, c.steer(Message("say no")))
    turn(c, "say on it;wait;end 1") { events ->
      until { "on it" in says(events) }
      c.cancel()
      assertEquals(SteerOutcome.NO_RUNNING_TURN, c.steer(Message("say no")))
      go()
    }
    assertEquals(1, sent("session/prompt"))
    assertEquals(0, ended.get())
  }

  @Test
  fun `after a refused second prompt no other goes to this agent, and a new start tries again`() = agentTest { scope ->
    val c = process(scope, antigravity())
    try {
      c.start(folder)
      turn(c, "say on it;wait;end 1") { events ->
        assertEquals(SteerOutcome.NO_RUNNING_TURN, steered(c, events, "refuse 2"))
        assertEquals(1, ended.get())
        assertEquals(SteerOutcome.UNSUPPORTED, c.steer(Message("say no")))
        go()
      }
      turn(c, "say on it;wait;end 3") { events -> assertEquals(SteerOutcome.UNSUPPORTED, steered(c, events, "say no")) }
      assertEquals(3, sent("session/prompt"))
      assertEquals(1, ended.get())
    }
    finally { c.close() }
    val again = process(scope, antigravity())
    try {
      assertTrue(again.start(folder).canSteer)
      turn(again, "say on it") { events -> assertEquals(SteerOutcome.INJECTED, steered(again, events, "end 1;end 2")) }
    }
    finally { again.close() }
  }

  @Test
  fun `after no answer in the time there is no other goes to this agent`() = withAgent { c ->
    c.secondPromptMs = 200
    turn(c, "say on it") { events ->
      assertEquals(SteerOutcome.UNKNOWN, steered(c, events, "wait;end 1;end 2"))
      assertEquals(1, ended.get())
      assertEquals(SteerOutcome.UNSUPPORTED, c.steer(Message("say no")))
      go()
    }
    assertEquals(2, sent("session/prompt"))
  }

  @Test
  fun `no answer in time counts also when the thread stopped waiting for it before`() = withAgent { c ->
    c.secondPromptMs = 400
    turn(c, "say on it") { events ->
      until { "on it" in says(events) }
      assertEquals(null, withTimeoutOrNull(100) { c.steer(Message("wait;end 1;end 2")) })
      until { ended.get() == 1 }
      assertEquals(SteerOutcome.UNSUPPORTED, c.steer(Message("say no")))
      go()
    }
  }

  @Test
  fun `an answer that is late because of a Stop is no sign that the agent takes none`() = withAgent { c ->
    c.secondPromptMs = 300
    val outcome = CompletableDeferred<SteerOutcome>()
    turn(c, "say on it;stop:wait;cancelled 1") { events ->
      val steer = async { steered(c, events, "say second") }
      until { "second" in says(events) }
      c.cancel()
      outcome.complete(steer.await())
      go()
    }
    assertEquals(SteerOutcome.UNKNOWN, outcome.await())
    turn(c, "say on it") { events -> assertEquals(SteerOutcome.INJECTED, steered(c, events, "end 3;end 4")) }
    assertEquals(0, ended.get())
  }

  @Test
  fun `a refusal after a Stop, and a turn that failed with both prompts, are no sign of it either`() = withAgent { c ->
    val stopped = CompletableDeferred<SteerOutcome>()
    turn(c, "say on it;stop:refuse 2;cancelled 1") { events ->
      val steer = async { steered(c, events, "say second") }
      until { "second" in says(events) }
      c.cancel()
      stopped.complete(steer.await())
    }
    assertEquals(SteerOutcome.NO_RUNNING_TURN, stopped.await())
    turn(c, "say on it") { events -> assertEquals(SteerOutcome.UNKNOWN, steered(c, events, "refuse 3;refuse 4")) }
    turn(c, "say on it") { events -> assertEquals(SteerOutcome.INJECTED, steered(c, events, "end 5;end 6")) }
    assertEquals(0, ended.get())
  }

  @Test
  fun `only an Antigravity of a version that is known to take it is given a second prompt`() = agentTest { scope ->
    for ((version, takes) in listOf("1.5.0" to true, "1.6.4" to true, "2.0" to true, "1.4.9" to false, "" to false, "new" to false)) {
      assertEquals(takes, takesSecondPrompt("Antigravity ACP Server" to version), version)
    }
    assertFalse(takesSecondPrompt("Another Server" to "1.6.4"))
    assertFalse(takesSecondPrompt(null))
    for ((version, takes) in listOf("1.6.4" to true, "1.4.9" to false)) {
      val c = process(scope, antigravity(version))
      try { assertEquals(takes, c.start(folder).canSteer, version) } finally { c.close() }
    }
  }
}
