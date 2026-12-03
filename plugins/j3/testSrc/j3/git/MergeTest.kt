package j3.git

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

class MergeTest {
  private val branch = "j3/paste-fix"

  /** The git settings of a test: a file of its own, no settings of the user or the system, and no transport but files. */
  private fun settings(home: Path, more: String = ""): Map<String, String> {
    val config = home.resolve("gitconfig-${more.hashCode()}")
    Files.writeString(config, "[user]\n\tname = Test Person\n\temail = t@example.invalid\n[commit]\n\tgpgsign = false\n$more")
    return mapOf("GIT_CONFIG_GLOBAL" to config.toString(), "GIT_CONFIG_NOSYSTEM" to "1", "GIT_ALLOW_PROTOCOL" to "file")
  }

  private fun git(dir: Path, vararg args: String): String {
    val command = listOf("git", "-c", "user.name=t", "-c", "user.email=t@example.invalid", "-c", "commit.gpgsign=false") + args
    val builder = ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true)
    builder.environment().putAll(mapOf("GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_CONFIG_NOSYSTEM" to "1", "GIT_ALLOW_PROTOCOL" to "file"))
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

  private fun commit(dir: Path, name: String, text: String, message: String) {
    write(dir, name, text)
    git(dir, "add", "--", name)
    git(dir, "commit", "-q", "-m", message)
  }

  private fun head(dir: Path): String = git(dir, "rev-parse", "HEAD")
  private fun status(dir: Path): String = git(dir, "status", "--porcelain=v1")

  /** A repository on `main` with a file, and a worktree of it on the thread's branch with an untracked file. */
  private class Two(val main: Path, val tree: Path)

  private fun two(home: Path): Two {
    val main = gitRepo(home.resolve("repo")).toRealPath()
    commit(main, "a.txt", "one\ntwo\nthree\n", "a file")
    val tree = home.toRealPath().resolve("tree")
    git(main, "worktree", "add", "-q", "-b", branch, tree.toString())
    write(tree, "notes.txt", "not tracked\n")
    write(main, "scratch.txt", "not tracked either\n")
    return Two(main, tree)
  }

  private fun facts(t: Two, home: Path, busy: Set<String> = emptySet(), turn: Boolean = false, more: String = "") =
    readMergeFacts(t.tree.toString(), branch, "main", busy, turn, settings(home, more))

  /** Nothing that the thread or the user has was removed: the branch, the worktree and the files git does not track. */
  private fun intact(t: Two) {
    assertTrue(git(t.main, "branch", "--list", branch).contains(branch))
    assertTrue(Files.isDirectory(t.tree.resolve(".git").parent))
    assertEquals("not tracked\n", Files.readString(t.tree.resolve("notes.txt")))
    assertEquals("not tracked either\n", Files.readString(t.main.resolve("scratch.txt")))
  }

  private val ready = MergeFacts(branch, "b".repeat(40), "main", "a".repeat(40), "/p/app", ahead = 30, baseDirty = false, baseBusy = false, threadWorksThere = false, conflicts = emptyList(), uncommittedHere = 0)
  private fun reason(facts: MergeFacts) = (mergePlan(facts) as MergePlan.Refused).reason

  @Test
  fun `the question says what goes where, and what stays`() {
    assertEquals(
      MergePlan.Ready(ready, "Merge j3/paste-fix into main?\n30 commits go into main in /p/app.\nNothing is pushed. The branch j3/paste-fix and its worktree stay."),
      mergePlan(ready),
    )
    assertEquals(
      "Merge j3/paste-fix into main?\n1 commit goes into main in /p/app.\n2 uncommitted files in the thread's folder are not part of the merge.\nNothing is pushed. The branch j3/paste-fix and its worktree stay.",
      (mergePlan(ready.copy(ahead = 1, uncommittedHere = 2)) as MergePlan.Ready).question,
    )
    assertTrue("1 uncommitted file in the thread's folder is not part of the merge." in (mergePlan(ready.copy(uncommittedHere = 1)) as MergePlan.Ready).question)
  }

  @Test
  fun `a base that has every commit of the branch is not merged into`() =
    assertEquals("main already has every commit of j3/paste-fix.", reason(ready.copy(ahead = 0)))

  @Test
  fun `a thread whose turn runs is not merged`() =
    assertEquals("A turn is running in this thread. Merge when it ends.", reason(ready.copy(turnRunsHere = true)))

  @Test
  fun `a base that is checked out nowhere moves forward without a checkout, and is refused when it cannot`() {
    val nowhere = ready.copy(baseFolder = null)
    assertEquals(
      MergePlan.Ready(
        nowhere,
        "Merge j3/paste-fix into main without a checkout?\n30 commits go into main. main is not checked out in any folder: it moves forward to j3/paste-fix, and no file changes.\n" +
        "Nothing is pushed. The branch j3/paste-fix and its worktree stay.",
        withoutCheckout = true,
      ),
      mergePlan(nowhere),
    )
    assertEquals(
      "main is not checked out in any folder, and it has commits that j3/paste-fix does not have, so j3 cannot merge into it. Check it out in the project folder, then merge again.",
      reason(nowhere.copy(behind = 2)),
    )
  }

  @Test
  fun `a base folder where a thread works is not merged into`() =
    assertEquals("A thread is working in /p/app now. Merge when its turn ends.", reason(ready.copy(threadWorksThere = true)))

  @Test
  fun `a base folder in the middle of a merge is not merged into`() =
    assertEquals("A merge or rebase is in progress in /p/app. Finish it in a terminal first.", reason(ready.copy(baseBusy = true)))

