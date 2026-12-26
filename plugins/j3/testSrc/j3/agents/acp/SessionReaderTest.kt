package j3.agents.acp

import j3.agents.AgentDefinitions
import j3.agents.AgentLaunch
import j3.agents.agentTest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * The reader of a session (#30), against what the two adapters of j3 really answered on 26 December 2026: Claude's
 * 0.119.2 and Codex's 2.17.0, each reading the throwaway session of the trial.
 */
class SessionReaderTest {
  @TempDir
  lateinit var folder: Path

  private val claude = "4ffa9791-39e2-40bf-add2-8253a15dc600"
  private val codex = "01a2b03a-bb27-7c01-8914-1757300e5296"

  /** What the adapter answered in the recording [name]: to the greeting, and to the read. */
  private fun recorded(name: String): List<String> {
    val lines = checkNotNull(javaClass.getResourceAsStream("/j3/agents/session-read/$name.jsonl")) { name }.bufferedReader().readLines()
    val second = lines.indexOfLast { it.startsWith("> ") }
    fun said(part: List<String>) = part.filter { it.startsWith("< ") }.joinToString("") { it.substring(2) + "\n" }
    return listOf(said(lines.take(second)), said(lines.drop(second)))
  }

  /** An adapter that gives the [answers] in turn, one for each line it gets, and notes its lines and its process id. */
  private fun adapter(vararg answers: String, end: String = "exec /bin/cat > /dev/null"): suspend () -> AgentLaunch = {
    val script = folder.resolve("adapter.sh")
    Files.writeString(script, buildString {
      appendLine("echo \$\$ >> '$folder/pids'")
      answers.forEachIndexed { index, answer ->
        Files.writeString(folder.resolve("answer$index"), answer)
        appendLine("IFS= read -r line; printf '%s\\n' \"\$line\" >> '$folder/sent'; /bin/cat '$folder/answer$index'")
      }
      appendLine(end)
    })
    AgentLaunch(listOf("/bin/sh", script.toString()), emptyMap(), null)
  }

  private fun sent() = Files.readAllLines(folder.resolve("sent")).map { Json.parseToJsonElement(it).jsonObject }

  private fun gone() = Files.readAllLines(folder.resolve("pids")).none { ProcessHandle.of(it.trim().toLong()).map { p -> p.isAlive }.orElse(false) }

  private fun said(read: SessionRead?) = read?.messages?.map { (if (it.user) "user: " else "agent: ") + it.text }

  private val greeting = """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1,"agentCapabilities":{},"_meta":{"sessionRead":{"supported":true}}}}""" + "\n"

  private fun update(update: String, session: String = "s") = """{"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"$session","update":$update}}""" + "\n"

  private fun chunk(speaker: String, id: String?, text: String, meta: String = "") =
    """{"sessionUpdate":"${speaker}_message_chunk",${if (id == null) "" else "\"messageId\":\"$id\","}"content":{"type":"text","text":"$text"}$meta}"""

  private fun done(id: Int = 2, cursor: String = "c2") = """{"jsonrpc":"2.0","id":$id,"result":{"cursorId":"$cursor"}}""" + "\n"

  private val whole = listOf(
    "user: Reply with exactly this and use no tools: ALPHA-ONE", "agent: ALPHA-ONE",
    "user: Use no tools. Reply with the code word I gave you before, then BETA-TWO", "agent: ALPHA-ONE BETA-TWO",
    "user: Use no tools. List every code word of this conversation, in order",
  )

  @Test
  fun `Claude's record is read from the start, with both speakers, their ids and the place to go on from`() = agentTest {
    val read = SessionReader(launch = adapter(*recorded("claude-start").toTypedArray())).read(claude, folder)
    assertEquals(whole + "agent: 1. ALPHA-ONE\n2. BETA-TWO", said(read))
    assertEquals("221eeea1-8cb5-46ca-91fb-2b3f4fe52fc2", read!!.messages.first().id)
    assertEquals("msg_011CiPZyztjGMRXpZs6QmfXL", read.place.lastId)
    assertTrue(read.place.cursor!!.startsWith("read:v1:7NBfEr12"))
    assertTrue(gone())
  }

  @Test
  fun `Codex's record is read from the start, with both speakers, their ids and the place to go on from`() = agentTest {
    val read = SessionReader(launch = adapter(*recorded("codex-start").toTypedArray())).read(codex, folder)
    assertEquals(whole + "agent: ALPHA-ONE\nBETA-TWO", said(read))
    assertEquals("01a2b03a-be39-7b23-ba6d-53ef0b9d661a", read!!.messages.first().id)
    assertEquals("msg_0b70ccb53e407a7f016b2f29d6a00087d2bd4f1009da87e327", read.place.lastId)
    assertTrue(read.place.cursor!!.startsWith("read:v2:-91TQtaw"))
    assertTrue(gone())
  }

  @Test
  fun `the connection greets with the same capabilities each time and then only reads`() = agentTest {
    SessionReader(launch = adapter(*recorded("claude-start").toTypedArray())).read(claude, folder)
    SessionReader(launch = adapter(*recorded("claude-cursor").toTypedArray())).read(claude, folder, ReadPlace("read:v1:x", "m1"))
    val sent = sent()
    assertEquals(listOf("initialize", "_session/read", "initialize", "_session/read"), sent.map { it["method"]!!.jsonPrimitive.content })
    assertEquals(sent[0]["params"], sent[2]["params"])
    assertEquals(Json.parseToJsonElement("""{"session":{"cursors":{}},"_meta":{"jetbrains":{"air":{"version":1,"capabilities":["sessionWriterGuard"]}}}}"""), sent[0]["params"]!!.jsonObject["clientCapabilities"])
    assertEquals(Json.parseToJsonElement("""{"sessionId":"$claude","cwd":"$folder","replayFrom":{"type":"start"}}"""), sent[1]["params"])
    assertEquals(Json.parseToJsonElement("""{"sessionId":"$claude","cwd":"$folder","replayFrom":{"type":"cursor","cursorId":"read:v1:x"}}"""), sent[3]["params"])
  }

  @Test
  fun `with nothing new after the cursor there are no messages, and the last known id stays`() = agentTest {
    for ((name, session) in listOf("claude-cursor" to claude, "codex-cursor" to codex)) {
      val read = SessionReader(launch = adapter(*recorded(name).toTypedArray())).read(session, folder, ReadPlace("read:v1:x", "m1"))
      assertEquals(emptyList<String>(), said(read), name)
      assertEquals("m1", read!!.place.lastId, name)
      assertTrue(read.place.cursor!!.length > 50, name)
    }
  }

  @Test
  fun `a refused cursor - the record is read from the start and cut after the last known message`() = agentTest {
    for ((agent, session, last) in listOf(Triple("claude", claude, "msg_011CiPZrx7bqWWYQBPcB15cX"), Triple("codex", codex, "msg_0b70ccb53e407a7f016b2f29ab7b4487d29e7840526cb39719"))) {
      val (greeting, refused) = recorded("$agent-refused")
      val start = recorded("$agent-start")[1].replace("\"id\":2,", "\"id\":3,")
      val read = SessionReader(launch = adapter(greeting, refused, start)).read(session, folder, ReadPlace("read:v1:none", last))
      assertEquals(whole.drop(2), said(read)?.dropLast(1), agent)
      assertEquals(4, read!!.messages.size, agent)
    }
    assertEquals("""{"type":"start"}""", sent()[2]["params"]!!.jsonObject["replayFrom"].toString())
  }

  @Test
  fun `a refused cursor with a last message that the record does not have - nothing is read, as nobody knows what is new`() = agentTest {
    val (greeting, refused) = recorded("claude-refused")
    val start = recorded("claude-start")[1].replace("\"id\":2,", "\"id\":3,")
    assertNull(SessionReader(launch = adapter(greeting, refused, start)).read(claude, folder, ReadPlace("read:v1:none", "msg_other")))
    assertEquals(3, sent().size)
    assertNull(SessionReader(launch = adapter(greeting, refused, start)).read(claude, folder, ReadPlace("read:v1:none", null)))
  }

  @Test
  fun `a place without a cursor is cut after its last message too`() = agentTest {
    val read = SessionReader(launch = adapter(*recorded("claude-start").toTypedArray())).read(claude, folder, ReadPlace(null, "msg_011CiPZxz5b1Uwj8mMidNjnS"))
    assertEquals(2, read!!.messages.size)
    assertEquals("start", sent()[1]["params"]!!.jsonObject["replayFrom"]!!.jsonObject["type"]!!.jsonPrimitive.content)
  }

  @Test
  fun `the parts of a message are one message, and tools, thoughts, usage, subagents and other sessions are left out`() = agentTest {
    val child = ""","_meta":{"claudeCode":{"parentToolUseId":"toolu_1"}}"""
    val lines = update(chunk("user", "u1", "Look at ")) + update(chunk("user", "u1", "this")) +
                update("""{"sessionUpdate":"user_message_chunk","messageId":"u1","content":{"type":"image","data":"AA==","mimeType":"image/png"}}""") +
                update("""{"sessionUpdate":"agent_thought_chunk","messageId":"a1","content":{"type":"text","text":"hm"}}""") +
                update(chunk("agent", "a1", "I look")) + update(chunk("agent", "a1", ".")) +
                update("""{"sessionUpdate":"tool_call","toolCallId":"t1","title":"Read","status":"completed"}""") +
                update(chunk("agent", "a1", "Done.")) +
                update("""{"sessionUpdate":"usage_update","used":5,"size":10}""") +
                update(chunk("agent", "c1", "of a subagent", child)) + update(chunk("agent", "c2", "of a child"), session = "child") +
                update(chunk("agent", "a2", "   ")) + update(chunk("user", null, "no id")) + update(chunk("agent", null, "nor here")) + done()
    val read = SessionReader(launch = adapter(greeting, "not a message\n$lines")).read("s", folder)
    assertEquals(listOf("user: Look at this", "agent: I look.\n\nDone.", "user: no id", "agent: nor here"), said(read))
    assertEquals(listOf("u1", "a1", null, null), read!!.messages.map { it.id })
    // The last one with an id: a later read is cut after it.
    assertEquals(ReadPlace("c2", "a2"), read.place)
  }

  @Test
  fun `what the agent asks while it reads is refused and the read goes on`() = agentTest {
    val asks = """{"jsonrpc":"2.0","id":7,"method":"session/request_permission","params":{"sessionId":"s"}}""" + "\n"
    // The answer to the read comes only after the answer to its question.
    val read = SessionReader(launch = adapter(greeting, asks, update(chunk("agent", "a1", "Yes")) + done())).read("s", folder)
    assertEquals(listOf("agent: Yes"), said(read))
    val answer = sent()[2]
    assertEquals("7", answer["id"]!!.jsonPrimitive.content)
    assertEquals("-32601", answer["error"]!!.jsonObject["code"]!!.jsonPrimitive.content)
  }

  @Test
  fun `an agent that does not read sessions is not asked to`() = agentTest {
    val plain = """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1,"agentCapabilities":{}}}""" + "\n"
    assertNull(SessionReader(launch = adapter(plain, done())).read("s", folder))
    assertEquals(listOf("initialize"), sent().map { it["method"]!!.jsonPrimitive.content })
    assertTrue(gone())
  }

  @Test
  fun `a refusal, an end before the answer and a program that does not start read nothing`() = agentTest {
    val refusal = """{"jsonrpc":"2.0","id":2,"error":{"code":-32600,"message":"no","data":{"reason":"session_already_open"}}}""" + "\n"
    assertNull(SessionReader(launch = adapter(greeting, refusal)).read("s", folder, ReadPlace("c", "m")))
    assertEquals(2, sent().size)
    // What came before the end is not the whole of it.
    assertNull(SessionReader(launch = adapter(greeting, update(chunk("agent", "a1", "Half")), end = "exit 0")).read("s", folder))
    assertNull(SessionReader { AgentLaunch(listOf("$folder/none"), emptyMap(), null) }.read("s", folder))
    assertNull(SessionReader { error("not installed") }.read("s", folder))
    assertNull(SessionReader(launch = adapter(greeting, done())).read("s", folder.resolve("gone")))
  }

  @Test
  fun `a silent program is stopped at the limit, and a cancel stops it too`() = agentTest {
    // It reads on and holds its output open: one that closes it has ended for j3, and no limit is needed.
    val silent = "while IFS= read -r line; do :; done"
    val from = System.nanoTime()
    assertNull(SessionReader(limitMs = 500, launch = adapter(greeting, end = silent)).read("s", folder))
    assertTrue(System.nanoTime() - from >= 500_000_000, "it was over before the limit")
    assertTrue(gone())
    val ended = CompletableDeferred<Unit>()
    val reading = launch {
      try {
        SessionReader(launch = adapter(greeting, "", end = silent)).read("s", folder)
      }
      finally {
        ended.complete(Unit)
      }
    }
    withTimeout(5_000) { while (Files.readAllLines(folder.resolve("pids")).size < 2 || sent().size < 3) delay(20) }
    assertFalse(gone())
    reading.cancel()
    withTimeout(10_000) { ended.await() }
    // Over means that the process is gone: the terminal starts next.
    assertTrue(gone())
  }

  @Test
  fun `Claude Code and Codex can be read, and no other agent`() {
    assertNotNull(AgentDefinitions.claude.reads)
    assertNotNull(AgentDefinitions.codex.reads)
    assertEquals(listOf("claude", "codex"), AgentDefinitions.all().filter { it.reads != null }.map { it.id })
  }
}
