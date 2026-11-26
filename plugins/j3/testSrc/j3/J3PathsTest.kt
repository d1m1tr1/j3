package j3

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.nio.file.Path

class J3PathsTest {
  @Test
  fun `home defaults to dot j3 in the user home`() {
    val previous = System.getProperty("j3.home")
    System.clearProperty("j3.home")
    try {
      assertEquals(Path.of(System.getProperty("user.home"), ".j3"), J3Paths.home())
    }
    finally {
      if (previous != null) System.setProperty("j3.home", previous)
    }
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
  fun `a blank j3 home falls back to the default`() = withHome("  ") {
    assertEquals(Path.of(System.getProperty("user.home"), ".j3"), J3Paths.home())
  }
}
