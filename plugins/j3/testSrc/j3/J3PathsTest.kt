package j3

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

class J3PathsTest {
  @Test
  fun `outside tests home defaults to dot j3 in the user home`() {
    assertEquals(Path.of("/Users/u/.j3"), J3Paths.homeFor(null, "/Users/u", test = false))
    assertEquals(Path.of("/Users/u/.j3"), J3Paths.homeFor("  ", "/Users/u", test = false))
    assertEquals(Path.of("/elsewhere"), J3Paths.homeFor("/elsewhere", "/Users/u", test = false))
  }

  @Test
  fun `in a test there is no default home`() {
    for (missing in listOf(null, "", "  ")) {
      val thrown = assertThrows(IllegalStateException::class.java) { J3Paths.homeFor(missing, "/Users/u", test = true) }
      assertEquals("j3.home is not set in a test", thrown.message)
    }
  }

  @Test
  fun `in a test a home inside the dot j3 of the user is refused, also by other words and through a link`() {
    val user = Files.createTempDirectory("j3-user").toRealPath()
    try {
      val live = Files.createDirectories(user.resolve(".j3"))
      Files.createDirectories(live.resolve("threads"))
      val link = Files.createSymbolicLink(user.resolve("link"), live)
      val named = listOf(live.toString(), "$live/", "$live/threads", "$live/not/there", "$user/x/../.j3", link.toString(), "$link/threads", "$link/not/there")
      for (inside in named) {
        val thrown = assertThrows(IllegalStateException::class.java, { J3Paths.homeFor(inside, user.toString(), test = true) }, inside)
        assertEquals("j3.home is not set in a test", thrown.message)
      }
      assertEquals(user.resolve(".j3-dev"), J3Paths.homeFor("$user/.j3-dev", user.toString(), test = true))
      assertEquals(user.resolve("other"), J3Paths.homeFor("$user/other", user.toString(), test = true))
    }
    finally {
      user.toFile().deleteRecursively()
    }
  }

  @Test
  fun `in a test a home that reaches the dot j3 of the user by a link and two dots, or in other letters, is refused`() {
    val user = Files.createTempDirectory("j3-user").toRealPath()
    try {
      // With no `.j3` there yet: on a disk that does not tell capitals from small letters `.J3` would become it.
      assertEquals("j3.home is not set in a test", assertThrows(IllegalStateException::class.java) { J3Paths.homeFor("$user/.J3", user.toString(), test = true) }.message)
      assertEquals("j3.home is not set in a test", assertThrows(IllegalStateException::class.java) { J3Paths.homeFor("$user/.J3/Run", user.toString(), test = true) }.message)
      val live = Files.createDirectories(user.resolve(".j3"))
      val threads = Files.createDirectories(live.resolve("threads"))
      val elsewhere = Files.createTempDirectory("j3-elsewhere").toRealPath()
      try {
        // The link leads into the home; the two dots after it lead to the home itself, not to the folder of the link.
        val link = Files.createSymbolicLink(elsewhere.resolve("link"), threads)
        for (inside in listOf("$link/..", "$link/../run", "$link/../not/there")) {
          val thrown = assertThrows(IllegalStateException::class.java, { J3Paths.homeFor(inside, user.toString(), test = true) }, inside)
          assertEquals("j3.home is not set in a test", thrown.message)
        }
        assertTrue(J3Paths.insideLive(Path.of("$link/.."), user.toString()))
        assertFalse(J3Paths.insideLive(elsewhere, user.toString()))
        assertFalse(J3Paths.insideLive(user.resolve(".j3-dev"), user.toString()))
      }
      finally {
        elsewhere.toFile().deleteRecursively()
      }
    }
    finally {
      user.toFile().deleteRecursively()
    }
  }

