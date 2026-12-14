package j3.ui.chat

import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.review.ReviewComment
import j3.review.formatReview
import j3.sessions.ThreadSession
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

class DraftsTest {
  private fun user(key: String, text: String) = TranscriptItem.UserMessage(key, text)

  @Test
  fun `a draft is read back as it was written`() = withTempHome { home ->
    val root = home.resolve("threads")
    Files.createDirectories(root.resolve("t1"))
    val drafts = Drafts(root)
    assertEquals("", drafts.read("t1"))
    drafts.write("t1", "rename the field\nand its \"getter\"")
    assertEquals("rename the field\nand its \"getter\"", Drafts(root).read("t1"))
    assertTrue(Files.exists(root.resolve("t1").resolve("draft.json")))
    drafts.write("t1", "second")
    assertEquals("second", drafts.read("t1"))
    assertEquals(listOf("draft.json"), Files.list(root.resolve("t1")).use { s -> s.map { it.fileName.toString() }.toList() })
  }

  @Test
  fun `blank text removes the draft`() = withTempHome { home ->
    val root = home.resolve("threads")
    Files.createDirectories(root.resolve("t1"))
    val drafts = Drafts(root)
    drafts.write("t1", "something")
    drafts.write("t1", "  \n")
    assertFalse(Files.exists(root.resolve("t1").resolve("draft.json")))
    assertEquals("", drafts.read("t1"))
    // Removing what is not there is not an error.
    drafts.write("t1", "")
  }

  @Test
  fun `a thread whose folder is gone gets no draft and no folder`() = withTempHome { home ->
    val root = home.resolve("threads")
    val drafts = Drafts(root)
    drafts.write("gone", "text")
    assertFalse(Files.exists(root.resolve("gone")))
    assertEquals("", drafts.read("gone"))
  }

  @Test
  fun `a draft file that cannot be read counts as no draft`() = withTempHome { home ->
    val root = home.resolve("threads")
    Files.createDirectories(root.resolve("t1"))
    Files.writeString(root.resolve("t1").resolve("draft.json"), "{\"text\": \"cut off")
    assertEquals("", Drafts(root).read("t1"))
    Files.delete(root.resolve("t1").resolve("draft.json"))
    Files.createDirectories(root.resolve("t1").resolve("draft.json"))
    assertEquals("", Drafts(root).read("t1"))
  }

  @Test
  fun `a draft file from a later version is still read`() = withTempHome { home ->
    val root = home.resolve("threads")
    Files.createDirectories(root.resolve("t1"))
    Files.writeString(root.resolve("t1").resolve("draft.json"), """{"text":"hello","attachments":[{"path":"/a.png","name":"a.png","kind":"image"}]}""")
    assertEquals("hello", Drafts(root).read("t1"))
  }

  @Test
  fun `earlier messages are recalled newest first`() {
    val items = listOf(
      user("t1-u", "first"), TranscriptItem.AgentMessage("t1-a", "answer"),
      user("t2-u", "second"), TranscriptItem.Notice("n", "Stopped.", false), user("t3-u", "third"),
    )
    assertEquals(listOf("third", "second", "first"), recallable(items))
    assertEquals(emptyList<String>(), recallable(emptyList()))
  }

  @Test
  fun `the review comments in front of a message are not recalled`() {
    val comments = listOf(
      ReviewComment("c1", "src/A.kt", 3, 4, "val a = 1\nval b = 2", "use one line\n\nand say why"),
      ReviewComment("c2", "B.kt", 9, 9, "", "remove"),
    )
    val items = listOf(
      user("t1-u", formatReview(comments, "fix these\n\n1. and this list stays")),
      user("t2-u", formatReview(comments, "")),
      user("t3-u", "Review comments on your changes. I wrote this myself."),
    )
    assertEquals(listOf("Review comments on your changes. I wrote this myself.", "fix these\n\n1. and this list stays"), recallable(items))
  }

  @Test
  fun `blank messages and repeats in a row are recalled once`() {
    val items = listOf(user("1", "a"), user("2", "b"), user("3", "b"), user("4", "  "), user("5", "b"), user("6", "a"))
    assertEquals(listOf("a", "b", "a"), recallable(items))
  }

  @Test
  fun `recall moves between the draft and the oldest message and no further`() {
    assertEquals(0, recallMove(-1, 3, up = true))
    assertEquals(1, recallMove(0, 3, up = true))
    assertEquals(2, recallMove(2, 3, up = true))
    assertEquals(1, recallMove(2, 3, up = false))
    assertEquals(-1, recallMove(0, 3, up = false))
    assertEquals(-1, recallMove(-1, 3, up = false))
    assertEquals(-1, recallMove(-1, 0, up = true))
    // A place that no longer exists is brought back inside.
    assertEquals(2, recallMove(7, 3, up = true))
    assertEquals(-1, recallMove(-5, 3, up = false))
  }

