package j3.agents.acp

import com.agentclientprotocol.annotations.UnstableApi
import com.agentclientprotocol.model.AvailableCommand
import com.agentclientprotocol.model.ContentBlock
import com.agentclientprotocol.model.Cost
import com.agentclientprotocol.model.CreateElicitationRequest
import com.agentclientprotocol.model.ElicitationAction
import com.agentclientprotocol.model.ElicitationContentValue
import com.agentclientprotocol.model.ElicitationMode
import com.agentclientprotocol.model.ElicitationPropertySchema
import com.agentclientprotocol.model.ElicitationSchema
import com.agentclientprotocol.model.ElicitationScope
import com.agentclientprotocol.model.EnumOption
import com.agentclientprotocol.model.PermissionOption
import com.agentclientprotocol.model.PermissionOptionId
import com.agentclientprotocol.model.PermissionOptionKind
import com.agentclientprotocol.model.RequestPermissionOutcome
import com.agentclientprotocol.model.SessionId
import com.agentclientprotocol.model.PlanEntry
import com.agentclientprotocol.model.PlanEntryPriority
import com.agentclientprotocol.model.PlanEntryStatus
import com.agentclientprotocol.model.SessionConfigId
import com.agentclientprotocol.model.SessionConfigOption
import com.agentclientprotocol.model.SessionConfigOptionCategory
import com.agentclientprotocol.model.SessionConfigSelectOption
import com.agentclientprotocol.model.SessionConfigSelectOptions
import com.agentclientprotocol.model.SessionConfigValueId
import com.agentclientprotocol.model.SessionModeId
import com.agentclientprotocol.model.SessionUpdate
import com.agentclientprotocol.model.ToolCallContent
import com.agentclientprotocol.model.ToolCallId
import com.agentclientprotocol.model.ToolCallStatus
import com.agentclientprotocol.model.ToolKind
import j3.agents.AgentEvent
import j3.agents.OwnTurn
import j3.agents.ToolStatus
import j3.agents.agentTest
import j3.agents.replay.ReplayAgent
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** The turn that the connection opens when the agent works with no prompt. */
@OptIn(UnstableApi::class)
class AcpOwnTurnTest {
  private fun connected(test: suspend kotlinx.coroutines.CoroutineScope.(AcpAgentConnection) -> Unit) = agentTest { background ->
    val c = ReplayAgent.connect(background) as AcpAgentConnection
    c.start(Path.of("/tmp"))
    try { test(c) } finally { c.close() }
  }

  private fun chunk(text: String) = SessionUpdate.AgentMessageChunk(ContentBlock.Text(text))

  private fun bash() = buildJsonObject { put("claudeCode", buildJsonObject { put("toolName", "Bash") }) }

  private fun model() = Json.parseToJsonElement("""{"_claude/model":"a-model"}""")

  private val wake = ToolCallId("toolu_wake")

  /** The updates of the trial of 2026-12-10, `wake-auto.jsonl` lines 29 to 38, with an id and a model name of the test. */
  private fun trial(): List<SessionUpdate> = listOf(
    SessionUpdate.UsageUpdate(36_583, 1_000_000, _meta = model()),
    SessionUpdate.ToolCall(wake, "Terminal", ToolKind.EXECUTE, ToolCallStatus.PENDING, rawInput = buildJsonObject {}, _meta = bash()),
    SessionUpdate.ToolCallUpdate(wake, title = "echo woke > woke.txt", rawInput = buildJsonObject { put("command", "echo woke > woke.txt") }, _meta = bash()),
    SessionUpdate.ToolCallUpdate(
      wake, rawInput = buildJsonObject { put("command", "echo woke > woke.txt"); put("description", "Write a marker file") },
      content = listOf(ToolCallContent.Content(ContentBlock.Text("Write a marker file"))), _meta = bash(),
    ),
    SessionUpdate.UsageUpdate(36_649, 1_000_000, _meta = model()),
    SessionUpdate.ToolCallUpdate(wake, _meta = Json.parseToJsonElement("""{"claudeCode":{"toolResponse":{"stdout":"","stderr":"","interrupted":false},"toolName":"Bash"}}""")),
    SessionUpdate.ToolCallUpdate(wake, status = ToolCallStatus.COMPLETED, rawOutput = JsonPrimitive("(Bash completed with no output)"), _meta = bash()),
    SessionUpdate.UsageUpdate(36_668, 1_000_000, _meta = model()),
    chunk("ended"),
    SessionUpdate.UsageUpdate(
      36_668, 1_000_000, Cost(0.3729392, "USD"),
      Json.parseToJsonElement("""{"_claude/origin":{"kind":"task-notification","producer":"session-task","runId":"r1"},"_claude/model":"a-model"}"""),
    ),
  )

  /** One word for each event: its sort, and what a test of the order needs of it. */
  private fun word(event: AgentEvent): String = when (event) {
    is AgentEvent.ToolCallStarted -> "call ${event.id} ${event.title}"
    is AgentEvent.ToolCallUpdated -> "update ${event.id} ${event.status ?: event.title ?: event.output ?: event.description ?: "-"}"
    is AgentEvent.MessageChunk -> "says ${event.text}"
    is AgentEvent.Usage -> "usage ${event.usage.used}"
    else -> event::class.simpleName ?: "?"
  }

  private fun taken(c: AcpAgentConnection): OwnTurn = c.takeOwnTurn() ?: fail("no own turn")

  private suspend fun first(turn: OwnTurn, count: Int): List<AgentEvent> = withTimeout(10_000) { turn.events.take(count).toList() }

  @Test
  fun `a message chunk that comes with no prompt opens an own turn, and it is the first event of the turn`() = connected { c ->
    assertNull(c.takeOwnTurn())
    val before = System.currentTimeMillis()
    c.notified(chunk("ended"))
    withTimeout(10_000) { c.ownTurnSignals.first() }
    val turn = taken(c)
    assertEquals(listOf<AgentEvent>(AgentEvent.MessageChunk("ended")), first(turn, 1))
    assertNull(turn.endedBy)
    assertTrue(turn.startedAt in before..System.currentTimeMillis())
    // One signal for one turn.
    assertNull(withTimeoutOrNull(200) { c.ownTurnSignals.first() })
  }

  @Test
  fun `the updates of the trial come out in the order of the wire, without the usage update that came before the turn`() = connected { c ->
    for (update in trial()) c.notified(update)
    val turn = taken(c)
    assertEquals(
      listOf(
        "call toolu_wake Terminal", "update toolu_wake echo woke > woke.txt", "update toolu_wake Write a marker file", "usage 36649",
        "update toolu_wake -", "update toolu_wake DONE", "usage 36668", "says ended", "usage 36668",
      ),
      first(turn, 9).map(::word),
    )
    assertNull(c.takeOwnTurn())
  }

  @Test
  fun `the events of the trial carry the command, the name of the tool and the cost`() = connected { c ->
    for (update in trial()) c.notified(update)
    val events = first(taken(c), 9)
    val started = events.first() as AgentEvent.ToolCallStarted
    assertEquals("execute", started.kind)
    assertEquals("Bash", started.toolName)
    assertEquals("echo woke > woke.txt", (events[1] as AgentEvent.ToolCallUpdated).command)
    assertEquals(ToolStatus.DONE, (events[5] as AgentEvent.ToolCallUpdated).status)
    assertEquals(0.3729392, (events[8] as AgentEvent.Usage).usage.cost)
  }

  @Test
  fun `an update that is no content opens no own turn`() = connected { c ->
    val mode = SessionUpdate.ConfigOptionUpdate(listOf(
      SessionConfigOption.Select(
        id = SessionConfigId("mode"), name = "Mode", category = SessionConfigOptionCategory.MODE, currentValue = SessionConfigValueId("ask"),
        options = SessionConfigSelectOptions.Flat(listOf("auto", "ask").map { SessionConfigSelectOption(SessionConfigValueId(it), it) }),
      ),
    ))
    val quiet = listOf(
      SessionUpdate.UsageUpdate(1, 2), SessionUpdate.AvailableCommandsUpdate(listOf(AvailableCommand("review", "Review the changes"))),
      SessionUpdate.CurrentModeUpdate(SessionModeId("edits")), mode, SessionUpdate.SessionInfoUpdate(title = "A title"),
    )
    for (update in quiet) {
      assertFalse(opensOwnTurn(update), update::class.simpleName)
      c.notified(update)
      assertNull(c.takeOwnTurn(), update::class.simpleName)
    }
    assertNull(withTimeoutOrNull(200) { c.ownTurnSignals.first() })
    val content = listOf(
      chunk("a"), SessionUpdate.AgentThoughtChunk(ContentBlock.Text("a")), SessionUpdate.ToolCall(ToolCallId("x"), "Read"),
      SessionUpdate.ToolCallUpdate(ToolCallId("x")), SessionUpdate.PlanUpdate(listOf(PlanEntry("Read", PlanEntryPriority.MEDIUM, PlanEntryStatus.PENDING))),
    )
    for (update in content) assertTrue(opensOwnTurn(update), update::class.simpleName)
  }

  @Test
  fun `a command list and a mode that come with no prompt are kept as before`() = connected { c ->
    // The list that Replay sends at its start goes to this prompt.
    c.prompt("count").toList()
    c.notified(SessionUpdate.AvailableCommandsUpdate(listOf(AvailableCommand("review", "Review the changes"))))
    c.notified(SessionUpdate.CurrentModeUpdate(SessionModeId("edits")))
    assertNull(c.takeOwnTurn())
    assertEquals(AgentEvent.ModeChanged("edits"), withTimeout(10_000) { c.modeAnnouncements.first() })
    val lists = c.prompt("count").toList().filterIsInstance<AgentEvent.CommandsAvailable>()
    assertEquals(listOf(listOf("review")), lists.map { list -> list.commands.map { it.name } })
  }

