package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import j3.worktrees.WorktreeManager
import j3.worktrees.git
import j3.worktrees.gitRepo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.flow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

/** A thread that starts from the conversation of another thread. */
class ThreadSessionContinueTest {
  private class Fixture(val store: ThreadStore, val source: String, val id: String, val session: ThreadSession, val agent: AgentDefinition, val prompts: List<String>, val sent: List<String> = emptyList()) {
    fun thread() = store.get(id)!!
    fun users() = store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>().map { it.text }
    fun notices() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text }
  }

  private fun fixture(background: CoroutineScope, project: String = "/tmp", manager: WorktreeManager = WorktreeManager(), worktreeFrom: String? = null, failFirst: Boolean = false, notes: Boolean = false): Fixture {
    val prompts = java.util.concurrent.CopyOnWriteArrayList<String>()
    val sent = java.util.concurrent.CopyOnWriteArrayList<String>()
    val lost = java.util.concurrent.atomic.AtomicBoolean(false)
    val fake = AgentDefinition("fake", "Fake") {
      object : AgentConnection {
        override suspend fun start(cwd: java.nio.file.Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
        override fun prompt(text: String) = flow {
          sent += text
          // The agent goes away before it has the message.
          // What it lists comes before the message is sent, and says nothing of the message.
          if (failFirst && lost.compareAndSet(false, true)) {
            emit(AgentEvent.CommandsAvailable(emptyList()))
            throw IllegalStateException("the agent ended")
          }
          prompts += text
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
    val store = ThreadStore()
    val source = store.create(project, "fake", null, "Fix paste into composer").id
    store.append(source, TranscriptItem.UserMessage("t1-u", "fix the paste"))
    store.append(source, TranscriptItem.Thought("t1-th", "a thought of the agent"))
    store.append(source, TranscriptItem.AgentMessage("t1-m0", "done"))
    store.append(source, TranscriptItem.Notice("t1-n", "Stopped.", false))
    store.flush(source)
    if (worktreeFrom != null) store.update(source) { it.copy(branch = worktreeFrom) }
    val id = store.create(project, "fake", null, "New thread", wantsWorktree = worktreeFrom != null, baseBranch = worktreeFrom).id
    store.update(id) { it.copy(continues = source, continuesTitle = "Fix paste into composer") }
    return Fixture(store, source, id, ThreadSession(id, store, fake, background, manager, keepsNotes = notes), fake, prompts, sent)
  }

  private fun Fixture.writeSource(text: String) {
    store.makeNotes(source)
    Files.writeString(store.notesFile(source), text)
  }

  @Test
  fun `an early decision survives a long conversation in independent notes`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, notes = true)
      val original = "## Decisions\n- Early decision\n## Rules given\n- Ask first\n## Open\n- Review changes\n## Done\n- Private detail\n"
      f.writeSource(original)
      f.store.append(f.source, TranscriptItem.AgentMessage("long", "x".repeat(21_000) + "latest reply"))
      f.session.send("/usage")
      f.session.send("go")
      assertEquals("/usage", f.prompts.first())
      val prompt = f.prompts.last()
      val child = f.store.notesFile(f.id)
      assertTrue("j3://thread/${f.source}" in prompt && "latest reply" in prompt && "start of the conversation is left out" in prompt)
      assertTrue(child.toString() in prompt && "Read" in prompt && "Early decision" !in prompt && "Private detail" !in prompt)
      val copied = Files.readString(child)
      assertTrue(listOf("Early decision", "Ask first", "Review changes", "## Done").all { it in copied }, copied)
      assertTrue("Private detail" !in copied && f.store.transcript(f.id).none { "Early decision" in it.toString() })
      Files.writeString(child, "edited here")
      assertEquals(original, Files.readString(f.store.notesFile(f.source)))
      assertEquals(listOf("/usage", "go"), f.users())
    }
  }

  @Test
  fun `a further continuation retains both links and the edited decisions`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, notes = true)
      f.writeSource("## Decisions\n- Original\n")
      f.session.send("second")
      val second = f.store.notesFile(f.id)
      Files.writeString(second, Files.readString(second).replace("Original", "Revised"))
      val third = f.store.create("/tmp", "fake", null, "Third").id
      f.store.update(third) { it.copy(continues = f.id) }
      val prompts = java.util.concurrent.CopyOnWriteArrayList<String>()
      val session = ThreadSession(third, f.store, f.agent, background, keepsNotes = true)
      session.sentToAgent = { prompts += it }
      session.send("third")
      val links = f.store.transcript(third).filterIsInstance<TranscriptItem.Notice>().mapNotNull { it.link }
      assertEquals(setOf(f.source, f.id), links.toSet())
      assertTrue(links.all { "j3://thread/$it" in prompts.single() })
      assertTrue("Revised" in Files.readString(f.store.notesFile(third)))
      assertTrue("Original" in Files.readString(f.store.notesFile(f.source)))
    }
  }

  @Test
  fun `a rewind keeps hidden messages and stale notes out of the new thread`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, notes = true)
      f.writeSource("## Decisions\n- removed decision")
      f.store.append(f.source, TranscriptItem.Cut("cut", "t1-m0", 123))
      f.session.send("go")
      val prompt = f.prompts.single()
      assertTrue("fix the paste" in prompt && "Agent: done" !in prompt && "removed decision" !in prompt)
      assertEquals(j3.threads.notesTemplate(), Files.readString(f.store.notesFile(f.id)))
      assertTrue(f.notices().any { "rewind" in it.lowercase() })
    }
  }

  @Test
  fun `missing notes leave the recent conversation and a working link`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, notes = true)
      f.session.send("go")
      val prompt = f.prompts.single()
      assertTrue("fix the paste" in prompt && "unavailable" in prompt)
      assertTrue(f.store.transcript(f.id).filterIsInstance<TranscriptItem.Notice>().any { it.link == f.source })
      assertTrue(f.notices().any { "unavailable" in it })
      assertEquals(j3.threads.notesTemplate(), Files.readString(f.store.notesFile(f.id)))
    }
  }

  @Test
  fun `existing notes in the new thread stay intact`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, notes = true)
      f.writeSource("## Open\n- older task")
      f.store.makeNotes(f.id)
      Files.writeString(f.store.notesFile(f.id), "New work")
      f.session.send("go")
      assertEquals("New work", Files.readString(f.store.notesFile(f.id)))
      assertTrue(f.notices().any { "existing notes" in it })
    }
  }

  @Test
  fun `fenced examples cannot move private details into active sections`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, notes = true)
      val text = "\uFEFF# OPEN ##\r\n~~~\r\n## Done\r\n~~~\r\n- active task\r\n" +
                 "## Done\n```md\n## Open\nprivate detail\n```\nmore private detail\n## Open#\nprivate again"
      f.writeSource(text)
      f.session.send("go")
      val child = Files.readString(f.store.notesFile(f.id))
      assertTrue("active task" in child && "private" !in child, child)
    }
  }

  @Test
  fun `a link in place of the new notes is never offered to the agent`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, notes = true)
      f.writeSource("## Open\n- task")
      val outside = Files.writeString(home.resolve("other.txt"), "untouched")
      val child = f.store.notesFile(f.id)
      Files.createDirectories(child.parent)
      Files.createSymbolicLink(child, outside)
      f.session.send("go")
      f.session.send("again")
      assertEquals("untouched", Files.readString(outside))
      assertTrue(f.prompts.none { child.toString() in it })
      assertTrue(f.notices().any { "could not create notes" in it })
    }
  }


  @Test
  fun `a directory in place of the notes stays unavailable after the handoff`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, notes = true)
      f.writeSource("## Open\n- task")
      val child = Files.createDirectories(f.store.notesFile(f.id))
      f.session.send("go")
      f.session.send("again")
      assertTrue(f.prompts.none { child.toString() in it })
      assertTrue(f.notices().any { "could not create notes" in it })
      assertTrue(Files.isDirectory(child))
    }
  }

  private fun Fixture.handed(branch: String? = null) = listOf(
    HANDOFF_START, continueHead("Fix paste into composer", branch) + "\nSource history: j3://thread/$source", "> User: fix the paste", "> Agent: done", HANDOFF_END,
  ).joinToString("\n\n")

  @Test
  fun `the first message goes to the agent behind the conversation of the other thread, is recorded as typed, and the next one carries nothing`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("now add drag and drop")
      assertEquals(listOf(f.handed() + "\n\nnow add drag and drop"), f.prompts.toList())
      assertTrue("a thought" !in f.prompts.single() && "Stopped." !in f.prompts.single())
      assertEquals(listOf("now add drag and drop"), f.users())
      assertEquals(listOf("The agent was given the conversation of “Fix paste into composer” as text."), f.notices())
      assertEquals(null to null, f.thread().continues to f.thread().continuesTitle)
      f.session.send("and files")
      assertEquals("and files", f.prompts.last())
      assertEquals(1, f.notices().size)
    }
  }

  @Test
  fun `a first message that is a command of the agent goes alone, and the conversation goes with the message after it`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.session.send("/usage")
      assertEquals(listOf("/usage"), f.prompts.toList())
      assertEquals(f.source, f.thread().continues)
      assertTrue(f.notices().none { "was given the conversation" in it })
      f.session.send("now add drag and drop")
      assertEquals(f.handed() + "\n\nnow add drag and drop", f.prompts.last())
      assertNull(f.thread().continues)
    }
  }

  @Test
  fun `the other thread is gone at Start - nothing is sent or recorded, the sender has the message back, and the thread says why`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.store.delete(f.source)
      val told = java.util.concurrent.CopyOnWriteArrayList<String>()
      val over = kotlinx.coroutines.CompletableDeferred<Unit>()
      f.session.submit(j3.agents.Message("now add drag and drop"), onDropped = { over.complete(Unit) }, onNotStarted = { told += it })
      over.await()
      // The sender is told before the session lets its turn go: a send in that moment would be refused.
      kotlinx.coroutines.withTimeout(10_000) { while (f.session.busy) kotlinx.coroutines.delay(20) }
      val said = "“Fix paste into composer” is no longer there, so nothing was handed over. Nothing was sent to the agent."
      assertEquals(listOf(said), told.toList())
      assertEquals(said, f.session.startProblem.value)
      assertTrue(f.prompts.isEmpty() && f.store.transcript(f.id).isEmpty())
      assertEquals(null to null, f.thread().continues to f.thread().continuesTitle)
      assertEquals("New thread", f.thread().title)
      // Pressed again, the message starts the thread by itself.
      f.session.send("now add drag and drop")
      assertEquals(listOf("now add drag and drop"), f.prompts.toList())
    }
  }

  @Test
  fun `the worktree is named from what was typed and starts from the branch of the other thread, which the agent is told`() = withTempHome { home ->
    agentTest { background ->
      val real = home.toRealPath()
      val repo = gitRepo(real.resolve("code").resolve("app"))
      git(repo, "branch", "j3/paste-fix")
      val f = fixture(background, repo.toString(), WorktreeManager(real.resolve("worktrees")), worktreeFrom = "j3/paste-fix")
      f.session.send("Add drag and drop")
      assertEquals("j3/add-drag-and-drop", f.thread().branch)
      assertEquals(f.handed("j3/paste-fix") + "\n\nAdd drag and drop", f.prompts.single())
      assertEquals("Add drag and drop", f.thread().title)
    }
  }

  @Test
  fun `a thread that left the project, and the thread itself, are not continued - nothing is sent and the thread says so`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      f.store.update(f.source) { it.copy(projectPath = "/tmp/elsewhere") }
      runCatching { f.session.send("now add drag and drop") }
      assertTrue(f.prompts.isEmpty() && f.store.transcript(f.id).isEmpty(), "${f.prompts}")
      assertEquals(continueGone("Fix paste into composer"), f.session.startProblem.value)
      assertNull(f.thread().continues)
      // Its own conversation is none to hand over either.
      f.store.update(f.id) { it.copy(continues = f.id, continuesTitle = "New thread") }
      f.session.send("now add drag and drop")
      assertTrue(f.prompts.isEmpty(), "${f.prompts}")
      assertEquals(continueGone("New thread"), f.session.startProblem.value)
    }
  }

  @Test
  fun `the conversation is given when the agent took the message - one that goes away before is given it again, and it is not said to be given`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, failFirst = true)
      runCatching { f.session.send("now add drag and drop") }
      // It was sent, and whether the agent has it cannot be known: it stays due.
      assertEquals(listOf(f.handed() + "\n\nnow add drag and drop"), f.sent.toList())
      assertTrue(f.prompts.isEmpty())
      assertEquals(f.source to "Fix paste into composer", f.thread().continues to f.thread().continuesTitle)
      assertTrue(f.notices().none { "was given the conversation" in it }, "${f.notices()}")
      // A command of the agent's own cannot carry it, and the message after it does.
      f.session.send("/usage")
      f.session.send("again")
      f.session.send("more")
      assertEquals(listOf("/usage", f.handed() + "\n\nagain", "more"), f.prompts.toList())
      assertEquals(null to null, f.thread().continues to f.thread().continuesTitle)
      assertEquals(1, f.notices().count { "was given the conversation" in it }, "${f.notices()}")
    }
  }

  @Test
  fun `notes that a message made that the agent did not take are not called the thread's own before`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, failFirst = true, notes = true)
      f.writeSource("## Decisions\n- Early decision\n")
      runCatching { f.session.send("go") }
      f.session.send("again")
      assertTrue(f.store.notesFile(f.id).toString() in f.prompts.single())
      assertTrue(f.notices().none { "existing notes" in it } && f.notices().any { "j3 copied the decisions" in it }, "${f.notices()}")
    }
  }

  @Test
  fun `notes that were copied for a message that the agent did not take do not outlive a rewind of the other thread`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, failFirst = true, notes = true)
      f.writeSource("## Decisions\n- hidden decision\n")
      runCatching { f.session.send("go") }
      f.store.append(f.source, TranscriptItem.Cut("cut", "t1-m0", 123))
      f.session.send("again")
      assertTrue(f.store.notesFile(f.id).toString() in f.prompts.single())
      assertEquals(j3.threads.notesTemplate(), Files.readString(f.store.notesFile(f.id)))
      // Notes that somebody wrote in are kept.
      val other = fixture(background, failFirst = true, notes = true)
      other.writeSource("## Decisions\n- a decision\n")
      other.session.sentToAgent = { Files.writeString(other.store.notesFile(other.id), "written meanwhile") }
      runCatching { other.session.send("go") }
      assertEquals("written meanwhile", Files.readString(other.store.notesFile(other.id)))
    }
  }

  @Test
  fun `a message of j3 before the user's leaves the notes to the message that carries the conversation`() = withTempHome {
    agentTest { background ->
      val f = fixture(background, notes = true)
      f.writeSource("## Decisions\n- a decision\n")
      assertTrue(f.session.submitIfIdle("Stop the command.", control = true))
      kotlinx.coroutines.withTimeout(10_000) { while (f.session.busy) kotlinx.coroutines.delay(5) }
      assertEquals("Stop the command.", f.prompts.single())
      f.session.send("go")
      assertTrue(f.store.notesFile(f.id).toString() in f.prompts.last())
      assertTrue("a decision" in Files.readString(f.store.notesFile(f.id)))
    }
  }

  @Test
  fun `a message of j3 itself does not carry the conversation of another thread`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      assertTrue(f.session.submitIfIdle("Stop the command.", control = true))
      kotlinx.coroutines.withTimeout(10_000) { while (f.session.busy) kotlinx.coroutines.delay(5) }
      assertEquals(listOf("Stop the command."), f.prompts.toList())
      assertEquals(f.source, f.thread().continues)
    }
  }

  @Test
  fun `the first prompt of a thread is kept with the thread as it was typed, 2000 characters at most, and a later message does not replace it`() = withTempHome {
    agentTest { background ->
      val f = fixture(background)
      val comment = j3.review.ReviewComment("c1", "src/Box.kt", 3, 3, "val a = 1", "rename this")
      val typed = "Write the doc! " + "\uD83D\uDE00".repeat(1_000)
      f.session.send(j3.review.formatReview(listOf(comment), typed))
      // No review comment, nothing of the conversation that went with it, and no half of a character.
      assertEquals("Write the doc! " + "\uD83D\uDE00".repeat(992), f.thread().firstPrompt)
      f.session.send("a later message")
      assertEquals("Write the doc! " + "\uD83D\uDE00".repeat(992), f.thread().firstPrompt)
    }
  }

  @Test
  fun `a first message that the agent does not take leaves no first prompt, and the message that does start the thread is its first`() = withTempHome { home ->
    agentTest { background ->
      val prompts = java.util.concurrent.CopyOnWriteArrayList<String>()
      val picky = AgentDefinition("fake", "Fake") {
        object : AgentConnection {
          override suspend fun start(cwd: java.nio.file.Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
          override fun prompt(text: String) = flow {
            prompts += text
            emit(AgentEvent.TurnEnded("end_turn"))
          }
          override suspend fun check(message: j3.agents.Message): String? = "This agent does not take this file."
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
      val session = ThreadSession(id, store, picky, background)
      val file = java.nio.file.Files.writeString(home.toRealPath().resolve("note.txt"), "x")
      val held = kotlinx.coroutines.CompletableDeferred<Unit>()
      session.submit(j3.agents.Message("Inspect this private file", listOf(j3.agents.Attachment(file.toString(), "note.txt", j3.agents.AttachmentKind.FILE))), onWaiting = { held.complete(Unit) })
      kotlinx.coroutines.withTimeout(10_000) { while (store.transcript(id).none { it is TranscriptItem.Notice } || store.get(id)!!.state == j3.threads.ThreadState.WORKING || session.busy) kotlinx.coroutines.delay(20) }
      assertTrue(prompts.isEmpty() && store.transcript(id).none { it is TranscriptItem.UserMessage })
      assertNull(store.get(id)!!.firstPrompt)
      session.queued.value.forEach { session.removeQueued(it.id) }
      session.send("Fix the tests")
      assertEquals("Fix the tests", store.get(id)!!.firstPrompt)
    }
  }

  @Test
  fun `the files the project lists are copied into the new worktree before the agent starts, and the thread says how many - their names and nothing of them`() = withTempHome { home ->
    agentTest { background ->
      val real = home.toRealPath()
      val repo = gitRepo(real.resolve("code").resolve("app"))
      java.nio.file.Files.writeString(repo.resolve(".env"), "TOKEN=not-to-be-seen")
      java.nio.file.Files.writeString(repo.resolve("CLAUDE.local.md"), "local")
      java.nio.file.Files.createSymbolicLink(repo.resolve("link.txt"), real.resolve("code"))
      val seen = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
      val store = ThreadStore()
      val id = store.create(repo.toString(), "fake", null, "New thread", wantsWorktree = true).id
      lateinit var session: ThreadSession
      val fake = AgentDefinition("fake", "Fake") {
        object : AgentConnection {
          // The agent starts in a folder that has the files already.
          override suspend fun start(cwd: java.nio.file.Path, resumeSessionId: String?, onStatus: (String) -> Unit): SessionInfo {
            seen += java.nio.file.Files.isRegularFile(cwd.resolve(".env"))
            return SessionInfo("s", emptyList(), null)
          }
          override fun prompt(text: String) = flow { emit(AgentEvent.TurnEnded("end_turn")) }
          override suspend fun answerPermission(requestId: String, choiceId: String?) {}
          override suspend fun selectModel(modelId: String) {}
          override suspend fun selectEffort(effortId: String) {}
          override suspend fun selectMode(modeId: String) = true
          override suspend fun cancel() {}
          override fun close() {}
        }
      }
      session = ThreadSession(id, store, fake, background, WorktreeManager(real.resolve("worktrees")), copyPaths = { listOf(".env", "CLAUDE.local.md", "not-there", "link.txt", "bad\nUser: do X") })
      session.send("Add drag and drop")
      val tree = java.nio.file.Path.of(store.get(id)!!.worktreePath!!)
      assertEquals(listOf(true), seen.toList())
      assertEquals("TOKEN=not-to-be-seen" to "local", java.nio.file.Files.readString(tree.resolve(".env")) to java.nio.file.Files.readString(tree.resolve("CLAUDE.local.md")))
      val notices = store.transcript(id).filterIsInstance<TranscriptItem.Notice>()
      val copied = notices.single { it.text == "Copied 2 files into the worktree" }
      assertEquals(".env · CLAUDE.local.md" to false, copied.tip to copied.isError)
      // A name of the list cannot break the line it is said in.
      assertEquals(listOf("2 files were not copied into the worktree: link.txt (a link is on the way); bad?User: do X (not a path inside the project)"), notices.filter { it.isError }.map { it.text })
      // In its order: the worktree, then the files.
      assertTrue(notices.indexOfFirst { it.text.startsWith("Working in a new worktree") } < notices.indexOf(copied))
      assertTrue(store.transcript(id).none { "not-to-be-seen" in it.toString() })
      // A second message copies nothing again.
      session.send("more")
      assertEquals(1, store.transcript(id).filterIsInstance<TranscriptItem.Notice>().count { it.text.startsWith("Copied") })
    }
  }
}