  @Test
  fun `up recalls only from an empty box or an untouched recalled message`() {
    val history = listOf("newest", "older")
    val first = recallStep(Recall(), "", history, up = true)!!
    assertEquals(Recall(0) to "newest", first)
    assertEquals(Recall(1) to "older", recallStep(first.first, "newest", history, up = true))
    // At the oldest the key is taken and nothing changes.
    assertEquals(Recall(1) to "older", recallStep(Recall(1), "older", history, up = true))
    // Something typed, or a recalled message that was edited: the key moves the caret as usual.
    assertNull(recallStep(Recall(), "typing", history, up = true))
    assertNull(recallStep(Recall(0), "newest, edited", history, up = true))
    assertNull(recallStep(Recall(), "", emptyList(), up = true))
  }

  @Test
  fun `down goes forward and ends at the empty box`() {
    val history = listOf("newest", "older")
    assertEquals(Recall(0) to "newest", recallStep(Recall(1), "older", history, up = false))
    assertEquals(Recall() to "", recallStep(Recall(0), "newest", history, up = false))
    assertNull(recallStep(Recall(), "", history, up = false))
    assertNull(recallStep(Recall(0), "edited", history, up = false))
    // An edited recalled message that was then emptied starts again from the newest.
    assertEquals(Recall(0) to "newest", recallStep(Recall(1), "", history, up = true))
  }

  private class Fixture(val store: ThreadStore, val id: String, val model: ChatViewModel, val drafts: Drafts)

  private fun fixture(background: kotlinx.coroutines.CoroutineScope): Fixture {
    val store = ThreadStore()
    val id = store.create("/tmp", "replay", null, "New thread").id
    val session = ThreadSession(id, store, AgentDefinitions.replay, background)
    return Fixture(store, id, ChatViewModel(id, store, session, "Replay", AgentDefinitions.replay.modes, background), Drafts())
  }

  private suspend fun until(what: () -> Boolean) = withTimeout(5_000) { while (!what()) delay(20) }

