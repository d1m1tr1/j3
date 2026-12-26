package j3.agents.acp

import j3.agents.AgentEvent
import j3.agents.ToolStatus
import j3.agents.agentTest
import j3.threads.CallEnd
import j3.threads.OUTPUT_MAX_CHARS
import j3.threads.TranscriptItem
import j3.threads.TranscriptReducer
import j3.threads.callEnd
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * The output and the exit code of a command as codex-acp 2.17.0 sends them to a client that names no terminal capability: the output in
 * pieces under `_meta.terminal_output_delta`, the exit code under `_meta.terminal_exit` (AcpToolCallRenderer and CommandReporter there).
 */
class AcpTerminalOutputTest {
  @TempDir lateinit var folder: Path

  private val codex = "@agentclientprotocol/codex-acp"

  private fun start(id: String = "c1") = buildJsonObject {
    put("sessionUpdate", "tool_call"); put("toolCallId", id); put("name", "exec_command"); put("kind", "execute"); put("title", "npm test"); put("status", "in_progress")
    putJsonObject("rawInput") { put("command", "/bin/zsh -lc 'npm test'"); put("cwd", "/w") }
    putJsonObject("_meta") { putJsonObject("terminal_info") { put("cwd", "/w"); put("terminal_id", id) } }
  }

  private fun JsonObjectBuilder.piece(data: String, id: String) = putJsonObject("terminal_output_delta") { put("data", data); put("terminal_id", id) }

  private fun piece(data: String, id: String = "c1") = buildJsonObject {
    put("sessionUpdate", "tool_call_update"); put("toolCallId", id)
    putJsonObject("_meta") { piece(data, id) }
  }

  /** [late]: the output of a command that did not stream comes with its end. */
  private fun end(status: String, exit: Int?, late: String? = null, id: String = "c1", more: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
    put("sessionUpdate", "tool_call_update"); put("toolCallId", id); put("status", status)
    more()
    putJsonObject("_meta") {
      if (late != null) piece(late, id)
      putJsonObject("terminal_exit") { if (exit == null) put("exit_code", JsonNull) else put("exit_code", exit); put("signal", JsonNull); put("terminal_id", id) }
    }
  }

  /** The events of one turn in which an agent named [name] sends [updates]. After its result it sends [later], and stays. */
  private fun <T> turn(vararg updates: JsonObject, name: String = codex, later: List<JsonObject> = emptyList(), read: suspend (ProcessAgentConnection, List<AgentEvent>) -> T): T {
    fun file(named: String, all: List<JsonObject>) = Files.write(folder.resolve(named), all.map {
      buildJsonObject { put("jsonrpc", "2.0"); put("method", "session/update"); putJsonObject("params") { put("sessionId", "s1"); put("update", it) } }.toString()
    })
    val sent = file("sent", updates.toList())
    val after = file("after", later)
    val program = """
      result() { printf '%s\n' '{"jsonrpc":"2.0","id":'${'$'}id',"result":'"${'$'}1"'}'; }
      while read -r line; do
        id=${'$'}(printf '%s' "${'$'}line" | sed -n 's/.*"id":\([0-9]*\).*/\1/p')
        case "${'$'}line" in
          *'"initialize"'*) result '{"protocolVersion":1,"agentInfo":{"name":"$name","version":"2.17.0"},"agentCapabilities":{}}' ;;
          *'"session/new"'*) result '{"sessionId":"s1"}' ;;
          *'"session/prompt"'*) cat '$sent'; result '{"stopReason":"end_turn"}'; cat '$after' ;;
        esac
      done
    """.trimIndent()
    var got: Result<T>? = null
    agentTest { scope ->
      val connection = ProcessAgentConnection(scope, mapOf("PATH" to "/usr/bin:/bin")) { _, _ -> listOf("/bin/sh", "-c", program) }
      try {
        connection.enableCodexBackground()
        connection.start(folder)
        got = Result.success(read(connection, connection.prompt("go").toList()))
      }
      finally {
        connection.close()
      }
    }
    return got!!.getOrThrow()
  }

  private fun call(events: List<AgentEvent>, id: String = "c1"): TranscriptItem.ToolCall {
    val reducer = TranscriptReducer(1)
    return events.mapNotNull { reducer.apply(it) as? TranscriptItem.ToolCall }.last { it.key.endsWith(id) }
  }

  @Test
  fun `the output in pieces and the exit code of a command reach its row`() {
    val call = call(turn(start(), piece("one\n"), piece("tw"), piece("o\n"), end("completed", 0)) { _, events -> events })
    assertEquals("one\ntwo", call.output)
    assertEquals(0, call.exitCode)
    assertEquals(ToolStatus.DONE, call.status)
    assertEquals(CallEnd.DONE, callEnd(call, null))
  }

