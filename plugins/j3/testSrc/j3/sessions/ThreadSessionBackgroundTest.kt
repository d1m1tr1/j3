package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.SessionInfo
import j3.agents.ToolStatus
import j3.agents.agentTest
import j3.threads.BackgroundKind
import j3.threads.BackgroundStart
import j3.threads.TRIAL_AGENT
import j3.threads.TRIAL_AGENT_PATH
import j3.threads.TRIAL_RECEIPT
import j3.threads.TRIAL_OUTPUT
import j3.threads.TRIAL_PATH
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.TranscriptReducer
import j3.withTempHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

private const val COMMAND = "./gradlew test --tests 'app.*'"
private const val TASK = "bii5195wh"
private const val PROJECT = "-private-tmp-j3-spike-work"

/** The updates of the trial of 2026-12-10 for one call, as the connection gives them. With [asked] false the call never says that it runs in the background. */
internal fun trialEvents(id: String = "bg-1", asked: Boolean = true, start: BackgroundStart = BackgroundStart(TASK, TRIAL_PATH), output: String = TRIAL_OUTPUT): List<AgentEvent> = listOf(
  AgentEvent.ToolCallStarted(id, "Terminal", "execute", toolName = "Bash"),
  AgentEvent.ToolCallUpdated(id, null, COMMAND, null, null, command = COMMAND, backgroundAsked = asked),
  AgentEvent.ToolCallUpdated(id, null, null, null, null, backgroundAsked = asked),
  AgentEvent.ToolCallUpdated(id, ToolStatus.DONE, null, "```console\n$output\n```", null, background = start),
)

/** The agent's id of the tool call that started the subagent in the trial of 2026-12-10 (`subagent.jsonl`). */
internal const val AGENT_CALL = "toolu_017WRH73WQT9h7ivi3wHfMwq"

/** The agent session of that trial. */
internal const val AGENT_SESSION = "7fe19570-f72a-4562-a388-35e6101bec79"

/** The start of the subagent of that trial. */
internal val AGENT_START = BackgroundStart(TRIAL_AGENT, TRIAL_AGENT_PATH, BackgroundKind.SUBAGENT)

/**
 * The updates of that trial for the call that started the subagent, as the connection gives them: `subagent.jsonl`
 * lines 15, 17, 18, 19, 22 and 23. The prompt of the subagent is a text of the test.
 */
internal fun subagentEvents(id: String = AGENT_CALL, start: BackgroundStart = AGENT_START, title: String = "Wait and say ok"): List<AgentEvent> = listOf(
  AgentEvent.ToolCallStarted(id, "Task", "think", toolName = "Agent"),
  AgentEvent.ToolCallUpdated(id, null, title, null, null, toolName = "Agent"),
  AgentEvent.ToolCallUpdated(id, null, null, null, null, toolName = "Agent"),
  AgentEvent.ToolCallUpdated(id, null, null, "Do the work.", null, toolName = "Agent", backgroundAsked = true),
  AgentEvent.ToolCallUpdated(id, null, null, null, null, toolName = "Agent", backgroundAsked = true, background = start),
  AgentEvent.ToolCallUpdated(id, ToolStatus.DONE, null, TRIAL_RECEIPT, null, toolName = "Agent", background = start),
)

/** An agent that answers each message with the events that [turn] gives for it, and then ends the turn. Its session is [session]. */
internal class ScriptedAgent(
  private val session: String = "s-1",
  /** Runs in each prompt before its last event. A test holds a turn open with it. */
  private val beforeLast: (suspend (String) -> Unit)? = null,
  private val turn: (String) -> List<AgentEvent>,
) : AgentConnection {
  /** Completed by a test when the process of the agent ends. */
  val exit = kotlinx.coroutines.CompletableDeferred<Int>()
  override val exited: kotlinx.coroutines.Deferred<Int> get() = exit
  @Volatile var closed = false
  override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo(session, emptyList(), null)
  override fun prompt(text: String): Flow<AgentEvent> = flow {
    val events = turn(text)
    for ((index, event) in events.withIndex()) {
      if (index == events.lastIndex) beforeLast?.invoke(text)
      emit(event)
    }
  }
  override suspend fun answerPermission(requestId: String, choiceId: String?) {}
  override suspend fun selectModel(modelId: String) {}
  override suspend fun selectEffort(effortId: String) {}
  override suspend fun selectMode(modeId: String) = true
  override suspend fun cancel() {}
  override fun close() { closed = true }
}

