package j3.ui.chat

import j3.agents.FileDiff
import j3.agents.PermissionChoice
import j3.agents.ToolStatus
import j3.permissions.PermissionMode
import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WorkLogTest {
  private val dir = "/Users/me/work/j3"
  private val home = "/Users/me"
  private val choices = listOf(PermissionChoice("always", "Always allow", true, once = false), PermissionChoice("allow", "Allow", true), PermissionChoice("reject", "Reject", false))

  private fun tool(
    id: String, title: String, kind: String, status: ToolStatus = ToolStatus.DONE, ms: Long? = 300, paths: List<String> = emptyList(),
    parent: String? = null, diff: FileDiff? = null, exit: Int? = null, interrupted: Boolean = false, toolName: String? = null, output: String? = null,
    description: String? = null,
  ) = TranscriptItem.ToolCall(
    "t1-tool-$id", title, kind, status, output, diff, paths, startedAt = ms?.let { 1_000 },
    endedAt = ms?.takeIf { status == ToolStatus.DONE || status == ToolStatus.FAILED }?.let { 1_000 + it },
    parent = parent?.let { "t1-tool-$it" }, toolName = toolName, exitCode = exit, interrupted = interrupted, description = description,
  )

  private fun perm(id: String, chosen: String?, resolved: Boolean = true, automatic: Boolean = false, mode: PermissionMode? = null) =
    TranscriptItem.Permission("perm-$id", "t1-tool-$id", "Run it?", choices, chosen, resolved, automatic, mode = mode)

  private fun say(n: Int, text: String) = TranscriptItem.AgentMessage("t1-m$n", text)

  private fun log(vararg items: TranscriptItem, running: Boolean = false, now: Long = 43_000) = workLog(items.toList(), dir, home, now, running)

  private fun rows(vararg items: TranscriptItem, running: Boolean = false) = log(*items, running = running).second

  private fun line(item: TranscriptItem, vararg more: TranscriptItem, running: Boolean = false) = (rows(item, *more, running = running).first { it is WorkRow.Step } as WorkRow.Step).line

  /** Rows in a few letters: `S:` say, a step's verb and target, `G:` a group's title, `A:` an agent with its children, `ASK`. */
  private fun shape(rows: List<WorkRow>): List<String> = rows.map { row ->
    when (row) {
      is WorkRow.Say -> "S:${row.item.text}"
      is WorkRow.Step -> "${row.line.verb} ${row.line.target}".trim()
      is WorkRow.Group -> "G:${row.title}"
      is WorkRow.Agent -> "A:${row.line.verb} ${row.line.target}${shape(row.children)}"
      is WorkRow.Agents -> "AS:${row.title}${shape(row.agents)}"
      is WorkRow.Ask -> "ASK"
      is WorkRow.Plan -> "PLAN"
    }
  }

  @Test
  fun `a step a rule answered says so, refused by the project's rule with how often, allowed by the user's rule`() {
    val refused = perm("1", "reject", automatic = true, mode = PermissionMode.FULL_ACCESS).copy(rule = j3.permissions.rules.RuleMark(j3.permissions.rules.RuleKind.NEVER, "git stash*", 3))
    val stash = line(tool("1", "git stash list", "execute", ToolStatus.FAILED), refused)
    assertEquals(StepEnd.REJECTED to "refused by a rule · 3rd time in this thread", stash.end to stash.note)
    val allowed = perm("1", "allow", automatic = true, mode = PermissionMode.SUPERVISED).copy(rule = j3.permissions.rules.RuleMark(j3.permissions.rules.RuleKind.ALLOW, "gradlew test*"))
    assertEquals("allowed by your rule gradlew test*", line(tool("1", "./gradlew test", "execute"), allowed).note)
    // A card a rule only asked is answered by the user: said as any answer.
    val asked = perm("1", "allow").copy(rule = j3.permissions.rules.RuleMark(j3.permissions.rules.RuleKind.ASK, "git push*"))
    assertEquals("allowed", line(tool("1", "git push", "execute"), asked).note)
    assertTrue(stepDetail(tool("1", "git stash list", "execute", ToolStatus.FAILED), refused).footer.endsWith("refused by a rule · 3rd time in this thread"))
  }

  @Test
  fun `a tool row draws the characters that are not drawn by their number, as the card does`() {
    assertEquals("Ran" to "rm -rf b⟨U+00AD⟩uild", line(tool("1", "rm -rf b\u00ADuild", "execute")).let { it.verb to it.target })
    assertEquals("Fetch ⟨U+202E⟩the page", line(tool("1", "Fetch \u202Ethe page", "other")).verb)
    // A path too.
    assertEquals("src/a⟨U+200B⟩.kt", line(tool("1", "Read", "read", paths = listOf("$dir/src/a\u200B.kt"))).target)
  }

  @Test
  fun `the verb says the kind and how the step ended`() {
    assertEquals("Ran" to "make test", line(tool("1", "make test", "execute")).let { it.verb to it.target })
    assertEquals("Running", line(tool("1", "make test", "execute", ToolStatus.RUNNING), running = true).verb)
    assertEquals("Running", line(tool("1", "make test", "execute", ToolStatus.PENDING), running = true).verb)
    assertEquals("Failed", line(tool("1", "make test", "execute", ToolStatus.FAILED)).verb)
    assertEquals("Rejected", line(tool("1", "make test", "execute", ToolStatus.FAILED), perm("1", "reject")).verb)
    assertEquals("Read" to "src/a.kt", line(tool("1", "Read a.kt", "read", paths = listOf("$dir/src/a.kt"))).let { it.verb to it.target })
    assertEquals("Edited", line(tool("1", "Edit", "edit", diff = FileDiff("$dir/a", "x", "y"))).verb)
    assertEquals("Wrote", line(tool("1", "Write", "edit", diff = FileDiff("$dir/a", null, "y"))).verb)
    assertEquals("Deleted", line(tool("1", "Delete", "delete", paths = listOf("$dir/a"))).verb)
    assertEquals("Searched" to "grep -rn x", line(tool("1", "grep -rn x", "search")).let { it.verb to it.target })
    assertEquals("Thought" to "Looking.", line(TranscriptItem.Thought("t1-th1", "\nLooking.\nMore.")).let { it.verb to it.target })
    // A tool j3 does not know: what the agent calls it.
    assertEquals(Triple(StepKind.OTHER, "Fetch the page", ""), line(tool("1", "Fetch the page", "other")).let { Triple(it.kind, it.verb, it.target) })
    assertEquals("Subagent failed", (rows(tool("1", "Rebuild", "other", ToolStatus.FAILED, toolName = "Task")).single() as WorkRow.Agent).line.verb)
  }

  @Test
  fun `a step is never done while it runs, never allowed when it was rejected, and has no clock after the turn`() {
    val open = tool("1", "make", "execute", ToolStatus.RUNNING)
    assertEquals(StepEnd.RUNNING to "0:42", line(open, running = true).let { it.end to it.meta })
    // The turn is over and nobody closed the call, as in an old transcript: no clock, and it is not called done.
    assertEquals(Triple(StepEnd.INTERRUPTED, "Interrupted", "interrupted"), line(open).let { Triple(it.end, it.verb, it.meta) })
    val cut = tool("1", "make", "execute", ToolStatus.FAILED, ms = 12_000, interrupted = true)
    assertEquals(Triple(StepEnd.INTERRUPTED, "Interrupted", "interrupted · 12s"), line(cut).let { Triple(it.end, it.verb, it.meta) })
    // Rejected, and the turn's end closed the call as interrupted: it was rejected.
    assertEquals(StepEnd.REJECTED to "rejected by you", line(cut, perm("1", "reject")).let { it.end to it.note })
    assertEquals(StepEnd.REJECTED, line(tool("1", "make", "execute", ToolStatus.PENDING), perm("1", "reject"), running = true).end)
    // A call that waits for its answer is not running, and the clock is not the user's.
    val waiting = line(tool("1", "make", "execute", ToolStatus.PENDING), perm("1", null, resolved = false), running = true)
    assertEquals(listOf("Waiting", "", "needs you"), listOf(waiting.verb, waiting.meta, waiting.note))
  }

  @Test
  fun `the meta says ok or the exit code and then the time, the time alone when no exit code is known, and a fact that is missing is left out`() {
    assertEquals("0.3s", line(tool("1", "ls", "execute")).meta)
    assertEquals("12s", line(tool("1", "ls", "execute", ms = 12_400)).meta)
    assertEquals("3m 12s", line(tool("1", "ls", "execute", ms = 192_000)).meta)
    assertEquals("exit 1 · 3m 12s", line(tool("1", "ls", "execute", ToolStatus.FAILED, ms = 192_000, exit = 1)).meta)
    assertEquals("ok · 41s", line(tool("1", "ls", "execute", exit = 0, ms = 41_000)).meta)
    assertEquals("ok", line(tool("1", "ls", "execute", exit = 0, ms = null)).meta)
    // The colour of the meta goes by the exit code the line carries.
    assertEquals(listOf(0, 1, null), listOf(line(tool("1", "ls", "execute", exit = 0)), line(tool("1", "ls", "execute", exit = 1)), line(tool("1", "ls", "execute"))).map { it.exitCode })
    // A command that was cut off did not end well, whatever code it left.
    assertEquals("interrupted · 0.3s", line(tool("1", "ls", "execute", ToolStatus.FAILED, exit = 0, interrupted = true)).meta)
    assertEquals("", line(tool("1", "ls", "execute", ms = null)).meta)
    assertEquals("", line(tool("1", "ls", "execute", ToolStatus.RUNNING, ms = null), running = true).meta)
    assertEquals("", line(TranscriptItem.ToolCall("t1-tool-1", "ls", "execute", ToolStatus.DONE, startedAt = 9, endedAt = 3)).meta)
  }

  @Test
  fun `a step has its time alone beside its meta, and none while it waits for the user`() {
    assertEquals("ok · 0.3s" to "0.3s", line(tool("1", "ls", "execute", exit = 0)).let { it.meta to it.time })
    assertEquals("exit 1 · 12s" to "12s", line(tool("1", "ls", "execute", ToolStatus.FAILED, ms = 12_000, exit = 1)).let { it.meta to it.time })
    assertEquals("12s", line(tool("1", "ls", "execute", ToolStatus.FAILED, ms = 12_000, interrupted = true)).time)
    val running = (log(tool("1", "ls", "execute", ToolStatus.RUNNING), running = true, now = 25_000).second.single() as WorkRow.Step).line
    assertEquals("0:24", running.time)
    assertEquals("", line(tool("1", "git push", "execute", ToolStatus.PENDING), perm("1", null, resolved = false), running = true).time)
    assertEquals("", line(tool("1", "git push", "execute"), perm("1", "reject")).time)
    assertEquals("", line(tool("1", "ls", "execute", ms = null)).time)
    assertEquals("", line(TranscriptItem.Thought("t1-th1", "Looking.")).time)
  }

  @Test
  fun `a read and an edit carry the path of their first file and the count of the others`() {
    val read = line(tool("1", "Read", "read", paths = listOf("$dir/docs/notes.md", "/etc/hosts", "$dir/b.kt")))
    assertEquals(listOf("docs/notes.md", 2, 1, "docs/notes.md +2, 1 outside"), listOf(read.path, read.others, read.outside, read.target))
    val edit = line(tool("1", "Edit", "edit", diff = FileDiff("$dir/a.kt", "x", "y")))
    assertEquals(listOf("a.kt", 0, 0), listOf(edit.path, edit.others, edit.outside))
    assertEquals("src/a⟨U+200B⟩.kt", line(tool("1", "Read", "read", paths = listOf("$dir/src/a\u200B.kt"))).path)
    // No file is named, and a command that names files is no read.
    assertNull(line(tool("1", "Read something", "read")).path)
    assertEquals(null to 0, line(tool("1", "cat a b", "execute", paths = listOf("$dir/a", "$dir/b"))).let { it.path to it.others })
    // Of a path too long to show the end stays: there is the name of the file.
    val long = line(tool("1", "Read", "read", paths = listOf("$dir/" + "folder/".repeat(100) + "Clone.kt"))).path!!
    assertTrue(long.startsWith("…") && long.endsWith("folder/Clone.kt") && long.length == 161, long)
    val huge = line(tool("1", "Read", "read", paths = listOf("/" + "a/".repeat(1_000_000) + "b.kt"))).path!!
    assertTrue(huge.endsWith("/b.kt") && huge.length == 161, huge)
  }

  @Test
  fun `a command carries what it is for, and no other step does`() {
    assertEquals("Look for a local copy", line(tool("1", "ls", "execute", description = "Look for a local copy")).description)
    assertEquals("Look⟨U+00AD⟩ here", line(tool("1", "ls", "execute", description = "Look\u00AD here")).description)
    assertNull(line(tool("1", "ls", "execute")).description)
    assertNull(line(tool("1", "Read", "read", paths = listOf("$dir/a"), description = "Read it")).description)
  }

  @Test
  fun `each step opens but the answer of a request whose call is not in the turn`() {
    assertTrue(line(tool("1", "ls", "execute")).opens)
    assertTrue(line(TranscriptItem.Thought("t1-th1", "Looking.")).opens)
    assertFalse(line(perm("ghost", "reject")).opens)
  }

  @Test
  fun `an answered request is a note on its step and no row of its own`() {
    val run = tool("1", "ls", "execute")
    assertEquals(listOf("Ran ls"), shape(rows(run, perm("1", "allow"))))
    assertEquals("allowed", line(run, perm("1", "allow")).note)
    assertEquals("allowed · always", line(run, perm("1", "always")).note)
    assertEquals("allowed automatically · Auto", line(run, perm("1", "allow", automatic = true, mode = PermissionMode.AUTO)).note)
    assertEquals("allowed automatically", line(run, perm("1", "allow", automatic = true)).note)
    assertEquals("dismissed", line(run, perm("1", null)).note)
    assertNull(line(run).note)
    // The call it was about is not here: the answer keeps a line, and a rejection is one.
    val alone = rows(perm("ghost", "reject")).single() as WorkRow.Step
    assertEquals(Triple(StepEnd.REJECTED, "Rejected", "rejected by you"), Triple(alone.line.end, alone.line.verb, alone.line.note))
  }

  @Test
  fun `an open request is a row of its own in its place and nothing is grouped across it`() {
    val asked = rows(tool("1", "ls", "execute"), tool("2", "git push", "execute", ToolStatus.PENDING), perm("2", null, resolved = false), running = true)
    assertEquals(listOf("Ran ls", "Waiting git push", "ASK"), shape(asked))
    assertEquals("perm-2", ((asked[2] as WorkRow.Ask).item).key)
    // Asked about a call nobody announced.
    assertEquals(listOf("ASK"), shape(rows(perm("ghost", null, resolved = false), running = true)))
    assertEquals(listOf("ASK"), shape(outsideFold(asked)))
  }

  @Test
  fun `two or more finished steps of one kind in a row are one group`() {
    val grouped = rows(
      tool("1", "ls -la", "execute"), tool("2", "git log --oneline", "execute", ms = 500), perm("2", "always"), tool("3", "/usr/bin/cat a", "execute", ms = 400),
      tool("4", "Read", "read", paths = listOf("$dir/docs/a.md")), tool("5", "Read", "read", paths = listOf("$dir/b.md")),
      TranscriptItem.Thought("t1-th1", "a"), TranscriptItem.Thought("t1-th2", "b"), TranscriptItem.Thought("t1-th3", "c"),
      tool("6", "one", "search"),
    )
    assertEquals(listOf("G:Ran 3 commands", "G:Read 2 files", "G:Thought ×3", "Searched one"), shape(grouped))
    val commands = grouped[0] as WorkRow.Group
    assertEquals(listOf("group:t1-tool-1", StepKind.COMMAND, "1.2s", 3, false),
                 listOf(commands.key, commands.kind, commands.meta, commands.steps.size, commands.forcedOpen))
    assertEquals("allowed · always", commands.steps[1].note)
  }

  @Test
  fun `a group's total is said only when every step's time is known`() {
    val group = rows(tool("1", "ls", "execute"), tool("2", "ls", "execute", ms = null)).single() as WorkRow.Group
    assertEquals("", group.meta)
  }

  @Test
  fun `edits, what the agent says, and steps that failed, were rejected or still run are never in a group`() {
    val edit = { id: String -> tool(id, "Edit", "edit", diff = FileDiff("$dir/$id", "a", "b")) }
    assertEquals(listOf("Edited 1", "Edited 2"), shape(rows(edit("1"), edit("2"))))
    assertEquals(listOf("Ran a", "S:Now b.", "Ran b"), shape(rows(tool("1", "a", "execute"), say(1, "Now b."), tool("2", "b", "execute"))))
    assertEquals(
      listOf("Ran a", "Failed b", "G:Ran 2 commands", "Rejected e", "Ran f", "Running g"),
      shape(rows(
        tool("1", "a", "execute"), tool("2", "b", "execute", ToolStatus.FAILED), tool("3", "c", "execute"), tool("4", "d", "execute"),
        tool("5", "e", "execute", ToolStatus.FAILED), perm("5", "reject"), tool("6", "f", "execute"), tool("7", "g", "execute", ToolStatus.RUNNING),
        running = true,
      )),
    )
    assertEquals(listOf("Ran a", "PLAN", "Ran b"), shape(rows(tool("1", "a", "execute"), TranscriptItem.Plan("t1-plan", emptyList()), tool("2", "b", "execute"))))
  }

  @Test
  fun `the target is one line, cut at 160 characters, with nothing in it that is not seen`() {
    val long = line(tool("1", "x".repeat(2_000_000), "execute"))
    assertEquals(161, long.target.length)
    assertTrue(long.target.endsWith("…"))
    assertEquals("npm test⏎&& rm -rf build", line(tool("1", "npm test\r\n&& rm -rf build", "execute")).target)
    // A control character by its number, as the card shows it; a tab is a space.
    assertEquals("echo ⟨U+001B⟩[31m a b", line(tool("1", "echo \u001B[31m a\tb", "execute")).target)
    // Characters that turn the writing round, and ones of no width, are gone.
    // Characters that turn the writing or are not seen are named by their number, not dropped: the row hides nothing.
    assertEquals("cat ⟨U+202E⟩exe⟨U+2066⟩.⟨U+200B⟩txt⟨U+2069⟩", line(tool("1", "cat \u202Eexe\u2066.\u200Btxt\u2069", "execute")).target)
    assertEquals("ls ~/x ~ /Users/meme", line(tool("1", "ls /Users/me/x /Users/me /Users/meme", "execute")).target)
    assertEquals("echo hello", line(tool("1", "`echo hello`", "execute")).target)
    assertEquals("echo hello", line(tool("1", "Run echo hello", "execute")).target)
    assertEquals("src/a.kt", line(tool("1", "Read src/a.kt", "read")).target)
  }

  @Test
  fun `a great many invisible characters do not make the work longer than the limit allows`() {
    assertEquals("…", plain("​".repeat(2_000_000), 160, oneLine = true))
    assertEquals("ab", plain("a​b", 160, oneLine = true))
    assertEquals("a\n\tb", plain("a\r\n\tb", 160, oneLine = false))
    // Not cut in the middle of one character.
    assertEquals("a…", plain("a😀b", 2, oneLine = true))
  }

  @Test
  fun `a path inside the folder is said from the folder, one under home with a tilde, any other in full`() {
    assertEquals("src/a.kt", shownPath("$dir/src/a.kt", dir, home))
    assertEquals("~/notes/a.md", shownPath("/Users/me/notes/a.md", dir, home))
    assertEquals("/etc/hosts", shownPath("/etc/hosts", dir, home))
    assertEquals("~", shownPath("/Users/me", dir, home))
    assertEquals("~/work/j3", shownPath(dir, dir, home))
    assertEquals("src/a.kt", shownPath("$dir/./src//x/../a.kt", "$dir/", home))
    assertEquals("~/x", shownPath("/Users/me/x", null, home))
    assertEquals("/Users/me/x", shownPath("/Users/me/x", null, ""))
  }

  @Test
  fun `a path that leaves the folder is never shown as if it were in it`() {
    assertEquals("/etc/hosts", shownPath("$dir/../../../../etc/hosts", dir, home))
    assertEquals("~/work/j3-other/a", shownPath("$dir/../j3-other/a", dir, home))
    // A neighbour whose name begins like the folder's.
    assertEquals("~/work/j3-other/a", shownPath("/Users/me/work/j3-other/a", dir, home))
    assertEquals("/Users/meme/a", shownPath("/Users/meme/a", dir, home))
    // A path from the folder is worked out from the folder; without a folder it is said as given.
    assertEquals("~/etc/hosts", shownPath("../../etc/hosts", dir, home))
    assertEquals("/etc/hosts", shownPath("../../../../etc/hosts", dir, home))
    assertEquals("src/a.kt", shownPath("src/a.kt", dir, home))
    assertEquals("../x", shownPath("../x", null, home))
    for (path in listOf("$dir/../../../../etc/hosts", "$dir/../x", "/etc/hosts", "/Users/me/work/j3x/a")) {
      val shown = shownPath(path, dir, home)
      assertTrue(shown.startsWith("/") || shown.startsWith("~"), shown)
      assertFalse(shown.contains(".."), shown)
    }
    assertEquals("/etc/hosts", line(tool("1", "Edit", "edit", paths = listOf("$dir/../../../../etc/hosts"))).target)
    // The other files a step names are counted, and the ones outside the folder are said to be outside.
    assertEquals("src/a.kt +2, 1 outside", line(tool("1", "Read", "read", paths = listOf("$dir/src/a.kt", "/b", "$dir/c"))).target)
    assertEquals("src/a.kt +1", line(tool("1", "Read", "read", paths = listOf("$dir/src/a.kt", "$dir/c"))).target)
  }

  @Test
  fun `an edit says the lines it added and removed and can open its diff`() {
    val edited = line(tool("1", "Edit", "edit", diff = FileDiff("$dir/a", "one\ntwo\nthree\n", "one\n2\nthree\nfour\n")))
    assertEquals(Triple(2, 1, true), Triple(edited.added, edited.removed, edited.canOpenDiff))
    assertEquals(2 to 0, lineCounts(FileDiff("a", null, "a\nb\n")))
    assertEquals(0 to 0, lineCounts(FileDiff("a", "a\nb", "a\nb")))
    assertEquals(0 to 2, lineCounts(FileDiff("a", "a\nb\n", "")))
    assertEquals(1 to 1, lineCounts(FileDiff("a", "a\nb\nc", "a\nc\nb")))
    // Too large to count at a small cost: no number, not a wrong one.
    assertNull(lineCounts(FileDiff("a", "x\n".repeat(150_000), "y\n".repeat(150_000))))
    val distinct = { c: Char -> (1..1000).joinToString("\n") { "$c$it" } }
    assertNull(lineCounts(FileDiff("a", distinct('a'), distinct('b'))))
    val none = line(tool("1", "Read", "read", paths = listOf("$dir/a")))
    assertEquals(Triple(null, null, false), Triple(none.added, none.removed, none.canOpenDiff))
  }

  private val subagents = arrayOf(
    say(1, "Handing over."),
    tool("agent-1", "Review the clone code", "other", toolName = "Task", ms = 190_000),
    tool("a1-read", "Read", "read", paths = listOf("$dir/Clone.kt"), parent = "agent-1"),
    tool("a1-run", "make test", "execute", ToolStatus.FAILED, parent = "agent-1", exit = 2),
    // Announced before its subagent.
    tool("a2-read", "Read", "read", paths = listOf("$dir/notes.txt"), parent = "agent-2"),
    tool("agent-2", "Implement the plan", "other", ToolStatus.RUNNING),
    tool("a2-run", "git status", "execute", ToolStatus.PENDING, parent = "agent-2"),
    perm("a2-run", null, resolved = false),
    tool("lost", "ls", "execute", parent = "never-came"),
  )

  @Test
  fun `a subagent's steps are under it, a child whose parent is not there stands at the top`() {
    val (head, rows) = log(*subagents, running = true)
    // The two are one group; the one that still runs comes first in it.
    assertEquals(
      listOf("S:Handing over.", "AS:2 subagents[A:Subagent Implement the plan[Read notes.txt, Waiting git status, ASK], " +
                                "A:Subagent Review the clone code[Read Clone.kt, Failed make test]]", "Ran ls"),
      shape(rows),
    )
    val group = rows[1] as WorkRow.Agents
    assertTrue(group.forcedOpen)
    val first = group.agents[1]
    val second = group.agents[0]
    assertEquals(listOf(2, false, "3m 10s"), listOf(first.steps, first.forcedOpen, first.line.meta))
    // The one with the open request opens itself.
    assertEquals(2 to true, second.steps to second.forcedOpen)
    assertEquals(listOf(StepKind.AGENT to 2, StepKind.COMMAND to 3, StepKind.READ to 2), head.counts)
    assertTrue(head.live)
  }

  @Test
  fun `a running child opens its subagent, and calls that name each other as parents are both at the top`() {
    val running = rows(tool("agent", "Task", "other", ToolStatus.RUNNING), tool("c", "make", "execute", ToolStatus.RUNNING, parent = "agent"), running = true)
    assertTrue((running.single() as WorkRow.Agent).forcedOpen)
    val done = rows(tool("agent", "Task", "other"), tool("c", "make", "execute", parent = "agent"))
    assertFalse((done.single() as WorkRow.Agent).forcedOpen)
    assertEquals(listOf("a", "b"), shape(rows(tool("a", "a", "other", parent = "b"), tool("b", "b", "other", parent = "a"))))
    assertEquals(1, rows(tool("self", "x", "execute", parent = "self")).size)
  }

  @Test
  fun `folded, a failed or rejected step stays, and a subagent with one inside, and a request that waits`() {
    val (_, rows) = log(*subagents, running = true)
    assertEquals(
      // As in their group: the one that still runs first.
      listOf("A:Subagent Implement the plan[Read notes.txt, Waiting git status, ASK]", "A:Subagent Review the clone code[Read Clone.kt, Failed make test]"),
      shape(outsideFold(rows)),
    )
    val plain = rows(
      tool("1", "a", "execute"), tool("2", "b", "execute", ToolStatus.FAILED), tool("3", "c", "execute", ToolStatus.FAILED), perm("3", "reject"),
      tool("4", "d", "execute", ToolStatus.FAILED, interrupted = true), say(1, "Done."),
    )
    assertEquals(listOf("Failed b", "Rejected c"), shape(outsideFold(plain)))
    assertEquals(emptyList<String>(), shape(outsideFold(rows(tool("1", "a", "execute"), tool("2", "b", "execute")))))
  }

  @Test
  fun `a plan review is a line that says what was chosen, never a failure`() {
    val review = tool("p", "Ready to code?", "switch_mode", ToolStatus.FAILED, ms = null)
    val kept = TranscriptItem.Permission("perm-p", "t1-tool-p", "Ready?", listOf(PermissionChoice("keep", "Keep planning", false)), "keep", true)
    assertEquals(listOf(StepEnd.DONE, "Plan", "Ready to code?", "Keep planning"), line(review, kept).let { listOf(it.end, it.verb, it.target, it.note) })
    assertEquals(emptyList<WorkRow>(), outsideFold(rows(review, kept)))
    val open = rows(review.copy(status = ToolStatus.PENDING), kept.copy(resolved = false, chosenId = null), running = true)
    assertEquals(listOf("Plan Ready to code?", "ASK"), shape(open))
    assertEquals(emptyList<Pair<StepKind, Int>>(), log(review, kept).first.counts)
  }

  @Test
  fun `the head counts the calls by kind and leaves out kinds with none`() {
    val (head, _) = log(tool("1", "a", "execute"), tool("2", "b", "execute"), tool("3", "Read", "read"), tool("4", "Edit", "edit"), TranscriptItem.Thought("t1-th1", "x"))
    assertEquals(listOf(StepKind.COMMAND to 2, StepKind.READ to 1, StepKind.EDIT to 1), head.counts)
    assertEquals("Worked" to false, head.title to head.live)
    assertEquals("Working", log(running = true).first.title)
  }

  @Test
  fun `an opened command of an older thread is shown and copied without the fence`() {
    val old = tool("1", "ls", "execute", toolName = "Bash", output = "```console\na\nb\n```")
    assertEquals("a\nb", stepDetail(old, null).output)
    assertEquals("a\nb", openedStep(listOf(old), old.key)?.output)
    assertEquals("```\na\n```", stepDetail(tool("2", "x", "other", output = "```\na\n```"), null).output)
  }

  @Test
  fun `an opened step has the whole command, the last twelve lines of output and how it ended`() {
    val output = (1..58).joinToString("\n") { "line $it" } + "\n"
    val detail = stepDetail(tool("1", "ls -la;\ngit status", "execute", exit = 0, ms = 400, output = output), perm("1", "always"))
    assertEquals("ls -la;\ngit status", detail.command)
    assertEquals((47..58).joinToString("\n") { "line $it" }, detail.output)
    assertEquals(46, detail.moreLines)
    assertEquals("exit 0 · 0.4s · allowed by you · Always allow", detail.footer)
    val short = stepDetail(tool("1", "ls", "execute", ms = null, output = "a\nb"), null)
    assertEquals(listOf("a\nb", 0, ""), listOf(short.output, short.moreLines, short.footer))
    assertEquals(listOf(null, 0), stepDetail(tool("1", "ls", "execute"), null).let { listOf(it.output, it.moreLines) })
    assertEquals("exit 1 · 0.3s · rejected by you", stepDetail(tool("1", "ls", "execute", ToolStatus.FAILED, exit = 1), perm("1", "reject")).footer)
    assertEquals("interrupted · 0.3s", stepDetail(tool("1", "ls", "execute", ToolStatus.FAILED, interrupted = true), null).footer)
  }

  @Test
  fun `a command that completed with an exit code that is not zero failed`() {
    val bad = tool("2", "make test", "execute", exit = 2)
    assertEquals(Triple(StepEnd.FAILED, "Failed", "exit 2 · 0.3s"), line(bad).let { Triple(it.end, it.verb, it.meta) })
    assertEquals(StepEnd.DONE, line(tool("2", "make test", "execute", exit = 0)).end)
    // A refusal is still said first.
    assertEquals(StepEnd.REJECTED, line(bad, perm("2", "reject")).end)
    // It joins no group, a fold does not hide it, and its subagent counts it.
    val rows = rows(tool("1", "ls", "execute"), bad, tool("3", "pwd", "execute"))
    assertEquals(listOf("Ran ls", "Failed make test", "Ran pwd"), shape(rows))
    assertEquals(listOf("Failed make test"), shape(outsideFold(rows)))
    val agent = rows(tool("a", "Rebuild", "other", toolName = "Task"), tool("a1", "make", "execute", exit = 1, parent = "a"), tool("a2", "ls", "execute", parent = "a")).single() as WorkRow.Agent
    assertEquals("1 failed", agent.line.note)
  }

  @Test
  fun `the last lines of an output are looked for in its end only`() {
    class Watched(val text: String) : CharSequence by text {
      var lowest = Int.MAX_VALUE
      override fun get(index: Int): Char {
        lowest = minOf(lowest, index)
        return text[index]
      }
    }
    val one = Watched("x".repeat(1_000))
    assertEquals(900, tailStart(one, 900, 1_000, 12))
    assertTrue(one.lowest >= 900, "looked at ${one.lowest}")
    val lines = Watched("a\nb\nc\nd")
    assertEquals(4, tailStart(lines, 0, 7, 2))
    assertEquals(0, tailStart(lines, 0, 7, 12))
    assertEquals(3, tailStart(lines, 3, 7, 12))
  }

  @Test
  fun `a huge command and a huge output are cut before they are drawn`() {
    val detail = stepDetail(tool("1", "x".repeat(2_000_000), "execute", output = "y".repeat(2_000_000) + "\n‮end\u0007"), null)
    assertEquals(8_001, detail.command.length)
    assertTrue(detail.output!!.length <= 8_002, "${detail.output!!.length}")
    assertTrue(detail.output!!.endsWith("end␇"))
  }

  @Test
  fun `a thousand steps are rows at once`() {
    val items = (1..1000).map { tool("$it", "x".repeat(100_000), if (it % 7 == 0) "edit" else "execute") }
    val started = System.nanoTime()
    val (head, rows) = workLog(items, dir, home, 0, running = false)
    assertEquals(1000, head.counts.sumOf { it.second })
    assertTrue(rows.isNotEmpty())
    assertTrue((System.nanoTime() - started) / 1_000_000 < 2_000)
  }

  @Test
  fun `a rejected step is rejected even when the agent calls it completed`() {
    val done = tool("2", "git push", "execute")
    assertEquals(listOf(StepEnd.REJECTED, "Rejected", "", "rejected by you"), line(done, perm("2", "reject")).let { listOf(it.end, it.verb, it.meta, it.note) })
    val rows = rows(tool("1", "ls", "execute"), done, perm("2", "reject"), tool("3", "ls", "execute"))
    assertEquals(listOf("Ran ls", "Rejected git push", "Ran ls"), shape(rows))
    assertEquals(listOf("Rejected git push"), shape(outsideFold(rows)))
  }

  @Test
  fun `a subagent that ended well says how many of its steps did not`() {
    val agent = rows(
      tool("agent", "Review", "other"), tool("a", "make", "execute", ToolStatus.FAILED, parent = "agent"), tool("b", "ls", "execute", parent = "agent"),
      tool("c", "push", "execute", ToolStatus.FAILED, parent = "agent"), perm("c", "reject"),
    ).single() as WorkRow.Agent
    assertEquals("2 failed", agent.line.note)
    assertNull((rows(tool("agent", "Review", "other"), tool("b", "ls", "execute", parent = "agent")).single() as WorkRow.Agent).line.note)
  }

  @Test
  fun `a huge title or path is cut before anything is done with it`() {
    val wrapped = line(tool("1", "`" + "x".repeat(2_000_000) + "`", "execute")).target
    assertEquals("x".repeat(160) + "…", wrapped)
    assertEquals("y".repeat(160) + "…", line(tool("1", "Run " + "y".repeat(2_000_000), "execute")).target)
    val path = "/" + "a/".repeat(1_000_000)
    org.junit.jupiter.api.Assertions.assertSame(path, shownPath(path, dir, home))
    assertEquals("/" + "a/".repeat(80).dropLast(1) + "…", line(tool("1", "Read", "read", paths = listOf(path))).target)
    assertEquals(listOf("Ran ls"), shape(rows(TranscriptItem.AgentMessage("t1-m1", " \n"), tool("1", "ls", "execute"))))
  }

  @Test
  fun `a change of the last line break only is not counted as nothing`() {
    assertNull(lineCounts(FileDiff("a", "a", "a\n")))
    assertNull(lineCounts(FileDiff("a", "a\nb\n", "a\nc")))
    assertEquals(0 to 0, lineCounts(FileDiff("a", "a\n", "a\n")))
  }

  @Test
  fun `of a very long output only the end is looked at, and the lines above it are not counted`() {
    val detail = stepDetail(tool("1", "make", "execute", output = "line\n".repeat(400_000) + "last\n\n"), null)
    assertEquals(-1, detail.moreLines)
    assertEquals("line\n".repeat(11) + "last", detail.output)
    assertEquals(46, stepDetail(tool("1", "make", "execute", output = (1..58).joinToString("\n") { "l$it" }), null).moreLines)
  }

  @Test
  fun `the head says how many files were read and edited, not how many calls did it`() {
    val a = FileDiff("$dir/a.kt", "x", "y")
    val (head, _) = log(
      tool("1", "Edit", "edit", diff = a, paths = listOf("$dir/a.kt")), tool("2", "Edit", "edit", diff = a.copy(after = "z")), tool("3", "Edit", "edit", paths = listOf("$dir/b.kt", "$dir/c.kt")),
      tool("4", "Read", "read", paths = listOf("$dir/a.kt", "$dir/b.kt")), tool("5", "Read", "read", paths = listOf("$dir/b.kt")), tool("6", "Read something", "read"),
      tool("7", "ls", "execute", paths = listOf("$dir/a.kt")), tool("8", "ls", "execute"),
    )
    // Calls, as before.
    assertEquals(listOf(StepKind.COMMAND to 2, StepKind.READ to 3, StepKind.EDIT to 3), head.counts)
    // Said: three files edited (a, b, c), three read (a, b, and the one that was not named), two commands.
    assertEquals(listOf(StepKind.COMMAND to 2, StepKind.READ to 3, StepKind.EDIT to 3), head.said)
    val (again, _) = log(tool("1", "Edit", "edit", diff = a), tool("2", "Edit", "edit", diff = a.copy(after = "z")), tool("3", "Read", "read", paths = listOf("$dir/a.kt", "$dir/b.kt")))
    assertEquals(listOf(StepKind.READ to 2, StepKind.EDIT to 1), again.said)
    assertEquals(listOf(StepKind.READ to 1, StepKind.EDIT to 2), again.counts)
  }

  @Test
  fun `a file named in two ways is one file, a long list of files is counted, and a path too long to work on is one file of its call`() {
    val (head, _) = log(
      tool("1", "Edit", "edit", diff = FileDiff("$dir/src/a.kt", "x", "y"), paths = listOf("src/a.kt")),
      tool("2", "Edit", "edit", paths = listOf("./src/a.kt", "$dir/src/../src/a.kt")),
      tool("3", "Read", "read", paths = (1..120).map { "$dir/f$it.kt" }),
      tool("4", "Read", "read", paths = listOf("f1.kt", "x".repeat(5_000), "y".repeat(5_000))),
      tool("5", "Read", "read", paths = listOf("x".repeat(5_000))),
    )
    // 120 files, and one for each of the two calls that name a path that is not worked on.
    assertEquals(listOf(StepKind.READ to 122, StepKind.EDIT to 1), head.said)
  }

  // --- a step of a background subagent that still runs (part 34, Task 20) -----------------------------------------------

  private fun behindRow(state: j3.threads.BackgroundState) = mapOf(
    "t1-tool-a" to BackgroundRow("agent-1", "Wait and say ok", 1_000, state, null, null, "", "s", j3.threads.BackgroundKind.SUBAGENT, "t1-tool-a"),
  )

  @Test
  fun `a Codex launch with no reported steps shows the child clock and eventual answer instead of the receipt`() {
    val launcher = tool("a", "Start subagent emptysearch", "other", ms = 0)
    val child = behindRow(j3.threads.BackgroundState.RUNNING).values.single().copy(command = "emptysearch", codex = true)
    fun row(work: BackgroundRow) = workLog(listOf(launcher), dir, home, 43_000, running = true,
                                           behind = mapOf(launcher.key to work)).second.single() as WorkRow.Agent
    val active = row(child)
    assertTrue(runs(active))
    assertEquals("emptysearch", agentWords(active).rest)
    assertEquals("42s", active.time)
    assertNull(openedAgent(active, false).answer)
    val done = row(child.copy(state = j3.threads.BackgroundState.FINISHED, endedAt = 16_000, answer = "No matches"))
    assertFalse(runs(done))
    assertEquals("15s", done.time)
    assertEquals("No matches", openedAgent(done, false).answer)
  }

  @Test
  fun `one Codex call launching two children keeps both names, clocks and navigation keys`() {
    val launcher = tool("a", "Start subagents", "other", ms = 0)
    val child = behindRow(j3.threads.BackgroundState.RUNNING).values.single().copy(command = "first", codex = true, itemKey = "bg-1")
    val sibling = child.copy(taskId = "child-2", command = "second", itemKey = "bg-2", startedAt = 22_000)
    val behind = subagentsBehind(listOf(child, sibling), setOf(child.taskId, sibling.taskId))
    val rows = workLog(listOf(launcher), dir, home, 43_000, running = true, behind = behind).second
    val group = rows.single() as WorkRow.Agents
    assertEquals("2 subagents · 2 running", group.title)
    assertEquals(listOf("first" to "42s", "second" to "21s"), group.agents.map { it.line.target to it.time })
    assertEquals(listOf(group.key, "bg-1"), keysToOpen(rows, "bg-1"))
    assertEquals(listOf(group.key, "bg-2"), keysToOpen(rows, "bg-2"))
  }

  @Test
  fun `an open step under a background subagent that runs reads as running when no turn runs, and its subagent is open`() {
    val launcher = tool("a", "Wait and say ok", "think", toolName = "Agent")
    val step = tool("c1", "sleep 12", "execute", status = ToolStatus.PENDING, parent = "a")
    val deeper = tool("c2", "ls", "execute", status = ToolStatus.PENDING, parent = "c1")
    fun agentRow(behind: Map<String, BackgroundRow>, vararg items: TranscriptItem) =
      workLog(items.toList(), dir, home, 43_000, running = false, behind = behind).second.single() as WorkRow.Agent
    val running = agentRow(behindRow(j3.threads.BackgroundState.RUNNING), launcher, step)
    val line = (running.children.single() as WorkRow.Step).line
    assertEquals(StepEnd.RUNNING, line.end)
    assertEquals("Running", line.verb)
    // The step has its clock: 42 s since its start.
    assertEquals("0:42", line.meta)
    assertTrue(running.forcedOpen)
    // The chat counts the seconds of that step.
    assertTrue(hasClock(listOf(running)))
    // A step of a step is under the same subagent.
    val nested = agentRow(behindRow(j3.threads.BackgroundState.RUNNING), launcher, step, deeper)
    assertTrue(nested.forcedOpen)
    // The subagent has its end, or the thread has no such background work: interrupted, as before.
    for (behind in listOf(behindRow(j3.threads.BackgroundState.FINISHED), behindRow(j3.threads.BackgroundState.GONE), emptyMap())) {
      val ended = agentRow(behind, launcher, step)
      assertEquals(StepEnd.INTERRUPTED, (ended.children.single() as WorkRow.Step).line.end, "$behind")
      assertFalse(ended.forcedOpen)
      assertFalse(hasClock(listOf(ended)))
    }
    // A step that ended is as before.
    val done = agentRow(behindRow(j3.threads.BackgroundState.RUNNING), launcher, step.copy(status = ToolStatus.DONE, endedAt = 1_300))
    assertEquals(StepEnd.DONE, (done.children.single() as WorkRow.Step).line.end)
    assertFalse(done.forcedOpen)
  }

  @Test
  fun `Codex on ca6c900031ad - a plan review of a subagent that runs reads as at work, and a folded row that stays on show keeps its clock`() {
    val launcher = tool("a", "Wait and say ok", "think", toolName = "Agent")
    val review = tool("c1", "Ready to code?", "switch_mode", status = ToolStatus.PENDING, parent = "a")
    fun agentRow(behind: Map<String, BackgroundRow>, vararg items: TranscriptItem) =
      workLog(items.toList(), dir, home, 43_000, running = false, behind = behind).second.single() as WorkRow.Agent
    val runs = behindRow(j3.threads.BackgroundState.RUNNING)
    assertEquals(StepEnd.RUNNING, (agentRow(runs, launcher, review).children.single() as WorkRow.Step).line.end)
    assertEquals(StepEnd.INTERRUPTED, (agentRow(emptyMap(), launcher, review).children.single() as WorkRow.Step).line.end)
    // Folded, the subagent stays on show for its failed step, and its open step counts its seconds there.
    val failed = tool("c2", "ls", "execute", status = ToolStatus.FAILED, parent = "a")
    val open = tool("c3", "sleep 12", "execute", status = ToolStatus.PENDING, parent = "a")
    assertTrue(clockShown(listOf(agentRow(runs, launcher, failed, open)), open = false))
    assertFalse(clockShown(listOf(agentRow(runs, launcher, open)), open = false))
    assertTrue(clockShown(listOf(agentRow(runs, launcher, open)), open = true))
  }

  @Test
  fun `Codex on the whole of 74 - a subagent whose call waits for the user waits too, as Details says`() {
    val agent = tool("a", "Check the tags", "other", ToolStatus.RUNNING, toolName = "Task")
    val child = tool("b", "npm test", "execute", ToolStatus.PENDING, parent = "a")
    fun parent(vararg more: TranscriptItem) = rows(agent, child, *more, running = true).filterIsInstance<WorkRow.Agent>().single()
    assertTrue(parent().line.runs)
    val asks = parent(perm("b", null, resolved = false))
    assertFalse(asks.line.runs)
    assertEquals("needs you", asks.line.note)
    assertEquals("waiting" to "", asks.state to asks.time, "the user's time is not the subagent's")
    assertTrue(parent(perm("b", "allow")).line.runs)
    // Nor is it counted or timed as one that runs, beside one that is done.
    val done = tool("d", "Read the notes", "other", toolName = "Task")
    fun group(vararg more: TranscriptItem) = rows(agent, child, done, *more, running = true)
    assertEquals("2 subagents · 1 running", (group().single() as WorkRow.Agents).title)
    assertTrue(hasClock(group()))
    val waits = group(perm("b", null, resolved = false))
    assertEquals("2 subagents", waits.filterIsInstance<WorkRow.Agents>().single().title)
    assertFalse(hasClock(waits))
  }

  @Test
  fun `Codex on the whole of 74 - a call whose request was left without an answer is not said to run`() {
    val call = tool("a", "npm test", "execute", ToolStatus.PENDING)
    val left = line(call, perm("a", null), running = true)
    assertEquals(StepEnd.INTERRUPTED to "Interrupted", left.end to left.verb)
    assertFalse(left.runs)
    assertEquals("dismissed", left.note)
    assertEquals("", left.time)
    val asked = line(call, perm("a", null, resolved = false), running = true)
    assertEquals("Waiting", asked.verb)
    assertEquals("Running", line(call, perm("a", "allow"), running = true).verb)
  }
}
