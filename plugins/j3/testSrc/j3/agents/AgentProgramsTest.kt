package j3.agents

import j3.J3Paths
import j3.settings.AgentProgram
import j3.withTempHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** Every start of an agent runs the installed program (#90, Task 6). The programs and the adapters are fakes in the home of the test. */
class AgentProgramsTest {
  private class Place(val home: Path) {
    val bin: Path = Files.createDirectories(home.resolve("bin"))
    @Volatile var path = "$bin"
    @Volatile var stored = emptyList<AgentProgram>()
    @Volatile var asked = 0
    @Volatile var onAsk: () -> Unit = {}
    val book = ReadinessBook()
    /** What an adapter was started with. */
    val seen: Path = home.resolve("seen")
    val finder = AgentProgramFinder(
      { mapOf("PATH" to path, "HOME" to "$home", "npm_config_cache" to "$home/npm", "CLAUDE_CODE_EXECUTABLE" to "/the/shell/claude", "CODEX_PATH" to "/the/shell/codex") },
      { stored }, { asked++; onAsk() }, book = { book }, home = "$home",
    )

    private fun program(file: Path, text: String): Path {
      Files.createDirectories(file.parent)
      Files.writeString(file, text)
      file.toFile().setExecutable(true)
      return file
    }

    /** Notes its environment, and answers each request as an agent does. */
    private val adapter = "#!/bin/sh\n" +
      "echo \"claude=\$CLAUDE_CODE_EXECUTABLE codex=\$CODEX_PATH\" >> '$seen'\n" +
      "while read line; do\n" +
      "  id=\$(printf '%s' \"\$line\" | /usr/bin/sed -n 's/.*\"id\":\\([0-9]*\\).*/\\1/p')\n" +
      "  [ -n \"\$id\" ] || continue\n" +
      "  case \"\$line\" in\n" +
      "    *'\"initialize\"'*) echo '{\"jsonrpc\":\"2.0\",\"id\":'\$id',\"result\":{\"protocolVersion\":1,\"agentCapabilities\":{},\"agentInfo\":{\"name\":\"fake\",\"version\":\"0.119.2\"}}}';;\n" +
      "    *'\"session/new\"'*) echo '{\"jsonrpc\":\"2.0\",\"id\":'\$id',\"result\":{\"sessionId\":\"s1\"}}';;\n" +
      "    *) echo '{\"jsonrpc\":\"2.0\",\"id\":'\$id',\"error\":{\"code\":-32601,\"message\":\"no\"}}';;\n" +
      "  esac\n" +
      "done\n"

    fun claudeAdapter() {
      val command = program(J3Paths.agents().resolve("claude-acp/$CLAUDE_ADAPTER_VERSION/claude-agent-acp"), adapter)
      Files.writeString(command.resolveSibling(".j3-archive"), claudePackageHere()!!.sha256)
    }

    /** The adapter as npm leaves it in j3's folder, and a `node` that is the adapter when it is given the script. */
    fun codexAdapter() {
      val folder = J3Paths.agents().resolve("codex-acp/$CODEX_ADAPTER_VERSION")
      program(folder.resolve(CODEX_NPM.script), "")
      Files.writeString(folder.resolve("node_modules/.package-lock.json"), "{}")
      Files.writeString(folder.resolve(".j3-archive"), CODEX_NPM.mark)
      program(bin.resolve("node"), adapter.replace("#!/bin/sh\n", "#!/bin/sh\n[ \"\$1\" = --version ] && { echo v26.8.2; exit; }\n"))
    }
    fun seen(): List<String> = if (Files.exists(seen)) Files.readAllLines(seen) else emptyList()
  }

  private fun place(body: suspend Place.(CoroutineScope) -> Unit) = withTempHome { home ->
    val place = Place(home)
    AgentPrograms.forTest = place.finder
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    try { runBlocking { withTimeout(60_000) { place.body(scope) } } }
    finally {
      scope.cancel()
      AgentPrograms.forTest = null
    }
  }

  private suspend fun start(agent: AgentDefinition, scope: CoroutineScope, folder: Path): Result<SessionInfo> {
    val connection = agent.connect(scope)
    return try { runCatching { connection.start(folder, null) {} } } finally { connection.close() }
  }

  private fun problem(result: Result<*>): Pair<ProgramProblem.Kind, String?> = (result.exceptionOrNull() as ProgramProblem).let { it.kind to it.message }

  @Test
  fun `a thread gives the adapter the installed program, and says its version`() = place { scope ->
    claudeAdapter(); codexAdapter()
    val claude = fakeCli(bin, "claude", "2.1.357")
    val codex = fakeCli(bin, "codex", "0.179.0")
    assertEquals("2.1.357", start(AgentDefinitions.claude, scope, home).getOrThrow().programVersion)
    assertEquals("0.179.0", start(AgentDefinitions.codex, scope, home).getOrThrow().programVersion)
    assertEquals(listOf("claude=$claude codex=/the/shell/codex", "claude=/the/shell/claude codex=$codex"), seen())
    assertEquals(ReadyState.CHECKED to "2.1.357", book.all.value["claude"]?.let { it.state to it.version })
  }

  @Test
  fun `a check gives the adapter the installed program, and a look starts no adapter`() = place {
    claudeAdapter(); codexAdapter()
    val claude = fakeCli(bin, "claude", "2.1.357")
    val codex = fakeCli(bin, "codex", "0.179.0")
    for (agent in listOf(AgentDefinitions.claude, AgentDefinitions.codex)) assertEquals(AgentState(true, null, null, SIGN_IN_NOT_CHECKED), AgentProbe().look(agent))
    assertEquals(emptyList<String>(), seen())
    for (agent in listOf(AgentDefinitions.claude, AgentDefinitions.codex)) assertTrue(AgentProbe().probe(agent).found)
    assertEquals(listOf("claude=$claude codex=/the/shell/codex", "claude=/the/shell/claude codex=$codex"), seen())
  }

  @Test
  fun `the check of the models gives the adapter the installed program`() = place { scope ->
    claudeAdapter()
    val claude = fakeCli(bin, "claude", "2.1.357")
    checkModels({ AgentDefinitions.claude.connect(it) }, scope, home, graceMs = 10)
    assertTrue(seen().isNotEmpty() && seen().all { it == "claude=$claude codex=/the/shell/codex" }, "${seen()}")
  }

  @Test
  fun `a one-off request gives the adapter the installed program`() = place {
    codexAdapter()
    val codex = fakeCli(bin, "codex", "0.179.0")
    j3.sessions.askOnce(AgentDefinitions.codex, "never sent: the session has no mode", limitMs = 20_000, tempRoot = home)
    assertEquals(listOf("claude=/the/shell/claude codex=$codex"), seen())
  }

  @Test
  fun `an update cuts the read of the usage off, waits for its program, and it is read again`() = place { scope ->
    val starts = home.resolve("starts")
    val file = bin.resolve("codex")
    Files.writeString(file, "#!/bin/sh\n[ \"\$1\" = --version ] && { echo codex-cli 0.179.0; exit 0; }\necho \"\$\$\" >> '$starts'\n[ \$(/usr/bin/wc -l < '$starts') -gt 1 ] && exit 0\nexec /bin/sleep 60\n")
    file.toFile().setExecutable(true)
    val gate = AgentGate()
    val read = scope.async { j3.usage.installedCodexLimits(gate) }
    fun pids() = if (Files.exists(starts)) Files.readAllLines(starts).map { it.trim().toLong() } else emptyList()
    while (pids().isEmpty()) delay(10)
    val hold = (gate.begin(ProgramChange.UPDATE, "codex") as Begun.Yes).hold
    assertFalse(ProcessHandle.of(pids().single()).map { it.isAlive }.orElse(false))
    assertEquals(1, pids().size)
    hold.end()
    assertNull(read.await())
    assertEquals(2, pids().size)
  }

  @Test
  fun `the usage is asked of the installed program, and nothing of a missing or an old one`() = place {
    assertNull(j3.usage.installedCodexLimits())
    val codex = fakeCli(bin, "codex", "0.160.0")
    assertNull(j3.usage.installedCodexLimits())
    assertEquals(listOf("--version"), fakeCalls(bin, "codex").map { it.substringBefore(' ') })
    Files.delete(codex)
    val located = fakeCli(home.resolve("other"), "codex", "0.179.0")
    stored = listOf(AgentProgram("codex", "$located"))
    j3.usage.installedCodexLimits()
    assertEquals("app-server CODEX_PATH=$located CLAUDE_CODE_EXECUTABLE=/the/shell/claude", fakeCalls(home.resolve("other"), "codex").last())
    // Once for the one that was missing: it can stand in a new folder.
    assertEquals(1, asked)
  }

  @Test
  fun `with no program nothing is started and nothing is downloaded`() = place { scope ->
    // Codex's adapter would be fetched by this npm.
    val npm = fakeCli(bin, "npm", "1")
    assertEquals(ProgramProblem.Kind.NOT_INSTALLED to "Claude Code was not found on this computer.", problem(start(AgentDefinitions.claude, scope, home)))
    assertEquals(ProgramProblem.Kind.NOT_INSTALLED to "Codex was not found on this computer.", problem(start(AgentDefinitions.codex, scope, home)))
    assertFalse(Files.exists(J3Paths.agents().resolve("claude-acp")))
    assertEquals(emptyList<String>(), fakeCalls(npm.parent, "npm"))
    claudeAdapter(); codexAdapter()
    for (agent in listOf(AgentDefinitions.claude, AgentDefinitions.codex)) {
      start(agent, scope, home)
      assertFalse(AgentProbe().probe(agent).found)
    }
    assertEquals(emptyList<String>(), seen())
    assertEquals(ReadyState.NOT_INSTALLED, book.all.value["codex"]?.state)
  }

  @Test
  fun `a program that is too old, and a located one that is gone, are said`() = place { scope ->
    claudeAdapter()
    fakeCli(bin, "claude", "2.1.290")
    assertEquals(ProgramProblem.Kind.TOO_OLD to "Claude Code 2.1.290 is too old for j3, which needs 2.1.327.", problem(start(AgentDefinitions.claude, scope, home)))
    assertEquals(ReadyState.TOO_OLD, book.all.value["claude"]?.state)
    // The one on the PATH is not taken in its place.
    stored = listOf(AgentProgram("claude", "$home/gone/claude"))
    assertEquals(ProgramProblem.Kind.LOCATED_GONE to "Claude Code was not found at ~/gone/claude.", problem(start(AgentDefinitions.claude, scope, home)))
    assertEquals(emptyList<String>(), seen())
  }

  @Test
  fun `a program installed after the first refusal is found at the next start, also in a new folder of the login PATH`() = place { scope ->
    claudeAdapter()
    assertEquals(ProgramProblem.Kind.NOT_INSTALLED, problem(start(AgentDefinitions.claude, scope, home)).first)
    assertEquals(1, asked)
    val claude = fakeCli(home.resolve("new"), "claude", "2.1.357")
    onAsk = { path = "$bin:$home/new" }
    assertEquals("2.1.357", start(AgentDefinitions.claude, scope, home).getOrThrow().programVersion)
    assertEquals(listOf("claude=$claude codex=/the/shell/codex"), seen())
    assertEquals(2, asked)
    // It is there: nothing is asked again.
    start(AgentDefinitions.claude, scope, home)
    assertEquals(2, asked)
  }

  @Test
  fun `a program located after the connection was made is the one that starts`() = place { scope ->
    claudeAdapter()
    fakeCli(bin, "claude", "2.1.340")
    val connection = AgentDefinitions.claude.connect(scope)
    val other = fakeCli(home.resolve("other"), "claude-new", "2.1.357")
    stored = listOf(AgentProgram("claude", "$other"))
    assertEquals("2.1.357", connection.start(home, null) {}.programVersion)
    connection.close()
    assertEquals(listOf("claude=$other codex=/the/shell/codex"), seen())
  }

  @Test
  fun `a page's programs are for its own check, and the book does not hear of them`() = place {
    claudeAdapter()
    val held = fakeCli(home.resolve("held"), "claude", "2.1.400")
    val page = listOf(AgentProgram("claude", "$held"))
    assertTrue(AgentProbe().probe(AgentDefinitions.claude, page).found)
    assertEquals(listOf("claude=$held codex=/the/shell/codex"), seen())
    assertEquals("2.1.400", finder.cli("claude", page)?.version)
    assertEquals(emptyMap<String, Readiness>(), book.all.value)
    assertEquals(ProgramFound.Missing, finder.installed("claude").first)
  }

  @Test
  fun `a located program of a catalogue agent is started by its own path, whatever its name is`() = place { scope ->
    val agy = home.resolve("tools/agy-nightly")
    Files.createDirectories(agy.parent)
    Files.writeString(agy, "#!/bin/sh\necho \"\$*\" >> '$seen'\ncase \"\$*\" in --version) echo 1.6.3;; 'acp --help') echo 'Usage: agy acp [flags]';; esac\n")
    agy.toFile().setExecutable(true)
    stored = listOf(AgentProgram("antigravity", "$agy"))
    val connection = AgentDefinitions.byId("antigravity")!!.connect(scope)
    assertTrue(runCatching { connection.start(home, null) {} }.isFailure, "it answers nothing")
    assertEquals(listOf("--version", "acp --help", "acp"), seen())
    // The version is known, though it did not start.
    assertEquals("1.6.3", connection.programVersion)
    connection.close()
  }

  @Test
  fun `an agent of the user's own is started as before, with no variable`() = place { scope ->
    val mine = home.resolve("tools/gemini")
    Files.createDirectories(mine.parent)
    Files.writeString(mine, "#!/bin/sh\necho \"\$* \$CODEX_PATH\$CLAUDE_CODE_EXECUTABLE\" >> '$seen'\n")
    mine.toFile().setExecutable(true)
    val agent = customDefinition(j3.settings.CustomAgent("custom:mine", "Mine", listOf("$mine", "--acp")), env = { mapOf("PATH" to "/usr/bin:/bin") })
    assertNull(runCatching { start(agent, scope, home).getOrThrow() }.getOrNull()?.programVersion)
    assertEquals(listOf("--acp "), seen())
    assertEquals(0, asked)
  }

  @Test
  fun `those that miss a program at once share a question of the login shell`() = place {
    onAsk = { Thread.sleep(200) }
    coroutineScope {
      (1..6).map { async(Dispatchers.IO) { runCatching { finder.ready("claude") } } }.awaitAll()
    }
    assertTrue(asked in 1..2, "$asked")
    delay(1)
  }

  @Test
  fun `an adapter that is not there is fetched once the program was found, by npm with no optional package`() = place { scope ->
    // This npm knows no `ci`: it ends with 2.
    val npm = fakeCli(bin, "npm", "1")
    fakeCli(bin, "node", "v26.8.2")
    fakeCli(bin, "codex", "0.179.0")
    val said = java.util.concurrent.CopyOnWriteArrayList<String>()
    val connection = AgentDefinitions.codex.connect(scope)
    val failure = runCatching { connection.start(home, null) { said += it } }.exceptionOrNull()
    connection.close()
    assertEquals("Could not download the Codex adapter: npm ended with exit code 2.", failure?.message)
    assertEquals(listOf("Getting the Codex adapter…"), said.toList())
    assertEquals(listOf(NPM_ARGUMENTS.joinToString(" ") + " CODEX_PATH=$bin/codex CLAUDE_CODE_EXECUTABLE=/the/shell/claude"), fakeCalls(npm.parent, "npm"))
  }

  @Test
  fun `a look that ends late does not put an older version back`() = place {
    for (updatedByJ3 in listOf(true, false)) lateLook(updatedByJ3)
  }

  private suspend fun Place.lateLook(updatedByJ3: Boolean) {
    finder.versions.forget("codex")
    Files.deleteIfExists(seen)
    val slow = home.resolve("help")
    // A script that starts the real program: its file stays the same when that one is updated.
    val codex = bin.resolve("codex")
    Files.writeString(home.resolve("version"), "0.160.0")
    Files.writeString(codex, "#!/bin/sh\n[ \"$1\" = --version ] && exec /bin/cat '$home/version'\necho x >> '$seen'\nwhile [ -e '$slow' ]; do /bin/sleep 0.05; done\n")
    codex.toFile().setExecutable(true)
    Files.writeString(slow, "")
    coroutineScope {
      val late = async(Dispatchers.IO) { finder.cli("codex", null) }
      while (seen().isEmpty()) delay(10)
      Files.writeString(home.resolve("version"), "0.179.0")
      if (updatedByJ3) finder.versions.forget("codex")
      assertEquals("0.179.0", finder.ready("codex").version)
      Files.delete(slow)
      assertEquals("0.160.0", late.await()?.version)
    }
    assertEquals("0.179.0", finder.ready("codex").version)
  }

  @Test
  fun `Codex on 6a7e76ce13af - the finder of a dev run starts no located program that is outside its folder`(@org.junit.jupiter.api.io.TempDir folder: Path) = agentTest {
    val dir = folder.toRealPath()
    val outside = fakeCli(dir.resolve("outside"), "opencode", "2.6.0")
    val inside = fakeCli(dir.resolve("inside"), "opencode", "2.6.1")
    val link = Files.createSymbolicLink(dir.resolve("inside/link"), outside)
    val finder = AgentProgramFinder({ mapOf("PATH" to "$dir/none") }, home = "$dir", onlyIn = dir.resolve("inside"))
    suspend fun version(path: Path) = finder.cli("opencode", listOf(j3.settings.AgentProgram("opencode", "$path")))?.version
    org.junit.jupiter.api.Assertions.assertEquals("2.6.1", version(inside))
    org.junit.jupiter.api.Assertions.assertNull(version(outside))
    org.junit.jupiter.api.Assertions.assertNull(version(link))
    org.junit.jupiter.api.Assertions.assertEquals(emptyList<String>(), fakeCalls(dir.resolve("outside"), "opencode"))
  }
}
