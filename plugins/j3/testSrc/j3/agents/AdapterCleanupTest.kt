package j3.agents

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** Old adapters of Claude Code go, and nothing else (#90, Task 7). */
class AdapterCleanupTest {
  private val pkg = AgentPackage("claude-acp", "Claude Code adapter", "0.119.2", "https://example.invalid/agent.zip", "00", "./claude-agent-acp")

  private fun version(root: Path, name: String, command: Boolean = true): Path {
    val folder = Files.createDirectories(root.resolve("claude-acp").resolve(name))
    Files.writeString(folder.resolve("claude"), "the copy")
    if (command) Files.writeString(folder.resolve("claude-agent-acp"), "x").toFile().setExecutable(true)
    Files.writeString(folder.resolve(".j3-archive"), "00")
    return folder
  }

  private fun names(root: Path): Set<String> = Files.newDirectoryStream(root.resolve("claude-acp")).use { all -> all.map { it.fileName.toString() }.toSet() }

  @Test
  fun `other versions go once the pinned one is whole`(@TempDir root: Path) {
    for (name in listOf("0.112.0", "0.119.1", "0.119.2")) version(root, name)
    assertEquals(setOf("0.112.0", "0.119.1"), removeOldAdapters(root, pkg) { emptyList() }.toSet())
    assertEquals(setOf("0.119.2"), names(root))
    assertTrue(Files.exists(root.resolve("claude-acp/0.119.2/claude")), "the pinned one is left as it is")
    assertEquals(emptyList<String>(), removeOldAdapters(root, pkg) { error("nothing is old: the processes are not listed") })
  }

  @Test
  fun `nothing goes when the pinned one is missing or half there`(@TempDir root: Path) {
    version(root, "0.112.0")
    assertEquals(emptyList<String>(), removeOldAdapters(root, pkg) { emptyList() })
    version(root, "0.119.2", command = false)
    assertEquals(emptyList<String>(), removeOldAdapters(root, pkg) { emptyList() })
    assertEquals(setOf("0.112.0", "0.119.2"), names(root))
  }

  @Test
  fun `a folder that a process runs from stays, and nothing goes when the processes cannot be listed`(@TempDir root: Path) {
    val old = version(root, "0.112.0")
    val older = version(root, "0.112.0-beta")
    version(root, "0.119.2")
    assertEquals(emptyList<String>(), removeOldAdapters(root, pkg) { null })
    // By the path as j3 writes it, and by the real one.
    assertEquals(emptyList<String>(), removeOldAdapters(root, pkg) { listOf("$old/claude-agent-acp", older.toRealPath().toString() + "/claude --flag") })
    assertEquals(3, names(root).size)
    // The name of one version can begin as another's: only the folder of the process stays.
    assertEquals(listOf("0.112.0"), removeOldAdapters(root, pkg) { listOf("$older/claude") })
    assertEquals(setOf("0.112.0-beta", "0.119.2"), names(root))
  }

  @Test
  fun `a link in the place of a version is not followed and not deleted, and what is no version stays`(@TempDir root: Path, @TempDir other: Path) {
    version(root, "0.119.2")
    val outside = Files.writeString(other.resolve("mine.txt"), "x")
    Files.createSymbolicLink(root.resolve("claude-acp/0.100.0"), other)
    // A link inside an old one goes, and what it leads to stays.
    Files.createSymbolicLink(version(root, "0.112.0").resolve("lib"), other)
    Files.createDirectories(root.resolve("claude-acp/installing-123"))
    Files.createDirectories(root.resolve("claude-acp/notes"))
    for (name in listOf("removing-backup", "removing-1.backup-2026", "removing-1.2-3", "removing-0.112.0-20261223153000")) Files.createDirectories(root.resolve("claude-acp").resolve(name))
    Files.writeString(root.resolve("claude-acp/0.101.0"), "a file")
    Files.createDirectories(root.resolve("other-agent/0.1.0"))
    assertEquals(listOf("0.112.0"), removeOldAdapters(root, pkg) { emptyList() })
    assertEquals(setOf("0.119.2", "0.100.0", "installing-123", "notes", "removing-backup", "removing-1.backup-2026", "removing-1.2-3", "removing-0.112.0-20261223153000", "0.101.0"), names(root))
    assertTrue(Files.exists(outside) && Files.exists(root.resolve("other-agent/0.1.0")))
  }

  @Test
  fun `a link in the place of the agent's folder is not followed`(@TempDir root: Path, @TempDir other: Path) {
    version(other, "0.112.0")
    version(other, "0.119.2")
    Files.createSymbolicLink(root.resolve("claude-acp"), other.resolve("claude-acp"))
    assertEquals(emptyList<String>(), removeOldAdapters(root, pkg) { emptyList() })
    assertEquals(setOf("0.112.0", "0.119.2"), names(other))
  }

  @Test
  fun `one that was not deleted whole is no version any more, and goes the next time`(@TempDir root: Path) {
    version(root, "0.119.2")
    val stuck = version(root, "0.112.0")
    Files.writeString(Files.createDirectories(stuck.resolve("lib")).resolve("a"), "x")
    stuck.resolve("lib").toFile().setWritable(false)
    assertEquals(listOf("0.112.0"), removeOldAdapters(root, pkg) { emptyList() })
    val left = names(root).single { it != "0.119.2" }
    assertTrue(left.startsWith("removing-0.112.0-"), left)
    root.resolve("claude-acp/$left/lib").toFile().setWritable(true)
    removeOldAdapters(root, pkg) { emptyList() }
    assertEquals(setOf("0.119.2"), names(root))
  }

  @Test
  fun `N111 - Codex's old ones go the same way, with the node that runs one kept, and Claude's stay`(@TempDir root: Path) {
    for (name in listOf("2.12.1", "2.16.0", "2.17.0")) Files.createDirectories(root.resolve("codex-acp/$name/node_modules"))
    version(root, "0.112.0")
    val running = "/opt/homebrew/bin/node $root/codex-acp/2.16.0/node_modules/@agentclientprotocol/codex-acp/dist/index.js"
    assertEquals(listOf("2.12.1"), removeOldAdapters(root, "codex-acp", "2.17.0") { listOf(running) })
    assertTrue(Files.exists(root.resolve("codex-acp/2.16.0/node_modules")) && Files.exists(root.resolve("claude-acp/0.112.0")))
  }

  @Test
  fun `the processes of this computer can be listed, this one among them`() {
    val java = ProcessHandle.current().info().command().get()
    assertTrue(java in runningCommands()!!)
  }
}
