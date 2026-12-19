package j3.talk

import j3.worktrees.git
import j3.worktrees.gitRepo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class WorkCheckoutTest {
  @Test
  fun canonicalFolderAndInvalidInputs(@TempDir home: Path) {
    val folder = Files.createDirectory(home.resolve("project"))
    val alias = Files.createSymbolicLink(home.resolve("alias"), folder)
    assertEquals(WorkCheckout(folder.toRealPath().toString(), null, null), workCheckout(alias.toString()))
    assertNull(workCheckout("."))
    assertNull(workCheckout(home.resolve("missing").toString()))
    assertNull(workCheckout(Files.createFile(home.resolve("file")).toString()))
    assertNull(workCheckout("/bad\u0000path"))
  }

  @Test
  fun onlyTheRepositoryRootReportsGitFacts(@TempDir home: Path) {
    val repo = gitRepo(home.resolve("repo")).toRealPath()
    val nested = Files.createDirectory(repo.resolve("docs"))
    assertEquals(WorkCheckout(nested.toString(), null, null), workCheckout(nested.toString()))
    val head = git(repo, "rev-parse", "HEAD")
    assertEquals(WorkCheckout(repo.toString(), "main", head), workCheckout(repo.toString()))
    git(repo, "checkout", "--detach", "-q")
    assertEquals(WorkCheckout(repo.toString(), null, head), workCheckout(repo.toString()))
  }

  @Test
  fun linkedCheckoutHasItsOwnBranchAndHead(@TempDir home: Path) {
    val repo = gitRepo(home.resolve("repo")).toRealPath()
    val linked = home.toRealPath().resolve("worker")
    git(repo, "worktree", "add", "-q", "-b", "topic/picker", linked.toString())
    git(linked, "commit", "-q", "--allow-empty", "-m", "worker")
    assertEquals(WorkCheckout(linked.toString(), "topic/picker", git(linked, "rev-parse", "HEAD")), workCheckout(linked.toString()))
    assertEquals(WorkCheckout(repo.toString(), "main", git(repo, "rev-parse", "HEAD")), workCheckout(repo.toString()))
  }
}
