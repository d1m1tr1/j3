package j3.agents

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** When the adapters are fetched, and what a row says of them (#111). `npm` and `node` are scripts of the test. */
class AdapterServiceTest {
  private val idle = AdapterFacts(ReadyState.CHECKED, background = true, shown = true, ready = false, canInstall = true, NodeHere.Good("/node"), 22, InstallState.Idle)

  @Test
  fun `it is fetched only for an agent that is there and shown, with the switch on and the settings read`() {
    val running = InstallState.Running(84, 226)
    val table = listOf(
      Triple("all is as it must be", idle, true to AdapterState.Downloading(0, null)),
      Triple("the settings were not read", idle.copy(background = null), false to AdapterState.Later),
      Triple("the switch is off", idle.copy(background = false), false to AdapterState.Later),
      Triple("not in the pickers", idle.copy(shown = false), false to AdapterState.Later),
      Triple("not looked for yet", idle.copy(program = ReadyState.NOT_CHECKED), false to null),
      Triple("not installed", idle.copy(program = ReadyState.NOT_INSTALLED), false to null),
      Triple("the located one is gone", idle.copy(program = ReadyState.LOCATED_GONE), false to null),
      Triple("too old", idle.copy(program = ReadyState.TOO_OLD), false to null),
      Triple("it is there", idle.copy(ready = true), false to AdapterState.Ready),
      Triple("it is there, with the switch off and no npm", idle.copy(ready = true, background = false, canInstall = false), false to AdapterState.Ready),
      Triple("no Node.js", idle.copy(canInstall = false, node = NodeHere.Missing), false to AdapterState.NeedsNode(NodeHere.Missing, 22)),
      Triple("no Node.js and off", idle.copy(canInstall = false, node = NodeHere.TooOld(18), background = false), false to AdapterState.NeedsNode(NodeHere.TooOld(18), 22)),
      Triple("it runs", idle.copy(install = running), false to AdapterState.Downloading(84, 226)),
      Triple("a message began it while the switch is off", idle.copy(install = running, background = false), false to AdapterState.Downloading(84, 226)),
      Triple("it failed in this run", idle.copy(install = InstallState.Failed("no network")), false to AdapterState.Failed("no network")),
      Triple("it came and is broken since", idle.copy(install = InstallState.Done), true to AdapterState.Downloading(0, null)),
      Triple("it came and is broken since, with the switch off", idle.copy(install = InstallState.Done, background = false), false to AdapterState.Later),
      Triple("it was repaired and is broken again", idle.copy(install = InstallState.Done, repaired = true), false to AdapterState.Failed(versionWord("adapter.brokenAgain", "adapter"))),
      Triple("part of j3", idle.copy(shipped = true, ready = true), false to AdapterState.PartOfJ3),
      Triple("part of j3, with the switch off", idle.copy(shipped = true, ready = true, background = false), false to AdapterState.PartOfJ3),
      Triple("part of j3, and no Node.js", idle.copy(shipped = true, canInstall = false, node = NodeHere.Missing), false to AdapterState.NeedsNode(NodeHere.Missing, 22)),
      Triple("part of j3, and Codex is not there", idle.copy(shipped = true, program = ReadyState.NOT_INSTALLED), false to null),
    )
    for ((what, facts, wanted) in table) assertEquals(wanted, fetchesNow(facts) to adapterState(facts), what)
  }

  private inner class Place(val dir: Path, ships: Boolean) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val bin: Path = Files.createDirectories(dir.resolve("bin"))
    val readiness = MutableStateFlow<Map<String, Readiness>>(emptyMap())
    val settings = MutableStateFlow<AdapterSettings?>(null)
    val came = java.util.concurrent.CopyOnWriteArrayList<String>()
    val seen = java.util.concurrent.CopyOnWriteArrayList<Map<String, AdapterState>>()
    private fun source(id: String) = FetchedAdapter(
      id, NpmAdapter("$id-acp", id, "1.0.0", "node_modules/a/index.js", 20) { "$it of $id".toByteArray() }, null, { AgentStartProblem("$it") }, { NpmInstaller(dir.resolve("agents")) },
    )
    private val shipped = ShippedAdapter("codex", "Codex", "codex-acp", "2.17.0", 20, "00", { dir.resolve("agents") }) { error("a row lays out no file") }
    val sources = listOf(source("claude"), if (ships) shipped else source("codex"))
    val fetches = AdapterFetches(scope, sources, { mapOf("PATH" to "$bin") }, readiness, settings.filterNotNull()) { came += it }

    init {
      program("node", "echo v26.8.2")
      npm()
      scope.launch { fetches.states.collect { seen += it } }
      fetches.start()
    }

    fun program(name: String, text: String) {
      // In one step: another process can be starting it.
      val made = Files.writeString(dir.resolve("$name.new"), "#!/bin/sh\n$text\n")
      made.toFile().setExecutable(true)
      Files.move(made, bin.resolve(name), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
    }

    /** An npm that notes its begin and its end, and waits between them while `hold` is there. */
    fun npm(exit: Int = 0) = program(
      "npm",
      "of=$(/usr/bin/sed 's/.* of //' package.json)\necho \"begin \$of\" >> '$dir/calls'\nwhile [ -e '$dir/hold' ]; do /bin/sleep 0.02; done\n" +
      "/bin/mkdir -p node_modules/a; echo x > node_modules/a/index.js; echo {} > node_modules/.package-lock.json\necho \"end \$of\" >> '$dir/calls'\nexit $exit",
    )
    fun hold(on: Boolean) { if (on) Files.writeString(dir.resolve("hold"), "") else Files.delete(dir.resolve("hold")) }
    fun calls(): List<String> = if (Files.exists(dir.resolve("calls"))) Files.readAllLines(dir.resolve("calls")) else emptyList()
    fun there(vararg ids: String) {
      readiness.value = ids.associateWith { Readiness(it, ProgramFound.There(InstalledProgram(it, "/x/$it", "/x/$it", FileMark("/x/$it", 1, 1), false, false)), "9.0.0", null, null) }
    }
    suspend fun await(id: String, wanted: (AdapterState?) -> Boolean) = withTimeout(10_000) { fetches.states.first { wanted(it[id]) } }
  }

  private fun place(dir: Path, ships: Boolean = false, body: suspend Place.() -> Unit) = Place(dir, ships).run {
    try { runBlocking { withTimeout(40_000) { body() } } }
    finally {
      sources.forEach { it.shared.stop(2_000) }
      scope.cancel()
    }
  }

  @Test
  fun `the agents that are there get their adapters once the settings are read, one after the other, Claude Code first`(@TempDir dir: Path) = place(dir) {
    hold(true)
    there("codex", "claude")
    delay(300)
    assertEquals(emptyList<String>() to emptyMap<String, AdapterState>(), calls() to fetches.states.value, "the settings were not read")
    settings.value = AdapterSettings(true, emptySet())
    await("claude") { it is AdapterState.Downloading }
    withTimeout(10_000) { while (calls().isEmpty()) delay(10) }
    delay(200)
    assertEquals(listOf("begin claude"), calls())
    assertTrue(fetches.states.value["codex"] is AdapterState.Downloading, "it waits for its turn")
    hold(false)
    await("codex") { it == AdapterState.Ready }
    await("claude") { it == AdapterState.Ready }
    assertEquals(listOf("begin claude", "end claude", "begin codex", "end codex"), calls())
    withTimeout(5_000) { while (came.size < 2) delay(10) }
    assertEquals(listOf("claude", "codex"), came.toList())
  }

  @Test
  fun `what is there already is fetched by nobody, and tells of no news`(@TempDir dir: Path) = place(dir) {
    NpmInstaller(dir.resolve("agents")).install((sources[0] as FetchedAdapter).npm, "$bin/npm", emptyMap())
    settings.value = AdapterSettings(true, emptySet())
    there("claude")
    await("claude") { it == AdapterState.Ready }
    delay(200)
    assertEquals(2 to emptyList<String>(), calls().size to came.toList())
  }

  @Test
  fun `an agent that is installed, or turned on, later gets it then`(@TempDir dir: Path) = place(dir) {
    settings.value = AdapterSettings(true, setOf("claude"))
    there("claude")
    await("claude") { it == AdapterState.Later }
    assertEquals(emptyList<String>(), calls())
    settings.value = AdapterSettings(true, emptySet())
    await("claude") { it == AdapterState.Ready }
    there("claude", "codex")
    await("codex") { it == AdapterState.Ready }
    assertEquals(4, calls().size)
  }

  @Test
  fun `with the switch off it waits for a press or a message, and a message shares the download`(@TempDir dir: Path) = place(dir) {
    hold(true)
    settings.value = AdapterSettings(false, emptySet())
    there("claude")
    await("claude") { it == AdapterState.Later }
    fetches.press("claude")
    fetches.press("claude")
    await("claude") { it is AdapterState.Downloading }
    val message = scope.async { sources[0].shared.command(mapOf("PATH" to "$bin")) {} }
    delay(100)
    hold(false)
    assertEquals(2, message.await().size)
    await("claude") { it == AdapterState.Ready }
    assertEquals(listOf("begin claude", "end claude"), calls())
  }

  @Test
  fun `a failure is tried again by a press, and never by itself`(@TempDir dir: Path) = place(dir) {
    npm(exit = 1)
    settings.value = AdapterSettings(true, emptySet())
    there("claude")
    val failed = await("claude") { it is AdapterState.Failed }.getValue("claude") as AdapterState.Failed
    assertEquals("Could not download the claude: npm ended with exit code 1.", failed.why)
    fetches.lookAgain()
    settings.value = AdapterSettings(true, setOf("codex"))
    delay(300)
    assertEquals(2, calls().size)
    npm()
    fetches.press("claude")
    await("claude") { it == AdapterState.Ready }
    assertEquals(4 to listOf("claude"), calls().size to came.toList())
  }

  @Test
  fun `a broken one is repaired by itself once, and the next time waits for a press`(@TempDir dir: Path) = place(dir) {
    settings.value = AdapterSettings(true, emptySet())
    there("claude")
    await("claude") { it == AdapterState.Ready }
    val script = dir.resolve("agents/claude-acp/1.0.0/node_modules/a/index.js")
    Files.delete(script)
    fetches.lookAgain()
    withTimeout(10_000) { while (calls().size < 4) delay(10) }
    await("claude") { it == AdapterState.Ready }
    assertTrue(Files.exists(script))
    Files.delete(script)
    fetches.lookAgain()
    await("claude") { it is AdapterState.Failed }
    fetches.lookAgain()
    delay(300)
    assertEquals(4, calls().size)
    fetches.press("claude")
    await("claude") { it == AdapterState.Ready }
    assertEquals(6, calls().size)
  }

  @Test
  fun `without Node_js the row says so, and a look after it was installed fetches the adapter`(@TempDir dir: Path) = place(dir) {
    Files.delete(bin.resolve("node"))
    settings.value = AdapterSettings(true, emptySet())
    there("codex")
    await("codex") { it == AdapterState.NeedsNode(NodeHere.Missing, 20) }
    program("node", "echo v18.0.0")
    fetches.lookAgain()
    await("codex") { it == AdapterState.NeedsNode(NodeHere.TooOld(18), 20) }
    assertEquals(emptyList<String>(), calls())
    program("node", "echo v22.10.0")
    fetches.lookAgain()
    await("codex") { it == AdapterState.Ready }
  }

  @Test
  fun `the adapter that is part of j3 is never fetched, needs Node_js alone, and its models are read when that came`(@TempDir dir: Path) = place(dir, ships = true) {
    Files.delete(bin.resolve("node"))
    Files.delete(bin.resolve("npm"))
    settings.value = AdapterSettings(true, emptySet())
    there("codex")
    await("codex") { it == AdapterState.NeedsNode(NodeHere.Missing, 20) }
    fetches.press("codex")
    program("node", "echo v22.10.0")
    fetches.lookAgain()
    await("codex") { it == AdapterState.PartOfJ3 }
    withTimeout(5_000) { while (came.isEmpty()) delay(10) }
    assertEquals(listOf("codex") to InstallState.Idle, came.toList() to sources[1].shared.state.value)
    assertTrue(!Files.exists(dir.resolve("agents")))
  }
}
