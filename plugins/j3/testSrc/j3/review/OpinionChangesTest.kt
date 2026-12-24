package j3.review

import j3.threads.ThreadState
import j3.threads.J3Thread
import j3.ui.right.ChangeScope
import j3.withTempHome
import j3.worktrees.git
import j3.worktrees.gitRepo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** Which files a second opinion is about, by the scope that the agent names (#92). */
class OpinionChangesTest {
  private fun thread(folder: Path, base: String? = null, branch: String? = null, baseBranch: String? = null) =
    J3Thread("t", "Totals", folder.toString(), "claude", null, ThreadState.IDLE, null, 0, 0, baseCommit = base, branch = branch, baseBranch = baseBranch)

  private fun Path.write(name: String) = Files.writeString(resolve(name), "x\n")

  private fun OpinionChanges.said() = listOf(files, base, words, problem)

  @Test
  fun `uncommitted, the branch and the time since the start count their own files`() = withTempHome { home ->
    val repo = gitRepo(home.toRealPath().resolve("shop"))
    val main = git(repo, "symbolic-ref", "--short", "HEAD").trim()
    git(repo, "checkout", "-q", "-b", "work")
    repo.write("branch.txt"); git(repo, "add", "-A"); git(repo, "commit", "-q", "-m", "on the branch")
    val start = git(repo, "rev-parse", "HEAD").trim()
    repo.write("since.txt"); git(repo, "add", "-A"); git(repo, "commit", "-q", "-m", "since the start")
    repo.write("open.txt")
    val thread = thread(repo, base = start, branch = "work", baseBranch = main)
    assertEquals(listOf(1, null, "Uncommitted", null), opinionChanges(thread, ChangeScope.UNCOMMITTED).said())
    assertEquals(listOf(2, null, "Since start", null), opinionChanges(thread, ChangeScope.SINCE_START).said())
    assertEquals(listOf(3, main, "Branch vs $main", null), opinionChanges(thread, ChangeScope.BRANCH).said())
    // Without the branch or the commit to compare with, the agent is told to take another scope.
    val bare = thread(repo)
    assertTrue("no branch to compare with" in opinionChanges(bare, ChangeScope.BRANCH).problem!!)
    assertTrue("no commit that it started from" in opinionChanges(bare, ChangeScope.SINCE_START).problem!!)
    git(repo, "add", "-A"); git(repo, "commit", "-q", "-m", "all")
    assertEquals(0, opinionChanges(thread, ChangeScope.UNCOMMITTED).files)
  }

  @Test
  fun `a folder of several repositories counts what is uncommitted in all of them, and one that is no repository says so`() = withTempHome { home ->
    val place = Files.createDirectories(home.toRealPath().resolve("place"))
    val one = gitRepo(place.resolve("one"))
    val two = gitRepo(place.resolve("two"))
    one.write("a.txt")
    two.write("b.txt"); two.write("c.txt")
    val repos = j3.repos.scanProject(place.toString()).repos
    assertEquals(2, repos.size)
    assertEquals(listOf(3, null, "Uncommitted", null), opinionChanges(thread(place), ChangeScope.UNCOMMITTED, repos).said())
    val said = opinionChanges(thread(place), ChangeScope.UNCOMMITTED).problem!!
    assertTrue("cannot list the changes" in said && place.toString() !in said, said)
  }
}
