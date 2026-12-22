package j3.sessions

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.nio.file.Path

class LiveCheckTest {
  private val owner = Owner(1, "s-1")
  private val path = "/private/tmp/claude-501/-p/s-1/tasks/b1.output"

  /** The table of [LiveProcessesTest]: j3 10, the agent 20, claude 21, the shell 30 and its sleep 31. */
  private fun table() = FakeTable().apply {
    add(1, null, 0); add(10, 1, 100); add(20, 10, 200); add(21, 20, 210); add(30, 21, 300); add(31, 30, 301)
    writersOf = { p -> if (p == Path.of(path)) Observed.Complete(setOf(30L, 31L)) else Observed.Complete(emptySet()) }
  }

  private class Harness(val table: FakeTable, var state: LiveWorkState) {
    var agentLives = true
    var reads = 4L
    var readOk = true
    var onRead: () -> Unit = {}
    var noRecord = false
    var now = 1_000L
    val retained = HashMap<String, Set<ProcIdentity>>()
    var calls = emptyList<Pair<String, CallWindow>>()
    val check = LiveCheck(
      table, entries = { state.entries }, agentOf = { if (agentLives) table.id(20) else null }, sessionId = { "s-1" },
      reads = { _ -> reads },
      readRound = { _ -> if (noRecord) null else { onRead(); if (readOk) { reads++; ReadOutcome(true, reads) } else ReadOutcome(false, reads) } },
      retained = { retained[it].orEmpty() }, retain = { key, set -> retained[key] = set },
      apply = { state = apply(state, it) }, now = { now }, calls = { calls },
    ).apply { slackBeforeMs = 0; slackAfterMs = 0 }
    fun entry() = state.entries.single()
  }

  private fun harness(identity: ProcIdentity? = null) = table().let { t ->
    // Its call was seen at 250; its shell began at 300.
    val e = LiveEntry("bg-a", "b1", LiveKind.COMMAND, LiveProvider.CLAUDE, owner, "sleep 60", "sleep 60", 500, outputPath = path, toolKey = "t-a", identity = identity, callSeenAt = 250)
    Harness(t, LiveWorkState().let { apply(it, LiveSignal.Started(e)) })
  }

  @Test
  fun `the check finds the command's root once and keeps it, with its members`() = runBlocking {
    val h = harness()
    h.check.once()
    assertEquals(h.table.id(30), h.entry().identity)
    h.check.once()
    assertEquals(setOf(h.table.id(30), h.table.id(31)), h.retained["bg-a"])
  }

  @Test
  fun `an identity gone ends its entry ENDED with no result, after one successful record read that started later`() = runBlocking {
    val h = harness()
    h.check.once()
    h.table.procs.getValue(30).living = false
    h.table.procs.getValue(31).living = false
    h.check.once()
    assertEquals(LiveState.ENDED, h.entry().state)
    assertEquals(EndedBy.CHECK, h.entry().endedBy)
    assertNull(h.entry().exit)
  }

  @Test
  fun `an identity gone while the record cannot be read ends nothing yet`() = runBlocking {
    val h = harness()
    h.check.once()
    h.table.procs.getValue(30).living = false
    h.readOk = false
    h.check.once()
    assertEquals(LiveState.RUNNING, h.entry().state)
  }

  @Test
  fun `a writer that closed its file while its process lives ends nothing`() = runBlocking {
    val h = harness()
    h.check.once()
    h.table.writersOf = { Observed.Complete(emptySet()) }
    h.check.once()
    assertEquals(LiveState.RUNNING, h.entry().state)
  }

  @Test
  fun `a record end in that round wins over the check`() = runBlocking {
    val h = harness()
    h.check.once()
    h.table.procs.getValue(30).living = false
    h.onRead = { h.state = apply(h.state, LiveSignal.RecordEnded("bg-a", owner, LiveState.FAILED, 2, 900)) }
    h.check.once()
    assertEquals(LiveState.FAILED, h.entry().state)
    assertEquals(2, h.entry().exit)
    assertEquals(EndedBy.RECORD, h.entry().endedBy)
  }

  @Test
  fun `a process never found ends nothing`() = runBlocking {
    val h = harness()
    h.table.writersOf = { Observed.Complete(emptySet()) }
    repeat(3) { h.check.once() }
    assertEquals(LiveState.RUNNING, h.entry().state)
    assertNull(h.entry().identity)
  }

