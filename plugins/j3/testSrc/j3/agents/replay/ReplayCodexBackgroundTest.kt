package j3.agents.replay

import com.agentclientprotocol.model.SessionUpdate
import com.agentclientprotocol.model.ToolCallStatus
import j3.agents.AgentDefinition
import j3.agents.acp.codexActivity
import j3.agents.acp.codexCollab
import j3.agents.acp.codexTrial
import j3.agents.acp.exitCode
import j3.agents.agentTest
import j3.dev.DEV_HOME_ONLY
import j3.sessions.ThreadSession
import j3.threads.CodexFormsDev
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.nextOwnPart
import j3.threads.runningBackground
import j3.withTempHome
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReplayCodexBackgroundTest {
  private fun List<ReplayStep>.sent() = filterIsInstance<ReplayStep.Send>().map { it.update }

  @Test
  fun replayKeepsTheOrderOfTheTrialWithoutAddingAnAnswerOrOutput() {
    val turn = ReplayScenarios.byPrompt("codex-background")
    val after = turn.filterIsInstance<ReplayStep.Later>().single().steps
    val later = after.filterIsInstance<ReplayStep.Later>().single().steps
    val trial = codexTrial()
    val sent = turn.sent() + after.sent() + later.sent()
    val ids = sent.mapNotNull {
      when (it) {
        is SessionUpdate.ToolCall -> it.toolCallId.value
        is SessionUpdate.ToolCallUpdate -> it.toolCallId.value
        else -> null
      }
    }
    assertEquals(trial.mapNotNull { it["toolCallId"]?.jsonPrimitive?.content }, ids)
    val activities = sent.filterIsInstance<SessionUpdate.ToolCall>().mapNotNull { codexActivity(it.title, it.rawInput) }
    assertEquals(trial.mapNotNull { codexActivity(it["title"]?.jsonPrimitive?.content, it["rawInput"]) }, activities)
    val command = turn.sent().filterIsInstance<SessionUpdate.ToolCall>().last()
    assertEquals(ToolCallStatus.IN_PROGRESS, command.status)
    val end = after.sent().single() as SessionUpdate.ToolCallUpdate
    assertEquals(ToolCallStatus.COMPLETED, end.status)
    assertNull(exitCode(end.rawOutput))
    assertTrue(end.content.isNullOrEmpty())
    assertTrue("codex-background" in DEV_HOME_ONLY)
  }

  @Test
  fun thePicturesRunOnlyInTheDevHome() {
    assertTrue("codex-background-shots" in DEV_HOME_ONLY)
  }

  @Test
  fun syntheticExamplesHaveAnAnswerAndCommandOutputOnlyThere() {
    val child = ReplayScenarios.byPrompt("codex-background-answer")
    val wait = child.filterIsInstance<ReplayStep.Later>().single().steps.sent().first() as SessionUpdate.ToolCall
    assertEquals("done", codexCollab(wait.title, "other", wait.rawInput)?.children?.single()?.message)
    val command = ReplayScenarios.byPrompt("codex-background-output")
    val end = command.filterIsInstance<ReplayStep.Later>().single().steps.sent().single() as SessionUpdate.ToolCallUpdate
    assertEquals(0, exitCode(end.rawOutput))
    assertFalse(end.content.isNullOrEmpty())
  }

  @Test
  fun replayNeedsTheThreadOptIn() = replay(false)

  @Test
  fun theLateCommandAndChildEndWithoutOpeningAnOwnTurn() = replay(true)

  private fun replay(enabled: Boolean) = withTempHome { root ->
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create(root.toString(), "replay", null, "New thread").id
      val agent = AgentDefinition("replay", "Replay") { scope -> ReplayAgent.connect(scope) }
      if (enabled) CodexFormsDev.replay += id
      try {
        val session = ThreadSession(id, store, agent, background)
        try {
          session.send("codex-background")
          if (!enabled) {
            assertTrue(store.transcript(id).none { it is TranscriptItem.Background })
            return@agentTest
          }
          assertEquals(2, runningBackground(store.transcript(id)).size)
          withTimeout(10_000) {
            while (store.transcript(id).count { it is TranscriptItem.CommandEnded } < 2) delay(20)
          }
          delay(250)
          val items = store.transcript(id)
          assertEquals(listOf("command", "subagent"), items.filterIsInstance<TranscriptItem.CommandEnded>().map { it.kind })
          assertTrue(items.filterIsInstance<TranscriptItem.Background>().all { it.state == "finished" && it.exit == null })
          assertFalse(session.busy)
          assertNull(session.ownEndedBy)
          assertEquals(1, nextOwnPart(items, 1))
        }
        finally {
          session.close()
        }
      }
      finally {
        CodexFormsDev.replay -= id
      }
    }
  }
}
