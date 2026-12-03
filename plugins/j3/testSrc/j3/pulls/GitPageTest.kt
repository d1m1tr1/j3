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

  @Test
  fun `part 20 - git fetches in the background only when the user turns it on, and the page says what that does`() {
    assertEquals("Fetch from remotes in the background", FETCH_SETTING)
    assertEquals("Every 20 minutes, with your own git sign-in. Off: counts update when you fetch, pull or push.", FETCH_NOTE)
    assertEquals(false, j3.settings.SettingsValues().gitBackgroundFetch)
    // Kept in the settings file, and found by the search of the settings under its own words.
    val entry = j3.settings.SETTING_ENTRIES.single { it.id == "git.fetch" }
    assertEquals(j3.settings.SettingsPage.GIT to FETCH_SETTING, entry.page to entry.label)
    assertEquals(listOf("off", "on"), listOf(false, true).map { entry.value(j3.settings.SettingsValues(gitBackgroundFetch = it)) })
    // A file of a j3 before this setting has it off.
    val file = java.nio.file.Files.createTempFile("j3-settings", ".json")
    try {
      java.nio.file.Files.writeString(file, """{"version":1,"pullDrafts":false}""")
      val settings = j3.settings.J3Settings(file).also { it.load() }
      assertEquals(false, settings.values.value.gitBackgroundFetch)
      settings.updateAll { it.copy(gitBackgroundFetch = true) }
      assertEquals(true, j3.settings.J3Settings(file).also { it.load() }.values.value.gitBackgroundFetch)
      assertTrue("\"gitBackgroundFetch\": true" in java.nio.file.Files.readString(file))
    }
    finally {
      java.nio.file.Files.deleteIfExists(file)
    }
  }
}
