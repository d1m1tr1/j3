package j3.ui.chat

import j3.agents.FileDiff
import j3.agents.PermissionChoice
import j3.agents.ToolStatus
import j3.permissions.PermissionMode
import j3.threads.TranscriptItem
import j3.ui.RowFact
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WorkLogWordsTest {
  private val dir = "/Users/me/work/j3"
  private val choices = listOf(PermissionChoice("always", "Always allow", true, once = false), PermissionChoice("allow", "Allow", true), PermissionChoice("reject", "Reject", false))

  private fun tool(
    id: String, title: String, kind: String = "execute", status: ToolStatus = ToolStatus.DONE, ms: Long? = 300, paths: List<String> = emptyList(),
    diff: FileDiff? = null, exit: Int? = null, interrupted: Boolean = false, toolName: String? = null, subject: String? = null, description: String? = null,
  ) = TranscriptItem.ToolCall(
    "t1-tool-$id", title, kind, status, null, diff, paths, startedAt = ms?.let { 1_000 },
    endedAt = ms?.takeIf { status == ToolStatus.DONE || status == ToolStatus.FAILED }?.let { 1_000 + it },
    toolName = toolName, exitCode = exit, interrupted = interrupted, subject = subject, description = description,
  )

  private fun perm(id: String, chosen: String?, resolved: Boolean = true, automatic: Boolean = false, mode: PermissionMode? = null) =
    TranscriptItem.Permission("perm-$id", "t1-tool-$id", "Run it?", choices, chosen, resolved, automatic, mode = mode)

  private fun rows(vararg items: TranscriptItem, running: Boolean = false, now: Long = 25_000) = workLog(items.toList(), dir, "/Users/me", now, running).second

  private fun line(vararg items: TranscriptItem, running: Boolean = false, now: Long = 25_000) =
    (rows(*items, running = running, now = now).first { it is WorkRow.Step } as WorkRow.Step).line

  private fun words(vararg items: TranscriptItem, running: Boolean = false, now: Long = 25_000, narrow: Boolean = false) = stepWords(line(*items, running = running, now = now), narrow)

  // --- one step (Task 4) ------------------------------------------------------------------------------------------------

  @Test
  fun `a command says that it ran, the command and its time, and while it runs it is strong and has a clock`() {
    assertEquals(RowWords(RowIcon.TERMINAL, "Ran", mono = "git status", fact = "0.3s"), words(tool("1", "git status", exit = 0)))
    assertEquals(
      RowWords(RowIcon.TERMINAL, "Running", mono = "git status", fact = "0:24", strong = true, live = true),
      words(tool("1", "git status", status = ToolStatus.RUNNING), running = true),
    )
  }

  @Test
  fun `issue 74 - a line is live while its call runs, not while it waits for the user nor when it ended`() {
    assertTrue(words(tool("1", "Read a", kind = "read", status = ToolStatus.RUNNING), running = true).live)
    assertFalse(words(tool("1", "npm install", status = ToolStatus.PENDING), perm("1", null, resolved = false), running = true).live)
    // Claude Code never says that a call is in progress (live-work-wire.jsonl): pending, then completed.
    val announced = words(tool("1", "npm install", status = ToolStatus.PENDING), running = true)
    assertEquals("Running" to true, announced.words to announced.live, "the ring goes with the verb")
    for (status in listOf(ToolStatus.DONE, ToolStatus.FAILED)) assertFalse(words(tool("1", "git status", status = status), running = true).live, "$status")
    assertFalse(words(tool("1", "git status", status = ToolStatus.RUNNING)).live, "the turn was cut off")
    // A group has ended calls only: a call that runs stands on its own line.
    val rows = rows(tool("1", "Read a", kind = "read"), tool("2", "Read b", kind = "read"), tool("3", "Read c", kind = "read", status = ToolStatus.RUNNING), running = true)
    assertEquals(listOf(false, true), rows.map { row -> if (row is WorkRow.Group) groupWords(row).live else stepWords((row as WorkRow.Step).line).live })
    // Said once.
    assertEquals("running", liveSaid(RowWords(RowIcon.EYE, "Reading", mono = "running.go", live = true)))
    assertEquals("", liveSaid(RowWords(RowIcon.TERMINAL, "Running", mono = "npm test", live = true)))
    assertEquals("", liveSaid(RowWords(RowIcon.AGENT, "Codex check", state = "running", live = true)))
    assertEquals("", liveSaid(RowWords(RowIcon.EYE, "Read")))
  }

  @Test
  fun `a step that did not end well says how it ended, with its exit code when that is not 0`() {
    assertEquals(
      RowWords(RowIcon.TERMINAL, "Failed", mono = "make test", fact = "exit 1 · 3.2s", tone = RowFact.FAILED),
      words(tool("1", "make test", status = ToolStatus.FAILED, ms = 3_200, exit = 1)),
    )
    assertEquals(
      RowWords(RowIcon.TERMINAL, "Interrupted", mono = "make test", fact = "12s"),
      words(tool("1", "make test", status = ToolStatus.FAILED, ms = 12_000, interrupted = true)),
    )
    assertEquals("", words(tool("1", "make test", status = ToolStatus.RUNNING)).fact)
  }

  @Test
  fun `a short note stands before the time, a long one and each one of a narrow row under the row`() {
    val run = tool("1", "git push")
    assertEquals(RowWords(RowIcon.TERMINAL, "Rejected", mono = "git push", fact = "rejected by you", tone = RowFact.FAILED), words(run, perm("1", "reject")))
    val asked = arrayOf(tool("1", "git push", status = ToolStatus.PENDING), perm("1", null, resolved = false))
    val waiting = RowWords(RowIcon.TERMINAL, "Waiting", mono = "git push", fact = "needs you", tone = RowFact.ASK, strong = true)
    assertEquals(waiting, words(*asked, running = true))
    assertEquals(waiting.copy(fact = "", under = "needs you"), words(*asked, running = true, narrow = true))
    assertEquals("allowed · 0.3s", words(run, perm("1", "allow")).fact)
    val automatic = words(run, perm("1", "allow", automatic = true, mode = PermissionMode.AUTO))
    assertEquals(listOf("0.3s", "allowed automatically · Auto", false), listOf(automatic.fact, automatic.under, automatic.underBad))
    // 16 characters stand in the fact, 17 do not.
    val line = line(run)
    assertEquals("x".repeat(16) + " · 0.3s" to null, stepWords(line.copy(note = "x".repeat(16))).let { it.fact to it.under })
    assertEquals("0.3s" to "x".repeat(17), stepWords(line.copy(note = "x".repeat(17))).let { it.fact to it.under })
    // A refusal under the row is red.
    assertEquals("rejected by you" to true, words(run, perm("1", "reject"), narrow = true).let { it.under to it.underBad })
    assertEquals("2 failed" to true, stepWords(line.copy(note = "2 failed"), narrow = true).let { it.under to it.underBad })
  }

  @Test
  fun `a read says the name of the file, and how many more, and its tooltip is the path`() {
    val one = words(tool("1", "Read", "read", paths = listOf("$dir/docs/notes.md")))
    assertEquals(RowWords(RowIcon.EYE, "Read", mono = "notes.md", fact = "0.3s", tip = "docs/notes.md"), one)
    assertEquals("and 2 more, 1 outside", words(tool("1", "Read", "read", paths = listOf("$dir/docs/notes.md", "/etc/hosts", "$dir/b.kt"))).rest)
    assertEquals("and 1 more", words(tool("1", "Read", "read", paths = listOf("$dir/docs/notes.md", "$dir/b.kt"))).rest)
    assertEquals("hosts" to "/etc/hosts", words(tool("1", "Read", "read", paths = listOf("/etc/hosts"))).let { it.mono to it.tip })
    // No file is named: what the agent calls the step.
    assertEquals("something" to null, words(tool("1", "Read something", "read")).let { it.mono to it.tip })
    // The name of a file with a very long path is whole.
    assertEquals("Clone.kt", words(tool("1", "Read", "read", paths = listOf("$dir/" + "folder/".repeat(100) + "Clone.kt"))).mono)
  }

  @Test
  fun `the name of a file is the last part of its path`() {
    assertEquals(listOf("a.kt", "a.kt", "docs", "~", "/"), listOf("src/a.kt", "a.kt", "src/docs/", "~", "/").map { fileName(it) })
  }

  @Test
  fun `an edit says its lines and offers its diff`() {
    val wrote = words(tool("1", "Write", "edit", diff = FileDiff("$dir/docs/a.md", null, "line\n".repeat(150))))
    assertEquals(RowWords(RowIcon.FILE, "Wrote", mono = "a.md", added = 150, fact = "0.3s", tip = "docs/a.md", diff = true), wrote)
    val edited = words(tool("1", "Edit", "edit", diff = FileDiff("$dir/a", "one\ntwo\nthree\n", "one\n2\nthree\nfour\n")))
    assertEquals(listOf("Edited", 2, 1, true), listOf(edited.words, edited.added, edited.removed, edited.diff))
    val none = words(tool("1", "Edit", "edit", diff = FileDiff("$dir/a", "x", "x")))
    assertEquals(null to null, none.added to none.removed)
  }

  @Test
  fun `a search, a thought, a skill and a tool j3 does not know each say what they are about`() {
    assertEquals(RowWords(RowIcon.EYE, "Searched", mono = "grep -rn clone src", fact = "0.3s"), words(tool("1", "grep -rn clone src", "search")))
    assertEquals(RowWords(RowIcon.DOT, "Thought", rest = "Looking."), words(TranscriptItem.Thought("t1-th1", "Looking.\nMore.")))
    assertEquals(
      RowWords(RowIcon.DOT, "Skill", rest = "requesting-code-review · Superpowers", fact = "0.3s"),
      words(tool("1", "Load skill", "other", toolName = "Skill", subject = "superpowers:requesting-code-review")),
    )
    assertEquals(RowWords(RowIcon.DOT, "Hand back the findings", fact = "0.3s"), words(tool("1", "Hand back the findings", "other")))
    // One that failed still says what it was.
    assertEquals("Failed" to "Hand back the findings", words(tool("1", "Hand back the findings", "other", status = ToolStatus.FAILED)).let { it.words to it.rest })
  }

  @Test
  fun `Codex on c408f0b4ac22 - a plan review that the end of the turn cut off says that it was interrupted`() {
    val review = tool("p", "Ready to code?", "switch_mode", status = ToolStatus.PENDING, ms = null)
    assertEquals(RowWords(RowIcon.DOT, "Plan", rest = "Ready to code?", fact = "interrupted"), words(review))
    // Another step says it in its words, once.
    assertEquals("Interrupted" to "", words(tool("1", "ls", status = ToolStatus.PENDING, ms = null)).let { it.words to it.fact })
  }

  @Test
  fun `a command that says nothing for five minutes is marked under its row`() {
    assertEquals("no output for 5m", words(tool("1", "make", status = ToolStatus.RUNNING), running = true, now = 301_000).quiet)
    assertNull(words(tool("1", "make", status = ToolStatus.RUNNING), running = true).quiet)
  }

  @Test
  fun `the answer of a request whose call is not here says what was asked, and does not open`() {
    val alone = words(perm("ghost", "reject"))
    assertEquals(RowWords(RowIcon.DOT, "Rejected", rest = "Run it?", fact = "rejected by you", tone = RowFact.FAILED, opens = false), alone)
    assertFalse(words(perm("ghost", "allow")).opens)
    assertTrue(words(tool("1", "ls")).opens)
  }

  // --- a group (Task 5) ------------------------------------------------------------------------------------------------

  private fun group(vararg items: TranscriptItem) = groupWords(rows(*items).single() as WorkRow.Group)

  @Test
  fun `a group says how many steps it has and for how long, and lists no first words`() {
    assertEquals(
      RowWords(RowIcon.TERMINAL, "Ran 3 commands", fact = "2m 42s"),
      group(tool("1", "cd a", ms = 100_000), tool("2", "cd b", ms = 60_000), tool("3", "mkdir c", ms = 2_000)),
    )
    val reads = (1..6).map { tool("$it", "Read", "read", paths = listOf("$dir/$it.md")) }.toTypedArray()
    assertEquals(RowWords(RowIcon.EYE, "Read 6 files", fact = "1.8s"), group(*reads))
    val searches = (1..3).map { tool("$it", "grep $it", "search") }.toTypedArray()
    assertEquals(RowWords(RowIcon.EYE, "Searched 3 times", fact = "0.9s"), group(*searches))
    val thoughts = (1..3).map { TranscriptItem.Thought("t1-th$it", "Hm $it.") }.toTypedArray()
    assertEquals(RowWords(RowIcon.DOT, "Thought ×3"), group(*thoughts))
    // One time is not known: no sum is said.
    assertEquals(RowWords(RowIcon.TERMINAL, "Ran 2 commands"), group(tool("1", "ls"), tool("2", "ls", ms = null)))
  }

  // --- an opened group (Task 6) ----------------------------------------------------------------------------------------

  private fun opened(vararg items: TranscriptItem) = openedLines(rows(*items).single() as WorkRow.Group)

  @Test
  fun `an opened group of commands says what each one is for, the command and its time`() {
    // A description that has no room in its line is whole in the tooltip.
    val lines = opened(
      tool("1", "git clone --depth 1 https://example.com/acme/adapter.git", ms = 9_000, description = "Fetch the adapter's source"),
      tool("2", "ls ~/XcodeProjects | rg -i adapter", ms = 200, description = "Look for a local copy"),
      tool("3", "mkdir -p /tmp/j3-spike/work", ms = 100, description = "Make a scratch folder"),
      tool("4", "cd .."),
    )
    assertEquals(
      listOf(
        OpenedLine("t1-tool-1", "Fetch the adapter's source", "git clone --depth 1 https://example.com/acme/adapter.git", "", "9.0s", "Fetch the adapter's source"),
        OpenedLine("t1-tool-2", "Look for a local copy", "ls ~/XcodeProjects | rg -i adapter", "", "0.2s", "Look for a local copy"),
        OpenedLine("t1-tool-3", "Make a scratch folder", "mkdir -p /tmp/j3-spike/work", "", "0.1s", "Make a scratch folder"),
        // One with no description shows the command only.
        OpenedLine("t1-tool-4", "", "cd ..", "", "0.3s", null),
      ),
      lines,
    )
  }

  @Test
  fun `an opened group of reads, of searches and of thoughts has one line for each`() {
    val reads = opened(tool("1", "Read", "read", paths = listOf("$dir/docs/notes.md", "$dir/a")), tool("2", "Read", "read", paths = listOf("/etc/hosts")), tool("3", "Read something", "read"))
    assertEquals(
      listOf(Triple("docs/notes.md", "and 1 more", "docs/notes.md"), Triple("/etc/hosts", "", "/etc/hosts"), Triple("something", "", null)),
      reads.map { Triple(it.mono, it.rest, it.tip) },
    )
    assertEquals(listOf("one", "two"), opened(tool("1", "one", "search"), tool("2", "two", "search")).map { it.mono })
    val thoughts = opened(TranscriptItem.Thought("t1-th1", "Hm.\nMore."), TranscriptItem.Thought("t1-th2", "So."))
    assertEquals(listOf(OpenedLine("t1-th1", "", "", "Hm.", "", null), OpenedLine("t1-th2", "", "", "So.", "", null)), thoughts)
  }

  // --- a subagent and a check (Task 8) -----------------------------------------------------------------------------------

  /** The receipt of board `WorkLog`. */
  private val receipt =
    "Async agent launched successfully. (This tool result is internal metadata \u2014 never quote or paste any part of it, including the agentId below, into a " +
    "user-facing reply.) agentId: a652b17993da6ae42 (internal ID - do not mention to user. Use SendMessage with to: 'a652b17993da6ae42', summary: " +
    "'<5-10 word recap>' to continue this agent.) The agent is working in the background. You will be notified automatically when it completes. Do\u2026"

  private val findings = "## Findings\n\n1. One\n2. Two\n3. Three\n4. Four"

  private fun check(
    status: ToolStatus = ToolStatus.DONE, ms: Long = 73_000, output: String? = null, kind: String? = "codex:codex-rescue", answered: Boolean? = true, id: String = "a",
  ) = TranscriptItem.ToolCall(
    "t1-tool-$id", "Codex review of 1cd3e8c7af", "think", status, output, startedAt = 1_000,
    endedAt = (1_000 + ms).takeIf { status == ToolStatus.DONE || status == ToolStatus.FAILED }, toolName = "Agent", subject = kind, answered = answered,
  )

  private fun child(id: String, status: ToolStatus = ToolStatus.DONE) =
    TranscriptItem.ToolCall("t1-tool-$id", "make $id", "execute", status, startedAt = 1_000, endedAt = 1_300, parent = "t1-tool-a", toolName = "Bash")

  private fun agent(vararg items: TranscriptItem, running: Boolean = false, now: Long = 12_000, behind: Map<String, BackgroundRow> = emptyMap()) =
    workLog(items.toList(), dir, "/Users/me", now, running, behind = behind).second.first { it is WorkRow.Agent } as WorkRow.Agent

  private val behindRuns = mapOf(
    "t1-tool-a" to BackgroundRow("a652b17993da6ae42", "x", 2_000, j3.threads.BackgroundState.RUNNING, null, null, "", "s", j3.threads.BackgroundKind.SUBAGENT, "t1-tool-a"),
  )

  @Test
  fun `a check is one line with who checks, what, how it stands and its time`() {
    assertEquals(
      RowWords(
        RowIcon.AGENT, "Codex check", rest = "Codex review of 1cd3e8c7af", state = "running", fact = "11s", strong = true,
        tip = "Codex review of 1cd3e8c7af", mark = "Cx", live = true,
      ),
      agentWords(agent(check(ToolStatus.RUNNING), running = true)),
    )
    assertEquals(
      RowWords(
        RowIcon.AGENT, "Codex check", rest = "Codex review of 1cd3e8c7af", state = "4 findings", fact = "1m 13s",
        tip = "Codex review of 1cd3e8c7af · 2 steps", mark = "Cx",
      ),
      agentWords(agent(check(output = findings), child("s1"), child("s2"))),
    )
    assertEquals("Codex review of 1cd3e8c7af · 1 step", agentWords(agent(check(), child("s1"))).tip)
  }

  @Test
  fun `a subagent is named by its kind, and one without a kind is a subagent`() {
    assertEquals("Explore" to null, agentWords(agent(check(kind = "Explore"))).let { it.words to it.mark })
    val plain = agentWords(agent(check(kind = null)))
    assertEquals(listOf("Subagent", null, "done", "1m 13s"), listOf(plain.words, plain.mark, plain.state, plain.fact))
  }

  @Test
  fun `a check that failed says why under its row, and one with failed steps says how many`() {
    val failed = agentWords(agent(check(ToolStatus.FAILED, output = "No such model")))
    assertEquals(listOf("failed", true, "No such model", true), listOf(failed.state, failed.stateBad, failed.under, failed.underBad))
    val holes = agentWords(agent(check(ms = 240_000), child("s1", ToolStatus.FAILED), child("s2", ToolStatus.FAILED)))
    assertEquals(listOf("2 failed · 4m 0s", RowFact.FAILED, false, null), listOf(holes.fact, holes.tone, holes.stateBad, holes.under))
    // In a narrow row the note stands under it.
    val narrow = agentWords(agent(check(ms = 240_000), child("s1", ToolStatus.FAILED), child("s2", ToolStatus.FAILED)), narrow = true)
    assertEquals(listOf("4m 0s", "2 failed", true), listOf(narrow.fact, narrow.under, narrow.underBad))
  }

  @Test
  fun `a check that waits or was refused says so, and a long note does not hide why a check failed`() {
    val asking = agentWords(agent(check(ToolStatus.PENDING), perm("a", null, resolved = false), running = true))
    assertEquals(listOf("needs you", RowFact.ASK), listOf(asking.fact, asking.tone))
    val refused = agentWords(agent(check(ToolStatus.FAILED), perm("a", "reject")))
    assertEquals(listOf("rejected", true, "rejected by you", RowFact.FAILED), listOf(refused.state, refused.stateBad, refused.fact, refused.tone))
    val broke = agentWords(agent(check(ToolStatus.FAILED, output = "No such model"), perm("a", "allow", automatic = true, mode = PermissionMode.AUTO)))
    assertEquals("No such model · allowed automatically · Auto" to "1m 13s", broke.under to broke.fact)
  }

  @Test
  fun `Codex on 059ff697dd2f - a subagent that failed with an exit code says it before its time`() {
    assertEquals("exit 7 · 1m 13s", agentWords(agent(check(ToolStatus.FAILED, kind = null).copy(exitCode = 7))).fact)
    assertEquals("1m 13s", agentWords(agent(check(kind = null).copy(exitCode = 0))).fact)
  }

  @Test
  fun `the receipt of a check in the background is in no word of its row`() {
    for (answered in listOf(true, false, null)) {
      val row = agent(check(output = receipt, answered = answered), behind = behindRuns)
      val words = agentWords(row)
      assertEquals(listOf("running in the background", "10s", true), listOf(words.state, words.fact, words.strong), "$answered")
      for (text in listOf(words.words, words.rest, words.under, words.tip)) assertFalse(text.orEmpty().contains("Async agent launched"), "$answered $text")
      assertNull(row.card!!.result)
    }
    assertEquals("It did not say why.", agentWords(agent(check(ToolStatus.FAILED, output = receipt))).under)
  }

  @Test
  fun `several subagents are one line that counts them, strong while one of them runs`() {
    fun group(vararg items: TranscriptItem, behind: Map<String, BackgroundRow> = emptyMap()) =
      agentsWords(workLog(items.toList(), dir, "/Users/me", 12_000, true, behind = behind).second.single() as WorkRow.Agents)
    val ended = arrayOf(check(), check(id = "b"))
    assertEquals(RowWords(RowIcon.AGENT, "3 subagents · 1 running", strong = true), group(*ended, check(ToolStatus.RUNNING, id = "c")))
    assertEquals(RowWords(RowIcon.AGENT, "2 subagents"), group(*ended))
    assertTrue(group(*ended, behind = behindRuns).strong)
  }

  // --- an opened subagent (Task 9) ---------------------------------------------------------------------------------------

  @Test
  fun `an opened check has its steps, and its answer folded to six lines until all of it is asked for`() {
    val text = (1..10).joinToString("\n") { "line $it" }
    val row = agent(check(output = text), child("s1", ToolStatus.FAILED), child("s2"))
    assertEquals(OpenedAgent(row.children, (1..6).joinToString("\n") { "line $it" }, more = true, cut = false, whole = text), openedAgent(row, all = false))
    assertEquals(2, openedAgent(row, all = false).children.size)
    assertEquals(OpenedAgent(row.children, text, more = true, cut = false, whole = text), openedAgent(row, all = true))
    val short = agent(check(output = "a\nb\nc"))
    for (all in listOf(false, true)) assertEquals(OpenedAgent(emptyList(), "a\nb\nc", more = false, cut = false, whole = "a\nb\nc"), openedAgent(short, all))
  }

  @Test
  fun `an answer too long to draw is drawn up to a length, and says that there is more`() {
    val long = "x".repeat(50_000)
    val all = openedAgent(agent(check(output = long)), all = true)
    assertEquals(listOf(40_000, true, true, 50_000), listOf(all.answer!!.length, all.more, all.cut, all.whole!!.length))
    // Folded, the link to all of it says that there is more.
    assertFalse(openedAgent(agent(check(output = long)), all = false).cut)
  }

  @Test
  fun `a check with no answer yet, one whose text is the receipt, and a subagent with no kind open to their steps only`() {
    val asked = openedAgent(agent(check(ToolStatus.RUNNING, output = "The prompt"), child("s1"), running = true), all = true)
    assertEquals(listOf(null, null, false, false, 1), listOf(asked.answer, asked.whole, asked.more, asked.cut, asked.children.size))
    for (answered in listOf(true, false, null)) {
      val started = openedAgent(agent(check(output = receipt, answered = answered), child("s1"), behind = behindRuns), all = true)
      assertEquals(listOf(null, null, 1), listOf(started.answer, started.whole, started.children.size), "$answered")
    }
    assertNull(openedAgent(agent(check(kind = null, output = "ok")), all = true).answer)
  }

  @Test
  fun `the first check of the board opens to its two steps and the start of its answer, and the one in the background to no answer`() = j3.agents.agentTest { background ->
    val c = j3.agents.replay.ReplayAgent.connect(background)
    c.start(java.nio.file.Path.of("/tmp"))
    val reducer = j3.threads.TranscriptReducer(1)
    val items = LinkedHashMap<String, TranscriptItem>()
    c.prompt("worklog-clear").collect { event ->
      if (event is j3.agents.AgentEvent.PermissionAsked) c.answerPermission(event.requestId, "allow")
      reducer.apply(event)?.let { items[it.key] = it }
    }
    c.close()
    val all = workLog(items.values.toList(), "/tmp", "/Users/me", System.currentTimeMillis(), running = false).second
    val checks = (all.filterIsInstance<WorkRow.Agents>().single()).agents.sortedBy { it.line.target }
    assertEquals(listOf("Codex review of 1cd3e8c7af", "Codex review of 9f2ab11c03"), checks.map { it.line.target })
    val first = openedAgent(checks[0], all = false)
    val steps = first.children.sumOf { if (it is WorkRow.Group) it.steps.size else 1 }
    assertEquals(listOf(2, 6, true, false), listOf(steps, first.answer!!.lines().size, first.more, first.cut))
    assertEquals(14, openedAgent(checks[0], all = true).answer!!.lines().size)
    val second = openedAgent(checks[1], all = true)
    assertEquals(listOf(null, null, false), listOf(second.answer, second.whole, second.more))
    // `Show all` of an answer has a key that is the key of no row.
    val known = keys(all)
    for (check in checks) assertFalse(answerKey(check) in known, answerKey(check))
    assertEquals("result:${checks[0].line.key}", answerKey(checks[0]))
  }

  // --- the icons and the keys (Task 10) --------------------------------------------------------------------------------

  @Test
  fun `each kind of row has an icon of its own that can be drawn`() {
    for (icon in RowIcon.entries) assertTrue(rowIcon(icon).isNotEmpty(), icon.name)
    assertEquals(RowIcon.entries.size, RowIcon.entries.map { rowIcon(it) }.distinct().size)
    for (path in RowIcon.entries.flatMap { rowIcon(it) } + WorkIcons.RIGHT + WorkIcons.DOWN) {
      assertTrue(androidx.compose.ui.graphics.vector.PathParser().parsePathString(path).toNodes().isNotEmpty(), path)
    }
  }

  /** The rows of board `WorkLog`, and one of each other kind. */
  private val board: Array<TranscriptItem> = arrayOf(
    tool("1", "git clone"), tool("2", "ls"), tool("3", "mkdir a"),
    TranscriptItem.AgentMessage("t1-m1", "The trial ran."),
    tool("4", "ls docs"), tool("5", "git add docs"),
    tool("c1", "Codex review of 1cd3e8c7af", "think", toolName = "Agent", subject = "codex:codex-rescue"),
    tool("c1a", "git show").copy(parent = "t1-tool-c1"), tool("c1b", "git log").copy(parent = "t1-tool-c1"),
    tool("c2", "Codex review of 9f2ab11c03", "think", toolName = "Agent", subject = "codex:codex-rescue"),
    tool("w", "Write", "edit", diff = FileDiff("$dir/a.md", null, "a\n")),
    TranscriptItem.Plan("t1-plan", emptyList()),
    tool("p", "git push", status = ToolStatus.PENDING), perm("p", null, resolved = false),
  )

  private fun keys(rows: List<WorkRow>): List<String> = rows.flatMap { row ->
    listOf(workRowKey(row)) + when (row) {
      is WorkRow.Agent -> keys(row.children)
      is WorkRow.Agents -> keys(row.agents)
      else -> emptyList()
    }
  }

  @Test
  fun `each row of a turn has a key of its own, and a new item changes no key before it`() {
    val before = keys(rows(*board, running = true))
    assertEquals(before.size, before.distinct().size, "$before")
    assertEquals(
      listOf("group:t1-tool-1", "t1-m1", "group:t1-tool-4", "group:t1-tool-c1", "t1-tool-c1", "group:t1-tool-c1a", "t1-tool-c2", "t1-tool-w", "t1-plan", "t1-tool-p", "perm-p"), before,
    )
    assertEquals(before + "t1-m2", keys(rows(*board, TranscriptItem.AgentMessage("t1-m2", "Next."), running = true)))
  }

  @Test
  fun `a step that becomes the first of a group has the key of the group from then on`() {
    assertEquals("t1-tool-1", workRowKey(rows(tool("1", "ls")).single()))
    assertEquals("group:t1-tool-1", workRowKey(rows(tool("1", "ls"), tool("2", "ls")).single()))
  }

  // --- a narrow row (Task 11) ------------------------------------------------------------------------------------------

  private fun atMost(n: Int): (String) -> Boolean = { it.length <= n }

  @Test
  fun `the tail of a subagent gives way at its description, and its state stays whole`() {
    val said = "Codex review of 1cd3e8c7af"
    assertEquals("· Codex review of 1cd3e8c7af · running", fittedRest(said, "running", atMost(40)))
    assertEquals("· Codex revie… · running", fittedRest(said, "running", atMost(24)))
    for (n in listOf(10, 5)) assertEquals("· running", fittedRest(said, "running", atMost(n)))
    assertEquals("· running", fittedRest("", "running", atMost(40)))
    // With no state the row itself cuts the tail. With neither there is no tail.
    assertEquals("· Codex review of 1cd3e8c7af", fittedRest(said, "", atMost(5)))
    assertEquals("", fittedRest("", "", atMost(5)))
  }

  @Test
  fun `the tail of a file gives way at the other files, and then in the middle of its name`() {
    val name = "2026-12-10-j3-background-work-design.md"
    assertEquals(FittedFile(name, "and 2 more"), fittedFile(name, "and 2 more", "+150", atMost(60)))
    assertEquals(FittedFile(name, ""), fittedFile(name, "and 2 more", "+150", atMost(45)))
    val cut = fittedFile(name, "and 2 more", "+150", atMost(25))
    assertEquals(FittedFile("2026-12-10…design.md", ""), cut)
    assertEquals(25, "${cut.name} +150".length)
    assertEquals(FittedFile("a.md", ""), fittedFile("a.md", "", "", atMost(4)))
    // Not even the counts fit: the mark of a cut name stays.
    assertEquals(FittedFile("…", ""), fittedFile(name, "", "+150", atMost(2)))
  }

  @Test
  fun `the room of the tail is what a quiet row gives it, less a little`() {
    assertEquals(144, tailRoom(344, name = 80, end = 60, pad = 8, icon = 16, gap = 8))
    assertEquals(0, tailRoom(100, name = 80, end = 60, pad = 8, icon = 16, gap = 8))
    // With no end there is no gap before it.
    assertEquals(212, tailRoom(344, name = 80, end = 0, pad = 8, icon = 16, gap = 8))
  }

  // --- what a screen reader hears (Task 14) ----------------------------------------------------------------------------

  @Test
  fun `a screen reader hears who checks, what, how it stands, the time and whether the row is open`() {
    val words = agentWords(rows(tool("c", "Codex review of 1cd3e8c7af", "think", ToolStatus.RUNNING, toolName = "Agent", subject = "codex:codex-rescue"), running = true, now = 12_000).single() as WorkRow.Agent)
    val tail = fittedRest(words.rest, words.state) { true }
    assertEquals("· Codex review of 1cd3e8c7af · running", tail)
    assertEquals("Codex check, · Codex review of 1cd3e8c7af · running, 11s, collapsed", j3.ui.quietRowSaid(words.words, tail, words.fact, expanded = false))
    assertEquals("Codex check, · Codex review of 1cd3e8c7af · running, 11s, expanded", j3.ui.quietRowSaid(words.words, tail, words.fact, expanded = true))
  }

  @Test
  fun `a row says whether it is open only when it opens something in place`() {
    assertEquals(false, rowExpanded(opens = true, elsewhere = false, open = false))
    assertEquals(true, rowExpanded(opens = true, elsewhere = false, open = true))
    assertNull(rowExpanded(opens = false, elsewhere = false, open = false))
    // The row of a skill opens the file of the skill in a tab.
    assertNull(rowExpanded(opens = true, elsewhere = true, open = true))
  }

  // --- what the agent says between steps (Task 16) ---------------------------------------------------------------------

  @Test
  fun `a note keeps room at its right for each action that it can have`() {
    assertEquals(70, noteGutter(agentRowOffer(hovered = true, focused = false, sendTo = true).size))
    assertEquals(22, noteGutter(agentRowOffer(hovered = true, focused = false, sendTo = false).size))
    assertEquals(0, noteGutter(0))
    assertEquals(88, noteGutter(3, size = 28))
  }
}
