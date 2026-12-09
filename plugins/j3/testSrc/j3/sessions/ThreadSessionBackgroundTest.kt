package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.SessionInfo
import j3.agents.ToolStatus
import j3.agents.agentTest
import j3.threads.BackgroundStart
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

private const val COMMAND = "./tests.cmd --module intellij.j3.tests --test 'j3.*'"
private const val TASK = "bii5195wh"
private const val PROJECT = "-private-tmp-j3-spike-work"

/** The updates of the trial of 2026-12-10 for one call, as the connection gives them. With [asked] false the call never says that it runs in the background. */
internal fun trialEvents(id: String = "bg-1", asked: Boolean = true, start: BackgroundStart = BackgroundStart(TASK, TRIAL_PATH), output: String = TRIAL_OUTPUT): List<AgentEvent> = listOf(
  AgentEvent.ToolCallStarted(id, "Terminal", "execute", toolName = "Bash"),
  AgentEvent.ToolCallUpdated(id, null, COMMAND, null, null, command = COMMAND, backgroundAsked = asked),
  AgentEvent.ToolCallUpdated(id, null, null, null, null, backgroundAsked = asked),
  AgentEvent.ToolCallUpdated(id, ToolStatus.DONE, null, "```console\n$output\n```", null, background = start),
)

/** An agent that answers each message with the events that [turn] gives for it, and then ends the turn. Its session is `s-1`. */
internal class ScriptedAgent(private val turn: (String) -> List<AgentEvent>) : AgentConnection {
  override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s-1", emptyList(), null)
  override fun prompt(text: String): Flow<AgentEvent> = flow { for (event in turn(text)) emit(event) }
  override suspend fun answerPermission(requestId: String, choiceId: String?) {}
  override suspend fun selectModel(modelId: String) {}
  override suspend fun selectEffort(effortId: String) {}
  override suspend fun selectMode(modeId: String) = true
  override suspend fun cancel() {}
  override fun close() {}
}

class ThreadSessionBackgroundTest {
  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession) {
    fun items() = store.transcript(id)
    fun background() = items().filterIsInstance<TranscriptItem.Background>()
  }

  private fun fixture(scope: CoroutineScope, config: Path? = null, turn: (String) -> List<AgentEvent>): Fixture {
    val store = ThreadStore()
    val id = store.create("/tmp", "scripted", null, "New thread").id
    val agent = AgentDefinition("scripted", "Scripted") { ScriptedAgent(turn) }
    // Without a config folder of the test, the record is looked for where there is none.
    val session = ThreadSession(id, store, agent, scope, claudeConfig = { config ?: Path.of("/nonexistent-j3-test-config") })
    session.recordPollMs = 20
    return Fixture(store, id, session)
  }

  /** The start of the trial's task in the session `s-1`, which is the session of [ScriptedAgent]. */
  private val followed = BackgroundStart(TASK, "/private/tmp/claude-501/$PROJECT/s-1/tasks/$TASK.output")

  private fun followedTurn() = trialEvents(start = followed, output = TRIAL_OUTPUT.replace(TRIAL_PATH, followed.outputPath)) + ended

  /** A config folder with an empty record of the session `s-1`. Gives the folder and the record. */
  private fun config(home: Path, record: Boolean = true): Pair<Path, Path> {
    val config = home.resolve("claude-config")
    val file = Files.createDirectories(config.resolve("projects").resolve(PROJECT)).resolve("s-1.jsonl")
    if (record) Files.writeString(file, "{\"type\":\"user\"}\n")
    return config to file
  }

  private fun add(file: Path, text: String) {
    Files.writeString(file, text, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
  }

  /** Waits for the notice of an end. It is written after the item got its state. */
  private suspend fun Fixture.awaitNotice() = withTimeout(10_000) { while (items().none { it is TranscriptItem.CommandEnded }) delay(10) }

  private suspend fun Fixture.awaitState(state: String) {
    awaitNotice()
    assertEquals(state, background().single().state)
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
      assertEquals(emptySet<String>(), f.session.followedTasks)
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
        object : AgentConnection by ScriptedAgent({ emptyList() }) {
          override fun prompt(message: j3.agents.Message): Flow<AgentEvent> = prompt(message.text)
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
      withTimeout(10_000) { while (f.background().isEmpty()) delay(10) }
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
}
