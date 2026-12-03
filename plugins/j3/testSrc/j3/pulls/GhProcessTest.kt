package j3.pulls

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** `gh` run for real through the tree's process runner, with a stand-in `gh`: a script in the test's own folder, first on its own `PATH`. The real `gh` is never run. */
class GhProcessTest {
  private val logs = CopyOnWriteArrayList<String>()

  /** A folder with only the stand-in `gh` in it, which runs [body] (a `/bin/sh` script). */
  private fun standIn(root: Path, body: String): Path {
    val bin = Files.createDirectories(root.resolve("bin"))
    val gh = bin.resolve("gh")
    Files.writeString(gh, "#!/bin/sh\n$body\n")
    Files.setPosixFilePermissions(gh, PosixFilePermissions.fromString("rwx------"))
    return bin
  }

  private fun runner(bin: Path, seconds: Long = 30, createSeconds: Long = 60, diffBytes: Int = GhLimits().diffBytes) =
    GhRunner({ mapOf("PATH" to "$bin:/usr/bin:/bin") }, GhLimits(seconds = seconds, createSeconds = createSeconds, diffBytes = diffBytes), log = { logs += it })

  private val pulls = """[{"number":7,"title":"fix: x","state":"OPEN","isDraft":false,"headRefName":"j3/x","baseRefName":"main","url":"https://github.com/o/n/pull/7","updatedAt":"2026-12-01T10:00:00Z"}]"""

  @Test
  fun `the list is read, with the argv Gh builds and j3's environment for gh`(@TempDir root: Path) {
    val bin = standIn(root, """printf '%s\n' "$@" > "${root}/args"; echo "${'$'}GH_PROMPT_DISABLED ${'$'}GH_PAGER ${'$'}NO_COLOR" > "${root}/env"; echo '$pulls'""")
    val result = runner(bin).list(root.toString(), "o/n", mine = true)
    val done = result as GhResult.Done
    assertEquals(listOf(7), parsePulls(done.output, "o/n")!!.map { it.number })
    assertEquals(listArgs("o/n", true).drop(1), Files.readAllLines(root.resolve("args")))
    assertEquals("1 cat 1", Files.readString(root.resolve("env")).trim())
  }

  @Test
  fun `without gh on PATH it is not installed, and nothing is started`(@TempDir root: Path) {
    val empty = Files.createDirectories(root.resolve("empty"))
    val result = GhRunner({ mapOf("PATH" to empty.toString()) }, GhLimits(), log = { logs += it }).list(root.toString(), "o/n", mine = false)
    assertEquals(GhResult.Problem(GhProblem.NotInstalled), result)
  }

  @Test
  fun `what gh says of the account is in no result, problem, sentence or log line`(@TempDir root: Path) {
    for (code in listOf(0, 1, 4)) {
      logs.clear()
      val bin = standIn(root, "echo 'Logged in to github.com account MARKER' >&2; echo 'MARKER' >&2; exit $code")
      val result = runner(bin).list(root.toString(), "o/n", mine = false)
      assertFalse("MARKER" in result.toString(), "$code: $result")
      if (result is GhResult.Problem) assertFalse("MARKER" in ghSentence(result.problem), "$code")
      if (code != 0) assertTrue(result is GhResult.Problem, "$code: $result")
      assertTrue(logs.none { "MARKER" in it }, "$code: $logs")
    }
  }

