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

  @Test
  fun `a link that leads out of the place skills are kept in is not a skill's file`() = withTempHome { temp ->
    val home = temp.toRealPath().resolve("home")
    val folder = temp.toRealPath().resolve("work")
    val secret = file(temp.toRealPath().resolve("elsewhere/credentials"))
    // The file itself is a link to something else.
    Files.createDirectories(folder.resolve(".claude/skills/demo"))
    Files.createSymbolicLink(folder.resolve(".claude/skills/demo/SKILL.md"), secret)
    assertNull(skillFile("demo", home, folder))
    // The skill's folder is a link to a folder somewhere else.
    file(temp.toRealPath().resolve("elsewhere/other/SKILL.md"))
    Files.createDirectories(home.resolve(".claude/skills"))
    Files.createSymbolicLink(home.resolve(".claude/skills/other"), temp.toRealPath().resolve("elsewhere/other"))
    assertNull(skillFile("other", home, null))
    // A copy of a plugin that is a link out of the plugins is not looked into.
    file(temp.toRealPath().resolve("elsewhere/plugin/skills/brainstorming/SKILL.md"))
    Files.createDirectories(home.resolve(".claude/plugins/cache/market/superpowers"))
    Files.createSymbolicLink(home.resolve(".claude/plugins/cache/market/superpowers/9.9.9"), temp.toRealPath().resolve("elsewhere/plugin"))
    assertNull(skillFile("superpowers:brainstorming", home, folder))
    // The place itself may be a link: the user keeps the skills where the user likes.
    val kept = file(temp.toRealPath().resolve("dotfiles/skills/mine/SKILL.md"))
    val linked = temp.toRealPath().resolve("home2")
    Files.createDirectories(linked.resolve(".claude"))
    Files.createSymbolicLink(linked.resolve(".claude/skills"), temp.toRealPath().resolve("dotfiles/skills"))
    assertEquals(kept, skillFile("mine", linked, null)?.toRealPath())
  }

  @Test
  fun `a plugin's skill lies in that plugin's own skills, not merely among the plugins`() = withTempHome { temp ->
    val home = temp.toRealPath().resolve("home")
    val cache = home.resolve(".claude/plugins/cache")
    // Another plugin's skill, inside the cache: a link to it from this plugin's skills is not this plugin's skill.
    val foreign = file(cache.resolve("market/other/1.0.0/skills/brainstorming/SKILL.md"))
    Files.createDirectories(cache.resolve("market/superpowers/1.0.0/skills"))
    Files.createSymbolicLink(cache.resolve("market/superpowers/1.0.0/skills/brainstorming"), foreign.parent)
    assertNull(skillFile("superpowers:brainstorming", home, null))
    // The file alone being such a link is no better.
    Files.createDirectories(cache.resolve("market/superpowers/1.0.0/skills/planning"))
    Files.createSymbolicLink(cache.resolve("market/superpowers/1.0.0/skills/planning/SKILL.md"), foreign)
    assertNull(skillFile("superpowers:planning", home, null))
    // The plugin's skills folder being a link to another plugin's is not looked into.
    Files.createDirectories(cache.resolve("market/linked/1.0.0"))
    Files.createSymbolicLink(cache.resolve("market/linked/1.0.0/skills"), cache.resolve("market/other/1.0.0/skills"))
    assertNull(skillFile("linked:brainstorming", home, null))
    // Its own skill is found as before.
    assertEquals(foreign, skillFile("other:brainstorming", home, null))
  }

  @Test
  fun `a copy of a plugin that is a link to another plugin's copy is not that plugin's`() = withTempHome { temp ->
    val home = temp.toRealPath().resolve("home")
    val cache = home.resolve(".claude/plugins/cache")
    val foreign = file(cache.resolve("market/other/1.0.0/skills/brainstorming/SKILL.md"))
    // The version is a link to the version of another plugin: inside the cache, and not this plugin.
    Files.createDirectories(cache.resolve("market/mine"))
    Files.createSymbolicLink(cache.resolve("market/mine/1.0.0"), cache.resolve("market/other/1.0.0"))
    assertNull(skillFile("mine:brainstorming", home, null))
    // The plugin's folder is such a link.
    Files.createSymbolicLink(cache.resolve("market/alias"), cache.resolve("market/other"))
    assertNull(skillFile("alias:brainstorming", home, null))
    assertEquals(foreign, skillFile("other:brainstorming", home, null))
    // The cache itself may be a link, as the place of the user's skills may be.
    val kept = file(temp.toRealPath().resolve("kept/market/superpowers/1.0.0/skills/planning/SKILL.md"))
    val linked = temp.toRealPath().resolve("home2")
    Files.createDirectories(linked.resolve(".claude/plugins"))
    Files.createSymbolicLink(linked.resolve(".claude/plugins/cache"), temp.toRealPath().resolve("kept"))
    assertEquals(kept, skillFile("superpowers:planning", linked, null))
  }

  @Test
  fun `the skills folder that was checked is the one the file must lie in, also when a link has taken its place since`() = withTempHome { temp ->
    val home = temp.toRealPath().resolve("home")
    val cache = home.resolve(".claude/plugins/cache")
    val own = cache.resolve("market/mine/1.0.0/skills")
    val real = file(own.resolve("planning/SKILL.md"))
    assertEquals(real, skillFileIn(own, own, "planning"))
    // Checked, and then changed for a link to the skills of another plugin: what is found there is not given.
    file(cache.resolve("market/other/1.0.0/skills/planning/SKILL.md"))
    Files.delete(real)
    Files.delete(real.parent)
    Files.delete(own)
    Files.createSymbolicLink(own, cache.resolve("market/other/1.0.0/skills"))
    assertNull(skillFileIn(own, own, "planning"))
  }

  @Test
  fun `the file given is the real one, and its text is read only while no link stands in its way`() = withTempHome { temp ->
    val home = temp.toRealPath().resolve("home")
    val kept = temp.toRealPath().resolve("kept")
    val real = file(kept.resolve("demo/SKILL.md"))
    // The place is a link: the file given is where it really is, not the path through the link.
    Files.createDirectories(home.resolve(".claude"))
    Files.createSymbolicLink(home.resolve(".claude/skills"), kept)
    val found = skillFile("demo", home, null)
    assertEquals(real, found)
    assertEquals("---\nname: x\n---\n", skillText(found!!))
    // After the lookup the skill's folder is changed for a link to another place: what lies there is not read.
    val secret = file(temp.toRealPath().resolve("elsewhere/SKILL.md"))
    Files.writeString(secret, "secret")
    Files.delete(real)
    Files.delete(real.parent)
    Files.createSymbolicLink(kept.resolve("demo"), secret.parent)
    assertEquals("secret", Files.readString(found))
    assertNull(skillText(found))
    // The file itself changed for a link, a file that is gone, a folder in its place, and a path that is not whole.
    val other = file(kept.resolve("other/SKILL.md"))
    Files.delete(other)
    Files.createSymbolicLink(other, secret)
    assertNull(skillText(other))
    assertNull(skillText(kept.resolve("none/SKILL.md")))
    assertNull(skillText(kept))
    assertNull(skillText(Path.of("SKILL.md")))
    // A text over the limit is not shown in part.
    val long = file(kept.resolve("long/SKILL.md"))
    Files.writeString(long, "x".repeat(2_000))
    assertNull(skillText(long, max = 1_000))
    assertEquals(2_000, skillText(long, max = 2_000)?.length)
  }
}
