package j3.worktrees

import j3.actions.findWorktreeFiles
import j3.changes.ChangesReader
import j3.checkpoints.Checkpoints
import j3.checkpoints.checkpointTest
import j3.disk.junction
import j3.git.placed
import j3.grammars.UNPACKED_MARK
import j3.grammars.removeOlderGrammars
import j3.permissions.inGitFolder
import j3.workspaces.WorkspaceStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** Files that j3 copies, compares and removes on Windows. */
class WindowsWorktreeTest {
  private val gitNames = listOf(".git", "git~1", ".git.", ".git::\$INDEX_ALLOCATION")

  @Test
  fun `every spelling of the repository's own folder is refused on Windows`() {
    for (name in gitNames) {
      assertNull(copyNames("$name/config", windows = true), name)
      assertNull(placed(Path.of("/work"), "$name/config", windows = true), name)
      assertTrue(inGitFolder("/work/$name/config", windows = true), name)
    }
    assertEquals(listOf("git~1", "config"), copyNames("git~1/config", windows = false))
    assertFalse(inGitFolder("/work/git~1/config", windows = false))
    assertFalse(inGitFolder("/work/.gitignore", windows = true))
  }

  @Test
  fun `a name that Windows cannot hold is not copied and not rolled back`() {
    for (name in listOf("aux", "a:b", "a.")) {
      assertNull(copyNames(name, windows = true), name)
      assertNull(placed(Path.of("/work"), name, windows = true), name)
      assertNotNull(copyNames(name, windows = false), name)
      assertNotNull(placed(Path.of("/work"), name, windows = false), name)
    }
  }

  @Test
  fun `on Windows a file is not changed by its mode alone`(): Unit = checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    val program = Files.writeString(repo.resolve("run.sh"), "#!/bin/sh\n")
    program.toFile().setExecutable(true)
    val snapshot = Checkpoints("t1", repo).also { it.windows = false }.snapshot("before turn 1")!!
    program.toFile().setExecutable(false)
    Files.writeString(repo.resolve("README.md"), "changed\n")
    fun changed(windows: Boolean) = ChangesReader().also { it.windows = windows }.readThisTurn(repo.toString(), "t1", snapshot.index).files.map { it.path }
    assertEquals(listOf("README.md"), changed(windows = true))
    if (!j3.agents.ON_WINDOWS) assertEquals(listOf("README.md", "run.sh"), changed(windows = false))
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `files are copied into a worktree, and not through a junction`(@TempDir dir: Path) {
    val top = dir.toRealPath()
    val project = Files.createDirectories(top.resolve("project"))
    val worktree = Files.createDirectories(top.resolve("worktree"))
    Files.writeString(Files.createDirectories(project.resolve("conf")).resolve(".env"), "A=1\n")
    Files.writeString(project.resolve(".env"), "B=1\n")
    junction(project.resolve("lead"), project.resolve("conf"))
    val result = copyToWorktree(project, worktree, listOf(".env", "conf/.env", "lead/.env", "none"))
    assertEquals(listOf(".env", "conf/.env"), result.copied)
    assertEquals(listOf("none"), result.missing)
    assertEquals(listOf("lead/.env" to THROUGH_A_LINK), result.refused)
    assertEquals("A=1\n", Files.readString(worktree.resolve("conf/.env")))
    assertEquals(listOf(".env"), findWorktreeFiles(project) { emptySet() }.names)
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `a workspace is deleted, and what a junction in it leads to stays`(@TempDir dir: Path) {
    val home = Files.createDirectories(dir.toRealPath().resolve("home"))
    val outside = Files.createDirectories(dir.toRealPath().resolve("outside"))
    Files.writeString(outside.resolve("mine.txt"), "mine")
    val store = WorkspaceStore(home)
    val made = store.create("Work")
    val folder = store.folder(made.id)!!
    Files.createDirectories(folder.resolve("in/deep"))
    junction(folder.resolve("in/lead"), outside)
    assertTrue(store.delete(made.id))
    assertFalse(Files.exists(folder))
    assertEquals("mine", Files.readString(outside.resolve("mine.txt")))
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `older grammars are removed under the lock`(@TempDir dir: Path) {
    val root = Files.createDirectories(dir.toRealPath().resolve("j3-grammars"))
    val current = Files.createDirectories(root.resolve("1111111111111111"))
    Files.write(current.resolve(UNPACKED_MARK), ByteArray(0))
    val old = Files.createDirectories(root.resolve("2222222222222222/x")).parent
    assertEquals(listOf(old), removeOlderGrammars(root, current))
    assertTrue(Files.exists(current))
  }
}
