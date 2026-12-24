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
  fun `the login shell's PATH is read, and only that - what the profile prints is never read`(@TempDir folder: Path) {
    // A stand-in login shell: its profile prints a greeting that looks like an answer, then it runs the command it is given.
    val args = folder.resolve("args")
    val stand = shell(folder, "printf '_J3_PATH_/from/stdout_J3_PATH_\\n'\nprintf '%s\\n' \"\$@\" > '$args'\nPATH=/login/bin:/usr/bin\nexport PATH\nexec /bin/sh -c \"\$3\" \"\$4\"")
    val path = readLoginPath(stand, limitMs = 5_000)
    assertEquals("/login/bin:/usr/bin", path)
    val given = Files.readAllLines(args)
    assertEquals("-l", given[0])
    assertEquals("-c", given[1])
  }

  @Test
  fun `AG2 Codex - what the profile started in the background is stopped with the shell`(@TempDir folder: Path) {
    val pids = folder.resolve("pids")
    val stand = shell(folder, "/bin/sleep 60 >/dev/null 2>&1 &\necho \$! > '$pids'\nPATH=/login/bin\nexport PATH\nexec /bin/sh -c \"\$3\" \"\$4\"")
    assertEquals("/login/bin", readLoginPath(stand, limitMs = 5_000))
    val pid = Files.readString(pids).trim().toLong()
    val alive = ProcessHandle.of(pid).map { handle -> handle.onExit().runCatching { get(3, java.util.concurrent.TimeUnit.SECONDS) }; handle.isAlive }.orElse(false)
    assertEquals(false, alive)
  }

  @Test
  fun `AG2 Codex - a project command's terminal starts with the agents' PATH`() {
    val run = j3.ui.panel.GuardedRun(listOf("/usr/bin/env"), mapOf("J3_RUN_FOLDER" to "/p"))
    assertEquals(mapOf("J3_RUN_FOLDER" to "/p", "PATH" to "/login/bin:/usr/bin"), j3.ui.panel.withRunPath(run, "/login/bin:/usr/bin").env)
    assertEquals(run, j3.ui.panel.withRunPath(run, null))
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

  @Test
  fun `the agents' PATH also has the folder of Intel Homebrew when it exists`() {
    val home = "/Users/me"
    assertEquals("/usr/bin:/Users/me/.local/bin:/opt/homebrew/bin:/usr/local/bin", agentPath("/usr/bin", null, home) { it != "/Users/me/.opencode/bin" })
    assertEquals("/usr/local/bin:/usr/bin", agentPath("/usr/local/bin:/usr/bin", null, home) { it == "/usr/local/bin" })
    assertEquals("/usr/bin", agentPath("/usr/bin", null, home) { false })
  }

  @Test
  fun `the folder of OpenCode's installer is looked in when it is there`() {
    // Its installer names the folder in a file that a login shell does not read.
    val home = "/Users/me"
    assertEquals("/usr/bin:/Users/me/.local/bin:/Users/me/.opencode/bin", agentPath("/usr/bin", null, home) { it.startsWith("/Users/me/") })
    assertEquals("/Users/me/.opencode/bin:/usr/bin", agentPath("/Users/me/.opencode/bin:/usr/bin", null, home) { it == "/Users/me/.opencode/bin" })
    assertEquals("/usr/bin", agentPath("/usr/bin", null, home) { false })
  }

  @Test
  fun `askAgain finds a folder that is new on the login PATH`(@TempDir folder: Path) = kotlinx.coroutines.runBlocking {
    val said = folder.resolve("said")
    Files.writeString(said, "/login/bin")
    val stand = shell(folder, "PATH=`/bin/cat '$said'`\nexport PATH\nexec /bin/sh -c \"\$3\" \"\$4\"")
    val asked = AskedPath { readLoginPath(stand) }
    asked.start()
    assertEquals("/login/bin", asked.get())
    Files.writeString(said, "/login/bin:/new/bin")
    assertEquals("/login/bin", asked.get(), "asked once")
    asked.askAgain()
    assertEquals("/login/bin:/new/bin", asked.get())
  }

  @Test
  fun `askAgain keeps the old answer when the shell fails`() = kotlinx.coroutines.runBlocking {
    val answers = ArrayDeque<() -> String?>(listOf({ "/login/bin" }, { null }, { throw java.io.IOException("no") }))
    val asked = AskedPath { answers.removeFirst()() }
    asked.start()
    assertEquals("/login/bin", asked.get())
    asked.askAgain()
    assertEquals("/login/bin", asked.get())
    asked.askAgain()
    assertEquals("/login/bin", asked.get())
    assertEquals(0, answers.size)
  }
}
