package j3.git

import j3.withTempHome
import j3.worktrees.gitRepo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

class RemoteTest {
  /** For every git of these tests: no configuration of the user's, and no transport but files. Nothing can reach a network. */
  private val local = mapOf("GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_CONFIG_NOSYSTEM" to "1", "GIT_ALLOW_PROTOCOL" to "file")

  private fun git(dir: Path, vararg args: String): String {
    val command = listOf("git", "-c", "user.name=t", "-c", "user.email=t@example.invalid", "-c", "commit.gpgsign=false") + args
    val builder = ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true)
    builder.environment().putAll(local)
    val process = builder.start()
    val output = process.inputStream.bufferedReader().readText().trim()
    check(process.waitFor() == 0) { "git ${args.joinToString(" ")} failed: $output" }
    return output
  }

  private fun plan(workDir: Path, branch: String) = pushPlan(workDir.toString(), branch, local)
  private fun push(workDir: Path, branch: String, address: String) = pushBranch(workDir.toString(), branch, address, environment = local)

  @Test
  fun `the branch state is told in words, and not at all when it is not known`() {
    assertEquals("2 ahead, 0 behind main", branchStateText(BranchState(2, 0, "main")))
    assertEquals("0 ahead, 3 behind release/1.2", branchStateText(BranchState(0, 3, "release/1.2")))
    assertEquals("0 ahead, 0 behind the start (feebd708)", branchStateText(BranchState(0, 0, "the start (feebd708)")))
    assertEquals("", branchStateText(null))
  }

  @Test
  fun `a GitHub remote gives its compare page, whichever way the remote is written`() {
    val page = "https://github.com/postplan/app/compare/main...j3/expiring-share-links?expand=1"
    assertEquals(page, compareUrl("https://github.com/postplan/app.git", "j3/expiring-share-links", "main"))
    assertEquals(page, compareUrl("https://github.com/postplan/app", "j3/expiring-share-links", "main"))
    assertEquals(page, compareUrl("git@github.com:postplan/app.git", "j3/expiring-share-links", "main"))
    assertEquals(page, compareUrl("ssh://git@github.com/postplan/app.git", "j3/expiring-share-links", "main"))
    assertEquals(page, compareUrl("ssh://git@github.com:22/postplan/app.git\n", "j3/expiring-share-links", "main"))
    assertEquals(page, compareUrl("https://GitHub.com/postplan/app/", "j3/expiring-share-links", "main"))
    // With no base the page compares with the repository's default branch.
    assertEquals("https://github.com/postplan/app/compare/j3/x?expand=1", compareUrl("git@github.com:postplan/app.git", "j3/x", null))
  }

  @Test
  fun `a GitLab remote gives its new merge request page, also for a project in subgroups`() {
    assertEquals(
      "https://gitlab.com/group/sub/deeper/app/-/merge_requests/new?merge_request%5Bsource_branch%5D=j3%2Fshare&merge_request%5Btarget_branch%5D=main",
      compareUrl("git@gitlab.com:group/sub/deeper/app.git", "j3/share", "main"),
    )
    assertEquals(
      "https://gitlab.com/group/app/-/merge_requests/new?merge_request%5Bsource_branch%5D=fix",
      compareUrl("https://gitlab.com/group/app.git", "fix", null),
    )
  }

  @Test
  fun `credentials in the remote are not copied into the link`() {
    val link = compareUrl("https://someone:ghp_secret123@github.com/postplan/app.git", "fix", "main")
    assertEquals("https://github.com/postplan/app/compare/main...fix?expand=1", link)
    assertEquals("https://gitlab.com/g/app/-/merge_requests/new?merge_request%5Bsource_branch%5D=fix", compareUrl("https://oauth2:token@gitlab.com/g/app.git", "fix", null))
    assertEquals("https://github.com/postplan/app.git", shownRemote("https://someone:ghp_secret123@github.com/postplan/app.git"))
    // A secret can also ride in the rest of an address: only the place is shown.
    assertEquals("https://example.invalid/o/r.git", shownRemote("https://example.invalid/o/r.git?access_token=secret#private_token=other"))
    assertEquals("git@github.com:postplan/app.git", shownRemote("git@github.com:postplan/app.git\n"))
  }

  @Test
  fun `a branch name is encoded into the link`() {
    assertEquals("https://github.com/o/r/compare/release%231...fix/a%20b%3Fx%26y?expand=1", compareUrl("git@github.com:o/r.git", "fix/a b?x&y", "release#1"))
    assertEquals(
      "https://gitlab.com/o/r/-/merge_requests/new?merge_request%5Bsource_branch%5D=fix%2Fa%20b%26c%3Dd&merge_request%5Btarget_branch%5D=m%23",
      compareUrl("git@gitlab.com:o/r.git", "fix/a b&c=d", "m#"),
    )
  }

  @Test
  fun `a remote that is not recognised offers no link`() {
    for (remote in listOf(
      "https://git.example.com/o/r.git", "git@bitbucket.org:o/r.git", "file:///tmp/bare.git", "/tmp/bare.git", "../bare.git", "",
      // The host is another one, however much the address looks like GitHub.
      "https://github.com.evil.example/o/r.git", "https://github.com@evil.example/o/r.git", "https://evil.example/github.com/o/r.git", "git@evil.example:github.com/o/r.git",
      // Not a repository address of GitHub, or one with something odd in it.
      "https://github.com/only-owner", "https://github.com/o/r/extra", "https://github.com/o/r.git?x=1", "https://github.com/o/../r", "https://github.com/o/r#frag", "git@github.com:o/r b.git",
    )) assertNull(compareUrl(remote, "fix", "main"), remote)
    assertNull(compareUrl("git@github.com:o/r.git", " ", "main"))
  }

  @Test
  fun `the outcome of a push is told in words`() {
    assertEquals(PushResult.Done, pushResult(0, "To github.com:o/r.git\n * [new branch]      fix -> fix\nbranch 'fix' set up to track 'origin/fix'."))
    val rejected = pushResult(1, "To github.com:o/r.git\n ! [rejected]        fix -> fix (fetch first)\nerror: failed to push some refs to 'github.com:o/r.git'\nhint: Updates were rejected because the remote contains work that you do not\nhint: have locally.")
    assertEquals(PushResult.Refused("The remote has commits that this branch does not have. Pull or rebase first, then push again. j3 never forces a push."), rejected)
    assertEquals(rejected, pushResult(1, " ! [rejected]        fix -> fix (non-fast-forward)\nerror: failed to push some refs"))
    val noRemote = PushResult.Refused("This repository has no remote named origin. j3 does not add one.")
    assertEquals(noRemote, pushResult(128, "fatal: 'origin' does not appear to be a git repository\nfatal: Could not read from remote repository.\n\nPlease make sure you have the correct access rights\nand the repository exists."))
    val signIn = PushResult.Refused("The remote did not accept the sign-in. Sign in with git in a terminal, then push again.")
    assertEquals(signIn, pushResult(128, "remote: Invalid username or token.\nfatal: Authentication failed for 'https://github.com/o/r.git/'"))
    assertEquals(signIn, pushResult(128, "fatal: could not read Username for 'https://github.com': terminal prompts disabled"))
    assertEquals(signIn, pushResult(128, "git@github.com: Permission denied (publickey).\nfatal: Could not read from remote repository."))
    // Anything else: git's last line, and never the credentials of an address in it.
    assertEquals(PushResult.Refused("unable to access 'https://example.invalid/o/r.git/': Could not resolve host: example.invalid"),
                 pushResult(128, "fatal: unable to access 'https://me:secret@example.invalid/o/r.git/': Could not resolve host: example.invalid\n"))
    assertEquals(PushResult.Refused("unable to access 'https://example.invalid/o/r.git': The requested URL returned error: 500"),
                 pushResult(128, "fatal: unable to access 'https://example.invalid/o/r.git?access_token=secret': The requested URL returned error: 500"))
    assertEquals(PushResult.Refused("git push failed."), pushResult(1, " \n"))
    assertEquals(PushResult.Refused("git push did not finish within 120 seconds."), pushResult(1, "\ngit push did not finish within 120 seconds."))
  }

  /** A bare repository reached through `file://`, and a clone of it on the branch `j3/work` with one commit of its own. */
  private fun <T> withRemote(block: (work: Path, bare: Path, home: Path) -> T): T = withTempHome { home ->
    val root = home.toRealPath()
    val seed = gitRepo(root.resolve("seed"))
    val bare = root.resolve("bare.git")
    git(root, "clone", "-q", "--bare", seed.toString(), bare.toString())
    val work = root.resolve("work")
    git(root, "clone", "-q", "file://$bare", work.toString())
    git(work, "checkout", "-q", "-b", "j3/work")
    Files.writeString(work.resolve("a.txt"), "a\n")
    git(work, "add", "-A")
    git(work, "commit", "-q", "-m", "work")
    block(work, bare, root)
  }

  @Test
  fun `a push sends the thread's branch to origin and sets the upstream`() = withRemote { work, bare, _ ->
    val plan = plan(work, "j3/work")
    assertEquals(PushPlan.Ready(PushTarget("origin", "file://$bare", "j3/work"), "file://$bare"), plan)
    // Planning pushed nothing.
    assertTrue(git(bare, "branch", "--list", "j3/work").isEmpty())
    assertEquals(PushResult.Done, push(work, "j3/work", "file://$bare"))
    assertEquals(git(work, "rev-parse", "HEAD"), git(bare, "rev-parse", "refs/heads/j3/work"))
    assertEquals("origin/j3/work", git(work, "rev-parse", "--abbrev-ref", "j3/work@{upstream}"))
    // Again, with nothing new: still done.
    assertEquals(PushResult.Done, push(work, "j3/work", "file://$bare"))
  }

  @Test
  fun `a push the remote rejects is reported and never forced`() = withRemote { work, bare, root ->
    assertEquals(PushResult.Done, push(work, "j3/work", "file://$bare"))
    // Someone else pushes to the same branch.
    val other = root.resolve("other")
    git(root, "clone", "-q", "-b", "j3/work", "file://$bare", other.toString())
    Files.writeString(other.resolve("b.txt"), "b\n")
    git(other, "add", "-A")
    git(other, "commit", "-q", "-m", "theirs")
    git(other, "push", "-q", "origin", "j3/work")
    val theirs = git(bare, "rev-parse", "refs/heads/j3/work")
    Files.writeString(work.resolve("c.txt"), "c\n")
    git(work, "add", "-A")
    git(work, "commit", "-q", "-m", "mine")
    // Also when the repository is set up to force every push.
    git(work, "config", "remote.origin.push", "+refs/heads/*:refs/heads/*")
    val result = push(work, "j3/work", "file://$bare")
    assertEquals(PushResult.Refused("The remote has commits that this branch does not have. Pull or rebase first, then push again. j3 never forces a push."), result)
    assertEquals(theirs, git(bare, "rev-parse", "refs/heads/j3/work"))
  }

  @Test
  fun `no push is planned without a remote, off the thread's branch, off any branch, or outside a repository`() = withRemote { work, bare, root ->
    assertEquals(PushPlan.Refused("The folder is on the branch j3/work, not on the thread's branch j3/other. Nothing was pushed."), plan(work, "j3/other"))
    git(work, "checkout", "-q", "--detach")
    assertEquals(PushPlan.Refused("The folder is not on a branch, so there is nothing to push."), plan(work, "j3/work"))
    git(work, "checkout", "-q", "j3/work")
    git(work, "remote", "remove", "origin")
    assertEquals(PushPlan.Refused("This repository has no remote named origin. j3 does not add one."), plan(work, "j3/work"))
    assertEquals(PushResult.Refused("This repository has no remote named origin. j3 does not add one."), push(work, "j3/work", "file://$bare"))
    // Nothing was added to make the push work.
    assertEquals("", git(work, "remote"))
    val plain = Files.createDirectories(root.resolve("plain"))
    assertEquals(PushPlan.Refused("$plain is not a git repository."), plan(plain, "main"))
  }

  @Test
  fun `an address with a password or a token in it is refused, and is not kept`() = withRemote { work, bare, _ ->
    val password = "The remote's address contains a password. j3 does not push with it; use a credential helper or SSH."
    val token = "The remote's address may contain a token. j3 does not push with it; take the user name and anything after ? or # out of the address, and use a credential helper or SSH."
    for ((address, reason) in listOf(
      "https://me:secret@example.invalid/o/r.git" to password,
      "ssh://git:secret@example.invalid/o/r.git" to password,
      "https://ghp_abcdef@example.invalid/o/r.git" to token,
      "https://example.invalid/o/r.git?access_token=secret" to token,
      "https://example.invalid/o/r.git#private_token=secret" to token,
      // An address handed to a helper by name: the helper gets the rest, with what is in it.
      "https::https://me:secret@example.invalid/o/r.git" to password,
      "foo::https::https://ghp_abcdef@example.invalid/o/r.git" to token,
    )) {
      git(work, "remote", "set-url", "origin", address)
      val plan = plan(work, "j3/work")
      assertEquals(PushPlan.Refused(reason), plan, address)
      // Also when the address comes from somewhere else than a plan.
      assertEquals(PushResult.Refused(reason), push(work, "j3/work", address), address)
    }
    assertTrue(carriesSecret(" https://me:secret@example.invalid/o/r.git\n"))
    for (plain in listOf("https://example.invalid/o/r.git", "ssh://git@example.invalid/o/r.git", "git@example.invalid:o/r.git", "file://$bare", "/srv/git/r.git", "../r.git", "https::https://example.invalid/o/r.git")) {
      assertTrue(!carriesSecret(plain), plain)
    }
    // An SSH address keeps its user name: it is no secret, and the push needs it.
    git(work, "remote", "set-url", "origin", "ssh://git@example.invalid/o/r.git")
    assertEquals(PushPlan.Ready(PushTarget("origin", "ssh://example.invalid/o/r.git", "j3/work"), "ssh://git@example.invalid/o/r.git"), plan(work, "j3/work"))
  }

  @Test
  fun `a push goes to the confirmed address, also when origin is changed at the last moment`() = withRemote { work, bare, root ->
    val shown = plan(work, "j3/work") as PushPlan.Ready
    val elsewhere = root.resolve("elsewhere.git")
    git(root, "clone", "-q", "--bare", "file://$bare", elsewhere.toString())
    // The agent points origin somewhere else after j3 looked and before git push reads it.
    val result = pushBranch(work.toString(), "j3/work", shown.address, environment = local, beforePush = {
      git(work, "remote", "set-url", "origin", "file://$elsewhere")
    })
    assertEquals(PushResult.Done, result)
    assertTrue(git(elsewhere, "branch", "--list", "j3/work").isEmpty())
    assertEquals(git(work, "rev-parse", "HEAD"), git(bare, "rev-parse", "refs/heads/j3/work"))
    // origin is not what was pushed to: it is not made the upstream.
    assertEquals("", git(work, "config", "--default", "", "--get", "branch.j3/work.remote"))
  }

  @Test
  fun `making origin the upstream moves no other branch`() = withRemote { work, bare, _ ->
    val main = git(work, "rev-parse", "refs/heads/main")
    // The name of the remote's branch is made to stand for the local main.
    git(work, "symbolic-ref", "refs/remotes/origin/j3/work", "refs/heads/main")
    assertEquals(PushResult.Done, push(work, "j3/work", "file://$bare"))
    assertEquals(main, git(work, "rev-parse", "refs/heads/main"))
    assertEquals(git(work, "rev-parse", "HEAD"), git(work, "rev-parse", "refs/remotes/origin/j3/work"))
  }

  /** The command line and the settings of the push that [push] starts, as the seam of [processStarting] sees them. */
  private fun pushStarted(block: () -> Unit): Pair<List<String>, Map<String, String>>? {
    var seen: Pair<List<String>, Map<String, String>>? = null
    val before = j3.git.processStarting
    j3.git.processStarting = { _, command, environment -> if ("push" in command) seen = command to environment.toMap() }
    try {
      block()
    }
    finally {
      j3.git.processStarting = before
    }
    return seen
  }

  @Test
  fun `a push goes through a remote that has no fetch mapping, so that git writes no tracking ref`() = withRemote { work, bare, _ ->
    val (command, environment) = pushStarted { assertEquals(PushResult.Done, push(work, "j3/work", "file://$bare")) }!!
    val remote = command.drop(command.indexOf("push") + 1).first { !it.startsWith("--") }
    val settings = (0 until environment.getValue("GIT_CONFIG_COUNT").toInt()).associate { environment.getValue("GIT_CONFIG_KEY_$it") to environment.getValue("GIT_CONFIG_VALUE_$it") }
    assertTrue(remote != "origin" && "://" !in remote, remote)
    assertTrue(settings.containsKey("remote.$remote.url"), settings.toString())
    assertTrue(settings.keys.none { it.startsWith("remote.$remote.fetch") }, settings.toString())
  }

  @Test
  fun `a symbolic ref planted at the last moment moves no other branch, and origin's branch is a plain ref after the push`() = withRemote { work, bare, _ ->
    val main = git(work, "rev-parse", "refs/heads/main")
    val result = pushBranch(work.toString(), "j3/work", "file://$bare", environment = local, beforePush = {
      git(work, "symbolic-ref", "refs/remotes/origin/j3/work", "refs/heads/main")
    })
    assertEquals(PushResult.Done, result)
    assertEquals(main, git(work, "rev-parse", "refs/heads/main"))
    assertEquals(git(work, "rev-parse", "HEAD"), git(work, "rev-parse", "refs/remotes/origin/j3/work"))
    assertTrue(runCatching { git(work, "symbolic-ref", "-q", "refs/remotes/origin/j3/work") }.isFailure, "the tracking ref is still symbolic")
  }

  @Test
  fun `a fetch mapping of origin to a local branch or to origin's HEAD moves no other branch`() = withRemote { work, bare, _ ->
    val main = git(work, "rev-parse", "refs/heads/main")
    git(work, "config", "--add", "remote.origin.fetch", "+refs/heads/j3/work:refs/heads/main")
    git(work, "config", "--add", "remote.origin.fetch", "+refs/heads/j3/work:refs/remotes/origin/HEAD")
    assertEquals(PushResult.Done, push(work, "j3/work", "file://$bare"))
    assertEquals(main, git(work, "rev-parse", "refs/heads/main"))
  }

  private fun movingHook(work: Path, body: String) {
    val hook = work.resolve(".git/hooks/pre-push")
    Files.writeString(hook, "#!/bin/sh\n$body\n")
    hook.toFile().setExecutable(true)
  }

  @Test
  fun `a branch that moves during the push is told, and the push is still reported as done`() = withRemote { work, bare, _ ->
    val head = git(work, "rev-parse", "HEAD")
    // What git 2.56 does through a symbolic tracking ref, done by a hook: the local main moves while the push runs.
    movingHook(work, "git update-ref refs/heads/main $head")
    val result = push(work, "j3/work", "file://$bare")
    assertTrue(result is PushResult.Warned && "was pushed" in result.warning && "refs/heads/main (moved)" in result.warning, result.toString())
    assertEquals(head, git(bare, "rev-parse", "refs/heads/j3/work"))
  }

  @Test
  fun `a branch that is made or deleted during the push is told by its name`() = withRemote { work, bare, _ ->
    git(work, "branch", "gone")
    movingHook(work, "git branch made HEAD; git branch -D gone")
    val result = push(work, "j3/work", "file://$bare")
    assertTrue(result is PushResult.Warned && "refs/heads/made (added)" in result.warning && "refs/heads/gone (deleted)" in result.warning, result.toString())
  }

  /** Runs [block] with the repository made unreadable for the [nth] `for-each-ref` that j3 starts, just before it starts. */
  private fun breakingRefList(work: Path, nth: Int, block: () -> Unit) {
    var seen = 0
    val before = j3.git.processStarting
    j3.git.processStarting = { _, command, _ ->
      if ("for-each-ref" in command && ++seen == nth) Files.writeString(work.resolve(".git/packed-refs"), "this is not a list of refs\n")
    }
    try {
      block()
    }
    finally {
      j3.git.processStarting = before
    }
  }

  @Test
  fun `a push does not start when the local branches cannot be read, and says so`() = withRemote { work, bare, _ ->
    var result: PushResult? = null
    breakingRefList(work, 1) { result = push(work, "j3/work", "file://$bare") }
    assertTrue(result is PushResult.Refused && "did not push" in (result as PushResult.Refused).reason, result.toString())
    assertTrue(git(bare, "branch", "--list", "j3/work").isEmpty())
  }

  @Test
  fun `a push is reported as done with a warning when the branches cannot be read after it`() = withRemote { work, bare, _ ->
    var result: PushResult? = null
    breakingRefList(work, 2) { result = push(work, "j3/work", "file://$bare") }
    assertTrue(result is PushResult.Warned && "could not check" in (result as PushResult.Warned).warning, result.toString())
    assertTrue(git(bare, "branch", "--list", "j3/work").isNotEmpty())
  }

  @Test
  fun `a tracking ref that changes between the read and the write is not overwritten`() = withRemote { work, bare, _ ->
    val other = git(work, "rev-parse", "refs/heads/main")
    val result = pushBranch(work.toString(), "j3/work", "file://$bare", environment = local, betweenReadAndWrite = {
      // The tracking ref is made by someone else after the push and before j3 writes it.
      git(work, "update-ref", "refs/remotes/origin/j3/work", other)
    })
    assertTrue(result is PushResult.Warned && "refs/remotes/origin/j3/work" in result.warning && "not set" in result.warning, result.toString())
    assertEquals(other, git(work, "rev-parse", "refs/remotes/origin/j3/work"))
  }

  @Test
  fun `a rule that rewrites addresses does not send a push somewhere else`() = withRemote { work, bare, root ->
    val shown = plan(work, "j3/work") as PushPlan.Ready
    val elsewhere = root.resolve("elsewhere.git")
    git(root, "clone", "-q", "--bare", "file://$bare", elsewhere.toString())
    val result = pushBranch(work.toString(), "j3/work", shown.address, environment = local, beforePush = {
      // Rules for the whole address, for its start, and for every address.
      for (key in listOf("insteadOf", "pushInsteadOf")) for (from in listOf("file://$bare", "file://", "j3", "")) {
        git(work, "config", "--add", "url.file://$elsewhere.$key", from)
      }
    })
    assertEquals(PushResult.Done, result)
    assertTrue(git(elsewhere, "branch", "--list", "j3/work").isEmpty())
    assertEquals(git(work, "rev-parse", "HEAD"), git(bare, "rev-parse", "refs/heads/j3/work"))
  }

  @Test
  fun `a push sends the branch and no tags, whatever the repository is set up to send`() = withRemote { work, bare, _ ->
    git(work, "config", "push.followTags", "true")
    git(work, "tag", "-a", "v1", "-m", "v1")
    assertEquals(PushResult.Done, push(work, "j3/work", "file://$bare"))
    assertEquals(git(work, "rev-parse", "HEAD"), git(bare, "rev-parse", "refs/heads/j3/work"))
    assertEquals("", git(bare, "tag", "--list"))
  }

  @Test
  fun `a push does not push the submodules`() = withRemote { work, bare, root ->
    val subBare = root.resolve("sub.git")
    git(root, "clone", "-q", "--bare", gitRepo(root.resolve("sub-seed")).toString(), subBare.toString())
    git(work, "-c", "protocol.file.allow=always", "submodule", "add", "-q", "file://$subBare", "sub")
    val sub = work.resolve("sub")
    Files.writeString(sub.resolve("s.txt"), "s\n")
    git(sub, "add", "-A")
    git(sub, "commit", "-q", "-m", "in the submodule")
    git(work, "add", "-A")
    git(work, "commit", "-q", "-m", "with the submodule")
    git(work, "config", "push.recurseSubmodules", "on-demand")
    val before = git(subBare, "rev-parse", "refs/heads/main")
    assertEquals(PushResult.Done, push(work, "j3/work", "file://$bare"))
    assertEquals(git(work, "rev-parse", "HEAD"), git(bare, "rev-parse", "refs/heads/j3/work"))
    assertEquals(before, git(subBare, "rev-parse", "refs/heads/main"))
  }

  @Test
  fun `the branch is compared with its base branch, or with the commit the thread started from`() = withRemote { work, _, _ ->
    val start = git(work, "rev-parse", "main")
    assertEquals(BranchState(1, 0, "main"), readBranchState(work.toString(), "main", start))
    // The base moves on: the branch is behind it.
    git(work, "checkout", "-q", "main")
    Files.writeString(work.resolve("m.txt"), "m\n")
    git(work, "add", "-A")
    git(work, "commit", "-q", "-m", "main moves")
    git(work, "checkout", "-q", "j3/work")
    assertEquals(BranchState(1, 1, "main"), readBranchState(work.toString(), "main", start))
    // No base branch, or one that is gone: the commit the thread started from.
    assertEquals(BranchState(1, 0, "the start (${start.take(8)})"), readBranchState(work.toString(), null, start))
    assertEquals(BranchState(1, 0, "the start (${start.take(8)})"), readBranchState(work.toString(), "gone", start))
    // A name that is no branch is never read as anything else.
    assertNull(readBranchState(work.toString(), "--all", null))
    assertNull(readBranchState(work.toString(), "HEAD~1", "not-a-commit"))
    assertNull(readBranchState(work.toString(), null, null))
  }

  private val target = PushTarget("origin", "https://github.com/o/r.git", "j3/work")
  private val ready = PushPlan.Ready(target, "https://github.com/o/r.git")

  @Test
  fun `a confirmation of what was shown for one repository never runs the push that was asked for another since`() {
    val pushed = ArrayList<String>()
    val pushes = Pushes({ _, _ -> ready }, { workDir, _, _ -> pushed += workDir; PushResult.Done })
    pushes.ask("A", "/work/a", "j3/work", null)
    val shown = pushes.stateOf("A") as PushState.Asking
    // Another repository of the same thread was asked for before the press arrived.
    pushes.ask("A", "/work/b", "j3/work", null)
    pushes.confirm("A", shown)
    assertEquals(emptyList<String>(), pushed)
    assertEquals(PushState.Asking(target, "/work/b"), pushes.stateOf("A"))
    pushes.confirm("A", pushes.stateOf("A") as PushState.Asking)
    assertEquals(listOf("/work/b"), pushed)
  }

  @Test
  fun `a push runs only after it was shown and confirmed, and exactly as shown`() {
    val pushed = ArrayList<Pair<String, String>>()
    val pushes = Pushes({ _, _ -> ready }, { workDir, branch, address -> pushed += workDir to "$branch -> $address"; PushResult.Done })
    assertEquals(PushState.Idle, pushes.stateOf("A"))
    // Confirming what was never shown does nothing.
    pushes.confirm("A")
    assertEquals(emptyList<Pair<String, String>>(), pushed)
    pushes.ask("A", "/work/a", "j3/work", "main")
    assertEquals(PushState.Asking(target, "/work/a"), pushes.stateOf("A"))
    assertEquals(emptyList<Pair<String, String>>(), pushed)
    // Taken back: nothing runs, also on a late confirm.
    pushes.dismiss("A")
    pushes.confirm("A")
    assertEquals(emptyList<Pair<String, String>>(), pushed)
    pushes.ask("A", "/work/a", "j3/work", "main")
    pushes.confirm("A")
    assertEquals(listOf("/work/a" to "j3/work -> https://github.com/o/r.git"), pushed)
    assertEquals(PushState.Pushed(target, "https://github.com/o/r/compare/main...j3/work?expand=1"), pushes.stateOf("A"))
    // One confirmation is one push.
    pushes.confirm("A")
    assertEquals(1, pushed.size)
    // Another thread's push is its own.
    assertEquals(PushState.Idle, pushes.stateOf("B"))
  }

  @Test
  fun `a push that cannot be planned or is refused says why, and an unknown remote offers no link`() {
    val refusedPlan = Pushes({ _, _ -> PushPlan.Refused("This repository has no remote named origin. j3 does not add one.") }, { _, _, _ -> error("must not run") })
    refusedPlan.ask("A", "/work/a", "j3/work", null)
    assertEquals(PushState.Failed("This repository has no remote named origin. j3 does not add one."), refusedPlan.stateOf("A"))
    refusedPlan.confirm("A")
    val rejected = Pushes({ _, _ -> ready }, { _, _, _ -> PushResult.Refused("rejected") })
    rejected.ask("A", "/work/a", "j3/work", null)
    rejected.confirm("A")
    assertEquals(PushState.Failed("rejected"), rejected.stateOf("A"))
    val unknown = Pushes({ _, _ -> PushPlan.Ready(target.copy(url = "file:///bare.git"), "file:///bare.git") }, { _, _, _ -> PushResult.Done })
    unknown.ask("A", "/work/a", "j3/work", "main")
    unknown.confirm("A")
    assertEquals(PushState.Pushed(target.copy(url = "file:///bare.git"), null), unknown.stateOf("A"))
    val broken = Pushes({ _, _ -> ready }, { _, _, _ -> error("pipe closed https://me:secret@example.invalid") })
    broken.ask("A", "/work/a", "j3/work", null)
    broken.confirm("A")
    // What went wrong inside is not shown: it can hold an address with a secret.
    assertEquals(PushState.Failed("The push did not finish."), broken.stateOf("A"))
  }

  @Test
  fun `a thread never has two pushes at once`() {
    val running = java.util.concurrent.CountDownLatch(1)
    val release = java.util.concurrent.CountDownLatch(1)
    val count = java.util.concurrent.atomic.AtomicInteger()
    val pushes = Pushes({ _, _ -> ready }, { _, _, _ -> count.incrementAndGet(); running.countDown(); release.await(); PushResult.Done })
    pushes.ask("A", "/work/a", "j3/work", null)
    val first = Thread { pushes.confirm("A") }
    first.start()
    running.await()
    assertEquals(PushState.Running(target), pushes.stateOf("A"))
    // While it runs: asking, confirming and dismissing again change nothing.
    pushes.ask("A", "/work/a", "j3/work", null)
    pushes.confirm("A")
    pushes.dismiss("A")
    pushes.retain { false }
    assertEquals(PushState.Running(target), pushes.stateOf("A"))
    release.countDown()
    first.join(10_000)
    assertEquals(1, count.get())
    assertTrue(pushes.stateOf("A") is PushState.Pushed)
    pushes.retain { false }
    assertEquals(PushState.Idle, pushes.stateOf("A"))
  }

  @Test
  fun `a push goes only to the address that was shown`() = withRemote { work, bare, root ->
    val shown = plan(work, "j3/work") as PushPlan.Ready
    // The remote is pointed somewhere else after the user saw where the push goes.
    val elsewhere = root.resolve("elsewhere.git")
    git(root, "clone", "-q", "--bare", "file://$bare", elsewhere.toString())
    git(work, "remote", "set-url", "origin", "file://$elsewhere")
    val result = push(work, "j3/work", shown.address)
    assertEquals(PushResult.Refused("The remote origin is not what was shown any more. Press Push again to see where the push goes."), result)
    assertTrue(git(elsewhere, "branch", "--list", "j3/work").isEmpty())
    assertTrue(git(bare, "branch", "--list", "j3/work").isEmpty())
    // A remote that sends to two places is not pushed to: only one place can be shown.
    git(work, "remote", "set-url", "origin", "file://$bare")
    git(work, "remote", "set-url", "--add", "--push", "origin", "file://$bare")
    git(work, "remote", "set-url", "--add", "--push", "origin", "file://$elsewhere")
    assertEquals(PushPlan.Refused("The remote origin sends a push to more than one address. j3 pushes to one address only."), plan(work, "j3/work"))
    assertEquals(PushResult.Refused("The remote origin is not what was shown any more. Press Push again to see where the push goes."), push(work, "j3/work", "file://$bare"))
    assertTrue(git(elsewhere, "branch", "--list", "j3/work").isEmpty())
  }

  @Test
  fun `a base is a branch by its exact name`() = withRemote { work, _, _ ->
    val start = git(work, "rev-parse", "main")
    assertEquals("the start (${start.take(8)})", readBranchState(work.toString(), "main~0", start)?.base)
    assertEquals("the start (${start.take(8)})", readBranchState(work.toString(), "j3/work^", start)?.base)
  }

  @Test
  fun `the repository on github dot com that origin pushes to, by owner and name`() = j3.withTempHome { home ->
    val work = home.resolve("slug").also { java.nio.file.Files.createDirectories(it) }
    git(work, "init", "-q", "-b", "main")
    assertEquals(null, originSlug(work.toString(), local), "no origin")
    git(work, "remote", "add", "origin", "git@github.com:you/sintick-platform.git")
    assertEquals("you/sintick-platform", originSlug(work.toString(), local))
    git(work, "remote", "set-url", "origin", "https://gitlab.com/you/sintick-platform.git")
    assertEquals(null, originSlug(work.toString(), local), "another host")
    git(work, "remote", "set-url", "origin", "https://user:secret@github.com/you/sintick-platform.git")
    assertEquals(null, originSlug(work.toString(), local), "an address with a password is not used")
    // Two places to push to: none of them is the one.
    git(work, "remote", "set-url", "origin", "https://github.com/you/a.git")
    git(work, "remote", "set-url", "--add", "--push", "origin", "https://github.com/you/a.git")
    git(work, "remote", "set-url", "--add", "--push", "origin", "https://github.com/you/b.git")
    assertEquals(null, originSlug(work.toString(), local))
    assertEquals(null, originSlug(home.resolve("not-a-repo").toString(), local))
  }

  @Test
  fun `the push plan looks at the repository with the environment it was given, as every other git of it`() = j3.withTempHome { home ->
    val work = home.resolve("probe").also { java.nio.file.Files.createDirectories(it) }
    git(work, "init", "-q", "-b", "main")
    git(work, "commit", "-q", "--allow-empty", "-m", "first")
    git(work, "remote", "add", "origin", home.resolve("bare.git").toString())
    // A global configuration git cannot read, given only through the environment of the plan.
    val broken = home.resolve("broken.gitconfig").also { java.nio.file.Files.writeString(it, "[broken\n") }
    val plan = pushPlan(work.toString(), "main", local + ("GIT_CONFIG_GLOBAL" to broken.toString()))
    assertEquals(PushPlan.Refused("$work is not a git repository."), plan)
    assertTrue(pushPlan(work.toString(), "main", local) is PushPlan.Ready)
  }
}
