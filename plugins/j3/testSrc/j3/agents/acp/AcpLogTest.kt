package j3.agents.acp

import j3.agents.SteerOutcome
import j3.agents.agentTest
import j3.agents.replay.ReplayAgent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger

/** The log holds no words of an agent: an error of an agent is logged by its class and its code. */
class AcpLogTest {
  /** Stands for a key in the words of an agent. It is no key of anything. */
  private val fake = "sk-FAKE-not-a-key-0000"

  private fun <T> logged(block: suspend kotlinx.coroutines.CoroutineScope.(lines: List<String>, background: kotlinx.coroutines.CoroutineScope) -> T) {
    val lines = CopyOnWriteArrayList<String>()
    val handler = object : Handler() {
      override fun publish(record: LogRecord) {
        // With the whole of what a log file would hold of the error: its causes and what it suppressed.
        lines += record.message.orEmpty() + (record.thrown?.let { " " + java.io.StringWriter().also { out -> it.printStackTrace(java.io.PrintWriter(out, true)) } } ?: "")
      }

      override fun flush() {}
      override fun close() {}
    }
    val logger = Logger.getLogger("j3.agents.acp")
    logger.addHandler(handler)
    try {
      agentTest { background -> block(lines, background) }
    }
    finally {
      logger.removeHandler(handler)
    }
  }

  private class Coded(message: String, @Suppress("unused") val code: Int) : Exception(message)

  @Test
  fun `an error is logged by its class and its code, without its words`() {
    assertEquals("IllegalStateException", errorForLog(IllegalStateException("the token is $fake")))
    assertEquals("Coded (code -32000)", errorForLog(Coded("the token is $fake", -32000)))
  }

  @Test
  fun `a mode is logged by its id only when j3 knows that id`() {
    assertEquals("acceptEdits", modeForLog("acceptEdits"))
    assertEquals("read-only", modeForLog("read-only"))
    // An id is the agent's own word, and a word that looks like an id can be a key.
    assertEquals("(a mode of the agent's own)", modeForLog(fake))
    assertEquals("(a mode of the agent's own)", modeForLog("mode with $fake"))
    assertEquals("none", modeForLog(null))
  }

  @Test
  fun `a steer that fails leaves the agent's words out of the log`() = logged { lines, _ ->
    assertEquals(SteerOutcome.UNKNOWN, steerAnswer { throw IllegalStateException("bad token $fake") })
    assertTrue(lines.any { "steer" in it && "IllegalStateException" in it }, lines.toString())
    assertFalse(lines.any { fake in it }, lines.toString())
  }

  @Test
  fun `a session that cannot be resumed leaves the agent's words and the session's id out of the log`() = logged { lines, background ->
    val c = ReplayAgent.connect(background) as AcpAgentConnection
    try {
      // Replay refuses a session it does not know with "Session <id> is not known."
      c.start(Path.of("/tmp"), resumeSessionId = fake)
      assertTrue(lines.any { "resume" in it }, lines.toString())
      assertFalse(lines.any { fake in it || "is not known" in it }, lines.toString())
    }
    finally {
      c.close()
    }
  }

  @Test
  fun `a mode switch the agent refuses leaves the agent's words out of the log`() = logged { lines, background ->
    val c = ReplayAgent.connect(background) as AcpAgentConnection
    val sessionId = c.start(Path.of("/tmp")).sessionId
    val probe = ReplayAgent.ModeProbe()
    probe.release.complete(Unit)
    probe.refusal = "no such mode for the key $fake"
    ReplayAgent.modeProbes[sessionId] = probe
    try {
      assertFalse(c.selectMode("ask"))
      assertTrue(lines.any { "mode" in it && "refused" in it }, lines.toString())
      assertFalse(lines.any { fake in it }, lines.toString())
    }
    finally {
      ReplayAgent.modeProbes.remove(sessionId)
      c.close()
    }
  }
}
