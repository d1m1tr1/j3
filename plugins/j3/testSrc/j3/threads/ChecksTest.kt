package j3.threads

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChecksTest {
  @Test
  fun `a name with a plugin in front is split at its first colon`() {
    assertEquals(PluginRef("codex", "Codex", "codex-rescue", known = true), pluginOf("codex:codex-rescue"))
    assertEquals(PluginRef("superpowers", "Superpowers", "code-reviewer", known = true), pluginOf("superpowers:code-reviewer"))
    assertEquals(PluginRef("superpowers", "Superpowers", "a:b", known = true), pluginOf("Superpowers:a:b"))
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
    assertNull(findingsCount("## Findings\n\nNone."))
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

  @Test
  fun `a thread remembers which agents have checked it, each once`() {
    val codex = sub("codex:codex-rescue")
    assertEquals(listOf("Codex"), checkedWith(emptyList(), listOf(sub(null), codex, codex.copy(key = "t1-tool-b"))))
    assertEquals(listOf("Codex"), checkedWith(listOf("Codex"), listOf(codex)))
    assertEquals(emptyList<String>(), checkedWith(emptyList(), listOf(sub("superpowers:code-reviewer"), sub("Explore"))))
    val same = listOf("Codex")
    assertTrue(checkedWith(same, emptyList()) === same)
  }

  @Test
  fun `a check that runs or waits is said, one that ended is not`() {
    assertEquals("Codex checking", checkingText(listOf(sub("Explore"), sub("codex:codex-rescue"))))
    assertEquals("Codex checking", checkingText(listOf(sub("codex:codex-rescue").copy(state = SubagentState.WAITING))))
    assertNull(checkingText(listOf(sub("codex:codex-rescue").copy(state = SubagentState.DONE), sub("superpowers:code-reviewer"))))
    assertNull(checkingText(listOf(sub("codex:codex-rescue").copy(state = SubagentState.FAILED))))
    assertNull(checkingText(emptyList()))
  }
}
