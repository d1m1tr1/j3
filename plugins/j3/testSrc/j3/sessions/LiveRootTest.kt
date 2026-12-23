package j3.sessions

import j3.git.inOwnGroup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * The root of a command on real processes and real files (Codex on cdf589a2bac5). A fake agent of this test, a
 * `/bin/sh` in a group of its own, starts command A (`sleep 60 > a.output`), waits on a pipe, then starts command
 * B (`sleep 60 > b.output`). A then makes its path name B's file. The root of A must never be B's sleep. No signal
 * is sent here: the test only ends the processes that it started itself.
 */
class LiveRootTest {
  @TempDir lateinit var temp: Path

  private class Agent(val process: Process, val id: ProcIdentity, val a: ProcIdentity, val b: ProcIdentity, val windowA: CallWindow, val windowB: CallWindow)

  private val tasks: Path by lazy { Files.createDirectories(temp.resolve("-p").resolve("s-1").resolve("tasks")) }
  private val pathA: Path get() = tasks.resolve("a.output")
  private val pathB: Path get() = tasks.resolve("b.output")

  /** The one child of [agent] that is a `sleep` and is not [not], when it is there. */
  private fun sleepUnder(agent: Process, not: ProcIdentity?): ProcIdentity? =
    agent.toHandle().children().toList().filter { it.info().command().orElse("").endsWith("/sleep") }
      .mapNotNull { h -> h.info().startInstant().orElse(null)?.let { ProcIdentity(h.pid(), it) } }.singleOrNull { it != not }

  private fun waitFor(what: String, get: () -> ProcIdentity?): ProcIdentity {
    val until = System.currentTimeMillis() + 5_000
    while (true) {
      get()?.let { return it }
      check(System.currentTimeMillis() < until) { "$what did not start" }
      Thread.sleep(10)
    }
  }

  private fun startAgent(): Agent {
    val go = temp.resolve("go")
    check(ProcessBuilder("/usr/bin/mkfifo", go.toString()).start().waitFor() == 0)
    val script = "sleep 60 > \"$1\" & read _ < \"$3\"; sleep 60 > \"$2\" & wait"
    val fromA = System.currentTimeMillis()
    val (command, _) = inOwnGroup(listOf("/bin/sh", "-c", script, "sh", pathA.toString(), pathB.toString(), go.toString()))
    val p = ProcessBuilder(command).start()
    try {
      val a = waitFor("A") { sleepUnder(p, null) }
      val toA = System.currentTimeMillis()
      val id = identityOf(RealProcesses.of(p.pid()) ?: error("no agent")) ?: error("no start")
      // B begins well after A's time, also with the slack that j3 gives a call.
      Thread.sleep(ROOT_SLACK_BEFORE_MS + 500)
      val fromB = System.currentTimeMillis()
      Files.writeString(go, "\n")
      val b = waitFor("B") { sleepUnder(p, a) }
      val toB = System.currentTimeMillis()
      check(Files.isRegularFile(pathA) && Files.isRegularFile(pathB))
      return Agent(p, id, a, b, CallWindow(fromA, toA), CallWindow(fromB, toB))
    }
    catch (e: Throwable) {
      end(p)
      throw e
    }
  }

  /** Ends the fake agent of this test and the sleeps that it started. */
  private fun end(p: Process) {
    p.toHandle().descendants().forEach { it.destroyForcibly() }
    p.destroyForcibly()
    p.waitFor(5, TimeUnit.SECONDS)
  }

  private fun rootOfA(table: ProcessTable, agent: Agent) = rootOfCommand(
    table, agent.id, pathA.toString(), "a", "s-1", agent.windowA, listOf(agent.windowB), System.currentTimeMillis() + 1_000,
  )

  @Test
  fun `lsof is found where macOS or Linux keeps it, and the first place stands when there is none`() {
    val linux = temp.resolve("lsof").also { Files.createFile(it); it.toFile().setExecutable(true) }.toString()
    val none = temp.resolve("none").toString()
    assertEquals(linux, lsofProgram(listOf(none, linux)))
    assertEquals(none, lsofProgram(listOf(none, none + "2")))
  }

