package j3.ui.chat

import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.projects.CloneTabs
import j3.projects.FirstSteps
import j3.projects.Found
import j3.sessions.ThreadSession
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import j3.worktrees.gitRepo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

class FirstStepsModelTest {
  private class Fixture(val store: ThreadStore, val id: String, val model: ChatViewModel, val steps: FirstSteps, val session: ThreadSession)

  private fun fixture(background: CoroutineScope, home: Path, folder: Path, clone: CloneTabs = CloneTabs(), store: ThreadStore = ThreadStore()): Fixture {
    val id = store.create(folder.toString(), "replay", null, "New thread").id
    val session = ThreadSession(id, store, AgentDefinitions.replay, background)
    val steps = FirstSteps(home.resolve("first-steps.json"))
    val model = ChatViewModel(id, store, session, AgentDefinitions.replay.name, AgentDefinitions.replay.modes, background, firstSteps = steps, cloneTabs = clone).loaded()
    return Fixture(store, id, model, steps, session)
  }

  private suspend fun ChatViewModel.await(what: (ChatState) -> Boolean): ChatState = withTimeout(20_000) { state.first(what) }

  @Test
  fun `a project with no thread yet shows what j3 found, and the block goes for good with the first message`() = withTempHome { home ->
    agentTest { background ->
      val app = gitRepo(home.toRealPath().resolve("app"))
      val f = fixture(background, home, app)
      val shown = f.model.await { it.firstSteps?.look?.files is Found.Value }.firstSteps!!
      assertEquals("app", shown.name)
      assertEquals(Found.Value(true), shown.look!!.worktrees)
      assertTrue(f.model.send("count"))
      f.model.await { it.firstSteps == null }
      assertFalse(f.steps.hasNoThreadYet(app.toString(), emptyList()))
      f.model.await { s -> !s.running && s.items.lastOrNull() is TranscriptItem.AgentMessage }
    }
  }

  @Test
  fun `a project that has had its thread shows no block`() = withTempHome { home ->
    agentTest { background ->
      val app = gitRepo(home.toRealPath().resolve("app"))
      FirstSteps(home.resolve("first-steps.json")).markStarted(app.toString())
      val f = fixture(background, home, app)
      // The row of the empty thread is there: its facts were read, and the block was decided with them.
      f.model.await { it.newThread != null }
      assertNull(f.model.state.value.firstSteps)
    }
  }

  @Test
  fun `Get a tour fills the prompt and sets Plan mode, and after the click no session exists`() = withTempHome { home ->
    agentTest { background ->
      val app = gitRepo(home.toRealPath().resolve("app"))
      val f = fixture(background, home, app)
      f.model.await { it.firstSteps != null }
      val typed = kotlinx.coroutines.CompletableDeferred<String?>()
      val subscribed = kotlinx.coroutines.CompletableDeferred<Unit>()
      val listening = background.launch {
        ComposerRequests.requests.onSubscription { subscribed.complete(Unit) }.first { it.threadId == f.id && it.text != null }.let { typed.complete(it.text) }
      }
      subscribed.await()
      f.model.takeTour()
      assertEquals(TOUR_PROMPT, withTimeout(10_000) { typed.await() })
      listening.cancel()
      assertEquals(PermissionMode.PLAN, f.model.await { it.permissionMode == PermissionMode.PLAN }.permissionMode)
      val thread = f.store.get(f.id)!!
      assertNull(thread.sessionId)
      assertEquals(ThreadState.IDLE, thread.state)
      assertTrue(f.store.transcript(f.id).isEmpty())
      assertFalse(f.model.state.value.running)
      assertNull(f.session.connectionFolder)
    }
  }

