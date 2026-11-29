package j3.ui.diff

import j3.changes.ChangeKind
import j3.changes.FileChange
import j3.ui.right.ChangeScope
import j3.withTempHome
import j3.worktrees.git
import j3.worktrees.gitRepo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.nio.file.Files

class DiffLoadTest {
  private fun changed(path: String) = FileChange(path, ChangeKind.MODIFIED, 1, 0, binary = false, committed = false)

  @Test
  fun `the diff of a file of another repository is read in that repository, and not in the folder of the thread`() = withTempHome { home ->
    // The folder of the thread is no repository: it holds one.
    val folder = home.toRealPath().resolve("many")
    val backend = gitRepo(folder.resolve("backend"))
    Files.writeString(backend.resolve("README.md"), "hello\nmore\n")
    val head = git(backend, "rev-parse", "HEAD")
    val key = DiffKey("t", folder.toString(), head, changed("backend/README.md"), 0, ChangeScope.UNCOMMITTED, root = backend.toString(), rel = "README.md")
    val read = loadDiff(key, beforeKnown = false, beforeText = null)
    assertNull(read.problem)
    assertEquals("hello\n", read.before)
    assertEquals("hello\nmore\n", read.after)
  }

  @Test
  fun `a file of the thread's own repository is read in the folder of the thread, as it was`() = withTempHome { home ->
    val folder = gitRepo(home.toRealPath().resolve("app"))
    Files.writeString(folder.resolve("README.md"), "hello\nmore\n")
    val key = DiffKey("t", folder.toString(), git(folder, "rev-parse", "HEAD"), changed("README.md"), 0, ChangeScope.SINCE_START)
    assertEquals(folder.toString(), key.root)
    assertEquals("README.md", key.rel)
    val read = loadDiff(key, beforeKnown = false, beforeText = null)
    assertEquals("hello\n" to "hello\nmore\n", read.before to read.after)
  }

  @Test
  fun `a file that left its repository through a link is not shown`() = withTempHome { home ->
    val folder = home.toRealPath().resolve("many")
    val backend = gitRepo(folder.resolve("backend"))
    val head = git(backend, "rev-parse", "HEAD")
    Files.writeString(home.toRealPath().resolve("secret.txt"), "secret\n")
    Files.createSymbolicLink(backend.resolve("out"), home.toRealPath())
    val key = DiffKey("t", folder.toString(), head, changed("backend/out/secret.txt").copy(kind = ChangeKind.ADDED), 0, ChangeScope.UNCOMMITTED, root = backend.toString(), rel = "out/secret.txt")
    val read = loadDiff(key, beforeKnown = false, beforeText = null)
    assertEquals("", read.after)
    assertEquals("secret.txt can no longer be found.", read.problem)
  }
}
