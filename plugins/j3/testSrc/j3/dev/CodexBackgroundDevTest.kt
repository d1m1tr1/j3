package j3.dev

import j3.agents.AgentConnection
import j3.agents.AgentEnd
import j3.agents.AgentEvent
import j3.agents.PermissionChoice
import j3.agents.SessionInfo
import j3.agents.acp.ProcessWire
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CompletableFuture

class CodexBackgroundDevTest {
  @TempDir lateinit var user: Path

  @Test
  fun guard() {
    assertTrue("codex-background-real" in DEV_HOME_ONLY)
    assertTrue(devLimitMs("codex-background-real") > 300_000)
    runBlocking {
      val home = Files.createDirectory(user.resolve(".j3-dev"))
      val other = Files.createDirectory(user.resolve("other"))
      val link = Files.createSymbolicLink(user.resolve(".j3-dev-link"), other)
      Files.createSymbolicLink(home.resolve("scratch"), other)
      for (bad in listOf(user.resolve(".j3"), other, link, home)) {
        assertTrue(runCodexProbe(bad, user, 1) { error("must not connect") }.contains("refused"))
      }
      assertFalse(Files.exists(other.resolve("codex-background")))
      assertFalse(Files.exists(other.resolve("codex-background-wire.txt")))
    }
  }

  @Test
  fun alternateHomeIsRefusedEvenWhenTheDefaultNamePointsToIt() {
    val alternate = Files.createDirectory(user.resolve(".j3-dev-other"))
    val link = Files.createSymbolicLink(user.resolve(".j3-dev"), alternate)
    for (home in listOf(alternate, link)) {
      val result = runBlocking { runCodexProbe(home, user, 1) { error("must not connect") } }
      assertTrue(result.contains("refused"), result)
      assertFalse(Files.exists(alternate.resolve("scratch")))
      assertFalse(Files.exists(alternate.resolve("codex-background-wire.txt")))
    }
  }

  @Test
  fun existingFilesAreKept() {
    runBlocking {
      val home = Files.createDirectory(user.resolve(".j3-dev"))
      val scratch = Files.createDirectories(home.resolve("scratch/codex-background"))
      val keep = Files.writeString(scratch.resolve("keep"), "old")
      assertTrue(runCodexProbe(home, user, 1) { error("must not connect") }.contains("refused"))
      assertEquals("old", Files.readString(keep))
      val second = Files.createDirectories(user.resolve("second/.j3-dev"))
      Files.createSymbolicLink(second.resolve("codex-background-wire.txt"), keep)
      assertTrue(runCodexProbe(second, second.parent, 1) { error("must not connect") }.contains("refused"))
      assertEquals("old", Files.readString(keep))
    }
  }

  private val choices = listOf(
    PermissionChoice("always", "", true, false), PermissionChoice("ok", "", true), PermissionChoice("no", "", false),
  )

