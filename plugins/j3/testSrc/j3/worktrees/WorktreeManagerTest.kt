package j3.worktrees

import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists

class WorktreeManagerTest {
  private fun <T> withRepo(block: (home: Path, repo: Path) -> T): T = withTempHome { home ->
    val real = home.toRealPath()
    block(real, gitRepo(real.resolve("src").resolve("postplan")))
  }

  @Test
  fun `create makes a worktree on its own branch from head`() = withRepo { home, repo ->
    val worktree = WorktreeManager(home.resolve("worktrees")).create(repo.toString(), "Add share links")
    assertEquals(home.resolve("worktrees/postplan/add-share-links").toString(), worktree.path)
    assertEquals("j3/add-share-links", worktree.branch)
    assertEquals(git(repo, "rev-parse", "HEAD"), worktree.baseCommit)
    assertTrue(Path.of(worktree.path, "README.md").exists())
    assertEquals("j3/add-share-links", git(Path.of(worktree.path), "branch", "--show-current"))
    assertEquals("main", git(repo, "branch", "--show-current"))
  }

  @Test
  fun `a new worktree's branch starts with the prefix of the settings as it is when the worktree is made`() = withRepo { home, repo ->
    var prefix = "team/"
    val manager = WorktreeManager({ home.resolve("worktrees") }, { prefix })
    assertEquals("team/add-share-links", manager.create(repo.toString(), "Add share links").branch)
    prefix = "j3/"
    assertEquals("j3/fix-paste", manager.create(repo.toString(), "Fix paste").branch)
    // A prefix that cannot start a branch is not used: j3's own is.
    assertEquals("j3/", branchPrefixOf("bad..prefix"))
    assertEquals("j3/", branchPrefixOf(null))
    assertEquals("j3/", branchPrefixOf("  "))
    assertEquals("me/", branchPrefixOf(" me/ "))
  }

  @Test
  fun `a worktree names the branch it started from, and a branch whose name reads as an option is neither named nor looked up`() = withRepo { home, repo ->
    val manager = WorktreeManager(home.resolve("worktrees"))
    assertEquals("main", manager.currentBranch(repo.toString()))
    assertEquals("main", manager.create(repo.toString(), "one").baseBranch)
    git(repo, "branch", "release")
    assertEquals("release", manager.create(repo.toString(), "two", "release").baseBranch)
    // git makes no branch of this name itself. A ref of this name can still be written, and a checkout can be on it.
    git(repo, "update-ref", "refs/heads/--upload-pack=x", "HEAD")
    git(repo, "symbolic-ref", "HEAD", "refs/heads/--upload-pack=x")
    val seen = ArrayList<List<String>>()
    manager.beforeGit = { _, args -> seen += args; null }
    assertNull(manager.currentBranch(repo.toString()))
    val made = manager.create(repo.toString(), "three")
    assertNull(made.baseBranch)
    assertEquals(git(repo, "rev-parse", "HEAD"), made.baseCommit)
    assertTrue(seen.isNotEmpty())
    assertEquals(emptyList<String>(), seen.flatten().filter { "upload-pack" in it })
    // A checkout on no branch names none.
    manager.beforeGit = null
    git(repo, "checkout", "-q", "--detach")
    assertNull(manager.currentBranch(repo.toString()))
    assertNull(manager.create(repo.toString(), "four").baseBranch)
  }