  @Test
  fun `a command list and a mode that come in an open own turn are kept as before, and are no events of the turn`() = connected { c ->
    // The list that Replay sends at its start goes to this prompt.
    c.prompt("count").toList()
    c.notified(chunk("a"))
    c.notified(SessionUpdate.AvailableCommandsUpdate(listOf(AvailableCommand("review", "Review the changes"))))
    c.notified(SessionUpdate.CurrentModeUpdate(SessionModeId("edits")))
    c.notified(chunk("b"))
    assertEquals(listOf("says a", "says b"), first(taken(c), 2).map(::word))
    assertEquals(AgentEvent.ModeChanged("edits"), withTimeout(10_000) { c.modeAnnouncements.first() })
    val lists = c.prompt("count").toList().filterIsInstance<AgentEvent.CommandsAvailable>()
    assertEquals(listOf(listOf("review")), lists.map { list -> list.commands.map { it.name } })
  }

  @Test
  fun `a chunk that has no text opens no own turn`() = connected { c ->
    c.notified(SessionUpdate.AgentMessageChunk(ContentBlock.Image(data = "AAAA", mimeType = "image/png")))
    c.notified(SessionUpdate.AgentThoughtChunk(ContentBlock.Image(data = "AAAA", mimeType = "image/png")))
    assertNull(c.takeOwnTurn())
  }

  @Test
  fun `final review - a chunk with an empty text opens no own turn, and an open turn still takes it`() = connected { c ->
    c.notified(chunk(""))
    c.notified(SessionUpdate.AgentThoughtChunk(ContentBlock.Text("")))
    assertNull(c.takeOwnTurn())
    assertNull(withTimeoutOrNull(200) { c.ownTurnSignals.first() })
    // White space is text: it can be a part of an answer.
    c.notified(chunk(" "))
    val turn = taken(c)
    c.notified(chunk(""))
    c.notified(chunk("a"))
    assertEquals(listOf("says  ", "says ", "says a"), first(turn, 3).map(::word))
  }

  @Test
  fun `the updates of the trial of a background subagent give the ask, and the start with its kind`() = connected { c ->
    val call = ToolCallId("toolu_017W")
    val agent = buildJsonObject { put("claudeCode", buildJsonObject { put("toolName", "Agent") }) }
    val path = "/private/tmp/claude-501/-private-tmp-j3-spike-work/7fe19570-f72a-4562-a388-35e6101bec79/tasks/a2c56e17aeb4150b0.output"
    val receipt = "Async agent launched successfully. (This tool result is internal metadata.)\nagentId: a2c56e17aeb4150b0 (internal ID)\noutput_file: $path\nDo NOT Read it."
    // `subagent.jsonl` lines 15, 17, 19, 22 and 23, with a prompt and a receipt of the test.
    c.notified(SessionUpdate.ToolCall(call, "Task", ToolKind.THINK, ToolCallStatus.PENDING, rawInput = buildJsonObject {}, _meta = agent))
    c.notified(SessionUpdate.ToolCallUpdate(call, title = "Wait and say ok", rawInput = buildJsonObject { put("description", "Wait and say ok") }, _meta = agent))
    c.notified(SessionUpdate.ToolCallUpdate(
      call, rawInput = buildJsonObject { put("description", "Wait and say ok"); put("prompt", "x"); put("run_in_background", true) },
      content = listOf(ToolCallContent.Content(ContentBlock.Text("x"))), _meta = agent,
    ))
    c.notified(SessionUpdate.ToolCallUpdate(call, _meta = Json.parseToJsonElement(
      """{"claudeCode":{"toolResponse":{"isAsync":true,"status":"async_launched","agentId":"a2c56e17aeb4150b0","outputFile":"$path"},"toolName":"Agent"}}""",
    )))
    c.notified(SessionUpdate.ToolCallUpdate(
      call, status = ToolCallStatus.COMPLETED, rawOutput = Json.parseToJsonElement("""[{"type":"text","text":"x"}]"""),
      content = listOf(ToolCallContent.Content(ContentBlock.Text(receipt))), _meta = agent,
    ))
    val updates = first(taken(c), 5).drop(1).map { it as AgentEvent.ToolCallUpdated }
    val start = j3.threads.BackgroundStart("a2c56e17aeb4150b0", path, j3.threads.BackgroundKind.SUBAGENT)
    assertEquals(listOf(false, true, true, false), updates.map { it.backgroundAsked })
    assertEquals(listOf(null, null, start, start), updates.map { it.background })
    assertEquals("Agent", updates[0].toolName)
  }

  @Test
  fun `a usage update with the hand-back mark gives the usage, then the report of the task, then the end of the own turn`() = connected { c ->
    c.notified(chunk("ended"))
    val turn = taken(c)
    // `subagent.jsonl` line 37, with a body of the test in place of the report.
    c.notified(SessionUpdate.UsageUpdate(
      36_871, 1_000_000, Cost(0.68, "USD"),
      Json.parseToJsonElement("""{"_claude/origin":{"kind":"peer","from":"a2c56e17aeb4150b0","body":"x","handback":true},"_claude/model":"a-model"}"""),
    ))
    val events = withTimeout(10_000) { turn.events.toList() }
    assertEquals(listOf("says ended", "usage 36871", "BackgroundReported", "TurnEnded"), events.map(::word))
    assertEquals(AgentEvent.BackgroundReported("a2c56e17aeb4150b0"), events[2])
    assertEquals("mark", turn.endedBy)
    // A usage update with no such mark gives no report.
    c.notified(chunk("more"))
    val next = taken(c)
    c.notified(SessionUpdate.UsageUpdate(36_900, 1_000_000, _meta = Json.parseToJsonElement("""{"_claude/origin":{"kind":"human"}}""")))
    assertEquals(listOf("says more", "usage 36900", "TurnEnded"), withTimeout(10_000) { next.events.toList() }.map(::word))
  }

  @Test
  fun `two hundred chunks come out in order`() = connected { c ->
    for (i in 0 until 200) c.notified(chunk(i.toString()))
    val turn = taken(c)
    assertEquals((0 until 200).map { "says $it" }, first(turn, 200).map(::word))
  }

  @Test
  fun `an update of a tool call of an earlier turn opens no own turn, and a new tool call opens one`() = connected { c ->
    c.prompt("showcase").collect { if (it is AgentEvent.PermissionAsked) c.answerPermission(it.requestId, "allow") }
    c.notified(SessionUpdate.ToolCallUpdate(ToolCallId("read-1"), status = ToolCallStatus.COMPLETED))
    assertNull(c.takeOwnTurn())
    c.notified(SessionUpdate.ToolCall(ToolCallId("later-1"), "Read notes.txt", ToolKind.READ, ToolCallStatus.PENDING))
    val turn = taken(c)
    // In the open own turn the update of the earlier call is passed on.
    c.notified(SessionUpdate.ToolCallUpdate(ToolCallId("read-1"), status = ToolCallStatus.COMPLETED))
    assertEquals(listOf("call later-1 Read notes.txt", "update read-1 DONE"), first(turn, 2).map(::word))
  }

  @Test
  fun `an update of a tool call of a prompt before the last one opens no own turn`() = connected { c ->
    c.prompt("showcase").collect { if (it is AgentEvent.PermissionAsked) c.answerPermission(it.requestId, "allow") }
    c.prompt("count").toList()
    c.notified(SessionUpdate.ToolCallUpdate(ToolCallId("read-1"), status = ToolCallStatus.COMPLETED))
    assertNull(c.takeOwnTurn())
  }

  @Test
  fun `an own turn is given once`() = connected { c ->
    c.notified(chunk("a"))
    assertNotNull(c.takeOwnTurn())
    assertNull(c.takeOwnTurn())
    c.notified(chunk("b"))
    assertNull(c.takeOwnTurn())
  }

  @Test
  fun `an own turn that no caller takes keeps a limited number of events`() = connected { c ->
    for (i in 0 until OWN_KEPT_MAX + 50) c.notified(chunk(i.toString()))
    val turn = taken(c)
    val kept = first(turn, OWN_KEPT_MAX).map(::word)
    assertEquals((0 until OWN_KEPT_MAX).map { "says $it" }, kept)
    // An event that comes after the turn was taken is kept again.
    c.notified(chunk("after"))
    assertEquals(listOf("says after"), first(turn, 1).map(::word))
  }

  @Test
  fun `an own turn that no caller takes keeps the ids of a limited number of tool calls`() = connected { c ->
    for (i in 0 until OWN_KEPT_MAX + 50) c.notified(SessionUpdate.ToolCall(ToolCallId("call-$i"), "Read"))
    assertEquals(OWN_KEPT_MAX, c.announcedCallCount)
    assertEquals(OWN_KEPT_MAX, c.openCallCount)
  }

  @Test
  fun `Codex on 6e697482b846 - an own turn that no caller took before the close is given after it, with what it has`() = connected { c ->
    c.notified(chunk("a"))
    c.close()
    // No turn opens after the close.
    c.notified(chunk("b"))
    val turn = taken(c)
    assertEquals("closed", turn.endedBy)
    // The events complete with no end event.
    assertEquals(listOf("says a"), withTimeout(10_000) { turn.events.toList() }.map(::word))
    assertNull(c.takeOwnTurn())
    // The signal that came before the close is the last one.
    assertEquals(listOf(Unit), withTimeout(10_000) { c.ownTurnSignals.toList() })
  }

