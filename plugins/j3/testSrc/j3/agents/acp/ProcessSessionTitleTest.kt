package j3.agents.acp

import j3.agents.AgentConnection
import j3.agents.AgentEvent
import j3.agents.agentTest
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

class ProcessSessionTitleTest {
  @Test
  fun `ProcessAgentConnection forwards canSetTitle and setTitle to a real fake ACP process and clears them after close`() = agentTest { bg ->
    val dir = Files.createTempDirectory("j3-acp-title")
    val receivedFile = dir.resolve("set_title.json")
    val script = dir.resolve("fake-acp.py")
    Files.writeString(
      script,
      """
      #!/usr/bin/env python3
      import json, sys
      for line in sys.stdin:
          msg = json.loads(line)
          mid = msg.get("id")
          method = msg.get("method")
          if method == "initialize":
              print(json.dumps({"jsonrpc":"2.0","id":mid,"result":{"protocolVersion":1,"agentCapabilities":{"sessionCapabilities":{"title":{}}}}}), flush=True)
          elif method == "session/new":
              print(json.dumps({"jsonrpc":"2.0","id":mid,"result":{"sessionId":"sess-42","modes":{"currentModeId":"default","availableModes":[{"id":"default","name":"Default"}]}}}), flush=True)
          elif method == "session/set_title":
              with open(${"\"${receivedFile.toString().replace("\\", "\\\\")}\""}, "w") as f:
                  json.dump(msg.get("params"), f)
              print(json.dumps({"jsonrpc":"2.0","id":mid,"result":{}}), flush=True)
          elif method == "session/prompt":
              print(json.dumps({"jsonrpc":"2.0","id":mid,"result":{"stopReason":"end_turn"}}), flush=True)
      """.trimIndent() + "\n",
    )
    script.toFile().setExecutable(true)
    val conn = ProcessAgentConnection(bg, emptyMap()) { _, _ -> listOf("/usr/bin/python3", script.toString()) }
    try {
      assertFalse(conn.canSetTitle, "canSetTitle must be false before start")
      assertFalse(conn.setTitle("Too early"))
      val info = conn.start(dir, resumeSessionId = null) {}
      assertEquals("sess-42", info.sessionId)
      assertTrue(conn.canSetTitle, "canSetTitle must be forwarded from fake process")
      assertTrue(conn.setTitle("Renamed Session"))
      val params = Json.parseToJsonElement(Files.readString(receivedFile)).jsonObject
      assertEquals("sess-42", params["sessionId"]?.jsonPrimitive?.content)
      assertEquals("Renamed Session", params["title"]?.jsonPrimitive?.content)
      conn.close()
      assertFalse(conn.canSetTitle, "canSetTitle must be false after close")
      assertFalse(conn.setTitle("After close"))
    }
    finally {
      conn.close()
      dir.toFile().deleteRecursively()
    }
  }

  /** A member with a default body that the wrapper does not pass on is dead for every real agent, and a test with a made-up [AgentConnection] cannot see it. No exceptions. */
  @Test
  fun `ProcessAgentConnection overrides every member of AgentConnection`() {
    fun members(type: Class<*>) = type.declaredMethods
      .filter { !it.isBridge && !it.isSynthetic && !it.name.contains("$") }
      .map { m -> m.name + m.parameterTypes.joinToString(", ", "(", ")") { it.name } }
      .toSet()
    val declared = members(AgentConnection::class.java)
    assertTrue(declared.any { it.startsWith("setTitle(") }, "the members were read: $declared")
    assertEquals(emptyList<String>(), (declared - members(ProcessAgentConnection::class.java)).sorted())
  }
}
