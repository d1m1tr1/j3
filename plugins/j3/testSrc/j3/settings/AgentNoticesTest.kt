package j3.settings

import j3.agents.AgentLooks
import j3.agents.NotKnownWhy
import j3.agents.Offer
import j3.agents.agentTest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** One thread says that a new version is out (#90, Task 14). */
class AgentNoticesTest {
  private class App(scope: CoroutineScope, dir: Path) {
    @Volatile var has: String? = "2.1.352"
    @Volatile var gate: CompletableDeferred<Unit>? = null
    @Volatile var reads = 0
    val looks = AgentLooks(dir.resolve("agent-versions.json"), { 1L }, {})
    val notices = AgentNotices(scope, { looks }) { reads++; gate?.await(); has }

    init {
      for (id in listOf("a", "b")) notices.viewOpened(id, this)
    }

    fun out(version: String = "2.1.357", installed: String? = has, stable: Boolean = false) = notices.offered("claude", Offer.Newer(version), installed, stable)
    suspend fun owner(): VersionNotice = withTimeout(5_000) { notices.notices.first { "claude" in it }.getValue("claude") }
    suspend fun none() = withTimeout(5_000) { notices.notices.first { "claude" !in it } }
    /** Nothing comes, after all that was asked for was read. */
    suspend fun stays(threadId: String?) { delay(150); assertEquals(threadId, notices.notices.value["claude"]?.threadId) }
  }

  private fun app(dir: Path, body: suspend App.() -> Unit) = agentTest { scope -> App(scope, dir).body() }

  @Test
  fun `the first press owns it, when two threads sent before the answer`(@TempDir dir: Path) = app(dir) {
    notices.sent("claude", "a")
    notices.sent("claude", "b")
    out()
    assertEquals(VersionNotice("claude", "2.1.357", "2.1.352", "a", stable = false), owner())
    notices.lookEnded("claude")
    stays("a")
  }

  @Test
  fun `the thread whose message began the look has it, and not one that sent before an earlier look ended`(@TempDir dir: Path) = app(dir) {
    notices.sent("claude", "a")
    notices.offered("claude", Offer.Newest, has)
    notices.lookEnded("claude")
    notices.sent("claude", "b")
    out()
    assertEquals("b", owner().threadId)
  }

  @Test
  fun `a version that Settings found waits for the next message, and a thread that sends later does not take it from an open one`(@TempDir dir: Path) = app(dir) {
    out(stable = true)
    stays(null)
    notices.sent("claude", "a")
    assertEquals("a" to true, owner().let { it.threadId to it.stable })
    notices.sent("claude", "b")
    stays("a")
    // Nor with a still higher version.
    out("2.1.360")
    withTimeout(5_000) { notices.notices.first { it["claude"]?.version == "2.1.360" } }
    assertEquals("a", owner().threadId)
  }

  @Test
  fun `two views of one thread - closing one keeps it, closing both lets it go, and the next thread that sends has it`(@TempDir dir: Path) = app(dir) {
    val one = Any()
    val two = Any()
    notices.viewClosed("a", this)
    notices.viewOpened("a", one)
    notices.viewOpened("a", two)
    notices.sent("claude", "a")
    out()
    owner()
    notices.lookEnded("claude")
    notices.viewClosed("a", one)
    stays("a")
    notices.viewClosed("a", two)
    none()
    stays(null)
    notices.sent("claude", "b")
    assertEquals("b", owner().threadId)
  }

  @Test
  fun `a thread that is over, or has another agent, lets it go`(@TempDir dir: Path) = app(dir) {
    notices.sent("claude", "a")
    out()
    owner()
    notices.threadLeft("a")
    none()
    notices.sent("claude", "a")
    owner()
    notices.sent("codex", "a")
    none()
    assertEquals(mapOf("a" to "codex"), notices.threads())
  }

  @Test
  fun `hidden stays hidden for that version, also after a new start, and a higher one shows`(@TempDir dir: Path) = agentTest { scope ->
    val first = App(scope, dir)
    first.notices.sent("claude", "a")
    first.out()
    first.owner()
    first.notices.hide("claude", "2.1.357")
    // At once, and in every thread.
    assertTrue(first.notices.notices.value.isEmpty())
    first.out()
    first.notices.sent("claude", "b")
    first.stays(null)
    withTimeout(5_000) { first.looks.all.first { it["claude"]?.hidden == "2.1.357" } }
    val next = App(scope, dir)
    next.notices.sent("claude", "a")
    next.out()
    next.stays(null)
    // A lower one, of another channel, is not news either.
    next.out("2.1.355")
    next.stays(null)
    next.out("2.1.358")
    assertEquals("2.1.358" to "a", next.owner().let { it.version to it.threadId })
  }

  @Test
  fun `the version is read before it is shown, and it goes when the installed one is not lower any more`(@TempDir dir: Path) = app(dir) {
    gate = CompletableDeferred()
    notices.sent("claude", "a")
    out()
    delay(100)
    assertTrue(notices.notices.value.isEmpty())
    // It updated itself since the look.
    has = "2.1.357"
    gate!!.complete(Unit)
    stays(null)
    has = "2.1.354"
    out(installed = "2.1.352")
    assertEquals("2.1.354", owner().installed)
    out(installed = "2.1.356")
    assertEquals("2.1.356", owner().installed)
    out(installed = "2.1.357")
    none()
    // Of a version that cannot be read nothing is said.
    has = null
    out(installed = "2.1.352")
    stays(null)
  }

  @Test
  fun `for the next thread the version is read again`(@TempDir dir: Path) = app(dir) {
    notices.sent("claude", "a")
    out()
    owner()
    notices.threadLeft("a")
    has = "2.1.357"
    notices.sent("claude", "b")
    stays(null)
    assertEquals(2, reads)
  }

  @Test
  fun `the switch off takes it away, and what a row does not offer has none`(@TempDir dir: Path) = app(dir) {
    for (offer in listOf(Offer.NotKnown(NotKnownWhy.SWITCH_OFF), Offer.TurnedOff, Offer.BelowMinimum("2.1.357", "2.2.0"), Offer.Channel("2.1.357", older = false), Offer.Newest, null)) {
      notices.sent("claude", "a")
      out()
      owner()
      notices.offered("claude", offer, has)
      assertTrue(notices.notices.value.isEmpty(), "$offer")
      notices.threadLeft("a")
    }
  }

  @Test
  fun `is now X goes with the next message, and a failure stays until it is closed`(@TempDir dir: Path) = app(dir) {
    fun end(exit: Int?, after: String?): UpdateEnd.Kind? {
      notices.updateBegins("claude", "a", "2.1.352", "2.1.357")
      assertEquals(UpdateEnd.Kind.RUNS, notices.ends.value["a"]?.kind)
      // What runs cannot be hidden, and a message does not end it.
      notices.hideEnd("a")
      notices.sent("claude", "a")
      assertEquals(UpdateEnd.Kind.RUNS, notices.ends.value["a"]?.kind)
      notices.updateEnded("claude", exit, after)
      return notices.ends.value["a"]?.kind
    }
    assertEquals(UpdateEnd.Kind.CHANGED, end(0, "2.1.357"))
    notices.sent("claude", "b")
    assertEquals("2.1.357", notices.ends.value["a"]?.after)
    notices.sent("claude", "a")
    assertNull(notices.ends.value["a"])
    for ((exit, after, kind) in listOf(Triple(1, "2.1.352", UpdateEnd.Kind.FAILED), Triple(null, null, UpdateEnd.Kind.FAILED), Triple(0, "2.1.352", UpdateEnd.Kind.SAME), Triple(0, null, UpdateEnd.Kind.NOT_READ))) {
      assertEquals(kind, end(exit, after))
      notices.sent("claude", "a")
      notices.viewClosed("a", this)
      assertEquals(kind, notices.ends.value["a"]?.kind)
      notices.hideEnd("a")
      assertNull(notices.ends.value["a"])
    }
  }

  @Test
  fun `an update that began later takes the end of the one before away, and one of Settings is said in no thread`(@TempDir dir: Path) = app(dir) {
    notices.updateBegins("claude", "a", "2.1.352", "2.1.357")
    notices.updateEnded("claude", 1, "2.1.352")
    notices.updateBegins("codex", "b", "0.1.0", null)
    notices.updateBegins("claude", null, "2.1.352", "2.1.357")
    notices.updateEnded("claude", 0, "2.1.357")
    assertEquals(setOf("b"), notices.ends.value.keys)
    notices.threadLeft("b")
    assertTrue(notices.ends.value.isEmpty())
  }

  @Test
  fun `Codex on 5a7df8a38edc - a version that was hidden does not come back before the disk has it`(@TempDir dir: Path) = agentTest { scope ->
    val behind = CompletableDeferred<Unit>()
    val looks = AgentLooks(dir.resolve("agent-versions.json"), { 1L }, {})
    // The write of the × waits.
    var asked = 0
    val notices = AgentNotices(scope, { if (++asked == 2) kotlinx.coroutines.runBlocking { behind.await() }; looks }) { "2.1.352" }
    notices.viewOpened("a", this)
    try {
      notices.sent("claude", "a")
      notices.offered("claude", Offer.Newer("2.1.357"), "2.1.352")
      withTimeout(5_000) { notices.notices.first { "claude" in it } }
      notices.hide("claude", "2.1.357")
      withTimeout(5_000) { while (asked < 2) delay(5) }
      notices.offered("claude", Offer.NotKnown(NotKnownWhy.SWITCH_OFF), "2.1.352")
      notices.offered("claude", Offer.Newer("2.1.357"), "2.1.352")
      notices.sent("claude", "a")
      delay(200)
      assertTrue(notices.notices.value.isEmpty(), "${notices.notices.value}")
      notices.offered("claude", Offer.Newer("2.1.358"), "2.1.352")
      notices.sent("claude", "a")
      withTimeout(5_000) { notices.notices.first { it["claude"]?.version == "2.1.358" } }
    }
    finally {
      behind.complete(Unit)
    }
  }

  @Test
  fun `Codex on 5a7df8a38edc - a read for the thread before says nothing over a later one`(@TempDir dir: Path) = agentTest { scope ->
    val first = CompletableDeferred<String?>()
    var reads = 0
    val looks = AgentLooks(dir.resolve("agent-versions.json"), { 1L }, {})
    val notices = AgentNotices(scope, { looks }) { if (++reads == 1) first.await() else "2.1.354" }
    for (id in listOf("a", "b")) notices.viewOpened(id, this)
    notices.sent("claude", "a")
    notices.offered("claude", Offer.Newer("2.1.357"), "2.1.352")
    withTimeout(5_000) { while (reads < 1) delay(5) }
    notices.threadLeft("a")
    notices.sent("claude", "b")
    withTimeout(5_000) { notices.notices.first { it["claude"]?.installed == "2.1.354" } }
    first.complete(null)
    delay(150)
    assertEquals("b" to "2.1.354", notices.notices.value["claude"]?.let { it.threadId to it.installed })
  }

  @Test
  fun `Codex on 5a7df8a38edc - what an update of the agent before came to goes with the first message to another one`(@TempDir dir: Path) = app(dir) {
    notices.updateBegins("codex", "a", "0.1.0", null)
    notices.updateEnded("codex", 1, "0.1.0")
    notices.sent("claude", "a")
    out()
    owner()
    assertTrue(notices.ends.value.isEmpty())
    assertEquals(mapOf("a" to "claude"), notices.threads())
    // The thread is told late that it left the other agent.
    notices.threadLeft("a", "codex")
    stays("a")
  }

  @Test
  fun `Codex on f26fe9f5ed9f - a thread that nobody sees takes no notice, and has it when it opens during the look`(@TempDir dir: Path) = app(dir) {
    // Steered, and its last view closed before the session told of the press.
    notices.viewClosed("a", this)
    notices.sent("claude", "a")
    out()
    stays(null)
    notices.sent("claude", "b")
    assertEquals("b", owner().threadId)
    notices.viewClosed("b", this)
    none()
    // A thread that is sent to first and opened then.
    notices.sent("claude", "c")
    stays(null)
    notices.viewOpened("c", this)
    assertEquals("c", owner().threadId)
  }

  @Test
  fun `Codex on f26fe9f5ed9f - the x of a line that was drawn before a higher version came hides only its own`(@TempDir dir: Path) = app(dir) {
    notices.sent("claude", "a")
    out()
    owner()
    out("2.1.358")
    withTimeout(5_000) { notices.notices.first { it["claude"]?.version == "2.1.358" } }
    notices.hide("claude", "2.1.357")
    withTimeout(5_000) { looks.all.first { it["claude"]?.hidden == "2.1.357" } }
    assertEquals("2.1.358", owner().version)
  }

  @Test
  fun `what a thread is told is what the row offers`() {
    val program = j3.agents.InstalledProgram("claude", "/x/claude", "/x/claude", j3.agents.FileMark("/x/claude", 1, 1), located = false, script = false)
    val ready = mapOf("claude" to j3.agents.Readiness("claude", j3.agents.ProgramFound.There(program), "2.1.352", null, null, updates = true))
    fun newest(channel: j3.agents.Channel) = Newest(j3.agents.Place("https://x/", "x", j3.agents.AnswerKind.PLAIN, channel), null, "2.1.357", false, 1, null, program.path)
    fun now(channel: j3.agents.Channel, on: Boolean = true) = offersNow(mapOf("claude" to newest(channel)), ready, on)["claude"]
    assertEquals(OfferNow(Offer.Newer("2.1.357"), "2.1.352", stable = false, program), now(j3.agents.Channel.LATEST))
    assertEquals(OfferNow(Offer.Newer("2.1.357"), "2.1.352", stable = true, program), now(j3.agents.Channel.STABLE))
    assertEquals(Offer.NotKnown(NotKnownWhy.SWITCH_OFF), now(j3.agents.Channel.LATEST, on = false)?.offer)
  }

  @Test
  fun `a thread is over when it is gone, settled, archived or of another agent`() {
    val thread = j3.threads.J3Thread("t", "T", "/p", "claude", null, sessionId = null, createdAt = 1, updatedAt = 1)
    assertFalse(isOver(thread, "claude"))
    assertTrue(isOver(null, "claude"))
    assertTrue(isOver(thread.copy(state = j3.threads.ThreadState.SETTLED), "claude"))
    assertTrue(isOver(thread.copy(archivedAt = 1), "claude"))
    assertTrue(isOver(thread, "codex"))
  }
}
