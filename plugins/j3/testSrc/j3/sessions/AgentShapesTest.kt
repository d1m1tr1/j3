package j3.sessions

import j3.agents.AgentDefinition
import j3.agents.agentTest
import j3.agents.replay.ReplayAgent
import j3.agents.replay.ReplayShape
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Replay as each shape an agent can have (plan, section 6): what an agent does not offer is not offered, and j3
 * goes on without an error. Only the Replay agent plays; no real agent is started.
 */
class AgentShapesTest {
  private fun shaped(shape: ReplayShape) = AgentDefinition("shape", "Shape", learnsModes = true) { scope -> ReplayAgent.connect(scope, shape = shape) }

  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession) {
    fun errors() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().filter { it.isError }.map { it.text }
    fun answer() = store.transcript(id).filterIsInstance<TranscriptItem.AgentMessage>().lastOrNull()?.text
  }

  private fun fixture(background: CoroutineScope, shape: ReplayShape, store: ThreadStore = ThreadStore(), id: String? = null): Fixture {
    val thread = id ?: store.create("/tmp", "shape", null, "Shape").id
    return Fixture(store, thread, ThreadSession(thread, store, shaped(shape), background))
  }

  /** Answers every request that shows up with the choice [pick] makes of its choices. */
  private fun CoroutineScope.answering(f: Fixture, pick: (TranscriptItem.Permission) -> String?) = launch {
    val answered = HashSet<String>()
    f.store.changes.collect {
      for (p in f.store.transcript(f.id).filterIsInstance<TranscriptItem.Permission>()) {
        if (!p.resolved && answered.add(p.key)) f.session.answer(p.key, pick(p), p.revision)
      }
    }
  }

  @Test
  fun `no modes - the thread runs, and no mode of the agent is reported`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, ReplayShape.NO_MODES)
      f.session.send("count")
      assertEquals("1", f.answer())
      assertEquals(emptyList<String>(), f.errors())
      assertTrue(f.session.reportedModes.value?.ids.isNullOrEmpty())
      assertEquals(ThreadState.IDLE, f.store.get(f.id)?.state)
    }
  }

  @Test
  fun `no models - the picker has none, and the thread runs`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, ReplayShape.NO_MODELS)
      f.session.send("count")
      assertEquals("1", f.answer())
      assertEquals(emptyList<String>(), f.errors())
      assertEquals(emptyList<j3.agents.ModelChoice>(), f.session.models.value)
      assertNull(f.store.get(f.id)?.modelId)
    }
  }

  @Test
  fun `no usage - a turn that reports none leaves the usage unknown`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, ReplayShape.NO_USAGE)
      f.session.send("usage")
      assertEquals(emptyList<String>(), f.errors())
      assertNull(f.store.get(f.id)?.usage)
      assertEquals(ThreadState.IDLE, f.store.get(f.id)?.state)
    }
  }

  @Test
  fun `no resume - after a restart a fresh session starts and gets the conversation, and the thread says so`() = withTempHome {
    agentTest { background ->
      val first = fixture(background, ReplayShape.NO_RESUME)
      first.session.send("count")
      assertEquals("1", first.answer())
      // The app restarted: a new session object for the same thread.
      val again = fixture(background, ReplayShape.NO_RESUME, first.store, first.id)
      again.session.send("count")
      assertEquals("1", again.answer(), "a fresh session: the agent counts from one")
      assertEquals(emptyList<String>(), again.errors())
      assertTrue(again.store.transcript(again.id).filterIsInstance<TranscriptItem.Notice>().any { it.text == "Shape started a new session. The conversation so far went with your message." })
    }
  }

  @Test
  fun `an unknown option kind - shown by its label and never chosen by a mode`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, ReplayShape.UNKNOWN_OPTION_KIND)
      val seen = ArrayList<TranscriptItem.Permission>()
      val watcher = answering(f) { p -> seen += p; "allow" }
      f.session.send("showcase")
      watcher.cancel()
      assertEquals(emptyList<String>(), f.errors())
      val asked = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Permission>()
      assertTrue(asked.isNotEmpty())
      assertTrue(asked.all { p -> p.choices.any { it.label == "Ask me later" } }, "the unknown kind is shown by its label")
      assertFalse(asked.any { it.chosenId == "later" }, "and never chosen")
      assertEquals(ThreadState.IDLE, f.store.get(f.id)?.state)
    }
  }

  @Test
  fun `exit during initialize - the message waits with the reason and the thread is not left working`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, ReplayShape.EXIT_DURING_INITIALIZE)
      f.session.send("count")
      assertEquals(SwitchProblem.Kind.START to true, f.session.switchProblem.value?.let { it.kind to it.inQueue })
      assertEquals(emptyList<String>() to listOf("count"), f.errors() to f.session.queued.value.map { it.text })
      assertNull(f.answer())
      assertFalse(f.store.get(f.id)?.state == ThreadState.WORKING)
      // The next message tries again, and fails the same way, without an error of j3's own.
      f.session.send("count")
      assertEquals(emptyList<String>() to 2, f.errors() to f.session.queued.value.size)
    }
  }

  @Test
  fun `P15D - Authentication required on a message shows the sign-in notice, and j3 sends nothing more`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, ReplayShape.AUTH_REQUIRED)
      f.session.send("count")
      val notice = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Notice>().single { it.isError }
      assertEquals(j3.agents.SIGN_IN_NEEDED to true, notice.text to notice.signIn)
      assertFalse(f.store.get(f.id)?.state == ThreadState.WORKING)
    }
  }

  @Test
  fun `P15D - Authentication required when the session is made shows the same notice`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, ReplayShape.AUTH_REQUIRED_AT_START)
      f.session.send("count")
      val notice = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Notice>().single { it.isError }
      assertEquals(j3.agents.SIGN_IN_NEEDED to true, notice.text to notice.signIn)
    }
  }

  @Test
  fun `P15D - only the code -32000 asks for a sign-in, also when it is the cause`() {
    assertTrue(j3.agents.needsSignIn(com.agentclientprotocol.protocol.JsonRpcException(-32000, "Authentication required")))
    assertTrue(j3.agents.needsSignIn(RuntimeException("wrapped", com.agentclientprotocol.protocol.JsonRpcException(-32000, "x"))))
    assertFalse(j3.agents.needsSignIn(com.agentclientprotocol.protocol.JsonRpcException(-32603, "Authentication required")))
    assertFalse(j3.agents.needsSignIn(RuntimeException("Authentication required")))
  }
}