  @Test
  fun `Initialise git runs git init only, and the block is read again`() = withTempHome { home ->
    agentTest { background ->
      val notes = home.toRealPath().resolve("notes")
      Files.createDirectories(notes)
      Files.writeString(notes.resolve("a.md"), "x")
      val f = fixture(background, home, notes)
      f.model.await { it.firstSteps?.look?.worktrees == Found.Value(false) }
      f.model.initGit().join()
      f.model.await { it.firstSteps?.look?.worktrees == Found.Value(true) }
      assertTrue(Files.isDirectory(notes.resolve(".git")))
      // No commit is made: the repository has no HEAD commit, and the file is not even staged.
      val head = ProcessBuilder("git", "rev-parse", "--verify", "--quiet", "HEAD").directory(notes.toFile()).start()
      assertEquals(1, head.waitFor())
      val staged = ProcessBuilder("git", "ls-files").directory(notes.toFile()).start()
      assertEquals("", staged.inputStream.bufferedReader().readText())
    }
  }

  @Test
  fun `a git init that fails is said, and nothing else changes`() = withTempHome { home ->
    agentTest { background ->
      val notes = home.toRealPath().resolve("notes")
      Files.createDirectories(notes)
      Files.writeString(notes.resolve("a.md"), "x")
      val f = fixture(background, home, notes)
      f.model.await { it.firstSteps?.look?.worktrees == Found.Value(false) }
      notes.toFile().setWritable(false)
      try {
        f.model.initGit().join()
        val said = f.model.await { it.firstSteps?.initProblem != null }.firstSteps!!
        assertTrue(said.initProblem!!.startsWith("git init failed"), said.initProblem)
        assertEquals(listOf("a.md"), Files.list(notes).use { list -> list.map { it.fileName.toString() }.toList() })
        assertEquals(Found.Value(false), said.look!!.worktrees)
      }
      finally {
        notes.toFile().setWritable(true)
      }
    }
  }

  @Test
  fun `a clone that runs keeps the tab open with its prompt, and with Start after clone off nothing starts when it is done`() = withTempHome { home ->
    agentTest { background ->
      val target = home.toRealPath().resolve("cloned")
      val clone = CloneTabs().apply { begin(target.toString(), "file:///source") }
      val f = fixture(background, home, target, clone)
      val running = f.model.await { it.firstSteps?.clone != null }
      // The folder is not there yet: that is the clone, not a folder that went.
      assertNull(running.gone)
      f.model.flushDraft("Bring the staging file in line").join()
      gitRepo(target)
      clone.done(target.toString())
      f.model.await { it.firstSteps?.look?.worktrees == Found.Value(true) && it.firstSteps?.clone == null }
      assertTrue(f.store.transcript(f.id).isEmpty())
      assertNull(f.store.get(f.id)!!.sessionId)
      assertEquals("Bring the staging file in line", f.model.draft())
    }
  }

  @Test
  fun `with Start after clone pressed the thread starts by itself in this checkout when the clone is done`() = withTempHome { home ->
    agentTest { background ->
      val target = home.toRealPath().resolve("cloned")
      val clone = CloneTabs().apply { begin(target.toString(), "file:///source") }
      val f = fixture(background, home, target, clone)
      clone.setStartAfter(target.toString(), true, by = f.id)
      f.model.await { it.firstSteps?.clone != null }
      f.model.flushDraft("count").join()
      gitRepo(target)
      clone.done(target.toString())
      val done = f.model.await { s -> !s.running && s.items.any { it is TranscriptItem.UserMessage } && s.items.lastOrNull() is TranscriptItem.AgentMessage }
      assertEquals(listOf("count"), done.items.filterIsInstance<TranscriptItem.UserMessage>().map { it.text })
      assertNull(f.store.get(f.id)!!.worktreePath)
    }
  }

  @Test
  fun `a failed clone keeps the prompt and says why`() = withTempHome { home ->
    agentTest { background ->
      val target = home.toRealPath().resolve("cloned")
      val clone = CloneTabs().apply { begin(target.toString(), "file:///source"); setStartAfter(target.toString(), true) }
      val f = fixture(background, home, target, clone)
      f.model.await { it.firstSteps?.clone != null }
      f.model.flushDraft("keep me").join()
      clone.failed(target.toString(), "repository not found")
      val failed = f.model.await { it.firstSteps?.clone?.problem != null }
      assertEquals("repository not found", failed.firstSteps!!.clone!!.problem)
      assertEquals("keep me", f.model.draft())
      assertTrue(f.store.transcript(f.id).isEmpty())
    }
  }

