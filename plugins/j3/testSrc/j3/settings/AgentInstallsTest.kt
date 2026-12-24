package j3.settings

import j3.agents.AgentGate
import j3.agents.AgentProgramFinder
import j3.agents.Begun
import j3.agents.GateUse
import j3.agents.InstallOffer
import j3.agents.MakerCommand
import j3.agents.ProgramChange
import j3.agents.ProgramFound
import j3.agents.ReadinessBook
import j3.agents.agentPath
import j3.agents.agentTest
import j3.agents.fakeCalls
import j3.agents.fakeCli
import j3.agents.fakeInstaller
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import javax.swing.JComponent

/**
 * One install (#90, Task 11b). The installers, the programs, the shell, the home and the PATH are of the test: no maker's
 * command is run, and nothing of the user's is looked at.
 */
class AgentInstallsTest {
  /** Runs the command as the terminal would, with no terminal. */
  private class Runs(private val start: SignInStart, private val watch: CommandWatch, private val sees: Boolean) : CommandTerminal {
    @Volatile var process: Process? = null
    override val component: JComponent? get() {
      if (process == null) {
        watch.given()
        val builder = ProcessBuilder(start.argv).directory(Path.of(start.folder).toFile()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD)
        builder.environment().let { it.clear(); it.putAll(start.env) }
        process = builder.start()
        watch.connected(process.takeIf { sees })
      }
      return null
    }
    override fun begin(show: () -> Unit) { watch.opens(show) }
    override fun dispose() {}
  }

  private class Place(val dir: Path, val scope: CoroutineScope) {
    val bin: Path = Files.createDirectories(dir.resolve("bin"))
    val source: Path = Files.createDirectories(dir.resolve("source"))
    /** What the login shell says its PATH is, now and when it is asked again. */
    @Volatile var login = "$bin"
    @Volatile var loginNext: String? = null
    @Volatile var stored = emptyList<AgentProgram>()
    @Volatile var hidden = emptySet<String>()
    @Volatile var working = 0
    @Volatile var commands = emptyMap<String, List<MakerCommand>>()
    @Volatile var sees = true
    /** What the making of a terminal fails with. */
    @Volatile var breaks: Exception? = null
    val gate = AgentGate(checkEndMs = 300)
    val book = ReadinessBook()
    val changed = CopyOnWriteArrayList<String>()
    val terminals = CopyOnWriteArrayList<Runs>()
    val starts = CopyOnWriteArrayList<SignInStart>()
    val shell: Path = dir.resolve("shell").also {
      Files.writeString(it, "#!/bin/sh\nfor word in \"\$@\"; do printf '%s\\n' \"\$word\" >> '$dir/shell.words'; done\nshift\nexec /bin/sh \"\$@\"\n")
      it.toFile().setExecutable(true)
    }
    fun env() = mapOf("PATH" to agentPath(login, null, "$dir", windows = false) { it.startsWith("$dir") && Files.isDirectory(Path.of(it)) }, "SHELL" to "$shell", "HOME" to "$dir")
    val asked = java.util.concurrent.atomic.AtomicInteger()
    @Volatile var onAsk: suspend () -> Unit = {}
    /** Runs once, when the version of a program is read. */
    @Volatile var finderReads: (() -> Unit)? = null
    private val askShell: suspend () -> Unit = { onAsk(); asked.incrementAndGet(); loginNext?.let { login = it } }
    val finder = AgentProgramFinder(::env, { stored }, askShell, read = { program, env -> finderReads?.also { finderReads = null }?.invoke(); j3.agents.readVersion(program, env) }, book = { book }, home = "$dir", gate = gate)
    val installs = AgentInstalls(scope, InstallWorld(
      env = ::env, home = "$dir", finder = { finder }, askShell = askShell, gate = gate, working = { working }, located = { programOf(stored, it) },
      dropLocated = { id, path -> if (programOf(stored, id) == path) stored = withProgramOf(stored, id, null) }, hidden = { it in hidden }, changed = { changed += it },
      launch = { _, start, watch -> breaks?.let { throw it }; starts += start; Runs(start, watch, sees).also { terminals += it } }, ui = kotlinx.coroutines.Dispatchers.Default, commands = { commands },
    ))

