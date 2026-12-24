package j3.settings

import j3.agents.Answer
import j3.agents.Channel
import j3.agents.ClaudeUpdates
import j3.agents.FileMark
import j3.agents.Found
import j3.agents.Install
import j3.agents.InstallPlaces
import j3.agents.InstallWay
import j3.agents.InstalledProgram
import j3.agents.Machine
import j3.agents.NotKnownWhy
import j3.agents.Offer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong

class AgentVersionsTest {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val clock = AtomicLong(1_000_000)
  private val asked: MutableList<String> = Collections.synchronizedList(ArrayList())
  private val threads: MutableList<String> = Collections.synchronizedList(ArrayList())
  @Volatile private var switchOn = true
  @Volatile private var answers: Map<String, Answer> = mapOf(
    LATEST to Answer.Body("2.1.345\n"), STABLE to Answer.Body("2.1.341\n"), CODEX_NPM to Answer.Body("""{"version":"0.177.1"}"""),
  )
  @Volatile private var gate: CompletableDeferred<Unit>? = null
  @Volatile private var factsGate: CompletableDeferred<Unit>? = null
  @Volatile private var throwOnce = false
  @Volatile private var claude = claudeOf(Channel.LATEST)
  private val installs = HashMap<String, Install?>()
  private val places = HashMap<String, InstallPlaces>()

  @AfterEach
  fun stop() = scope.cancel()

  private fun claudeOf(channel: Channel?, off: Found? = null) = ClaudeUpdates(channel, null, null, null, off, null, false, emptyList())

  @Volatile private var readyGate: CompletableDeferred<Unit>? = null

  private val versions = AgentVersions(
    scope,
    fetch = { address ->
      asked += address
      threads += Thread.currentThread().name
      gate?.await()
      if (throwOnce) {
        throwOnce = false
        error("no network")
      }
      answers[address] ?: Answer.Failed("nowhere")
    },
    now = { clock.get() },
    on = { switchOn },
    ready = { readyGate?.await() },
    facts = { id, cli ->
      factsGate?.await()
      ProgramFacts(installs[cli.path] ?: installOf(id), if (id == "claude") claude else null, places[id])
    },
  )

  private fun installOf(id: String): Install? = when (id) {
    "claude" -> Install(InstallWay.CLAUDE_INSTALLER)
    "codex" -> Install(InstallWay.NPM, "@openai/codex")
    else -> null
  }

  private val clis = mapOf("claude" to CliInfo("/c/claude", "2.1.341", false, true), "codex" to CliInfo("/c/codex", "0.170.0", false, true))

  /** Looks and waits until each look has ended. */
  private fun lookAndWait(clis: Map<String, CliInfo> = this.clis, anew: Boolean = false): Map<String, Newest> = runBlocking {
    withTimeout(10_000) { versions.look(clis, anew).join() }
    versions.newest.value
  }

  @Test
  fun `a look asks each address once and keeps what it said`() {
    val got = lookAndWait()
    assertEquals(listOf(CODEX_NPM, LATEST).sorted(), asked.sorted())
    assertEquals("2.1.345", got["claude"]?.version)
    assertEquals("0.177.1", got["codex"]?.version)
    assertEquals(clock.get(), got["codex"]?.checkedAt)
    assertFalse(got["codex"]!!.failed)
  }

  @Test
  fun `an answer is kept six hours`() {
    lookAndWait()
    asked.clear()
    clock.addAndGet(ANSWER_KEPT_MS - 1)
    lookAndWait()
    assertTrue(asked.isEmpty(), asked.toString())
    clock.addAndGet(2)
    lookAndWait()
    assertEquals(2, asked.size)
  }

  @Test
  fun `a failure is kept ten minutes`() {
    answers = emptyMap()
    val got = lookAndWait()
    assertTrue(got["codex"]!!.failed)
    assertNull(got["codex"]!!.version)
    asked.clear()
    clock.addAndGet(FAILURE_KEPT_MS - 1)
    lookAndWait()
    assertTrue(asked.isEmpty())
    clock.addAndGet(2)
    lookAndWait()
    assertEquals(2, asked.size)
  }

  @Test
  fun `anew asks again at once`() {
    lookAndWait()
    asked.clear()
    lookAndWait(anew = true)
    assertEquals(2, asked.size)
  }

