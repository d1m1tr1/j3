package j3.ui.windows

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HeaderTitleTest {
  /** Every character is 10 wide. */
  private fun wide(text: String) = text.length * 10

  @Test
  fun `a title that fits is whole`() {
    assertEquals("worktree j3/paste-fix", wordsThatFit("worktree j3/paste-fix", 400, ::wide))
    assertEquals("All projects", wordsThatFit("  All   projects ", 120, ::wide))
  }

  @Test
  fun `a title that does not fit keeps its whole words, and is never cut inside one`() {
    // `worktree j3/paste-fix` is 210 wide. With room for the first word and the dots, the first word stays.
    assertEquals("worktree…", wordsThatFit("worktree j3/paste-fix", 120, ::wide))
    assertEquals("All…", wordsThatFit("All projects", 110, ::wide))
    assertEquals("Fix paste into…", wordsThatFit("Fix paste into the composer", 180, ::wide))
  }

  @Test
  fun `with no room for its first word a title says nothing, and its tooltip has it`() {
    assertEquals("", wordsThatFit("worktree j3/paste-fix", 60, ::wide))
    assertEquals("", wordsThatFit("All projects", 30, ::wide))
    assertEquals("", wordsThatFit("worktree", 0, ::wide))
    assertEquals("", wordsThatFit("", 100, ::wide))
    // One word that fits alone is whole; one that does not is not drawn in part.
    assertEquals("main", wordsThatFit("main", 40, ::wide))
    assertEquals("", wordsThatFit("main", 39, ::wide))
  }
}
