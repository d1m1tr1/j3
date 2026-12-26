package j3.ui.details

import j3.actions.ProjectScript
import j3.agents.PermissionChoice
import j3.agents.PlanEntry
import j3.agents.ToolStatus
import j3.setup.SetupGroup
import j3.setup.SetupGroupView
import j3.setup.SetupRow
import j3.threads.DocState
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import j3.ui.panel.threadPanelState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DetailsStateTest {
  private fun thread(state: ThreadState = ThreadState.IDLE, worktree: String? = null, project: String = "/x/j3") =
    J3Thread("id", "Fix paste into the composer", project, "claude", "Opus", state, null, 0, 0, worktreePath = worktree, branch = worktree?.let { "j3/paste-fix" })

  private val choices = listOf(PermissionChoice("allow", "Allow", true), PermissionChoice("always", "Always allow", true, once = false), PermissionChoice("reject", "Reject", false))

  private fun ids(blocks: List<Block>) = blocks.map { it.id }

  private val working = DetailsFacts(
    title = "Fix paste into the composer", threadId = "id",
    needsYou = NeedsYou("p1", "Run", "./gradlew test", "in the worktree", "2m", "allow", "reject"),
    workspace = Workspace(listOf(FactRow("Project", "j3")), "/w", emptyList()),
    now = Now("turn 3 · 6m", TaskProgress("Task 3 of 7 · Write the failing test", "Task 3 of 7", 36), emptyList(), 0, emptyList(), "Task 3 of 7 · 1 check running"),
    documents = listOf(DocumentRow("Plan", "docs/plan.md", 2, DocState.THERE)),
    setup = Setup("Claude", emptyList(), emptySet(), emptyList(), "3 instructions · 12 skills"),
    usage = UsageFacts(42, "84k", "of 200k", emptyList(), null, "context 84k of 200k"),
    snapshots = Snapshots(listOf(SnapRow(3, "Turn 3", "before “add the test”", "6m")), 0, null, null),
    thread = listOf(FactRow("Agent", "Claude", "· Opus")), started = true,
  )

  @Test
  fun `a working thread has every block, in the order of the board`() {
    val blocks = detailsBlocks(working, DEFAULT_FOLDED)
    assertEquals(listOf(BlockId.NEEDS_YOU, BlockId.WORKSPACE, BlockId.FILES, BlockId.SETUP, BlockId.USAGE, BlockId.SNAPSHOTS, BlockId.THREAD), ids(blocks))
    // Agent setup starts folded, and says what it holds at the right of its head.
    assertEquals(listOf(BlockId.SETUP, BlockId.USAGE, BlockId.SNAPSHOTS, BlockId.THREAD), blocks.filter { it.folded }.map { it.id })
    assertEquals("Claude", blocks.first { it.id == BlockId.SETUP }.summary)
  }

  @Test
  fun `only the block of the window's workspace is called a workspace, a word that names the sets of projects`() {
    for (id in BlockId.entries - BlockId.SPACE) assertFalse(id.title.contains("workspace", ignoreCase = true), id.title)
    assertEquals("Workspace", BlockId.SPACE.title)
    assertEquals("Works in", BlockId.WORKSPACE.title)
  }

  @Test
  fun `a folded block says one line, and the card of a request never folds`() {
    val blocks = detailsBlocks(working, setOf("NEEDS_YOU", "WORKSPACE", "NOW", "USAGE", "SNAPSHOTS", "DOCUMENTS"))
    fun of(id: BlockId) = blocks.first { it.id == id }
    assertFalse(of(BlockId.NEEDS_YOU).folded)
    assertEquals("Task 3 of 7 · 1 check running", detailsBlocks(working.copy(needsYou = null), setOf("NOW")).first().summary)
    assertEquals("context 84k of 200k", of(BlockId.USAGE).summary)
    assertEquals("1", of(BlockId.SNAPSHOTS).summary)
    assertEquals("1", of(BlockId.FILES).summary)
    assertTrue(of(BlockId.WORKSPACE).folded)
    assertFalse(of(BlockId.SETUP).folded)
  }

  @Test
  fun `a thread not started has where it works, the setup and the facts, and says what comes later`() {
    val quiet = quietFacts(working.copy(needsYou = null, now = null, documents = emptyList(), usage = null, snapshots = null, started = false))
    assertEquals(listOf(BlockId.WORKSPACE, BlockId.SETUP, BlockId.THREAD), ids(detailsBlocks(quiet, DEFAULT_FOLDED)))
    assertEquals(QUIET_FOOTER, quiet.footer)
    // A started thread says nothing at the foot.
    assertNull(quietFacts(working).footer)
  }

  @Test
  fun `no thread in front shows the project, and with no project one row for each`() {
    val project = ProjectFacts("j3", "/x/j3", "~/x/j3", "2 working", "· 5 done", emptyList(), listOf(CommandRow("dev", "make dev", null)), canEdit = true)
    val none = DetailsFacts(title = "j3 · 3 repositories", project = project, footer = NONE_FOOTER)
    assertEquals(listOf(BlockId.PROJECT, BlockId.COMMANDS), ids(detailsBlocks(none, emptySet())))
    // A project with no commands that can be given some keeps the block, for its Edit.
    assertEquals(listOf(BlockId.PROJECT, BlockId.COMMANDS), ids(detailsBlocks(none.copy(project = project.copy(commands = emptyList())), emptySet())))
    assertEquals(listOf(BlockId.PROJECT), ids(detailsBlocks(none.copy(project = project.copy(commands = emptyList(), canEdit = false)), emptySet())))
    val all = DetailsFacts(title = "2 projects", projects = listOf(ProjectRow("/x/a", "a", 1, "1 working", ""), ProjectRow("/x/b", "b", 2, "none yet", "")))
    assertEquals(listOf(BlockId.PROJECTS), ids(detailsBlocks(all, emptySet())))
    assertEquals(emptyList<BlockId>(), ids(detailsBlocks(DetailsFacts(title = ""), emptySet())))
  }

  @Test
  fun `a scratch thread has no branch row and no snapshots`() {
    j3.withTempHome {
      val scratch = java.nio.file.Files.createDirectories(j3.J3Paths.scratch().resolve("2026-01-01-s1")).toString()
      val state = threadPanelState(thread(project = scratch), null, null)!!
      assertTrue(state.scratch)
      val space = workspace(state, home = "/home/u", commands = emptyList())
      assertEquals(listOf("Project", "Place", "Folder"), space.rows.map { it.name })
      assertEquals("No project", space.rows[0].value)
      assertEquals("Scratch folder", space.rows[1].value)
      assertFalse(space.canSetUp)
      assertNull(snapshots(state.snapshots, emptyMap(), worktree = false))
    }
  }

  @Test
  fun `Codex on 4451f1179c - a thread in j3's own folder has no Folder row in Details`() {
    val own = threadPanelState(thread(), null, null)!!.copy(scratch = true, ownFolder = true)
    assertFalse(workspace(own, "/home/u", emptyList()).rows.any { it.name == "Folder" })
    assertTrue(workspace(threadPanelState(thread(), null, null)!!, "/home/u", emptyList()).rows.any { it.name == "Folder" })
  }

  @Test
  fun `the workspace of a worktree says the project, the place, the branch and the folder`() {
    val state = threadPanelState(thread(worktree = "/home/u/.j3/worktrees/j3/paste-fix").copy(baseBranch = "main"), null, null,
                                 branchState = j3.git.BranchState(2, 0, "main"), headBranch = null)!!
    val rows = workspace(state, home = "/home/u", commands = emptyList()).rows
    assertEquals(listOf("Project", "Place", "Branch", "Folder"), rows.map { it.name })
    assertEquals(FactRow("Place", "Worktree", "of j3"), rows[1])
    assertEquals(FactRow("Branch", "j3/paste-fix", "from main · 2 ahead", style = FactStyle.MONO), rows[2])
    assertEquals("~/.j3/worktrees/j3/paste-fix", rows[3].value)
    // In the checkout itself: the branch the folder is on stands with the place, and there is no row Branch.
    val here = workspace(threadPanelState(thread(), null, null, headBranch = "main")!!, "/home/u", emptyList()).rows
    assertEquals(listOf(FactRow("Place", "This checkout", "· main")), here.filter { it.name == "Place" })
    assertEquals(listOf("Project", "Place", "Folder"), here.map { it.name })
    // Behind is said only when there is something behind.
    val behind = threadPanelState(thread(worktree = "/w").copy(baseBranch = "main"), null, null, branchState = j3.git.BranchState(0, 3, "main"))!!
    assertEquals("from main · 3 behind", workspace(behind, "/home/u", emptyList()).rows[2].dim)
  }

  @Test
  fun `a project command is a row with its state, and no command says how to make one`() {
    val scripts = listOf(ProjectScript("dev", "npm run dev"), ProjectScript("test", "./gradlew test"))
    assertEquals(listOf(CommandRow("dev", "npm run dev", 7), CommandRow("test", "./gradlew test", null)), commandRows(scripts, mapOf("dev" to 7)))
    val none = workspace(threadPanelState(thread(), j3.actions.ProjectActions(emptyList(), null), null)!!, "/h", emptyList())
    assertEquals(NO_COMMANDS, none.commandsNote)
    assertTrue(none.canSetUp)
    val with = workspace(threadPanelState(thread(), j3.actions.ProjectActions(scripts, null), null)!!, "/h", commandRows(scripts, emptyMap()))
    assertNull(with.commandsNote)
  }

  private fun ask(kind: String = "execute", title: String = "./gradlew test", mismatch: Boolean = false, resolved: Boolean = false) = listOf(
    TranscriptItem.UserMessage("t1-u", "go"),
    TranscriptItem.ToolCall("t1-c1", title, kind, ToolStatus.PENDING, startedAt = 1_000, paths = if (kind == "edit") listOf("/w/src/A.kt") else emptyList(), command = title.takeIf { kind == "execute" }),
    // As Claude's adapter asks: the title of a command's call is the command, which it also hands its tool.
    TranscriptItem.Permission(
      "t1-p1", "t1-c1", title, choices, kind = kind, kindMismatch = mismatch, resolved = resolved, chosenId = if (resolved) "allow" else null,
      command = title.takeIf { kind == "execute" },
    ),
  )

  @Test
  fun `a request to run a command names the command the agent handed its tool once, after its verb`() {
    val waiting = thread(ThreadState.WAITING, worktree = "/w")
    fun with(command: String?) = ask(title = "Run echo hello").map {
      when (it) {
        is TranscriptItem.Permission -> it.copy(command = j3.permissions.rules.keptCommand(command))
        is TranscriptItem.ToolCall -> it.copy(command = command)
        else -> it
      }
    }
    // The call is called "Run echo hello" and runs `echo hello`: the card says `Run` and the command, not the title as the command.
    assertEquals(Triple("Run", "echo hello", "allow"), needsYou(waiting, with("echo hello"), 1_000)!!.let { Triple(it.lead, it.code, it.allowId) })
    // No command named: the words of the request as they are, once, and answered here when they are whole.
    assertEquals(Triple("Run echo hello", null, "allow"), needsYou(waiting, with(null), 1_000)!!.let { Triple(it.lead, it.code, it.allowId) })
    // A command that j3 did not keep: the title does not stand in for it, and the request is answered in the thread.
    assertEquals(Triple("Run echo hello", null, null), needsYou(waiting, with(""), 1_000)!!.let { Triple(it.lead, it.code, it.allowId) })
    // A named command that the card cannot show whole is answered in the thread.
    assertNull(needsYou(waiting, with("make test\nrm -rf build"), 1_000)!!.allowId)
    // A command with a secret in it is kept with the secret taken out: what is shown is not what runs, so it is answered in the thread.
    for (secret in listOf("TOKEN=abc123 echo hello", "curl https://user:pw@example.com/x?key=1")) {
      val card = needsYou(waiting, with(secret), 1_000)!!
      assertNull(card.allowId, secret)
      assertNull(card.denyId, secret)
    }
    // A command the request names and its call does not: what ran cannot be held against what is kept, and it is answered in the thread.
    val unannounced = with("echo hello").map { if (it is TranscriptItem.ToolCall) it.copy(command = null) else it }
    assertNull(needsYou(waiting, unannounced, 1_000)!!.allowId)
  }

  @Test
  fun `a request that says another thing than was announced has no answer in Details`() {
    val waiting = thread(ThreadState.WAITING, worktree = "/w")
    val items = ask(title = "pwd").map { if (it is TranscriptItem.Permission) it.copy(title = "rm -rf build") else it }
    val card = needsYou(waiting, items, 1_000)!!
    assertEquals("A request that does not match what the agent announced", card.lead)
    // Neither text is offered for an answer here: both are read in the thread.
    assertNull(card.code)
    assertNull(card.allowId)
    assertNull(card.denyId)
    // A request with no words of its own is about its tool call, and is answered here.
    val untitled = ask(title = "pwd").map { if (it is TranscriptItem.Permission) it.copy(title = j3.agents.PERMISSION_UNTITLED) else it }
    assertEquals("pwd" to "allow", needsYou(waiting, untitled, 1_000)!!.let { it.code to it.allowId })
  }

  @Test
  fun `a request with a character that is not drawn shows it by its number and has no answer in Details`() {
    val waiting = thread(ThreadState.WAITING, worktree = "/w")
    for ((title, shown) in listOf("rm -rf bu\u00ADild" to "rm -rf bu⟨U+00AD⟩ild", "echo a\u200Bb" to "echo a⟨U+200B⟩b", "cat x\u202Etxt" to "cat x⟨U+202E⟩txt", "ls\u00A0-la" to "ls⟨U+00A0⟩-la")) {
      val card = needsYou(waiting, ask(title = title), 1_000)!!
      assertEquals(shown, card.code, title)
      assertNull(card.allowId, title)
      assertNull(card.denyId, title)
    }
    val file = ask(kind = "edit", title = "Edit A").map { if (it is TranscriptItem.ToolCall) it.copy(paths = listOf("/w/src/A\u00ADB.kt")) else it }
    val card = needsYou(waiting, file, 1_000)!!
    assertEquals("src/A⟨U+00AD⟩B.kt" to null, card.code to card.allowId)
  }

  @Test
  fun `a file request shows the words of the request with the file, and is answered here only when both are drawn whole`() {
    val waiting = thread(ThreadState.WAITING, worktree = "/w")
    val card = needsYou(waiting, ask(kind = "edit", title = "Replace every account with an administrator"), 1_000)!!
    assertEquals(Triple("Replace every account with an administrator", "src/A.kt", "allow"), Triple(card.lead, card.code, card.allowId))
    // Words too long for the card, or of several lines: read and answered in the thread.
    assertNull(needsYou(waiting, ask(kind = "edit", title = "Edit " + "x".repeat(300)), 1_000)!!.allowId)
    assertNull(needsYou(waiting, ask(kind = "edit", title = "Edit A\nand delete B"), 1_000)!!.allowId)
  }

  @Test
  fun `a tab before a command, and a choice with a character that is not drawn, leave no answer in Details`() {
    val waiting = thread(ThreadState.WAITING, worktree = "/w")
    val tabbed = ask(title = "\tpwd").map { if (it is TranscriptItem.Permission) it.copy(title = j3.agents.PERMISSION_UNTITLED) else it }
    assertNull(needsYou(waiting, tabbed, 1_000)!!.allowId)
    val odd = ask().map { if (it is TranscriptItem.Permission) it.copy(choices = it.choices + j3.agents.PermissionChoice("odd", "Always\u200B allow", allows = true, once = false)) else it }
    assertNull(needsYou(waiting, odd, 1_000)!!.allowId)
  }

  @Test
  fun `the card names the revision of the request it was made from`() {
    val waiting = thread(ThreadState.WAITING, worktree = "/w")
    val items = ask().map { if (it is TranscriptItem.Permission) it.copy(revision = 3) else it }
    assertEquals(3, needsYou(waiting, items, 1_000)!!.revision)
    assertEquals(0, needsYou(waiting, ask(), 1_000)!!.revision)
  }

  @Test
  fun `the card of a request names the command and offers the one-time allow and the refusal`() {
    val waiting = thread(ThreadState.WAITING, worktree = "/w").copy(waitingOn = "t1-p1")
    val card = needsYou(waiting, ask(), nowMs = 121_000)!!
    assertEquals(NeedsYou("t1-p1", "Run", "./gradlew test", "in the worktree", "2m", "allow", "reject"), card)
    assertEquals("in the project folder", needsYou(thread(ThreadState.WAITING), ask(), 1_000)!!.tail)
    // An edit names its one file, from the thread's folder.
    assertEquals("Edit src/A.kt" to "src/A.kt", needsYou(waiting, ask(kind = "edit", title = "Edit src/A.kt"), 1_000)!!.let { it.lead to it.code })
  }

  @Test
  fun `a request that must be read in the thread has no answer in Details`() {
    val waiting = thread(ThreadState.WAITING)
    // What the agent asks for is not what it announced.
    val odd = needsYou(waiting, ask(mismatch = true), 1_000)!!
    assertNull(odd.allowId)
    assertNull(odd.denyId)
    // A plan is read before it is answered.
    val plan = needsYou(waiting, ask(kind = "switch_mode"), 1_000)!!
    assertNull(plan.allowId)
    // A question has its own panel.
    val question = needsYou(waiting.copy(question = true), listOf(TranscriptItem.Question("q1", "Which database?\nPick one.", emptyList())), 1_000)!!
    assertEquals("Which database?", question.lead)
    assertNull(question.allowId)
    // Two requests at once: each is answered where it stands.
    val two = ask() + listOf(TranscriptItem.ToolCall("t1-c2", "make lint", "execute", ToolStatus.PENDING), TranscriptItem.Permission("t1-p2", "t1-c2", "Run?", choices, kind = "execute"))
    assertNull(needsYou(waiting, two, 1_000)!!.allowId)
    assertEquals("2 requests wait", needsYou(waiting, two, 1_000)!!.lead)
  }

  @Test
  fun `a request the card cannot show whole is answered in the thread, where it can be read`() {
    val waiting = thread(ThreadState.WAITING, worktree = "/w")
    // A command of two lines, one too long for the card, and a file whose path is cut.
    for (items in listOf(ask(title = "make test\nrm -rf build"), ask(title = "echo " + "x".repeat(300)), ask(kind = "edit").map { if (it is TranscriptItem.ToolCall) it.copy(paths = listOf("/w/" + "d/".repeat(200) + "A.kt")) else it })) {
      val card = needsYou(waiting, items, 1_000)!!
      assertNull(card.allowId, card.toString())
      assertNull(card.denyId, card.toString())
    }
    // An edit that names no file, or several, says so and is answered in the thread.
    val several = ask(kind = "edit").map { if (it is TranscriptItem.ToolCall) it.copy(paths = listOf("/w/a.kt", "/w/b.kt")) else it }
    assertEquals("Edit 2 files" to null, needsYou(waiting, several, 1_000)!!.let { it.lead to it.allowId })
  }

  @Test
  fun `no card for a thread that does not wait, and none once the request is answered`() {
    assertNull(needsYou(thread(ThreadState.WORKING), ask(), 1_000))
    assertNull(needsYou(thread(ThreadState.WAITING), ask(resolved = true), 1_000))
    // A request a turn left behind: the thread does not wait, the card is not drawn.
    assertNull(needsYou(thread(ThreadState.IDLE), ask(), 1_000))
  }

  @Test
  fun `the task list is one line and a bar`() {
    fun entries(done: Int, all: Int) = (1..all).map { PlanEntry("Step $it", it <= done) }
    assertEquals(TaskProgress("Task 3 of 7 · Step 3", "Task 3 of 7", 36), taskProgress(entries(2, 7)))
    assertEquals(TaskProgress("7 of 7 tasks done", "7 of 7 done", 100), taskProgress(entries(7, 7)))
    assertEquals(TaskProgress("Task 1 of 1 · Step 1", "Task 1 of 1", 50), taskProgress(entries(0, 1)))
    assertNull(taskProgress(emptyList()))
    // Markdown in a step is said plainly, and a long one is cut.
    val long = taskProgress(listOf(PlanEntry("**Write** the `failing` test " + "x".repeat(200), false)))!!
    assertTrue(long.line.startsWith("Task 1 of 1 · Write the failing test"))
    assertTrue(long.line.length <= 120, long.line)
  }

  private fun call(key: String, kind: String?, status: ToolStatus, started: Long? = null, ended: Long? = null, output: String? = null, answered: Boolean? = null, title: String = "the paste handler") =
    TranscriptItem.ToolCall(key, title, "other", status, output = output, startedAt = started, endedAt = ended, toolName = "Agent", subject = kind, answered = answered)

  @Test
  fun `subagents and checks are rows, the running ones first`() {
    val findings = "## Findings\n\n1. one\n2. two\n3. three\n"
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "plan it"),
      call("t1-a", "superpowers:code-reviewer", ToolStatus.DONE, 0, 240_000, "fine", true),
      TranscriptItem.UserMessage("t2-u", "write the plan"),
      call("t2-a", "codex:codex-rescue", ToolStatus.DONE, 0, 60_000, findings, true),
      TranscriptItem.UserMessage("t3-u", "add the test"),
      call("t3-a", "codex:codex-rescue", ToolStatus.RUNNING, 380_000),
      call("t3-b", null, ToolStatus.FAILED, 0, 9_000),
    )
    val rows = agentRows(items, nowMs = 500_000, live = true)
    assertEquals(listOf("t3-a", "t3-b", "t2-a", "t1-a"), rows.map { it.key })
    assertEquals(AgentRow("t3-a", "Codex check", "the paste handler", "2m", Tone.RUNNING, null, check = true), rows[0])
    assertEquals(Triple("the paste handler", "failed", Tone.FAILED), rows[1].let { Triple(it.title, it.fact, it.tone) })
    // A finished check of an earlier turn says its findings and its turn, and they can be copied.
    assertEquals(AgentRow("t2-a", "Codex check", "3 findings", "turn 2", Tone.QUIET, findings, check = true), rows[2])
    // A subagent that is no check has nothing to copy.
    assertEquals(AgentRow("t1-a", "Superpowers", "code reviewer", "turn 1", Tone.QUIET, null), rows[3])
    // A turn that j3 did not see end leaves nothing that still runs.
    assertEquals("interrupted", agentRows(items, 500_000, live = false).first { it.key == "t3-a" }.fact)
  }

  @Test
  fun `a subagent runs, and one that ended says its turn, after a message from another thread`() {
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "plan it"),
      call("t1-a", null, ToolStatus.DONE, 0, 9_000, "fine", true),
      TranscriptItem.FromThread("t2-u", "other", "Tidy routes", "claude", "Which file?"),
      call("t2-a", null, ToolStatus.RUNNING, 380_000),
    )
    assertEquals(listOf(Triple("t2-a", "2m", Tone.RUNNING), Triple("t1-a", "turn 1", Tone.QUIET)), agentRows(items, nowMs = 500_000, live = true).map { Triple(it.key, it.fact, it.tone) })
  }

  @Test
  fun `P5 - a subagent is named by its task, by its kind when it has none`() {
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "go"),
      call("t1-a", "general-purpose", ToolStatus.RUNNING, 0, title = "Plan the background subagents"),
      call("t1-b", "general-purpose", ToolStatus.RUNNING, 0, title = ""),
      call("t1-c", null, ToolStatus.RUNNING, 0, title = ""),
      call("t1-d", "general-purpose", ToolStatus.RUNNING, 0, title = List(3) { "w".repeat(1_666) }.joinToString("\n")),
    )
    val rows = agentRows(items, 1_000, live = true)
    assertEquals(listOf("Plan the background subagents" to "", "general-purpose" to "", "Subagent" to ""), rows.take(3).map { it.title to it.tail })
    val long = rows[3].title
    assertFalse('\n' in long, long)
    assertEquals(60, long.length, long)
    assertTrue(long.endsWith("…"), long)
  }

  @Test
  fun `P5 - a check is named Codex check, its tail is what it checks while it runs and what it found after`() {
    val findings = "## Findings\n\n1. one\n2. two\n"
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "go"),
      call("t1-a", "codex:codex-rescue", ToolStatus.RUNNING, 1_000, title = "Codex review of 1cd3e8c7af"),
      call("t1-b", "codex:codex-rescue", ToolStatus.DONE, 0, 9_000, findings, true, title = "Codex review of 5fa690f"),
      call("t1-c", "codex:codex-rescue", ToolStatus.DONE, 0, 9_000, "Looks fine.", true),
    )
    val rows = agentRows(items, 12_000, live = true)
    assertEquals(listOf("t1-a", "t1-c", "t1-b"), rows.map { it.key })
    assertEquals(AgentRow("t1-a", "Codex check", "Codex review of 1cd3e8c7af", "11s", Tone.RUNNING, null, check = true), rows[0])
    assertEquals(AgentRow("t1-b", "Codex check", "2 findings", "", Tone.QUIET, findings, check = true), rows[2])
    // A result with no count says nothing; one finding is not "1 findings"; a counted zero says so.
    assertEquals("", rows[1].tail)
    assertEquals("1 finding", agentRows(items.take(1) + call("t1-d", "codex:codex-rescue", ToolStatus.DONE, 0, 1, "## Findings\n\n1. one\n", true), 12_000, live = true).first { it.key == "t1-d" }.tail)
    assertEquals(listOf("", "no findings", "1 finding", "2 findings"), listOf(null, 0, 1, 2).map { findingsTail(it) })
  }

  @Test
  fun `P5 - done is not said`() {
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "one"),
      call("t1-a", null, ToolStatus.DONE, 0, 1_000, "ok", true),
      TranscriptItem.UserMessage("t2-u", "two"),
      call("t2-a", null, ToolStatus.DONE, 0, 1_000, "ok", true),
    )
    assertEquals(listOf("" to Tone.QUIET, "turn 1" to Tone.QUIET), agentRows(items, 5_000, live = false).map { it.fact to it.tone })
    // Thirty-six turns on, the earlier one is turn 36.
    val late = (1..38).flatMap { n -> listOf(TranscriptItem.UserMessage("t$n-u", "go")) + if (n == 36) listOf(call("t36-a", null, ToolStatus.DONE, 0, 1_000, "ok", true)) else emptyList() }
    assertEquals("turn 36", agentRows(late, 5_000, live = false).single().fact)
    fun one(status: ToolStatus, started: Long? = 0, live: Boolean = true, permission: TranscriptItem.Permission? = null) =
      agentRows(listOf(TranscriptItem.UserMessage("u", "go"), call("a", null, status, started)) + listOfNotNull(permission), 5_000, live).single().let { it.fact to it.tone }
    assertEquals("failed" to Tone.FAILED, one(ToolStatus.FAILED))
    assertEquals("interrupted" to Tone.QUIET, one(ToolStatus.RUNNING, live = false))
    assertEquals("rejected" to Tone.QUIET, one(ToolStatus.DONE, permission = TranscriptItem.Permission("p", "a", "May it?", choices, chosenId = "reject", resolved = true)))
    assertEquals("needs you" to Tone.ASK, one(ToolStatus.RUNNING, permission = TranscriptItem.Permission("p", "a", "May it?", choices)))
    assertEquals("" to Tone.RUNNING, one(ToolStatus.RUNNING, started = null))
    assertEquals("5s" to Tone.RUNNING, one(ToolStatus.RUNNING))
  }

  @Test
  fun `P5 - Now lists all that run and the three newest that ended`() {
    val ended = (1..63).map { call("t1-e$it", "Explore", ToolStatus.DONE, 0, 1_000, title = "ended $it") }
    val running = (1..2).map { call("t1-r$it", "Explore", ToolStatus.RUNNING, 0, title = "runs $it") }
    // A subagent that waits for the user stands with those that run, and none of them counts against the three.
    val asking = listOf(call("t1-w", "Explore", ToolStatus.RUNNING, 0, title = "waits"), TranscriptItem.Permission("t1-p", "t1-w", "May it?", choices))
    val some = now(thread(ThreadState.WORKING).copy(turnStartedAt = 0), listOf(TranscriptItem.UserMessage("t1-u", "go")) + ended.take(10) + running + asking + ended.drop(10), 5_000)!!
    assertEquals(6 to 60, some.rows.size to some.more)
    assertEquals(listOf("runs 1", "runs 2", "waits", "ended 63", "ended 62", "ended 61"), some.rows.map { it.title })
    assertEquals(listOf(Tone.RUNNING, Tone.RUNNING, Tone.ASK, Tone.QUIET, Tone.QUIET, Tone.QUIET), some.rows.map { it.tone })
    val few = now(thread(), listOf(TranscriptItem.UserMessage("t1-u", "go")) + ended.take(2), 5_000)!!
    assertEquals(2 to 0, few.rows.size to few.more)
  }

  @Test
  fun `P5 - a kind of command that did not run has no line`() {
    val build = j3.actions.EvidenceRow(j3.actions.CommandKind.BUILD, null, 0)
    val rows = listOf(build.copy(kind = j3.actions.CommandKind.TEST), build, build.copy(kind = j3.actions.CommandKind.LINT))
    assertEquals(emptyList<j3.actions.EvidenceRow>(), evidenceShown(rows))
    assertEquals(emptyList<j3.actions.EvidenceRow>(), evidenceShown(emptyList()))
    // Some ran and some did not: those that ran keep their order.
    val tested = j3.actions.EvidenceRow(j3.actions.CommandKind.TEST, j3.actions.Evidence(j3.actions.CommandKind.TEST, "./gradlew test", j3.actions.EvidenceState.ENDED, "passed"), 38)
    val linted = j3.actions.EvidenceRow(j3.actions.CommandKind.LINT, j3.actions.Evidence(j3.actions.CommandKind.LINT, "ktlint", j3.actions.EvidenceState.FAILED, "exit 1"), 37)
    assertEquals(listOf(tested, linted), evidenceShown(listOf(tested, build, linted)))
    assertEquals(listOf(tested), evidenceShown(listOf(build, tested)))
  }

  @Test
  fun `the receipt of a background check is not its result, and no finding is counted in it`() {
    // The receipt with a list in it: a count of that list would be a count of findings that are none.
    val receipt = j3.threads.TRIAL_RECEIPT + "\n\n## Findings\n\n1. one\n2. two\n"
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "check it"),
      call("t1-a", "codex:codex-rescue", ToolStatus.DONE, 0, 60_000, receipt, true),
      call("t1-b", "codex:codex-rescue", ToolStatus.DONE, 0, 60_000, "## Findings\n\n1. one\n", true),
    )
    val rows = agentRows(items, nowMs = 500_000, live = true).associateBy { it.key }
    assertEquals(null, rows.getValue("t1-a").copy)
    assertEquals("" to "", rows.getValue("t1-a").tail to rows.getValue("t1-a").fact)
    // A check that answered is as before.
    assertEquals("1 finding", rows.getValue("t1-b").tail)
    assertEquals("## Findings\n\n1. one\n", rows.getValue("t1-b").copy)
  }

  /** A call that started a subagent in the background: it is over, and its output is the receipt. */
  private fun launched(key: String, kind: String?, title: String = "the paste handler") =
    call(key, kind, ToolStatus.DONE, 0, 1_000, j3.threads.TRIAL_RECEIPT, false, title)

  /** The item of the background work that [call] started, in [state]. */
  private fun behind(call: TranscriptItem.ToolCall, state: j3.threads.BackgroundState, kind: j3.threads.BackgroundKind = j3.threads.BackgroundKind.SUBAGENT) =
    j3.threads.backgroundItem(call, j3.threads.BackgroundStart("task-${call.key}", "", kind), "s-1", now = 1_000, callId = call.key).copy(state = state.word)

  @Test
  fun `Codex children in Now use their own names and clocks even with an ordinary launch receipt or no receipt`() {
    val launch = launched("t1-a", null, "Start subagent").copy(toolName = null)
    val child = behind(launch, j3.threads.BackgroundState.RUNNING).copy(codex = true, command = "emptysearch")
    val other = child.copy(key = "bg-other", taskId = "child:other", toolKey = "other", command = "artscope", startedAt = 10_000)
    val sibling = child.copy(key = "bg-sibling", taskId = "child:sibling", command = "exitreview")
    val items = listOf(TranscriptItem.UserMessage("t1-u", "go"), launch, child, sibling, other)
    val active = now(thread(ThreadState.WORKING), items, 12_000)!!
    assertEquals("3 subagents running", active.summary)
    assertEquals(listOf(AgentRow(child.key, "emptysearch", "", "11s", Tone.RUNNING, null),
                        AgentRow(sibling.key, "exitreview", "", "11s", Tone.RUNNING, null),
                        AgentRow("bg-other", "artscope", "", "2s", Tone.RUNNING, null)), active.rows)
    val ended = agentRows(listOf(launch.copy(toolName = "Agent"), child.copy(state = "failed")), 12_000, live = true)
    assertEquals(AgentRow(child.key, "emptysearch", "", "failed", Tone.FAILED, null), ended.single())
  }

  @Test
  fun `P8 - a subagent that runs in the background runs in Now, also with no turn`() {
    val agent = launched("t1-a", "Explore", "Read the docs")
    val items = listOf(TranscriptItem.UserMessage("t1-u", "go"), agent, behind(agent, j3.threads.BackgroundState.RUNNING), call("t1-b", "Explore", ToolStatus.DONE, 0, 2_000, "ok", true))
    for (live in listOf(false, true)) {
      val rows = agentRows(items, 121_000, live)
      assertEquals(listOf("t1-a", "t1-b"), rows.map { it.key })
      // The time is from the start of the background work, not from the start of the call.
      assertEquals(AgentRow("t1-a", "Read the docs", "", "2m", Tone.RUNNING, null), rows[0])
    }
    assertEquals("1 subagent running · 1 subagent ended", now(thread(), items, 121_000)!!.summary)
  }

  @Test
  fun `P8 - a background subagent of an earlier turn still runs`() {
    val agent = launched("t1-a", null)
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "go"), agent, behind(agent, j3.threads.BackgroundState.RUNNING),
      TranscriptItem.UserMessage("t2-u", "and then"), call("t2-a", null, ToolStatus.DONE, 0, 2_000, "ok", true),
    )
    for (live in listOf(false, true)) {
      assertEquals(listOf(Triple("t1-a", "2m", Tone.RUNNING), Triple("t2-a", "", Tone.QUIET)), agentRows(items, 121_000, live).map { Triple(it.key, it.fact, it.tone) })
    }
  }

  @Test
  fun `P8 - a check that runs in the background says its task and has nothing to copy`() {
    val check = launched("t1-a", "codex:codex-rescue", "Codex review of 1cd3e8c7af")
    val items = listOf(TranscriptItem.UserMessage("t1-u", "go"), check, behind(check, j3.threads.BackgroundState.RUNNING))
    assertEquals(AgentRow("t1-a", "Codex check", "Codex review of 1cd3e8c7af", "11s", Tone.RUNNING, null, check = true), agentRows(items, 12_000, live = false).single())
    assertEquals("1 check running", now(thread(), items, 12_000)!!.summary)
  }

  @Test
  fun `P8 - a background subagent that waits for the user says so first`() {
    val agent = launched("t1-a", "Explore")
    val step = call("t1-s", null, ToolStatus.RUNNING, 2_000).copy(toolName = "Bash", parent = "t1-a")
    val items = listOf(TranscriptItem.UserMessage("t1-u", "go"), agent, behind(agent, j3.threads.BackgroundState.RUNNING), step, TranscriptItem.Permission("t1-p", "t1-s", "May it?", choices))
    assertEquals("needs you" to Tone.ASK, agentRows(items, 12_000, live = true).single().let { it.fact to it.tone })
    assertEquals("11s" to Tone.RUNNING, agentRows(items, 12_000, live = false).single().let { it.fact to it.tone })
  }

  @Test
  fun `P8 - a background subagent that failed says so among the ended`() {
    val check = launched("t1-a", "codex:codex-rescue")
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "go"), check, behind(check, j3.threads.BackgroundState.FAILED),
      TranscriptItem.UserMessage("t2-u", "and then"), call("t2-a", null, ToolStatus.RUNNING, 0),
    )
    val rows = agentRows(items, 12_000, live = true)
    assertEquals(listOf("t2-a", "t1-a"), rows.map { it.key })
    assertEquals(AgentRow("t1-a", "Codex check", "", "failed", Tone.FAILED, null, check = true), rows[1])
  }

  /** The row of a call with a receipt, when the work behind it is [item]. */
  private fun endedBehind(call: TranscriptItem.ToolCall, item: TranscriptItem.Background?): AgentRow =
    agentRows(listOf(TranscriptItem.UserMessage("t1-u", "go"), call) + listOfNotNull(item) + TranscriptItem.UserMessage("t2-u", "and then"), 12_000, live = true).single()

  @Test
  fun `P8 - a background subagent that finished or was stopped is an ended row`() {
    val check = launched("t1-a", "codex:codex-rescue")
    val ended = AgentRow("t1-a", "Codex check", "", "turn 1", Tone.QUIET, null, check = true)
    assertEquals(ended, endedBehind(check, behind(check, j3.threads.BackgroundState.FINISHED)))
    assertEquals(ended, endedBehind(check, behind(check, j3.threads.BackgroundState.STOPPED)))
  }

  @Test
  fun `P8 - a background subagent whose session is gone does not run`() {
    val check = launched("t1-a", "codex:codex-rescue")
    val ended = AgentRow("t1-a", "Codex check", "", "turn 1", Tone.QUIET, null, check = true)
    assertEquals(ended, endedBehind(check, behind(check, j3.threads.BackgroundState.GONE)))
    // A state that this build does not know is read as gone.
    assertEquals(ended, endedBehind(check, behind(check, j3.threads.BackgroundState.RUNNING).copy(state = "paused")))
  }

  @Test
  fun `P8 - a background command behind the same call changes nothing`() {
    val agent = launched("t1-a", "Explore")
    for (state in j3.threads.BackgroundState.entries) {
      assertEquals(endedBehind(agent, null), endedBehind(agent, behind(agent, state, j3.threads.BackgroundKind.COMMAND)))
    }
  }

  @Test
  fun `P8 - the three ended rows of Now do not count a background subagent that runs`() {
    val agent = launched("t1-a", "Explore", "runs behind")
    val ended = (1..5).map { call("t1-e$it", "Explore", ToolStatus.DONE, 0, 1_000, title = "ended $it") }
    val shown = now(thread(), listOf(TranscriptItem.UserMessage("t1-u", "go"), agent, behind(agent, j3.threads.BackgroundState.RUNNING)) + ended, 12_000)!!
    assertEquals(listOf("runs behind", "ended 5", "ended 4", "ended 3"), shown.rows.map { it.title })
    assertEquals(2, shown.more)
    assertEquals("1 subagent running · 5 subagents ended", shown.summary)
  }

  @Test
  fun `a subagent that waits for the user says so, and odd names are shown clipped`() {
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "go"),
      call("t1-a", "x".repeat(300) + ":role‮", ToolStatus.RUNNING, 0),
      TranscriptItem.Permission("t1-p", "t1-a", "May it?", choices),
    )
    val row = agentRows(items, 1_000, live = true).single()
    assertEquals("needs you", row.fact)
    assertEquals(Tone.ASK, row.tone)
    assertTrue(row.title.length <= 60, row.title)
    assertFalse('‮' in row.title + row.tail)
  }

  @Test
  fun `Now counts every ended row when folded and names only the hidden rows below the list`() {
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "go"),
      call("t1-c", "codex:codex-rescue", ToolStatus.DONE, 0, 1_000),
      call("t1-s", "Explore", ToolStatus.DONE, 0, 1_000),
    ) + (1..3).map { call("t1-e$it", "Explore", ToolStatus.DONE, 0, 1_000) }
    val shown = now(thread(), items, 10_000)!!
    assertEquals("1 check and 4 subagents ended", shown.summary)
    assertEquals("1 check and 1 subagent earlier in the thread", shown.earlier)
    assertEquals(2, shown.more)
    assertEquals("1 check earlier in the thread", now(thread(), items.dropLast(1), 10_000)!!.earlier)
    assertEquals("", now(thread(), items.dropLast(2), 10_000)!!.earlier)
  }

  @Test
  fun `a waiting turn keeps its elapsed time beside the card and in the folded summary`() {
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "go"),
      call("t1-c", "codex:codex-rescue", ToolStatus.RUNNING, 0),
      TranscriptItem.Permission("t1-p", "t1-c", "May it?", choices),
    )
    val waiting = thread(ThreadState.WAITING).copy(turnStartedAt = 1_000)
    val shown = nowBesideCard(now(waiting, items, 361_000), working.needsYou)!!
    assertEquals("turn 1 · 6m", shown.head)
    // The check waits for the user: the card says so, and it is not counted as running (#74 Run 3).
    assertEquals("turn 1 · 6m", shown.summary)
    assertEquals(Tone.ASK, shown.rows.single().tone)
    assertEquals("turn 1 · 7m", now(waiting, items, 421_000)!!.head)
  }

  @Test
  fun `the skill captions distinguish the latest turn from the whole thread`() {
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "go"),
      call("t1-a", "first", ToolStatus.DONE).copy(toolName = "Skill"),
      TranscriptItem.UserMessage("t2-u", "again"),
      call("t2-a", "second", ToolStatus.DONE).copy(toolName = "Skill"),
    )
    val ended = now(thread(), items, 5_000)!!
    assertEquals(listOf("second"), ended.skills)
    assertEquals("Used last turn", ended.skillsCaption)
    assertEquals("Used this turn", now(thread(ThreadState.WORKING), items, 5_000)!!.skillsCaption)
    assertEquals(setOf("first", "second"), usedSkills(items))
    assertEquals("Used in this thread", working.setup!!.skillsCaption)
  }

  @Test
  fun `the section titles use sentence case`() {
    assertEquals(
      listOf("Needs you", "Now", "Works in", "Thread notes", "Files in this thread", "Agent setup", "Usage", "Snapshots",
             "Thread info", "Project", "Project commands", "Projects", "Workspace"),
      BlockId.entries.map { it.title },
    )
  }

  @Test
  fun `the block Now is there only when it has something to say`() {
    val idle = listOf(TranscriptItem.UserMessage("t1-u", "hi"), TranscriptItem.AgentMessage("t1-m", "hello"))
    assertNull(now(thread(), idle, 1_000))
    // A turn that runs says its number and how long.
    val running = now(thread(ThreadState.WORKING).copy(turnStartedAt = 1_000), idle, 361_000)!!
    assertEquals("turn 1 · 6m", running.head)
    assertEquals("turn 1 · 6m", running.summary)
    // Many subagents: the three newest that ended, and the rest counted.
    val many = listOf(TranscriptItem.UserMessage("t1-u", "go")) + (1..30).map { call("t1-a$it", "Explore", ToolStatus.DONE, 0, 1_000) }
    val shown = now(thread(), many, 5_000)!!
    assertEquals(3 to 27, shown.rows.size to shown.more)
    // A task list and a running check, folded: one line.
    val busy = listOf(TranscriptItem.UserMessage("t1-u", "go"), TranscriptItem.Plan("t1-plan", listOf(PlanEntry("a", true), PlanEntry("b", false))),
                      call("t1-a", "codex:codex-rescue", ToolStatus.RUNNING, 0), call("t1-s", "superpowers:brainstorming", ToolStatus.DONE).copy(toolName = "Skill"))
    val folded = now(thread(ThreadState.WORKING).copy(turnStartedAt = 0), busy, 1_000)!!
    assertEquals("Task 2 of 2 · 1 check running", folded.summary)
    assertEquals(listOf("brainstorming"), folded.skills)
    // A check is a subagent of another agent's plugin, whatever a subagent calls itself: one named `spell check` is a subagent.
    val named = listOf(TranscriptItem.UserMessage("t1-u", "go"), call("t1-a", "spell check", ToolStatus.RUNNING, 0), call("t1-b", "codex:codex-rescue", ToolStatus.RUNNING, 0),
                       call("t1-c", "codex:codex-rescue", ToolStatus.RUNNING, 0))
    val counted = now(thread(ThreadState.WORKING).copy(turnStartedAt = 0), named, 1_000)!!
    assertEquals("2 checks running · 1 subagent running", counted.summary)
    assertEquals(listOf(false, true, true), counted.rows.map { it.check })
  }

  private fun group(group: SetupGroup, vararg names: String) = SetupGroupView(group, group.title, names.size, names.map { SetupRow(it, source = if (it == "brainstorming") "Plugin superpowers" else "User") }, collapsed = false)

  @Test
  fun `the setup says what it holds in one line, and which skills the thread used`() {
    val groups = listOf(group(SetupGroup.INSTRUCTIONS, "CLAUDE.md", "AGENTS.md", "CLAUDE.md"), group(SetupGroup.SKILLS, "brainstorming", "tdd"), group(SetupGroup.COMMANDS, "/help"),
                        group(SetupGroup.PLUGINS, "superpowers"), group(SetupGroup.MCP, "github", "postgres"), group(SetupGroup.HOOKS, "Stop"))
    assertEquals("3 instructions · 2 skills · 1 plugin · 2 MCP", setupSummary(groups))
    assertEquals("", setupSummary(emptyList()))
    val items = listOf(call("t1-s", "superpowers:brainstorming", ToolStatus.DONE).copy(toolName = "Skill"), call("t1-t", "tdd", ToolStatus.DONE).copy(toolName = "Skill"),
                       call("t1-o", "other:brainstorming", ToolStatus.DONE).copy(toolName = "Skill"))
    val used = usedSkills(items)
    assertTrue(skillUsed(SetupRow("brainstorming", source = "Plugin superpowers"), used))
    assertTrue(skillUsed(SetupRow("tdd", source = "User"), used))
    // A skill of the same name from another place is another skill.
    assertFalse(skillUsed(SetupRow("brainstorming", source = "User"), used))
    assertFalse(skillUsed(SetupRow("release", source = "Project"), used))
  }

  @Test
  fun `a long group shows five rows and how many more`() {
    val rows = (1..12).map { SetupRow("s$it") }
    assertEquals(5 to 7, shownRows(rows, expanded = false).let { it.first.size to it.second })
    assertEquals(12 to 0, shownRows(rows, expanded = true).let { it.first.size to it.second })
    assertEquals(5 to 0, shownRows(rows.take(5), expanded = false).let { it.first.size to it.second })
    // Commands are what the `/` menu lists: the group starts closed. The others start open.
    assertTrue(groupClosedAtFirst(SetupGroup.COMMANDS))
    assertFalse(groupClosedAtFirst(SetupGroup.SKILLS))
  }

  @Test
  fun `setup files the project has and the worktree lacks are named, and a failed look says nothing`() {
    assertEquals(listOf(".claude/settings.local.json", "CLAUDE.local.md"),
                 missingSetupFiles(inProject = setOf(".claude/settings.local.json", "CLAUDE.local.md", ".mcp.json"), inWorktree = setOf(".mcp.json")))
    assertEquals(emptyList<String>(), missingSetupFiles(setOf(".mcp.json"), setOf(".mcp.json")))
    // Not known is not "missing".
    assertEquals(emptyList<String>(), missingSetupFiles(null, setOf(".mcp.json")))
    assertEquals(emptyList<String>(), missingSetupFiles(setOf(".mcp.json"), null))
    assertEquals("2 setup files are not in this worktree", missingLine(2))
    assertEquals("1 setup file is not in this worktree", missingLine(1))
  }

  @Test
  fun `Copy now copies the setup files that are missing and no other path, and says what it did not copy`() {
    val root = java.nio.file.Files.createTempDirectory("j3-setup-copy").toRealPath()
    try {
      val project = java.nio.file.Files.createDirectories(root.resolve("app"))
      val worktree = java.nio.file.Files.createDirectories(root.resolve("tree"))
      java.nio.file.Files.createDirectories(project.resolve(".claude"))
      java.nio.file.Files.writeString(project.resolve(".claude/settings.local.json"), "{}")
      java.nio.file.Files.writeString(project.resolve("CLAUDE.local.md"), "local")
      java.nio.file.Files.writeString(project.resolve("other.txt"), "not a setup file")
      java.nio.file.Files.writeString(worktree.resolve("CLAUDE.local.md"), "of the worktree")
      val result = copySetupFiles(project.toString(), worktree.toString(), listOf(".claude/settings.local.json", "CLAUDE.local.md", "other.txt", "../app/other.txt"))
      assertEquals(listOf(".claude/settings.local.json") to listOf("CLAUDE.local.md"), result.copied to result.had)
      assertTrue(result.refused.isEmpty() && !java.nio.file.Files.exists(worktree.resolve("other.txt")))
      assertEquals("of the worktree", java.nio.file.Files.readString(worktree.resolve("CLAUDE.local.md")))
      assertNull(copyNowProblem(result))
      assertEquals("1 file was not copied into the worktree: .mcp.json (a link is on the way)",
                   copyNowProblem(j3.worktrees.CopyResult(refused = listOf(".mcp.json" to j3.worktrees.THROUGH_A_LINK))))
      // Gone from the project since the line was drawn: said, not passed over.
      assertEquals("Not copied: .mcp.json is no longer in the project folder.", copyNowProblem(j3.worktrees.CopyResult(missing = listOf(".mcp.json"))))
      // Always for this project: the names go to the list of the project's j3.json, once.
      assertNull(alwaysCopySetupFiles(project.toString(), listOf(".claude/settings.local.json", "other.txt")))
      assertEquals(listOf(".claude/settings.local.json"), j3.actions.ProjectActions.load(project.toString()).copyToWorktree)
      assertEquals("j3.json now lists 1 file to copy into each new worktree of this project.", alwaysSaid(1))
      assertEquals("j3.json now lists 2 files to copy into each new worktree of this project.", alwaysSaid(2))
      assertEquals("j3.json lists these files already.", alwaysCopySetupFiles(project.toString(), listOf(".claude/settings.local.json")))
    }
    finally {
      root.toFile().deleteRecursively()
    }
  }

  @Test
  fun `a snapshot is a turn, what it stands before, and its age`() {
    val section = j3.ui.panel.SnapshotsSection(listOf(
      j3.ui.panel.SnapshotRow(3, "Before turn 3", "6m", label = "before turn 3", age = "6m"),
      j3.ui.panel.SnapshotRow(2, "After turn 2", "31m · 2 files", label = "after turn 2", age = "31m"),
      j3.ui.panel.SnapshotRow(1, "Before the first message", "1h", label = "before turn 1", age = "1h"),
    ), older = 4, whyNotRestore = "Not while a turn runs.")
    val made = snapshots(section, mapOf(3 to "add the test, and then make sure that every other test of the module still passes"), worktree = true)!!
    assertEquals(listOf(SnapRow(3, "Turn 3", "before “add the test, and then make…”", "6m"), SnapRow(2, "Turn 2", "after the turn", "31m"), SnapRow(1, "Start", "the worktree as made", "1h")), made.rows)
    assertEquals(4, made.older)
    assertEquals("Not while a turn runs.", made.whyNotRestore)
    assertEquals("the folder before the first message", snapshots(section, emptyMap(), worktree = false)!!.rows[2].what)
    // Not read yet, and a thread with none: no block.
    assertNull(snapshots(null, emptyMap(), true))
    assertNull(snapshots(j3.ui.panel.SnapshotsSection(emptyList(), note = "none"), emptyMap(), true))
  }

  private fun rowsOf(thread: J3Thread, turns: Int = 2, started: Boolean = true, picked: ThreadChoices = ThreadChoices()) =
    threadRows(thread, "Claude", turns, 3_600_000, java.time.ZoneOffset.UTC, started, picked)

  @Test
  fun `the Model row says the label of the picker, and the id when the agent has no model list`() {
    val withList = ThreadChoices(models = listOf(j3.agents.ModelChoice("fable", "Fable 5.2")), efforts = listOf(j3.agents.ModelChoice("xhigh", "Xhigh")))
    val named = thread().copy(modelId = "fable", effortId = "xhigh")
    assertEquals(FactRow("Model", "Fable 5.2 · Xhigh"), rowsOf(named, picked = withList).first { it.name == "Model" })
    assertEquals(FactRow("Model", "fable · xhigh"), rowsOf(named).first { it.name == "Model" })
    // A model that the list does not hold keeps its id.
    assertEquals(FactRow("Model", "other"), rowsOf(thread().copy(modelId = "other"), picked = withList).first { it.name == "Model" })
    assertTrue(rowsOf(thread().copy(modelId = null)).none { it.name == "Model" })
  }

  @Test
  fun `the Mode row says the mode in force as the menu does, and Plan in plan mode`() {
    fun mode(rows: List<FactRow>) = rows.first { it.name == "Mode" }.value
    assertEquals("Supervised", mode(rowsOf(thread())))
    // An agent of the user's that said nothing of its modes goes by its own permissions.
    val own = j3.agents.AgentDefinition("custom:x", "X", learnsModes = true) { error("no agent") }
    val owned = thread().copy(agentId = "custom:x")
    val inForce = modeInForce(owned, own, j3.sessions.ReportedModes(emptyMap(), mapOf("turbo" to "Turbo"), "turbo"))
    assertEquals("Agent's mode: Turbo", inForce)
    assertEquals("Agent's mode: Turbo", mode(rowsOf(owned, picked = ThreadChoices(modeLabel = inForce))))
    assertEquals(j3.sessions.OWN_PERMISSIONS, mode(rowsOf(owned, picked = ThreadChoices(modeLabel = modeInForce(owned, own, j3.sessions.ReportedModes(emptyMap(), mapOf("turbo" to "Turbo"), "turbo").copy(current = null))))))
    val planning = thread().copy(permissionMode = j3.permissions.PermissionMode.PLAN)
    assertEquals("Plan", mode(rowsOf(planning, picked = ThreadChoices(modeLabel = "Supervised"))))
  }

  @Test
  fun `the Turns row counts the turns, and a thread that has not started has none`() {
    assertEquals(FactRow("Turns", "2"), rowsOf(thread()).first { it.name == "Turns" })
    assertTrue(rowsOf(thread(), turns = 0, started = false).none { it.name == "Turns" })
    assertTrue(rowsOf(thread(), turns = 0, started = true).none { it.name == "Turns" })
  }

  @Test
  fun `the facts of the thread`() {
    val rows = threadRows(thread().copy(createdAt = 0), agentName = "Claude", turns = 3, nowMs = 3_600_000, zone = java.time.ZoneOffset.UTC, started = true)
    assertEquals(listOf(FactRow("Agent", "Claude"), FactRow("Model", "Opus"), FactRow("Mode", "Supervised", "· Normal"), FactRow("Started", "today 00:00"), FactRow("Turns", "3"), FactRow("Label", "Default", style = FactStyle.DIM, action = "label")), rows)
    // One turn, and a model with its effort.
    val one = threadRows(thread().copy(createdAt = 0, effortId = "xhigh"), "Claude", 1, 3_600_000, java.time.ZoneOffset.UTC, started = true)
    assertEquals(listOf(FactRow("Model", "Opus · xhigh"), FactRow("Turns", "1")), one.filter { it.name == "Model" || it.name == "Turns" })
    val planning = thread().copy(permissionMode = j3.permissions.PermissionMode.PLAN, modeBeforePlan = j3.permissions.PermissionMode.AUTO_ACCEPT_EDITS, modelId = null)
    val quiet = threadRows(planning, "Claude", 0, 0, java.time.ZoneOffset.UTC, started = false)
    assertEquals(listOf(FactRow("Agent", "Claude"), FactRow("Mode", "Plan", "· was Auto-accept edits"), FactRow("Started", "not yet", style = FactStyle.DIM), FactRow("Label", "Default", style = FactStyle.DIM, action = "label")), quiet)
  }

  @Test
  fun `usage says the context in two parts, and what it is folded`() {
    val usage = usage(j3.usage.ThreadUsage(84_000, 200_000, cost = 0.42), nowSeconds = 0, command = "/usage")!!
    assertEquals(Triple(42, "84k", "of 200k"), Triple(usage.percent, usage.used, usage.size))
    assertEquals("context 84k of 200k", usage.summary)
    // The grid of the board: what the agent reported of this turn and of the thread. No agent reports counts of a turn yet.
    assertEquals(emptyList<String>(), usage.lines)
    assertEquals(listOf(FactRow("This turn", "not reported", style = FactStyle.DIM), FactRow("Thread", "$0.42")), usage.grid)
    assertEquals(FactRow("Thread", "not reported", style = FactStyle.DIM), usage(j3.usage.ThreadUsage(84_000, 200_000), 0, null)!!.grid[1])
    assertEquals("/usage", usage.command)
    val withTurns = usage(j3.usage.ThreadUsage(84_000, 200_000, cost = 0.42, limits = listOf(j3.usage.UsageLimit("five_hour", null, 40.0, 3_600))), nowSeconds = 0, command = null, turns = 3)!!
    assertEquals(FactRow("Thread", "$0.42", "· 3 turns"), withTurns.grid[1])
    assertEquals(listOf("5-hour limit: 40% used · resets in 1h 0m"), withTurns.lines)
    assertEquals(FactRow("Thread", "1 turn"), usage(j3.usage.ThreadUsage(84_000, 200_000), 0, null, turns = 1)!!.grid[1])
    // Nothing reported yet: no grid, the sentence stands.
    assertEquals(emptyList<FactRow>(), usage(null, 0, "/usage", turns = 2)!!.grid)
    // Nothing reported and no command of the agent's: no block. A command alone keeps it, for its link.
    assertNull(usage(null, 0, null))
    assertEquals("", usage(null, 0, "/usage")!!.summary)
  }

  @Test
  fun `a folded summary that is too wide loses whole items from its end, never a part of one`() {
    val whole = "3 instructions · 12 skills · 2 plugins · 2 MCP"
    fun fit(width: Int) = summaryThatFits(whole, width) { it.length }
    assertEquals(whole, fit(whole.length))
    assertEquals("3 instructions · 12 skills · 2 plugins · …", fit(whole.length - 1))
    assertEquals("3 instructions · 12 skills · …", fit(30))
    assertEquals("3 instructions · …", fit(18))
    // Not even the first: the mark alone.
    assertEquals("…", fit(10))
    assertEquals("", fit(0))
    assertEquals("", summaryThatFits("", 100) { it.length })
    assertEquals("one item", summaryThatFits("one item", 100) { it.length })
    assertEquals("…", summaryThatFits("one item", 5) { it.length })
  }

  @Test
  fun `the threads of a project are counted by what they do`() {
    fun t(state: ThreadState, outcome: j3.threads.TurnOutcome? = null) = thread(state).copy(outcome = outcome, finishedAt = outcome?.let { 1 })
    val threads = listOf(t(ThreadState.WORKING), t(ThreadState.WORKING), t(ThreadState.WAITING), t(ThreadState.IDLE, j3.threads.TurnOutcome.DONE), t(ThreadState.SETTLED, j3.threads.TurnOutcome.DONE), t(ThreadState.IDLE))
    assertEquals("2 working" to "· 1 needs you · 2 done", threadCounts(threads))
    assertEquals("1 needs you" to "", threadCounts(listOf(t(ThreadState.WAITING))))
    assertEquals("none yet" to "", threadCounts(emptyList()))
  }

  @Test
  fun `the repositories of a project, submodules under theirs`() {
    val repos = listOf(
      j3.repos.Repo("/p/backend", "/p", "backend", j3.repos.RepoKind.SIBLING), j3.repos.Repo("/p/backend/libs/proto", "/p", "proto", j3.repos.RepoKind.SUBMODULE, parent = "/p/backend"),
      j3.repos.Repo("/p/backend/libs/later", "/p", "later", j3.repos.RepoKind.SUBMODULE, parent = "/p/backend", initialised = false), j3.repos.Repo("/p/web", "/p", "web", j3.repos.RepoKind.SIBLING),
    )
    val rows = repoRows(repos, mapOf("/p/backend" to "main", "/p/backend/libs/proto" to "detached at 3f2a9c1"))
    assertEquals(listOf(
      RepoRow("backend", "main", indent = false, dim = false), RepoRow("libs/proto", "detached at 3f2a9c1", indent = true, dim = false),
      RepoRow("libs/later", "not initialised", indent = true, dim = true),
      // What git did not say is not a branch.
      RepoRow("web", "not read", indent = false, dim = false),
    ), rows)
    assertEquals("j3 · 3 repositories", projectTitle("j3", 3))
    assertEquals("j3", projectTitle("j3", 1))
  }

  @Test
  fun `the fold of each block is remembered, and the setup starts folded`() {
    assertEquals(setOf("NOTES", "SETUP", "THREAD", "USAGE", "SNAPSHOTS"), foldedOf(null))
    assertEquals(setOf("FILES"), foldedOf("DOCUMENTS,ARTIFACTS"))
    assertEquals(emptySet<String>(), foldedOf("DOCUMENTS"))
    assertEquals(emptySet<String>(), foldedOf(""))
    // A name that is no block is not kept.
    assertEquals(setOf("NOW", "USAGE"), foldedOf("NOW, USAGE,WHATEVER"))
    assertEquals(setOf("SETUP", "NOW"), foldedAfter(setOf("SETUP"), BlockId.NOW))
    assertEquals(emptySet<String>(), foldedAfter(setOf("SETUP"), BlockId.SETUP))
    assertEquals(setOf("NOW", "USAGE"), foldedOf(foldedSaved(setOf("USAGE", "NOW"))))
  }

  @Test
  fun `a command whose terminal is open says so, by its name`() {
    val space = Workspace(emptyList(), "/w", listOf(CommandRow("dev", "npm run dev", null), CommandRow("test", "make test", 3)))
    val made = withTerminals(DetailsFacts(title = "t", threadId = "id", workspace = space), mapOf("dev" to 9))
    assertEquals(listOf(CommandRow("dev", "npm run dev", 9), CommandRow("test", "make test", null)), made.workspace!!.commands)
  }

  @Test
  fun `every word of the window is readable on its ground, in the dark and in the light`() {
    for (dark in listOf(true, false)) {
      val low = detailsInks(dark).filter { !it.readable }.map { it.name }
      assertEquals(listOf(j3.ui.kit.PRIMARY_BUTTON), low, "dark=$dark " + detailsInks(dark).filter { !it.readable }.joinToString { it.line() })
      assertTrue(detailsInks(dark).filter { !it.readable }.all { j3.ui.acceptedLow(it, dark) })
    }
  }

  @Test
  fun `a command that can be answered from the card is drawn whole, however narrow the window`() {
    val answerable = NeedsYou("p", "Run", "make test", "in the worktree", "1m", "allow", "reject")
    assertEquals(Int.MAX_VALUE, codeLines(answerable))
    // One that is only led to may be cut: it is read in the thread.
    assertEquals(3, codeLines(answerable.copy(allowId = null, denyId = null)))
  }

  @Test
  fun `a document is opened only in the folder it was looked at in`() {
    assertTrue(mayOpenDocument("/w/a", "/w/a"))
    // The thread works in another folder now: the path named a file of the old one.
    assertFalse(mayOpenDocument("/w/a", "/w/b"))
    assertFalse(mayOpenDocument(null, "/w/a"))
  }

  @Test
  fun `the setup that was read for one thread, folder, or agent is not the setup of another`() {
    val groups = listOf(SetupGroupView(SetupGroup.SKILLS, "Skills", 1, listOf(SetupRow("tdd")), collapsed = false))
    val read = SetupRead("a", "/w/a", "claude", groups)
    assertEquals(groups, setupFor(read, "a", "/w/a", "claude"))
    assertEquals(emptyList<SetupGroupView>(), setupFor(read, "b", "/w/b", "claude"))
    // The same thread in another folder: it got its worktree since.
    assertEquals(emptyList<SetupGroupView>(), setupFor(read, "a", "/w/wt", "claude"))
    // The same thread in the same folder after changing the agent: must not show the old agent's setup.
    assertEquals(emptyList<SetupGroupView>(), setupFor(read, "a", "/w/a", "codex"))
    assertEquals(emptyList<SetupGroupView>(), setupFor(null, "a", "/w/a", "claude"))
  }

  @Test
  fun `a file whose name the card cannot show as it is, is answered in the thread`() {
    val waiting = thread(ThreadState.WAITING, worktree = "/w")
    for (name in listOf("/w/src/A\tB.kt", "/w/src/A\u202EB.kt", "/w/src/A\nB.kt")) {
      val items = ask(kind = "edit").map { if (it is TranscriptItem.ToolCall) it.copy(paths = listOf(name)) else it }
      assertNull(needsYou(waiting, items, 1_000)!!.allowId, name)
    }
  }

  @Test
  fun `what was made for a thread in another folder is not shown for it in this one`() {
    val made = DetailsFacts(title = "A", threadId = "a", workspace = Workspace(emptyList(), "/p/one", listOf(CommandRow("dev", "make dev", null))))
    assertEquals(made, shownFacts(made, "a", "A", "/p/one"))
    // The thread was given another project since: the commands of the old one are not its commands.
    assertEquals(DetailsFacts(title = "A", threadId = "a"), shownFacts(made, "a", "A", "/p/two"))
  }

  @Test
  fun `the label of the thread is a fact with its swatch, and a click on it opens the swatches`() {
    val rows = threadRows(thread().copy(createdAt = 0, label = "purple"), agentName = "Claude", turns = 0, nowMs = 0, zone = java.time.ZoneOffset.UTC, started = false)
    assertEquals(FactRow("Label", "Purple", label = "Purple", action = "label"), rows.last())
  }

  @Test
  fun `the row Reviewer stands after Mode, and there is none for a caller that says none`() {
    val row = FactRow("Reviewer", "None")
    val rows = threadRows(thread().copy(createdAt = 0), "Claude", 3, 3_600_000, java.time.ZoneOffset.UTC, started = true, reviewer = row).map { it.name }
    assertEquals("Reviewer", rows[rows.indexOf("Mode") + 1])
    assertEquals(rows - "Reviewer", threadRows(thread().copy(createdAt = 0), "Claude", 3, 3_600_000, java.time.ZoneOffset.UTC, started = true).map { it.name })
  }
}
