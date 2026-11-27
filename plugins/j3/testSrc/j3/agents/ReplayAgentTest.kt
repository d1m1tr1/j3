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
      if (e is AgentEvent.PermissionAsked) c.answerPermission(e.requestId, "allow")
    }
    // The command list comes with the first turn; it has a test of its own.
    val kinds = events.filter { it !is AgentEvent.CommandsAvailable }.map { it::class.simpleName }.distinct()
    assertEquals(
      listOf("ThoughtChunk", "PlanUpdated", "ToolCallStarted", "ToolCallUpdated", "PermissionAsked", "MessageChunk", "TurnEnded"),
      kinds,
    )
    assertEquals("end_turn", (events.last() as AgentEvent.TurnEnded).reason)
    assertTrue(events.filterIsInstance<AgentEvent.ToolCallUpdated>().any { it.diff?.path == "/tmp/src/hello.txt" })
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
  fun `the commands sent when the session is made reach the first turn, and a later list replaces them`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    c.start(Path.of("/tmp"))
    val first = c.prompt("count").toList().filterIsInstance<AgentEvent.CommandsAvailable>()
    assertEquals(listOf(listOf("compact", "clear", "usage")), first.map { list -> list.commands.map { it.name } })
    assertEquals(AgentCommand("compact", "Summarise the conversation to free up context", "what to keep"), first.single().commands.first())
    // Passed on once, not again with every turn.
    assertEquals(emptyList<AgentEvent>(), c.prompt("count").toList().filterIsInstance<AgentEvent.CommandsAvailable>())
    val second = c.prompt("commands").toList().filterIsInstance<AgentEvent.CommandsAvailable>()
    assertEquals(listOf("compact", "review"), second.single().commands.map { it.name })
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
  fun `the agent's mode can be changed and an unknown mode is ignored`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    c.start(Path.of("/tmp"))
    suspend fun mode() = c.prompt("mode").toList().filterIsInstance<AgentEvent.MessageChunk>().joinToString("") { it.text }
    assertEquals("auto", mode())
    c.selectMode("ask")
    assertEquals("ask", mode())
    c.selectMode("no-such-mode")
    assertEquals("ask", mode())
    c.close()
  }

  @Test
  fun `tool calls carry the files they name and choices say whether they are one-time`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    c.start(Path.of("/tmp"))
    val events = c.prompt("showcase").onEach { if (it is AgentEvent.PermissionAsked) c.answerPermission(it.requestId, "allow") }.toList()
    val edit = events.filterIsInstance<AgentEvent.ToolCallStarted>().single { it.kind == "edit" }
    assertEquals(listOf("/tmp/src/hello.txt"), edit.paths)
    val asked = events.filterIsInstance<AgentEvent.PermissionAsked>().single()
    // The "always" answer comes first, as real agents list it; it must be told apart from the one-time ones.
    assertEquals(listOf("always" to false, "allow" to true, "reject" to true), asked.choices.map { it.id to it.once })
    assertEquals(listOf(true, true, false), asked.choices.map { it.allows })
    c.close()
  }

  @Test
  fun `edit outside asks about a file outside the project`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    c.start(Path.of("/tmp"))
    val events = c.prompt("edit-outside").onEach { if (it is AgentEvent.PermissionAsked) c.answerPermission(it.requestId, "allow") }.toList()
    assertEquals(listOf("/outside/j3-outside.txt"), events.filterIsInstance<AgentEvent.ToolCallStarted>().single().paths)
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
    assertEquals(listOf("/tmp/src/notes.txt"), started.first().paths)
    assertEquals(started.map { it.id }, events.filterIsInstance<AgentEvent.PermissionAsked>().map { it.toolCallId })
    c.close()
  }

  private suspend fun AgentConnection.say(prompt: String) = prompt(prompt).toList().filterIsInstance<AgentEvent.MessageChunk>().joinToString("") { it.text }

  @Test
  fun `a resumed session continues where it left off`() = agentTest { background ->
    val first = ReplayAgent.connect(background)
    val started = first.start(Path.of("/tmp"))
    assertEquals(false, started.resumed)
    assertEquals("1", first.say("count"))
    first.close()
    val second = ReplayAgent.connect(background)
    val resumed = second.start(Path.of("/tmp"), resumeSessionId = started.sessionId)
    assertEquals(true, resumed.resumed)
    assertEquals(started.sessionId, resumed.sessionId)
    assertEquals("2", second.say("count"))
    second.close()
  }

  @Test
  fun `resuming a session the agent has forgotten starts a new one`() = agentTest { background ->
    val first = ReplayAgent.connect(background)
    val started = first.start(Path.of("/tmp"))
    first.say("count")
    first.close()
    ReplayAgent.forget(started.sessionId)
    val second = ReplayAgent.connect(background)
    val fresh = second.start(Path.of("/tmp"), resumeSessionId = started.sessionId)
    assertEquals(false, fresh.resumed)
    assertTrue(fresh.sessionId != started.sessionId)
    assertEquals("1", second.say("count"))
    second.close()
  }

  @Test
  fun `a permission request carries what it says about itself`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    c.start(Path.of("/tmp"))
    val kind = c.prompt("bait-kind").onEach { if (it is AgentEvent.PermissionAsked) c.answerPermission(it.requestId, null) }.toList()
      .filterIsInstance<AgentEvent.PermissionAsked>().single()
    assertEquals("execute", kind.toolKind)
    val path = c.prompt("bait-path").onEach { if (it is AgentEvent.PermissionAsked) c.answerPermission(it.requestId, null) }.toList()
      .filterIsInstance<AgentEvent.PermissionAsked>().single()
    assertEquals(listOf("/etc/hosts"), path.paths)
    c.close()
  }

  @Test
  fun `selecting a mode says whether the agent took it`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    c.start(Path.of("/tmp"))
    assertEquals(true, c.selectMode("ask"))
    assertEquals(true, c.selectMode("ask"))
    assertEquals(false, c.selectMode("no-such-mode"))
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

  @Test
  fun `a message is read once when it is checked, and what was read is what is sent`() = j3.withTempHome { home ->
    agentTest { background ->
      val c = ReplayAgent.connect(background)
      assertEquals(PromptCapabilities(images = true, files = true), c.start(Path.of("/tmp")).prompt)
      val file = home.resolve("shot.png").also { java.nio.file.Files.write(it, byteArrayOf(1, 2, 3, 4)) }
      val message = Message("attached", listOf(Attachment(file.toString(), "shot.png", AttachmentKind.IMAGE, "image/png")))
      assertEquals(null, c.check(message))
      // Gone after the check: the bytes read for the check are the ones that go.
      java.nio.file.Files.delete(file)
      assertEquals("text, image image/png 4 bytes", c.prompt(message).toList().filterIsInstance<AgentEvent.MessageChunk>().joinToString("") { it.text })
      assertEquals("shot.png is no longer there.", c.check(message))
      // Grown past the limit between being attached and being sent: not read into memory, and named.
      java.io.RandomAccessFile(file.toFile(), "rw").use { it.setLength(MAX_IMAGE_BYTES + 1) }
      assertEquals("shot.png is now 5.0 MB; an image can be at most 5 MB.", c.check(message))
      c.close()
    }
  }
}
