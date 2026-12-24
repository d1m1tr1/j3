package j3.git

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** The environment of the test target (`BUILD.bazel`) holds for each git that a test starts. */
class TestGitMaintenanceTest {
  @Test
  fun `a commit in a test starts no maintenance in the background`(@TempDir dir: Path) {
    fun git(vararg args: String): String {
      val process = ProcessBuilder(listOf("git", "-c", "user.email=t@t", "-c", "user.name=t", "-c", "commit.gpgsign=false") + args)
        .directory(dir.toFile()).redirectErrorStream(true).also { it.environment()["GIT_TRACE"] = "1" }.start()
      val out = process.inputStream.readBytes().toString(Charsets.UTF_8)
      assertEquals(0, process.waitFor(), out)
      return out
    }
    git("init", "-q")
    Files.writeString(dir.resolve("a"), "one\n")
    git("add", "-A")
    val trace = git("commit", "-q", "-m", "one")
    assertTrue("trace:" in trace, trace)
    assertTrue("maintenance run" !in trace && "gc --auto" !in trace, trace)
  }
}