  @Test
  fun `what is typed reaches the disk without being asked twice, and the last text wins`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      assertEquals("", f.model.draft())
      f.model.saveDraft("r")
      f.model.saveDraft("re")
      f.model.saveDraft("rename")
      // Not at once: typing must not write a file per key.
      assertEquals("", f.drafts.read(f.id))
      until { f.drafts.read(f.id) == "rename" }
      assertEquals("rename", f.model.draft())
      f.model.saveDraft("rename it")
      until { f.drafts.read(f.id) == "rename it" }
    }
  }

  @Test
  fun `closing writes the draft at once`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.model.saveDraft("half a sent")
      f.model.flushDraft("half a sentence").join()
      assertEquals("half a sentence", f.drafts.read(f.id))
      // The write that was already waiting does not bring the older text back.
      delay(700)
      assertEquals("half a sentence", f.drafts.read(f.id))
    }
  }

  @Test
  fun `closing writes what is not saved yet, and nothing when there is nothing new`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      assertEquals("", f.model.draft())
      // Nothing typed: nothing to write.
      assertNull(f.model.closeDraft(""))
      f.model.saveDraft("half")
      f.model.closeDraft("half")!!.join()
      assertEquals("half", f.drafts.read(f.id))
      assertNull(f.model.closeDraft("half"))
      // Typed before the draft was even read, in a box that closes at once.
      val other = fixture(background)
      other.model.closeDraft("quick")!!.join()
      assertEquals("quick", other.drafts.read(other.id))
    }
  }

  @Test
  fun `a second tab that only shows the draft does not bring it back after the first tab sent it`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.model.flushDraft("count").join()
      val second = ChatViewModel(f.id, f.store, ThreadSession(f.id, f.store, AgentDefinitions.replay, background), "Replay", AgentDefinitions.replay.modes, background)
      assertEquals("count", second.draft())
      f.model.send("count")
      until { f.drafts.read(f.id) == "" }
      assertNull(second.closeDraft("count"))
      delay(200)
      assertEquals("", f.drafts.read(f.id))
    }
  }

  @Test
  fun `a tab with older text does not overwrite what another tab typed later`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val second = ChatViewModel(f.id, f.store, ThreadSession(f.id, f.store, AgentDefinitions.replay, background), "Replay", AgentDefinitions.replay.modes, background)
      second.flushDraft("older").join()
      f.model.flushDraft("newer").join()
      assertNull(second.closeDraft("older"))
      assertEquals("newer", f.drafts.read(f.id))
    }
  }

  @Test
  fun `sending removes the draft`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.model.flushDraft("count").join()
      assertEquals("count", f.drafts.read(f.id))
      f.model.send("count")
      until { f.drafts.read(f.id) == "" && !f.model.state.value.running && f.model.state.value.items.any { it is TranscriptItem.AgentMessage } }
      assertEquals(listOf("count"), f.model.recall())
    }
  }

  @Test
  fun `a thread deleted while typing leaves nothing behind`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background)
      f.model.saveDraft("typing")
      f.store.delete(f.id)
      f.model.saveDraft("typing more")
      f.model.flushDraft("typing more").join()
      delay(700)
      assertFalse(Files.exists(home.resolve("threads").resolve(f.id)))
      assertEquals("", f.model.draft())
    }
  }

  private val shot = j3.agents.Attachment("/x/shot.png", "shot.png", j3.agents.AttachmentKind.IMAGE, "image/png")
  private val log = j3.agents.Attachment("/x/error.log", "error.log", j3.agents.AttachmentKind.FILE)

  @Test
  fun `a draft keeps its attachments, and attachments alone are a draft`() = withTempHome { home ->
    val root = home.resolve("threads")
    Files.createDirectories(root.resolve("t1"))
    val drafts = Drafts(root)
    drafts.write("t1", "look at this", listOf(shot, log))
    assertEquals(Draft("look at this", listOf(shot, log)), Drafts(root).readDraft("t1"))
    assertEquals("look at this", drafts.read("t1"))
    // The form the design gives: kinds in lower case.
    assertTrue(Files.readString(root.resolve("t1").resolve("draft.json")).contains("\"kind\":\"image\""))
    drafts.write("t1", "", listOf(log))
    assertEquals(Draft("", listOf(log)), drafts.readDraft("t1"))
    drafts.write("t1", " ")
    assertFalse(Files.exists(root.resolve("t1").resolve("draft.json")))
    assertEquals(Draft(), drafts.readDraft("t1"))
  }

  @Test
  fun `a box that comes back with its tab and gets only its text back holds the draft's files too`() {
    // A box gets its text back when its tab comes to the front again, and not its files (#35).
    val read = Draft("keep the file", listOf(shot, log))
    assertEquals(AfterRead(read, save = false), boxAfterRead(read, Draft("keep the file")))
    // An empty box shows the draft, as after a restart.
    assertEquals(AfterRead(read, save = false), boxAfterRead(read, Draft()))
    assertEquals(AfterRead(Draft(), save = false), boxAfterRead(Draft(), Draft()))
    // What was typed or attached while the draft was read is the draft now. The box never showed the draft's files,
    // so the user cannot have taken them away: they stay.
    assertEquals(AfterRead(Draft("keep the file and more", listOf(shot, log)), save = true), boxAfterRead(read, Draft("keep the file and more")))
    assertEquals(AfterRead(read, save = false), boxAfterRead(read, Draft("keep the file", listOf(log))))
    assertEquals(AfterRead(Draft("keep the file", listOf(shot, log)), save = true), boxAfterRead(Draft("keep the file", listOf(shot)), Draft("keep the file", listOf(log))))
    assertEquals(AfterRead(Draft("", listOf(shot)), save = true), boxAfterRead(Draft(), Draft("", listOf(shot))))
  }

  @Test
  fun `a box that comes back before the draft is written reads what its tab left, not what was on the disk`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.model.saveDraft("keep the file", listOf(shot))
      until { f.drafts.readDraft(f.id).attachments == listOf(shot) }
      // The chip is removed, and the tab goes away at once: the write of the removal is still on its way.
      f.model.saveDraft("keep the file")
      f.model.closeDraft("keep the file")
      val read = f.model.draftForBox()
      assertEquals(Draft("keep the file"), read)
      assertEquals(AfterRead(Draft("keep the file"), save = false), boxAfterRead(read, Draft("keep the file")))
      // A file attached just before the tab went away is not lost either.
      f.model.saveDraft("keep the file", listOf(log))
      f.model.closeDraft("keep the file", listOf(log))
      assertEquals(Draft("keep the file", listOf(log)), f.model.draftForBox())
    }
  }

  @Test
  fun `a box that goes away before it showed its draft does not take the draft's files away`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.model.saveDraft("keep the file", listOf(shot))
      until { f.drafts.readDraft(f.id).attachments == listOf(shot) }
      // The tab came back and went away again before the box showed the draft: it holds the text it got back, no chip.
      assertNull(f.model.closeUnshown("keep the file"))
      assertEquals(Draft("keep the file", listOf(shot)), f.drafts.readDraft(f.id))
      // Words typed meanwhile are kept, and the files with them.
      f.model.closeUnshown("keep the file and more")!!.join()
      assertEquals(Draft("keep the file and more", listOf(shot)), f.drafts.readDraft(f.id))
    }
  }

  @Test
  fun `a file removed in a second tab of the thread does not come back with a box that went away unshown`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.model.flushDraft("keep the file", listOf(shot)).join()
      // A second tab of the same thread shows the draft, and its tab goes to the back.
      val second = ChatViewModel(f.id, f.store, ThreadSession(f.id, f.store, AgentDefinitions.replay, background), "Replay", AgentDefinitions.replay.modes, background)
      assertEquals(Draft("keep the file", listOf(shot)), second.fullDraft())
      // The file is taken out in the first tab.
      f.model.flushDraft("keep the file").join()
      // The second tab comes back, words are typed, and it goes away before its box showed the draft.
      second.closeUnshown("keep the file and more")!!.join()
      assertEquals(Draft("keep the file and more"), f.drafts.readDraft(f.id))
    }
  }

  @Test
  fun `a write of an older draft by one tab does not undo a removal another tab wrote since`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val second = ChatViewModel(f.id, f.store, ThreadSession(f.id, f.store, AgentDefinitions.replay, background), "Replay", AgentDefinitions.replay.modes, background)
      // The first tab attaches a file; its write waits for its half second.
      f.model.saveDraft("keep the file", listOf(shot))
      // Meanwhile the second tab takes the file out, and that is written at once.
      second.flushDraft("keep the file").join()
      assertEquals(Draft("keep the file"), f.drafts.readDraft(f.id))
      // The first tab's write comes later and is older: it does not bring the file back.
      delay(800)
      DraftWrites.await(f.id)
      assertEquals(Draft("keep the file"), f.drafts.readDraft(f.id))
    }
  }

  @Test
  fun `a view that reads the disk while another tab's removal is on its way holds the removal`() = withTempHome {
    agentTest { background ->
      val release = java.util.concurrent.CountDownLatch(1)
      val stalls = java.util.concurrent.atomic.AtomicBoolean()
      val slow = object : Drafts() {
        override fun write(threadId: String, text: String, attachments: List<j3.agents.Attachment>) {
          if (stalls.get()) release.await()
          super.write(threadId, text, attachments)
        }
      }
      val f = fixture(background)
      val second = ChatViewModel(f.id, f.store, ThreadSession(f.id, f.store, AgentDefinitions.replay, background), "Replay", AgentDefinitions.replay.modes, background, drafts = slow)
      try {
        second.flushDraft("keep the file", listOf(shot)).join()
        stalls.set(true)
        second.flushDraft("keep the file")
        // The disk still holds the file; the first tab reads it.
        assertEquals(Draft("keep the file"), f.model.fullDraft())
        // A box of the first tab that goes away unshown, with words typed, does not bring the file back either. Its
        // write waits for the one that stalls.
        assertTrue(f.model.closeUnshown("keep the file and more") != null)
      }
      finally {
        release.countDown()
      }
      DraftWrites.await(f.id)
      assertEquals(Draft("keep the file and more"), f.drafts.readDraft(f.id))
    }
  }

  @Test
  fun `an empty box that goes away unshown after a failed read hands over nothing`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background)
      val file = home.resolve("threads").resolve(f.id).resolve("draft.json")
      Files.writeString(file, "{ not a draft")
      assertEquals(Draft(), f.model.fullDraft())
      assertNull(f.model.closeUnshown(""))
      // The disk can be read again: the next view shows its draft, not the empty one of the failed read.
      f.drafts.write(f.id, "words", listOf(shot))
      val next = ChatViewModel(f.id, f.store, ThreadSession(f.id, f.store, AgentDefinitions.replay, background), "Replay", AgentDefinitions.replay.modes, background)
      assertEquals(Draft("words", listOf(shot)), next.fullDraft())
    }
  }

  @Test
  fun `a removal whose write stalls is what a box that comes back shows`() = withTempHome {
    agentTest { background ->
      val release = java.util.concurrent.CountDownLatch(1)
      val stalls = java.util.concurrent.atomic.AtomicBoolean()
      val slow = object : Drafts() {
        override fun write(threadId: String, text: String, attachments: List<j3.agents.Attachment>) {
          if (stalls.get()) release.await()
          super.write(threadId, text, attachments)
        }
      }
      val store = ThreadStore()
      val id = store.create("/tmp", "replay", null, "New thread").id
      val model = ChatViewModel(id, store, ThreadSession(id, store, AgentDefinitions.replay, background), "Replay", AgentDefinitions.replay.modes, background, drafts = slow)
      model.draftWaitMs = 200
      try {
        model.flushDraft("keep the file", listOf(shot)).join()
        stalls.set(true)
        // The chip is removed and the tab goes away; the disk does not answer for longer than the box waits.
        model.flushDraft("keep the file")
        val read = model.draftForBox()
        assertEquals(Draft("keep the file"), read)
        assertEquals(AfterRead(Draft("keep the file"), save = false), boxAfterRead(read, Draft("keep the file")))
        // The disk still holds the file meanwhile: the box did not take it from there.
        assertEquals(Draft("keep the file", listOf(shot)), Drafts().readDraft(id))
      }
      finally {
        release.countDown()
      }
      DraftWrites.await(id)
      assertEquals(Draft("keep the file"), Drafts().readDraft(id))
    }
  }

  @Test
  fun `a draft's files copied into the thread are read back by the next view, as after a restart`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val copied = j3.agents.Attachment(f.drafts.attachmentsFolder(f.id).resolve("copied-1-1").resolve("notes.txt").toString(), "notes.txt",
                                        j3.agents.AttachmentKind.FILE, "text/plain", source = "/elsewhere/notes.txt")
      f.model.saveDraft("keep the file", listOf(copied))
      until { f.drafts.readDraft(f.id).attachments == listOf(copied) }
      val next = ChatViewModel(f.id, f.store, ThreadSession(f.id, f.store, AgentDefinitions.replay, background), "Replay", AgentDefinitions.replay.modes, background)
      val read = next.fullDraft()
      assertEquals(Draft("keep the file", listOf(copied)), read)
      assertEquals(AfterRead(read, save = false), boxAfterRead(read, Draft()))
    }
  }

  @Test
  fun `the view saves attachments with the text, and closing a box whose attachments changed writes them`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      assertEquals(Draft(), f.model.fullDraft())
      f.model.saveDraft("look", listOf(shot))
      until { f.drafts.readDraft(f.id) == Draft("look", listOf(shot)) }
      assertNull(f.model.closeDraft("look", listOf(shot)))
      f.model.closeDraft("look", listOf(shot, log))!!.join()
      assertEquals(Draft("look", listOf(shot, log)), f.drafts.readDraft(f.id))
      // Sent: nothing is left of the draft.
      f.model.flushDraft("").join()
      assertEquals(Draft(), f.drafts.readDraft(f.id))
    }
  }

  @Test
  fun `the writes of a draft that were scheduled for a thread are waited for`() = kotlinx.coroutines.runBlocking {
    val go = kotlinx.coroutines.CompletableDeferred<Unit>()
    val written = java.util.concurrent.atomic.AtomicBoolean()
    val write = launch(kotlinx.coroutines.Dispatchers.IO) { go.await(); written.set(true) }
    DraftWrites.track("waited-for", write)
    val waiter = async(kotlinx.coroutines.Dispatchers.IO) { DraftWrites.await("waited-for"); written.get() }
    go.complete(Unit)
    assertTrue(waiter.await())
    // Nothing scheduled: nothing to wait for.
    DraftWrites.await("no-such-thread")
  }

  @Test
  fun `a draft that cannot be read is told from no draft`() = withTempHome { home ->
    val root = home.resolve("threads")
    Files.createDirectories(root.resolve("t1"))
    val drafts = Drafts(root)
    assertEquals(Draft(), drafts.readChecked("t1"))
    drafts.write("t1", "words")
    assertEquals(Draft("words"), drafts.readChecked("t1"))
    Files.writeString(root.resolve("t1").resolve("draft.json"), "{ not a draft")
    assertNull(drafts.readChecked("t1"))
    // For the box it reads as empty, as before.
    assertEquals(Draft(), drafts.readDraft("t1"))
  }

  @Test
  fun `a write of the draft that waits for its half second is waited for too`() = withTempHome { home ->
    agentTest { background ->
      val store = ThreadStore()
      val id = store.create("/repo", "replay", null, "New thread").id
      val model = ChatViewModel(id, store, ThreadSession(id, store, AgentDefinitions.replay, background), AgentDefinitions.replay.name, AgentDefinitions.replay.modes, background).loaded()
      model.saveDraft("typed a moment ago")
      DraftWrites.await(id)
      assertEquals("typed a moment ago", Drafts().read(id))
    }
  }
}
