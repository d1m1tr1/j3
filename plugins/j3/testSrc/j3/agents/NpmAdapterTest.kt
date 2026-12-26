package j3.agents

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** The adapters as npm packages (#111). No npm of this computer runs, and nothing is fetched: `npm` and `node` are scripts of the test. */
class NpmAdapterTest {
  @TempDir lateinit var dir: Path
  private val bin get() = dir.resolve("bin")
  private val root get() = dir.resolve("agents")
  private val env get() = mapOf("PATH" to "$bin", "MINE" to "kept")

  private val adapter = NpmAdapter("claude-acp", "Claude Code adapter", "0.119.2", "node_modules/a/index.js", minNode = 22, file = { "the $it".toByteArray() })
  private val archive = AgentPackage("claude-acp", "Claude Code adapter", "0.119.2", "https://example.invalid/agent.zip", "00", "./claude-agent-acp", megabytes = 226)

  private fun program(name: String, text: String): Path {
    Files.createDirectories(bin)
    val file = Files.writeString(bin.resolve(name), "#!/bin/sh\n$text\n")
    file.toFile().setExecutable(true)
    return file
  }

  private fun node(version: String = "v26.8.2") = program("node", "echo '$version'")

  /** An npm that notes how it was called and then does [text]. */
  private fun npm(text: String) = program("npm", "echo \"\$PWD|\$*|\$MINE|\$(/bin/cat package.json package-lock.json)\" >> '$dir/calls'\n$text")
  private val good = "/bin/mkdir -p node_modules/a; echo x > node_modules/a/index.js; echo {} > node_modules/.package-lock.json"
  private fun calls() = if (Files.exists(dir.resolve("calls"))) Files.readAllLines(dir.resolve("calls")) else emptyList()
  private fun folders() = if (!Files.exists(root.resolve("claude-acp"))) null else Files.list(root.resolve("claude-acp")).use { all -> all.map { it.fileName.toString() }.toList() }

  private var archives = 0
  private fun source(archive: AgentPackage? = null) = FetchedAdapter(
    "claude", adapter, archive, { AgentStartProblem("node: $it") }, { NpmInstaller(root) },
    { AgentInstaller(root, download = { _, _, _ -> archives++; throw java.io.IOException("the archive was asked for") }) },
  )

  private class Said : InstallReport {
    val words = ArrayList<String>()
    override fun say(text: String) { words += text }
    override fun read(done: Long, of: Long?) = Unit
  }

  private fun get(source: FetchedAdapter, env: Map<String, String> = this.env): Result<List<String>> = kotlinx.coroutines.runBlocking { runCatching { source.shared.command(env) { said += it } } }
  private val said = java.util.concurrent.CopyOnWriteArrayList<String>()

  @Test
  fun `npm installs exactly the lock file of j3 into a folder of its own, and node runs the script`() {
    val node = node()
    npm(good)
    val source = source(archive)
    assertNull(source.shared.ready(env))
    val script = root.resolve("claude-acp/0.119.2/node_modules/a/index.js")
    assertEquals(listOf("$node", "$script"), get(source).getOrThrow())
    val (folder, arguments, mine, files) = calls().single().split('|')
    assertTrue(Regex(".*/agents/claude-acp/installing-\\d+/made").matches(folder), folder)
    assertEquals("ci --omit=optional --ignore-scripts --no-audit --no-fund --no-update-notifier --install-strategy=hoisted --global=false --legacy-peer-deps=false --dry-run=false --loglevel=error", arguments)
    assertEquals("kept" to "the package.jsonthe package-lock.json", mine to files)
    assertEquals(listOf("Getting the Claude Code adapter…"), said.toList())
    assertEquals(listOf("0.119.2"), folders())
    assertEquals(0, archives)
    // It is there: nothing runs any more.
    assertEquals(listOf("$node", "$script"), get(source).getOrThrow())
    assertEquals(1, calls().size)
    // Another lock file is another adapter, and one with no record of npm is not whole.
    assertNull(NpmInstaller(root).installed(NpmAdapter("claude-acp", "x", "0.119.2", "node_modules/a/index.js", 22) { "another $it".toByteArray() }))
    Files.delete(root.resolve("claude-acp/0.119.2/node_modules/.package-lock.json"))
    assertNull(source.shared.ready(env))
  }

  private val two = "{\"packages\":{\"\":{},\"node_modules/a\":{},\"node_modules/b\":{\"peer\":true},\"node_modules/other-system\":{\"optional\":true}}}"
  private fun ofTwo(archive: AgentPackage? = null, running: () -> List<String>? = { listOf("/sbin/launchd") }) = FetchedAdapter(
    "claude", NpmAdapter("claude-acp", "Claude Code adapter", "0.119.2", "node_modules/a/index.js", 22) { if (it == "package-lock.json") two.toByteArray() else "{}".toByteArray() },
    archive, { AgentStartProblem("node: $it") }, { NpmInstaller(root, running = running) }, { AgentInstaller(root, running = running, download = { _, _, _ -> archives++; throw java.io.IOException("no") }) },
  )

  @Test
  fun `an adapter with a part gone does not count, and is installed anew once`() {
    node()
    npm("$good; /bin/mkdir -p node_modules/b")
    val folder = root.resolve("claude-acp/0.119.2")
    val source = ofTwo()
    get(source).getOrThrow()
    val parts = listOf("node_modules/a/index.js", ".j3-archive", "node_modules/b", "node_modules/.package-lock.json")
    for ((at, part) in parts.withIndex()) {
      Files.delete(folder.resolve(part))
      assertNull(source.shared.ready(env), part)
      assertFalse(source.isWhole(), part)
      get(source).getOrThrow()
      assertTrue(source.isWhole() && Files.exists(folder.resolve(part)), part)
      assertEquals(at + 2, calls().size, part)
    }
    assertEquals(listOf("0.119.2"), folders())
  }

  @Test
  fun `npm that leaves a package out has not installed it, and one that is broken again at once is a failure`() {
    node()
    npm(good)
    assertEquals("Could not download the Claude Code adapter: npm left it unfinished.", get(ofTwo()).exceptionOrNull()?.message)
    assertNull(folders())
    // As a guard of the system does that takes a file away: gone when it is looked at again.
    npm("$good; /bin/mkdir -p node_modules/b; (while [ ! -e '${root.resolve("claude-acp/0.119.2/.j3-archive")}' ]; do :; done; /bin/rm '${root.resolve("claude-acp/0.119.2/.j3-archive")}') >/dev/null 2>&1 &")
    val source = FetchedAdapter("claude", NpmAdapter("claude-acp", "Claude Code adapter", "0.119.2", "node_modules/a/index.js", 22) { "{}".toByteArray() }, null, { AgentStartProblem("node: $it") }, {
      NpmInstaller(root).also { if (Files.exists(root.resolve("claude-acp/0.119.2"))) Thread.sleep(300) }
    })
    assertEquals(versionWord("adapter.brokenAgain", "Claude Code adapter"), get(source).exceptionOrNull()?.message)
    assertEquals(2, calls().size)
  }

  @Test
  fun `a broken one that a process still runs from stays where it is`() {
    node()
    npm("$good; /bin/mkdir -p node_modules/b")
    val folder = root.resolve("claude-acp/0.119.2")
    get(ofTwo()).getOrThrow()
    Files.delete(folder.resolve("node_modules/b"))
    for (running in listOf<() -> List<String>?>({ listOf("/usr/bin/node $folder/node_modules/a/index.js") }, { null })) {
      assertEquals(versionWord("adapter.inUse", "Claude Code adapter"), get(ofTwo(archive, running)).exceptionOrNull()?.message)
      assertTrue(Files.exists(folder.resolve("node_modules/a/index.js")))
      assertEquals(1 to 0, calls().size to archives)
    }
    get(ofTwo { listOf("/usr/bin/node /elsewhere/0.119.2/node_modules/a/index.js") }).getOrThrow()
    assertEquals(2, calls().size)
  }

  @Test
  fun `npm that fails leaves nothing, and says its code and no address`() {
    node()
    for ((text, words) in listOf(
      "echo 'npm error code EINTEGRITY'; echo 'npm error https://me:secret@registry.example.org'; exit 1" to "npm ended with EINTEGRITY.",
      "echo 'npm ERR! code ENOTFOUND' >&2; exit 1" to "npm ended with ENOTFOUND.", "$good; exit 3" to "npm ended with exit code 3.", "exit 0" to "npm left it unfinished.",
    )) {
      npm(text)
      val error = assertThrows(AgentInstallException::class.java, { NpmInstaller(root).install(adapter, listOf("$bin/npm"), env) }, text)
      assertEquals("Could not download the Claude Code adapter: $words", error.message)
      assertNull(folders(), text)
    }
  }

  @Test
  fun `an old install stays when npm fails`() {
    node()
    npm(good)
    get(source()).getOrThrow()
    Files.writeString(root.resolve("claude-acp/0.119.2/.j3-archive"), "npm of another lock")
    npm("exit 1")
    assertTrue(get(source()).isFailure)
    assertTrue(Files.exists(root.resolve("claude-acp/0.119.2/node_modules/a/index.js")))
    assertEquals(listOf("0.119.2"), folders())
  }

  @Test
  fun `the archive comes where npm failed, and without a Node_js that is new enough`() {
    npm("echo 'npm error code ENOTFOUND'; exit 1")
    val whole = "Downloading the Claude Code adapter 0.119.2 (about 226 MB). This happens once for each version."
    node()
    assertEquals("Could not download the Claude Code adapter: the archive was asked for", get(source(archive)).exceptionOrNull()?.message)
    assertEquals(1 to 1, archives to calls().size)
    assertEquals(listOf("Getting the Claude Code adapter…", whole), said.toList())
    for (version in listOf("v18.20.1", "no version")) {
      said.clear()
      Files.delete(bin.resolve("node"))
      node(version)
      get(source(archive))
      assertEquals(listOf(whole), said.toList(), version)
    }
    assertEquals(3 to 1, archives to calls().size)
  }

  @Test
  fun `with no archive the start says what is missing, and nothing runs`() {
    npm(good)
    assertEquals("node: Missing", get(source()).exceptionOrNull()?.message)
    node("v18.20.1")
    assertEquals("node: TooOld(major=18)", get(source()).exceptionOrNull()?.message)
    assertFalse(source().canInstall(env))
    assertTrue(source(archive).canInstall(env))
    assertEquals(emptyList<String>(), calls())
    Files.delete(bin.resolve("node"))
    node()
    assertTrue(source().canInstall(env))
    Files.delete(bin.resolve("npm"))
    assertFalse(source().canInstall(env))
  }

  @Test
  fun `an archive that is there counts, and npm's install counts for nothing without a node`() {
    val command = Files.createDirectories(root.resolve("claude-acp/0.119.2")).resolve("claude-agent-acp")
    Files.writeString(command, "x").toFile().setExecutable(true)
    Files.writeString(command.resolveSibling(".j3-archive"), "00")
    node()
    npm(good)
    assertEquals(listOf("$command"), source(archive).shared.ready(env).let { listOf(Path.of(it!!.single()).normalize().toString()) })
    Files.writeString(command.resolveSibling(".j3-archive"), "of another computer")
    val source = source(archive)
    assertEquals(2, get(source).getOrThrow().size)
    assertFalse(Files.exists(command))
    Files.delete(bin.resolve("node"))
    assertNull(source.shared.ready(env))
  }

  @Test
  fun `the end of j3 ends npm and what it started, and leaves nothing half`() {
    node()
    // As npm is: a program that starts another one.
    npm("$good; /bin/sleep 61.7 & echo \$! > '$dir/child'; wait")
    val source = source(archive)
    val waits = Thread { get(source) }.apply { start() }
    val child = generateSequence { Thread.sleep(20); runCatching { Files.readString(dir.resolve("child")).trim().toLong() }.getOrNull() ?: 0L }.take(500).first { it > 0 }
    val from = System.nanoTime()
    source.shared.stop(5_000)
    assertTrue(System.nanoTime() - from < 4_500_000_000)
    waits.join(5_000)
    assertFalse(waits.isAlive)
    assertFalse(ProcessHandle.of(child).map { it.isAlive }.orElse(false), "what npm started runs on")
    assertNull(folders())
    assertEquals(0, archives, "the end of j3 is no failure of npm")
  }

  @Test
  fun `the lock file of j3 names the pinned version, a checksum for each package and one place`() {
    val pinned = "@agentclientprotocol/claude-agent-acp@$CLAUDE_ADAPTER_VERSION"
    val (name, version) = pinned.substringBeforeLast('@') to pinned.substringAfterLast('@')
    assertEquals(version, CLAUDE_NPM.version)
    val lock = kotlinx.serialization.json.Json.parseToJsonElement(CLAUDE_NPM.lock.decodeToString()) as kotlinx.serialization.json.JsonObject
    fun kotlinx.serialization.json.JsonObject.text(key: String) = (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.content
    val packages = (lock["packages"] as kotlinx.serialization.json.JsonObject).filterKeys { it.isNotEmpty() }.mapValues { it.value as kotlinx.serialization.json.JsonObject }
    assertEquals(version, packages.getValue("node_modules/$name").text("version"))
    assertEquals("node_modules/$name/dist/index.js", CLAUDE_NPM.script)
    assertTrue(packages.size > 20)
    // What must be there: all but the copies of the agent, which are made for one system each.
    assertEquals(packages.filterValues { it["optional"] == null }.keys, CLAUDE_NPM.packages.toSet())
    assertTrue(CLAUDE_NPM.packages.size > 100 && CLAUDE_NPM.packages.none { "claude-agent-sdk-" in it })
    for ((path, each) in packages) {
      assertTrue(each.text("integrity")!!.startsWith("sha512-"), path)
      assertTrue(each.text("resolved")!!.startsWith("https://registry.npmjs.org/"), path)
      assertNull(each["hasInstallScript"], path)
    }
    assertTrue("\"$name\": \"$version\"" in CLAUDE_NPM.manifest.decodeToString())
  }
}
