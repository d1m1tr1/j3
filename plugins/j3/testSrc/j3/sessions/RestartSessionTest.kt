package j3.sessions

import j3.agents.AgentEvent
import j3.agents.ModelChoice
import j3.permissions.PermissionMode
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.usage.ThreadUsage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** The session during a restart (#90, Task 10): the old one is the thread's until the new one can be used. */
class RestartSessionTest {
  private val models = listOf(ModelChoice("opus", "Opus"), ModelChoice("sonnet", "Sonnet"))
  private val efforts = listOf(ModelChoice("high", "High"), ModelChoice("low", "Low"))
  private val spent = ThreadUsage(10, 100, cost = 0.5, currency = "USD")
  private val told = "Claude Code started a new session with version 2.1.357. The conversation so far went with your message."

  private fun carries(text: String) = HANDOFF_START in text

  /** What the thread keeps of its session. */
  private fun kept(store: ThreadStore, id: String) = store.get(id)!!.let { listOf(it.sessionId, it.modelId, it.modelUnlisted, it.effortId, it.usage?.costs, it.usage?.used, it.handoffDue) }
  private fun RestartFixture.kept() = kept(store, id)

  /** A thread that ran on a model and an effort of its own, at a cost, and has an update. */
  private suspend fun spentThread(scope: CoroutineScope, home: Path): RestartFixture {
    val f = restartThread(scope, home, listOf(AgentEvent.Usage(spent))) { it.models = models; it.efforts = efforts }
    f.session.selectModel("sonnet")
    f.session.selectEffort("low")
    f.updated()
    return f
  }

  @Test
  fun `a start that fails before the mode is set leaves the session, the model, the effort and the usage as they were, and the next try takes it up`() = restartTest { scope, home ->
    val ways = mapOf<String, (RestartFixture) -> Unit>(
      "it does not start" to { f -> f.next { it.onStart = { error("no") } } },
      "it does not take the mode" to { f -> f.next { it.models = models; it.efforts = efforts; it.resumes = { false }; it.takesMode = { false } } },
      "a Stop" to { f -> f.next { it.onStart = { f.session.stop(); error("closed") } } },
      "a close" to { f -> f.next { it.onStart = { f.session.close(); error("closed") } } },
      "a Stop when the mode is set" to { f -> f.next { it.models = models; it.resumes = { false }; it.takesMode = { kotlinx.coroutines.runBlocking { withTimeoutOrNull(300) { f.session.stop() } }; true } } },
      "a close when the mode is set" to { f -> f.next { it.models = models; it.resumes = { false }; it.takesMode = { f.session.close(); true } } },
    )
    for ((what, way) in ways) {
      val f = spentThread(scope, home)
      // In a mode that the agent has to be told.
      f.store.update(f.id) { it.copy(permissionMode = PermissionMode.AUTO) }
      val before = f.kept()
      assertEquals(listOf("sonnet", "low"), listOf(before[1], before[3]), what)
      way(f)
      f.says("second")
      assertEquals(2, f.made.size, what)
      assertEquals(before, f.kept(), what)
      f.next { it.models = models; it.efforts = efforts }
      f.says("third")
      assertEquals(before.first(), f.made.last().askedToResume, what)
      assertEquals(before, f.kept(), what)
      assertEquals(listOf("third"), f.made.last().prompts.toList(), what)
      f.session.close()
    }
  }

  @Test
  fun `the version that the thread ran stays until the next agent can be used`() = restartTest { scope, home ->
    val f = restartThread(scope, home)
    val first = f.session.ranVersion.value!!
    assertEquals("claude" to f.program.version, first.agentId to first.version)
    f.updated()
    f.next { it.onStart = { error("no") } }
    f.says("second")
    assertEquals(first, f.session.ranVersion.value, "it did not start")
    f.session.close()
    assertEquals(first, f.session.ranVersion.value)
    f.next {}
    f.says("third")
    assertEquals(f.program.version, f.session.ranVersion.value?.version)
    assertNotEquals(first.version, f.session.ranVersion.value?.version)
  }

  @Test
  fun `a new session that the disk does not take is not the thread's, and the next try takes the old one up`() = restartTest { scope, home ->
    val f = spentThread(scope, home)
    val before = f.kept()
    f.next { it.models = models; it.efforts = efforts; it.resumes = { false } }
    val folder = j3.J3Paths.threads().resolve(f.id).toFile()
    f.session.restartStep = { if (it == RestartStep.STORING) folder.setWritable(false) }
    f.session.beforeTurnEnds = { folder.setWritable(true) }
    try { f.says("second") }
    finally {
      folder.setWritable(true)
      f.session.restartStep = null
      f.session.beforeTurnEnds = null
    }
    assertEquals(before, f.kept())
    assertEquals(emptyList<String>(), f.made.last().prompts.toList())
    f.next { it.models = models; it.efforts = efforts }
    f.says("third")
    assertEquals(before.first(), f.made.last().askedToResume)
    assertEquals(before, f.kept())
    assertTrue("third" in f.made.last().prompts, "${f.made.last().prompts}")
  }

  @Test
  fun `j3 that ends before the write finds the old session, and right after it the new one with the conversation due`() = restartTest { scope, home ->
    for (step in listOf(RestartStep.STORING, RestartStep.STORED)) {
      val f = spentThread(scope, home)
      val before = f.kept()
      f.next { it.models = models; it.efforts = efforts; it.resumes = { false } }
      val held = CompletableDeferred<Unit>()
      f.session.restartStep = { if (it == step) { held.complete(Unit); awaitCancellation() } }
      val turn = scope.launch { f.session.send("second") }
      held.await()
      val store = ThreadStore(filesAtCrash(j3.J3Paths.threads(), home.resolve("crash-$step")))
      // Its last writes are over before another store opens the same threads.
      turn.cancelAndJoin()
      if (step == RestartStep.STORING) assertEquals(before, kept(store, f.id))
      else {
        val now = kept(store, f.id)
        assertNotEquals(before.first(), now.first())
        assertEquals(f.made.last().session, now.first())
        assertEquals(true, now.last(), "the conversation is due")
        // Counted once: the new session has cost nothing yet.
        assertEquals(listOf(mapOf("USD" to 0.5), 0L), now.subList(4, 6))
      }
      f.session.close()
    }
  }

  @Test
  fun `a session that is not taken up - the conversation goes with the message, and the chat says so once`() = restartTest { scope, home ->
    val f = spentThread(scope, home)
    f.next { it.resumes = { false } }
    f.says("second")
    assertTrue(carries(f.made.last().prompts.single()))
    assertTrue("to first" in f.made.last().prompts.single())
    assertEquals(listOf(told), f.notices())
    assertFalse(f.thread.handoffDue)
    assertEquals(mapOf("USD" to 0.5), f.thread.usage?.costs, "what was spent is counted once")
    f.says("third")
    assertEquals("third", f.made.last().prompts.last())
    assertEquals(listOf(told), f.notices())
  }

  @Test
  fun `with a command or a message of another thread first the conversation stays due, and goes with the user's next message`() = restartTest { scope, home ->
    val f = restartThread(scope, home)
    // No restart for a version here: the process ended, and a message that carries nothing starts the agent.
    f.made.single().exited.complete(1)
    f.program.version = "2.1.357"
    f.next { it.resumes = { false } }
    f.says("/usage")
    assertEquals(listOf("/usage"), f.made.last().prompts.toList())
    assertTrue(f.thread.handoffDue)
    f.session.deliverFromThread(j3.talk.ThreadFacts("other", "Other", "Codex", "/tmp", j3.threads.ThreadState.IDLE, null, false), "from a thread", {})
    f.idle()
    assertFalse(carries(f.made.last().prompts.last()))
    assertEquals(emptyList<String>(), f.notices(), "nothing went yet")
    f.says("mine")
    assertTrue(carries(f.made.last().prompts.last()))
    assertEquals(listOf(told), f.notices())
    assertFalse(f.thread.handoffDue)
  }

  @Test
  fun `a message that is steered while the conversation is due waits for a turn that can carry it`() = restartTest { scope, home ->
    val f = restartThread(scope, home)
    f.made.single().exited.complete(1)
    f.program.version = "2.1.357"
    f.next { it.resumes = { false }; it.holds = { text -> "from a thread" in text } }
    f.session.deliverFromThread(j3.talk.ThreadFacts("other", "Other", "Codex", "/tmp", j3.threads.ThreadState.IDLE, null, false), "from a thread", {})
    f.await("the other thread's turn runs") { f.made.size == 2 && f.made.last().holding.isCompleted }
    f.session.steer(j3.agents.Message("mine")).join()
    assertEquals(emptyList<String>(), f.made.last().steered.toList())
    f.made.last().finish()
    f.idle()
    assertTrue(carries(f.made.last().prompts.last()))
    assertEquals(listOf(told), f.notices())
  }

  @Test
  fun `the conversation stays due and unsaid until the agent took the message`() = restartTest { scope, home ->
    val f = restartThread(scope, home)
    f.updated()
    f.next { it.resumes = { false }; it.answer = { emptyList() }; it.holds = { true } }
    f.submit("second")
    f.await("the agent has it, and says nothing") { f.made.size == 2 && f.made.last().holding.isCompleted }
    assertTrue(f.thread.handoffDue)
    assertEquals(emptyList<String>(), f.notices())
    f.session.stop()
    f.idle()
    assertTrue(f.thread.handoffDue)
    f.made.last().plan.answer = { listOf(AgentEvent.MessageChunk("done"), AgentEvent.TurnEnded("end_turn")) }
    f.made.last().plan.holds = { false }
    f.says("third")
    assertTrue(carries(f.made.last().prompts.last()))
    assertEquals(listOf("Stopped.", told).filter { it in f.notices() }, f.notices())
    assertEquals(1, f.notices().count { it == told })
  }

  @Test
  fun `an old thread that ran the copy goes on with the installed program, or gives it the conversation`() = restartTest { scope, home ->
    for (takesUp in listOf(true, false)) {
      val f = restartThread(scope, home)
      val old = f.thread.sessionId
      // j3 was ended: another session of j3 for the same thread, whose program is the installed one.
      f.session.close()
      f.next { it.resumes = { takesUp } }
      f.says("second")
      assertEquals(old, f.made.last().askedToResume)
      assertEquals(!takesUp, carries(f.made.last().prompts.single()))
      assertEquals(if (takesUp) 0 else 1, f.notices().size)
      f.session.close()
    }
  }

  @Test
  fun `a pick that the new agent does not offer gives way, and one that is made while it starts stays`() = restartTest { scope, home ->
    val f = spentThread(scope, home)
    val starts = CompletableDeferred<Unit>()
    val go = CompletableDeferred<Unit>()
    f.next { it.models = models; it.efforts = efforts; it.resumes = { false }; it.onStart = { starts.complete(Unit); go.await() } }
    f.submit("second")
    starts.await()
    f.session.selectModel("opus")
    go.complete(Unit)
    f.idle()
    assertEquals("opus" to "low", f.thread.modelId to f.thread.effortId)
    // And in the moment before the session is stored: the agent is told, and it is stored with it.
    f.program.put("2.1.360")
    f.next { it.models = models; it.efforts = efforts }
    f.session.restartStep = { if (it == RestartStep.STORING) { f.session.selectModel("sonnet"); f.session.selectEffort("high") } }
    f.says("third")
    assertEquals(3, f.made.size)
    assertEquals("sonnet" to "high", f.thread.modelId to f.thread.effortId)
  }
}
