package j3.dev

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class WorktreeCleanRealTest {
  @Test
  fun `the command runs in the dev home only`() {
    val same: (String) -> String = { it }
    assertNull(devHomeProblem("/Users/u/.j3-dev", "/Users/u", same))
    assertEquals("the j3.home property is not set: this is not the dev home", devHomeProblem(null, "/Users/u", same))
    assertNotNull(devHomeProblem(" ", "/Users/u", same))
    assertEquals("the j3 home is the user's .j3", devHomeProblem("/Users/u/.j3", "/Users/u", same))
    assertEquals("the j3 home is the user's .j3", devHomeProblem("/Users/u/.j3/dev", "/Users/u", same))
    assertNotNull(devHomeProblem("/Users/u/.j3-other", "/Users/u", same))
    assertNotNull(devHomeProblem("/Users/u/.j3-dev/inner", "/Users/u", same))
  }

  @Test
  fun `a dev home that is a link to the user's home does not pass`(@TempDir dir: Path) {
    val live = Files.createDirectories(dir.resolve(".j3"))
    Files.createSymbolicLink(dir.resolve(".j3-dev"), live)
    assertEquals("the j3 home is the user's .j3", devHomeProblem(dir.resolve(".j3-dev").toString(), dir.toString()))
  }
}
