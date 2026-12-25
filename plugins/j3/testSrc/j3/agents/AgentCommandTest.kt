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
  fun `the pinned Claude adapter is a release, not a preview, and the download text says adapter and its size`() {
    val pkg = claudePackageFor("Mac OS X", "aarch64")!!
    assertEquals("0.119.2", pkg.version)
    assertEquals("https://github.com/agentclientprotocol/claude-agent-acp/releases/download/v0.119.2/claude-agent-acp-darwin-arm64.zip", pkg.archiveUrl)
    assertEquals("0a17566de066e66845f328516ac9aa0bb9831c9abc3232efdf8762359d4ef294", pkg.sha256)
    assertEquals("Downloading the Claude Code adapter 0.119.2 (about 226 MB). This happens once for each version.", downloadText(pkg))
  }

  @Test
  fun `N97 - each system and processor has its own adapter, and one with none says so`() {
    fun made(os: String, arch: String, musl: Boolean = false) = claudePackageFor(os, arch, musl)?.let { Triple(it.archiveUrl.substringAfterLast("claude-agent-acp-"), it.command, it.leftOut) }
    assertEquals(Triple("darwin-x64.zip", "./claude-agent-acp", setOf("claude")), made("Mac OS X", "x86_64"))
    assertEquals(Triple("linux-x64.tar.gz", "./claude-agent-acp", setOf("claude")), made("Linux", "amd64"))
    assertEquals(Triple("linux-arm64.tar.gz", "./claude-agent-acp", setOf("claude")), made("Linux", "aarch64"))
    assertEquals("linux-x64-musl.tar.gz" to "linux-arm64-musl.tar.gz", made("Linux", "amd64", musl = true)!!.first to made("Linux", "aarch64", musl = true)!!.first)
    assertEquals(Triple("windows-x64.zip", "./claude-agent-acp.exe", setOf("claude.exe")), made("Windows 11", "amd64"))
    assertEquals("windows-arm64.zip", made("Windows 11", "aarch64")!!.first)
    val all = listOf("Mac OS X", "Linux", "Windows 11").flatMap { os -> listOf("aarch64", "amd64").map { claudePackageFor(os, it)!! } } + listOf("aarch64", "amd64").map { claudePackageFor("Linux", it, musl = true)!! }
    assertEquals(8, all.map { it.sha256 }.toSet().size)
    assertEquals(true, all.all { it.sha256.matches(Regex("[0-9a-f]{64}")) && it.megabytes in 200..300 && it.version == "0.119.2" })
    assertNull(made("Linux", "riscv64"))
    assertNull(made("FreeBSD", "amd64"))
    assertEquals("The adapter that Claude Code needs is not made for this computer (Linux, riscv64).", noClaudeAdapter("Linux", "riscv64").message)
  }

  @Test
  fun `N97 - a Linux with musl is told from one with glibc`(@TempDir dir: Path) {
    assertEquals(false, isMusl(dir), "nothing is known: the usual one")
    program(dir.resolve("lib"), "ld-musl-aarch64.so.1")
    assertEquals(true, isMusl(dir))
    // Both are there: musl was added to a system of glibc.
    program(dir.resolve("lib"), "ld-linux-aarch64.so.1")
    assertEquals(false, isMusl(dir))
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
    assertEquals(listOf("claude", "codex", "opencode", "gemini", "copilot", "antigravity", "replay"), AgentDefinitions.all().map { it.id })
    assertEquals("Codex", AgentDefinitions.byId("codex")?.name)
  }

  @Test
  fun `AG1 - Antigravity is an agent like Codex - its catalogue command, checked by a handshake, found on the agents' PATH`(@TempDir dir: Path) = kotlinx.coroutines.runBlocking {
    val agy = AgentDefinitions.byId("antigravity")
    assertEquals("Antigravity", agy!!.name)
    val bin = dir.resolve("bin")
    val program = program(bin, "agy")
    suspend fun start(path: String) = (catalogDefinition(AGENT_CATALOG.first { it.id == "antigravity" }, { AgentProgramFinder({ mapOf("PATH" to path) }) })!!.probe as ProbeWay.Handshake).start(null)
    assertEquals(listOf(program.toString(), "acp"), start(bin.toString()).command)
    val missing = runCatching { start(dir.resolve("none").toString()) }.exceptionOrNull() as ProgramProblem
    assertEquals(ProgramProblem.Kind.NOT_INSTALLED to "Antigravity was not found on this computer.", missing.kind to missing.message)
    // Its modes come from its session, as for an agent the user added; it is no agent of the user's.
    assertEquals(true, agy.learnsModes)
    assertNull(agy.custom)
  }

  @Test
  fun `a path entry in a guarded folder of the home folder is not looked in`(@TempDir dir: Path) {
    // A temporary folder stands in for the home folder.
    val home = dir.resolve("me")
    program(home.resolve("Documents/bin"), "npx")
    val wanted = program(dir.resolve("b"), "npx")
    val path = listOf(home.resolve("Documents/bin"), dir.resolve("b")).joinToString(File.pathSeparator)
    assertEquals(wanted.toString(), resolveCommand("npx", path, windows = false, home = home.toString()))
    assertNull(resolveCommand("npx", home.resolve("Documents/bin").toString(), windows = false, home = home.toString()))
  }

  @Test
  fun `a program that the user located in a guarded folder is still found`(@TempDir dir: Path) {
    // A temporary folder stands in for the home folder.
    val home = dir.resolve("me")
    val located = program(home.resolve("Documents/tools"), "agy")
    val env = j3.settings.withProgram(mapOf("PATH" to "/usr/bin"), located.toString(), windows = false)
    fun found() = resolveCommand("agy", env["PATH"], windows = false, home = home.toString())
    // A page of the settings that only holds it leaves nothing behind. It is looked for by its own path.
    assertNull(found())
    assertEquals(located.toString(), ((findProgram("antigravity", env, located.toString()) as ProgramFound.There).program.path))
    assertNull(found())
    // Stored: its folder is looked in.
    LocatedFolders.use(listOf(j3.settings.AgentProgram("antigravity", located.toString())))
    assertEquals(located.toString(), found())
    // Taken out of the settings: passed over again.
    LocatedFolders.use(emptyList())
    assertNull(found())
  }
}
