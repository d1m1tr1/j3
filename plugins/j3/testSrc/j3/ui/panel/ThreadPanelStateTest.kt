package j3.ui.panel

import j3.actions.ProjectActions
import j3.actions.ProjectScript
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.worktrees.WorktreeStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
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
  fun `the panel says the project, the turns and plan mode, for the bars of the window`() {
    val state = threadPanelState(thread(worktree = "/x/wt", branch = "j3/a"), null, null, turns = 2)!!
    assertEquals("postplan", state.project)
    assertEquals(2, state.turns)
    assertEquals(false, state.planning)
    assertTrue(state.worktree)
    assertTrue(threadPanelState(thread().copy(permissionMode = j3.permissions.PermissionMode.PLAN), null, null)!!.planning)
    assertEquals(0, threadPanelState(thread(), null, null)!!.turns)
    assertEquals("main", threadPanelState(thread(), null, null, headBranch = "main")!!.headBranch)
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

  private fun change(path: String, added: Int, removed: Int) = j3.changes.FileChange(path, j3.changes.ChangeKind.MODIFIED, added, removed, false, true)

  @Test
  fun `changes are summarised with totals and file count`() {
    val three = j3.changes.ThreadChanges(listOf(change("a", 38, 4), change("b", 11, 0), change("c", 12, 0)), null)
    val state = threadPanelState(thread(), null, null, three)!!
    assertEquals("+61 −4 · 3 files", state.changesSummary)
    assertEquals(3, state.changes.size)
    assertEquals(false, state.changesProblem)
    assertEquals("+1 −0 · 1 file", threadPanelState(thread(), null, null, j3.changes.ThreadChanges(listOf(change("a", 1, 0)), null))!!.changesSummary)
  }

  @Test
  fun `no changes says so`() {
    assertEquals("No changes yet", threadPanelState(thread(), null, null, j3.changes.ThreadChanges(emptyList(), null))!!.changesSummary)
  }

  @Test
  fun `a problem with the changes is shown in place of the summary`() {
    val state = threadPanelState(thread(), null, null, j3.changes.ThreadChanges(emptyList(), "The commit this thread started from (01234567) is no longer in the repository."))!!
    assertEquals("The commit this thread started from (01234567) is no longer in the repository.", state.changesSummary)
    assertEquals(true, state.changesProblem)
  }

  @Test
  fun `changes not read yet show nothing`() {
    val state = threadPanelState(thread(), null, null)!!
    assertEquals("", state.changesSummary)
    assertEquals(emptyList<j3.changes.FileChange>(), state.changes)
  }

  @Test
  fun `a scratch thread shows its folder and nothing about git`() = j3.withTempHome { home ->
    val folder = home.resolve("scratch/2026-11-26-abc").toString()
    val t = J3Thread("id", "Disk check", folder, "replay", null, ThreadState.IDLE, null, 0, 0)
    val state = threadPanelState(t, null, null, null)!!
    assertEquals("Scratch folder", state.folderLabel)
    assertEquals(folder, state.folder)
    assertEquals(true, state.scratch)
    assertEquals("", state.changesSummary)
    assertNull(state.worktreeNote)
    assertEquals(false, threadPanelState(thread(), null, null)!!.scratch)
  }

  @Test
  fun `a thread in j3's own folder is marked so, and one in a scratch folder or a project is not`() = j3.withTempHome { home ->
    val own = J3Thread("id", "Own", home.resolve("workspace").toString(), "replay", null, ThreadState.IDLE, null, 0, 0)
    java.nio.file.Files.createDirectories(home.resolve("workspace"))
    assertEquals(true, threadPanelState(own, null, null)!!.ownFolder)
    val scratch = home.resolve("scratch/2026-11-26-abc")
    java.nio.file.Files.createDirectories(scratch)
    assertEquals(false, threadPanelState(own.copy(projectPath = scratch.toString()), null, null)!!.ownFolder)
    assertEquals(false, threadPanelState(thread(), null, null)!!.ownFolder)
  }

  @Test
  fun `usage lines and the agent's usage command are part of the panel`() {
    val t = thread().copy(agentId = "claude", usage = j3.usage.ThreadUsage(24_300, 200_000))
    val state = threadPanelState(t, null, null)!!
    // The context is a bar with its numbers beside it; the lines are the rest.
    assertEquals(emptyList<String>(), state.usage)
    assertEquals(j3.ui.chat.ContextMeter(12, j3.ui.chat.MeterLevel.NORMAL, "24k of 200k tokens"), state.context)
    val full = threadPanelState(t.copy(usage = j3.usage.ThreadUsage(24_300, 200_000, cost = 0.42, currency = "USD")), null, null)!!
    // The cost keeps a line of its own: beside the bar it would be the first thing a narrow panel cuts off.
    assertEquals(listOf("Cost of this session: $0.42"), full.usage)
    assertEquals("24k of 200k tokens", full.context!!.tokens)
    assertEquals("12% · 24k of 200k tokens", j3.ui.chat.barText(full.context!!))
    // A session with a cost and no context reading yet still says what it cost.
    assertEquals(listOf("Cost of this session: $0.42"), threadPanelState(t.copy(usage = j3.usage.ThreadUsage(0, 0, cost = 0.42)), null, null)!!.usage)
    assertEquals(null, threadPanelState(thread(), null, null)!!.context)
    assertEquals("/usage", state.usageCommand)
    assertEquals(emptyList<String>(), threadPanelState(thread(), null, null)!!.usage)
  }

  @Test
  fun `scripts and problem come from the actions`() {
    val scripts = listOf(ProjectScript("Setup", "npm i", true), ProjectScript("Test", "npm test"))
    assertEquals(scripts, threadPanelState(thread(), ProjectActions(scripts, null), null)!!.scripts)
    val broken = threadPanelState(thread(), ProjectActions(emptyList(), "j3.json could not be read: it is not valid JSON."), null)!!
    assertEquals("j3.json could not be read: it is not valid JSON.", broken.problem)
    assertEquals(emptyList<ProjectScript>(), broken.scripts)
  }

  @Test
  fun `a path under the home folder is shown with a tilde, and a long one keeps its end`() {
    assertEquals("~/.j3/worktrees/postplan/x", shortPath("/Users/me/.j3/worktrees/postplan/x", "/Users/me"))
    assertEquals("/opt/repo", shortPath("/opt/repo", "/Users/me"))
    assertEquals("/Users/meow/repo", shortPath("/Users/meow/repo", "/Users/me"))
    assertEquals("~", shortPath("/Users/me", "/Users/me"))
    val long = shortPath("/Users/me/" + "a/".repeat(40) + "end", "/Users/me", max = 30)
    assertEquals(30, long.length)
    assertTrue(long.startsWith("…") && long.endsWith("/end"), long)
  }

  @Test
  fun `the changes heading keeps the totals, and a cut-off list says so apart from them`() {
    assertEquals("+61 −4" to null, changesHeading("+61 −4 · 3 files"))
    assertEquals("+900 −20" to "37 more not shown", changesHeading("+900 −20 · 200 files · 37 more not shown"))
    assertEquals("" to null, changesHeading("No changes yet"))
    assertEquals("" to null, changesHeading(""))
  }

  @Test
  fun `a changed file is named with the folder it is in`() {
    assertEquals("index.ts" to "src", changeName("src/index.ts"))
    assertEquals("index.ts" to "test/unit", changeName("test/unit/index.ts"))
    assertEquals("README.md" to "", changeName("README.md"))
  }

  @Test
  fun `the thread's agent, start and turns are told in words`() {
    val zone = java.time.ZoneId.of("UTC")
    val now = java.time.ZonedDateTime.of(2026, 11, 27, 15, 0, 0, 0, zone).toInstant().toEpochMilli()
    fun at(day: Int, hour: Int, minute: Int) = java.time.ZonedDateTime.of(2026, 11, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()
    assertEquals("today 13:40 · 6 turns", startedText(at(27, 13, 40), now, 6, zone))
    assertEquals("today 09:05 · 1 turn", startedText(at(27, 9, 5), now, 1, zone))
    assertEquals("yesterday 23:59", startedText(at(26, 23, 59), now, 0, zone))
    assertEquals("20 Nov 08:00 · 12 turns", startedText(at(20, 8, 0), now, 12, zone))
    val started = thread().copy(agentId = "replay", modelId = "opus", effortId = "high", createdAt = at(27, 13, 40))
    val state = threadPanelState(started, null, null, turns = 6, nowSeconds = now / 1000, zone = zone)!!
    assertEquals("Replay · opus · high", state.agent)
    assertEquals("today 13:40 · 6 turns", state.started)
    // An agent j3 no longer knows is named by its id; a thread with no model picked names none.
    assertEquals("gone-agent", threadPanelState(thread().copy(agentId = "gone-agent"), null, null)!!.agent)
  }

  @Test
  fun `both scopes of the changes are kept for the Changes tab, and none for a thread with no project`() {
    val since = j3.changes.ThreadChanges(listOf(change("a", 1, 0)), null, base = "abc")
    val uncommitted = j3.changes.ThreadChanges(emptyList(), null, base = "def")
    val state = threadPanelState(thread(), null, null, since, uncommitted = uncommitted)!!
    assertEquals(since, state.sinceStart)
    assertEquals(uncommitted, state.uncommitted)
  }

  @Test
  fun `the branch state is kept for a thread of a project, and not for one with none`() {
    val state = threadPanelState(thread("/w/a", branch = "j3/a"), null, null, branchState = j3.git.BranchState(2, 0, "main"))!!
    assertEquals(j3.git.BranchState(2, 0, "main"), state.branchState)
    assertNull(threadPanelState(thread(), null, null)!!.branchState)
  }

  @Test
  fun `Details names the quick actions, and says nothing of them when there is none`() {
    assertEquals("dev-app, test", quickActionsFact(listOf(ProjectScript("dev-app", "a"), ProjectScript("test", "b", runOnWorktreeCreate = true))))
    assertEquals(null, quickActionsFact(emptyList()))
  }
  @Test
  fun `the state has the base of the branch scope, its list, and the commit of the folder as seven characters`() {
    val list = j3.changes.ThreadChanges(emptyList(), null, base = "608e29d0aa", ahead = 3)
    val state = threadPanelState(thread("/w/a", branch = "j3/a"), null, null, branchBase = "main", branchScope = list, head = "74145a5f0c2e4b6d8a9c74145a5f0c2e4b6d8a9c")!!
    assertEquals("main", state.branchBase)
    assertEquals(list, state.branchScope)
    assertEquals("74145a5", state.head)
    // With no base there is no list of a branch scope, whatever was read before the base went.
    assertNull(threadPanelState(thread("/w/a", branch = "j3/a"), null, null, branchScope = list)!!.branchScope)
    val none = threadPanelState(thread(), null, null)!!
    assertEquals(listOf(null, null, null), listOf(none.branchBase, none.branchScope, none.head))
  }
}
