package j3.agents.acp

import com.agentclientprotocol.annotations.UnstableApi
import com.agentclientprotocol.model.AvailableCommand
import com.agentclientprotocol.model.ContentBlock
import com.agentclientprotocol.model.Cost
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
    is AgentEvent.ToolCallUpdated -> "update ${event.id} ${event.status ?: event.title ?: event.output ?: "-"}"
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
  fun `the close of the connection closes an own turn that no caller took`() = connected { c ->
    c.notified(chunk("a"))
    c.close()
    assertNull(c.takeOwnTurn())
    c.notified(chunk("b"))
    assertNull(c.takeOwnTurn())
    // The signal that came before the close is the last one.
    assertEquals(listOf(Unit), withTimeout(10_000) { c.ownTurnSignals.toList() })
  }
}
