package j3.threads

import j3.agents.ToolStatus
import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

class SkillsTest {
  private fun skill(id: String, subject: String?, title: String = "Load skill: $subject", toolName: String? = "Skill") =
    TranscriptItem.ToolCall("t$id", title, "other", ToolStatus.DONE, toolName = toolName, subject = subject)

  @Test
  fun `the skill a call loads is what the agent named, or what its title says`() {
    assertEquals("superpowers:brainstorming", skillName(skill("1-tool-a", "superpowers:brainstorming")))
    assertEquals("superpowers:brainstorming", skillName(skill("1-tool-a", null, title = "Load skill: superpowers:brainstorming")))
    assertEquals("my-skill", skillName(skill("1-tool-a", " my-skill ")))
    // A title that names nothing, and a call of another tool, load no skill.
    assertNull(skillName(skill("1-tool-a", null, title = "Skill")))
    assertNull(skillName(skill("1-tool-a", null, title = "Load skill: two words")))
    assertNull(skillName(skill("1-tool-a", "superpowers:brainstorming", toolName = "Bash")))
    assertNull(skillName(skill("1-tool-a", "superpowers:brainstorming", toolName = null)))
  }

  @Test
  fun `the skills of the current turn are those loaded since the last message that started one, each once`() {
    val items = listOf(
      TranscriptItem.UserMessage("t1-u", "first"),
      skill("1-tool-a", "superpowers:brainstorming"),
      TranscriptItem.UserMessage("t2-u", "second"),
      skill("2-tool-a", "superpowers:writing-plans"),
      TranscriptItem.UserMessage("t2-s", "and this", steer = true),
      skill("2-tool-b", "my-skill"),
      skill("2-tool-c", "superpowers:writing-plans"),
      TranscriptItem.ToolCall("t2-tool-d", "ls", "execute", ToolStatus.DONE, toolName = "Bash"),
    )
    assertEquals(listOf("superpowers:writing-plans", "my-skill"), skillsOfTurn(items))
    assertEquals(emptyList<String>(), skillsOfTurn(items + TranscriptItem.UserMessage("t3-u", "third")))
    assertEquals(emptyList<String>(), skillsOfTurn(emptyList()))
  }

  @Test
  fun `three skills are shown as chips, and the rest as a number`() {
    assertEquals(SkillChips(listOf("brainstorming", "writing-plans"), 0), skillChips(listOf("superpowers:brainstorming", "superpowers:writing-plans")))
    assertEquals(SkillChips(listOf("a", "b", "c"), 2), skillChips(listOf("a", "p:b", "c", "d", "e")))
    assertEquals(SkillChips(emptyList(), 0), skillChips(emptyList()))
    // A long name is cut.
    assertEquals(33, skillChips(listOf("x".repeat(100))).shown.single().length)
  }

  private fun file(path: Path): Path {
    Files.createDirectories(path.parent)
    return Files.writeString(path, "---\nname: x\n---\n")
  }

  @Test
  fun `a skill's file is found in the folder, then in the home, and for a plugin's skill in the plugin`() = withTempHome { temp ->
    val home = temp.toRealPath().resolve("home")
    val folder = temp.toRealPath().resolve("work")
    val own = file(home.resolve(".claude/skills/my-skill/SKILL.md"))
    assertEquals(own, skillFile("my-skill", home, folder))
    val project = file(folder.resolve(".claude/skills/my-skill/SKILL.md"))
    assertEquals(project, skillFile("my-skill", home, folder))
    assertEquals(own, skillFile("my-skill", home, null))
    val old = file(home.resolve(".claude/plugins/cache/market/superpowers/1.0.0/skills/brainstorming/SKILL.md"))
    Files.setLastModifiedTime(old.parent.parent.parent, java.nio.file.attribute.FileTime.fromMillis(1_000))
    val new = file(home.resolve(".claude/plugins/cache/market/superpowers/2.0.0/skills/brainstorming/SKILL.md"))
    Files.setLastModifiedTime(new.parent.parent.parent, java.nio.file.attribute.FileTime.fromMillis(2_000_000))
    assertEquals(new, skillFile("superpowers:brainstorming", home, folder))
    // Another plugin's skill of that name, and a skill the plugin does not have, are not it.
    assertNull(skillFile("codex:brainstorming", home, folder))
    assertNull(skillFile("superpowers:nothing", home, folder))
    assertNull(skillFile("nothing", home, folder))
  }

  @Test
  fun `a name that is not a plain name is never made into a path`() = withTempHome { temp ->
    val home = temp.toRealPath().resolve("home")
    file(home.resolve(".claude/skills/my-skill/SKILL.md"))
    file(home.resolve("secret/SKILL.md"))
    for (name in listOf("../../secret", "..", ".", "", "a/b", "a\\b", "my-skill/../my-skill", "superpowers:../x", "../x:brainstorming", "a:b:c", "x".repeat(200), "my skill", "my-skill\u0000", "~")) {
      assertNull(skillFile(name, home, home), name)
    }
    // A folder where the file should be is no file.
    Files.createDirectories(home.resolve(".claude/skills/odd/SKILL.md"))
    assertNull(skillFile("odd", home, null))
  }
}