  @Test
  fun `a worktree says which folder it was the moment j3 made it, whatever stands in its place when git has answered`() = withRepo { home, repo ->
    val manager = WorktreeManager(home.resolve("worktrees"))
    val plain = manager.create(repo.toString(), "plain")
    assertEquals(plain.path, plain.real)
    assertEquals(j3.ui.panel.folderIdentity(Path.of(plain.path)), plain.identity)
    // Another folder is put in the place of the worktree after git made it, before `create` has answered.
    val place = home.resolve("worktrees/postplan/swapped")
    var added = false
    var first: String? = null
    manager.beforeGit = { _, args ->
      if (added && first == null) {
        first = j3.ui.panel.folderIdentity(place)
        Files.move(place, place.resolveSibling("swapped-away"))
        Files.createDirectory(place)
      }
      if (args.take(2) == listOf("worktree", "add")) added = true
      null
    }
    val made = manager.create(repo.toString(), "swapped")
    assertTrue(first != null)
    assertEquals(first, made.identity)
    assertTrue(made.identity != j3.ui.panel.folderIdentity(place))
    // Git fails, and a file stands in the place of the folder by then: it is not j3's, and it is left with what it holds.
    val filePlace = home.resolve("worktrees/postplan/became-a-file")
    manager.beforeGit = { _, args ->
      if (args.take(2) == listOf("worktree", "add")) {
        Files.delete(filePlace)
        Files.writeString(filePlace, "not j3's")
        j3.git.GitRun(false, ByteArray(0), "fatal: no")
      }
      else null
    }
    assertThrows(WorktreeException::class.java) { manager.create(repo.toString(), "became a file") }
    assertEquals("not j3's", Files.readString(filePlace))
    // The empty folder j3 made is taken away when git fails.
    manager.beforeGit = { _, args -> if (args.take(2) == listOf("worktree", "add")) j3.git.GitRun(false, ByteArray(0), "fatal: no") else null }
    assertThrows(WorktreeException::class.java) { manager.create(repo.toString(), "git said no") }
    assertFalse(home.resolve("worktrees/postplan/git-said-no").exists())
    // A folder that is there already is not taken for a new worktree.
    manager.beforeGit = null
    Files.createDirectories(home.resolve("worktrees/postplan/taken"))
    assertEquals(home.resolve("worktrees/postplan/taken-2").toString(), manager.create(repo.toString(), "taken").path)
  }

  @Test
  fun `a checkout is on no branch only when git says so, and a read that failed says neither`() = withRepo { home, repo ->
    val manager = WorktreeManager(home.resolve("worktrees"))
    assertEquals(false, manager.detached(repo.toString()))
    // Git cannot be read: nobody knows.
    manager.beforeGit = { _, _ -> j3.git.GitRun(false, ByteArray(0), "fatal: no answer") }
    assertNull(manager.detached(repo.toString()))
    manager.beforeGit = null
    git(repo, "checkout", "-q", "--detach")
    assertEquals(true, manager.detached(repo.toString()))
    assertNull(manager.detached(home.resolve("no-such-folder").toString()))
  }

  @Test
  fun `a branch is there, is gone, or could not be looked up - a look that failed does not say gone`() = withRepo { home, repo ->
    val manager = WorktreeManager(home.resolve("worktrees"))
    git(repo, "branch", "j3/kept")
    assertEquals(true, manager.branchThere(repo.toString(), "j3/kept"))
    assertEquals(false, manager.branchThere(repo.toString(), "j3/never"))
    // A name that only matches as a pattern is no branch.
    assertEquals(false, manager.branchThere(repo.toString(), "j3/*"))
    // Git cannot be read: nobody knows.
    manager.beforeGit = { _, args -> if ("for-each-ref" in args) j3.git.GitRun(false, ByteArray(0), "fatal: no answer") else null }
    assertNull(manager.branchThere(repo.toString(), "j3/kept"))
    manager.beforeGit = null
    assertNull(manager.branchThere(home.resolve("no-such-folder").toString(), "j3/kept"))
  }

  @Test
  fun `a second thread with the same title gets a numbered worktree`() = withRepo { home, repo ->
    val manager = WorktreeManager(home.resolve("worktrees"))
    manager.create(repo.toString(), "Add share links")
    val second = manager.create(repo.toString(), "Add share links")
    assertTrue(second.path.endsWith("/add-share-links-2"), second.path)
    assertEquals("j3/add-share-links-2", second.branch)
    assertTrue(manager.create(repo.toString(), "Add share links").path.endsWith("/add-share-links-3"))
  }

  @Test
  fun `a branch that already exists is not reused`() = withRepo { home, repo ->
    git(repo, "branch", "j3/add-share-links")
    val worktree = WorktreeManager(home.resolve("worktrees")).create(repo.toString(), "Add share links")
    assertEquals("j3/add-share-links-2", worktree.branch)
  }