    /** The next install of [id] runs [command]. */
    fun offers(command: MakerCommand, id: String = "claude"): ShownCommand {
      commands = commands + (id to listOf(command))
      // Found, and never run: the installers of this test need it.
      Files.writeString(bin.resolve("npm"), "#!/bin/sh\nexit 9\n")
      bin.resolve("npm").toFile().setExecutable(true)
      Files.writeString(bin.resolve("node"), "#!/bin/sh\necho v22.0.0\n").toFile().setExecutable(true)
      return ShownCommand(id, command)
    }
    fun installer(program: String? = "claude", version: String = "2.1.357", into: Path = bin, exit: Int = 0, seconds: Double = 0.0): MakerCommand =
      fakeInstaller(dir, program?.let { fakeCli(source, it, version) }, into, exit, seconds)

    suspend fun start(shown: ShownCommand): InstallStart = installs.start(null, shown) { it.component }
    suspend fun ended(id: String = "claude"): InstallRun = withTimeout(15_000) { installs.runs.first { it[id]?.run?.isOpen == false }.getValue(id).run }
    fun ran(): Int = dir.resolve("installer.calls").let { if (Files.exists(it)) Files.readAllLines(it).size else 0 }
    suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) { while (!condition()) delay(5) }.also { check(condition()) { what } }
  }

  private fun place(dir: Path, body: suspend Place.() -> Unit) = agentTest { scope -> Place(dir.toRealPath(), scope).body() }

  @Test
  fun `the shell gets exactly the text that was shown, in the home folder, and the program counts`(@TempDir dir: Path) = place(dir) {
    val text = installer().command + " ; printf '%s|%s' \"\$HOME\" '\$x \"q\"' | /bin/cat > \"\$HOME/said\""
    val shown = offers(MakerCommand(j3.agents.MakerWay.NPM, text, "https://example.invalid/"))
    assertTrue(installs.offer("claude") is InstallOffer.Can)
    assertEquals(InstallStart.STARTED, start(shown))
    assertEquals(InstallRun.Installed("2.1.357", tooOld = false, on = true, exit = 0), ended())
    assertEquals(listOf("-l", "-c", text), Files.readString(this.dir.resolve("shell.words")).trimEnd('\n').lines())
    assertEquals("${this.dir}|\$x \"q\"", Files.readString(this.dir.resolve("said")))
    assertEquals("${this.dir}", starts.single().folder)
    // All of j3 knows it, and whoever waits goes on.
    assertEquals("2.1.357", book.all.value["claude"]?.version)
    assertTrue(gate.changing.value.isEmpty())
    assertEquals(listOf("claude"), changed.toList())
    // The sign-in is not started, and the agent is not either.
    assertTrue(fakeCalls(source, "claude").all { it.startsWith("--version") || it.startsWith("--help") }, "${fakeCalls(source, "claude")}")
  }

  @Test
  fun `the environment of the command is the given one, and only what a terminal says of itself is added`() {
    val given = mapOf("PATH" to "/p", "ZDOTDIR" to "/mine", "TERM" to "dumb")
    val made = terminalEnvironment(given, mac = true)
    assertEquals("/p" to "/mine", made["PATH"] to made["ZDOTDIR"])
    assertEquals(listOf("xterm-256color", "truecolor", "UTF-8"), listOf(made["TERM"], made["COLORTERM"], made["LC_CTYPE"]))
    assertEquals(setOf("PATH", "ZDOTDIR", "TERM", "COLORTERM", "LC_CTYPE", "TERM_SESSION_ID", "TERMINAL_EMULATOR"), made.keys)
    // The user's own encoding stays.
    assertEquals(null, terminalEnvironment(mapOf("LANG" to "de_DE.UTF-8"), mac = true)["LC_CTYPE"])
    assertEquals(null, terminalEnvironment(emptyMap(), mac = false)["LC_CTYPE"])
  }

  @Test
  fun `the shell is the user's when it is a program, else the system's`(@TempDir dir: Path) {
    val mine = dir.resolve("mine").also { Files.writeString(it, "#!/bin/sh\n"); it.toFile().setExecutable(true) }
    assertEquals("$mine", installShell(mapOf("SHELL" to "$mine"), mac = true))
    for (other in listOf("zsh", "$dir", "$dir/none", "")) {
      assertEquals("/bin/zsh", installShell(mapOf("SHELL" to other), mac = true))
      assertEquals("/bin/sh", installShell(mapOf("SHELL" to other), mac = false))
    }
    assertEquals("/bin/zsh", installShell(emptyMap(), mac = true))
  }

  @Test
  fun `one press runs once, and a command that is not shown or not offered any more does not run`(@TempDir dir: Path) = place(dir) {
    val shown = offers(installer(seconds = 0.3))
    val presses = List(5) { scope.async { start(shown) } }.map { it.await() }
    assertEquals(1, presses.count { it == InstallStart.STARTED }, "$presses")
    ended()
    assertEquals(1, ran())
    Files.delete(bin.resolve("claude"))
    // Another way was picked while Run was pressed.
    val old = offers(installer())
    old.void()
    assertEquals(InstallStart.NOT_OFFERED, start(old))
    // Its tool is gone since.
    val gone = offers(installer())
    Files.delete(bin.resolve("npm"))
    assertEquals(InstallStart.NOT_OFFERED, start(gone))
    // It is not one of the list.
    offers(installer())
    assertEquals(InstallStart.NOT_OFFERED, start(ShownCommand("claude", MakerCommand(j3.agents.MakerWay.NPM, "/usr/bin/true", "https://example.invalid/"))))
    assertEquals(1, ran())
    assertTrue(gate.changing.value.isEmpty())
  }

  @Test
  fun `the program decides, not the exit code`(@TempDir dir: Path) = place(dir) {
    start(offers(installer(exit = 1)))
    assertEquals(InstallRun.Installed("2.1.357", tooOld = false, on = true, exit = 1), ended())
    Files.delete(bin.resolve("claude"))
    start(offers(installer(program = null)))
    installs.runs.first { it["claude"]?.run is InstallRun.NotThere }
    assertEquals(InstallRun.NotThere(0), ended())
    start(offers(installer(program = null, exit = 4)))
    installs.runs.first { it["claude"]?.run == InstallRun.NotThere(4) }
    assertEquals(null, book.all.value["claude"]?.version)
    assertEquals(ProgramFound.Missing, book.all.value["claude"]?.found)
  }

  @Test
  fun `a program in a folder that is new on the login PATH is found, and one that the shell does not name`(@TempDir dir: Path) = place(dir) {
    val new = this.dir.resolve("new/bin")
    loginNext = "$bin:$new"
    start(offers(installer(into = new)))
    assertTrue(ended() is InstallRun.Installed)
    assertEquals("$new/claude", (book.all.value["claude"]?.found as ProgramFound.There).program.path)
    // As OpenCode's installer does it.
    start(offers(installer("opencode", "2.6.7", into = this.dir.resolve(".opencode/bin")), "opencode"))
    assertEquals(InstallRun.Installed("2.6.7", tooOld = false, on = true, exit = 0), ended("opencode"))
  }

  @Test
  fun `a program that is too old is said to be so, and an agent that was turned off stays off`(@TempDir dir: Path) = place(dir) {
    hidden = setOf("claude")
    start(offers(installer(version = "2.1.290")))
    assertEquals(InstallRun.Installed("2.1.290", tooOld = true, on = false, exit = 0), ended())
    assertEquals(setOf("claude"), hidden)
  }

  @Test
  fun `a located path that is gone is taken out when the program is found, and only when it is still that one`(@TempDir dir: Path) = place(dir) {
    val old = "${this.dir}/old/claude"
    stored = listOf(AgentProgram("claude", old), AgentProgram("codex", "/x/codex"))
    // Not found: the path stays.
    start(offers(installer(program = null)))
    assertEquals(InstallRun.NotThere(0), ended())
    assertEquals(old, programOf(stored, "claude"))
    start(offers(installer()))
    installs.runs.first { it["claude"]?.run is InstallRun.Installed }
    assertEquals(InstallRun.Installed("2.1.357", tooOld = false, on = true, exit = 0, tookPlaceOf = old), ended())
    assertEquals(listOf(AgentProgram("codex", "/x/codex")), stored)
    assertEquals("$bin/claude", (book.all.value["claude"]?.found as ProgramFound.There).program.path)
  }

  @Test
  fun `a program that is there already is not installed again, also with a located path that is gone`(@TempDir dir: Path) = place(dir) {
    fakeCli(bin, "claude", "2.1.357")
    assertEquals(InstallStart.THERE_ALREADY, start(offers(installer())))
    assertEquals(InstallRun.Installed("2.1.357", tooOld = false, on = true, exit = null, ran = false), ended())
    val old = "${this.dir}/old/claude"
    stored = listOf(AgentProgram("claude", old))
    assertEquals(InstallStart.THERE_ALREADY, start(offers(installer())))
    assertEquals(old, (installs.runs.value.getValue("claude").run as InstallRun.Installed).tookPlaceOf)
    assertEquals(emptyList<AgentProgram>(), stored)
    // It was installed in another terminal, into a folder that is new on the PATH.
    val new = this.dir.resolve("new/bin")
    fakeCli(new, "codex", "0.179.0")
    loginNext = "$bin:$new"
    assertEquals(InstallStart.THERE_ALREADY, start(offers(installer("codex", "0.179.0"), "codex")))
    assertEquals(0, ran())
    assertTrue(gate.changing.value.isEmpty())
  }

  @Test
  fun `no install during an update, a turn or a request of that agent`(@TempDir dir: Path) = place(dir) {
    val shown = { offers(installer(seconds = 0.4)) }
    val update = (gate.begin(ProgramChange.UPDATE, "claude") as Begun.Yes).hold
    assertEquals(InstallStart.CHANGING, start(shown()))
    update.end()
    for (use in GateUse.entries) {
      val pass = gate.enter("claude", use)!!
      assertEquals(InstallStart.IN_USE, start(shown()))
      pass.leave(null)
    }
    assertTrue(installs.runs.value.isEmpty())
    assertEquals(0, ran())
  }

  @Test
  fun `a thread that works holds the install back, two agents do not wait for each other, and one agent has one install`(@TempDir dir: Path) = place(dir) {
    working = 1
    assertEquals(InstallStart.IN_USE, start(offers(installer())))
    working = 0
    assertEquals(InstallStart.STARTED, start(offers(installer(seconds = 0.6))))
    assertEquals(InstallRun.Running(terminalShown = true), installs.runs.value.getValue("claude").run)
    assertEquals(InstallStart.CHANGING, start(offers(installer(seconds = 0.6))))
    val other = fakeInstaller(this.dir.resolve("other"), fakeCli(source, "codex", "0.179.0"), bin)
    assertEquals(InstallStart.STARTED, start(offers(other, "codex")))
    assertTrue(ended("codex") is InstallRun.Installed)
    assertTrue(installs.runs.value.getValue("claude").run.isOpen)
    assertTrue(ended() is InstallRun.Installed)
  }

  @Test
  fun `closing the window leaves it running, and what j3 cannot see ends when the user says so`(@TempDir dir: Path) = place(dir) {
    sees = false
    start(offers(installer(seconds = 0.2)))
    installs.runs.first { it["claude"]?.run is InstallRun.Unseen }
    installs.shown("claude", false)
    assertEquals(InstallRun.Unseen(terminalShown = false), installs.runs.value.getValue("claude").run)
    terminals.single().process!!.waitFor()
    delay(100)
    // It ended, and nobody told j3: the gate stays closed.
    assertTrue(gate.changing.value.isNotEmpty())
    assertNotNull(installs.terminal("claude"))
    installs.saidEnded("claude")
    assertEquals(InstallRun.Installed("2.1.357", tooOld = false, on = true, exit = null), ended())
    assertTrue(gate.changing.value.isEmpty())
    assertFalse(installs.runs.value.getValue("claude").run.isOpen)
    assertNull(installs.terminal("codex"))
  }

  @Test
  fun `a terminal that cannot be made leaves the gate open, and the next press is a new one`(@TempDir dir: Path) = place(dir) {
    breaks = IllegalStateException("no terminal")
    assertEquals(InstallStart.NO_TERMINAL, start(offers(installer())))
    assertTrue(gate.changing.value.isEmpty())
    assertTrue(installs.runs.value.values.none { it.run.isOpen }, "${installs.runs.value}")
    breaks = null
    assertEquals(InstallStart.STARTED, start(offers(installer())))
    assertTrue(ended() is InstallRun.Installed)
  }

  @Test
  fun `a window that closes right after Run does not take the install with it`(@TempDir dir: Path) = place(dir) {
    val shown = offers(installer())
    val held = CompletableDeferred<Unit>()
    val looked = CompletableDeferred<Unit>()
    onAsk = { looked.complete(Unit); held.await() }
    val window = scope.async { start(shown) }
    // It still looks for the program.
    looked.await()
    window.cancel()
    held.complete(Unit)
    assertTrue(ended() is InstallRun.Installed)
    assertEquals(1, ran())
  }

  @Test
  fun `Look again asks for the PATH once more, and Run uses the one of now`(@TempDir dir: Path) = place(dir) {
    val tools = Files.createDirectories(this.dir.resolve("node/bin"))
    val command = installer()
    val shown = offers(command)
    Files.move(bin.resolve("npm"), tools.resolve("npm"))
    Files.writeString(tools.resolve("node"), "#!/bin/sh\necho v22.0.0\n").toFile().setExecutable(true)
    loginNext = "$bin:$tools"
    assertTrue(installs.offer("claude", again = true) is InstallOffer.Can)
    // The folder goes on the PATH only by the look right before the command.
    login = "$bin:$tools"
    val newer = this.dir.resolve("newer").also { Files.createDirectories(it) }
    loginNext = "$newer:$bin:$tools"
    assertEquals(InstallStart.STARTED, start(shown))
    ended()
    assertTrue(starts.single().env.getValue("PATH").startsWith("$newer:"), starts.single().env["PATH"])
  }

  @Test
  fun `with no tool for any way the PATH is asked for before that is said`(@TempDir dir: Path) = place(dir) {
    val tools = Files.createDirectories(this.dir.resolve("node/bin"))
    offers(installer())
    Files.move(bin.resolve("npm"), tools.resolve("npm"))
    Files.writeString(tools.resolve("node"), "#!/bin/sh\necho v22.0.0\n").toFile().setExecutable(true)
    loginNext = "$bin:$tools"
    assertTrue(installs.offer("claude") is InstallOffer.Can)
  }

  @Test
  fun `a located program that is back stays the agent's`(@TempDir dir: Path) = place(dir) {
    val old = this.dir.resolve("old")
    stored = listOf(AgentProgram("claude", "$old/claude"))
    fakeCli(bin, "claude", "2.1.357")
    // It comes back while j3 looks at the other one.
    finderReads = { fakeCli(old, "claude", "2.1.340") }
    assertEquals(InstallStart.THERE_ALREADY, start(offers(installer())))
    assertEquals("$old/claude", programOf(stored, "claude"))
    assertEquals(InstallRun.Installed("2.1.340", tooOld = false, on = true, exit = null, ran = false), ended())
  }

  @Test
  fun `a tool that moved to a folder that is new on the PATH is found by the look before Run`(@TempDir dir: Path) = place(dir) {
    val shown = offers(installer())
    val tools = Files.createDirectories(this.dir.resolve("node/bin"))
    for (tool in listOf("npm", "node")) Files.move(bin.resolve(tool), tools.resolve(tool))
    loginNext = "$bin:$tools"
    assertEquals(InstallStart.STARTED, start(shown))
    assertTrue(ended() is InstallRun.Installed)
  }

  @Test
  fun `a located program that is back while nothing else is there needs no install`(@TempDir dir: Path) = place(dir) {
    val old = this.dir.resolve("old")
    stored = listOf(AgentProgram("claude", "$old/claude"))
    // The login shell is asked again, for the one on the PATH: that is when it comes back.
    onAsk = { fakeCli(old, "claude", "2.1.340") }
    assertEquals(InstallStart.THERE_ALREADY, start(offers(installer())))
    assertEquals("2.1.340" to 0, (ended() as InstallRun.Installed).version to ran())
    assertEquals("$old/claude", installs.runs.value.getValue("claude").program?.path)
  }
}