  @Test
  fun `what was typed last goes when the clone is done, also when it was not written to the disk yet`() = withTempHome { home ->
    agentTest { background ->
      val target = home.toRealPath().resolve("cloned")
      val clone = CloneTabs().apply { begin(target.toString(), "file:///source") }
      val f = fixture(background, home, target, clone)
      clone.setStartAfter(target.toString(), true, by = f.id)
      f.model.await { it.firstSteps?.clone != null }
      f.model.flushDraft("pwd").join()
      // Typed a moment before the end: in the view model, not yet on the disk.
      f.model.saveDraft("count")
      gitRepo(target)
      clone.done(target.toString())
      val done = f.model.await { s -> !s.running && s.items.any { it is TranscriptItem.UserMessage } && s.items.lastOrNull() is TranscriptItem.AgentMessage }
      assertEquals(listOf("count"), done.items.filterIsInstance<TranscriptItem.UserMessage>().map { it.text })
    }
  }

  @Test
  fun `two tabs of the folder of a clone start one thread, not two`() = withTempHome { home ->
    agentTest { background ->
      val target = home.toRealPath().resolve("cloned")
      val clone = CloneTabs().apply { begin(target.toString(), "file:///source") }
      val store = ThreadStore()
      val a = fixture(background, home, target, clone, store)
      val b = fixture(background, home, target, clone, store)
      // Pressed in the tab of a: b, whose box holds words too, does not start.
      clone.setStartAfter(target.toString(), true, by = a.id)
      a.model.await { it.firstSteps?.clone != null }
      b.model.await { it.firstSteps?.clone != null }
      a.model.flushDraft("count").join()
      b.model.flushDraft("count").join()
      gitRepo(target)
      clone.done(target.toString())
      withTimeout(20_000) { while (store.transcript(a.id).isEmpty() && store.transcript(b.id).isEmpty()) kotlinx.coroutines.delay(50) }
      // Both tabs have taken the clone by the time their blocks show the folder.
      a.model.await { it.firstSteps?.clone == null }
      b.model.await { it.firstSteps?.clone == null }
      kotlinx.coroutines.delay(1500)
      assertEquals(listOf(a.id), listOf(a.id, b.id).filter { id -> store.transcript(id).any { it is TranscriptItem.UserMessage } })
      for (f in listOf(a, b)) f.model.await { !it.running }
    }
  }

  @Test
  fun `Initialise git refuses a folder that became a link, and runs nothing there`() = withTempHome { home ->
    agentTest { background ->
      val notes = home.toRealPath().resolve("notes")
      val elsewhere = home.toRealPath().resolve("elsewhere")
      Files.createDirectories(notes)
      Files.createDirectories(elsewhere)
      val f = fixture(background, home, notes)
      f.model.await { it.firstSteps?.look?.worktrees == Found.Value(false) }
      Files.delete(notes)
      Files.createSymbolicLink(notes, elsewhere)
      f.model.initGit().join()
      assertTrue(f.model.await { it.firstSteps?.initProblem != null }.firstSteps!!.initProblem!!.startsWith("git init failed"))
      assertFalse(Files.exists(elsewhere.resolve(".git")))
    }
  }

  @Test
  fun `the block goes when another thread of the project starts`() = withTempHome { home ->
    agentTest { background ->
      val app = gitRepo(home.toRealPath().resolve("app"))
      val store = ThreadStore()
      val f = fixture(background, home, app, store = store)
      f.model.await { it.firstSteps != null }
      val other = store.create(app.toString(), "replay", null, "Other").id
      store.update(other) { it.copy(sessionId = "s-other") }
      f.model.await { it.firstSteps == null }
    }
  }

  @Test
  fun `the block follows the project chosen in the row`() = withTempHome { home ->
    agentTest { background ->
      val app = gitRepo(home.toRealPath().resolve("app"))
      val notes = home.toRealPath().resolve("notes")
      Files.createDirectories(notes)
      val f = fixture(background, home, app)
      f.model.await { it.firstSteps?.look?.worktrees == Found.Value(true) }
      f.model.setProject(notes.toString())
      val moved = f.model.await { it.firstSteps?.name == "notes" && it.firstSteps?.look?.worktrees == Found.Value(false) }
      assertEquals("notes", moved.firstSteps!!.name)
    }
  }

