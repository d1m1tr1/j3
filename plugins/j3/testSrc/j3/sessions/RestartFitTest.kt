package j3.sessions

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RestartFitTest {
  private val fits = RestartFacts("2.1.352", "2.1.357", accepted = true, canResume = true, live = 0, unsettled = false, fromUser = true, command = false)

  @Test
  fun `a new version starts with a message of the user when nothing runs`() {
    assertTrue(restartsForVersion(fits))
    assertTrue(restartsForVersion(fits.copy(installed = "2.1.340")), "a lower version is another one")
  }

  @Test
  fun `two versions that are not both known, or are the same, restart nothing`() {
    for ((running, installed) in listOf(null to "2.1.357", "2.1.352" to null, null to null, "2.1.352" to "2.1.352", "2.1" to "2.1.0", "no version" to "2.1.357")) {
      assertFalse(restartsForVersion(fits.copy(running = running, installed = installed)), "$running $installed")
    }
  }

  @Test
  fun `each condition of its own keeps the agent`() {
    assertFalse(restartsForVersion(fits.copy(accepted = false)), "the one that runs takes messages, and the installed one could not start")
    assertFalse(restartsForVersion(fits.copy(canResume = false)))
    assertFalse(restartsForVersion(fits.copy(live = 1)))
    assertFalse(restartsForVersion(fits.copy(unsettled = true)))
    assertFalse(restartsForVersion(fits.copy(fromUser = false)))
    assertFalse(restartsForVersion(fits.copy(command = true)))
  }
}