  @Test
  fun `two looks at once make one request`() = runBlocking {
    val wait = CompletableDeferred<Unit>()
    gate = wait
    versions.look(clis)
    versions.look(clis, anew = true)
    withTimeout(5_000) { while (asked.size < 2) delay(10) }
    delay(200)
    wait.complete(Unit)
    withTimeout(10_000) { versions.newest.first { it.size == 2 } }
    assertEquals(2, asked.size, asked.toString())
  }

  @Test
  fun `the switch off asks nobody and forgets what was known`() {
    lookAndWait()
    asked.clear()
    switchOn = false
    versions.look(clis, anew = true)
    runBlocking { delay(300) }
    assertTrue(asked.isEmpty())
    assertTrue(versions.newest.value.isEmpty())
  }

  @Test
  fun `the answer of a look that began before the switch went off is not shown`() = runBlocking {
    val wait = CompletableDeferred<Unit>()
    gate = wait
    versions.look(clis)
    withTimeout(5_000) { while (asked.size < 2) delay(10) }
    switchOn = false
    versions.forget()
    wait.complete(Unit)
    delay(300)
    assertTrue(versions.newest.value.isEmpty())
  }

  @Test
  fun `updates turned off for Claude ask nothing for Claude`() {
    claude = claudeOf(Channel.LATEST, off = Found.Environment)
    val got = lookAndWait()
    assertEquals(listOf(CODEX_NPM), asked)
    assertNull(got["claude"]!!.place)
    assertEquals(Found.Environment, got["claude"]!!.claude?.updatesOff)
  }

  @Test
  fun `Claude's settings that could not be read ask nothing for Claude`() {
    claude = claudeOf(null)
    lookAndWait()
    assertEquals(listOf(CODEX_NPM), asked)
  }

  @Test
  fun `another channel is another address`() {
    lookAndWait()
    asked.clear()
    claude = claudeOf(Channel.STABLE)
    val got = lookAndWait()
    assertEquals(listOf(STABLE), asked)
    assertEquals("2.1.341", got["claude"]?.version)
    assertEquals(Channel.STABLE, got["claude"]?.place?.channel)
  }

  @Test
  fun `another program drops what was known of the old one`() = runBlocking {
    lookAndWait()
    val wait = CompletableDeferred<Unit>()
    gate = wait
    installs["/elsewhere/codex"] = Install(InstallWay.HOMEBREW, "codex")
    val moved = mapOf("codex" to CliInfo("/elsewhere/codex", "0.170.0", true, true))
    versions.look(moved)
    assertNull(versions.newest.value["codex"])
    assertEquals("/c/claude", versions.newest.value["claude"]?.program)
    wait.complete(Unit)
    val got = withTimeout(10_000) { versions.newest.first { it["codex"]?.program == "/elsewhere/codex" } }
    assertTrue(got["codex"]!!.failed)
    assertEquals("https://formulae.brew.sh/api/cask/codex.json", got["codex"]?.place?.address)
  }

  @Test
  fun `an agent with no known place asks nothing`() {
    val got = lookAndWait(mapOf("antigravity" to CliInfo("/c/agy", "1.0.0", false, true)))
    assertTrue(asked.isEmpty())
    assertNull(got["antigravity"]!!.place)
    assertNull(got["antigravity"]!!.checkedAt)
  }

  @Test
  fun `a program that was not found is not looked for`() = runBlocking {
    versions.look(mapOf("codex" to CliInfo(null, null, false)))
    delay(200)
    assertTrue(asked.isEmpty())
    assertTrue(versions.newest.value.isEmpty())
  }

  @Test
  fun `the fetch runs off the caller's thread`() {
    val caller = Thread.currentThread().name
    lookAndWait()
    assertTrue(threads.none { it == caller }, threads.toString())
    assertTrue(threads.all { "DefaultDispatcher" in it }, threads.toString())
  }

  @Test
  fun `Codex on 7a898c4747a9 - a look that waits for its facts asks nobody once the switch went off`() = runBlocking {
    val wait = CompletableDeferred<Unit>()
    factsGate = wait
    val job = versions.look(clis)
    delay(100)
    switchOn = false
    versions.forget()
    wait.complete(Unit)
    withTimeout(5_000) { job.join() }
    assertTrue(asked.isEmpty(), asked.toString())
    assertTrue(versions.newest.value.isEmpty())
  }