  @Test
  fun `a base folder with uncommitted changes is not merged into`() =
    assertEquals("/p/app has uncommitted changes. Commit or put them away there, then merge again. j3 does not touch them.", reason(ready.copy(baseDirty = true)))

  @Test
  fun `a git that cannot check for conflicts means no merge`() =
    assertEquals("j3 could not check for conflicts (git 2.38 or newer is needed), so it did not merge.", reason(ready.copy(conflicts = null)))

  @Test
  fun `conflicts are named, the first two and how many more`() {
    assertEquals(
      "j3/paste-fix and main change the same lines in: a.kt, b.kt (and 3 more). Merge main into the branch and resolve there, then merge again.",
      reason(ready.copy(conflicts = listOf("a.kt", "b.kt", "c.kt", "d.kt", "e.kt"))),
    )
    assertEquals(
      "j3/paste-fix and main change the same lines in: a.kt. Merge main into the branch and resolve there, then merge again.",
      reason(ready.copy(conflicts = listOf("a.kt"))),
    )
  }

  @Test
  fun `the refusals come in their order`() {
    val all = ready.copy(threadWorksThere = true, baseBusy = true, baseDirty = true, conflicts = null)
    assertEquals("A thread is working in /p/app now. Merge when its turn ends.", reason(all))
    assertEquals("A merge or rebase is in progress in /p/app. Finish it in a terminal first.", reason(all.copy(threadWorksThere = false)))
    assertEquals("main already has every commit of j3/paste-fix.", reason(all.copy(ahead = 0)))
  }

  @Test
  fun `what a merge did not do is said in words`() {
    assertEquals("Stopped. Nothing was merged.", mergeRefusal("x", "main", timedOut = false, stopped = true))
    assertEquals("The merge did not finish in 10 minutes and was stopped. A hook may be waiting for input.", mergeRefusal("", "main", timedOut = true, stopped = false))
    assertEquals(
      "Your git is set to fast-forward only, and main has commits the branch does not have. Merge main into the branch first.",
      mergeRefusal("fatal: Not possible to fast-forward, aborting.", "main", false, false),
    )
    assertEquals("The merge was refused. git or a hook said:\nhook: no\nremote https://example.invalid/r.git", mergeRefusal("hook: no\nremote https://u:p@example.invalid/r.git\n", "main", false, false))
    assertEquals("Merged j3/paste-fix into main (608e29d → 9a1b2c3). Nothing was pushed.", mergeDoneText(MergeResult.Done(branch, "main", "608e29d" + "0".repeat(33), "9a1b2c3" + "0".repeat(33))))
  }

  @Test
  fun `the folder of a branch is read from the list of worktrees`() {
    val listing = "worktree /p/app\nHEAD aaa\nbranch refs/heads/develop\n\nworktree /w/one\nHEAD bbb\nbranch refs/heads/main\n\nworktree /w/two\nHEAD ccc\ndetached\n"
    assertEquals("/w/one", folderOfBranch(listing, "main"))
    assertEquals("/p/app", folderOfBranch(listing, "develop"))
    assertNull(folderOfBranch(listing, "mai"))
    assertNull(folderOfBranch(listing, "j3/x"))
  }

  @Test
  fun `a branch that is ahead moves the base forward in the folder of the base`() = withTempHome { home ->
    val t = two(home)
    commit(t.tree, "b.txt", "new\n", "one more")
    commit(t.tree, "c.txt", "new\n", "and another")
    write(t.tree, "a.txt", "one\ntwo\nthree\nuncommitted\n")
    val read = facts(t, home)!!
    assertEquals(listOf(t.main.toString(), 2, 0, false, false, emptyList<String>(), 2), listOf(read.baseFolder, read.ahead, read.behind, read.baseDirty, read.baseBusy, read.conflicts, read.uncommittedHere))
    val plan = mergePlan(read) as MergePlan.Ready
    assertEquals(
      "Merge j3/paste-fix into main?\n2 commits go into main in ${t.main}.\n2 uncommitted files in the thread's folder are not part of the merge.\nNothing is pushed. The branch j3/paste-fix and its worktree stay.",
      plan.question,
    )
    val was = head(t.main)
    val result = mergeBranch(plan, environment = settings(home))
    assertEquals(MergeResult.Done(branch, "main", was, head(t.tree)), result)
    assertEquals(head(t.tree), head(t.main))
    assertEquals("new\n", Files.readString(t.main.resolve("c.txt")))
    // The uncommitted work of the thread stays where it is, and is not in the base.
    assertEquals("one\ntwo\nthree\n", Files.readString(t.main.resolve("a.txt")))
    assertEquals(" M a.txt\n?? notes.txt", status(t.tree))
    intact(t)
  }

  @Test
  fun `two branches that both went on are merged with a merge commit that names the branch`() = withTempHome { home ->
    val t = two(home)
    commit(t.tree, "b.txt", "branch\n", "on the branch")
    commit(t.main, "m.txt", "main\n", "on main")
    val plan = mergePlan(facts(t, home)!!) as MergePlan.Ready
    assertEquals(listOf(1, 1), listOf(plan.facts.ahead, plan.facts.behind))
    val was = head(t.main)
    val result = mergeBranch(plan, environment = settings(home))
    assertEquals(MergeResult.Done(branch, "main", was, head(t.main)), result)
    assertEquals("Merge branch 'j3/paste-fix'", git(t.main, "log", "-1", "--format=%s"))
    assertEquals("$was ${head(t.tree)}", git(t.main, "log", "-1", "--format=%P"))
    assertEquals("Test Person", git(t.main, "log", "-1", "--format=%an"))
    assertEquals("?? scratch.txt", status(t.main))
    intact(t)
  }

