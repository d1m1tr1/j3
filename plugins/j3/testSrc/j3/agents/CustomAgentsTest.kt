package j3.agents

import j3.permissions.PermissionMode
import j3.settings.CustomAgent
import j3.sessions.ThreadSession
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger

class CustomAgentsTest {
  @Test
  fun `a path of Windows keeps its backslashes, with quotes and without`() {
    fun words(text: String) = parseCommandLine(text, windows = true)
    assertEquals(listOf("C:\\Tools\\agent.exe", "--acp", "C:\\x\\"), words("C:\\Tools\\agent.exe --acp C:\\x\\"))
    assertEquals(listOf("C:\\Tools\\my agent\\node.exe", "\\\\server\\a b"), words("\"C:\\Tools\\my agent\\node.exe\" \"\\\\server\\a b\""))
    assertEquals(listOf("C:\\Users\\O'Brien\\a.exe", "two words", "", ""), words("C:\\Users\\O'Brien\\a.exe 'two words' '' \"\""))
    assertEquals(listOf("say \"hi\"", "C:\\my dir\\"), words("\"say \\\"hi\\\"\" \"C:\\my dir\\\\\""))
    assertNull(words("agent \"two words"))
    assertNull(words("agent 'two words"))
  }

  @Test
  fun `a command line is split as a shell splits it`() {
    assertEquals(listOf("gemini", "--acp"), parseCommandLine("gemini --acp", windows = false))
    assertEquals(listOf("gemini", "--acp"), parseCommandLine("  gemini \t --acp \n", windows = false))
    assertEquals(listOf("/Applications/My Agent/bin/agent", "--name", "two words"), parseCommandLine("\"/Applications/My Agent/bin/agent\" --name 'two words'", windows = false))
    assertEquals(listOf("/Applications/My Agent/agent"), parseCommandLine("/Applications/My\\ Agent/agent", windows = false))
    assertEquals(listOf("a", "", "b", ""), parseCommandLine("a '' b \"\"", windows = false))
    // Quotes join with what stands beside them.
    assertEquals(listOf("--name=two words", "ab"), parseCommandLine("--name='two words' a\"b\"", windows = false))
    assertEquals(listOf("say \"hi\" \\ there"), parseCommandLine("\"say \\\"hi\\\" \\\\ there\"", windows = false))
    // In single quotes everything is as it stands; in double quotes a backslash before any other character stays.
    assertEquals(listOf("a\\b \"c\"", "a\\b"), parseCommandLine("'a\\b \"c\"' \"a\\b\"", windows = false))
    assertEquals(emptyList<String>(), parseCommandLine("   ", windows = false))
  }

  @Test
  fun `nothing in a command line is expanded or run`() {
    assertEquals(listOf("agent", "\$HOME", "~/x", "*.kt", "\$(id)", "`id`", "a;b", "|", "&&", ">", "out"), parseCommandLine("agent \$HOME ~/x *.kt \$(id) `id` a;b | && > out", windows = false))
    assertEquals(listOf("agent", "\$HOME and \$(id)"), parseCommandLine("agent \"\$HOME and \$(id)\"", windows = false))
  }

  @Test
  fun `a command line with a quote that is not closed is no command line`() {
    assertNull(parseCommandLine("agent 'two words", windows = false))
    assertNull(parseCommandLine("agent \"two words", windows = false))
    assertNull(parseCommandLine("agent two\\", windows = false))
    assertNull(parseCommandLine("agent \"two\\", windows = false))
  }

