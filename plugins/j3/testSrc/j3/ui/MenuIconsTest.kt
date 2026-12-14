package j3.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** The line icons of j3's menus (board `ProjectMenuIcons`; the same style on the thread row menu and the Artifacts row menu). */
class MenuIconsTest {
  @Test
  fun `the project menu and the workspace menu have the icons of the board`() {
    assertEquals(
      listOf("grid", "plus", "minus", "cmd", "info", "window", "grid", "plus", "folder", "clone", "rename", "delete"),
      listOf(
        "All projects", "Add Project…", "Remove from Workspace", "Project Commands…", "About j3", "Open in New Window", "All Workspaces…",
        "New Workspace…", "Open a Folder…", "Clone Repository…", "Rename…", "Delete Workspace…",
      ).map { menuIcon(it) },
    )
  }

  @Test
  fun `every row of the thread row menu and of the Artifacts row menu has an icon`() {
    val thread = listOf(
      "Rename…", "Pin", "Unpin", "Mark Unread", "Mark Read", "Colour label", "Copy", "Thread link", "Folder path", "Branch", "Agent session id",
      "Settle", "Reopen", "New Thread on This Branch", "Continue in New Thread", "Delete…",
    )
    val artifacts = listOf("Open", "Open Source", "Show in Thread", "Send to thread…", "Ask another thread…", "Copy Path")
    assertEquals(emptyList<String>(), (thread + artifacts).filter { menuIcon(it) == null })
    assertEquals("delete", menuIcon("Delete…"))
    assertEquals("copy", menuIcon("Copy Path"))
  }

  @Test
  fun `words of no known row have no icon`() {
    assertNull(menuIcon("Something else"))
  }

  @Test
  fun `issue 10 - Remove from j3 has its own line icon`() {
    assertEquals("removeProject", menuIcon("Remove from j3"))
    assertEquals("removeProject", menuIcon("Remove from j3…"))
  }
}
