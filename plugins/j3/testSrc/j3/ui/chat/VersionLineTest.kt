package j3.ui.chat

import j3.agents.AgentGate
import j3.agents.AgentLooks
import j3.agents.AgentState
import j3.agents.Begun
import j3.agents.Changing
import j3.agents.FileMark
import j3.agents.GateHeld
import j3.agents.InstalledProgram
import j3.agents.Offer
import j3.agents.ProgramChange
import j3.agents.ProgramFound
import j3.agents.Readiness
import j3.agents.UpdatePhase
import j3.agents.agentTest
import j3.sessions.LiveEntry
import j3.sessions.LiveKind
import j3.sessions.LiveProvider
import j3.sessions.Owner
import j3.sessions.RanVersion
import j3.sessions.RefusedModel
import j3.sessions.SwitchAgents
import j3.sessions.ThreadSession
import j3.settings.AgentNotices
import j3.settings.UpdateEnd
import j3.settings.UpdateRun
import j3.settings.UpdateStart
import j3.settings.VersionNotice
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.ui.details.Comes
import j3.ui.details.WhenItComes
import j3.ui.details.whenItComes
import j3.withTempHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** The line over the box about versions (#90, Task 16; board V1, V2, V3, V7, V8). */
class VersionLineTest {
  private fun program(path: String, real: String = path) = InstalledProgram("claude", path, path, FileMark(real, 1, 1), false, false)
  private fun ready(id: String = "claude", version: String = "2.1.352", updates: Boolean = true) =
    Readiness(id, ProgramFound.There(InstalledProgram(id, "/b/$id", "/b/$id", FileMark("/b/$id", 1, 1), false, false)), version, null, AgentState(true, null, true, ""), updates)
  private val notice = VersionNotice("claude", "2.1.357", "2.1.352", "t", stable = false)
  private val out = VersionLineFacts("claude", "Claude Code", "t", notice, ready = ready())
  private fun end(kind: UpdateEnd.Kind, after: String? = null, exit: Int? = 0, wanted: String? = "2.1.357") = VersionLineFacts("claude", "Claude Code", "t", end = UpdateEnd("claude", "2.1.352", wanted, kind, after, exit, (ready().found as ProgramFound.There).program), ready = ready())
  private fun said(facts: VersionLineFacts) = versionLine(facts)?.let { listOf(it.mark, it.text, it.links, it.hide) }

  @Test
  fun `a new version, with Update or How to update, and of the stable channel`() {
    assertEquals(listOf(InstallMark.BADGE, "Claude Code 2.1.357 is out. You have 2.1.352.", listOf(VersionLink.UPDATE), VersionHide.NOTICE), said(out))
    assertEquals("Runs: claude update" to true, versionLine(out)!!.press.let { it.tip to it.enabled })
    assertEquals("2.1.352" to "2.1.357", versionLine(out)!!.update!!.let { it.version to it.wanted })
    assertEquals("Claude Code 2.1.357 is in the stable channel. You have 2.1.352.", versionLine(out.copy(notice = notice.copy(stable = true)))?.text)
    val gemini = VersionLineFacts("gemini", "Gemini CLI", "t", VersionNotice("gemini", "0.74.1", "0.60.0", "t", false), ready = ready("gemini", "0.60.0", updates = false))
    assertEquals(listOf(InstallMark.BADGE, "Gemini CLI 0.74.1 is out. You have 0.60.0.", listOf(VersionLink.HOW_TO_UPDATE), VersionHide.NOTICE), said(gemini))
    assertEquals(listOf("Hide until the next version", "Hide"), VersionHide.entries.map { it.tip })
    assertNull(versionLine(out.copy(threadId = "another")))
  }

  @Test
  fun `Codex on 6a7e76ce13af - a notice of a program that is not the installed one any more says nothing`() {
    val of = out.copy(notice = notice.copy(program = program("/b/claude")))
    assertEquals("Claude Code 2.1.357 is out. You have 2.1.352.", versionLine(of)?.text)
    assertNull(versionLine(of.copy(ready = ready().copy(found = ProgramFound.There(program("/c/claude"))))))
    assertNull(versionLine(of.copy(ready = ready().copy(found = ProgramFound.There(program("/b/claude", "/other/claude"))))))
    assertNull(versionLine(of.copy(ready = ready(version = "2.1.350"))))
  }

  @Test
  fun `Update waits for threads and for a one-off request, and says that a check runs`() {
    fun held(turns: Int, oneOffs: Int = 0) = versionLine(out.copy(held = GateHeld(turns, oneOffs)))!!
    assertEquals("Claude Code 2.1.357 is out. You have 2.1.352. Update waits for 1 working thread.", held(1).text)
    assertEquals("Claude Code 2.1.357 is out. You have 2.1.352. Update waits for 2 working threads.", held(2).text)
    assertEquals("2 Claude Code threads are working. Update when they have finished, so no turn loses its agent midway." to false, held(2).press.let { it.tip to it.enabled })
    assertEquals("Claude Code 2.1.357 is out. You have 2.1.352.", held(0, 1).text)
    assertEquals("Claude Code is answering a short request of j3. Update when it has ended." to false, held(0, 1).press.let { it.tip to it.enabled })
    assertEquals("A check of Claude Code has not ended yet. Press Update again in a moment." to true, versionLine(out.copy(refused = UpdateStart.Busy))!!.press.let { it.tip to it.enabled })
  }

  @Test
  fun `a new notice does not come during a turn, and one that was there stays`() {
    assertNull(versionLine(out.copy(running = true)))
    assertNull(versionLine(out.copy(running = true, seen = "2.1.356")))
    assertEquals("Claude Code 2.1.357 is out. You have 2.1.352. Update waits for 1 working thread.", versionLine(out.copy(running = true, seen = "2.1.357", held = GateHeld(1)))?.text)
  }

  @Test
  fun `an update that runs, and one that j3 cannot see`() {
    val runs = end(UpdateEnd.Kind.RUNS, exit = null)
    assertEquals(listOf(InstallMark.RING, "Updating Claude Code…", emptyList<VersionLink>(), null), said(runs.copy(run = UpdateRun.Running(terminalShown = true))))
    assertEquals(listOf(InstallMark.RING, "Updating Claude Code…", listOf(VersionLink.OPEN_TERMINAL), null), said(runs.copy(run = UpdateRun.Running(terminalShown = false), running = true)))
    val unseen = listOf(InstallMark.WARN, "j3 cannot see whether the update of Claude Code has ended. Messages to Claude Code wait until then.", listOf(VersionLink.OPEN_TERMINAL, VersionLink.HAS_ENDED), null)
    val changing = Changing(ProgramChange.UPDATE, UpdatePhase.UNSEEN)
    assertEquals(unseen, said(runs.copy(run = UpdateRun.Running(false, unseen = true), changing = changing)))
    // Pressed elsewhere: only a thread whose message waits says so, also with a notice.
    val elsewhere = out.copy(run = UpdateRun.Running(false, unseen = true), changing = changing)
    assertEquals(unseen, said(elsewhere.copy(waits = true, running = true)))
    assertEquals("Claude Code 2.1.357 is out. You have 2.1.352.", versionLine(elsewhere)?.text)
  }

  @Test
  fun `each end of an update`() {
    val changed = end(UpdateEnd.Kind.CHANGED, "2.1.357")
    assertEquals(listOf(InstallMark.BADGE, "Claude Code is now 2.1.357. This thread uses it from your next message.", emptyList<VersionLink>(), VersionHide.END), said(changed))
    assertEquals("Claude Code is now 2.1.357. This thread uses it when npm run dev has ended.", versionLine(changed.copy(comes = WhenItComes(Comes.COMMAND, "npm run dev")))?.text)
    assertEquals("Claude Code is now 2.1.357. This thread uses it when its background work has ended.", versionLine(changed.copy(comes = WhenItComes(Comes.WORK)))?.text)
    assertEquals("Claude Code is now 2.1.357. This thread uses it when its agent starts again.", versionLine(changed.copy(comes = WhenItComes(Comes.AGENT)))?.text)
    val failed = end(UpdateEnd.Kind.FAILED, "2.1.352", exit = 1)
    assertEquals(listOf(InstallMark.WARN, "The update did not finish (exit 1). The terminal says why.", listOf(VersionLink.OPEN_TERMINAL, VersionLink.TRY_AGAIN), VersionHide.END), said(failed))
    // It stands before the notice.
    assertEquals("The update did not finish. The terminal says why.", versionLine(end(UpdateEnd.Kind.FAILED, exit = null).copy(notice = notice))?.text)
    assertFalse(versionLine(failed.copy(held = GateHeld(1)))!!.press.enabled)
    assertEquals(listOf(VersionLink.OPEN_TERMINAL), versionLine(failed.copy(ready = null))?.links)
    // Another program was located since.
    assertEquals(listOf(VersionLink.OPEN_TERMINAL), versionLine(failed.copy(ready = ready("other").copy(agentId = "claude")))?.links)
    // Codex on 6a7e76ce13af: the same path with another version, or with another file behind it.
    assertEquals(listOf(VersionLink.OPEN_TERMINAL), versionLine(failed.copy(ready = ready(version = "2.1.353")))?.links)
    assertEquals(listOf(VersionLink.OPEN_TERMINAL), versionLine(failed.copy(ready = ready().copy(found = ProgramFound.There(program("/b/claude", "/other/claude")))))?.links)
    assertEquals(listOf(InstallMark.WARN, "The command ended, but Claude Code is still 2.1.352, not 2.1.357.", listOf(VersionLink.OPEN_TERMINAL), VersionHide.END), said(end(UpdateEnd.Kind.SAME, "2.1.352")))
    assertEquals("The command ended, but Claude Code is still 2.1.352.", versionLine(end(UpdateEnd.Kind.SAME, "2.1.352", wanted = null))?.text)
    assertEquals(listOf(InstallMark.WARN, "The command ended, but j3 could not read the version of Claude Code.", listOf(VersionLink.OPEN_TERMINAL), VersionHide.END), said(end(UpdateEnd.Kind.NOT_READ)))
    // A message that waited went with it by now.
    assertNull(versionLine(changed.copy(runs = "2.1.357")))
    assertEquals("Claude Code is now 2.1.357. This thread uses it from your next message.", versionLine(changed.copy(runs = "2.1.352"))?.text)
    // Of the agent that the thread had before.
    assertNull(versionLine(changed.copy(agentId = "codex", agentName = "Codex")))
  }

  @Test
  fun `a refused model with a newer version, in the thread that has the notice, and nothing more without one`() {
    val refused = RefusedModel("claude", "claude-opus-5-6", "Opus 5.5")
    val expected = listOf(InstallMark.WARN, "Claude Code did not accept claude-opus-5-6. It goes on with Opus 5.5. Claude Code 2.1.357 is out. You have 2.1.352.", listOf(VersionLink.UPDATE), VersionHide.NOTICE)
    assertEquals(expected, said(out.copy(refusedModel = refused)))
    // Codex on f26fe9f5ed9f: one thread says that a version is out, and a × in another would take it from that one.
    assertNull(versionLine(out.copy(refusedModel = refused, threadId = "another")))
    assertEquals("Claude Code did not accept claude-opus-5-6. Claude Code 2.1.357 is out. You have 2.1.352.", versionLine(out.copy(refusedModel = refused.copy(runs = null)))?.text)
    assertNull(versionLine(out.copy(refusedModel = refused, notice = null)))
    assertEquals(InstallMark.BADGE, versionLine(out.copy(refusedModel = refused.copy(agentId = "codex")))?.mark)
  }

  @Test
  fun `when a thread uses the new version`() {
    fun entry(label: String, kind: LiveKind = LiveKind.COMMAND) = LiveEntry(label, label, kind, LiveProvider.CLAUDE, Owner(1, "s"), label, label, 0)
    val ran = RanVersion("claude", "2.1.352", canResume = true)
    assertEquals(WhenItComes(Comes.NEXT), whenItComes(null, false, emptyList(), false))
    assertEquals(WhenItComes(Comes.NEXT), whenItComes(ran, true, emptyList(), false))
    assertEquals(WhenItComes(Comes.WORK), whenItComes(ran, true, emptyList(), true))
    assertEquals(WhenItComes(Comes.COMMAND, "npm run dev"), whenItComes(ran, true, listOf(entry("npm run dev")), false))
    assertEquals(WhenItComes(Comes.WORK), whenItComes(ran, true, listOf(entry("a"), entry("b")), false))
    assertEquals(WhenItComes(Comes.WORK), whenItComes(ran, true, listOf(entry("look", LiveKind.SUBAGENT)), false))
    assertEquals(WhenItComes(Comes.AGENT), whenItComes(ran.copy(canResume = false), true, emptyList(), false))
    assertEquals(WhenItComes(Comes.NEXT), whenItComes(ran.copy(canResume = false), false, emptyList(), false))
  }

  // In a thread.

  private companion object { val tests = java.util.concurrent.atomic.AtomicInteger() }

  private inner class Fixture(val scope: CoroutineScope, home: Path) {
    val n = tests.incrementAndGet()
    val agents = SwitchAgents("claude-version-$n", "codex-version-$n")
    val agentId = agents.claude.id
    val store = ThreadStore()
    val id = store.create("/tmp", agentId, null, "Totals").id
    val session = ThreadSession(id, store, agents.claude, scope, currentAgent = agents::byId, claudeConfig = { Path.of("/nonexistent-j3-test-config") })
    val notices = AgentNotices(scope, { AgentLooks(home.resolve("looks-$n.json"), { 1L }, {}) }) { "2.1.352" }
    val updates = MutableStateFlow<Map<String, UpdateRun>>(emptyMap())
    val gate = AgentGate()
    val did = CopyOnWriteArrayList<String>()
    val versions = ThreadVersions(notices, MutableStateFlow(mapOf(agentId to ready(agentId))), updates, MutableStateFlow(emptyMap()), gate) { link, line, thread -> did += "$link ${line.agentId} $thread" }
    val model = ChatViewModel(id, store, session, "Claude Code", agents.claude.modes, scope, allAgents = { listOf(agents.claude, agents.codex) }, versions = versions).loaded()
    val text get() = model.versionLine.value?.text
    suspend fun await(what: String, condition: () -> Boolean) {
      kotlinx.coroutines.withTimeoutOrNull(10_000) { while (!condition()) delay(5) }
      check(condition()) { "$what: $text" }
    }
    fun out() = notices.offered(agentId, Offer.Newer("2.1.357"), "2.1.352")
  }

  private fun thread(body: suspend Fixture.() -> Unit) = withTempHome { home -> agentTest { Fixture(it, home).body() } }

  @Test
  fun `the notice waits for the end of the turn, stays in the next one, and its x hides it for good`() = thread {
    agents.next = SwitchAgents.Plan().also { it.holds = { true } }
    model.send("hello")
    await("it runs") { agents.made.singleOrNull()?.holding?.isCompleted == true && model.state.value.running }
    notices.sent(agentId, id)
    out()
    withTimeout(5_000) { while (notices.notices.value.isEmpty()) delay(5) }
    delay(100)
    assertNull(text)
    agents.made.single().finish()
    await("the turn is over") { text == "Claude Code 2.1.357 is out. You have 2.1.352." }
    model.versionAction(VersionLink.UPDATE, model.versionLine.value!!)
    assertEquals(listOf("UPDATE $agentId $id"), did)
    model.send("again")
    await("it runs again") { model.state.value.running }
    delay(100)
    assertEquals("Claude Code 2.1.357 is out. You have 2.1.352.", text)
    model.hideVersion(model.versionLine.value!!)
    await("hidden") { text == null }
    // The turn is held open a moment after it began.
    await("over") { agents.made.single().finish(); !model.state.value.running }
    delay(100)
    assertNull(text)
  }

  @Test
  fun `an update that was pressed here is followed to its end, which goes with the next message`() = thread {
    notices.updateBegins(agentId, id, "2.1.352", "2.1.357")
    updates.value = mapOf(agentId to UpdateRun.Running(terminalShown = false))
    await("it runs") { text == "Updating Claude Code…" && model.versionLine.value!!.links == listOf(VersionLink.OPEN_TERMINAL) }
    notices.updateEnded(agentId, 0, "2.1.357")
    await("it worked") { text == "Claude Code is now 2.1.357. This thread uses it from your next message." }
    notices.sent(agentId, id)
    await("it went") { text == null }
    notices.updateBegins(agentId, id, "2.1.352", "2.1.357")
    notices.updateEnded(agentId, 1, "2.1.352")
    await("it failed") { text == "The update did not finish (exit 1). The terminal says why." }
    notices.sent(agentId, id)
    delay(100)
    await("a failure stays") { text == "The update did not finish (exit 1). The terminal says why." }
    model.hideVersion(model.versionLine.value!!)
    await("hidden") { text == null }
  }

  @Test
  fun `nothing stands in a settled thread, and the line of another thread is not here`() = thread {
    notices.sent(agentId, id)
    out()
    await("it is out") { text != null }
    store.update(id) { it.copy(state = ThreadState.SETTLED) }
    await("settled") { text == null }
  }

  @Test
  fun `Codex on f26fe9f5ed9f - a view that opens during a turn does not bring a new notice into it`() = thread {
    agents.next = SwitchAgents.Plan().also { it.holds = { true } }
    model.send("hello")
    await("it runs") { agents.made.singleOrNull()?.holding?.isCompleted == true && model.state.value.running }
    notices.sent(agentId, id)
    out()
    withTimeout(5_000) { while (notices.notices.value.isEmpty()) delay(5) }
    repeat(20) {
      val other = ChatViewModel(id, store, session, "Claude Code", agents.claude.modes, scope, allAgents = { listOf(agents.claude, agents.codex) }, versions = versions).loaded()
      delay(20)
      assertNull(other.versionLine.value)
      other.closed()
    }
    agents.made.single().finish()
    await("the turn is over") { text == "Claude Code 2.1.357 is out. You have 2.1.352." }
  }

  @Test
  fun `how many threads work is said as it changes`() = thread {
    notices.sent(agentId, id)
    out()
    await("it is out") { text != null }
    val pass = gate.enter(agentId, j3.agents.GateUse.TURN)!!
    await("one works") { text!!.endsWith("Update waits for 1 working thread.") }
    pass.leave(null)
    await("none works") { text!!.endsWith("You have 2.1.352.") }
    val hold = (gate.begin(ProgramChange.UPDATE, agentId) as Begun.Yes).hold
    hold.end()
  }

  @Test
  fun `Codex on 31d12e468f3f - the new version is said only while the program that was updated is the installed one`() {
    val now = "Claude Code is now 2.1.357. This thread uses it from your next message."
    val changed = end(UpdateEnd.Kind.CHANGED, "2.1.357")
    fun line(path: String, real: String = path, version: String? = "2.1.357") = versionLine(changed.copy(ready = ready().copy(found = ProgramFound.There(program(path, real)), version = version)))?.text
    // The version is read again a moment after the line is there; and a maker's link points to another file after its update.
    assertEquals(listOf(now, now, now), listOf(line("/b/claude", version = "2.1.352"), line("/b/claude", "/versions/2.1.357"), line("/b/claude", version = null)))
    assertEquals(listOf(null, null), listOf(line("/c/claude"), line("/b/claude", version = "2.1.340")))
    // What is known of the other one is said in its place.
    val other = ready(version = "2.1.340").copy(found = ProgramFound.There(program("/c/claude")))
    assertEquals("Claude Code 2.1.357 is out. You have 2.1.340.", versionLine(changed.copy(ready = other, notice = notice.copy(installed = "2.1.340", program = program("/c/claude"))))?.text)
  }
}
