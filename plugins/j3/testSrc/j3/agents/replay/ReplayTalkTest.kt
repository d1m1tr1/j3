package j3.agents.replay

import com.agentclientprotocol.model.EnvVariable
import com.agentclientprotocol.model.McpServer
import j3.talk.TalkHost
import j3.talk.ThreadFacts
import j3.talk.ToolServer
import j3.talk.bridgeCommand
import j3.talk.TALK_SECRET_ENV
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/** Replay's own start of the bridge: nothing of it is left running, whatever the server answered. */
@OptIn(ExperimentalPathApi::class)
class ReplayTalkTest {
  private val home: Path = Files.createTempDirectory(Path.of("/tmp"), "j3t")
  private val host = object : TalkHost {
    override fun facts(id: String) = ThreadFacts(id, "T", "Replay", "/p", j3.threads.ThreadState.IDLE, null, false)
    override fun all() = listOf(facts("a"), facts("b"))
    // A call that hangs, as one waiting for the user's answer does, until the test ends.
    override fun send(from: ThreadFacts, to: ThreadFacts, text: String, generation: Long?, replaces: String?): String {
      try { Thread.sleep(20_000) } catch (_: InterruptedException) {}
      return "x"
    }
    override fun read(of: ThreadFacts, last: Int) = "x"
  }
  private val server = ToolServer(home, host, proofMs = 500)

  @AfterEach
  fun after() {
    server.close()
    home.deleteRecursively()
  }

  private fun bridges(): List<ProcessHandle> = ProcessHandle.current().descendants().toList().filter { process ->
    process.isAlive && process.info().command().orElse("").let { it.endsWith("/nc") || it.endsWith("/cat") || it.endsWith("/sh") }
  }

  @Test
  fun `the look for left processes sees one`() {
    val cat = ProcessBuilder("/bin/cat").start()
    try {
      assertTrue(bridges().any { it.pid() == cat.pid() })
    }
    finally {
      cat.destroyForcibly()
    }
  }

  @Test
  fun `a refused bridge is ended with all its processes`() {
    server.open("a", "s".repeat(64))
    val bridge = bridgeCommand(home, "a")
    val stdio = McpServer.Stdio("j3", bridge[0], bridge.drop(1), listOf(EnvVariable(TALK_SECRET_ENV, "w".repeat(64))))
    val (_, failed) = ReplayTalk.call(stdio, "list_threads", JsonObject(emptyMap()), limitMs = 1_500)
    assertTrue(failed)
    Thread.sleep(300)
    assertEquals(emptyList<ProcessHandle>(), bridges().map { "${it.pid()} ${it.info().command().orElse("")}" })
  }

  @Test
  fun `a bridge whose call did not answer in time is ended with all its processes`() {
    val secret = "s".repeat(64)
    server.open("a", secret)
    val bridge = bridgeCommand(home, "a")
    val stdio = McpServer.Stdio("j3", bridge[0], bridge.drop(1), listOf(EnvVariable(TALK_SECRET_ENV, secret)))
    val arguments = kotlinx.serialization.json.buildJsonObject { put("to", kotlinx.serialization.json.JsonPrimitive("b")); put("text", kotlinx.serialization.json.JsonPrimitive("x")) }
    val (_, failed) = ReplayTalk.call(stdio, "send_message", arguments, limitMs = 1_500)
    assertTrue(failed)
    Thread.sleep(300)
    assertEquals(emptyList<ProcessHandle>(), bridges().map { "${it.pid()} ${it.info().command().orElse("")}" })
  }
}