  @Test
  fun `a computer without git is told so, and not that git could not be read`() = withTempHome { home ->
    agentTest { background ->
      val notes = Files.createDirectories(home.toRealPath().resolve("notes"))
      val before = j3.git.searchPathForGit
      j3.git.searchPathForGit = "${Files.createDirectories(home.resolve("no-git"))}"
      try {
        val f = fixture(background, home, notes)
        f.model.readRowAgain().join()
        val none = f.model.await { it.newThread?.gitUnread == true }
        assertTrue(none.newThread!!.gitMissing)
        assertEquals(PlaceKind.NO_GIT, placeParts(none.newThread!!, cloning = false).kind)
        assertTrue(none.firstSteps!!.gitMissing)
        // Git came, and it is asked again.
        j3.git.searchPathForGit = before
        f.model.readRowAgain().join()
        val there = f.model.await { it.newThread?.gitUnread == false }
        assertFalse(there.newThread!!.gitMissing || there.firstSteps!!.gitMissing)
      }
      finally {
        j3.git.searchPathForGit = before
      }
    }
  }

  @Test
  fun `Initialise git runs no git that lies in the folder`() = withTempHome { home ->
    agentTest { background ->
      val notes = home.toRealPath().resolve("notes")
      Files.createDirectories(notes.resolve("bin"))
      val planted = notes.resolve("bin/git")
      val ran = home.resolve("ran")
      Files.writeString(planted, "#!/bin/sh\ntouch '$ran'\nexit 0\n")
      planted.toFile().setExecutable(true)
      val f = fixture(background, home, notes)
      f.model.await { it.firstSteps?.look?.worktrees == Found.Value(false) }
      val before = j3.git.searchPathForGit
      j3.git.searchPathForGit = "${notes.resolve("bin")}:${System.getenv("PATH")}"
      try {
        f.model.initGit().join()
      }
      finally {
        j3.git.searchPathForGit = before
      }
      assertFalse(Files.exists(ran))
      assertTrue(Files.isDirectory(notes.resolve(".git")))
    }
  }

  @Test
  fun `Start after clone pressed, the tab closed, the clone done and the tab opened again, nothing is sent and the prompt is kept`() = withTempHome { home ->
    agentTest { background ->
      val target = home.toRealPath().resolve("cloned")
      val clone = CloneTabs().apply { begin(target.toString(), "file:///source") }
      val f = fixture(background, home, target, clone)
      clone.setStartAfter(target.toString(), true, by = f.id)
      f.model.await { it.firstSteps?.clone != null }
      f.model.flushDraft("count").join()
      // What the tab does when it closes.
      f.model.closed()
      assertFalse(clone.of(target.toString())!!.startAfter)
      gitRepo(target)
      clone.done(target.toString())
      // The tab is opened again: another view of the same thread.
      val again = ChatViewModel(f.id, f.store, f.session, AgentDefinitions.replay.name, AgentDefinitions.replay.modes, background, firstSteps = f.steps, cloneTabs = clone).loaded()
      again.await { it.firstSteps?.look?.worktrees == Found.Value(true) && it.firstSteps?.clone == null }
      assertTrue(f.store.transcript(f.id).isEmpty())
      assertNull(f.store.get(f.id)!!.sessionId)
      assertEquals("count", again.draft())
    }
  }

