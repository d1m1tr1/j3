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
  fun `line totals are given only when every changed line was counted`() = withRepo { repo, base ->
    Files.writeString(repo.resolve("README.md"), "hello\nworld\n")
    Files.writeString(repo.resolve("new.txt"), "a\nb\n")
    // A picture has no lines to count: it does not make the total unknown.
    Files.write(repo.resolve("picture.bin"), byteArrayOf(1, 0, 2, 0, 3))
    val counted = reader.read(repo.toString(), base)
    assertEquals(0, counted.uncounted)
    assertEquals(3 to 0, lineTotals(counted))
    // A new text file too large to count: the total would be short by all its lines.
    Files.writeString(repo.resolve("huge.txt"), "line\n".repeat(250_000))
    val short = reader.read(repo.toString(), base)
    assertEquals(1, short.uncounted)
    assertNull(lineTotals(short))
    // A large file that is not text is like the picture.
    Files.delete(repo.resolve("huge.txt"))
    Files.write(repo.resolve("huge.bin"), ByteArray(1_200_000))
    assertEquals(3 to 0, lineTotals(reader.read(repo.toString(), base)))
    // More files than are listed: the rest were not counted.
    assertNull(lineTotals(ThreadChanges(counted.files, null, notListed = 1)))
    assertNull(lineTotals(ThreadChanges(emptyList(), "not a git repository")))
    assertEquals(0 to 0, lineTotals(ThreadChanges(emptyList(), null)))
  }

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
  fun `a file deleted in a commit and written again is one entry, not two`() = withRepo { repo, base ->
    git(repo, "rm", "-q", "other.txt")
    git(repo, "commit", "-q", "-m", "remove")
    Files.writeString(repo.resolve("other.txt"), "brand new\n")
    val file = reader.read(repo.toString(), base).files.single()
    assertEquals(FileChange("other.txt", ChangeKind.MODIFIED, 1, 3, false, committed = false), file)
  }

  @Test
  fun `a staged rename lists the old path as deleted and the new one as added`() = withRepo { repo, base ->
    git(repo, "mv", "README.md", "RENAMED.md")
    val files = reader.read(repo.toString(), base).files
    assertEquals(listOf("README.md" to ChangeKind.DELETED, "RENAMED.md" to ChangeKind.ADDED), files.map { it.path to it.kind })
    assertEquals(listOf(false, false), files.map { it.committed })
  }

  @Test
  fun `a starting point that is not a commit id is refused before git sees it`() = withRepo { repo, _ ->
    assertEquals("This thread's starting point is not a commit id, so its changes cannot be listed.", reader.read(repo.toString(), "--output=/tmp/x").problem)
    assertEquals("This thread's starting point is not a commit id, so its changes cannot be listed.", reader.read(repo.toString(), "main").problem)
  }

  @Test
  fun `a file named like the starting commit does not confuse git`() = withRepo { repo, base ->
    Files.writeString(repo.resolve(base), "a file whose name is the commit id\n")
    val changes = reader.read(repo.toString(), base)
    assertNull(changes.problem)
    assertEquals(listOf(base), changes.files.map { it.path })
  }

  @Test
  fun `many untracked files are listed up to a limit and the rest are counted`() = withRepo { repo, base ->
    Files.createDirectories(repo.resolve("generated"))
    repeat(260) { Files.writeString(repo.resolve("generated/f%03d.txt".format(it)), "x\n") }
    val changes = reader.read(repo.toString(), base)
    assertEquals(200, changes.files.size)
    assertEquals(60, changes.notListed)
  }

  @Test
  fun `reading does not take the repository's index lock`() = withRepo { repo, base ->
    Files.writeString(repo.resolve("README.md"), "hello\nchanged\n")
    // An agent running git at the same moment holds this lock; a reader that wanted it too would fail or make the agent fail.
    val lock = repo.resolve(".git/index.lock")
    Files.writeString(lock, "")
    try {
      val changes = reader.read(repo.toString(), base)
      assertNull(changes.problem)
      assertEquals(listOf("README.md"), changes.files.map { it.path })
    }
    finally {
      Files.deleteIfExists(lock)
    }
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

  @Test
  fun `the uncommitted scope lists what differs from the last commit, and says which commit that is`() = withRepo { repo, base ->
    // Committed since the thread started: part of "since start", not of "uncommitted".
    Files.writeString(repo.resolve("README.md"), "hello\nworld\n")
    commit(repo, "readme")
    Files.writeString(repo.resolve("other.txt"), "one\ntwo\n")
    Files.writeString(repo.resolve("new.txt"), "a\nb\n")
    val head = git(repo, "rev-parse", "HEAD")
    val uncommitted = reader.readUncommitted(repo.toString())
    assertNull(uncommitted.problem)
    assertEquals(listOf("new.txt", "other.txt"), uncommitted.files.map { it.path })
    assertEquals(listOf(ChangeKind.ADDED, ChangeKind.MODIFIED), uncommitted.files.map { it.kind })
    assertTrue(uncommitted.files.none { it.committed })
    assertEquals(head, uncommitted.base)
    assertEquals("one\ntwo\nthree\n", reader.before(repo.toString(), uncommitted.base!!, "other.txt"))
    // Since start has all three, measured from the thread's own commit.
    val sinceStart = reader.read(repo.toString(), base)
    assertEquals(listOf("README.md", "new.txt", "other.txt"), sinceStart.files.map { it.path })
    assertEquals(base, sinceStart.base)
    // Nothing uncommitted is an empty list, not a problem.
    commit(repo, "all")
    assertEquals(ThreadChanges(emptyList(), null, base = git(repo, "rev-parse", "HEAD")), reader.readUncommitted(repo.toString()))
  }

  @Test
  fun `the uncommitted scope of a repository with no commit, or of a folder that is none, is a stated problem`() = withTempHome { home ->
    val empty = Files.createDirectories(home.toRealPath().resolve("empty"))
    git(empty, "init", "-q", "-b", "main")
    Files.writeString(empty.resolve("a.txt"), "a\n")
    assertEquals("This repository has no commit yet, so there is nothing to compare with.", reader.readUncommitted(empty.toString()).problem)
    val plain = Files.createDirectories(home.toRealPath().resolve("plain"))
    assertEquals("$plain is not a git repository.", reader.readUncommitted(plain.toString()).problem)
  }
}
