package j3.projects

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CloneTabTest {
  @Test
  fun `the newest progress line of git is taken, its phase, percentage and size`() {
    val errors = "Cloning into 'x'...\nremote: Enumerating objects: 50, done.\nremote: Counting objects:  40% (20/50)\rReceiving objects:  10% (5/50)\rReceiving objects:  62% (31/50), 18.00 MiB | 2.10 MiB/s\r"
    assertEquals(CloneProgress("Receiving objects", 62, "18 MB"), cloneProgress(errors))
    assertEquals("Receiving objects · 62% · 18 MB", cloneProgress(errors)!!.text)
    assertEquals(CloneProgress("Counting objects", 40, null), cloneProgress("remote: Counting objects:  40% (20/50)\r"))
    assertEquals(CloneProgress("Receiving objects", 3, "1.5 KB"), cloneProgress("Receiving objects:   3% (1/30), 1.50 KiB | 1 KiB/s\r"))
    assertNull(cloneProgress("Cloning into 'x'...\n"))
    assertNull(cloneProgress(""))
  }

  @Test
  fun `start after clone is off until pressed, and off again after a failure`() {
    val tabs = CloneTabs()
    tabs.begin("/p/x", "file:///s")
    assertFalse(tabs.of("/p/x")!!.startAfter)
    tabs.setStartAfter("/p/x", true)
    assertTrue(tabs.of("/p/x")!!.startAfter)
    tabs.failed("/p/x", "repository not found")
    assertFalse(tabs.of("/p/x")!!.startAfter)
    assertEquals("repository not found", tabs.of("/p/x")!!.problem)
    // Not pressed again on a failed clone: there is nothing to wait for.
    tabs.setStartAfter("/p/x", true)
    assertFalse(tabs.of("/p/x")!!.startAfter)
    // Try again: a clone of the same folder begins, the toggle off as it was left.
    tabs.begin("/p/x", "file:///s")
    assertEquals(CloneTabState("/p/x", "file:///s"), tabs.of("/p/x"))
  }

  @Test
  fun `news of another folder changes nothing, and progress after the end is dropped`() {
    val tabs = CloneTabs()
    tabs.begin("/p/x", "file:///s")
    tabs.progress("/p/y", CloneProgress("Receiving objects", 5, null))
    assertNull(tabs.of("/p/x")!!.progress)
    tabs.setStartAfter("/p/x", true)
    tabs.done("/p/x")
    tabs.progress("/p/x", CloneProgress("Receiving objects", 99, null))
    assertEquals(CloneTabState("/p/x", "file:///s", startAfter = true, done = true), tabs.of("/p/x"))
    tabs.forget("/p/x")
    assertNull(tabs.of("/p/x"))
  }

  @Test
  fun `a clone that failed keeps its line when another one begins`() {
    val tabs = CloneTabs()
    tabs.begin("/p/a", "file:///a")
    tabs.failed("/p/a", "repository not found")
    tabs.begin("/p/b", "file:///b")
    assertEquals("repository not found", tabs.of("/p/a")!!.problem)
    assertEquals(CloneTabState("/p/b", "file:///b"), tabs.of("/p/b"))
  }

  @Test
  fun `the thread of a finished clone starts once, whatever number of tabs ask`() {
    val tabs = CloneTabs()
    tabs.begin("/p/a", "file:///a")
    tabs.setStartAfter("/p/a", true, by = "t-a")
    assertFalse(tabs.claimStart("/p/a", "t-a"))
    tabs.done("/p/a")
    assertTrue(tabs.claimStart("/p/a", "t-a"))
    assertFalse(tabs.claimStart("/p/a", "t-a"))
  }

  @Test
  fun `a line of git shown to the user has no credentials and no token in it`() {
    assertEquals("unable to access 'https://…@example.com/acme/x.git/': 403", safeLine("unable to access 'https://bob:hunter2@example.com/acme/x.git/': 403"))
    assertEquals("Authentication failed for token …", safeLine("Authentication failed for token ghp_abcdefghijklmnopqrstuvwxyz0123456789AB"))
    assertEquals("repository not found", safeLine("repository not found"))
  }

  @Test
  fun `only the thread whose tab pressed Start after clone starts`() {
    val tabs = CloneTabs()
    tabs.begin("/p/a", "file:///a")
    tabs.setStartAfter("/p/a", true, by = "t-a")
    tabs.done("/p/a")
    assertFalse(tabs.claimStart("/p/a", "t-b"))
    assertTrue(tabs.claimStart("/p/a", "t-a"))
    assertFalse(tabs.claimStart("/p/a", "t-a"))
  }
}
