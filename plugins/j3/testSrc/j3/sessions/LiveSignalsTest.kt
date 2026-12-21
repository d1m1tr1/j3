package j3.sessions

import j3.git.inOwnGroup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit

/**
 * The real signal adapter ([RealProcesses], [signalMember]) on the bundled runtime. It signals only a `/bin/sleep`
 * that this test starts itself, in a group of its own, after its identity was checked. Every other target here is
 * refused before any signal.
 */
class LiveSignalsTest {
  /** Starts `/bin/sleep 30` in a group of its own; the identity is taken from the JDK and checked. */
  private fun sleep(): Pair<Process, ProcIdentity> {
    val (command, _) = inOwnGroup(listOf("/bin/sleep", "30"))
    val p = ProcessBuilder(command).start()
    val h = RealProcesses.of(p.pid()) ?: error("no process")
    val id = identityOf(h) ?: error("no start")
    // It is this test's own child, a sleep of 30.
    check(p.toHandle().info().command().orElse("").endsWith("/sleep") || p.toHandle().info().command().orElse("").endsWith("/perl"))
    return p to id
  }

  @Test
  fun `SIGTERM ends a sleep that this test started in its own group`() {
    val (p, id) = sleep()
    try {
      // perl execs the sleep: wait until the process is the sleep itself. Its pid and start stay those that were kept.
      val until = System.currentTimeMillis() + 5_000
      while (!p.toHandle().info().command().orElse("").endsWith("/sleep")) {
        check(System.currentTimeMillis() < until) { "the sleep did not start" }
        Thread.sleep(20)
      }
      // The identity kept at the start, compared with the process now: never a pid looked up again on its own.
      check(p.isAlive && RealProcesses.of(id.pid)?.start == id.start)
      assertEquals(SignalResult.SENT, signalMember(RealProcesses, id, id, setOf(id), forbiddenPids(RealProcesses, null), force = false))
      assertTrue(p.waitFor(5, TimeUnit.SECONDS))
      assertEquals(143, p.exitValue())
      assertEquals(SignalResult.GONE, signalMember(RealProcesses, id, id, setOf(id), forbiddenPids(RealProcesses, null), force = true))
    }
    finally {
      if (p.isAlive) p.destroyForcibly()
    }
  }

  @Test
  fun `the adapter refuses a pid whose start differs`() {
    val (p, id) = sleep()
    try {
      val other = ProcIdentity(id.pid, id.start.plusMillis(1))
      assertEquals(SignalResult.GONE, signalMember(RealProcesses, other, other, setOf(other), forbiddenPids(RealProcesses, null), force = true))
      assertTrue(p.isAlive)
    }
    finally {
      p.destroyForcibly()
      p.waitFor(5, TimeUnit.SECONDS)
    }
  }

  @Test
  fun `the agent's process and j3's own process are refused, also when they are put among the members`() {
    val (p, root) = sleep()
    try {
      // j3: this test's own process (the JDK refuses to destroy it too). The agent: a second sleep of this test
      // stands in for it, so no pid from outside the test is ever handed to the signal code.
      val j3 = identityOf(RealProcesses.self()!!)!!
      val (agentProcess, agent) = sleep()
      val forbidden = forbiddenPids(RealProcesses, agent)
      try {
      for (target in listOf(j3, agent)) {
        assertEquals(SignalResult.REFUSED, signalMember(RealProcesses, target, root, setOf(root, target), forbidden, force = false), "$target")
        assertEquals(SignalResult.REFUSED, signalMember(RealProcesses, target, root, setOf(root, target), forbidden, force = true), "$target")
        // Also as the root itself.
        assertEquals(SignalResult.REFUSED, signalMember(RealProcesses, target, target, setOf(target), forbidden, force = true), "$target")
      }
      assertTrue(agentProcess.isAlive)
      }
      finally {
        agentProcess.destroyForcibly()
        agentProcess.waitFor(5, TimeUnit.SECONDS)
      }
      // A process that is no descendant of the kept root is refused while the root lives: a second sleep of this test.
      val (q, other) = sleep()
      try {
        assertEquals(SignalResult.REFUSED, signalMember(RealProcesses, root, other, setOf(root, other), forbidden, force = false))
        assertTrue(q.isAlive)
      }
      finally {
        q.destroyForcibly()
        q.waitFor(5, TimeUnit.SECONDS)
      }
      assertTrue(p.isAlive)
    }
    finally {
      p.destroyForcibly()
      p.waitFor(5, TimeUnit.SECONDS)
    }
  }
}