  @Test
  fun `a conflict is found before anything is touched, and the base folder stays byte for byte`() = withTempHome { home ->
    val t = two(home)
    commit(t.tree, "a.txt", "one\nBRANCH\nthree\n", "branch changes two")
    commit(t.main, "a.txt", "one\nMAIN\nthree\n", "main changes two")
    val was = head(t.main)
    val before = status(t.main)
    val read = facts(t, home)!!
    assertEquals(listOf("a.txt"), read.conflicts)
    assertEquals(
      MergePlan.Refused("j3/paste-fix and main change the same lines in: a.txt. Merge main into the branch and resolve there, then merge again."),
      mergePlan(read),
    )
    assertEquals(was, head(t.main))
    assertEquals(before, status(t.main))
    assertEquals("one\nMAIN\nthree\n", Files.readString(t.main.resolve("a.txt")))
    assertFalse(Files.exists(t.main.resolve(".git/MERGE_HEAD")))
    intact(t)
  }

  @Test
  fun `a base folder with a changed file, with a merge in progress, or with a thread at work is refused, and nothing changes`() = withTempHome { home ->
    val t = two(home)
    commit(t.tree, "b.txt", "branch\n", "on the branch")
    // A thread works in the folder of the base.
    assertEquals("A thread is working in ${t.main} now. Merge when its turn ends.", (mergePlan(facts(t, home, busy = setOf(t.main.toString()))!!) as MergePlan.Refused).reason)
    assertEquals("A turn is running in this thread. Merge when it ends.", (mergePlan(facts(t, home, turn = true)!!) as MergePlan.Refused).reason)
    // A tracked file is changed there. A file git does not track is not a change.
    assertTrue(mergePlan(facts(t, home)!!) is MergePlan.Ready)
    write(t.main, "a.txt", "changed by hand\n")
    val was = head(t.main)
    assertEquals("${t.main} has uncommitted changes. Commit or put them away there, then merge again. j3 does not touch them.", (mergePlan(facts(t, home)!!) as MergePlan.Refused).reason)
    assertEquals("changed by hand\n", Files.readString(t.main.resolve("a.txt")))
    assertEquals(was, head(t.main))
    // What was ready when the user looked is read again when they confirm.
    git(t.main, "checkout", "-q", "--", "a.txt")
    val plan = mergePlan(facts(t, home)!!) as MergePlan.Ready
    write(t.main, "a.txt", "changed after the question\n")
    assertEquals(
      MergeResult.Refused("${t.main} has uncommitted changes. Commit or put them away there, then merge again. j3 does not touch them."),
      mergeBranch(plan, environment = settings(home)),
    )
    assertEquals("changed after the question\n", Files.readString(t.main.resolve("a.txt")))
    assertEquals(was, head(t.main))
    // A merge in progress there.
    git(t.main, "checkout", "-q", "--", "a.txt")
    Files.writeString(t.main.resolve(".git/MERGE_HEAD"), head(t.tree) + "\n")
    assertEquals("A merge or rebase is in progress in ${t.main}. Finish it in a terminal first.", (mergePlan(facts(t, home)!!) as MergePlan.Refused).reason)
    Files.delete(t.main.resolve(".git/MERGE_HEAD"))
    assertEquals(was, head(t.main))
    intact(t)
  }

  @Test
  fun `a branch or a base that moved after the question is not merged`() = withTempHome { home ->
    val t = two(home)
    commit(t.tree, "b.txt", "branch\n", "on the branch")
    val plan = mergePlan(facts(t, home)!!) as MergePlan.Ready
    commit(t.main, "m.txt", "main\n", "main moved")
    val was = head(t.main)
    val moved = MergeResult.Refused("main or j3/paste-fix moved since you looked. Press Merge into main… again.")
    assertEquals(moved, mergeBranch(plan, environment = settings(home)))
    assertEquals(was, head(t.main))
    val again = mergePlan(facts(t, home)!!) as MergePlan.Ready
    commit(t.tree, "c.txt", "branch\n", "the branch moved")
    assertEquals(moved, mergeBranch(again, environment = settings(home)))
    assertEquals(was, head(t.main))
    assertEquals("?? scratch.txt", status(t.main))
    intact(t)
  }

  @Test
  fun `a merge that a hook refuses leaves no merge in progress, and shows the words of the hook`() = withTempHome { home ->
    val t = two(home)
    commit(t.tree, "b.txt", "branch\n", "on the branch")
    commit(t.main, "m.txt", "main\n", "on main")
    val hook = t.main.resolve(".git/hooks/pre-merge-commit")
    Files.createDirectories(hook.parent)
    Files.writeString(hook, "#!/bin/sh\necho 'policy: no merges on Fridays' >&2\nexit 1\n")
    Files.setPosixFilePermissions(hook, PosixFilePermissions.fromString("rwxr-xr-x"))
    val was = head(t.main)
    val result = mergeBranch(mergePlan(facts(t, home)!!) as MergePlan.Ready, environment = settings(home))
    assertEquals(MergeResult.Refused("The merge was refused. git or a hook said:\npolicy: no merges on Fridays"), result)
    assertEquals(was, head(t.main))
    assertFalse(Files.exists(t.main.resolve(".git/MERGE_HEAD")))
    assertEquals("?? scratch.txt", status(t.main))
    assertFalse(Files.exists(t.main.resolve("b.txt")))
    intact(t)
  }

