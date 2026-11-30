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

  // --- Codex on the guard -----------------------------------------------------------------------------------------

  @Test
  fun `a folder named dot-git that is no repository does not end the search`(@TempDir tmp: Path) {
    val outer = gitRepo(tmp.toRealPath().resolve("outer"))
    val inner = Files.createDirectories(outer.resolve("inner"))
    // What is left of a repository that lost its insides: git goes on upwards past it.
    Files.createDirectories(inner.resolve(".git"))
    assertEquals(outer.resolve(".git"), repositoryOf(inner, listOf("git", "hash-object", "-w", "--stdin"), emptyMap()))
  }

  @Test
  fun `a repository named by the file of a second checkout is the repository that checkout shares`(@TempDir tmp: Path) {
    val outer = gitRepo(tmp.toRealPath().resolve("outer"))
    val second = tmp.toRealPath().resolve("second")
    git(outer, "worktree", "add", "-q", "-b", "side", second.toString())
    val elsewhere = Files.createDirectories(tmp.toRealPath().resolve("elsewhere"))
    assertEquals(outer.resolve(".git"), repositoryOf(elsewhere, listOf("git", "--git-dir=${second.resolve(".git")}", "status"), emptyMap()))
    assertEquals(outer.resolve(".git"), repositoryOf(elsewhere, listOf("git", "status"), mapOf("GIT_DIR" to second.resolve(".git").toString())))
  }

  @Test
  fun `objects, an index or files that a command is given in the checkout around fail the test, from wherever the command says it runs`(@TempDir tmp: Path) {
    val outer = gitRepo(tmp.toRealPath().resolve("outer"))
    val own = gitRepo(tmp.toRealPath().resolve("own"))
    val around = outer.resolve(".git")
    fun strays(command: List<String>, environment: Map<String, String>) = straysInto(around, own, command, environment)
    val pinned = listOf("git", "--git-dir=${own.resolve(".git")}")
    assertFalse(strays(pinned + "write-tree", emptyMap()))
    // The objects, named from the folder that `-C` makes the command's own.
    assertTrue(strays(listOf("git", "-C", outer.toString(), "--git-dir=${own.resolve(".git")}", "hash-object", "-w", "--stdin"), mapOf("GIT_OBJECT_DIRECTORY" to ".git/objects")))
    assertFalse(strays(pinned + listOf("hash-object", "-w", "--stdin"), mapOf("GIT_OBJECT_DIRECTORY" to ".git/objects")))
    // The index, and the files.
    assertTrue(strays(pinned + listOf("update-index", "--add", "x"), mapOf("GIT_INDEX_FILE" to around.resolve("index").toString())))
    assertFalse(strays(pinned + listOf("update-index", "--add", "x"), mapOf("GIT_INDEX_FILE" to own.resolve(".git/j3-index").toString())))
    assertTrue(strays(pinned + listOf("checkout-index", "-a"), mapOf("GIT_WORK_TREE" to outer.toString())))
    assertTrue(strays(pinned + listOf("--work-tree=$outer", "checkout-index", "-a"), emptyMap()))
    assertTrue(strays(pinned + listOf("--work-tree", outer.resolve("a").toString(), "checkout-index", "-a"), emptyMap()))
    assertFalse(strays(pinned + listOf("--work-tree=$own", "checkout-index", "-a"), emptyMap()))
    // And a command that only asks is still held to them.
    assertTrue(strays(pinned + listOf("rev-parse", "HEAD"), mapOf("GIT_INDEX_FILE" to around.resolve("index").toString())))
  }

  @Test
  fun `a repository of a test's own that lies inside the checkout around, and a j3 home there, are the test's to write`(@TempDir tmp: Path) {
    val outer = gitRepo(tmp.toRealPath().resolve("outer"))
    // Where the temporary folders of a test run are inside the checkout: a repository of its own, and the home with j3's own index.
    val own = gitRepo(outer.resolve("tmp/own"))
    val home = Files.createDirectories(outer.resolve("tmp/home/scratch"))
    val around = outer.resolve(".git")
    val pinned = listOf("git", "--git-dir=${own.resolve(".git")}")
    val testHome = outer.resolve("tmp/home")
    assertFalse(straysInto(around, own, pinned + listOf("--work-tree=$own", "add", "-A"), mapOf("GIT_INDEX_FILE" to home.resolve("index").toString()), testHome))
    assertFalse(straysInto(around, own, pinned + "write-tree", mapOf("GIT_WORK_TREE" to own.toString(), "GIT_INDEX_FILE" to home.resolve("index").toString()), testHome))
    // The files of the checkout around, from a folder of it that is no repository of its own, are not.
    assertTrue(straysInto(around, own, pinned + listOf("checkout-index", "-a"), mapOf("GIT_WORK_TREE" to outer.resolve("tmp/home").toString())))
    assertTrue(straysInto(around, own, pinned + "write-tree", mapOf("GIT_INDEX_FILE" to around.resolve("j3-index").toString())))
  }

  @Test
  fun `an index, objects or a shared repository folder anywhere in the checkout around fail the test, not only under its dot-git`(@TempDir tmp: Path) {
    val outer = gitRepo(tmp.toRealPath().resolve("outer"))
    val own = gitRepo(tmp.toRealPath().resolve("own"))
    val inside = gitRepo(outer.resolve("tmp/own"))
    val testHome = Files.createDirectories(outer.resolve("tmp/home"))
    Files.createDirectories(outer.resolve("src"))
    val around = outer.resolve(".git")
    val pinned = listOf("git", "--git-dir=${own.resolve(".git")}")
    fun strays(command: List<String>, environment: Map<String, String>) = straysInto(around, own, command, environment, testHome)
    assertTrue(strays(pinned + "write-tree", mapOf("GIT_INDEX_FILE" to outer.resolve("src/j3-index").toString())))
    assertTrue(strays(pinned + listOf("hash-object", "-w", "--stdin"), mapOf("GIT_OBJECT_DIRECTORY" to outer.resolve("objects").toString())))
    assertTrue(strays(pinned + "status", mapOf("GIT_COMMON_DIR" to outer.resolve("src").toString())))
    // Named from the folder the command runs in.
    assertTrue(straysInto(around, outer.resolve("src"), pinned + "write-tree", mapOf("GIT_INDEX_FILE" to "j3-index"), testHome))
    // And with no j3 home known, a folder of the checkout that only looks like one is the checkout's.
    assertTrue(straysInto(around, own, pinned + "write-tree", mapOf("GIT_INDEX_FILE" to testHome.resolve("scratch/index").toString()), null))
    // The test's own: its home, and a repository of its own inside the checkout; and anything outside the checkout.
    assertFalse(strays(pinned + "write-tree", mapOf("GIT_INDEX_FILE" to testHome.resolve("scratch/index").toString())))
    assertFalse(strays(pinned + "write-tree", mapOf("GIT_INDEX_FILE" to inside.resolve(".git/j3-index").toString(), "GIT_OBJECT_DIRECTORY" to inside.resolve(".git/objects").toString())))
    assertFalse(strays(pinned + "status", mapOf("GIT_COMMON_DIR" to inside.resolve(".git").toString())))
    assertFalse(strays(pinned + "write-tree", mapOf("GIT_INDEX_FILE" to own.resolve("index").toString(), "GIT_OBJECT_DIRECTORY" to own.resolve(".git/objects").toString())))
  }

  @Test
  fun `a path that goes up from a link is where the link leads, not where its letters say`(@TempDir tmp: Path) {
    val outer = gitRepo(tmp.toRealPath().resolve("outer"))
    val own = gitRepo(tmp.toRealPath().resolve("own"))
    Files.createDirectories(outer.resolve("src"))
    val safe = Files.createDirectories(tmp.toRealPath().resolve("safe"))
    Files.createSymbolicLink(safe.resolve("link"), outer.resolve("src"))
    val around = outer.resolve(".git")
    val pinned = listOf("git", "--git-dir=${own.resolve(".git")}")
    // By its letters `safe/j3-index`; git writes `outer/j3-index`.
    assertTrue(straysInto(around, own, pinned + "write-tree", mapOf("GIT_INDEX_FILE" to "$safe/link/../j3-index"), null))
    assertTrue(straysInto(around, own, pinned + listOf("hash-object", "-w", "--stdin"), mapOf("GIT_OBJECT_DIRECTORY" to "$safe/link/../objects"), null))
    assertTrue(straysInto(around, own, pinned + "status", mapOf("GIT_COMMON_DIR" to "$safe/link/.."), null))
    // And a path that really stays outside does.
    assertFalse(straysInto(around, own, pinned + "write-tree", mapOf("GIT_INDEX_FILE" to "$safe/sub/../j3-index"), null))
  }

  @Test
  fun `a listing that names the file it reads is still a listing`() {
    assertTrue(asksOnly(listOf("git", "config", "--file", ".git/config", "--list")))
    assertTrue(asksOnly(listOf("git", "config", "-f", ".git/config", "--name-only", "-l")))
    assertFalse(asksOnly(listOf("git", "config", "--file", ".git/config", "a.b", "c")))
    assertFalse(asksOnly(listOf("git", "config", "--file")))
  }

  @Test
  fun `a setting whose value is the word of a listing is a write`() {
    assertFalse(asksOnly(listOf("git", "config", "--", "example.key", "--list")))
    assertFalse(asksOnly(listOf("git", "config", "example.key", "--list")))
    assertFalse(asksOnly(listOf("git", "config", "--list", "example.key")))
    assertTrue(asksOnly(listOf("git", "config", "--name-only", "--list", "-z")))
    assertTrue(asksOnly(listOf("git", "config", "-l")))
  }

  @Test
  fun `two tests that overlap each see the commands of both, and the seam is as it was when the last one ends`() {
    val outer = gitRepoIn("overlap-outer")
    try {
      val inner = Files.createDirectories(outer.resolve("a"))
      val firstIn = java.util.concurrent.CountDownLatch(1)
      val secondOut = java.util.concurrent.CountDownLatch(1)
      var first: Throwable? = null
      val one = Thread {
        first = runCatching { startingNoGitIn(outer.resolve(".git")) { firstIn.countDown(); secondOut.await() } }.exceptionOrNull()
      }.also { it.start() }
      firstIn.await()
      // The second starts while the first runs, and the first ends before the second starts its command.
      val second = runCatching {
        startingNoGitIn(outer.resolve(".git")) {
          secondOut.countDown()
          one.join()
          runGit(inner.toString(), "status")
        }
      }.exceptionOrNull()
      assertTrue(second is AssertionError, "the test that still runs is still guarded: $second")
      assertNull(first)
      assertNull(j3.git.processStarting)
    }
    finally {
      outer.toFile().deleteRecursively()
    }
  }

  private fun gitRepoIn(name: String): Path = gitRepo(Files.createTempDirectory(name).toRealPath().resolve("outer"))
}
