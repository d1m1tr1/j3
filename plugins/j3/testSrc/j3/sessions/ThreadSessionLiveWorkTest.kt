package j3.sessions

import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.agentTest
import j3.threads.BackgroundStart
import j3.threads.LiveCounts
import j3.threads.TRIAL_AGENT
import j3.threads.TRIAL_OUTPUT
import j3.threads.TRIAL_PATH
import j3.threads.TRIAL_RECEIPT
import kotlinx.coroutines.flow.receiveAsFlow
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

  private fun fixture(scope: CoroutineScope, config: Path?, agentSession: String = "s-1", beforeLast: (suspend (String) -> Unit)? = null, turn: (String) -> List<AgentEvent>): Fixture {
    val store = ThreadStore()
    val id = store.create("/tmp", "scripted", null, "New thread").id
    val made = CopyOnWriteArrayList<ScriptedAgent>()
    val agent = AgentDefinition("scripted", "Scripted") { ScriptedAgent(agentSession, beforeLast, turn).also { made += it } }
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
      // The store keeps the item before it tells its listener.
      f.await { seen.isNotEmpty() }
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

  /** The kinds of attention events of the thread [id], as each write of it tells them. */
  private class Heard(val f: Fixture) {
    val kinds = CopyOnWriteArrayList<j3.attention.AttentionKind>()
    init { f.store.onThread = { before, now -> if (now.id == f.id) kinds += j3.attention.attentionEvents(before, now).map { it.kind } } }
  }

  @Test
  fun `a turn that ends while a background command runs leaves the thread Working, writes turnFinishedAt and no finishedAt`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val f = fixture(background, config) { commandTurn() }
      val heard = Heard(f)
      f.session.send("go")
      val thread = f.thread()
      assertEquals(j3.threads.ThreadState.IDLE, thread.state)
      assertEquals(null, thread.finishedAt)
      assertTrue(thread.turnFinishedAt != null)
      assertEquals(thread.turnFinishedAt, thread.turnEnd)
      assertEquals(j3.ui.ThreadStatus.WORKING, j3.ui.threadStatus(thread))
      assertEquals(emptyList<j3.attention.AttentionKind>(), heard.kinds)
    }
  }

  @Test
  fun `the last command's end after the reply writes finishedAt once and the thread reads Done`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      val f = fixture(background, config) { commandTurn() }
      val writes = CopyOnWriteArrayList<Long?>()
      f.session.send("go")
      f.store.onThread = { before, now -> if (now.finishedAt != before.finishedAt) writes += now.finishedAt }
      add(record, "$RECORDED_END\n")
      // The state is set in the write of the counts, a moment before the store keeps the thread.
      f.await { f.live().live.isEmpty() && f.thread().live == LiveCounts() }
      // Done at once: not Working any more, before the end time is written.
      assertTrue(j3.ui.threadStatus(f.thread()) != j3.ui.ThreadStatus.WORKING)
      f.await { f.thread().finishedAt != null }
      delay(200)
      assertEquals(1, writes.size)
      assertEquals(j3.ui.ThreadStatus.DONE_UNREAD, j3.ui.threadStatus(f.thread()))
      assertEquals(null, f.live().pendingDone)
    }
  }

  @Test
  fun `a turn that ends with nothing live writes finishedAt at once, as today`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val f = fixture(background, config) { ended }
      f.session.send("go")
      assertTrue(f.thread().finishedAt != null)
      assertEquals(f.thread().finishedAt, f.thread().turnEnd)
    }
  }

  @Test
  fun `an end after the reply sends nothing to the agent and starts no turn`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      val prompts = java.util.concurrent.atomic.AtomicInteger()
      val f = fixture(background, config) { prompts.incrementAndGet(); commandTurn() }
      f.session.send("go")
      add(record, "$RECORDED_END\n")
      f.await { f.thread().finishedAt != null }
      delay(200)
      assertEquals(1, prompts.get())
      assertEquals(1, f.items().count { it is TranscriptItem.UserMessage })
      assertEquals(null, f.thread().turnStartedAt)
      assertEquals(false, f.live().turnRuns)
    }
  }

  @Test
  fun `Attention tells Finished once, at the last end, and not at the reply's end while work lives`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      val f = fixture(background, config) { commandTurn() }
      val heard = Heard(f)
      f.session.send("go")
      assertEquals(emptyList<j3.attention.AttentionKind>(), heard.kinds)
      add(record, "$RECORDED_END\n")
      f.await { f.thread().finishedAt != null }
      delay(200)
      assertEquals(listOf(j3.attention.AttentionKind.FINISHED), heard.kinds)
    }
  }

  @Test
  fun `a GONE end writes no finishedAt and tells nothing`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val f = fixture(background, config) { commandTurn() }
      val heard = Heard(f)
      f.session.send("go")
      f.agent().exit.complete(1)
      f.await { f.live().live.isEmpty() }
      delay(200)
      assertEquals(null, f.thread().finishedAt)
      assertEquals(emptyList<j3.attention.AttentionKind>(), heard.kinds)
      assertTrue(j3.ui.threadStatus(f.thread()) != j3.ui.ThreadStatus.WORKING)
    }
  }

  @Test
  fun `the last end reads Done at once and writes finishedAt after the quiet wait, once`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      val f = fixture(background, config) { commandTurn() }
      f.session.agentsDoneWaitMs = 400
      f.session.send("go")
      add(record, "$RECORDED_END\n")
      f.await { f.live().live.isEmpty() && f.thread().live == LiveCounts() }
      val at = System.nanoTime()
      assertTrue(j3.ui.threadStatus(f.thread()) != j3.ui.ThreadStatus.WORKING)
      assertEquals(null, f.thread().finishedAt)
      assertTrue(f.live().pendingDone != null)
      f.await { f.thread().finishedAt != null }
      assertTrue((System.nanoTime() - at) / 1_000_000 >= 300, "written after the wait")
      val first = f.thread().finishedAt
      delay(500)
      assertEquals(first, f.thread().finishedAt)
    }
  }

  @Test
  fun `a new turn that starts and ends during the quiet wait keeps its own finishedAt`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      val f = fixture(background, config) { text -> if (text == "go") commandTurn() else ended }
      f.session.agentsDoneWaitMs = 500
      f.session.send("go")
      add(record, "$RECORDED_END\n")
      f.await { f.live().live.isEmpty() }
      f.session.send("again")
      val own = f.thread().finishedAt
      assertTrue(own != null)
      delay(800)
      assertEquals(own, f.thread().finishedAt)
    }
  }

  @Test
  fun `turnEnd reads the reply's end while finishedAt is older`() {
    val t = j3.threads.J3Thread("id", "t", "/p", "replay", null, j3.threads.ThreadState.IDLE, null, 0, 0)
    assertEquals(50L, t.copy(finishedAt = 10, turnFinishedAt = 50).turnEnd)
    assertEquals(50L, t.copy(finishedAt = 50, turnFinishedAt = 50).turnEnd)
    assertEquals(null, t.copy(finishedAt = null, turnFinishedAt = null).turnEnd)
    assertEquals(50L, t.copy(finishedAt = null, turnFinishedAt = 50).turnEnd)
    // The last end wrote its own time: the turn ended at the reply's end.
    assertEquals(50L, t.copy(finishedAt = 90, backgroundFinishedAt = 90, turnFinishedAt = 50).turnEnd)
    assertEquals(90L, t.copy(finishedAt = 90, turnFinishedAt = 50).turnEnd)
  }

  /** The calls of the agent's stop tool, as the recorded session gave them: the name on the start, the id on an update, the result at the end. */
  private fun taskStop(id: String, task: String, result: String = "{\"message\":\"Successfully stopped task: $task (sleep 60; echo done)\",\"task_id\":\"$task\"}",
                       parent: String? = null, status: j3.agents.ToolStatus = j3.agents.ToolStatus.DONE): List<AgentEvent> = listOf(
    AgentEvent.ToolCallStarted(id, "TaskStop", "other", toolName = "TaskStop", parent = parent),
    AgentEvent.ToolCallUpdated(id, null, null, null, null, toolName = "TaskStop", parent = parent, stopsTask = task),
    AgentEvent.ToolCallUpdated(id, status, null, result, null, parent = parent),
  )

  /** A step of the subagent of [AGENT_CALL] that runs [task] in the background, as the recorded session gave it. */
  private fun subagentCommand(id: String = "toolu_step1", task: String = "b1vhqoqdy"): List<AgentEvent> {
    val path = "/private/tmp/claude-501/$PROJECT/$AGENT_SESSION/tasks/$task.output"
    return listOf(
      AgentEvent.ToolCallStarted(id, "sleep 60; echo sub", "execute", toolName = "Bash", parent = AGENT_CALL, command = "sleep 60; echo sub"),
      AgentEvent.ToolCallUpdated(id, null, null, null, null, toolName = "Bash", parent = AGENT_CALL, backgroundAsked = true),
      AgentEvent.ToolCallUpdated(id, j3.agents.ToolStatus.DONE, null, "```console\nCommand running in background with ID: $task. Output is being written to: $path. You will be notified when it completes.\n```",
                                 null, parent = AGENT_CALL, background = BackgroundStart(task, path)),
    )
  }

  private fun subagentEndLine(task: String = TRIAL_AGENT) =
    """{"type":"queue-operation","operation":"enqueue","content":"<task-notification>\n<task-id>$task</task-id>\n<status>completed</status>\n<summary>Agent \"Wait and say ok\" is waiting on its own background work</summary>\n</task-notification>"}"""

  private fun commandEndLine(task: String) =
    """{"type":"queue-operation","operation":"enqueue","content":"<task-notification>\n<task-id>$task</task-id>\n<status>completed</status>\n<summary>Background command \"Sleep\" completed (exit code 0)</summary>\n</task-notification>"}"""

  @Test
  fun `a KillShell that succeeds ends its command STOPPED with source TOOL`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val f = fixture(background, config) { text -> if (text == "go") commandTurn() else taskStop("k1", TASK) + ended }
      f.session.send("go")
      f.session.send("stop it")
      f.await { f.live().live.isEmpty() }
      val entry = f.live().entries.single()
      assertEquals(LiveState.STOPPED, entry.state)
      assertEquals(EndedBy.TOOL, entry.endedBy)
      f.await { f.background().single().state == "stopped" }
      assertEquals("TOOL", f.background().single().endedBy)
      assertEquals(listOf("stopped"), f.notices().map { it.state })
    }
  }

  @Test
  fun `one for a task that ended already changes nothing`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      val f = fixture(background, config) { text -> if (text == "go") commandTurn() else taskStop("k1", TASK) + ended }
      f.session.send("go")
      add(record, "$RECORDED_END\n")
      f.await { f.background().single().state == "finished" }
      f.session.send("stop it")
      delay(100)
      // The new reply let the ended entry go: the stop finds nothing that lives.
      assertTrue(f.live().live.isEmpty())
      assertEquals("finished", f.background().single().state)
      assertEquals(listOf("finished"), f.notices().map { it.state })
    }
  }

  @Test
  fun `a stop result that says the task had already ended stops nothing`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val f = fixture(background, config) { text -> if (text == "go") commandTurn() else taskStop("k1", TASK, result = "Task $TASK is not running") + ended }
      f.session.send("go")
      f.session.send("stop it")
      delay(100)
      assertEquals(LiveState.RUNNING, f.live().entries.single().state)
      assertEquals("running", f.background().single().state)
    }
  }

  @Test
  fun `the tool name and raw input on the start and the status on a later update still give the stop`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val events = listOf(
        AgentEvent.ToolCallStarted("k1", "TaskStop", "other", toolName = "TaskStop", stopsTask = TASK),
        AgentEvent.ToolCallUpdated("k1", null, null, "Successfully stopped task: $TASK", null),
        AgentEvent.ToolCallUpdated("k1", j3.agents.ToolStatus.DONE, null, null, null),
      )
      val f = fixture(background, config) { text -> if (text == "go") commandTurn() else events + ended }
      f.session.send("go")
      f.session.send("stop it")
      f.await { f.live().live.isEmpty() }
      assertEquals(LiveState.STOPPED, f.live().entries.single().state)
    }
  }

  @Test
  fun `a failed stop call stops nothing`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val f = fixture(background, config) { text -> if (text == "go") commandTurn() else taskStop("k1", TASK, status = j3.agents.ToolStatus.FAILED) + ended }
      f.session.send("go")
      f.session.send("stop it")
      delay(100)
      assertEquals(LiveState.RUNNING, f.live().entries.single().state)
    }
  }

  @Test
  fun `a background command that a background subagent starts gets its own entry under that subagent`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home, AGENT_SESSION)
      val f = fixture(background, config, AGENT_SESSION) { subagentEvents() + subagentCommand() + ended }
      f.session.send("go")
      f.await { f.live().live.size == 2 }
      val command = f.live().entries.single { it.kind == LiveKind.COMMAND }
      val subagent = f.live().entries.single { it.kind == LiveKind.SUBAGENT }
      assertEquals("b1vhqoqdy", command.taskId)
      assertEquals(subagent.toolKey, command.parentKey)
      val item = f.background().single { it.taskId == "b1vhqoqdy" }
      assertEquals(command.key, item.key)
      assertEquals(command.toolKey, item.toolKey)
      assertEquals(LiveCounts(1, 1, f.live().reply?.startedAt), f.thread().live)
    }
  }

  @Test
  fun `its end from the record ends it, and the end of its subagent does not end it`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home, AGENT_SESSION)
      val f = fixture(background, config, AGENT_SESSION) { subagentEvents() + subagentCommand() + ended }
      f.session.send("go")
      f.await { f.live().live.size == 2 }
      add(record, subagentEndLine() + "\n")
      f.await { f.live().entries.single { it.kind == LiveKind.SUBAGENT }.state == LiveState.ENDED }
      delay(100)
      assertEquals(LiveState.RUNNING, f.live().entries.single { it.kind == LiveKind.COMMAND }.state)
      assertEquals(j3.ui.ThreadStatus.WORKING, j3.ui.threadStatus(f.thread()))
      add(record, commandEndLine("b1vhqoqdy") + "\n")
      f.await { f.live().live.isEmpty() }
      assertEquals(LiveState.ENDED, f.live().entries.single { it.kind == LiveKind.COMMAND }.state)
      assertEquals(0, f.live().entries.single { it.kind == LiveKind.COMMAND }.exit)
    }
  }

  @Test
  fun `a kill of a subagent's command by the subagent's tool ends it STOPPED`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home, AGENT_SESSION)
      val f = fixture(background, config, AGENT_SESSION) { subagentEvents() + subagentCommand() + taskStop("toolu_kill", "b1vhqoqdy", parent = AGENT_CALL) + ended }
      f.session.send("go")
      f.await { f.live().entries.any { it.kind == LiveKind.COMMAND && it.state == LiveState.STOPPED } }
      assertEquals(EndedBy.TOOL, f.live().entries.single { it.kind == LiveKind.COMMAND }.endedBy)
    }
  }

  /** A scripted agent that also sends steps of its subagents with no prompt open, as a test puts them in [steps]. */
  private class StepsAgent(val agent: ScriptedAgent) : j3.agents.AgentConnection by agent {
    val steps = kotlinx.coroutines.channels.Channel<AgentEvent>(kotlinx.coroutines.channels.Channel.UNLIMITED)
    override val backgroundSteps: kotlinx.coroutines.flow.Flow<AgentEvent> = steps.receiveAsFlow()
  }

  /** A session whose agent is a [StepsAgent]; [beforeLast] runs in each prompt before its last event. */
  private fun stepsFixture(scope: CoroutineScope, config: Path, made: MutableList<StepsAgent>, beforeLast: (suspend (String) -> Unit)? = null, turn: (String) -> List<AgentEvent>): Fixture {
    val store = ThreadStore()
    val id = store.create("/tmp", "scripted", null, "New thread").id
    val agent = AgentDefinition("scripted", "Scripted") { StepsAgent(ScriptedAgent(AGENT_SESSION, beforeLast, turn)).also { made += it } }
    val session = ThreadSession(id, store, agent, scope, claudeConfig = { config })
    session.recordPollMs = 20
    return Fixture(store, id, session, emptyList())
  }

  /** The start of the subagent of [AGENT_CALL], with its start text only on the last event. */
  private fun subagentStartLast(): List<AgentEvent> = listOf(
    AgentEvent.ToolCallStarted(AGENT_CALL, "Task", "think", toolName = "Agent"),
    AgentEvent.ToolCallUpdated(AGENT_CALL, null, "Wait and say ok", null, null, toolName = "Agent", backgroundAsked = true),
    AgentEvent.ToolCallUpdated(AGENT_CALL, j3.agents.ToolStatus.DONE, null, TRIAL_RECEIPT, null, toolName = "Agent", background = AGENT_START),
  )

  @Test
  fun `a subagent's step that comes after the reply, with no prompt open, still gives its command an item`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home, AGENT_SESSION)
      val made = CopyOnWriteArrayList<StepsAgent>()
      val f = stepsFixture(background, config, made) { subagentEvents() + ended }
      f.session.send("go")
      for (event in subagentCommand()) made.last().steps.trySend(event)
      // The entry comes in the step before its item.
      f.await { f.background().any { it.taskId == "b1vhqoqdy" } }
      assertEquals(1, f.background().count { it.taskId == "b1vhqoqdy" })
      assertEquals(f.live().entries.single { it.kind == LiveKind.SUBAGENT }.toolKey, f.live().entries.single { it.kind == LiveKind.COMMAND }.parentKey)
    }
  }

  @Test
  fun `an early step replayed by followSteps gives its command an item once`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home, AGENT_SESSION)
      val made = CopyOnWriteArrayList<StepsAgent>()
      lateinit var f: Fixture
      // The steps come with no prompt open before the session read the start of their subagent.
      f = stepsFixture(background, config, made, beforeLast = { text ->
        if (text == "go") {
          for (event in subagentCommand()) made.last().steps.trySend(event)
          withTimeout(10_000) { while (!made.last().steps.isEmpty) delay(2) }
          delay(50)
        }
      }) { subagentStartLast() }
      f.session.send("go")
      delay(500)
      f.await { f.background().any { it.taskId == "b1vhqoqdy" } }
      delay(100)
      assertEquals(1, f.background().count { it.taskId == "b1vhqoqdy" })
      assertEquals(1, f.live().entries.count { it.taskId == "b1vhqoqdy" })
    }
  }

  @Test
  fun `a stop of a subagent's command that comes before its start is applied when the command starts`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home, AGENT_SESSION)
      val made = CopyOnWriteArrayList<StepsAgent>()
      lateinit var f: Fixture
      // Codex on eb6755601837: the subagent starts and stops its command before the session read the subagent's start.
      f = stepsFixture(background, config, made, beforeLast = { text ->
        if (text == "go") {
          for (event in subagentCommand() + taskStop("toolu_kill", "b1vhqoqdy", parent = AGENT_CALL)) made.last().steps.trySend(event)
          withTimeout(10_000) { while (!made.last().steps.isEmpty) delay(2) }
          delay(50)
        }
      }) { subagentStartLast() }
      f.session.send("go")
      f.await { f.live().entries.any { it.taskId == "b1vhqoqdy" && !it.state.live } }
      val command = f.live().entries.single { it.taskId == "b1vhqoqdy" }
      assertEquals(LiveState.STOPPED, command.state)
      assertEquals(EndedBy.TOOL, command.endedBy)
    }
  }

  @Test
  fun `an end that the record told before the command was followed still ends it`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home, AGENT_SESSION)
      val made = CopyOnWriteArrayList<StepsAgent>()
      val f = stepsFixture(background, config, made) { subagentEvents() + ended }
      f.session.send("go")
      f.await { f.session.followerJob() != null }
      // Codex on eb6755601837: a fast command of the subagent ended, and the record told it, before j3 read its start.
      add(record, commandEndLine("b1vhqoqdy") + "\n")
      f.session.followerRound()
      for (event in subagentCommand()) made.last().steps.trySend(event)
      f.await { f.live().entries.any { it.taskId == "b1vhqoqdy" && !it.state.live } }
      assertEquals(LiveState.ENDED, f.live().entries.single { it.taskId == "b1vhqoqdy" }.state)
      assertEquals(EndedBy.RECORD, f.live().entries.single { it.taskId == "b1vhqoqdy" }.endedBy)
    }
  }

  /**
   * The table of [LiveCheckTest] for the task of [followed]: j3 10, the agent 20, claude 21, the shell 30 and its sleep
   * 31. The shell and its sleep begin now, before the call of the test is seen: [processFixture] makes the time of a
   * call wider by a minute at its start.
   */
  private fun processTable() = FakeTable().apply {
    val now = System.currentTimeMillis()
    add(1, null, 0); add(10, 1, 100); add(20, 10, 200); add(21, 20, 210); add(30, 21, now); add(31, 30, now + 1)
    writersOf = { p -> if (p.toString() == followed.outputPath) Observed.Complete(setOf(30L, 31L)) else Observed.Complete(emptySet()) }
  }

  /** A scripted agent whose process is the table's 20. */
  private class ProcessAgent(val agent: ScriptedAgent, val id: ProcIdentity) : j3.agents.AgentConnection by agent {
    override val agentProcess = AgentProcess(id)
    /** A turn that the agent opened by itself. */
    @Volatile var own: j3.agents.OwnTurn? = null
    override fun takeOwnTurn() = own.also { own = null }
  }

  private fun processFixture(scope: CoroutineScope, config: Path, table: FakeTable, made: MutableList<ProcessAgent>, turn: (String) -> List<AgentEvent>): Fixture {
    val store = ThreadStore()
    val id = store.create("/tmp", "scripted", null, "New thread").id
    val agent = AgentDefinition("scripted", "Scripted") { ProcessAgent(ScriptedAgent("s-1", null, turn), table.id(20)).also { made += it } }
    val session = ThreadSession(id, store, agent, scope, claudeConfig = { config }, processes = table)
    session.recordPollMs = 20
    session.liveCheckMs = 20
    session.agentsDoneWaitMs = 50
    session.rootSlackBeforeMs = 60_000
    return Fixture(store, id, session, emptyList())
  }

  @Test
  fun `j3 finds a background command's own process and keeps it on its item`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val table = processTable()
      val f = processFixture(background, config, table, CopyOnWriteArrayList()) { commandTurn() }
      f.session.send("go")
      f.await { f.background().single().pid != null }
      assertEquals(table.id(30), f.live().entries.single().identity)
      assertEquals(30L, f.background().single().pid)
      assertEquals(table.id(30).start.toString(), f.background().single().pidStart)
      assertEquals(emptyList<String>(), table.signals)
    }
  }

  @Test
  fun `a command whose process is gone with no signal reads ended, after a read of the record`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val table = processTable()
      val f = processFixture(background, config, table, CopyOnWriteArrayList()) { commandTurn() }
      f.session.send("go")
      f.await { f.live().entries.single().identity != null }
      table.procs.getValue(30).living = false
      table.procs.getValue(31).living = false
      f.await { f.background().single().state != "running" }
      assertEquals("finished", f.background().single().state)
      assertEquals("CHECK", f.background().single().endedBy)
      assertEquals(null, f.background().single().exit)
      assertEquals(listOf("finished"), f.notices().map { it.state })
      // The record can still correct it: it stays followed until the next reply.
      assertTrue(TASK in f.session.followedTasks)
    }
  }

  @Test
  fun `a late record end corrects a check end and writes its notice again`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      val table = processTable()
      val f = processFixture(background, config, table, CopyOnWriteArrayList()) { commandTurn() }
      f.session.send("go")
      f.await { f.live().entries.single().identity != null }
      table.procs.getValue(30).living = false
      table.procs.getValue(31).living = false
      f.await { f.background().single().state != "running" }
      val endedAt = f.background().single().endedAt
      add(record, RECORDED_END.replace("<status>completed", "<status>failed").replace("(exit code 0)", "(exit code 3)") + "\n")
      f.await { f.background().single().state == "failed" }
      assertEquals(3, f.background().single().exit)
      assertEquals("RECORD", f.background().single().endedBy)
      assertEquals(endedAt, f.background().single().endedAt)
      assertEquals(listOf("failed"), f.notices().map { it.state })
      f.await { TASK !in f.session.followedTasks }
    }
  }

  @Test
  fun `the check runs only while an entry lives, and stops with the session`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      val table = processTable()
      val second = BackgroundStart("bii5195wi", followed.outputPath.replace(TASK, "bii5195wi"))
      val prompts = java.util.concurrent.atomic.AtomicInteger()
      val f = processFixture(background, config, table, CopyOnWriteArrayList()) {
        if (prompts.incrementAndGet() == 1) commandTurn()
        else {
          val output = TRIAL_OUTPUT.replace(TRIAL_PATH, second.outputPath).replace(TASK, second.taskId)
          trialEvents("bg-2", start = second, output = output) + ended
        }
      }
      assertEquals(null, f.session.liveCheckJob())
      f.session.send("first")
      f.await { f.session.liveCheckJob() != null }
      add(record, "$RECORDED_END\n")
      f.await { f.live().live.isEmpty() }
      f.await { f.session.liveCheckJob() == null }
      f.session.send("second")
      f.await { f.session.liveCheckJob() != null }
      assertEquals(second.taskId, f.live().live.single().taskId)
      val job = f.session.liveCheckJob()!!
      f.session.close()
      // The session's end ends its work as gone: the check has nothing to watch, and ends.
      withTimeout(10_000) { job.join() }
      assertEquals(null, f.session.liveCheckJob())
      assertEquals(emptyList<String>(), table.signals)
    }
  }

  @Test
  fun `a command whose own process outlives the agent stays Running with no agent`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val table = processTable()
      val made = CopyOnWriteArrayList<ProcessAgent>()
      val f = processFixture(background, config, table, made) { commandTurn() }
      f.session.send("go")
      f.await { f.live().entries.single().identity != null }
      made.last().agent.exit.complete(1)
      f.await { !f.live().entries.single().agentAlive }
      assertEquals(LiveState.RUNNING, f.live().entries.single().state)
      assertEquals("running", f.background().single().state)
      assertEquals(j3.ui.ThreadStatus.WORKING, j3.ui.threadStatus(f.thread()))
      assertEquals(emptyList<String>(), table.signals)
    }
  }

  /** A store left by an earlier run of the app: the thread [id] with [items], its counts [live], read by a new store. */
  private fun leftStore(live: LiveCounts, vararg items: TranscriptItem, working: Boolean = false): Pair<ThreadStore, String> {
    val first = ThreadStore()
    val id = first.create("/tmp", "scripted", null, "Left").id
    for (item in items) first.append(id, item)
    first.flush(id)
    first.update(id) { it.copy(live = live, outcome = j3.threads.TurnOutcome.DONE, finishedAt = 7, state = if (working) j3.threads.ThreadState.WORKING else j3.threads.ThreadState.IDLE, turnStartedAt = if (working) 5 else null) }
    return ThreadStore() to id
  }

  private fun leftCommand(pid: Long? = null, start: String? = null, task: String = TASK) = TranscriptItem.Background(
    "bg-t1-tool-$task", task, "t1-tool-$task", "sleep 600", followed.outputPath.replace(TASK, task), startedAt = 5_000, sessionId = "s-1", pid = pid, pidStart = start,
  )

  private fun leftSession(store: ThreadStore, id: String, scope: CoroutineScope, table: ProcessTable): ThreadSession =
    ThreadSession(id, store, AgentDefinition("scripted", "Scripted") { ScriptedAgent { commandTurn() } }, scope, claudeConfig = { Path.of("/nonexistent-j3-test-config") }, processes = table)

  @Test
  fun `the store loads every thread as stored, and phase 2 rebuilds the counts from the transcript, also for an old file with no counts`() = withTempHome {
    val (store, id) = leftStore(LiveCounts(subagents = 2), leftCommand(), leftCommand(task = "b2").copy(state = "finished"))
    // Phase 1: as stored.
    assertEquals(LiveCounts(subagents = 2), store.get(id)!!.live)
    assertEquals(listOf(id), restoreLiveCounts(store))
    assertEquals(LiveCounts(commands = 1, subagents = 0, since = 5_000), store.get(id)!!.live)
    // An old file with no counts and a running command.
    val (old, oldId) = leftStore(LiveCounts(), leftCommand())
    assertTrue(oldId in restoreLiveCounts(old))
    assertEquals(1, old.get(oldId)!!.liveWork)
  }

  @Test
  fun `an unreadable transcript keeps the stored counts and says nothing`() = withTempHome { home ->
    val (store, id) = leftStore(LiveCounts(commands = 1))
    val file = home.resolve("threads").resolve(id).resolve("transcript.jsonl")
    Files.deleteIfExists(file)
    Files.createDirectories(file.resolve("not-a-file"))
    val fresh = ThreadStore()
    assertEquals(emptyList<String>(), restoreLiveCounts(fresh))
    assertEquals(LiveCounts(commands = 1), fresh.get(id)!!.live)
  }

  @Test
  fun `at start a command whose process still runs reads Running, with no agent`() = withTempHome {
    agentTest { background ->
      val table = processTable()
      val (store, id) = leftStore(LiveCounts(commands = 1), leftCommand(30, table.id(30).start.toString()))
      val session = leftSession(store, id, background, table)
      session.swept.join()
      val entry = session.liveWork.value.entries.single()
      assertEquals(LiveState.RUNNING, entry.state)
      assertEquals(LiveProvider.RESTORED, entry.provider)
      assertEquals(table.id(30), entry.identity)
      assertEquals("running", store.transcript(id).filterIsInstance<TranscriptItem.Background>().single().state)
      assertEquals(LiveCounts(commands = 1, since = 5_000), store.get(id)!!.live)
      assertEquals(emptyList<String>(), table.signals)
    }
  }

  @Test
  fun aRestoredCodexToolWithNoProcessSettlesOnceAndKeepsTheBuild() = withTempHome {
    agentTest { background ->
      val table = processTable()
      val notes = leftCommand(task = "command:notes").copy(command = "mcp.j3.update_notes", codex = true, outputPath = "")
      val call = TranscriptItem.ToolCall(notes.toolKey, notes.command, "execute", j3.agents.ToolStatus.RUNNING)
      val build = leftCommand(30, table.id(30).start.toString(), "build")
      val (store, id) = leftStore(LiveCounts(commands = 2), call, notes, build)
      val session = leftSession(store, id, background, table)
      session.swept.join()
      session.sweepBackground()
      val items = store.transcript(id)
      assertEquals("gone", items.filterIsInstance<TranscriptItem.Background>().single { it.key == notes.key }.state)
      assertTrue(items.filterIsInstance<TranscriptItem.ToolCall>().single().interrupted)
      assertEquals(1, items.filterIsInstance<TranscriptItem.CommandEnded>().size)
      assertEquals(build.key, session.liveWork.value.live.single().key)
      assertEquals(LiveCounts(commands = 1, since = build.startedAt), store.get(id)!!.live)
      session.close()
    }
  }

  @Test
  fun `at start every other running item ends GONE, says ended with session, writes no finishedAt and tells nothing`() = withTempHome {
    agentTest { background ->
      val table = processTable()
      // No kept identity; a kept pid whose start is another now; a kept identity whose process is gone.
      val (store, id) = leftStore(LiveCounts(commands = 3), leftCommand(), leftCommand(31, "2026-01-01T00:00:00Z", "b2"), leftCommand(77, table.id(30).start.toString(), "b3"))
      val heard = CopyOnWriteArrayList<j3.attention.AttentionKind>()
      store.onThread = { before, now -> heard += j3.attention.attentionEvents(before, now).map { it.kind } }
      val session = leftSession(store, id, background, table)
      session.swept.join()
      assertEquals(listOf("gone", "gone", "gone"), store.transcript(id).filterIsInstance<TranscriptItem.Background>().map { it.state })
      assertEquals(LiveCounts(), store.get(id)!!.live)
      assertEquals(7L, store.get(id)!!.finishedAt)
      assertEquals(emptyList<j3.attention.AttentionKind>(), heard)
    }
  }

  @Test
  fun `after a restart a process that only writes the file, with no kept identity, gives no Stop`() = withTempHome {
    agentTest { background ->
      // The shell writes the file, but the item kept no identity: no authority, and the item ends with its session.
      val table = processTable()
      val (store, id) = leftStore(LiveCounts(commands = 1), leftCommand())
      val session = leftSession(store, id, background, table)
      session.swept.join()
      assertTrue(session.liveWork.value.entries.none { it.state.live })
      assertEquals(emptyList<String>(), table.signals)
    }
  }

  @Test
  fun `until the check is done the row shows the kept counts`() = withTempHome {
    val (store, id) = leftStore(LiveCounts(commands = 1, since = 5_000), leftCommand())
    assertEquals(j3.ui.ThreadStatus.WORKING, j3.ui.threadStatus(store.get(id)!!))
  }

  @Test
  fun `a thread that was Working when the app closed reads failed as today, and its live command still reads Running`() = withTempHome {
    agentTest { background ->
      val table = processTable()
      val (store, id) = leftStore(LiveCounts(commands = 1), leftCommand(30, table.id(30).start.toString()), working = true)
      assertEquals(j3.threads.TurnOutcome.FAILED, store.get(id)!!.outcome)
      val session = leftSession(store, id, background, table)
      session.swept.join()
      assertEquals(LiveState.RUNNING, session.liveWork.value.entries.single().state)
      // Ruling 18: Failed outranks Working; the row still shows its live work.
      assertEquals(j3.ui.ThreadStatus.FAILED, j3.ui.threadStatus(store.get(id)!!))
      assertEquals(1, store.get(id)!!.liveWork)
    }
  }

  @Test
  fun `a restored command whose process then ends reads ended, with no new end time`() = withTempHome {
    agentTest { background ->
      val table = processTable()
      val (store, id) = leftStore(LiveCounts(commands = 1), leftCommand(30, table.id(30).start.toString()))
      val session = leftSession(store, id, background, table)
      session.liveCheckMs = 20
      session.swept.join()
      table.procs.getValue(30).living = false
      table.procs.getValue(31).living = false
      withTimeout(10_000) { while (store.transcript(id).filterIsInstance<TranscriptItem.Background>().single().state == "running") delay(10) }
      assertEquals("CHECK", store.transcript(id).filterIsInstance<TranscriptItem.Background>().single().endedBy)
      assertEquals(7L, store.get(id)!!.finishedAt)
    }
  }

  @Test
  fun `a living process whose start the system does not give now is kept for the check, not ended`() = withTempHome {
    agentTest { background ->
      // Codex on b5fbdf78be64: an unknown start is no proof of an end; the check tries again.
      val table = processTable()
      val (store, id) = leftStore(LiveCounts(commands = 1), leftCommand(30, table.id(30).start.toString()))
      table.procs[30] = table.Proc(30, null, 21)
      val session = leftSession(store, id, background, table)
      session.swept.join()
      assertEquals(LiveState.RUNNING, session.liveWork.value.entries.single().state)
      assertEquals("running", store.transcript(id).filterIsInstance<TranscriptItem.Background>().single().state)
    }
  }

  @Test
  fun `phase 2 leaves the counts of a thread whose session is open to that session`() = withTempHome {
    // Codex on b5fbdf78be64: the session swept its items meanwhile; a write of phase 2 would bring back a stale count.
    val (store, id) = leftStore(LiveCounts(), leftCommand())
    assertEquals(listOf(id), restoreLiveCounts(store) { it == id })
    assertEquals(LiveCounts(), store.get(id)!!.live)
  }

  @Test
  fun `a restored command ends by its own item, also when a new command took its task id`() = withTempHome {
    agentTest { background ->
      // Codex on b5fbdf78be64: the newest item of the task id is another command.
      val table = processTable()
      val newer = leftCommand(task = TASK).copy(key = "bg-t2-tool-x", toolKey = "t2-tool-x", startedAt = 9_000)
      val (store, id) = leftStore(LiveCounts(commands = 1), leftCommand(30, table.id(30).start.toString()))
      val session = leftSession(store, id, background, table)
      session.liveCheckMs = 20
      session.swept.join()
      store.append(id, newer)
      table.procs.getValue(30).living = false
      table.procs.getValue(31).living = false
      withTimeout(10_000) { while (store.transcript(id).filterIsInstance<TranscriptItem.Background>().first().state == "running") delay(10) }
      assertEquals(listOf("finished", "running"), store.transcript(id).filterIsInstance<TranscriptItem.Background>().map { it.state })
    }
  }

  @Test
  fun `Stop asks the agent with one message for all its entries, and the stop's turn keeps Ended and the reply's last words`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home, AGENT_SESSION)
      val prompts = CopyOnWriteArrayList<String>()
      val f = fixture(background, config, AGENT_SESSION) { text ->
        prompts += text
        if (text == "go") subagentEvents() + trialEvents(start = BackgroundStart(TASK, "/private/tmp/claude-501/$PROJECT/$AGENT_SESSION/tasks/$TASK.output")) +
                          trialEvents("bg-2", start = BackgroundStart("b2", "/private/tmp/claude-501/$PROJECT/$AGENT_SESSION/tasks/b2.output")) + ended
        else listOf(AgentEvent.MessageChunk("Asked."), AgentEvent.TurnEnded("end_turn"))
      }
      f.session.liveStop.termMs = 60_000
      f.session.send("go")
      val said = f.thread().lastSaid
      // One command ended in this reply: it is under Ended.
      f.session.backgroundEnded("b2", j3.threads.BackgroundState.FINISHED, 0, System.currentTimeMillis())
      assertEquals(1, f.live().endedOfReply().size)
      val keys = f.live().live.map { it.key }
      assertTrue(f.session.stopLive(keys))
      f.await { prompts.size == 2 }
      assertEquals(2, prompts.last().lines().size)
      assertTrue(prompts.last().lines().all { it.startsWith("Stop the background ") })
      f.await { !f.live().turnRuns && f.thread().turnStartedAt == null }
      assertEquals(1, f.live().endedOfReply().size)
      assertEquals(said, f.thread().lastSaid)
      assertTrue(f.live().live.all { it.state == LiveState.STOPPING })
    }
  }

  @Test
  fun `a stop message that is not taken rolls the entries back to Running, and Stop is off while a turn runs`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
      val f = fixture(background, config, beforeLast = { if (it == "slow") gate.await() }) { text -> if (text == "go") commandTurn() else listOf(AgentEvent.MessageChunk("…")) + ended }
      f.session.send("go")
      // A turn runs: the stop's message is not taken.
      val turn = f.session.start("slow")
      f.await { f.live().turnRuns }
      val key = f.live().live.single().key
      f.session.stopLive(listOf(key))
      f.await { f.live().live.single().state == LiveState.RUNNING && f.live().live.single().stop == null }
      gate.complete(Unit)
      turn.join()
    }
  }

  @Test
  fun `with no agent Stop ends a restored command's own process at once, and never the agent or j3`() = withTempHome {
    agentTest { background ->
      val table = processTable()
      val (store, id) = leftStore(LiveCounts(commands = 1), leftCommand(30, table.id(30).start.toString()))
      val session = leftSession(store, id, background, table)
      session.swept.join()
      session.liveStop.killMs = 100
      session.liveStop.lookMs = 50
      assertTrue(session.stopLive(listOf(session.liveWork.value.entries.single().key)))
      withTimeout(10_000) { while (session.liveWork.value.entries.single().state.live) delay(10) }
      assertEquals(LiveState.STOPPED, session.liveWork.value.entries.single().state)
      assertEquals(EndedBy.STOP_TERM, session.liveWork.value.entries.single().endedBy)
      assertEquals(listOf("TERM 30", "TERM 31"), table.signals)
      // The entry ends in the step before its item is written.
      withTimeout(10_000) { while (store.transcript(id).filterIsInstance<TranscriptItem.Background>().single().state == "running") delay(10) }
      assertEquals("stopped", store.transcript(id).filterIsInstance<TranscriptItem.Background>().single().state)
    }
  }

  @Test
  fun `with no agent and no kept identity Stop is off`() = withTempHome {
    agentTest { background ->
      val table = processTable()
      // A process that the check cannot confirm keeps the entry, with no authority (an unknown start).
      val (store, id) = leftStore(LiveCounts(commands = 1), leftCommand(30, table.id(30).start.toString()))
      table.procs[30] = table.Proc(30, null, 21)
      val session = leftSession(store, id, background, table)
      session.swept.join()
      // The kept identity is the item's; its start is unknown now: the signal compares it and refuses.
      session.liveStop.termMs = 0
      session.liveStop.killMs = 50
      session.liveStop.lookMs = 50
      session.stopLive(listOf(session.liveWork.value.entries.single().key))
      delay(400)
      assertEquals(emptyList<String>(), table.signals)
    }
  }

  @Test
  fun `the agent's exit keeps a command whose process start the system does not give now`() = withTempHome { home ->
    agentTest { background ->
      // Codex on the fixes of Run 2: an unknown start proves no end, also at the agent's exit.
      val (config, _) = config(home)
      val table = processTable()
      val made = CopyOnWriteArrayList<ProcessAgent>()
      val f = processFixture(background, config, table, made) { commandTurn() }
      f.session.send("go")
      f.await { f.live().entries.single().identity != null }
      table.procs[30] = table.Proc(30, null, 21)
      made.last().agent.exit.complete(1)
      f.await { !f.live().entries.single().agentAlive }
      assertEquals(LiveState.RUNNING, f.live().entries.single().state)
    }
  }

  @Test
  fun `a session whose transcript cannot be read keeps the stored counts`() = withTempHome { home ->
    agentTest { background ->
      val (store, id) = leftStore(LiveCounts(commands = 1), leftCommand())
      val file = home.resolve("threads").resolve(id).resolve("transcript.jsonl")
      Files.deleteIfExists(file)
      Files.createDirectories(file.resolve("not-a-file"))
      val fresh = ThreadStore()
      val session = leftSession(fresh, id, background, processTable())
      session.swept.join()
      assertEquals(LiveCounts(commands = 1), fresh.get(id)!!.live)
    }
  }

  private fun user(turn: Int, text: String = "go") = TranscriptItem.UserMessage("t$turn-u", text)

  /** A command of turn [turn] that ended, and the notice of its end. */
  private fun endedCommand(turn: Int, task: String, state: j3.threads.BackgroundState = j3.threads.BackgroundState.FINISHED, exit: Int? = 0, at: Long? = 9_000) =
    j3.threads.backgroundEnd(leftCommand(task = task).copy(key = "bg-t$turn-tool-$task", toolKey = "t$turn-tool-$task", endedBy = "RECORD"), state, exit, at)

  @Test
  fun `after a restart Ended shows what ended in the last reply, and the thread is not told as finished again`() = withTempHome {
    agentTest { background ->
      val table = processTable()
      val (old, oldNotice) = endedCommand(1, "old")
      val (late, lateNotice) = endedCommand(1, "late", exit = 0, at = 20_000)
      val (failed, failedNotice) = endedCommand(2, "failed", j3.threads.BackgroundState.FAILED, exit = 2, at = 30_000)
      val lives = leftCommand(30, table.id(30).start.toString()).copy(key = "bg-t2-tool-$TASK", toolKey = "t2-tool-$TASK")
      val gone = leftCommand(task = "gone").copy(key = "bg-t2-tool-gone", toolKey = "t2-tool-gone")
      // `late` began in turn 1 and ended in turn 2; the last turn is a Stop's own message, which is no reply.
      val (store, id) = leftStore(
        LiveCounts(commands = 2), user(1), old, oldNotice, late, user(2), lateNotice, failed, failedNotice, lives, gone,
        user(3, "Stop the background command failed: sleep 600").copy(stop = true),
      )
      val session = leftSession(store, id, background, table)
      session.liveCheckMs = 20
      session.agentsDoneWaitMs = 20
      session.swept.join()
      val state = session.liveWork.value
      assertEquals(listOf("bg-t2-tool-failed", "bg-t1-tool-late", "bg-t2-tool-gone"), state.endedOfReply().map { it.key })
      assertEquals(listOf(LiveState.FAILED, LiveState.ENDED, LiveState.GONE), state.endedOfReply().map { it.state })
      assertEquals(2, state.endedOfReply().first().exit)
      assertEquals(listOf("bg-t2-tool-$TASK"), state.live.map { it.key })
      val groups = j3.ui.details.liveGroups(state, false, false, false, false, 40_000)
      assertEquals(listOf(1, 3), listOf(groups.background!!.size, groups.ended!!.size))
      assertEquals("ended with session", groups.ended!!.last().end.single().text)
      // The command that was left ends: its end was no news of this run.
      table.procs.getValue(30).living = false
      table.procs.getValue(31).living = false
      withTimeout(10_000) { while (session.liveWork.value.live.isNotEmpty()) delay(10) }
      delay(200)
      assertEquals(4, session.liveWork.value.endedOfReply().size)
      assertEquals(7L, store.get(id)!!.finishedAt)
    }
  }

  @Test
  fun `after a restart and a rewind the end of a command that was left is still no news`() = withTempHome {
    agentTest { background ->
      val table = processTable()
      val lives = leftCommand(30, table.id(30).start.toString())
      val (store, id) = leftStore(LiveCounts(commands = 1), user(1), lives, user(2))
      val session = leftSession(store, id, background, table)
      session.liveCheckMs = 20
      session.agentsDoneWaitMs = 20
      assertEquals("go", session.rewind("t2-u", restoreFiles = false))
      table.procs.getValue(30).living = false
      table.procs.getValue(31).living = false
      withTimeout(10_000) { while (session.liveWork.value.live.isNotEmpty()) delay(10) }
      delay(200)
      assertEquals(listOf(lives.key), session.liveWork.value.endedOfReply().map { it.key })
      assertEquals(7L, store.get(id)!!.finishedAt)
    }
  }

  @Test
  fun `after a restart a thread whose last reply left nothing has no group`() = withTempHome {
    agentTest { background ->
      val (old, notice) = endedCommand(1, "old")
      val (store, id) = leftStore(LiveCounts(), user(1), old, notice, user(2))
      val session = leftSession(store, id, background, processTable())
      session.swept.join()
      assertEquals(LiveWorkState(), session.liveWork.value)
    }
  }

  @Test
  fun `after a rewind Ended shows only the work of the turns that are shown, and Undo brings the rest back`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val table = processTable()
      val f = processFixture(background, config, table, CopyOnWriteArrayList()) { text ->
        when (text) {
          "go" -> commandTurn()
          "two" -> trialEvents("bg-2", start = BackgroundStart("b2", followed.outputPath.replace(TASK, "b2"))) + ended
          else -> ended
        }
      }
      f.session.send("go")
      f.await { f.live().entries.singleOrNull()?.identity != null }
      f.session.backgroundEnded(TASK, j3.threads.BackgroundState.FINISHED, 0, System.currentTimeMillis())
      val first = f.live().endedOfReply().single().key
      f.session.send("two")
      f.session.backgroundEnded("b2", j3.threads.BackgroundState.FINISHED, 0, System.currentTimeMillis())
      val second = f.live().endedOfReply().single().key
      assertEquals("two", f.session.rewind("t2-u", restoreFiles = false))
      assertEquals(listOf(first), f.live().endedOfReply().map { it.key })
      assertTrue(f.session.undoRewind(f.items().filterIsInstance<TranscriptItem.Cut>().single().key))
      assertEquals(listOf(second), f.live().endedOfReply().map { it.key })
      // Back to before everything: nothing of it stays.
      assertEquals("go", f.session.rewind("t1-u", restoreFiles = false))
      assertEquals(emptyList<LiveEntry>(), f.live().entries)
    }
  }

  @Test
  fun `a command of a hidden turn that still runs is shown while it runs, and not under Ended`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val table = processTable()
      val f = processFixture(background, config, table, CopyOnWriteArrayList()) { text -> if (text == "two") commandTurn() else ended }
      f.session.send("one")
      f.session.send("two")
      f.await { f.live().entries.singleOrNull()?.identity != null }
      f.session.rewind("t2-u", restoreFiles = false)
      assertEquals(1, f.live().live.size)
      table.procs.getValue(30).living = false
      table.procs.getValue(31).living = false
      f.await { f.live().live.isEmpty() }
      assertEquals(emptyList<LiveEntry>(), f.live().endedOfReply())
      assertEquals(emptyList<String>(), table.signals)
    }
  }

  @Test
  fun `the 5 s of a session's Stop wait for a message that is still on its way`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val table = processTable()
      val f = processFixture(background, config, table, CopyOnWriteArrayList()) { text -> if (text == "go") commandTurn() else ended }
      f.session.send("go")
      f.await { f.live().entries.single().identity != null }
      val here = kotlinx.coroutines.CompletableDeferred<Unit>()
      val goOn = kotlinx.coroutines.CompletableDeferred<Unit>()
      f.session.switchSeams.at = { if (it == SwitchStep.CLAIMING) { here.complete(Unit); goOn.await() } }
      f.session.liveStop.termMs = 50
      f.session.liveStop.killMs = 50
      f.session.liveStop.lookMs = 50
      assertTrue(f.session.stopLive(listOf(f.live().live.single().key)))
      here.await()
      delay(400)
      assertEquals(emptyList<String>(), table.signals)
      assertEquals(LiveState.STOPPING, f.live().live.single().state)
      goOn.complete(Unit)
      f.await { table.signals.isNotEmpty() }
      f.await { f.live().live.isEmpty() }
      assertEquals(LiveState.STOPPED, f.live().entries.single().state)
      assertEquals(listOf("TERM 30", "TERM 31"), table.signals)
    }
  }

  @Test
  fun `an agent that exits while a Stop's message is on its way leaves the command to j3`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val table = processTable()
      val made = CopyOnWriteArrayList<ProcessAgent>()
      val f = processFixture(background, config, table, made) { text -> if (text == "go") commandTurn() else ended }
      f.session.send("go")
      f.await { f.live().entries.single().identity != null }
      val here = kotlinx.coroutines.CompletableDeferred<Unit>()
      val goOn = kotlinx.coroutines.CompletableDeferred<Unit>()
      f.session.switchSeams.at = { if (it == SwitchStep.CLAIMING) { here.complete(Unit); goOn.await() } }
      f.session.liveStop.termMs = 60_000
      f.session.liveStop.killMs = 50
      f.session.liveStop.lookMs = 50
      assertTrue(f.session.stopLive(listOf(f.live().live.single().key)))
      here.await()
      made.last().agent.exit.complete(1)
      f.await { f.live().live.isEmpty() }
      goOn.complete(Unit)
      assertEquals(LiveState.STOPPED, f.live().entries.single().state)
      assertEquals(listOf("TERM 30", "TERM 31"), table.signals)
    }
  }

  @Test
  fun `a restored command whose process start is not known offers no Stop until it is`() = withTempHome {
    agentTest { background ->
      val table = processTable()
      val (store, id) = leftStore(LiveCounts(commands = 1), leftCommand(30, table.id(30).start.toString()))
      val shell = table.procs.getValue(30)
      table.procs[30] = table.Proc(30, null, 21)
      val session = leftSession(store, id, background, table)
      session.liveCheckMs = 20
      session.swept.join()
      fun item() = j3.ui.details.liveGroups(session.liveWork.value, false, false, session.agentConnected(), false, 6_000, session.askableOwner()).background!!.single()
      fun line() = j3.ui.chat.runningLines(emptyList(), session.liveWork.value.live, turnRuns = false, queued = false).single()
      assertEquals(false, item().stop!!.enabled)
      assertEquals("Stop · j3 cannot end this process", item().stopTip)
      assertEquals(false, line().stop.enabled)
      assertEquals(false, session.stopLive(listOf(item().key)))
      table.procs[30] = shell
      withTimeout(10_000) { while (item().stop?.enabled != true) delay(10) }
      assertTrue(line().stop.enabled)
      assertEquals("Stop · ends the process", item().stopTip)
      assertEquals(emptyList<String>(), table.signals)
    }
  }

  @Test
  fun `the agent's exit ends its command also when an older command with the same task id outlives its own agent`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val table = processTable()
      val made = CopyOnWriteArrayList<ProcessAgent>()
      var calls = 0
      val f = processFixture(background, config, table, made) { if (calls++ == 0) commandTurn() else trialEvents("again", start = followed) + ended }
      f.session.send("go")
      f.await { f.live().entries.single().identity != null }
      made.last().agent.exit.complete(1)
      f.await { !f.live().entries.single().agentAlive }
      f.session.send("again")
      f.await { f.live().live.size == 2 }
      made.last().agent.exit.complete(1)
      // The entry ends in the step before its item is written.
      f.await { f.live().live.size == 1 && f.background().any { it.state != "running" } }
      assertEquals(listOf("running", "gone"), f.background().map { it.state })
    }
  }

  @Test
  fun `a command that an earlier run left goes under Ended when it ends, with no other ended work`() = withTempHome {
    agentTest { background ->
      val table = processTable()
      val (store, id) = leftStore(LiveCounts(commands = 1), user(1), leftCommand(30, table.id(30).start.toString()))
      val session = leftSession(store, id, background, table)
      session.liveCheckMs = 20
      session.agentsDoneWaitMs = 20
      session.swept.join()
      table.procs.getValue(30).living = false
      table.procs.getValue(31).living = false
      withTimeout(10_000) { while (session.liveWork.value.live.isNotEmpty()) delay(10) }
      delay(200)
      assertEquals(1, session.liveWork.value.endedOfReply().size)
      assertEquals(7L, store.get(id)!!.finishedAt)
    }
  }

  @Test
  fun `a rewind back to a reply of an earlier run does not tell the end of its work`() = withTempHome {
    agentTest { background ->
      val table = processTable()
      val (store, id) = leftStore(LiveCounts(commands = 1), user(1), leftCommand(30, table.id(30).start.toString()))
      val session = ThreadSession(id, store, AgentDefinition("scripted", "Scripted") { ScriptedAgent { ended } }, background, claudeConfig = { Path.of("/nonexistent-j3-test-config") }, processes = table)
      session.liveCheckMs = 20
      session.agentsDoneWaitMs = 20
      session.send("two")
      assertEquals("two", session.rewind("t2-u", restoreFiles = false))
      val finished = store.get(id)!!.finishedAt
      table.procs.getValue(30).living = false
      table.procs.getValue(31).living = false
      withTimeout(10_000) { while (session.liveWork.value.live.isNotEmpty()) delay(10) }
      delay(200)
      assertEquals(finished, store.get(id)!!.finishedAt)
      assertEquals(1, session.liveWork.value.endedOfReply().size)
    }
  }

  @Test
  fun `a Stop's message goes to no agent that started since, and leaves no trace in the thread`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val table = processTable()
      val made = CopyOnWriteArrayList<ProcessAgent>()
      val prompts = CopyOnWriteArrayList<String>()
      val f = processFixture(background, config, table, made) { text -> prompts += text; if (text == "go") commandTurn() else ended }
      f.session.send("go")
      f.await { f.live().entries.single().identity != null }
      f.session.liveStop.termMs = 60_000
      f.session.liveStop.killMs = 50
      f.session.liveStop.lookMs = 50
      // The agent exits when the turn of the Stop has begun, before it has the message.
      f.store.onThread = { _, now -> if (now.state == j3.threads.ThreadState.WORKING) made.first().agent.exit.complete(1) }
      assertTrue(f.session.stopLive(listOf(f.live().live.single().key)))
      f.await { f.live().live.isEmpty() }
      f.await { !f.session.busy }
      assertEquals(listOf("go"), prompts.toList())
      assertEquals(1, made.size)
      assertEquals(listOf("go"), f.items().filterIsInstance<TranscriptItem.UserMessage>().map { it.text })
      assertEquals(emptyList<TranscriptItem.Notice>(), f.items().filterIsInstance<TranscriptItem.Notice>().filter { it.isError })
      assertEquals(LiveState.STOPPED, f.live().entries.single().state)
      assertEquals(listOf("TERM 30", "TERM 31"), table.signals)
    }
  }

  @Test
  fun `a Stop's message that a turn of the agent's own leaves behind is dropped, and the stop is let go`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val made = CopyOnWriteArrayList<ProcessAgent>()
      val f = processFixture(background, config, processTable(), made) { commandTurn() }
      f.session.send("go")
      val key = f.live().live.single().key
      val between = kotlinx.coroutines.CompletableDeferred<Unit>()
      // The turn that the agent opened by itself breaks: what waits then waits for the user.
      made.last().own = object : j3.agents.OwnTurn {
        override val startedAt = System.currentTimeMillis()
        override val events = kotlinx.coroutines.flow.flow<AgentEvent> { between.await(); throw java.io.IOException("gone") }
        override val endedBy: String? = null
        override fun end(reason: String) {}
      }
      assertTrue(f.session.stopLive(listOf(key)))
      f.await { f.session.queued.value.isNotEmpty() }
      assertEquals(LiveState.STOPPING, f.live().live.single().state)
      between.complete(Unit)
      f.await { f.live().live.single().state == LiveState.RUNNING }
      assertEquals(emptyList<Any>(), f.session.queued.value.toList())
    }
  }

  @Test
  fun `words of the user that read as a Stop's message are a reply, and only the mark says that it is a Stop's`() {
    val (work, notice) = endedCommand(1, "a1")
    val typed = user(2, "Stop the background command a1: sleep 600")
    val asReply = shownEnds(listOf(user(1), work, notice, typed))
    assertEquals(2L to emptyList<String>(), asReply.turn to asReply.ended.map { it.key })
    val asStop = shownEnds(listOf(user(1), work, notice, typed.copy(stop = true)))
    assertEquals(1L to listOf(work.key), asStop.turn to asStop.ended.map { it.key })
  }

  @Test
  fun `after a rewind the last words are of the last reply that is shown, and Undo brings the others back`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val f = fixture(background, config) { text -> listOf(AgentEvent.MessageChunk("Said to $text."), AgentEvent.TurnEnded("end_turn")) }
      f.session.send("one")
      f.session.send("two")
      assertEquals("Said to two.", f.thread().lastSaid)
      f.session.rewind("t2-u", restoreFiles = false)
      assertEquals("Said to one.", f.thread().lastSaid)
      f.session.undoRewind(f.items().filterIsInstance<TranscriptItem.Cut>().single().key)
      assertEquals("Said to two.", f.thread().lastSaid)
      f.session.rewind("t1-u", restoreFiles = false)
      assertEquals(null, f.thread().lastSaid)
    }
  }

  @Test
  fun `after a rewind to a turn that did not end well there are no last words, as before that rewind`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val f = fixture(background, config) { text ->
        // After a failure the agent starts anew, and the conversation stands before the message.
        listOf(AgentEvent.MessageChunk("Said to ${text.lines().last()}."), if (text == "fail") AgentEvent.Failed("It broke.") else AgentEvent.TurnEnded("end_turn"))
      }
      f.session.send("one")
      f.session.send("fail")
      assertEquals(null, f.thread().lastSaid)
      f.session.send("three")
      assertEquals("Said to three.", f.thread().lastSaid)
      f.session.rewind("t3-u", restoreFiles = false)
      assertEquals(null, f.thread().lastSaid)
      // The failed turn is cut away too: the words of the turn before it, which ended well.
      f.session.rewind("t2-u", restoreFiles = false)
      assertEquals("Said to one.", f.thread().lastSaid)
      f.session.undoRewind(f.items().filterIsInstance<TranscriptItem.Cut>().last().key)
      assertEquals(null, f.thread().lastSaid)
    }
  }

  @Test
  fun `cutting a failed last turn away brings the last words of the turn before it`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val f = fixture(background, config) { text ->
        listOf(AgentEvent.MessageChunk("Said to $text."), if (text == "fail") AgentEvent.Failed("It broke.") else AgentEvent.TurnEnded("end_turn"))
      }
      f.session.send("one")
      f.session.send("fail")
      f.session.rewind("t2-u", restoreFiles = false)
      assertEquals("Said to one.", f.thread().lastSaid)
    }
  }
}
