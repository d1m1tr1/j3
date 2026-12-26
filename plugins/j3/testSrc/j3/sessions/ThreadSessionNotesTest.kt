package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.agents.AgentEvent
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.threads.NOTES_AFTER_RESUME
import j3.threads.NOTES_AFTER_SUMMARY
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.notesAgain
import j3.threads.notesFirst
import j3.threads.notesTemplate
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

class ThreadSessionNotesTest {
  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val sent: MutableList<String>)

  private fun fixture(background: CoroutineScope, store: ThreadStore = ThreadStore(), id: String = store.create("/tmp", AgentDefinitions.replay.id, null, "New thread").id): Fixture {
    val sent = CopyOnWriteArrayList<String>()
    val session = ThreadSession(id, store, AgentDefinitions.replay, background, keepsNotes = true)
    session.sentToAgent = { sent += it }
    return Fixture(store, id, session, sent)
  }

  private fun notices(f: Fixture) = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Notice>().map { it.text }

  private fun withPrompt(test: suspend CoroutineScope.(Fixture, Long, CompletableDeferred<Unit>) -> Unit) = withTempHome {
    agentTest { background ->
      val started = CompletableDeferred<Unit>()
      val end = CompletableDeferred<Unit>()
      val replies = CopyOnWriteArrayList<String>()
      val agent = AgentDefinition("fake", "Fake") {
        object : AgentConnection {
          override suspend fun start(cwd: java.nio.file.Path, resumeSessionId: String?, onStatus: (String) -> Unit) =
            SessionInfo("s", emptyList(), null)
          override fun prompt(text: String) = flow {
            started.complete(Unit)
            end.await()
            emit(AgentEvent.TurnEnded("end_turn"))
          }
          override suspend fun answerPermission(requestId: String, choiceId: String?) { replies += requestId }
          override suspend fun selectModel(modelId: String) {}
          override suspend fun selectEffort(effortId: String) {}
          override suspend fun selectMode(modeId: String) = true
          override suspend fun cancel() { end.complete(Unit) }
          override fun close() { end.complete(Unit) }
        }
      }
      val store = ThreadStore()
      val id = store.create("/tmp", "fake", null, "New thread").id
      store.update(id) { it.copy(permissionMode = PermissionMode.SUPERVISED) }
      val session = ThreadSession(id, store, agent, background, keepsNotes = true)
      val turn = launch { session.send("Write notes") }
      started.await()
      try {
        test(Fixture(store, id, session, replies), session.browserTurn!!, end)
      }
      finally {
        end.complete(Unit)
        turn.join()
      }
      assertTrue(replies.isEmpty())
    }
  }

  private fun Fixture.lastCard() = store.transcript(id).filterIsInstance<TranscriptItem.Permission>().last()

  @Test
  fun `a notes approval belongs to one edit and one live prompt only`() = withPrompt { f, prompt, _ ->
    assertFalse(f.session.approveNotesEdit(prompt + 1, "Open", "bad"))
    val edit = async(start = CoroutineStart.UNDISPATCHED) { f.session.approveNotesEdit(prompt, "Open", "Check the build") }
    val card = f.lastCard()
    assertTrue("Open" in card.title && "Check the build" in card.title)
    assertEquals(ThreadState.WAITING, f.store.get(f.id)!!.state)
    assertEquals(card.key, f.store.get(f.id)!!.waitingOn)
    assertFalse(f.session.approveNotesEdit(prompt, "Done", "Other"))
    f.session.answer("wrong", "allow", 0)
    f.session.answer(card.key, "allow", 1)
    f.session.answer(card.key, "wrong", 0)
    assertFalse(f.lastCard().resolved)
    f.session.answer(card.key, "allow", 0)
    assertTrue(edit.await())
    assertEquals("allow", f.lastCard().chosenId)
    assertEquals(ThreadState.WORKING, f.store.get(f.id)!!.state)
    assertEquals(null, f.store.get(f.id)!!.waitingOn)
    f.store.update(f.id) { it.copy(permissionMode = PermissionMode.AUTO) }
    val next = async(start = CoroutineStart.UNDISPATCHED) { f.session.approveNotesEdit(prompt, "Open", "Check again", append = true) }
    f.session.answer(card.key, "allow", 0)
    assertFalse(f.lastCard().resolved)
    assertTrue("Check again" in f.lastCard().title)
    f.session.answer(f.lastCard().key, "deny", 0)
    assertFalse(next.await())
    assertEquals("deny", f.lastCard().chosenId)
  }

  @Test
  fun `cancelling a notes edit or ending its prompt dismisses the card`() = withPrompt { f, prompt, end ->
    val first = async(start = CoroutineStart.UNDISPATCHED) { f.session.approveNotesEdit(prompt, "Open", "") }
    assertTrue("Clear" in f.lastCard().title)
    first.cancelAndJoin()
    assertTrue(f.lastCard().resolved)
    assertEquals(ThreadState.WORKING, f.store.get(f.id)!!.state)
    val second = async(start = CoroutineStart.UNDISPATCHED) { f.session.approveNotesEdit(prompt, "Done", "Finish") }
    end.complete(Unit)
    assertFalse(second.await())
    assertTrue(f.lastCard().resolved)
    assertEquals(null, f.lastCard().chosenId)
  }

  @Test
  fun `a permission mode change invalidates an open notes approval`() = withPrompt { f, prompt, _ ->
    val edit = async(start = CoroutineStart.UNDISPATCHED) { f.session.approveNotesEdit(prompt, "Open", "Check") }
    f.store.update(f.id) { it.copy(permissionMode = PermissionMode.PLAN) }
    f.session.answer(f.lastCard().key, "allow", 0)
    assertFalse(edit.await())
    assertTrue(f.lastCard().resolved)
    assertEquals(null, f.lastCard().chosenId)
    assertFalse(f.session.approveNotesEdit(prompt, "Open", "Check again"))
  }

  @Test
  fun `stop dismisses a notes edit`() = withPrompt { f, prompt, _ ->
    val edit = async(start = CoroutineStart.UNDISPATCHED) { f.session.approveNotesEdit(prompt, "Open", "Check") }
    f.session.stop()
    assertFalse(edit.await())
    assertTrue(f.lastCard().resolved)
  }

  @Test
  fun `close dismisses a notes edit`() = withPrompt { f, prompt, _ ->
    val edit = async(start = CoroutineStart.UNDISPATCHED) { f.session.approveNotesEdit(prompt, "Open", "Check") }
    f.session.close()
    assertFalse(edit.await())
    assertTrue(f.lastCard().resolved)
  }

  @Test
  fun `the notes are made with the first message, and the agent is told their path once, in front of it`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val notes = f.store.notesFile(f.id)
      assertFalse(Files.exists(notes))
      f.session.send("markdown")
      assertEquals(notesTemplate(), Files.readString(notes))
      assertEquals(listOf(notesFirst(notes.toString()) + "\n\nmarkdown"), f.sent.toList())
      assertTrue(f.store.get(f.id)!!.notesTold)
      // The message is kept and shown as the user wrote it, and the agent heard it as that.
      assertEquals("markdown", (f.store.transcript(f.id).first() as TranscriptItem.UserMessage).text)
      assertTrue(f.store.transcript(f.id).any { it is TranscriptItem.AgentMessage })
      // The second message goes as it is, and what the agent or the user wrote meanwhile is not touched.
      Files.writeString(notes, "## Decisions\n- kept\n")
      f.session.send("markdown")
      assertEquals("markdown", f.sent.last())
      assertEquals("## Decisions\n- kept\n", Files.readString(notes))
      // Never the text of the notes.
      assertTrue(f.sent.none { "kept" in it })
    }
  }

  @Test
  fun `after a summary the path goes with the next message again, once, and the thread says so`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("markdown")
      val notes = f.store.notesFile(f.id).toString()
      // What the agent wrote meanwhile: none of it ever goes back to it from j3.
      Files.writeString(f.store.notesFile(f.id), "## Decisions\n- a word nobody sends\n")
      f.store.update(f.id) { it.copy(notesDue = NOTES_DUE_SUMMARY) }
      // A command of the agent's own takes nothing in front of it: the path waits for the message after.
      f.session.send("/compact")
      assertEquals("/compact", f.sent.last())
      assertEquals(NOTES_DUE_SUMMARY, f.store.get(f.id)!!.notesDue)
      f.session.send("markdown")
      assertEquals(notesAgain(notes) + "\n\nmarkdown", f.sent.last())
      assertEquals(1, notices(f).count { it == NOTES_AFTER_SUMMARY })
      assertEquals(null, f.store.get(f.id)!!.notesDue)
      f.session.send("markdown")
      assertEquals("markdown", f.sent.last())
      assertEquals(1, notices(f).count { it == NOTES_AFTER_SUMMARY })
      assertTrue(f.sent.none { "nobody sends" in it })
    }
  }

  @Test
  fun `a session that begins anew for a thread with a history is pointed to the notes again`() = withTempHome {
    agentTest { background ->
      val first = fixture(background)
      first.session.send("markdown")
      val notes = first.store.notesFile(first.id).toString()
      // The app was started again and the earlier session was lost, so the agent starts anew.
      j3.agents.replay.ReplayAgent.forget(first.store.get(first.id)!!.sessionId!!)
      Files.writeString(first.store.notesFile(first.id), "## Decisions\n- a word nobody sends\n")
      val again = fixture(background, first.store, first.id)
      again.session.send("markdown")
      assertTrue(again.sent.single().startsWith(notesAgain(notes) + "\n\n"), again.sent.single())
      assertEquals(1, notices(again).count { it == NOTES_AFTER_RESUME })
      assertTrue(again.sent.none { "nobody sends" in it })
      // A session that keeps no notes makes none and says nothing of them.
      val plain = ThreadStore().let { store -> store to store.create("/tmp", AgentDefinitions.replay.id, null, "Plain").id }
      val sentPlain = CopyOnWriteArrayList<String>()
      ThreadSession(plain.second, plain.first, AgentDefinitions.replay, background).also { it.sentToAgent = { text -> sentPlain += text } }.send("markdown")
      assertEquals(listOf("markdown"), sentPlain.toList())
      assertFalse(Files.exists(plain.first.notesFile(plain.second)))
      // A thread from before there were notes is told as for the first time, and gets its file.
      val old = fixture(background)
      old.session.send("markdown")
      Files.delete(old.store.notesFile(old.id))
      old.store.update(old.id) { it.copy(notesTold = false) }
      val later = fixture(background, old.store, old.id)
      later.session.send("markdown")
      assertEquals(notesFirst(old.store.notesFile(old.id).toString()) + "\n\nmarkdown", later.sent.single())
      assertTrue(Files.exists(old.store.notesFile(old.id)))
    }
  }

  @Test
  fun `a session that is resumed after a restart gets no new-session notice and is not pointed to its notes again`() = withTempHome {
    agentTest { background ->
      val first = fixture(background)
      first.session.send("markdown")
      val notes = first.store.notesFile(first.id).toString()
      // The app was started again and the agent resumed its session.
      val again = fixture(background, first.store, first.id)
      again.session.send("markdown")
      assertEquals(listOf("markdown"), again.sent.toList())
      assertEquals(0, notices(again).count { it == NOTES_AFTER_RESUME })
      // A pending summary notice from before the restart is still delivered on a resumed session.
      first.store.update(first.id) { it.copy(notesDue = NOTES_DUE_SUMMARY) }
      val afterSummary = fixture(background, first.store, first.id)
      afterSummary.session.send("markdown")
      assertEquals(listOf(notesAgain(notes) + "\n\nmarkdown"), afterSummary.sent.toList())
      assertEquals(1, notices(afterSummary).count { it == NOTES_AFTER_SUMMARY })
    }
  }

  @Test
  fun `no message tells the agent to stay in its folder, also in a thread of a version that did`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background)
      f.session.send("markdown")
      // As a thread of 0.1.2 keeps it: told of its notes and to stay in its folder.
      val file = home.resolve("threads").resolve(f.id).resolve("thread.json")
      val kept = kotlinx.serialization.json.Json.parseToJsonElement(Files.readString(file)) as kotlinx.serialization.json.JsonObject
      Files.writeString(file, kotlinx.serialization.json.JsonObject(kept + ("stayTold" to kotlinx.serialization.json.JsonPrimitive(true))).toString())
      val later = fixture(background, ThreadStore(), f.id)
      assertTrue(later.store.get(f.id)!!.notesTold)
      j3.agents.replay.ReplayAgent.forget(later.store.get(f.id)!!.sessionId!!)
      later.session.send("markdown")
      later.session.send("markdown")
      assertTrue(later.sent.first().startsWith(notesAgain(later.store.notesFile(f.id).toString()) + "\n\n"), later.sent.first())
      assertEquals("markdown", later.sent.last())
      assertTrue((f.sent + later.sent).none { "[j3] Stay" in it || "Do not search" in it })
    }
  }

  @Test
  fun `an agent that was replaced between two turns has a new session, and is told again`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/tmp", AgentDefinitions.replay.id, null, "New thread").id
      fun program() = AgentDefinition(AgentDefinitions.replay.id, "Replay") { scope -> AgentDefinitions.replay.connect(scope) }
      var now = program()
      val sent = CopyOnWriteArrayList<String>()
      val session = ThreadSession(id, store, now, background, keepsNotes = true, currentAgent = { now })
      session.sentToAgent = { sent += it }
      session.send("markdown")
      session.send("markdown")
      assertEquals("markdown", sent.last())
      // The user changed the agent's command: the open connection is let go and the new program has no session of the old one.
      j3.agents.replay.ReplayAgent.forget(store.get(id)!!.sessionId!!)
      now = program()
      session.send("markdown")
      assertTrue(sent.last().startsWith(notesAgain(store.notesFile(id).toString()) + "\n\n"), sent.last())
    }
  }

  @Test
  fun `a thread with no project is told only of its notes`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val f = fixture(background, store, store.create(j3.threads.Scratch.newFolder(id = "abcdefgh1234").toString(), AgentDefinitions.replay.id, null, "New thread").id)
      f.session.send("markdown")
      assertEquals(listOf(notesFirst(store.notesFile(f.id).toString()) + "\n\nmarkdown"), f.sent.toList())
    }
  }

  /** A session whose agent is told of j3's tools with the message: [words] is what the tools' side gives, [open] whether the session got tools. */
  private fun toolFixture(background: CoroutineScope, keepsNotes: Boolean = true, open: Boolean = true, reminds: () -> Boolean = { true }, words: () -> String?): Fixture {
    val store = ThreadStore()
    val id = store.create("/tmp", AgentDefinitions.replay.id, null, "New thread").id
    val talk = object : j3.talk.TalkLink {
      override fun toolsFor(thread: j3.threads.J3Thread) = if (open) j3.agents.AgentTools(listOf("/usr/bin/true")) else null
      override fun toolWords(threadId: String) = words()
      override fun reminds() = reminds()
    }
    val sent = CopyOnWriteArrayList<String>()
    val session = ThreadSession(id, store, AgentDefinitions.replay, background, keepsNotes = keepsNotes, talk = talk)
    session.sentToAgent = { sent += it }
    return Fixture(store, id, session, sent)
  }

  private val toolWords = "${j3.talk.TOOLS_MARK} show_file shows a page."

  @Test
  fun `the words about the tools go with the first message and after a summary, beside the notes`() = withTempHome {
    agentTest { background ->
      val f = toolFixture(background) { toolWords }
      f.session.send("markdown")
      val notes = f.store.notesFile(f.id).toString()
      assertEquals("${notesFirst(notes)}\n\n$toolWords\n\nmarkdown", f.sent.last())
      // The agent heard the message as the user wrote it, and that is what the thread shows.
      assertEquals("markdown", (f.store.transcript(f.id).first() as TranscriptItem.UserMessage).text)
      assertTrue(f.store.transcript(f.id).any { it is TranscriptItem.AgentMessage })
      f.session.send("markdown")
      assertEquals("markdown", f.sent.last())
      f.store.update(f.id) { it.copy(notesDue = NOTES_DUE_SUMMARY) }
      f.session.send("/compact")
      assertEquals("/compact", f.sent.last())
      f.session.send("markdown")
      assertEquals("${notesAgain(notes)}\n\n$toolWords\n\nmarkdown", f.sent.last())
    }
  }

  @Test
  fun `without words, or without tools, nothing is said of them, and without notes they go alone`() = withTempHome {
    agentTest { background ->
      val quiet = toolFixture(background, keepsNotes = false) { null }
      quiet.session.send("markdown")
      assertEquals(listOf("markdown"), quiet.sent.toList())
      val closed = toolFixture(background, keepsNotes = false, open = false) { toolWords }
      closed.session.send("markdown")
      assertEquals(listOf("markdown"), closed.sent.toList())
      val alone = toolFixture(background, keepsNotes = false) { toolWords }
      alone.session.send("markdown")
      alone.session.send("markdown")
      assertEquals(listOf("$toolWords\n\nmarkdown", "markdown"), alone.sent.toList())
    }
  }

  @Test
  fun `a command that held the turn is reminded of with the next message, once`() = withTempHome {
    agentTest { background ->
      val f = toolFixture(background, keepsNotes = false) { null }
      f.session.send("markdown")
      f.store.append(f.id, TranscriptItem.ToolCall("long", "make test", "execute", j3.agents.ToolStatus.DONE, startedAt = 60_000L, endedAt = 60_000L * 13))
      f.session.send("markdown")
      assertEquals("${j3.talk.REMINDER_MARK} One command held your last turn for 12 minutes. ${j3.talk.longCommandWords(AgentDefinitions.replay.id)}\n\nmarkdown", f.sent.last())
      f.session.send("markdown")
      assertEquals("markdown", f.sent.last())
      // Never in front of a command of the agent's own.
      f.store.append(f.id, TranscriptItem.ToolCall("again", "make test", "execute", j3.agents.ToolStatus.DONE, startedAt = 60_000L, endedAt = 60_000L * 13))
      f.session.send("/compact")
      assertEquals("/compact", f.sent.last())
    }
  }

  @Test
  fun `the words about the tools come after a summary also where the notes do not, and wait for a message that can have them`() = withTempHome {
    agentTest { background ->
      val f = toolFixture(background, keepsNotes = false) { toolWords }
      // A command of the agent's own keeps its place at the start: the next message has them.
      f.session.send("/compact")
      f.session.send("markdown")
      assertEquals(listOf("/compact", "$toolWords\n\nmarkdown"), f.sent.toList())
      f.session.send("markdown")
      assertEquals("markdown", f.sent.last())
      // The context falls to under half in this turn.
      f.store.update(f.id) { it.copy(usage = j3.usage.ThreadUsage(150_000, 200_000)) }
      f.session.send("usage")
      assertEquals("usage", f.sent.last())
      f.session.send("/compact")
      f.session.send("markdown")
      assertEquals("$toolWords\n\nmarkdown", f.sent.last())
      f.session.send("markdown")
      assertEquals("markdown", f.sent.last())
    }
  }

  @Test
  fun `with the switch off no command is reminded of, and with it on again the next message does`() = withTempHome {
    agentTest { background ->
      var on = false
      val f = toolFixture(background, keepsNotes = false, reminds = { on }) { null }
      fun long(key: String) = f.store.append(f.id, TranscriptItem.ToolCall(key, "make test", "execute", j3.agents.ToolStatus.DONE, startedAt = 60_000L, endedAt = 60_000L * 13))
      f.session.send("markdown")
      long("one")
      f.session.send("markdown")
      assertEquals("markdown", f.sent.last())
      long("two")
      on = true
      f.session.send("markdown")
      assertTrue(f.sent.last().startsWith(j3.talk.REMINDER_MARK), f.sent.last())
    }
  }

  @Test
  fun `the agent may write its notes as it writes its folder`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val notes = f.store.notesFile(f.id).toString()
      val request = j3.permissions.PermissionRequest("edit", listOf(notes), listOf(j3.agents.PermissionChoice("allow", "Allow", true)))
      // As the session asks it: with the notes of this thread, and of no other.
      assertEquals(j3.permissions.PermissionDecision.Answer("allow"), j3.permissions.decide(j3.permissions.PermissionMode.AUTO_ACCEPT_EDITS, request, "/tmp", f.session.notesPathsForTest()))
      val other = f.store.create("/tmp", AgentDefinitions.replay.id, null, "Other").id
      val theirs = j3.permissions.PermissionRequest("edit", listOf(f.store.notesFile(other).toString()), listOf(j3.agents.PermissionChoice("allow", "Allow", true)))
      assertEquals(j3.permissions.PermissionDecision.Ask, j3.permissions.decide(j3.permissions.PermissionMode.AUTO_ACCEPT_EDITS, theirs, "/tmp", f.session.notesPathsForTest()))
    }
  }
}