  private val options = listOf(
    PermissionOption(PermissionOptionId("allow"), "Allow", PermissionOptionKind.ALLOW_ONCE),
    PermissionOption(PermissionOptionId("reject"), "Reject", PermissionOptionKind.REJECT_ONCE),
  )

  /** Takes each own turn of [c] as it opens and puts its events in one list, in the order in which they come. */
  private fun kotlinx.coroutines.CoroutineScope.ownEvents(c: AcpAgentConnection): CopyOnWriteArrayList<AgentEvent> {
    val events = CopyOnWriteArrayList<AgentEvent>()
    launch {
      c.ownTurnSignals.collect {
        while (true) {
          val turn = c.takeOwnTurn() ?: break
          launch { turn.events.collect { events += it } }
        }
      }
    }
    return events
  }

  private suspend fun <T : AgentEvent> await(events: List<AgentEvent>, sort: Class<T>, wanted: (T) -> Boolean = { true }): T = withTimeout(10_000) {
    var found: T?
    do {
      found = events.filterIsInstance(sort).firstOrNull(wanted)
      if (found == null) delay(10)
    } while (found == null)
    found
  }

  @Test
  fun `a request for permission that comes with no prompt opens an own turn and is asked`() = connected { c ->
    val response = async { c.askPermission(SessionUpdate.ToolCallUpdate(ToolCallId("x1"), title = "Run make"), options) }
    withTimeout(10_000) { c.ownTurnSignals.first() }
    val asked = first(taken(c), 1).single() as AgentEvent.PermissionAsked
    assertEquals("Run make", asked.title)
    assertEquals("x1", asked.toolCallId)
    assertTrue(c.deliverPermission(asked.requestId, "allow"))
    assertEquals(RequestPermissionOutcome.Selected(PermissionOptionId("allow")), withTimeout(10_000) { response.await() }.outcome)
  }

  @Test
  fun `the request of the trial stands after its tool call, with the title and the command`() = connected { c ->
    for (update in trial().subList(1, 4)) c.notified(update)
    val turn = taken(c)
    val request = SessionUpdate.ToolCallUpdate(
      wake, title = "echo woke > woke.txt", kind = ToolKind.EXECUTE, status = ToolCallStatus.PENDING,
      rawInput = buildJsonObject { put("command", "echo woke > woke.txt"); put("description", "Write a marker file") },
    )
    val response = async { c.askPermission(request, options) }
    val events = first(turn, 4)
    assertEquals(listOf("call toolu_wake Terminal", "update toolu_wake echo woke > woke.txt", "update toolu_wake Write a marker file", "PermissionAsked"), events.map(::word))
    val asked = events.last() as AgentEvent.PermissionAsked
    assertEquals(listOf("echo woke > woke.txt", "echo woke > woke.txt", "execute"), listOf(asked.title, asked.command, asked.toolKind))
    assertNull(c.takeOwnTurn())
    assertTrue(c.deliverPermission(asked.requestId, "reject"))
    assertEquals(RequestPermissionOutcome.Selected(PermissionOptionId("reject")), withTimeout(10_000) { response.await() }.outcome)
  }

  @Test
  fun `a request that comes before its tool call opens the own turn, and is shown after the call`() = connected { c ->
    val response = async { c.askPermission(SessionUpdate.ToolCallUpdate(ToolCallId("x2"), title = "Run make"), options) }
    withTimeout(10_000) { c.ownTurnSignals.first() }
    val turn = taken(c)
    delay(200)
    c.notified(SessionUpdate.ToolCall(ToolCallId("x2"), "Run make", ToolKind.EXECUTE, ToolCallStatus.PENDING))
    val events = first(turn, 2)
    assertEquals(listOf("call x2 Run make", "PermissionAsked"), events.map(::word))
    assertNull(c.takeOwnTurn())
    c.deliverPermission((events.last() as AgentEvent.PermissionAsked).requestId, null)
    assertEquals(RequestPermissionOutcome.Cancelled, withTimeout(10_000) { response.await() }.outcome)
  }

  @Test
  fun `a question that comes with no prompt opens an own turn, and the answer reaches the agent`() = connected { c ->
    val form = ElicitationMode.Form(ElicitationSchema(
      properties = mapOf("colour" to ElicitationPropertySchema.StringProperty(title = "Colour", oneOf = listOf(EnumOption("red", "Red"), EnumOption("blue", "Blue")))),
    ))
    val response = async { c.elicit(CreateElicitationRequest(ElicitationScope.Session(SessionId("s")), form, "Which colour?")) }
    withTimeout(10_000) { c.ownTurnSignals.first() }
    val asked = first(taken(c), 1).single() as AgentEvent.QuestionAsked
    assertEquals("Which colour?", asked.message)
    assertTrue(c.deliverQuestion(asked.requestId, mapOf("colour" to listOf("blue"))))
    assertEquals(ElicitationAction.Accept(mapOf("colour" to ElicitationContentValue.StringValue("blue"))), withTimeout(10_000) { response.await() }.action)
  }

  @Test
  fun `the Replay agent asks with no prompt - allowed, the call ends well`() = connected { c ->
    val own = ownEvents(c)
    assertEquals(AgentEvent.TurnEnded("end_turn"), c.prompt("wake-ask").toList().last())
    val asked = await(own, AgentEvent.PermissionAsked::class.java)
    assertEquals(listOf("wake-1", "echo woke > woke.txt", "echo woke > woke.txt"), listOf(asked.toolCallId, asked.title, asked.command))
    assertTrue(own.indexOfFirst { it is AgentEvent.ToolCallStarted } in 0 until own.indexOf(asked))
    assertTrue(c.deliverPermission(asked.requestId, "allow"))
    await(own, AgentEvent.MessageChunk::class.java) { it.text == "ended" }
    assertEquals(ToolStatus.DONE, own.filterIsInstance<AgentEvent.ToolCallUpdated>().last().status)
  }

  @Test
  fun `the Replay agent asks with no prompt - refused, the call fails and the agent says so`() = connected { c ->
    val own = ownEvents(c)
    c.prompt("wake-ask").toList()
    val asked = await(own, AgentEvent.PermissionAsked::class.java)
    assertTrue(c.deliverPermission(asked.requestId, "reject"))
    await(own, AgentEvent.MessageChunk::class.java) { it.text == "not run" }
    assertEquals(ToolStatus.FAILED, own.filterIsInstance<AgentEvent.ToolCallUpdated>().last().status)
  }

  @Test
  fun `a request that comes after the close is cancelled, and opens no own turn`() = connected { c ->
    c.close()
    val response = withTimeout(10_000) { c.askPermission(SessionUpdate.ToolCallUpdate(ToolCallId("x3"), title = "Run make"), options) }
    assertEquals(RequestPermissionOutcome.Cancelled, response.outcome)
    val form = ElicitationMode.Form(ElicitationSchema(properties = mapOf("colour" to ElicitationPropertySchema.StringProperty(title = "Colour"))))
    val answer = withTimeout(10_000) { c.elicit(CreateElicitationRequest(ElicitationScope.Session(SessionId("s")), form, "Which colour?")) }
    assertEquals(ElicitationAction.Cancel, answer.action)
    assertNull(c.takeOwnTurn())
  }

  @Test
  fun `the end of an own turn gives the end event, completes the events, and says why`() = connected { c ->
    c.notified(chunk("a"))
    val turn = taken(c)
    turn.end()
    assertEquals(listOf(AgentEvent.MessageChunk("a"), AgentEvent.TurnEnded("end_turn")), withTimeout(10_000) { turn.events.toList() })
    assertEquals("record", turn.endedBy)
    // A second end changes nothing.
    turn.end("quiet")
    assertEquals("record", turn.endedBy)
    assertEquals(emptyList<AgentEvent>(), withTimeout(10_000) { turn.events.toList() })
  }

  @Test
  fun `an update that comes after the end opens the next own turn, and the end of the first turn does not end it`() = connected { c ->
    c.notified(chunk("a"))
    val first = taken(c)
    first.end()
    c.notified(chunk("b"))
    val second = taken(c)
    first.end()
    c.notified(chunk("c"))
    assertNull(second.endedBy)
    assertEquals(listOf("says b", "says c"), first(second, 2).map(::word))
    assertEquals(listOf("says a", "TurnEnded"), withTimeout(10_000) { first.events.toList() }.map(::word))
  }

  @Test
  fun `a request that waits when its own turn ends is cancelled`() = connected { c ->
    val response = async { c.askPermission(SessionUpdate.ToolCallUpdate(ToolCallId("x1"), title = "Run make"), options) }
    withTimeout(10_000) { c.ownTurnSignals.first() }
    val turn = taken(c)
    val asked = first(turn, 1).single() as AgentEvent.PermissionAsked
    turn.end()
    assertEquals(RequestPermissionOutcome.Cancelled, withTimeout(10_000) { response.await() }.outcome)
    assertFalse(c.deliverPermission(asked.requestId, "allow"))
  }

