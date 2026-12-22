package j3.threads

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChecksTest {
  @Test
  fun `a name with a plugin in front is split at its first colon`() {
    assertEquals(PluginRef("codex", "Codex", "codex-rescue", known = true), pluginOf("codex:codex-rescue"))
    assertEquals(PluginRef("superpowers", "Superpowers", "code-reviewer", known = true), pluginOf("superpowers:code-reviewer"))
    assertEquals(PluginRef("superpowers", "Superpowers", "a:b", known = true), pluginOf("Superpowers:a:b"))
    // The marks j3 draws for the plugins it knows, by the id or by the name; none for another.
    assertEquals(listOf("Cx", "Cx", "Sp", null, null), listOf("codex", " Codex ", "superpowers", "acme-tools", "").map(::knownMark))
    // A plugin j3 has no name for is shown by its own id, with no mark.
    assertEquals(PluginRef("acme-tools", "acme-tools", "lint", known = false), pluginOf(" acme-tools:lint "))
  }

  @Test
  fun `a name without a plugin, or with an empty part, is of no plugin`() {
    for (name in listOf("Explore", "", ":", "codex:", ":rescue", " : ", "general-purpose")) assertNull(pluginOf(name), name)
  }

  @Test
  fun `odd and long names are shown clipped and without what cannot be seen`() {
    val ref = pluginOf("p\u0000l‮ug\nin:" + "r".repeat(300))!!
    assertEquals("plugin", ref.id)
    assertEquals(81, ref.role.length)
    assertTrue(ref.role.endsWith("…"))
    assertEquals(41, pluginOf("x".repeat(100) + ":a")!!.name.length)
  }

  @Test
  fun `the role is said in words`() {
    assertEquals("code reviewer", pluginOf("superpowers:code-reviewer")!!.roleWords)
    assertEquals("codex rescue", pluginOf("codex:codex_rescue")!!.roleWords)
  }

  private fun sub(kind: String?) = SubagentInfo("t1-tool-a", "Review the last commit", kind)

  @Test
  fun `a subagent of the plugin of another agent is a check by that agent`() {
    assertEquals(CheckInfo("Codex", "codex-rescue"), checkOf(sub("codex:codex-rescue")))
    assertEquals(CheckInfo("Codex", "review"), checkOf(sub("CODEX:review")))
  }

  @Test
  fun `a subagent with no kind, with a kind of its own, or of a plugin that is no agent is no check`() {
    assertNull(checkOf(sub(null)))
    assertNull(checkOf(sub("Explore")))
    assertNull(checkOf(sub("superpowers:code-reviewer")))
    assertNull(checkOf(sub("acme:codex")))
  }

  @Test
  fun `what a subagent is called on its card`() {
    assertEquals("Codex check", subagentTitle("codex:codex-rescue"))
    assertEquals("Superpowers · code reviewer", subagentTitle("superpowers:code-reviewer"))
    assertEquals("acme · lint", subagentTitle("acme:lint"))
    assertEquals("Explore", subagentTitle("Explore"))
    assertNull(subagentTitle(null))
    assertNull(subagentTitle("  "))
    assertEquals(61, subagentTitle("E".repeat(200))!!.length)
  }

  @Test
  fun `findings are counted under a heading that names them`() {
    assertEquals(3, findingsCount("Read the commit.\n\n## Findings\n\n1. First\n2. Second\n   - a detail\n3. Third\n\n## Notes\n\n- not one"))
    assertEquals(2, findingsCount("# Review\n\n### Critical findings\n- one\n- two\n"))
    assertEquals(2, findingsCount("**Findings:**\n* one\n\n* two\n\nDone."))
    assertEquals(1, findingsCount("Findings:\n+ one"))
    assertEquals(2, findingsCount("## Findings\n1) one\n2) two"))
  }

  @Test
  fun `findings under the headings below the one that names them are counted with it`() {
    assertEquals(3, findingsCount("## Findings\n\n### Critical\n\n- one\n\n### Important\n\n- two\n- three\n\n## Summary\n\n- no"))
  }

  @Test
  fun `the count is left out when it cannot be counted plainly`() {
    // No heading that names findings.
    assertNull(findingsCount("1. First\n2. Second"))
    assertNull(findingsCount("I found three problems:\n\n- one\n- two\n- three"))
    // A heading, and no list under it.
    assertNull(findingsCount("## Findings\n\nThere are 3 findings, see above."))
    // A list in a code block is code.
    assertNull(findingsCount("## Findings\n\n```\n- one\n- two\n```"))
    // Only items at the top level count: an indented list alone is not one.
    assertNull(findingsCount("## Findings\n\n    - one\n    - two"))
    assertNull(findingsCount(""))
    // A word in passing is no heading.
    assertNull(findingsCount("My findings are these\n- one"))
  }

  @Test
  fun `#14 - a check that says plainly that it found nothing has no findings`() {
    // Under a heading that names findings: a line that says none, and no item.
    assertEquals(0, findingsCount("## Findings\n\nNone."))
    assertEquals(0, findingsCount("Read the commit.\n\n## Findings\n\nNo findings.\n\n## Notes\n\n- the tests pass"))
    assertEquals(0, findingsCount("**Findings**\n\n_None found._"))
    assertEquals(0, findingsCount("Findings:\nNothing to report."))
    // A line that says so by itself, anywhere outside code.
    assertEquals(0, findingsCount("I read the diff and ran the tests.\n\nNo findings."))
    assertEquals(0, findingsCount("**Findings:** none"))
    assertEquals(0, findingsCount("Findings: None."))
    assertEquals(0, findingsCount("No issues found."))
    // An item that says none is no finding.
    assertEquals(0, findingsCount("## Findings\n\n- None."))
  }

  @Test
  fun `Codex on #14 - a none beside other words of the findings, or in code, stays unknown`() {
    // A finding in words, under another heading of the same findings.
    assertNull(findingsCount("## Findings\n### Critical\nNone.\n### Important\nSaving an empty document crashes."))
    assertNull(findingsCount("## Findings\n\nNone.\n\nBut the save may crash."))
    assertNull(findingsCount("**Findings**\n\n_None found._\n\nOne thing I could not check."))
    // Indented code is code.
    assertNull(findingsCount("Example output:\n\n    No findings."))
    assertNull(findingsCount("## Findings\n\n\tNone."))
    // Spaces and then a tab reach the place of code too.
    assertNull(findingsCount("## Findings\n\n  \tNone."))
  }

  @Test
  fun `Codex on #14 - a none that is bold as a whole is said, not taken for a heading`() {
    assertEquals(0, findingsCount("**No findings.**"))
    assertEquals(0, findingsCount("## Findings\n**None.**"))
    // A bold heading of findings after it still counts its items.
    assertEquals(1, findingsCount("**None.**\n\n**Findings**\n- one"))
  }

  @Test
  fun `#14 - a none that is not plainly of the findings stays unknown, and an item is a finding`() {
    // "None" under a heading of something else.
    assertNull(findingsCount("## Open questions\n\nNone."))
    // Words that say less than that.
    assertNull(findingsCount("Looks fine to me."))
    assertNull(findingsCount("I found no issues, but I did not run the tests."))
    assertNull(findingsCount("## Findings\n\nNone of the changes is wrong as far as I can see."))
    assertNull(findingsCount("No findings for the first file. The second one I could not read."))
    // In code it is code.
    assertNull(findingsCount("```\nNo findings.\n```"))
    assertNull(findingsCount("## Findings\n\n```\nNone.\n```"))
    // An item under the heading is a finding, whatever else is said.
    assertEquals(1, findingsCount("## Findings\n\n### Critical\n\nNone.\n\n### Important\n\n- one"))
    assertEquals(1, findingsCount("No findings.\n\n## Findings\n- one"))
    // Too long to look through: not known.
    assertNull(findingsCount("No findings.\n" + "x".repeat(200_000)))
  }

  @Test
  fun `a rule or an emphasis is no item of a list`() {
    assertEquals(1, findingsCount("## Findings\n\n---\n\n**Important**\n\n- one\n\n***\n"))
  }

  @Test
  fun `a subagent launched by the agent's tool has the kind the agent gave it`() {
    val items = listOf<TranscriptItem>(
      TranscriptItem.ToolCall("t1-tool-a", "Review the last commit", "think", j3.agents.ToolStatus.RUNNING, toolName = "Agent", subject = "codex:codex-rescue"),
      TranscriptItem.ToolCall("t1-tool-b", "Look around", "other", j3.agents.ToolStatus.RUNNING, toolName = "Task"),
      // A call that only names a parent launched nothing by the agent's tool: what it names is not a kind.
      TranscriptItem.ToolCall("t1-tool-c", "Odd", "other", j3.agents.ToolStatus.RUNNING, subject = "codex:x"),
      TranscriptItem.ToolCall("t1-tool-d", "ls", "execute", j3.agents.ToolStatus.RUNNING, parent = "t1-tool-c"),
    )
    assertEquals(listOf("codex:codex-rescue", null, null), subagentsOf(items, "t1-").map { it.kind })
  }

  private fun call(id: String, kind: String?, status: j3.agents.ToolStatus = j3.agents.ToolStatus.DONE, interrupted: Boolean = false, tool: String? = "Agent") =
    TranscriptItem.ToolCall("t2-tool-$id", "Check", "think", status, toolName = tool, subject = kind, interrupted = interrupted)

  @Test
  fun `a thread remembers the agents whose check of it ended well, each once`() {
    val items = listOf<TranscriptItem>(call("a", "codex:codex-rescue"), call("b", "codex:codex-rescue"), call("c", null), call("d", "superpowers:code-reviewer"))
    assertEquals(listOf("Codex"), checkedWith(emptyList(), items, "t2-"))
    val same = listOf("Codex")
    assertTrue(checkedWith(same, items, "t2-") === same)
    assertTrue(checkedWith(same, emptyList(), "t2-") === same)
    // Another turn's check is not this turn's.
    assertEquals(emptyList<String>(), checkedWith(emptyList(), items, "t3-"))
  }

  @Test
  fun `Codex on 3a249c42e123 - a check that only started in the background has not checked the thread`() {
    // The call ended well with the launch receipt as its text: the check runs, and gave no answer.
    val launched = call("a", "codex:codex-rescue").copy(output = TRIAL_RECEIPT, answered = false)
    assertEquals(emptyList<String>(), checkedWith(emptyList(), listOf(launched), "t2-"))
    // Also for a call on the disk from before this part, which has the receipt as its answer.
    assertEquals(emptyList<String>(), checkedWith(emptyList(), listOf(launched.copy(answered = true)), "t2-"))
    // A check that answered has checked the thread, as before.
    assertEquals(listOf("Codex"), checkedWith(emptyList(), listOf(launched.copy(output = "No findings.", answered = true)), "t2-"))
  }

  @Test
  fun `a check that still runs, failed, was cut off or was not launched by the agent's tool has not checked the thread`() {
    for (item in listOf(
      call("a", "codex:codex-rescue", j3.agents.ToolStatus.RUNNING), call("a", "codex:codex-rescue", j3.agents.ToolStatus.PENDING),
      call("a", "codex:codex-rescue", j3.agents.ToolStatus.FAILED), call("a", "codex:codex-rescue", j3.agents.ToolStatus.FAILED, interrupted = true),
      call("a", "codex:codex-rescue", tool = "Bash"), call("a", "codex:codex-rescue", tool = null),
    )) assertEquals(emptyList<String>(), checkedWith(emptyList(), listOf(item), "t2-"), item.toString())
  }

  @Test
  fun `a check that runs or waits is said, one that ended is not`() {
    assertEquals("Codex checking", checkingText(listOf(sub("Explore"), sub("codex:codex-rescue"))))
    assertEquals("Codex checking", checkingText(listOf(sub("codex:codex-rescue").copy(state = SubagentState.WAITING))))
    assertNull(checkingText(listOf(sub("codex:codex-rescue").copy(state = SubagentState.DONE), sub("superpowers:code-reviewer"))))
    assertNull(checkingText(listOf(sub("codex:codex-rescue").copy(state = SubagentState.FAILED))))
    assertNull(checkingText(emptyList()))
  }

  @Test
  fun `a heading that names something else ends the findings, whatever kind of heading it is`() {
    assertEquals(1, findingsCount("Findings:\n- bug\nNotes:\n- tested"))
    assertEquals(1, findingsCount("**Findings**\n- a\n\n**Notes**\n- b"))
    assertEquals(1, findingsCount("**Findings**\n- a\n\n## Notes\n- b"))
  }

  @Test
  fun `a fence ends only with a fence of its own kind that is as long`() {
    assertNull(findingsCount("````\n```\n## Findings\n- example\n````"))
    assertNull(findingsCount("```\n~~~\n## Findings\n- example\n```"))
    assertEquals(1, findingsCount("```kotlin\nval a = 1\n```\n## Findings\n- one"))
    assertEquals(1, findingsCount("## Findings\n- one\n~~~\n- code\n~~~~\n"))
  }

  @Test
  fun `a result too long to count whole has no count`() {
    assertNull(findingsCount("## Findings\n- one\n" + "x".repeat(200_000) + "\n- two"))
  }

  @Test
  fun `a check the user refused, or that ended with an exit code that is not zero, has not checked the thread`() {
    val refuse = listOf(j3.agents.PermissionChoice("no", "Reject", allows = false), j3.agents.PermissionChoice("yes", "Allow", allows = true))
    val done = call("a", "codex:codex-rescue")
    val refused = TranscriptItem.Permission("perm-1", done.key, "Run the check?", refuse, chosenId = "no", resolved = true)
    assertEquals(emptyList<String>(), checkedWith(emptyList(), listOf(done, refused), "t2-"))
    assertEquals(emptyList<String>(), checkedWith(emptyList(), listOf(refused, done), "t2-"))
    // Allowed, it has.
    assertEquals(listOf("Codex"), checkedWith(emptyList(), listOf(done, refused.copy(chosenId = "yes")), "t2-"))
    assertEquals(emptyList<String>(), checkedWith(emptyList(), listOf(done.copy(exitCode = 2)), "t2-"))
    assertEquals(listOf("Codex"), checkedWith(emptyList(), listOf(done.copy(exitCode = 0)), "t2-"))
  }

  @Test
  fun `how a call ended is one rule`() {
    val refuse = listOf(j3.agents.PermissionChoice("no", "Reject", allows = false), j3.agents.PermissionChoice("yes", "Allow", allows = true))
    val done = call("a", null)
    fun asked(chosen: String?) = TranscriptItem.Permission("perm-1", done.key, "Run?", refuse, chosenId = chosen, resolved = chosen != null)
    assertEquals(CallEnd.DONE, callEnd(done, null))
    assertEquals(CallEnd.DONE, callEnd(done, asked("yes")))
    assertEquals(CallEnd.REJECTED, callEnd(done, asked("no")))
    assertEquals(CallEnd.REJECTED, callEnd(done.copy(status = j3.agents.ToolStatus.FAILED), asked("no")))
    assertEquals(CallEnd.FAILED, callEnd(done.copy(exitCode = 1), null))
    assertEquals(CallEnd.FAILED, callEnd(done.copy(status = j3.agents.ToolStatus.FAILED), null))
    assertEquals(CallEnd.INTERRUPTED, callEnd(done.copy(status = j3.agents.ToolStatus.FAILED, interrupted = true), null))
    assertEquals(CallEnd.OPEN, callEnd(done.copy(status = j3.agents.ToolStatus.RUNNING), null))
    assertEquals(CallEnd.OPEN, callEnd(done.copy(status = j3.agents.ToolStatus.PENDING), asked(null)))
  }

  @Test
  fun `a fence is indented by three spaces at most, at its start and at its end`() {
    // Four spaces make code of the line, not a fence: the heading after it is one.
    assertEquals(1, findingsCount("    ```\n## Findings\n- one"))
    assertEquals(1, findingsCount("\t```\n## Findings\n- one"))
    // Three do not.
    assertNull(findingsCount("   ```\n## Findings\n- one\n   ```"))
    // Inside a fence a line of marks indented by four is text of the code.
    assertNull(findingsCount("```\n    ```\n## Findings\n- one\n```"))
    assertEquals(1, findingsCount("```\ncode\n   ```\n## Findings\n- one"))
    // Only spaces stand before a fence: a space that does not break is text.
    assertEquals(1, findingsCount("\u00A0```\n## Findings\n- one"))
    // After the fence that ends, spaces and tabs only.
    assertEquals(1, findingsCount("```\ncode\n``` \t\n## Findings\n- one"))
    assertNull(findingsCount("```\ncode\n```\u00A0\n## Findings\n- one"))
    // A line of backticks with a backtick in what follows opens no fence.
    assertEquals(1, findingsCount("``` a`b\n## Findings\n- one"))
  }

  // --- issue 74: one rule for "this call runs" ---------------------------------------------------------------------------

  @Test
  fun `a call runs while it is open, asked for no answer, and what it is part of runs`() {
    val call = TranscriptItem.ToolCall("c", "npm test", "execute", j3.agents.ToolStatus.PENDING, startedAt = 1)
    val choices = listOf(j3.agents.PermissionChoice("allow", "Allow", true), j3.agents.PermissionChoice("deny", "Deny", false))
    fun answer(id: String?) = TranscriptItem.Permission("p", "c", "?", choices, chosenId = id, resolved = true)
    // Claude Code never says more than pending; Codex says running.
    for (status in listOf(j3.agents.ToolStatus.PENDING, j3.agents.ToolStatus.RUNNING)) {
      val open = call.copy(status = status)
      assertTrue(callRuns(open, null, asking = false, within = true), "$status")
      assertTrue(callRuns(open, answer("allow"), asking = false, within = true))
      assertFalse(callRuns(open, null, asking = true, within = true), "it waits for the user")
      assertFalse(callRuns(open, answer("allow"), asking = true, within = true), "it waits again")
      assertFalse(callRuns(open, answer("deny"), asking = false, within = true))
      assertFalse(callRuns(open, answer(null), asking = false, within = true), "its request ended with no answer")
      assertFalse(callRuns(open, null, asking = false, within = false), "its turn is over")
      assertFalse(callRuns(open.copy(endedAt = 5), null, asking = false, within = true), "it has ended")
    }
    for (status in listOf(j3.agents.ToolStatus.DONE, j3.agents.ToolStatus.FAILED)) assertFalse(callRuns(call.copy(status = status), null, asking = false, within = true))
  }
}
