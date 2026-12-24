package j3.dev

import j3.settings.standInRefused
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** `versions-run` presses Run. It may never do so in a window whose Run starts a maker's command (#90). */
class VersionRunGuardTest {
  @Test
  fun `the run does not start while a window, an install or an update of the user is there`() {
    assertNull(standInRefused(emptySet(), emptySet(), emptySet()))
    // Of any agent, not only of the one that the run installs.
    assertTrue("codex" in standInRefused(setOf("codex"), emptySet(), emptySet())!!)
    assertTrue("claude" in standInRefused(emptySet(), setOf("claude"), emptySet())!!)
    assertTrue("opencode" in standInRefused(emptySet(), emptySet(), setOf("opencode"))!!)
  }

  @Test
  fun `a key goes only to a window of the stand-in`() {
    val mine = Any()
    var pressed = 0
    onlyIn(mine, mine) { pressed++ }
    assertEquals(1, pressed)
    assertThrows<NotTheStandIn> { onlyIn(mine, Any()) { pressed++ } }
    // Nor to one that is gone.
    assertThrows<NotTheStandIn> { onlyIn(mine, null) { pressed++ } }
    assertEquals(1, pressed)
  }
}
