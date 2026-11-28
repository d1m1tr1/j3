package j3.dev

import j3.agents.AgentDefinition
import j3.agents.acp.ProcessAgentConnection
import j3.agents.agentTest
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class AgentStartTest {
  /**
   * A program that answers `initialize` as [info] and opens a session, with a helper beside it that is not its
   * child. Whatever it is sent after that is noted in `extra.txt`.
   */
  private fun agent(folder: Path, info: String): AgentDefinition {
    val file = folder.resolve("agent.sh")
    val id = """id=$(printf '%s' "${'$'}line" | sed -n 's/.*"id":\([0-9]*\).*/\1/p')"""
    Files.writeString(file, """#!/bin/sh
(/bin/sleep 60 & echo ${'$'}! > '${folder.resolve("helper.pid")}')
read line; $id
echo '{"jsonrpc":"2.0","id":'${'$'}id',"result":{"protocolVersion":1,"agentCapabilities":{},"agentInfo":$info}}'
read line; $id
echo '{"jsonrpc":"2.0","id":'${'$'}id',"result":{"sessionId":"s1"}}'
while read line; do echo "${'$'}line" >> '${folder.resolve("extra.txt")}'; done
""")
    file.toFile().setExecutable(true)
    return AgentDefinition("test", "Test") { scope -> ProcessAgentConnection(scope, mapOf("PATH" to "/usr/bin:/bin")) { _, _ -> listOf(file.toString()) } }
  }

  @Test
  fun `an agent is started, greeted and stopped, and its helper is gone`(@TempDir folder: Path) = agentTest { background ->
    val work = Files.createDirectory(folder.resolve("work"))
    val report = agentStart(agent(folder, """{"name":"test-agent","version":"1.2.3"}"""), work, background)
    val helper = ProcessHandle.of(Files.readString(folder.resolve("helper.pid")).trim().toLong())
    try {
      assertTrue(report.started)
      assertTrue(report.grouped)
      assertEquals("test-agent, version 1.2.3", report.handshake)
      assertEquals(0, report.alive, report.line())
      assertTrue(report.stopMs != null && report.stopMs < 10_000, report.line())
      assertFalse(helper.map { it.isAlive }.orElse(false))
      assertFalse(Files.exists(folder.resolve("extra.txt")), "nothing is sent after the session is open")
      assertTrue(report.line().startsWith("started=yes group-launcher=yes handshake=[ok: test-agent, version 1.2.3] family of 2 stopped in "), report.line())
      assertTrue(report.line().endsWith(" alive-after=0"), report.line())
    }
    finally {
      helper.ifPresent { it.destroyForcibly() }
    }
  }

  @Test
  fun `a cancel after the session is open stops the agent and its helper`(@TempDir folder: Path) = agentTest { background ->
    val work = Files.createDirectory(folder.resolve("work"))
    val open = kotlinx.coroutines.CompletableDeferred<Unit>()
    val command = launch {
      agentStart(agent(folder, """{"name":"test-agent","version":"1.2.3"}"""), work, background, afterStart = {
        open.complete(Unit)
        kotlinx.coroutines.awaitCancellation()
      })
    }
    open.await()
    val helper = ProcessHandle.of(Files.readString(folder.resolve("helper.pid")).trim().toLong())
    // The helper's parent is gone: the agent is found as the one that runs the script.
    val agents = ProcessHandle.allProcesses().filter { it.info().commandLine().orElse("").contains(folder.resolve("agent.sh").toString()) }.toList()
    try {
      assertTrue(helper.map { it.isAlive }.orElse(false), "the helper must run before the cancel, or this test proves nothing")
      assertTrue(agents.isNotEmpty(), "the agent must run before the cancel, or this test proves nothing")
      command.cancelAndJoin()
      kotlinx.coroutines.withTimeout(8_000) { while (helper.map { it.isAlive }.orElse(false) || agents.any { it.isAlive }) kotlinx.coroutines.delay(50) }
    }
    finally {
      helper.ifPresent { it.destroyForcibly() }
      agents.forEach { it.destroyForcibly() }
    }
  }

  @Test
  fun `when the group cannot be listed, the report does not say that nothing is left`(@TempDir folder: Path) = agentTest { background ->
    val work = Files.createDirectory(folder.resolve("work"))
    val report = agentStart(agent(folder, """{"name":"test-agent","version":"1.2.3"}"""), work, background, listGroup = { null }, stopLimitMs = 300)
    val helper = ProcessHandle.of(Files.readString(folder.resolve("helper.pid")).trim().toLong())
    try {
      assertTrue(report.started)
      assertEquals(null, report.alive)
      assertEquals(null, report.stopMs)
      assertTrue(report.line().endsWith(" not stopped within 300 ms alive-after=not verified"), report.line())
      // The agent was stopped all the same: only the look afterwards failed.
      kotlinx.coroutines.withTimeout(8_000) { while (helper.map { it.isAlive }.orElse(false)) kotlinx.coroutines.delay(50) }
    }
    finally {
      helper.ifPresent { it.destroyForcibly() }
    }
  }

  @Test
  fun `the agent's own words are not repeated`(@TempDir folder: Path) = agentTest { background ->
    val work = Files.createDirectory(folder.resolve("work"))
    val report = agentStart(agent(folder, """{"name":"Hello there, please sign in at once!","version":"sk-secret"}"""), work, background)
    assertEquals("an agent, version not shown", report.handshake)
  }

  @Test
  fun `an agent that does not start is reported as not started`(@TempDir folder: Path) = agentTest { background ->
    val gone = AgentDefinition("test", "Test") { scope -> ProcessAgentConnection(scope, emptyMap()) { _, _ -> listOf(folder.resolve("none").toString()) } }
    val report = agentStart(gone, folder, background)
    assertFalse(report.started)
    assertFalse(report.grouped)
    assertEquals(0, report.alive)
    assertTrue(report.line().startsWith("started=no group-launcher=no handshake=[failed: "), report.line())
  }
}
