package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.CodexUpdate
import j3.agents.ToolStatus
import j3.agents.agentTest
import j3.threads.BackgroundKind
import j3.threads.BackgroundStart
import j3.threads.BackgroundState
import j3.threads.CodexEnd
import j3.threads.CodexFormsDev
import j3.threads.CodexStart
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

class ThreadSessionCodexBackgroundTest {
  private fun child(id: String) = CodexStart("launch", BackgroundStart(id, "", BackgroundKind.SUBAGENT, "model"), "Worker $id")
  private class Fake(val agent: ScriptedAgent) : AgentConnection by agent {
    val updates = Channel<CodexUpdate>(Channel.UNLIMITED)
    override val codexUpdates = updates.receiveAsFlow()
    var enabled = false
    var installed = 0
    var afterInstall: () -> Unit = {}
    var beforeResult: suspend () -> Unit = {}
    override fun enableCodexBackground() { enabled = true }
    override fun codexStartsInstalled() {
      installed++
      afterInstall()
    }
    fun update(value: CodexUpdate) { check(updates.trySend(value).isSuccess) }
  }

  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val fake: Fake) {
    fun items() = store.transcript(id)
    fun rows() = items().filterIsInstance<TranscriptItem.Background>()
    fun notices() = items().filterIsInstance<TranscriptItem.CommandEnded>()
    suspend fun await(test: () -> Boolean) = withTimeout(5_000) { while (!test()) delay(5) }
    fun end(vararg ends: CodexEnd) = fake.update(CodexUpdate(ends.toList()))
  }

  private fun trial(
    starts: List<CodexStart>, agentId: String = "codex", reason: String = "end_turn", run: suspend Fixture.() -> Unit,
  ) = withTempHome { root ->
    agentTest { scope ->
      lateinit var fake: Fake
      fake = Fake(ScriptedAgent(beforeLast = { fake.beforeResult() }) {
        buildList {
          if (starts.any { it.task.kind == BackgroundKind.SUBAGENT }) {
            add(AgentEvent.ToolCallStarted("launch", "spawnAgent", "other"))
            add(AgentEvent.ToolCallUpdated("launch", ToolStatus.DONE, null, null, null))
          }
          add(AgentEvent.TurnEnded(reason, starts))
        }
      })
      val agent = AgentDefinition(agentId, "Fake") { fake }
      val store = ThreadStore()
      val id = store.create(root.toString(), agentId, null, "New thread").id
      val reads = AtomicInteger()
      val session = ThreadSession(id, store, agent, scope, claudeConfig = { reads.incrementAndGet(); root.resolve("none") })
      try {
        session.swept.join()
        Fixture(store, id, session, fake).run()
        if (agentId == "codex") {
          assertTrue(fake.enabled)
          assertNull(session.followerJob())
          assertEquals(0, reads.get())
        }
      }
      finally {
        session.close()
      }
    }
  }

  @Test
  fun `two children of one call have separate answers and notices and repeated starts are ignored`() =
    trial(listOf(child("one"), child("two"), child("one"))) {
      session.send("go")
      assertEquals(setOf("child:one", "child:two"), session.followedTasks)
      assertEquals(2, rows().size)
      assertEquals(2, rows().map { it.key }.distinct().size)
      assertTrue(rows().all { it.codex && it.toolKey == "t1-tool-launch" && it.state == "running" && it.model == "model" })
      assertEquals("Worker one", rows().first().command)
      assertEquals(2, store.get(id)?.backgroundAgents)
      assertEquals(1, fake.installed)
      end(CodexEnd("one", BackgroundState.FINISHED, "first answer"))
      end(CodexEnd("one", BackgroundState.FAILED), CodexEnd("not-started", BackgroundState.FINISHED))
      end(CodexEnd("two", BackgroundState.FAILED))
      await { session.followedTasks.isEmpty() }
      assertEquals(listOf("finished", "failed"), rows().map { it.state })
      assertEquals(listOf("first answer", null), rows().map { it.answer })
      assertEquals(2, notices().map { it.key }.distinct().size)
      assertEquals(rows(), ThreadStore().transcript(id).filterIsInstance<TranscriptItem.Background>())
    }

  @Test
  fun `the connection releases a buffered child end only after the task is visible`() = trial(listOf(child("one"))) {
    fake.afterInstall = {
      assertEquals("running", rows().single().state)
      end(CodexEnd("one", BackgroundState.STOPPED))
    }
    session.send("go")
    await { rows().single().state == "stopped" }
    assertEquals(1, notices().size)
  }

  @Test
  fun `the same events never start a Codex task for Claude`() = trial(listOf(child("one")), agentId = "claude") {
    session.send("go")
    assertFalse(fake.enabled)
    assertTrue(rows().isEmpty())
    assertTrue(session.followedTasks.isEmpty())
  }

  @Test
  fun `an idle process exit ends its remaining work once without inventing an answer`() = trial(listOf(child("one"))) {
    session.send("go")
    assertEquals(1, rows().size)
    fake.agent.exit.complete(1)
    await { session.followedTasks.isEmpty() }
    session.close()
    assertEquals(listOf("gone"), rows().map { it.state })
    assertTrue(rows().all { it.answer == null })
    assertEquals(1, notices().size)
  }

  @Test
  fun `only the Replay thread named by the dev command takes Codex events`() = trial(listOf(child("one")), agentId = "replay") {
    CodexFormsDev.replay += id
    try {
      assertFalse(j3.threads.codexForms("replay", "another"))
      assertFalse(j3.threads.codexForms("claude", id))
      session.send("go")
      assertTrue(fake.enabled)
      assertEquals("child:one", rows().single().taskId)
    }
    finally {
      CodexFormsDev.replay -= id
    }
  }

  @Test
  fun `task words are masked and the child answer keeps Markdown and its length limit`() =
    trial(listOf(child("one").copy(words = "Worker API_TOKEN=PRIVATE"))) {
      session.send("go")
      assertTrue(rows().none { "PRIVATE" in it.command })
      val markdown = "**answer**\n\n- item\n" + "a".repeat(100_000)
      end(CodexEnd("one", BackgroundState.FINISHED, markdown))
      await { "child:one" !in session.followedTasks }
      assertEquals(markdown.take(100_000), rows().first().answer)
      session.close()
      assertTrue(notices().none { "PRIVATE" in it.command })
    }

  @Test
  fun `exit before the prompt result leaves no child running even after the exit wait`() = trial(listOf(child("one"))) {
    fake.beforeResult = {
      fake.agent.exit.complete(1)
      delay(1_300)
    }
    session.send("go")
    assertEquals(1, rows().size)
    await { session.followedTasks.isEmpty() }
    assertEquals("gone", rows().single().state)
    assertEquals(1, notices().size)
  }

}
