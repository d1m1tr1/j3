package j3.checkpoints

import j3.worktrees.git
import j3.worktrees.gitRepo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * A repository of settings at the home folder: git does not list its untracked files. A temporary repository stands
 * in for the home folder; the real one is never read.
 */
class HomeRepositoryTest {
  /** A repository with a changed tracked file and an untracked one. */
  private fun settingsRepo(home: Path): Path {
    val repo = gitRepo(home.toRealPath().resolve("me"))
    Files.writeString(repo.resolve(".zshrc"), "export A=1\n")
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "-m", "settings")
    Files.writeString(repo.resolve(".zshrc"), "export A=2\n")
    Files.createDirectories(repo.resolve("Music"))
    Files.writeString(repo.resolve("Music/song.txt"), "la\n")
    return repo
  }

  @Test
  fun `the first look counts only the tracked changes of a repository at the home folder`() = checkpointTest { home ->
    val repo = settingsRepo(home)
    assertEquals(1, j3.projects.changedFiles(repo.toString(), repo.toString(), home = repo.toString()))
    assertEquals(2, j3.projects.changedFiles(repo.toString(), repo.toString(), home = home.resolve("other").toString()))
  }

  @Test
  fun `the uncommitted check of a repository at the home folder does not count an untracked file`() = checkpointTest { home ->
    val repo = settingsRepo(home)
    git(repo, "checkout", "-q", "--", ".zshrc")
    assertEquals(false, j3.git.hasUncommitted(repo.toString(), home = repo.toString()))
    assertEquals(true, j3.git.hasUncommitted(repo.toString(), home = home.resolve("other").toString()))
  }

  @Test
  fun `the changes of a repository at the home folder leave its untracked files out`() = checkpointTest { home ->
    val repo = settingsRepo(home)
    val atHome = j3.changes.ChangesReader(userHome = repo.toString()).readUncommitted(repo.toString())
    assertEquals(listOf(".zshrc"), atHome.files.map { it.path })
    val elsewhere = j3.changes.ChangesReader(userHome = home.resolve("other").toString()).readUncommitted(repo.toString())
    assertEquals(listOf(".zshrc", "Music/song.txt"), elsewhere.files.map { it.path }.sorted())
  }

  @Test
  fun `a folder at the home folder has no snapshots, so a restore never removes an untracked file`() = checkpointTest { home ->
    val repo = settingsRepo(home)
    val checkpoints = Checkpoints("0b7f0c7e-home", repo, userHome = repo.toString())
    assertNull(checkpoints.snapshot("before turn 1"))
    assertEquals(emptyList<Checkpoint>(), checkpoints.list())
    assertTrue(Files.exists(repo.resolve("Music/song.txt")))
    // Elsewhere the same folder has them.
    assertTrue(Checkpoints("0b7f0c7e-home", repo, userHome = home.resolve("other").toString()).snapshot("before turn 1") != null)
  }
}
