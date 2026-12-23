package j3.sessions

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.time.Instant

/** A process table of the test: no real process is read or signalled. Every signal is recorded. */
internal class FakeTable : ProcessTable {
  inner class Proc(override val pid: Long, override val start: Instant?, var parentPid: Long?, var user: Boolean = true, var living: Boolean = true) : ProcHandle {
    /** A process that does not end on a signal. */
    var immune = false
    override fun alive() = living
    override fun parent(): ProcHandle? = parentPid?.let { procs[it] }?.takeIf { it.living }
    override fun children(): List<ProcHandle> {
      onChildren(pid)
      return procs.values.filter { it.living && it.parentPid == pid }
    }
    override fun sameUser() = user
    override fun term(): Boolean { signals += "TERM $pid"; if (dieOn && !immune) living = false; return true }
    override fun kill(): Boolean { signals += "KILL $pid"; if (dieOn && !immune) living = false; return true }
  }
  val procs = LinkedHashMap<Long, Proc>()
  val signals = ArrayList<String>()
  var dieOn = true
  var writersOf: (Path) -> Observed<Set<Long>> = { Observed.Complete(emptySet()) }
  var selfPid = 10L
  /** Runs as a process lists its children: a test can replace a process in that moment. */
  var onChildren: (Long) -> Unit = {}

  fun add(pid: Long, parent: Long?, startMs: Long = pid, user: Boolean = true) = Proc(pid, Instant.ofEpochMilli(startMs), parent, user).also { procs[pid] = it }
  fun id(pid: Long) = procs.getValue(pid).let { ProcIdentity(it.pid, it.start!!) }

  override fun of(pid: Long): ProcHandle? = procs[pid]?.takeIf { it.living }
  override fun writers(path: Path) = writersOf(path)
  override fun self(): ProcHandle? = of(selfPid)
  /** The file of a path: as given, unless a test says what the file system finds there. */
  var realOf: (Path) -> Observed<Path?> = { Observed.Complete(it) }
  override fun realFile(path: Path) = realOf(path)
  /** The processes whose standard output is a path: the writers, unless a test says otherwise. */
  var stdoutOf: ((Path) -> Observed<Set<Long>>)? = null
  override fun stdoutWriters(path: Path) = stdoutOf?.invoke(path) ?: writers(path)
}

class LiveProcessesTest {
  private val output = Path.of("/private/tmp/claude-501/-p/s-1/tasks/b1.output")

  /** j3 (10) under launchd (1); the agent (20) under j3; claude (21); the command's zsh (30) and its sleep (31). */
  private fun table() = FakeTable().apply {
    add(1, null, 0); add(10, 1, 100); add(20, 10, 200); add(21, 20, 210); add(30, 21, 300); add(31, 30, 301)
  }

  @Test
  fun `the identity is the one writer of the task's output file under the agent, with its JDK start`() {
    // Gate 0b: the shell and its sleep both write; the root is the writer whose parent is no writer.
    val t = table().apply { writersOf = { Observed.Complete(setOf(30L, 31L)) } }
    assertEquals(Observed.Complete(t.id(30)), findRoot(t, t.id(20), output))
    t.writersOf = { Observed.Complete(setOf(30L)) }
    assertEquals(Observed.Complete(t.id(30)), findRoot(t, t.id(20), output))
  }

  @Test
  fun `two writers, a writer that is the agent, or a failed listing give no identity`() {
    val t = table().apply { add(40, 21, 400) }
    t.writersOf = { Observed.Complete(setOf(30L, 40L)) }
    assertEquals(Observed.Ambiguous, findRoot(t, t.id(20), output))
    t.writersOf = { Observed.Complete(setOf(20L)) }
    assertEquals(Observed.Ambiguous, findRoot(t, t.id(20), output))
    t.writersOf = { Observed.Failed }
    assertEquals(Observed.Failed, findRoot(t, t.id(20), output))
    t.writersOf = { Observed.Ambiguous }
    assertEquals(Observed.Ambiguous, findRoot(t, t.id(20), output))
    t.writersOf = { Observed.Complete(emptySet()) }
    assertEquals(Observed.Complete(null), findRoot(t, t.id(20), output))
  }