  @Test
  fun `creating in a folder that is not a repository says so`() = withTempHome { home ->
    val folder = Files.createDirectories(home.toRealPath().resolve("plain"))
    val error = assertThrows(WorktreeException::class.java) { WorktreeManager(home.resolve("worktrees")).create(folder.toString(), "x") }
    assertEquals("$folder is not a git repository, so a worktree cannot be made from it.", error.message)
  }

  @Test
  fun `isRepository and headCommit`() = withRepo { home, repo ->
    val manager = WorktreeManager(home.resolve("worktrees"))
    assertTrue(manager.isRepository(repo.toString()))
    assertEquals(git(repo, "rev-parse", "HEAD"), manager.headCommit(repo.toString()))
    val plain = Files.createDirectories(home.resolve("plain"))
    assertFalse(manager.isRepository(plain.toString()))
    assertNull(manager.headCommit(plain.toString()))
    assertFalse(manager.isRepository(home.resolve("missing").toString()))
  }

  @Test
  fun `a folder inside a repository is not itself a repository`() = withRepo { home, repo ->
    val manager = WorktreeManager(home.resolve("worktrees"))
    val inner = Files.createDirectories(repo.resolve("packages/web"))
    assertFalse(manager.isRepository(inner.toString()))
    assertNull(manager.headCommit(inner.toString()))
    val error = assertThrows(WorktreeException::class.java) { manager.create(inner.toString(), "x") }
    assertEquals("$inner is not a git repository, so a worktree cannot be made from it.", error.message)
    assertEquals(1, git(repo, "worktree", "list").lines().size)
  }

  @Test
  fun `status refuses a folder that is not a worktree`() = withRepo { home, repo ->
    val inner = Files.createDirectories(repo.resolve("packages/web"))
    val error = assertThrows(WorktreeException::class.java) { WorktreeManager(home.resolve("worktrees")).status(inner.toString()) }
    assertEquals("$inner is not a git worktree, so j3 cannot tell what is in it.", error.message)
  }

  // --- status and remove ------------------------------------------------------------------------------------------

  private fun commitIn(worktree: Path, name: String) {
    Files.writeString(worktree.resolve(name), "x\n")
    git(worktree, "add", "-A")
    git(worktree, "commit", "-q", "-m", "add $name")
  }

  @Test
  fun `a fresh worktree is safe to remove`() = withRepo { home, repo ->
    val manager = WorktreeManager(home.resolve("worktrees"))
    val status = manager.status(manager.create(repo.toString(), "t").path)
    assertEquals(WorktreeStatus(true, 0, 0), status)
    assertTrue(status.safeToRemove)
  }

  @Test
  fun `an uncommitted file is counted`() = withRepo { home, repo ->
    val manager = WorktreeManager(home.resolve("worktrees"))
    val path = Path.of(manager.create(repo.toString(), "t").path)
    Files.writeString(path.resolve("new.txt"), "x")
    Files.writeString(path.resolve("README.md"), "changed\n")
    val status = manager.status(path.toString())
    assertEquals(2, status.uncommittedFiles)
    assertFalse(status.safeToRemove)
  }

  @Test
  fun `untracked files in a new folder are each counted`() = withRepo { home, repo ->
    val manager = WorktreeManager(home.resolve("worktrees"))
    val path = Path.of(manager.create(repo.toString(), "t").path)
    Files.createDirectories(path.resolve("notes"))
    Files.writeString(path.resolve("notes/a.txt"), "x")
    Files.writeString(path.resolve("notes/b.txt"), "x")
    assertEquals(2, manager.status(path.toString()).uncommittedFiles)
  }

