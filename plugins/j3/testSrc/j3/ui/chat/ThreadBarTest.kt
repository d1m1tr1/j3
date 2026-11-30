package j3.ui.chat

import j3.actions.ProjectActions
import j3.actions.ProjectScript
import j3.agents.ModelChoice
import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ThreadBarTest {
  private fun user(n: Int, steer: Boolean = false) = TranscriptItem.UserMessage("t$n-u", "do it", steer = steer)

  @Test
  fun `the turn is the number of messages that started one, and a steered message starts none`() {
    assertEquals(0, turnOf(emptyList()))
    assertEquals(0, turnOf(listOf(TranscriptItem.Notice("n", "hello", false))))
    assertEquals(2, turnOf(listOf(user(1), TranscriptItem.AgentMessage("t1-a", "ok"), user(2))))
    assertEquals(2, turnOf(listOf(user(1), user(9, steer = true), TranscriptItem.AgentMessage("t1-a", "ok"), user(2))))
  }

  @Test
  fun `the info line says who answers, what it may do and the turn`() {
    val model = ModelChoice("fable", "Fable 5.2")
    val effort = ModelChoice("xhigh", "Xhigh")
    assertEquals(listOf("Claude Code · Fable 5.2 · Xhigh", "Auto", "turn 2"), infoLine("Claude Code", model, effort, "Auto", plan = false, turn = 2))
    // No effort known: it is left out.
    assertEquals(listOf("Claude Code · Fable 5.2", "Supervised", "turn 1"), infoLine("Claude Code", model, null, "Supervised", plan = false, turn = 1))
    // In plan mode the permissions are not said: the plan pill is.
    // In plan mode the permissions are not said: the chip at the right end of the line says `Plan mode · read-only`.
    assertEquals(listOf("Claude Code · Fable 5.2 · Xhigh", "turn 3"), infoLine("Claude Code", model, effort, "Auto", plan = true, turn = 3))
    assertEquals("Plan mode · read-only", PLAN_PILL)
    assertEquals("Plan mode · read-only", PLAN_PILL)
    // Before the first message there is no turn to name.
    assertEquals(listOf("Replay", "Supervised"), infoLine("Replay", null, null, "Supervised", plan = false, turn = 0))
  }

  @Test
  fun `the place is the project, and for a worktree its branch and where it came from`() {
    assertEquals(listOf("j3"), placeLine("/Users/me/j3", scratch = false, worktree = false, branch = null, baseBranch = null))
    assertEquals(listOf("j3", "worktree j3/paste-fix", "from main"), placeLine("/Users/me/j3/", scratch = false, worktree = true, branch = "j3/paste-fix", baseBranch = "main"))
    // The base was where the checkout stood: it has no name to say.
    assertEquals(listOf("j3", "worktree j3/paste-fix"), placeLine("/Users/me/j3", scratch = false, worktree = true, branch = "j3/paste-fix", baseBranch = null))
    // A worktree is still to be made: nothing is said of one.
    assertEquals(listOf("my project"), placeLine("/Users/me/my project", scratch = false, worktree = false, branch = null, baseBranch = "main"))
    assertEquals(listOf("No project"), placeLine("/Users/me/.j3/scratch/abc", scratch = true, worktree = false, branch = null, baseBranch = null))
  }

  @Test
  fun `quick actions are the scripts of the file, none for a thread without a project, and none with no way to add for a file with a problem`() {
    val scripts = listOf(ProjectScript("dev-app", "tools/dev-app.sh"), ProjectScript("test", "./bazel.cmd test", runOnWorktreeCreate = true))
    assertEquals(QuickActions(scripts, canAdd = true), quickActions(ProjectActions(scripts, null), scratch = false))
    assertEquals(QuickActions(emptyList(), canAdd = true), quickActions(ProjectActions(emptyList(), null), scratch = false))
    assertEquals(QuickActions(emptyList(), canAdd = false), quickActions(ProjectActions(scripts, null), scratch = true))
    assertEquals(QuickActions(emptyList(), canAdd = false), quickActions(null, scratch = false))
    assertEquals(QuickActions(emptyList(), canAdd = false), quickActions(ProjectActions(emptyList(), "j3.json could not be read: it is not valid JSON."), scratch = false))
  }

  @Test
  fun `the commands of a worktree thread are the worktree's file, and the project's when only the project has one`() {
    assertEquals("/p", commandsFolder("/p", null, inWorktree = false, inProject = true))
    assertEquals("/p", commandsFolder("/p", null, inWorktree = false, inProject = false))
    assertEquals("/w", commandsFolder("/p", "/w", inWorktree = true, inProject = true))
    assertEquals("/w", commandsFolder("/p", "/w", inWorktree = true, inProject = false))
    assertEquals("/w", commandsFolder("/p", "/w", inWorktree = false, inProject = false))
    // A file that was never committed is in the project's folder only: its buttons are not lost in a worktree.
    assertEquals("/p", commandsFolder("/p", "/w", inWorktree = false, inProject = true))
  }

  @Test
  fun `a thread whose folder is gone says so, and offers to make a worktree again from its branch`() {
    assertEquals(null, goneFolder("/w/x", worktree = true, exists = true, branch = "j3/x", branchExists = true, settled = false))
    assertEquals(GoneFolder("This thread's folder is gone: /w/paste fix", "Recreate from branch j3/paste-fix", null),
                 goneFolder("/w/paste fix", worktree = true, exists = false, branch = "j3/paste-fix", branchExists = true, settled = false))
    // The branch went with it: nothing to make the folder from.
    assertEquals(GoneFolder("This thread's folder is gone: /w/x", null, "The branch j3/x is gone too, so the folder cannot be made again."),
                 goneFolder("/w/x", worktree = true, exists = false, branch = "j3/x", branchExists = false, settled = false))
    assertEquals(GoneFolder("This thread's folder is gone: /w/x", null, "The thread has no branch to make the folder from."),
                 goneFolder("/w/x", worktree = true, exists = false, branch = null, branchExists = false, settled = false))
    // The repository itself is not there: nothing can be said of its branches.
    assertEquals(GoneFolder("This thread's folder is gone: /w/x", null, "The project's repository is not there either, so the folder cannot be made again."),
                 goneFolder("/w/x", worktree = true, exists = false, branch = "j3/x", branchExists = false, settled = false, repository = false))
    // The project's own folder, a folder with no project: j3 did not make it and does not make it again.
    assertEquals(GoneFolder("This thread's folder is gone: /p", null, "j3 did not make this folder, so it cannot make it again."),
                 goneFolder("/p", worktree = false, exists = false, branch = "main", branchExists = true, settled = false))
    // A settled thread is done with its folder.
    assertEquals(null, goneFolder("/w/x", worktree = true, exists = false, branch = "j3/x", branchExists = true, settled = true))
  }
}
