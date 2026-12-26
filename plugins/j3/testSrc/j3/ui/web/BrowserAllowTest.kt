package j3.ui.web

import j3.settings.LinkOpen
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** When j3 asks for its browser on a Linux that keeps it shut (board `BrowserOnLinux`). */
class BrowserAllowTest {
  @Test
  fun `j3 asks only where an administrator can allow it`() {
    assertEquals(BrowserAllow.ASK, browserAllowOf(true, LinuxSandbox.NEEDS_PROFILE))
    assertEquals(BrowserAllow.NOTHING, browserAllowOf(true, LinuxSandbox.WORKS))
    assertEquals(BrowserAllow.NEVER, browserAllowOf(true, LinuxSandbox.OFF))
    assertEquals(BrowserAllow.NOTHING, browserAllowOf(false, LinuxSandbox.NEEDS_PROFILE))
    assertEquals(listOf(BrowserAllow.ASK, BrowserAllow.ASKING, BrowserAllow.FAILED, BrowserAllow.RESTART), BrowserAllow.entries.filter { it.offers })
  }

  @Test
  fun `a closed question for the password leaves all as it was`() {
    assertEquals(BrowserAllow.ASK, afterRule(RuleResult.CANCELLED))
    assertEquals(BrowserAllow.FAILED, afterRule(RuleResult.FAILED))
    assertEquals(BrowserAllow.RESTART, afterRule(RuleResult.ADDED))
  }

  @Test
  fun `a link offers j3 in its menu alone, and a click stays with the system browser`() {
    val menu = linkMenuEntries(local = false, LinkOpen.J3, browser = false, asks = true)
    assertEquals(listOf(LinkMenuAct.SYSTEM to "Click", LinkMenuAct.J3 to "", LinkMenuAct.COPY to ""), menu.map { it.act to it.shortcut })
    assertFalse(linkMenuEntries(local = false, LinkOpen.J3, browser = false).any { it.act == LinkMenuAct.J3 })
  }

  @Test
  fun `the restart names the threads that work`() {
    assertNull(restartWorking(0))
    assertTrue(restartWorking(1)!!.startsWith("1 thread is working."))
    assertTrue(restartWorking(2)!!.startsWith("2 threads are working."))
  }
}
