package j3.agents.acp

import j3.agents.AgentEvent
import j3.agents.agentTest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.toList
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** #89: what the Codex adapter does since 2.17.0, on the wire. */
class AcpCodexAdapterTest {
  @TempDir lateinit var folder: Path

  /**
   * An agent that gives its [name] and starts a session in the mode `workspace-write`. It writes each mode that it is
   * told in the file `modes`, and answers a prompt with [turn].
   */
  private fun agent(scope: CoroutineScope, name: String, turn: String = "result '{\"stopReason\":\"end_turn\"}'"): ProcessAgentConnection {
    val program = """
      result() { echo '{"jsonrpc":"2.0","id":'${'$'}id',"result":'"${'$'}1"'}'; }
      error() { echo '{"jsonrpc":"2.0","id":'${'$'}id',"error":'"${'$'}1"'}'; }
      update() { echo '{"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"s1","update":'"${'$'}1"'}}'; }
      while read -r line; do
        id=${'$'}(printf '%s' "${'$'}line" | sed -n 's/.*"id":\([0-9]*\).*/\1/p')
        case "${'$'}line" in
          *'"initialize"'*) result '{"protocolVersion":1,"agentInfo":{"name":"$name","version":"2.17.0"},"agentCapabilities":{}}' ;;
          *'"session/new"'*) result '{"sessionId":"s1","modes":{"currentModeId":"workspace-write","availableModes":[{"id":"read-only","name":"R"},{"id":"workspace-write","name":"W"}]}}' ;;
          *'"session/set_mode"'*) printf '%s\n' "${'$'}line" | sed 's/.*"modeId":"\([a-z-]*\)".*/\1/' >> '${folder.resolve("modes")}'; result '{}' ;;
          *'"session/prompt"'*) $turn ;;
        esac
      done
    """.trimIndent()
    return ProcessAgentConnection(scope, mapOf("PATH" to "/usr/bin:/bin")) { _, _ -> listOf("/bin/sh", "-c", program) }
  }

  private fun told(): List<String> = folder.resolve("modes").let { if (Files.exists(it)) Files.readAllLines(it) else emptyList() }

  @Test
  fun `Codex is told its mode once, also when its session starts in that mode`() = agentTest { scope ->
    // The adapter reads the mode from the sandbox of the user's configuration, and then runs with the approvals of
    // that configuration until it is told a mode.
    val connection = agent(scope, "@agentclientprotocol/codex-acp")
    try {
      connection.start(folder)
      assertTrue(connection.selectMode("workspace-write"))
      assertEquals(listOf("workspace-write"), told())
      assertTrue(connection.selectMode("workspace-write"))
      assertEquals(listOf("workspace-write"), told())
    }
    finally {
      connection.close()
    }
  }

  @Test
  fun `another agent that starts in the mode is not told it`() = agentTest { scope ->
    val connection = agent(scope, "other")
    try {
      connection.start(folder)
      assertTrue(connection.selectMode("workspace-write"))
      assertEquals(emptyList<String>(), told())
    }
    finally {
      connection.close()
    }
  }

  private val call = """update '{"sessionUpdate":"tool_call","toolCallId":"c1","title":"npm test","kind":"execute","status":"in_progress","rawInput":{"command":"/bin/zsh -lc \"npm test\"","cwd":"/w"}}'
          update '{"sessionUpdate":"tool_call_update","toolCallId":"c1","status":"completed","rawInput":{"command":"/bin/zsh -lc \"npm test\"","cwd":"/w"}}'
          result '{"stopReason":"end_turn"}'"""

  @Test
  fun `the command of Codex is the one its shell is given`() = agentTest { scope ->
    val connection = agent(scope, "@agentclientprotocol/codex-acp", call)
    try {
      connection.start(folder)
      val events = connection.prompt("go").toList()
      assertEquals("npm test", events.filterIsInstance<AgentEvent.ToolCallStarted>().single().command)
      assertEquals(listOf("npm test"), events.filterIsInstance<AgentEvent.ToolCallUpdated>().mapNotNull { it.command })
    }
    finally {
      connection.close()
    }
  }

  @Test
  fun `the command of another agent stays as it is`() = agentTest { scope ->
    val connection = agent(scope, "other", call)
    try {
      connection.start(folder)
      assertEquals("/bin/zsh -lc \"npm test\"", connection.prompt("go").toList().filterIsInstance<AgentEvent.ToolCallStarted>().single().command)
    }
    finally {
      connection.close()
    }
  }

  @Test
  fun `a turn that failed says what the agent says of it, not Internal error`() = agentTest { scope ->
    val connection = agent(scope, "@agentclientprotocol/codex-acp", """error '{"code":-32603,"message":"Internal error","data":{"message":"Codex turn failed."}}'""")
    try {
      connection.start(folder)
      assertEquals(listOf<AgentEvent>(AgentEvent.Failed("Codex turn failed.")), connection.prompt("go").toList())
    }
    finally {
      connection.close()
    }
  }

  @Test
  fun `a command is taken out of its shell only when it is one quoted word`() {
    for ((given, shown) in listOf(
      "/bin/zsh -lc 'npm test'" to "npm test",
      "/usr/bin/bash -lc \"npm test\"" to "npm test",
      "/bin/bash -c ls" to "ls",
      "/bin/zsh -lc \"echo \\\"a\\\" \\\$HOME\"" to "echo \"a\" \$HOME",
      "/bin/zsh -lc 'it'\"'\"'s'" to "it's",
      "/bin/zsh -lc \"it's\"'!'" to "it's!",
      "/bin/zsh -lc 'a\nb'" to "a\nb",
    )) assertEquals(shown, withoutShell(given), given)
    for (kept in listOf(
      "npm test", "/bin/zsh -lc", "/bin/zsh -lc ''", "/bin/zsh -lc 'a' b", "/bin/zsh -lc 'a' && rm x", "/bin/zsh -lc 'a'; rm x", "/bin/zsh -lc 'a", "/bin/zsh -lc \"a",
      "/bin/zsh -lc \"\$(rm x)\"", "/bin/zsh -lc \"`rm x`\"", "/bin/zsh -lc \$X", "/bin/zsh -lc a*", "/bin/zsh -x 'a'", "/bin/fish -lc 'a'", "zshx -lc 'a'", "X=1 bash -lc 'a'", "/bin/zsh -lc a\\",
      "/bin/zsh -lc 'a'\nrm x", "/bin/zsh -lc \"rm 'report\\\n.txt'\"", "/tmp/project/bash -lc 'a'", "bash -lc 'a'", "./zsh -lc 'a'", "/bin/../tmp/zsh -lc 'a'",
    )) assertEquals(kept, withoutShell(kept))
  }

  @Test
  fun `a background command of Codex is named by what its shell is given`() {
    val input = kotlinx.serialization.json.Json.parseToJsonElement("""{"command":"/bin/zsh -lc 'npm run dev'"}""")
    assertEquals("npm run dev", codexCall("c1", "npm run dev", "execute", j3.agents.ToolStatus.RUNNING, input).command)
  }
}
