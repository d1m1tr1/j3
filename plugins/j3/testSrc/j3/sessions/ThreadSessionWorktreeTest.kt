package j3.sessions

import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import j3.worktrees.SetupApprovals
import j3.worktrees.WorktreeManager
import j3.worktrees.git
import j3.worktrees.gitRepo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists

class ThreadSessionWorktreeTest {
  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val repo: Path, val home: Path, val changed: List<String> = emptyList()) {
    fun thread() = store.get(id)!!
    fun answer() = (store.transcript(id).last { it is TranscriptItem.AgentMessage } as TranscriptItem.AgentMessage).text
    fun notices() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>()
  }

  private fun fixture(
    background: CoroutineScope, home: Path, wantsWorktree: Boolean, repository: Boolean = true,
    mode: PermissionMode? = null, setup: List<String> = emptyList(),
    needs: Map<String, j3.actions.SetupNeed> = emptyMap(), holders: j3.actions.ResourceHolders = j3.actions.ResourceHolders(),
    setupRead: ((String) -> j3.actions.SetupRead)? = null, runner: j3.worktrees.SetupRunner? = null,
  ): Fixture {
    val real = home.toRealPath()
    val project = real.resolve("src").resolve("postplan")
    if (repository) gitRepo(project) else Files.createDirectories(project)
    val store = ThreadStore()
    val id = store.create(project.toString(), "replay", null, "New thread", wantsWorktree).id
    if (mode != null) store.update(id) { it.copy(permissionMode = mode) }
    val changed = java.util.concurrent.CopyOnWriteArrayList<String>()
    val session = ThreadSession(id, store, AgentDefinitions.replay, background, WorktreeManager(real.resolve("worktrees")), filesChanged = { changed += it }, setup = setupRead ?: { j3.actions.SetupRead(setup, needs) },
                                setupApprovals = SetupApprovals(real.resolve("approved-setup.json")), holders = holders, setupRunner = runner ?: j3.worktrees.SetupRunner(runDir = { j3.J3Paths.run() }))
    return Fixture(store, id, session, project, real, changed)
  }

  @Test
  fun `the first message creates the worktree and the agent works in it`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true)
      f.session.send("pwd")
      val expected = f.home.resolve("worktrees/postplan/pwd").toString()
      assertEquals(expected, f.thread().worktreePath)
      assertEquals(expected, f.thread().workDir)
      assertEquals("j3/pwd", f.thread().branch)
      assertEquals(git(f.repo, "rev-parse", "HEAD"), f.thread().baseCommit)
      assertEquals(expected, f.answer())
      assertEquals(listOf("Working in a new worktree on branch j3/pwd."), f.notices().map { it.text })
      assertEquals("j3/pwd", git(Path.of(expected), "branch", "--show-current"))
    }
  }

  @Test
  fun `a setup command that needs what another thread holds waits, and the first turn does not start before it ran`() = withTempHome { home ->
    agentTest { background ->
      val holders = j3.actions.ResourceHolders()
      val f = fixture(background, home, wantsWorktree = true, mode = PermissionMode.FULL_ACCESS, setup = listOf("touch setup-ran", "touch odd-ran"), holders = holders,
                      needs = mapOf("touch setup-ran" to j3.actions.SetupNeed("Setup", listOf("dev-app"), null), "touch odd-ran" to j3.actions.SetupNeed("Odd", listOf("nobody"), "Odd needs \"nobody\", which \"resources\" does not declare. The command does not run.")))
      val owner = f.repo.toRealPath().toString()
      holders.ask(owner, "other", "dev", listOf("dev-app"), {}, {})
      val turn = launch { f.session.send("pwd") }
      kotlinx.coroutines.withTimeoutOrNull(5_000) { while (holders.view(f.id).waits.isEmpty()) delay(10) }
      delay(300)
      // The thread waits, and says so by its line: nothing ran in the new folder, and the agent was not asked.
      assertEquals(listOf(j3.actions.WaitRow("dev-app", "other", "dev", 0, "Setup (new worktree)", owner)), holders.view(f.id).waits.map { it.copy(sinceMs = 0) })
      val worktree = Path.of(f.thread().worktreePath!!)
      assertFalse(worktree.resolve("setup-ran").exists())
      assertTrue(f.store.transcript(f.id).none { it is TranscriptItem.AgentMessage })
      holders.ended(owner, "other", "dev")
      turn.join()
      assertTrue(worktree.resolve("setup-ran").exists())
      assertEquals(worktree.toString(), f.answer())
      // A command that needs a name nobody declared does not run, and the thread says why.
      assertFalse(worktree.resolve("odd-ran").exists())
      assertEquals(listOf("Setup: touch setup-ran — done.", "Odd needs \"nobody\", which \"resources\" does not declare. The command does not run."), f.notices().map { it.text }.drop(1))
      // What the command held is free when it has ended.
      assertTrue(holders.isEmpty())
    }
  }

  @Test
  fun `a new worktree and each setup command in it say that the files of the folder changed`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true, mode = PermissionMode.FULL_ACCESS, setup = listOf("touch made", "false"))
      f.session.send("pwd")
      // The worktree itself, then the command that ran and the one that failed.
      assertEquals(List(3) { f.thread().worktreePath }, f.changed.toList())
    }
  }

  @Test
  fun `a setup command does not run in a folder that was put in the place of the worktree while it waited`() = withTempHome { home ->
    agentTest { background ->
      val holders = j3.actions.ResourceHolders()
      val f = fixture(background, home, wantsWorktree = true, mode = PermissionMode.FULL_ACCESS, setup = listOf("touch setup-ran", "touch plain-ran"), holders = holders,
                      needs = mapOf("touch setup-ran" to j3.actions.SetupNeed("Setup", listOf("dev-app"), null)))
      val owner = f.repo.toRealPath().toString()
      holders.ask(owner, "other", "dev", listOf("dev-app"), {}, {})
      val turn = launch { f.session.send("pwd") }
      kotlinx.coroutines.withTimeoutOrNull(5_000) { while (holders.view(f.id).waits.isEmpty()) delay(10) }
      val worktree = Path.of(f.thread().worktreePath!!)
      val moved = worktree.resolveSibling("moved-away")
      Files.move(worktree, moved)
      Files.createDirectory(worktree)
      holders.ended(owner, "other", "dev")
      turn.join()
      // Neither the command that waited nor the one after it ran: not in the new folder, and not in the old one.
      for (folder in listOf(worktree, moved)) for (name in listOf("setup-ran", "plain-ran")) assertFalse(folder.resolve(name).exists(), "$folder/$name")
      assertEquals(listOf("Setup: touch setup-ran — not run: the worktree folder was replaced", "Setup: touch plain-ran — not run: the worktree folder was replaced"),
                   f.notices().filter { it.text.startsWith("Setup") }.map { it.text })
      assertTrue(f.notices().filter { it.text.startsWith("Setup") }.all { it.isError })
      assertTrue(holders.isEmpty())
      // No command is left in the folder of commands.
      val run = j3.J3Paths.run()
      assertTrue(!Files.isDirectory(run) || Files.list(run).use { it.count() } == 0L)
    }
  }

  @Test
  fun `the setup commands and what they need are one reading of the file, made before the user is asked, and that is what runs`() = withTempHome { home ->
    agentTest { background ->
      val holders = j3.actions.ResourceHolders()
      val reads = java.util.concurrent.atomic.AtomicInteger()
      // The file as it was when the user was asked, and as somebody wrote it afterwards: another command, and no need.
      val asked = j3.actions.SetupRead(listOf("touch asked-ran"), mapOf("touch asked-ran" to j3.actions.SetupNeed("Setup", listOf("dev-app"), null)))
      val later = j3.actions.SetupRead(listOf("touch later-ran"))
      val f = fixture(background, home, wantsWorktree = true, holders = holders, setupRead = { if (reads.incrementAndGet() == 1) asked else later })
      val owner = f.repo.toRealPath().toString()
      holders.ask(owner, "other", "dev", listOf("dev-app"), {}, {})
      val turn = launch { f.session.send("pwd") }
      val ask = f.awaitOpenPermission()
      assertEquals("Run this repository's setup scripts in the new worktree?\n`touch asked-ran`", ask.title)
      f.session.answer(ask.key, ask.choices.first { it.allows }.id)
      // The command the user said yes to still needs what it needed then: it waits.
      kotlinx.coroutines.withTimeoutOrNull(5_000) { while (holders.view(f.id).waits.isEmpty() && turn.isActive) delay(10) }
      assertEquals(listOf("dev-app"), holders.view(f.id).waits.map { it.name })
      val worktree = Path.of(f.thread().worktreePath!!)
      assertFalse(worktree.resolve("asked-ran").exists())
      holders.ended(owner, "other", "dev")
      turn.join()
      assertTrue(worktree.resolve("asked-ran").exists())
      assertFalse(worktree.resolve("later-ran").exists())
      assertEquals(1, reads.get())
    }
  }

  @Test
  fun `a file of setup commands that cannot be read runs nothing, and the thread says so`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true, mode = PermissionMode.FULL_ACCESS, setupRead = { throw java.io.IOException("no") })
      f.session.send("pwd")
      assertEquals(listOf("The setup commands of this repository could not be read, so none was run."), f.notices().map { it.text }.drop(1))
      assertEquals(f.thread().worktreePath, f.answer())
    }
  }

  @Test
  fun `a setup command that was stopped and is not seen to end keeps what it holds, and the turn of its thread goes on`() = withTempHome { home ->
    agentTest { background ->
      val holders = j3.actions.ResourceHolders()
      val told = java.util.concurrent.atomic.AtomicReference<Process?>()
      val stubborn = j3.worktrees.SetupRunner(runDir = { j3.J3Paths.run() }, killWaitMs = 200, kill = { told.set(it) })
      val f = fixture(background, home, wantsWorktree = true, mode = PermissionMode.FULL_ACCESS, setup = listOf("sleep 30"), holders = holders, runner = stubborn,
                      needs = mapOf("sleep 30" to j3.actions.SetupNeed("Setup", listOf("dev-app"), null)))
      val owner = f.repo.toRealPath().toString()
      val turn = launch { f.session.send("pwd") }
      kotlinx.coroutines.withTimeoutOrNull(5_000) { while (holders.view(f.id).holds.isEmpty()) delay(10) }
      var served = 0
      holders.ask(owner, "other", "dev", listOf("dev-app"), { served++ })
      // `Stop Setup`, pressed in the thread that holds: the command is told to stop, and does not.
      holders.stop(owner, f.id, "Setup (new worktree)")
      turn.join()
      try {
        // The turn of the thread went on: the agent answered.
        assertEquals(f.thread().worktreePath, f.answer())
        // Nobody was given what the command holds, and who waits reads the title of the thread, not its id.
        assertEquals(0, served)
        assertEquals(j3.actions.HoldState.RELEASING, holders.stateOf(owner, "dev-app"))
        val wait = holders.view("other").waits.single()
        assertTrue(wait.stopping)
        // The thread is called after its first message by then.
        assertEquals("pwd", wait.holderTitle)
        // The worktree, and the end of the run: the process can still write.
        assertEquals(2, f.changed.size)
      }
      finally {
        told.get()?.let { process -> process.descendants().forEach { it.destroyForcibly() }; process.destroyForcibly() }
      }
      // The process is gone: now the waiter is served.
      kotlinx.coroutines.withTimeout(10_000) { while (served == 0) delay(20) }
      assertEquals(j3.actions.HoldState.HELD, holders.stateOf(owner, "dev-app"))
      // What it wrote until then is there now: whoever lists the folder is told once more.
      kotlinx.coroutines.withTimeoutOrNull(5_000) { while (f.changed.size < 3) delay(20) }
      assertEquals(3, f.changed.size)
    }
  }

  @Test
  fun `a setup run that fails while its process lives gives nothing on before the process is gone`() = withTempHome { home ->
    agentTest { background ->
      val holders = j3.actions.ResourceHolders()
      val told = java.util.concurrent.atomic.AtomicReference<Process?>()
      // The stop itself fails: the runner ends with an exception, and its process runs on.
      val failing = j3.worktrees.SetupRunner(runDir = { j3.J3Paths.run() }, killWaitMs = 200, kill = { told.set(it); throw IllegalStateException("no") })
      val f = fixture(background, home, wantsWorktree = true, mode = PermissionMode.FULL_ACCESS, setup = listOf("sleep 30"), holders = holders, runner = failing,
                      needs = mapOf("sleep 30" to j3.actions.SetupNeed("Setup", listOf("dev-app"), null)))
      val owner = f.repo.toRealPath().toString()
      val turn = launch { f.session.send("pwd") }
      kotlinx.coroutines.withTimeoutOrNull(5_000) { while (holders.view(f.id).holds.isEmpty()) delay(10) }
      var served = 0
      holders.ask(owner, "other", "dev", listOf("dev-app"), { served++ })
      holders.stop(owner, f.id, "Setup (new worktree)")
      turn.join()
      try {
        assertEquals(0, served)
        assertEquals(j3.actions.HoldState.RELEASING, holders.stateOf(owner, "dev-app"))
        assertEquals(listOf("Setup: sleep 30 — failed."), f.notices().filter { it.text.startsWith("Setup") }.map { it.text.trim() })
        assertEquals(f.thread().worktreePath, f.answer())
      }
      finally {
        told.get()?.let { process -> process.descendants().forEach { it.destroyForcibly() }; process.destroyForcibly() }
      }
      kotlinx.coroutines.withTimeout(10_000) { while (served == 0) delay(20) }
      // The reader of the output ends with the process.
      delay(300)
    }
  }

  @Test
  fun `Cancel on a setup command that waits skips that command and says so, and the turn goes on`() = withTempHome { home ->
    agentTest { background ->
      val holders = j3.actions.ResourceHolders()
      val f = fixture(background, home, wantsWorktree = true, mode = PermissionMode.FULL_ACCESS, setup = listOf("touch setup-ran", "touch second-ran"), holders = holders,
                      needs = mapOf("touch setup-ran" to j3.actions.SetupNeed("Setup", listOf("dev-app"), null)))
      val owner = f.repo.toRealPath().toString()
      holders.ask(owner, "other", "dev", listOf("dev-app"), {}, {})
      val turn = launch { f.session.send("pwd") }
      kotlinx.coroutines.withTimeoutOrNull(5_000) { while (holders.view(f.id).waits.isEmpty()) delay(10) }
      assertEquals(1, holders.view(f.id).waits.size)
      holders.cancel(owner, f.id, "Setup (new worktree)")
      turn.join()
      val worktree = Path.of(f.thread().worktreePath!!)
      assertFalse(worktree.resolve("setup-ran").exists())
      assertTrue(worktree.resolve("second-ran").exists())
      assertEquals(listOf("Setup: touch setup-ran — skipped: it waited for dev-app, and Cancel was pressed.", "Setup: touch second-ran — done."), f.notices().map { it.text }.drop(1))
      assertEquals(worktree.toString(), f.answer())
      // The other thread holds what it held.
      assertEquals(j3.actions.HoldState.HELD, holders.stateOf(owner, "dev-app"))
    }
  }

  @Test
  fun `a second message reuses the worktree`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true)
      f.session.send("pwd")
      val first = f.thread().worktreePath
      f.session.send("pwd")
      assertEquals(first, f.thread().worktreePath)
      assertEquals(1, f.notices().size)
      assertEquals(2, git(f.repo, "worktree", "list").lines().size)
    }
  }

  @Test
  fun `a thread without a worktree works in the project and records its base commit`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = false)
      f.session.send("pwd")
      assertNull(f.thread().worktreePath)
      assertEquals(f.repo.toString(), f.thread().workDir)
      assertEquals(f.repo.toString(), f.answer())
      assertEquals(git(f.repo, "rev-parse", "HEAD"), f.thread().baseCommit)
      assertTrue(f.notices().isEmpty())
    }
  }

  @Test
  fun `the base commit is the one at the first message, not later ones`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = false)
      f.session.send("pwd")
      val base = f.thread().baseCommit
      Files.writeString(f.repo.resolve("later.txt"), "x")
      git(f.repo, "add", "-A")
      git(f.repo, "commit", "-q", "-m", "later")
      f.session.send("pwd")
      assertEquals(base, f.thread().baseCommit)
    }
  }

  @Test
  fun `auto accept edits counts the worktree as the thread's folder`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true, mode = PermissionMode.FULL_ACCESS)
      f.store.update(f.id) { it.copy(permissionMode = PermissionMode.AUTO_ACCEPT_EDITS) }
      val turn = launch { f.session.send("two-asks") }
      // The edit is inside the worktree and goes through by itself; the command still asks.
      var open: TranscriptItem.Permission? = null
      while (open == null) {
        delay(20)
        open = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Permission>().firstOrNull { !it.resolved }
      }
      val first = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Permission>().first()
      assertTrue(first.automatic, "the edit in the worktree should have been approved automatically")
      assertEquals("Run make test", open.title)
      f.session.answer(open.key, "allow")
      turn.join()
    }
  }

  @Test
  fun `a project that is not a repository falls back to the project folder and says so`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true, repository = false)
      f.session.send("pwd")
      assertEquals(f.repo.toString(), f.answer())
      assertNull(f.thread().worktreePath)
      assertFalse(f.thread().wantsWorktree)
      val notice = f.notices().single()
      assertEquals("${f.repo} is not a git repository, so this thread works in the folder itself.", notice.text)
      assertTrue(notice.isError)
    }
  }

  @Test
  fun `setup scripts run in the worktree before the agent and are reported`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true, mode = PermissionMode.FULL_ACCESS, setup = listOf("touch setup-ran", "echo second"))
      f.session.send("pwd")
      assertTrue(Path.of(f.thread().worktreePath!!, "setup-ran").exists())
      assertFalse(f.repo.resolve("setup-ran").exists())
      assertEquals(
        listOf("Working in a new worktree on branch j3/pwd.", "Setup: touch setup-ran — done.", "Setup: echo second — done."),
        f.notices().map { it.text },
      )
      assertTrue(f.store.transcript(f.id).last() is TranscriptItem.AgentMessage)
    }
  }

  @Test
  fun `a failing setup script is reported and the turn still runs`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true, mode = PermissionMode.FULL_ACCESS, setup = listOf("echo boom; exit 2", "touch after-failure"))
      f.session.send("pwd")
      val failure = f.notices()[1]
      assertEquals("Setup: echo boom; exit 2 — failed.\nboom", failure.text)
      assertTrue(failure.isError)
      // A later script still gets its chance: one broken step should not hide the state of the rest.
      assertTrue(Path.of(f.thread().worktreePath!!, "after-failure").exists())
      assertEquals(f.thread().worktreePath, f.answer())
    }
  }

  // --- setup scripts are someone else's commands: they need a yes ---------------------------------------------------

  private suspend fun Fixture.awaitOpenPermission(): TranscriptItem.Permission {
    while (true) {
      store.transcript(id).filterIsInstance<TranscriptItem.Permission>().firstOrNull { !it.resolved }?.let { return it }
      delay(20)
    }
  }

  @Test
  fun `setup scripts are shown and wait for a yes before they run`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true, setup = listOf("touch setup-ran", "echo second"))
      val turn = launch { f.session.send("pwd") }
      val ask = f.awaitOpenPermission()
      assertEquals("Run this repository's setup scripts in the new worktree?\n`touch setup-ran`\n`echo second`", ask.title)
      assertEquals(listOf("Run" to true, "Skip" to false), ask.choices.map { it.label to it.allows })
      assertEquals(j3.threads.ThreadState.WAITING, f.thread().state)
      assertFalse(Path.of(f.thread().worktreePath!!, "setup-ran").exists())
      f.session.answer(ask.key, ask.choices.first { it.allows }.id)
      turn.join()
      assertTrue(Path.of(f.thread().worktreePath!!, "setup-ran").exists())
      assertEquals(f.thread().worktreePath, f.answer())
    }
  }

  @Test
  fun `skipped setup scripts do not run and the turn goes on`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true, setup = listOf("touch setup-ran"))
      val turn = launch { f.session.send("pwd") }
      val ask = f.awaitOpenPermission()
      f.session.answer(ask.key, ask.choices.first { !it.allows }.id)
      turn.join()
      assertFalse(Path.of(f.thread().worktreePath!!, "setup-ran").exists())
      assertTrue(f.notices().any { it.text == "Setup scripts were skipped." })
      assertEquals(f.thread().worktreePath, f.answer())
    }
  }

  @Test
  fun `a yes that could not be kept is said in the thread and the setup scripts still run`() = withTempHome { home ->
    agentTest { background ->
      // A folder in the place of the approvals file: the file cannot be written.
      Files.createDirectories(home.toRealPath().resolve("approved-setup.json"))
      val f = fixture(background, home, wantsWorktree = true, setup = listOf("touch setup-ran"))
      val turn = launch { f.session.send("pwd") }
      val ask = f.awaitOpenPermission()
      f.session.answer(ask.key, ask.choices.first { it.allows }.id)
      turn.join()
      assertTrue(Path.of(f.thread().worktreePath!!, "setup-ran").exists())
      val notice = f.notices().single { "could not be saved" in it.text }
      assertTrue(notice.isError)
      assertTrue(notice.text.endsWith("asked about again next time."), notice.text)
    }
  }

  @Test
  fun `approved setup scripts are not asked about again until they change`() = withTempHome { home ->
    agentTest { background ->
      val real = home.toRealPath()
      val approvals = SetupApprovals(real.resolve("approved-setup.json"))
      val repo = gitRepo(real.resolve("src").resolve("postplan"))
      val store = ThreadStore()
      fun session(setup: List<String>): Pair<String, ThreadSession> {
        val id = store.create(repo.toString(), "replay", null, "New thread", true).id
        return id to ThreadSession(id, store, AgentDefinitions.replay, background, WorktreeManager(real.resolve("worktrees")), setup = { j3.actions.SetupRead(setup) }, setupApprovals = approvals)
      }
      suspend fun openAsk(id: String): TranscriptItem.Permission? {
        repeat(40) {
          store.transcript(id).filterIsInstance<TranscriptItem.Permission>().firstOrNull { !it.resolved }?.let { return it }
          if (store.transcript(id).any { it is TranscriptItem.AgentMessage }) return null
          delay(25)
        }
        return null
      }
      val (first, firstSession) = session(listOf("touch one"))
      val t1 = launch { firstSession.send("pwd") }
      firstSession.answer(openAsk(first)!!.key, "run")
      t1.join()
      val (second, secondSession) = session(listOf("touch one"))
      val t2 = launch { secondSession.send("pwd") }
      assertNull(openAsk(second), "the same scripts for the same repository were approved already")
      t2.join()
      assertTrue(Path.of(store.get(second)!!.worktreePath!!, "one").exists())
      val (third, thirdSession) = session(listOf("touch one", "touch two"))
      val t3 = launch { thirdSession.send("pwd") }
      val again = openAsk(third)
      assertTrue(again != null, "changed scripts must be asked about again")
      thirdSession.answer(again!!.key, "skip")
      t3.join()
    }
  }

  @Test
  fun `stop during setup ends the script and nothing is sent to the agent`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true, mode = PermissionMode.FULL_ACCESS, setup = listOf("sleep 30"))
      val started = System.currentTimeMillis()
      val turn = launch { f.session.send("pwd") }
      while (f.thread().worktreePath == null) delay(20)
      delay(200)
      f.session.stop()
      turn.join()
      assertTrue(System.currentTimeMillis() - started < 10_000)
      assertTrue(f.store.transcript(f.id).none { it is TranscriptItem.AgentMessage })
      assertEquals("Stopped.", f.notices().last().text)
      assertEquals(j3.threads.ThreadState.IDLE, f.thread().state)
    }
  }

  @Test
  fun `stop pressed before the setup question appears does not leave the thread waiting on it`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true, setup = listOf("touch setup-ran"))
      val turn = launch { f.session.send("pwd") }
      // As early as possible: the worktree is still being created and the question does not exist yet.
      while (f.thread().state != j3.threads.ThreadState.WORKING) delay(1)
      f.session.stop()
      kotlinx.coroutines.withTimeout(15_000) { turn.join() }
      assertEquals(j3.threads.ThreadState.IDLE, f.thread().state)
      assertTrue(f.store.transcript(f.id).none { it is TranscriptItem.AgentMessage })
      assertTrue(f.store.transcript(f.id).filterIsInstance<TranscriptItem.Permission>().all { it.resolved })
      f.thread().worktreePath?.let { assertFalse(Path.of(it, "setup-ran").exists()) }
    }
  }

  @Test
  fun `a first message whose worktree cannot be made leaves the thread not started - nothing recorded, the sender told why`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true, mode = PermissionMode.FULL_ACCESS)
      // A branch called exactly "j3" makes every "j3/<name>" branch impossible to create.
      git(f.repo, "branch", "j3")
      val before = f.thread()
      val told = java.util.concurrent.CopyOnWriteArrayList<String>()
      val over = kotlinx.coroutines.CompletableDeferred<Unit>()
      f.session.submit(j3.agents.Message("pwd"), onDropped = { over.complete(Unit) }, onNotStarted = { told += it })
      over.await()
      assertTrue(f.store.transcript(f.id).isEmpty(), "nothing is recorded: ${f.store.transcript(f.id)}")
      assertNull(f.thread().worktreePath)
      assertTrue(f.thread().wantsWorktree, "the thread still wants its worktree, so the next press tries again")
      val problem = f.session.startProblem.value
      assertTrue(problem != null && problem.startsWith("The worktree could not be created:") && problem.endsWith("Nothing was sent to the agent."), "$problem")
      assertEquals(listOf(problem), told.toList())
      // The thread is as it was: not started, with the title and the time it had.
      assertEquals(listOf(before.state, before.title, before.turnStartedAt, before.finishedAt, before.outcome), f.thread().let { listOf(it.state, it.title, it.turnStartedAt, it.finishedAt, it.outcome) })
      assertFalse(j3.projects.threadStarted(f.thread()))
      // Once the name is free the same message starts the thread, and what was said is gone.
      git(f.repo, "branch", "-D", "j3")
      f.session.send("pwd")
      assertNull(f.session.startProblem.value)
      assertEquals(listOf("pwd"), f.store.transcript(f.id).filterIsInstance<TranscriptItem.UserMessage>().map { it.text })
      assertEquals("j3/pwd", f.thread().branch)
    }
  }

  @Test
  fun `a first message for a worktree does not start in the checkout when git could not be read`() = withTempHome { home ->
    agentTest { background ->
      val real = home.toRealPath()
      val project = gitRepo(real.resolve("src").resolve("postplan"))
      val store = ThreadStore()
      val id = store.create(project.toString(), "replay", null, "New thread", true).id
      val manager = WorktreeManager(real.resolve("worktrees"))
      // git does not answer: nobody knows whether the folder is a repository.
      manager.beforeGit = { _, _ -> j3.git.GitRun(false, ByteArray(0), "", exit = null) }
      val session = ThreadSession(id, store, AgentDefinitions.replay, background, manager, setupApprovals = SetupApprovals(real.resolve("approved-setup.json")))
      val over = kotlinx.coroutines.CompletableDeferred<Unit>()
      session.submit(j3.agents.Message("pwd"), onDropped = { over.complete(Unit) })
      over.await()
      assertTrue(store.transcript(id).isEmpty(), "${store.transcript(id)}")
      assertTrue(store.get(id)!!.wantsWorktree)
      assertEquals("The worktree could not be created: git could not be read in $project. Nothing was sent to the agent.", session.startProblem.value)
      // A folder that is no repository, as git says itself, is worked in as before.
      manager.beforeGit = null
    }
  }

  @Test
  fun `a later message whose worktree cannot be made is recorded, with the reason under it`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = false, mode = PermissionMode.FULL_ACCESS)
      f.session.send("pwd")
      // A thread from before, which has a message and asks for a worktree it never got.
      f.store.update(f.id) { it.copy(wantsWorktree = true) }
      git(f.repo, "branch", "j3")
      f.session.send("pwd")
      assertEquals(2, f.store.transcript(f.id).count { it is TranscriptItem.UserMessage })
      val notice = f.notices().single()
      assertTrue(notice.isError && notice.text.startsWith("The worktree could not be created:") && notice.text.endsWith("Nothing was sent to the agent."), notice.text)
      assertNull(f.session.startProblem.value)
      assertEquals(j3.threads.ThreadState.IDLE, f.thread().state)
    }
  }

  @Test
  fun `setup scripts do not run for a thread in the project folder`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = false, setup = listOf("touch setup-ran"))
      f.session.send("pwd")
      assertFalse(f.repo.resolve("setup-ran").exists())
    }
  }

  @Test
  fun `a thread's base branch is where its worktree starts, and an agent picked before the first message is the one that answers`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true)
      git(f.repo, "branch", "release")
      git(f.repo, "commit", "-q", "--allow-empty", "-m", "on main only")
      f.store.update(f.id) { it.copy(baseBranch = "release") }
      f.session.send("pwd")
      assertEquals(git(f.repo, "rev-parse", "release"), f.thread().baseCommit)
      assertEquals(git(f.repo, "rev-parse", "release"), git(Path.of(f.thread().worktreePath!!), "rev-parse", "HEAD"))
      // Once the thread has talked to an agent it keeps that agent.
      assertFalse(f.session.useAgent(AgentDefinitions.claude))
    }
  }

  @Test
  fun `a worktree made where the checkout is records the branch that the checkout is on as the thread's base`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true)
      assertNull(f.thread().baseBranch)
      f.session.send("pwd")
      assertEquals("main", f.thread().baseBranch)
      // The user picked none: the next new thread does not take this one over.
      assertTrue(f.thread().baseRecorded)
      assertEquals(git(f.repo, "rev-parse", "main"), f.thread().baseCommit)
    }
  }

  @Test
  fun `a base that was picked stays the thread's base, and a checkout on no branch records none`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true)
      git(f.repo, "branch", "release")
      git(f.repo, "commit", "-q", "--allow-empty", "-m", "on main only")
      f.store.update(f.id) { it.copy(baseBranch = "release") }
      f.session.send("pwd")
      assertEquals("release", f.thread().baseBranch)
      assertFalse(f.thread().baseRecorded)
      // A checkout that is on no branch: the worktree starts at its commit, and there is no branch to name.
      git(f.repo, "checkout", "-q", "--detach")
      val other = f.store.create(f.repo.toString(), "replay", null, "New thread", true).id
      val session = ThreadSession(other, f.store, AgentDefinitions.replay, background, WorktreeManager(f.home.resolve("worktrees")), setup = { j3.actions.SetupRead() },
                                  setupApprovals = SetupApprovals(f.home.resolve("approved-setup.json")))
      // The same words again: the folder gets a number.
      session.send("pwd")
      assertEquals(git(f.repo, "rev-parse", "HEAD"), f.store.get(other)!!.baseCommit)
      assertNull(f.store.get(other)!!.baseBranch)
    }
  }

  @Test
  fun `an answer to the setup question that comes after Stop is not recorded, and nothing runs`() = withTempHome { home ->
    // Each round makes a repository: on a busy computer all of them do not fit in one time limit.
    repeat(25) { round ->
      agentTest { background ->
        val f = fixture(background, home.resolve("r$round").also { Files.createDirectories(it) }, wantsWorktree = true, setup = listOf("touch setup-ran"))
        val turn = launch { f.session.send("pwd") }
        val ask = f.awaitOpenPermission()
        f.session.stop()
        // At once: the turn may not have taken its question back yet.
        f.session.answer(ask.key, "run")
        turn.join()
        val shown = f.store.transcript(f.id).filterIsInstance<TranscriptItem.Permission>().single()
        assertEquals(listOf(true, null), listOf(shown.resolved, shown.chosenId), "round $round")
        assertFalse(Path.of(f.thread().worktreePath!!, "setup-ran").exists(), "round $round")
        assertFalse(SetupApprovals(f.home.resolve("approved-setup.json")).isApproved(f.repo.toString(), listOf("touch setup-ran")), "round $round")
        assertTrue(f.store.transcript(f.id).none { it is TranscriptItem.AgentMessage }, "round $round")
      }
    }
  }

  @Test
  fun `no agent is started in a worktree folder that is gone, and after the folder was made again from its branch the thread goes on in it`() = withTempHome { home ->
    agentTest { background ->
      val f = fixture(background, home, wantsWorktree = true)
      f.session.send("pwd")
      val folder = Path.of(f.thread().worktreePath!!)
      Files.writeString(folder.resolve("work.txt"), "kept on the branch")
      git(folder, "add", "-A")
      git(folder, "-c", "user.name=j3", "-c", "user.email=j3@example.invalid", "commit", "-q", "-m", "work")
      // Deleted outside j3, as a clean-up of a disk does.
      folder.toFile().deleteRecursively()
      f.session.send("pwd")
      assertEquals("This thread's folder is gone: $folder. Nothing was sent to the agent.", f.notices().last().text)
      assertTrue(f.notices().last().isError)
      assertEquals(1, f.store.transcript(f.id).count { it is TranscriptItem.AgentMessage })
      assertFalse(folder.exists())
      val worktrees = WorktreeManager(f.home.resolve("worktrees"))
      assertTrue(worktrees.branchExists(f.repo.toString(), "j3/pwd"))
      assertFalse(worktrees.branchExists(f.repo.toString(), "j3/none"))
      worktrees.recreate(f.repo.toString(), folder.toString(), "j3/pwd")
      assertEquals("kept on the branch", Files.readString(folder.resolve("work.txt")))
      assertEquals("j3/pwd", git(folder, "branch", "--show-current"))
      f.session.send("pwd")
      assertEquals(folder.toString(), f.answer())
      assertEquals(2, f.store.transcript(f.id).count { it is TranscriptItem.AgentMessage })
    }
  }

  @Test
  fun `a folder is made again only where none is, only from a branch that exists, and a path with a space works`() = withTempHome { home ->
    val real = home.toRealPath()
    val repo = real.resolve("my repo")
    gitRepo(repo)
    val worktrees = WorktreeManager(real.resolve("work trees"))
    val made = worktrees.create(repo.toString(), "Fix the paste")
    val folder = Path.of(made.path)
    // The folder is there: nothing is made, and nothing in it is touched.
    Files.writeString(folder.resolve("mine.txt"), "uncommitted")
    assertEquals("${made.path} is there, so nothing was made.", runCatching { worktrees.recreate(repo.toString(), made.path, made.branch) }.exceptionOrNull()?.message)
    assertEquals("uncommitted", Files.readString(folder.resolve("mine.txt")))
    folder.toFile().deleteRecursively()
    assertEquals("The branch j3/none no longer exists, so the folder cannot be made from it.", runCatching { worktrees.recreate(repo.toString(), made.path, "j3/none") }.exceptionOrNull()?.message)
    assertFalse(folder.exists())
    worktrees.recreate(repo.toString(), made.path, made.branch)
    assertEquals(made.branch, git(folder, "branch", "--show-current"))
  }

  @Test
  fun `making one folder again leaves every other worktree of the repository as it is, also one whose folder cannot be reached now`() = withTempHome { home ->
    val real = home.toRealPath()
    val repo = real.resolve("repo")
    gitRepo(repo)
    val worktrees = WorktreeManager(real.resolve("worktrees"))
    val mine = worktrees.create(repo.toString(), "mine")
    val other = worktrees.create(repo.toString(), "other")
    // The other one has work that is only in its index, and its folder is out of reach, as on a volume that is not mounted.
    Files.writeString(Path.of(other.path).resolve("staged.txt"), "only in the index")
    git(Path.of(other.path), "add", "staged.txt")
    val away = real.resolve("unmounted")
    Files.move(Path.of(other.path), away)
    Path.of(mine.path).toFile().deleteRecursively()
    worktrees.recreate(repo.toString(), mine.path, mine.branch)
    assertEquals(mine.branch, git(Path.of(mine.path), "branch", "--show-current"))
    // Back in reach: git still knows it, with what was staged in it.
    Files.move(away, Path.of(other.path))
    assertTrue(git(repo, "worktree", "list").lines().any { it.startsWith(other.path) })
    assertEquals("A  staged.txt", git(Path.of(other.path), "status", "--porcelain").trimEnd())
  }

  @Test
  fun `a branch that another worktree has checked out is not checked out a second time`() = withTempHome { home ->
    val real = home.toRealPath()
    val repo = real.resolve("repo")
    gitRepo(repo)
    val worktrees = WorktreeManager(real.resolve("worktrees"))
    val mine = worktrees.create(repo.toString(), "mine")
    Path.of(mine.path).toFile().deleteRecursively()
    // Somebody made a worktree of that branch elsewhere meanwhile.
    git(repo, "worktree", "prune")
    val elsewhere = real.resolve("elsewhere")
    git(repo, "worktree", "add", elsewhere.toString(), mine.branch)
    assertEquals("The branch ${mine.branch} is checked out in $elsewhere, so it is not checked out a second time.",
                 runCatching { worktrees.recreate(repo.toString(), mine.path, mine.branch) }.exceptionOrNull()?.message)
    assertFalse(Path.of(mine.path).exists())
  }

  @Test
  fun `a folder that git lists as the worktree of another branch is not made again over that entry`() = withTempHome { home ->
    val real = home.toRealPath()
    val repo = real.resolve("repo")
    gitRepo(repo)
    val worktrees = WorktreeManager(real.resolve("worktrees"))
    val mine = worktrees.create(repo.toString(), "mine")
    Path.of(mine.path).toFile().deleteRecursively()
    git(repo, "worktree", "prune")
    // Somebody used the same place for a worktree of another branch, with work staged in it, and it is out of reach now.
    git(repo, "worktree", "add", "-b", "theirs", mine.path)
    Files.writeString(Path.of(mine.path).resolve("staged.txt"), "theirs")
    git(Path.of(mine.path), "add", "staged.txt")
    val away = real.resolve("away")
    Files.move(Path.of(mine.path), away)
    assertEquals("Git lists ${mine.path} as the worktree of the branch theirs, so nothing was made.",
                 runCatching { worktrees.recreate(repo.toString(), mine.path, mine.branch) }.exceptionOrNull()?.message)
    Files.move(away, Path.of(mine.path))
    assertEquals("A  staged.txt", git(Path.of(mine.path), "status", "--porcelain").trimEnd())
  }

  @Test
  fun `with a line break in the folder of the worktrees a folder is made again, and another branch's entry at the place is still kept`() = withTempHome { home ->
    val real = home.toRealPath()
    val repo = real.resolve("repo")
    gitRepo(repo)
    val worktrees = WorktreeManager(real.resolve("work\ntrees"))
    val mine = worktrees.create(repo.toString(), "mine")
    val other = worktrees.create(repo.toString(), "other")
    Files.writeString(Path.of(other.path).resolve("staged.txt"), "only in the index")
    git(Path.of(other.path), "add", "staged.txt")
    // Git's own stale entry of this folder and this branch is recognised, and the folder is made.
    Path.of(mine.path).toFile().deleteRecursively()
    worktrees.recreate(repo.toString(), mine.path, mine.branch)
    assertEquals(mine.branch, git(Path.of(mine.path), "branch", "--show-current"))
    assertEquals("A  staged.txt", git(Path.of(other.path), "status", "--porcelain").trimEnd())
    // The same place as the worktree of another branch, out of reach: that entry is somebody else's and stays.
    git(repo, "worktree", "remove", "--force", mine.path)
    git(repo, "worktree", "add", "-b", "theirs", mine.path)
    Files.writeString(Path.of(mine.path).resolve("staged.txt"), "theirs")
    git(Path.of(mine.path), "add", "staged.txt")
    val away = real.resolve("away")
    Files.move(Path.of(mine.path), away)
    assertEquals("Git lists ${mine.path} as the worktree of the branch theirs, so nothing was made.",
                 runCatching { worktrees.recreate(repo.toString(), mine.path, mine.branch) }.exceptionOrNull()?.message)
    assertFalse(Path.of(mine.path).exists())
    Files.move(away, Path.of(mine.path))
    assertEquals("A  staged.txt", git(Path.of(mine.path), "status", "--porcelain").trimEnd())
  }

  @Test
  fun `a place git has no entry for is made without overriding anything`() = withTempHome { home ->
    val real = home.toRealPath()
    val repo = real.resolve("repo")
    gitRepo(repo)
    val worktrees = WorktreeManager(real.resolve("worktrees"))
    val mine = worktrees.create(repo.toString(), "mine")
    Path.of(mine.path).toFile().deleteRecursively()
    git(repo, "worktree", "prune")
    val asked = ArrayList<List<String>>()
    worktrees.beforeGit = { _, args -> asked += args; null }
    worktrees.recreate(repo.toString(), mine.path, mine.branch)
    assertEquals(listOf("worktree", "add", mine.path, mine.branch), asked.last())
    // With the stale entry of this branch there, that one entry is overridden.
    Path.of(mine.path).toFile().deleteRecursively()
    worktrees.recreate(repo.toString(), mine.path, mine.branch)
    assertEquals(listOf("worktree", "add", "-f", mine.path, mine.branch), asked.last())
  }

  @Test
  fun `a worktree whose path is not text is not taken for the folder that is gone, and nothing is overridden`() = withTempHome { home ->
    val real = home.toRealPath()
    val repo = real.resolve("repo")
    gitRepo(repo)
    val worktrees = WorktreeManager(real.resolve("worktrees"))
    val mine = worktrees.create(repo.toString(), "mine")
    Path.of(mine.path).toFile().deleteRecursively()
    // Git lists the branch in a folder whose last byte is not UTF-8. Read loosely, its name would be this one.
    val asked = ArrayList<List<String>>()
    val gone = mine.path + "\uFFFD"
    worktrees.beforeGit = { _, args ->
      asked += args
      if (args.take(2) == listOf("worktree", "list")) {
        j3.git.GitRun(true, "worktree ${mine.path}".toByteArray() + byteArrayOf(0xFF.toByte()) + "\u0000HEAD abc\u0000branch refs/heads/${mine.branch}\u0000\u0000".toByteArray(), "")
      }
      else null
    }
    assertEquals("The branch ${mine.branch} is checked out in a folder whose name cannot be read, so it is not checked out a second time.",
                 runCatching { worktrees.recreate(repo.toString(), gone, mine.branch) }.exceptionOrNull()?.message)
    assertTrue(asked.none { it.take(2) == listOf("worktree", "add") })
  }
}
