package j3.agents.acp

import j3.agents.AgentEvent
import j3.agents.agentTest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** An idle agent is closed in one step with the last look at it (#90, Task 9). The agent is a fake program. */
class AcpIdleCloseTest {
  /** A program that answers the agent protocol, and writes what the test gives it ([says]) with no prompt. */
  private class Fake(private val folder: Path) {
    private val go = folder.resolve("go")
    private val said = folder.resolve("said")
    private val wake = folder.resolve("wake").also {
      assertEquals(0, ProcessBuilder("mkfifo", it.toString()).start().waitFor())
    }
    val program: Path = folder.resolve("agent.sh").also {
      Files.writeString(it, """#!/bin/sh
exec 3<>'$wake'
( while IFS= read -r _ <&3; do
    if [ -e '$go' ]; then /bin/cat '$go'; /bin/rm '$go'; : > '$said'; fi
  done ) &
while read line; do
  id=$(printf '%s' "${'$'}line" | sed -n 's/.*"id":\([0-9]*\).*/\1/p')
  method=$(printf '%s' "${'$'}line" | sed -n 's/.*"method":"\([^"]*\)".*/\1/p')
  case "${'$'}method" in
    initialize) echo '{"jsonrpc":"2.0","id":'${'$'}id',"result":{"protocolVersion":1,"agentCapabilities":{"sessionCapabilities":{"resume":{}}}}}' ;;
    session/new) echo '{"jsonrpc":"2.0","id":'${'$'}id',"result":{"sessionId":"s1"}}' ;;
    session/prompt)
      if [ -e '$folder/launches' ]; then /bin/cat '$folder/launches'; fi
      echo '{"jsonrpc":"2.0","id":'${'$'}id',"result":{"stopReason":"end_turn"}}' ;;
  esac
done
""")
      it.toFile().setExecutable(true)
    }

    fun update(body: String) = """{"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"s1","update":$body}}"""
    fun chunk(text: String) = update("""{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"$text"}}""") + "\n"

    /** The program has written [text] when this returns: it is in the pipe, or read. */
    suspend fun says(text: String) {
      Files.deleteIfExists(said)
      Files.writeString(folder.resolve("next"), text)
      Files.move(folder.resolve("next"), go, StandardCopyOption.ATOMIC_MOVE)
      Files.writeString(wake, "1\n")
      withTimeout(10_000) { while (!Files.exists(said)) delay(1) }
    }
  }

  private fun idleTest(folder: Path, body: suspend CoroutineScope.(ProcessAgentConnection, Fake) -> Unit) = agentTest { scope ->
    val fake = Fake(folder)
    val connection = ProcessAgentConnection(scope, mapOf("PATH" to "/usr/bin:/bin")) { _, _ -> listOf(fake.program.toString()) }
    try {
      assertFalse(connection.closeIfIdle(), "it has not started")
      assertTrue(connection.start(folder).canResume)
      body(connection, fake)
    }
    finally {
      connection.close()
    }
  }

  private suspend fun ProcessAgentConnection.asks(text: String) = withTimeout(10_000) { prompt(text).toList() }

  /** Longer than an agent must have been quiet. */
  private suspend fun quiet() = delay(QUIET_MS + 100)

  @Test
  fun `a quiet agent is closed, once`(@TempDir folder: Path) = idleTest(folder) { connection, _ ->
    connection.asks("go")
    assertFalse(connection.closeIfIdle(), "it answered a moment ago")
    quiet()
    assertTrue(connection.closeIfIdle())
    assertTrue(withTimeout(10_000) { while (connection.ended?.isDone != true) delay(5); connection.ended!!.get().allEnded })
    assertFalse(connection.closeIfIdle())
    assertNull(connection.takeOwnTurn())
  }

  @Test
  fun `what the agent wrote a moment ago keeps it open, and it takes the next prompt`(@TempDir folder: Path) = idleTest(folder) { connection, fake ->
    quiet()
    // Nothing of the kinds that open a turn: only that it speaks.
    fake.says(fake.update("""{"sessionUpdate":"available_commands_update","availableCommands":[]}""") + "\n")
    assertFalse(connection.closeIfIdle())
    assertEquals(AgentEvent.TurnEnded("end_turn"), connection.asks("next").last())
    quiet()
    assertTrue(connection.closeIfIdle())
  }

  @Test
  fun `half a line keeps it open for as long as the rest is missing`(@TempDir folder: Path) = idleTest(folder) { connection, fake ->
    val line = fake.chunk("by itself")
    fake.says(line.take(40))
    quiet()
    assertFalse(connection.closeIfIdle())
    fake.says(line.drop(40))
    withTimeout(10_000) { connection.ownTurnSignals.first() }
    assertNotNull(connection.takeOwnTurn())
  }

  @Test
  fun `an own turn keeps it open, taken or not, until it has its end`(@TempDir folder: Path) = idleTest(folder) { connection, fake ->
    fake.says(fake.chunk("by itself"))
    quiet()
    assertFalse(connection.closeIfIdle(), "nobody took it")
    val turn = connection.takeOwnTurn()!!
    assertFalse(connection.closeIfIdle(), "it is open")
    turn.end()
    assertTrue(connection.closeIfIdle())
  }

  @Test
  fun `an open background call keeps it open until its end was told`(@TempDir folder: Path) = idleTest(folder) { connection, fake ->
    Files.writeString(folder.resolve("launches"), listOf(
      """{"sessionUpdate":"tool_call","toolCallId":"agent-1","title":"Task","kind":"think","status":"pending","_meta":{"claudeCode":{"toolName":"Agent"}}}""",
      """{"sessionUpdate":"tool_call_update","toolCallId":"agent-1","_meta":{"claudeCode":{"toolResponse":{"isAsync":true,"agentId":"a2c56e17aeb4150b0"},"toolName":"Agent"}}}""",
    ).joinToString("") { fake.update(it) + "\n" })
    connection.asks("go")
    quiet()
    assertFalse(connection.closeIfIdle())
    connection.backgroundAgentEnded("agent-1")
    assertTrue(connection.closeIfIdle())
  }

  @Test
  fun `a line that came while its reader was busy is seen before the agent is closed`(@TempDir folder: Path) = idleTest(folder) { connection, fake ->
    // Each time in the moment before the look: it is in the pipe, or on its way through it.
    repeat(5) {
      quiet()
      fake.says(fake.update("""{"sessionUpdate":"available_commands_update","availableCommands":[]}""") + "\n")
      assertFalse(connection.closeIfIdle())
    }
  }
}
