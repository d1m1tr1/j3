package j3.checkpoints

import j3.git.runGit
import j3.worktrees.git
import j3.worktrees.gitRepo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** The guard of the snapshot tests: it looks at the git commands a test starts, and at nothing anyone else writes. */
class CheckpointTestingTest {
  @Test
  fun `a command in a folder that is no repository works in the repository around it`(@TempDir tmp: Path) {
    val outer = gitRepo(tmp.toRealPath().resolve("outer"))
    val inner = Files.createDirectories(outer.resolve("a/b"))
    assertEquals(outer.resolve(".git"), repositoryOf(inner, listOf("git", "status"), emptyMap()))
    assertEquals(outer.resolve(".git"), repositoryOf(outer, listOf("/usr/bin/git", "-c", "a=b", "status"), emptyMap()))
  }

  @Test
  fun `a ceiling ends the search, and a folder with no repository above it has none`(@TempDir tmp: Path) {
    val outer = gitRepo(tmp.toRealPath().resolve("outer"))
    val inner = Files.createDirectories(outer.resolve("a/b"))
    assertNull(repositoryOf(inner, listOf("git", "status"), mapOf("GIT_CEILING_DIRECTORIES" to outer.toString())))
    assertEquals(outer.resolve(".git"), repositoryOf(inner, listOf("git", "status"), mapOf("GIT_CEILING_DIRECTORIES" to outer.resolve("a/b").toString())))
  }

  @Test
  fun `the repository a command or its environment names is the one it works in`(@TempDir tmp: Path) {
    val outer = gitRepo(tmp.toRealPath().resolve("outer"))
    val other = gitRepo(tmp.toRealPath().resolve("other"))
    val inner = Files.createDirectories(outer.resolve("a"))
    assertEquals(other.resolve(".git"), repositoryOf(inner, listOf("git", "--git-dir=${other.resolve(".git")}", "status"), emptyMap()))
    assertEquals(other.resolve(".git"), repositoryOf(inner, listOf("git", "--git-dir", other.resolve(".git").toString(), "status"), emptyMap()))
    assertEquals(other.resolve(".git"), repositoryOf(inner, listOf("git", "status"), mapOf("GIT_DIR" to other.resolve(".git").toString())))
    assertEquals(other.resolve(".git"), repositoryOf(inner, listOf("git", "-C", other.toString(), "status"), emptyMap()))
    // An option of the command itself names nothing.
    assertEquals(outer.resolve(".git"), repositoryOf(inner, listOf("git", "log", "--git-dir=${other.resolve(".git")}"), emptyMap()))
  }

  @Test
  fun `a second checkout of a repository works in that repository`(@TempDir tmp: Path) {
    val outer = gitRepo(tmp.toRealPath().resolve("outer"))
    val second = tmp.toRealPath().resolve("second")
    git(outer, "worktree", "add", "-q", "-b", "side", second.toString())
    assertEquals(outer.resolve(".git"), repositoryOf(second, listOf("git", "status"), emptyMap()))
  }

  @Test
  fun `a git command started in the repository around fails the test, and says which`(@TempDir tmp: Path) {
    val outer = gitRepo(tmp.toRealPath().resolve("outer"))
    val inner = Files.createDirectories(outer.resolve("a"))
    val failure = assertThrows(AssertionError::class.java) {
      startingNoGitIn(outer.resolve(".git")) { runGit(inner.toString(), "hash-object", "-w", "--stdin", stdin = "stray\n".toByteArray()) }
    }
    assertTrue("hash-object -w --stdin" in failure.message.orEmpty(), failure.message)
    assertNull(j3.git.processStarting)
    assertThrows(AssertionError::class.java) { startingNoGitIn(outer.resolve(".git")) { runGit(inner.toString(), "status") } }
  }

  @Test
  fun `asking whose folder it is may be answered by the repository around, and nothing else may`(@TempDir tmp: Path) {
    val outer = gitRepo(tmp.toRealPath().resolve("outer"))
    val inner = Files.createDirectories(outer.resolve("a"))
    assertEquals(outer.toString(), startingNoGitIn(outer.resolve(".git")) { runGit(inner.toString(), "rev-parse", "--show-toplevel").output })
    startingNoGitIn(outer.resolve(".git")) { runGit(inner.toString(), "config", "--name-only", "--list", "-z") }
    assertTrue(asksOnly(listOf("git", "-c", "a=b", "rev-parse", "HEAD")))
    assertFalse(asksOnly(listOf("git", "config", "--list", "--add", "a.b", "c")))
    assertFalse(asksOnly(listOf("git", "config", "a.b", "c")))
    assertFalse(asksOnly(listOf("git", "write-tree")))
    assertFalse(asksOnly(listOf("git", "-c", "rev-parse", "commit")))
  }

  @Test
  fun `objects that someone else writes into the repository around do not fail the test`(@TempDir tmp: Path) {
    val outer = gitRepo(tmp.toRealPath().resolve("outer"))
    val own = gitRepo(outer.resolve("tmp/own"))
    val answered = startingNoGitIn(outer.resolve(".git")) {
      // The other checkout commits meanwhile.
      Files.writeString(outer.resolve("theirs.txt"), "theirs\n")
      git(outer, "add", "theirs.txt")
      git(outer, "commit", "-q", "-m", "theirs")
      runGit(own.toString(), "rev-parse", "--show-toplevel").output
    }
    assertEquals(own.toString(), answered)
  }

  @Test
  fun `a command that is given the objects of the repository around to write to fails the test`(@TempDir tmp: Path) {
    val outer = gitRepo(tmp.toRealPath().resolve("outer"))
    val own = gitRepo(tmp.toRealPath().resolve("own"))
    assertThrows(AssertionError::class.java) {
      startingNoGitIn(outer.resolve(".git")) {
        runGit(own.toString(), "count-objects", extraEnvironment = mapOf("GIT_OBJECT_DIRECTORY" to outer.resolve(".git/objects").toString()))
      }
    }
  }
}
