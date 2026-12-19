package j3.talk

import j3.checkpoints.Checkpoints
import j3.git.GitRun
import j3.worktrees.git
import j3.worktrees.gitRepo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class HistoricalDiffTest {
  @Test
  fun compareSavedStatesWithoutReadingLaterEdits(@TempDir home: Path) {
    val repo = gitRepo(home.resolve("repo")).toRealPath()
    val snapshots = Checkpoints("t1", repo, home.resolve("tmp"))
    val before = checkNotNull(snapshots.snapshot("first"))
    Files.move(repo.resolve("README.md"), repo.resolve("moved file.md"))
    Files.writeString(repo.resolve("tracked.orig"), "tracked")
    git(repo, "add", "tracked.orig")
    git(repo, "commit", "-q", "-m", "tracked")
    Files.writeString(repo.resolve("ignored.orig"), "junk")
    val after = checkNotNull(snapshots.snapshot("second"))
    Files.writeString(repo.resolve("later.md"), "later")
    git(repo, "add", "ignored.orig")
    assertEquals(listOf("README.md", "moved file.md", "tracked.orig"), historicalPaths(repo.toString(), before, after))
    assertEquals(emptyList<String>(), historicalPaths(repo.toString(), after, after))
    assertNull(historicalPaths(repo.toString(), before, after.copy(commit = "HEAD")))
    assertNull(historicalPaths(repo.toString(), before.copy(commit = "0".repeat(40)), after))
  }

  @Test
  fun rejectIncompleteOutputAndAmbiguousNames() {
    fun read(text: String, cut: Boolean = false) = historicalNames(GitRun(true, text.toByteArray(), "", cut = cut))
    val pair = "M\u0000file.txt\u0000"
    assertEquals(mapOf("file.txt" to "M"), read(pair))
    assertNull(read(pair, cut = true))
    assertNull(read(pair.dropLast(1)))
    assertNull(read(pair + pair))
    assertNull(read("R\u0000old\u0000new\u0000"))
    assertNull(read("A\u0000../other\u0000"))
    assertNull(read("A\u0000.git/config\u0000"))
    assertNull(historicalNames(GitRun(true, byteArrayOf(65, 0, -1, 0), "")))
    assertNull(historicalNames(GitRun(false, byteArrayOf(), "")))
  }
}