  @Test
  fun `Codex on 7a898c4747a9 - an answer that came after the switch went off is not kept for the next look`() = runBlocking {
    val wait = CompletableDeferred<Unit>()
    gate = wait
    val job = versions.look(mapOf("codex" to clis.getValue("codex")))
    withTimeout(5_000) { while (asked.isEmpty()) delay(10) }
    switchOn = false
    versions.forget()
    wait.complete(Unit)
    withTimeout(5_000) { job.join() }
    delay(100)
    gate = null
    switchOn = true
    lookAndWait(mapOf("codex" to clis.getValue("codex")))
    assertEquals(2, asked.size, asked.toString())
  }

  @Test
  fun `Codex on 7a898c4747a9 - a program that is gone drops the look and the answer of the old one`() = runBlocking {
    lookAndWait()
    val wait = CompletableDeferred<Unit>()
    gate = wait
    val job = versions.look(mapOf("codex" to clis.getValue("codex")), anew = true)
    withTimeout(5_000) { while (asked.size < 3) delay(10) }
    versions.look(mapOf("codex" to CliInfo(null, null, false)))
    assertNull(versions.newest.value["codex"])
    wait.complete(Unit)
    withTimeout(5_000) { job.join() }
    assertNull(versions.newest.value["codex"])
  }

  @Test
  fun `Codex on 7a898c4747a9 - a fetch that throws is a failure, and the next look asks again`() {
    throwOnce = true
    val got = lookAndWait(mapOf("codex" to clis.getValue("codex")))
    assertTrue(got["codex"]!!.failed)
    lookAndWait(mapOf("codex" to clis.getValue("codex")), anew = true)
    assertEquals(2, asked.size)
    assertEquals("0.177.1", versions.newest.value["codex"]?.version)
  }

  @Test
  fun `the end of an update asks anew for that agent only`() {
    lookAndWait()
    asked.clear()
    runBlocking { withTimeout(10_000) { versions.lookAfterUpdate("codex", clis.getValue("codex").copy(version = "0.177.1")).join() } }
    assertEquals(listOf(CODEX_NPM), asked)
    assertEquals(Offer.Newest, offerOf(clis.getValue("codex").copy(version = "0.177.1"), versions.newest.value["codex"], true))
  }

  @Test
  fun `the page looks only with the switch on, and only for a program that was found`() {
    val all = clis + ("gemini" to CliInfo(null, null, false))
    assertEquals(listOf("claude", "codex"), pageLook(all, on = true))
    assertEquals(emptyList<String>(), pageLook(all, on = false))
  }

  @Test
  fun `the line under the switch names every place j3 can ask`() {
    val note = switchNote(j3.agents.NEWEST_HOSTS, Machine("darwin", "arm64"))
    assertEquals(
      "When this page opens, and once a day for an agent you use, j3 asks downloads.claude.ai, releases.openai.com, opencode.ai, registry.npmjs.org, formulae.brew.sh or Antigravity's update server for the newest version. It sends no account and no id. As any site, they see your internet address.",
      note.before + note.place + note.after,
    )
    // The words name no host, so a press opens the whole address.
    assertEquals("Antigravity's update server" to "https://antigravity-cli-auto-updater-974169037036.us-central1.run.app/manifests/darwin_arm64.json", note.place to note.address)
    // On a computer for which it has no address it is not asked.
    val other = switchNote(j3.agents.NEWEST_HOSTS, null)
    assertEquals("When this page opens, and once a day for an agent you use, j3 asks downloads.claude.ai, releases.openai.com, opencode.ai, registry.npmjs.org or formulae.brew.sh for the newest version.", (other.before + other.after).substringBefore(" It sends"))
    assertEquals(null to null, other.place to other.address)
  }

  private fun at(id: String, path: String, real: String, version: String) =
    CliInfo(path, version, false, true, program = InstalledProgram(id, path, path, FileMark(real, 1, 1), located = false, script = false))

