package j3.settings

import j3.agents.AgentGate
import j3.agents.AgentProgramFinder
import j3.agents.Begun
import j3.agents.Changing
import j3.agents.GateUse
import j3.agents.ProgramChange
import j3.agents.ProgramFound
import j3.agents.ReadinessBook
import j3.agents.UpdatePhase
import j3.agents.agentTest
import j3.agents.fakeCli
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList

/** The end of an update (#90, Task 8): the gate opens only when the command has ended, and after the version was read. */
class UpdateEndTest {
  /** A process that ends when the test says so. */
  private class Told : Process() {
    private val exit = CompletableFuture<Process>()
    @Volatile private var code: Int? = null
    /** Whether the system gives a watch of the end at all. */
    var watched = true
    fun exits(with: Int) { code = with; exit.complete(this) }
    /** The watch fails; the process ended with [with], or runs on. */
    fun watchFails(with: Int? = null) { code = with; exit.completeExceptionally(java.io.IOException("no watch")) }
    override fun onExit(): CompletableFuture<Process> = if (watched) exit else throw UnsupportedOperationException()
    override fun exitValue(): Int = code ?: throw IllegalThreadStateException()
    override fun waitFor(): Int = exitValue()
    override fun destroy() {}
    override fun getInputStream(): InputStream = InputStream.nullInputStream()
    override fun getErrorStream(): InputStream = InputStream.nullInputStream()
    override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()
  }

  private class Fixture(val scope: CoroutineScope, val gate: AgentGate, look: suspend (CommandEnd) -> String?, limitMs: Long) {
    lateinit var run: ProgramRun<String>
    lateinit var watch: CommandWatch
    val told = CopyOnWriteArrayList<Pair<CommandEnd, String?>>()
    private val end = CompletableDeferred<Unit>()
    private val make: suspend () -> Unit = {
      val hold = (gate.begin(ProgramChange.UPDATE, "claude") as Begun.Yes).hold
      run = ProgramRun(scope, hold, look, limitMs) { ended, found -> told += ended to found; end.complete(Unit) }
      watch = CommandWatch(run::sees) { run.ends(it) }
    }
    suspend fun begins() = also { make() }
    suspend fun ended() = withTimeout(10_000) { end.await() }
    fun phase(): UpdatePhase? = gate.changing.value["claude"]?.phase
  }

  private suspend fun fixture(scope: CoroutineScope, gate: AgentGate = AgentGate(), limitMs: Long = 10_000, look: suspend (CommandEnd) -> String? = { "2.1.357" }) =
    Fixture(scope, gate, look, limitMs).begins()

  @Test
  fun `an update that fails to open its terminal lets everybody go`() = agentTest { scope ->
    val f = fixture(scope)
    assertNotNull(f.watch.opens { error("no terminal") })
    f.ended()
    assertEquals(listOf<Pair<CommandEnd, String?>>(CommandEnd.NeverStarted to "2.1.357"), f.told.toList())
    assertNull(f.phase())
    assertNull(CommandEnd.NeverStarted.exit("2.1.352", "2.1.357"), "nothing ended well")
  }

  @Test
  fun `one that fails after the runner had the command is not seen, and the gate stays closed`() = agentTest { scope ->
    val f = fixture(scope)
    assertNotNull(f.watch.opens { f.watch.given(); error("no window") })
    assertEquals(UpdatePhase.UNSEEN, f.phase())
    assertTrue(f.told.isEmpty())
    // Its process shows up all the same, and ends.
    val process = Told()
    f.watch.connected(process)
    assertEquals(UpdatePhase.RUNNING, f.phase())
    process.exits(0)
    f.ended()
    assertEquals(CommandEnd.Exit(0) to "2.1.357", f.told.single())
  }

  @Test
  fun `with no process after the time of a terminal the gate stays closed, and a late one ends the update`() = agentTest { scope ->
    val f = fixture(scope)
    f.watch.given()
    f.watch.late()
    assertEquals(UpdatePhase.UNSEEN, f.phase())
    val waits = CompletableDeferred<Changing>()
    val turn = async(start = CoroutineStart.UNDISPATCHED) { f.gate.enter("claude", GateUse.TURN, { waits.complete(it) }) }
    assertEquals(UpdatePhase.UNSEEN, waits.await().phase)
    // A connector without a process says no more.
    f.watch.connected(null)
    assertEquals(UpdatePhase.UNSEEN, f.phase())
    val process = Told()
    f.watch.connected(process)
    // The time was over before: it says nothing now.
    f.watch.late()
    assertEquals(UpdatePhase.RUNNING, f.phase())
    assertFalse(turn.isCompleted)
    process.exits(3)
    assertNotNull(turn.await())
    f.ended()
    assertEquals(CommandEnd.Exit(3), f.told.single().first)
  }

