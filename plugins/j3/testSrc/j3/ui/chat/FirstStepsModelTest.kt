package j3.ui.chat

import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.projects.CloneTabState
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

  private fun fixture(background: CoroutineScope, home: Path, folder: Path, clone: MutableStateFlow<CloneTabState?> = MutableStateFlow(null)): Fixture {
    val store = ThreadStore()
    val id = store.create(folder.toString(), "replay", null, "New thread").id
    val session = ThreadSession(id, store, AgentDefinitions.replay, background)
    val steps = FirstSteps(home.resolve("first-steps.json"))
    val model = ChatViewModel(id, store, session, AgentDefinitions.replay.name, AgentDefinitions.replay.modes, background, firstSteps = steps, cloneTab = clone).loaded()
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
      val clone = MutableStateFlow<CloneTabState?>(CloneTabState(target.toString(), "file:///source"))
      val f = fixture(background, home, target, clone)
      val running = f.model.await { it.firstSteps?.clone != null }
      // The folder is not there yet: that is the clone, not a folder that went.
      assertNull(running.gone)
      f.model.flushDraft("Bring the staging file in line").join()
      gitRepo(target)
      clone.value = CloneTabState(target.toString(), "file:///source", done = true)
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
      val clone = MutableStateFlow<CloneTabState?>(CloneTabState(target.toString(), "file:///source", startAfter = true))
      val f = fixture(background, home, target, clone)
      f.model.await { it.firstSteps?.clone != null }
      f.model.flushDraft("count").join()
      gitRepo(target)
      clone.value = CloneTabState(target.toString(), "file:///source", startAfter = true, done = true)
      val done = f.model.await { s -> !s.running && s.items.any { it is TranscriptItem.UserMessage } && s.items.lastOrNull() is TranscriptItem.AgentMessage }
      assertEquals(listOf("count"), done.items.filterIsInstance<TranscriptItem.UserMessage>().map { it.text })
      assertNull(f.store.get(f.id)!!.worktreePath)
    }
  }

  @Test
  fun `a failed clone keeps the prompt and says why`() = withTempHome { home ->
    agentTest { background ->
      val target = home.toRealPath().resolve("cloned")
      val clone = MutableStateFlow<CloneTabState?>(CloneTabState(target.toString(), "file:///source", startAfter = true))
      val f = fixture(background, home, target, clone)
      f.model.await { it.firstSteps?.clone != null }
      f.model.flushDraft("keep me").join()
      clone.value = CloneTabState(target.toString(), "file:///source", problem = "repository not found", startAfter = false)
      val failed = f.model.await { it.firstSteps?.clone?.problem != null }
      assertEquals("repository not found", failed.firstSteps!!.clone!!.problem)
      assertEquals("keep me", f.model.draft())
      assertTrue(f.store.transcript(f.id).isEmpty())
    }
  }
}