  @Test
  fun `a writer that is not under the agent, began before it, or is of another user is no root`() {
    val outside = table().apply { add(50, 1, 500); writersOf = { Observed.Complete(setOf(50L)) } }
    assertEquals(Observed.Ambiguous, findRoot(outside, outside.id(20), output))
    val early = table().apply { add(51, 21, 150); writersOf = { Observed.Complete(setOf(51L)) } }
    assertEquals(Observed.Ambiguous, findRoot(early, early.id(20), output))
    val other = table().apply { add(52, 21, 520, user = false); writersOf = { Observed.Complete(setOf(52L)) } }
    assertEquals(Observed.Ambiguous, findRoot(other, other.id(20), output))
    // A process gone between the listing and the look proves nothing.
    val gone = table().apply { writersOf = { Observed.Complete(setOf(30L, 99L)) } }
    assertEquals(Observed.Failed, findRoot(gone, gone.id(20), output))
  }

  @Test
  fun `a writer that began after the listing started is no root - its pid can be another process's now`() {
    // Codex on 97d50c4ff202: the writer ended after lsof named it, and its pid went to a new process.
    val t = table().apply { add(40, 21, 5_000); writersOf = { Observed.Complete(setOf(40L)) } }
    assertEquals(Observed.Ambiguous, findRoot(t, t.id(20), output, listedAt = 4_000))
    assertEquals(Observed.Complete(t.id(40)), findRoot(t, t.id(20), output, listedAt = 6_000))
  }

  @Test
  fun `an output path that is not this task's file under Claude's tasks folder finds nothing`() {
    val t = table().apply { writersOf = { error("not listed") } }
    for (path in listOf("relative/tasks/b1.output", "/x/s-1/tasks/b2.output", "/x/s-2/tasks/b1.output", "/x/s-1/other/b1.output", "/x/s-1/tasks/../tasks/b1.output")) {
      assertEquals(Observed.Complete(null), rootOfTask(t, t.id(20), path, "b1", "s-1"), path)
    }
  }

  @Test
  fun `members are what retained identities started while they lived, and a process no retained member started is ignored`() {
    val t = table().apply { add(32, 31, 302); add(60, 21, 600) }
    val members = retainedMembers(t, t.id(30), setOf(t.id(30)), forbiddenPids(t, t.id(20)))
    assertEquals(setOf(t.id(30), t.id(31), t.id(32)), members)
  }

  @Test
  fun `a child that outlives its parent stays a member`() {
    val t = table()
    val first = retainedMembers(t, t.id(30), setOf(t.id(30)), forbiddenPids(t, t.id(20)))
    t.procs.getValue(30).living = false
    t.procs.getValue(31).parentPid = 1
    assertEquals(setOf(t.id(31)), retainedMembers(t, t.id(30), first, forbiddenPids(t, t.id(20))))
  }

  @Test
  fun `the agent, its ancestors, j3, its ancestors and pid 1 are never members, whatever the table says`() {
    val t = table()
    // A table that says the agent and j3 are under the root: a lie that membership refuses.
    t.procs.getValue(20).parentPid = 30
    t.procs.getValue(10).parentPid = 31
    val members = retainedMembers(t, t.id(30), setOf(t.id(30), t.id(20), t.id(10), t.id(1)), forbiddenPids(t, t.id(20)))
    assertTrue(members.none { it.pid in setOf(1L, 10L, 20L, 21L) }, "$members")
  }

