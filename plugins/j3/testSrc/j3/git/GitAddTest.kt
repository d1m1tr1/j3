package j3.git

import j3.worktrees.git
import j3.worktrees.gitRepo
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** Issue #46: Add to Git stages the new files of the row that j3 read, and nothing else. */
class GitAddTest {
  /** Nothing of the configuration of whoever runs the tests. */
  private val env = mapOf("GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_CONFIG_NOSYSTEM" to "1")

  private fun write(root: Path, path: String, text: String = "x\n") {
    val file = root.resolve(path)
    Files.createDirectories(file.parent)
    Files.writeString(file, text)
  }

  private fun repo(dir: Path): Path = gitRepo(dir.toRealPath().resolve("repo"))
  private fun staged(repo: Path): List<String> = git(repo, "diff", "--cached", "--name-only", "-z").split('\u0000').filter { it.isNotEmpty() }.sorted()
  private fun add(repo: Path, path: String, folder: Boolean = false, max: Int = 5_000) = addToGit(repo.toString(), path, folder, max, env)

  @AfterEach
  fun noSeam() {
    afterAddRead = null
    afterFolderCheck = null
  }

  @Test
  fun `a new file is staged, and nothing else`(@TempDir dir: Path) {
    val repo = repo(dir)
    write(repo, "docs/plan.md")
    write(repo, "docs/other.md")
    assertEquals(AddEnd.Added(1), add(repo, "docs/plan.md"))
    assertEquals(listOf("docs/plan.md"), staged(repo))
  }

  @Test
  fun `a folder stages its new files alone, not a tracked file that changed`(@TempDir dir: Path) {
    val repo = repo(dir)
    write(repo, "docs/old.md")
    git(repo, "add", "docs/old.md")
    git(repo, "commit", "-q", "-m", "old")
    write(repo, "docs/old.md", "changed\n")
    for (name in listOf("a.md", "b.md", "x/c.md")) write(repo, "docs/$name")
    assertEquals(AddEnd.Added(3), add(repo, "docs", folder = true))
    assertEquals(listOf("docs/a.md", "docs/b.md", "docs/x/c.md"), staged(repo))
  }

  @Test
  fun `a file that came between the read and the add is not staged`(@TempDir dir: Path) {
    val repo = repo(dir)
    for (name in listOf("a.md", "b.md")) write(repo, "docs/$name")
    afterAddRead = { write(repo, "docs/late.md") }
    assertEquals(AddEnd.Added(2), add(repo, "docs", folder = true))
    assertEquals(listOf("docs/a.md", "docs/b.md"), staged(repo))
  }

  @Test
  fun `a file that is in Git now, or that Git ignores now, is not added, and says so`(@TempDir dir: Path) {
    val repo = repo(dir)
    write(repo, "docs/plan.md")
    git(repo, "add", "docs/plan.md")
    assertEquals(AddEnd.Refused("plan.md is in Git already."), add(repo, "docs/plan.md"))
    write(repo, "build/out.log")
    write(repo, ".gitignore", "build/\n")
    assertEquals(AddEnd.Refused("Git ignores out.log now: nothing was added."), add(repo, "build/out.log"))
    assertEquals(listOf("docs/plan.md"), staged(repo))
  }

  @Test
  fun `a link on the way and git's own folder take no act`(@TempDir dir: Path) {
    val repo = repo(dir)
    val outside = Files.createDirectories(dir.toRealPath().resolve("outside"))
    write(outside, "plan.md")
    Files.createSymbolicLink(repo.resolve("docs"), outside)
    assertEquals(AddEnd.Refused("plan.md is behind a link now, so j3 does not add it."), add(repo, "docs/plan.md"))
    assertEquals(AddEnd.Refused(j3.ui.right.WHY_GIT), add(repo, ".git/config"))
    assertEquals(emptyList<String>(), staged(repo))
  }

