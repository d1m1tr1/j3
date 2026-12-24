package j3.agents

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class AgentProbeTest {
  private fun handshake(
    later: String = "its adapter comes later", offers: (suspend (Map<String, String>, List<String>) -> Boolean?)? = null, command: suspend (Map<String, String>) -> List<String>?,
  ) = mapOf("PATH" to "/usr/bin:/bin").let { env -> ProbeWay.Handshake(later, { ProbeStart(env, command(env)) }, offers) }

  private fun agent(command: suspend (Map<String, String>) -> List<String>?) = AgentDefinition(
    "fake", "Fake", probe = handshake(later = "its adapter comes later", command = command),
  ) { error("a probe makes no connection") }

  private fun probe(definition: AgentDefinition, limitMs: Long = 20_000): AgentState = runBlocking { withTimeout(30_000) { AgentProbe(limitMs).probe(definition) } }

  private fun script(folder: Path, text: String): List<String> {
    val file = folder.resolve("agent.sh")
    Files.writeString(file, text)
    return listOf("/bin/sh", file.toString())
  }

  /** The processes whose ids a script wrote into [file], one a line, that are still there. */
  private fun alive(file: Path): List<Long> =
    Files.readAllLines(file).mapNotNull { it.trim().toLongOrNull() }.filter { pid -> ProcessHandle.of(pid).map { it.isAlive }.orElse(false) }

  private fun pids(file: Path): Int = if (Files.exists(file)) Files.readAllLines(file).count { it.trim().toLongOrNull() != null } else 0

  @Test
  fun `the line says whether the agent is there, its version, and whether it is signed in`() {
    assertEquals("Found · signed in", agentStateLine(AgentState(true, null, true, "")))
    assertEquals("Found · not signed in", agentStateLine(AgentState(true, null, false, "")))
    assertEquals("Not installed", agentStateLine(AgentState(false, null, null, "npx was not found")))
    // The version of the answer can be the adapter's: only the program's own is said.
    assertEquals("Found · signed in", agentStateLine(AgentState(true, "0.112.0", true, "")))
    assertEquals("Found · 2.1.357 · sign-in not checked", agentStateLine(AgentState(true, "0.112.0", null, "sign-in not checked"), "2.1.357"))
    assertEquals("Found · sign-in not checked", agentStateLine(AgentState(true, null, null, "")))
    // What went wrong stands where the sign-in would.
    assertEquals("Found · exited before it answered (code 3)", agentStateLine(AgentState(true, null, null, "exited before it answered (code 3)")))
  }

  private fun program(folder: Path, name: String, text: String): Path =
    Files.writeString(Files.createDirectories(folder).resolve(name), text).also { it.toFile().setExecutable(true) }

  private fun cli(agentId: String, env: Map<String, String>, located: String?): j3.settings.CliInfo? = runBlocking { withTimeout(30_000) { AgentProbe().cli(agentId, env, located)?.copy(program = null) } }

  @Test
  fun `the vendor's program is found on PATH and asked for its version, of which only a version-shaped word is kept`(@TempDir dir: Path) {
    val bin = dir.resolve("bin")
    val claude = program(bin, "claude", "#!/bin/sh\n[ \"$1\" = --version ] && echo '2.4.1 (Claude Code) for someone@example.com'\n")
    val env = mapOf("PATH" to "$bin:/usr/bin:/bin")
    assertEquals(j3.settings.CliInfo(claude.toString(), "2.4.1", located = false), cli("claude", env, null))
    // A program that prints no version is found all the same; one that is not there is not.
    program(bin, "codex", "#!/bin/sh\necho sk-0123456789abcdef0123456789abcdef\n")
    assertEquals(j3.settings.CliInfo(bin.resolve("codex").toString(), null, located = false), cli("codex", env, null))
    assertEquals(j3.settings.CliInfo(null, null, located = false), cli("claude", mapOf("PATH" to dir.resolve("empty").toString()), null))
    // An agent with no vendor's program of its own has nothing to look for.
    assertEquals(null, cli("replay", env, null))
    assertEquals(null, cli("custom:x", env, null))
  }

  @Test
  fun `a located program is the one that is asked, and one that has gone is said to be located and not started`(@TempDir dir: Path) {
    val bin = dir.resolve("bin")
    program(bin, "claude", "#!/bin/sh\necho 1.0.0\n")
    val other = program(dir.resolve("other"), "claude-nightly", "#!/bin/sh\necho 'claude 3.0.0-beta.2'\n")
    val env = mapOf("PATH" to "$bin:/usr/bin:/bin")
    assertEquals(j3.settings.CliInfo(other.toString(), "3.0.0-beta.2", located = true), cli("claude", env, other.toString()))
    val gone = dir.resolve("gone/claude").toString()
    assertEquals(j3.settings.CliInfo(gone, null, located = true, gone = true), cli("claude", env, gone))
    // Not an executable file: located, and never started.
    val plain = Files.writeString(dir.resolve("plain"), "echo 9.9.9\n").toString()
    assertEquals(j3.settings.CliInfo(plain, null, located = true, gone = true), cli("claude", env, plain))
  }

  @Test
  fun `Codex on b0788fc268 - what a program started before it printed its version and ended is stopped too`(@TempDir dir: Path) {
    val pids = dir.resolve("pids")
    val wrapper = program(dir.resolve("bin"), "claude", "#!/bin/sh\nsleep 60 >/dev/null 2>&1 &\necho $! >> '$pids'\nsleep 0.4\necho 2.0.0\n")
    assertEquals(j3.settings.CliInfo(wrapper.toString(), "2.0.0", located = true), cli("claude", mapOf("PATH" to "/usr/bin:/bin"), wrapper.toString()))
    // Started twice, for its version and for its help: each time what it started is stopped.
    assertEquals(2, pids(pids))
    assertEquals(emptyList<Long>(), alive(pids))
  }

  @Test
  fun `Codex on b0788fc268 - the handshake of a check runs with the folder of the program that is held first on PATH`(@TempDir dir: Path) {
    val held = program(dir.resolve("held"), "claude", "#!/bin/sh\n")
    var seen: String? = null
    val definition = AgentDefinition("claude", "Fake", probe = ProbeWay.Handshake("later", { programs ->
      val env = j3.settings.withProgram(mapOf("PATH" to "/usr/bin:/bin"), j3.settings.programOf(programs.orEmpty(), "claude"))
      seen = env["PATH"]
      ProbeStart(env, null)
    })) { error("a probe makes no connection") }
    runBlocking { withTimeout(30_000) { AgentProbe().probe(definition, held = listOf(j3.settings.AgentProgram("claude", held.toString()))) } }
    assertEquals("${dir.resolve("held")}:/usr/bin:/bin", seen)
    runBlocking { withTimeout(30_000) { AgentProbe().probe(definition) } }
    assertEquals("/usr/bin:/bin", seen)
  }

  @Test
  fun `Codex on bcbf119 - the version of the stored program is asked with --version only, never --help`(@TempDir dir: Path) {
    val asked = dir.resolve("asked")
    val claude = program(dir.resolve("bin"), "claude", "#!/bin/sh\necho \"$1\" >> '$asked'\n[ \"$1\" = --version ] && echo 2.4.1\n")
    val version = runBlocking { withTimeout(30_000) { AgentProbe().version("claude", mapOf("PATH" to "/usr/bin:/bin"), claude.toString()) } }
    assertEquals("2.4.1", version)
    assertEquals(listOf("--version"), Files.readAllLines(asked))
    // No program of its own, none found, or one that has gone: no version.
    assertEquals(null, runBlocking { AgentProbe().version("replay", mapOf("PATH" to "/usr/bin:/bin"), null) })
    assertEquals(null, runBlocking { AgentProbe().version("claude", mapOf("PATH" to dir.resolve("empty").toString()), null) })
    assertEquals(null, runBlocking { AgentProbe().version("claude", mapOf("PATH" to "/usr/bin:/bin"), dir.resolve("gone/claude").toString()) })
  }

  @Test
  fun `models are read from the program's models command`(@TempDir dir: Path) {
    val asked = dir.resolve("asked")
    val input = dir.resolve("input")
    val agy = program(dir.resolve("bin"), "agy", "#!/bin/sh\necho \"$# $*\" >> '$asked'\ncat > '$input'\n" +
                                                  "[ \"$1\" = models ] || exit 3\nprintf 'a-low\\tA (Low)\\na-high\\tA (High)\\n'\n")
    val printed = runBlocking { withTimeout(30_000) { AgentProbe().modelsOf("antigravity", mapOf("PATH" to "/usr/bin:/bin"), agy.toString()) } }
    assertEquals("a-low\tA (Low)\na-high\tA (High)\n", printed)
    assertEquals(listOf("1 models"), Files.readAllLines(asked))
    assertEquals(0L, Files.size(input))
    // No program of its own, none found, or one that has gone: nothing.
    assertEquals(null, runBlocking { AgentProbe().modelsOf("replay", mapOf("PATH" to "/usr/bin:/bin"), null) })
    assertEquals(null, runBlocking { AgentProbe().modelsOf("antigravity", mapOf("PATH" to dir.resolve("empty").toString()), null) })
    assertEquals(null, runBlocking { AgentProbe().modelsOf("antigravity", mapOf("PATH" to "/usr/bin:/bin"), dir.resolve("gone/agy").toString()) })
  }

  @Test
  fun `Codex on 35e6eb4 - agy models is read only from a run that ended with 0, and whole`(@TempDir dir: Path) {
    val env = mapOf("PATH" to "/usr/bin:/bin")
    // A row that could be kept, then a failed end: no list.
    val failed = program(dir.resolve("failed"), "agy", "#!/bin/sh\nprintf 'a-low\\tA (Low)\\n'\nexit 1\n")
    assertEquals(null, runBlocking { withTimeout(30_000) { AgentProbe().modelsOf("antigravity", env, failed.toString()) } })
    // A list longer than 64 KiB is cut: a part of it is no list.
    val long = program(dir.resolve("long"), "agy", "#!/bin/sh\ni=0\nwhile [ \$i -lt 5000 ]; do printf 'model-%05d\\tModel %05d\\n' \$i \$i; i=\$((i+1)); done\n")
    assertEquals(null, runBlocking { withTimeout(30_000) { AgentProbe().modelsOf("antigravity", env, long.toString()) } })
  }

  @Test
  fun `Codex on 9cc096b - agy models counts only when its output and its end both come within the limit`(@TempDir dir: Path) {
    val env = mapOf("PATH" to "/usr/bin:/bin")
    // A row, its output closed in time, and an end with 0 after the limit: no list.
    val late = program(dir.resolve("late"), "agy", "#!/bin/sh\nprintf 'a-low\\tA (Low)\\n'\nexec 1>&-\nsleep 1\nexit 0\n")
    assertEquals(null, runBlocking { withTimeout(30_000) { AgentProbe().modelsOf("antigravity", env, late.toString(), limitMs = 300) } })
    // One that ends in time still gives its text.
    val fast = program(dir.resolve("fast"), "agy", "#!/bin/sh\nprintf 'a-low\\tA (Low)\\n'\n")
    assertEquals("a-low\tA (Low)\n", runBlocking { withTimeout(30_000) { AgentProbe().modelsOf("antigravity", env, fast.toString(), limitMs = 3_000) } })
  }

  @Test
  fun `agy conversations list is read whole and only from a run that ended with 0`(@TempDir dir: Path) {
    val asked = dir.resolve("asked")
    val env = mapOf("PATH" to "/usr/bin:/bin")
    val agy = program(dir.resolve("bin"), "agy", "#!/bin/sh\necho \"$# $*\" >> '$asked'\nprintf 'T1\\tc-1\\n'\n")
    assertEquals("T1\tc-1\n", runBlocking { withTimeout(30_000) { AgentProbe().conversationsOf("antigravity", env, agy.toString()) } })
    assertEquals(listOf("2 conversations list"), Files.readAllLines(asked))
    // A run that failed, as one that is not signed in, gives no list.
    val failed = program(dir.resolve("failed"), "agy", "#!/bin/sh\nprintf 'T1\\tc-1\\n'\nexit 1\n")
    assertEquals(null, runBlocking { withTimeout(30_000) { AgentProbe().conversationsOf("antigravity", env, failed.toString()) } })
    // A list longer than 64 KiB is cut: a part of it is no list.
    val long = program(dir.resolve("long"), "agy", "#!/bin/sh\ni=0\nwhile [ \$i -lt 5000 ]; do printf 'Title %05d\\tconversation-%05d\\n' \$i \$i; i=\$((i+1)); done\n")
    assertEquals(null, runBlocking { withTimeout(30_000) { AgentProbe().conversationsOf("antigravity", env, long.toString()) } })
  }

  @Test
  fun `an agy that does not answer in time gives nothing`(@TempDir dir: Path) {
    val agy = program(dir.resolve("bin"), "agy", "#!/bin/sh\nprintf 'a-low\\tA (Low)\\n'\nsleep 60\n")
    val began = System.nanoTime()
    val printed = runBlocking { withTimeout(30_000) { AgentProbe().modelsOf("antigravity", mapOf("PATH" to "/usr/bin:/bin"), agy.toString(), limitMs = 300) } }
    assertEquals(null, printed)
    assertTrue((System.nanoTime() - began) / 1_000_000 < 15_000)
  }

  @Test
  fun `a program that does not answer in time is stopped with what it started, and is found with no version`(@TempDir dir: Path) {
    val pids = dir.resolve("pids")
    val slow = program(dir.resolve("bin"), "claude", "#!/bin/sh\necho $$ >> '$pids'\nsleep 60 &\necho $! >> '$pids'\nwait\n")
    val began = System.nanoTime()
    val info = runBlocking { withTimeout(30_000) { AgentProbe().cli("claude", mapOf("PATH" to "/usr/bin:/bin"), slow.toString(), limitMs = 3_000)?.copy(program = null) } }
    assertEquals(j3.settings.CliInfo(slow.toString(), null, located = true), info)
    // Both were there to be stopped: the program and what it started.
    assertEquals(2, pids(pids))
    assertTrue((System.nanoTime() - began) / 1_000_000 < 15_000)
    assertEquals(emptyList<Long>(), alive(pids))
  }

  @Test
  fun `P15C - a catalogue agent whose help names no ACP mode is never started with its ACP words`(@TempDir dir: Path) {
    val bin = dir.resolve("bin")
    val started = dir.resolve("started")
    // As agy 1.2.6: the usage goes to stderr, and any other start is noted.
    program(bin, "agy", "#!/bin/sh\n[ \"\$1\" = --version ] && exit 0\nfor a in \"$@\"; do if [ \"\$a\" = --help ]; then echo 'Usage of agy:' >&2; echo 'Available subcommands:' >&2; echo '  agent  List agents' >&2; exit 2; fi; done\necho \"$@\" >> '$started'\n")
    val entry = AGENT_CATALOG.first { it.id == "antigravity" }
    val definition = catalogDefinition(entry, { AgentProgramFinder({ mapOf("PATH" to "$bin:/usr/bin:/bin") }) })!!
    assertEquals(AgentState(true, null, null, NO_ACP_MODE), probe(definition))
    assertFalse(Files.exists(started), "agy acp was never started")
  }

  @Test
  fun `P15D Codex - a help that does not answer in time says the check failed, never that an update adds ACP`(@TempDir dir: Path) {
    val bin = dir.resolve("bin")
    val started = dir.resolve("started")
    program(bin, "agy", "#!/bin/sh\n[ \"\$1\" = --version ] && exit 0\nfor a in \"$@\"; do if [ \"\$a\" = --help ]; then exec sleep 30; fi; done\necho \"$@\" >> '$started'\n")
    val definition = catalogDefinition(AGENT_CATALOG.first { it.id == "antigravity" }, { AgentProgramFinder({ mapOf("PATH" to "$bin:/usr/bin:/bin") }) })!!
    assertEquals(AgentState(true, null, null, HELP_CHECK_FAILED), probe(definition))
    assertFalse(Files.exists(started), "agy acp was never started")
    val failure = runBlocking {
      withTimeout(30_000) {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        try { runCatching { definition.connect(scope).start(dir, null) {} }.exceptionOrNull() } finally { scope.coroutineContext[kotlinx.coroutines.Job]?.cancel() }
      }
    }
    assertEquals("Antigravity did not answer when asked for its help. Try again.", failure?.message?.substringAfter(": "))
  }

  @Test
  fun `P15C Codex - a thread never starts a catalogue agent with its ACP words when its help does not name them`(@TempDir dir: Path) {
    val bin = dir.resolve("bin")
    val started = dir.resolve("started")
    program(bin, "agy", "#!/bin/sh\n[ \"\$1\" = --version ] && exit 0\nfor a in \"$@\"; do if [ \"\$a\" = --help ]; then echo 'Usage of agy:' >&2; echo 'Available subcommands:' >&2; echo '  agent  List agents' >&2; exit 2; fi; done\necho \"$@\" >> '$started'\n")
    val definition = catalogDefinition(AGENT_CATALOG.first { it.id == "antigravity" }, { AgentProgramFinder({ mapOf("PATH" to "$bin:/usr/bin:/bin") }) })!!
    val failure = runBlocking {
      withTimeout(30_000) {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        try { runCatching { definition.connect(scope).start(dir, null) {} }.exceptionOrNull() } finally { scope.coroutineContext[kotlinx.coroutines.Job]?.cancel() }
      }
    }
    assertEquals("Antigravity has no ACP mode in this version. Update it, then try again.", failure?.message?.substringAfter(": "))
    assertFalse(Files.exists(started), "agy acp was never started")
  }

  @Test
  fun `P15C - Antigravity as its page describes it - agy acp --help names the server, and agy acp answers initialize, with no other flag`(@TempDir dir: Path) {
    val bin = dir.resolve("bin")
    val seen = dir.resolve("seen")
    program(bin, "agy", "#!/bin/sh\necho \"$@\" >> '$seen'\n" +
                        "if [ \"$1 $2\" = \"acp --help\" ]; then printf 'Usage: agy acp [flags]\\n\\nStart the Agent Client Protocol (ACP) stdio server\\n'; exit 0; fi\n" +
                        "[ \"$*\" = acp ] || exit 9\nread line\necho '{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":1,\"agentInfo\":{\"name\":\"Antigravity ACP Server\",\"version\":\"1.3.0\"}}}'\nsleep 30\n")
    val definition = catalogDefinition(AGENT_CATALOG.first { it.id == "antigravity" }, { AgentProgramFinder({ mapOf("PATH" to "$bin:/usr/bin:/bin") }) })!!
    assertEquals(AgentState(true, "1.3.0", null, SIGN_IN_NOT_CHECKED), probe(definition))
    // Asked for its help, started as `agy acp` alone, then checked for sign-in with `login --status`: no key, no skipping of permissions.
    assertEquals(listOf("--version", "acp --help", "acp", "login --status"), Files.readAllLines(seen))
  }

  @Test
  fun `P15C - a catalogue agent whose help names its ACP words gets the handshake`(@TempDir dir: Path) {
    val bin = dir.resolve("bin")
    program(bin, "opencode", "#!/bin/sh\nif [ \"$1 $2\" = \"acp --help\" ]; then echo 'Usage: opencode acp   start ACP server'; exit 0; fi\n" +
                             "[ \"$1\" = acp ] || exit 9\nread line\necho '{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":1,\"agentInfo\":{\"version\":\"1.4.0\"}}}'\nsleep 30\n")
    val definition = catalogDefinition(AGENT_CATALOG.first { it.id == "opencode" }, { AgentProgramFinder({ mapOf("PATH" to "$bin:/usr/bin:/bin") }) })!!
    assertEquals(AgentState(true, "1.4.0", null, SIGN_IN_NOT_CHECKED), probe(definition))
  }

  @Test
  fun `Replay is there, with no version and no sign-in to check`() {
    assertEquals(AgentState(true, null, null, "part of j3"), probe(AgentDefinitions.replay))
  }

  @Test
  fun `the built-in agents are probed by a handshake that installs nothing`() {
    assertTrue(AgentDefinitions.claude.probe is ProbeWay.Handshake)
    assertTrue(AgentDefinitions.codex.probe is ProbeWay.Handshake)
  }

  @Test
  fun `an agent that is not on this machine is not installed, and nothing is started`() {
    assertEquals(AgentState(false, null, null, "Fake was not found on this computer."), probe(agent { throw ProgramProblem.notInstalled("fake", "Fake") }))
    val state = probe(agent { listOf("/nonexistent/agent", "--acp") })
    assertEquals(false to null, state.found to state.signedIn)
    assertEquals("Could not start the agent: /nonexistent/agent was not found.", state.detail)
    // Looking for the program failed: said as it is.
    assertEquals(AgentState(false, null, null, "Codex needs Node.js."), probe(agent { throw IllegalStateException("Codex needs Node.js.") }))
  }

  @Test
  fun `a program that exits at once is there and failed, with what it said`() {
    // What the program says beside the protocol is not read: it is the program's own, and could hold a key.
    val state = probe(agent { listOf("/bin/sh", "-c", "echo 'bad token=sk-123' >&2; echo 'token=sk-123'; exit 3") })
    assertEquals(AgentState(true, null, null, "exited before it answered (code 3)"), state)
    assertEquals("exited before it answered (code 0)", probe(agent { listOf("/bin/sh", "-c", "exit 0") }).detail)
  }

  @Test
  fun `a handshake reads the version, opens no session, sends no prompt and leaves no process`(@TempDir folder: Path) {
    val pids = folder.resolve("pids")
    val received = folder.resolve("received")
    val answer = """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1,"agentInfo":{"name":"fake","version":"1.2.3"},"agentCapabilities":{"auth":{"status":{}}},"authMethods":[{"id":"login","name":"Log in"}]}}"""
    // The program starts a child and waits for it, the way the Claude adapter runs the claude program.
    val command = script(folder, """
      echo ${'$'}${'$'} > '$pids'
      sleep 60 &
      echo ${'$'}! >> '$pids'
      read line
      echo "${'$'}line" > '$received'
      echo 'a line that is no message'
      echo '{"jsonrpc":"2.0","method":"note","params":{}}'
      echo '$answer'
      read asked
      echo "${'$'}asked" >> '$received'
      echo '{"jsonrpc":"2.0","id":2,"result":{"state":"authenticated"}}'
      while read more; do echo "${'$'}more" >> '$received'; done
      wait
    """.trimIndent())
    val state = probe(agent { command })
    assertEquals(AgentState(true, "1.2.3", true, ""), state)
    assertEquals(2, pids(pids), "the program and its child must have run, or this test proves nothing")
    assertEquals(emptyList<Long>(), alive(pids), "the agent's process or its child is still there")
    val sent = Files.readAllLines(received)
    assertEquals(2, sent.size, sent.toString())
    assertTrue(sent[0].contains("\"method\":\"initialize\""), sent[0])
    assertTrue(sent[1].contains("\"method\":\"auth/status\""), sent[1])
    assertFalse(sent.any { it.contains("session") || it.contains("prompt") }, sent.toString())
  }

  private fun answering(folder: Path, capabilities: String, status: String?): List<String> = script(folder, """
    read line
    echo "${'$'}line" > '${folder.resolve("received")}'
    echo '{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1,"agentInfo":{"name":"fake","version":"2.0"},"agentCapabilities":$capabilities}}'
    while read more; do echo "${'$'}more" >> '${folder.resolve("received")}'; ${status?.let { "echo '$it';" } ?: ""} done
  """.trimIndent())

  @Test
  fun `the sign-in is what the agent answers, and is not known when it says neither yes nor no`(@TempDir folder: Path) {
    val asks = """{"auth":{"status":{}}}"""
    assertEquals(AgentState(true, "2.0", false, ""), probe(agent { answering(folder, asks, """{"jsonrpc":"2.0","id":2,"result":{"state":"unauthenticated"}}""") }))
    assertEquals(AgentState(true, "2.0", null, "sign-in not checked"), probe(agent { answering(folder, asks, """{"jsonrpc":"2.0","id":2,"result":{"state":"unknown"}}""") }))
    assertEquals(AgentState(true, "2.0", null, "sign-in not checked"), probe(agent { answering(folder, asks, """{"jsonrpc":"2.0","id":2,"error":{"code":-32601,"message":"Method not found"}}""") }))
    // As the protocol library spells the same: a plain yes.
    assertEquals(true, probe(agent { answering(folder, """{"auth":{"status":true}}""", """{"jsonrpc":"2.0","id":2,"result":{"state":"authenticated"}}""") }).signedIn)
  }

  @Test
  fun `an agent that does not say it can be asked for its sign-in is not asked`(@TempDir folder: Path) {
    for (capabilities in listOf("{}", """{"auth":{}}""", """{"auth":{"status":false}}""")) {
      assertEquals(AgentState(true, "2.0", null, "sign-in not checked"), probe(agent { answering(folder, capabilities, null) }))
      assertEquals(1, Files.readAllLines(folder.resolve("received")).size)
    }
  }

  @Test
  fun `an agent that does not answer for its sign-in is there all the same`(@TempDir folder: Path) {
    val started = System.nanoTime()
    assertEquals(AgentState(true, "2.0", null, "sign-in not checked"), probe(agent { answering(folder, """{"auth":{"status":{}}}""", null) }, limitMs = 1_500))
    assertTrue((System.nanoTime() - started) / 1_000_000 < 10_000)
  }

  @Test
  fun `a program that never answers is given up on after the limit, and stopped`(@TempDir folder: Path) {
    val pids = folder.resolve("pids")
    val command = script(folder, "echo ${'$'}${'$'} > '$pids'\nsleep 60 &\necho ${'$'}! >> '$pids'\nwait\n")
    val started = System.nanoTime()
    val state = probe(agent { command }, limitMs = 700)
    assertEquals(AgentState(true, null, null, "did not answer in time"), state)
    assertTrue((System.nanoTime() - started) / 1_000_000 < 10_000)
    assertEquals(2, pids(pids))
    assertEquals(emptyList<Long>(), alive(pids))
  }

  @Test
  fun `a program that says things no agent says is given up on`(@TempDir folder: Path) {
    assertEquals("exited before it answered (code 0)", probe(agent { script(folder, "read line\necho hello\necho '{\"id\":1}'\necho '[1]'\n") }).detail)
    val refused = probe(agent { script(folder, "read line\necho '{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32601,\"message\":\"Method not found\"}}'\nsleep 60\n") })
    // The code and not the words: the words are the program's own.
    assertEquals(AgentState(true, null, null, "answered with an error (code -32601)"), refused)
    val noCode = probe(agent { script(folder, "read line\necho '{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":\"key=sk-123\",\"message\":\"key=sk-123\"}}'\n") })
    assertEquals(AgentState(true, null, null, "answered with an error"), noCode)
    // An answer that is not the answer of an agent.
    assertEquals("did not answer as an agent does", probe(agent { script(folder, "read line\necho '{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}'\nsleep 60\n") }).detail)
  }

  @Test
  fun `a probe that is cancelled stops the program`(@TempDir folder: Path) {
    val pids = folder.resolve("pids")
    val command = script(folder, "echo ${'$'}${'$'} > '$pids'\nsleep 60 &\necho ${'$'}! >> '$pids'\nwait\n")
    runBlocking {
      val probing = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch { AgentProbe().probe(agent { command }) }
      withTimeout(10_000) { while (pids(pids) < 2) delay(50) }
      assertEquals(2, alive(pids).size)
      probing.cancel()
      withTimeout(10_000) { probing.join() }
      assertEquals(emptyList<Long>(), alive(pids))
    }
  }

  private val answers = "read line\necho '{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":1}}'\n"

  /** The process a script noted in [file] is gone, or goes within a moment. It is stopped here when it does not. */
  private fun assertGone(file: Path, what: String) {
    if (!Files.exists(file)) return
    val pid = Files.readString(file).trim().toLongOrNull() ?: return
    val handle = ProcessHandle.of(pid).orElse(null) ?: return
    val gone = try { handle.onExit().get(1_500, java.util.concurrent.TimeUnit.MILLISECONDS); true } catch (_: java.util.concurrent.TimeoutException) { false }
    if (!gone) handle.destroyForcibly()
    assertTrue(gone, what)
  }

  @Test
  fun `a program that starts a helper when it is told to stop leaves no helper`(@TempDir folder: Path) {
    val helper = folder.resolve("helper")
    val leader = folder.resolve("leader")
    val command = script(folder, "echo ${'$'}${'$'} > '$leader'\ntrap 'sleep 60 & echo ${'$'}! > \"$helper\"; exit 0' TERM\n" + answers + "while :; do sleep 0.1; done\n")
    assertEquals(AgentState(true, null, null, SIGN_IN_NOT_CHECKED), probe(agent { command }))
    // The program itself is gone: a helper file that is missing then means that no helper was started.
    assertGone(leader, "the program still runs")
    Thread.sleep(500)
    assertGone(helper, "the helper started at the stop still runs")
  }

  @Test
  fun `a helper of a program that ended before the probe did is stopped`(@TempDir folder: Path) {
    val helper = folder.resolve("helper")
    // The program starts a helper, lives for a moment, and ends without an answer.
    val command = script(folder, "sleep 60 > /dev/null 2>&1 &\necho ${'$'}! > '$helper'\nread line\nsleep 0.5\n")
    assertEquals("exited before it answered (code 0)", probe(agent { command }).detail)
    assertTrue(Files.exists(helper))
    assertGone(helper, "the helper of a program that ended first still runs")
  }

  @Test
  fun `stopping a program with many helpers that it does not wait for has one time limit`(@TempDir folder: Path) {
    val pids = folder.resolve("pids")
    val command = script(folder, "for i in 1 2 3 4 5 6 7 8; do sleep 60 & echo ${'$'}! >> '$pids'; done\n" + answers + "exec sleep 60\n")
    val started = System.nanoTime()
    assertTrue(probe(agent { command }).found)
    val took = (System.nanoTime() - started) / 1_000_000
    assertTrue(took < 6_000, "the stop took $took ms")
    assertEquals(8, pids(pids))
    assertEquals(emptyList<Long>(), alive(pids))
  }

  @Test
  fun `a program that cannot be started is not there`(@TempDir folder: Path) {
    val file = folder.resolve("not-a-program")
    Files.writeString(file, "#!/bin/sh\nexit 0\n")
    assertEquals(AgentState(false, null, null, "Could not start the agent: the system did not start it."), probe(agent { listOf(file.toString()) }))
    assertEquals(AgentState(false, null, null, "Could not start the agent: no-such-agent-j3 was not found."), probe(agent { listOf("no-such-agent-j3") }))
    assertEquals(AgentState(false, null, null, "Could not start the agent: /nonexistent/agent was not found."), probe(agent { listOf("/nonexistent/agent") }))
  }

  @Test
  fun `a helper that left the program's family while it ran is stopped with it`(@TempDir folder: Path) {
    val helper = folder.resolve("helper")
    // Started by a shell that ends at once: the helper is no descendant of the program any more.
    val command = script(folder, "(sleep 60 & echo ${'$'}! > '$helper')\n" + answers + "sleep 60\n")
    assertTrue(probe(agent { command }).found)
    assertTrue(Files.exists(helper))
    assertGone(helper, "the helper outside the program's family still runs")
  }

  @Test
  fun `a version is taken only when it looks like one`(@TempDir folder: Path) {
    fun versionOf(text: String) = stateOf(kotlinx.serialization.json.Json.parseToJsonElement(
      """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1,"agentInfo":{"version":"$text"}}}""") as kotlinx.serialization.json.JsonObject).version
    assertEquals("0.112.0", versionOf("0.112.0"))
    assertEquals("2.12.1-beta.3", versionOf("2.12.1-beta.3"))
    assertEquals("7", versionOf("7"))
    assertEquals("1.2.3.4", versionOf("1.2.3.4"))
    assertEquals("0.9-rc", versionOf("0.9-rc"))
    // A word alone is no version: it could be a key. This one stands for a key and is none.
    assertEquals(null, versionOf("skFAKEnotakey0000"))
    assertEquals(null, versionOf("sk-FAKE-not-a-key-0000"))
    assertEquals(null, versionOf("2.12.1-beta.3+build_7"))
    assertEquals(null, versionOf("1.2.3.4.5"))
    assertEquals(null, versionOf("v1.2"))
    assertEquals(null, versionOf("1.2-skFAKEnotakey0000x"))
    assertEquals(null, versionOf("1.2-BETA"))
    assertEquals(null, versionOf("token=sk-123"))
    assertEquals(null, versionOf("1.0 with words"))
    assertEquals(null, versionOf("1." + "0".repeat(60)))
    assertEquals(null, versionOf(""))
  }

  @Test
  fun `a program that writes without end is given up on, with little kept of what it wrote`(@TempDir folder: Path) {
    val started = System.nanoTime()
    val state = probe(agent { script(folder, "read line\nhead -c 30000000 /dev/zero | tr '\\0' 'a'\nsleep 60\n") })
    assertEquals(AgentState(true, null, null, "did not answer as an agent does"), state)
    assertTrue((System.nanoTime() - started) / 1_000_000 < 15_000)
    // Many short lines that are no answer.
    assertEquals("did not answer as an agent does", probe(agent { script(folder, "read line\nyes hello | head -n 100000\nsleep 60\n") }).detail)
  }

  @Test
  fun `the folder the program ran in is gone afterwards, with what the program left in it`(@TempDir folder: Path) {
    val where = folder.resolve("where")
    probe(agent { script(folder, "pwd > '$where'\nmkdir sub\necho x > sub/left\nln -s '$folder' out\nexit 0\n") })
    val ran = Path.of(Files.readString(where).trim())
    assertFalse(Files.exists(ran), "$ran is still there")
    // The link the program made was removed, not followed.
    assertTrue(Files.exists(where))
  }

  @Test
  fun `looking for the program is under the limit too`() {
    val started = System.nanoTime()
    val state = probe(agent { kotlinx.coroutines.awaitCancellation() }, limitMs = 500)
    assertEquals(AgentState(false, null, null, "was not found in time"), state)
    assertTrue((System.nanoTime() - started) / 1_000_000 < 10_000)
  }
  @Test
  fun `part 20 - a look starts no agent - the program is found on the disk, its help is asked, and the sign-in is not checked`(@TempDir folder: Path) {
    val started = folder.resolve("started")
    // A program that says it was started, then answers as an agent does.
    val command = script(folder, "/usr/bin/touch '$started'\nread line\necho '{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":1}}'\nsleep 30\n")
    fun look(definition: AgentDefinition) = runBlocking { withTimeout(30_000) { AgentProbe().look(definition) } }
    assertEquals(AgentState(true, null, null, "sign-in not checked"), look(agent { command }))
    assertFalse(Files.exists(started))
    // Not on this machine: as a handshake says it, with nothing started.
    assertEquals(AgentState(false, null, null, "Fake was not found on this computer."), look(agent { throw ProgramProblem.notInstalled("fake", "Fake") }))
    // Its adapter is not there yet: a handshake says so, and a look only that it was not asked.
    assertEquals(AgentState(true, null, null, "its adapter comes later"), probe(agent { null }))
    assertEquals(AgentState(true, null, null, "sign-in not checked"), look(agent { null }))
    // Its help says it has no agent mode, or does not answer: said by the look too, and the program is not started in that mode.
    fun offering(offers: Boolean?) = AgentDefinition(
      "fake", "Fake", probe = handshake(command = { command }, offers = { _, _ -> offers }),
    ) { error("a probe makes no connection") }
    assertTrue(handshakeFailed(look(offering(false))))
    assertTrue(handshakeFailed(look(offering(null))))
    assertEquals(AgentState(true, null, null, "sign-in not checked"), look(offering(true)))
    assertFalse(Files.exists(started))
    // An agent that is part of j3, and one of the user's, are looked at as they are checked.
    assertEquals(AgentState(true, null, null, "part of j3"), look(AgentDefinition("r", "R") { error("not started") }))
    // The handshake is what starts it: after a press of the user's.
    assertEquals(AgentState(true, null, null, "sign-in not checked"), probe(agent { command }))
    assertTrue(Files.exists(started))
  }

  @Test
  fun `part 20 - a check of Codex runs no npx - without the adapter on the disk nothing is started, and the agent is found by its own program`(@TempDir folder: Path) {
    val bin = Files.createDirectories(folder.resolve("bin"))
    val ran = folder.resolve("npx-ran")
    // An npx that says it ran: a check must never start it.
    val npx = bin.resolve("npx")
    Files.writeString(npx, "#!/bin/sh\n/usr/bin/touch '$ran'\nsleep 30\n")
    npx.toFile().setExecutable(true)
    for (name in listOf("node", "codex")) {
      val program = bin.resolve(name)
      Files.writeString(program, "#!/bin/sh\nexit 0\n")
      program.toFile().setExecutable(true)
    }
    fun codexLike(path: String) = AgentDefinition(
      "fake", "Fake",
      probe = mapOf("PATH" to path, "npm_config_cache" to folder.resolve("cache").toString()).let { env -> ProbeWay.Handshake(CODEX_ADAPTER_LATER, { ProbeStart(env, codexProbeCommand(env)) }) },
    ) { error("a probe makes no connection") }
    assertEquals(AgentState(true, null, null, "its adapter is fetched when the first thread starts"), probe(codexLike(bin.toString())))
    assertFalse(Files.exists(ran))
    // Without Node.js the row says what to install, as before; still nothing is started.
    assertEquals(AgentState(false, null, null, "Codex needs Node.js: npx was not found on your PATH. Install Node.js, then try again."), probe(codexLike(folder.resolve("none").toString())))
    // The check of the real Codex is made the same way.
    AgentPrograms.forTest = AgentProgramFinder({ mapOf("PATH" to bin.toString(), "npm_config_cache" to folder.resolve("cache").toString()) })
    try {
      assertEquals(AgentState(true, null, null, "its adapter is fetched when the first thread starts"), probe(AgentDefinitions.codex))
    }
    finally {
      AgentPrograms.forTest = null
    }
    assertFalse(Files.exists(ran))
  }

  @Test
  fun `statusOf maps exit 0 to signed in, 1 to signed out, and other or timeout to null without keeping output`(@TempDir folder: Path) = runBlocking {
    fun script(name: String, body: String): List<String> {
      val file = folder.resolve(name)
      Files.writeString(file, "#!/bin/sh\n$body\n")
      file.toFile().setExecutable(true)
      return listOf(file.toString())
    }
    val probe = AgentProbe()
    assertEquals(true, probe.statusOf(script("ok", "echo secret-token; exit 0"), emptyMap()))
    assertEquals(false, probe.statusOf(script("out", "echo err >&2; exit 1"), emptyMap()))
    assertEquals(null, probe.statusOf(script("other", "exit 2"), emptyMap()))
    assertEquals(null, probe.statusOf(script("slow", "sleep 5"), emptyMap(), limitMs = 150))
    assertEquals(null, probe.statusOf(listOf(folder.resolve("missing").toString()), emptyMap()))
  }

  @Test
  fun `handshake runs fallback status check when initialize lacks auth status`(@TempDir folder: Path) = runBlocking {
    val cli = folder.resolve("fake-agy")
    Files.writeString(
      cli,
      "#!/bin/sh\nread line\necho '{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":1,\"agentCapabilities\":{\"auth\":{\"logout\":{}}},\"agentInfo\":{\"name\":\"Fake\",\"version\":\"1.5.32\"}}}'\nsleep 10\n",
    )
    cli.toFile().setExecutable(true)
    fun def(statusResult: Boolean?) = AgentDefinition(
      "fake-agy", "Fake",
      probe = ProbeWay.Handshake(
        SIGN_IN_NOT_CHECKED,
        { ProbeStart(emptyMap(), listOf(cli.toString())) },
        status = { _, _ -> statusResult },
      ),
    ) { error("a probe makes no connection") }
    assertEquals(AgentState(true, "1.5.32", true, ""), AgentProbe().probe(def(true)))
    assertEquals(AgentState(true, "1.5.32", false, ""), AgentProbe().probe(def(false)))
    assertEquals(AgentState(true, "1.5.32", null, SIGN_IN_NOT_CHECKED), AgentProbe().probe(def(null)))
  }
}