  @Test
  fun `another package at the same path - the old answer is not used`() {
    val path = "/opt/homebrew/bin/opencode"
    val lib = "/opt/homebrew/lib/node_modules"
    places["opencode"] = InstallPlaces("opencode", "/Users/me", null, null, windows = false, machine = null)
    installs[path] = Install(InstallWay.NPM, "@opencode/cli")
    val new = "https://registry.npmjs.org/@opencode/cli/latest"
    val old = "https://registry.npmjs.org/opencode-ai/latest"
    answers = mapOf(new to Answer.Body("""{"version":"2.7.0"}"""), old to Answer.Body("""{"version":"1.18.0"}"""))
    val two = at("opencode", path, "$lib/@opencode/cli/bin/opencode", "2.6.7")
    val known = lookAndWait(mapOf("opencode" to two)).getValue("opencode")
    assertEquals(Offer.Newer("2.7.0"), offerOf(two, known, true))
    // Another version of the same package has the same address.
    assertEquals(Offer.Newer("2.7.0"), offerOf(at("opencode", path, "$lib/@opencode/cli/bin/opencode", "2.6.8"), known, true))
    val one = at("opencode", path, "$lib/opencode-ai/bin/opencode", "1.17.9")
    assertEquals(Offer.NotKnown(NotKnownWhy.NO_ANSWER), offerOf(one, known, true))
    assertFalse(known.isOf(one))
    installs[path] = Install(InstallWay.NPM, "opencode-ai")
    val after = lookAndWait(mapOf("opencode" to one)).getValue("opencode")
    assertEquals(old, after.place?.address)
    assertEquals(Offer.Newer("1.18.0"), offerOf(one, after, true))
  }

  @Test
  fun `what was known of an install with no place is not of another one`() {
    val path = "/Users/me/bin/opencode"
    val mine = "/Users/me/.opencode/bin/opencode"
    val told = InstallPlaces("opencode", "/Users/me", null, null, windows = false, machine = null)
    val none = Newest(null, Install(InstallWay.VENDOR), null, false, null, null, path, told)
    assertTrue(none.isOf(at("opencode", path, mine, "1.17.9")))
    assertFalse(none.isOf(at("opencode", path, "/opt/homebrew/lib/node_modules/@opencode/cli/bin/opencode", "2.6.7")))
    // The same installer put version 2 there, which has a place.
    assertFalse(none.isOf(at("opencode", path, mine, "2.6.7")))
    // Claude's place was not asked because of its settings: that stays said.
    val real = "/Users/me/.local/share/claude/versions/2.1.345"
    val claudes = Newest(null, Install(InstallWay.CLAUDE_INSTALLER), null, false, null, claudeOf(null), "/c/claude", told.copy(agentId = "claude"))
    assertTrue(claudes.isOf(at("claude", "/c/claude", real, "2.1.345")))
  }

  @Test
  fun `a link that was changed after the check tells no install`() {
    val told = InstallPlaces("opencode", "/Users/me", null, null, windows = false, machine = null)
    val mine = "/Users/me/.opencode/bin/opencode"
    val cli = at("opencode", "/Users/me/bin/opencode", "/opt/homebrew/lib/node_modules/@opencode/cli/bin/opencode", "2.6.7")
    // The version is of the package that was checked, and the file is of another one by now.
    assertNull(installNow(cli, mine, told))
    assertEquals(Install(InstallWay.NPM, "@opencode/cli"), installNow(cli, cli.program!!.mark.realPath, told))
    assertNull(installNow(cli, null, told))
  }

  @Test
  fun `the place depends on the version that is installed`() {
    val path = "/Users/me/.opencode/bin/opencode"
    places["opencode"] = InstallPlaces("opencode", "/Users/me", null, null, windows = false, machine = null)
    installs[path] = Install(InstallWay.VENDOR)
    answers = mapOf("https://opencode.ai/update/api/latest/cli/npm" to Answer.Body("""{"version":"2.7.0"}"""))
    val one = lookAndWait(mapOf("opencode" to at("opencode", path, path, "1.17.9"))).getValue("opencode")
    assertEquals(null to 0, one.place to asked.size)
    val two = lookAndWait(mapOf("opencode" to at("opencode", path, path, "2.6.7"))).getValue("opencode")
    assertEquals("2.7.0", two.version)
    // OpenCode 1 again at the same path: the newest version of the other package is never offered.
    assertEquals(Offer.NotKnown(NotKnownWhy.NO_ANSWER), offerOf(at("opencode", path, path, "1.17.9"), two, true))
  }

