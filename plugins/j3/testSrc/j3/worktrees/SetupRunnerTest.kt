package j3.worktrees

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

class SetupRunnerTest {
  private val dir = Files.createTempDirectory("j3-setup").toRealPath().toString()

  @Test
  fun `a script that succeeds`() {
    val result = SetupRunner().run("echo one; echo two", dir)
    assertTrue(result.ok)
    assertEquals("one\ntwo", result.tail)
  }

  @Test
  fun `a script that fails keeps its last lines`() {
    val result = SetupRunner().run("seq 1 30; exit 3", dir)
    assertFalse(result.ok)
    assertEquals((11..30).joinToString("\n"), result.tail)
  }

  @Test
  fun `a script that hangs is stopped`() {
    val started = System.currentTimeMillis()
    val result = SetupRunner(timeoutSeconds = 1).run("echo before; sleep 30", dir)
    assertTrue(System.currentTimeMillis() - started < 6_000)
    assertFalse(result.ok)
    assertEquals("before\nStopped after 1 s.", result.tail)
  }

  @Test
  fun `the script runs in the given folder`() {
    assertEquals(dir, SetupRunner().run("pwd -P", dir).tail)
  }

  @Test
  fun `errors are part of the output`() {
    val result = SetupRunner().run("echo oops 1>&2; exit 1", dir)
    assertFalse(result.ok)
    assertEquals("oops", result.tail)
  }
}
