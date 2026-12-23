package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.agents.AgentEvent
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.agents.replay.ReplayAgent
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.async
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class OneOffTest {
  /** The Replay agent, watched: what it was asked to do, and whether it was closed. [slowMs] holds back each event. */
  private class Watched(private val inner: AgentConnection, private val slowMs: Long) : AgentConnection by inner {
    val prompts = CopyOnWriteArrayList<String>()
    val modes = CopyOnWriteArrayList<String>()
    val permissions = CopyOnWriteArrayList<Pair<String, String?>>()
    val closed = AtomicInteger()
    @Volatile var folder: Path? = null
    @Volatile var filesAtStart = -1L

    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit): SessionInfo {
      folder = cwd
      filesAtStart = Files.list(cwd).use { it.count() }
      return inner.start(cwd, resumeSessionId, onStatus)
    }

    override fun prompt(text: String): Flow<AgentEvent> {
      prompts += text
      return inner.prompt(text).onEach { if (slowMs > 0) delay(slowMs) }
    }

    override suspend fun selectMode(modeId: String): Boolean {
      modes += modeId
      return inner.selectMode(modeId)
    }

    override suspend fun deliverPermission(requestId: String, choiceId: String?): Boolean {
      permissions += requestId to choiceId
      return inner.deliverPermission(requestId, choiceId)
    }

    override suspend fun answerPermission(requestId: String, choiceId: String?) {
      permissions += requestId to choiceId
      inner.answerPermission(requestId, choiceId)
    }

    override fun close() {
      closed.incrementAndGet()
      inner.close()
    }
  }

  private fun replay(slowMs: Long = 0): Pair<AgentDefinition, () -> Watched> {
    val made = CopyOnWriteArrayList<Watched>()
    val agent = AgentDefinition("replay", "Replay", modeIds = AgentDefinitions.replay.modeIds) { scope -> Watched(ReplayAgent.connect(scope), slowMs).also { made += it } }
    return agent to { made.single() }
  }

  private fun empty(dir: Path) = Files.list(dir).use { it.count() } == 0L

  @Test
  fun `one prompt in Plan mode in an empty folder of its own, the answer, the connection closed and the folder gone`(@TempDir root: Path) = agentTest {
    val (agent, connection) = replay()
    val answer = askOnce(agent, "mode", 10_000, root)
    assertEquals(OneOffAnswer.Said("plan"), answer)
    val watched = connection()
    assertEquals(listOf("mode"), watched.prompts)
    assertEquals(listOf("plan"), watched.modes)
    assertEquals(0L, watched.filesAtStart)
    assertTrue(watched.folder!!.startsWith(root))
    assertEquals(1, watched.closed.get())
    assertTrue(empty(root), "the folder is removed after the answer")
  }

  @Test
  fun `the folder it works in is the one it was given`(@TempDir root: Path) = agentTest {
    val (agent, connection) = replay()
    val answer = askOnce(agent, "pwd", 10_000, root)
    assertEquals(OneOffAnswer.Said(connection().folder.toString()), answer)
  }

  @Test
  fun `a permission request is cancelled, never answered, and no file changes`(@TempDir root: Path) = agentTest {
    val (agent, connection) = replay()
    val answer = askOnce(agent, "edit-outside", 10_000, root)
    assertEquals(OneOffAnswer.Said("Left it alone."), answer)
    val watched = connection()
    assertFalse(watched.permissions.isEmpty())
    assertTrue(watched.permissions.all { it.second == null }, "every request cancelled: ${watched.permissions}")
    assertEquals(1, watched.closed.get())
    assertTrue(empty(root))
    assertFalse(Files.exists(Path.of("/outside/j3-outside.txt")))
  }

  @Test
  fun `it waits for an update of its agent, outside its limit, and holds the gate until its process has ended`(@TempDir root: Path) = agentTest { scope ->
    val ended = java.util.concurrent.CompletableFuture<j3.agents.AgentEnd>()
    val agent = AgentDefinition("one-off-gate", "Replay", modeIds = AgentDefinitions.replay.modeIds) { s ->
      val made = Watched(ReplayAgent.connect(s), 0)
      object : j3.agents.AgentConnection by made {
        override val ended = ended
      }
    }
    val hold = closeGate(agent.id)
    val answer = scope.async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { askOnce(agent, "mode", 5_000, root) }
    assertFalse(answer.isCompleted)
    assertEquals(0, j3.agents.AGENT_GATE.held(agent.id).oneOffs)
    hold.end()
    // The answer is there when the wait for the process is over; the gate is held for as long as it runs.
    assertEquals(OneOffAnswer.Said("plan"), answer.await())
    assertEquals(1, j3.agents.AGENT_GATE.held(agent.id).oneOffs)
    assertEquals(j3.agents.Begun.Held, j3.agents.AGENT_GATE.begin(j3.agents.ProgramChange.UPDATE, agent.id))
    assertFalse(ended.isCancelled)
    ended.complete(j3.agents.AgentEnd())
    closeGate(agent.id).end()
  }

  @Test
  fun `over the time limit it fails, and the connection is closed`(@TempDir root: Path) = agentTest {
    val (agent, connection) = replay(slowMs = 50)
    val answer = askOnce(agent, "long", 400, root)
    assertEquals(OneOffAnswer.Failed("the agent did not answer in 0.4 s"), answer)
    assertEquals(1, connection().closed.get())
    assertTrue(empty(root))
  }

  @Test
  fun `without Plan it runs Supervised, and an agent with neither is not asked`(@TempDir root: Path) = agentTest {
    val made = CopyOnWriteArrayList<Watched>()
    val supervised = AgentDefinition("r", "R", modeIds = mapOf(j3.permissions.PermissionMode.SUPERVISED to "ask")) { scope -> Watched(ReplayAgent.connect(scope), 0).also { made += it } }
    assertEquals(OneOffAnswer.Said("ask"), askOnce(supervised, "mode", 10_000, root))
    made.clear()
    val neither = AgentDefinition("x", "X", modeIds = mapOf(j3.permissions.PermissionMode.AUTO to "auto")) { scope -> Watched(ReplayAgent.connect(scope), 0).also { made += it } }
    assertEquals(OneOffAnswer.Failed("the agent has no mode in which it asks first"), askOnce(neither, "mode", 10_000, root))
    assertEquals(emptyList<String>(), made.single().prompts, "nothing is sent")
    assertEquals(1, made.single().closed.get())
    assertTrue(empty(root))
  }

  @Test
  fun `what the agent says when it fails or cannot start is not passed on, it can name the account`(@TempDir root: Path) = agentTest {
    val failing = AgentDefinition("r", "R", modeIds = AgentDefinitions.replay.modeIds) { scope ->
      object : AgentConnection by ReplayAgent.connect(scope) {
        override fun prompt(text: String): Flow<AgentEvent> = kotlinx.coroutines.flow.flowOf(AgentEvent.Failed("Account alice@example.com has no quota"))
      }
    }
    val failed = askOnce(failing, "mode", 10_000, root)
    assertTrue(failed is OneOffAnswer.Failed && "alice" !in failed.reason, "$failed")
    val refusing = AgentDefinition("r", "R", modeIds = AgentDefinitions.replay.modeIds) { scope ->
      object : AgentConnection by ReplayAgent.connect(scope) {
        override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit): SessionInfo = error("Signed in as alice@example.com: not allowed")
      }
    }
    val refused = askOnce(refusing, "mode", 10_000, root)
    assertTrue(refused is OneOffAnswer.Failed && "alice" !in refused.reason, "$refused")
    assertTrue(empty(root))
  }
}
