package j3.ui.panel

import j3.actions.ProjectActions
import j3.actions.ProjectScript
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.worktrees.WorktreeStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ThreadPanelStateTest {
  private fun thread(worktree: String? = null, wants: Boolean = false, branch: String? = null) =
    J3Thread("id", "Add share links", "/x/postplan", "replay", null, ThreadState.IDLE, null, 0, 0,
             wantsWorktree = wants, worktreePath = worktree, branch = branch)

  @Test
  fun `no thread gives no panel`() {
    assertNull(threadPanelState(null, null, null))
  }

  @Test
  fun `a thread in the project folder`() {
    val state = threadPanelState(thread(), ProjectActions(emptyList(), null), null)!!
    assertEquals("Add share links", state.title)
    assertEquals("Project folder", state.folderLabel)
    assertEquals("/x/postplan", state.folder)
    assertNull(state.branch)
    assertNull(state.worktreeNote)
  }

  @Test
  fun `a thread that will get a worktree says so`() {
    val state = threadPanelState(thread(wants = true), null, null)!!
    assertEquals("Project folder", state.folderLabel)
    assertEquals("A worktree will be created with the first message.", state.worktreeNote)
  }

  @Test
  fun `a thread in a worktree shows it and what is unsaved`() {
    val t = thread("/w/postplan/add-share-links", wants = true, branch = "j3/add-share-links")
    val state = threadPanelState(t, null, WorktreeStatus(true, 1, 2))!!
    assertEquals("Worktree", state.folderLabel)
    assertEquals("/w/postplan/add-share-links", state.folder)
    assertEquals("j3/add-share-links", state.branch)
    assertEquals("1 uncommitted file · 2 commits not saved elsewhere", state.worktreeNote)
    assertEquals("3 uncommitted files", threadPanelState(t, null, WorktreeStatus(true, 3, 0))!!.worktreeNote)
    assertEquals("1 commit not saved elsewhere", threadPanelState(t, null, WorktreeStatus(true, 0, 1))!!.worktreeNote)
  }

  @Test
  fun `a clean worktree says nothing is unsaved`() {
    val state = threadPanelState(thread("/w/a", branch = "j3/a"), null, WorktreeStatus(true, 0, 0))!!
    assertEquals("Nothing unsaved.", state.worktreeNote)
  }

  @Test
  fun `a worktree whose folder is gone says so`() {
    val state = threadPanelState(thread("/w/a", branch = "j3/a"), null, WorktreeStatus(false, 0, 0))!!
    assertEquals("The worktree folder is gone.", state.worktreeNote)
  }

  @Test
  fun `a worktree whose status is not known yet shows no note`() {
    assertNull(threadPanelState(thread("/w/a", branch = "j3/a"), null, null)!!.worktreeNote)
  }

  @Test
  fun `scripts and problem come from the actions`() {
    val scripts = listOf(ProjectScript("Setup", "npm i", true), ProjectScript("Test", "npm test"))
    assertEquals(scripts, threadPanelState(thread(), ProjectActions(scripts, null), null)!!.scripts)
    val broken = threadPanelState(thread(), ProjectActions(emptyList(), "j3.json could not be read: it is not valid JSON."), null)!!
    assertEquals("j3.json could not be read: it is not valid JSON.", broken.problem)
    assertEquals(emptyList<ProjectScript>(), broken.scripts)
  }
}