  @Test
  fun `with no change of its file the root of A is A's own sleep`() {
    val agent = startAgent()
    try {
      assertEquals(Observed.Complete(agent.a), rootOfA(RealProcesses, agent))
    }
    finally {
      end(agent.process)
    }
  }

  @Test
  fun `a second name of B's file at A's path, with B's first name removed, never makes B the root of A`() {
    val agent = startAgent()
    try {
      Files.delete(pathA)
      Files.createLink(pathA, pathB)
      Files.delete(pathB)
      // The file now passes every check of the path: one name, no link. Its writer is B's sleep.
      assertTrue(taskFileUnlinked(pathA))
      val found = rootOfA(RealProcesses, agent)
      assertNotEquals(Observed.Complete(agent.b), found)
      assertEquals(Observed.Ambiguous, found)
      assertTrue(RealProcesses.of(agent.b.pid)?.start == agent.b.start)
      // Also when A's own sleep has ended: nothing else began in A's time.
      ProcessHandle.of(agent.a.pid).filter { it.info().startInstant().orElse(null) == agent.a.start }.ifPresent { it.destroyForcibly(); it.onExit().get(5, TimeUnit.SECONDS) }
      assertEquals(Observed.Ambiguous, rootOfA(RealProcesses, agent))
    }
    finally {
      end(agent.process)
    }
  }

  @Test
  fun `a link put at A's path after its checks and before lsof never makes B the root of A`() {
    val agent = startAgent()
    try {
      // The swap runs between the checks of the path and the listing of its writers.
      val swapping = object : ProcessTable by RealProcesses {
        override fun writers(path: Path): Observed<Set<Long>> {
          Files.delete(pathA)
          Files.createSymbolicLink(pathA, pathB)
          return RealProcesses.writers(path)
        }
      }
      val found = rootOfA(swapping, agent)
      assertTrue(Files.isSymbolicLink(pathA))
      assertNotEquals(Observed.Complete(agent.b), found)
      assertEquals(Observed.Ambiguous, found)
    }
    finally {
      end(agent.process)
    }
  }

  @Test
  fun `among helpers that the agent starts at the same moment only the command's own sleep is found and ended`() {
    // #80, the first seconds of a session: the agent starts two helpers and the command together. Every process is a
    // `sleep` of this test, and only the command's gets a signal.
    val from = System.currentTimeMillis()
    val (command, _) = inOwnGroup(listOf("/bin/sh", "-c", "sleep 61 > /dev/null & sleep 60 > \"$1\" & sleep 62 > \"$2\" & wait", "sh", pathA.toString(), temp.resolve("helper.log").toString()))
    val p = ProcessBuilder(command).start()
    try {
      fun sleeps() = p.toHandle().children().toList().filter { it.info().command().orElse("").endsWith("/sleep") }
      val until = System.currentTimeMillis() + 5_000
      while (sleeps().size < 3) { check(System.currentTimeMillis() < until) { "the sleeps did not start" }; Thread.sleep(10) }
      val window = CallWindow(from, System.currentTimeMillis())
      val agent = identityOf(RealProcesses.of(p.pid()) ?: error("no agent")) ?: error("no start")
      val tops = (newTops(RealProcesses, agent, window, ROOT_SLACK_BEFORE_MS, ROOT_SLACK_AFTER_MS) as Observed.Complete).value
      assertEquals(3, tops.size)
      val own = (RealProcesses.stdoutWriters(pathA) as Observed.Complete).value.single()
      val found = rootOfCommand(RealProcesses, agent, pathA.toString(), "a", "s-1", window, emptyList(), System.currentTimeMillis() + 1_000)
      val root = (found as Observed.Complete).value ?: error("no root")
      assertEquals(own, root.pid)
      val forbidden = forbiddenPids(RealProcesses, agent)
      for (other in tops - root + agent) assertEquals(SignalResult.REFUSED, signalMember(RealProcesses, other, root, setOf(root), forbidden, force = false))
      assertEquals(SignalResult.SENT, signalMember(RealProcesses, root, root, setOf(root), forbidden, force = false))
      ProcessHandle.of(root.pid).ifPresent { it.onExit().get(5, TimeUnit.SECONDS) }
      assertTrue((tops - root + agent).all { freshHandle(RealProcesses, it) != null })
    }
    finally {
      end(p)
    }
  }
}
