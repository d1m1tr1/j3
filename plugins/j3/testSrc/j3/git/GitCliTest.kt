package j3.git

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

class GitCliTest {
  @Test
  fun `a command that does not finish is stopped at the time limit`() {
    val dir = Files.createTempDirectory("j3-git").toString()
    val started = System.currentTimeMillis()
    // Stands in for a git that hangs: it prints something and then never exits.
    val run = runProcess(dir, listOf("/bin/sh", "-c", "echo partial; sleep 30"), timeoutSeconds = 1)
    assertTrue(System.currentTimeMillis() - started < 6_000)
    assertFalse(run.ok)
    assertTrue(run.errors.contains("did not finish"), run.errors)
  }

  @Test
  fun `output and errors are kept apart`() {
    val dir = Files.createTempDirectory("j3-git").toString()
    val run = runProcess(dir, listOf("/bin/sh", "-c", "echo answer; echo warning 1>&2"), timeoutSeconds = 10)
    assertTrue(run.ok)
    assertEquals("answer", run.output)
    assertEquals("warning", run.errors)
  }
}