  @Test
  fun `what is wrong with an agent is said before it is kept`() {
    assertNull(customAgentProblem("Gemini", listOf("gemini", "--acp")))
    assertNull(customAgentProblem("Gemini", listOf("/opt/bin/gemini", "--token-limit", "5", "--key-file=/x")))
    assertEquals("Give the agent a name.", customAgentProblem(" ", listOf("gemini")))
    assertEquals("Give the command that starts the agent.", customAgentProblem("Gemini", emptyList()))
    assertEquals("Give the command that starts the agent.", customAgentProblem("Gemini", listOf(" ")))
    // Relative to the thread's folder, where a repository could bring a program of that name along.
    assertEquals("Give the program by its name or with its full path: ./bin/agent would be looked for in each thread's folder.", customAgentProblem("X", listOf("./bin/agent")))
    assertEquals("Give the program by its name or with its full path: bin/agent would be looked for in each thread's folder.", customAgentProblem("X", listOf("bin/agent")))
    val secret = "j3 does not keep keys or tokens. Set it in your shell's environment and leave it out of the command."
    for (command in listOf(
      listOf("env", "OPENAI_API_KEY=sk-123", "agent"), listOf("agent", "--api-key", "sk-123"), listOf("agent", "--api-key=sk-123"),
      listOf("agent", "--token", "abc"), listOf("agent", "--auth-token=abc"), listOf("agent", "PASSWORD=x"), listOf("agent", "--client-secret", "x"),
      listOf("agent", "ANTHROPIC_AUTH_TOKEN=x"),
      listOf("C:\\tools\\bash", "-c", "agent --api-key secret123"), listOf("C:/tools/Bash.exe", "-c", "agent --api-key secret123"),
      listOf("cmd.exe", "/c", "agent --api-key secret123"), listOf("powershell", "-Command", "agent --api-key secret123"),
    )) assertEquals(secret, customAgentProblem("X", command, windows = true), command.toString())
  }

  @Test
  fun `a new agent gets an id of its own, made of its name`() {
    assertEquals("custom:gemini-cli", customAgentId("Gemini CLI", emptySet()))
    assertEquals("custom:gemini-cli-2", customAgentId("Gemini CLI", setOf("custom:gemini-cli")))
    assertEquals("custom:gemini-cli-3", customAgentId("Gemini CLI", setOf("custom:gemini-cli", "custom:gemini-cli-2")))
    assertEquals("custom:claude", customAgentId("claude", setOf("claude")))
    assertEquals("custom:agent", customAgentId("§§", emptySet()))
  }

  private val builtIn = listOf(AgentDefinitions.claude, AgentDefinitions.codex, AgentDefinitions.replay)

  @Test
  fun `the agents are the built-in ones and then the user's, and no agent of the user takes the place of a built-in one`() {
    val custom = listOf(
      CustomAgent("custom:gemini", "Gemini", listOf("gemini", "--acp")),
      // An id without the mark of a custom agent gets it: it never is the id of a built-in agent.
      CustomAgent("claude", "My Claude", listOf("/opt/claude-acp")),
      CustomAgent("replay", "Replay", listOf("/opt/replay")),
      // The same id twice: the first is the agent.
      CustomAgent("custom:gemini", "Gemini again", listOf("other")),
      // Not an agent: no name, no command, no id.
      CustomAgent("custom:blank", " ", listOf("x")),
      CustomAgent("custom:empty", "Empty", emptyList()),
      CustomAgent(" ", "No id", listOf("x")),
      CustomAgent("custom:", "No id either", listOf("x")),
    )
    val all = mergedAgents(builtIn, custom, emptyList()) { emptyMap() }
    assertEquals(listOf("claude", "codex", "replay", "custom:gemini", "custom:claude", "custom:replay"), all.map { it.id })
    assertEquals(listOf("Claude Code", "Codex", "Replay", "Gemini", "My Claude", "Replay"), all.map { it.name })
    assertSame(AgentDefinitions.claude, all[0])
    assertSame(AgentDefinitions.replay, all[2])
  }

  @Test
  fun `P15D - an agent of the user whose command is a catalogue agent's is that agent, not a second one`() {
    val opencode = AgentDefinitions.byId("opencode")!!
    val custom = listOf(
      CustomAgent("custom:oc", "My OpenCode", listOf("/opt/homebrew/bin/opencode", "acp")),
      CustomAgent("custom:more", "OpenCode with a flag", listOf("opencode", "acp", "--port", "1")),
    )
    val all = mergedAgents(builtIn + opencode, custom, emptyList()) { emptyMap() }
    // A program given by its path is the user's own choice: that agent stays its own (Codex).
    assertEquals(listOf("claude", "codex", "replay", "opencode", "custom:oc", "custom:more"), all.map { it.id })
    val bare = listOf(CustomAgent("custom:oc", "My OpenCode", listOf("opencode", "acp")))
    assertEquals(listOf("claude", "codex", "replay", "opencode"), mergedAgents(builtIn + opencode, bare, emptyList()) { emptyMap() }.map { it.id })
    // A thread made with the user's agent goes on with the catalogue's.
    assertEquals(mapOf("custom:oc" to "opencode"), mergedAliases(builtIn + opencode, bare))
    // Without the catalogue agent among them, the user's agent stays an agent of its own.
    assertEquals(listOf("claude", "codex", "replay", "custom:oc", "custom:more"), mergedAgents(builtIn, custom, emptyList()) { emptyMap() }.map { it.id })
    assertEquals(emptyMap<String, String>(), mergedAliases(builtIn, bare))
  }

