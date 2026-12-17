package j3.agents

import j3.agents.acp.ProcessAgentConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class ProcessUpdatesTest {
  @TempDir lateinit var folder: Path

  /** The shell answers the greeting, opens a session, then reads one prompt and runs the test's script. */
  private fun process(scope: CoroutineScope, script: String): ProcessAgentConnection {
    val program = """
      request() {
        read -r line || exit 2
        id=$(printf '%s' "${'$'}line" | sed -n 's/.*"id":\([0-9]*\).*/\1/p')
      }
      result() { echo '{"jsonrpc":"2.0","id":'${'$'}id',"result":'"${'$'}1"'}'; }
      update() { echo '{"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"s1","update":'"${'$'}1"'}}'; }
      request
      result '{"protocolVersion":1,"agentCapabilities":{}}'
      request
      result '{"sessionId":"s1"}'
      request
      $script
    """.trimIndent()
    return ProcessAgentConnection(scope, mapOf("PATH" to "/usr/bin:/bin")) { _, _ -> listOf("/bin/sh", "-c", program) }
  }

  @Test
  fun modelAndEffortUpdatesReachTheRunningConnection() = agentTest { background ->
    val update = """{"sessionUpdate":"config_option_update","configOptions":[
      {"type":"select","id":"model","category":"model","name":"Model","currentValue":"b",
       "options":[{"value":"a","name":"A"},{"value":"b","name":"B"}]},
      {"type":"select","id":"effort","category":"thought_level","name":"Effort","currentValue":"high",
       "options":[{"value":"low","name":"Low"},{"value":"high","name":"High"}]}
    ]}""".replace("\n", "")
    val connection = process(background, """
      update '$update'
      result '{"stopReason":"end_turn"}'
      read -r line
    """)
    try {
      connection.start(folder)
      assertEquals(listOf(AgentEvent.TurnEnded("end_turn")), connection.prompt("list").toList())
      assertEquals(
        ModelsListed(listOf(ModelChoice("a", "A"), ModelChoice("b", "B")), "b",
                     listOf(ModelChoice("low", "Low"), ModelChoice("high", "High")), "high"),
        withTimeout(5_000) { connection.modelAnnouncements.firstOrNull() },
      )
    }
    finally {
      connection.close()
    }
  }
}