  @Test
  fun `in a test the folder for worktrees that a setting names is never in the dot j3 of the user`() {
    val thrown = assertThrows(IllegalStateException::class.java) { j3.worktrees.worktreesRoot("~/.j3/worktrees") }
    assertEquals("j3.home is not set in a test", thrown.message)
    assertThrows(IllegalStateException::class.java) { j3.worktrees.worktreesRoot(System.getProperty("user.home") + "/.j3/trees") }
    // Also by a link and two dots after it: looked at as it is written, before the two dots are taken out.
    val elsewhere = Files.createTempDirectory("j3-elsewhere").toRealPath()
    try {
      val user = Files.createDirectories(elsewhere.resolve("user"))
      val link = Files.createSymbolicLink(elsewhere.resolve("link"), Files.createDirectories(user.resolve(".j3/child")))
      assertThrows(IllegalStateException::class.java) { j3.worktrees.worktreesRootFor("$link/../worktrees", user.toString(), test = true) }
      assertEquals(elsewhere.resolve("trees"), j3.worktrees.worktreesRootFor("$elsewhere/x/../trees", user.toString(), test = true))
      assertEquals(user.resolve("trees"), j3.worktrees.worktreesRootFor("~/trees", user.toString(), test = true))
    }
    finally {
      elsewhere.toFile().deleteRecursively()
    }
    // Outside tests the setting is taken as it is, and nothing is looked at.
    assertEquals(Path.of("/Users/u/.j3/worktrees"), J3Paths.checked(Path.of("/Users/u/.j3/worktrees"), "/Users/u", test = false))
    assertEquals(SuiteHome.dir.resolve("worktrees"), j3.worktrees.worktreesRoot(null))
  }

  @Test
  fun `a test run is known by the property of the listener or of the runner`() {
    assertTrue(J3Paths.testMarker("true", null))
    assertTrue(J3Paths.testMarker(null, "true"))
    assertFalse(J3Paths.testMarker(null, null))
    assertFalse(J3Paths.testMarker("false", ""))
    assertTrue(J3Paths.inTest())
  }

  @Test
  fun `the whole run has a home of its own, and it is not the user's`() {
    val home = J3Paths.home()
    assertEquals(SuiteHome.dir, home)
    assertFalse(home.startsWith(SuiteHome.live))
    assertEquals("true", System.getProperty("j3.test"))
  }

  @Test
  fun `with the home taken away a test fails instead of reaching the user's`() {
    val previous = System.getProperty("j3.home")
    System.clearProperty("j3.home")
    try {
      assertEquals("j3.home is not set in a test", assertThrows(IllegalStateException::class.java) { J3Paths.home() }.message)
      assertEquals("j3.home is not set in a test", assertThrows(IllegalStateException::class.java) { J3Paths.run() }.message)
      assertEquals("j3.home is not set in a test", assertThrows(IllegalStateException::class.java) { J3Paths.cloned() }.message)
    }
    finally {
      System.setProperty("j3.home", previous)
    }
    assertEquals("j3.home is not set in a test", assertThrows(IllegalStateException::class.java) { withHome(SuiteHome.live.resolve("run").toString()) { J3Paths.home() } }.message)
  }

  @Test
  fun `home follows the j3 home property`() = withHome("/tmp/j3-test") {
    assertEquals(Path.of("/tmp/j3-test"), J3Paths.home())
    assertEquals(Path.of("/tmp/j3-test/worktrees"), J3Paths.worktrees())
    assertEquals(Path.of("/tmp/j3-test/scratch"), J3Paths.scratch())
  }

  @Test
  fun `workspace threads and agents live under home`() = withHome("/tmp/j3-test") {
    assertEquals(Path.of("/tmp/j3-test/workspace"), J3Paths.workspace())
    assertEquals(Path.of("/tmp/j3-test/threads"), J3Paths.threads())
    assertEquals(Path.of("/tmp/j3-test/agents"), J3Paths.agents())
  }

  @Test
  fun `cloned projects go to the user's folder, and in a test to the test's home`() {
    assertEquals(Path.of("/Users/u/j3-projects"), J3Paths.clonedFor("/Users/u", test = false) { error("not asked") })
    assertEquals(Path.of("/t/home/j3-projects"), J3Paths.clonedFor("/Users/u", test = true) { Path.of("/t/home") })
    assertEquals(SuiteHome.dir.resolve("j3-projects"), j3.projects.cloneRoot())
  }

  @Test
  fun `the names that differ between two listings`() {
    assertEquals(emptyList<String>(), changedNames(listOf("a", "b"), listOf("b", "a")))
    assertEquals(listOf("+run", "-tmp"), changedNames(listOf("a", "tmp"), listOf("a", "run")))
  }

  @Test
  fun `nothing was made at the top of the dot j3 of the user since the run began`() {
    assertEquals(emptyList<String>(), SuiteHome.changedInLive())
  }
}
