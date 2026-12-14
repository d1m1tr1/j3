package j3.workspaces

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

class WorkspacesTest {
  @Test
  fun `the title bar names the window's workspace even when it is the only one`() {
    val default = Workspace(DEFAULT_ID, DEFAULT_NAME, emptyList(), null)
    assertEquals("Default", barWorkspaceName(listOf(default), DEFAULT_ID))
    assertEquals("Work", barWorkspaceName(listOf(default, Workspace("work", "Work", emptyList(), null)), "work"))
    // Before the workspaces are read, and for a workspace that is not known, Default's window says Default.
    assertEquals("Default", barWorkspaceName(null, DEFAULT_ID))
    assertNull(barWorkspaceName(listOf(default), "gone"))
    assertEquals("Default · All projects", j3.ui.barProjectText(barWorkspaceName(listOf(default), DEFAULT_ID), "All projects"))
  }

  @Test
  fun `an id is the name in lower case with other characters as one dash`() {
    assertEquals("home", workspaceId("Home", emptySet()))
    assertEquals("my-work-2026", workspaceId("  My  Work, 2026! ", emptySet()))
  }

  @Test
  fun `an id that is taken gets the next number`() {
    assertEquals("home-2", workspaceId("Home", setOf("home")))
    assertEquals("home-3", workspaceId("Home", setOf("home", "home-2")))
    assertEquals("default-2", workspaceId("Default", setOf(DEFAULT_ID)))
  }

  @Test
  fun `a name with no latin letter or digit is workspace`() {
    assertEquals("workspace", workspaceId("Рабочий стол", emptySet()))
    assertEquals("workspace-2", workspaceId("!!!", setOf("workspace")))
  }

  @Test
  fun `an id is 40 characters at most, its number included`() {
    val long = "a".repeat(100)
    assertEquals("a".repeat(40), workspaceId(long, emptySet()))
    assertEquals("a".repeat(38) + "-2", workspaceId(long, setOf("a".repeat(40))))
    // A cut that ends in a dash does not keep it.
    assertEquals("a".repeat(39), workspaceId("a".repeat(39) + " b", emptySet()))
  }

  @Test
  fun `a name needs words and must differ from the others, case aside`() {
    assertEquals("Give the workspace a name.", nameProblem("", listOf("Home")))
    assertEquals("Give the workspace a name.", nameProblem("   ", emptyList()))
    assertEquals("There is already a workspace named Home.", nameProblem("home ", listOf("Default", "Home")))
    assertNull(nameProblem("Work", listOf("Default", "Home")))
  }

  @Test
  fun `a name is 60 characters at most`() {
    assertNull(nameProblem("w".repeat(60), emptyList()))
    assertEquals("Keep the name to 60 characters.", nameProblem("w".repeat(61), emptyList()))
  }

  @Test
  fun `the migration makes one Default with every project`() {
    val projects = listOf("/x/alpha", "/x/beta", "/x/gamma")
    assertEquals(listOf(Workspace(DEFAULT_ID, "Default", projects, null)), migrated(projects))
  }

  @Test
  fun `a thread shows where its project is, a project-less one everywhere, one of no workspace in Default`() {
    val default = Workspace(DEFAULT_ID, "Default", listOf("/x/alpha"), null)
    val home = Workspace("home", "Home", listOf("/x/beta/"), null)
    val all = listOf(default, home)
    // No project: in every workspace.
    assertTrue(shownIn(null, default, all))
    assertTrue(shownIn(null, home, all))
    // A project of one workspace: there only, however its path ends.
    assertTrue(shownIn("/x/beta", home, all))
    assertFalse(shownIn("/x/beta", default, all))
    // A project of no workspace: in Default only.
    assertTrue(shownIn("/x/gone", default, all))
    assertFalse(shownIn("/x/gone", home, all))
    // A project of several workspaces: in each.
    val work = Workspace("work", "Work", listOf("/x/alpha"), null)
    assertTrue(shownIn("/x/alpha", work, all + work))
    assertTrue(shownIn("/x/alpha", default, all + work))
  }

  @Test
  fun `issue 10 - a thread of a removed folder is in no workspace, also when a record still has the folder`() {
    val default = Workspace(DEFAULT_ID, "Default", listOf("/w/shop"), null)
    val work = Workspace("work", "Work", listOf("/w/shop/", "/w/shop-2"), null)
    val all = listOf(default, work)
    val removed = setOf("/w/shop")
    assertFalse(shownIn("/w/shop", default, all, removed))
    assertFalse(shownIn("/w/shop", work, all, removed))
    // A removed folder in no record at all does not fall back to Default either.
    assertFalse(shownIn("/w/shop", default, emptyList<Workspace>().plus(Workspace(DEFAULT_ID, "Default", emptyList(), null)), removed))
    // Another folder of the same start shows.
    assertTrue(shownIn("/w/shop-2", work, all, removed))
    // A thread with no project shows everywhere.
    assertTrue(shownIn(null, default, all, removed))
    assertTrue(shownIn(null, work, all, removed))
  }

  @Test
  fun `issue 10 - a removed folder in projects json is not one of Default's projects`() {
    val default = Workspace(DEFAULT_ID, "Default", emptyList(), null)
    val all = listOf(default)
    assertEquals(listOf("/w/other"), projectsOf(default, all, listOf("/w/shop", "/w/other"), { false }, setOf("/w/shop")))
    // Nor one of a record that still has it.
    val work = Workspace("work", "Work", listOf("/w/shop", "/w/b"), null)
    assertEquals(listOf("/w/b"), projectsOf(work, all + work, emptyList(), { false }, setOf("/w/shop/")))
  }

  @Test
  fun `the folder of a workspace is in the j3 home, Default's the one of today`() {
    val home = Path.of("/h/.j3")
    assertEquals(home.resolve("workspace"), folderOf(home, DEFAULT_ID))
    assertEquals(home.resolve("workspaces").resolve("home-2"), folderOf(home, "home-2"))
  }

  @Test
  fun `an id that is not one j3 makes has no folder`() {
    val home = Path.of("/h/.j3")
    for (id in listOf("../x", "..", ".", "a/b", "/abs", "Home", "", "a".repeat(41), "a b", "a\u0000")) assertNull(folderOf(home, id), id)
  }
}