  @Test
  fun `what is not committed inside a submodule is counted, and nothing the submodule names is run`() = withRepo { home, repo ->
    val manager = WorktreeManager(home.resolve("worktrees"))
    val seed = gitRepo(home.toRealPath().resolve("sub-seed"))
    git(repo, "-c", "protocol.file.allow=always", "submodule", "add", "-q", seed.toString(), "sub")
    git(repo, "commit", "-q", "-m", "with a submodule")
    assertEquals(WorktreeStatus(true, 0, 0), manager.status(repo.toString()).copy(unsavedCommits = 0))
    val sub = repo.resolve("sub")
    val marker = home.toRealPath().resolve("fsmonitor.ran")
    val program = Files.writeString(home.toRealPath().resolve("fsmonitor.sh"), "#!/bin/sh\ntouch '$marker'\n")
    program.toFile().setExecutable(true)
    git(sub, "config", "core.fsmonitor", program.toString())
    Files.writeString(sub.resolve("README.md"), "changed in the submodule\n")
    Files.writeString(sub.resolve("new.txt"), "x")
    Files.deleteIfExists(marker)
    val status = manager.status(repo.toString())
    assertEquals(2, status.uncommittedFiles)
    assertFalse(status.safeToRemove)
    assertFalse(Files.exists(marker), "the submodule's program ran")
    // A submodule at another commit is one more change of the checkout itself.
    git(sub, "-c", "core.fsmonitor=false", "add", "-A")
    git(sub, "-c", "core.fsmonitor=false", "commit", "-q", "-m", "in the submodule")
    Files.deleteIfExists(marker)
    assertEquals(1, manager.status(repo.toString()).uncommittedFiles)
    assertFalse(Files.exists(marker), "the submodule's program ran")
  }

  @Test
  fun `a submodule path that leads through a link is not followed out of the worktree`() = withRepo { home, repo ->
    val manager = WorktreeManager(home.resolve("worktrees"))
    val elsewhere = Files.createDirectories(home.resolve("elsewhere"))
    val outside = gitRepo(elsewhere.resolve("sub"))
    val commit = git(outside, "rev-parse", "HEAD")
    val asked = ArrayList<String>()
    manager.beforeGit = { dir, _ ->
      asked += dir
      null
    }
    fun askedOutside() = asked.filter { Path.of(it).toRealPath().startsWith(elsewhere) }
    // A folder on the way is a link: `vendor/sub` is a repository in another place.
    Files.createSymbolicLink(repo.resolve("vendor"), elsewhere)
    git(repo, "update-index", "--add", "--cacheinfo", "160000,$commit,vendor/sub")
    val error = assertThrows(WorktreeException::class.java) { manager.status(repo.toString()) }
    assertEquals("The submodule vendor/sub is not a folder inside $repo, so j3 cannot tell what is in it.", error.message)
    assertEquals(emptyList<String>(), askedOutside())
    assertTrue(asked.isNotEmpty())
    // The clean-up keeps a worktree that it cannot look into.
    val made = MadeWorktree("t", "t", repo.toString(), repo.toString(), "main", CleanupCause.DELETED)
    assertNull(lookAt(made, manager).status)
    // The submodule itself is a link.
    git(repo, "update-index", "--force-remove", "vendor/sub")
    Files.delete(repo.resolve("vendor"))
    Files.createSymbolicLink(repo.resolve("direct"), outside)
    git(repo, "update-index", "--add", "--cacheinfo", "160000,$commit,direct")
    assertThrows(WorktreeException::class.java) { manager.status(repo.toString()) }
    assertEquals(emptyList<String>(), askedOutside())
    // A submodule that is not checked out, with a file on the way, is nothing to look into.
    git(repo, "update-index", "--force-remove", "direct")
    Files.delete(repo.resolve("direct"))
    Files.writeString(repo.resolve("plain"), "a file\n")
    git(repo, "update-index", "--add", "--cacheinfo", "160000,$commit,plain/sub")
    git(repo, "update-index", "--add", "--cacheinfo", "160000,$commit,missing/sub")
    assertTrue(manager.status(repo.toString()).uncommittedFiles > 0)
  }

  @Test
  fun `untracked files count even when the user's git hides them`() = withRepo { home, repo ->
    val manager = WorktreeManager(home.resolve("worktrees"))
    val path = Path.of(manager.create(repo.toString(), "t").path)
    git(repo, "config", "status.showUntrackedFiles", "no")
    Files.writeString(path.resolve("new.txt"), "x")
    assertEquals(1, manager.status(path.toString()).uncommittedFiles)
  }