  @Test
  fun `a git that is set to fast-forward only says what to do when the base went on`() = withTempHome { home ->
    val t = two(home)
    commit(t.tree, "b.txt", "branch\n", "on the branch")
    commit(t.main, "m.txt", "main\n", "on main")
    val only = "[merge]\n\tff = only\n"
    val was = head(t.main)
    val result = mergeBranch(mergePlan(facts(t, home, more = only)!!) as MergePlan.Ready, environment = settings(home, only))
    assertEquals(MergeResult.Refused("Your git is set to fast-forward only, and main has commits the branch does not have. Merge main into the branch first."), result)
    assertEquals(was, head(t.main))
    assertEquals("?? scratch.txt", status(t.main))
    intact(t)
  }

  @Test
  fun `a base that is checked out nowhere moves forward to the branch, and only forward`() = withTempHome { home ->
    val t = two(home)
    commit(t.tree, "b.txt", "branch\n", "on the branch")
    // The project folder goes to another branch: main is in no folder.
    git(t.main, "checkout", "-q", "-b", "elsewhere")
    val was = git(t.main, "rev-parse", "refs/heads/main")
    val read = facts(t, home)!!
    assertNull(read.baseFolder)
    val plan = mergePlan(read) as MergePlan.Ready
    assertTrue(plan.withoutCheckout)
    assertEquals(MergeResult.Done(branch, "main", was, head(t.tree)), mergeBranch(plan, environment = settings(home)))
    assertEquals(head(t.tree), git(t.main, "rev-parse", "refs/heads/main"))
    // The folder that is on another branch is as it was.
    assertEquals(was, head(t.main))
    assertEquals("?? scratch.txt", status(t.main))
    // A main that went on by itself cannot move forward to the branch.
    commit(t.tree, "c.txt", "branch\n", "more on the branch")
    git(t.main, "checkout", "-q", "main")
    commit(t.main, "m.txt", "main\n", "on main")
    git(t.main, "checkout", "-q", "elsewhere")
    assertEquals(
      "main is not checked out in any folder, and it has commits that j3/paste-fix does not have, so j3 cannot merge into it. Check it out in the project folder, then merge again.",
      (mergePlan(facts(t, home)!!) as MergePlan.Refused).reason,
    )
    intact(t)
  }

  @Test
  fun `a question about a base in no folder does not hold once the base is checked out`() = withTempHome { home ->
    val t = two(home)
    commit(t.tree, "b.txt", "branch\n", "on the branch")
    git(t.main, "checkout", "-q", "-b", "elsewhere")
    val plan = mergePlan(facts(t, home)!!) as MergePlan.Ready
    git(t.main, "checkout", "-q", "main")
    val was = head(t.main)
    assertEquals(MergeResult.Refused("Where main is checked out changed since you looked. Press Merge into main… again."), mergeBranch(plan, environment = settings(home)))
    assertEquals(was, head(t.main))
    intact(t)
  }

  @Test
  fun `names that are no plain branch names, and branches that are not there, give no facts`() = withTempHome { home ->
    val t = two(home)
    assertNull(readMergeFacts(t.tree.toString(), "--upload-pack=x", "main", emptySet(), environment = settings(home)))
    assertNull(readMergeFacts(t.tree.toString(), branch, "main~1", emptySet(), environment = settings(home)))
    assertNull(readMergeFacts(t.tree.toString(), branch, "no-such-branch", emptySet(), environment = settings(home)))
    assertNull(readMergeFacts(t.tree.toString(), branch, branch, emptySet(), environment = settings(home)))
    assertNull(readMergeFacts(home.toString(), branch, "main", emptySet(), environment = settings(home)))
  }

  @Test
  fun `a merge takes two acts, and runs only what was shown`() {
    var merged = 0
    val merges = Merges({ _, _, base -> if (base == "main") MergePlan.Ready(ready, "Merge?") else MergePlan.Refused("No.") }, { merged++; MergeResult.Done(branch, "main", "a".repeat(40), "b".repeat(40)) })
    assertNull(merges.confirm("t"))
    merges.ask("t", "/w", branch, "main")
    assertEquals(MergeState.Asking("Merge?", "main", withoutCheckout = false), merges.stateOf("t"))
    merges.dismiss("t")
    assertNull(merges.confirm("t"))
    assertEquals(0, merged)
    merges.ask("t", "/w", branch, "main")
    assertEquals(MergeResult.Done(branch, "main", "a".repeat(40), "b".repeat(40)), merges.confirm("t"))
    assertEquals(MergeState.Done("Merged j3/paste-fix into main (aaaaaaa → bbbbbbb). Nothing was pushed."), merges.stateOf("t"))
    // One confirmation runs one merge.
    assertNull(merges.confirm("t"))
    assertEquals(1, merged)
    merges.ask("u", "/w", branch, "develop")
    assertEquals(MergeState.Failed("No."), merges.stateOf("u"))
    assertNull(merges.confirm("u"))
    merges.retain { it == "t" }
    assertEquals(setOf("t"), merges.states.value.keys)
  }

  @Test
  fun `a merge that throws is a failure with no words of what went wrong inside`() {
    val merges = Merges({ _, _, _ -> MergePlan.Ready(ready, "Merge?") }, { throw IllegalStateException("https://someone:secret@example.invalid") })
    merges.ask("t", "/w", branch, "main")
    assertEquals(MergeResult.Refused("The merge did not finish."), merges.confirm("t"))
    assertEquals(MergeState.Failed("The merge did not finish."), merges.stateOf("t"))
  }

