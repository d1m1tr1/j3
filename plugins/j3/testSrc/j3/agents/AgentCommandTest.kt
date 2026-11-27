package j3.agents

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

class AgentCommandTest {
  private fun program(folder: Path, name: String, executable: Boolean = true): Path {
    Files.createDirectories(folder)
    val file = Files.writeString(folder.resolve(name), "#!/bin/sh\n")
    file.toFile().setExecutable(executable)
    return file
  }

  @Test
  fun `the first folder on the path that has the program wins`(@TempDir dir: Path) {
    Files.createDirectories(dir.resolve("a"))
    val wanted = program(dir.resolve("b"), "npx")
    program(dir.resolve("c"), "npx")
    val path = listOf("a", "b", "c").joinToString(File.pathSeparator) { dir.resolve(it).toString() }
    assertEquals(wanted.toString(), resolveCommand("npx", path))
  }

  @Test
  fun `a file that is not executable is skipped`(@TempDir dir: Path) {
    program(dir.resolve("a"), "npx", executable = false)
    val wanted = program(dir.resolve("b"), "npx")
    assertEquals(wanted.toString(), resolveCommand("npx", "${dir.resolve("a")}${File.pathSeparator}${dir.resolve("b")}"))
  }

  @Test
  fun `a folder called like the program is skipped`(@TempDir dir: Path) {
    Files.createDirectories(dir.resolve("a/npx"))
    assertNull(resolveCommand("npx", dir.resolve("a").toString()))
  }

  @Test
  fun `no path gives nothing`() {
    assertNull(resolveCommand("npx", null))
    assertNull(resolveCommand("npx", ""))
  }

  @Test
  fun `path entries that do not exist or are empty are skipped`(@TempDir dir: Path) {
    val wanted = program(dir.resolve("b"), "npx")
    val path = listOf(dir.resolve("missing").toString(), "", dir.resolve("b").toString()).joinToString(File.pathSeparator)
    assertEquals(wanted.toString(), resolveCommand("npx", path))
  }

  @Test
  fun `a relative path entry is skipped`(@TempDir dir: Path) {
    // Relative to wherever j3 happens to run, and the agent is started in the thread's folder: not the same place.
    val cwd = Path.of("").toAbsolutePath()
    val relative = runCatching { cwd.relativize(dir) }.getOrNull() ?: return
    program(dir, "npx")
    assertNull(resolveCommand("npx", relative.toString()))
    assertNull(resolveCommand("npx", "."))
  }

  @Test
  fun `the codex command runs the pinned adapter through npx`(@TempDir dir: Path) {
    val npx = program(dir, "npx")
    assertEquals(listOf(npx.toString(), "-y", "@agentclientprotocol/codex-acp@2.12.1"), codexCommand(mapOf("PATH" to dir.toString())))
  }

  @Test
  fun `without npx the codex command says what to install`() {
    val error = assertThrows(IllegalStateException::class.java) { codexCommand(mapOf("PATH" to "/nonexistent-j3")) }
    assertEquals("Codex needs Node.js: npx was not found on your PATH. Install Node.js, then try again.", error.message)
  }

  @Test
  fun `codex has all four permission modes and is offered for new threads`() {
    // Plan is not among them: Codex plans through an option of its own.
    assertEquals(j3.permissions.PermissionMode.entries - j3.permissions.PermissionMode.PLAN, AgentDefinitions.codex.modes)
    assertEquals(
      mapOf(
        j3.permissions.PermissionMode.SUPERVISED to "read-only", j3.permissions.PermissionMode.AUTO_ACCEPT_EDITS to "workspace-write",
        j3.permissions.PermissionMode.AUTO to "agent", j3.permissions.PermissionMode.FULL_ACCESS to "agent-full-access",
      ),
      AgentDefinitions.codex.modeIds,
    )
    assertEquals(listOf("claude", "codex", "replay"), AgentDefinitions.all().map { it.id })
    assertEquals("Codex", AgentDefinitions.byId("codex")?.name)
  }
}
