package j3.ui.details

import j3.setup.SetupGroup
import j3.setup.SetupRow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The rows of the skills in the block Agent setup: which stand first, and what each says at its right edge. */
class SetupRowsTest {
  private val rows = listOf(
    SetupRow("clean-code-comments", source = "User"), SetupRow("brainstorming", source = "Plugin superpowers"), SetupRow("release-notes", source = "Project"),
    SetupRow("brainstorming", source = "User"), SetupRow("test-driven-development", source = "Plugin superpowers"), SetupRow("lint", source = "Plugin acme-tools"),
  )

  @Test
  fun `the skills the thread used stand first, and the others follow in the order they had`() {
    val used = setOf("superpowers:brainstorming", "superpowers:test-driven-development")
    val ordered = usedFirst(rows, used)
    assertEquals(listOf("brainstorming" to "Plugin superpowers", "test-driven-development" to "Plugin superpowers", "clean-code-comments" to "User", "release-notes" to "Project",
                        "brainstorming" to "User", "lint" to "Plugin acme-tools"), ordered.map { it.name to it.source })
    // The first five rows are drawn: a used skill is among them, with its mark in sight.
    assertEquals(listOf(true, true, false, false, false), shownRows(ordered, expanded = false).first.map { skillUsed(it, used) })
    // Nothing used: the order of the setup.
    assertEquals(rows, usedFirst(rows, emptySet()))
    assertEquals(emptyList<SetupRow>(), usedFirst(emptyList(), used))
  }

  @Test
  fun `a skill of a plugin j3 knows says the plugin's name at its edge, and every other row its source as it is`() {
    assertEquals("Superpowers", sourceShown(SetupGroup.SKILLS, "Plugin superpowers"))
    assertEquals("Codex", sourceShown(SetupGroup.SKILLS, "Plugin  Codex "))
    assertEquals("Plugin acme-tools", sourceShown(SetupGroup.SKILLS, "Plugin acme-tools"))
    assertEquals("User", sourceShown(SetupGroup.SKILLS, "User"))
    assertEquals("Plugin", sourceShown(SetupGroup.SKILLS, "Plugin"))
    // The rows of the other groups say where they are from in full, as their board draws them.
    assertEquals("Plugin codex", sourceShown(SetupGroup.HOOKS, "Plugin codex"))
    assertEquals("Plugin codex", sourceShown(SetupGroup.SUBAGENTS, "Plugin codex"))
  }

  @Test
  fun missingNamesAndDescriptionsHaveExplicitLabels() {
    assertEquals("Plugin 2 (name hidden)", setupName(SetupGroup.PLUGINS, j3.setup.UNNAMED, 1))
    assertEquals("pages", setupName(SetupGroup.PLUGINS, "pages", 2))
    assertEquals("No description provided", setupDetail(SetupGroup.COMMANDS, ""))
    assertEquals("Make a plan", setupDetail(SetupGroup.COMMANDS, "Make a plan"))
    assertEquals("", setupDetail(SetupGroup.SKILLS, ""))
  }
}