  private fun hook(repo: Path, name: String, script: String) {
    val file = repo.resolve(".git/hooks/$name")
    Files.createDirectories(file.parent)
    Files.writeString(file, "#!/bin/sh\n$script\n")
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"))
  }

  @Test
  fun `a merge of someone else that is open in the folder of the base is not taken back`() = withTempHome { home ->
    val t = two(home)
    commit(t.tree, "b.txt", "branch\n", "on the branch")
    commit(t.main, "m.txt", "main\n", "on main")
    git(t.main, "branch", "other", "HEAD~1")
    git(t.main, "checkout", "-q", "other")
    commit(t.main, "o.txt", "other\n", "on other")
    git(t.main, "checkout", "-q", "main")
    val other = git(t.main, "rev-parse", "refs/heads/other")
    // j3's merge is refused by a hook. Before j3 looks at the folder again, the merge that is open there is a merge
    // of another commit: a person in a terminal took j3's back and started their own.
    hook(t.main, "pre-merge-commit", "exit 1")
    val result = mergeBranch(mergePlan(facts(t, home)!!) as MergePlan.Ready, environment = settings(home), afterMerge = { Files.writeString(t.main.resolve(".git/MERGE_HEAD"), other + "\n") })
    assertTrue(result is MergeResult.Refused, result.toString())
    // Taken back, the merge of the other commit would be gone, with what was resolved in it.
    assertEquals(other, Files.readString(t.main.resolve(".git/MERGE_HEAD")).trim())
    assertEquals("branch\n", Files.readString(t.main.resolve("b.txt")))
    intact(t)
  }

  @Test
  fun `a merge that fails and cannot be taken back says that the folder is left in it`() = withTempHome { home ->
    val t = two(home)
    commit(t.tree, "b.txt", "branch\n", "on the branch")
    commit(t.main, "m.txt", "main\n", "on main")
    // The hook changes a file of the merge before it refuses: git then does not take the merge back by itself.
    hook(t.main, "pre-merge-commit", "echo changed >> b.txt\necho 'no' >&2\nexit 1")
    val result = mergeBranch(mergePlan(facts(t, home)!!) as MergePlan.Ready, environment = settings(home)) as MergeResult.Refused
    val open = Files.exists(t.main.resolve(".git/MERGE_HEAD"))
    assertEquals(open, result.reason.endsWith("The folder ${t.main} is left in the middle of this merge: run git merge --abort there in a terminal."), result.reason)
    assertTrue(result.reason.startsWith("The merge was refused. git or a hook said:\nno"), result.reason)
    intact(t)
  }

  @Test
  fun `a file that git ignores in the folder of the base is not written over by the merge`() = withTempHome { home ->
    val t = two(home)
    commit(t.main, ".gitignore", "build.log\n", "ignore the log")
    git(t.tree, "merge", "-q", "main")
    write(t.tree, "build.log", "from the branch\n")
    git(t.tree, "add", "-f", "--", "build.log")
    git(t.tree, "commit", "-q", "-m", "the log, tracked")
    write(t.main, "build.log", "the user's own log\n")
    val was = head(t.main)
    val result = mergeBranch(mergePlan(facts(t, home)!!) as MergePlan.Ready, environment = settings(home))
    assertTrue(result is MergeResult.Refused, result.toString())
    assertEquals("the user's own log\n", Files.readString(t.main.resolve("build.log")))
    assertEquals(was, head(t.main))
    assertFalse(Files.exists(t.main.resolve(".git/MERGE_HEAD")))
    intact(t)
  }

  @Test
  fun `a base that is checked out in two folders is not merged into`() {
    val listing = "worktree /p/app\nHEAD aaa\nbranch refs/heads/main\n\nworktree /w/forced\nHEAD aaa\nbranch refs/heads/main\n"
    assertEquals(listOf("/p/app", "/w/forced"), foldersOfBranch(listing, "main"))
    assertEquals("main is checked out in more than one folder, so j3 does not merge into it.", reason(ready.copy(baseTwice = true)))
  }

  @Test
  fun `a base branch whose worktree is gone is named in the refusal`() = withTempHome { home ->
    val t = two(home)
    val release = home.toRealPath().resolve("release-tree")
    git(t.main, "worktree", "add", "-q", "-b", "release", release.toString())
    commit(t.tree, "b.txt", "branch\n", "on the branch")
    release.toFile().deleteRecursively()
    val facts = readMergeFacts(t.tree.toString(), branch, "release", emptySet(), false, settings(home))
    assertEquals(
      "release is checked out in $release, which is gone. Run git worktree prune in ${t.main}.",
      (mergePlan(facts!!) as MergePlan.Refused).reason,
    )
    // j3 changes nothing in git: the registration stays.
    assertTrue(git(t.main, "worktree", "list", "--porcelain").contains("worktree $release"))
  }

  @Test
  fun `a base branch whose worktree folder is no checkout any more is named in the refusal`() = withTempHome { home ->
    val t = two(home)
    val release = home.toRealPath().resolve("release-tree")
    git(t.main, "worktree", "add", "-q", "-b", "release", release.toString())
    commit(t.tree, "b.txt", "branch\n", "on the branch")
    // The folder stays, with what is in it, but git cannot use it: its .git file is gone.
    Files.delete(release.resolve(".git"))
    val facts = readMergeFacts(t.tree.toString(), branch, "release", emptySet(), false, settings(home))
    assertEquals(
      "release is checked out in $release, which is gone. Run git worktree prune in ${t.main}.",
      (mergePlan(facts!!) as MergePlan.Refused).reason,
    )
    assertTrue(git(t.main, "worktree", "list", "--porcelain").contains("worktree $release"))
    assertTrue(Files.isDirectory(release))
  }

