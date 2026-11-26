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
    // The request travels separately from the tool call it is about; it must still arrive after it.
    val asked = events.indexOfFirst { it is AgentEvent.PermissionAsked }
    val announced = events.indexOfFirst { it is AgentEvent.ToolCallStarted && it.id == "run-1" }
    assertTrue(announced in 0 until asked, "tool call at $announced, permission at $asked")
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
  fun `the model can be read and changed`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    c.start(Path.of("/tmp"))
    c.selectModel("replay-slow")
    assertEquals("replay-slow", c.prompt("model").toList().filterIsInstance<AgentEvent.MessageChunk>().joinToString("") { it.text })
    c.close()
  }

  @Test
  fun `models offered as a config option work like a model list`() = agentTest { background ->
    val c = ReplayAgent.connect(background, modelsAsConfigOption = true)
    val info = c.start(Path.of("/tmp"))
    assertEquals(listOf(ModelChoice("replay-fast", "Replay Fast"), ModelChoice("replay-slow", "Replay Slow")), info.models)
    assertEquals("replay-fast", info.currentModelId)
    c.selectModel("replay-slow")
    assertEquals("replay-slow", c.prompt("model").toList().filterIsInstance<AgentEvent.MessageChunk>().joinToString("") { it.text })
    c.close()
  }

  @Test
  fun `the connection starts in the mode it was asked for`() = agentTest { background ->
    val asked = ReplayAgent.connect(background, initialModeId = "ask")
    asked.start(Path.of("/tmp"))
    assertEquals("ask", asked.prompt("mode").toList().filterIsInstance<AgentEvent.MessageChunk>().joinToString("") { it.text })
    asked.close()
    val untouched = ReplayAgent.connect(background)
    untouched.start(Path.of("/tmp"))
    assertEquals("auto", untouched.prompt("mode").toList().filterIsInstance<AgentEvent.MessageChunk>().joinToString("") { it.text })
    untouched.close()
  }

  @Test
  fun `tool calls carry the files they name and choices say whether they are one-time`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    c.start(Path.of("/tmp"))
    val events = c.prompt("showcase").onEach { if (it is AgentEvent.PermissionAsked) c.answerPermission(it.requestId, "allow") }.toList()
    val edit = events.filterIsInstance<AgentEvent.ToolCallStarted>().single { it.kind == "edit" }
    assertEquals(listOf("src/hello.txt"), edit.paths)
    assertEquals(listOf(true, true), events.filterIsInstance<AgentEvent.PermissionAsked>().single().choices.map { it.once })
    c.close()
  }

  @Test
  fun `edit outside asks about a file outside the project`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    c.start(Path.of("/tmp"))
    val events = c.prompt("edit-outside").onEach { if (it is AgentEvent.PermissionAsked) c.answerPermission(it.requestId, "allow") }.toList()
    assertEquals(listOf("/tmp/j3-outside.txt"), events.filterIsInstance<AgentEvent.ToolCallStarted>().single().paths)
    assertEquals(1, events.count { it is AgentEvent.PermissionAsked })
    assertEquals("end_turn", (events.last() as AgentEvent.TurnEnded).reason)
    c.close()
  }

  @Test
  fun `two asks requests an edit inside and then a command`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    c.start(Path.of("/tmp"))
    val events = c.prompt("two-asks").onEach { if (it is AgentEvent.PermissionAsked) c.answerPermission(it.requestId, "allow") }.toList()
    val started = events.filterIsInstance<AgentEvent.ToolCallStarted>()
    assertEquals(listOf("edit", "execute"), started.map { it.kind })
    assertEquals(listOf("src/notes.txt"), started.first().paths)
    assertEquals(started.map { it.id }, events.filterIsInstance<AgentEvent.PermissionAsked>().map { it.toolCallId })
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