  @Test
  fun `It has ended opens the gate, and a later exit changes nothing`() = agentTest { scope ->
    val f = fixture(scope)
    val process = Told()
    f.watch.given()
    f.watch.late()
    assertNotNull(f.run.saidEnded())
    f.ended()
    assertNull(f.phase())
    val next = (f.gate.begin(ProgramChange.UPDATE, "claude") as Begun.Yes).hold
    f.watch.connected(process)
    process.exits(0)
    assertEquals(1, f.told.size)
    assertEquals(UpdatePhase.RUNNING, f.phase(), "the word of the older run is not of the next one")
    next.end()
    assertEquals(0, CommandEnd.SaidEnded.exit("2.1.352", "2.1.357"))
    assertNull(CommandEnd.SaidEnded.exit("2.1.352", "2.1.352"))
    assertNull(CommandEnd.SaidEnded.exit("2.1.352", null))
  }

  @Test
  fun `a press of It has ended that comes after the process was found ends nothing`() = agentTest { scope ->
    val f = fixture(scope)
    assertNull(f.run.saidEnded(), "j3 sees it, as far as anybody knows")
    f.watch.given()
    f.watch.late()
    val process = Told()
    f.watch.connected(process)
    // Neither the timer nor a window that fails hides a process that was found.
    f.watch.late()
    f.watch.connected(null)
    f.watch.opens { error("no window") }
    assertNull(f.run.saidEnded())
    assertEquals(UpdatePhase.RUNNING, f.phase())
    process.exits(0)
    f.ended()
    assertEquals(CommandEnd.Exit(0), f.told.single().first)
  }

  @Test
  fun `a watch of the process that fails is no end - the gate stays closed and the user can say that it has ended`() = agentTest { scope ->
    val broken = listOf<(Told) -> Unit>({ it.watched = false }, { it.watchFails() })
    for (breaks in broken) {
      val f = fixture(scope)
      f.watch.given()
      f.watch.connected(Told().also(breaks))
      assertTrue(f.told.isEmpty())
      assertEquals(UpdatePhase.UNSEEN, f.phase())
      assertNotNull(f.run.saidEnded())
      f.ended()
      assertEquals(CommandEnd.SaidEnded, f.told.single().first)
      assertNull(f.phase())
    }
  }

  @Test
  fun `a watch that fails for a process that has ended gives its exit`() = agentTest { scope ->
    val f = fixture(scope)
    f.watch.given()
    val process = Told()
    f.watch.connected(process)
    process.watchFails(with = 3)
    f.ended()
    assertEquals(CommandEnd.Exit(3), f.told.single().first)
  }

  @Test
  fun `the exit and the press at once make one end`() = agentTest { scope ->
    repeat(50) {
      val f = fixture(scope)
      val process = Told()
      f.watch.given()
      f.watch.connected(process)
      f.run.sees(false)
      val press = scope.launch { f.run.saidEnded() }
      process.exits(0)
      press.join()
      f.ended()
      assertEquals(1, f.told.size)
      // One end: the gate takes the next change.
      assertTrue(f.gate.begin(ProgramChange.UPDATE, "claude") is Begun.Yes)
    }
  }

  @Test
  fun `a message goes only after the new version is in the book, read under the hold while another check waits`(@TempDir dir: Path) = agentTest { scope ->
    val gate = AgentGate()
    val file = fakeCli(dir, "claude", "2.1.352", updatesTo = "2.1.357")
    val book = ReadinessBook()
    val finder = AgentProgramFinder({ mapOf("PATH" to "$dir") }, book = { book }, gate = gate)
    assertEquals("2.1.352", finder.installed("claude").second)
    val reading = CompletableDeferred<Unit>()
    val go = CompletableDeferred<Unit>()
    val f = fixture(scope, gate) {
      reading.complete(Unit)
      go.await()
      finder.versions.forget("claude")
      finder.installed("claude").second
    }
    val order = CopyOnWriteArrayList<String>()
    val turn = scope.async { gate.enter("claude", GateUse.TURN).also { order += "turn ${book.all.value["claude"]?.version}" } }
    // A row looks at the same program: it waits, and does not hold the read of the owner up.
    val row = scope.async { finder.installed("claude").second }
    Files.writeString(dir.resolve("claude.version"), "2.1.357")
    f.run.ends(CommandEnd.Exit(0))
    reading.await()
    assertFalse(turn.isCompleted)
    go.complete(Unit)
    assertNotNull(turn.await())
    f.ended()
    assertEquals(listOf("turn 2.1.357"), order.toList())
    assertEquals("2.1.357", row.await())
    assertEquals("2.1.357", f.told.single().second)
    assertEquals(file.toString(), (book.all.value["claude"]?.found as ProgramFound.There).program.path)
  }

  @Test
  fun `a look at the program that never ends does not hold the gate, and one that fails does not either`() = agentTest { scope ->
    val f = fixture(scope, limitMs = 100) { awaitCancellation() }
    f.run.ends(CommandEnd.Exit(0))
    f.ended()
    assertEquals(CommandEnd.Exit(0) to null, f.told.single())
    assertNull(f.phase())
  }
}
