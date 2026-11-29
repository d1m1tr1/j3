package j3.ui.chat

import j3.agents.AgentCommand
import j3.agents.ToolStatus
import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SkillRowsTest {
  private fun skill(id: String, subject: String?, status: ToolStatus = ToolStatus.DONE, title: String = "Load skill: $subject") =
    TranscriptItem.ToolCall("t1-tool-$id", title, "other", status, startedAt = 1_000, endedAt = 1_300, toolName = "Skill", subject = subject)

  private fun rows(vararg items: TranscriptItem, running: Boolean = false) = workLog(items.toList(), "/w", "/h", 5_000, running).second

  private fun line(item: TranscriptItem, running: Boolean = false) = (rows(item, running = running).single() as WorkRow.Step).line

  @Test
  fun `a skill being loaded is one quiet row that names the skill and its plugin`() {
    val line = line(skill("a", "superpowers:brainstorming"))
    assertEquals(listOf(StepKind.SKILL, "Skill", "brainstorming · Superpowers"), listOf(line.kind, line.verb, line.target))
    assertEquals("lint · acme", line(skill("a", "acme:lint")).target)
    assertEquals("my-skill", line(skill("a", "my-skill")).target)
    assertEquals("Skill", line(skill("a", "my-skill", ToolStatus.RUNNING), running = true).verb)
    assertEquals("Failed", line(skill("a", "my-skill", ToolStatus.FAILED)).verb)
  }

  @Test
  fun `the name is taken from the title when the agent named none, and a call that names no skill is a row as before`() {
    assertEquals("brainstorming · Superpowers", line(skill("a", null, title = "Load skill: superpowers:brainstorming")).target)
    val plain = line(skill("a", null, title = "Skill"))
    assertEquals(listOf(StepKind.OTHER, "Skill", ""), listOf(plain.kind, plain.verb, plain.target))
  }

  @Test
  fun `skills in a row stay rows of their own, and the skill of a row is found again for its file`() {
    val rows = rows(skill("a", "superpowers:brainstorming"), skill("b", "superpowers:writing-plans"))
    assertEquals(listOf("brainstorming · Superpowers", "writing-plans · Superpowers"), rows.map { (it as WorkRow.Step).line.target })
    val items = listOf<TranscriptItem>(skill("a", "superpowers:brainstorming"), TranscriptItem.AgentMessage("t1-m1", "x"))
    assertEquals("superpowers:brainstorming", skillOfStep(items, "t1-tool-a"))
    assertNull(skillOfStep(items, "t1-m1"))
    assertNull(skillOfStep(items, "t1-tool-none"))
  }

  @Test
  fun `a long or odd skill name is shown clipped on one line`() {
    val target = line(skill("a", "superpowers:brain\nstorm\u202Eing" + "s".repeat(500))).target
    assertEquals(true, target.startsWith("brainstormingsss"), target)
    assertEquals(true, target.length <= 160 && !target.contains('\n'), target)
  }

  private val commands = listOf(
    AgentCommand("compact", "Summarise the conversation"), AgentCommand("superpowers:brainstorm", "Think it through\nsecond line"),
    AgentCommand("/clear", "Start over"), AgentCommand("codex:review", "Have Codex review"), AgentCommand("superpowers:write-plan", "Write the plan"),
    AgentCommand("acme:lint", "Lint"),
  )

  @Test
  fun `commands of a plugin stand together under it, the agent's own first`() {
    assertEquals(
      listOf("compact", "/clear", "superpowers:brainstorm", "superpowers:write-plan", "codex:review", "acme:lint"),
      byPlugin(commands).map { it.name },
    )
    assertEquals(emptyList<AgentCommand>(), byPlugin(emptyList()))
  }

  @Test
  fun `a command's row says its plugin, and a head stands over the first row of each plugin that is drawn`() {
    assertEquals(MenuRow("/compact", "Agent · Summarise the conversation"), commandRow(commands[0]))
    assertEquals(MenuRow("/superpowers:brainstorm", "Think it through", group = "Superpowers"), commandRow(commands[1]))
    assertEquals(MenuRow("/acme:lint", "Lint", group = "acme"), commandRow(commands[5]))
    val rows = byPlugin(commands).map(::commandRow)
    assertEquals(listOf(null, null, "Superpowers", null, "Codex", "acme"), rows.indices.map { menuHead(rows, it, first = 0) })
    // The first row that is drawn says its plugin even when the plugin's first row is above it.
    assertEquals("Superpowers", menuHead(rows, 3, first = 3))
    assertNull(menuHead(rows, 1, first = 1))
  }
}