  @Test
  fun `a second question does not replace the one that is shown`() {
    var asked = 0
    val merges = Merges({ _, _, _ -> asked++; MergePlan.Ready(ready.copy(ahead = asked), "Merge $asked?") }, { plan -> MergeResult.Done(branch, "main", "a".repeat(40), "${plan.facts.ahead}".repeat(40)) })
    merges.ask("t", "/w", branch, "main")
    merges.ask("t", "/w", branch, "main")
    assertEquals(1, asked)
    assertEquals(MergeState.Asking("Merge 1?", "main", withoutCheckout = false), merges.stateOf("t"))
    assertEquals(MergeResult.Done(branch, "main", "a".repeat(40), "1".repeat(40)), merges.confirm("t"))
  }

  @Test
  fun `an open merge of several commits is not j3's, also when the branch is the first of them`() = withTempHome { home ->
    val t = two(home)
    commit(t.tree, "b.txt", "branch\n", "on the branch")
    commit(t.main, "m.txt", "main\n", "on main")
    val other = git(t.main, "rev-parse", "HEAD~1")
    hook(t.main, "pre-merge-commit", "exit 1")
    val heads = head(t.tree) + "\n" + other + "\n"
    val result = mergeBranch(mergePlan(facts(t, home)!!) as MergePlan.Ready, environment = settings(home), afterMerge = { Files.writeString(t.main.resolve(".git/MERGE_HEAD"), heads) })
    assertTrue(result is MergeResult.Refused, result.toString())
    assertEquals(heads, Files.readString(t.main.resolve(".git/MERGE_HEAD")))
    intact(t)
  }

  @Test
  fun `a merge that landed on the base is a merge, also when the folder is switched right after it`() = withTempHome { home ->
    val t = two(home)
    commit(t.tree, "b.txt", "branch\n", "on the branch")
    val was = head(t.main)
    val result = mergeBranch(mergePlan(facts(t, home)!!) as MergePlan.Ready, environment = settings(home), afterMerge = { git(t.main, "checkout", "-q", "-b", "elsewhere") })
    assertEquals(MergeResult.Done(branch, "main", was, head(t.tree)), result)
    assertEquals(head(t.tree), git(t.main, "rev-parse", "refs/heads/main"))
    intact(t)
  }

  @Test
  fun `a merge that landed is not taken back, whatever is open in the folder after it`() = withTempHome { home ->
    val t = two(home)
    commit(t.tree, "b.txt", "branch\n", "on the branch")
    val was = head(t.main)
    // A hook that runs after the merge leaves a file that says a merge of the branch is open.
    val result = mergeBranch(mergePlan(facts(t, home)!!) as MergePlan.Ready, environment = settings(home), afterMerge = { Files.writeString(t.main.resolve(".git/MERGE_HEAD"), head(t.tree) + "\n") })
    assertEquals(MergeResult.Done(branch, "main", was, head(t.tree)), result)
    assertEquals(head(t.tree), git(t.main, "rev-parse", "refs/heads/main"))
    assertEquals("branch\n", Files.readString(t.main.resolve("b.txt")))
    Files.deleteIfExists(t.main.resolve(".git/MERGE_HEAD"))
    intact(t)
  }

  @Test
  fun `a merge that git refused is refused, also when someone else merges the branch right after`() = withTempHome { home ->
    val t = two(home)
    commit(t.tree, "b.txt", "branch\n", "on the branch")
    commit(t.main, "m.txt", "main\n", "on main")
    val only = "[merge]\n\tff = only\n"
    val result = mergeBranch(mergePlan(facts(t, home, more = only)!!) as MergePlan.Ready, environment = settings(home, only), afterMerge = { git(t.main, "merge", "-q", "--no-edit", branch) })
    assertEquals(MergeResult.Refused("Your git is set to fast-forward only, and main has commits the branch does not have. Merge main into the branch first."), result)
    // The merge of the other is as they made it.
    assertEquals("Merge branch 'j3/paste-fix'", git(t.main, "log", "-1", "--format=%s"))
    intact(t)
  }

  private val wanted = "b".repeat(40)
  private val before = "a".repeat(40)

  /** A merge of j3 that git left open in the folder of the base, with everything read. */
  private val open = AfterMerge(gitStarted = true, operationOpen = Known.YES, mergeHeads = listOf(wanted), baseNow = before, baseBefore = before, wanted = wanted, landed = Known.NO, folder = "/p/app")
  private val look = Cleanup.Uncertain("/p/app")

  @Test
  fun `an unknown operation state skips the abort and asks to look`() =
    assertEquals(look, cleanupOf(open.copy(operationOpen = Known.UNKNOWN)))

  @Test
  fun `a changed base skips the abort`() =
    assertEquals(look, cleanupOf(open.copy(baseNow = "c".repeat(40))))

  @Test
  fun `an unreadable base skips the abort`() =
    assertEquals(look, cleanupOf(open.copy(baseNow = null, landed = Known.UNKNOWN)))

  @Test
  fun `one matching head with the base unchanged permits the abort`() =
    assertEquals(Cleanup.Abort, cleanupOf(open))

  @Test
  fun `a different head never permits the abort`() =
    assertEquals(look, cleanupOf(open.copy(mergeHeads = listOf("c".repeat(40)))))