  @Test
  fun `the output of a command that did not stream comes with its end`() {
    val call = call(turn(start(), end("failed", 3, late = "not found\n")) { _, events -> events })
    assertEquals("not found", call.output)
    assertEquals(3, call.exitCode)
    assertEquals(CallEnd.FAILED, callEnd(call, null))
  }

  @Test
  fun `a command that is called completed with exit code 1 reads as that of any agent does`() {
    val codexCall = call(turn(start(), end("completed", 1)) { _, events -> events })
    val plain = buildJsonObject {
      put("sessionUpdate", "tool_call_update"); put("toolCallId", "c1"); put("status", "completed"); putJsonObject("rawOutput") { put("exit_code", 1) }
    }
    val other = call(turn(start(), plain, name = "other") { _, events -> events })
    assertEquals(1, codexCall.exitCode)
    assertNull(codexCall.output)
    assertEquals(callEnd(other, null), callEnd(codexCall, null))
    assertEquals(other.status to other.exitCode, codexCall.status to codexCall.exitCode)
  }

  @Test
  fun `a search has its output in pieces and its exit code in the raw output`() {
    val search = buildJsonObject {
      put("sessionUpdate", "tool_call_update"); put("toolCallId", "c1"); put("status", "completed"); putJsonObject("rawOutput") { put("exit_code", 0) }
      putJsonObject("_meta") { piece("a.kt:1: x\n", "c1") }
    }
    val call = call(turn(start(), search) { _, events -> events })
    assertEquals("a.kt:1: x" to 0, call.output to call.exitCode)
  }

  @Test
  fun `any agent that sends the fields is read, and content goes before pieces`() {
    assertEquals("one", call(turn(start(), piece("one\n"), end("completed", 0), name = "other") { _, events -> events }).output)
    val both = end("completed", 0) {
      putJsonArray("content") { add(buildJsonObject { put("type", "content"); putJsonObject("content") { put("type", "text"); put("text", "said") } }) }
    }
    assertEquals("said", call(turn(start(), piece("said\n"), both, name = "other") { _, events -> events }).output)
  }

  @Test
  fun `the colours and the line ends of a terminal are taken out, also where a piece ends within one`() {
    val call = call(turn(start(), piece("\u001B[3"), piece("2mok\u001B[0m\r\ndone\r\n"), end("completed", 0)) { _, events -> events })
    assertEquals("ok\ndone", call.output)
  }

  @Test
  fun `commands side by side keep their own output, and one stopped has what it said`() {
    val events = turn(start("c1"), start("c2"), piece("a\n", "c1"), piece("b\n", "c2"), piece("a2\n", "c1"), end("completed", 0, id = "c1"), end("failed", null, id = "c2")) { _, events -> events }
    assertEquals("a\na2", call(events, "c1").output)
    assertEquals("b", call(events, "c2").output)
    assertNull(call(events, "c2").exitCode)
  }

  @Test
  fun `thousands of pieces make no event each, and a very long output is cut with a true number`() {
    val pieces = List(20_000) { piece("line $it ${"x".repeat(60)}\n") }
    val whole = (0 until 20_000).joinToString("") { "line $it ${"x".repeat(60)}\n" }
    val events = turn(start(), *pieces.toTypedArray(), end("completed", 0)) { _, events -> events }
    // Each event of a call is one write of the transcript.
    val ofCall = events.count { it is AgentEvent.ToolCallStarted || it is AgentEvent.ToolCallUpdated }
    assertTrue(ofCall <= 3, "$ofCall events")
    val output = call(events).output!!
    assertEquals(j3.threads.capOutput(whole).trimEnd('\n'), output)
    assertTrue(output.length <= OUTPUT_MAX_CHARS && output.endsWith("line 19999 ${"x".repeat(60)}"))
  }

  @Test
  fun `a command that goes on behind the turn has one whole output, and its row none of it`() {
    turn(start(), piece("in the turn\n"), later = listOf(piece("after it\n"), end("completed", 0))) { connection, events ->
      assertEquals(emptyList<String>(), events.filterIsInstance<AgentEvent.ToolCallUpdated>().mapNotNull { it.output })
      assertEquals("c1", events.filterIsInstance<AgentEvent.TurnEnded>().single().codexStarts.single().callId)
      connection.codexStartsInstalled()
      val update = withTimeout(10_000) { connection.codexUpdates.first { it.ends.isNotEmpty() } }
      assertEquals("in the turn\nafter it" to 0, update.output to update.exitCode)
    }
  }
}
