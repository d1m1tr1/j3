package j3.settings

import j3.agents.AgentGate
import j3.agents.AgentProgramFinder
import j3.agents.Begun
import j3.agents.Found
import j3.agents.GateUse
import j3.agents.Offer
import j3.agents.ProgramChange
import j3.agents.ReadinessBook
import j3.agents.agentTest
import j3.agents.fakeCalls
import j3.agents.fakeCli
import j3.agents.updateArgv
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** An update belongs to the program and the version that were shown (#90, Task 11). The programs are fakes in a folder of the test. */
class UpdateStartTest {
  private class Place(val dir: Path, val scope: CoroutineScope) {
    val bin: Path = Files.createDirectories(dir.resolve("bin"))
    @Volatile var path = "$bin"
    @Volatile var stored = emptyList<AgentProgram>()
    val gate = AgentGate(checkEndMs = 300)
    val book = ReadinessBook()
    val finder = AgentProgramFinder({ mapOf("PATH" to path) }, { stored }, book = { book }, home = "$dir", gate = gate)
    var working = 0

    /** What the row shows now. */
    suspend fun offer(id: String = "claude"): UpdateOffer {
      val cli = finder.cli(id, null)!!
      return UpdateOffer(id, "Claude Code", cli.program!!, cli.version)
    }
    suspend fun begin(offer: UpdateOffer, page: List<AgentProgram>? = null): UpdateBegun = beginUpdate(offer, finder, page, gate) { working }
    suspend fun refused(offer: UpdateOffer): UpdateStart? {
      val begun = begin(offer)
      assertNull(begun.hold)
      assertTrue(gate.changing.value.isEmpty(), "the gate is open again")
      assertTrue(fakeCalls(bin, "claude").none { it.startsWith("update") }, "nothing ran")
      return begun.refused
    }
    fun settings(text: String) { Files.writeString(Files.createDirectories(dir.resolve(".claude")).resolve("settings.json"), text) }
  }

  private fun place(dir: Path, body: suspend Place.() -> Unit) {
    AgentVersionsDev.managedDir = dir.resolve("managed").toString()
    try { agentTest { scope -> Place(dir, scope).body() } } finally { AgentVersionsDev.managedDir = null }
  }

  @Test
  fun `the program that was shown is updated under the hold, and the book has its version after it`(@TempDir dir: Path) = place(dir) {
    fakeCli(bin, "claude", "2.1.352", updatesTo = "2.1.357")
    val offer = offer()
    val begun = begin(offer)
    assertNull(begun.refused)
    val hold = begun.hold!!
    assertEquals(setOf("claude"), gate.changing.value.keys)
    // A script's file does not change with what it starts.
    ProcessBuilder(updateArgv(offer.program.path)).start().waitFor()
    assertEquals("2.1.357", hold.read { versionAfter(offer, finder) })
    assertEquals("2.1.357", book.all.value["claude"]?.version)
    hold.end()
  }

  @Test
  fun `after an update that failed the version is read again too`(@TempDir dir: Path) = place(dir) {
    fakeCli(bin, "claude", "2.1.352", updatesTo = "2.1.357", exit = 1)
    val offer = offer()
    val hold = begin(offer).hold!!
    ProcessBuilder(updateArgv(offer.program.path)).start().waitFor()
    // It broke half way: what it says now is what counts.
    Files.writeString(bin.resolve("claude.version"), "2.1.300")
    assertEquals("2.1.300", hold.read { versionAfter(offer, finder) })
    assertEquals("2.1.300", book.all.value["claude"]?.version)
    hold.end()
  }

  @Test
  fun `another program at the press, or the same path with another version - nothing runs`(@TempDir dir: Path) = place(dir) {
    fakeCli(bin, "claude", "2.1.352", updatesTo = "2.1.357")
    val offer = offer()
    // Updated in another terminal meanwhile.
    fakeCli(bin, "claude", "2.1.355", updatesTo = "2.1.357")
    assertEquals(UpdateStart.Changed, refused(offer))
    // Another one stands first now.
    val first = Files.createDirectories(dir.resolve("first"))
    fakeCli(first, "claude", "2.1.355", updatesTo = "2.1.357")
    val second = offer()
    path = "$first:$bin"
    assertEquals(UpdateStart.Changed, refused(second))
    assertTrue(fakeCalls(first, "claude").none { it.startsWith("update") })
    // It is gone.
    path = "$bin"
    Files.delete(bin.resolve("claude"))
    assertEquals(UpdateStart.Changed, refused(second))
  }

  @Test
  fun `a program that a page holds is looked for with the programs of that page`(@TempDir dir: Path) = place(dir) {
    fakeCli(bin, "claude", "2.1.352", updatesTo = "2.1.357")
    val held = fakeCli(dir.resolve("mine"), "claude", "2.1.340", updatesTo = "2.1.357")
    val page = listOf(AgentProgram("claude", held.toString()))
    val cli = finder.cli("claude", page)!!
    val offer = UpdateOffer("claude", "Claude Code", cli.program!!, cli.version)
    assertEquals("2.1.340", offer.version)
    assertEquals(UpdateStart.Changed, refused(offer))
    val hold = begin(offer, page).hold!!
    // What is installed for all of j3 is noted; the answer is of the program that was updated.
    assertEquals("2.1.340", hold.read { versionAfter(offer, finder) })
    assertEquals("2.1.352", book.all.value["claude"]?.version)
    hold.end()
  }

  @Test
  fun `turned off between the drawing and the press, and with settings that cannot be read it is not off`(@TempDir dir: Path) = place(dir) {
    fakeCli(bin, "claude", "2.1.352", updatesTo = "2.1.357")
    val offer = offer()
    settings("""{"env":{"DISABLE_UPDATES":"1"}}""")
    assertEquals(UpdateStart.TurnedOff, refused(offer))
    assertEquals(Found.File("$dir/.claude/settings.json"), finder.cli("claude", null)?.updatesOff)
    settings("{ no json")
    begin(offer).hold!!.end()
    assertNull(finder.updatesOff("codex"), "the words are Claude Code's")
  }

  @Test
  fun `no command, a thread at work, a request and another change`(@TempDir dir: Path) = place(dir) {
    fakeCli(bin, "claude", "2.1.352")
    assertEquals(UpdateStart.NoCommand, refused(offer()))
    fakeCli(bin, "claude", "2.1.352", updatesTo = "2.1.357")
    val offer = offer()
    working = 1
    assertEquals(UpdateStart.Waits, refused(offer))
    working = 0
    val pass = gate.enter("claude", GateUse.ONE_OFF)!!
    assertEquals(UpdateStart.Waits, refused(offer))
    pass.leave(null)
    val install = (gate.begin(ProgramChange.INSTALL, "claude") as Begun.Yes).hold
    assertEquals(UpdateStart.Waits, begin(offer).refused)
    install.end()
  }

  @Test
  fun `a check that does not end - nothing runs, and Update says so under the pointer`(@TempDir dir: Path) = place(dir) {
    fakeCli(bin, "claude", "2.1.352", updatesTo = "2.1.357")
    val offer = offer()
    val started = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    val check = scope.async { gate.check("claude") { withContext(NonCancellable) { started.complete(Unit); release.await() } } }
    started.await()
    assertEquals(UpdateStart.Busy, refused(offer))
    release.complete(Unit)
    check.await()
    assertEquals("A check of Claude Code has not ended yet. Press Update again in a moment.", refusedTip(UpdateStart.Busy, "Claude Code"))
    assertNull(refusedTip(UpdateStart.Changed, "Claude Code"))
    assertNotNull(begin(offer).hold)
  }

  @Test
  fun `the terminal runs the program that was shown, with its folder first`(@TempDir dir: Path) = place(dir) {
    val file = fakeCli(dir.resolve("mine"), "claude", "2.1.352", updatesTo = "2.1.357")
    path = "/usr/bin"
    assertEquals("${file.parent}:/usr/bin", finder.environment(file.toString())["PATH"])
    assertEquals(listOf(file.toString(), "update"), updateArgv(file.toString()))
  }

  @Test
  fun `updates turned off are known with the switch for looking off, and are kept while a start looks at the program`(@TempDir dir: Path) = place(dir) {
    fakeCli(bin, "claude", "2.1.352", updatesTo = "2.1.357")
    settings("""{"env":{"DISABLE_UPDATES":"true"}}""")
    val cli = finder.cli("claude", null)!!
    assertEquals(Offer.TurnedOff, offerOf(cli, null, switchOn = false))
    book.found("claude", cli.found("claude"), cli.version, "2.1.327", cli.updates, cli.updatesOff)
    finder.installed("claude")
    assertEquals(cli.updatesOff, book.all.value["claude"]?.cli?.updatesOff)
    // Another program: what the settings say is of the agent.
    fakeCli(bin, "claude", "2.1.3570", updatesTo = "2.1.3571")
    finder.installed("claude")
    assertEquals(cli.updatesOff, book.all.value["claude"]?.cli?.updatesOff)
    settings("{}")
    val again = finder.cli("claude", null)!!
    book.found("claude", again.found("claude"), again.version, "2.1.327", again.updates, again.updatesOff)
    assertNull(book.all.value["claude"]?.cli?.updatesOff)
  }
}