  @Test
  fun `a gh that does not answer is stopped at its limit and is gone`(@TempDir root: Path) {
    val bin = standIn(root, "echo $$ > '$root/pid'; exec /bin/sleep 30")
    val started = System.nanoTime()
    val result = runner(bin, seconds = 1).list(root.toString(), "o/n", mine = false)
    assertEquals(GhResult.Problem(GhProblem.TimedOut), result)
    assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(15))
    val pid = Files.readString(root.resolve("pid")).trim().toLong()
    assertFalse(ProcessHandle.of(pid).map { it.isAlive }.orElse(false), "the stand-in still runs")
  }

  @Test
  fun `create pressed from two places at once starts gh once, the body goes on standard input`(@TempDir root: Path) {
    val bin = standIn(root, "echo start >> '$root/starts'; /bin/cat > '$root/body'; /bin/sleep 1; echo https://github.com/o/n/pull/45")
    val runner = runner(bin)
    val pool = Executors.newFixedThreadPool(2)
    val go = CountDownLatch(1)
    try {
      val asks = List(2) { pool.submit<GhResult> { go.await(); runner.create(root.toString(), "o/n", "j3/paste-fix", "main", "fix: x", false, "the body") } }
      go.countDown()
      val results = asks.map { it.get(30, TimeUnit.SECONDS) }
      assertEquals(listOf("start"), Files.readAllLines(root.resolve("starts")))
      assertTrue(results.all { it == results[0] }, "$results")
      assertEquals(45, createdNumber((results[0] as GhResult.Done).output, "o/n"))
      assertEquals("the body", Files.readString(root.resolve("body")))
    }
    finally {
      pool.shutdownNow()
    }
  }

  @Test
  fun `a diff longer than the limit is cut and gh is stopped`(@TempDir root: Path) {
    val bin = standIn(root, "echo $$ > '$root/pid'; exec /usr/bin/yes 'diff --git a/x b/x'")
    val result = runner(bin).diff(root.toString(), "o/n", 3)
    val done = result as GhResult.Done
    assertTrue(done.cut, "$result")
    assertEquals(512 shl 10, done.output.length)
    assertTrue(done.output.startsWith("diff --git a/x b/x\n"))
    val pid = Files.readString(root.resolve("pid")).trim().toLong()
    assertFalse(ProcessHandle.of(pid).map { it.isAlive }.orElse(false), "the stand-in still runs")
  }

  @Test
  fun `a diff is cut after a whole character`(@TempDir root: Path) {
    val bin = standIn(root, "printf '\\342\\202\\254\\342\\202\\254\\342\\202\\254\\342\\202\\254'")
    val done = runner(bin, diffBytes = 10).diff(root.toString(), "o/n", 3) as GhResult.Done
    assertEquals(GhResult.Done("\u20ac\u20ac\u20ac", cut = true), done)
    assertEquals(GhResult.Done("\u20ac\u20ac\u20ac\u20ac"), runner(bin, diffBytes = 13).diff(root.toString(), "o/n", 3))
  }

  @Test
  fun `a character that spans two reads at the limit is left out whole`(@TempDir root: Path) {
    // The first write ends with the lead byte of a three-byte character; the second has the rest and more.
    val bin = standIn(root, "printf 'ab\\342'; /bin/sleep 1; printf '\\202\\254cd'; /bin/sleep 30")
    val done = runner(bin, diffBytes = 4).diff(root.toString(), "o/n", 3) as GhResult.Done
    assertEquals(GhResult.Done("ab", cut = true), done)
  }

  @Test
  fun `a gh that writes exactly the limit and waits is cut, and stopped`(@TempDir root: Path) {
    val bin = standIn(root, "echo $$ > '$root/pid'; printf 'abcd'; exec /bin/sleep 30")
    val started = System.nanoTime()
    val done = runner(bin, seconds = 20, diffBytes = 4).diff(root.toString(), "o/n", 3)
    assertEquals(GhResult.Done("abcd", cut = true), done)
    assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(10))
    val pid = Files.readString(root.resolve("pid")).trim().toLong()
    assertFalse(ProcessHandle.of(pid).map { it.isAlive }.orElse(false), "the stand-in still runs")
  }

  @Test
  fun `another command that prints too much is still refused without its output`(@TempDir root: Path) {
    val bin = standIn(root, "/usr/bin/yes MARKER")
    val result = runner(bin).list(root.toString(), "o/n", mine = false)
    assertTrue(result is GhResult.Problem, "$result")
    assertFalse("MARKER" in result.toString())
  }

  @Test
  fun `a creation stopped at its limit says the pull request may be there`(@TempDir root: Path) {
    val bin = standIn(root, "/bin/cat > /dev/null; exec /bin/sleep 30")
    val result = runner(bin, createSeconds = 1).create(root.toString(), "o/n", "j3/x", "main", "fix: x", false, "b")
    assertEquals(GhResult.Problem(GhProblem.Other(GH_CREATE_UNSURE)), result)
  }

  @Test
  fun `a creation for the same branch into another repository while one runs is refused, not started`(@TempDir root: Path) {
    val bin = standIn(root, "echo start >> '$root/starts'; /bin/cat > /dev/null; /bin/sleep 2; echo https://github.com/o/n/pull/45")
    val runner = runner(bin)
    val pool = Executors.newFixedThreadPool(1)
    try {
      val first = pool.submit<GhResult> { runner.create(root.toString(), "o/n", "j3/x", "main", "fix: x", false, "b") }
      val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
      while (!Files.exists(root.resolve("starts")) && System.nanoTime() < until) Thread.sleep(20)
      val second = runner.create(root.toString(), "o/other", "j3/x", "main", "fix: x", false, "b")
      assertEquals(GhResult.Problem(GhProblem.Other(GH_CREATE_BUSY)), second)
      assertTrue(first.get(30, TimeUnit.SECONDS) is GhResult.Done)
      assertEquals(listOf("start"), Files.readAllLines(root.resolve("starts")))
    }
    finally {
      pool.shutdownNow()
    }
  }
}