  @Test
  fun `several heads never permit the abort`() =
    assertEquals(look, cleanupOf(open.copy(mergeHeads = listOf(wanted, "c".repeat(40)))))

  @Test
  fun `a merge that was open before the command of j3 is never aborted, also when its head matches`() =
    assertEquals(look, cleanupOf(open.copy(gitStarted = false)))

  @Test
  fun `an unreadable head after an abort stays uncertain`() {
    assertEquals(look, afterAbort(open.copy(mergeHeads = null), abortFailed = true))
    assertEquals(look, afterAbort(open.copy(operationOpen = Known.UNKNOWN), abortFailed = false))
  }

  @Test
  fun `a merge that is open after an abort that git made is not known to be the merge of j3`() {
    // The abort went through, and a merge of the same commit is open: someone opened it after the abort.
    assertEquals(look, afterAbort(open, abortFailed = false))
    // The abort of j3 failed, and everything still says that the merge is the merge of j3: the advice is given.
    assertEquals(Cleanup.Abort, afterAbort(open, abortFailed = true))
    assertEquals(Cleanup.Nothing, afterAbort(open.copy(operationOpen = Known.NO, mergeHeads = emptyList()), abortFailed = false))
  }

  @Test
  fun `output of git that nobody heard does not say that git started the merge`() {
    assertFalse(gitStartedMerge(null))
  }

  @Test
  fun `only the exit code 1 of the ancestry check says that the base lacks the branch`() {
    assertEquals(Known.YES, ancestryAnswer(ok = true, exit = 0))
    assertEquals(Known.NO, ancestryAnswer(ok = false, exit = 1))
    // Killed before it said anything, or not heard to its end.
    assertEquals(Known.UNKNOWN, ancestryAnswer(ok = false, exit = 137))
    assertEquals(Known.UNKNOWN, ancestryAnswer(ok = false, exit = 128))
    assertEquals(Known.UNKNOWN, ancestryAnswer(ok = false, exit = null))
  }

  @Test
  fun `a command of git says how it ended`() = withTempHome { home ->
    val t = two(home)
    commit(t.tree, "b.txt", "branch\n", "on the branch")
    assertEquals(1, showGit(t.main.toString(), "merge-base", "--is-ancestor", head(t.tree), head(t.main), extraEnvironment = settings(home)).exit)
    assertEquals(0, showGit(t.main.toString(), "merge-base", "--is-ancestor", head(t.main), head(t.tree), extraEnvironment = settings(home)).exit)
  }

  @Test
  fun `a stop before git answered does not take back a merge of the same commit that someone opened`() = withTempHome { home ->
    val t = two(home)
    commit(t.tree, "b.txt", "branch\n", "on the branch")
    commit(t.main, "m.txt", "main\n", "on main")
    val plan = mergePlan(facts(t, home)!!) as MergePlan.Ready
    val result = mergeBranch(plan, environment = settings(home), beforeGit = {
      git(t.main, "merge", "--no-commit", "--no-ff", head(t.tree))
      // Stop is pressed before j3 hears what git says.
      Thread.currentThread().interrupt()
    }) as MergeResult.Refused
    Thread.interrupted()
    assertEquals(head(t.tree), Files.readString(t.main.resolve(".git/MERGE_HEAD")).trim())
    assertFalse("--abort" in result.reason, result.reason)
    intact(t)
  }

  @Test
  fun `nothing open and nothing landed needs nothing`() =
    assertEquals(Cleanup.Nothing, cleanupOf(open.copy(operationOpen = Known.NO, mergeHeads = emptyList())))

  @Test
  fun `uncertain never carries an abort instruction`() {
    assertEquals("j3 could not tell how the merge into main ended. Look at /p/app before doing anything else: git status there shows it.", uncertainText("main", "/p/app"))
    assertEquals(
      "The merge was refused. git or a hook said nothing. j3 could not tell what is open in /p/app. Look at it before doing anything else: git status there shows it.",
      uncertainText("main", "/p/app", "The merge was refused. git or a hook said nothing."),
    )
    for (text in listOf(uncertainText("main", "/p/app"), uncertainText("main", "/p/app", "Stopped. Nothing was merged."))) assertFalse("--abort" in text, text)
  }

  @Test
  fun `a failed ancestry read never says that nothing was merged`() {
    val unknown = open.copy(operationOpen = Known.NO, mergeHeads = emptyList(), baseNow = "c".repeat(40), landed = Known.UNKNOWN)
    assertEquals(look, cleanupOf(unknown))
    val said = mergeEndText(cleanupOf(unknown), unknown, "main", "Stopped. Nothing was merged.")
    assertEquals("j3 could not tell how the merge into main ended. Look at /p/app before doing anything else: git status there shows it.", said)
  }

  @Test
  fun `a merge that landed is landed after a stop, whatever else could not be read`() {
    val to = "c".repeat(40)
    assertEquals(Cleanup.Landed(to), cleanupOf(open.copy(operationOpen = Known.UNKNOWN, mergeHeads = null, baseNow = to, landed = Known.YES)))
    assertEquals(Cleanup.Landed(to), cleanupOf(open.copy(gitStarted = false, baseNow = to, landed = Known.YES)))
  }

  @Test
  fun `the advice to abort is given only for a merge of j3 that its own abort left open`() {
    assertEquals(
      "The merge was refused. The folder /p/app is left in the middle of this merge: run git merge --abort there in a terminal.",
      mergeEndText(Cleanup.Abort, open, "main", "The merge was refused."),
    )
    assertEquals("The merge was refused.", mergeEndText(Cleanup.Nothing, open.copy(operationOpen = Known.NO, mergeHeads = emptyList()), "main", "The merge was refused."))
    val foreign = open.copy(gitStarted = false)
    assertFalse("--abort" in mergeEndText(cleanupOf(foreign), foreign, "main", "The merge was refused."))
  }

