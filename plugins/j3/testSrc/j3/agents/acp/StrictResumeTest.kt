package j3.agents.acp

import j3.agents.SessionInUse
import j3.agents.SessionNotResumed
import j3.agents.StartLimit
import j3.agents.agentTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * An earlier session that is taken up again (#30): what the agent refuses because another program has the session is
 * never answered with a new one, and a start that asks for that session only never makes one. The refusals are those
 * that both adapters gave in the trial of 26 December 2026.
 */
class StrictResumeTest {
  @TempDir
  lateinit var folder: Path

  private val claudeInUse = """{"code":-32600,"message":"This Claude session is in use by another Claude Code process.","data":{"reason":"thread_active_writer","sessionId":"s1","held":{"entrypoint":"cli","status":"idle"}}}"""
  private val codexInUse = """{"code":-32600,"message":"Invalid request: This Codex session is in use by another Codex client.","data":{"reason":"thread_active_writer","threadId":"s1"}}"""
  private val gone = """{"code":-32002,"message":"Resource not found: s1"}"""

  /** An agent that answers `session/resume` with the error [refusal], or takes the session up when there is none. */
  private fun agent(refusal: String? = null, canResume: Boolean = true): List<String> {
    val script = folder.resolve("agent.py")
    Files.writeString(script, """
      import json, sys
      for line in sys.stdin:
          with open("$folder/sent", "a") as f: f.write(line)
          msg = json.loads(line)
          method = msg.get("method")
          answer = {"jsonrpc": "2.0", "id": msg.get("id")}
          if method == "initialize":
              answer["result"] = {"protocolVersion": 1, "agentCapabilities": {"sessionCapabilities": ${if (canResume) "{\"resume\": {}}" else "{}"}}}
          elif method == "session/resume" and ${if (refusal == null) "False" else "True"}:
              answer["error"] = json.loads(r'''${refusal ?: "{}"}''')
          elif method == "session/new":
              answer["result"] = {"sessionId": "new"}
          else:
              answer["result"] = {}
          print(json.dumps(answer), flush=True)
    """.trimIndent() + "\n")
    return listOf("/usr/bin/python3", script.toString())
  }

  private fun sent(): List<JsonObject> = Files.readAllLines(folder.resolve("sent")).map { Json.parseToJsonElement(it).jsonObject }
  private fun methods() = sent().map { it["method"]!!.jsonPrimitive.content }

  /** The id of the session that the start gave, or the failure. */
  private fun started(command: List<String>, only: Boolean): Result<Pair<String, Boolean>> {
    var result: Result<Pair<String, Boolean>>? = null
    agentTest { scope ->
      // As a thread has it: with the limit on the start around it.
      val connection = StartLimit(ProcessAgentConnection(scope, emptyMap()) { _, _ -> command }, 20_000, "too long")
      try {
        if (only) connection.resumeOnly()
        result = runCatching { connection.start(folder, "s1").let { it.sessionId to it.resumed } }
      }
      finally {
        connection.close()
      }
    }
    return result!!
  }

  @Test
  fun `the greeting says that j3 respects another writer of a session`() {
    assertEquals("s1" to true, started(agent(), only = false).getOrThrow())
    val meta = sent().first()["params"]!!.jsonObject["clientCapabilities"]!!.jsonObject["_meta"]
    assertEquals(Json.parseToJsonElement("""{"jetbrains":{"air":{"version":1,"capabilities":["sessionWriterGuard"]}}}"""), meta)
  }

  @Test
  fun `a session that another program has open is refused, and no new one is made`() {
    for (refusal in listOf(claudeInUse, codexInUse)) for (only in listOf(false, true)) {
      Files.deleteIfExists(folder.resolve("sent"))
      val failure = started(agent(refusal), only).exceptionOrNull()
      assertTrue(failure is SessionInUse, "$failure")
      assertFalse("session" in failure!!.message.orEmpty(), "the agent's words are not said: ${failure.message}")
      assertEquals(listOf("initialize", "session/resume"), methods())
    }
  }

  @Test
  fun `a session that is gone gives a new one, but not to a start that asks for that one only`() {
    assertEquals("new" to false, started(agent(gone), only = false).getOrThrow())
    Files.delete(folder.resolve("sent"))
    val failure = started(agent(gone), only = true).exceptionOrNull()
    assertTrue(failure is SessionNotResumed && failure !is SessionInUse, "$failure")
    assertEquals(listOf("initialize", "session/resume"), methods())
  }

  @Test
  fun `an agent that takes up no session makes none for a start that asks for that one only`() {
    val failure = started(agent(canResume = false), only = true).exceptionOrNull()
    assertTrue(failure is SessionNotResumed, "$failure")
    assertEquals(listOf("initialize"), methods())
    assertNotNull(started(agent(canResume = false), only = false).getOrNull())
  }

  @Test
  fun `a start for that session only keeps its id`() {
    assertEquals("s1" to true, started(agent(), only = true).getOrThrow())
    assertEquals(listOf("initialize", "session/resume"), methods())
  }
}