class ThreadSessionBackgroundTest {
  /** [agents] are the agents that the session made, in order. */
  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val agents: List<ScriptedAgent> = emptyList()) {
    fun agent(): ScriptedAgent = agents.last()
    fun items() = store.transcript(id)
    fun notices() = items().filterIsInstance<TranscriptItem.CommandEnded>()
    fun background() = items().filterIsInstance<TranscriptItem.Background>()
  }

  private fun fixture(
    scope: CoroutineScope, config: Path? = null, agentSession: String = "s-1", beforeLast: (suspend (String) -> Unit)? = null, turn: (String) -> List<AgentEvent>,
  ): Fixture {
    val store = ThreadStore()
    val id = store.create("/tmp", "scripted", null, "New thread").id
    val made = java.util.concurrent.CopyOnWriteArrayList<ScriptedAgent>()
    val agent = AgentDefinition("scripted", "Scripted") { ScriptedAgent(agentSession, beforeLast, turn).also { made += it } }
    // Without a config folder of the test, the record is looked for where there is none.
    val session = ThreadSession(id, store, agent, scope, claudeConfig = { config ?: Path.of("/nonexistent-j3-test-config") })
    session.recordPollMs = 20
    return Fixture(store, id, session, made)
  }

  /** The start of the trial's task in the session `s-1`, which is the session of [ScriptedAgent]. */
  private val followed = BackgroundStart(TASK, "/private/tmp/claude-501/$PROJECT/s-1/tasks/$TASK.output")

  private fun followedTurn() = trialEvents(start = followed, output = TRIAL_OUTPUT.replace(TRIAL_PATH, followed.outputPath)) + ended

  /** A config folder with an empty record of the session `s-1`. Gives the folder and the record. */
  private fun config(home: Path, record: Boolean = true, session: String = "s-1"): Pair<Path, Path> {
    val config = home.resolve("claude-config")
    val file = Files.createDirectories(config.resolve("projects").resolve(PROJECT)).resolve("$session.jsonl")
    if (record) Files.writeString(file, "{\"type\":\"user\"}\n")
    return config to file
  }

  private fun add(file: Path, text: String) {
    Files.writeString(file, text, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
  }

  /** Waits for the notice of an end, and for the state of its item. The notice is written first, and the item gets its state after it. */
  private suspend fun Fixture.awaitNotice() = withTimeout(10_000) { while (notices().isEmpty() || notices().size > background().count { it.state != "running" }) delay(10) }

  /**
   * Waits until the session follows no task. The session takes a task out of the followed tasks after the item of
   * the task has its end. So a reader that sees the end can still see the task as followed for a moment.
   */
  private suspend fun Fixture.awaitUnfollowed() = withTimeout(10_000) { while (session.followedTasks.isNotEmpty()) delay(10) }

  private suspend fun Fixture.awaitState(state: String) {
    awaitNotice()
    assertEquals(state, background().single().state)
  }

  @Test
  fun anUnfinishedOrdinaryAcpCallEndsWithItsPrompt() = withTempHome {
    agentTest { background ->
      for (reason in listOf("end_turn", "cancelled")) {
        val f = fixture(background) {
          listOf(
            AgentEvent.ToolCallStarted("notes", "mcp.j3.update_notes", "execute"),
            AgentEvent.ToolCallUpdated("notes", ToolStatus.RUNNING, null, null, null),
            AgentEvent.TurnEnded(reason),
          )
        }
        try {
          f.session.send("test")
          assertTrue(f.items().filterIsInstance<TranscriptItem.ToolCall>().single().interrupted)
          assertTrue(f.background().isEmpty() && f.session.liveWork.value.live.isEmpty())
        }
        finally {
          f.session.close()
        }
      }
    }
  }

  @Test
  fun `the recorded line makes the item finished, and adds the notice after the last item of the turn`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      val f = fixture(background, config) { followedTurn() }
      f.session.send("go")
      assertEquals("running", f.background().single().state)
      val before = System.currentTimeMillis()
      add(record, "$RECORDED_END\n")
      f.awaitState("finished")
      val item = f.background().single()
      assertEquals(0, item.exit)
      assertTrue(item.endedAt!! >= before, "ended at ${item.endedAt}")
      assertEquals(listOf("UserMessage", "ToolCall", "Background", "AgentMessage", "CommandEnded"), f.items().map { it::class.simpleName })
      val notice = f.items().last() as TranscriptItem.CommandEnded
      assertEquals(TranscriptItem.CommandEnded("bg-end-${item.toolKey}", COMMAND, "finished", 0, notice.seconds), notice)
      assertEquals((item.endedAt!! - item.startedAt) / 1000, notice.seconds)
      f.awaitUnfollowed()
      // The end reaches the disk with no other write after it: a second store reads it.
      withTimeout(10_000) { while (ThreadStore().transcript(f.id).none { it is TranscriptItem.CommandEnded }) delay(10) }
      assertEquals(listOf("finished"), ThreadStore().transcript(f.id).filterIsInstance<TranscriptItem.Background>().map { it.state })
      assertEquals(1, ThreadStore().transcript(f.id).count { it is TranscriptItem.CommandEnded })
    }
  }

  @Test
  fun `a failed line and a killed line give failed and stopped`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      val f = fixture(background, config) { followedTurn() }
      f.session.send("go")
      add(record, RECORDED_END.replace("<status>completed", "<status>failed").replace("(exit code 0)", "(exit code 1)") + "\n")
      f.awaitNotice()
      assertEquals("failed", f.background().single().state)
      assertEquals(1, f.background().single().exit)
      assertEquals(listOf("failed" to 1), f.items().filterIsInstance<TranscriptItem.CommandEnded>().map { it.state to it.exit })
    }
    agentTest { background ->
      val (config, record) = config(home.resolve("second"))
      val f = fixture(background, config) { followedTurn() }
      f.session.send("go")
      add(record, RECORDED_END.replace("<status>completed", "<status>killed").replace(" (exit code 0)", "") + "\n")
      f.awaitNotice()
      assertEquals("stopped", f.background().single().state)
      assertEquals(null, f.background().single().exit)
      assertEquals(listOf("stopped" to null), f.items().filterIsInstance<TranscriptItem.CommandEnded>().map { it.state to it.exit })
    }
  }

  @Test
  fun `the same line read twice gives one notice`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      val f = fixture(background, config) { followedTurn() }
      f.session.send("go")
      add(record, "$RECORDED_END\n$RECORDED_END\n")
      f.awaitState("finished")
      add(record, RECORDED_END.replace("<status>completed", "<status>failed") + "\n")
      delay(200)
      assertEquals("finished", f.background().single().state)
      assertEquals(1, f.items().count { it is TranscriptItem.CommandEnded })
    }
  }

  @Test
  fun `with no record file the item stays running, and the record that comes later ends it`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home, record = false)
      val f = fixture(background, config) { followedTurn() }
      f.session.send("go")
      delay(200)
      assertEquals("running", f.background().single().state)
      assertEquals(setOf(TASK), f.session.followedTasks)
      assertEquals(0, f.items().count { it is TranscriptItem.CommandEnded })
      add(record, "$RECORDED_END\n")
      f.awaitState("finished")
    }
  }

  @Test
  fun `an output path of another session is not followed`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      // The trial's path names the trial's session, not `s-1`.
      val elsewhere = Files.createDirectories(config.resolve("projects").resolve("-private-tmp-j3-spike-work")).resolve("406ae945-834c-41fb-8951-8ed0d0d8dd48.jsonl")
      val f = fixture(background, config) { trialEvents() + ended }
      f.session.send("go")
      add(elsewhere, "$RECORDED_END\n")
      delay(200)
      assertEquals("running", f.background().single().state)
    }
  }

  @Test
  fun `the words of the agent after an end start a new row`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
      val store = ThreadStore()
      val id = store.create("/tmp", "scripted", null, "New thread").id
      val agent = AgentDefinition("scripted", "Scripted") {
        object : AgentConnection by ScriptedAgent(turn = { emptyList() }) {
          override fun prompt(message: j3.agents.Message): Flow<AgentEvent> = prompt(message.text)
          override fun prompt(message: j3.agents.Message, dispatch: j3.agents.Dispatch): Flow<AgentEvent> = kotlinx.coroutines.flow.flow { if (dispatch.claim()) prompt(message.text).collect { emit(it) } }
          override fun prompt(text: String): Flow<AgentEvent> = flow {
            for (event in trialEvents(start = followed)) emit(event)
            emit(AgentEvent.MessageChunk("Started. "))
            gate.await()
            emit(AgentEvent.MessageChunk("It ended."))
            emit(AgentEvent.TurnEnded("end_turn"))
          }
        }
      }
      val session = ThreadSession(id, store, agent, background, claudeConfig = { config })
      session.recordPollMs = 20
      val f = Fixture(store, id, session)
      val turn = launch { session.send("go") }
      // The first words of the agent are there before the end is written: the notice stands after them.
      withTimeout(10_000) { while (f.items().none { it is TranscriptItem.AgentMessage }) delay(10) }
      add(record, "$RECORDED_END\n")
      f.awaitState("finished")
      gate.complete(Unit)
      turn.join()
      assertEquals(listOf("UserMessage", "ToolCall", "Background", "AgentMessage", "CommandEnded", "AgentMessage"), f.items().map { it::class.simpleName })
      assertEquals(listOf("Started. ", "It ended."), f.items().filterIsInstance<TranscriptItem.AgentMessage>().map { it.text })
    }
  }

  private val ended = listOf(AgentEvent.MessageChunk("The suite is running in the background."), AgentEvent.TurnEnded("end_turn"))

  @Test
  fun `a call that runs in the background leaves one running item, and the session follows its task`() = withTempHome {
    agentTest { background ->
      val f = fixture(background) { trialEvents() + ended }
      f.session.send("go")
      val call = f.items().filterIsInstance<TranscriptItem.ToolCall>().single()
      assertEquals(
        listOf(TranscriptItem.Background("bg-${call.key}", TASK, call.key, COMMAND, TRIAL_PATH, startedAt = call.endedAt!!, sessionId = "s-1")),
        f.background(),
      )
      assertEquals("running", f.background().single().state)
      assertEquals(setOf(TASK), f.session.followedTasks)
      // The item stands after its call and before the words of the agent that follow.
      assertEquals(listOf("UserMessage", "ToolCall", "Background", "AgentMessage"), f.items().map { it::class.simpleName })
    }
  }

  @Test
  fun `the tool call item is the one that the reducer makes without this part`() = withTempHome {
    agentTest { background ->
      val f = fixture(background) { trialEvents() + ended }
      f.session.send("go")
      val reducer = TranscriptReducer(1)
      val plain = trialEvents().mapNotNull { reducer.apply(it) }.last() as TranscriptItem.ToolCall
      fun untimed(call: TranscriptItem.ToolCall) = call.copy(startedAt = null, endedAt = null, outputAt = null)
      assertEquals(untimed(plain), untimed(f.items().filterIsInstance<TranscriptItem.ToolCall>().single()))
    }
  }

  @Test
  fun `a call with the text and no ask writes no item`() = withTempHome {
    agentTest { background ->
      val f = fixture(background) { trialEvents(asked = false) + ended }
      f.session.send("go")
      assertEquals(emptyList<TranscriptItem.Background>(), f.background())
      assertEquals(emptySet<String>(), f.session.followedTasks)
      assertEquals(listOf("UserMessage", "ToolCall", "AgentMessage"), f.items().map { it::class.simpleName })
    }
  }

  @Test
  fun `a repeat of the final update writes no second item`() = withTempHome {
    agentTest { background ->
      val f = fixture(background) { trialEvents() + trialEvents().takeLast(2) + ended }
      f.session.send("go")
      assertEquals(1, f.background().size)
      assertEquals(setOf(TASK), f.session.followedTasks)
    }
  }

  @Test
  fun `two calls of one turn give two items, and a call of the next turn gives a third`() = withTempHome {
    agentTest { background ->
      val second = BackgroundStart("c7k2m9xqa", TRIAL_PATH.replace(TASK, "c7k2m9xqa"))
      val f = fixture(background) { text ->
        if (text == "two") trialEvents() + trialEvents("bg-2", start = second) + ended
        // The same call id in a later turn is another call.
        else trialEvents(start = BackgroundStart("third", TRIAL_PATH.replace(TASK, "third"))) + ended
      }
      f.session.send("two")
      assertEquals(listOf(TASK, "c7k2m9xqa"), f.background().map { it.taskId })
      f.session.send("more")
      assertEquals(listOf(TASK, "c7k2m9xqa", "third"), f.background().map { it.taskId })
      assertEquals(setOf(TASK, "c7k2m9xqa", "third"), f.session.followedTasks)
      assertEquals(3, f.background().map { it.key }.distinct().size)
    }
  }

  // --- a subagent that runs in the background (part 34) ----------------------------------------------------------------

  private val started = listOf(AgentEvent.MessageChunk("started"), AgentEvent.TurnEnded("end_turn"))

  @Test
  fun `the subagent of the trial leaves one running item of the kind subagent, and the session follows it`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, agentSession = AGENT_SESSION) { subagentEvents() + started }
      f.session.send("go")
      val call = f.items().filterIsInstance<TranscriptItem.ToolCall>().single()
      assertEquals("t1-tool-$AGENT_CALL", call.key)
      assertEquals(
        listOf(TranscriptItem.Background(
          "bg-${call.key}", TRIAL_AGENT, call.key, "Wait and say ok", TRIAL_AGENT_PATH, startedAt = f.background().single().startedAt, sessionId = AGENT_SESSION,
          kind = "subagent", callId = AGENT_CALL,
        )),
        f.background(),
      )
      assertEquals("running", f.background().single().state)
      assertEquals(setOf(TRIAL_AGENT), f.session.followedTasks)
      assertEquals(listOf("UserMessage", "ToolCall", "Background", "AgentMessage"), f.items().map { it::class.simpleName })
    }
  }

  @Test
  fun `the item of a subagent is written when the answer of the tool names it, and the receipt writes no second item`() = withTempHome {
    agentTest { background ->
      // The turn ends before the receipt comes: the item is there.
      val early = fixture(background, agentSession = AGENT_SESSION) { subagentEvents().dropLast(1) + started }
      early.session.send("go")
      assertEquals(listOf(TRIAL_AGENT), early.background().map { it.taskId })
      // The receipt before the answer of the tool: one item.
      val swapped = fixture(background, agentSession = AGENT_SESSION) { subagentEvents().let { it.take(4) + it[5] + it[4] } + started }
      swapped.session.send("go")
      assertEquals(listOf(TRIAL_AGENT), swapped.background().map { it.taskId })
      assertEquals("subagent", swapped.background().single().kind)
      assertEquals(AGENT_CALL, swapped.background().single().callId)
      // The final update again: no second item.
      val twice = fixture(background, agentSession = AGENT_SESSION) { subagentEvents() + subagentEvents().takeLast(2) + started }
      twice.session.send("go")
      assertEquals(1, twice.background().size)
    }
  }

  @Test
  fun `a receipt with no ask before it writes no item`() = withTempHome {
    agentTest { background ->
      // The call never says that it runs in the background: lines 19 and 22 are left out.
      val f = fixture(background, agentSession = AGENT_SESSION) { subagentEvents().let { it.take(3) + it[5] } + started }
      f.session.send("go")
      assertEquals(emptyList<TranscriptItem.Background>(), f.background())
      assertEquals(emptySet<String>(), f.session.followedTasks)
    }
  }

  @Test
  fun `the tool call item of a background subagent is the one that the reducer makes`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, agentSession = AGENT_SESSION) { subagentEvents() + started }
      f.session.send("go")
      val reducer = TranscriptReducer(1)
      val plain = subagentEvents().mapNotNull { reducer.apply(it) }.last() as TranscriptItem.ToolCall
      fun untimed(call: TranscriptItem.ToolCall) = call.copy(startedAt = null, endedAt = null, outputAt = null)
      assertEquals(untimed(plain), untimed(f.items().filterIsInstance<TranscriptItem.ToolCall>().single()))
      assertEquals(ToolStatus.DONE, plain.status)
      assertEquals("Agent", plain.toolName)
    }
  }

  @Test
  fun `a turn with a background command and a background subagent has two items, one of each kind`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, agentSession = AGENT_SESSION) { trialEvents() + subagentEvents() + started }
      f.session.send("go")
      assertEquals(listOf("command" to TASK, "subagent" to TRIAL_AGENT), f.background().map { it.kind to it.taskId })
      assertEquals(listOf(null, AGENT_CALL), f.background().map { it.callId })
      assertEquals(setOf(TASK, TRIAL_AGENT), f.session.followedTasks)
    }
  }

  /** The line of Claude's record that tells the end of the subagent of the trial, with only the fields that are read. */
  private fun agentEnd(status: String = "completed", task: String = TRIAL_AGENT) =
    """{"type":"queue-operation","operation":"enqueue","timestamp":"2026-12-10T10:30:05.000Z","sessionId":"s","content":"<task-notification>\n<task-id>$task</task-id>\n<tool-use-id>$AGENT_CALL</tool-use-id>\n<status>$status</status>\n<summary>Agent \"Wait and say ok\" finished</summary>\n<result>A result of the test.</result>\n</task-notification>"}"""

  @Test
  fun `the record ends a background subagent as finished, with one notice of its kind and no exit code`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home, session = AGENT_SESSION)
      val f = fixture(background, config, AGENT_SESSION) { subagentEvents() + started }
      f.session.send("go")
      assertEquals("running", f.background().single().state)
      // The same line two times: a subagent that is told about twice ends at the first notification.
      add(record, agentEnd() + "\n" + agentEnd() + "\n")
      f.awaitState("finished")
      val item = f.background().single()
      assertEquals(null, item.exit)
      assertEquals("subagent", item.kind)
      assertEquals(listOf(TranscriptItem.CommandEnded("bg-end-${item.toolKey}", "Wait and say ok", "finished", null, (item.endedAt!! - item.startedAt) / 1000, kind = "subagent")), f.notices())
      f.awaitUnfollowed()
      add(record, agentEnd("failed") + "\n")
      delay(200)
      assertEquals("finished", f.background().single().state)
      assertEquals(1, f.notices().size)
    }
  }

  @Test
  fun `a failed line and a killed line end a subagent as failed and as stopped`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home, session = AGENT_SESSION)
      val f = fixture(background, config, AGENT_SESSION) { subagentEvents() + started }
      f.session.send("go")
      add(record, agentEnd("failed") + "\n")
      f.awaitState("failed")
      val (other, otherRecord) = config(home.resolve("second"), session = AGENT_SESSION)
      val g = fixture(background, other, AGENT_SESSION) { subagentEvents() + started }
      g.session.send("go")
      add(otherRecord, agentEnd("killed") + "\n")
      g.awaitState("stopped")
      assertEquals(listOf("subagent"), g.notices().map { it.kind })
    }
  }

  @Test
  fun `a close of the session makes a running subagent gone, with one notice, and a command with it gets its own`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home, session = AGENT_SESSION)
      val f = fixture(background, config, AGENT_SESSION) { subagentEvents() + started }
      f.session.send("go")
      assertEquals(setOf(TRIAL_AGENT), f.session.followedTasks)
      f.session.close()
      assertEquals(listOf("gone"), f.background().map { it.state })
      assertEquals(listOf("subagent" to "gone"), f.notices().map { it.kind to it.state })
      assertEquals(emptySet<String>(), f.session.followedTasks)
      // A command and a subagent that run when the session closes: each has one notice of its own kind.
      val both = fixture(background, config, AGENT_SESSION) { trialEvents() + subagentEvents() + started }
      both.session.send("go")
      both.session.close()
      assertEquals(listOf("command" to "gone", "subagent" to "gone"), both.background().map { it.kind to it.state })
      assertEquals(listOf("command" to COMMAND, "subagent" to "Wait and say ok"), both.notices().sortedBy { it.kind }.map { it.kind to it.command })
      assertEquals(emptySet<String>(), both.session.followedTasks)
    }
  }

  @Test
  fun `the end of the agent's process between turns makes a running subagent gone`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home, session = AGENT_SESSION)
      val f = fixture(background, config, AGENT_SESSION) { subagentEvents() + started }
      f.session.send("go")
      assertEquals("running", f.background().single().state)
      f.agent().exit.complete(1)
      f.awaitNotice()
      assertEquals("gone", f.background().single().state)
      assertEquals(listOf("subagent" to "gone"), f.notices().map { it.kind to it.state })
      f.awaitUnfollowed()
    }
  }

  @Test
  fun `a thread that is loaded with a running subagent says that the subagent is gone, with no time`() = withTempHome {
    agentTest { background ->
      val agent = TranscriptItem.Background(
        "bg-t1-tool-$AGENT_CALL", TRIAL_AGENT, "t1-tool-$AGENT_CALL", "Wait and say ok", TRIAL_AGENT_PATH, startedAt = 5_000, sessionId = AGENT_SESSION,
        kind = "subagent", callId = AGENT_CALL,
      )
      val (store, id) = leftStore(TranscriptItem.UserMessage("u1", "go"), agent, TranscriptItem.AgentMessage("a1", "started"))
      val session = sessionOf(store, id, background)
      session.swept.join()
      session.sweepBackground()
      val items = store.transcript(id)
      assertEquals(agent.copy(state = "gone", endedBy = "SESSION"), items[1])
      assertEquals(TranscriptItem.CommandEnded("bg-end-t1-tool-$AGENT_CALL", "Wait and say ok", "gone", null, null, kind = "subagent"), items.last())
      assertEquals(emptySet<String>(), session.followedTasks)
    }
  }

  @Test
  fun `the report of a subagent that the agent took ends the subagent as finished, with one notice`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home, session = AGENT_SESSION)
      val f = fixture(background, config, AGENT_SESSION) { text ->
        if (text == "go") subagentEvents() + AgentEvent.MessageChunk("started") + AgentEvent.BackgroundReported(TRIAL_AGENT) + AgentEvent.TurnEnded("end_turn")
        // The agent says it again in a later turn.
        else listOf(AgentEvent.BackgroundReported(TRIAL_AGENT), AgentEvent.MessageChunk("ok"), AgentEvent.TurnEnded("end_turn"))
      }
      f.session.send("go")
      val item = f.background().single()
      assertEquals("finished", item.state)
      assertEquals(null, item.exit)
      assertEquals(listOf(TranscriptItem.CommandEnded("bg-end-${item.toolKey}", "Wait and say ok", "finished", null, (item.endedAt!! - item.startedAt) / 1000, kind = "subagent")), f.notices())
      f.awaitUnfollowed()
      // The record tells the same end later, and the agent says it again: no second notice.
      add(record, agentEnd("failed") + "\n")
      delay(200)
      f.session.send("more")
      assertEquals("finished", f.background().single().state)
      assertEquals(1, f.notices().size)
    }
  }

  @Test
  fun `the report after the end that the record told adds no notice, and a report for a command ends nothing`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home, session = AGENT_SESSION)
      val f = fixture(background, config, AGENT_SESSION) { text ->
        if (text == "go") subagentEvents() + started
        else listOf(AgentEvent.BackgroundReported(TRIAL_AGENT), AgentEvent.MessageChunk("ok"), AgentEvent.TurnEnded("end_turn"))
      }
      f.session.send("go")
      add(record, agentEnd("failed") + "\n")
      f.awaitState("failed")
      f.awaitUnfollowed()
      f.session.send("more")
      assertEquals("failed", f.background().single().state)
      assertEquals(1, f.notices().size)
      // The mark is for a subagent. A command with the same id in the mark stays as it is: the record tells its end.
      val g = fixture(background) { trialEvents() + AgentEvent.BackgroundReported(TASK) + ended }
      g.session.send("go")
      assertEquals("running", g.background().single().state)
      assertEquals(emptyList<TranscriptItem.CommandEnded>(), g.notices())
      assertEquals(setOf(TASK), g.session.followedTasks)
      // A report for a task that the session does not know does nothing.
      val h = fixture(background) { listOf(AgentEvent.BackgroundReported("unknown"), AgentEvent.MessageChunk("ok"), AgentEvent.TurnEnded("end_turn")) }
      h.session.send("go")
      assertEquals(listOf("UserMessage", "AgentMessage"), h.items().map { it::class.simpleName })
    }
  }

  // --- the count of the running background subagents, and done once (part 34, Task 17) --------------------------------

  /**
   * What the user is told about the threads of [store], as j3 tells it: a look at each change of the store, and the
   * events between two looks. A look can come after more than one change, as in the app.
   */
  private class Told(scope: CoroutineScope, private val store: ThreadStore) {
    private val tracker = j3.attention.AttentionTracker(store.list())
    private val events = java.util.concurrent.CopyOnWriteArrayList<j3.attention.AttentionKind>()
    private val order = Any()

    init {
      // Undispatched: the collector listens before this returns, so it misses no change.
      scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.changes.collect { look() } }
    }

    private fun look() = synchronized(order) { events += tracker.changed(store.list(), { emptyList() }).map { it.kind } }

    /** The events up to now, after one more look. */
    fun all(): List<j3.attention.AttentionKind> {
      look()
      return events.toList()
    }

    fun finished(): Int = all().count { it == j3.attention.AttentionKind.FINISHED }
  }

  /** A thread that the user looked at before its first turn, with a short wait for an own turn after the last end. */
  private fun counted(scope: CoroutineScope, home: Path, beforeLast: (suspend (String) -> Unit)? = null, turn: (String) -> List<AgentEvent>): Triple<Fixture, Path, Told> {
    val (config, record) = config(home, session = AGENT_SESSION)
    val f = fixture(scope, config, AGENT_SESSION, beforeLast, turn)
    f.session.agentsDoneWaitMs = 100
    f.store.markRead(f.id, at = 1)
    return Triple(f, record, Told(scope, f.store))
  }

  private fun Fixture.thread() = store.get(id)!!
  private fun Fixture.shown() = j3.ui.threadStatus(thread())
  private suspend fun Fixture.awaitCount(count: Int) = withTimeout(10_000) {
    while (thread().backgroundAgents != count) delay(5)
    // The count is written in the step of an end, a moment before the item (#79): the items of ended entries too.
    while (background().any { item -> item.state == "running" && session.liveWork.value.entries.any { it.key == item.key && !it.state.live } }) delay(5)
  }

  /** A start of a second subagent of the trial's session, with the task id [task]. */
  private fun otherStart(task: String) = BackgroundStart(task, TRIAL_AGENT_PATH.replace(TRIAL_AGENT, task), BackgroundKind.SUBAGENT)

  @Test
  fun `a thread whose subagent runs after the turn has a count of 1, is shown as working, is not unread, and nothing is told`() = withTempHome { home ->
    agentTest { background ->
      var during: Int? = null
      lateinit var f: Fixture
      val made = counted(background, home, beforeLast = { during = f.thread().backgroundAgents }) { subagentEvents() + started }
      f = made.first
      f.session.send("go")
      assertEquals(1, during)
      val thread = f.thread()
      assertEquals(1, thread.backgroundAgents)
      assertEquals(j3.threads.ThreadState.IDLE, thread.state)
      assertEquals(j3.threads.TurnOutcome.DONE, thread.outcome)
      assertEquals(j3.ui.ThreadStatus.WORKING, f.shown())
      assertEquals(false, j3.ui.isUnread(thread, inFront = false))
      delay(300)
      assertEquals(emptyList<Any>(), made.third.all())
      assertEquals(1, f.thread().backgroundAgents)
    }
  }

  @Test
  fun `a background command keeps its thread Working after the reply, and the reply's end tells nothing`() = withTempHome { home ->
    agentTest { background ->
      // #79: a command counts as live work, as a subagent does.
      val (f, _, told) = counted(background, home) { trialEvents() + ended }
      f.session.send("go")
      assertEquals(0, f.thread().backgroundAgents)
      assertEquals(1, f.thread().liveWork)
      assertEquals(j3.ui.ThreadStatus.WORKING, f.shown())
      assertEquals(false, j3.ui.isUnread(f.thread(), inFront = false))
      assertEquals(0, told.finished())
    }
  }

  @Test
  fun `a subagent that ends inside the turn of the prompt leaves no count, and the end of the turn says done once`() = withTempHome { home ->
    agentTest { background ->
      lateinit var f: Fixture
      lateinit var record: Path
      var inside: j3.threads.J3Thread? = null
      val made = counted(background, home, beforeLast = {
        // The adapter holds the prompt open. The record tells the end of the subagent before the turn ends.
        assertEquals(1, f.thread().backgroundAgents)
        add(record, agentEnd() + "\n")
        f.awaitState("finished")
        f.awaitCount(0)
        inside = f.thread()
      }) { subagentEvents() + started }
      f = made.first
      record = made.second
      f.session.send("go")
      assertEquals(j3.threads.ThreadState.WORKING, inside!!.state)
      assertEquals(null, inside!!.finishedAt)
      val after = f.thread()
      assertEquals(0, after.backgroundAgents)
      assertEquals(j3.threads.ThreadState.IDLE, after.state)
      assertEquals(1, made.third.finished())
      // No second write of the time of the end, and no second event, after the wait.
      delay(300)
      assertEquals(after.finishedAt, f.thread().finishedAt)
      assertEquals(listOf(j3.attention.AttentionKind.FINISHED), made.third.all())
    }
  }

  @Test
  fun `the report of a subagent that the agent took inside the turn leaves no count, and done is said once`() = withTempHome { home ->
    agentTest { background ->
      val (f, _, told) = counted(background, home) { subagentEvents() + AgentEvent.MessageChunk("started") + AgentEvent.BackgroundReported(TRIAL_AGENT) + AgentEvent.TurnEnded("end_turn") }
      f.session.send("go")
      assertEquals("finished", f.background().single().state)
      assertEquals(0, f.thread().backgroundAgents)
      delay(300)
      assertEquals(listOf(j3.attention.AttentionKind.FINISHED), told.all())
    }
  }

  @Test
  fun `a subagent that ends with no turn open makes the thread done and unread after the wait, and done is said once`() = withTempHome { home ->
    agentTest { background ->
      val (f, record, told) = counted(background, home) { subagentEvents() + started }
      f.session.send("go")
      // #79: the reply's end is turnFinishedAt while the subagent lives; finishedAt is not written.
      assertEquals(null, f.thread().finishedAt)
      val turnEnd = f.thread().turnFinishedAt!!
      delay(5)
      add(record, agentEnd() + "\n")
      f.awaitState("finished")
      f.awaitCount(0)
      // The count follows the end at once (#79); the end time of the thread is written after the wait.
      withTimeout(10_000) { while (f.thread().finishedAt == null) delay(5) }
      val after = f.thread()
      assertTrue(after.finishedAt!! > turnEnd, "${after.finishedAt} is after $turnEnd")
      assertEquals(j3.threads.ThreadState.IDLE, after.state)
      assertEquals(true, j3.ui.isUnread(after, inFront = false))
      assertEquals(j3.ui.ThreadStatus.DONE_UNREAD, f.shown())
      delay(300)
      assertEquals(listOf(j3.attention.AttentionKind.FINISHED), told.all())
      assertEquals(after.finishedAt, f.thread().finishedAt)
    }
  }

  @Test
  fun `the first end of two subagents leaves the thread working, and the second end says done once`() = withTempHome { home ->
    agentTest { background ->
      val (f, record, told) = counted(background, home) {
        subagentEvents("call-a", otherStart("agentA1"), "First") + subagentEvents("call-b", otherStart("agentB2"), "Second") + started
      }
      f.session.send("go")
      assertEquals(2, f.thread().backgroundAgents)
      add(record, agentEnd(task = "agentA1") + "\n")
      withTimeout(10_000) { while (f.background().first().state != "finished") delay(5) }
      f.awaitCount(1)
      delay(300)
      assertEquals(1, f.thread().backgroundAgents)
      assertEquals(j3.ui.ThreadStatus.WORKING, f.shown())
      assertEquals(emptyList<Any>(), told.all())
      add(record, agentEnd(task = "agentB2") + "\n")
      f.awaitCount(0)
      delay(300)
      assertEquals(listOf(j3.attention.AttentionKind.FINISHED), told.all())
    }
  }

  @Test
  fun `a close of the session with a running subagent clears the count at once, writes no new end time, and tells nothing`() = withTempHome { home ->
    agentTest { background ->
      val (f, _, told) = counted(background, home) { subagentEvents() + started }
      f.session.send("go")
      val before = f.thread()
      assertEquals(1, before.backgroundAgents)
      f.session.close()
      assertEquals(0, f.thread().backgroundAgents)
      assertEquals(before.finishedAt, f.thread().finishedAt)
      assertEquals(j3.threads.ThreadState.IDLE, f.thread().state)
      delay(300)
      assertEquals(before.finishedAt, f.thread().finishedAt)
      assertEquals(emptyList<Any>(), told.all())
      assertTrue(f.shown() != j3.ui.ThreadStatus.WORKING)
    }
  }

  @Test
  fun `the end of the agent's process between turns clears the count, writes no new end time, and tells nothing`() = withTempHome { home ->
    agentTest { background ->
      val (f, _, told) = counted(background, home) { subagentEvents() + started }
      f.session.send("go")
      val before = f.thread()
      f.agent().exit.complete(1)
      f.awaitCount(0)
      // The count is written in the step of the end, before the item (#79).
      withTimeout(10_000) { while (f.background().single().state == "running") delay(5) }
      assertEquals("gone", f.background().single().state)
      delay(300)
      assertEquals(before.finishedAt, f.thread().finishedAt)
      assertEquals(emptyList<Any>(), told.all())
    }
  }

  @Test
  fun `a thread that the user read while its subagent ran is unread again after the end`() = withTempHome { home ->
    agentTest { background ->
      val (f, record, told) = counted(background, home) { subagentEvents() + started }
      f.session.send("go")
      delay(5)
      f.store.markRead(f.id)
      assertEquals(false, j3.ui.isUnread(f.thread().copy(live = j3.threads.LiveCounts(subagents = 0)), inFront = false))
      delay(5)
      add(record, agentEnd() + "\n")
      f.awaitCount(0)
      // The count follows the end at once (#79); the end time that makes it unread is written after the wait.
      withTimeout(10_000) { while (!j3.ui.isUnread(f.thread(), inFront = false)) delay(5) }
      assertEquals(1, told.finished())
    }
  }

  @Test
  fun `a settled thread stays settled when its subagent ends, with no count and no new end time`() = withTempHome { home ->
    agentTest { background ->
      val (f, record, told) = counted(background, home) { subagentEvents() + started }
      f.session.send("go")
      f.store.update(f.id) { it.copy(state = j3.threads.ThreadState.SETTLED) }
      val before = f.thread()
      add(record, agentEnd() + "\n")
      f.awaitCount(0)
      delay(300)
      assertEquals(j3.threads.ThreadState.SETTLED, f.thread().state)
      assertEquals(before.finishedAt, f.thread().finishedAt)
      assertEquals(emptyList<Any>(), told.all())
    }
  }

  @Test
  fun `a turn that met a limit is told once, and the later end of its subagent does not tell the limit again`() = withTempHome { home ->
    agentTest { background ->
      val limit = AgentEvent.Usage(j3.usage.ThreadUsage(10, 100, limits = listOf(j3.usage.UsageLimit("five_hour", "rejected", 100.0, null)), limitsAt = 1))
      val (f, record, told) = counted(background, home) { subagentEvents() + limit + AgentEvent.TurnEnded("refusal") }
      f.session.send("go")
      val before = f.thread()
      assertEquals(j3.threads.TurnOutcome.LIMITED, before.outcome)
      assertEquals(1, before.backgroundAgents)
      assertEquals(listOf(j3.attention.AttentionKind.LIMITED), told.all())
      delay(5)
      f.store.markRead(f.id)
      delay(5)
      add(record, agentEnd() + "\n")
      f.awaitCount(0)
      delay(300)
      assertEquals(listOf(j3.attention.AttentionKind.LIMITED), told.all())
      // Codex on f1afd071ebcd: the user read the limit, and not the end of the subagent.
      assertEquals(true, j3.ui.isUnread(f.thread(), inFront = false))
    }
  }

  @Test
  fun `a thread that is deleted while its subagent runs is gone, and the end of its session fails nothing`() = withTempHome { home ->
    agentTest { background ->
      val (f, record, _) = counted(background, home) { subagentEvents() + started }
      f.session.send("go")
      assertEquals(1, f.thread().backgroundAgents)
      f.store.delete(f.id)
      // The record tells the end, and the session closes: the thread is in no list, so nothing says Working.
      add(record, agentEnd() + "\n")
      delay(200)
      f.session.close()
      assertEquals(null, f.store.get(f.id))
      assertEquals(emptyList<Any>(), f.store.list())
      f.awaitUnfollowed()
    }
  }

  @Test
  fun `a subagent whose item was taken out of the conversation leaves no count when its session ends`() = withTempHome { home ->
    agentTest { background ->
      val (f, _, told) = counted(background, home) { subagentEvents() + started }
      f.session.send("go")
      assertEquals(1, f.thread().backgroundAgents)
      f.store.remove(f.id, f.background().single().key)
      f.session.close()
      assertEquals(0, f.thread().backgroundAgents)
      assertEquals(emptySet<String>(), f.session.followedTasks)
      assertEquals(emptyList<Any>(), told.all())
    }
  }

  @Test
  fun `the sweep of a loaded thread clears a count that the thread still has`() = withTempHome {
    agentTest { background ->
      val agent = TranscriptItem.Background(
        "bg-t1-tool-$AGENT_CALL", TRIAL_AGENT, "t1-tool-$AGENT_CALL", "Wait and say ok", TRIAL_AGENT_PATH, startedAt = 5_000, sessionId = AGENT_SESSION,
        kind = "subagent", callId = AGENT_CALL,
      )
      val (store, id) = leftStore(TranscriptItem.UserMessage("u1", "go"), agent, TranscriptItem.AgentMessage("a1", "started"))
      store.update(id) { it.copy(live = j3.threads.LiveCounts(subagents = 1), finishedAt = 7, outcome = j3.threads.TurnOutcome.DONE) }
      val session = sessionOf(store, id, background)
      session.swept.join()
      assertEquals("gone", (store.transcript(id)[1] as TranscriptItem.Background).state)
      assertEquals(0, store.get(id)!!.backgroundAgents)
      assertEquals(7L, store.get(id)!!.finishedAt)
    }
  }

  @Test
  fun `the subagent of the Replay agent carries the thread, its step stands under its row, and a close ends both`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", "replay", null, "New thread").id
      val agent = AgentDefinition("replay", "Replay") { scope -> j3.agents.replay.ReplayAgent.connect(scope) }
      val session = ThreadSession(id, store, agent, background, claudeConfig = { Path.of("/nonexistent-j3-test-config") })
      fun step() = store.transcript(id).firstOrNull { it.key == "t1-tool-agent-1-step-1" } as? TranscriptItem.ToolCall
      session.send("subagent")
      withTimeout(10_000) { while (step()?.status != ToolStatus.DONE) delay(10) }
      assertEquals("t1-tool-agent-1", step()!!.parent)
      assertEquals("sleep 12", step()!!.title)
      val thread = store.get(id)!!
      assertEquals(j3.threads.ThreadState.IDLE, thread.state)
      assertEquals(1, thread.backgroundAgents)
      assertEquals(j3.ui.ThreadStatus.WORKING, j3.ui.threadStatus(thread))
      assertEquals(1, j3.threads.nextOwnPart(store.transcript(id), 1))
      session.close()
      assertEquals("gone", store.transcript(id).filterIsInstance<TranscriptItem.Background>().single().state)
      assertEquals(0, store.get(id)!!.backgroundAgents)
    }
  }

  private suspend fun Fixture.awaitFollowerOver() = withTimeout(10_000) { while (session.followerJob()?.isActive == true) delay(10) }

  @Test
  fun `a close of the session makes a running task gone, with one notice`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val f = fixture(background, config) { followedTurn() }
      f.session.send("go")
      withTimeout(10_000) { while (f.session.followerJob() == null) delay(10) }
      val item = f.background().single()
      val job = f.session.followerJob()!!
      f.session.close()
      withTimeout(10_000) { job.join() }
      assertTrue(job.isCancelled)
      val gone = f.background().single()
      assertEquals(item.copy(state = "gone", endedAt = gone.endedAt, endedBy = "SESSION"), gone)
      assertTrue(gone.endedAt!! >= item.startedAt)
      assertEquals(listOf(TranscriptItem.CommandEnded("bg-end-${item.toolKey}", COMMAND, "gone", null, (gone.endedAt!! - item.startedAt) / 1000)), f.notices())
      assertEquals(emptySet<String>(), f.session.followedTasks)
      f.awaitFollowerOver()
      assertEquals(null, f.session.followerJob())
      assertTrue(f.agent().closed)
    }
  }

  @Test
  fun `a turn that fails makes a running task gone`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val f = fixture(background, config) { text -> if (text == "go") followedTurn() else listOf(AgentEvent.Failed("The agent broke.")) }
      f.session.send("go")
      assertEquals("running", f.background().single().state)
      f.session.send("again")
      assertEquals("gone", f.background().single().state)
      assertEquals(listOf("gone"), f.notices().map { it.state })
      assertEquals(emptySet<String>(), f.session.followedTasks)
      f.awaitFollowerOver()
      // The task of a turn that fails in the same turn is gone too.
      val g = fixture(background, config) { trialEvents(start = followed) + AgentEvent.Failed("The agent broke.") }
      g.session.send("go")
      assertEquals(listOf("gone"), g.background().map { it.state })
      assertEquals(1, g.notices().size)
    }
  }

  @Test
  fun `the end of the agent's process between turns makes a running task gone, and the connection stays`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val f = fixture(background, config) { followedTurn() }
      f.session.send("go")
      assertEquals("running", f.background().single().state)
      f.agent().exit.complete(1)
      f.awaitNotice()
      assertEquals("gone", f.background().single().state)
      assertEquals(listOf("gone"), f.notices().map { it.state })
      f.awaitUnfollowed()
      f.awaitFollowerOver()
      // The connection is not dropped for it.
      assertEquals("/tmp", f.session.connectionFolder)
      assertTrue(!f.agent().closed)
    }
  }

  @Test
  fun `a task with an output path that names no record is gone when the agent's process ends`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      // The trial's path names another session: no record is read for it.
      val f = fixture(background, config) { trialEvents() + ended }
      f.session.send("go")
      f.agent().exit.complete(0)
      f.awaitNotice()
      assertEquals("gone", f.background().single().state)
    }
  }

  @Test
  fun `Codex on 8c046a64e155 - for an agent that is not Claude no record is searched for`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      // The trial's path names another session. Claude's folder has a record with the name of this session.
      val f = fixture(background, config) { trialEvents() + ended }
      f.session.send("go")
      withTimeout(10_000) { while (f.session.followerJob() == null) delay(5) }
      add(record, "$RECORDED_END\n")
      delay(300)
      assertEquals("running", f.background().single().state)
      assertEquals(emptyList<String>(), f.notices().map { it.state })
    }
  }

  @Test
  fun `the record line and the close in the same moment give one end state and one notice`() = withTempHome { home ->
    agentTest { background ->
      repeat(50) { round ->
        val (config, record) = config(home.resolve("round-$round"))
        val f = fixture(background, config) { followedTurn() }
        f.session.send("go")
        withTimeout(10_000) { while (f.session.followerJob() == null) delay(5) }
        // The follower reads each 20 ms. The close comes at a different moment of that time in each round.
        add(record, "$RECORDED_END\n")
        delay((round % 10) * 3L)
        // The job is taken before the close forgets it. After its end, the follower writes nothing more.
        val job = f.session.followerJob()
        f.session.close()
        withTimeout(10_000) { job?.join() }
        val item = f.background().single()
        assertTrue(item.state == "finished" || item.state == "gone", "round $round: ${item.state}")
        assertEquals(listOf(item.state), f.notices().map { it.state }, "round $round")
        assertEquals(emptySet<String>(), f.session.followedTasks, "round $round")
      }
    }
  }

  @Test
  fun `a task that ended before the close gets no second notice`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      val f = fixture(background, config) { followedTurn() }
      f.session.send("go")
      add(record, "$RECORDED_END\n")
      f.awaitState("finished")
      f.session.close()
      delay(100)
      assertEquals("finished", f.background().single().state)
      assertEquals(listOf("finished"), f.notices().map { it.state })
    }
  }

  @Test
  fun `a task of a new session is followed after the tasks of the old session are gone`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      val f = fixture(background, config) { followedTurn() }
      f.session.send("go")
      f.session.close()
      assertEquals(listOf("gone"), f.background().map { it.state })
      f.session.send("go")
      assertEquals(listOf("gone", "running"), f.background().map { it.state })
      assertEquals(setOf(TASK), f.session.followedTasks)
      add(record, "$RECORDED_END\n")
      withTimeout(10_000) { while (f.notices().size < 2 || f.background().any { it.state == "running" }) delay(10) }
      assertEquals(listOf("gone", "finished"), f.background().map { it.state })
    }
  }

  @Test
  fun `a start of the follower that is late does not follow for a later session`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      // The first two questions for the config folder wait: they are the starts of the followers of two sessions.
      val waits = listOf(java.util.concurrent.CountDownLatch(1), java.util.concurrent.CountDownLatch(1))
      val asked = java.util.concurrent.atomic.AtomicInteger()
      val store = ThreadStore()
      val id = store.create("/tmp", "scripted", null, "New thread").id
      val made = java.util.concurrent.CopyOnWriteArrayList<ScriptedAgent>()
      val agent = AgentDefinition("scripted", "Scripted") { ScriptedAgent { followedTurn() }.also { made += it } }
      val session = ThreadSession(id, store, agent, background, claudeConfig = {
        waits.getOrNull(asked.getAndIncrement())?.await()
        config
      })
      session.recordPollMs = 20
      val f = Fixture(store, id, session, made)
      try {
        f.session.send("go")
        withTimeout(10_000) { while (asked.get() < 1) delay(5) }
        f.session.close()
        f.session.send("go")
        withTimeout(10_000) { while (asked.get() < 2) delay(5) }
        assertEquals(listOf("gone", "running"), f.background().map { it.state })
        // The start for the first session goes on now. It must not put its follower in.
        waits[0].countDown()
        delay(150)
        waits[1].countDown()
        withTimeout(10_000) { while (f.session.followerJob() == null) delay(5) }
        // The follower in place sees the end of the process of the second agent.
        made[1].exit.complete(0)
        withTimeout(10_000) { while (f.notices().size < 2 || f.background().any { it.state == "running" }) delay(10) }
        assertEquals(listOf("gone", "gone"), f.background().map { it.state })
      }
      finally {
        waits.forEach { it.countDown() }
      }
    }
  }

  private val left = TranscriptItem.Background("bg-t1-tool-1", TASK, "t1-tool-1", COMMAND, TRIAL_PATH, startedAt = 5_000, sessionId = "s-0")

  /** A store with a thread that an earlier run of the app left with [items], all on the disk and none in memory. */
  private fun leftStore(vararg items: TranscriptItem, make: () -> ThreadStore = { ThreadStore() }): Pair<ThreadStore, String> {
    val first = ThreadStore()
    val id = first.create("/tmp", "scripted", null, "Left").id
    for (item in items) first.append(id, item)
    first.flush(id)
    return make() to id
  }

  private fun sessionOf(store: ThreadStore, id: String, scope: CoroutineScope) =
    ThreadSession(id, store, AgentDefinition("scripted", "Scripted") { ScriptedAgent { followedTurn() } }, scope, claudeConfig = { Path.of("/nonexistent-j3-test-config") })

  private fun transcriptFile(home: Path, id: String) = home.resolve("threads").resolve(id).resolve("transcript.jsonl")

  @Test
  fun `a thread that is loaded with a running task says that the task is gone, with no time`() = withTempHome {
    agentTest { background ->
      val (store, id) = leftStore(TranscriptItem.UserMessage("u1", "go"), left, TranscriptItem.AgentMessage("a1", "Started."))
      val session = sessionOf(store, id, background)
      session.swept.join()
      session.sweepBackground()
      val items = store.transcript(id)
      assertEquals(listOf("UserMessage", "Background", "AgentMessage", "CommandEnded"), items.map { it::class.simpleName })
      assertEquals(left.copy(state = "gone", endedBy = "SESSION"), items[1])
      assertEquals(TranscriptItem.CommandEnded("bg-end-t1-tool-1", COMMAND, "gone", null, null), items.last())
      assertEquals(emptySet<String>(), session.followedTasks)
      // The end is on the disk: the next start of the app finds no running task.
      assertEquals(items, ThreadStore().transcript(id))
    }
  }

  @Test
  fun `the sweep of a thread with no background item writes nothing, and does not keep the thread in memory`() = withTempHome { home ->
    agentTest { background ->
      val (store, id) = leftStore(TranscriptItem.UserMessage("u1", "go"), TranscriptItem.AgentMessage("a1", "Done."))
      val before = Files.readAllBytes(transcriptFile(home, id))
      val session = sessionOf(store, id, background)
      session.swept.join()
      session.sweepBackground()
      store.flushAll()
      assertTrue(before.contentEquals(Files.readAllBytes(transcriptFile(home, id))))
      assertEquals(null, store.transcriptInMemory(id))
    }
  }

  @Test
  fun `the sweep does not touch a task that ended`() = withTempHome { home ->
    agentTest { background ->
      val finished = left.copy(state = "finished", exit = 0, endedAt = 46_000)
      val notice = TranscriptItem.CommandEnded("bg-end-t1-tool-1", COMMAND, "finished", 0, 41)
      val (store, id) = leftStore(TranscriptItem.UserMessage("u1", "go"), finished, notice)
      val before = Files.readAllBytes(transcriptFile(home, id))
      val session = sessionOf(store, id, background)
      session.swept.join()
      session.sweepBackground()
      store.flushAll()
      assertEquals(listOf(TranscriptItem.UserMessage("u1", "go"), finished, notice), store.transcript(id))
      assertTrue(before.contentEquals(Files.readAllBytes(transcriptFile(home, id))))
    }
  }

  @Test
  fun `a second sweep does not touch a task that the live session follows`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val f = fixture(background, config) { followedTurn() }
      f.session.swept.join()
      f.session.send("go")
      f.session.sweepBackground()
      assertEquals(listOf("running"), f.background().map { it.state })
      assertEquals(emptyList<TranscriptItem.CommandEnded>(), f.notices())
      assertEquals(setOf(TASK), f.session.followedTasks)
    }
  }

  @Test
  fun `the sweep at the start does not run on the thread that made the session`() = withTempHome {
    agentTest { background ->
      val readers = java.util.concurrent.CopyOnWriteArrayList<Thread>()
      val (store, id) = leftStore(TranscriptItem.UserMessage("u1", "go"), left) {
        object : ThreadStore() {
          override fun transcript(id: String): List<TranscriptItem> {
            readers += Thread.currentThread()
            return super.transcript(id)
          }
        }
      }
      val session = sessionOf(store, id, background)
      // The sweep reads the whole transcript when it ends a task: that read shows its thread.
      session.swept.join()
      assertTrue(readers.isNotEmpty())
      assertTrue(readers.none { it === Thread.currentThread() }, "read on ${readers.map { it.name }}")
      assertEquals(listOf("gone"), ThreadStore().transcript(id).filterIsInstance<TranscriptItem.Background>().map { it.state })
    }
  }

  @Test
  fun `Codex on 88285d29746e - the sweep of a session that was closed does not end the task of the session after it`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val store = ThreadStore()
      val id = store.create("/tmp", "scripted", null, "New thread").id
      val agent = AgentDefinition("scripted", "Scripted") { ScriptedAgent { followedTurn() } }
      val first = ThreadSession(id, store, agent, background, claudeConfig = { config })
      first.swept.join()
      first.close()
      val second = ThreadSession(id, store, agent, background, claudeConfig = { config })
      second.swept.join()
      second.send("go")
      // The sweep of the first session comes late: it runs after the close, when the second session has a task.
      first.sweepBackground()
      assertEquals(listOf("running"), store.transcript(id).filterIsInstance<TranscriptItem.Background>().map { it.state })
      assertEquals(0, store.transcript(id).count { it is TranscriptItem.CommandEnded })
      assertEquals(setOf(TASK), second.followedTasks)
    }
  }

  @Test
  fun `Codex on 47b7b08cd488 - a late sweep of a session that is not closed yet does not end the task of the session after it`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val store = ThreadStore()
      val id = store.create("/tmp", "scripted", null, "New thread").id
      val agent = AgentDefinition("scripted", "Scripted") { ScriptedAgent { followedTurn() } }
      val first = ThreadSession(id, store, agent, background, claudeConfig = { config })
      first.swept.join()
      // The registry took the first session out and has not closed it yet. The second session has the thread.
      delay(5)
      val second = ThreadSession(id, store, agent, background, claudeConfig = { config })
      second.swept.join()
      second.send("go")
      first.sweepBackground()
      assertEquals(listOf("running"), store.transcript(id).filterIsInstance<TranscriptItem.Background>().map { it.state })
      assertEquals(0, store.transcript(id).count { it is TranscriptItem.CommandEnded })
      first.close()
      assertEquals(listOf("running"), store.transcript(id).filterIsInstance<TranscriptItem.Background>().map { it.state })
    }
  }

  @Test
  fun `Codex on 93834aae060a - the sweep ends the item that it chose, also when a live task has the same task id`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val f = fixture(background, config) { followedTurn() }
      f.session.swept.join()
      // A task of an earlier run of the app, with the id that the live task gets. Its start is later than the session: the clock went back.
      val old = left.copy(startedAt = System.currentTimeMillis() + 60_000)
      f.store.append(f.id, old)
      f.session.send("go")
      assertEquals(listOf("running", "running"), f.background().map { it.state })
      f.session.sweepBackground()
      assertEquals(listOf("gone", "running"), f.background().map { it.state })
      assertEquals(listOf(TranscriptItem.CommandEnded("bg-end-${old.toolKey}", COMMAND, "gone", null, null)), f.notices())
      assertEquals(setOf(TASK), f.session.followedTasks)
    }
  }

  @Test
  fun `Codex on 06fcceefee15 - an end that the disk refuses does not fail the close, and the sweep of the next session ends the task`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val f = fixture(background, config) { followedTurn() }
      f.session.swept.join()
      f.session.send("go")
      // An item waits to be written, and the file takes no write: the end of the task cannot be written.
      f.store.append(f.id, TranscriptItem.Notice("n1", "note", false))
      val file = transcriptFile(home, f.id).toFile()
      assertTrue(file.setWritable(false))
      try {
        f.session.close()
      }
      finally {
        file.setWritable(true)
      }
      assertEquals(listOf("running"), f.background().map { it.state })
      assertEquals(emptySet<String>(), f.session.followedTasks)
      // The disk takes writes again. The thread is opened again: its new session ends the task that nothing follows.
      val next = sessionOf(f.store, f.id, background)
      next.swept.join()
      assertEquals(listOf("gone"), f.background().map { it.state })
      assertEquals(listOf("gone"), f.notices().map { it.state })
    }
  }

  @Test
  fun `Codex on 73548e4976dc - an end whose notice the disk refuses is taken back, and the next sweep writes both`() = withTempHome { home ->
    agentTest { background ->
      val (config, _) = config(home)
      val f = fixture(background, config) { followedTurn() }
      f.session.swept.join()
      f.session.send("go")
      // Nothing waits to be written. The item with its end is taken in memory, and its write fails with the notice.
      f.store.flush(f.id)
      val file = transcriptFile(home, f.id).toFile()
      assertTrue(file.setWritable(false))
      try {
        f.session.close()
      }
      finally {
        file.setWritable(true)
      }
      assertEquals(listOf("running"), f.background().map { it.state })
      assertEquals(emptyList<TranscriptItem.CommandEnded>(), f.notices())
      val next = sessionOf(f.store, f.id, background)
      next.swept.join()
      assertEquals(listOf("gone"), f.background().map { it.state })
      assertEquals(listOf("gone"), f.notices().map { it.state })
      assertEquals(listOf("gone"), ThreadStore().transcript(f.id).filterIsInstance<TranscriptItem.Background>().map { it.state })
      assertEquals(1, ThreadStore().transcript(f.id).count { it is TranscriptItem.CommandEnded })
    }
  }

  @Test
  fun `Codex on f0b584d0d97e - the notice of an end is on the disk before the item has its end`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      // A second store reads the disk at each change of the first: an ended item never stands there with no notice.
      val faults = java.util.concurrent.CopyOnWriteArrayList<String>()
      val f = fixture(background, config) { followedTurn() }
      f.session.send("go")
      // Started after the turn: a store that loads a thread that works writes the record of that thread as interrupted.
      // Two stores then write one file at the same time, and the file is broken.
      val watch = launch(kotlinx.coroutines.Dispatchers.IO) {
        while (true) {
          val disk = ThreadStore().transcript(f.id)
          val ended = disk.filterIsInstance<TranscriptItem.Background>().count { it.state != "running" }
          if (ended > disk.count { it is TranscriptItem.CommandEnded }) faults += disk.map { it::class.simpleName }.toString()
          delay(1)
        }
      }
      add(record, "$RECORDED_END\n")
      f.awaitState("finished")
      withTimeout(10_000) { while (ThreadStore().transcript(f.id).filterIsInstance<TranscriptItem.Background>().none { it.state == "finished" }) delay(10) }
      watch.cancel()
      assertEquals(emptyList<String>(), faults.toList())
      assertEquals(listOf("UserMessage", "ToolCall", "Background", "AgentMessage", "CommandEnded"), ThreadStore().transcript(f.id).map { it::class.simpleName })
    }
  }

  @Test
  fun `Codex on 5221a933b16b - a task is followed until its item has its end`() = withTempHome { home ->
    agentTest { background ->
      val (config, record) = config(home)
      val faults = java.util.concurrent.CopyOnWriteArrayList<String>()
      val f = fixture(background, config) { followedTurn() }
      f.session.send("go")
      // At each change of the store: a running item with a notice is still followed. It reads as running, not as lost.
      val watch = launch(kotlinx.coroutines.Dispatchers.Default) {
        f.store.revision.collect {
          val followed = f.session.followedTasks
          val items = f.store.transcript(f.id)
          if (items.any { it is TranscriptItem.CommandEnded } && items.any { it is TranscriptItem.Background && it.state == "running" } && followed.isEmpty()) faults += "not followed"
        }
      }
      repeat(3) { delay(20) }
      add(record, "$RECORDED_END\n")
      f.awaitState("finished")
      delay(50)
      watch.cancel()
      assertEquals(emptyList<String>(), faults.toList())
      f.awaitUnfollowed()
    }
  }

  @Test
  fun `BackgroundEnded preserves finished state and exit code instead of marking stopped`() = withTempHome {
    agentTest { background ->
      val f = fixture(background) {
        listOf(
          AgentEvent.ToolCallStarted("bg-cmd", "sleep 1", "execute", command = "sleep 1"),
          AgentEvent.ToolCallUpdated("bg-cmd", null, null, null, null, backgroundAsked = true, background = BackgroundStart("bg-cmd", "", BackgroundKind.COMMAND)),
          AgentEvent.BackgroundEnded("bg-cmd", j3.threads.BackgroundState.FINISHED, exitCode = 0),
          AgentEvent.ToolCallStarted("bg-fail", "false", "execute", command = "false"),
          AgentEvent.ToolCallUpdated("bg-fail", null, null, null, null, backgroundAsked = true, background = BackgroundStart("bg-fail", "", BackgroundKind.COMMAND)),
          AgentEvent.BackgroundEnded("bg-fail", j3.threads.BackgroundState.FAILED, exitCode = 2),
          AgentEvent.TurnEnded("end_turn"),
        )
      }
      f.session.send("run both")
      val bgs = f.background()
      assertEquals(listOf("finished", "failed"), bgs.map { it.state })
      assertEquals(listOf<Int?>(0, 2), bgs.map { it.exit })
    }
  }

  @Test
  fun `TurnTokens keeps resumed context without summary trigger, clears on next turn, records turnDurationMs, and notifies talk turnFinished`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", "scripted", null, "Usage test").id
      store.update(id) {
        it.copy(
          sessionId = "s-1",
          usage = j3.usage.ThreadUsage(used = 120_000L, size = 200_000L),
          notesTold = true,
          notesDue = null,
        )
      }
      val finishedTurns = java.util.concurrent.CopyOnWriteArrayList<Long?>()
      val talk = object : j3.talk.TalkLink {
        override fun turnFinished(threadId: String, turnStartedAt: Long?) { finishedTurns += turnStartedAt }
      }
      var turnIndex = 0
      val agent = AgentDefinition("scripted", "Scripted") {
        object : AgentConnection {
          override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) =
            SessionInfo("s-1", emptyList(), null, resumed = resumeSessionId != null)
          override fun prompt(text: String) = flow {
            turnIndex++
            if (turnIndex == 1) {
              emit(AgentEvent.TurnTokens(12_000L))
              emit(AgentEvent.TurnEnded("end_turn"))
            }
            else {
              emit(AgentEvent.Usage(j3.usage.ThreadUsage(used = 125_000L, size = 200_000L)))
              emit(AgentEvent.TurnEnded("end_turn"))
            }
          }
          override suspend fun answerPermission(requestId: String, choiceId: String?) {}
          override suspend fun selectModel(modelId: String) {}
          override suspend fun selectEffort(effortId: String) {}
          override suspend fun selectMode(modeId: String) = true
          override suspend fun cancel() {}
          override fun close() {}
        }
      }
      val session = ThreadSession(id, store, agent, background, talk = talk)
      session.send("turn 1")
      val after1 = store.get(id)!!
      assertEquals(120_000L, after1.usage?.used)
      assertEquals(200_000L, after1.usage?.size)
      assertEquals(12_000L, after1.usage?.turnTokens)
      assertEquals(null, after1.notesDue)
      assertTrue((after1.turnDurationMs ?: -1L) >= 0L)
      assertEquals(1, finishedTurns.size)
      assertTrue(finishedTurns[0] != null)

      session.send("turn 2")
      val after2 = store.get(id)!!
      assertEquals(125_000L, after2.usage?.used)
      assertEquals(null, after2.usage?.turnTokens)
      assertEquals(2, finishedTurns.size)
    }
  }

  @Test
  fun `A3 A6 A7 - rollback keeps replacement session usage, own turn clears stale turnTokens, and rewind updates turnDurationMs`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val dir = Files.createTempDirectory("j3-a1-session")

      // A3: failed resume creates replacement session s-2 (usage moved to earlier, used=0); when message rolls back before sending
      // (yielding to an own turn right after stored()), replacement session s-2 and its usage stay intact rather than restoring discarded s-1 usage!
      val id3 = store.create(dir.toString(), "scripted", null, "Rollback check").id
      store.update(id3) {
        it.copy(
          sessionId = "s-1",
          usage = j3.usage.ThreadUsage(used = 120_000L, size = 200_000L, cost = 1.5, currency = "USD", turnTokens = 9_000L),
        )
      }
      var yieldedOnce = false
      val a3Agent = AgentDefinition("scripted", "Scripted") {
        object : AgentConnection {
          override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) =
            SessionInfo("s-2", emptyList(), null, resumed = false)
          override fun takeOwnTurn(): j3.agents.OwnTurn? {
            if (yieldedOnce) return null
            yieldedOnce = true
            return object : j3.agents.OwnTurn {
              override val startedAt = System.currentTimeMillis()
              override val endedBy = "quiet"
              override val events = flow { emit(AgentEvent.TurnEnded("end_turn")) }
              override fun end(reason: String) {}
            }
          }
          override fun prompt(text: String) = flow {
            emit(AgentEvent.TurnEnded("end_turn"))
          }
          override suspend fun answerPermission(requestId: String, choiceId: String?) {}
          override suspend fun selectModel(modelId: String) {}
          override suspend fun selectEffort(effortId: String) {}
          override suspend fun selectMode(modeId: String) = true
          override suspend fun cancel() {}
          override fun close() {}
        }
      }
      val s3 = ThreadSession(id3, store, a3Agent, background)
      s3.send("hello")
      val afterRollback = store.get(id3)!!
      assertEquals("s-2", afterRollback.sessionId)
      assertEquals(0L, afterRollback.usage?.used, "replacement session must not inherit discarded s-1 context")
      assertEquals(1.5, afterRollback.usage?.earlier?.get("USD"))

      // A6: follow a reported user turn (turnTokens=12_000) with an agent-started own turn that reports context alone -> turnTokens cleared!
      val id6 = store.create(dir.toString(), "scripted", null, "Own turn check").id
      store.update(id6) {
        it.copy(sessionId = "s-own", usage = j3.usage.ThreadUsage(used = 100_000L, size = 200_000L))
      }
      val ownSignals = kotlinx.coroutines.channels.Channel<Unit>(4)
      val ownQueue = java.util.ArrayDeque<j3.agents.OwnTurn>()
      val ownDone = kotlinx.coroutines.CompletableDeferred<Unit>()
      val a6Agent = AgentDefinition("scripted", "Scripted") {
        object : AgentConnection {
          override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) =
            SessionInfo("s-own", emptyList(), null, resumed = true)
          override fun prompt(text: String) = flow {
            emit(AgentEvent.TurnTokens(12_000L))
            emit(AgentEvent.MessageChunk("Turn 1 done"))
            emit(AgentEvent.TurnEnded("end_turn"))
          }
          override val ownTurnSignals: Flow<Unit> = flow {
            for (u in ownSignals) emit(u)
          }
          override fun takeOwnTurn(): j3.agents.OwnTurn? = synchronized(ownQueue) { ownQueue.pollFirst() }
          override suspend fun answerPermission(requestId: String, choiceId: String?) {}
          override suspend fun selectModel(modelId: String) {}
          override suspend fun selectEffort(effortId: String) {}
          override suspend fun selectMode(modeId: String) = true
          override suspend fun cancel() {}
          override fun close() {}
        }
      }
      val s6 = ThreadSession(id6, store, a6Agent, background)
      s6.send("start")
      assertEquals(12_000L, store.get(id6)!!.usage?.turnTokens)
      synchronized(ownQueue) {
        ownQueue.add(object : j3.agents.OwnTurn {
          override val startedAt = System.currentTimeMillis()
          override val endedBy = "quiet"
          override val events = flow {
            emit(AgentEvent.MessageChunk("Background finished"))
            emit(AgentEvent.Usage(j3.usage.ThreadUsage(used = 125_000L, size = 200_000L)))
            emit(AgentEvent.TurnEnded("end_turn"))
            ownDone.complete(Unit)
          }
          override fun end(reason: String) {}
        })
      }
      ownSignals.send(Unit)
      ownDone.await()
      val waitDeadline = System.currentTimeMillis() + 5_000L
      while (System.currentTimeMillis() < waitDeadline) {
        val cur = store.get(id6)!!
        if (cur.state == j3.threads.ThreadState.IDLE && cur.usage?.used == 125_000L) break
        delay(20)
      }
      val afterOwn = store.get(id6)!!
      assertEquals(125_000L, afterOwn.usage?.used)
      assertEquals(null, afterOwn.usage?.turnTokens, "own turn reporting context alone must not keep previous turn's turnTokens")

      // A7: rewind hides turn 2's 120s duration and restores turn 1's duration, and undoRewind brings it back!
      val id7 = store.create(dir.toString(), "scripted", null, "Rewind duration").id
      store.append(id7, TranscriptItem.UserMessage("t1-u", "first", seconds = 15, outcome = j3.threads.TurnOutcome.DONE))
      store.append(id7, TranscriptItem.AgentMessage("t1-a", "reply 1"))
      store.append(id7, TranscriptItem.UserMessage("t2-u", "second", seconds = 120, outcome = j3.threads.TurnOutcome.DONE))
      store.append(id7, TranscriptItem.AgentMessage("t2-a", "reply 2"))
      store.update(id7) { it.copy(turnDurationMs = 120_000L) }
      val s7 = ThreadSession(id7, store, a6Agent, background)
      s7.rewind("t2-u", restoreFiles = false)
      assertEquals(15_000L, store.get(id7)!!.turnDurationMs, "rewind must recalculate turnDurationMs to previous visible turn")
      val cutKey = store.transcript(id7).filterIsInstance<TranscriptItem.Cut>().last().key
      assertTrue(s7.undoRewind(cutKey))
      assertEquals(120_000L, store.get(id7)!!.turnDurationMs, "undoRewind must restore turnDurationMs of restored turn")
    }
  }
}
