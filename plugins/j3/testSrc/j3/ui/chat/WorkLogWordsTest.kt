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
      RowWords(RowIcon.TERMINAL, "Running", mono = "git status", fact = "0:24", strong = true),
      words(tool("1", "git status", status = ToolStatus.RUNNING), running = true),
    )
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
    val lines = opened(
      tool("1", "git clone --depth 1 https://example.com/acme/adapter.git", ms = 9_000, description = "Fetch the adapter's source"),
      tool("2", "ls ~/XcodeProjects | rg -i adapter", ms = 200, description = "Look for a local copy"),
      tool("3", "mkdir -p /tmp/j3-spike/work", ms = 100, description = "Make a scratch folder"),
      tool("4", "cd .."),
    )
    assertEquals(
      listOf(
        OpenedLine("t1-tool-1", "Fetch the adapter's source", "git clone --depth 1 https://example.com/acme/adapter.git", "", "9.0s", null),
        OpenedLine("t1-tool-2", "Look for a local copy", "ls ~/XcodeProjects | rg -i adapter", "", "0.2s", null),
        OpenedLine("t1-tool-3", "Make a scratch folder", "mkdir -p /tmp/j3-spike/work", "", "0.1s", null),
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
}
