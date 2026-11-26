package j3.sessions

import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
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
  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val repo: Path, val home: Path) {
    fun thread() = store.get(id)!!
    fun answer() = (store.transcript(id).last { it is TranscriptItem.AgentMessage } as TranscriptItem.AgentMessage).text
    fun notices() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>()
  }

  private fun fixture(
    background: CoroutineScope, home: Path, wantsWorktree: Boolean, repository: Boolean = true,
    mode: PermissionMode? = null, setup: List<String> = emptyList(),
  ): Fixture {
    val real = home.toRealPath()
    val project = real.resolve("src").resolve("postplan")
    if (repository) gitRepo(project) else Files.createDirectories(project)
    val store = ThreadStore()
    val id = store.create(project.toString(), "replay", null, "New thread", wantsWorktree).id
    if (mode != null) store.update(id) { it.copy(permissionMode = mode) }
    val session = ThreadSession(id, store, AgentDefinitions.replay, background, WorktreeManager(real.resolve("worktrees")), setupScripts = { setup })
    return Fixture(store, id, session, project, real)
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
      assertEquals("Run `make test`?", open.title)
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
      val f = fixture(background, home, wantsWorktree = true, setup = listOf("touch setup-ran", "echo second"))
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
      val f = fixture(background, home, wantsWorktree = true, setup = listOf("echo boom; exit 2", "touch after-failure"))
      f.session.send("pwd")
      val failure = f.notices()[1]
      assertEquals("Setup: echo boom; exit 2 — failed.\nboom", failure.text)
      assertTrue(failure.isError)
      // A later script still gets its chance: one broken step should not hide the state of the rest.
      assertTrue(Path.of(f.thread().worktreePath!!, "after-failure").exists())
      assertEquals(f.thread().worktreePath, f.answer())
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
}
