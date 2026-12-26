package j3.agents

import j3.agents.replay.ReplayAgent
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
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
    assertEquals("Run echo hello", events.filterIsInstance<AgentEvent.PermissionAsked>().single().title)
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
  fun `the requests of the rules scenario carry the command the agent's tool was given`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    c.start(Path.of("/tmp"))
    val asked = ArrayList<AgentEvent.PermissionAsked>()
    val started = ArrayList<AgentEvent.ToolCallStarted>()
    c.prompt("rules").collect { e ->
      if (e is AgentEvent.ToolCallStarted) started += e
      if (e is AgentEvent.PermissionAsked) {
        asked += e
        c.answerPermission(e.requestId, "allow")
      }
    }
    assertEquals(listOf("git stash list", "./gradlew test --tests ComposerPasteTest", "git push origin j3/paste-fix"), asked.map { it.command })
    assertEquals(asked.map { it.command }, started.map { it.command })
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

  @Test
  fun `a message with more images than one message can carry is refused where it is made ready, for a prompt and for steering`() = j3.withTempHome { home ->
    agentTest { background ->
      val images = (1..11).map { n ->
        val file = home.resolve("shot$n.png").also { java.nio.file.Files.write(it, byteArrayOf(1, 2, 3, 4)) }
        Attachment(file.toString(), "shot$n.png", AttachmentKind.IMAGE, "image/png")
      }
      val c = ReplayAgent.connect(background)
      c.start(Path.of("/tmp"))
      assertEquals("A message can carry at most 10 images; this one has 11.", c.check(Message("attached", images)))
      assertEquals(null, c.check(Message("attached", images.take(10))))
      assertEquals(null, j3.agents.acp.steeringParams("s1", Message("look", images)))
      assertTrue(j3.agents.acp.steeringParams("s1", Message("look", images.take(10))) != null)
      // Nobody checked it first: the prompt itself refuses, and nothing reaches the agent.
      val events = c.prompt(Message("attached", images)).toList()
      assertEquals(listOf<AgentEvent>(AgentEvent.Failed("Nothing was sent: A message can carry at most 10 images; this one has 11.")), events)
      c.close()
    }
  }

  @Test
  fun `a steering request that went out and got no answer one can read is unknown, also when the protocol closes under it`() = agentTest { _ ->
    val injected = kotlinx.serialization.json.Json.parseToJsonElement("""{"outcome":"injected"}""")
    assertEquals(SteerOutcome.INJECTED, j3.agents.acp.steerAnswer { injected })
    assertEquals(SteerOutcome.UNKNOWN, j3.agents.acp.steerAnswer { error("the wire broke") })
    // Not the caller's cancellation: the caller goes on, and must not take it for "nothing was sent".
    assertEquals(SteerOutcome.UNKNOWN, j3.agents.acp.steerAnswer { throw kotlinx.coroutines.CancellationException("the protocol closed") })
    // The caller's own cancellation stays one.
    val job = launch { j3.agents.acp.steerAnswer { kotlinx.coroutines.awaitCancellation() } }
    kotlinx.coroutines.delay(50)
    job.cancel()
    job.join()
    assertTrue(job.isCancelled)
  }

  @Test
  fun `a request the agent makes after its turn was cancelled is never shown, and an answer to a request that is gone says so`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    c.start(Path.of("/tmp"))
    val events = java.util.concurrent.CopyOnWriteArrayList<AgentEvent>()
    // The request is held back while its tool call is waited for; the cancel comes in that time.
    val turn = launch { c.prompt("ask-unannounced").collect { events += it } }
    kotlinx.coroutines.delay(300)
    c.cancel()
    kotlinx.coroutines.withTimeout(8_000) { turn.join() }
    assertTrue(events.none { it is AgentEvent.PermissionAsked }, events.toString())
    assertEquals("cancelled", (events.last() as AgentEvent.TurnEnded).reason)
    assertEquals(false, c.deliverPermission("no-such-request", "allow"))
    assertEquals(false, c.deliverQuestion("no-such-request", mapOf("q" to listOf("a"))))
    c.close()
  }

  @Test
  fun `an answer to a question that is waiting is delivered once`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    c.start(Path.of("/tmp"))
    val delivered = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
    c.prompt("question").collect {
      if (it is AgentEvent.QuestionAsked) {
        delivered += c.deliverQuestion(it.requestId, mapOf("question_0" to listOf("joda")))
        delivered += c.deliverQuestion(it.requestId, mapOf("question_0" to listOf("joda")))
      }
    }
    assertEquals(listOf(true, false), delivered.toList())
    c.close()
  }

  @Test
  fun `replay says it can be steered, takes a message into a running turn and refuses one when idle`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    val info = c.start(Path.of("/tmp"))
    assertEquals(true, info.canSteer)
    assertEquals(SteerOutcome.NO_RUNNING_TURN, c.steer(Message("too early")))
    c.selectModel(ReplayAgent.SLOW)
    val text = StringBuilder()
    var steered: SteerOutcome? = null
    c.prompt("long").collect { e ->
      if (e is AgentEvent.MessageChunk) {
        text.append(e.text)
        if (steered == null) steered = c.steer(Message("mind the tests"))
      }
    }
    assertEquals(SteerOutcome.INJECTED, steered)
    assertEquals(1, text.split("[steered: mind the tests] ").size - 1)
    assertEquals(SteerOutcome.NO_RUNNING_TURN, c.steer(Message("too late")))
    // Nothing of the refused ones turns up later.
    assertEquals("2", c.prompt("count").toList().filterIsInstance<AgentEvent.MessageChunk>().joinToString("") { it.text })
    c.close()
  }

  @Test
  fun `what is sent to steer is the session, the message as content blocks, and the wish not to start a turn`() = j3.withTempHome { home ->
    val shot = home.resolve("shot.png").also { java.nio.file.Files.write(it, byteArrayOf(1, 2, 3)) }
    val log = home.resolve("error.log").also { java.nio.file.Files.writeString(it, "boom") }
    val message = Message("look", listOf(
      Attachment(shot.toString(), "shot.png", AttachmentKind.IMAGE, "image/png"), Attachment(log.toString(), "error.log", AttachmentKind.FILE),
    ))
    assertEquals(
      """{"sessionId":"s1","prompt":[{"type":"text","text":"look"},{"type":"image","data":"AQID","mimeType":"image/png"},""" +
      """{"type":"resource_link","name":"error.log","uri":"${log.toUri()}","size":4}],"_meta":{"steering":{"idleBehavior":"promptRequired"}}}""",
      j3.agents.acp.steeringParams("s1", message).toString(),
    )
    assertEquals(SteerOutcome.INJECTED, j3.agents.acp.steerOutcome(kotlinx.serialization.json.Json.parseToJsonElement("""{"outcome":"injected"}""")))
    assertEquals(SteerOutcome.NO_RUNNING_TURN, j3.agents.acp.steerOutcome(kotlinx.serialization.json.Json.parseToJsonElement("""{"outcome":"promptRequired","reason":"idle"}""")))
    // The agent took it, whatever it did with it: it must not be sent a second time.
    assertEquals(SteerOutcome.INJECTED, j3.agents.acp.steerOutcome(kotlinx.serialization.json.Json.parseToJsonElement("""{"outcome":"startedNewTurn"}""")))
    // An answer that says neither: the agent got the message, and what it did with it is not known.
    assertEquals(SteerOutcome.UNKNOWN, j3.agents.acp.steerOutcome(kotlinx.serialization.json.Json.parseToJsonElement("""{"outcome":"else"}""")))
    assertEquals(SteerOutcome.UNKNOWN, j3.agents.acp.steerOutcome(kotlinx.serialization.json.Json.parseToJsonElement("[]")))
    assertEquals(SteerOutcome.UNKNOWN, j3.agents.acp.steerOutcome(null))
    assertEquals(true, j3.agents.acp.steeringAnnounced(kotlinx.serialization.json.Json.parseToJsonElement("""{"steering":{"supported":true}}""")))
    assertEquals(false, j3.agents.acp.steeringAnnounced(kotlinx.serialization.json.Json.parseToJsonElement("""{"steering":{"supported":"yes"}}""")))
    assertEquals(false, j3.agents.acp.steeringAnnounced(null))
  }

  @Test
  fun `a question arrives with its fields and the answer reaches the agent`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    c.start(Path.of("/tmp"))
    val events = c.prompt("question").onEach {
      if (it is AgentEvent.QuestionAsked) c.answerQuestion(it.requestId, mapOf("question_0" to listOf("kotlinx-datetime"), "question_0_custom" to listOf("the newest")))
    }.toList()
    val asked = events.filterIsInstance<AgentEvent.QuestionAsked>().single()
    assertEquals("Which date library should the new code use?", asked.message)
    assertEquals(null, asked.autoAnswerSeconds)
    assertEquals(listOf("question_0"), asked.fields.map { it.id })
    assertEquals("In the standard library; nothing to add", asked.fields.single().options.first().description)
    assertEquals(
      "You answered: question_0 = kotlinx-datetime; question_0_custom = the newest",
      events.filterIsInstance<AgentEvent.MessageChunk>().joinToString("") { it.text },
    )
    assertEquals("end_turn", (events.last() as AgentEvent.TurnEnded).reason)
    c.close()
  }

  @Test
  fun `subagents plays two parents with their children, one child failing, one asking, one before its parent`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    c.start(Path.of("/tmp"))
    val events = mutableListOf<AgentEvent>()
    c.prompt("subagents").collect { e ->
      events += e
      if (e is AgentEvent.PermissionAsked) c.answerPermission(e.requestId, "allow")
    }
    val started = events.filterIsInstance<AgentEvent.ToolCallStarted>()
    assertEquals(listOf("agent-1", "agent-2"), started.filter { it.toolName == "Task" }.map { it.id })
    assertEquals(listOf(null, null), started.filter { it.toolName == "Task" }.map { it.parent })
    assertEquals(
      mapOf("agent-1" to listOf("a1-read", "a1-search", "a1-run"), "agent-2" to listOf("a2-read", "a2-edit", "a2-run")),
      started.filter { it.parent != null }.groupBy({ it.parent!! }, { it.id }),
    )
    // The first child of the second subagent is announced before the subagent itself.
    assertTrue(started.indexOfFirst { it.id == "a2-read" } < started.indexOfFirst { it.id == "agent-2" })
    val failed = events.filterIsInstance<AgentEvent.ToolCallUpdated>().single { it.status == ToolStatus.FAILED }
    assertEquals("a1-run" to 2, failed.id to failed.exitCode)
    assertEquals("a2-run", events.filterIsInstance<AgentEvent.PermissionAsked>().single().toolCallId)
    assertEquals("end_turn", (events.last() as AgentEvent.TurnEnded).reason)
    c.close()
  }

  @Test
  fun `plugin-check plays a skill being loaded and a check by the plugin of another agent, as Claude's adapter sends them`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    c.start(Path.of("/tmp"))
    val events = mutableListOf<AgentEvent>()
    c.prompt("plugin-check").collect { e ->
      events += e
      if (e is AgentEvent.PermissionAsked) c.answerPermission(e.requestId, "allow")
    }
    val started = events.filterIsInstance<AgentEvent.ToolCallStarted>()
    val skill = started.single { it.toolName == "Skill" }
    assertEquals(listOf("other", "superpowers:requesting-code-review", "Load skill: superpowers:requesting-code-review"), listOf(skill.kind, skill.subject, skill.title))
    val check = started.single { it.toolName == "Agent" }
    assertEquals(listOf<Any?>("think", "codex:codex-rescue", null), listOf(check.kind, check.subject, check.parent))
    // What it does is under it: commands, and the call that hands its answer back.
    assertEquals(listOf("Bash", "Bash", "SubagentHandback"), started.filter { it.parent == check.id }.map { it.toolName })
    val updates = events.filterIsInstance<AgentEvent.ToolCallUpdated>().filter { it.id == check.id }
    // Its text is first what it was asked, and at the end what it answered.
    assertTrue(updates.first().output!!.startsWith("Read-only review"))
    assertTrue(updates.last { it.output != null }.output!!.contains("## Findings"))
    assertEquals(ToolStatus.DONE, updates.last { it.status != null }.status)
    assertEquals("end_turn", (events.last() as AgentEvent.TurnEnded).reason)
    c.close()
  }

  @Test
  fun `the background scenario says that its call runs in the background, and names the task`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    c.start(Path.of("/tmp"))
    val events = c.prompt("background").toList()
    val updates = events.filterIsInstance<AgentEvent.ToolCallUpdated>()
    assertEquals(setOf("bg-1"), updates.map { it.id }.toSet())
    assertTrue(updates.any { it.backgroundAsked })
    assertEquals(listOf(j3.threads.BackgroundStart("bii5195wh", j3.threads.TRIAL_PATH)), updates.mapNotNull { it.background })
    // The ask comes before the text, as in the trial.
    assertTrue(updates.indexOfFirst { it.backgroundAsked } < updates.indexOfFirst { it.background != null })
    assertEquals("./gradlew test --tests 'app.*'", updates.firstNotNullOf { it.command })
    assertEquals("The suite is running in the background. I commit when it ends.", events.filterIsInstance<AgentEvent.MessageChunk>().joinToString("") { it.text })
    c.close()
  }

  @Test
  fun `the scenario with two background commands names two tasks`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    c.start(Path.of("/tmp"))
    val updates = c.prompt("background-two").toList().filterIsInstance<AgentEvent.ToolCallUpdated>()
    assertEquals(
      listOf("bg-1" to "bii5195wh", "bg-2" to "c7k2m9xqa"),
      updates.filter { it.background != null }.map { it.id to it.background!!.taskId },
    )
    assertEquals(listOf("./gradlew test --tests 'app.*'", "npm run dev"), updates.mapNotNull { it.command }.distinct())
    c.close()
  }

  @Test
  fun `the subagent scenario starts a background subagent, ends its turn, and then gives a step of that subagent with no own turn`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    c.start(Path.of("/tmp"))
    val own = ownEvents(c)
    val steps = java.util.concurrent.CopyOnWriteArrayList<AgentEvent>()
    background.launch { c.backgroundSteps.collect { steps += it } }
    val events = c.prompt("subagent").toList()
    val updates = events.filterIsInstance<AgentEvent.ToolCallUpdated>()
    assertEquals(
      j3.threads.BackgroundStart(j3.threads.TRIAL_AGENT, j3.threads.TRIAL_AGENT_PATH, j3.threads.BackgroundKind.SUBAGENT),
      updates.firstNotNullOf { it.background },
    )
    assertEquals("Check the parser tests", updates.firstNotNullOf { it.title })
    assertTrue(j3.threads.isLaunchReceipt(updates.last { it.output != null }.output))
    assertEquals("started", events.filterIsInstance<AgentEvent.MessageChunk>().joinToString("") { it.text })
    assertEquals(AgentEvent.TurnEnded("end_turn"), events.last())
    // The step comes with no prompt open, in the order of the trial: the call, the answer of the tool, the end.
    kotlinx.coroutines.withTimeout(5_000) { while (steps.none { it is AgentEvent.ToolCallUpdated && it.status == ToolStatus.DONE }) kotlinx.coroutines.delay(10) }
    val first = steps.first() as AgentEvent.ToolCallStarted
    assertEquals(listOf("agent-1-step-1", "sleep 12", "execute", "agent-1"), listOf(first.id, first.title, first.kind, first.parent))
    assertEquals(emptyList<AgentEvent>(), own.toList())
    assertEquals(null, c.takeOwnTurn())
    c.close()
  }

  @Test
  fun `the scenario with a command and a subagent names two tasks, each of its kind`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    c.start(Path.of("/tmp"))
    val events = c.prompt("subagent-mix").toList()
    val starts = events.filterIsInstance<AgentEvent.ToolCallUpdated>().mapNotNull { it.background }.distinct()
    assertEquals(listOf("bii5195wh" to j3.threads.BackgroundKind.COMMAND, j3.threads.TRIAL_AGENT to j3.threads.BackgroundKind.SUBAGENT), starts.map { it.taskId to it.kind })
    assertEquals("The suite and a subagent are running in the background.", events.filterIsInstance<AgentEvent.MessageChunk>().joinToString("") { it.text })
    c.close()
  }

  @Test
  fun `the scenario of the clear work log runs the board's commands in order, and waits for a push at its end`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    c.start(Path.of("/tmp"))
    val events = c.prompt("worklog-clear").onEach { if (it is AgentEvent.PermissionAsked) c.answerPermission(it.requestId, "allow") }.toList()
    val started = events.filterIsInstance<AgentEvent.ToolCallStarted>()
    val build = "./bazel.cmd test //plugins/j3:j3-tests_test"
    assertEquals(
      listOf(
        "git clone --depth 1 https://example.com/acme/adapter.git", "ls ~/XcodeProjects | rg -i adapter", "mkdir -p /tmp/j3-spike/work",
        "python3 tools/read.py", "ls docs", "cd platform", "./tools/rg.cmd -n wake", "./tools/rg.cmd -n ended", "git add docs",
        "f=$(ls docs | head -1)", "cd ..", build, "git push origin j3/main",
      ),
      started.filter { it.kind == "execute" && it.parent == null }.map { it.command },
    )
    assertEquals(
      listOf("Fetch the adapter's source", "Look for a local copy", "Make a scratch folder", null),
      started.filter { it.kind == "execute" }.take(4).map { it.description },
    )
    // Two checks. The first has two steps and an answer of more than six lines. The second runs in the background.
    val checks = started.filter { it.toolName == "Agent" }
    assertEquals(listOf("Codex review of 1cd3e8c7af", "Codex review of 9f2ab11c03"), checks.map { it.title })
    assertEquals(listOf("codex:codex-rescue", "codex:codex-rescue"), checks.map { it.subject })
    assertEquals(2, started.count { it.parent == checks[0].id })
    fun ended(id: String) = events.filterIsInstance<AgentEvent.ToolCallUpdated>().last { it.id == id }
    val answer = ended(checks[0].id).output!!
    assertEquals(4, j3.threads.findingsCount(answer))
    assertEquals(14, answer.lines().size)
    assertTrue(j3.threads.isLaunchReceipt(ended(checks[1].id).output))
    assertEquals(listOf(j3.threads.BackgroundKind.SUBAGENT), events.filterIsInstance<AgentEvent.ToolCallUpdated>().mapNotNull { it.background }.map { it.kind })
    // A new file of 150 lines.
    val wrote = events.filterIsInstance<AgentEvent.ToolCallUpdated>().mapNotNull { it.diff }.single()
    assertEquals(listOf(true, null, 150), listOf(wrote.path.endsWith("/docs/superpowers/specs/2026-12-10-j3-background-work-design.md"), wrote.before, wrote.after!!.trimEnd().lines().size))
    // The last command of the turn still runs when the agent asks. The answer ends the turn.
    val asked = events.indexOfFirst { it is AgentEvent.PermissionAsked }
    assertEquals("git push origin j3/main", (events[asked] as AgentEvent.PermissionAsked).title)
    val buildId = started.single { it.command == build }.id
    assertTrue(events.take(asked).none { it is AgentEvent.ToolCallUpdated && it.id == buildId && it.status == ToolStatus.DONE })
    val said = events.filterIsInstance<AgentEvent.MessageChunk>().joinToString("") { it.text }
    assertTrue(said.startsWith("The trial ran in both modes; now I read what the adapter sent when the command started, ended, and woke the agent."), said)
    assertTrue(said.endsWith("Codex found one more real gap in the folder fix. I fix that first, then hand the spec to a planner.Done."), said)
    c.close()
  }

  @Test
  fun `the scenario of the other rows has a plan, a thought, a skill, a failed check and a command that still runs at the request`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    c.start(Path.of("/tmp"))
    val events = c.prompt("worklog-parts").onEach { if (it is AgentEvent.PermissionAsked) c.answerPermission(it.requestId, "allow") }.toList()
    val asked = events.indexOfFirst { it is AgentEvent.PermissionAsked }
    val started = events.take(asked).filterIsInstance<AgentEvent.ToolCallStarted>()
    assertEquals(listOf("make adapter", "./bazel.cmd test //plugins/j3:j3-tests_test", "./build.cmd -Dtarget.os=current", "git push origin j3/main"), started.mapNotNull { it.command })
    fun last(id: String) = events.take(asked).filterIsInstance<AgentEvent.ToolCallUpdated>().last { it.id == id }
    val ends = started.filter { it.command != "git push origin j3/main" }.associate { (it.command ?: it.subject) to last(it.id).status }
    assertEquals(listOf(ToolStatus.DONE, ToolStatus.FAILED, ToolStatus.DONE, ToolStatus.FAILED, ToolStatus.RUNNING), ends.values.toList())
    assertEquals(41, last(started.first { it.command == "make adapter" }.id).output!!.lines().size)
    assertTrue(events.any { it is AgentEvent.ThoughtChunk })
    c.close()
  }

  /** Takes each own turn of [c] as it opens and puts its events in one list, in the order in which they come. */
  private fun kotlinx.coroutines.CoroutineScope.ownEvents(c: AgentConnection): java.util.concurrent.CopyOnWriteArrayList<AgentEvent> {
    val events = java.util.concurrent.CopyOnWriteArrayList<AgentEvent>()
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

  private suspend fun awaitChunks(events: List<AgentEvent>, count: Int): List<String> = kotlinx.coroutines.withTimeout(5_000) {
    while (events.count { it is AgentEvent.MessageChunk } < count) kotlinx.coroutines.delay(10)
    events.filterIsInstance<AgentEvent.MessageChunk>().map { it.text }
  }

  @Test
  fun `the wake scenario ends its turn, and then the agent works with no prompt - the work is an own turn, in order`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    c.start(Path.of("/tmp"))
    val own = ownEvents(c)
    val events = c.prompt("wake").toList()
    assertEquals(AgentEvent.TurnEnded("end_turn"), events.last())
    assertEquals("started", events.filterIsInstance<AgentEvent.MessageChunk>().joinToString("") { it.text })
    assertEquals(emptyList<AgentEvent>(), events.filter { it is AgentEvent.ToolCallStarted || it is AgentEvent.ToolCallUpdated })
    // The work comes 300 ms after the result of the prompt.
    assertEquals(listOf("ended"), awaitChunks(own, 1))
    val work = own.filter { it !is AgentEvent.Usage }
    val started = work.first() as AgentEvent.ToolCallStarted
    assertEquals(listOf("wake-1", "Terminal", "execute", "Bash"), listOf(started.id, started.title, started.kind, started.toolName))
    val updates = work.subList(1, work.size - 1).map { it as AgentEvent.ToolCallUpdated }
    assertEquals(listOf("wake-1"), updates.map { it.id }.distinct())
    assertEquals(listOf("echo woke > woke.txt", null, null, null), updates.map { it.title })
    // What the command is for comes as its content too: that is not what it printed.
    assertEquals(listOf(null, "Write a marker file", null, null), updates.map { it.description })
    assertEquals(listOf(null, null, null, null), updates.map { it.output })
    assertEquals(listOf(null, null, null, ToolStatus.DONE), updates.map { it.status })
    assertEquals("echo woke > woke.txt", updates.first().command)
    assertEquals(AgentEvent.MessageChunk("ended"), work.last())
    assertEquals(2, own.count { it is AgentEvent.Usage })
    c.close()
  }

  @Test
  fun `fifty chunks that the agent sends with no prompt come in the order in which it sent them`() = agentTest { background ->
    val c = ReplayAgent.connect(background)
    c.start(Path.of("/tmp"))
    val own = ownEvents(c)
    assertEquals(AgentEvent.TurnEnded("end_turn"), c.prompt("wake-quiet").toList().last())
    assertEquals(listOf("ended"), awaitChunks(own, 1))
    assertEquals(AgentEvent.TurnEnded("end_turn"), c.prompt("wake-many").toList().last())
    assertEquals(listOf("ended") + (0 until 50).map { it.toString() }, awaitChunks(own, 51))
    c.close()
  }
}
