package j3.threads

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StayNoteTest {
  @Test
  fun `on macOS the agent is told to stay in the project folder, and what macOS does otherwise`() {
    assertEquals(
      "[j3] Stay in the project folder. Do not search the whole disk, the home folder or other volumes (for example \"find /\" or \"find ~\"): " +
      "macOS then asks the user to let j3 into private folders. If you need something outside, name the exact path or ask the user.",
      stayNote(inProject = true, mac = true))
  }

  @Test
  fun `on Linux and Windows nothing is said of macOS`() {
    val words = stayNote(inProject = true, mac = false)
    assertEquals(
      "[j3] Stay in the project folder. Do not search the whole disk, the home folder or other volumes (for example \"find /\" or \"find ~\"). " +
      "If you need something outside, name the exact path or ask the user.", words)
    assertFalse("macOS" in words)
    assertTrue(isMac("Mac OS X"))
    for (other in listOf("Linux", "Windows 11", "", "FreeBSD")) assertFalse(isMac(other), other)
  }

  @Test
  fun `a thread with no project is told of its folder`() {
    for (mac in listOf(true, false)) assertEquals(stayNote(true, mac).replace("Stay in the project folder", "Stay in this folder"), stayNote(false, mac))
  }

  @Test
  fun `the word goes with the first message and when it is due, and never in front of a command of the agent's own`() {
    val words = stayNote(inProject = true, mac = true)
    assertEquals(words, stayFor("add the test", told = false, due = false, words))
    assertEquals(words, stayFor("go on", told = true, due = true, words))
    assertNull(stayFor("go on", told = true, due = false, words))
    assertNull(stayFor("  /compact", told = false, due = true, words))
  }
}
