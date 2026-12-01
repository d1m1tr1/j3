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

  @Test
  fun `a repository that became a link out of the folder of the thread is not read, on either side`() = withTempHome { home ->
    val folder = home.toRealPath().resolve("many")
    Files.createDirectories(folder)
    // Outside the folder of the thread: a repository with the same file.
    val outside = gitRepo(home.toRealPath().resolve("outside"))
    Files.writeString(outside.resolve("README.md"), "secret now\n")
    val head = git(outside, "rev-parse", "HEAD")
    Files.createSymbolicLink(folder.resolve("backend"), outside)
    val root = folder.resolve("backend").toString()
    val key = DiffKey("t", folder.toString(), head, changed("backend/README.md"), 0, ChangeScope.UNCOMMITTED, root = root, rel = "README.md")
    val read = loadDiff(key, beforeKnown = false, beforeText = null)
    assertEquals("" to "", read.before to read.after)
    assertEquals("backend/README.md is not inside the thread's folder, so it is not shown.", read.problem)
    // Also a repository that is not below the folder at all.
    val away = loadDiff(key.copy(root = outside.toString()), beforeKnown = false, beforeText = null)
    assertEquals("backend/README.md is not inside the thread's folder, so it is not shown.", away.problem)
  }

  @Test
  fun `the file as it was is kept for one file of one repository, and for no other of the same path`() {
    val inParent = DiffKey("t", "/p/app", "c1", changed("lib/a"), 0, ChangeScope.UNCOMMITTED)
    val inNested = DiffKey("t", "/p/app", "c1", changed("lib/a"), 0, ChangeScope.UNCOMMITTED, root = "/p/app/lib", rel = "a")
    org.junit.jupiter.api.Assertions.assertNotEquals(beforePlace(inParent), beforePlace(inNested))
    assertEquals(beforePlace(inParent), beforePlace(inParent.copy(reads = 9)))
  }

  private fun png(width: Int): ByteArray {
    val image = java.awt.image.BufferedImage(width, 4, java.awt.image.BufferedImage.TYPE_INT_RGB)
    val out = java.io.ByteArrayOutputStream()
    javax.imageio.ImageIO.write(image, "png", out)
    return out.toByteArray()
  }

  @Test
  fun `M3 - a changed picture is read as two pictures, Before and After`() = withTempHome { home ->
    val folder = gitRepo(home.toRealPath().resolve("app"))
    val before = png(8)
    Files.write(folder.resolve("shot.png"), before)
    git(folder, "add", "shot.png")
    git(folder, "commit", "-q", "-m", "shot")
    val head = git(folder, "rev-parse", "HEAD")
    val after = png(16)
    Files.write(folder.resolve("shot.png"), after)
    val change = FileChange("shot.png", ChangeKind.MODIFIED, 0, 0, binary = true, committed = false)
    val read = loadDiff(DiffKey("t", folder.toString(), head, change, 0, ChangeScope.SINCE_START), beforeKnown = false, beforeText = null)
    assertNull(read.problem)
    assertEquals(before.toList(), read.pictures?.before?.toList())
    assertEquals(after.toList(), read.pictures?.after?.toList())
    // A picture the thread added has no Before.
    Files.write(folder.resolve("new.png"), after)
    val added = loadDiff(DiffKey("t", folder.toString(), head, change.copy(path = "new.png", kind = ChangeKind.ADDED), 0, ChangeScope.SINCE_START), false, null)
    assertNull(added.pictures?.before)
    assertEquals(after.toList(), added.pictures?.after?.toList())
  }

  @Test
  fun `M3 Codex - a side that is there and cannot be read is not taken for an added or a removed picture`() = withTempHome { home ->
    val folder = gitRepo(home.toRealPath().resolve("app"))
    Files.write(folder.resolve("shot.png"), png(8))
    git(folder, "add", "shot.png")
    git(folder, "commit", "-q", "-m", "shot")
    val head = git(folder, "rev-parse", "HEAD")
    // Still there, but no picture any more.
    Files.writeString(folder.resolve("shot.png"), "not a picture")
    val change = FileChange("shot.png", ChangeKind.MODIFIED, 0, 0, binary = false, committed = false)
    val read = loadDiff(DiffKey("t", folder.toString(), head, change, 0, ChangeScope.SINCE_START), beforeKnown = false, beforeText = null)
    assertEquals(true, read.pictures?.afterThere)
    assertNull(read.pictures?.after)
    assertEquals(true, read.pictures?.beforeThere)
    // An added one has no Before, and says so.
    val added = loadDiff(DiffKey("t", folder.toString(), head, change.copy(kind = ChangeKind.ADDED), 0, ChangeScope.SINCE_START), false, null)
    assertEquals(false, added.pictures?.beforeThere)
  }
}