  @Test
  fun `a signal goes only to the root or a retained member with the same start, never to the agent or j3`() {
    val t = table()
    val forbidden = forbiddenPids(t, t.id(20))
    val retained = setOf(t.id(30), t.id(31))
    // Codex on the plan and the lead's rule: the agent and j3 are refused also when a bug puts them in the set.
    for (target in listOf(t.id(20), t.id(10), t.id(1), t.id(21))) {
      assertEquals(SignalResult.REFUSED, signalMember(t, target, t.id(30), retained + target, forbidden, force = false), "$target")
    }
    // Not a member of the root: refused.
    t.add(70, 21, 700)
    assertEquals(SignalResult.REFUSED, signalMember(t, t.id(70), t.id(30), retained, forbidden, force = false))
    // The number now has another start: refused, nothing sent.
    assertEquals(SignalResult.GONE, signalMember(t, ProcIdentity(31, Instant.ofEpochMilli(999)), t.id(30), retained + ProcIdentity(31, Instant.ofEpochMilli(999)), forbidden, force = true))
    // Another user's process: refused.
    t.procs.getValue(31).user = false
    assertEquals(SignalResult.REFUSED, signalMember(t, t.id(31), t.id(30), retained, forbidden, force = true))
    assertEquals(emptyList<String>(), t.signals)
    assertEquals(SignalResult.SENT, signalMember(t, t.id(30), t.id(30), retained, forbidden, force = false))
    assertEquals(listOf("TERM 30"), t.signals)
  }

  @Test
  fun `the writers of the recorded session are the shell and its sleep`() {
    // Gate 0b, live-work-procs.txt: `lsof -nP -Fpa` of a task's output file, one field a line.
    val line = checkNotNull(javaClass.getResourceAsStream("/j3/agents/acp/live-work-procs.txt")).bufferedReader().readLines()
      .first { "lsof bwe79mgqk.output: p" in it }.substringAfter(": ")
    assertEquals(setOf(96336L, 96337L), lsofWriters(line.split(' ').joinToString("\n")))
    assertEquals(setOf(5L), lsofWriters("p5\nf3\nar\nf4\nau\np6\nf1\nar"))
  }

  @Test
  fun `the first command of the recorded session is found among helpers that began beside it`() {
    // Gate 0b, live-work-procs.txt: the first line names the sleep, its zsh, claude, the adapter and j3 with their
    // starts; the third the writers of the command's file. Two helpers of claude are put beside the zsh (#80).
    val lines = checkNotNull(javaClass.getResourceAsStream("/j3/agents/acp/live-work-procs.txt")).bufferedReader().readLines()
    val chain = Regex("(\\d+)\\[(\\S+) start=([^\\]]+)]").findAll(lines.first()).map { m -> m.groupValues.let { Triple(it[1].toLong(), it[2], Instant.parse(it[3])) } }.take(5).toList()
    assertEquals(listOf("sleep", "zsh", "claude", "claude-agent-acp", "java"), chain.map { it.second })
    val t = FakeTable()
    chain.forEachIndexed { i, (pid, _, start) -> t.procs[pid] = t.Proc(pid, start, chain.getOrNull(i + 1)?.first) }
    val (zsh, claude, agent) = chain.drop(1)
    t.selfPid = chain.last().first
    val began = zsh.third.toEpochMilli()
    t.add(96_330, claude.first, began - 700); t.add(96_340, claude.first, began + 40)
    val text = lines.first { "lsof bwe79mgqk.output: p" in it }.substringAfter(": ").split(' ').joinToString("\n")
    t.writersOf = { Observed.Complete(lsofWriters(text)) }
    t.stdoutOf = { Observed.Complete(lsofStdoutWriters(text)) }
    fun root(others: List<CallWindow> = emptyList()) =
      rootOfCommand(t, t.id(agent.first), "/x/-p/s-1/tasks/bwe79mgqk.output", "bwe79mgqk", "s-1", CallWindow(began - 500, began + 100), others, began + 5_000)
    assertEquals(Observed.Complete(t.id(zsh.first)), root())
    assertEquals(Observed.Ambiguous, root(listOf(CallWindow(began - 10, began + 10))))
  }

