package j3.ui.chat

import j3.setup.AgentKind
import j3.setup.SetupGroup
import j3.setup.SetupGroupView
import j3.setup.SetupRow
import j3.setup.SetupSkill
import j3.setup.agentKind
import j3.setup.setupSkills
import j3.setup.skillMention
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** The menu of the skills that `$` opens in the box. */
class SkillsMenuTest {
  private val brainstorming = SetupSkill("brainstorming", "Before any creative work, find out what is wanted", "Plugin superpowers", "superpowers")
  private val tdd = SetupSkill("test-driven-development", "Write the test first, watch it fail", "Plugin superpowers", "superpowers")
  private val notes = SetupSkill("release-notes", "Write the notes for a release from the log", "Project")
  private val debugging = SetupSkill("debugging", "Find the cause before the fix", "User")
  private val all = listOf(notes, debugging, brainstorming, tdd)

  @Test
  fun `a dollar at a word start opens the skills, only for an agent that has some`() {
    assertEquals(Trigger(TriggerKind.SKILL, "", 0, 1), composerTrigger("$", 1, skills = true))
    assertEquals(Trigger(TriggerKind.SKILL, "bra", 19, 23), composerTrigger("Before the change, \$bra", 23, skills = true))
    assertEquals(Trigger(TriggerKind.SKILL, "superpowers:br", 4, 19), composerTrigger("use \$superpowers:br", 19, skills = true))
    // No skills: the key types a plain character.
    assertNull(composerTrigger("$", 1))
    assertNull(composerTrigger("Before the change, \$bra", 23, skills = false))
    // In a word, and after the word: ordinary text.
    assertNull(composerTrigger("cost\$bra", 8, skills = true))
    assertNull(composerTrigger("\$bra now", 8, skills = true))
    // The other menus are as they were.
    assertEquals(TriggerKind.FILE, composerTrigger("fix @Sha", 8, skills = true)?.kind)
    assertEquals(TriggerKind.COMMAND, composerTrigger("/co", 3, skills = true)?.kind)
  }

  @Test
  fun `a skill is named in a message the way its agent takes it`() {
    assertEquals("/superpowers:brainstorming", skillMention(AgentKind.CLAUDE, brainstorming))
    assertEquals("/release-notes", skillMention(AgentKind.CLAUDE, notes))
    assertEquals("\$brainstorming", skillMention(AgentKind.CODEX, brainstorming))
    assertEquals("\$debugging", skillMention(AgentKind.CODEX, debugging))
    assertEquals(AgentKind.CLAUDE to AgentKind.CODEX, agentKind("claude") to agentKind("codex"))
    assertEquals(AgentKind.OTHER, agentKind("custom-1"))
    // One space follows, as after a file.
    val at = composerTrigger("Before the change, \$bra", 23, skills = true)!!
    assertEquals("Before the change, /superpowers:brainstorming " to 46, applyPick("Before the change, \$bra", at, skillMention(AgentKind.CLAUDE, brainstorming)))
  }

  @Test
  fun `the skills of the setup are taken by name, description and source - a name that is no plain name is not offered`() {
    val rows = listOf(
      SetupRow("brainstorming", "Before any creative work", "Plugin superpowers", java.nio.file.Path.of("/h/skills/brainstorming/SKILL.md")),
      SetupRow("debugging", "Find the cause", "User"), SetupRow("release-notes", "", "Project"),
      // Text of a file: a name with a space, a line break, a slash or a colon in it is never typed into a message.
      SetupRow("bad name", "x", "User"), SetupRow("bad\nname", "x", "User"), SetupRow("../x", "x", "User"), SetupRow("a:b", "x", "User"), SetupRow("", "x", "User"),
      SetupRow("clipped-name-that-was-cut…", "x", "User"), SetupRow("ok", "x", "Plugin bad plugin"),
      // The same skill found twice is offered once.
      SetupRow("debugging", "again", "User"),
    )
    val groups = listOf(
      SetupGroupView(SetupGroup.INSTRUCTIONS, "Instructions", 1, listOf(SetupRow("CLAUDE.md")), collapsed = false),
      SetupGroupView(SetupGroup.SKILLS, "Skills", rows.size, rows, collapsed = true),
    )
    assertEquals(
      listOf(SetupSkill("brainstorming", "Before any creative work", "Plugin superpowers", "superpowers"), SetupSkill("debugging", "Find the cause", "User"), SetupSkill("release-notes", "", "Project")),
      setupSkills(groups),
    )
    assertEquals(emptyList<SetupSkill>(), setupSkills(emptyList()))
    // A description is the text of a file: its first line, plain, without the characters that turn the writing round.
    val odd = j3.setup.skillsOf(listOf(SetupRow("odd", "says \u202Eabc\u202C\nand more", "User"), SetupRow("n".repeat(64), "long name", "User")))
    assertEquals(listOf("says abc", "long name"), odd.map { it.description })
    // A plain name of 64 characters is offered whole.
    assertEquals(64, odd[1].name.length)
  }

