package j3.agents.acp

import com.agentclientprotocol.model.NewSessionRequest
import com.agentclientprotocol.rpc.ACPJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

/**
 * What a session is given as its tool server, on the wire. The handshakes of 2026-12-02 and 2026-12-23 read both adapters' schemas:
 * Claude's (0.119.2) takes a stdio server with `"type": "stdio"` or without `type`; Codex's (2.17.0) takes either and
 * needs the command as a whole path.
 */
class AcpToolServersTest {
  @Test
  fun `the bridge goes to the agent as one stdio server named j3, with its whole path, the secret in its environment only`() {
    assertEquals(emptyList<Any>(), toolServers(null))
    assertEquals(emptyList<Any>(), toolServers(j3.agents.AgentTools(emptyList())))
    assertEquals(emptyList<Any>(), toolServers(j3.agents.AgentTools(listOf("nc", "-U", "/tmp/x.sock"))), "a command that is no whole path is not handed over")
    @OptIn(com.agentclientprotocol.annotations.UnstableApi::class)
    val wire = ACPJson.encodeToString(NewSessionRequest.serializer(), NewSessionRequest("/w", toolServers(j3.agents.AgentTools(listOf("/bin/sh", "-c", "script", "j3-talk", "/tmp/j3/run/talk-a.sock"), mapOf("J3_TALK_SECRET" to "s3cr3t")))))
    val servers = Json.parseToJsonElement(wire).jsonObject["mcpServers"]!!.jsonArray
    assertEquals(
      Json.parseToJsonElement("""{"type":"stdio","name":"j3","command":"/bin/sh","args":["-c","script","j3-talk","/tmp/j3/run/talk-a.sock"],"env":[{"name":"J3_TALK_SECRET","value":"s3cr3t"}]}"""),
      servers.single(),
    )
    assertFalse(j3.agents.AgentTools(listOf("/bin/sh"), mapOf("J3_TALK_SECRET" to "s3cr3t")).toString().contains("s3cr3t"))
  }

  @Test
  fun `on Windows the whole path of the bridge has a drive, and its arguments go as they are`() {
    val argv = listOf("C:\\Program Files\\j3\\jbr\\bin\\java.exe", "-cp", "C:\\Program Files\\j3\\lib\\j3-bridge.jar", "j3.talk.Bridge", "C:\\Users\\Ann Lee\\.j3\\run\\talk-a.sock")
    val server = toolServers(j3.agents.AgentTools(argv), windows = true).single() as com.agentclientprotocol.model.McpServer.Stdio
    assertEquals(argv, listOf(server.command) + server.args)
    assertEquals(emptyList<Any>(), toolServers(j3.agents.AgentTools(listOf("java.exe")), windows = true))
    assertEquals(emptyList<Any>(), toolServers(j3.agents.AgentTools(listOf("/bin/sh")), windows = true), "a path of another system")
    assertEquals(emptyList<Any>(), toolServers(j3.agents.AgentTools(argv), windows = false))
  }

  @Test
  fun `a resume that fails starts the new session with a fresh secret`() = j3.agents.agentTest { background ->
    val seen = java.util.concurrent.CopyOnWriteArrayList<String>()
    j3.agents.replay.ReplayAgent.onTools = { server -> seen += server.env.joinToString { it.value } }
    try {
      val second = j3.agents.AgentTools(listOf("/usr/bin/true"), mapOf("J3_TALK_SECRET" to "second"))
      val first = j3.agents.AgentTools(listOf("/usr/bin/true"), mapOf("J3_TALK_SECRET" to "first"), renew = { second })
      val connection = j3.agents.replay.ReplayAgent.connect(background)
      connection.start(java.nio.file.Path.of("/tmp"), "a-session-nobody-knows", {}, first)
      assertEquals(listOf("second"), seen, "the new session got the fresh secret, never the one of the failed resume")
      connection.close()
    }
    finally {
      j3.agents.replay.ReplayAgent.onTools = null
    }
  }
}
