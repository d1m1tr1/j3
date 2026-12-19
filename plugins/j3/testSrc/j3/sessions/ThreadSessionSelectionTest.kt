package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.Message
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.threads.SelectionRef
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.flow.flow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A message that takes what was selected in a file with it. */
class ThreadSessionSelectionTest {
  private val heard = java.util.concurrent.CopyOnWriteArrayList<String>()
  private val fake = AgentDefinition("fake", "Fake") {
    object : AgentConnection {
      override suspend fun start(cwd: java.nio.file.Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
      override fun prompt(text: String) = flow {
        heard += text
        emit(AgentEvent.TurnEnded("end_turn"))
      }
      override suspend fun answerPermission(requestId: String, choiceId: String?) {}
      override suspend fun selectModel(modelId: String) {}
      override suspend fun selectEffort(effortId: String) {}
      override suspend fun selectMode(modeId: String) = true
      override suspend fun cancel() {}
      override fun close() {}
    }
  }
  private val picked = listOf(SelectionPayload("src/Box.kt", 3, 5, "val a = 1\nval b = 2\nval c = 3"), SelectionPayload("src/Other.kt", 9, 9, null))

  @Test
  fun onlyTheSharedReferenceAndCaptureStateSurviveRestart() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", "fake", null, "New thread").id
      val selection = SelectionPayload("src/Box.kt", 3, 5, "private buffer", revision = "a".repeat(64), unsaved = true)
      ThreadSession(id, store, fake, background).send(Message("explain", selections = listOf(selection)))
      store.flush(id)
      val saved = ThreadStore().transcript(id)
      val ref = saved.filterIsInstance<TranscriptItem.UserMessage>().single().selections.single()
      assertEquals(SelectionRef("src/Box.kt", 3, 5, revision = selection.revision, unsaved = true), ref)
      assertTrue(saved.none { "private buffer" in it.toString() })
      assertEquals(withSelections(listOf(selection), "explain"), heard.single())
    }
  }

  @Test
  fun `the agent gets the selections in front of the words, the thread keeps the words as typed with the files and lines, and the next message carries none`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", "fake", null, "New thread").id
      val session = ThreadSession(id, store, fake, background)
      session.send(Message("rename these", selections = picked))
      assertEquals(listOf(withSelections(picked, "rename these")), heard.toList())
      assertTrue(heard.single().endsWith("@src/Other.kt#L9\n\nrename these") && "> val b = 2" in heard.single(), heard.single())
      val said = store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>().single()
      assertEquals("rename these", said.text)
      assertEquals(listOf(SelectionRef("src/Box.kt", 3, 5), SelectionRef("src/Other.kt", 9, 9)), said.selections)
      // The thread is named, and its first prompt kept, from what was typed.
      assertEquals("rename these" to "rename these", store.get(id)!!.title to store.get(id)!!.firstPrompt)
      // Nothing of the selected text is in what the thread keeps.
      assertTrue(store.transcript(id).none { "val b = 2" in it.toString() })
      session.send("and now the tests")
      assertEquals("and now the tests", heard.last())
      assertTrue(store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>().last().selections.isEmpty())
    }
  }

  @Test
  fun `a command of the agent goes alone, and a message that waits behind a turn keeps its selections`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", "fake", null, "New thread").id
      val session = ThreadSession(id, store, fake, background)
      session.send(Message("/usage", selections = picked))
      assertEquals(listOf("/usage"), heard.toList())
      assertTrue(store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>().single().selections.isEmpty())
      assertEquals(picked, session.queue(Message("later", selections = picked)).selections)
    }
  }

  @Test
  fun `the conversation of another thread stands in front of the selections, and they in front of the words`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val source = store.create("/tmp", "fake", null, "Fix paste").id
      store.append(source, TranscriptItem.UserMessage("t1-u", "fix the paste"))
      store.flush(source)
      val id = store.create("/tmp", "fake", null, "New thread").id
      store.update(id) { it.copy(continues = source, continuesTitle = "Fix paste") }
      ThreadSession(id, store, fake, background).send(Message("go on", selections = picked.take(1)))
      val got = heard.single()
      assertTrue(got.startsWith(HANDOFF_START) && got.endsWith(HANDOFF_END + "\n\n" + withSelections(picked.take(1), "go on")), got)
    }
  }

  @Test
  fun `a message handed into a running turn takes its selections to the agent and is recorded with them`() = withTempHome {
    agentTest { background ->
      val steered = java.util.concurrent.CopyOnWriteArrayList<Message>()
      val turnOpen = kotlinx.coroutines.CompletableDeferred<Unit>()
      val release = kotlinx.coroutines.CompletableDeferred<Unit>()
      val steering = AgentDefinition("fake", "Fake") {
        object : AgentConnection {
          override suspend fun start(cwd: java.nio.file.Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null, canSteer = true)
          override fun prompt(text: String) = flow {
            emit(AgentEvent.MessageChunk("working"))
            turnOpen.complete(Unit)
            release.await()
            emit(AgentEvent.TurnEnded("end_turn"))
          }
          override suspend fun steer(message: Message): j3.agents.SteerOutcome {
            steered += message
            return j3.agents.SteerOutcome.INJECTED
          }
          override suspend fun answerPermission(requestId: String, choiceId: String?) {}
          override suspend fun selectModel(modelId: String) {}
          override suspend fun selectEffort(effortId: String) {}
          override suspend fun selectMode(modeId: String) = true
          override suspend fun cancel() {}
          override fun close() {}
        }
      }
      val store = ThreadStore()
      val id = store.create("/tmp", "fake", null, "New thread").id
      val session = ThreadSession(id, store, steering, background)
      val turn = session.start("begin")
      turnOpen.await()
      session.steer(Message("look here", selections = picked)).join()
      assertEquals(listOf(Message(withSelections(picked, "look here"))), steered.toList())
      val said = store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>().single { it.steer }
      assertEquals("look here" to 2, said.text to said.selections.size)
      release.complete(Unit)
      turn.join()
    }
  }

  @Test
  fun `selections of a folder the thread no longer works in when its turn starts do not go, and the thread says so`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", "fake", null, "New thread").id
      val session = ThreadSession(id, store, fake, background)
      // Taken while the thread was in another project: it was moved before the session had the message.
      session.send(Message("rename these", selections = picked, selectionsFolder = "/tmp/elsewhere"))
      assertEquals(listOf("rename these"), heard.toList())
      assertTrue(store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>().single().selections.isEmpty())
      assertEquals(listOf(SELECTION_NOT_SENT), store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text })
      // Of the folder the thread works in, with or without a slash at its end, they go.
      session.send(Message("and these", selections = picked, selectionsFolder = "/tmp/"))
      assertEquals(withSelections(picked, "and these"), heard.last())
    }
  }
}