  @Test
  fun `a prompt that starts ends the open own turn, and no event is in both streams`() = connected { c ->
    c.notified(chunk("a"))
    c.notified(chunk("b"))
    val turn = taken(c)
    val prompt = c.prompt("count").toList()
    assertEquals("prompt", turn.endedBy)
    assertEquals(listOf("says a", "says b", "TurnEnded"), withTimeout(10_000) { turn.events.toList() }.map(::word))
    assertEquals(listOf("says 1"), prompt.filterIsInstance<AgentEvent.MessageChunk>().map(::word))
    assertEquals(AgentEvent.TurnEnded("end_turn"), prompt.last())
    assertNull(c.takeOwnTurn())
  }

  @Test
  fun `a request of an own turn that a prompt took over is still answered in the prompt`() = connected { c ->
    val response = async { c.askPermission(SessionUpdate.ToolCallUpdate(ToolCallId("x1"), title = "Run make"), options) }
    withTimeout(10_000) { c.ownTurnSignals.first() }
    val turn = taken(c)
    val asked = first(turn, 1).single() as AgentEvent.PermissionAsked
    val events = CopyOnWriteArrayList<AgentEvent>()
    val prompt = async { c.prompt("question").collect { events += it } }
    val question = await(events, AgentEvent.QuestionAsked::class.java)
    assertEquals("prompt", turn.endedBy)
    assertFalse(response.isCompleted)
    assertTrue(c.deliverPermission(asked.requestId, "allow"))
    assertEquals(RequestPermissionOutcome.Selected(PermissionOptionId("allow")), withTimeout(10_000) { response.await() }.outcome)
    c.answerQuestion(question.requestId, null)
    prompt.await()
  }

  @Test
  fun `a request of an own turn that a prompt took over is cancelled when the prompt ends with no answer`() = connected { c ->
    val response = async { c.askPermission(SessionUpdate.ToolCallUpdate(ToolCallId("x1"), title = "Run make"), options) }
    withTimeout(10_000) { c.ownTurnSignals.first() }
    first(taken(c), 1)
    c.prompt("count").toList()
    assertEquals(RequestPermissionOutcome.Cancelled, withTimeout(10_000) { response.await() }.outcome)
  }

  @Test
  fun `chunks that come while a prompt starts are each in one stream, and each stream is in order`() = connected { c ->
    // The events of each own turn, in the order in which the turns opened.
    val turns = CopyOnWriteArrayList<CopyOnWriteArrayList<AgentEvent>>()
    val taking = launch {
      c.ownTurnSignals.collect {
        while (true) {
          val turn = c.takeOwnTurn() ?: break
          val events = CopyOnWriteArrayList<AgentEvent>().also { turns += it }
          launch { turn.events.collect { events += it } }
        }
      }
    }
    for (round in 0 until 50) {
      val sending = launch(kotlinx.coroutines.Dispatchers.Default) {
        for (i in 0 until 20) {
          c.notified(chunk("$round:$i"))
          if (i % 5 == 0) kotlinx.coroutines.yield()
        }
      }
      val prompt = c.prompt("count").toList()
      sending.join()
      fun numbers(events: List<AgentEvent>) = events.filterIsInstance<AgentEvent.MessageChunk>().filter { it.text.startsWith("$round:") }.map { it.text.substringAfter(':').toInt() }
      val inPrompt = numbers(prompt)
      val inOwn = withTimeout(10_000) {
        var found: List<List<Int>>
        do {
          found = turns.map { numbers(it) }.filter { it.isNotEmpty() }
          if (inPrompt.size + found.sumOf { it.size } < 20) delay(5)
        } while (inPrompt.size + found.sumOf { it.size } < 20)
        found
      }
      assertEquals((0 until 20).toList(), (inPrompt + inOwn.flatten()).sorted(), "round $round")
      assertEquals(inPrompt.sorted(), inPrompt, "round $round, the prompt")
      for (own in inOwn) assertEquals(own.sorted(), own, "round $round, an own turn")
    }
    taking.cancel()
  }

  @Test
  fun `the close of the connection completes the events of an open own turn with no end event`() = connected { c ->
    c.notified(chunk("a"))
    val turn = taken(c)
    c.close()
    assertEquals(listOf<AgentEvent>(AgentEvent.MessageChunk("a")), withTimeout(10_000) { turn.events.toList() })
    assertEquals("closed", turn.endedBy)
    // The end of a turn that the close ended changes nothing.
    turn.end()
    assertEquals("closed", turn.endedBy)
  }

  @Test
  fun `a request whose prompt was cut off is answered as cancelled, with no exception to the agent`() = connected { c ->
    val events = CopyOnWriteArrayList<AgentEvent>()
    val prompt = launch { c.prompt("question").collect { events += it } }
    await(events, AgentEvent.QuestionAsked::class.java)
    // The request waits for its tool call, with the sink of the prompt in its hand.
    val response = async { runCatching { c.askPermission(SessionUpdate.ToolCallUpdate(ToolCallId("never-announced"), title = "Run make"), options) } }
    delay(200)
    prompt.cancelAndJoin()
    val result = withTimeout(10_000) { response.await() }
    assertEquals(RequestPermissionOutcome.Cancelled, result.getOrThrow().outcome)
  }

  @Test
  fun `a request that comes after the close does not reach a prompt that is still open`() = agentTest { background ->
    val c = ReplayAgent.connect(background) as AcpAgentConnection
    c.start(Path.of("/tmp"))
    val events = CopyOnWriteArrayList<AgentEvent>()
    val prompt = launch { c.prompt("question").collect { events += it } }
    await(events, AgentEvent.QuestionAsked::class.java)
    c.notified(SessionUpdate.ToolCall(ToolCallId("x1"), "Run make"))
    c.close()
    val response = withTimeout(10_000) { c.askPermission(SessionUpdate.ToolCallUpdate(ToolCallId("x1"), title = "Run make"), options) }
    assertEquals(RequestPermissionOutcome.Cancelled, response.outcome)
    withTimeout(10_000) { prompt.join() }
    assertEquals(emptyList<AgentEvent>(), events.filterIsInstance<AgentEvent.PermissionAsked>())
  }

  @Test
  fun `work and a request that come after the result of a prompt wait in an own turn until the prompt is read to its end`() = connected { c ->
    val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
    val events = CopyOnWriteArrayList<AgentEvent>()
    // The reader stops at the first event, as a session that writes a slow item.
    val prompt = async { c.prompt("count").collect { events += it; gate.await() } }
    withTimeout(10_000) { while (!c.promptResulted) delay(5) }
    c.notified(chunk("late"))
    c.notified(SessionUpdate.ToolCall(ToolCallId("late-1"), "Run make", ToolKind.EXECUTE, ToolCallStatus.PENDING))
    val response = async { c.askPermission(SessionUpdate.ToolCallUpdate(ToolCallId("late-1"), title = "Run make"), options) }
    // A reader that takes own turns before each event of the prompt, as the session does, finds none.
    assertNull(withTimeoutOrNull(300) { c.ownTurnSignals.first() })
    assertNull(c.takeOwnTurn())
    gate.complete(Unit)
    prompt.await()
    assertEquals(AgentEvent.TurnEnded("end_turn"), events.last())
    assertEquals(emptyList<AgentEvent>(), events.filter { it is AgentEvent.PermissionAsked || it is AgentEvent.ToolCallStarted || it == AgentEvent.MessageChunk("late") })
    withTimeout(10_000) { c.ownTurnSignals.first() }
    val turn = taken(c)
    val own = first(turn, 3)
    assertEquals(listOf("says late", "call late-1 Run make", "PermissionAsked"), own.map(::word))
    assertNull(turn.endedBy)
    assertFalse(response.isCompleted)
    assertTrue(c.deliverPermission((own.last() as AgentEvent.PermissionAsked).requestId, "allow"))
    assertEquals(RequestPermissionOutcome.Selected(PermissionOptionId("allow")), withTimeout(10_000) { response.await() }.outcome)
  }

  @Test
  fun `a request that waits for its tool call when a prompt takes its own turn over is shown in the prompt`() = connected { c ->
    val response = async { c.askPermission(SessionUpdate.ToolCallUpdate(ToolCallId("never-announced"), title = "Run make"), options) }
    withTimeout(10_000) { c.ownTurnSignals.first() }
    val turn = taken(c)
    val events = CopyOnWriteArrayList<AgentEvent>()
    val prompt = async { c.prompt("question").collect { events += it } }
    val question = await(events, AgentEvent.QuestionAsked::class.java)
    assertEquals("prompt", turn.endedBy)
    // The wait for the tool call ends after 2 s. Then the request goes where the user can see it.
    val asked = await(events, AgentEvent.PermissionAsked::class.java)
    assertEquals(listOf("TurnEnded"), withTimeout(10_000) { turn.events.toList() }.map(::word))
    assertTrue(c.deliverPermission(asked.requestId, "allow"))
    assertEquals(RequestPermissionOutcome.Selected(PermissionOptionId("allow")), withTimeout(10_000) { response.await() }.outcome)
    c.answerQuestion(question.requestId, null)
    prompt.await()
  }

  @Test
  fun `two hundred updates that the library hands over before the result of a prompt all reach the prompt, in order`() = connected { c ->
    val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
    val events = CopyOnWriteArrayList<AgentEvent>()
    val prompt = async { c.prompt("question").collect { events += it; gate.await() } }
    delay(300)
    assertFalse(c.promptResulted)
    for (i in 0 until 200) c.notified(chunk("early-$i"))
    assertNull(c.takeOwnTurn())
    gate.complete(Unit)
    val question = await(events, AgentEvent.QuestionAsked::class.java)
    c.answerQuestion(question.requestId, null)
    prompt.await()
    assertEquals((0 until 200).map { "early-$it" }, events.filterIsInstance<AgentEvent.MessageChunk>().map { it.text }.filter { it.startsWith("early-") })
    assertNull(c.takeOwnTurn())
  }

