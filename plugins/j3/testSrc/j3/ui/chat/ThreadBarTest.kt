package j3.ui.chat

import j3.actions.ProjectActions
import j3.actions.ProjectScript
import j3.agents.ToolStatus
import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertAll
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
  fun `a message from another thread starts a turn for each reader that counts turns`() {
    val notes = "/w/notes.md"
    fun call(key: String, kind: String, title: String, status: ToolStatus = ToolStatus.DONE, tool: String? = null, subject: String? = null, paths: List<String> = emptyList(), output: String? = null) =
      TranscriptItem.ToolCall(key, title, kind, status, output, startedAt = 1_000, endedAt = if (status == ToolStatus.DONE) 2_000 else null, paths = paths, exitCode = if (status == ToolStatus.DONE) 0 else null,
                              toolName = tool, subject = subject, answered = if (output != null) true else null, command = title.takeIf { kind == "execute" })
    val other = TranscriptItem.FromThread("t2-u", "other", "Tidy routes", "claude", "Which file?")
    val scripts = listOf(ProjectScript("Test", "make test", kind = j3.actions.CommandKind.TEST))
    val items = listOf(
      user(1), other,
      call("t2-a", "edit", "Write", paths = listOf(notes)), call("t2-b", "edit", "Write", paths = listOf("/w/docs/plan.md")), call("t2-c", "execute", "make test"),
      call("t2-d", "think", "Review", tool = "Agent", subject = "codex:codex-rescue", output = "## Findings\n\n1. one\n"),
      TranscriptItem.AgentMessage("t2-m", "See https://claude.ai/artifact/r1 and shots/a.png"),
    )
    val thread = j3.threads.J3Thread("id", "T", "/x", "claude", null, j3.threads.ThreadState.IDLE, null, 0, 0)
    val facts = j3.artifacts.artifactFacts("id", "T", items, scripts, null, null, { false }, 0, "/w")
    assertAll(
      { assertEquals(2, evidenceRows(items, scripts, 9_000, live = false).single { it.evidence != null }.turn, "the result of a declared command") },
      { assertEquals(2, j3.threads.notesChangedIn(items, notes), "the notes") },
      { assertEquals(listOf(2, 2), j3.threads.documentsOf(items).map { it.turn }, "the documents") },
      { assertEquals(2, j3.sessions.turnOfItem(items, "t2-m"), "a quoted message") },
      { assertEquals(listOf(2), j3.artifacts.artifactPages(items, listOf("claude.ai")).pages.map { it.turn }, "a page") },
      { assertEquals(listOf(2), j3.artifacts.picturesOf(items, "/w").map { it.turn }, "a picture") },
      { assertEquals(listOf(2), facts.checks.map { it.turn }, "a check") },
      { assertEquals("t2-u", j3.artifacts.turnKey(items, 2), "Show in Thread") },
      { assertEquals(1, rewindOffer(thread, items, "t1-u", null, scratch = false)?.laterTurns, "the later turns of a rewind") },
    )
  }

  @Test
  fun `the turn of a message from another thread begins at that message`() {
    val other = TranscriptItem.FromThread("t2-u", "other", "Tidy routes", "claude", "Which file?")
    val open = TranscriptItem.ToolCall("t1-x", "make test", "execute", ToolStatus.RUNNING, startedAt = 1_000)
    val failed = TranscriptItem.ToolCall("t1-y", "npm test", "execute", ToolStatus.FAILED)
    val skill = TranscriptItem.ToolCall("t1-s", "Load skill: my-skill", "other", ToolStatus.DONE, toolName = "Skill", subject = "my-skill")
    val question = TranscriptItem.Question("t1-q", "Which one?", emptyList())
    val steps = TranscriptItem.Plan("t1-p", listOf(j3.agents.PlanEntry("One", false)))
    fun thread(state: j3.threads.ThreadState) = j3.threads.J3Thread("id", "T", "/x", "claude", null, state, null, 0, 0)
    val working = thread(j3.threads.ThreadState.WORKING)
    val ended = TranscriptItem.UserMessage("t1-u", "go", seconds = 3)
    val asking = TranscriptItem.UserMessage("t2-s1", "and this", steer = true, quotes = listOf(j3.sessions.QuoteRef("q1", "asker", "Fix paste", 1, ask = true)))
    val items = listOf(user(1), steps, skill, question, failed, open, other)
    assertAll(
      { assertEquals(null, j3.ui.threadNow(working, items), "a command that an earlier turn left open") },
      { assertEquals(emptyList<String>(), j3.threads.skillsOfTurn(items), "the skills") },
      { assertEquals(null, openQuestion(items, turnRunning = true), "a question that an earlier turn left open") },
      { assertEquals(false, suggestionInput(thread(j3.threads.ThreadState.IDLE), items - open, running = false, requests = 0, uncommitted = null).testsFailed, "the tests of an earlier turn") },
      { assertEquals(null, j3.ui.details.now(working, items, 9_000)?.progress, "the task list of an earlier turn") },
      { assertEquals("first", j3.sessions.answerOfTurn(listOf(user(1), TranscriptItem.AgentMessage("t1-m", "first"), other, TranscriptItem.AgentMessage("t2-m", "second")), 1), "the answer of the turn before") },
      { assertEquals("first", j3.talk.lastAnswer(listOf(ended, TranscriptItem.AgentMessage("t1-m", "first"), other, TranscriptItem.AgentMessage("t2-m", "second")), running = true), "the answer of a review whose turn runs") },
      { assertEquals("second", j3.talk.lastAnswer(listOf(ended, TranscriptItem.AgentMessage("t1-m", "first"), other, TranscriptItem.AgentMessage("t2-m", "second")), running = false), "the answer of a review") },
      { assertEquals("second", j3.talk.lastAnswer(listOf(other, TranscriptItem.AgentMessage("t2-m", "second"), user(3), TranscriptItem.AgentMessage("t3-m", "still")), running = true), "the answer of the turn before the one that runs") },
      { assertEquals(listOf("q1"), j3.sessions.asksOfTurn(listOf(user(1), other, asking), 2).map { it.id }, "a question that went into the turn") },
      { assertEquals(null, j3.talk.answerOffer(j3.talk.Asked("a", "id", sinceTurn = 1), listOf(ended, other, TranscriptItem.AgentMessage("t2-m", "second"), ended.copy(key = "t3-u"), TranscriptItem.AgentMessage("t3-m", "third"))), "the answer of a turn that was not asked for") },
      { assertEquals(j3.changes.TurnSnapshot.None, j3.changes.turnSnapshot(listOf(ended.copy(checkpoint = 4), other), turnRuns = false), "the snapshot of an earlier turn") },
    )
  }

  @Test
  fun `the bar says where the thread works and nothing of the model, the mode or the turn`() {
    val project = placeLine("/Users/me/j3", scratch = false, worktree = false, branch = null, baseBranch = null)
    assertEquals(listOf("j3"), threadBarParts(project))
    val worktree = placeLine("/Users/me/j3", scratch = false, worktree = true, branch = "j3/paste-fix", baseBranch = "main")
    assertEquals(listOf("j3", "worktree j3/paste-fix", "from main"), threadBarParts(worktree))
    assertEquals(emptyList<String>(), threadBarParts(emptyList()))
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
