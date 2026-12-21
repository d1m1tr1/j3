package j3.sessions

import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.agentTest
import j3.threads.BackgroundStart
import j3.threads.LiveCounts
import j3.threads.TRIAL_AGENT
import j3.threads.TRIAL_OUTPUT
import j3.threads.TRIAL_PATH
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.CopyOnWriteArrayList

private const val TASK = "bii5195wh"
private const val PROJECT = "-private-tmp-j3-spike-work"

/** The session's LiveWork is the one writer of background starts and ends, and the thread's counts follow it (#79 Task 2). */
class ThreadSessionLiveWorkTest {
  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val agents: List<ScriptedAgent>) {
    fun agent(): ScriptedAgent = agents.last()
    fun items() = store.transcript(id)
    fun background() = items().filterIsInstance<TranscriptItem.Background>()
    fun notices() = items().filterIsInstance<TranscriptItem.CommandEnded>()
    fun live() = session.liveWork.value
    fun thread() = store.get(id)!!
    suspend fun await(test: () -> Boolean) = withTimeout(10_000) { while (!test()) delay(5) }
  }

  private fun fixture(scope: CoroutineScope, config: Path?, agentSession: String = "s-1", turn: (String) -> List<AgentEvent>): Fixture {
    val store = ThreadStore()
    val id = store.create("/tmp", "scripted", null, "New thread").id
    val made = CopyOnWriteArrayList<ScriptedAgent>()
    val agent = AgentDefinition("scripted", "Scripted") { ScriptedAgent(agentSession, null, turn).also { made += it } }
    val session = ThreadSession(id, store, agent, scope, claudeConfig = { config ?: Path.of("/nonexistent-j3-test-config") })
    session.recordPollMs = 20
    session.agentsDoneWaitMs = 50
    return Fixture(store, id, session, made)
  }

  private val followed = BackgroundStart(TASK, "/private/tmp/claude-501/$PROJECT/s-1/tasks/$TASK.output")
  private val ended = listOf(AgentEvent.MessageChunk("Running in the background."), AgentEvent.TurnEnded("end_turn"))
  private fun commandTurn() = trialEvents(start = followed, output = TRIAL_OUTPUT.replace(TRIAL_PATH, followed.outputPath)) + ended

  private fun config(home: Path, session: String = "s-1"): Pair<Path, Path> {
    val config = home.resolve("claude-config")
    val file = Files.createDirectories(config.resolve("projects").resolve(PROJECT)).resolve("$session.jsonl")
    Files.writeString(file, "{\"type\":\"user\"}\n")
    return config to file
  }

  private fun add(file: Path, text: String) {
    Files.writeString(file, text, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
  }

  @Test
  fun `a background command's start writes its item and a RUNNING entry in one step`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val f = fixture(background, config) { commandTurn() }
      val seen = CopyOnWriteArrayList<String>()
      f.store.onItem = { _, _, now ->
        if (now is TranscriptItem.Background) {
          val entry = f.session.liveWork.value.entries.singleOrNull { it.key == now.key }
          seen += "${now.state}:${entry?.state}:${f.store.get(f.id)?.live}"
        }
      }
      f.session.send("go")
      assertEquals(listOf("running:RUNNING:${LiveCounts(1, 0, f.live().reply?.startedAt)}"), seen)
      val entry = f.live().entries.single()
      assertEquals(LiveKind.COMMAND, entry.kind)
      assertEquals(TASK, entry.taskId)
      assertEquals(f.background().single().key, entry.key)
      assertEquals(f.background().single().toolKey, entry.toolKey)
      assertEquals(LiveProvider.CLAUDE, entry.provider)
    }
  }

  @Test
  fun `the record's end writes the item's end, its notice and the entry, and the counts, in one step`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      val f = fixture(background, config) { commandTurn() }
      f.session.send("go")
      val seen = CopyOnWriteArrayList<String>()
      f.store.onItem = { _, _, now ->
        if (now is TranscriptItem.Background && now.state != "running") {
          seen += "${now.state}:${now.endedBy}:${f.session.liveWork.value.entries.single().state}:${f.store.get(f.id)?.live}:${f.notices().size}"
        }
      }
      add(record, "$RECORDED_END\n")
      f.await { f.background().single().state != "running" }
      assertEquals(listOf("finished:RECORD:ENDED:${LiveCounts()}:1"), seen)
      assertEquals(0, f.live().entries.single().exit)
      f.await { f.session.followedTasks.isEmpty() }
    }
  }

  @Test
  fun `a subagent's report ends its entry`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home, AGENT_SESSION)
      val f = fixture(background, config, AGENT_SESSION) { text ->
        if (text == "go") subagentEvents() + ended
        else listOf(AgentEvent.BackgroundReported(TRIAL_AGENT), AgentEvent.MessageChunk("ok"), AgentEvent.TurnEnded("end_turn"))
      }
      f.session.send("go")
      assertEquals(LiveCounts(0, 1, f.live().reply?.startedAt), f.thread().live)
      f.session.send("again")
      f.await { f.live().entries.single().state != LiveState.RUNNING }
      assertEquals(LiveState.ENDED, f.live().entries.single().state)
      assertEquals(EndedBy.SUBAGENT_RECORD, f.live().entries.single().endedBy)
      f.await { f.thread().live == LiveCounts() }
    }
  }

  @Test
  fun `the agent's exit ends every followed entry GONE`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home, AGENT_SESSION)
      val f = fixture(background, config, AGENT_SESSION) { subagentEvents() + commandTurn() }
      f.session.send("go")
      assertEquals(2, f.live().live.size)
      f.agent().exit.complete(1)
      f.await { f.live().live.isEmpty() }
      assertEquals(listOf(LiveState.GONE, LiveState.GONE), f.live().entries.map { it.state })
      assertTrue(f.live().entries.all { it.endedBy == EndedBy.SESSION })
      f.await { f.background().all { it.state == "gone" } && f.thread().live == LiveCounts() }
    }
  }

  @Test
  fun `the counts on the thread equal the entries at every write`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      val f = fixture(background, config) { commandTurn() }
      val wrong = CopyOnWriteArrayList<String>()
      f.store.onThread = { _, now -> if (now.live != f.session.liveWork.value.counts) wrong += "${now.live} != ${f.session.liveWork.value.counts}" }
      f.session.send("go")
      add(record, "$RECORDED_END\n")
      f.await { f.background().single().state != "running" }
      f.await { f.session.followedTasks.isEmpty() }
      delay(200)
      assertEquals(emptyList<String>(), wrong)
    }
  }

  @Test
  fun `two ends of one task in a row write one notice`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      val f = fixture(background, config) { commandTurn() }
      f.session.send("go")
      val key = f.background().single().key
      f.session.backgroundEnded(TASK, j3.threads.BackgroundState.FINISHED, 0, System.currentTimeMillis())
      f.session.backgroundEnded(TASK, j3.threads.BackgroundState.FAILED, 1, System.currentTimeMillis())
      add(record, "$RECORDED_END\n")
      delay(200)
      assertEquals(1, f.notices().size)
      assertEquals("finished", f.background().single().state)
      assertEquals(LiveState.ENDED, f.live().entries.single { it.key == key }.state)
    }
  }

  @Test
  fun `ChatState's background rows and Running now's count come from the same LiveWork state`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val f = fixture(background, config) { commandTurn() }
      f.session.send("go")
      val live = f.live()
      val followed = j3.ui.chat.liveFollowed(live)
      assertEquals(setOf(TASK), followed)
      val running = j3.ui.chat.backgroundRunning(j3.ui.chat.backgroundRows(f.items()), followed)
      assertEquals(live.counts.commands + live.counts.subagents, running.size)
    }
  }

  @Test
  fun `a notification already written when the agent exits ends its task by the record, not GONE`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      val f = fixture(background, config) { commandTurn() }
      f.session.recordPollMs = 60_000
      f.session.send("go")
      f.await { f.session.followerJob() != null }
      add(record, "$RECORDED_END\n")
      f.agent().exit.complete(1)
      f.await { f.live().live.isEmpty() }
      assertEquals(LiveState.ENDED, f.live().entries.single().state)
      assertEquals(EndedBy.RECORD, f.live().entries.single().endedBy)
      f.await { f.background().single().state == "finished" }
    }
  }

  @Test
  fun `an end already in the record when j3 lets the agent go ends its task by the record, not GONE`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      val f = fixture(background, config) { commandTurn() }
      f.session.recordPollMs = 60_000
      f.session.send("go")
      f.await { f.session.followerJob() != null }
      add(record, "$RECORDED_END\n")
      f.session.close()
      assertEquals(LiveState.ENDED, f.live().entries.single().state)
      assertEquals(EndedBy.RECORD, f.live().entries.single().endedBy)
      assertEquals("finished", f.background().single().state)
    }
  }
}