  @Test
  fun `the offer of a row comes only from an answer of its own program`() {
    val cli = clis.getValue("codex")
    val npm = j3.agents.placeOf("codex", Install(InstallWay.NPM, "@openai/codex"), null, "0.170.0", null)
    val known = Newest(npm, Install(InstallWay.NPM, "@openai/codex"), "0.177.1", false, 1L, null, "/c/codex")
    assertEquals(Offer.Newer("0.177.1"), offerOf(cli, known, true))
    assertEquals(Offer.NotKnown(NotKnownWhy.SWITCH_OFF), offerOf(cli, known, false))
    // An answer of another program: not known, with the quiet link, until the look of this one answers. Never its Update.
    assertEquals(Offer.NotKnown(NotKnownWhy.NO_ANSWER), offerOf(cli, known.copy(program = "/elsewhere/codex"), true))
    assertNull(offerOf(cli, null, true))
    assertNull(offerOf(CliInfo(null, null, false), known, true))
    assertEquals(Offer.NotKnown(NotKnownWhy.NO_ANSWER), offerOf(cli, known.copy(version = null, failed = true), true))
    assertEquals(Offer.NotKnown(NotKnownWhy.STRANGE_ANSWER), offerOf(cli, known.copy(version = null), true))
    assertEquals(Offer.NotKnown(NotKnownWhy.NO_PLACE), offerOf(cli, known.copy(place = null, version = null, checkedAt = null), true))
    val claudeCli = clis.getValue("claude")
    val off = Newest(null, Install(InstallWay.CLAUDE_INSTALLER), null, false, null, claudeOf(Channel.LATEST, off = Found.Environment), "/c/claude")
    assertEquals(Offer.TurnedOff, offerOf(claudeCli, off, true))
    assertEquals(Offer.NotKnown(NotKnownWhy.SETTINGS), offerOf(claudeCli, off.copy(claude = claudeOf(null)), true))
  }

  @Test
  fun `Codex on 815ffca302f5 - an answer of the old channel is not shown while the new channel is asked`() = runBlocking {
    lookAndWait()
    assertEquals("2.1.345", versions.newest.value["claude"]?.version)
    val wait = CompletableDeferred<Unit>()
    gate = wait
    claude = claudeOf(Channel.STABLE)
    val job = versions.look(mapOf("claude" to clis.getValue("claude")), anew = true)
    withTimeout(5_000) { while (STABLE !in asked) delay(10) }
    assertNull(versions.newest.value["claude"])
    wait.complete(Unit)
    withTimeout(5_000) { job.join() }
    assertEquals("2.1.341", versions.newest.value["claude"]?.version)
  }

  @Test
  fun `Codex on 815ffca302f5 - a look waits for the stored settings, and a stored off asks nobody`() = runBlocking {
    val wait = CompletableDeferred<Unit>()
    readyGate = wait
    val job = versions.look(clis)
    delay(100)
    switchOn = false
    wait.complete(Unit)
    withTimeout(5_000) { job.join() }
    assertTrue(asked.isEmpty(), asked.toString())
  }

  @Test
  fun `Codex on 815ffca302f5 - an agent whose check ends late is looked for when it ends`() = runBlocking {
    val checks = kotlinx.coroutines.flow.MutableStateFlow<Map<String, AgentCheck>>(mapOf("claude" to AgentCheck.Checking, "codex" to AgentCheck.Checking))
    var found: Map<String, CliInfo> = emptyMap()
    val job = launch { versions.lookAsChecked(checks, { found }, listOf("claude", "codex"), anew = false, waitMs = 10_000) }
    delay(400)
    assertTrue(asked.isEmpty())
    found = clis
    checks.value = mapOf("claude" to AgentCheck.Known(j3.agents.AgentState(true, null, true, "")), "codex" to AgentCheck.Checking)
    withTimeout(5_000) { while (LATEST !in asked) delay(10) }
    checks.value = mapOf("claude" to AgentCheck.Known(j3.agents.AgentState(true, null, true, "")), "codex" to AgentCheck.Known(j3.agents.AgentState(true, null, true, "")))
    withTimeout(5_000) { job.join() }
    withTimeout(5_000) { while (CODEX_NPM !in asked) delay(10) }
    assertEquals(2, asked.size)
  }

  private companion object {
    const val LATEST = "https://downloads.claude.ai/claude-code-releases/latest"
    const val STABLE = "https://downloads.claude.ai/claude-code-releases/stable"
    const val CODEX_NPM = "https://registry.npmjs.org/@openai/codex/latest"
  }
}
