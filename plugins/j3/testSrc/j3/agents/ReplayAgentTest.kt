package j3.agents

import j3.agents.replay.ReplayAgent
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

class ReplayAgentTest {
  @Test
  fun `showcase plays every kind of event in order and ends the turn`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    val info = c.start(Path.of("/tmp"))
    assertEquals(listOf("replay-fast", "replay-slow"), info.models.map { it.id })
    assertEquals("replay-fast", info.currentModelId)
    val events = mutableListOf<AgentEvent>()
    c.prompt("showcase").collect { e ->
      events += e
      if (e is AgentEvent.PermissionAsked) c.answerPermission(e.requestId, e.choices.first { it.allows }.id)
    }
    val kinds = events.map { it::class.simpleName }.distinct()
    assertEquals(
      listOf("ThoughtChunk", "PlanUpdated", "ToolCallStarted", "ToolCallUpdated", "PermissionAsked", "MessageChunk", "TurnEnded"),
      kinds,
    )
    assertEquals("end_turn", (events.last() as AgentEvent.TurnEnded).reason)
    assertTrue(events.filterIsInstance<AgentEvent.ToolCallUpdated>().any { it.diff?.path == "src/hello.txt" })
    assertEquals("Run `echo hello`?", events.filterIsInstance<AgentEvent.PermissionAsked>().single().title)
    assertEquals(
      "Done. **hello.txt** now says hello.",
      events.filterIsInstance<AgentEvent.MessageChunk>().joinToString("") { it.text },
    )
    c.close()
  }

  @Test
  fun `a refused permission still ends the turn`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    c.start(Path.of("/tmp"))
    val events = c.prompt("showcase").onEach { if (it is AgentEvent.PermissionAsked) c.answerPermission(it.requestId, null) }.toList()
    assertTrue(events.last() is AgentEvent.TurnEnded)
    assertTrue(events.filterIsInstance<AgentEvent.ToolCallUpdated>().any { it.status == ToolStatus.FAILED })
    assertEquals("Skipped the command.", events.filterIsInstance<AgentEvent.MessageChunk>().joinToString("") { it.text })
    c.close()
  }

  @Test
  fun `cancel ends a slow turn early`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    c.start(Path.of("/tmp"))
    c.selectModel("replay-slow")
    val events = mutableListOf<AgentEvent>()
    c.prompt("long").collect {
      events += it
      if (events.size == 3) c.cancel()
    }
    assertEquals("cancelled", (events.last() as AgentEvent.TurnEnded).reason)
    assertTrue(events.size < 50, "got ${events.size} events")
    c.close()
  }
}