  /** Waits until [turn] has ended, and gives the time that took in milliseconds. */
  private suspend fun ended(turn: OwnTurn, withinMs: Long = 5_000): Long {
    val from = System.nanoTime()
    withTimeout(withinMs) { while (turn.endedBy == null) delay(5) }
    return (System.nanoTime() - from) / 1_000_000
  }

  @Test
  fun `quiet ends an own turn, not before its time`() = connected { c ->
    c.ownQuietMs = 150
    c.notified(chunk("a"))
    val turn = taken(c)
    val took = ended(turn, 2_000)
    assertEquals("quiet", turn.endedBy)
    assertTrue(took >= 140, "ended after $took ms")
    assertEquals(listOf(AgentEvent.MessageChunk("a"), AgentEvent.TurnEnded("end_turn")), withTimeout(10_000) { turn.events.toList() })
  }

  @Test
  fun `a tool call with no end keeps an own turn open, and quiet ends the turn after the end of the call`() = connected { c ->
    c.ownQuietMs = 150
    c.notified(SessionUpdate.ToolCall(ToolCallId("x1"), "Run make", ToolKind.EXECUTE, ToolCallStatus.PENDING))
    val turn = taken(c)
    delay(600)
    assertNull(turn.endedBy)
    c.notified(SessionUpdate.ToolCallUpdate(ToolCallId("x1"), status = ToolCallStatus.COMPLETED))
    val took = ended(turn, 2_000)
    assertEquals("quiet", turn.endedBy)
    assertTrue(took >= 140, "ended $took ms after the end of the call")
  }

  @Test
  fun `a tool call that failed is a call with an end`() = connected { c ->
    c.ownQuietMs = 150
    c.notified(SessionUpdate.ToolCall(ToolCallId("x1"), "Run make", ToolKind.EXECUTE, ToolCallStatus.PENDING))
    c.notified(SessionUpdate.ToolCallUpdate(ToolCallId("x1"), status = ToolCallStatus.FAILED))
    val turn = taken(c)
    ended(turn, 2_000)
    assertEquals("quiet", turn.endedBy)
  }

  @Test
  fun `a request that waits keeps an own turn open, and quiet ends the turn after the answer`() = connected { c ->
    c.ownQuietMs = 150
    val response = async { c.askPermission(SessionUpdate.ToolCallUpdate(ToolCallId("x1"), title = "Run make"), options) }
    withTimeout(10_000) { c.ownTurnSignals.first() }
    val turn = taken(c)
    // The request waits 2 s for its tool call, then it is shown.
    val asked = first(turn, 1).single() as AgentEvent.PermissionAsked
    delay(600)
    assertNull(turn.endedBy)
    assertTrue(c.deliverPermission(asked.requestId, "allow"))
    assertEquals(RequestPermissionOutcome.Selected(PermissionOptionId("allow")), withTimeout(10_000) { response.await() }.outcome)
    val took = ended(turn, 2_000)
    assertEquals("quiet", turn.endedBy)
    assertTrue(took >= 140, "ended $took ms after the answer")
  }

  @Test
  fun `a question that waits keeps an own turn open`() = connected { c ->
    c.ownQuietMs = 150
    val form = ElicitationMode.Form(ElicitationSchema(properties = mapOf("colour" to ElicitationPropertySchema.StringProperty(title = "Colour"))))
    val response = async { c.elicit(CreateElicitationRequest(ElicitationScope.Session(SessionId("s")), form, "Which colour?")) }
    withTimeout(10_000) { c.ownTurnSignals.first() }
    val turn = taken(c)
    val asked = first(turn, 1).single() as AgentEvent.QuestionAsked
    delay(600)
    assertNull(turn.endedBy)
    assertTrue(c.deliverQuestion(asked.requestId, null))
    withTimeout(10_000) { response.await() }
    ended(turn, 2_000)
    assertEquals("quiet", turn.endedBy)
  }

  @Test
  fun `each update restarts the time of quiet, a usage update and a mode update too`() = connected { c ->
    c.ownQuietMs = 600
    c.notified(chunk("a"))
    val turn = taken(c)
    val updates = listOf(chunk("b"), SessionUpdate.UsageUpdate(1, 2), SessionUpdate.CurrentModeUpdate(SessionModeId("edits")), chunk("c"), SessionUpdate.UsageUpdate(2, 2), chunk("d"))
    for (update in updates) {
      delay(150)
      c.notified(update)
      assertNull(turn.endedBy)
    }
    ended(turn, 2_000)
    assertEquals("quiet", turn.endedBy)
  }

  @Test
  fun `the close of the connection stops the timer of an own turn`() = connected { c ->
    c.ownQuietMs = 150
    c.notified(SessionUpdate.ToolCall(ToolCallId("x1"), "Run make", ToolKind.EXECUTE, ToolCallStatus.PENDING))
    val turn = taken(c)
    val timer: kotlinx.coroutines.Job = c.ownTurnTimer() ?: fail("no timer")
    assertTrue(timer.isActive)
    c.close()
    withTimeout(10_000) { timer.join() }
    assertFalse(timer.isActive)
    assertEquals("closed", turn.endedBy)
    assertNull(c.ownTurnTimer())
  }

  @Test
  fun `the end of an own turn stops its timer`() = connected { c ->
    c.notified(chunk("a"))
    val turn = taken(c)
    val timer: kotlinx.coroutines.Job = c.ownTurnTimer() ?: fail("no timer")
    turn.end()
    withTimeout(10_000) { timer.join() }
    assertFalse(timer.isActive)
  }

  @Test
  fun `Stop cancels the request of an own turn of the Replay agent, and the turn ends as stopped`() = connected { c ->
    c.ownStopQuietMs = 150
    c.ownStopLimitMs = 600
    c.prompt("wake-ask").toList()
    withTimeout(10_000) { c.ownTurnSignals.first() }
    val turn = taken(c)
    val events = CopyOnWriteArrayList<AgentEvent>()
    val reading = launch { turn.events.collect { events += it } }
    val asked = await(events, AgentEvent.PermissionAsked::class.java)
    c.cancel()
    assertFalse(c.deliverPermission(asked.requestId, "allow"))
    withTimeout(5_000) { reading.join() }
    assertEquals(AgentEvent.TurnEnded("cancelled"), events.last())
    assertEquals("stop", turn.endedBy)
  }

  @Test
  fun `Stop ends an own turn that has a tool call with no end, after its time of quiet`() = connected { c ->
    c.ownStopQuietMs = 150
    c.ownStopLimitMs = 600
    c.notified(SessionUpdate.ToolCall(ToolCallId("x1"), "Run make", ToolKind.EXECUTE, ToolCallStatus.PENDING))
    val turn = taken(c)
    delay(100)
    c.cancel()
    val took = ended(turn, 2_000)
    assertEquals("stop", turn.endedBy)
    assertTrue(took in 140..500, "ended $took ms after the Stop")
    assertEquals(AgentEvent.TurnEnded("cancelled"), withTimeout(10_000) { turn.events.toList() }.last())
    assertNull(c.ownTurnTimer())
  }

  @Test
  fun `an agent that goes on after Stop is given up at the limit, and the turn says so`() = connected { c ->
    c.ownStopQuietMs = 150
    c.ownStopLimitMs = 600
    c.notified(chunk("a"))
    val turn = taken(c)
    c.cancel()
    val talking = launch {
      while (true) {
        delay(50)
        c.notified(chunk("more"))
      }
    }
    val took = ended(turn, 3_000)
    talking.cancel()
    assertEquals("stop", turn.endedBy)
    assertTrue(took in 550..1_500, "ended $took ms after the Stop")
    assertEquals(AgentEvent.Failed(OWN_NOT_STOPPED), withTimeout(10_000) { turn.events.toList() }.last())
    assertEquals("The agent did not stop. j3 closed its session.", OWN_NOT_STOPPED)
  }

  @Test
  fun `Stop with no own turn and no prompt opens no turn, and the next prompt runs`() = connected { c ->
    c.cancel()
    assertNull(c.takeOwnTurn())
    assertNull(c.ownTurnTimer())
    assertEquals(AgentEvent.TurnEnded("end_turn"), c.prompt("count").toList().last())
  }

  @Test
  fun `an own turn that opened after the result of a prompt and ended before the prompt was read is still given`() = connected { c ->
    c.ownQuietMs = 100
    val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
    val prompt = async { c.prompt("count").collect { gate.await() } }
    withTimeout(10_000) { while (!c.promptResulted) delay(5) }
    c.notified(chunk("late"))
    delay(500)
    assertNull(c.takeOwnTurn())
    gate.complete(Unit)
    prompt.await()
    withTimeout(10_000) { c.ownTurnSignals.first() }
    val turn = taken(c)
    assertEquals("quiet", turn.endedBy)
    assertEquals(listOf("says late", "TurnEnded"), withTimeout(10_000) { turn.events.toList() }.map(::word))
    assertNull(c.takeOwnTurn())
  }

  @Test
  fun `Codex on 6e697482b846 - an own turn that waits for the end of a prompt is given after the close`() = connected { c ->
    val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
    val prompt = launch { c.prompt("count").collect { gate.await() } }
    withTimeout(10_000) { while (!c.promptResulted) delay(5) }
    c.notified(chunk("late"))
    assertNull(c.takeOwnTurn())
    c.close()
    val turn = taken(c)
    assertEquals(listOf("says late"), withTimeout(10_000) { turn.events.toList() }.map(::word))
    assertNull(c.takeOwnTurn())
    prompt.cancelAndJoin()
  }

