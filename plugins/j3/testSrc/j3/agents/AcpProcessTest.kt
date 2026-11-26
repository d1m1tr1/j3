package j3.agents

import j3.agents.acp.startAgentProcess
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.nio.file.Path

class AcpProcessTest {
  @Test
  fun `a process that exits reports its code`() = agentTest { background ->
    val exit = CompletableDeferred<Int>()
    startAgentProcess(background, listOf("/bin/sh", "-c", "exit 3"), Path.of("/tmp"), emptyMap()) { exit.complete(it) }
    assertEquals(3, exit.await())
  }

  @Test
  fun `ending the scope stops the process and its children`() = agentTest { background ->
    val scope = CoroutineScope(background.coroutineContext + SupervisorJob())
    val exit = CompletableDeferred<Int>()
    val marker = "j3-test-child-" + System.nanoTime()
    // The shell starts a child and waits for it, the way the Claude adapter runs the claude program.
    startAgentProcess(scope, listOf("/bin/sh", "-c", "/bin/sh -c 'exec -a $marker sleep 60' & wait"), Path.of("/tmp"), emptyMap()) { exit.complete(it) }
    delay(300)
    val alive = ProcessHandle.allProcesses().filter { it.info().commandLine().orElse("").contains(marker) }.count()
    assertEquals(1, alive, "the child process must exist before the scope ends, or this test proves nothing")
    scope.cancel()
    withTimeout(5_000) { exit.await() }
    delay(300)
    val survivors = ProcessHandle.allProcesses().filter { it.info().commandLine().orElse("").contains(marker) }.count()
    assertEquals(0, survivors)
  }

  @Test
  fun `a missing command fails with a plain message`() = agentTest { background ->
    val error = runCatching { startAgentProcess(background, listOf("/nonexistent/agent"), Path.of("/tmp"), emptyMap()) {} }.exceptionOrNull()
    assertEquals("Could not start the agent: /nonexistent/agent was not found.", error?.message)
  }

  @Test
  fun `a missing working folder fails with a plain message`() = agentTest { background ->
    val error = runCatching { startAgentProcess(background, listOf("/bin/sh"), Path.of("/nonexistent/folder"), emptyMap()) {} }.exceptionOrNull()
    assertEquals("Could not start the agent: the folder /nonexistent/folder does not exist.", error?.message)
  }
}

class ProcessAgentConnectionTest {
  @Test
  fun `the command resolver can report what it is doing`() = agentTest { background ->
    val seen = java.util.concurrent.CopyOnWriteArrayList<String>()
    val connection = j3.agents.acp.ProcessAgentConnection(background, emptyMap()) { _, onStatus ->
      onStatus("Downloading…")
      listOf("/bin/sh", "-c", "exit 7")
    }
    runCatching { connection.start(Path.of("/tmp"), null) { seen += it } }
    assertEquals(listOf("Downloading…"), seen.toList())
    connection.close()
  }


  @Test
  fun `an agent process that dies before answering fails the start with its exit code`() = agentTest { background ->
    val connection = j3.agents.acp.ProcessAgentConnection(background, emptyMap()) { _, _ -> listOf("/bin/sh", "-c", "exit 7") }
    val error = runCatching { connection.start(Path.of("/tmp")) }.exceptionOrNull()
    assertEquals("Agent process exited (code 7)", error?.message)
    connection.close()
  }

  @Test
  fun `a command that cannot be resolved fails the start with the resolver's message`() = agentTest { background ->
    val connection = j3.agents.acp.ProcessAgentConnection(background, emptyMap()) { _, _ -> throw AgentInstallException("Could not download the Claude agent: timeout") }
    val error = runCatching { connection.start(Path.of("/tmp")) }.exceptionOrNull()
    assertEquals("Could not download the Claude agent: timeout", error?.message)
  }
}