  @Test
  fun `ignored files are counted on their own and would be deleted with the folder`() = withRepo { home, repo ->
    val manager = WorktreeManager(home.resolve("worktrees"))
    Files.writeString(repo.resolve(".gitignore"), ".env\nbuild/\n")
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "-m", "ignore")
    val path = Path.of(manager.create(repo.toString(), "t").path)
    Files.writeString(path.resolve(".env"), "SECRET=1")
    Files.createDirectories(path.resolve("build"))
    Files.writeString(path.resolve("build/out.bin"), "x")
    val status = manager.status(path.toString())
    assertEquals(0, status.uncommittedFiles)
    assertEquals(2, status.ignoredEntries)
    // Ignored things are usually build output, so they do not block removal; the caller must say they go too.
    assertTrue(status.safeToRemove)
  }

  @Test
  fun `a commit only on the worktree's branch is counted`() = withRepo { home, repo ->
    val manager = WorktreeManager(home.resolve("worktrees"))
    val path = Path.of(manager.create(repo.toString(), "t").path)
    commitIn(path, "a.txt")
    commitIn(path, "b.txt")
    assertEquals(WorktreeStatus(true, 0, 2), manager.status(path.toString()))
  }

  @Test
  fun `a worktree whose branch git cannot name is not called safe`() = withRepo { home, repo ->
    val manager = WorktreeManager(home.resolve("worktrees"))
    val worktree = manager.create(repo.toString(), "t")
    commitIn(Path.of(worktree.path), "a.txt")
    assertEquals(1, manager.status(worktree.path).unsavedCommits)
    // The first question for the branch fails. With no branch named, the commit would count as one that every branch has.
    var failed = 0
    manager.beforeGit = { _, args -> if (args == listOf("branch", "--show-current") && failed++ == 0) j3.git.GitRun(false, ByteArray(0), "fatal: no answer") else null }
    assertEquals("no answer", assertThrows(WorktreeException::class.java) { manager.status(worktree.path) }.message)
    failed = 0
    val made = MadeWorktree("t", "t", repo.toString(), worktree.path, worktree.branch, CleanupCause.DELETED)
    val look = lookAt(made, manager)
    assertNull(look.status)
    assertEquals("git could not say what is in it: no answer", WorktreeCleanup.lookReason(made, look))
    assertEquals(1, failed)
    // An answer that is not the id of a commit is no commit.
    manager.beforeGit = { _, args -> if (args == listOf("rev-parse", "HEAD")) j3.git.GitRun(true, ByteArray(0), "") else null }
    assertNull(manager.headCommit(worktree.path))
  }

  @Test
  fun `a commit that another branch also has is not counted`() = withRepo { home, repo ->
    val manager = WorktreeManager(home.resolve("worktrees"))
    val worktree = manager.create(repo.toString(), "t")
    commitIn(Path.of(worktree.path), "a.txt")
    git(repo, "branch", "keep", worktree.branch)
    assertEquals(WorktreeStatus(true, 0, 0), manager.status(worktree.path))
  }

  @Test
  fun `remove refuses a worktree with work and says what is in it`() = withRepo { home, repo ->
    val manager = WorktreeManager(home.resolve("worktrees"))
    val path = Path.of(manager.create(repo.toString(), "t").path)
    commitIn(path, "a.txt")
    Files.writeString(path.resolve("new.txt"), "x")
    val error = assertThrows(WorktreeException::class.java) { manager.remove(repo.toString(), path.toString()) }
    assertEquals("This worktree has 1 uncommitted file and 1 commit that exists nowhere else. It was not removed.", error.message)
    assertTrue(path.exists())
  }

  @Test
  fun `remove with evenWithWork removes it and keeps the branch`() = withRepo { home, repo ->
    val manager = WorktreeManager(home.resolve("worktrees"))
    val worktree = manager.create(repo.toString(), "t")
    Files.writeString(Path.of(worktree.path, "new.txt"), "x")
    manager.remove(repo.toString(), worktree.path, evenWithWork = true)
    assertFalse(Path.of(worktree.path).exists())
    assertTrue(git(repo, "branch", "--list", worktree.branch).contains(worktree.branch))
  }

  @Test
  fun `remove deletes a clean worktree and keeps the branch`() = withRepo { home, repo ->
    val manager = WorktreeManager(home.resolve("worktrees"))
    val worktree = manager.create(repo.toString(), "t")
    manager.remove(repo.toString(), worktree.path)
    assertFalse(Path.of(worktree.path).exists())
    assertTrue(git(repo, "branch", "--list", worktree.branch).contains(worktree.branch))
    assertFalse(git(repo, "worktree", "list").contains(worktree.path))
  }

  @Test
  fun `remove of a worktree whose folder is gone does not prune the others`() = withRepo { home, repo ->
    val manager = WorktreeManager(home.resolve("worktrees"))
    val first = manager.create(repo.toString(), "first")
    val second = manager.create(repo.toString(), "second")
    val away = Files.createDirectories(home.resolve("away"))
    Files.move(Path.of(first.path), away.resolve("first"))
    Files.move(Path.of(second.path), away.resolve("second"))
    manager.remove(repo.toString(), first.path)
    val listed = git(repo, "worktree", "list", "--porcelain")
    assertFalse(listed.contains(first.path), listed)
    assertTrue(listed.contains(second.path), listed)
    assertTrue(git(repo, "branch", "--list", first.branch).contains(first.branch))
  }

  @Test
  fun `when git refuses to remove a missing worktree only its own admin folder is deleted`() = withRepo { home, repo ->
    val manager = WorktreeManager(home.resolve("worktrees"))
    val first = manager.create(repo.toString(), "first")
    val second = manager.create(repo.toString(), "second")
    Files.move(Path.of(first.path), home.resolve("first-away"))
    Files.move(Path.of(second.path), home.resolve("second-away"))
    manager.beforeGit = { _, args -> if ("remove" in args) j3.git.GitRun(false, ByteArray(0), "fatal: refused") else null }
    manager.remove(repo.toString(), first.path)
    manager.beforeGit = null
    val listed = git(repo, "worktree", "list", "--porcelain")
    assertFalse(listed.contains(first.path), listed)
    assertTrue(listed.contains(second.path), listed)
  }

  @Test
  fun `status of a folder that is gone`() = withRepo { home, repo ->
    val status = WorktreeManager(home.resolve("worktrees")).status(home.resolve("worktrees/postplan/nope").toString())
    assertEquals(WorktreeStatus(false, 0, 0), status)
    assertTrue(status.safeToRemove)
  }

  @Test
  fun `a worktree can start from a branch other than the one checked out`() = withRepo { home, repo ->
    git(repo, "checkout", "-q", "-b", "release")
    Files.writeString(repo.resolve("RELEASE.md"), "1.0\n")
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "-m", "release notes")
    git(repo, "checkout", "-q", "main")
    val manager = WorktreeManager(home.resolve("worktrees"))
    assertEquals(listOf("main", "release"), manager.branches(repo.toString()))
    val worktree = manager.create(repo.toString(), "Fix the release", "release")
    assertEquals(git(repo, "rev-parse", "release"), worktree.baseCommit)
    assertTrue(Path.of(worktree.path, "RELEASE.md").exists())
    assertEquals("j3/fix-the-release", git(Path.of(worktree.path), "branch", "--show-current"))
    // Without a branch it starts where the checkout is, as before.
    val fromHead = manager.create(repo.toString(), "Other work")
    assertEquals(git(repo, "rev-parse", "main"), fromHead.baseCommit)
    assertFalse(Path.of(fromHead.path, "RELEASE.md").exists())
    assertEquals("main", git(repo, "branch", "--show-current"))
  }

  @Test
  fun `a base branch that does not exist, or is not a branch name at all, makes no worktree`() = withRepo { home, repo ->
    val manager = WorktreeManager(home.resolve("worktrees"))
    val gone = assertThrows(WorktreeException::class.java) { manager.create(repo.toString(), "x", "gone") }
    assertEquals("The branch gone was not found in $repo, so a worktree cannot start from it.", gone.message)
    assertThrows(WorktreeException::class.java) { manager.create(repo.toString(), "x", "--orphan") }
    // A name is a name: what git would read as "the commit before main", or as a tag, is not a branch.
    git(repo, "commit", "-q", "--allow-empty", "-m", "second")
    git(repo, "tag", "v1")
    for (notABranch in listOf("main~1", "main^", "main@{0}", "v1", "HEAD", "main^{commit}", "")) {
      val error = assertThrows(WorktreeException::class.java, { manager.create(repo.toString(), "x", notABranch) }, notABranch)
      assertEquals("The branch $notABranch was not found in $repo, so a worktree cannot start from it.", error.message)
    }
    assertFalse(home.resolve("worktrees").exists())
    assertEquals(emptyList<String>(), manager.branches(home.resolve("nowhere").toString()))
  }

  @Test
  fun `worktrees are made under the folder of the settings when it names one, and under the home otherwise`() = withRepo { home, repo ->
    val standard = home.resolve("worktrees")
    assertEquals(standard, worktreesRoot(null))
    assertEquals(standard, worktreesRoot("  "))
    // Relative to nothing j3 knows: not used.
    assertEquals(standard, worktreesRoot("trees"))
    assertEquals(Path.of("/Volumes/work/trees"), worktreesRoot(" /Volumes/work/trees/ "))
    assertEquals(Path.of(System.getProperty("user.home"), "trees"), worktreesRoot("~/trees"))
    assertEquals(standard, worktreesRoot("/trees/\u0000"))
    val before = WorktreeRoot.configured
    try {
      WorktreeRoot.configured = home.resolve("elsewhere").toString()
      val worktree = WorktreeManager().create(repo.toString(), "Add share links")
      assertEquals(home.resolve("elsewhere/postplan/add-share-links").toString(), worktree.path)
      // A manager made before the settings were read, or changed, makes the next worktree where they say now.
      val early = WorktreeManager()
      WorktreeRoot.configured = home.resolve("later").toString()
      assertEquals(home.resolve("later/postplan/fix-the-test").toString(), early.create(repo.toString(), "Fix the test").path)
      WorktreeRoot.configured = null
      assertEquals(home.resolve("worktrees/postplan/add-share-links-2").toString(), WorktreeManager().create(repo.toString(), "Add share links").path)
    }
    finally {
      WorktreeRoot.configured = before
    }
  }

  @Test
  fun `a look at a folder says a repository, none, or that git could not be read`() = withTempHome { home ->
    val real = home.toRealPath()
    val repo = gitRepo(real.resolve("code").resolve("app"))
    val plain = Files.createDirectories(real.resolve("plain"))
    val manager = WorktreeManager(real.resolve("worktrees"))
    assertEquals(RepositoryRead.REPOSITORY, manager.repositoryRead(repo.toString()))
    assertEquals(RepositoryRead.NONE, manager.repositoryRead(plain.toString()))
    assertEquals(RepositoryRead.NONE, manager.repositoryRead(real.resolve("gone").toString()))
    // A folder inside a repository is not itself one.
    assertEquals(RepositoryRead.NONE, manager.repositoryRead(Files.createDirectories(repo.resolve("inner")).toString()))
    // git did not end by itself, in a repository and in a plain folder: nobody knows.
    manager.beforeGit = { _, _ -> j3.git.GitRun(false, ByteArray(0), "", exit = null) }
    assertEquals(RepositoryRead.UNREAD, manager.repositoryRead(repo.toString()))
    assertEquals(RepositoryRead.UNREAD, manager.repositoryRead(plain.toString()))
    assertEquals(false, manager.isRepository(repo.toString()))
    // git failed in a folder that has a `.git`: it is not said to be no repository.
    manager.beforeGit = { _, _ -> j3.git.GitRun(false, ByteArray(0), "fatal: bad config line 1 in file .git/config", exit = 128) }
    assertEquals(RepositoryRead.UNREAD, manager.repositoryRead(repo.toString()))
    assertEquals(RepositoryRead.NONE, manager.repositoryRead(plain.toString()))
  }
}