  @Test
  fun `an agent of the user that did not change is the same agent after the settings changed`() {
    val gemini = CustomAgent("custom:gemini", "Gemini", listOf("gemini", "--acp"))
    val first = mergedAgents(builtIn, listOf(gemini), emptyList()) { emptyMap() }
    val definition = first.last()
    val second = mergedAgents(builtIn, listOf(gemini, CustomAgent("custom:other", "Other", listOf("other"))), first) { emptyMap() }
    assertSame(definition, second[3])
    // With another command it is another agent.
    val changed = mergedAgents(builtIn, listOf(gemini.copy(command = listOf("gemini", "--experimental-acp"))), second) { emptyMap() }
    assertFalse(changed.last() === definition)
  }

  @Test
  fun `the definition of an agent of the user holds no modes, and the modes a session reports are matched to j3's by name`() {
    val definition = mergedAgents(emptyList(), listOf(CustomAgent("custom:x", "X", listOf("x"))), emptyList()) { emptyMap() }.single()
    // What a new thread can be given ahead of a session: j3's own answers (P15D).
    assertEquals(J3_ANSWERED_MODES, definition.modes)
    assertEquals(emptyMap<PermissionMode, String>(), definition.modeIds)
    assertEquals(
      mapOf(PermissionMode.PLAN to "plan", PermissionMode.SUPERVISED to "default", PermissionMode.AUTO_ACCEPT_EDITS to "acceptEdits", PermissionMode.AUTO to "auto", PermissionMode.FULL_ACCESS to "bypassPermissions"),
      customModeIds(listOf("plan", "default", "acceptEdits", "auto", "bypassPermissions", "yolo")),
    )
    assertEquals(mapOf(PermissionMode.SUPERVISED to "ask", PermissionMode.FULL_ACCESS to "full"), customModeIds(listOf("ask", "full", "edits")))
    assertEquals(emptyMap<PermissionMode, String>(), customModeIds(listOf("careful", "fast")))
  }