  @Test
  fun `a member under a living root must still be its descendant`() {
    val t = table()
    val forbidden = forbiddenPids(t, t.id(20))
    val retained = setOf(t.id(30), t.id(31))
    // The sleep moved under claude while the root lives: no descendant of the root now.
    t.procs.getValue(31).parentPid = 21
    assertEquals(SignalResult.REFUSED, signalMember(t, t.id(31), t.id(30), retained, forbidden, force = true))
    assertEquals(emptyList<String>(), t.signals)
  }

  @Test
  fun `after the root ended no process is added - what survivors start later is never a member`() {
    val t = table()
    val root = t.id(30)
    t.procs.getValue(30).living = false
    t.add(32, 31, 302)
    assertEquals(setOf(t.id(31)), retainedMembers(t, root, setOf(t.id(31)), setOf(1L, 10L, 20L)))
  }

  @Test
  fun `a parent replaced while its children are listed gives no member`() {
    val t = table()
    t.onChildren = { pid ->
      if (pid == 31L && t.procs.getValue(31).start == Instant.ofEpochMilli(301)) {
        // The sleep ends; its pid goes to a new process, which starts a child.
        t.procs[31] = t.Proc(31, Instant.ofEpochMilli(999), 21)
        t.add(33, 31, 1_000)
      }
    }
    val members = retainedMembers(t, t.id(30), setOf(t.id(31)), setOf(1L, 10L, 20L))
    assertTrue(33L !in members.map { it.pid }, "$members")
  }

  @Test
  fun `a path whose real file is another session's, or no regular file, finds no root`() {
    val t = table().apply { writersOf = { Observed.Complete(setOf(30L)) } }
    val path = "/x/-p/s-1/tasks/b1.output"
    t.realOf = { Observed.Complete(Path.of("/x/-p/s-2/tasks/b1.output")) }
    assertEquals(Observed.Complete(null), rootOfTask(t, t.id(20), path, "b1", "s-1"))
    t.realOf = { Observed.Complete(null) }
    assertEquals(Observed.Complete(null), rootOfTask(t, t.id(20), path, "b1", "s-1"))
    t.realOf = { Observed.Complete(it) }
    assertEquals(Observed.Complete(t.id(30)), rootOfTask(t, t.id(20), path, "b1", "s-1"))
  }

  /** The output path of command A, and the time of its call: A's shell (30) began at 300. */
  private val pathA = "/x/-p/s-1/tasks/b1.output"
  private val windowA = CallWindow(250, 350)

  private fun rootOfA(t: FakeTable, others: List<CallWindow> = emptyList(), now: Long = 1_000) =
    rootOfCommand(t, t.id(20), pathA, "b1", "s-1", windowA, others, now, before = 0, after = 0)

  @Test
  fun `the root is the one process that began under the agent in its call's time, and the file only confirms it`() {
    val t = table().apply { writersOf = { Observed.Complete(setOf(30L, 31L)) } }
    assertEquals(Observed.Complete(t.id(30)), rootOfA(t))
    // Until the time is over a process can still begin in it.
    assertEquals(Observed.Ambiguous, rootOfA(t, now = 350))
    // No writer: nothing yet.
    t.writersOf = { Observed.Complete(emptySet()) }
    assertEquals(Observed.Complete(null), rootOfA(t))
  }

  @Test
  fun `a writer that began outside the call's time is no root, whatever A's path names`() {
    // Codex on cdf589a2bac5: A's path names B's file (a link put there after the checks, or a second name of it).
    // B's shell (40) and its sleep (41) began in the time of B's call.
    val t = table().apply { add(40, 21, 600); add(41, 40, 601); writersOf = { Observed.Complete(setOf(40L, 41L)) } }
    assertEquals(Observed.Ambiguous, rootOfA(t, others = listOf(CallWindow(550, 650))))
    assertEquals(Observed.Ambiguous, rootOfA(t))
  }

