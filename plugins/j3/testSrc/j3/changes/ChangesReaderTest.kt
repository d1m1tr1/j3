package j3.changes

import j3.withTempHome
import j3.worktrees.git
import j3.worktrees.gitRepo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

class ChangesReaderTest {
  /** A repository with README.md ("hello") and other.txt (three lines), and the commit to measure from. */
  private fun <T> withRepo(block: (repo: Path, base: String) -> T): T = withTempHome { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    Files.writeString(repo.resolve("other.txt"), "one\ntwo\nthree\n")
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "-m", "other")
    block(repo, git(repo, "rev-parse", "HEAD"))
  }

  private fun commit(repo: Path, message: String) {
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "-m", message)
  }

  private val reader = ChangesReader()

  @Test
  fun `a committed edit and an uncommitted edit are both listed`() = withRepo { repo, base ->
    Files.writeString(repo.resolve("README.md"), "hello\nworld\n")
    commit(repo, "readme")
    Files.writeString(repo.resolve("other.txt"), "one\ntwo\n")
    val changes = reader.read(repo.toString(), base)
    assertNull(changes.problem)
    assertEquals(
      listOf(FileChange("README.md", ChangeKind.MODIFIED, 1, 0, false, committed = true),
             FileChange("other.txt", ChangeKind.MODIFIED, 0, 1, false, committed = false)),
      changes.files,
    )
  }

  @Test
  fun `line counts are for the whole change since base`() = withRepo { repo, base ->
    Files.writeString(repo.resolve("README.md"), "hello\na\nb\n")
    commit(repo, "two lines")
    Files.writeString(repo.resolve("README.md"), "hello\na\nb\nc\n")
    assertEquals(listOf(FileChange("README.md", ChangeKind.MODIFIED, 3, 0, false, committed = false)), reader.read(repo.toString(), base).files)
  }

  @Test
  fun `a staged change counts as uncommitted`() = withRepo { repo, base ->
    Files.writeString(repo.resolve("README.md"), "hello\nstaged\n")
    git(repo, "add", "-A")
    assertEquals(listOf(FileChange("README.md", ChangeKind.MODIFIED, 1, 0, false, committed = false)), reader.read(repo.toString(), base).files)
  }

  @Test
  fun `a new untracked file is added with its line count`() = withRepo { repo, base ->
    Files.createDirectories(repo.resolve("notes"))
    Files.writeString(repo.resolve("notes/new.txt"), "a\nb\nc\n")
    assertEquals(listOf(FileChange("notes/new.txt", ChangeKind.ADDED, 3, 0, false, committed = false)), reader.read(repo.toString(), base).files)
  }

  @Test
  fun `a new file that was committed is added and committed`() = withRepo { repo, base ->
    Files.writeString(repo.resolve("new.txt"), "a\n")
    commit(repo, "new")
    assertEquals(listOf(FileChange("new.txt", ChangeKind.ADDED, 1, 0, false, committed = true)), reader.read(repo.toString(), base).files)
  }

  @Test
  fun `a deleted file is listed as deleted`() = withRepo { repo, base ->
    Files.delete(repo.resolve("other.txt"))
    assertEquals(listOf(FileChange("other.txt", ChangeKind.DELETED, 0, 3, false, committed = false)), reader.read(repo.toString(), base).files)
  }

  @Test
  fun `a binary file is listed without counts`() = withRepo { repo, base ->
    Files.write(repo.resolve("image.bin"), byteArrayOf(1, 0, 2, 0, 3))
    val untracked = reader.read(repo.toString(), base).files.single()
    assertEquals(FileChange("image.bin", ChangeKind.ADDED, 0, 0, true, committed = false), untracked)
    commit(repo, "binary")
    assertEquals(FileChange("image.bin", ChangeKind.ADDED, 0, 0, true, committed = true), reader.read(repo.toString(), base).files.single())
  }

  @Test
  fun `ignored files are not listed`() = withRepo { repo, _ ->
    Files.writeString(repo.resolve(".gitignore"), "build/\n")
    commit(repo, "ignore")
    val base = git(repo, "rev-parse", "HEAD")
    Files.createDirectories(repo.resolve("build"))
    Files.writeString(repo.resolve("build/out.txt"), "x")
    assertTrue(reader.read(repo.toString(), base).files.isEmpty())
  }

  @Test
  fun `paths with spaces quotes and accents come through intact`() = withRepo { repo, base ->
    val name = "notes/my file's 'draft' é.txt"
    Files.createDirectories(repo.resolve("notes"))
    Files.writeString(repo.resolve(name), "x\n")
    assertEquals(listOf(name), reader.read(repo.toString(), base).files.map { it.path })
    commit(repo, "odd name")
    Files.writeString(repo.resolve(name), "x\ny\n")
    assertEquals(listOf(FileChange(name, ChangeKind.ADDED, 2, 0, false, committed = false)), reader.read(repo.toString(), base).files)
  }

  @Test
  fun `totals add up and uncommitted files are counted`() = withRepo { repo, base ->
    Files.writeString(repo.resolve("README.md"), "hello\nworld\n")
    commit(repo, "readme")
    Files.writeString(repo.resolve("other.txt"), "one\n")
    Files.write(repo.resolve("image.bin"), byteArrayOf(0, 1))
    val changes = reader.read(repo.toString(), base)
    assertEquals(3, changes.files.size)
    assertEquals(1, changes.added)
    assertEquals(2, changes.removed)
    assertEquals(2, changes.uncommittedFiles)
  }

  @Test
  fun `nothing changed gives an empty list and no problem`() = withRepo { repo, base ->
    val changes = reader.read(repo.toString(), base)
    assertTrue(changes.files.isEmpty())
    assertNull(changes.problem)
  }

  @Test
  fun `no base commit is a problem`() = withRepo { repo, _ ->
    assertEquals("This thread has no starting point recorded, so its changes cannot be listed.", reader.read(repo.toString(), null).problem)
  }

  @Test
  fun `a base commit that is gone is a problem`() = withRepo { repo, _ ->
    val changes = reader.read(repo.toString(), "0123456789abcdef0123456789abcdef01234567")
    assertEquals("The commit this thread started from (01234567) is no longer in the repository.", changes.problem)
    assertTrue(changes.files.isEmpty())
  }

  @Test
  fun `a folder that is not a repository is a problem`() = withTempHome { home ->
    val plain = Files.createDirectories(home.toRealPath().resolve("plain"))
    assertEquals("$plain is not a git repository.", reader.read(plain.toString(), "abc").problem)
  }

  @Test
  fun `before returns the file as it was at base`() = withRepo { repo, base ->
    Files.writeString(repo.resolve("other.txt"), "changed\n")
    commit(repo, "change")
    assertEquals("one\ntwo\nthree\n", reader.before(repo.toString(), base, "other.txt"))
  }

  @Test
  fun `before is null for a file that did not exist, a binary one, and one over the limit`() = withRepo { repo, _ ->
    Files.write(repo.resolve("image.bin"), byteArrayOf(1, 0, 2))
    Files.writeString(repo.resolve("big.txt"), "x".repeat(5_000))
    commit(repo, "more")
    val base = git(repo, "rev-parse", "HEAD")
    assertNull(reader.before(repo.toString(), base, "never-existed.txt"))
    assertNull(reader.before(repo.toString(), base, "image.bin"))
    assertNull(reader.before(repo.toString(), base, "big.txt", maxBytes = 1_000))
    assertEquals(5_000, reader.before(repo.toString(), base, "big.txt")!!.length)
  }
}
