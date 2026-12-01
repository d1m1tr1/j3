package j3.agents

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

class LoginPathTest {
  private fun shell(folder: Path, body: String): String {
    val file = folder.resolve("stand-in-shell")
    Files.writeString(file, "#!/bin/sh\n$body\n")
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"))
    return file.toString()
  }

  @Test
  fun `the login shell's PATH is read, and only that, past what the profile prints`(@TempDir folder: Path) {
    // A stand-in shell that prints a greeting, then runs the command it is given as a login shell would.
    val args = folder.resolve("args")
    val stand = shell(folder, "printf 'Welcome back\\n'\nprintf '%s\\n' \"\$@\" > '$args'\nPATH=/login/bin:/usr/bin\nexport PATH\nshift 2\neval \"\$1\"")
    val path = readLoginPath(stand, limitMs = 5_000)
    assertEquals("/login/bin:/usr/bin", path)
    val given = Files.readAllLines(args)
    assertEquals("-l", given[0])
    assertEquals("-c", given[1])
  }

  @Test
  fun `a shell that does not answer within the limit gives nothing, and is stopped`(@TempDir folder: Path) {
    val stand = shell(folder, "sleep 30")
    val started = System.nanoTime()
    assertNull(readLoginPath(stand, limitMs = 500))
    assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000)
  }

  @Test
  fun `a shell that is not there gives nothing`(@TempDir folder: Path) {
    assertNull(readLoginPath(folder.resolve("no-shell").toString(), limitMs = 500))
  }

  @Test
  fun `the login PATH comes first, then what the app had, then the two folders agents install to when they exist`() {
    val home = "/Users/me"
    val there = setOf("/Users/me/.local/bin", "/opt/homebrew/bin")
    assertEquals(
      "/login/bin:/usr/bin:/app/bin:/Users/me/.local/bin:/opt/homebrew/bin",
      agentPath("/login/bin:/usr/bin", "/usr/bin:/app/bin", home) { it in there },
    )
    // Already on it: not twice. A folder that is not there is not added.
    assertEquals("/opt/homebrew/bin:/usr/bin", agentPath("/opt/homebrew/bin:/usr/bin", null, home) { it == "/opt/homebrew/bin" })
    // No login PATH: what the app had, with the folders.
    assertEquals("/usr/bin:/bin:/Users/me/.local/bin", agentPath(null, "/usr/bin:/bin", home) { it == "/Users/me/.local/bin" })
  }

  @Test
  fun `an environment gets the agent PATH and keeps everything else`() {
    val env = withAgentPath(mapOf("PATH" to "/usr/bin", "HOME" to "/Users/me"), "/login/bin", "/Users/me") { false }
    assertEquals(mapOf("PATH" to "/login/bin:/usr/bin", "HOME" to "/Users/me"), env)
  }
}