  @Test
  fun `of several processes that began in the call's time, the root is the one whose standard output is the file`() {
    // #80: in the first seconds of a session the agent starts helpers of its own beside the command.
    val t = table().apply { add(35, 21, 299); add(36, 21, 320); add(37, 20, 340); add(38, 36, 345); writersOf = { Observed.Complete(setOf(30L, 31L)) } }
    assertEquals(Observed.Complete(t.id(30)), rootOfA(t))
    // The children of the command do not count: they began under it.
    val own = table().apply { add(32, 31, 330); writersOf = { Observed.Complete(setOf(30L, 31L)) } }
    assertEquals(Observed.Complete(own.id(30)), rootOfA(own))
  }

  @Test
  fun `with none or two of several processes on the file there is no root`() {
    val t = table().apply { add(35, 21, 320); writersOf = { Observed.Complete(setOf(30L, 31L)) } }
    t.stdoutOf = { Observed.Complete(emptySet()) }
    assertEquals(Observed.Ambiguous, rootOfA(t))
    t.stdoutOf = { Observed.Complete(setOf(30L, 35L)) }
    assertEquals(Observed.Ambiguous, rootOfA(t))
    t.stdoutOf = { Observed.Failed }
    assertEquals(Observed.Failed, rootOfA(t))
    // Both write it: neither is the other's child.
    t.stdoutOf = null
    t.writersOf = { Observed.Complete(setOf(30L, 31L, 35L)) }
    assertEquals(Observed.Ambiguous, rootOfA(t))
  }

  @Test
  fun `a helper that began in the call's time is no root, also when the command's own process has ended`() {
    val t = table().apply { add(35, 21, 320); add(36, 21, 330) }
    t.procs.getValue(30).living = false
    t.procs.getValue(31).living = false
    // Nobody writes the file: nothing. A helper that has it open beside its own output: still none.
    assertEquals(Observed.Complete(null), rootOfA(t))
    t.writersOf = { Observed.Complete(setOf(35L)) }
    t.stdoutOf = { Observed.Complete(emptySet()) }
    assertEquals(Observed.Ambiguous, rootOfA(t))
  }

  @Test
  fun `another command's process among several is no root`() {
    // B (40) began in A's time and in B's own; A's path names B's file, on B's standard output.
    val t = table().apply { add(35, 21, 320); add(40, 21, 330); writersOf = { Observed.Complete(setOf(40L)) } }
    assertEquals(Observed.Ambiguous, rootOfA(t, others = listOf(CallWindow(325, 400))))
  }

  @Test
  fun `the agent and its own process are never the root, also when the session began in the call's time`() {
    // The agent (20) or claude (21) on the file: the agent is refused; claude began before the call, or with it and
    // then the command's shell is no top of its own.
    val t = table().apply { add(35, 21, 320) }
    for (pid in listOf(20L, 21L)) {
      t.writersOf = { Observed.Complete(setOf(pid)) }
      assertEquals(Observed.Ambiguous, rootOfA(t), "$pid")
    }
    val fresh = FakeTable().apply {
      add(1, null, 0); add(10, 1, 100); add(20, 10, 200); add(21, 20, 260); add(30, 21, 300); add(31, 30, 301); add(35, 20, 320)
      writersOf = { Observed.Complete(setOf(30L, 31L)) }
    }
    assertEquals(Observed.Ambiguous, rootOfA(fresh))
  }

  @Test
  fun `a process that began in another call's time is no root, also when the command's own process has ended`() {
    // B (40) began at the same time as A, and A's own shell has ended: only the time of B's call tells them apart.
    val t = table().apply { add(40, 21, 320); writersOf = { Observed.Complete(setOf(40L)) } }
    t.procs.getValue(30).living = false
    t.procs.getValue(31).living = false
    assertEquals(Observed.Ambiguous, rootOfA(t, others = listOf(CallWindow(300, 360))))
  }

  @Test
  fun `a process under the agent with no start gives no root`() {
    val t = table().apply { procs[36] = Proc(36, null, 21); writersOf = { Observed.Complete(setOf(30L, 31L)) } }
    assertEquals(Observed.Ambiguous, rootOfA(t))
  }