  @Test
  fun exactCommandsOnly() {
    val probe = CodexProbeRecord(user)
    fun decide(command: String, kind: String = "execute", extra: String = "", paths: List<String> = emptyList()): String? {
      probe.inbound("""{"method":"session/request_permission","params":{"toolCall":{"toolCallId":"call","kind":"$kind",
        "rawInput":{"command":"$command"$extra}},"options":[
        {"optionId":"ok","kind":"allow_once"},{"optionId":"no","kind":"reject_once"}]}}""")
      return probe.choice(AgentEvent.PermissionAsked("p", "call", "sleep 60", choices, kind, paths, command))
    }
    for (command in listOf("sleep 60", "sleep 30; echo done")) assertEquals("ok", decide(command))
    assertEquals("no", decide("sleep 60; echo other"))
    assertEquals("no", decide("sleep 60", kind = "edit"))
    assertEquals("no", decide("sleep 60", extra = ""","cwd":"/other""""))
    assertEquals("no", decide("sleep 60", extra = ""","env":{"A":"B"}"""))
    assertEquals("no", decide("sleep 60", paths = listOf("/other")))
    val asked = AgentEvent.PermissionAsked("p", "call", "sleep 60", choices, "execute", command = "sleep 60")
    assertEquals(null, probe.choice(asked))
    // Unknown choices become reject_once for display. Never send such an id back as a rejection.
    probe.inbound("""{"method":"session/request_permission","params":{"toolCall":{"toolCallId":"call","kind":"edit"},
      "options":[{"optionId":"no","kind":"unknown"}]}}""")
    assertEquals(null, probe.choice(asked))
  }

  @Test
  fun observeBothCommandsWithoutApprovingShellArrays() {
    for (command in listOf("sleep 60", "sleep 30; echo done", "sleep 60; echo PRIVATE")) {
      val flags = "longCommand=${command == "sleep 30; echo done"} shortCommand=${command == "sleep 60"}"
      for (raw in listOf("\"$command\"", """["/bin/sh","-c","$command"]""")) {
        val lines = mutableListOf<String>()
        val probe = CodexProbeRecord(user) { lines.add(it) }
        probe.inbound("""{"method":"session/update","params":{"update":{"sessionUpdate":"tool_call","toolCallId":"q",
          "kind":"execute","rawInput":{"command":$raw}}}}""")
        assertTrue(lines.first().endsWith(flags), lines.toString())
        probe.mapped(AgentEvent.ToolCallStarted("q", "hidden", "execute", command = command))
        assertTrue(lines.last().endsWith(flags), lines.toString())
        probe.mapped(AgentEvent.ToolCallUpdated("q", null, null, null, null, command = command))
        assertTrue(lines.last().endsWith(flags), lines.toString())
        probe.mapped(AgentEvent.ToolCallUpdated("q", null, null, null, null, command = ""))
        assertTrue(lines.last().endsWith("longCommand=false shortCommand=false"), lines.toString())
        assertFalse(lines.any { "PRIVATE" in it || "sleep" in it })
        if (raw.startsWith("[")) {
          probe.inbound("""{"method":"session/request_permission","params":{"toolCall":{"toolCallId":"q","kind":"execute",
            "rawInput":{"command":$raw}},"options":[{"optionId":"ok","kind":"allow_once"},{"optionId":"no","kind":"reject_once"}]}}""")
          assertEquals("no", probe.choice(AgentEvent.PermissionAsked("p", "q", "hidden", choices, "execute", command = command)))
        }
      }
    }
  }

  @Test
  fun onePromptWithOnlyTheSafeFields() {
    val home = Files.createDirectory(user.resolve(".j3-dev"))
    val fake = Fake()
    fun run() = runBlocking {
      runCodexProbe(home, user, 1) { scope ->
        fake.wire = checkNotNull(scope.coroutineContext[ProcessWire])
        fake
      }
    }
    val result = run()
    assertTrue(result.contains("ended=true"), result)
    assertTrue(run().contains("refused"))
    assertEquals(1, fake.prompts)
    assertTrue(fake.closed)
    assertFalse(Files.exists(home.resolve("scratch/codex-background")))
    val file = home.resolve("codex-background-wire.txt")
    assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
    val text = Files.readString(file)
    assertFalse("PRIVATE" in text + result)
    assertTrue("spawnAgent" in text && "child1" in text && "running" in text, text)
    assertTrue("late" in text && "completed" in text && "exit=true" in text && "output=true" in text, text)
    assertTrue("outlived=true" in result && "different=true" in result, result)
  }

  @Test
  fun separateScopesAndUnknownResults() {
    val first = CodexProbeRecord(user)
    val second = CodexProbeRecord(user)
    first.outbound("""{"method":"session/prompt","id":1}""")
    first.inbound("""{"method":"session/update","params":{"update":{"sessionUpdate":"tool_call","kind":"execute",
      "toolCallId":"q","status":"in_progress","rawInput":{"command":["/bin/zsh","-lc","sleep 30; echo done"]}}}}""")
    first.mapped(AgentEvent.ToolCallStarted("q", "hidden", "execute"))
    first.mapped(AgentEvent.ToolCallUpdated("q", j3.agents.ToolStatus.RUNNING, null, null, null))
    first.inbound("""{"id":1,"result":{"stopReason":"end_turn"}}""")
    assertTrue("outlived=true different=false" in first.summary(), first.summary())
    assertTrue("outlived=unknown" in second.summary())
    first.inbound("not JSON")
    assertTrue("outlived=unknown different=unknown" in first.summary())
  }

  @Test
  fun aCallWithoutAStatusIsPendingAndLateEventsAreCompared() {
    val probe = CodexProbeRecord(user)
    probe.outbound("""{"method":"session/prompt","id":1}""")
    probe.inbound("""{"method":"session/update","params":{"update":{"sessionUpdate":"tool_call","toolCallId":"q"}}}""")
    probe.mapped(AgentEvent.ToolCallStarted("q", "hidden", "execute"))
    probe.inbound("""{"id":1,"result":{"stopReason":"end_turn"}}""")
    assertTrue("different=false" in probe.summary(), probe.summary())
    probe.inbound("""{"method":"session/update","params":{"update":{"sessionUpdate":"tool_call_update","toolCallId":"q",
      "status":"failed"}}}""")
    assertTrue("different=true" in probe.summary(), probe.summary())
  }

  @Test
  fun noRetryAfterFailure() {
    val home = Files.createDirectory(user.resolve(".j3-dev"))
    val fake = Fake(fail = true)
    val result = runBlocking { runCodexProbe(home, user, 1) { fake } }
    assertTrue(fake.closed && fake.prompts == 0)
    assertFalse("PRIVATE" in result)
    assertTrue("unknown" in result)
    assertTrue(runBlocking { runCodexProbe(home, user, 1) { error("must not connect") } }.contains("refused"))
  }

  private class Fake(val fail: Boolean = false) : AgentConnection {
    lateinit var wire: ProcessWire
    var closed = false
    var prompts = 0
    override val ended = CompletableFuture<AgentEnd>()
    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit): SessionInfo {
      if (fail) error("PRIVATE")
      assertEquals("codex-background", cwd.fileName.toString())
      return SessionInfo("PRIVATE", emptyList(), null)
    }
    override fun prompt(text: String) = flow {
      prompts++
      assertTrue("sleep 60" in text && "sleep 30; echo done" in text)
      wire.outbound("""{"id":1,"method":"session/prompt","params":{"text":"PRIVATE"}}""")
      wire.inbound("""{"method":"session/update","params":{"update":{"sessionUpdate":"tool_call","toolCallId":"PRIVATE1",
        "title":"spawnAgent","rawInput":{"prompt":"PRIVATE","agentsStates":{"PRIVATE2":{"status":"running","message":"PRIVATE"}},
        "receiverThreadIds":["PRIVATE2"],"model":"PRIVATE","PRIVATE":"PRIVATE"}}}}""")
      wire.inbound("""{"method":"session/update","params":{"update":{"sessionUpdate":"tool_call","toolCallId":"PRIVATE3",
        "title":"PRIVATE","kind":"execute","status":"in_progress","rawInput":{"command":"sleep 30; echo done"}}}}""")
      emit(AgentEvent.ToolCallStarted("PRIVATE3", "PRIVATE", "execute"))
      wire.inbound("""{"id":1,"result":{"stopReason":"end_turn"}}""")
      emit(AgentEvent.TurnEnded("end_turn"))
      wire.inbound("""{"method":"session/update","params":{"update":{"sessionUpdate":"tool_call_update","toolCallId":"PRIVATE3",
        "status":"completed","rawOutput":{"exitCode":0,"output":"PRIVATE"},"content":[{"text":"PRIVATE"}]}}}""")
    }
    override fun close() { closed = true; ended.complete(AgentEnd()) }
    override suspend fun cancel() {}
    override suspend fun answerPermission(requestId: String, choiceId: String?) {}
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String) = false
  }
}
