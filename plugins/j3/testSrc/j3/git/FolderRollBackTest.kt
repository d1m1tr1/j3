package j3.git

import j3.worktrees.git
import j3.worktrees.gitRepo
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** Issue #46: a folder's Roll Back… acts on what the folder holds, file by file, as each was seen. */
class FolderRollBackTest {
  private fun write(root: Path, path: String, text: String) {
    val file = root.resolve(path)
    Files.createDirectories(file.parent)
    Files.writeString(file, text)
  }

  private fun repo(dir: Path, vararg files: String): Path {
    val repo = gitRepo(dir.toRealPath().resolve("repo"))
    for (file in files) write(repo, file, "old\n")
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "-m", "files")
    return repo
  }

  @AfterEach
  fun noSeam() {
    afterCopy = null
  }

  @Test
  fun `three changed files go back, a new one stays, and Undo puts back all three`(@TempDir dir: Path) {
    val repo = repo(dir, "docs/a.md", "docs/b.md", "docs/x/c.md", "src/d.kt")
    for (file in listOf("docs/a.md", "docs/b.md", "docs/x/c.md", "src/d.kt")) write(repo, file, "new\n")
    write(repo, "docs/new.md", "new\n")
    val read = readFolderRollBack(repo.toString(), "docs") as FolderRollBackRead.Ready
    assertEquals(listOf("docs/a.md", "docs/b.md", "docs/x/c.md"), read.files.map { it.path })
    val copies = ArrayList<RollBackCopy>()
    val end = rollBackFolder(read.files) { copies += it }
    assertEquals(FolderRollBackEnd(done = 3, left = emptyList(), stopped = null), end)
    for (file in listOf("docs/a.md", "docs/b.md", "docs/x/c.md")) assertEquals("old\n", Files.readString(repo.resolve(file)), file)
    assertEquals("new\n", Files.readString(repo.resolve("src/d.kt")))
    assertEquals("new\n", Files.readString(repo.resolve("docs/new.md")))
    assertEquals(emptyList<String>(), undoFolderRollBack(copies))
    for (file in listOf("docs/a.md", "docs/b.md", "docs/x/c.md")) assertEquals("new\n", Files.readString(repo.resolve(file)), file)
  }

  @Test
  fun `a file written after the read is left and named`(@TempDir dir: Path) {
    val repo = repo(dir, "docs/a.md", "docs/b.md")
    for (file in listOf("docs/a.md", "docs/b.md")) write(repo, file, "new\n")
    val read = readFolderRollBack(repo.toString(), "docs") as FolderRollBackRead.Ready
    write(repo, "docs/a.md", "newer\n")
    val end = rollBackFolder(read.files) {}
    assertEquals(FolderRollBackEnd(done = 1, left = listOf("docs/a.md"), stopped = null), end)
    assertEquals("newer\n", Files.readString(repo.resolve("docs/a.md")))
    assertEquals("old\n", Files.readString(repo.resolve("docs/b.md")))
  }

  @Test
  fun `too many changed files, none, and a file that cannot be read are refused`(@TempDir dir: Path) {
    val repo = repo(dir, "docs/a.md", "docs/b.md", "docs/c.md")
    assertEquals(FolderRollBackRead.Refused("Nothing in docs differs from the last commit."), readFolderRollBack(repo.toString(), "docs"))
    for (file in listOf("docs/a.md", "docs/b.md", "docs/c.md")) write(repo, file, "new\n")
    assertEquals(FolderRollBackRead.Refused("docs holds more than 2 changed files. Roll them back in a terminal."), readFolderRollBack(repo.toString(), "docs", max = 2))
    // A folder at a path that was a file in the last commit: not read, nothing done.
    Files.delete(repo.resolve("docs/c.md"))
    write(repo, "docs/c.md/inner.md", "x\n")
    assertEquals(FolderRollBackRead.Refused("j3 could not read docs/c.md in Git: nothing was done."), readFolderRollBack(repo.toString(), "docs"))
  }

  @Test
  fun `a file staged as new stays, and is named, and a repository below is not entered`(@TempDir dir: Path) {
    val repo = repo(dir, "docs/a.md")
    write(repo, "docs/a.md", "new\n")
    write(repo, "docs/staged.md", "new\n")
    git(repo, "add", "docs/staged.md")
    val inner = gitRepo(repo.resolve("docs/inner"))
    write(inner, "README.md", "changed\n")
    val read = readFolderRollBack(repo.toString(), "docs") as FolderRollBackRead.Ready
    assertEquals(listOf("docs/a.md"), read.files.map { it.path })
    assertEquals(listOf("docs/staged.md"), read.newStay)
    rollBackFolder(read.files) {}
    assertEquals("changed\n", Files.readString(inner.resolve("README.md")))
    assertTrue(Files.exists(repo.resolve("docs/staged.md")))
  }

  @Test
  fun `Codex on issue 46 - a plain repository nested below the folder is not entered, also deeper down`(@TempDir dir: Path) {
    val repo = repo(dir, "docs/a.md", "docs/inner/deep/f.md")
    // The outer repository tracked these files before `docs/inner` became a repository of its own.
    gitRepo(repo.resolve("docs/inner"))
    write(repo, "docs/inner/deep/f.md", "new\n")
    write(repo, "docs/a.md", "new\n")
    val read = readFolderRollBack(repo.toString(), "docs") as FolderRollBackRead.Ready
    assertEquals(listOf("docs/a.md"), read.files.map { it.path })
  }

  @Test
  fun `Codex on issue 46 - a folder with only files staged as new says that they stay`(@TempDir dir: Path) {
    val repo = repo(dir, "docs/a.md")
    write(repo, "docs/staged.md", "new\n")
    git(repo, "add", "docs/staged.md")
    assertEquals(FolderRollBackRead.Refused("Nothing in docs differs from the last commit. Its new files stay as they are: staged.md."), readFolderRollBack(repo.toString(), "docs"))
  }

  @Test
  fun `Codex on issue 46 - the path of a row inside its repository, and the top of a repository below`() {
    assertEquals("docs/a.md", insideRepository("docs/a.md", ""))
    assertEquals("a.md", insideRepository("libs/a.md", "libs"))
    assertEquals("", insideRepository("libs", "libs"))
    assertEquals("libsx/a.md", insideRepository("libsx/a.md", ""))
  }

  @Test
  fun `Codex on issue 46 - a repository made below while the question is open is not rolled back through the outer one`(@TempDir dir: Path) {
    val repo = repo(dir, "docs/a.md", "docs/inner/f.md")
    write(repo, "docs/a.md", "new\n")
    write(repo, "docs/inner/f.md", "new\n")
    val read = readFolderRollBack(repo.toString(), "docs") as FolderRollBackRead.Ready
    assertEquals(listOf("docs/a.md", "docs/inner/f.md"), read.files.map { it.path })
    // While the question is open, docs/inner becomes a repository of its own.
    git(repo.resolve("docs/inner").also { Files.createDirectories(it) }, "init", "-q")
    val end = rollBackFolder(read.files, folder = "docs") {}
    assertEquals(listOf("docs/inner/f.md"), end.left)
    assertEquals("new\n", Files.readString(repo.resolve("docs/inner/f.md")))
    assertEquals("old\n", Files.readString(repo.resolve("docs/a.md")))
  }

  @Test
  fun `Codex on issue 46 - a change that is only staged is rolled back too`(@TempDir dir: Path) {
    val repo = repo(dir, "docs/a.md")
    write(repo, "docs/a.md", "new\n")
    git(repo, "add", "docs/a.md")
    write(repo, "docs/a.md", "old\n")
    val read = readFolderRollBack(repo.toString(), "docs") as FolderRollBackRead.Ready
    assertEquals(listOf("docs/a.md"), read.files.map { it.path })
    assertEquals(FolderRollBackEnd(done = 1, left = emptyList(), stopped = null), rollBackFolder(read.files, folder = "docs") {})
    assertEquals("", git(repo, "diff", "--cached", "--name-only"))
  }
}
