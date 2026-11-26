package j3

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.nio.file.Path

class J3PathsTest {
  @Test
  fun `home defaults to dot j3 in the user home`() {
    System.clearProperty("j3.home")
    assertEquals(Path.of(System.getProperty("user.home"), ".j3"), J3Paths.home())
  }

  @Test
  fun `home follows the j3 home property`() {
    System.setProperty("j3.home", "/tmp/j3-test")
    try {
      assertEquals(Path.of("/tmp/j3-test"), J3Paths.home())
      assertEquals(Path.of("/tmp/j3-test/worktrees"), J3Paths.worktrees())
      assertEquals(Path.of("/tmp/j3-test/scratch"), J3Paths.scratch())
      assertEquals(Path.of("/tmp/j3-test/spike"), J3Paths.spike())
    }
    finally {
      System.clearProperty("j3.home")
    }
  }
}