  @Test
  fun `the skills used in this thread stand first, and what is typed filters - a name that starts with it before one that holds it`() {
    val used = setOf("superpowers:brainstorming", "superpowers:test-driven-development")
    // Nothing typed: the used ones first, each part in the order of the names.
    assertEquals(listOf(brainstorming, tdd, debugging, notes), matchSkills(all, "", used))
    assertEquals(listOf(debugging, notes, brainstorming, tdd).sortedBy { it.name }, matchSkills(all, "", emptySet()))
    assertEquals(listOf(brainstorming), matchSkills(all, "bra", used))
    assertEquals(listOf(brainstorming), matchSkills(all, "BRA", used))
    // `de` starts debugging and is in test-driven-development: the start goes first, though the other was used.
    assertEquals(listOf(debugging, tdd), matchSkills(all, "de", used))
    // Typed with its plugin, as Claude names it.
    assertEquals(listOf(brainstorming), matchSkills(all, "superpowers:bra", used))
    assertEquals(listOf(brainstorming, tdd), matchSkills(all, "superpowers:", used))
    assertEquals(emptyList<SetupSkill>(), matchSkills(all, "brx", used))
    // A skill of the user that has the name of a used skill of a plugin is not marked.
    assertEquals(false, skillIsUsed(SetupSkill("brainstorming", "", "User"), used))
    assertEquals(true, skillIsUsed(debugging, setOf("debugging")))
  }

  @Test
  fun `a row says the name, what it is for and where it is from - and nothing matching is one dim row`() {
    val used = setOf("superpowers:brainstorming")
    assertEquals(SkillRow("brainstorming", "Before any creative work, find out what is wanted", "Superpowers", used = true), skillRow(brainstorming, used))
    assertEquals(SkillRow("release-notes", "Write the notes for a release from the log", "Project", used = false), skillRow(notes, used))
    assertEquals(SkillRow("debugging", "Find the cause before the fix", "User", used = false), skillRow(debugging, used))
    // A plugin j3 has no name for says its own.
    assertEquals("Plugin acme", skillRow(SetupSkill("x", "", "Plugin acme", "acme"), used).source)
    assertEquals("No skill named " to "\$brx", noSkill("brx"))
    assertEquals("↑↓ to move · ⏎ or Tab to insert · Esc to close · used in this thread first", SKILLS_HINT)
  }

  @Test
  fun `the empty box names the skills only for an agent whose skills j3 can read`() {
    assertEquals("Ask for a change. @ files, \$ skills, / commands", placeholder(running = false, canSteer = false, question = false, commands = true, skills = true))
    assertEquals("Ask for a change. @ files, / commands", placeholder(running = false, canSteer = false, question = false, commands = true))
    assertEquals("Ask for a change. @ files, \$ skills", placeholder(running = false, canSteer = false, question = false, commands = false, skills = true))
    assertEquals("Steer or queue. @ files, \$ skills, / commands", placeholder(running = true, canSteer = true, question = false, commands = true, skills = true))
    assertEquals("Ask for a change. @ files, \$ skills, / commands", formPlaceholder(commands = true, skills = true))
    assertEquals(true, hasSkillsReader("claude") && hasSkillsReader("codex"))
    assertEquals(false, hasSkillsReader("replay") || hasSkillsReader("custom-1"))
  }

  @Test
  fun `with nothing that matches the keys of the menu are the keys of the box again, but Esc`() {
    assertEquals(true, skillMenuTakes(rows = 2, enter = true))
    assertEquals(false, skillMenuTakes(rows = 0, enter = true))
    assertEquals(true, skillMenuTakes(rows = 0, enter = false))
    // The menu is drawn only with skills to offer. The dollar of an agent with a reader asks for them again all the same.
    val at = composerTrigger("\$", 1, skills = true)
    assertEquals(true to true, skillMenuShown(at, null, offered = 3) to skillsAsked(at, null))
    assertEquals(false to true, skillMenuShown(at, null, offered = 0) to skillsAsked(at, null))
    assertEquals(false to false, skillMenuShown(at, at, offered = 3) to skillsAsked(at, at))
    assertEquals(false to false, skillMenuShown(composerTrigger("@a", 2, skills = true), null, offered = 3) to skillsAsked(null, null))
  }
}
