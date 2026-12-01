package j3.workspaces

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class WorkspacesTest {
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
}
