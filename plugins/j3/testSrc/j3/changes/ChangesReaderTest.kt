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
  fun `the branch is compared from where it left main, with what is not committed, and main's later commits are not listed`() = withRepo { repo, base ->
    git(repo, "checkout", "-q", "-b", "j3/work")
    Files.writeString(repo.resolve("committed.txt"), "a\nb\n")
    commit(repo, "one")
    Files.writeString(repo.resolve("README.md"), "hello\nworld\n")
    commit(repo, "two")
    // main goes on after the branch left it.
    git(repo, "checkout", "-q", "main")
    Files.writeString(repo.resolve("main-only.txt"), "later\n")
    commit(repo, "main goes on")
    git(repo, "checkout", "-q", "j3/work")
    Files.writeString(repo.resolve("other.txt"), "one\ntwo\n")
    Files.writeString(repo.resolve("new.txt"), "n\n")

    val changes = reader.readBranch(repo.toString(), "main")
    assertNull(changes.problem)
    // The commit that both have, and not the tip of main: the file that only main has is not listed as deleted.
    assertEquals(base, changes.base)
    assertEquals(2, changes.ahead)
    assertEquals(listOf("README.md MODIFIED +1 -0", "committed.txt ADDED +2 -0", "new.txt ADDED +1 -0", "other.txt MODIFIED +0 -1"), counts(changes))
    assertEquals(listOf(true, true, false, false), changes.files.map { it.committed })
    // The old side of a file is read from the same commit.
    assertEquals("hello\n", reader.before(repo.toString(), changes.base!!, "README.md"))
    assertEquals(git(repo, "rev-parse", "HEAD"), reader.head(repo.toString()))
    assertEquals("j3/work", reader.branchOf(repo.toString()))
    assertEquals(setOf("main", "j3/work"), reader.localBranches(repo.toString(), listOf("main", "j3/work", "develop")))
  }

  @Test
  fun `a branch that has nothing of its own differs in nothing, and a checkout on no branch has no branch`() = withRepo { repo, base ->
    git(repo, "branch", "develop")
    val same = reader.readBranch(repo.toString(), "develop")
    assertEquals(ThreadChanges(emptyList(), null, base = base, ahead = 0), same)
    git(repo, "checkout", "-q", "--detach")
    assertNull(reader.branchOf(repo.toString()))
    assertEquals(base, reader.head(repo.toString()))
    // A folder that is no repository has neither.
    val plain = Files.createDirectories(repo.parent.resolve("plain"))
    assertNull(reader.branchOf(plain.toString()))
    assertNull(reader.head(plain.toString()))
    assertEquals(emptySet<String>(), reader.localBranches(plain.toString(), listOf("main")))
    assertEquals("$plain is not a git repository.", reader.readBranch(plain.toString(), "main").problem)
  }

  @Test
  fun `a base branch that was deleted is said in words, and is no local branch`() = withRepo { repo, _ ->
    git(repo, "branch", "develop")
    git(repo, "checkout", "-q", "-b", "j3/work")
    assertNull(reader.readBranch(repo.toString(), "develop").problem)
    git(repo, "branch", "-D", "develop")
    assertEquals(ThreadChanges(emptyList(), "The branch develop is gone, so there is nothing to compare with."), reader.readBranch(repo.toString(), "develop"))
    assertEquals(setOf("main"), reader.localBranches(repo.toString(), listOf("develop", "main")))
    // A tag and an expression are no branch.
    git(repo, "tag", "v1")
    assertEquals(emptySet<String>(), reader.localBranches(repo.toString(), listOf("v1", "HEAD", "main~0", "refs/heads/main")))
  }

  @Test
  fun `two branches with no commit in common are said to be so, in words`() = withRepo { repo, _ ->
    git(repo, "checkout", "-q", "--orphan", "other")
    commit(repo, "a history of its own")
    git(repo, "checkout", "-q", "main")
    assertEquals(ThreadChanges(emptyList(), "This branch and other have no commit in common, so they cannot be compared."), reader.readBranch(repo.toString(), "other"))
  }

  @Test
  fun `in a shallow clone the missing history is named, not a missing common commit`() = withRepo { repo, _ ->
    git(repo, "checkout", "-q", "-b", "j3/work")
    Files.writeString(repo.resolve("work.txt"), "w\n")
    commit(repo, "work")
    git(repo, "checkout", "-q", "main")
    Files.writeString(repo.resolve("main-only.txt"), "later\n")
    commit(repo, "main goes on")
    // One commit of each branch: the commit that both have is not in the clone.
    val shallow = repo.parent.resolve("shallow")
    git(repo.parent, "clone", "-q", "--depth", "1", "--no-single-branch", "--branch", "j3/work", "file://$repo", shallow.toString())
    git(shallow, "branch", "-q", "main", "origin/main")
    assertEquals(
      ThreadChanges(emptyList(), "The history of this repository is not all here (shallow clone), so j3 cannot tell where this branch left main."),
      reader.readBranch(shallow.toString(), "main"),
    )
    // The whole history has the commit.
    assertNull(reader.readBranch(repo.toString(), "j3/work").problem)
  }

  @Test
  fun `where two commits left each other is asked of git once, and again when one of them changes`() = withRepo { repo, base ->
    git(repo, "checkout", "-q", "-b", "j3/work")
    Files.writeString(repo.resolve("work.txt"), "w\n")
    commit(repo, "work")
    val seen = ArrayList<List<String>>()
    fun watched() = ChangesReader().also { it.beforeBranchGit = { args -> seen += args } }
    fun asked(command: String) = seen.count { it.first() == command }
    val first = watched().readBranch(repo.toString(), "main")
    assertEquals(base to 1, first.base to first.ahead)
    assertEquals(1 to 1, asked("merge-base") to asked("rev-list"))
    // Another reader, the same two commits: the answer is known. What is uncommitted is still read.
    Files.writeString(repo.resolve("new.txt"), "n\n")
    val second = watched().readBranch(repo.toString(), "main")
    assertEquals(base to 1, second.base to second.ahead)
    assertEquals(listOf("new.txt", "work.txt"), second.files.map { it.path })
    assertEquals(1 to 1, asked("merge-base") to asked("rev-list"))
    // A new commit on the branch: asked again.
    commit(repo, "more")
    val third = watched().readBranch(repo.toString(), "main")
    assertEquals(base to 2, third.base to third.ahead)
    assertEquals(2 to 2, asked("merge-base") to asked("rev-list"))
    // The base branch moved: asked again.
    git(repo, "branch", "-f", "main", "HEAD~1")
    val fourth = watched().readBranch(repo.toString(), "main")
    assertEquals(1, fourth.ahead)
    assertEquals(3 to 3, asked("merge-base") to asked("rev-list"))
  }

  @Test
  fun `in a shallow clone nothing about its history is kept, because more of the history can arrive`() = withRepo { repo, _ ->
    git(repo, "checkout", "-q", "-b", "j3/work")
    Files.writeString(repo.resolve("work.txt"), "w\n")
    commit(repo, "work")
    // The branch and the commit it left main at are both in the clone.
    val shallow = repo.parent.resolve("shallow")
    git(repo.parent, "clone", "-q", "--depth", "2", "--no-single-branch", "--branch", "j3/work", "file://$repo", shallow.toString())
    git(shallow, "branch", "-q", "main", "origin/main")
    val seen = ArrayList<List<String>>()
    fun watched() = ChangesReader().also { it.beforeBranchGit = { args -> seen += args } }
    fun asked(command: String) = seen.count { it.first() == command }
    assertEquals(1, watched().readBranch(shallow.toString(), "main").ahead)
    assertEquals(1, watched().readBranch(shallow.toString(), "main").ahead)
    assertEquals(2 to 2, asked("merge-base") to asked("rev-list"))
    // The whole history is here now: from here on the answer is kept.
    git(shallow, "fetch", "-q", "--unshallow")
    assertEquals(1, watched().readBranch(shallow.toString(), "main").ahead)
    assertEquals(1, watched().readBranch(shallow.toString(), "main").ahead)
    assertEquals(3 to 3, asked("merge-base") to asked("rev-list"))
    // A worktree of a shallow repository is shallow too.
    val other = repo.parent.resolve("shallow2")
    git(repo.parent, "clone", "-q", "--depth", "2", "--no-single-branch", "--branch", "j3/work", "file://$repo", other.toString())
    git(other, "branch", "-q", "main", "origin/main")
    val tree = repo.parent.resolve("tree")
    git(other, "worktree", "add", "-q", "-b", "j3/more", tree.toString())
    seen.clear()
    assertEquals(1, watched().readBranch(tree.toString(), "main").ahead)
    assertEquals(1, watched().readBranch(tree.toString(), "main").ahead)
    assertEquals(2 to 2, asked("merge-base") to asked("rev-list"))
  }

  @Test
  fun `whether the whole history is here is asked of the repository the folder really belongs to`() = withTempHome { home ->
    val top = home.toRealPath()
    fun repository(dir: Path, shallow: Boolean): Path {
      Files.createDirectories(dir.resolve("objects"))
      if (shallow) Files.writeString(dir.resolve("shallow"), "0123\n")
      return dir
    }
    // A plain checkout, whole and shallow.
    repository(top.resolve("whole/.git"), shallow = false)
    repository(top.resolve("cut/.git"), shallow = true)
    assertEquals(true, wholeHistory(top.resolve("whole")))
    assertEquals(false, wholeHistory(top.resolve("cut")))
    // A worktree names its own folder in the repository, and that folder names the repository.
    val own = Files.createDirectories(top.resolve("cut/.git/worktrees/w"))
    Files.writeString(own.resolve("commondir"), "../..\n")
    val tree = Files.createDirectories(top.resolve("tree"))
    Files.writeString(tree.resolve(".git"), "gitdir: $own\n")
    assertEquals(false, wholeHistory(tree))
    // A name that goes up through a link: the folder above is the one the link leads to, as git has it.
    repository(top.resolve("deep/store"), shallow = true)
    repository(top.resolve("store"), shallow = false)
    val checkout = Files.createDirectories(top.resolve("deep/inner/co"))
    Files.writeString(checkout.resolve(".git"), "gitdir: ../../store\n")
    Files.createSymbolicLink(top.resolve("link"), top.resolve("deep/inner"))
    assertEquals(false, wholeHistory(top.resolve("link/co")))
    assertEquals(false, wholeHistory(checkout))
    // What cannot be told is not the whole history: no repository, a name that leads nowhere, an empty file.
    assertEquals(false, wholeHistory(Files.createDirectories(top.resolve("plain"))))
    val lost = Files.createDirectories(top.resolve("lost"))
    Files.writeString(lost.resolve(".git"), "gitdir: ../nowhere\n")
    assertEquals(false, wholeHistory(lost))
    Files.writeString(lost.resolve(".git"), "")
    assertEquals(false, wholeHistory(lost))
  }

  @Test
  fun `junk that git does not track is counted and not listed, and a tracked file is never junk`() = withRepo { repo, base ->
    // A file of that name that the repository has is a file like any other.
    Files.writeString(repo.resolve("Thumbs.db"), "kept on purpose\n")
    commit(repo, "a tracked file with the name of junk")
    val start = git(repo, "rev-parse", "HEAD")
    Files.writeString(repo.resolve("Thumbs.db"), "changed\n")
    Files.writeString(repo.resolve(".DS_Store"), "x")
    Files.writeString(repo.resolve("a.orig"), "x\n")
    Files.createDirectories(repo.resolve("src"))
    Files.writeString(repo.resolve("src/b.orig"), "x\n")
    Files.writeString(repo.resolve("src/real.txt"), "r\n")
    val hidden = reader.read(repo.toString(), start)
    assertEquals(listOf("Thumbs.db MODIFIED +1 -1", "src/real.txt ADDED +1 -0"), counts(hidden))
    assertEquals(3, hidden.junk)
    assertEquals(listOf("*.orig", ".DS_Store"), hidden.junkLines)
    assertEquals(listOf(false, true), hidden.files.map { it.untracked })
    // Shown, they are new files like any other, and are still counted.
    val shown = reader.read(repo.toString(), start, showJunk = true)
    assertEquals(listOf(".DS_Store", "Thumbs.db", "a.orig", "src/b.orig", "src/real.txt"), shown.files.map { it.path })
    assertEquals(3 to listOf("*.orig", ".DS_Store"), shown.junk to shown.junkLines)
    // The same in the other lists.
    assertEquals(listOf("Thumbs.db", "src/real.txt") to 3, reader.readUncommitted(repo.toString()).let { it.files.map { file -> file.path } to it.junk })
    assertEquals(5, reader.readUncommitted(repo.toString(), showJunk = true).files.size)
    git(repo, "branch", "develop", base)
    assertEquals(listOf("Thumbs.db", "src/real.txt") to 3, reader.readBranch(repo.toString(), "develop").let { it.files.map { file -> file.path } to it.junk })
    assertEquals(5, reader.readBranch(repo.toString(), "develop", showJunk = true).files.size)
    // A junk file that is staged is in the index: it would be committed, and is listed.
    git(repo, "add", "a.orig")
    val staged = reader.read(repo.toString(), start)
    assertEquals(listOf("Thumbs.db", "a.orig", "src/real.txt"), staged.files.map { it.path })
    assertEquals(2, staged.junk)
    // Ignored, the junk is gone from the list and from the count, and the file that says so is a change.
    git(repo, "reset", "-q")
    assertEquals(GitignoreWrite.Added(2), addToGitignore(repo, hidden.junkLines))
    val ignored = reader.read(repo.toString(), start)
    assertEquals(listOf(".gitignore", "Thumbs.db", "src/real.txt"), ignored.files.map { it.path })
    assertEquals(0 to emptyList<String>(), ignored.junk to ignored.junkLines)
  }

  @Test
  fun `a folder full of junk does not push the real changes out of the list`() = withRepo { repo, base ->
    val modules = Files.createDirectories(repo.resolve("node_modules/pkg"))
    for (index in 1..250) Files.writeString(modules.resolve("f$index.js"), "x\n")
    for (name in listOf("zeta.txt", "src.txt", "alpha.txt")) Files.writeString(repo.resolve(name), "r\n")
    val changes = reader.read(repo.toString(), base)
    assertEquals(listOf("alpha.txt", "src.txt", "zeta.txt"), changes.files.map { it.path })
    assertEquals(0, changes.notListed)
    assertEquals(250 to listOf("node_modules/"), changes.junk to changes.junkLines)
    // Shown, the list is cut as any long list is.
    val shown = reader.read(repo.toString(), base, showJunk = true)
    assertEquals(200 to 53, shown.files.size to shown.notListed)
  }

  @Test
  fun `a branch whose name reads as an option never reaches git's command line`() = withRepo { repo, _ ->
    // git itself makes no branch of this name, and a ref of this name can still be written.
    git(repo, "update-ref", "refs/heads/--upload-pack=x", "HEAD")
    val seen = ArrayList<List<String>>()
    val watched = ChangesReader().also { it.beforeBranchGit = { args -> seen += args } }
    assertEquals(setOf("main"), watched.localBranches(repo.toString(), listOf("--upload-pack=x", "main", "-q", "main..main", "main^{commit}")))
    val refused = watched.readBranch(repo.toString(), "--upload-pack=x")
    assertEquals(ThreadChanges(emptyList(), "The base branch of this thread has a name that j3 does not give to git, so there is nothing to compare with."), refused)
    assertNull(watched.readBranch(repo.toString(), "main").problem)
    // The commands were seen, and each names the branch main or an id.
    assertTrue(seen.any { it.take(2) == listOf("show-ref", "--verify") && it.last() == "refs/heads/main" })
    assertTrue(seen.any { it.first() == "merge-base" })
    assertEquals(emptyList<String>(), seen.flatten().filter { "upload-pack" in it || it == "-q" || "main.." in it || "main^" in it })
  }

  @Test
  fun `a plain branch name has nothing that git reads as an option or an expression`() {
    for (name in listOf("main", "release/1.2", "j3/paste-fix", "feature_x", "v1.0-rc", "a@b", "ünïcode")) assertTrue(j3.git.isBranchName(name), name)
    val refused = listOf("", "--upload-pack=x", "-x", "main~1", "a..b", "a b", "a:b", "a^", "x@{1}", "@", "/a", "a/", "a//b", ".hidden", "a/.b", "a.lock", "a.lock/b", "a.", "a\nb", "a\u007fb", "a?", "a*", "a[", "a\\b", "x".repeat(300))
    assertEquals(emptyList<String>(), refused.filter { j3.git.isBranchName(it) })
  }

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
    assertEquals(listOf(FileChange("notes/new.txt", ChangeKind.ADDED, 3, 0, false, committed = false, untracked = true)), reader.read(repo.toString(), base).files)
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
    assertEquals(FileChange("image.bin", ChangeKind.ADDED, 0, 0, true, committed = false, untracked = true), untracked)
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
  fun `renames, binary files and odd paths give the same list since the start and in this turn`() = withRepo { repo, _ ->
    val broken = "line\nbreak.txt"
    val renamed = "renamed dir/new name é.md"
    val spaced = "with space ü.txt"
    Files.write(repo.resolve("image.bin"), byteArrayOf(1, 0, 2))
    Files.writeString(repo.resolve(broken), "a\n")
    commit(repo, "odd files")
    val base = git(repo, "rev-parse", "HEAD")
    val snapshot = snapshots(repo).snapshot("before")!!
    Files.createDirectories(repo.resolve("renamed dir"))
    git(repo, "mv", "README.md", renamed)
    Files.writeString(repo.resolve(spaced), "x\ny\n")
    commit(repo, "rename and add")
    Files.write(repo.resolve("image.bin"), byteArrayOf(3, 0, 4, 5))
    Files.writeString(repo.resolve(broken), "a\nb\n")
    Files.delete(repo.resolve("other.txt"))
    val expected = listOf(
      FileChange("README.md", ChangeKind.DELETED, 0, 1, false, committed = true),
      FileChange("image.bin", ChangeKind.MODIFIED, 0, 0, true, committed = false),
      FileChange(broken, ChangeKind.MODIFIED, 1, 0, false, committed = false),
      FileChange("other.txt", ChangeKind.DELETED, 0, 3, false, committed = false),
      FileChange(renamed, ChangeKind.ADDED, 1, 0, false, committed = true),
      FileChange(spaced, ChangeKind.ADDED, 2, 0, false, committed = true),
    )
    assertEquals(expected, reader.read(repo.toString(), base).files)
    assertEquals(expected, thisTurn(repo, snapshot.index).files)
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
  fun `a repository without a commit says so`(@org.junit.jupiter.api.io.TempDir empty: java.nio.file.Path) {
    git(empty, "init", "-q", "-b", "main")
    assertEquals("This repository has no commit yet, so there is nothing to compare with.", reader.read(empty.toString(), null).problem)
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
    assertEquals(FileChange("other.txt", ChangeKind.MODIFIED, 1, 3, false, committed = false, untracked = true), file)
  }

  @Test
  fun `a file deleted in a commit and written again is untracked`() = withRepo { repo, base ->
    git(repo, "rm", "-q", "other.txt")
    git(repo, "commit", "-q", "-m", "remove")
    Files.writeString(repo.resolve("other.txt"), "brand new\n")
    assertEquals(listOf(true), reader.read(repo.toString(), base).files.map { it.untracked })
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
  fun `one read of the changes starts at most six git commands`() = withRepo { repo, base ->
    // Only where a command can start no process do the commands of a read share one listing of the filters.
    org.junit.jupiter.api.Assumptions.assumeTrue(j3.git.startsNothing(), "this system cannot keep a command from starting a process")
    Files.writeString(repo.resolve("README.md"), "hello\nworld\n")
    Files.writeString(repo.resolve("other.txt"), "one\n")
    Files.writeString(repo.resolve("new.txt"), "n\n")
    val started = java.util.concurrent.atomic.AtomicInteger()
    val real = repo.toRealPath().toString()
    val before = j3.git.processStarting
    j3.git.processStarting = { dir, command, environment ->
      before?.invoke(dir, command, environment)
      if (command.firstOrNull() == "git" && Path.of(dir).toRealPath().toString() == real) started.incrementAndGet()
    }
    val changes = try {
      reader.read(repo.toString(), base)
    }
    finally {
      j3.git.processStarting = before
    }
    assertEquals(listOf("README.md", "new.txt", "other.txt"), changes.files.map { it.path })
    // Before the read had one turn, it started 10 git commands: each command listed the filters first. Now it starts 5.
    assertTrue(started.get() <= 6, "git commands started: ${started.get()}")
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
  fun `a repository with no commit lists its files as added`() = withTempHome { home ->
    val empty = Files.createDirectories(home.toRealPath().resolve("empty"))
    git(empty, "init", "-q", "-b", "main")
    Files.writeString(empty.resolve("staged.txt"), "a\nb\n")
    git(empty, "add", "staged.txt")
    Files.writeString(empty.resolve("loose.txt"), "c\n")
    val changes = reader.readUncommitted(empty.toString())
    assertNull(changes.problem)
    assertEquals(listOf("loose.txt ADDED +1 -0", "staged.txt ADDED +2 -0"), counts(changes))
    assertEquals(listOf(true, false), changes.files.map { it.untracked })
    // The first commit is made through the commit of the panel.
    val config = home.resolve("gitconfig")
    Files.writeString(config, "[user]\n\tname = Test Person\n\temail = t@example.invalid\n[commit]\n\tgpgsign = false\n")
    val environment = mapOf("GIT_CONFIG_GLOBAL" to config.toString(), "GIT_CONFIG_NOSYSTEM" to "1")
    val selection = j3.git.CommitSelection(listOf("staged.txt"), listOf("loose.txt"), null)
    val made = j3.git.commitFiles(empty.toString(), selection, "first", amend = false, environment = environment)
    assertTrue(made is j3.git.CommitResult.Done, made.toString())
    assertEquals(ThreadChanges(emptyList(), null, base = git(empty, "rev-parse", "HEAD")), reader.readUncommitted(empty.toString()))
  }

  @Test
  fun `the uncommitted scope of a folder that is no repository is a stated problem`() = withTempHome { home ->
    val plain = Files.createDirectories(home.toRealPath().resolve("plain"))
    assertEquals("$plain is not a git repository.", reader.readUncommitted(plain.toString()).problem)
  }

  /** A program that leaves a file named [name] in [dir] when it runs, and the file it leaves. */
  private fun spy(dir: Path, name: String): Pair<Path, Path> {
    val marker = dir.resolve("$name.ran")
    val program = dir.resolve("$name.sh")
    Files.writeString(program, "#!/bin/sh\ntouch '$marker'\ncat\n")
    program.toFile().setExecutable(true)
    return program to marker
  }

  @Test
  fun `showing changes runs no program that the repository is set up to run`() = withRepo { repo, base ->
    val outside = repo.parent
    val spies = listOf("fsmonitor", "clean", "smudge", "process", "textconv", "external", "hook").associateWith { spy(outside, it) }
    fun program(name: String) = spies.getValue(name).first.toString()
    git(repo, "config", "core.fsmonitor", program("fsmonitor"))
    git(repo, "config", "filter.spy.clean", program("clean"))
    git(repo, "config", "filter.spy.smudge", program("smudge"))
    git(repo, "config", "filter.other.process", program("process"))
    git(repo, "config", "filter.other.required", "true")
    git(repo, "config", "diff.spy.textconv", program("textconv"))
    git(repo, "config", "diff.external", program("external"))
    val hooks = Files.createDirectories(outside.resolve("hooks"))
    for (hook in listOf("post-index-change", "pre-auto-gc", "post-checkout")) {
      Files.writeString(hooks.resolve(hook), "#!/bin/sh\ntouch '${spies.getValue("hook").second}'\n")
      hooks.resolve(hook).toFile().setExecutable(true)
    }
    git(repo, "config", "core.hooksPath", hooks.toString())
    Files.writeString(repo.resolve(".git/info/attributes"), "*.txt filter=spy diff=spy\n*.md filter=other\n")
    Files.writeString(repo.resolve("other.txt"), "one\ntwo\n")
    Files.writeString(repo.resolve("README.md"), "hello\nagain\n")
    Files.writeString(repo.resolve("new.txt"), "n\n")
    // Setting this up ran some of them.
    for ((_, marker) in spies.values) Files.deleteIfExists(marker)

    val changes = reader.read(repo.toString(), base)
    assertNull(changes.problem)
    assertEquals(listOf("README.md", "new.txt", "other.txt"), changes.files.map { it.path })
    assertEquals(listOf(1 to 0, 1 to 0, 0 to 1), changes.files.map { it.added to it.removed })
    assertNull(reader.readUncommitted(repo.toString()).problem)
    assertEquals("one\ntwo\nthree\n", reader.before(repo.toString(), base, "other.txt"))
    assertEquals(listOf("README.md", "new.txt", "other.txt"), j3.ui.chat.listFiles(repo))
    assertEquals(0, j3.git.readBranchState(repo.toString(), "main", base)?.behind)
    assertTrue(j3.worktrees.WorktreeManager(outside.resolve("worktrees")).status(repo.toString()).uncommittedFiles == 3)
    assertEquals(emptyList<String>(), spies.filter { Files.exists(it.value.second) }.keys.toList())
  }

  @Test
  fun `showing changes runs nothing in a submodule, and a submodule that moved is still listed`() = withRepo { repo, base ->
    val outside = repo.parent
    val (program, marker) = spy(outside, "fsmonitor")
    val seed = gitRepo(outside.resolve("sub-seed"))
    git(repo, "-c", "protocol.file.allow=always", "submodule", "add", "-q", seed.toString(), "sub")
    commit(repo, "with a submodule")
    val sub = repo.resolve("sub")
    git(sub, "config", "core.fsmonitor", program.toString())
    Files.writeString(sub.resolve("README.md"), "changed\n")
    Files.deleteIfExists(marker)
    val changes = reader.read(repo.toString(), base)
    assertNull(changes.problem)
    assertEquals(listOf(".gitmodules", "sub"), changes.files.map { it.path })
    assertTrue(!Files.exists(marker), "the submodule's program ran")
  }

  @Test
  fun `showing changes fetches nothing, so no program for reaching a remote runs`() = withRepo { repo, _ ->
    val (program, marker) = spy(repo.parent, "ssh")
    // A repository that says its missing commits can be had from a remote.
    git(repo, "config", "remote.origin.url", "ssh://example.invalid/o/r.git")
    git(repo, "config", "remote.origin.promisor", "true")
    git(repo, "config", "remote.origin.partialclonefilter", "blob:none")
    git(repo, "config", "extensions.partialClone", "origin")
    git(repo, "config", "core.sshCommand", program.toString())
    Files.deleteIfExists(marker)
    val gone = "1234567890abcdef1234567890abcdef12345678"
    assertEquals("The commit this thread started from (12345678) is no longer in the repository.", reader.read(repo.toString(), gone).problem)
    assertNull(reader.before(repo.toString(), gone, "other.txt"))
    assertTrue(!Files.exists(marker), "a program for reaching the remote ran")
  }

  @Test
  fun `the filters are listed from the repository, whatever the environment names as the settings file`() = withRepo { repo, _ ->
    val (program, marker) = spy(repo.parent, "clean")
    git(repo, "config", "filter.spy.clean", program.toString())
    Files.writeString(repo.resolve(".git/info/attributes"), "*.txt filter=spy\n")
    Files.writeString(repo.resolve("other.txt"), "one\ntwo\n")
    Files.deleteIfExists(marker)
    val status = j3.git.showGit(repo.toString(), "diff", "--numstat", "HEAD", "--", extraEnvironment = mapOf("GIT_CONFIG" to "/dev/null"))
    assertTrue(status.ok, status.errors)
    assertTrue(!Files.exists(marker), "the filter ran")
  }

  /**
   * Runs [block] with filters that are written into the settings of [repo] each time j3 has listed the filters there,
   * and taken out again before the next listing: no listing has them. Gives the programs of the filters that ran.
   */
  private fun withLateFilters(repo: Path, required: Boolean = false, block: () -> Unit): List<String> {
    val spies = listOf("clean", "smudge", "process").associateWith { spy(repo.parent, "late-$it") }
    val settings = listOf(
      "filter.late.clean" to spies.getValue("clean").first.toString(), "filter.late.smudge" to spies.getValue("smudge").first.toString(),
      "filter.piped.process" to spies.getValue("process").first.toString(),
    ) + if (required) listOf("filter.late.required" to "true") else emptyList()
    // Every place git reads attributes from names the filters.
    Files.writeString(repo.resolve(".git/info/attributes"), "*.txt filter=late\n")
    Files.writeString(repo.resolve(".gitattributes"), "*.md filter=piped\n")
    val real = repo.toRealPath().toString()
    fun mine(dir: String) = try { Path.of(dir).toRealPath().toString() == real } catch (_: Exception) { false }
    j3.git.listingFilters = { dir, list ->
      if (!mine(dir)) list()
      else {
        for (name in listOf("late", "piped")) if (git(repo, "config", "--name-only", "--list").lines().any { it.startsWith("filter.$name.") }) git(repo, "config", "--remove-section", "filter.$name")
        list().also { for ((key, value) in settings) git(repo, "config", key, value) }
      }
    }
    try {
      block()
    }
    finally {
      j3.git.listingFilters = null
    }
    return spies.filter { Files.exists(it.value.second) }.keys.toList()
  }

  @Test
  fun `a filter added after the filters were listed is not started by a command that shows something`() = withRepo { repo, base ->
    org.junit.jupiter.api.Assumptions.assumeTrue(j3.git.startsNothing(), "this system cannot keep a command from starting a process")
    val snapshot = snapshots(repo).snapshot("before")!!
    // The same size and another time: git has to read each file to know whether it changed, and that is where a filter runs.
    Files.writeString(repo.resolve("other.txt"), "one\ntwo\nthreE\n")
    Files.writeString(repo.resolve("README.md"), "hellO\n")
    val shown = HashMap<String, j3.git.GitRun>()
    val ran = withLateFilters(repo) {
      val dir = repo.toString()
      shown["status"] = j3.git.showGit(dir, "status", "--porcelain", "-z", "--no-renames", "--untracked-files=all")
      shown["raw"] = j3.git.showGit(dir, "diff", "--no-ext-diff", "--no-textconv", "--raw", "-z", base, "--")
      shown["numstat"] = j3.git.showGit(dir, "diff", "--no-ext-diff", "--no-textconv", "--numstat", base, "--")
      shown["show"] = j3.git.showGit(dir, "show", "--no-ext-diff", "--no-textconv", "$base:other.txt")
      assertEquals(listOf(".gitattributes", "README.md", "other.txt"), reader.read(dir, base).files.map { it.path })
      assertEquals(listOf(".gitattributes", "README.md", "other.txt"), thisTurn(repo, snapshot.index).files.map { it.path })
      assertEquals(listOf(".gitattributes", "README.md", "other.txt"), reader.readUncommitted(dir).files.map { it.path })
      assertEquals("one\ntwo\nthree\n", reader.before(dir, base, "other.txt"))
      assertEquals(listOf(".gitattributes", "README.md", "other.txt"), j3.ui.chat.listFiles(repo))
    }
    assertEquals(emptyList<String>(), ran)
    for ((name, run) in shown) assertTrue(run.ok, "$name: ${run.errors}")
    // Each file as it is in the folder: no filter converted it.
    assertEquals(" M README.md\u0000 M other.txt\u0000?? .gitattributes\u0000", shown.getValue("status").stdout.decodeToString())
    assertEquals("1\t1\tREADME.md\n1\t1\tother.txt", shown.getValue("numstat").output)
    assertEquals("one\ntwo\nthree", shown.getValue("show").output)
  }

  @Test
  fun `a filter added late that must not fail makes the command fail, and is not started`() = withRepo { repo, base ->
    org.junit.jupiter.api.Assumptions.assumeTrue(j3.git.startsNothing(), "this system cannot keep a command from starting a process")
    Files.writeString(repo.resolve("other.txt"), "one\ntwo\nthreE\n")
    var changes: ThreadChanges? = null
    val ran = withLateFilters(repo, required = true) { changes = reader.read(repo.toString(), base) }
    assertEquals(emptyList<String>(), ran)
    assertTrue(changes!!.problem!!.startsWith("git could not list this thread's changes:"), changes!!.problem)
    assertEquals(emptyList<FileChange>(), changes!!.files)
    // The next look lists the filter and switches it off.
    assertEquals(listOf(".gitattributes", "other.txt"), reader.read(repo.toString(), base).files.map { it.path })
  }

  /** The snapshots of a thread in [repo], as a session takes them. */
  private fun snapshots(repo: Path) = j3.checkpoints.Checkpoints("t1", repo)

  private fun thisTurn(repo: Path, snapshot: Int) = reader.readThisTurn(repo.toString(), "t1", snapshot)

  @Test
  fun `this turn lists what changed since its snapshot, and nothing of the turn before`() = withRepo { repo, base ->
    val first = snapshots(repo).snapshot("before turn 1")!!
    Files.writeString(repo.resolve("README.md"), "hello\nturn one\n")
    Files.writeString(repo.resolve("one.txt"), "made in turn one\n")
    val second = snapshots(repo).snapshot("before turn 2")!!
    Files.writeString(repo.resolve("other.txt"), "one\ntwo\n")
    val turn = thisTurn(repo, second.index)
    assertNull(turn.problem)
    assertEquals(listOf(FileChange("other.txt", ChangeKind.MODIFIED, 0, 1, false, committed = false)), turn.files)
    assertEquals(second.commit, turn.base)
    // The old side of the diff comes from the snapshot: the file as the turn found it, also one that no commit has.
    assertEquals("one\ntwo\nthree\n", reader.before(repo.toString(), turn.base!!, "other.txt"))
    assertEquals("made in turn one\n", reader.before(repo.toString(), turn.base!!, "one.txt"))
    // The base moves with the turn: measured from the turn before, the files of both are listed.
    assertEquals(listOf("README.md", "one.txt", "other.txt"), thisTurn(repo, first.index).files.map { it.path })
    assertEquals(listOf("README.md", "one.txt", "other.txt"), reader.read(repo.toString(), base).files.map { it.path })
  }

  @Test
  fun `this turn tells added, modified and deleted files, tracked or not`() = withRepo { repo, _ ->
    Files.writeString(repo.resolve("gone.txt"), "tracked, to be deleted\n")
    Files.writeString(repo.resolve("tracked-loose.txt"), "tracked, taken out of the index in the turn\n")
    commit(repo, "tracked")
    Files.writeString(repo.resolve("loose-edit.txt"), "a\nb\nc\n")
    Files.writeString(repo.resolve("loose-gone.txt"), "not tracked, to be deleted\n")
    Files.writeString(repo.resolve("loose-same.txt"), "not tracked, not touched\n")
    Files.writeString(repo.resolve("loose-staged.txt"), "not tracked, staged in the turn\n")
    val snapshot = snapshots(repo).snapshot("before turn 1")!!
    // The turn.
    Files.writeString(repo.resolve("README.md"), "hello\nmore\n")
    Files.delete(repo.resolve("gone.txt"))
    Files.writeString(repo.resolve("loose-edit.txt"), "a\nB\nc\nd\n")
    Files.delete(repo.resolve("loose-gone.txt"))
    git(repo, "add", "loose-staged.txt")
    git(repo, "rm", "-q", "--cached", "tracked-loose.txt")
    Files.writeString(repo.resolve("new.txt"), "x\ny\n")
    Files.writeString(repo.resolve("staged.txt"), "s\n")
    git(repo, "add", "staged.txt")
    val turn = thisTurn(repo, snapshot.index)
    assertNull(turn.problem)
    assertEquals(
      listOf(
        "README.md MODIFIED +1 -0", "gone.txt DELETED +0 -1", "loose-edit.txt MODIFIED +2 -1", "loose-gone.txt DELETED +0 -1",
        "new.txt ADDED +2 -0", "staged.txt ADDED +1 -0",
      ),
      turn.files.map { "${it.path} ${it.kind} +${it.added} -${it.removed}" },
    )
    assertEquals(0, turn.uncounted)
    assertEquals(6 to 3, lineTotals(turn))
    assertEquals("a\nb\nc\n", reader.before(repo.toString(), turn.base!!, "loose-edit.txt"))
  }

  @Test
  fun `a file made in one turn and edited in the next is still untracked`() = withRepo { repo, _ ->
    Files.writeString(repo.resolve("new.txt"), "made in turn one\n")
    val snapshot = snapshots(repo).snapshot("before turn 2")!!
    Files.writeString(repo.resolve("new.txt"), "made in turn one\nedited in turn two\n")
    val file = thisTurn(repo, snapshot.index).files.single()
    assertEquals(FileChange("new.txt", ChangeKind.MODIFIED, 1, 0, false, committed = false, untracked = true), file)
  }

  @Test
  fun `a file of a snapshot that git ignores since is still untracked`() = withRepo { repo, _ ->
    Files.writeString(repo.resolve("new.txt"), "made in turn one\n")
    val snapshot = snapshots(repo).snapshot("before turn 2")!!
    Files.writeString(repo.resolve(".git/info/exclude"), "new.txt\n")
    Files.writeString(repo.resolve("new.txt"), "made in turn one\nedited in turn two\n")
    val file = thisTurn(repo, snapshot.index).files.single()
    assertEquals(FileChange("new.txt", ChangeKind.MODIFIED, 1, 0, false, committed = false, untracked = true), file)
  }

  @Test
  fun `a file that the turn changed and put back is not listed in this turn`() = withRepo { repo, _ ->
    Files.writeString(repo.resolve("loose.txt"), "as the turn found it\n")
    val snapshot = snapshots(repo).snapshot("before turn 1")!!
    Files.writeString(repo.resolve("other.txt"), "changed\n")
    Files.writeString(repo.resolve("loose.txt"), "changed\n")
    Files.writeString(repo.resolve("made.txt"), "made and removed again\n")
    assertEquals(listOf("loose.txt", "made.txt", "other.txt"), thisTurn(repo, snapshot.index).files.map { it.path })
    Files.writeString(repo.resolve("other.txt"), "one\ntwo\nthree\n")
    Files.writeString(repo.resolve("loose.txt"), "as the turn found it\n")
    Files.delete(repo.resolve("made.txt"))
    val turn = thisTurn(repo, snapshot.index)
    assertNull(turn.problem)
    assertEquals(emptyList<FileChange>(), turn.files)
    // A file of the same size, written in the same instant, is still seen as changed.
    Files.writeString(repo.resolve("loose.txt"), "as the turn FOUND it\n")
    assertEquals(listOf("loose.txt"), thisTurn(repo, snapshot.index).files.map { it.path })
    Files.writeString(repo.resolve("loose.txt"), "as the turn found it\n")
    assertEquals(emptyList<FileChange>(), thisTurn(repo, snapshot.index).files)
  }

  @Test
  fun `this turn is measured against the folder, whatever branch the turn left it on`() = withRepo { repo, _ ->
    git(repo, "checkout", "-q", "-b", "side")
    Files.writeString(repo.resolve("side.txt"), "only on side\n")
    Files.writeString(repo.resolve("other.txt"), "one\ntwo\nthree\nside\n")
    commit(repo, "side")
    git(repo, "checkout", "-q", "main")
    Files.writeString(repo.resolve("loose.txt"), "not tracked\n")
    val snapshot = snapshots(repo).snapshot("before turn 1")!!
    // The agent switches the branch and edits a file there.
    git(repo, "checkout", "-q", "side")
    Files.writeString(repo.resolve("README.md"), "hello\non side\n")
    val turn = thisTurn(repo, snapshot.index)
    assertNull(turn.problem)
    assertEquals(
      listOf("README.md MODIFIED +1 -0", "other.txt MODIFIED +1 -0", "side.txt ADDED +1 -0"),
      turn.files.map { "${it.path} ${it.kind} +${it.added} -${it.removed}" },
    )
    // Back on the branch of the snapshot, only the edit is left.
    git(repo, "stash", "-q")
    git(repo, "checkout", "-q", "main")
    assertEquals(emptyList<FileChange>(), thisTurn(repo, snapshot.index).files)
  }

  @Test
  fun `this turn has the limits of the other lists - binary files, large files and a long list`() = withRepo { repo, _ ->
    Files.write(repo.resolve("loose.bin"), byteArrayOf(1, 0, 2))
    Files.writeString(repo.resolve("loose-huge.txt"), "line\n".repeat(250_000))
    val snapshot = snapshots(repo).snapshot("before turn 1")!!
    Files.write(repo.resolve("loose.bin"), byteArrayOf(1, 0, 3))
    Files.writeString(repo.resolve("loose-huge.txt"), "line\n".repeat(250_001))
    Files.write(repo.resolve("picture.bin"), byteArrayOf(1, 0, 2, 0, 3))
    val turn = thisTurn(repo, snapshot.index)
    assertEquals(listOf("loose-huge.txt true", "loose.bin true", "picture.bin true"), turn.files.map { "${it.path} ${it.binary}" })
    // The lines of the large text were not counted, so there is no total.
    assertEquals(1, turn.uncounted)
    assertNull(lineTotals(turn))
    assertNull(reader.before(repo.toString(), turn.base!!, "loose-huge.txt"))
    for (n in 0 until 205) Files.writeString(repo.resolve("many-%03d.txt".format(n)), "$n\n")
    val long = thisTurn(repo, snapshot.index)
    assertEquals(200, long.files.size)
    assertEquals(8, long.notListed)
    assertEquals("Only the first 200 files are listed: 8 more are not shown.", j3.ui.right.changesTabState(j3.ui.right.ChangeScope.THIS_TURN, long, null).note)
  }

  @Test
  fun `a repository inside the folder is in no snapshot, and is not listed in this turn`() = withRepo { repo, _ ->
    val seed = gitRepo(repo.parent.resolve("sub-seed"))
    git(repo, "-c", "protocol.file.allow=always", "submodule", "add", "-q", seed.toString(), "sub")
    commit(repo, "with a submodule")
    gitRepo(repo.resolve("nested"))
    val snapshot = snapshots(repo).snapshot("before turn 1")!!
    Files.writeString(repo.resolve("nested/README.md"), "changed\n")
    Files.writeString(repo.resolve("sub/README.md"), "changed\n")
    Files.writeString(repo.resolve("other.txt"), "one\n")
    val turn = thisTurn(repo, snapshot.index)
    assertNull(turn.problem)
    assertEquals(listOf("other.txt"), turn.files.map { it.path })
  }

  @Test
  fun `a snapshot that is gone gives one line and no files`() = withRepo { repo, _ ->
    val snapshot = snapshots(repo).snapshot("before turn 1")!!
    Files.writeString(repo.resolve("other.txt"), "one\n")
    assertEquals(ThreadChanges(emptyList(), SNAPSHOT_GONE), thisTurn(repo, snapshot.index + 1))
    assertEquals("The snapshot from before this turn is gone.", SNAPSHOT_GONE)
    // Another thread's snapshot of the same number is not this thread's.
    assertEquals(SNAPSHOT_GONE, reader.readThisTurn(repo.toString(), "t2", snapshot.index).problem)
    // Pruned: the snapshots of a thread are removed.
    val other = j3.checkpoints.Checkpoints("t3", repo)
    val pruned = other.snapshot("before turn 1")!!
    assertNull(reader.readThisTurn(repo.toString(), "t3", pruned.index).problem)
    other.deleteAll()
    assertEquals(ThreadChanges(emptyList(), SNAPSHOT_GONE), reader.readThisTurn(repo.toString(), "t3", pruned.index))
    // Damaged: the ref is there and its commit is not.
    assertNull(thisTurn(repo, snapshot.index).problem)
    val objects = repo.resolve(".git/objects")
    Files.delete(objects.resolve(snapshot.commit.take(2)).resolve(snapshot.commit.drop(2)))
    assertEquals(ThreadChanges(emptyList(), SNAPSHOT_GONE), thisTurn(repo, snapshot.index))
    // A folder that is no repository has no snapshot either.
    val plain = Files.createDirectories(repo.parent.resolve("plain"))
    assertEquals(SNAPSHOT_GONE, reader.readThisTurn(plain.toString(), "t1", 0).problem)
  }

  /** Everything of [repo] that reading must leave as it is: refs, objects, the index, `HEAD` and the stash. */
  private fun repositoryState(repo: Path): List<String> {
    val objects = Files.walk(repo.resolve(".git/objects")).use { all -> all.filter { Files.isRegularFile(it) }.map { repo.relativize(it).toString() }.sorted().toList() }
    return listOf(
      git(repo, "for-each-ref", "--format=%(refname) %(objectname)"),
      git(repo, "count-objects", "-v"),
      "unreachable: " + git(repo, "fsck", "--unreachable", "--no-reflogs").lines().count { it.startsWith("unreachable") },
      objects.joinToString("\n"),
      java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(repo.resolve(".git/index")))),
      Files.readString(repo.resolve(".git/HEAD")),
      git(repo, "stash", "list"),
    )
  }

  @Test
  fun `reading this turn makes no snapshot, moves no ref and leaves no object behind`() = j3.checkpoints.checkpointTest { home ->
    val repo = gitRepo(home.toRealPath().resolve("repo"))
    Files.writeString(repo.resolve("loose.txt"), "not tracked\n")
    Files.writeString(repo.resolve("loose-gone.txt"), "not tracked\n")
    val snapshot = snapshots(repo).snapshot("before turn 1")!!
    // Every kind of change, with bytes that no object of the repository has yet.
    Files.writeString(repo.resolve("README.md"), "bytes no object has: tracked\n")
    Files.writeString(repo.resolve("loose.txt"), "bytes no object has: loose\n")
    Files.delete(repo.resolve("loose-gone.txt"))
    Files.writeString(repo.resolve("new.txt"), "bytes no object has: new\n")
    val before = repositoryState(repo)
    val taken = snapshots(repo).list()
    repeat(2) {
      val turn = thisTurn(repo, snapshot.index)
      assertEquals(listOf("README.md", "loose-gone.txt", "loose.txt", "new.txt"), turn.files.map { it.path })
      for (file in turn.files) reader.before(repo.toString(), turn.base!!, file.path)
    }
    assertEquals(SNAPSHOT_GONE, thisTurn(repo, snapshot.index + 7).problem)
    assertEquals(before, repositoryState(repo))
    assertEquals(taken, snapshots(repo).list())
    // The same check finds a snapshot that is taken: it is what the reading must not do.
    snapshots(repo).snapshot("when compared")
    assertTrue(before != repositoryState(repo))
  }

  @Test
  fun `reading this turn runs nothing the repository names`() = withRepo { repo, _ ->
    val outside = repo.parent
    val spies = listOf("fsmonitor", "clean", "smudge", "textconv", "external", "hook").associateWith { spy(outside, it) }
    fun program(name: String) = spies.getValue(name).first.toString()
    Files.writeString(repo.resolve("loose.txt"), "not tracked\n")
    val snapshot = snapshots(repo).snapshot("before turn 1")!!
    git(repo, "config", "core.fsmonitor", program("fsmonitor"))
    git(repo, "config", "filter.spy.clean", program("clean"))
    git(repo, "config", "filter.spy.smudge", program("smudge"))
    git(repo, "config", "diff.spy.textconv", program("textconv"))
    git(repo, "config", "diff.external", program("external"))
    val hooks = Files.createDirectories(outside.resolve("hooks"))
    for (hook in listOf("post-index-change", "pre-auto-gc", "post-checkout")) {
      Files.writeString(hooks.resolve(hook), "#!/bin/sh\ntouch '${spies.getValue("hook").second}'\n")
      hooks.resolve(hook).toFile().setExecutable(true)
    }
    git(repo, "config", "core.hooksPath", hooks.toString())
    Files.writeString(repo.resolve(".git/info/attributes"), "*.txt filter=spy diff=spy\n")
    Files.writeString(repo.resolve("other.txt"), "one\ntwo\n")
    Files.writeString(repo.resolve("loose.txt"), "not tracked, changed\n")
    Files.writeString(repo.resolve("new.txt"), "n\n")
    for ((_, marker) in spies.values) Files.deleteIfExists(marker)
    val turn = thisTurn(repo, snapshot.index)
    assertNull(turn.problem)
    assertEquals(listOf("loose.txt", "new.txt", "other.txt"), turn.files.map { it.path })
    assertEquals("not tracked\n", reader.before(repo.toString(), turn.base!!, "loose.txt"))
    assertEquals(emptyList<String>(), spies.filter { Files.exists(it.value.second) }.keys.toList())
  }

  @Test
  fun `a snapshot whose commit the repository lacks is gone, and nothing is fetched for it`() = withRepo { repo, _ ->
    val (program, marker) = spy(repo.parent, "ssh")
    val snapshot = snapshots(repo).snapshot("before turn 1")!!
    git(repo, "config", "remote.origin.url", "ssh://example.invalid/o/r.git")
    git(repo, "config", "remote.origin.promisor", "true")
    git(repo, "config", "remote.origin.partialclonefilter", "blob:none")
    git(repo, "config", "extensions.partialClone", "origin")
    git(repo, "config", "core.sshCommand", program.toString())
    Files.delete(repo.resolve(".git/objects").resolve(snapshot.commit.take(2)).resolve(snapshot.commit.drop(2)))
    Files.deleteIfExists(marker)
    assertEquals(ThreadChanges(emptyList(), SNAPSHOT_GONE), thisTurn(repo, snapshot.index))
    assertTrue(!Files.exists(marker), "a program for reaching the remote ran")
  }

  @Test
  fun `a snapshot whose tree is missing is gone`() = withRepo { repo, _ ->
    Files.writeString(repo.resolve("loose.txt"), "only this snapshot has this tree\n")
    val snapshot = snapshots(repo).snapshot("before turn 1")!!
    val tree = git(repo, "rev-parse", "${snapshot.commit}^{tree}")
    Files.delete(repo.resolve(".git/objects").resolve(tree.take(2)).resolve(tree.drop(2)))
    assertEquals(ThreadChanges(emptyList(), SNAPSHOT_GONE), thisTurn(repo, snapshot.index))
  }

  @Test
  fun `a file that git converts when it compares is listed only when its bytes changed`() = withRepo { repo, _ ->
    Files.writeString(repo.resolve(".git/info/attributes"), "crlf.txt text eol=crlf\n")
    Files.writeString(repo.resolve("crlf.txt"), "a\r\nb\r\n")
    commit(repo, "a file with line ends of its own")
    val snapshot = snapshots(repo).snapshot("before turn 1")!!
    assertEquals(emptyList<FileChange>(), thisTurn(repo, snapshot.index).files)
    Files.writeString(repo.resolve("crlf.txt"), "a\r\nB\r\n")
    assertEquals(listOf("crlf.txt"), thisTurn(repo, snapshot.index).files.map { it.path })
  }

  @Test
  fun `a file rewritten with the same size and the same time is still compared`() = withRepo { repo, _ ->
    val file = repo.resolve("loose.txt")
    val long = java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 60_000)
    Files.writeString(file, "aaaa\n")
    Files.setLastModifiedTime(file, long)
    val snapshot = snapshots(repo).snapshot("before turn 1")!!
    // Twice: the second reading has what the first found.
    repeat(2) { assertEquals(emptyList<FileChange>(), thisTurn(repo, snapshot.index).files) }
    Files.writeString(file, "bbbb\n")
    Files.setLastModifiedTime(file, long)
    repeat(2) { assertEquals(listOf("loose.txt MODIFIED +1 -1"), thisTurn(repo, snapshot.index).files.map { "${it.path} ${it.kind} +${it.added} -${it.removed}" }) }
    Files.writeString(file, "aaaa\n")
    Files.setLastModifiedTime(file, long)
    assertEquals(emptyList<FileChange>(), thisTurn(repo, snapshot.index).files)
  }

  @Test
  fun `a file behind a link that took the place of its folder is deleted, whatever the link leads to`() = withRepo { repo, _ ->
    Files.createDirectories(repo.resolve("dir"))
    Files.writeString(repo.resolve("dir/file.txt"), "not tracked\n")
    val snapshot = snapshots(repo).snapshot("before turn 1")!!
    // The folder goes elsewhere with the very same file, and a link to it lies in its place.
    val elsewhere = repo.parent.resolve("elsewhere")
    Files.move(repo.resolve("dir"), elsewhere)
    Files.createSymbolicLink(repo.resolve("dir"), elsewhere)
    val turn = thisTurn(repo, snapshot.index)
    assertNull(turn.problem)
    assertEquals(listOf("dir ADDED", "dir/file.txt DELETED"), turn.files.map { "${it.path} ${it.kind}" })
  }

  @Test
  fun `a last line that lost its end is a changed line`() = withRepo { repo, _ ->
    Files.writeString(repo.resolve("loose.txt"), "hello\n")
    val snapshot = snapshots(repo).snapshot("before turn 1")!!
    Files.writeString(repo.resolve("loose.txt"), "hello")
    assertEquals(listOf("loose.txt +1 -1"), thisTurn(repo, snapshot.index).files.map { "${it.path} +${it.added} -${it.removed}" })
  }

  private fun counts(changes: ThreadChanges) = changes.files.map { "${it.path} ${it.kind} +${it.added} -${it.removed}" + if (it.binary) " binary" else "" }

  /** Files beside the repository [repo] that no reading may open: a text, a file that is not text, and a pipe that nobody writes to. */
  private fun outsideFiles(repo: Path): List<Path> {
    val text = Files.writeString(repo.parent.resolve("outside.txt"), "one\ntwo\nthree\n")
    val binary = Files.write(repo.parent.resolve("outside.bin"), byteArrayOf(1, 0, 2))
    val pipe = repo.parent.resolve("outside.pipe")
    check(ProcessBuilder("mkfifo", pipe.toString()).start().waitFor() == 0)
    return listOf(text, binary, pipe)
  }

  private fun <T> soon(block: () -> T): T = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(60), org.junit.jupiter.api.function.ThrowingSupplier { block() })

  @Test
  fun `a new link is one line, the place it names, and what it leads to is not opened`() = withRepo { repo, base ->
    val (text, binary, pipe) = outsideFiles(repo)
    val snapshot = snapshots(repo).snapshot("before turn 1")!!
    Files.createSymbolicLink(repo.resolve("to-text"), text)
    Files.createSymbolicLink(repo.resolve("to-binary"), binary)
    Files.createSymbolicLink(repo.resolve("to-pipe"), pipe)
    Files.createSymbolicLink(repo.resolve("to-inside"), Path.of("other.txt"))
    val expected = listOf("to-binary ADDED +1 -0", "to-inside ADDED +1 -0", "to-pipe ADDED +1 -0", "to-text ADDED +1 -0")
    for (changes in listOf(soon { reader.read(repo.toString(), base) }, soon { thisTurn(repo, snapshot.index) }, soon { reader.readUncommitted(repo.toString()) })) {
      assertNull(changes.problem)
      assertEquals(expected, counts(changes))
      assertEquals(0, changes.uncounted)
    }
  }

  @Test
  fun `a file that became a link in the turn is compared with the place the link names`() = withRepo { repo, _ ->
    val (text) = outsideFiles(repo)
    Files.writeString(repo.resolve("loose.txt"), "a\nb\n")
    val snapshot = snapshots(repo).snapshot("before turn 1")!!
    Files.delete(repo.resolve("loose.txt"))
    Files.createSymbolicLink(repo.resolve("loose.txt"), text)
    val turn = soon { thisTurn(repo, snapshot.index) }
    assertEquals(listOf("loose.txt MODIFIED +1 -2"), counts(turn))
    assertEquals(0, turn.uncounted)
  }

  @Test
  fun `the new side of a diff of a link is the place it names`() = withRepo { repo, _ ->
    val (text, _, pipe) = outsideFiles(repo)
    Files.createSymbolicLink(repo.resolve("to-text"), text)
    Files.createSymbolicLink(repo.resolve("to-pipe"), pipe)
    Files.createSymbolicLink(repo.resolve("to-inside"), Path.of("other.txt"))
    Files.createDirectories(repo.resolve("deep"))
    Files.createSymbolicLink(repo.resolve("deep/up"), Path.of("../other.txt"))
    assertEquals(j3.ui.right.FileText.Text(text.toString()), soon { j3.ui.right.changedText(repo, "to-text") })
    assertEquals(j3.ui.right.FileText.Text(pipe.toString()), soon { j3.ui.right.changedText(repo, "to-pipe") })
    assertEquals(j3.ui.right.FileText.Text("other.txt"), j3.ui.right.changedText(repo, "to-inside"))
    assertEquals(j3.ui.right.FileText.Text("../other.txt"), j3.ui.right.changedText(repo, "deep/up"))
    // A file is its text, as before.
    assertEquals(j3.ui.right.FileText.Text("one\ntwo\nthree\n"), j3.ui.right.changedText(repo, "other.txt"))
    assertNull(j3.ui.right.changedText(repo, "../outside.txt"))
  }

  /** Puts two files into the index of [repo] whose names differ in one byte that is no text, and commits them. No file is written: not every disk takes such a name. */
  private fun commitTwoNamesThatAreNoText(repo: Path): String {
    val blob = git(repo, "rev-parse", "HEAD:README.md")
    fun entry(byte: Int) = "100644 $blob\tbad".toByteArray() + byte.toByte() + ".txt".toByteArray() + 0
    val added = j3.git.runGit(repo.toString(), "update-index", "-z", "--index-info", stdin = entry(0xff) + entry(0xfe), extraEnvironment = mapOf("GIT_CONFIG_GLOBAL" to "/dev/null"))
    assertTrue(added.ok, added.errors)
    git(repo, "commit", "-q", "-m", "two names that are no text")
    return git(repo, "rev-parse", "HEAD")
  }

  @Test
  fun `files with names that are not text are left out and counted`() = withRepo { repo, _ ->
    val base = commitTwoNamesThatAreNoText(repo)
    // A snapshot as a session would have it on a disk that takes such names.
    git(repo, "update-ref", j3.checkpoints.Checkpoints.refOf("t1", 0)!!, base)
    Files.writeString(repo.resolve("other.txt"), "one\ntwo\n")
    for ((scope, changes) in listOf(
      j3.ui.right.ChangeScope.SINCE_START to reader.read(repo.toString(), base), j3.ui.right.ChangeScope.THIS_TURN to thisTurn(repo, 0),
      j3.ui.right.ChangeScope.UNCOMMITTED to reader.readUncommitted(repo.toString()),
    )) {
      assertNull(changes.problem)
      assertEquals(listOf("other.txt MODIFIED +0 -1"), counts(changes), "$scope")
      assertEquals(2, changes.unnamed, "$scope")
      // The lines of the files that are left out are not in the total.
      assertNull(lineTotals(changes))
      val state = j3.ui.right.changesTabState(scope, changes, null)
      assertEquals("2 files with names j3 cannot show are left out.", state.note)
      assertEquals("", state.totals)
    }
  }

  @Test
  fun `a folder that becomes a link while its files are compared leads nowhere - the file behind it is not read`() = withRepo { repo, _ ->
    Files.createDirectories(repo.resolve("dir"))
    Files.writeString(repo.resolve("dir/file.txt"), "not tracked\n")
    val snapshot = snapshots(repo).snapshot("before turn 1")!!
    val elsewhere = repo.parent.resolve("elsewhere")
    val racing = ChangesReader()
    // The folder goes elsewhere with the very same file after it was looked at, and a link to it lies in its place.
    racing.beforeHash = {
      Files.move(repo.resolve("dir"), elsewhere)
      Files.createSymbolicLink(repo.resolve("dir"), elsewhere)
    }
    val turn = soon { racing.readThisTurn(repo.toString(), "t1", snapshot.index) }
    assertNull(turn.problem)
    // Read through the link, the file would be the file of the snapshot and would not be listed.
    assertEquals(listOf("dir/file.txt"), turn.files.map { it.path })
    assertEquals(0, turn.added)
  }

  @Test
  fun `a file that becomes a link while it is compared is not read through the link`() = withRepo { repo, _ ->
    Files.writeString(repo.resolve("loose.txt"), "not tracked\n")
    val snapshot = snapshots(repo).snapshot("before turn 1")!!
    val elsewhere = repo.parent.resolve("elsewhere.txt")
    val racing = ChangesReader()
    racing.beforeHash = {
      Files.move(repo.resolve("loose.txt"), elsewhere)
      Files.createSymbolicLink(repo.resolve("loose.txt"), elsewhere)
    }
    val turn = soon { racing.readThisTurn(repo.toString(), "t1", snapshot.index) }
    assertNull(turn.problem)
    assertEquals(listOf("loose.txt"), turn.files.map { it.path })
  }

  @Test
  fun `a file of the snapshot that cannot be read is a stated problem, not an unchanged file`() = withRepo { repo, _ ->
    val file = repo.resolve("loose.txt")
    Files.writeString(file, "not tracked\n")
    val snapshot = snapshots(repo).snapshot("before turn 1")!!
    Files.writeString(file, "changed\n")
    file.toFile().setReadable(false)
    try {
      assertEquals("j3 could not list this thread's changes: it could not read a file to compare it with the snapshot.", thisTurn(repo, snapshot.index).problem)
    }
    finally {
      file.toFile().setReadable(true)
    }
  }

  @Test
  fun `a file compared in the moment it changed is compared again, also when only the system's own time says so`() = withRepo { repo, _ ->
    val file = repo.resolve("loose.txt")
    val long = java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 60_000)
    Files.writeString(file, "aaaa\n")
    Files.setLastModifiedTime(file, long)
    val snapshot = snapshots(repo).snapshot("before turn 1")!!
    // A disk that keeps the time of a change to the second: two changes in one second have one time.
    val coarse = ChangesReader()
    val tick = java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis())
    coarse.changeTimeOf = { tick }
    repeat(2) { assertEquals(emptyList<FileChange>(), coarse.readThisTurn(repo.toString(), "t1", snapshot.index).files) }
    Files.writeString(file, "bbbb\n")
    Files.setLastModifiedTime(file, long)
    assertEquals(listOf("loose.txt MODIFIED +1 -1"), counts(coarse.readThisTurn(repo.toString(), "t1", snapshot.index)))
  }

  @Test
  fun `the new side of a diff is not read through a folder that is a link, and a read that does not end is given up`() = withRepo { repo, _ ->
    val elsewhere = Files.createDirectories(repo.parent.resolve("elsewhere"))
    Files.writeString(elsewhere.resolve("file.txt"), "outside\n")
    Files.createSymbolicLink(repo.resolve("dir"), elsewhere)
    assertEquals(j3.ui.right.FileText.Missing, j3.ui.right.changedText(repo, "dir/file.txt"))
    assertEquals(j3.ui.right.FileText.TooLarge, j3.ui.right.changedText(repo, "other.txt", maxBytes = 5))
    Files.write(repo.resolve("picture.bin"), byteArrayOf(1, 0, 2))
    assertEquals(j3.ui.right.FileText.Binary, j3.ui.right.changedText(repo, "picture.bin"))
    // A read that hangs, as the open of a pipe does, holds the caller for the limit and no longer.
    val stopped = java.util.concurrent.CountDownLatch(1)
    val failure = org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException::class.java) {
      soon { readInside(repo, "other.txt", timeoutMs = 200) { try { Thread.sleep(600_000) } catch (e: InterruptedException) { stopped.countDown() } } }
    }
    assertEquals("other.txt could not be read in time", failure.message)
    assertTrue(stopped.await(10, java.util.concurrent.TimeUnit.SECONDS))
  }

  @Test
  fun `the id of a file is the id git gives it, and a file that grows while it is read has none`() = withRepo { repo, _ ->
    val file = repo.resolve("other.txt")
    assertEquals(git(repo, "hash-object", "--no-filters", "other.txt"), readInside(repo, "other.txt") { blobId(it, "0".repeat(40)) })
    assertNull(readInside(repo, "other.txt") { channel ->
      val size = channel.size()
      Files.writeString(file, "more\n".repeat(100_000), java.nio.file.StandardOpenOption.APPEND)
      blobId(channel, "0".repeat(40), size)
    })
  }
}