  @Test
  fun `only the words of git about a merge that it left open say that git started it`() {
    assertFalse(gitStartedMerge("fatal: You have not concluded your merge (MERGE_HEAD exists).\nPlease, commit your changes before you merge."))
    assertFalse(gitStartedMerge("error: Merging is not possible because you have unmerged files."))
    assertFalse(gitStartedMerge("fatal: You have not concluded your cherry-pick (CHERRY_PICK_HEAD exists)."))
    // A refusal that opened nothing: a merge that is open afterwards was opened by someone else.
    assertFalse(gitStartedMerge("fatal: Not possible to fast-forward, aborting."))
    assertFalse(gitStartedMerge(""))
    assertTrue(gitStartedMerge("no\nNot committing merge; use 'git commit' to complete the merge."))
    assertTrue(gitStartedMerge("CONFLICT (content): Merge conflict in a.txt\nAutomatic merge failed; fix conflicts and then commit the result."))
    // The words of a hook are not the words of git about its merge when they say that one was open before.
    assertFalse(gitStartedMerge("fatal: You have not concluded your merge (MERGE_HEAD exists).\nNot committing merge; use 'git commit' to complete the merge."))
  }

  @Test
  fun `git said no only when it ended by itself with a failure, and not when a signal ended it`() {
    assertTrue(gitSaidNo(1))
    assertTrue(gitSaidNo(128))
    assertFalse(gitSaidNo(0))
    // 128 and the number of the signal: git was killed, and may have merged before.
    assertFalse(gitSaidNo(143))
    assertFalse(gitSaidNo(137))
    // Nobody heard how it ended.
    assertFalse(gitSaidNo(null))
  }

  @Test
  fun `a merge that git refused without opening one is not taken back when someone opens the same merge right after`() = withTempHome { home ->
    val t = two(home)
    commit(t.tree, "b.txt", "branch\n", "on the branch")
    commit(t.main, "m.txt", "main\n", "on main")
    val only = "[merge]\n\tff = only\n"
    val result = mergeBranch(mergePlan(facts(t, home, more = only)!!) as MergePlan.Ready, environment = settings(home, only), afterMerge = { git(t.main, "merge", "--no-commit", "--no-ff", head(t.tree)) }) as MergeResult.Refused
    assertEquals(head(t.tree), Files.readString(t.main.resolve(".git/MERGE_HEAD")).trim())
    assertFalse("--abort" in result.reason, result.reason)
    intact(t)
  }

  @Test
  fun `a merge of the same commit that someone opened before the merge of j3 is still open afterwards`() = withTempHome { home ->
    val t = two(home)
    commit(t.tree, "b.txt", "branch\n", "on the branch")
    commit(t.main, "m.txt", "main\n", "on main")
    val plan = mergePlan(facts(t, home)!!) as MergePlan.Ready
    // A person in a terminal opens a merge of the same commit after j3 looked and before git runs for j3.
    val result = mergeBranch(plan, environment = settings(home), beforeGit = { git(t.main, "merge", "--no-commit", "--no-ff", head(t.tree)) }) as MergeResult.Refused
    assertEquals(head(t.tree), Files.readString(t.main.resolve(".git/MERGE_HEAD")).trim())
    assertEquals("branch\n", Files.readString(t.main.resolve("b.txt")))
    assertFalse("--abort" in result.reason, result.reason)
    assertTrue(result.reason.endsWith("j3 could not tell what is open in ${t.main}. Look at it before doing anything else: git status there shows it."), result.reason)
    intact(t)
  }

  @Test
  fun `an open merge whose head cannot be read is mentioned, and not taken back`() = withTempHome { home ->
    val t = two(home)
    commit(t.tree, "b.txt", "branch\n", "on the branch")
    commit(t.main, "m.txt", "main\n", "on main")
    hook(t.main, "pre-merge-commit", "echo changed >> b.txt\nexit 1")
    val mark = t.main.resolve(".git/MERGE_HEAD")
    val result = mergeBranch(mergePlan(facts(t, home)!!) as MergePlan.Ready, environment = settings(home), afterMerge = {
      Files.deleteIfExists(mark)
      Files.createDirectory(mark)
    }) as MergeResult.Refused
    assertTrue(Files.isDirectory(mark))
    assertFalse("--abort" in result.reason, result.reason)
    assertTrue(result.reason.endsWith("Look at it before doing anything else: git status there shows it."), result.reason)
    Files.delete(mark)
    intact(t)
  }

  @Test
  fun `a merge that landed is not called refused when the base cannot be read afterwards`() = withTempHome { home ->
    val t = two(home)
    commit(t.tree, "b.txt", "branch\n", "on the branch")
    val ref = t.main.resolve(".git/refs/heads/main")
    val result = mergeBranch(mergePlan(facts(t, home)!!) as MergePlan.Ready, environment = settings(home), afterMerge = {
      check(Files.readString(ref).trim() == head(t.tree))
      Files.writeString(ref, "not a commit\n")
    }) as MergeResult.Refused
    assertEquals("j3 could not tell how the merge into main ended. Look at ${t.main} before doing anything else: git status there shows it.", result.reason)
    Files.writeString(ref, head(t.tree) + "\n")
    intact(t)
  }
}
