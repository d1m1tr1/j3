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
    val switched = switched(store.get(t.id)!!, from, to, PermissionMode.SUPERVISED)
    assertEquals(second, switched.previous?.nameToSend)
    assertEquals("First", switched.nameToSend?.text)
    val back = returned(switched, from)
    assertEquals(second, back.nameToSend)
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
