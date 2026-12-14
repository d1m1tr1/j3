package j3.git

import j3.changes.ChangeKind
import j3.changes.FileChange
import j3.changes.ThreadChanges
import j3.withTempHome
import j3.worktrees.gitRepo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

class CommitTest {
  /** The git settings of a test: a file of its own, no settings of the user or the system, and no transport but files. */
  private fun settings(home: Path, identity: Boolean = true): Map<String, String> {
    val config = home.resolve(if (identity) "gitconfig" else "gitconfig-nobody")
    Files.writeString(config, (if (identity) "[user]\n\tname = Test Person\n\temail = t@example.invalid\n" else "[user]\n\tuseConfigOnly = true\n") + "[commit]\n\tgpgsign = false\n")
    return mapOf("GIT_CONFIG_GLOBAL" to config.toString(), "GIT_CONFIG_NOSYSTEM" to "1", "GIT_ALLOW_PROTOCOL" to "file")
  }

  private fun git(dir: Path, vararg args: String, environment: Map<String, String> = emptyMap()): String {
    val command = listOf("git", "-c", "user.name=t", "-c", "user.email=t@example.invalid", "-c", "commit.gpgsign=false") + args
    val builder = ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true)
    builder.environment().putAll(mapOf("GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_CONFIG_NOSYSTEM" to "1", "GIT_ALLOW_PROTOCOL" to "file") + environment)
    val process = builder.start()
    val output = process.inputStream.bufferedReader().readText().trimEnd()
    check(process.waitFor() == 0) { "git ${args.joinToString(" ")} failed: $output" }
    return output
  }

  private fun write(dir: Path, name: String, text: String) {
    val file = dir.resolve(name)
    Files.createDirectories(file.parent)
    Files.writeString(file, text)
  }

  private fun hook(repo: Path, name: String, script: String) {
    val file = repo.resolve(".git/hooks/$name")
    Files.createDirectories(file.parent)
    Files.writeString(file, "#!/bin/sh\n$script\n")
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"))
  }

  private fun status(repo: Path): String = git(repo, "status", "--porcelain=v1")
  private fun head(repo: Path): String = git(repo, "rev-parse", "HEAD")
  private fun committedPaths(repo: Path): List<String> = git(repo, "show", "--name-only", "--format=", "HEAD").lines().filter { it.isNotBlank() }

  private fun tracked(vararg paths: String) = CommitSelection(paths.toList(), emptyList(), null)

  /** A repository with three tracked files, each changed. */
  private fun threeDirty(home: Path): Path {
    val repo = gitRepo(home.resolve("repo"))
    for (name in listOf("a.txt", "b.txt", "c.txt")) write(repo, name, "one\n")
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "-m", "three files")
    for (name in listOf("a.txt", "b.txt", "c.txt")) write(repo, name, "two\n")
    return repo
  }

  @Test
  fun `the files of the list that have something uncommitted are the selection`() {
    fun change(path: String, committed: Boolean, untracked: Boolean = false, kind: ChangeKind = ChangeKind.MODIFIED) = FileChange(path, kind, 1, 0, false, committed, untracked)
    val changes = ThreadChanges(listOf(change("a.kt", false), change("done.kt", true), change("new.kt", false, untracked = true), change("gone.kt", false, kind = ChangeKind.DELETED)), null)
    assertEquals(CommitSelection(listOf("a.kt", "gone.kt"), listOf("new.kt"), null), commitSelection(changes))
    // A list that is cut off is not committed from: the user cannot see what would go in.
    assertEquals(
      CommitSelection(emptyList(), emptyList(), "The list is cut off, so j3 does not commit from it. Commit in a terminal."),
      commitSelection(changes.copy(notListed = 3)),
    )
    // Not read yet, or not readable: nothing is selected.
    assertEquals(CommitSelection(emptyList(), emptyList(), null), commitSelection(null))
    assertEquals(CommitSelection(emptyList(), emptyList(), null), commitSelection(ThreadChanges(emptyList(), "git failed.")))
  }

  @Test
  fun `only a commit of the thread that no remote has is amended`() {
    assertNull(amendRefusal("b".repeat(40), "a".repeat(40), madeHere = true, onRemote = false))
    assertEquals("There is no commit to amend.", amendRefusal(null, null, madeHere = false, onRemote = false))
    assertEquals("The last commit was not made in this thread, so j3 does not amend it.", amendRefusal("a".repeat(40), "a".repeat(40), madeHere = true, onRemote = false))
    assertEquals("The last commit was not made in this thread, so j3 does not amend it.", amendRefusal("b".repeat(40), "a".repeat(40), madeHere = false, onRemote = false))
    assertEquals("The last commit was not made in this thread, so j3 does not amend it.", amendRefusal("b".repeat(40), null, madeHere = true, onRemote = false))
    assertEquals("The last commit is already on a remote, so j3 does not amend it.", amendRefusal("b".repeat(40), "a".repeat(40), madeHere = true, onRemote = true))
  }

  @Test
  fun `a commit that worked has no reason`() = assertNull(commitResult(0, "[main 1234567] words", timedOut = false, stopped = false))

  @Test
  fun `nothing to commit is said so`() {
    val said = "Nothing to commit: the listed files have no uncommitted change any more."
    assertEquals(said, commitResult(1, "On branch main\nnothing to commit, working tree clean", false, false))
    assertEquals(said, commitResult(1, "no changes added to commit (use \"git add\" and/or \"git commit -a\")", false, false))
  }

  @Test
  fun `a git that does not know the user says how to tell it`() {
    val said = "git does not know your name and email. Set user.name and user.email with git config in a terminal, then commit again. j3 does not set them."
    assertEquals(said, commitResult(128, "Author identity unknown\n\n*** Please tell me who you are.\n\nRun\n  git config --global user.email", false, false))
    assertEquals(said, commitResult(128, "fatal: empty ident name (for <x@y>) not allowed", false, false))
    assertEquals(said, commitResult(128, "fatal: no email was given and auto-detection is disabled", false, false))
  }

  @Test
  fun `a commit that could not be signed says where to unlock the key`() {
    val said = "git could not sign the commit. Unlock your signing key in a terminal, then commit again."
    assertEquals(said, commitResult(128, "error: gpg failed to sign the data\nfatal: failed to write commit object", false, false))
    assertEquals(said, commitResult(128, "error: Load key \"/x/id\": incorrect passphrase supplied to decrypt private key?\nfatal: failed to write commit object", false, false))
  }

  @Test
  fun `a locked index says that another git runs`() {
    assertEquals(
      "Another git command is running in this folder. Try again when it ends.",
      commitResult(128, "fatal: Unable to create '/r/.git/index.lock': File exists.\n\nAnother git process seems to be running", false, false),
    )
  }

  @Test
  fun `unmerged files are said so`() {
    assertEquals("Some files have merge conflicts. Resolve them first.", commitResult(128, "error: Committing is not possible because you have unmerged files.", false, false))
  }

  @Test
  fun `a commit that ran out of time or was stopped says so`() {
    assertEquals("The commit did not finish in 10 minutes and was stopped. A hook may be waiting for input.", commitResult(1, "", timedOut = true, stopped = false))
    assertEquals("Stopped. Nothing was committed.", commitResult(1, "anything", timedOut = false, stopped = true))
  }

  @Test
  fun `any other refusal shows the last lines of git or the hook, without secrets`() {
    val output = (1..8).joinToString("\n") { "line $it" } + "\n\nremote: https://someone:token@example.invalid/r.git?key=1 refused\n"
    assertEquals(
      "The commit was refused. git or a hook said:\nline 5\nline 6\nline 7\nline 8\nremote: https://example.invalid/r.git refused",
      commitResult(1, output, false, false),
    )
    assertEquals("The commit was refused. git or a hook said nothing.", commitResult(1, " \n", false, false))
  }

  @Test
  fun `two of three changed files are committed, and the third stays as it is`() = withTempHome { home ->
    val repo = threeDirty(home)
    val result = commitFiles(repo.toString(), tracked("a.txt", "b.txt"), "two files", amend = false, environment = settings(home))
    assertEquals(CommitResult.Done(head(repo).take(7), "main", 2), result)
    assertEquals(listOf("a.txt", "b.txt"), committedPaths(repo))
    assertEquals(" M c.txt", status(repo))
    assertEquals("two files", git(repo, "log", "-1", "--format=%B").trim())
    // The user's own identity, from the settings git has: j3 sets none.
    assertEquals("Test Person <t@example.invalid>", git(repo, "log", "-1", "--format=%an <%ae>"))
  }

  @Test
  fun `a first commit with some files selected leaves a staged file out of it and in the list`() = withTempHome { home ->
    val repo = home.resolve("fresh")
    Files.createDirectories(repo)
    git(repo, "init", "-q", "-b", "main")
    write(repo, "in.txt", "in\n")
    write(repo, "staged.txt", "staged\n")
    write(repo, "loose.txt", "loose\n")
    git(repo, "add", "staged.txt")
    val result = commitFiles(repo.toString(), CommitSelection(emptyList(), listOf("in.txt"), null), "first", amend = false, environment = settings(home))
    assertTrue(result is CommitResult.Done, result.toString())
    assertEquals(listOf("in.txt"), committedPaths(repo))
    assertEquals(listOf("staged.txt"), git(repo, "diff", "--cached", "--name-only").lines())
    val left = j3.changes.ChangesReader().readUncommitted(repo.toString())
    assertEquals(listOf("loose.txt", "staged.txt"), left.files.map { it.path })
    assertEquals(listOf(true, false), left.files.map { it.untracked })
  }

  @Test
  fun `a new file and a deleted file are committed`() = withTempHome { home ->
    val repo = threeDirty(home)
    git(repo, "checkout", "-q", "--", "a.txt", "b.txt", "c.txt")
    write(repo, "src/new.txt", "new\n")
    Files.delete(repo.resolve("b.txt"))
    val result = commitFiles(repo.toString(), CommitSelection(listOf("b.txt"), listOf("src/new.txt"), null), "one in, one out", amend = false, environment = settings(home))
    assertEquals(CommitResult.Done(head(repo).take(7), "main", 2), result)
    assertEquals(listOf("b.txt", "src/new.txt"), committedPaths(repo).sorted())
    assertEquals("", status(repo))
  }

  @Test
  fun `a file made in one turn and edited in the next is committed from the list`() = withTempHome { home ->
    val repo = gitRepo(home.resolve("repo"))
    write(repo, "a.txt", "one\n")
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "-m", "first")
    write(repo, "new.txt", "made in turn one\n")
    val snapshot = j3.checkpoints.Checkpoints("t1", repo).snapshot("before turn 2")!!
    write(repo, "new.txt", "made in turn one\nedited in turn two\n")
    val changes = j3.changes.ChangesReader().readThisTurn(repo.toString(), "t1", snapshot.index)
    val selection = commitSelection(changes)
    assertEquals(CommitSelection(emptyList(), listOf("new.txt"), null), selection)
    val result = commitFiles(repo.toString(), selection, "the new file", amend = false, environment = settings(home))
    assertEquals(CommitResult.Done(head(repo).take(7), "main", 1), result)
    assertEquals(listOf("new.txt"), committedPaths(repo))
  }

  @Test
  fun `what was staged by someone else stays staged and out of the commit`() = withTempHome { home ->
    val repo = threeDirty(home)
    git(repo, "add", "c.txt")
    write(repo, "staged-new.txt", "theirs\n")
    git(repo, "add", "staged-new.txt")
    val result = commitFiles(repo.toString(), tracked("a.txt"), "only a", amend = false, environment = settings(home))
    assertTrue(result is CommitResult.Done)
    assertEquals(listOf("a.txt"), committedPaths(repo))
    assertEquals(listOf(" M b.txt", "M  c.txt", "A  staged-new.txt"), status(repo).lines())
  }

  @Test
  fun `a path that looks like an option or a pattern is one file and nothing else`() = withTempHome { home ->
    val repo = gitRepo(home.resolve("repo"))
    for (name in listOf("a.kt", "b.kt", "keep.txt")) write(repo, name, "one\n")
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "-m", "files")
    for (name in listOf("a.kt", "b.kt", "keep.txt")) write(repo, name, "two\n")
    for (name in listOf("-n", "*.kt", ":(top)x", "--amend")) write(repo, name, "odd\n")
    val result = commitFiles(repo.toString(), CommitSelection(emptyList(), listOf("-n", "*.kt", ":(top)x", "--amend"), null), "odd names", amend = false, environment = settings(home))
    assertEquals(CommitResult.Done(head(repo).take(7), "main", 4), result)
    assertEquals(listOf("*.kt", "--amend", "-n", ":(top)x"), committedPaths(repo).map { it.trim('"') }.sorted())
    // The files a pattern would have matched are as they were.
    assertEquals(listOf(" M a.kt", " M b.kt", " M keep.txt"), status(repo).lines())
    assertEquals("files", git(repo, "log", "-1", "--format=%s", "HEAD~1"))
  }

  @Test
  fun `a commit that a hook refuses leaves the repository as it was, and shows the words of the hook`() = withTempHome { home ->
    val repo = threeDirty(home)
    write(repo, "new.txt", "new\n")
    git(repo, "add", "c.txt")
    hook(repo, "pre-commit", "echo 'lint: a.txt has a long line' >&2\nexit 1")
    val before = status(repo)
    val was = head(repo)
    val result = commitFiles(repo.toString(), CommitSelection(listOf("a.txt"), listOf("new.txt"), null), "refused", amend = false, environment = settings(home))
    assertEquals(CommitResult.Refused("The commit was refused. git or a hook said:\nlint: a.txt has a long line"), result)
    assertEquals(was, head(repo))
    // The new file that j3 added for the commit is out of the index again; what the user staged is still staged.
    assertEquals(before, status(repo))
    assertEquals("new\n", Files.readString(repo.resolve("new.txt")))
    assertEquals("two\n", Files.readString(repo.resolve("a.txt")))
  }

  @Test
  fun `a hook that rewrites a file does not break the commit`() = withTempHome { home ->
    val repo = threeDirty(home)
    hook(repo, "pre-commit", "printf 'formatted\\n' > a.txt\ngit add a.txt")
    val result = commitFiles(repo.toString(), tracked("a.txt"), "formatted", amend = false, environment = settings(home))
    assertTrue(result is CommitResult.Done, result.toString())
    assertEquals(listOf("a.txt"), committedPaths(repo))
    assertEquals("formatted\n", Files.readString(repo.resolve("a.txt")))
    // The other files are neither committed nor staged.
    assertTrue(status(repo).lines().containsAll(listOf(" M b.txt", " M c.txt")), status(repo))
  }

  @Test
  fun `a git that does not know the user commits nothing, and j3 sets no identity`() = withTempHome { home ->
    val repo = threeDirty(home)
    val was = head(repo)
    val result = commitFiles(repo.toString(), tracked("a.txt"), "nobody", amend = false, environment = settings(home, identity = false))
    assertEquals(
      CommitResult.Refused("git does not know your name and email. Set user.name and user.email with git config in a terminal, then commit again. j3 does not set them."),
      result,
    )
    assertEquals(was, head(repo))
    assertEquals(listOf(" M a.txt", " M b.txt", " M c.txt"), status(repo).lines())
  }

  @Test
  fun `a folder that is on no branch is not committed in`() = withTempHome { home ->
    val repo = threeDirty(home)
    git(repo, "checkout", "-q", "--detach")
    val was = head(repo)
    assertEquals(
      CommitResult.Refused("The folder is not on a branch, so j3 does not commit here."),
      commitFiles(repo.toString(), tracked("a.txt"), "detached", amend = false, environment = settings(home)),
    )
    assertEquals(was, head(repo))
  }

  @Test
  fun `a folder with a merge in progress is not committed in`() = withTempHome { home ->
    val repo = gitRepo(home.resolve("repo"))
    write(repo, "a.txt", "base\n")
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "-m", "base")
    git(repo, "checkout", "-q", "-b", "other")
    write(repo, "a.txt", "other\n")
    git(repo, "commit", "-q", "-am", "other")
    git(repo, "checkout", "-q", "main")
    write(repo, "a.txt", "main\n")
    git(repo, "commit", "-q", "-am", "main")
    ProcessBuilder("git", "-c", "user.name=t", "-c", "user.email=t@example.invalid", "merge", "other").directory(repo.toFile()).redirectErrorStream(true).start().also { it.inputStream.readAllBytes() }.waitFor()
    val was = head(repo)
    assertEquals(
      CommitResult.Refused("A merge or rebase is in progress in this folder. Finish it in a terminal first."),
      commitFiles(repo.toString(), tracked("a.txt"), "in a merge", amend = false, environment = settings(home)),
    )
    assertEquals(was, head(repo))
    assertTrue(Files.exists(repo.resolve(".git/MERGE_HEAD")))
  }

  @Test
  fun `a folder that is no repository, an empty message and an empty selection are refused`() = withTempHome { home ->
    val plain = Files.createDirectories(home.resolve("plain"))
    assertEquals(CommitResult.Refused("$plain is not a git repository."), commitFiles(plain.toString(), tracked("a.txt"), "x", amend = false, environment = settings(home)))
    val repo = threeDirty(home)
    assertEquals(CommitResult.Refused("Write a commit message first."), commitFiles(repo.toString(), tracked("a.txt"), " \n", amend = false, environment = settings(home)))
    assertEquals(
      CommitResult.Refused("Nothing to commit: the listed files have no uncommitted change any more."),
      commitFiles(repo.toString(), tracked(), "x", amend = false, environment = settings(home)),
    )
    assertEquals(
      CommitResult.Refused("The list is cut off, so j3 does not commit from it. Commit in a terminal."),
      commitFiles(repo.toString(), CommitSelection(listOf("a.txt"), emptyList(), "The list is cut off, so j3 does not commit from it. Commit in a terminal."), "x", amend = false, environment = settings(home)),
    )
    assertEquals(listOf(" M a.txt", " M b.txt", " M c.txt"), status(repo).lines())
  }

  @Test
  fun `the last commit of the thread is amended, with more files or with the message alone`() = withTempHome { home ->
    val repo = threeDirty(home)
    val base = head(repo)
    val environment = settings(home)
    commitFiles(repo.toString(), tracked("a.txt"), "first words", amend = false, base = base, environment = environment)
    val made = head(repo)
    git(repo, "add", "c.txt")
    // The message alone: what is staged stays staged and out of the commit.
    assertEquals(CommitResult.Done(head(repo).take(7), "main", 0, amended = true).copy(id = "x"), (commitFiles(repo.toString(), tracked(), "better words", amend = true, base = base, environment = environment) as CommitResult.Done).copy(id = "x"))
    assertEquals("better words", git(repo, "log", "-1", "--format=%B").trim())
    assertEquals(listOf("a.txt"), committedPaths(repo))
    assertEquals(base, git(repo, "rev-parse", "HEAD~1"))
    assertTrue(head(repo) != made)
    assertEquals(listOf(" M b.txt", "M  c.txt"), status(repo).lines())
    // With a file more.
    val result = commitFiles(repo.toString(), tracked("b.txt"), "both", amend = true, base = base, environment = environment)
    assertEquals(CommitResult.Done(head(repo).take(7), "main", 1, amended = true), result)
    assertEquals(listOf("a.txt", "b.txt"), committedPaths(repo))
    assertEquals(base, git(repo, "rev-parse", "HEAD~1"))
  }

  @Test
  fun `the commit the thread started from is not amended`() = withTempHome { home ->
    val repo = threeDirty(home)
    val base = head(repo)
    assertEquals(
      CommitResult.Refused("The last commit was not made in this thread, so j3 does not amend it."),
      commitFiles(repo.toString(), tracked("a.txt"), "rewrite", amend = true, base = base, environment = settings(home)),
    )
    // A thread that does not know where it started amends nothing either.
    assertEquals(
      CommitResult.Refused("The last commit was not made in this thread, so j3 does not amend it."),
      commitFiles(repo.toString(), tracked("a.txt"), "rewrite", amend = true, base = null, environment = settings(home)),
    )
    assertEquals(base, head(repo))
    assertEquals(listOf(" M a.txt", " M b.txt", " M c.txt"), status(repo).lines())
  }

  @Test
  fun `a commit that a remote has is not amended`() = withTempHome { home ->
    val repo = threeDirty(home)
    val base = head(repo)
    val environment = settings(home)
    val bare = home.resolve("remote.git")
    git(home, "init", "-q", "--bare", bare.toString())
    git(repo, "remote", "add", "origin", bare.toString())
    commitFiles(repo.toString(), tracked("a.txt"), "pushed", amend = false, base = base, environment = environment)
    git(repo, "push", "-q", "origin", "main")
    val made = head(repo)
    assertEquals(
      CommitResult.Refused("The last commit is already on a remote, so j3 does not amend it."),
      commitFiles(repo.toString(), tracked("b.txt"), "rewrite", amend = true, base = base, environment = environment),
    )
    assertEquals(made, head(repo))
    assertEquals(AmendFacts(made, madeHere = true, onRemote = true, message = "pushed"), readAmendFacts(repo.toString(), base, environment))
  }

  @Test
  fun `the message goes to git as it was typed`() = withTempHome { home ->
    val repo = threeDirty(home)
    val message = "-m is not an option here\n\n# not a comment\n--amend\n  indented"
    assertTrue(commitFiles(repo.toString(), tracked("a.txt"), message, amend = false, environment = settings(home)) is CommitResult.Done)
    assertEquals(message, git(repo, "log", "-1", "--format=%B").trimEnd())
    assertEquals(listOf("a.txt"), committedPaths(repo))
  }

  @Test
  fun `a commit that is stopped while a hook waits commits nothing and leaves the index as it was`() = withTempHome { home ->
    val repo = threeDirty(home)
    write(repo, "new.txt", "new\n")
    hook(repo, "pre-commit", "touch .git/hook-started\nsleep 60")
    val before = status(repo)
    val was = head(repo)
    val commits = Commits { workDir, selection, message, amend, base -> commitFiles(workDir, selection, message, amend, base, settings(home)) }
    val results = java.util.concurrent.CopyOnWriteArrayList<CommitResult?>()
    val runner = Thread { results += commits.start("t", repo.toString(), CommitSelection(listOf("a.txt"), listOf("new.txt"), null), "waits", amend = false, base = null) }
    runner.start()
    val until = System.currentTimeMillis() + 20_000
    while (!Files.exists(repo.resolve(".git/hook-started")) && System.currentTimeMillis() < until) Thread.sleep(20)
    assertEquals(CommitState.Running, commits.stateOf("t"))
    // A second commit of the same thread does not start while one runs.
    assertNull(commits.start("t", repo.toString(), tracked("b.txt"), "second", amend = false, base = null))
    commits.stop("t")
    runner.join(20_000)
    assertEquals(listOf<CommitResult?>(CommitResult.Refused("Stopped. Nothing was committed.")), results.toList())
    assertEquals(CommitState.Failed("Stopped. Nothing was committed."), commits.stateOf("t"))
    assertEquals(was, head(repo))
    assertEquals(before, status(repo))
  }

  @Test
  fun `the commits of the threads say what was done, one per thread at a time`() {
    val commits = Commits { _, selection, _, amend, _ -> if (selection.tracked.isEmpty() && !amend) CommitResult.Refused("Nothing.") else CommitResult.Done("74145a5", "j3/paste-fix", selection.tracked.size, amended = amend) }
    assertEquals(CommitState.Idle, commits.stateOf("t"))
    commits.start("t", "/w", tracked("a", "b"), "m", amend = false, base = null)
    assertEquals(CommitState.Done("Committed 2 files to j3/paste-fix as 74145a5."), commits.stateOf("t"))
    commits.start("t", "/w", tracked("a"), "m", amend = false, base = null)
    assertEquals(CommitState.Done("Committed 1 file to j3/paste-fix as 74145a5."), commits.stateOf("t"))
    commits.start("t", "/w", tracked("a"), "m", amend = true, base = null)
    assertEquals(CommitState.Done("Amended 74145a5."), commits.stateOf("t"))
    commits.start("u", "/w", tracked(), "m", amend = false, base = null)
    assertEquals(CommitState.Failed("Nothing."), commits.stateOf("u"))
    commits.dismiss("u")
    assertEquals(CommitState.Idle, commits.stateOf("u"))
    commits.retain { it == "nobody" }
    assertEquals(emptyMap<String, CommitState>(), commits.states.value)
  }

  @Test
  fun `a commit that throws is a failure with no words of what went wrong inside`() {
    val commits = Commits { _, _, _, _, _ -> throw IllegalStateException("https://someone:secret@example.invalid") }
    assertEquals(CommitResult.Refused("The commit did not finish."), commits.start("t", "/w", tracked("a"), "m", amend = false, base = null))
    assertEquals(CommitState.Failed("The commit did not finish."), commits.stateOf("t"))
  }

  @Test
  fun `a refused commit puts the index back as it was, also for a deletion that someone staged and a file that changed meanwhile`() = withTempHome { home ->
    val repo = threeDirty(home)
    // Someone staged the deletion of b.txt, and a file of that name is there again: git does not track it now.
    git(repo, "rm", "-q", "--cached", "b.txt")
    write(repo, "new.txt", "new\n")
    // The hook changes the new file before it refuses, as a running turn can.
    hook(repo, "pre-commit", "printf 'changed meanwhile\\n' > new.txt\necho 'no' >&2\nexit 1")
    val before = status(repo)
    assertEquals(listOf(" M a.txt", "D  b.txt", " M c.txt", "?? b.txt", "?? new.txt"), before.lines())
    val result = commitFiles(repo.toString(), CommitSelection(listOf("a.txt"), listOf("b.txt", "new.txt"), null), "refused", amend = false, environment = settings(home))
    assertEquals(CommitResult.Refused("The commit was refused. git or a hook said:\nno"), result)
    assertEquals(before, status(repo))
    assertEquals("changed meanwhile\n", Files.readString(repo.resolve("new.txt")))
    assertEquals("two\n", Files.readString(repo.resolve("b.txt")))
  }

  @Test
  fun `a commit that was made is a commit, also when a hook holds the output open after it`() = withTempHome { home ->
    val repo = threeDirty(home)
    val was = head(repo)
    hook(repo, "post-commit", "sleep 3 &")
    val result = commitFiles(repo.toString(), tracked("a.txt"), "made", amend = false, environment = settings(home), outputWaitMs = 500)
    assertEquals(CommitResult.Done(head(repo).take(7), "main", 1), result)
    assertEquals(was, git(repo, "rev-parse", "HEAD~1"))
    assertEquals(listOf(" M b.txt", " M c.txt"), status(repo).lines())
    // What the hook left running ends by itself: nothing of this test reads behind it after that.
    Thread.sleep(4_000)
  }

  @Test
  fun `only a commit that stands where this commit would stand counts as made`() {
    val a = "a".repeat(40)
    val b = "b".repeat(40)
    val c = "c".repeat(40)
    // A new commit stands on the commit the folder was at.
    assertTrue(commitIsOurs(before = a, beforeParents = listOf(c), after = b, afterParents = listOf(a), amend = false))
    // The first commit of a repository stands on nothing.
    assertTrue(commitIsOurs(before = null, beforeParents = emptyList(), after = b, afterParents = emptyList(), amend = false))
    // An amended commit stands where the commit before it stood.
    assertTrue(commitIsOurs(before = a, beforeParents = listOf(c), after = b, afterParents = listOf(c), amend = true))
    // Nothing moved, or the folder went somewhere else: not this commit.
    assertFalse(commitIsOurs(before = a, beforeParents = listOf(c), after = a, afterParents = listOf(c), amend = false))
    assertFalse(commitIsOurs(before = a, beforeParents = listOf(c), after = null, afterParents = emptyList(), amend = false))
    assertFalse(commitIsOurs(before = a, beforeParents = listOf(c), after = b, afterParents = listOf(c), amend = false))
    assertFalse(commitIsOurs(before = a, beforeParents = listOf(c), after = b, afterParents = listOf(a), amend = true))
    assertFalse(commitIsOurs(before = a, beforeParents = listOf(c), after = a, afterParents = listOf(c), amend = true))
  }

  @Test
  fun `what a hook prints that looks like a secret is not shown`() {
    val output = "push hook\nAuthorization: Bearer abc.def.ghi\nAPI_TOKEN=s3cr3t and more\npassword: hunter2\nexport GITHUB_SECRET='x y'\nthe token of the lexer is fine"
    assertEquals(
      "The commit was refused. git or a hook said:\nAuthorization: …\nAPI_TOKEN=…\npassword: …\nexport GITHUB_SECRET=…\nthe token of the lexer is fine",
      commitResult(1, output, false, false),
    )
    // What a tool says about a token of the code is not a secret: only a name at the start of a line, or a name with `=`, has one.
    assertEquals(
      "The commit was refused. git or a hook said:\nlint: Unexpected token: expected ';' after expression\nsrc/secret.kt:3: unused",
      commitResult(1, "lint: Unexpected token: expected ';' after expression\nsrc/secret.kt:3: unused", false, false),
    )
    // A very long line costs no more than a short one: it is cut before it is looked at.
    val long = "x".repeat(2_000_000)
    val began = System.nanoTime()
    val said = commitResult(1, "$long\n$long\nno", false, false)!!
    assertTrue(System.nanoTime() - began < 2_000_000_000L)
    assertTrue(said.endsWith("…\nno") && said.length < 2_000, said.takeLast(40))
  }

  @Test
  fun `a file that could not be taken out of the index again is named`() {
    assertEquals("x", withLeftStaged("x", emptyList()))
    assertEquals(
      "x j3 added new.txt for the commit and could not take it out of the index again. Run git rm --cached on it in a terminal.",
      withLeftStaged("x", listOf("new.txt")),
    )
    assertEquals(
      "x j3 added 3 files for the commit and could not take them out of the index again: a, b, c. Run git rm --cached on them in a terminal.",
      withLeftStaged("x", listOf("a", "b", "c")),
    )
  }

  @Test
  fun `a commit of someone else that lands while git refuses this one is not taken for this one`() = withTempHome { home ->
    val repo = threeDirty(home)
    write(repo, "new.txt", "new\n")
    val was = head(repo)
    // The hook moves the branch on by a commit of its own, as another program can, and then refuses.
    hook(repo, "pre-commit", "c=\$(git commit-tree -m other -p HEAD 'HEAD^{tree}') && git update-ref HEAD \"\$c\"\necho 'no' >&2\nexit 1")
    val result = commitFiles(repo.toString(), CommitSelection(listOf("a.txt"), listOf("new.txt"), null), "mine", amend = false, environment = settings(home))
    assertEquals(CommitResult.Refused("The commit was refused. git or a hook said:\nno"), result)
    assertEquals("other", git(repo, "log", "-1", "--format=%s"))
    assertEquals(was, git(repo, "rev-parse", "HEAD~1"))
    // The file that j3 added for its commit is out of the index again.
    assertEquals(listOf(" M a.txt", " M b.txt", " M c.txt", "?? new.txt"), status(repo).lines())
  }

  @Test
  fun `the id of a commit is read from what git said, when the folder has moved on since`() {
    assertEquals("74145a5", commitIdSaid("[j3/paste-fix 74145a5] fix\n 2 files changed"))
    assertEquals("0a97589", commitIdSaid("hook says hello\n[main (root-commit) 0a97589] first"))
    assertEquals("1a2b3c4d", commitIdSaid("[detached HEAD 1a2b3c4d] x"))
    assertNull(commitIdSaid("nothing here [not an id]"))
  }

  @Test
  fun `a secret is taken out before a long line is cut, and with spaces round its sign`() {
    // The address is cut inside its password when the line is cut first: nothing of the password may show.
    val line = "x".repeat(280) + " https://user:" + "p".repeat(60) + "@example.invalid/r.git refused"
    val said = commitResult(1, line, false, false)!!
    assertFalse("ppp" in said, said.takeLast(80))
    assertEquals(
      "The commit was refused. git or a hook said:\nAPI_TOKEN=…\nAPI_TOKEN=…\npassword: …",
      commitResult(1, "API_TOKEN = abc123\nAPI_TOKEN= abc123\npassword : abc123", false, false),
    )
    // The header with no colon, and a bearer token wherever it stands.
    assertEquals(
      "The commit was refused. git or a hook said:\nAuthorization …\ncurl -H Bearer … sent",
      commitResult(1, "Authorization Bearer abc123\ncurl -H Bearer abc.def-123 sent", false, false),
    )
    // A line of spaces and then words is a line with words.
    assertEquals("The commit was refused. git or a hook said:\n${" ".repeat(299)}w…", commitResult(1, " ".repeat(299) + "words", false, false))
  }

  @Test
  fun `a new file that a commit of someone else took is not taken out of the index after a refusal`() = withTempHome { home ->
    val repo = threeDirty(home)
    write(repo, "new.txt", "new\n")
    // The hook commits what is about to be committed itself, and then refuses: the new file is in the last commit now.
    hook(repo, "pre-commit", "c=\$(git commit-tree -m other -p HEAD \$(git write-tree)) && git update-ref HEAD \"\$c\"\necho 'no' >&2\nexit 1")
    val result = commitFiles(repo.toString(), CommitSelection(emptyList(), listOf("new.txt"), null), "mine", amend = false, environment = settings(home))
    assertTrue(result is CommitResult.Refused, result.toString())
    assertEquals("other", git(repo, "log", "-1", "--format=%s"))
    // Taken out of the index, the file would be staged as deleted.
    assertFalse(status(repo).lines().any { it.endsWith("new.txt") }, status(repo))
  }

  @Test
  fun `an amend that expects one commit leaves a commit that came on top since alone`() = withTempHome { home ->
    val repo = threeDirty(home)
    val base = head(repo)
    val environment = settings(home)
    commitFiles(repo.toString(), tracked("a.txt"), "the thread's own", amend = false, base = base, environment = environment)
    val own = head(repo)
    // Someone else commits on top, after the thread's commit was looked at.
    git(repo, "add", "b.txt")
    git(repo, "commit", "-q", "-m", "another's")
    val theirs = head(repo)
    val result = commitFiles(repo.toString(), tracked(), "rewritten", amend = true, base = base, environment = environment, expectedHead = own)
    assertEquals(CommitResult.Refused(HEAD_MOVED), result)
    assertEquals(theirs, head(repo))
    assertEquals("another's", git(repo, "log", "-1", "--format=%B").trim())
  }

  @Test
  fun `the commit that an amend expects goes with its own request, whatever another thread commits in the same folder`() {
    val seen = java.util.Collections.synchronizedList(ArrayList<Pair<String, String?>>())
    val commits = Commits({ _, _, message, _, _, expected -> seen += message to expected; CommitResult.Done("e", "main", 0, amended = true) }) { _, _, _, _, _ -> seen += "plain" to null; CommitResult.Done("p", "main", 0) }
    commits.start("A", "/work", CommitSelection(emptyList(), emptyList(), null), "of A", amend = true, base = "b", expectedHead = "aaa")
    commits.start("B", "/work", CommitSelection(listOf("x"), emptyList(), null), "of B", amend = false, base = "b")
    commits.start("C", "/work", CommitSelection(emptyList(), emptyList(), null), "of C", amend = true, base = "b", expectedHead = "ccc")
    assertEquals(listOf("of A" to "aaa", "plain" to null, "of C" to "ccc"), seen.toList())
  }

  @Test
  fun `Codex on issue 46 - a new file that became a folder after the list is not committed with what is in it`() = withTempHome { home ->
    val repo = home.resolve("fresh")
    Files.createDirectories(repo)
    git(repo, "init", "-q", "-b", "main")
    write(repo, "keep.txt", "keep\n")
    git(repo, "add", "keep.txt")
    git(repo, "-c", "user.name=t", "-c", "user.email=t@example.invalid", "-c", "commit.gpgsign=false", "commit", "-q", "-m", "first")
    // The list showed `notes` as a new file; it is a folder with files now.
    Files.createDirectories(repo.resolve("notes"))
    write(repo, "notes/secret.txt", "unseen\n")
    val result = commitFiles(repo.toString(), CommitSelection(emptyList(), listOf("notes"), null), "notes", amend = false, environment = settings(home))
    assertTrue(result is CommitResult.Refused, result.toString())
    assertEquals("notes is a folder now, so j3 does not commit it.", (result as CommitResult.Refused).reason)
    assertEquals(listOf("keep.txt"), committedPaths(repo))
    assertEquals("", git(repo, "diff", "--cached", "--name-only"))
  }

  @Test
  fun `Codex on issue 46 - what is taken back after an add that took a folder are the entries the index has`() {
    // `notes` is a folder in the index now: its files are entries, the folder itself is none.
    assertEquals(listOf("a.txt", "notes/secret.txt", "notes/x/y.txt"), stagedAfterAdd(listOf("a.txt", "notes"), listOf("notes/secret.txt", "notes/x/y.txt")))
    assertEquals(listOf("a.txt"), stagedAfterAdd(listOf("a.txt"), emptyList()))
  }

  @Test
  fun `Codex on issue 46 - a tracked file that became a folder with staged files is not committed with them`() = withTempHome { home ->
    val repo = home.resolve("fresh")
    Files.createDirectories(repo)
    git(repo, "init", "-q", "-b", "main")
    write(repo, "keep.txt", "keep\n")
    write(repo, "notes", "a file\n")
    git(repo, "add", "keep.txt", "notes")
    git(repo, "-c", "user.name=t", "-c", "user.email=t@example.invalid", "-c", "commit.gpgsign=false", "commit", "-q", "-m", "first")
    // The list showed `notes` as changed; another program made it a folder and staged a file in it.
    Files.delete(repo.resolve("notes"))
    Files.createDirectories(repo.resolve("notes"))
    write(repo, "notes/secret.txt", "unseen\n")
    git(repo, "add", "-A", "notes")
    val result = commitFiles(repo.toString(), CommitSelection(listOf("notes"), emptyList(), null), "notes", amend = false, environment = settings(home))
    assertTrue(result is CommitResult.Refused, result.toString())
    assertEquals("notes is a folder now, so j3 does not commit it.", (result as CommitResult.Refused).reason)
    assertEquals(listOf("keep.txt", "notes"), committedPaths(repo))
  }
}
