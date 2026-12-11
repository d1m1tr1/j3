package j3.sessions

import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.threads.NOTES_AFTER_RESUME
import j3.threads.NOTES_AFTER_SUMMARY
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.notesAgain
import j3.threads.notesFirst
import j3.threads.isMac
import j3.threads.notesTemplate
import j3.threads.stayNote
import j3.withTempHome
import kotlinx.coroutines.CoroutineScope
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

  private val mac = isMac(System.getProperty("os.name"))
  private val stay = stayNote(inProject = true, mac = mac)

  private fun notices(f: Fixture) = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Notice>().map { it.text }

  @Test
  fun `the notes are made with the first message, and the agent is told their path once, in front of it`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val notes = f.store.notesFile(f.id)
      assertFalse(Files.exists(notes))
      f.session.send("markdown")
      assertEquals(notesTemplate(), Files.readString(notes))
      assertEquals(listOf(notesFirst(notes.toString()) + "\n\n$stay\n\nmarkdown"), f.sent.toList())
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
      assertEquals(notesAgain(notes) + "\n\n$stay\n\nmarkdown", f.sent.last())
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
      // The app was started again: another session object for the same thread.
      Files.writeString(first.store.notesFile(first.id), "## Decisions\n- a word nobody sends\n")
      val again = fixture(background, first.store, first.id)
      again.session.send("markdown")
      assertEquals(notesAgain(notes) + "\n\n$stay\n\nmarkdown", again.sent.single())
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
      assertEquals(notesFirst(old.store.notesFile(old.id).toString()) + "\n\n$stay\n\nmarkdown", later.sent.single())
      assertTrue(Files.exists(old.store.notesFile(old.id)))
    }
  }

  @Test
  fun `a thread that knows its notes from before is told once to stay in its folder, and nothing is said in the thread`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("markdown")
      // As a thread of the version before: told of its notes and of nothing else.
      f.store.update(f.id) { it.copy(stayTold = false) }
      f.session.send("/compact")
      assertEquals("/compact", f.sent.last())
      assertFalse(f.store.get(f.id)!!.stayTold)
      val said = notices(f)
      f.session.send("markdown")
      assertEquals("$stay\n\nmarkdown", f.sent.last())
      assertTrue(f.store.get(f.id)!!.stayTold)
      assertEquals(said, notices(f))
      // What the thread shows and keeps is the message as the user wrote it.
      assertTrue(f.store.transcript(f.id).filterIsInstance<TranscriptItem.UserMessage>().none { "[j3]" in it.text })
      f.session.send("markdown")
      assertEquals("markdown", f.sent.last())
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
      // The user changed the agent's command: the open connection is let go inside the next send.
      now = program()
      session.send("markdown")
      assertEquals(notesAgain(store.notesFile(id).toString()) + "\n\n$stay\n\nmarkdown", sent.last())
    }
  }

  @Test
  fun `a thread with no project is told to stay in its folder`() = withTempHome {
    agentTest { background ->
      val store = ThreadStore()
      val f = fixture(background, store, store.create(j3.threads.Scratch.newFolder(id = "abcdefgh1234").toString(), AgentDefinitions.replay.id, null, "New thread").id)
      f.session.send("markdown")
      assertEquals(listOf(notesFirst(store.notesFile(f.id).toString()) + "\n\n${stayNote(inProject = false, mac = mac)}\n\nmarkdown"), f.sent.toList())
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
