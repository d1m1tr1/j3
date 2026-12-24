package j3.agents.acp

import j3.agents.AgentTools
import j3.agents.agentTest
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

/** Everybody on the computer can read the arguments of a process. The key of j3's tools is in none (#90, Task 20). It proves j3's own part: the real adapters are looked at in the trial. */
@DisabledOnOs(OS.WINDOWS)
class NoKeyInArgumentsTest {
  private fun script(file: Path, text: String): Path {
    Files.writeString(file, "#!/bin/sh\n" + text.trimIndent() + "\n")
    check(file.toFile().setExecutable(true))
    return file
  }

  /** The words of the processes [pids], as `ps` shows them to everybody. */
  private fun arguments(pids: List<Long>): List<String> {
    val ps = ProcessBuilder("ps", "-ww", "-o", "args=", "-p", pids.joinToString(",")).redirectErrorStream(true).start()
    return ps.inputStream.bufferedReader().readLines().also { check(ps.waitFor() == 0) }
  }

  /** Starts a fake adapter with j3's own start. It starts a fake program, and that one the tool server that it was given, as real ones do. [inArguments]: it passes the key on in the arguments. */
  private fun run(dir: Path, inArguments: Boolean, look: (secret: String, arguments: List<String>) -> Unit) = agentTest { scope ->
    val secret = "key-" + UUID.randomUUID()
    val server = script(dir.resolve("tool-server"), """
      printf '%s' "${'$'}J3_TEST_SECRET" > '$dir/got.tmp'
      /bin/mv '$dir/got.tmp' '$dir/got'
      /bin/sleep 60 & wait
    """)
    val program = script(dir.resolve("program"), "'$server' ${if (inArguments) "\"${'$'}J3_TEST_SECRET\"" else ""} & wait")
    val adapter = script(dir.resolve("adapter"), """
      while IFS= read -r line; do
        case "${'$'}line" in
          *'"method":"initialize"'*) n=1; result='{"protocolVersion":1,"agentCapabilities":{}}';;
          *'"method":"session/new"'*) n=2; result='{"sessionId":"s"}'
            J3_TEST_SECRET=${'$'}(printf '%s' "${'$'}line" | sed -n 's/.*"name":"J3_TEST_SECRET","value":"\([^"]*\)".*/\1/p') '$program' < /dev/null > /dev/null 2>&1 &;;
          *) continue;;
        esac
        id=${'$'}(printf '%s' "${'$'}line" | sed -n 's/.*"id":\([0-9][0-9]*\).*/\1/p')
        printf '{"jsonrpc":"2.0","id":%s,"result":%s}\n' "${'$'}id" "${'$'}result"
      done
    """)
    val connection = ProcessAgentConnection(scope, System.getenv()) { _, _ -> listOf("$adapter") }
    try {
      withTimeout(20_000) {
        connection.start(dir, null, {}, AgentTools(listOf("$server"), mapOf("J3_TEST_SECRET" to secret)))
        while (!Files.exists(dir.resolve("got"))) delay(20)
      }
      // The key came by the environment: the look is for the right thing.
      assertEquals(secret, Files.readString(dir.resolve("got")))
      val pid = connection.agentProcess!!.identity.pid
      val pids = listOf(pid) + ProcessHandle.of(pid).get().descendants().map { it.pid() }.toList()
      val arguments = arguments(pids)
      for (each in listOf(adapter, program, server)) assertTrue(arguments.any { "$each" in it }, "$each is not among the processes: ${arguments.size}")
      look(secret, arguments)
    }
    finally {
      connection.close()
    }
  }

  @Test
  fun `no process that j3 starts for an agent has the key of its tools in its arguments`(@TempDir dir: Path) =
    run(dir.toRealPath(), inArguments = false) { secret, arguments -> assertFalse(arguments.any { secret in it }, "a process shows the key") }

  @Test
  fun `the look finds a key that stands in the arguments`(@TempDir dir: Path) =
    run(dir.toRealPath(), inArguments = true) { secret, arguments -> assertTrue(arguments.any { secret in it }) }
}
