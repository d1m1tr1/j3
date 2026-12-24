package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.threads.NameToSend
import j3.threads.ThreadStore
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class ThreadSessionTitleTest {
  private fun titleAgent(
    canTitle: Boolean = true,
    resumed: Boolean = false,
    failStart: Boolean = false,
    refuseFirst: Boolean = false,
    calls: CopyOnWriteArrayList<String> = CopyOnWriteArrayList(),
    order: CopyOnWriteArrayList<String> = CopyOnWriteArrayList(),
  ): AgentDefinition {
    val attempts = AtomicInteger(0)
    return AgentDefinition("custom:t", "TitleAgent", learnsModes = true) {
      object : AgentConnection {
        override val canSetTitle: Boolean = canTitle

        override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit): SessionInfo {
          if (failStart) error("start failed")
          order += "start"
          return SessionInfo("s1", emptyList(), null, resumed = resumed)
        }

        override fun prompt(text: String): Flow<AgentEvent> = flow {
          order += "prompt"
          emit(AgentEvent.MessageChunk("hello"))
          delay(20)
          order += "end"
          emit(AgentEvent.TurnEnded("end_turn"))
        }

        override suspend fun setTitle(title: String): Boolean {
          order += "setTitle:$title"
          calls += title
          if (refuseFirst && attempts.incrementAndGet() == 1) return false
          return true
        }

        override suspend fun answerPermission(requestId: String, choiceId: String?) {}
        override suspend fun selectModel(modelId: String) {}
        override suspend fun selectEffort(effortId: String) {}
        override suspend fun selectMode(modeId: String) = true
        override suspend fun cancel() {}
        override fun close() {}
      }
    }
  }

  @Test
  fun `new thread sends its first name after the first turn event, never before`() = withTempHome {
    agentTest { bg ->
      val store = ThreadStore()
      val calls = CopyOnWriteArrayList<String>()
      val order = CopyOnWriteArrayList<String>()
      val t = store.create("/tmp", "custom:t", null, "New thread")
      ThreadSession(t.id, store, titleAgent(calls = calls, order = order), bg).send("Round totals per order")
      delay(40)
      assertEquals(listOf("Round totals per order"), calls.toList())
      val promptIdx = order.indexOf("prompt")
      val titleIdx = order.indexOf("setTitle:Round totals per order")
      assertTrue(promptIdx in 0 until titleIdx, "expected setTitle after prompt: $order")
      assertNull(store.get(t.id)!!.nameToSend)
    }
  }

  @Test
  fun `user name given before first message waits for first event and retries once after end_turn if refused`() = withTempHome {
    agentTest { bg ->
      val store = ThreadStore()
      val calls = CopyOnWriteArrayList<String>()
      val order = CopyOnWriteArrayList<String>()
      val t = store.create("/tmp", "custom:t", null, "New thread")
      store.setTitle(t.id, "Custom First")
      ThreadSession(t.id, store, titleAgent(refuseFirst = true, calls = calls, order = order), bg).send("hello world")
      delay(50)
      assertEquals(listOf("Custom First", "Custom First"), calls.toList())
      assertTrue(order.indexOf("prompt") < order.indexOf("setTitle:Custom First"), "$order")
      assertNull(store.get(t.id)!!.nameToSend)
    }
  }

  @Test
  fun `failed start sends nothing and resumed legacy thread without nameToSend sends nothing`() = withTempHome {
    agentTest { bg ->
      val store = ThreadStore()
      val failedCalls = CopyOnWriteArrayList<String>()
      val t1 = store.create("/tmp", "custom:t", null, "New thread")
      ThreadSession(t1.id, store, titleAgent(failStart = true, calls = failedCalls), bg).send("first")
      delay(30)
      assertEquals(emptyList<String>(), failedCalls.toList())

      val resumedCalls = CopyOnWriteArrayList<String>()
      val t2 = store.create("/tmp", "custom:t", null, "Old thread")
      store.append(t2.id, j3.threads.TranscriptItem.UserMessage("t1-u", "Old thread"))
      store.update(t2.id) { it.copy(sessionId = "s1", firstPrompt = "Old thread", nameToSend = null) }
      ThreadSession(t2.id, store, titleAgent(resumed = true, calls = resumedCalls), bg).send("follow up")
      delay(30)
      assertEquals(emptyList<String>(), resumedCalls.toList())
    }
  }

  @Test
  fun `nextTitleNumber never resets after clearNameToSendIfMatch and PreviousAgent keeps its own nameToSend`() = withTempHome {
    val store = ThreadStore()
    val t = store.create("/tmp", "claude", null, "First")
    store.update(t.id) { it.copy(sessionId = "s1", firstPrompt = "First") }
    val first = store.setNameToSend(t.id, "First")!!
    assertTrue(store.clearNameToSendIfMatch(t.id, first.number, "s1", "claude"))
    val second = store.setNameToSend(t.id, "Second")!!
    assertTrue(second.number > first.number, "expected monotonic counter: ${first.number} -> ${second.number}")

    val from = j3.agents.AgentDefinitions.claude
    val to = j3.agents.AgentDefinitions.codex
    val switched = switched(store.get(t.id)!!, from, to, PermissionMode.SUPERVISED, emptyList()) { store.nextTitleNumber(t.id, store.get(t.id)!!) }
    assertEquals(second, switched.previous?.nameToSend)
    assertEquals("First", switched.nameToSend?.text)
    assertTrue(switched.nameToSend!!.number > second.number)
    val back = returned(switched, from)
    // Newer pending title (number 3) wins over the older saved one (number 2).
    assertEquals(switched.nameToSend, back.nameToSend)

    // Session secret is masked in switched() and sessionEnded().
    val secret = "sess-tok-secret-not-token-shaped-123456"
    val withSecret = store.get(t.id)!!.copy(title = "Use $secret", firstPrompt = "Use $secret", nameToSend = null)
    val swSecret = switched(withSecret, from, to, PermissionMode.SUPERVISED, listOf(secret)) { 99L }
    assertTrue(swSecret.nameToSend == null || !swSecret.nameToSend!!.text.contains("sess-tok-secret"))
    val endedSecret = sessionEnded(withSecret, null, listOf(secret)) { 100L }
    assertTrue(endedSecret.nameToSend == null || !endedSecret.nameToSend!!.text.contains("sess-tok-secret"))
    val endedPlain = sessionEnded(store.get(t.id)!!.copy(nameToSend = null), null, emptyList()) { 101L }
    assertEquals(101L, endedPlain.nameToSend?.number)
  }

  @Test
  fun `agent that always refuses across 50 chunks gets exactly 2 setTitle calls, and one that hangs gets 1`() = withTempHome {
    agentTest { bg ->
      val store = ThreadStore()
      val refusingCalls = AtomicInteger(0)
      val refusing = AgentDefinition("custom:ref50", "Ref50", learnsModes = true) {
        object : AgentConnection {
          override val canSetTitle: Boolean = true
          override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s1", emptyList(), null)
          override fun prompt(text: String): Flow<AgentEvent> = flow {
            repeat(50) { emit(AgentEvent.MessageChunk("c$it ")) }
            delay(30)
            emit(AgentEvent.TurnEnded("end_turn"))
          }
          override suspend fun setTitle(title: String): Boolean {
            refusingCalls.incrementAndGet()
            return false
          }
          override suspend fun answerPermission(requestId: String, choiceId: String?) {}
          override suspend fun selectModel(modelId: String) {}
          override suspend fun selectEffort(effortId: String) {}
          override suspend fun selectMode(modeId: String) = true
          override suspend fun cancel() {}
          override fun close() {}
        }
      }
      val t1 = store.create("/tmp", "custom:ref50", null, "New thread")
      ThreadSession(t1.id, store, refusing, bg).send("Flood test message")
      delay(60)
      assertEquals(2, refusingCalls.get(), "expected 1 at first event + 1 retry after end_turn")

      // Refusal arriving AFTER end_turn still triggers exactly 1 retry.
      val lateCalls = AtomicInteger(0)
      val lateRefusal = CompletableDeferred<Unit>()
      val late = AgentDefinition("custom:late", "Late", learnsModes = true) {
        object : AgentConnection {
          override val canSetTitle: Boolean = true
          override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) =
          SessionInfo("s2", emptyList(), null, modeIds = listOf("default"), currentModeId = "default")
          override fun prompt(text: String): Flow<AgentEvent> = flow {
            emit(AgentEvent.MessageChunk("hi"))
            emit(AgentEvent.TurnEnded("end_turn"))
          }
          override suspend fun setTitle(title: String): Boolean {
            if (lateCalls.incrementAndGet() == 1) lateRefusal.await()
            return false
          }
          override suspend fun answerPermission(requestId: String, choiceId: String?) {}
          override suspend fun selectModel(modelId: String) {}
          override suspend fun selectEffort(effortId: String) {}
          override suspend fun selectMode(modeId: String) = true
          override suspend fun cancel() {}
          override fun close() {}
        }
      }
      val t2 = store.create("/tmp", "custom:late", null, "New thread")
      ThreadSession(t2.id, store, late, bg).send("Late refusal test")
      delay(20)
      lateRefusal.complete(Unit)
      delay(50)
      assertEquals(2, lateCalls.get(), "late refusal after end_turn must still retry once")

      // Agent that never answers gets exactly 1 request.
      val hangingCalls = AtomicInteger(0)
      val hangGate = CompletableDeferred<Unit>()
      val hanging = AgentDefinition("custom:hang", "Hang", learnsModes = true) {
        object : AgentConnection {
          override val canSetTitle: Boolean = true
          override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s3", emptyList(), null)
          override fun prompt(text: String): Flow<AgentEvent> = flow {
            repeat(10) { emit(AgentEvent.MessageChunk("h$it")) }
            emit(AgentEvent.TurnEnded("end_turn"))
          }
          override suspend fun setTitle(title: String): Boolean {
            hangingCalls.incrementAndGet()
            hangGate.await()
            return false
          }
          override suspend fun answerPermission(requestId: String, choiceId: String?) {}
          override suspend fun selectModel(modelId: String) {}
          override suspend fun selectEffort(effortId: String) {}
          override suspend fun selectMode(modeId: String) = true
          override suspend fun cancel() {}
          override fun close() {}
        }
      }
      val t3 = store.create("/tmp", "custom:hang", null, "New thread")
      ThreadSession(t3.id, store, hanging, bg).send("Hang test message")
      delay(50)
      assertEquals(1, hangingCalls.get(), "hanging agent must get only 1 setTitle request")
      hangGate.complete(Unit)
    }
  }

  @Test
  fun `TitleQueue restarts drain after CancellationException when a newer entry waits and scope is active`() = runBlocking {
    val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    val sent = CopyOnWriteArrayList<String>()
    val firstStarted = CompletableDeferred<Unit>()
    val done = CompletableDeferred<Unit>()
    val queue = TitleQueue(
      scope,
      send = { entry ->
        sent += entry.text
        if (entry.number == 1L) {
          firstStarted.complete(Unit)
          throw kotlinx.coroutines.CancellationException("cancelled")
        }
        done.complete(Unit)
        true
      },
      onSent = {},
    )
    try {
      queue.offer(NameToSend("First", 1, "First"))
      firstStarted.await()
      queue.offer(NameToSend("Second", 2, "Second"))
      done.await()
      assertEquals(listOf("First", "Second"), sent.toList())
    }
    finally {
      scope.cancel()
    }
  }

  @Test
  fun `hung connection 1 never blocks connection 2 and a late reply from connection 1 clears nothing of connection 2`() = withTempHome {
    agentTest { bg ->
      val store = ThreadStore()
      val c1Started = CompletableDeferred<Unit>()
      val c1Release = CompletableDeferred<Unit>()
      val c2Calls = CopyOnWriteArrayList<String>()
      val firstConn = object : AgentConnection {
        override val canSetTitle: Boolean = true
        override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s1", emptyList(), null)
        override fun prompt(text: String): Flow<AgentEvent> = flow {
          emit(AgentEvent.MessageChunk("one"))
          emit(AgentEvent.TurnEnded("end_turn"))
        }
        override suspend fun setTitle(title: String): Boolean {
          c1Started.complete(Unit)
          c1Release.await()
          return true
        }
        override suspend fun answerPermission(requestId: String, choiceId: String?) {}
        override suspend fun selectModel(modelId: String) {}
        override suspend fun selectEffort(effortId: String) {}
        override suspend fun selectMode(modeId: String) = true
        override suspend fun cancel() {}
        override fun close() {}
      }
      val secondConn = object : AgentConnection {
        override val canSetTitle: Boolean = true
        override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) =
          SessionInfo("s2", emptyList(), null, modeIds = listOf("default"), currentModeId = "default")
        override fun prompt(text: String): Flow<AgentEvent> = flow {
          emit(AgentEvent.MessageChunk("two"))
          emit(AgentEvent.TurnEnded("end_turn"))
        }
        override suspend fun setTitle(title: String): Boolean {
          c2Calls += title
          return false
        }
        override suspend fun answerPermission(requestId: String, choiceId: String?) {}
        override suspend fun selectModel(modelId: String) {}
        override suspend fun selectEffort(effortId: String) {}
        override suspend fun selectMode(modeId: String) = true
        override suspend fun cancel() {}
        override fun close() {}
      }
      val queue = java.util.concurrent.ConcurrentLinkedQueue<AgentConnection>(listOf(firstConn, secondConn))
      val def = AgentDefinition("custom:swap", "Swap", learnsModes = true) { queue.poll() ?: error("no conn") }
      val t = store.create("/tmp", def.id, null, "New thread")
      val v2 = AgentDefinition("custom:swap2", "Swap2", learnsModes = true) { secondConn }
      val session = ThreadSession(t.id, store, def, bg, currentAgent = { if (it == v2.id) v2 else def })
      session.send("First message")
      c1Started.await()

      // Switch to a new connection while conn 1's setTitle is still hung.
      val seen = session.switchSeen(v2)!!
      assertEquals(SwitchResult.Done, session.switchAgent(v2, seen))
      session.send("Second message")
      delay(40)
      assertTrue(c2Calls.isNotEmpty(), "connection 2 must not be blocked by hung connection 1")
      val pendingFor2 = store.get(t.id)!!.nameToSend
      assertTrue(pendingFor2 != null, "connection 2 refused, so its nameToSend must stay")

      // Late success from connection 1 must NOT clear connection 2's pending nameToSend.
      c1Release.complete(Unit)
      delay(40)
      assertEquals(pendingFor2, store.get(t.id)!!.nameToSend)
    }
  }

  @Test
  fun `TitleQueue coalesces rapid renames and sends final A after A to B to A while first A is in flight`() = runBlocking {
    val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    val sent = CopyOnWriteArrayList<Pair<String, Long>>()
    val cleared = CopyOnWriteArrayList<Long>()
    val firstStarted = CompletableDeferred<Unit>()
    val firstRelease = CompletableDeferred<Unit>()
    val done = CompletableDeferred<Unit>()
    val queue = TitleQueue(
      scope,
      send = { entry ->
        sent += entry.text to entry.number
        if (entry.number == 1L) {
          firstStarted.complete(Unit)
          firstRelease.await()
        }
        else {
          done.complete(Unit)
        }
        true
      },
      onSent = { cleared += it.number },
    )
    try {
      queue.offer(NameToSend("A", 1, "A"))
      firstStarted.await()
      queue.offer(NameToSend("B", 2, "B"))
      queue.offer(NameToSend("C", 3, "C"))
      queue.offer(NameToSend("A", 4, "A"))
      delay(20)
      firstRelease.complete(Unit)
      done.await()
      delay(20)
      assertEquals(listOf("A" to 1L, "A" to 4L), sent.toList())
      assertEquals(listOf(1L, 4L), cleared.toList())
    }
    finally {
      scope.cancel()
    }
  }
}
