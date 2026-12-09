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
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.nio.file.Path

private const val COMMAND = "./tests.cmd --module intellij.j3.tests --test 'j3.*'"
private const val TASK = "bii5195wh"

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

  private fun fixture(scope: CoroutineScope, turn: (String) -> List<AgentEvent>): Fixture {
    val store = ThreadStore()
    val id = store.create("/tmp", "scripted", null, "New thread").id
    return Fixture(store, id, ThreadSession(id, store, AgentDefinition("scripted", "Scripted") { ScriptedAgent(turn) }, scope))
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
