package j3.sessions

import j3.agents.agentTest
import j3.checkpoints.checkpointTest
import j3.sessions.ThreadSessionCheckpointsTest.Companion.fixture
import j3.threads.SubagentInfo
import j3.threads.SubagentState
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The summary of a turn's subagents that the session keeps on the thread, for the thread list. */
class ThreadSessionSubagentsTest {
  private val waiting = listOf("Review the clone code" to SubagentState.DONE, "Implement checkpoints plan" to SubagentState.WAITING)

  private suspend fun ThreadSessionCheckpointsTest.Fixture.untilSubagents(wanted: List<Pair<String, SubagentState>>) = withTimeout(10_000) {
    while (thread().subagents.map { it.task to it.state } != wanted) delay(10)
  }

  private fun ThreadSessionCheckpointsTest.Fixture.open() = store.transcript(id).filterIsInstance<TranscriptItem.Permission>().first { !it.resolved }

  @Test
  fun `the thread carries its subagents while the turn runs, and how many ran afterwards`() = checkpointTest { home ->
    agentTest { background ->
      val f = fixture(background, home)
      val turn = launch { f.session.send("subagents") }
      f.untilSubagents(waiting)
      assertEquals(ThreadState.WAITING, f.thread().state)
      assertEquals(0, f.thread().subagentsRan)
      // The keys are those of the lines in the conversation.
      val calls = f.store.transcript(f.id).filterIsInstance<TranscriptItem.ToolCall>().associateBy { it.key }
      assertEquals(listOf("Review the clone code", "Implement checkpoints plan"), f.thread().subagents.map { calls.getValue(it.key).title })
      f.session.answer(f.open().key, "allow")
      turn.join()
      f.session.awaitSnapshots()
      assertEquals(emptyList<SubagentInfo>(), f.thread().subagents)
      assertEquals(2, f.thread().subagentsRan)
      // The next turn has none: nothing of the last one is said any more.
      f.session.send("pwd")
      f.session.awaitSnapshots()
      assertEquals(0, f.thread().subagentsRan)
    }
  }

  @Test
  fun `a turn that is stopped leaves no subagent running or waiting on the thread`() = checkpointTest { home ->
    agentTest { background ->
      val f = fixture(background, home)
      val turn = launch { f.session.send("subagents") }
      f.untilSubagents(waiting)
      f.session.stop()
      turn.join()
      f.session.awaitSnapshots()
      assertEquals(emptyList<SubagentInfo>(), f.thread().subagents)
      assertEquals(2, f.thread().subagentsRan)
    }
  }
}