  @Test
  fun `final review - an own turn says whether a prompt started after it opened`() = connected { c ->
    c.notified(chunk("early"))
    val early = taken(c)
    assertFalse(early.beforePrompt)
    // The turn ends by itself. No prompt took it over.
    early.end("record")
    assertFalse(early.beforePrompt)
    val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
    val prompt = launch { c.prompt("count").collect { gate.await() } }
    withTimeout(10_000) { while (!c.promptResulted) delay(5) }
    assertTrue(early.beforePrompt)
    assertEquals("record", early.endedBy)
    // A turn that opens after the result of the prompt stands after it.
    c.notified(chunk("late"))
    gate.complete(Unit)
    prompt.join()
    val late = taken(c)
    assertFalse(late.beforePrompt)
    // The next prompt starts after both.
    c.prompt("count").toList()
    assertTrue(late.beforePrompt)
    assertTrue(early.beforePrompt)
  }

  @Test
  fun `the end of a tool call counts also when the turn drops its event`() = connected { c ->
    c.notified(SessionUpdate.ToolCall(ToolCallId("x1"), "Run make", ToolKind.EXECUTE, ToolCallStatus.PENDING))
    for (i in 0 until OWN_KEPT_MAX) c.notified(chunk("a"))
    assertEquals(1, c.openCallCount)
    c.notified(SessionUpdate.ToolCallUpdate(ToolCallId("x1"), status = ToolCallStatus.COMPLETED))
    assertEquals(0, c.openCallCount)
  }

  @Test
  fun `a tool call that an update with a status brings in is a call with no end, until its end comes`() = connected { c ->
    c.notified(SessionUpdate.ToolCallUpdate(ToolCallId("fresh-1"), status = ToolCallStatus.IN_PROGRESS))
    taken(c)
    assertEquals(1, c.openCallCount)
    c.notified(SessionUpdate.ToolCallUpdate(ToolCallId("fresh-1"), status = ToolCallStatus.COMPLETED))
    assertEquals(0, c.openCallCount)
  }

  @Test
  fun `an update of a call of an earlier turn does not keep an own turn open`() = connected { c ->
    c.prompt("showcase").collect { if (it is AgentEvent.PermissionAsked) c.answerPermission(it.requestId, "allow") }
    c.notified(chunk("a"))
    c.notified(SessionUpdate.ToolCallUpdate(ToolCallId("read-1"), status = ToolCallStatus.IN_PROGRESS))
    assertEquals(0, c.openCallCount)
  }

  @Test
  fun `an update that gives no event restarts the time of quiet too`() = connected { c ->
    c.ownQuietMs = 600
    c.notified(chunk("a"))
    val turn = taken(c)
    for (i in 0 until 6) {
      delay(200)
      c.notified(if (i % 2 == 0) SessionUpdate.SessionInfoUpdate(title = "A title") else SessionUpdate.AgentMessageChunk(ContentBlock.Image(data = "AAAA", mimeType = "image/png")))
      assertNull(turn.endedBy, "after update $i")
    }
    ended(turn, 3_000)
    assertEquals("quiet", turn.endedBy)
  }

  @Test
  fun `a request of an own turn that a prompt took over waits until the prompt is read to its end`() = connected { c ->
    val response = async { c.askPermission(SessionUpdate.ToolCallUpdate(ToolCallId("x1"), title = "Run make"), options) }
    withTimeout(10_000) { c.ownTurnSignals.first() }
    val asked = first(taken(c), 1).single() as AgentEvent.PermissionAsked
    val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
    val prompt = async { c.prompt("count").collect { gate.await() } }
    withTimeout(10_000) { while (!c.promptResulted) delay(5) }
    delay(300)
    // The reader has not read the prompt to its end: the user can still answer.
    assertFalse(response.isCompleted)
    assertTrue(c.deliverPermission(asked.requestId, "allow"))
    assertEquals(RequestPermissionOutcome.Selected(PermissionOptionId("allow")), withTimeout(10_000) { response.await() }.outcome)
    gate.complete(Unit)
    prompt.await()
  }

  @Test
  fun `after a Stop a request of the next prompt and a request of the next own turn reach the user`() = connected { c ->
    c.ownStopQuietMs = 100
    c.notified(chunk("a"))
    val stopped = taken(c)
    c.cancel()
    ended(stopped, 2_000)
    // The next own turn.
    val response = async { c.askPermission(SessionUpdate.ToolCallUpdate(ToolCallId("x1"), title = "Run make"), options) }
    withTimeout(10_000) { while (c.ownTurnTimer() == null) delay(5) }
    val asked = first(taken(c), 1).single() as AgentEvent.PermissionAsked
    assertTrue(c.deliverPermission(asked.requestId, "allow"))
    assertEquals(RequestPermissionOutcome.Selected(PermissionOptionId("allow")), withTimeout(10_000) { response.await() }.outcome)
    // One more Stop, for the own turn that is open. The prompt that follows is not stopped.
    c.cancel()
    val events = CopyOnWriteArrayList<AgentEvent>()
    val prompt = async { c.prompt("showcase").collect { events += it } }
    val inPrompt = await(events, AgentEvent.PermissionAsked::class.java)
    assertTrue(c.deliverPermission(inPrompt.requestId, "allow"))
    prompt.await()
    assertEquals(AgentEvent.TurnEnded("end_turn"), events.last())
  }

  @Test
  fun `a Stop cancels the requests of the open own turn`() = connected { c ->
    val response = async { c.askPermission(SessionUpdate.ToolCallUpdate(ToolCallId("x1"), title = "Run make"), options) }
    withTimeout(10_000) { c.ownTurnSignals.first() }
    val asked = first(taken(c), 1).single() as AgentEvent.PermissionAsked
    c.cancel()
    assertEquals(RequestPermissionOutcome.Cancelled, withTimeout(10_000) { response.await() }.outcome)
    assertFalse(c.deliverPermission(asked.requestId, "allow"))
  }
  /** The `_meta` of the last message of a turn in `wake-auto.jsonl`: line 38 (an own turn) and line 27 (a turn of a prompt). */
  private fun marked(kind: String) = Json.parseToJsonElement("""{"_claude/origin":{"kind":"$kind","producer":"session-task","runId":"r1"},"_claude/model":"a-model"}""")

  @Test
  fun `the mark of the end of a turn is an object under the name of its origin`() {
    assertTrue(turnEndMark(marked("task-notification")))
    assertTrue(turnEndMark(Json.parseToJsonElement("""{"_claude/origin":{"kind":"human"},"_claude/model":"a-model"}""")))
    // Line 36 of the trial: a usage update inside the turn.
    assertFalse(turnEndMark(model()))
    assertFalse(turnEndMark(null))
    assertFalse(turnEndMark(Json.parseToJsonElement("""{"_claude/origin":"x"}""")))
    assertFalse(turnEndMark(JsonPrimitive("_claude/origin")))
  }

  @Test
  fun `the marked usage update ends the own turn of the trial, after its usage`() = connected { c ->
    for (update in trial().dropLast(1)) c.notified(update)
    val timer = c.ownTurnTimer() ?: fail("no timer")
    c.notified(trial().last())
    val turn = taken(c)
    val events = withTimeout(10_000) { turn.events.toList() }
    assertEquals("mark", turn.endedBy)
    // The timer of the turn ended with it.
    withTimeout(10_000) { timer.join() }
    assertEquals(listOf("says ended", "usage 36668", "TurnEnded"), events.takeLast(3).map(::word))
    assertEquals(AgentEvent.TurnEnded("end_turn"), events.last())
    assertEquals(10, events.size)
    assertNull(c.ownTurnTimer())
  }

  @Test
  fun `a marked usage update with no own turn opens none`() = connected { c ->
    c.notified(trial().last())
    assertNull(c.takeOwnTurn())
    assertNull(withTimeoutOrNull(200) { c.ownTurnSignals.first() })
  }

  @Test
  fun `an update after the mark opens the next own turn`() = connected { c ->
    for (update in trial()) c.notified(update)
    val first = taken(c)
    c.notified(chunk("more"))
    val second = taken(c)
    assertEquals("mark", first.endedBy)
    assertNull(second.endedBy)
    assertEquals(listOf("says more"), first(second, 1).map(::word))
  }

  @Test
  fun `a request that waits when the mark comes is cancelled, as at each end of an own turn`() = connected { c ->
    val response = async { c.askPermission(SessionUpdate.ToolCallUpdate(ToolCallId("x1"), title = "Run make"), options) }
    withTimeout(10_000) { c.ownTurnSignals.first() }
    val turn = taken(c)
    val asked = first(turn, 1).single() as AgentEvent.PermissionAsked
    c.notified(trial().last())
    assertEquals(RequestPermissionOutcome.Cancelled, withTimeout(10_000) { response.await() }.outcome)
    assertFalse(c.deliverPermission(asked.requestId, "allow"))
    assertEquals("mark", turn.endedBy)
  }

  // --- a step of a running background subagent (part 34, Task 18) -------------------------------------------------------

  private val launcher = ToolCallId("toolu_017WRH73WQT9h7ivi3wHfMwq")
  private val child = ToolCallId("toolu_01W2MqkYpUg36zRx53MuCigS")
  private val handback = ToolCallId("toolu_01EMa3Qsy1KJLKmi7uQppcb1")

