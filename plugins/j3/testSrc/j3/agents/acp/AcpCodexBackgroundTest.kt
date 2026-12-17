package j3.agents.acp

import com.agentclientprotocol.rpc.JsonRpcNotification
import com.agentclientprotocol.rpc.MethodName
import j3.agents.AgentEvent
import j3.agents.agentTest
import j3.agents.processForPrompt
import j3.threads.BackgroundKind
import j3.threads.BackgroundState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class AcpCodexBackgroundTest {
  @TempDir lateinit var folder: Path

  /** Send the last updates directly after the result. Do not wait for the SDK or the prompt reader. */
  private fun trial() = codexTrial().joinToString("\n", postfix = "\nread -r line") {
    if ("stopReason" in it) "result '$it'" else "update '$it'"
  }

  @Test
  fun theEndOfTheChildWaitsForItsStartAndOpensNoTurn() = agentTest { background ->
    val connection = processForPrompt(background, trial())
    try {
      connection.enableCodexBackground()
      connection.start(folder)
      val late = async { connection.codexUpdates.first { it.ends.any { end -> end.kind == BackgroundKind.SUBAGENT } } }
      val events = connection.prompt("trial").toList()
      val end = events.last() as AgentEvent.TurnEnded
      val child = end.codexStarts.single { it.task.kind == BackgroundKind.SUBAGENT }
      assertEquals("child-1", child.task.taskId)
      assertEquals("activity-1", child.callId)
      assertFalse(events.filterIsInstance<AgentEvent.ToolCallStarted>().any { it.id == "activity-2" })
      delay(100)
      assertFalse(late.isCompleted)
      connection.codexStartsInstalled()
      val finished = withTimeout(5_000) { late.await() }.ends.single()
      assertEquals("child-1", finished.taskId)
      assertEquals(BackgroundState.FINISHED, finished.state)
      assertNull(withTimeoutOrNull(200) { connection.ownTurnSignals.first() })
    }
    finally {
      connection.close()
    }
  }

  @Test
  fun onlyToolNotificationsOfTheRightSessionCanBeRouted() {
    val events = CodexEvents()
    val data = Json.parseToJsonElement("""{"sessionId":"s1","update":${codexTrial().first()}}""")
    val tool = JsonRpcNotification(MethodName("session/update"), data)
    assertNull(events.tool(tool, "s2"))
    assertNull(events.tool(JsonRpcNotification(MethodName("session/request_permission"), data), "s1"))
    assertEquals(true, events.tool(tool, "s1") is com.agentclientprotocol.model.SessionUpdate.ToolCall)
  }

  @Test
  fun aSparseCollaborationUpdateKeepsTheTitleAndAFailedChildGivesNoAnswer() = agentTest { background ->
    val running = """{"receiverThreadIds":["c"],"agentsStates":{"c":"running"}}"""
    val stopped = """{"receiverThreadIds":["c"],"agentsStates":{"c":"shutdown"}}"""
    val script = """
      update '{"sessionUpdate":"tool_call","toolCallId":"spawn","title":"spawnAgent","kind":"other"}'
      update '{"sessionUpdate":"tool_call_update","toolCallId":"spawn","rawInput":$running}'
      result '{"stopReason":"end_turn"}'
      update '{"sessionUpdate":"tool_call","toolCallId":"close","title":"closeAgent","kind":"other","rawInput":$stopped}'
      read -r line
    """
    val connection = processForPrompt(background, script)
    try {
      connection.enableCodexBackground()
      connection.start(folder)
      val end = connection.prompt("child").toList().last() as AgentEvent.TurnEnded
      assertEquals("c", end.codexStarts.single().task.taskId)
      connection.codexStartsInstalled()
      val late = withTimeout(5_000) { connection.codexUpdates.first() }.ends.single()
      assertEquals(BackgroundState.FAILED, late.state)
      assertNull(late.answer)
    }
    finally {
      connection.close()
    }
  }

  @Test
  fun theGreetingIsTheSameAndTheNormalConnectionKeepsItsOwnTurn() = agentTest { background ->
    suspend fun run(enabled: Boolean): String {
      val greeting = kotlinx.coroutines.CompletableDeferred<String>()
      val capture = ProcessWire({}, { line ->
        val request = Json.parseToJsonElement(line).jsonObject
        if (request["method"].toString() == "\"initialize\"") greeting.complete(request["params"].toString())
      })
      val script = trial().replace("result '{\"stopReason\":\"end_turn\"}'", "result '{\"stopReason\":\"end_turn\"}'\nsleep 0.3")
      val connection = processForPrompt(CoroutineScope(background.coroutineContext + capture), script)
      try {
        if (enabled) connection.enableCodexBackground()
        connection.start(folder)
        if (!enabled) {
          val end = connection.prompt("trial").toList().last() as AgentEvent.TurnEnded
          assertEquals(emptyList<Any>(), end.codexStarts)
          withTimeout(5_000) { connection.ownTurnSignals.first() }
          val own = connection.takeOwnTurn() ?: error("missing own turn")
          val call = own.events.first() as AgentEvent.ToolCallStarted
          assertEquals("activity-2", call.id)
        }
        return greeting.await()
      }
      finally {
        connection.close()
      }
    }
    assertEquals(run(false), run(true))
  }

  @Test
  fun onlyTheLateChannelGetsTheCommandOutput() = agentTest { background ->
    val content = """[{"type":"content","content":{"type":"text","text":"late"}}]"""
    val script = """
      update '{"sessionUpdate":"tool_call","toolCallId":"c","title":"Test","kind":"execute","status":"in_progress"}'
      result '{"stopReason":"end_turn"}'
      update '{"sessionUpdate":"tool_call_update","toolCallId":"c","status":"failed","rawOutput":{"exitCode":7},"content":${content}}'
      read -r line
    """
    val connection = processForPrompt(background, script)
    try {
      connection.enableCodexBackground()
      connection.start(folder)
      val events = connection.prompt("test").toList()
      val end = events.last() as AgentEvent.TurnEnded
      assertEquals("c", end.codexStarts.single().task.taskId)
      connection.codexStartsInstalled()
      assertFalse(events.filterIsInstance<AgentEvent.ToolCallUpdated>().any { it.output != null || it.exitCode != null })
      val late = withTimeout(5_000) { connection.codexUpdates.first() }
      assertEquals("c", late.commandId)
      assertEquals(7, late.exitCode)
      assertEquals("late", late.output)
      assertEquals(BackgroundState.FAILED, late.ends.single().state)
      assertNull(withTimeoutOrNull(200) { connection.ownTurnSignals.first() })
    }
    finally {
      connection.close()
    }
  }

  @Test
  fun aCancelledCommandStaysPartOfItsPrompt() = agentTest { background ->
    val script = """
      update '{"sessionUpdate":"tool_call","toolCallId":"c","title":"Test","kind":"execute","status":"in_progress"}'
      result '{"stopReason":"cancelled"}'
      read -r line
    """
    val connection = processForPrompt(background, script)
    try {
      connection.enableCodexBackground()
      connection.start(folder)
      val events = connection.prompt("test").toList()
      assertEquals(AgentEvent.TurnEnded("cancelled"), events.last())
    }
    finally {
      connection.close()
    }
  }

  @Test
  fun aBurstOfProgressCannotDisplaceTheFinalUpdate() = agentTest { background ->
    val content = """[{"type":"content","content":{"type":"text","text":"waiting"}}]"""
    val script = """
      update '{"sessionUpdate":"tool_call","toolCallId":"c","title":"Test","kind":"execute","status":"in_progress"}'
      result '{"stopReason":"end_turn"}'
      i=0
      while [ ${'$'}i -lt 250 ]; do
        update '{"sessionUpdate":"tool_call_update","toolCallId":"c","status":"in_progress","content":$content}'
        i=${'$'}((i+1))
      done
      update '{"sessionUpdate":"tool_call_update","toolCallId":"c","status":"completed"}'
      read -r line
    """
    val connection = processForPrompt(background, script)
    try {
      connection.enableCodexBackground()
      connection.start(folder)
      val end = connection.prompt("test").toList().last() as AgentEvent.TurnEnded
      assertEquals("c", end.codexStarts.single().task.taskId)
      delay(250)
      connection.codexStartsInstalled()
      val done = withTimeout(5_000) { connection.codexUpdates.first { it.ends.isNotEmpty() } }
      assertEquals(BackgroundState.FINISHED, done.ends.single().state)
    }
    finally {
      connection.close()
    }
  }
}