  @Test
  fun `a failed listing ends nothing and keeps the last facts`() = runBlocking {
    val h = harness()
    h.table.writersOf = { Observed.Failed }
    h.check.once()
    assertNull(h.entry().identity)
    assertEquals(LiveState.RUNNING, h.entry().state)
  }

  @Test
  fun `with no living agent no identity is established`() = runBlocking {
    val h = harness()
    h.agentLives = false
    h.check.once()
    assertNull(h.entry().identity)
  }

  @Test
  fun `a process whose start the system does not give now is not taken for gone`() = runBlocking {
    // Codex on 97d50c4ff202: an unknown start is no proof of an end.
    val h = harness()
    h.check.once()
    h.table.procs[30] = h.table.Proc(30, null, 21)
    h.check.once()
    assertEquals(LiveState.RUNNING, h.entry().state)
  }

  @Test
  fun `a command whose agent is gone ends by its process alone, with no record to read`() = runBlocking {
    // Codex on 97d50c4ff202: the follower went with the agent; the process gone is all that can be known.
    val h = harness(identity = null)
    h.check.once()
    h.state = apply(h.state, LiveSignal.AgentExited(owner, 2_000, setOf(h.table.id(30))))
    h.agentLives = false
    h.noRecord = true
    h.table.procs.getValue(30).living = false
    h.check.once()
    assertEquals(LiveState.ENDED, h.entry().state)
  }

  @Test
  fun `no entry is ended by its age`() = runBlocking {
    val h = harness()
    h.check.once()
    h.now += 24 * 3_600_000L
    repeat(3) { h.check.once() }
    assertEquals(LiveState.RUNNING, h.entry().state)
  }

  @Test
  fun `a command with no time of its call gets no identity`() = runBlocking {
    val h = harness()
    h.state = LiveWorkState().let { apply(it, LiveSignal.Started(h.entry().copy(callSeenAt = null))) }
    repeat(2) { h.check.once() }
    assertNull(h.entry().identity)
  }

  @Test
  fun `a process that began in the time of another command's call is not this command's root`() = runBlocking {
    // Codex on cdf589a2bac5: two calls at once; the file of this one names the other's process, or its own.
    val h = harness()
    val other = LiveEntry("bg-b", "b2", LiveKind.COMMAND, LiveProvider.CLAUDE, owner, "sleep 9", "sleep 9", 480, outputPath = path.replace("b1", "b2"), callSeenAt = 280)
    h.state = apply(h.state, LiveSignal.Started(other))
    h.check.once()
    assertNull(h.state.entries.single { it.key == "bg-a" }.identity)
    assertNull(h.state.entries.single { it.key == "bg-b" }.identity)
  }

  @Test
  fun `a process that began in the time of another tool call is not the root - its own call does not count`() = runBlocking {
    val h = harness()
    h.calls = listOf("t-a" to CallWindow(250, 500), "t-other" to CallWindow(290, 310))
    h.check.once()
    assertNull(h.entry().identity)
    h.calls = listOf("t-a" to CallWindow(250, 500), "t-other" to CallWindow(400, 450))
    h.check.once()
    assertEquals(h.table.id(30), h.entry().identity)
  }

  @Test
  fun `while the system gives no start of a process the entry cannot be signalled, and can again after`() = runBlocking {
    val h = harness()
    h.check.once()
    assertEquals(true, h.entry().canSignal)
    val shell = h.table.procs.getValue(30)
    h.table.procs[30] = h.table.Proc(30, null, 21)
    h.check.once()
    assertEquals(LiveState.RUNNING, h.entry().state)
    assertEquals(false, h.entry().canSignal)
    assertEquals(false, h.entry().canStopDirectly)
    h.table.procs[30] = shell
    h.check.once()
    assertEquals(true, h.entry().canSignal)
    assertEquals(h.table.id(30), h.entry().identity)
  }

  @Test
  fun `a process under another command's root is never a command's own, also when that command's call is not known`() = runBlocking {
    val h = harness()
    // B's shell (40) is known, by its identity only; its child (41) began in A's time and writes A's file.
    h.table.add(40, 20, 220); h.table.add(41, 40, 320)
    h.table.writersOf = { Observed.Complete(setOf(41L)) }
    h.table.procs.getValue(30).living = false
    h.table.procs.getValue(31).living = false
    h.state = apply(h.state, LiveSignal.Started(LiveEntry("bg-b", "b2", LiveKind.COMMAND, LiveProvider.CLAUDE, owner, "make", "make", 230, identity = h.table.id(40))))
    h.check.once()
    assertNull(h.state.entries.single { it.key == "bg-a" }.identity)
  }
}