  @Test
  fun `a folder of more new files than the limit is not added`(@TempDir dir: Path) {
    val repo = repo(dir)
    for (n in 1..4) write(repo, "docs/$n.md")
    assertEquals(AddEnd.Refused("docs holds more than 3 new files. Add them in a terminal."), add(repo, "docs", folder = true, max = 3))
    assertEquals(emptyList<String>(), staged(repo))
  }

  @Test
  fun `a name with a space, a star and a leading dash is staged as that name only`(@TempDir dir: Path) {
    val repo = repo(dir)
    for (name in listOf("-x a*.md", "-x ab.md", "-x a.md")) write(repo, name)
    assertEquals(AddEnd.Added(1), add(repo, "-x a*.md"))
    assertEquals(listOf("-x a*.md"), staged(repo))
  }

  @Test
  fun `a read runs no program that the repository names`(@TempDir dir: Path) {
    val repo = repo(dir)
    val marker = dir.toRealPath().resolve("fsmonitor.ran")
    val program = dir.toRealPath().resolve("fsmonitor.sh")
    Files.writeString(program, "#!/bin/sh\ntouch '$marker'\n")
    program.toFile().setExecutable(true)
    git(repo, "config", "core.fsmonitor", program.toString())
    // In Git already: j3 reads, and adds nothing.
    assertEquals(AddEnd.Refused("README.md is in Git already."), add(repo, "README.md"))
    assertFalse(Files.exists(marker))
  }

  @Test
  fun `the Files line names what was added`() {
    assertEquals("Added plan.md to Git.", addedLine("plan.md", folder = false, count = 1))
    assertEquals("Added 12 files of docs to Git.", addedLine("docs", folder = true, count = 12))
    assertEquals("Added 1 file of docs to Git.", addedLine("docs", folder = true, count = 1))
  }

  @Test
  fun `Codex on issue 46 - a new file that became a folder after the read is not added with what it holds`(@TempDir dir: Path) {
    val repo = repo(dir)
    for (name in listOf("a.md", "b.md")) write(repo, "docs/$name")
    afterAddRead = {
      Files.delete(repo.resolve("docs/a.md"))
      write(repo, "docs/a.md/inner.md")
    }
    assertEquals(AddEnd.Refused("a.md is a folder now, so j3 does not add it."), add(repo, "docs", folder = true))
    assertEquals(emptyList<String>(), staged(repo))
  }

  @Test
  fun `Codex on issue 46 - a name that is not text is not handed to git as another name`() {
    assertEquals(listOf("a.md", "b/c.md"), namesAsText(listOf("a.md".toByteArray(), "b/c.md".toByteArray())))
    assertEquals(null, namesAsText(listOf("a.md".toByteArray(), byteArrayOf('x'.code.toByte(), 0xff.toByte()))))
  }

  @Test
  fun `Codex on issue 46 - the take back after an add leaves what another program had staged`(@TempDir dir: Path) {
    val repo = repo(dir)
    for (name in listOf("a.md", "b.md")) write(repo, "docs/$name")
    // After j3's checks: another program stages b.md, and a.md becomes a folder.
    afterFolderCheck = {
      git(repo, "add", "docs/b.md")
      Files.delete(repo.resolve("docs/a.md"))
      write(repo, "docs/a.md/inner.md")
    }
    assertEquals(AddEnd.Refused("a.md is a folder now, so j3 does not add it."), add(repo, "docs", folder = true))
    assertEquals(listOf("docs/b.md"), staged(repo))
  }

  @Test
  fun `Codex on issue 46 - a file that another program staged after the read keeps what it staged`(@TempDir dir: Path) {
    val repo = repo(dir)
    for (name in listOf("a.md", "b.md")) write(repo, "docs/$name")
    afterFolderCheck = {
      write(repo, "docs/b.md", "staged\n")
      git(repo, "add", "docs/b.md")
      write(repo, "docs/b.md", "on the disk\n")
    }
    assertEquals(AddEnd.Added(1), add(repo, "docs", folder = true))
    assertEquals("staged", git(repo, "show", ":docs/b.md"))
    assertEquals(listOf("docs/a.md", "docs/b.md"), staged(repo))
  }
}
