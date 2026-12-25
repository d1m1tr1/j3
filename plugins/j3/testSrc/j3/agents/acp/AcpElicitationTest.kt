package j3.agents.acp

import com.agentclientprotocol.annotations.UnstableApi
import com.agentclientprotocol.model.CreateElicitationRequest
import com.agentclientprotocol.model.CreateElicitationResponse
import com.agentclientprotocol.model.ElicitationAction
import com.agentclientprotocol.model.ElicitationContentValue
import com.agentclientprotocol.model.ElicitationId
import com.agentclientprotocol.model.ElicitationMode
import com.agentclientprotocol.model.ElicitationPropertySchema
import com.agentclientprotocol.model.ElicitationSchema
import com.agentclientprotocol.model.ElicitationScope
import com.agentclientprotocol.model.EnumOption
import com.agentclientprotocol.model.SessionId
import j3.agents.AgentEvent
import j3.agents.agentTest
import j3.agents.replay.ReplayAgent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** What the connection answers the agent for a question, asked the way the protocol library hands it over. */
@OptIn(UnstableApi::class)
class AcpElicitationTest {
  private val form = ElicitationMode.Form(ElicitationSchema(
    properties = mapOf("colour" to ElicitationPropertySchema.StringProperty(title = "Colour", oneOf = listOf(EnumOption("red", "Red"), EnumOption("blue", "Blue")))),
  ))

  private fun request(mode: ElicitationMode) = CreateElicitationRequest(ElicitationScope.Session(SessionId("s")), mode, "Which colour?")

  /**
   * Runs Replay's `question` turn. When Replay's own question arrives the turn is live and waiting: [during] runs
   * then, with every event seen so far. Replay's question is dismissed afterwards if it is still open.
   */
  private fun duringATurn(during: suspend CoroutineScope.(AcpAgentConnection, List<AgentEvent>) -> Unit) = agentTest { background ->
    val c = ReplayAgent.connect(background) as AcpAgentConnection
    c.start(Path.of("/tmp"))
    val events = CopyOnWriteArrayList<AgentEvent>()
    val turn = async { c.prompt("question").collect { events += it } }
    val own = withTimeout(10_000) { awaitEvent(events) { it is AgentEvent.QuestionAsked } as AgentEvent.QuestionAsked }
    during(c, events)
    c.answerQuestion(own.requestId, null)
    turn.await()
    c.close()
  }

  private suspend fun awaitEvent(events: List<AgentEvent>, wanted: (AgentEvent) -> Boolean): AgentEvent = withTimeout(10_000) {
    var found: AgentEvent?
    do { found = events.firstOrNull(wanted); if (found == null) kotlinx.coroutines.delay(10) } while (found == null)
    found
  }

  private suspend fun CoroutineScope.ask(c: AcpAgentConnection, events: List<AgentEvent>): Pair<Deferred<CreateElicitationResponse>, AgentEvent.QuestionAsked> {
    val response = async { c.elicit(request(form)) }
    val asked = awaitEvent(events) { it is AgentEvent.QuestionAsked && it.message == "Which colour?" } as AgentEvent.QuestionAsked
    return response to asked
  }

  @Test
  fun `the user's answer is what the agent gets`() = duringATurn { c, events ->
    val (response, asked) = ask(c, events)
    assertEquals(listOf("colour"), asked.fields.map { it.id })
    c.answerQuestion(asked.requestId, mapOf("colour" to listOf("blue")))
    assertEquals(ElicitationAction.Accept(mapOf("colour" to ElicitationContentValue.StringValue("blue"))), response.await().action)
  }

  @Test
  fun `a dismissed question is a cancel`() = duringATurn { c, events ->
    val (response, asked) = ask(c, events)
    c.answerQuestion(asked.requestId, null)
    assertEquals(ElicitationAction.Cancel, response.await().action)
  }

  @Test
  fun `cancelling the turn cancels every open question and answers none`() = duringATurn { c, events ->
    val (response, _) = ask(c, events)
    c.cancel()
    assertEquals(ElicitationAction.Cancel, response.await().action)
  }

  @Test
  fun `a question asked after the turn was cancelled is cancelled without being shown`() = agentTest { background ->
    val c = ReplayAgent.connect(background) as AcpAgentConnection
    c.start(Path.of("/tmp"))
    val events = CopyOnWriteArrayList<AgentEvent>()
    val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
    val release = kotlinx.coroutines.CompletableDeferred<Unit>()
    // Held open inside the prompt until the question is asked, so the cancelled turn cannot end first.
    val turn = async {
      c.prompt(j3.agents.Message("count"), j3.agents.Dispatch {
        entered.complete(Unit)
        release.await()
        false
      }).collect { events += it }
    }
    withTimeout(10_000) { entered.await() }
    c.cancel()
    assertEquals(ElicitationAction.Cancel, c.elicit(request(form)).action)
    assertEquals(0, events.count { it is AgentEvent.QuestionAsked && it.message == "Which colour?" })
    release.complete(Unit)
    turn.await()
    c.close()
  }

  @Test
  fun `closing the connection cancels an open question`() = agentTest { background ->
    val c = ReplayAgent.connect(background) as AcpAgentConnection
    c.start(Path.of("/tmp"))
    val events = CopyOnWriteArrayList<AgentEvent>()
    val turn = async { runCatching { c.prompt("question").collect { events += it } } }
    awaitEvent(events) { it is AgentEvent.QuestionAsked }
    val (response, _) = ask(c, events)
    c.close()
    assertEquals(ElicitationAction.Cancel, response.await().action)
    turn.await()
  }

  @Test
  fun `a question asked when no turn runs waits in an own turn, and the close cancels it`() = agentTest { background ->
    val c = ReplayAgent.connect(background) as AcpAgentConnection
    c.start(Path.of("/tmp"))
    val response = async { c.elicit(request(form)) }
    withTimeout(10_000) { c.ownTurnSignals.first() }
    assertEquals(false, response.isCompleted)
    c.close()
    assertEquals(ElicitationAction.Cancel, withTimeout(10_000) { response.await() }.action)
  }

  @Test
  fun `a web page to open is declined with a notice and nothing is asked`() = duringATurn { c, events ->
    val response = c.elicit(request(ElicitationMode.Url(ElicitationId("e1"), "https://example.com/sign-in")))
    assertEquals(ElicitationAction.Decline, response.action)
    val notice = awaitEvent(events) { it is AgentEvent.Notice } as AgentEvent.Notice
    assertEquals("The agent asked to open a web page for an answer. j3 does not do that, so the request was declined.", notice.text)
    assertEquals(1, events.count { it is AgentEvent.QuestionAsked })
  }

  @Test
  fun `a question the agent stops waiting for is taken back`() = duringATurn { c, events ->
    val (response, asked) = ask(c, events)
    response.cancelAndJoin()
    assertEquals(AgentEvent.QuestionWithdrawn(asked.requestId), awaitEvent(events) { it is AgentEvent.QuestionWithdrawn })
    // Too late: nothing is waiting for this answer any more.
    c.answerQuestion(asked.requestId, mapOf("colour" to listOf("red")))
    assertTrue(response.isCancelled)
  }
}
