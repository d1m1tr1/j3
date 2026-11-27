package j3.checkpoints

import j3.withTempHome
import j3.worktrees.git
import j3.worktrees.gitRepo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists

/** Snapshots of a thread's folder in hidden refs. Every repository here is a temporary one. */
class CheckpointsTest {
  private val id = "0b7f0c7e-thread"

  /** A repository with a staged, an unstaged, an untracked, a deleted and an ignored file, a link, a program and a name with a space. */
  private fun messyRepo(home: Path): Path {
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    Files.writeString(repo.resolve(".gitignore"), "build/\n.env\n")
    Files.writeString(repo.resolve("gone.txt"), "to be deleted\n")
    Files.writeString(repo.resolve("staged.txt"), "old\n")
    Files.writeString(repo.resolve("unstaged.txt"), "old\n")
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "-m", "second")
    Files.writeString(repo.resolve("staged.txt"), "staged\n")
    git(repo, "add", "staged.txt")
    Files.writeString(repo.resolve("unstaged.txt"), "unstaged\n")
    Files.writeString(repo.resolve("new file.txt"), "untracked\n")
    Files.delete(repo.resolve("gone.txt"))
    Files.createDirectories(repo.resolve("build"))
    Files.writeString(repo.resolve("build/out.bin"), "ignored\n")
    Files.writeString(repo.resolve(".env"), "SECRET=1\n")
    Files.createSymbolicLink(repo.resolve("link"), Path.of("README.md"))
    Files.writeString(repo.resolve("run.sh"), "#!/bin/sh\n")
    Files.setPosixFilePermissions(repo.resolve("run.sh"), PosixFilePermissions.fromString("rwxr-xr-x"))
    return repo
  }

  /** `<mode> <path>` for every entry of the snapshot's tree. */
  private fun tree(repo: Path, commit: String): Map<String, String> =
    git(repo, "ls-tree", "-r", "-z", commit).split('\u0000').filter { it.isNotBlank() }.associate { it.substringAfter('\t') to it.substringBefore(' ') }

  @Test
  fun `a snapshot holds the folder as it is, without what git ignores`() = withTempHome { home ->
    val repo = messyRepo(home)
    val snapshot = Checkpoints(id, repo).snapshot("before turn 1")!!
    assertEquals(0, snapshot.index)
    assertEquals("before turn 1", snapshot.label)
    assertTrue(snapshot.takenAt > 0)
    val tree = tree(repo, snapshot.commit)
    assertEquals(setOf(".gitignore", "README.md", "staged.txt", "unstaged.txt", "new file.txt", "link", "run.sh"), tree.keys)
    assertEquals("120000", tree["link"])
    assertEquals("100755", tree["run.sh"])
    assertEquals("100644", tree["new file.txt"])
    assertEquals("staged", git(repo, "cat-file", "blob", "${snapshot.commit}:staged.txt"))
    assertEquals("unstaged", git(repo, "cat-file", "blob", "${snapshot.commit}:unstaged.txt"))
    assertEquals("refs/j3/$id/0", git(repo, "for-each-ref", "--format=%(refname)", "refs/j3"))
    assertEquals("j3 <j3@localhost>", git(repo, "log", "-1", "--format=%an <%ae>", snapshot.commit))
  }

  @Test
  fun `a snapshot leaves the index, the branch, the stash and the files as they were`() = withTempHome { home ->
    val repo = messyRepo(home)
    git(repo, "stash", "push", "-q", "--", "unstaged.txt")
    Files.writeString(repo.resolve("unstaged.txt"), "unstaged\n")
    val before = userView(repo)
    assertNotNull(Checkpoints(id, repo).snapshot("before turn 1"))
    Files.writeString(repo.resolve("more.txt"), "x\n")
    val withMore = userView(repo)
    assertNotNull(Checkpoints(id, repo).snapshot("after turn 1"))
    assertEquals(withMore, userView(repo))
    Files.delete(repo.resolve("more.txt"))
    assertEquals(before, userView(repo))
    // Nothing is left behind where the temporary index was.
    val tmp = home.toRealPath().resolve("tmp")
    assertTrue(!tmp.exists() || Files.list(tmp).use { it.count() } == 0L)
  }

  @Test
  fun `a folder that did not change makes no new snapshot`() = withTempHome { home ->
    val repo = messyRepo(home)
    val checkpoints = Checkpoints(id, repo)
    val first = checkpoints.snapshot("before turn 1")!!
    assertEquals(first, checkpoints.snapshot("after turn 1"))
    assertEquals(listOf(first), checkpoints.list())
    Files.writeString(repo.resolve("build/more.bin"), "ignored too\n")
    assertEquals(first, checkpoints.snapshot("after turn 1"))
    Files.writeString(repo.resolve("new file.txt"), "changed\n")
    val second = checkpoints.snapshot("after turn 1")!!
    assertEquals(1, second.index)
    assertEquals(listOf(first, second), checkpoints.list())
    assertEquals(listOf("new file.txt"), checkpoints.changedPaths(first, second))
  }

  @Test
  fun `a repository without a commit can be snapshotted`() = withTempHome { home ->
    val repo = Files.createDirectories(home.toRealPath().resolve("fresh"))
    git(repo, "init", "-q", "-b", "main")
    Files.writeString(repo.resolve("a.txt"), "a\n")
    val snapshot = Checkpoints(id, repo).snapshot("before turn 1")!!
    assertEquals(setOf("a.txt"), tree(repo, snapshot.commit).keys)
    assertEquals("?? a.txt", git(repo, "status", "--porcelain"))
  }

  @Test
  fun `a folder that is not the top of a checkout is not snapshotted`() = withTempHome { home ->
    val repo = messyRepo(home)
    val plain = Files.createDirectories(home.toRealPath().resolve("plain"))
    assertNull(Checkpoints(id, plain).snapshot("before turn 1"))
    assertTrue(Checkpoints(id, plain).list().isEmpty())
    // A folder inside a checkout is not the checkout: git would answer for the repository around it.
    val inside = Files.createDirectories(repo.resolve("sub"))
    assertNull(Checkpoints(id, inside).snapshot("before turn 1"))
    assertNull(Checkpoints("../heads/main", repo).snapshot("before turn 1"))
    assertEquals("", git(repo, "for-each-ref", "refs/j3"))
  }

  @OptIn(kotlin.io.path.ExperimentalPathApi::class)
  @Test
  fun `a folder that stops being a repository half-way is not answered for by the repository around it`() = withTempHome { home ->
    val outer = gitRepo(home.toRealPath().resolve("outer"))
    val inner = gitRepo(outer.resolve("inner"))
    Files.writeString(outer.resolve("big.txt"), "not committed\n")
    val objects = git(outer, "count-objects")
    val checkpoints = Checkpoints(id, inner)
    checkpoints.afterCheck = { inner.resolve(".git").deleteRecursively() }
    assertNull(checkpoints.snapshot("before turn 1"))
    assertEquals(objects, git(outer, "count-objects"))
    assertEquals("", git(outer, "for-each-ref", "refs/j3"))
    assertEquals("?? big.txt\n?? inner/", git(outer, "status", "--porcelain"))
  }

  @Test
  fun `deleting removes the thread's snapshots and no one else's`() = withTempHome { home ->
    val repo = messyRepo(home)
    val mine = Checkpoints(id, repo)
    mine.snapshot("before turn 1")
    Files.writeString(repo.resolve("new file.txt"), "changed\n")
    mine.snapshot("after turn 1")
    val other = Checkpoints("another-thread", repo)
    other.snapshot("before turn 1")
    val view = userView(repo)
    mine.deleteAll()
    assertTrue(mine.list().isEmpty())
    assertEquals("refs/j3/another-thread/0", git(repo, "for-each-ref", "--format=%(refname)", "refs/j3"))
    assertEquals(view, userView(repo))
  }

  @Test
  fun `the oldest snapshots are dropped over the cap, never one that is still referred to`() = withTempHome { home ->
    val repo = messyRepo(home)
    val checkpoints = Checkpoints(id, repo)
    for (n in 0 until 6) {
      Files.writeString(repo.resolve("new file.txt"), "version $n\n")
      checkpoints.snapshot("after turn $n")
    }
    checkpoints.prune(keep = setOf(0, 2), cap = 4)
    assertEquals(listOf(0, 2, 4, 5), checkpoints.list().map { it.index })
    // The numbers go on from the highest one: a number is never given twice.
    Files.writeString(repo.resolve("new file.txt"), "one more\n")
    assertEquals(6, checkpoints.snapshot("after turn 6")!!.index)
    // What cannot be dropped stays, also over the cap.
    checkpoints.prune(keep = setOf(0, 2, 4, 5, 6), cap = 2)
    assertEquals(listOf(0, 2, 4, 5, 6), checkpoints.list().map { it.index })
  }

  @Test
  fun `a snapshot starts no program the repository names`() = withTempHome { home ->
    val repo = messyRepo(home)
    val real = home.toRealPath()
    val trap = real.resolve("trap.sh")
    val ran = real.resolve("ran")
    Files.writeString(trap, "#!/bin/sh\necho \"$1\" >> '$ran'\ncat\n")
    Files.setPosixFilePermissions(trap, PosixFilePermissions.fromString("rwxr-xr-x"))
    val hooks = Files.createDirectories(real.resolve("hooks"))
    for (hook in listOf("pre-commit", "post-commit", "reference-transaction", "post-index-change", "post-checkout")) {
      Files.writeString(hooks.resolve(hook), "#!/bin/sh\necho $hook >> '$ran'\n")
      Files.setPosixFilePermissions(hooks.resolve(hook), PosixFilePermissions.fromString("rwxr-xr-x"))
    }
    git(repo, "config", "core.hooksPath", hooks.toString())
    git(repo, "config", "core.fsmonitor", "$trap fsmonitor")
    git(repo, "config", "filter.big.clean", "$trap clean")
    git(repo, "config", "filter.big.smudge", "$trap smudge")
    git(repo, "config", "filter.big.required", "true")
    Files.writeString(repo.resolve(".gitattributes"), "*.big filter=big\n")
    Files.writeString(repo.resolve("data.big"), "the bytes on disk\n")
    val snapshot = Checkpoints(id, repo).snapshot("before turn 1")!!
    assertFalse(ran.exists(), "a program of the repository's ran: " + (if (ran.exists()) Files.readString(ran) else ""))
    // A file with a filter is kept as the bytes that are on disk.
    assertEquals("the bytes on disk", git(repo, "cat-file", "blob", "${snapshot.commit}:data.big"))
  }
}

/**
 * What the user sees of their repository: the index file itself, status, HEAD, stash, branches, the commits on branches
 * and what is staged. The index file is read first and no command here may write it: `git status` otherwise
 * refreshes it, and the look itself would change what is looked at.
 */
internal fun userView(repo: Path): List<String> {
  fun look(vararg args: String) = git(repo, "--no-optional-locks", *args)
  return listOf(
    java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(repo.resolve(".git/index")))),
    look("status", "--porcelain", "--untracked-files=all"), look("rev-parse", "HEAD"), look("stash", "list"),
    look("branch", "--list"), look("log", "--branches", "--oneline"), look("diff", "--cached", "--name-only"),
  )
}