  private class Reporting(private val modes: List<String>) : AgentConnection {
    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null, modeIds = modes)
    override fun prompt(text: String): Flow<AgentEvent> = flow { emit(AgentEvent.MessageChunk("hi")); emit(AgentEvent.TurnEnded("end_turn")) }
    override suspend fun answerPermission(requestId: String, choiceId: String?) {}
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String): Boolean = true
    override suspend fun cancel() {}
    override fun close() {}
  }

  @Test
  fun `the modes a session reports reach its thread and not the agent's definition`() = withTempHome {
    agentTest { background ->
      val definition = AgentDefinition("custom:x", "X", learnsModes = true) { Reporting(listOf("default", "acceptEdits")) }
      val store = ThreadStore()
      val id = store.create("/tmp", definition.id, null, "New thread").id
      val session = ThreadSession(id, store, definition, background)
      session.send("hello")
      assertEquals(mapOf(PermissionMode.SUPERVISED to "default", PermissionMode.AUTO_ACCEPT_EDITS to "acceptEdits"), session.reportedModes.value!!.ids)
      assertEquals(J3_ANSWERED_MODES, definition.modes)
    }
  }

  // --- a command that is wrong: the thread is told what, and nothing hangs ------------------------------------------------

  private fun script(folder: Path, text: String): Path {
    val file = folder.resolve("agent.sh")
    Files.writeString(file, "#!/bin/sh\n$text")
    file.toFile().setExecutable(true)
    return file
  }

  private val env = mapOf("PATH" to "/usr/bin:/bin")

  private suspend fun startFailure(agent: CustomAgent, background: kotlinx.coroutines.CoroutineScope, folder: Path, limitMs: Long = 60_000): String? {
    val definition = customDefinition(agent, { env }, limitMs)
    val connection = definition.connect(background)
    return try {
      connection.start(folder)
      null
    }
    catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    }
    catch (e: Exception) {
      // As a thread takes it: whatever the start fails with, its message is what the thread says.
      e.message
    }
    finally {
      connection.close()
    }
  }

  @Test
  fun `a program that is not there is said so, by its name`(@TempDir folder: Path) = agentTest { background ->
    assertEquals("Could not start Gone: /nonexistent/agent was not found.", startFailure(CustomAgent("custom:gone", "Gone", listOf("/nonexistent/agent", "--acp")), background, folder))
    assertEquals("Could not start Gone: no-such-agent-j3 was not found on your PATH.", startFailure(CustomAgent("custom:gone", "Gone", listOf("no-such-agent-j3")), background, folder))
    // A program of that name in the thread's folder is not the agent.
    Files.writeString(folder.resolve("no-such-agent-j3"), "#!/bin/sh\nexit 0\n").toFile().setExecutable(true)
    assertEquals("Could not start Gone: no-such-agent-j3 was not found on your PATH.", startFailure(CustomAgent("custom:gone", "Gone", listOf("no-such-agent-j3")), background, folder))
    assertEquals(
      "Could not start Gone: Give the program by its name or with its full path: ./no-such-agent-j3 would be looked for in each thread's folder.",
      startFailure(CustomAgent("custom:gone", "Gone", listOf("./no-such-agent-j3")), background, folder),
    )
  }

  @Test
  fun `a program found by its name on the PATH is started from there`(@TempDir folder: Path) = agentTest { background ->
    // `false` exits at once with 1: it was found and started.
    assertEquals("Agent process exited (code 1)", startFailure(CustomAgent("custom:f", "False", listOf("false")), background, folder))
  }

  @Test
  fun `a program that exits at once is said so, with its code`(@TempDir folder: Path) = agentTest { background ->
    val program = script(folder, "exit 3\n")
    assertEquals("Agent process exited (code 3)", startFailure(CustomAgent("custom:x", "X", listOf(program.toString())), background, folder))
  }

  @Test
  fun `a program that speaks the protocol and refuses is said so, in its words`(@TempDir folder: Path) = agentTest { background ->
    val program = script(folder, "read line\necho '{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32000,\"message\":\"This build has no ACP mode\"}}'\nsleep 60\n")
    val said = startFailure(CustomAgent("custom:x", "X", listOf(program.toString())), background, folder)
    assertNotNull(said)
    assertTrue(said!!.contains("This build has no ACP mode"), said)
  }

  @Test
  fun `a program that speaks nonsense is given up on and stopped`(@TempDir folder: Path) = agentTest { background ->
    val pid = folder.resolve("pid")
    val program = script(folder, "echo \$\$ > '$pid'\necho hello\necho 'I am not an agent'\necho '{\"x\":1}'\nexec sleep 60\n")
    val started = System.nanoTime()
    val said = startFailure(CustomAgent("custom:x", "Chatty", listOf(program.toString())), background, folder, limitMs = 1_500)
    assertEquals("Chatty did not answer as an agent does within 1 s. Check its command in Settings.", said)
    assertTrue((System.nanoTime() - started) / 1_000_000 < 15_000)
    kotlinx.coroutines.delay(2_500)
    val id = Files.readString(pid).trim().toLong()
    assertFalse(ProcessHandle.of(id).map { it.isAlive }.orElse(false), "the program still runs")
  }

  /** An agent whose start takes [beforeMs] until [from] is completed, then [afterMs], or for ever when that is null. */
  private class Timed(private val from: CompletableDeferred<Unit>, private val beforeMs: Long, private val afterMs: Long?) :
    AgentConnection {
    val closes = AtomicInteger()
    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit): SessionInfo {
      delay(beforeMs)
      from.complete(Unit)
      delay(afterMs ?: Long.MAX_VALUE)
      return SessionInfo("timed", emptyList(), null)
    }
    override fun prompt(text: String): Flow<AgentEvent> = flow {}
    override suspend fun answerPermission(requestId: String, choiceId: String?) {}
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String) = true
    override suspend fun cancel() {}
    override fun close() {
      closes.incrementAndGet()
    }
  }

  @Test
  fun `a start limit counts from the end of the download`() = agentTest {
    // A download that takes longer than the limit is not counted.
    val downloaded = CompletableDeferred<Unit>()
    assertEquals("timed", StartLimit(Timed(downloaded, 600, 50), 300, "too long", downloaded).start(Path.of("/tmp")).sessionId)
    // A start that answers nothing after the download is given up on, and closed.
    val fetched = CompletableDeferred<Unit>()
    val silent = Timed(fetched, 0, null)
    val error = runCatching { StartLimit(silent, 300, "too long", fetched).start(Path.of("/tmp")) }.exceptionOrNull()
    assertEquals("too long", error?.message)
    assertEquals(1, silent.closes.get())
  }

  @Test
  fun `a start limit passes on the own turns of its connection`() = agentTest {
    val turn = object : OwnTurn {
      override val startedAt = 7L
      override val events: Flow<AgentEvent> = flow { emit(AgentEvent.MessageChunk("ended")) }
      override val endedBy: String? = null
      override fun end(reason: String) {}
    }
    val waking = object : AgentConnection by Timed(CompletableDeferred(), 0, 0) {
      override val ownTurnSignals: Flow<Unit> = flow { emit(Unit) }
      override fun takeOwnTurn(): OwnTurn = turn
    }
    val limited = StartLimit(waking, 300, "too long")
    assertEquals(listOf(Unit), limited.ownTurnSignals.toList())
    assertSame(turn, limited.takeOwnTurn())
    // A connection that has no own turns gives none.
    val plain = StartLimit(Timed(CompletableDeferred(), 0, 0), 300, "too long")
    assertEquals(emptyList<Unit>(), plain.ownTurnSignals.toList())
    assertNull(plain.takeOwnTurn())
  }

  @Test
  fun `a start limit passes on the steps of background subagents of its connection, and the end of one`() = agentTest {
    val step = AgentEvent.ToolCallStarted("step-1", "sleep 12", "execute", parent = "agent-1")
    val ended = java.util.concurrent.CopyOnWriteArrayList<String>()
    val behind = object : AgentConnection by Timed(CompletableDeferred(), 0, 0) {
      override val backgroundSteps: Flow<AgentEvent> = flow { emit(step) }
      override fun backgroundAgentEnded(callId: String, last: (Long) -> Unit) { ended += callId; last(7) }
    }
    val limited = StartLimit(behind, 300, "too long")
    assertEquals(listOf<AgentEvent>(step), limited.backgroundSteps.toList())
    var last = 0L
    limited.backgroundAgentEnded("agent-1") { last = it }
    assertEquals(7L, last)
    assertEquals(listOf("agent-1"), ended.toList())
    // A connection that has no such steps gives none.
    val plain = StartLimit(Timed(CompletableDeferred(), 0, 0), 300, "too long")
    assertEquals(emptyList<AgentEvent>(), plain.backgroundSteps.toList())
    plain.backgroundAgentEnded("agent-1")
  }

  @Test
  fun `an agent of the user is looked for and never started by a probe`(@TempDir folder: Path) = agentTest { background ->
    val ran = folder.resolve("ran")
    val program = script(folder, "touch '$ran'\n")
    val there = customDefinition(CustomAgent("custom:x", "X", listOf(program.toString())), { env })
    assertEquals(AgentState(true, null, null, "not started until a thread uses it"), AgentProbe().probe(there))
    assertEquals("Found · not started until a thread uses it", agentStateLine(AgentProbe().probe(there)))
    assertFalse(Files.exists(ran))
    val byName = customDefinition(CustomAgent("custom:sh", "Sh", listOf("sh")), { env })
    assertTrue(AgentProbe().probe(byName).found)
    val gone = customDefinition(CustomAgent("custom:gone", "Gone", listOf("no-such-agent-j3")), { env })
    assertEquals(AgentState(false, null, null, "no-such-agent-j3 was not found on your PATH."), AgentProbe().probe(gone))
  }

  // --- a thread whose agent is gone -----------------------------------------------------------------------------------------

  @Test
  fun `a thread whose agent is not known says so and sends nothing`() = withTempHome {
    agentTest { background ->
      assertEquals("This thread's agent \"custom:gone\" is not set up on this machine", missingAgentNotice("custom:gone"))
      val store = ThreadStore()
      val id = store.create("/tmp", "custom:gone", null, "Old thread").id
      val definition = missingAgent("custom:gone") { null }
      assertEquals("custom:gone", definition.id)
      ThreadSession(id, store, definition, background).send("hello")
      val notices = store.transcript(id).filterIsInstance<TranscriptItem.Notice>()
      assertEquals(listOf("This thread's agent \"custom:gone\" is not set up on this machine"), notices.filter { it.isError }.map { it.text })
      assertTrue(store.transcript(id).none { it is TranscriptItem.AgentMessage })
    }
  }

  @Test
  fun `an agent that is set up again answers in the thread that missed it`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", "custom:back", null, "Old thread").id
      var known: AgentDefinition? = null
      val session = ThreadSession(id, store, missingAgent("custom:back") { known }, background)
      known = AgentDefinition("custom:back", "Back") { Reporting(emptyList()) }
      session.send("hello")
      assertEquals(listOf("hi"), store.transcript(id).filterIsInstance<TranscriptItem.AgentMessage>().map { it.text })
    }
  }

  // --- after the review ------------------------------------------------------------------------------------------------

  private fun answering(text: String) = object : AgentConnection {
    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s-$text", emptyList(), null)
    override fun prompt(text0: String): Flow<AgentEvent> = flow { emit(AgentEvent.MessageChunk(text)); emit(AgentEvent.TurnEnded("end_turn")) }
    override suspend fun answerPermission(requestId: String, choiceId: String?) {}
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String): Boolean = true
    override suspend fun cancel() {}
    override fun close() {}
  }

  @Test
  fun `a session that is open goes by the agent as the settings have it now - changed, removed, or back`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", "custom:x", null, "Thread").id
      val first = AgentDefinition("custom:x", "X") { answering("first command") }
      var now: AgentDefinition? = first
      val session = ThreadSession(id, store, first, background, currentAgent = { now })
      fun answers() = store.transcript(id).filterIsInstance<TranscriptItem.AgentMessage>().map { it.text }
      session.send("one")
      assertEquals(listOf("first command"), answers())
      // The user changed its command: the old program does not answer any more.
      now = AgentDefinition("custom:x", "X") { answering("second command") }
      session.send("two")
      assertEquals(listOf("first command", "second command"), answers())
      // The user removed it: nobody answers, and the thread says who is missing.
      now = null
      session.send("three")
      assertEquals(listOf("first command", "second command"), answers())
      assertEquals(missingAgentNotice("custom:x"), store.transcript(id).filterIsInstance<TranscriptItem.Notice>().last { it.isError }.text)
      now = first
      session.send("four")
      assertEquals(listOf("first command", "second command", "first command"), answers())
    }
  }

  @Test
  fun `P15D - a thread in a mode its agent does not report keeps it, as j3's own answers, when the agent has an asking mode`() = withTempHome {
    agentTest { background ->
      val definition = AgentDefinition("custom:x", "X", learnsModes = true) { Reporting(listOf("default", "acceptEdits")) }
      val store = ThreadStore()
      val id = store.create("/tmp", definition.id, null, "Thread", permissionMode = PermissionMode.FULL_ACCESS).id
      ThreadSession(id, store, definition, background).send("hello")
      assertEquals(PermissionMode.FULL_ACCESS, store.get(id)!!.permissionMode)
      // Auto it does not report: back to Supervised.
      val auto = store.create("/tmp", definition.id, null, "Thread", permissionMode = PermissionMode.AUTO).id
      ThreadSession(auto, store, definition, background).send("hello")
      assertEquals(PermissionMode.SUPERVISED, store.get(auto)!!.permissionMode)
      // A mode it does report stays.
      val kept = store.create("/tmp", definition.id, null, "Thread", permissionMode = PermissionMode.AUTO_ACCEPT_EDITS).id
      ThreadSession(kept, store, definition, background).send("hello")
      assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, store.get(kept)!!.permissionMode)
    }
  }

  @Test
  fun `a key in a header is a key, and a probe does not repeat one`() = agentTest { _ ->
    val secret = "j3 does not keep keys or tokens. Set it in your shell's environment and leave it out of the command."
    assertEquals(secret, customAgentProblem("X", listOf("agent", "--header", "Authorization: Bearer sk-123")))
    assertEquals(secret, customAgentProblem("X", listOf("agent", "-H", "authorization=sk-123")))
    assertEquals(secret, customAgentProblem("X", listOf("agent", "--header=X-Auth: bearer sk-123")))
    assertNull(customAgentProblem("X", listOf("agent", "--header", "Accept: text/plain")))
    assertTrue(carriesSecret(listOf("OPENAI_API_KEY=sk-123", "agent")))
    assertFalse(carriesSecret(listOf("agent", "--acp")))
    val state = AgentProbe().probe(customDefinition(CustomAgent("custom:k", "K", listOf("OPENAI_API_KEY=sk-123", "agent")), { env }))
    assertEquals(AgentState(false, null, null, secret), state)
  }

  @Test
  fun `a name that a shell joins over the end of a line is the name it checks`() {
    // The shell takes a backslash at the end of a line away, with the end of the line: these say `--api-key`.
    assertTrue(carriesSecret(listOf("sh", "-c", "agent --api-\\\nkey sk-123")))
    assertTrue(carriesSecret(listOf("sh", "-c", "OPENAI_API_\\\nKEY=sk-123 agent")))
    assertTrue(carriesSecret(listOf("bash", "-lc", "agent \"--api-\\\nkey\" sk-123")))
    // Joined, these name no key.
    assertFalse(carriesSecret(listOf("sh", "-c", "agent --verbose \\\n --acp")))
  }

  @Test
  fun `a key in a header of any name is a key`() {
    // Stands for a key. It is no key of anything.
    val fake = "sk-FAKE-not-a-key-0000"
    assertTrue(carriesSecret(listOf("agent", "--header", "X-API-Key: $fake")))
    assertTrue(carriesSecret(listOf("agent", "-H", "x-auth-token:$fake")))
    assertTrue(carriesSecret(listOf("agent", "--header=X-Api-Key: $fake")))
    assertTrue(carriesSecret(listOf("agent", "-H", "Cookie: session=$fake")))
    assertFalse(carriesSecret(listOf("agent", "--header", "Accept: text/plain")))
    assertFalse(carriesSecret(listOf("agent", "--header", "Content-Type: application/json")))
    // A name alone carries nothing.
    assertFalse(carriesSecret(listOf("agent", "--header", "X-API-Key:")))
  }

  @Test
  fun `a key in the script of a shell is a key`() {
    val fake = "sk-FAKE-not-a-key-0000"
    assertTrue(carriesSecret(listOf("/bin/sh", "-c", "agent --api-key $fake")))
    assertTrue(carriesSecret(listOf("bash", "-lc", "OPENAI_API_KEY=$fake exec agent --acp")))
    assertTrue(carriesSecret(listOf("/usr/bin/env", "FOO=1", "zsh", "-c", "agent --header 'X-API-Key: $fake'")))
    assertTrue(carriesSecret(listOf("env", "sh", "-c", "export MY_TOKEN=$fake; agent")))
    // A script inside a script.
    assertTrue(carriesSecret(listOf("sh", "-c", "bash -c 'agent --password $fake'")))
    // A script with a quote that is not closed is read word by word.
    assertTrue(carriesSecret(listOf("sh", "-c", "agent --api-key $fake 'oops")))
    assertFalse(carriesSecret(listOf("/bin/sh", "-c", "exec agent --acp")))
    assertFalse(carriesSecret(listOf("bash", "-lc", "cd tools && ./agent --model fast")))
    assertEquals(
      "j3 does not keep keys or tokens. Set it in your shell's environment and leave it out of the command.",
      customAgentProblem("X", listOf("/bin/sh", "-c", "agent --api-key $fake")),
    )
  }

  @Test
  fun `a key in a script is found behind the options of the shell and next to a separator`() {
    val fake = "sk-FAKE-not-a-key-0000"
    assertTrue(carriesSecret(listOf("bash", "-o", "pipefail", "-c", "exec agent --api-key $fake")))
    assertTrue(carriesSecret(listOf("bash", "-cl", "exec agent --api-key $fake")))
    assertTrue(carriesSecret(listOf("sh", "-c", "MODE=fast;OPENAI_API_KEY=$fake exec agent")))
    assertTrue(carriesSecret(listOf("sh", "-c", "cd /tmp&&MY_TOKEN=$fake agent|tee log")))
    assertTrue(carriesSecret(listOf("sh", "-c", "(API_KEY=$fake agent)")))
    // A separator inside quotes parts nothing.
    assertFalse(carriesSecret(listOf("sh", "-c", "agent --note 'a;b=c'")))
  }

  @Test
  fun `a name of a variable in the place of a key is no key`() {
    val fake = "sk-FAKE-not-a-key-0000"
    assertFalse(carriesSecret(listOf("sh", "-c", "exec agent --api-key \"\$OPENAI_API_KEY\"")))
    assertFalse(carriesSecret(listOf("sh", "-c", "exec agent --api-key=\${OPENAI_API_KEY}")))
    assertFalse(carriesSecret(listOf("sh", "-c", "MY_TOKEN=\$OTHER_TOKEN exec agent")))
    assertFalse(carriesSecret(listOf("sh", "-c", "agent --header \"X-API-Key: \$KEY\" --header \"Authorization: Bearer \$TOKEN\"")))
    // A value beside the name of a variable is a value.
    assertTrue(carriesSecret(listOf("sh", "-c", "exec agent --api-key \"\${OPENAI_API_KEY:-$fake}\"")))
    assertTrue(carriesSecret(listOf("sh", "-c", "exec agent --api-key \$X$fake")))
    assertTrue(carriesSecret(listOf("sh", "-c", "agent --header \"Authorization: Bearer $fake\"")))
  }

  @Test
  fun `a wrapper does not find a program in the thread's folder through a PATH entry that is not whole`(@TempDir folder: Path) = agentTest { background ->
    val ran = folder.resolve("ran")
    Files.writeString(folder.resolve("my-agent-j3"), "#!/bin/sh\n/usr/bin/touch '$ran'\n").toFile().setExecutable(true)
    // The last three leave no whole folder: an empty PATH would mean the thread's folder again.
    for (path in listOf(".:/usr/bin:/bin", ":/usr/bin:/bin", "/usr/bin::/bin", "/usr/bin:/bin:", "bin/..:/usr/bin:/bin", ".", ":", "")) {
      val definition = customDefinition(CustomAgent("custom:w", "Wrapped", listOf("/usr/bin/env", "my-agent-j3")), { mapOf("PATH" to path) }, 10_000)
      val connection = definition.connect(background)
      val said = try { connection.start(folder); null } catch (e: IllegalStateException) { e.message } finally { connection.close() }
      // `env` says that it found no such program.
      assertEquals("Agent process exited (code 127)", said, path)
      assertFalse(Files.exists(ran), "the program of the thread's folder ran with PATH=$path")
    }
  }

  @Test
  fun `the PATH an agent of the user gets has whole folders only`() {
    assertEquals(mapOf("PATH" to "/usr/bin:/bin", "HOME" to "/h"), withWholePath(mapOf("PATH" to ".:/usr/bin::bin:/bin:", "HOME" to "/h")))
    // Never an empty PATH: that one names the folder the program is started in.
    for (none in listOf(".", ":", "", "bin:./tools")) assertEquals(mapOf("PATH" to "/usr/bin:/bin"), withWholePath(mapOf("PATH" to none)), none)
    // Without a PATH of its own the program would get j3's: that one is given, with whole folders only.
    val given = withWholePath(emptyMap())["PATH"]
    assertNotNull(given)
    assertTrue(given!!.split(":").all { it.startsWith("/") }, given)
  }

  @Test
  fun `the program is the first word as it was typed`(@TempDir folder: Path) = agentTest { background ->
    assertEquals("Could not start X: /bin/sh  was not found.", startFailure(CustomAgent("custom:x", "X", listOf("/bin/sh ")), background, folder))
  }

  @Test
  fun `customModeIds maps Antigravity plan and accept-edits without mapping Supervised to accept-edits`() {
    val mapped = customModeIds(listOf("default", "accept-edits", "auto", "plan"))
    assertEquals(
      mapOf(
        PermissionMode.SUPERVISED to "default",
        PermissionMode.AUTO_ACCEPT_EDITS to "accept-edits",
        PermissionMode.AUTO to "auto",
        PermissionMode.PLAN to "plan",
      ),
      mapped,
    )
    // An agent that reports accept-edits alone never maps Supervised to it.
    val noAsk = customModeIds(listOf("accept-edits"))
    assertNull(noAsk[PermissionMode.SUPERVISED])
    assertEquals("accept-edits", noAsk[PermissionMode.AUTO_ACCEPT_EDITS])
    // An agent with unknown modes maps nothing.
    assertTrue(customModeIds(listOf("mystery-mode")).isEmpty())
    assertTrue(j3.agents.acp.isKnownMode("accept-edits"))
  }
}
