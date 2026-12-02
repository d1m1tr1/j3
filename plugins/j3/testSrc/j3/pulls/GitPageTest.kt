package j3.pulls

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Settings › Git and pull requests (board `Ship`, 5), the pure part. */
class GitPageTest {
  @Test
  fun `the line under Pull requests through gh says what gh is, and never anything it printed but its version`() {
    assertEquals(
      "Found gh 2.62. j3 uses your own gh with whatever sign-in it has, and never reads it.",
      ghFoundLine(GhResult.Done("gh version 2.62.0 (2024-11-14)\nhttps://github.com/cli/cli/releases/tag/v2.62.0\n")),
    )
    assertEquals("gh is not installed. Pull requests open on the compare page instead.", ghFoundLine(GhResult.Problem(GhProblem.NotInstalled)))
    // Something that is no version: gh is there, and nothing of what it printed is said.
    assertEquals("Found gh. j3 uses your own gh with whatever sign-in it has, and never reads it.", ghFoundLine(GhResult.Done("Logged in to github.com account someone")))
    assertTrue("someone" !in ghFoundLine(GhResult.Done("gh version someone")))
    assertEquals("github.com only. Other hosts keep the compare page. j3 never merges or closes a pull request.", GIT_PAGE_FOOTER)
    assertEquals("Create pull requests as drafts", DRAFTS_SETTING)
    assertEquals("The sheet's Draft box starts ticked.", DRAFTS_NOTE)
    assertEquals(true, j3.settings.SettingsValues().pullDrafts)
  }
}
