package j3.talk

import com.agentclientprotocol.model.McpServer
import j3.agents.AgentTools
import j3.agents.acp.toolServers
import j3.agents.replay.ReplayTalk
import j3.threads.ThreadState
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/** An agent's tools on Windows itself: the socket, who may open it, and the bridge j3 gives the agent. */
@EnabledOnOs(OS.WINDOWS)
@OptIn(ExperimentalPathApi::class)
class ToolsOnWindowsTest {
  private val home: Path = Files.createTempDirectory("j 3t")
  private val threads = listOf("a", "b").map { ThreadFacts(it, "Thread $it", "Replay", "/p", ThreadState.IDLE, null, false) }
  private val host = object : TalkHost {
    override fun facts(id: String) = threads.firstOrNull { it.id == id }
    override fun all() = threads
    override fun send(from: ThreadFacts, to: ThreadFacts, text: String, generation: Long?, replaces: String?) = "Delivered."
    override fun read(of: ThreadFacts, last: Int) = "read"
  }
  private val server = ToolServer(home, host)

  @AfterEach
  fun after() {
    server.close()
    home.deleteRecursively()
  }

  private fun given(secret: String): McpServer.Stdio =
    toolServers(AgentTools(bridgeCommand(home, "a"), bridgeEnvironment(secret))).single() as McpServer.Stdio

  @Test
  fun `a tool is called through the bridge as an agent starts it`() {
    val secret = newSecret()
    server.open("a", secret)
    val (text, failed) = ReplayTalk.call(given(secret), TOOL_LIST, JsonObject(emptyMap()), limitMs = 20_000)
    assertFalse(failed, text)
    assertTrue("Thread b" in text, text)
    // Another session's secret opens nothing.
    assertTrue(ReplayTalk.call(given(newSecret()), TOOL_LIST, JsonObject(emptyMap()), limitMs = 20_000).second)
  }

  @Test
  fun `the folder and the socket are the user's alone, and the socket is made anew`() {
    server.open("a", newSecret())
    j3.keepForOwner(runFolder(home), j3.OwnKind.FOLDER)
    j3.keepForOwner(talkSocket(home, "a"), j3.OwnKind.SOCKET)
    val secret = newSecret()
    server.open("a", secret)
    assertFalse(ReplayTalk.call(given(secret), TOOL_LIST, JsonObject(emptyMap()), limitMs = 20_000).second)
    server.close("a")
    assertFalse(Files.exists(talkSocket(home, "a"), java.nio.file.LinkOption.NOFOLLOW_LINKS))
  }

  @Test
  fun `a run folder that is a junction gives no tools`() {
    val real = Files.createDirectory(home.resolve("real"))
    assertEquals(0, ProcessBuilder("cmd", "/d", "/c", "mklink", "/J", "${runFolder(home)}", "$real").redirectErrorStream(true).start().also { it.inputStream.readAllBytes() }.waitFor())
    assertThrows<IOException> { server.open("a", newSecret()) }
    Files.delete(runFolder(home))
  }
}