  @Test
  fun `a view that closed claims no start, also when its press was still on`() = withTempHome { home ->
    agentTest { background ->
      val target = home.toRealPath().resolve("cloned")
      val clone = CloneTabs().apply { begin(target.toString(), "file:///source") }
      val f = fixture(background, home, target, clone)
      f.model.await { it.firstSteps?.clone != null }
      f.model.flushDraft("count").join()
      f.model.closed()
      // Pressed again by a late click, after the close took the press back.
      clone.setStartAfter(target.toString(), true, by = f.id)
      gitRepo(target)
      clone.done(target.toString())
      // The closed view still hears of the clone here: its scope is the test's. It takes the folder and starts nothing.
      f.model.await { it.firstSteps?.look?.worktrees == Found.Value(true) && it.firstSteps?.clone == null }
      withTimeout(20_000) { clone.state.first { it[target.toString()]?.startAfter == false } }
      assertTrue(f.store.transcript(f.id).isEmpty())
      assertFalse(clone.of(target.toString())!!.startAfter)
      assertEquals("count", f.model.draft())
    }
  }

  @Test
  fun `words typed after the automatic start read the prompt cancel it and are kept`() = withTempHome { home ->
    agentTest { background ->
      val app = gitRepo(home.toRealPath().resolve("app"))
      val f = fixture(background, home, app)
      f.model.flushDraft("count").join()
      // What the automatic start read: the prompt, and which writing of it that was.
      val (revision, read) = f.model.draftNow()
      assertEquals("count", read!!.text)
      // The user types on before the message leaves.
      f.model.saveDraft("count the files")
      assertFalse(f.model.startWith(revision, read))
      assertTrue(f.store.transcript(f.id).isEmpty())
      assertNull(f.store.get(f.id)!!.sessionId)
      assertEquals("count the files", f.model.draftNow().second!!.text)
    }
  }

  @Test
  fun `words typed after the message left are not wiped by the clearing of the prompt`() = withTempHome { home ->
    agentTest { background ->
      val app = gitRepo(home.toRealPath().resolve("app"))
      val f = fixture(background, home, app)
      f.model.flushDraft("count").join()
      val (revision, _) = f.model.draftNow()
      // Nothing typed since: the prompt that was sent is cleared.
      assertTrue(f.model.clearDraftIf(revision)?.also { it.join() } != null)
      assertEquals("", f.model.draft())
      f.model.flushDraft("count").join()
      val (second, _) = f.model.draftNow()
      f.model.saveDraft("next thing")
      // Typed since: nothing is cleared, here or on the disk.
      assertNull(f.model.clearDraftIf(second))
      assertEquals("next thing", f.model.draftNow().second!!.text)
    }
  }

  @Test
  fun `an automatic start with nothing typed since sends what the box held and clears it`() = withTempHome { home ->
    agentTest { background ->
      val app = gitRepo(home.toRealPath().resolve("app"))
      val f = fixture(background, home, app)
      f.model.flushDraft("count").join()
      val (revision, read) = f.model.draftNow()
      assertTrue(f.model.startWith(revision, read!!))
      val done = f.model.await { s -> !s.running && s.items.lastOrNull() is TranscriptItem.AgentMessage }
      assertEquals(listOf("count"), done.items.filterIsInstance<TranscriptItem.UserMessage>().map { it.text })
      assertEquals("", f.model.draftNow().second!!.text)
    }
  }

  @Test
  fun `a view that closed after it claimed the start sends nothing`() = withTempHome { home ->
    agentTest { background ->
      val app = gitRepo(home.toRealPath().resolve("app"))
      val f = fixture(background, home, app)
      f.model.flushDraft("count").join()
      val (revision, read) = f.model.draftNow()
      // The tab closes between the claim and the message.
      f.model.closed()
      assertFalse(f.model.startWith(revision, read!!))
      assertTrue(f.store.transcript(f.id).isEmpty())
      assertEquals("count", f.model.draft())
    }
  }

  @Test
  fun `Send pressed while the automatic start was on its way sends one message, not two`() = withTempHome { home ->
    agentTest { background ->
      val app = gitRepo(home.toRealPath().resolve("app"))
      val f = fixture(background, home, app)
      f.model.flushDraft("count").join()
      val (revision, read) = f.model.draftNow()
      assertTrue(f.model.send("count"))
      assertFalse(f.model.startWith(revision, read!!))
      val done = f.model.await { s -> !s.running && s.items.lastOrNull() is TranscriptItem.AgentMessage }
      assertEquals(listOf("count"), done.items.filterIsInstance<TranscriptItem.UserMessage>().map { it.text })
    }
  }