  private fun agentTool() = buildJsonObject { put("claudeCode", buildJsonObject { put("toolName", "Agent") }) }

  /** The meta of a step of the subagent that the call [launcher] started, as `subagent.jsonl` line 28 has it. */
  private fun under(tool: String = "Bash", parent: String = launcher.value, response: Boolean = false) = Json.parseToJsonElement(
    """{"claudeCode":{${if (response) "\"toolResponse\":{\"stdout\":\"\",\"success\":true}," else ""}"toolName":"$tool","parentToolUseId":"$parent"}}""",
  )

  /** `subagent.jsonl` lines 15, 17, 19, 22 and 23: the call that starts the background subagent. The prompt and the receipt are of the test. */
  private fun launch(): List<SessionUpdate> = listOf(
    SessionUpdate.ToolCall(launcher, "Task", ToolKind.THINK, ToolCallStatus.PENDING, rawInput = buildJsonObject {}, _meta = agentTool()),
    SessionUpdate.ToolCallUpdate(launcher, title = "Wait and say ok", rawInput = buildJsonObject { put("description", "Wait and say ok") }, _meta = agentTool()),
    SessionUpdate.ToolCallUpdate(
      launcher, rawInput = buildJsonObject { put("description", "Wait and say ok"); put("prompt", "x"); put("run_in_background", true) },
      content = listOf(ToolCallContent.Content(ContentBlock.Text("x"))), _meta = agentTool(),
    ),
    SessionUpdate.ToolCallUpdate(launcher, _meta = Json.parseToJsonElement(
      """{"claudeCode":{"toolResponse":{"isAsync":true,"status":"async_launched","agentId":"a2c56e17aeb4150b0","outputFile":"/private/tmp/claude-501/p/s/tasks/a2c56e17aeb4150b0.output"},"toolName":"Agent"}}""",
    )),
    SessionUpdate.ToolCallUpdate(
      launcher, status = ToolCallStatus.COMPLETED,
      content = listOf(ToolCallContent.Content(ContentBlock.Text("Async agent launched successfully.\nagentId: a2c56e17aeb4150b0 (internal ID)"))), _meta = agentTool(),
    ),
  )

  /** `subagent.jsonl` lines 28, 29, 30, 31, 33 and 34: the steps of the subagent. */
  private fun steps(): List<SessionUpdate> = listOf(
    SessionUpdate.ToolCall(child, "sleep 12", ToolKind.EXECUTE, ToolCallStatus.PENDING, rawInput = buildJsonObject { put("command", "sleep 12") }, _meta = under()),
    SessionUpdate.ToolCallUpdate(child, _meta = under(response = true)),
    SessionUpdate.ToolCallUpdate(child, status = ToolCallStatus.COMPLETED, rawOutput = JsonPrimitive("(Bash completed with no output)"), _meta = under()),
    SessionUpdate.ToolCall(handback, "SubagentHandback", ToolKind.OTHER, ToolCallStatus.PENDING, rawInput = buildJsonObject {}, _meta = under("SubagentHandback")),
    SessionUpdate.ToolCallUpdate(handback, _meta = under("SubagentHandback", response = true)),
    SessionUpdate.ToolCallUpdate(handback, status = ToolCallStatus.COMPLETED, _meta = under("SubagentHandback")),
  )

  /** The agent starts the background subagent in an own turn, and that turn ends. The connection then knows the call. */
  private suspend fun launched(c: AcpAgentConnection) {
    for (update in launch()) c.notified(update)
    c.notified(SessionUpdate.UsageUpdate(1, 2, _meta = marked("human")))
    withTimeout(10_000) { c.ownTurnSignals.first() }
    val turn = taken(c)
    assertEquals("mark", turn.endedBy)
    withTimeout(10_000) { turn.events.toList() }
  }

  private suspend fun stepsOf(c: AcpAgentConnection, count: Int): List<AgentEvent> = withTimeout(10_000) { c.backgroundSteps.take(count).toList() }

  @Test
  fun `a step of a running background subagent that comes with no prompt opens no own turn, and is given as a step`() = connected { c ->
    launched(c)
    c.notified(steps().first())
    assertNull(withTimeoutOrNull(200) { c.ownTurnSignals.first() })
    assertNull(c.takeOwnTurn())
    val started = stepsOf(c, 1).single() as AgentEvent.ToolCallStarted
    assertEquals(child.value, started.id)
    assertEquals(launcher.value, started.parent)
    assertEquals("sleep 12", started.command)
  }

  @Test
  fun `the steps of the trial come out in the order of the wire`() = connected { c ->
    launched(c)
    for (update in steps()) c.notified(update)
    assertEquals(
      listOf(
        "call ${child.value} sleep 12", "update ${child.value} -", "update ${child.value} DONE",
        "call ${handback.value} SubagentHandback", "update ${handback.value} -", "update ${handback.value} DONE",
      ),
      stepsOf(c, 6).map(::word),
    )
    assertNull(c.takeOwnTurn())
    assertEquals(0, c.openCallCount)
  }

  @Test
  fun `the end of a step that started in the turn of a prompt still comes out after that prompt`() = connected { c ->
    val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
    val events = CopyOnWriteArrayList<AgentEvent>()
    val prompt = async { c.prompt("question").collect { events += it; gate.await() } }
    delay(300)
    assertFalse(c.promptResulted)
    // With a prompt open and no result: the start and the first step are events of the prompt.
    for (update in launch()) c.notified(update)
    c.notified(steps().first())
    assertNull(withTimeoutOrNull(200) { c.backgroundSteps.first() })
    gate.complete(Unit)
    val question = await(events, AgentEvent.QuestionAsked::class.java)
    c.answerQuestion(question.requestId, null)
    prompt.await()
    assertEquals(listOf(child.value), events.filterIsInstance<AgentEvent.ToolCallStarted>().filter { it.parent == launcher.value }.map { it.id })
    // Codex on 7d4493385cb6: the end does not name its parent. The prompt announced the step with its parent.
    c.notified(SessionUpdate.ToolCallUpdate(child, status = ToolCallStatus.IN_PROGRESS))
    val unnamed = stepsOf(c, 1).single() as AgentEvent.ToolCallUpdated
    assertEquals(child.value to launcher.value, unnamed.id to unnamed.parent)
    // The call of the step is one of an ended turn. Its end is not dropped.
    c.notified(steps()[2])
    assertEquals(listOf("update ${child.value} DONE"), stepsOf(c, 1).map(::word))
    assertNull(c.takeOwnTurn())
  }

  @Test
  fun `work that is no step of a running background subagent opens an own turn, as before`() = connected { c ->
    launched(c)
    val opening = listOf(
      SessionUpdate.ToolCall(ToolCallId("plain-1"), "Run make", ToolKind.EXECUTE, ToolCallStatus.PENDING),
      SessionUpdate.ToolCall(ToolCallId("other-1"), "Run make", ToolKind.EXECUTE, ToolCallStatus.PENDING, _meta = under(parent = "toolu_other")),
      chunk("ended"),
      SessionUpdate.AgentThoughtChunk(ContentBlock.Text("hm")),
      SessionUpdate.PlanUpdate(listOf(PlanEntry("One", PlanEntryPriority.MEDIUM, PlanEntryStatus.PENDING))),
    )
    for (update in opening) {
      c.notified(update)
      withTimeout(10_000) { c.ownTurnSignals.first() }
      val turn = taken(c)
      assertEquals(1, first(turn, 1).size, "$update")
      turn.end("record")
    }
    assertNull(withTimeoutOrNull(200) { c.backgroundSteps.first() })
  }

  @Test
  fun `a step of a background subagent is no event of an open own turn, keeps it not open, and does not restart its quiet time`() = connected { c ->
    launched(c)
    c.ownQuietMs = 150
    c.notified(chunk("a"))
    val turn = taken(c)
    val from = System.nanoTime()
    // A step each 50 ms, for longer than the quiet time. The first is a call with no end.
    c.notified(steps().first())
    assertEquals(0, c.openCallCount)
    repeat(8) {
      delay(50)
      c.notified(steps()[1])
    }
    val took = ended(turn, 2_000) + 0
    assertEquals("quiet", turn.endedBy)
    assertTrue((System.nanoTime() - from) / 1_000_000 < 400 + 150, "the own turn ended ${(System.nanoTime() - from) / 1_000_000} ms after its last event, $took")
    assertEquals(listOf("says a", "TurnEnded"), withTimeout(10_000) { turn.events.toList() }.map(::word))
    assertEquals(9, stepsOf(c, 9).size)
  }

  @Test
  fun `after the end of the subagent a step of it opens an own turn`() = connected { c ->
    launched(c)
    var until = 0L
    c.backgroundAgentEnded(launcher.value) { until = it }
    c.notified(steps().first())
    withTimeout(10_000) { c.ownTurnSignals.first() }
    // Codex on a7f111038770: a request of that step says its parent in an update, which stands after the end too.
    val response = async { c.askPermission(SessionUpdate.ToolCallUpdate(child, title = "sleep 12", _meta = under()), options) }
    val events = first(taken(c), 3)
    val started = events[0] as AgentEvent.ToolCallStarted
    assertEquals("call ${child.value} sleep 12", word(started))
    // The step stands after the end on the wire: the session tells it from a step that was sent before.
    assertTrue(until > 0 && started.wire > until, "$until ${started.wire}")
    val said = events[1] as AgentEvent.ToolCallUpdated
    assertEquals(launcher.value, said.parent)
    assertTrue(said.wire > started.wire, "${started.wire} ${said.wire}")
    assertTrue(c.deliverPermission((events[2] as AgentEvent.PermissionAsked).requestId, "allow"))
    withTimeout(10_000) { response.await() }
    assertNull(withTimeoutOrNull(200) { c.backgroundSteps.first() })
  }

