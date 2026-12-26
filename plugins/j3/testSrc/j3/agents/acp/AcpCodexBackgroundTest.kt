package j3.agents.acp

import com.agentclientprotocol.model.ContentBlock
import com.agentclientprotocol.model.SessionUpdate
import com.agentclientprotocol.model.ToolCallContent
import com.agentclientprotocol.model.ToolCallId
import com.agentclientprotocol.model.ToolCallStatus
import com.agentclientprotocol.model.ToolKind
import com.agentclientprotocol.rpc.JsonRpcNotification
import com.agentclientprotocol.rpc.JsonRpcSuccessResponse
import com.agentclientprotocol.rpc.RequestId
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
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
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
  fun lateMcpFramesNeverEnterAnotherPromptOrCloseItsBuild() = agentTest {
    val events = CodexEvents()
    val id = ToolCallId("same")
    val marker = buildJsonObject { put("is_mcp_tool_call", true) }
    val notes = SessionUpdate.ToolCall(id, "notes", ToolKind.EXECUTE, ToolCallStatus.IN_PROGRESS, _meta = marker)
    val late = SessionUpdate.ToolCallUpdate(id, status = ToolCallStatus.FAILED, _meta = marker)
    val result = JsonRpcSuccessResponse(RequestId.StringId("p"), buildJsonObject { put("stopReason", "end_turn") })
    events.note(notes, true)
    events.result(result)
    val first = events.takeMissingTools().single()
    events.installed()
    assertEquals(true, events.note(late, false))
    assertEquals(true, events.note(late, true))
    events.note(notes, true)
    events.result(result)
    events.takeMissingTools()
    events.installed()
    assertEquals(true, events.note(late, true))
    val command = buildJsonObject { put("command", "make test") }
    events.note(SessionUpdate.ToolCall(id, "build", ToolKind.EXECUTE, ToolCallStatus.IN_PROGRESS, rawInput = command), true)
    assertEquals(true, events.note(late, true))
    events.result(result)
    assertEquals("same", events.takeStarts().single().callId)
    events.installed()
    events.close()
    assertEquals(first, events.updates.toList().single().toolResult?.tool)
  }

  private val markerOfMcp = buildJsonObject { put("is_mcp_tool_call", true) }
  private val endOfPrompt = JsonRpcSuccessResponse(RequestId.StringId("p"), buildJsonObject { put("stopReason", "end_turn") })

  @Test
  fun aMarkerOnTheFirstCallCountsWhenOnlyAnUpdateSaysExecute() = agentTest {
    val events = CodexEvents()
    val id = ToolCallId("early")
    events.note(SessionUpdate.ToolCall(id, "notes", null, ToolCallStatus.PENDING, _meta = markerOfMcp), true)
    events.note(SessionUpdate.ToolCallUpdate(id, kind = ToolKind.EXECUTE, status = ToolCallStatus.IN_PROGRESS), true)
    events.result(endOfPrompt)
    assertEquals(emptyList<Any>(), events.takeStarts(), "an MCP call is no command")
    assertEquals("early", events.takeMissingTools().single().id)
    events.close()
  }

  @Test
  fun aMarkerThatComesBeforeTheKindIsKnownCounts() = agentTest {
    val events = CodexEvents()
    val id = ToolCallId("between")
    events.note(SessionUpdate.ToolCall(id, "notes", null, ToolCallStatus.PENDING), true)
    events.note(SessionUpdate.ToolCallUpdate(id, _meta = markerOfMcp), true)
    events.note(SessionUpdate.ToolCallUpdate(id, kind = ToolKind.EXECUTE, status = ToolCallStatus.IN_PROGRESS), true)
    events.result(endOfPrompt)
    assertEquals(emptyList<Any>(), events.takeStarts(), "an MCP call is no command")
    events.close()
  }

  @Test
  fun aCommandThatALaterUpdateShowsToBeAnMcpCallGoesAway() = agentTest {
    val events = CodexEvents()
    val id = ToolCallId("late")
    events.note(SessionUpdate.ToolCall(id, "notes", ToolKind.EXECUTE, ToolCallStatus.IN_PROGRESS), true)
    events.result(endOfPrompt)
    assertEquals("late", events.takeStarts().single().callId)
    events.installed()
    assertEquals(true, events.note(SessionUpdate.ToolCallUpdate(id, status = ToolCallStatus.COMPLETED, _meta = markerOfMcp), false))
    assertEquals(true, events.note(SessionUpdate.ToolCallUpdate(id, status = ToolCallStatus.COMPLETED), false))
    events.close()
    val end = events.updates.toList().single().ends.single()
    assertEquals(Triple("late", BackgroundState.GONE, BackgroundKind.COMMAND), Triple(end.taskId, end.state, end.kind))
  }

  @Test
  fun aLateMarkerOfAnOldCallNeverEndsTheCommandThatHasItsId() = agentTest {
    val events = CodexEvents()
    val id = ToolCallId("same")
    events.note(SessionUpdate.ToolCall(id, "notes", ToolKind.EXECUTE, ToolCallStatus.IN_PROGRESS, _meta = markerOfMcp), true)
    events.result(endOfPrompt)
    events.takeMissingTools()
    events.installed()
    // Its command is not in the input: only the id says that another call was before it.
    events.note(SessionUpdate.ToolCall(id, "build", ToolKind.EXECUTE, ToolCallStatus.IN_PROGRESS), true)
    events.result(endOfPrompt)
    assertEquals("same", events.takeStarts().single().callId)
    events.installed()
    assertEquals(true, events.note(SessionUpdate.ToolCallUpdate(id, status = ToolCallStatus.FAILED, _meta = markerOfMcp), false))
    events.close()
    assertEquals(emptyList<Any>(), events.updates.toList().flatMap { it.ends })
  }

  @Test
  fun aLateMcpResultGoesOnlyToTheHistoryReader() = agentTest { background ->
    val script = """
      update '{"sessionUpdate":"tool_call","toolCallId":"notes","title":"Notes","kind":"execute","status":"in_progress"}'
      update '{"sessionUpdate":"tool_call_update","toolCallId":"notes","_meta":{"is_mcp_tool_call":true}}'
      result '{"stopReason":"end_turn"}'
      update '{"sessionUpdate":"tool_call_update","toolCallId":"notes","status":"completed"}'
      update '{"sessionUpdate":"tool_call_update","toolCallId":"notes","status":"failed"}'
      read -r line
    """
    val connection = processForPrompt(background, script)
    try {
      connection.enableCodexBackground()
      connection.start(folder)
      val end = connection.prompt("test").toList().last() as AgentEvent.TurnEnded
      assertEquals(emptyList<Any>(), end.codexStarts)
      connection.codexStartsInstalled()
      val late = withTimeoutOrNull(2_000) { connection.codexUpdates.first() }
      assertEquals(true, late != null)
      assertNull(late?.commandId)
      assertNull(withTimeoutOrNull(200) { connection.ownTurnSignals.first() })
    }
    finally {
      connection.close()
    }
  }

  @Test
  fun onlyTheBuildAndTheChildSurviveAnUnfinishedNotesCall() = agentTest { background ->
    val script = """
      update '{"sessionUpdate":"tool_call","toolCallId":"exec-notes","title":"mcp.j3.update_notes","kind":"execute",
               "status":"in_progress","_meta":{"is_mcp_tool_call":true}}'
      update '{"sessionUpdate":"tool_call_update","toolCallId":"exec-notes","status":"in_progress"}'
      update '{"sessionUpdate":"tool_call","toolCallId":"exec-other","title":"Other","kind":"execute","status":"in_progress",
               "rawInput":{"server":"other","tool":"check","arguments":{}}}'
      update '{"sessionUpdate":"tool_call","toolCallId":"build","title":"mcp.j3.update_notes","kind":"execute",
               "rawInput":{"command":"make test","cwd":"/project"},"status":"in_progress"}'
      update '{"sessionUpdate":"tool_call","toolCallId":"spawn","title":"spawnAgent","kind":"other",
               "rawInput":{"receiverThreadIds":["worker"],"agentsStates":{"worker":"running"}}}'
      result '{"stopReason":"end_turn"}'
      read -r line
    """.trimIndent().replace(Regex("\n +"), "")
    val connection = processForPrompt(background, script)
    try {
      connection.enableCodexBackground()
      connection.start(folder)
      val events = connection.prompt("test").toList()
      val end = events.last() as AgentEvent.TurnEnded
      assertEquals(setOf("build", "worker"), end.codexStarts.map { it.task.taskId }.toSet())
      assertEquals(1, events.filterIsInstance<AgentEvent.ToolCallStarted>().count { it.id == "exec-notes" })
      connection.codexStartsInstalled()
    }
    finally {
      connection.close()
    }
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
      assertEquals(child, events.filterIsInstance<AgentEvent.ToolCallStarted>().single { it.id == "activity-1" }.liveChildren?.starts?.single())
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
  fun aFullQueueReservesAnEndForEachChildAndEachRunningCommand() = agentTest {
    val events = CodexEvents()
    val result = JsonRpcSuccessResponse(RequestId.StringId("p"), buildJsonObject { put("stopReason", "end_turn") })
    fun finish(): List<String> {
      events.result(result)
      val tasks = events.takeStarts().map { it.task.taskId }
      events.installed()
      return tasks
    }
    fun group(ids: List<String>, start: Boolean) {
      val raw = buildJsonObject {
        put("receiverThreadIds", buildJsonArray { for (id in ids) add(kotlinx.serialization.json.JsonPrimitive(id)) })
        put("agentsStates", buildJsonObject { for (id in ids) put(id, if (start) "running" else "completed") })
      }
      events.note(SessionUpdate.ToolCall(ToolCallId("g" + ids.first()), if (start) "spawnAgent" else "wait", rawInput = raw), start)
    }
    fun command(id: String) {
      events.note(SessionUpdate.ToolCall(ToolCallId(id), "command", ToolKind.EXECUTE, ToolCallStatus.IN_PROGRESS), true)
    }
    fun done(id: String) {
      events.note(SessionUpdate.ToolCallUpdate(ToolCallId(id), status = ToolCallStatus.COMPLETED), false)
    }
    // Two updates hold 398 ends. One more command is already running before we offer the next three.
    val children = List(398) { "child$it" }
    for (batch in children.chunked(199)) {
      group(batch, true)
      assertEquals(batch, finish())
      group(batch, false)
    }
    command("a")
    assertEquals(listOf("a"), finish())
    for (id in listOf("b", "c", "d")) command(id)
    assertEquals(listOf("b"), finish())
    done("a")
    done("b")
    group(listOf("extra"), true)
    assertEquals(emptyList<String>(), finish())
    val ends = events.updates.take(4).toList().flatMap { it.ends }.map { it.taskId }
    assertEquals(children + listOf("a", "b"), ends)
    command("next")
    assertEquals(listOf("next"), finish())
    events.close()
  }

  @Test
  fun overlappingCommandsRetireOnlyThePreviousGenerationWithoutTakingNewContent() = agentTest {
    val events = CodexEvents()
    val id = ToolCallId("same")
    repeat(3) { index ->
      val call = SessionUpdate.ToolCall(id, "run $index", ToolKind.EXECUTE, ToolCallStatus.IN_PROGRESS,
                                        content = listOf(ToolCallContent.Content(ContentBlock.Text("new output"))),
                                        rawOutput = buildJsonObject { put("exitCode", 7) })
      assertFalse(events.note(call, true))
      events.result(JsonRpcSuccessResponse(RequestId.StringId("p"), buildJsonObject { put("stopReason", "end_turn") }))
      assertEquals(index.toLong(), events.takeStarts().single().generation)
      events.installed()
    }
    events.note(SessionUpdate.ToolCallUpdate(id, status = ToolCallStatus.COMPLETED), false)
    events.close()
    val updates = events.updates.toList()
    assertEquals(listOf(0L, 1L, 2L), updates.map { it.generation })
    assertEquals(listOf(null, null, "same"), updates.map { it.commandId })
    assertFalse(updates.any { it.exitCode != null || it.output != null })
    assertEquals(listOf(BackgroundState.GONE, BackgroundState.GONE, BackgroundState.FINISHED), updates.map { it.ends.single().state })
  }

  @Test
  fun reuseWhileTheReaderIsBehindKeepsTheOldExitWithItsOwnCommand() = agentTest {
    val events = CodexEvents()
    val id = ToolCallId("same")
    fun turn() {
      events.note(SessionUpdate.ToolCall(id, "run", ToolKind.EXECUTE, ToolCallStatus.IN_PROGRESS), true)
      events.result(JsonRpcSuccessResponse(RequestId.StringId("p"), buildJsonObject { put("stopReason", "end_turn") }))
      assertEquals("same", events.takeStarts().single().task.taskId)
      events.installed()
      events.note(SessionUpdate.ToolCallUpdate(id, status = ToolCallStatus.COMPLETED), false)
    }
    turn()
    events.note(SessionUpdate.ToolCallUpdate(id, rawOutput = buildJsonObject { put("exitCode", 7) }), false)
    turn()
    events.close()
    val updates = events.updates.toList()
    assertEquals(listOf(null, 7, null), updates.map { it.exitCode })
    assertEquals(listOf(0L, 0L, 1L), updates.map { it.generation })
  }

  @Test
  fun drainWaitsForStartInstallationAndForTheLastCollectorToFinish() = agentTest {
    val events = CodexEvents()
    val id = ToolCallId("c")
    events.note(SessionUpdate.ToolCall(id, "run", ToolKind.EXECUTE, ToolCallStatus.IN_PROGRESS), true)
    events.result(JsonRpcSuccessResponse(RequestId.StringId("p"), buildJsonObject { put("stopReason", "end_turn") }))
    events.takeStarts()
    events.note(SessionUpdate.ToolCallUpdate(id, status = ToolCallStatus.COMPLETED), false)
    val received = kotlinx.coroutines.CompletableDeferred<Unit>()
    val release = kotlinx.coroutines.CompletableDeferred<Unit>()
    val reader = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
      events.updates.collect {
        received.complete(Unit)
        release.await()
      }
    }
    val drain = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { events.awaitUpdates() }
    try {
      assertFalse(drain.isCompleted)
      events.installed()
      withTimeout(2_000) { received.await() }
      assertFalse(drain.isCompleted)
      release.complete(Unit)
      withTimeout(2_000) { drain.await() }
    }
    finally {
      events.close()
      release.complete(Unit)
      reader.cancel()
    }
  }

  private fun chunk(data: String, exit: Int? = null, ended: Boolean = false) = buildJsonObject {
    put("terminal_output_delta", buildJsonObject { put("data", data); put("terminal_id", "cmd") })
    if (ended) put("terminal_exit", buildJsonObject { put("exit_code", exit); put("signal", null as String?); put("terminal_id", "cmd") })
  }

  /** What the adapter 2.17.0 sends a client that names no terminal capability: pieces of output, and the exit apart from them. */
  @Test
  fun outputInPiecesAndTheExitOfATerminalReachTheEnd() = agentTest {
    val events = CodexEvents()
    val id = ToolCallId("cmd")
    events.note(SessionUpdate.ToolCall(id, "run", ToolKind.EXECUTE, ToolCallStatus.IN_PROGRESS), true)
    events.note(SessionUpdate.ToolCallUpdate(id, _meta = chunk("in the ")), true)
    events.note(SessionUpdate.ToolCallUpdate(id, _meta = chunk("turn\n")), true)
    events.result(endOfPrompt)
    events.takeStarts()
    events.installed()
    events.note(SessionUpdate.ToolCallUpdate(id, _meta = chunk("after it\n")), false)
    events.note(SessionUpdate.ToolCallUpdate(id, status = ToolCallStatus.FAILED, _meta = chunk("last", exit = 3, ended = true)), false)
    events.close()
    val end = events.updates.toList().single { it.ends.isNotEmpty() }
    assertEquals(3, end.exitCode)
    assertEquals("in the turn\nafter it\nlast", end.output)
  }

  @Test
  fun aLongOutputInPiecesKeepsItsEndAndAnUnknownExitStaysUnknown() = agentTest {
    val events = CodexEvents()
    val id = ToolCallId("cmd")
    events.note(SessionUpdate.ToolCall(id, "run", ToolKind.EXECUTE, ToolCallStatus.IN_PROGRESS), true)
    events.result(endOfPrompt)
    events.takeStarts()
    events.installed()
    repeat(20_000) { events.note(SessionUpdate.ToolCallUpdate(id, _meta = chunk("line $it\n")), false) }
    events.note(SessionUpdate.ToolCallUpdate(id, status = ToolCallStatus.COMPLETED, _meta = chunk("", ended = true)), false)
    events.close()
    val end = events.updates.toList().single { it.ends.isNotEmpty() }
    assertNull(end.exitCode)
    assertEquals("line 19999", end.output!!.lines().last())
    assertEquals(j3.sessions.TAIL_MAX_LINES, end.output!!.lines().size)
  }

  @Test
  fun rawCommandFieldsFillMissingContentWithoutExposingMetadata() = agentTest {
    val events = CodexEvents()
    val id = ToolCallId("cmd")
    events.note(SessionUpdate.ToolCall(id, "run", ToolKind.EXECUTE, ToolCallStatus.IN_PROGRESS), true)
    events.result(JsonRpcSuccessResponse(RequestId.StringId("p"), buildJsonObject { put("stopReason", "end_turn") }))
    events.takeStarts()
    events.installed()
    events.note(SessionUpdate.ToolCallUpdate(id, status = ToolCallStatus.COMPLETED, rawOutput = buildJsonObject {
      put("output", "x".repeat(70_000) + "\nlast line")
      put("metadata", "hidden")
      put("exit_code", 0)
    }), false)
    events.note(SessionUpdate.ToolCallUpdate(id, content = listOf(ToolCallContent.Content(ContentBlock.Text("preferred"))),
                                            rawOutput = buildJsonObject { put("output", "ignored") }), false)
    events.close()
    val updates = events.updates.toList()
    assertEquals(listOf("last line", "preferred"), updates.map { it.output })
    assertEquals(0, updates.first().exitCode)
  }

  @Test
  fun commandDataAfterItsEndDoesNotEndItTwice() = agentTest { background ->
    val content = """[{"type":"content","content":{"type":"text","text":"tail"}}]"""
    val script = """
      update '{"sessionUpdate":"tool_call","toolCallId":"c","title":"Test","kind":"execute","status":"in_progress"}'
      result '{"stopReason":"end_turn"}'
      update '{"sessionUpdate":"tool_call_update","toolCallId":"c","status":"completed"}'
      update '{"sessionUpdate":"tool_call_update","toolCallId":"c","rawOutput":{"exitCode":0},"content":$content}'
      read -r line
    """
    val connection = processForPrompt(background, script)
    try {
      connection.enableCodexBackground()
      connection.start(folder)
      connection.prompt("trial").toList()
      connection.codexStartsInstalled()
      val updates = withTimeout(3_000) { connection.codexUpdates.take(2).toList() }
      assertEquals("c", updates.first().ends.single().taskId)
      assertEquals(j3.agents.CodexUpdate(emptyList(), "c", 0, "tail"), updates.last())
      assertNull(connection.takeOwnTurn())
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
