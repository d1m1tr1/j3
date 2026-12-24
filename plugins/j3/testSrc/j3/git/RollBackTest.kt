package j3.git

import j3.changes.ChangeKind
import j3.changes.FileChange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class RollBackTest {
  private fun git(repo: Path, vararg args: String): String {
    val process = ProcessBuilder(listOf("git", "-c", "user.email=t@t", "-c", "user.name=t", "-c", "commit.gpgsign=false",
                                        // Its maintenance goes on after the commit, and writes in the folder while the test deletes it.
                                        "-c", "maintenance.auto=false") + args).directory(repo.toFile()).redirectErrorStream(true).start()
    val out = process.inputStream.readBytes().toString(Charsets.UTF_8)
    assertEquals(0, process.waitFor(), out)
    return out
  }

  private fun repo(dir: Path): Path {
    val repo = Files.createDirectories(dir.toRealPath().resolve("repo"))
    git(repo, "init", "-q")
    Files.createDirectories(repo.resolve("src"))
    Files.writeString(repo.resolve("src/feed.go"), "one\n")
    Files.writeString(repo.resolve("other.go"), "other\n")
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "-m", "one")
    return repo
  }

  private fun change(kind: ChangeKind, committed: Boolean = false, untracked: Boolean = false) = FileChange("a", kind, 1, 0, false, committed, untracked)

  @Test
  fun `the rule of the dim entry, from memory`() {
    assertEquals(ROLL_BACK_NOT_IN_GIT, rollBackOffer(change(ChangeKind.ADDED, untracked = true)))
    assertNull(rollBackOffer(change(ChangeKind.ADDED, committed = true).copy(committed = false, kind = ChangeKind.MODIFIED)))
    assertEquals(ROLL_BACK_SAME, rollBackOffer(change(ChangeKind.MODIFIED, committed = true)))
    assertNull(rollBackOffer(change(ChangeKind.MODIFIED)))
  }

  @Test
  fun `a changed file goes back, and the rest of the index stays`(@TempDir dir: Path) {
    val repo = repo(dir)
    Files.writeString(repo.resolve("src/feed.go"), "two\n")
    Files.writeString(repo.resolve("other.go"), "staged\n")
    git(repo, "add", "other.go")
    val facts = readRollBack(repo.toString(), "src/feed.go")!!
    assertTrue(facts.inCommit && facts.differs)
    assertNull(rollBack(facts))
    assertEquals("one\n", Files.readString(repo.resolve("src/feed.go")))
    assertEquals("M  other.go\n", git(repo, "status", "--porcelain"))
  }

  @Test
  fun `a staged file goes back in the index and on the disk`(@TempDir dir: Path) {
    val repo = repo(dir)
    Files.writeString(repo.resolve("src/feed.go"), "two\n")
    git(repo, "add", "src/feed.go")
    assertNull(rollBack(readRollBack(repo.toString(), "src/feed.go")!!))
    assertEquals("", git(repo, "status", "--porcelain"))
    assertEquals("one\n", Files.readString(repo.resolve("src/feed.go")))
  }

  @Test
  fun `a file deleted in the index and made again goes back`(@TempDir dir: Path) {
    val repo = repo(dir)
    git(repo, "rm", "-q", "--cached", "src/feed.go")
    Files.writeString(repo.resolve("src/feed.go"), "again\n")
    assertNull(rollBack(readRollBack(repo.toString(), "src/feed.go")!!))
    assertEquals("", git(repo, "status", "--porcelain"))
  }

  @Test
  fun `an added file and a repository with no commit are not in Git`(@TempDir dir: Path) {
    val repo = repo(dir)
    Files.writeString(repo.resolve("new.go"), "new\n")
    git(repo, "add", "new.go")
    assertEquals(ROLL_BACK_NOT_IN_GIT, rollBack(readRollBack(repo.toString(), "new.go")!!))
    assertEquals("new\n", Files.readString(repo.resolve("new.go")))
    val empty = Files.createDirectories(dir.toRealPath().resolve("empty"))
    git(empty, "init", "-q")
    Files.writeString(empty.resolve("a.go"), "a\n")
    assertEquals(ROLL_BACK_NOT_IN_GIT, rollBack(readRollBack(empty.toString(), "a.go")!!))
    assertEquals("a\n", Files.readString(empty.resolve("a.go")))
  }

  @Test
  fun `a file with no change is said so`(@TempDir dir: Path) {
    val repo = repo(dir)
    assertEquals(ROLL_BACK_SAME, rollBack(readRollBack(repo.toString(), "src/feed.go")!!))
  }

  @Test
  fun `a file that changed while the question was open keeps its bytes`(@TempDir dir: Path) {
    val repo = repo(dir)
    Files.writeString(repo.resolve("src/feed.go"), "two\n")
    val facts = readRollBack(repo.toString(), "src/feed.go")!!
    Files.writeString(repo.resolve("src/feed.go"), "three, longer\n")
    assertNotNull(rollBack(facts))
    assertEquals("three, longer\n", Files.readString(repo.resolve("src/feed.go")))
  }

  @Test
  fun `a name with star and bracket is taken as it is`(@TempDir dir: Path) {
    val repo = repo(dir)
    Files.writeString(repo.resolve("a*.go"), "star\n")
    Files.writeString(repo.resolve("a[1].go"), "bracket\n")
    Files.writeString(repo.resolve("ab.go"), "plain\n")
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "-m", "two")
    Files.writeString(repo.resolve("a*.go"), "changed\n")
    Files.writeString(repo.resolve("ab.go"), "changed too\n")
    assertNull(rollBack(readRollBack(repo.toString(), "a*.go")!!))
    assertEquals("star\n", Files.readString(repo.resolve("a*.go")))
    assertEquals("changed too\n", Files.readString(repo.resolve("ab.go")))
  }

  @Test
  fun `a link that became a file and a folder on the way that is a link now are not rolled back`(@TempDir dir: Path) {
    val repo = repo(dir)
    Files.createSymbolicLink(repo.resolve("ln"), Path.of("other.go"))
    git(repo, "add", "ln")
    git(repo, "commit", "-q", "-m", "link")
    Files.delete(repo.resolve("ln"))
    Files.writeString(repo.resolve("ln"), "a file now\n")
    val facts = readRollBack(repo.toString(), "ln")!!
    // The question was about the file: it changed into nothing else, so Roll Back puts the link back, as the commit has it.
    assertNull(rollBack(facts))
    assertTrue(Files.isSymbolicLink(repo.resolve("ln")))
    val outside = Files.createDirectories(dir.toRealPath().resolve("outside"))
    Files.writeString(outside.resolve("feed.go"), "outside\n")
    Files.writeString(repo.resolve("src/feed.go"), "two\n")
    val before = readRollBack(repo.toString(), "src/feed.go")!!
    Files.move(repo.resolve("src"), repo.resolve("src-old"))
    Files.createSymbolicLink(repo.resolve("src"), outside)
    assertNotNull(rollBack(before))
    assertNull(readRollBack(repo.toString(), "src/feed.go"))
    assertEquals("outside\n", Files.readString(outside.resolve("feed.go")))
  }

  @Test
  fun `a taken index lock says git's own words`(@TempDir dir: Path) {
    val repo = repo(dir)
    Files.writeString(repo.resolve("src/feed.go"), "two\n")
    val facts = readRollBack(repo.toString(), "src/feed.go")!!
    Files.writeString(repo.resolve(".git/index.lock"), "")
    val said = rollBack(facts)
    assertNotNull(said)
    assertTrue(said!!.contains("lock"), said)
    assertEquals("two\n", Files.readString(repo.resolve("src/feed.go")))
  }

  @Test
  fun `a file in a submodule goes back in the submodule, and the outer index stays`(@TempDir dir: Path) {
    val inner = repo(Files.createDirectories(dir.resolve("inner")))
    val outer = repo(Files.createDirectories(dir.resolve("outer")))
    git(outer, "-c", "protocol.file.allow=always", "submodule", "add", "-q", inner.toString(), "sub")
    git(outer, "commit", "-q", "-m", "sub")
    val sub = outer.resolve("sub")
    Files.writeString(sub.resolve("src/feed.go"), "inner change\n")
    val before = git(outer, "status", "--porcelain")
    assertNull(rollBack(readRollBack(sub.toString(), "src/feed.go")!!))
    assertEquals("one\n", Files.readString(sub.resolve("src/feed.go")))
    assertEquals("", git(sub, "status", "--porcelain"))
    assertTrue(before.contains("sub"), before)
    assertEquals("", git(outer, "status", "--porcelain"))
  }
  @Test
  fun `a path that is a folder in the last commit and a file now is not rolled back, and no file below it changes`(@TempDir dir: Path) {
    val repo = repo(dir)
    Files.move(repo.resolve("src"), repo.resolve("src-moved"))
    Files.writeString(repo.resolve("src"), "a file in the place of the folder\n")
    // `git restore -- src` would put back the whole folder of the last commit and erase this file.
    assertNull(readRollBack(repo.toString(), "src"))
    assertEquals("a file in the place of the folder\n", Files.readString(repo.resolve("src")))
  }

  @Test
  fun `a change of the same size at the same time is seen, and its bytes stay`(@TempDir dir: Path) {
    val repo = repo(dir)
    val file = repo.resolve("src/feed.go")
    Files.writeString(file, "two\n")
    val time = Files.getLastModifiedTime(file)
    val facts = readRollBack(repo.toString(), "src/feed.go")!!
    Files.writeString(file, "TWO\n")
    Files.setLastModifiedTime(file, time)
    assertNotNull(rollBack(facts))
    assertEquals("TWO\n", Files.readString(file))
  }

  @Test
  fun `a change of the index while the question was open is seen, and the staged text stays`(@TempDir dir: Path) {
    val repo = repo(dir)
    Files.writeString(repo.resolve("src/feed.go"), "two\n")
    val facts = readRollBack(repo.toString(), "src/feed.go")!!
    val blob = Files.writeString(dir.resolve("staged.txt"), "staged meanwhile\n")
    val oid = git(repo, "hash-object", "-w", blob.toString()).trim().lines().last()
    git(repo, "update-index", "--cacheinfo", "100644", oid, "src/feed.go")
    assertNotNull(rollBack(facts))
    assertEquals(oid, git(repo, "rev-parse", ":src/feed.go").trim())
    assertEquals("two\n", Files.readString(repo.resolve("src/feed.go")))
  }

  @Test
  fun `a commit while the question was open is seen, and nothing goes back`(@TempDir dir: Path) {
    val repo = repo(dir)
    Files.writeString(repo.resolve("src/feed.go"), "two\n")
    val facts = readRollBack(repo.toString(), "src/feed.go")!!
    git(repo, "commit", "-q", "--allow-empty", "-m", "meanwhile")
    assertNotNull(rollBack(facts))
    assertEquals("two\n", Files.readString(repo.resolve("src/feed.go")))
  }

  @Test
  fun `a repository named through a link is refused`(@TempDir dir: Path) {
    val repo = repo(dir)
    Files.writeString(repo.resolve("src/feed.go"), "two\n")
    val link = Files.createSymbolicLink(dir.toRealPath().resolve("link"), repo)
    assertNull(readRollBack(link.toString(), "src/feed.go"))
    assertEquals("two\n", Files.readString(repo.resolve("src/feed.go")))
  }

  @Test
  fun `a folder that is no repository any more is not rolled back by the repository around it`(@TempDir dir: Path) {
    val outer = repo(dir)
    // The outer repository has its own src/feed.go in the folder that becomes a repository of its own.
    val inner = outer.resolve("src")
    git(inner, "init", "-q")
    git(inner, "add", "-A")
    git(inner, "commit", "-q", "-m", "inner")
    Files.writeString(inner.resolve("feed.go"), "two\n")
    val facts = readRollBack(inner.toString(), "feed.go")!!
    Files.move(inner.resolve(".git"), dir.toRealPath().resolve("inner-git"))
    assertNotNull(rollBack(facts))
    assertEquals("two\n", Files.readString(inner.resolve("feed.go")))
  }
  @Test
  fun `a file whose index has files below its name is not rolled back`(@TempDir dir: Path) {
    val repo = repo(dir)
    git(repo, "rm", "-q", "--cached", "other.go")
    Files.delete(repo.resolve("other.go"))
    Files.createDirectories(repo.resolve("other.go"))
    Files.writeString(repo.resolve("other.go/staged.txt"), "staged below\n")
    git(repo, "add", "other.go/staged.txt")
    Files.delete(repo.resolve("other.go/staged.txt"))
    Files.delete(repo.resolve("other.go"))
    Files.writeString(repo.resolve("other.go"), "a file again\n")
    assertNull(readRollBack(repo.toString(), "other.go"))
    assertTrue(git(repo, "ls-files", "-s").contains("other.go/staged.txt"))
  }
  @Test
  fun `a write while the act reads Git keeps its bytes`(@TempDir dir: Path) {
    val repo = repo(dir)
    val file = repo.resolve("src/feed.go")
    Files.writeString(file, "two\n")
    val facts = readRollBack(repo.toString(), "src/feed.go")!!
    afterStamp = { Files.writeString(file, "written by an agent meanwhile\n") }
    try {
      assertNotNull(rollBack(facts))
    }
    finally {
      afterStamp = null
    }
    assertEquals("written by an agent meanwhile\n", Files.readString(file))
  }

  @Test
  fun `only a file that no commit has is dim as not in Git, from memory`() {
    // Added since the start, then committed and changed again: the last commit has it, and the read of Git decides.
    assertNull(rollBackOffer(change(ChangeKind.ADDED)))
    assertEquals(ROLL_BACK_NOT_IN_GIT, rollBackOffer(change(ChangeKind.ADDED, untracked = true)))
  }
  @Test
  fun `a file with no change since the start is not dim, as a commit since can differ from it and the read of Git decides`() {
    assertNull(rollBackOffer(null))
  }

  @Test
  fun `#45 - a copy of the index and the file is kept before the roll back, and Undo puts both back`(@TempDir dir: Path) {
    val repo = repo(dir)
    Files.writeString(repo.resolve("src/feed.go"), "two\n")
    git(repo, "add", "src/feed.go")
    Files.writeString(repo.resolve("src/feed.go"), "three\n")
    var kept: RollBackCopy? = null
    assertNull(rollBack(readRollBack(repo.toString(), "src/feed.go")!!) { kept = it })
    val copy = kept!!
    assertEquals("one\n", Files.readString(repo.resolve("src/feed.go")))
    assertEquals("", git(repo, "status", "--porcelain"))
    // The copy is a commit that a ref of j3 holds: git keeps it.
    assertTrue(git(repo, "for-each-ref", "--format=%(refname)", "refs/j3/rollback/").trim().startsWith("refs/j3/rollback/"))
    assertNull(undoRollBack(copy))
    assertEquals("three\n", Files.readString(repo.resolve("src/feed.go")))
    assertEquals("two\n", git(repo, "show", ":src/feed.go"))
  }

  @Test
  fun `#45 - a file deleted on the disk and in the index comes back as deleted`(@TempDir dir: Path) {
    val repo = repo(dir)
    // Another file keeps the folder: a roll back does not make the folders on the way.
    Files.writeString(repo.resolve("src/keep.txt"), "k\n")
    git(repo, "rm", "-q", "src/feed.go")
    var kept: RollBackCopy? = null
    assertNull(rollBack(readRollBack(repo.toString(), "src/feed.go")!!) { kept = it })
    assertEquals("one\n", Files.readString(repo.resolve("src/feed.go")))
    assertNull(undoRollBack(kept!!))
    assertFalse(Files.exists(repo.resolve("src/feed.go")))
    assertEquals("D  src/feed.go\n?? src/\n", git(repo, "status", "--porcelain"))
  }

  @Test
  fun `#45 - no copy, no roll back`(@TempDir dir: Path) {
    val repo = repo(dir)
    Files.writeString(repo.resolve("src/feed.go"), "two\n")
    val facts = readRollBack(repo.toString(), "src/feed.go")!!
    keepFails = true
    try {
      assertEquals("j3 could not keep a copy of feed.go: nothing was done.", rollBack(facts))
    }
    finally {
      keepFails = false
    }
    assertEquals("two\n", Files.readString(repo.resolve("src/feed.go")))
    assertEquals("", git(repo, "for-each-ref", "refs/j3/rollback/"))
  }

  @Test
  fun `#45 - Undo does nothing to a file that changed since the roll back`(@TempDir dir: Path) {
    val repo = repo(dir)
    Files.writeString(repo.resolve("src/feed.go"), "two\n")
    var kept: RollBackCopy? = null
    assertNull(rollBack(readRollBack(repo.toString(), "src/feed.go")!!) { kept = it })
    Files.writeString(repo.resolve("src/feed.go"), "four\n")
    assertEquals("feed.go changed since the roll back: Undo did nothing.", undoRollBack(kept!!))
    assertEquals("four\n", Files.readString(repo.resolve("src/feed.go")))
  }

  @Test
  fun `#45 - an executable file comes back executable`(@TempDir dir: Path) {
    val repo = repo(dir)
    Files.writeString(repo.resolve("src/feed.go"), "two\n")
    repo.resolve("src/feed.go").toFile().setExecutable(true)
    var kept: RollBackCopy? = null
    assertNull(rollBack(readRollBack(repo.toString(), "src/feed.go")!!) { kept = it })
    assertNull(undoRollBack(kept!!))
    assertEquals("two\n", Files.readString(repo.resolve("src/feed.go")))
    assertTrue(Files.isExecutable(repo.resolve("src/feed.go")))
  }

  @Test
  fun `Codex on #45 - Undo does nothing when the file changed in a way that git does not see`(@TempDir dir: Path) {
    val repo = repo(dir)
    git(repo, "config", "core.filemode", "false")
    Files.writeString(repo.resolve("src/feed.go"), "two\n")
    var kept: RollBackCopy? = null
    assertNull(rollBack(readRollBack(repo.toString(), "src/feed.go")!!) { kept = it })
    repo.resolve("src/feed.go").toFile().setExecutable(true)
    assertEquals("feed.go changed since the roll back: Undo did nothing.", undoRollBack(kept!!))
    assertEquals("one\n", Files.readString(repo.resolve("src/feed.go")))
  }

  @Test
  fun `Codex on #45 - a change of the index while the copy was made stops the roll back`(@TempDir dir: Path) {
    val repo = repo(dir)
    Files.writeString(repo.resolve("src/feed.go"), "two\n")
    val facts = readRollBack(repo.toString(), "src/feed.go")!!
    afterCopy = {
      Files.writeString(repo.resolve("src/feed.go"), "staged meanwhile\n")
      git(repo, "add", "src/feed.go")
    }
    try {
      assertEquals("feed.go changed while j3 kept a copy: nothing was done.", rollBack(facts))
    }
    finally {
      afterCopy = null
    }
    assertEquals("staged meanwhile\n", Files.readString(repo.resolve("src/feed.go")))
  }

  @Test
  fun `Codex on #45 - a file that git holds in a special way is not rolled back`(@TempDir dir: Path) {
    val repo = repo(dir)
    git(repo, "rm", "-q", "--cached", "src/feed.go")
    git(repo, "add", "-N", "src/feed.go")
    val facts = readRollBack(repo.toString(), "src/feed.go")!!
    assertEquals("j3 could not keep a copy of feed.go: nothing was done.", rollBack(facts))
    assertEquals("one\n", Files.readString(repo.resolve("src/feed.go")))
  }

  @Test
  fun `Codex on #45 - a link comes back as a link, and a name with a line break goes back and forth`(@TempDir dir: Path) {
    val repo = repo(dir)
    Files.delete(repo.resolve("src/feed.go"))
    Files.createSymbolicLink(repo.resolve("src/feed.go"), Path.of("../other.go"))
    var kept: RollBackCopy? = null
    assertNull(rollBack(readRollBack(repo.toString(), "src/feed.go")!!) { kept = it })
    assertFalse(Files.isSymbolicLink(repo.resolve("src/feed.go")))
    assertNull(undoRollBack(kept!!))
    assertEquals(Path.of("../other.go"), Files.readSymbolicLink(repo.resolve("src/feed.go")))
    val odd = "src/odd\nname.go"
    Files.writeString(repo.resolve(odd), "a\n")
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "-m", "odd")
    Files.writeString(repo.resolve(odd), "b\n")
    var second: RollBackCopy? = null
    assertNull(rollBack(readRollBack(repo.toString(), odd)!!) { second = it })
    assertEquals("a\n", Files.readString(repo.resolve(odd)))
    assertNull(undoRollBack(second!!))
    assertEquals("b\n", Files.readString(repo.resolve(odd)))
  }

  @Test
  fun `Codex on #45 - the copy that was just made is never the one let go`(@TempDir dir: Path) {
    val repo = repo(dir)
    rollBackCopies = 1
    try {
      for (text in listOf("two\n", "three\n")) {
        Files.writeString(repo.resolve("src/feed.go"), text)
        var kept: RollBackCopy? = null
        assertNull(rollBack(readRollBack(repo.toString(), "src/feed.go")!!) { kept = it })
        assertEquals(kept!!.ref, git(repo, "for-each-ref", "--format=%(refname)", "refs/j3/rollback/").trim())
      }
    }
    finally {
      rollBackCopies = ROLL_BACK_COPIES
    }
  }

  @Test
  fun `Codex on #45 - Undo does nothing to an entry that git holds in a special way since the roll back`(@TempDir dir: Path) {
    val repo = repo(dir)
    Files.writeString(repo.resolve("src/feed.go"), "two\n")
    var kept: RollBackCopy? = null
    assertNull(rollBack(readRollBack(repo.toString(), "src/feed.go")!!) { kept = it })
    git(repo, "update-index", "--skip-worktree", "src/feed.go")
    assertEquals("feed.go changed since the roll back: Undo did nothing.", undoRollBack(kept!!))
    assertEquals("one\n", Files.readString(repo.resolve("src/feed.go")))
  }

  @Test
  fun `Codex on #45 - a name that holds the word flags does not stop the roll back`(@TempDir dir: Path) {
    val repo = repo(dir)
    val odd = "src/flags: 0ffffffffffffffffffff.go"
    Files.writeString(repo.resolve(odd), "a\n")
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "-m", "odd")
    Files.writeString(repo.resolve(odd), "b\n")
    assertNull(rollBack(readRollBack(repo.toString(), odd)!!))
    assertEquals("a\n", Files.readString(repo.resolve(odd)))
  }
}