  @Test
  fun `a request for permission of a step with no prompt opens an own turn and is asked`() = connected { c ->
    launched(c)
    c.notified(steps().first())
    assertNull(c.takeOwnTurn())
    val response = async { c.askPermission(SessionUpdate.ToolCallUpdate(child, title = "sleep 12", _meta = under()), options) }
    withTimeout(10_000) { c.ownTurnSignals.first() }
    val turn = taken(c)
    val asked = withTimeout(10_000) { turn.events.first { it is AgentEvent.PermissionAsked } } as AgentEvent.PermissionAsked
    assertEquals(child.value, asked.toolCallId)
    assertTrue(c.deliverPermission(asked.requestId, "allow"))
    assertEquals(RequestPermissionOutcome.Selected(PermissionOptionId("allow")), withTimeout(10_000) { response.await() }.outcome)
  }

  @Test
  fun `a usage update with the hand-back mark that comes with no prompt and no own turn gives the report of the task`() = connected { c ->
    launched(c)
    // `subagent.jsonl` line 37, with a body of the test in place of the report.
    c.notified(SessionUpdate.UsageUpdate(
      36_871, 1_000_000, Cost(0.68, "USD"),
      Json.parseToJsonElement("""{"_claude/origin":{"kind":"peer","from":"a2c56e17aeb4150b0","body":"x","handback":true},"_claude/model":"a-model"}"""),
    ))
    assertEquals(listOf<AgentEvent>(AgentEvent.BackgroundReported("a2c56e17aeb4150b0")), stepsOf(c, 1))
    assertNull(c.takeOwnTurn())
    // A marked update with no hand-back gives nothing.
    c.notified(SessionUpdate.UsageUpdate(1, 2, _meta = marked("task-notification")))
    assertNull(withTimeoutOrNull(200) { c.backgroundSteps.first() })
  }

  @Test
  fun `the connection keeps the calls of 200 background subagents, and forgets the oldest`() = connected { c ->
    fun started(id: String) = SessionUpdate.ToolCallUpdate(ToolCallId(id), _meta = Json.parseToJsonElement(
      """{"claudeCode":{"toolResponse":{"isAsync":true,"agentId":"a$id"},"toolName":"Agent"}}""",
    ))
    for (i in 0..200) c.notified(started("call$i"))
    c.notified(SessionUpdate.UsageUpdate(1, 2, _meta = marked("human")))
    assertEquals("mark", taken(c).endedBy)
    c.notified(SessionUpdate.ToolCall(ToolCallId("s-new"), "Run", ToolKind.EXECUTE, ToolCallStatus.PENDING, _meta = under(parent = "call200")))
    assertEquals(listOf("call s-new Run"), stepsOf(c, 1).map(::word))
    // The oldest call is forgotten: its step opens an own turn.
    c.notified(SessionUpdate.ToolCall(ToolCallId("s-old"), "Run", ToolKind.EXECUTE, ToolCallStatus.PENDING, _meta = under(parent = "call0")))
    assertEquals(listOf("call s-old Run"), first(taken(c), 1).map(::word))
  }

  @Test
  fun `a close completes the steps of the background subagents`() = connected { c ->
    launched(c)
    c.notified(steps().first())
    c.close()
    assertEquals(listOf("call ${child.value} sleep 12"), withTimeout(10_000) { c.backgroundSteps.toList() }.map(::word))
    // No step is taken after the close.
    c.notified(steps()[1])
  }

  @Test
  fun `Codex on 45b450ea3672 - an update of a step that does not name its parent is a step still, with the parent that the first update named`() = connected { c ->
    launched(c)
    c.notified(steps().first())
    // The end of the step, with no parent in its meta.
    c.notified(SessionUpdate.ToolCallUpdate(child, status = ToolCallStatus.COMPLETED, _meta = bash()))
    val events = stepsOf(c, 2)
    assertEquals(listOf("call ${child.value} sleep 12", "update ${child.value} DONE"), events.map(::word))
    assertEquals(launcher.value, (events[1] as AgentEvent.ToolCallUpdated).parent)
    assertNull(c.takeOwnTurn())
    // With an own turn open, such an update is no event of that turn.
    c.notified(chunk("a"))
    val turn = taken(c)
    c.notified(SessionUpdate.ToolCallUpdate(child, status = ToolCallStatus.COMPLETED))
    assertEquals(listOf("update ${child.value} DONE"), stepsOf(c, 1).map(::word))
    turn.end("record")
    assertEquals(listOf("says a", "TurnEnded"), withTimeout(10_000) { turn.events.toList() }.map(::word))
    // After the end of the subagent the step is a call of an ended turn no more: its update is work as each other.
    c.backgroundAgentEnded(launcher.value)
    c.notified(SessionUpdate.ToolCallUpdate(child, status = ToolCallStatus.COMPLETED))
    assertEquals(listOf("update ${child.value} DONE"), first(taken(c), 1).map(::word))
  }

  @Test
  fun `Codex on 45b450ea3672 - a request of a step is asked at once, and the steps leave no ids of calls that were announced`() = connected { c ->
    launched(c)
    val before = c.announcedCallCount
    for (i in 0 until 50) c.notified(SessionUpdate.ToolCall(ToolCallId("step-$i"), "Run", ToolKind.EXECUTE, ToolCallStatus.PENDING, _meta = under()))
    assertEquals(before, c.announcedCallCount)
    val from = System.nanoTime()
    val response = async { c.askPermission(SessionUpdate.ToolCallUpdate(ToolCallId("step-7"), title = "Run", _meta = under()), options) }
    withTimeout(10_000) { c.ownTurnSignals.first() }
    // Before the request, the connection says whose step the call is: the session may not have the step yet.
    val events = first(taken(c), 2)
    val whose = events[0] as AgentEvent.ToolCallUpdated
    assertEquals(listOf("step-7", launcher.value, "Bash"), listOf(whose.id, whose.parent, whose.toolName))
    val asked = events[1] as AgentEvent.PermissionAsked
    val took = (System.nanoTime() - from) / 1_000_000
    assertTrue(took < 1_500, "the request was shown after $took ms")
    assertTrue(c.deliverPermission(asked.requestId, "allow"))
    withTimeout(10_000) { response.await() }
  }

  @Test
  fun `Codex on 45b450ea3672 - the connection keeps the ids of a limited number of steps`() = connected { c ->
    launched(c)
    for (i in 0..BACKGROUND_STEP_CALLS_MAX) c.notified(SessionUpdate.ToolCall(ToolCallId("step-$i"), "Run", ToolKind.EXECUTE, ToolCallStatus.PENDING, _meta = under()))
    assertEquals(BACKGROUND_STEP_CALLS_MAX, c.backgroundStepCount)
    // The newest step is known by its id. The oldest is forgotten: its update with no parent is work as each other.
    c.notified(SessionUpdate.ToolCallUpdate(ToolCallId("step-$BACKGROUND_STEP_CALLS_MAX"), status = ToolCallStatus.COMPLETED))
    assertNull(c.takeOwnTurn())
    c.notified(SessionUpdate.ToolCallUpdate(ToolCallId("step-0"), status = ToolCallStatus.COMPLETED))
    assertEquals(listOf("update step-0 DONE"), first(taken(c), 1).map(::word))
  }

  @Test
  fun `Codex on 89822e644305 - a request that comes before its step says whose step it is, when the step came in the wait`() = connected { c ->
    launched(c)
    // The request names no parent.
    val response = async { c.askPermission(SessionUpdate.ToolCallUpdate(child, title = "sleep 12"), options) }
    withTimeout(10_000) { c.ownTurnSignals.first() }
    delay(100)
    c.notified(steps().first())
    val events = first(taken(c), 2)
    assertEquals(listOf(child.value, launcher.value), (events[0] as AgentEvent.ToolCallUpdated).let { listOf(it.id, it.parent) })
    val asked = events[1] as AgentEvent.PermissionAsked
    assertEquals(child.value, asked.toolCallId)
    assertTrue(c.deliverPermission(asked.requestId, "allow"))
    withTimeout(10_000) { response.await() }
  }

  @Test
  fun `Codex on 89822e644305 - the events of calls say their order on the wire, in a turn and as steps`() = connected { c ->
    for (update in launch()) c.notified(update)
    c.notified(steps()[1])
    c.notified(SessionUpdate.UsageUpdate(1, 2, _meta = marked("human")))
    val events = withTimeout(10_000) { taken(c).events.toList() }
    c.notified(steps()[0])
    c.notified(steps()[2])
    val wires = (events + stepsOf(c, 3)).mapNotNull { (it as? AgentEvent.ToolCallStarted)?.wire ?: (it as? AgentEvent.ToolCallUpdated)?.wire }
    assertTrue(wires.size >= 5, "$wires")
    assertEquals(wires.sorted().distinct(), wires)
  }

  @Test
  fun `#27 - a cancel on a connection whose transport is closed sends nothing and does not throw`() = agentTest { background ->
    val c = ReplayAgent.connect(background) as AcpAgentConnection
    c.start(Path.of("/tmp"))
    c.close()
    // What a Stop does when the agent went away at the same moment: the cancel finds the transport closed.
    c.cancel()
  }
}