  @Test
  fun `a child that an older command started in the call's time is no root, also when the command's own process has ended`() {
    // Codex on 811c6b68800d: B's shell (40) began before A's call; its child (41) began in A's time and writes B's
    // file, which A's path now names. A's own shell has ended.
    val t = table().apply { add(40, 21, 220); add(41, 40, 320); writersOf = { Observed.Complete(setOf(41L)) } }
    t.procs.getValue(30).living = false
    t.procs.getValue(31).living = false
    assertEquals(Observed.Ambiguous, rootOfA(t))
  }

  @Test
  fun `a process whose standard output is not the file is no root`() {
    // A hook or a server of the agent: it writes to the agent, and the file only on another descriptor.
    val t = table().apply { writersOf = { Observed.Complete(setOf(30L, 31L)) }; stdoutOf = { Observed.Complete(setOf(31L)) } }
    assertEquals(Observed.Ambiguous, rootOfA(t))
  }

  @Test
  fun `a listing of children that may be cut gives no root`() {
    val t = table().apply { writersOf = { Observed.Complete(setOf(30L, 31L)) } }
    for (pid in 1_000L until 1_000L + 256) t.add(pid, 21, 215)
    assertEquals(Observed.Ambiguous, rootOfA(t))
  }

  @Test
  fun `the standard output of the recorded session is the shell's and the sleep's`() {
    val text = "p96336\nf1\naw\nf2\naw\np96337\nf1\naw\nf2\naw\np5\nf3\naw\n"
    assertEquals(setOf(96336L, 96337L), lsofStdoutWriters(text))
    assertEquals(setOf(96336L, 96337L, 5L), lsofWriters(text))
  }

  @Test
  fun `what an older command of the agent started is no root, also when a helper began beside it`() {
    // Codex on 214614598877: the agent is claude itself (20), so B's shell (40) is its child and B's child (41) stands
    // as deep as a command can. It began in A's time and has the file as its output. B's own call was at 215 to 225.
    val t = table().apply { add(40, 20, 220); add(41, 40, 320); add(35, 20, 330); writersOf = { Observed.Complete(setOf(41L)) } }
    t.procs.getValue(30).living = false
    t.procs.getValue(31).living = false
    assertEquals(Observed.Ambiguous, rootOfA(t, others = listOf(CallWindow(215, 225))))
  }

  @Test
  fun `a process that can no longer be traced to the agent is no root`() {
    // B's shell (40) exits after the look under the agent: its child (41), which began in A's time, is an orphan
    // when its parents are looked at.
    val t = table().apply { add(40, 20, 220); add(41, 40, 320); writersOf = { Observed.Complete(setOf(41L)) } }
    t.procs.getValue(30).living = false
    t.procs.getValue(31).living = false
    for (parent in listOf<Long?>(null, 1L)) {
      var listed = 0
      t.procs.getValue(41).parentPid = 40
      val orphaned = object : ProcessTable by t {
        override fun of(pid: Long): ProcHandle? {
          // The agent (20) is looked up for the look under it; the writer after that is looked up for its parents.
          if (pid == 20L) listed++
          if (pid == 41L && listed > 0) t.procs.getValue(41).parentPid = parent
          return t.of(pid)
        }
      }
      assertEquals(Observed.Ambiguous, rootOfCommand(orphaned, t.id(20), pathA, "b1", "s-1", windowA, listOf(CallWindow(215, 225)), 1_000, before = 0, after = 0), "$parent")
    }
  }

  @Test
  fun `a parent that began a little before its late call was seen still belongs to that call`() {
    val t = table().apply { add(40, 20, 8_000); add(41, 40, 20_100); writersOf = { Observed.Complete(setOf(41L)) } }
    fun root(others: List<CallWindow>) = rootOfCommand(t, t.id(20), pathA, "b1", "s-1", CallWindow(20_000, 20_200), others, 30_000)
    assertEquals(Observed.Complete(t.id(41)), root(emptyList()))
    assertEquals(Observed.Ambiguous, root(listOf(CallWindow(9_000, 9_100))))
  }
}