  @Test
  fun `a thread moved to the folder of another clone drops its press for the first`() = withTempHome { home ->
    agentTest { background ->
      val first = home.toRealPath().resolve("first")
      val second = Files.createDirectories(home.toRealPath().resolve("second"))
      val clone = CloneTabs().apply {
        begin(first.toString(), "file:///first")
        begin(second.toString(), "file:///second")
      }
      val f = fixture(background, home, first, clone)
      clone.setStartAfter(first.toString(), true, by = f.id)
      f.model.await { it.firstSteps?.clone?.folder == first.toString() }
      f.model.flushDraft("count").join()
      f.model.setProject(second.toString())
      f.model.await { it.firstSteps?.clone?.folder == second.toString() }
      withTimeout(20_000) { clone.state.first { it[first.toString()]?.startAfter == false } }
      assertNull(clone.of(first.toString())!!.startBy)
      // The first clone ends: nothing starts, in either folder.
      gitRepo(first)
      clone.done(first.toString())
      assertFalse(clone.claimStart(first.toString(), f.id))
      assertTrue(f.store.transcript(f.id).isEmpty())
      assertEquals("count", f.model.draft())
    }
  }

  @Test
  fun `a prompt that cannot be read cancels the start by itself, and the tab says so`() = withTempHome { home ->
    agentTest { background ->
      val target = home.toRealPath().resolve("cloned")
      val clone = CloneTabs().apply { begin(target.toString(), "file:///source") }
      val f = fixture(background, home, target, clone)
      clone.setStartAfter(target.toString(), true, by = f.id)
      f.model.await { it.firstSteps?.clone != null }
      // The view was never told the prompt, and its file is not a draft.
      val file = home.resolve("threads").resolve(f.id).resolve("draft.json")
      Files.writeString(file, "{ not a draft")
      gitRepo(target)
      clone.done(target.toString())
      val said = f.model.await { it.notStarted != null }
      assertEquals(NOT_STARTED_UNREAD, said.notStarted)
      assertTrue(f.store.transcript(f.id).isEmpty())
      assertNull(f.store.get(f.id)!!.sessionId)
      assertFalse(clone.of(target.toString())!!.startAfter)
      assertEquals("{ not a draft", Files.readString(file))
      // The next thing typed takes the line away.
      f.model.saveDraft("count")
      f.model.await { it.notStarted == null }
    }
  }

  @Test
  fun `a prompt that the box could not read cancels the start by itself too, and the tab says so`() = withTempHome { home ->
    agentTest { background ->
      val target = home.toRealPath().resolve("cloned")
      val clone = CloneTabs().apply { begin(target.toString(), "file:///source") }
      val f = fixture(background, home, target, clone)
      clone.setStartAfter(target.toString(), true, by = f.id)
      f.model.await { it.firstSteps?.clone != null }
      val file = home.resolve("threads").resolve(f.id).resolve("draft.json")
      Files.writeString(file, "{ not a draft")
      // The box read the prompt when it was drawn, and shows nothing.
      assertEquals(Draft(), f.model.fullDraft())
      gitRepo(target)
      clone.done(target.toString())
      val said = f.model.await { it.notStarted != null }
      assertEquals(NOT_STARTED_UNREAD, said.notStarted)
      assertTrue(f.store.transcript(f.id).isEmpty())
      assertEquals("{ not a draft", Files.readString(file))
    }
  }

  @Test
  fun `a folder added again while its tab is open says the time of this add`() = withTempHome { home ->
    agentTest { background ->
      val app = gitRepo(home.toRealPath().resolve("app"))
      FirstSteps(home.resolve("first-steps.json")).added(app.toString(), System.currentTimeMillis() - 3 * 24 * 3_600_000L)
      val f = fixture(background, home, app)
      f.model.await { it.firstSteps?.added == "Added 3 days ago" }
      // Removed and added again, with the tab of its empty thread still open.
      f.steps.added(app.toString())
      f.model.await { it.firstSteps?.added == "Added just now" }
    }
  }
}
