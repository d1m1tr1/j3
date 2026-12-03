package j3.worktrees

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

class SetupRunnerTest {
  private val dir = Files.createTempDirectory("j3-setup").toRealPath().toString()
  private val id = j3.ui.panel.folderIdentity(Path.of(dir))
  private val runDir = Files.createTempDirectory("j3-setup-run").toRealPath().resolve("run")

  private fun runner(timeoutSeconds: Long = 600, environment: () -> Map<String, String> = { emptyMap() }) = SetupRunner(runDir = { runDir }, timeoutSeconds = timeoutSeconds, environment = environment)

  private fun runFiles(): List<String> = if (Files.isDirectory(runDir)) Files.list(runDir).use { all -> all.map { it.fileName.toString() }.toList() } else emptyList()

  @Test
  fun `a folder that was put in the place of the worktree runs nothing`() {
    val folder = Path.of(dir)
    val moved = folder.resolveSibling(folder.fileName.toString() + "-moved")
    Files.move(folder, moved)
    Files.createDirectory(folder)
    val result = runner().run("touch setup-ran", dir, id)
    assertFalse(result.ran)
    assertFalse(result.ok)
    assertFalse(Files.exists(folder.resolve("setup-ran")))
    assertFalse(Files.exists(moved.resolve("setup-ran")))
    // The command is left nowhere.
    assertEquals(emptyList<String>(), runFiles())
  }

  @Test
  fun `a folder that is gone, or one that nobody looked at, runs nothing`() {
    val marker = Files.createTempDirectory("j3-setup-marker").resolve("ran")
    assertEquals(SetupResult(false, 0, SETUP_NOT_CHECKED, ran = false), runner().run("touch $marker", dir, null))
    // A folder of commands that cannot be used: nothing runs, and the reason is that one.
    val blocked = Files.createTempFile("j3-setup-blocked", "")
    assertEquals(SetupResult(false, 0, SETUP_NOT_HANDED, ran = false), SetupRunner(runDir = { blocked.resolve("run") }).run("touch $marker", dir, id))
    Files.delete(Path.of(dir))
    val result = runner().run("touch $marker", dir, id)
    assertFalse(result.ran)
    assertFalse(Files.exists(marker))
    assertEquals(emptyList<String>(), runFiles())
  }

  @Test
  fun `the command of a run that ended, was stopped or ran is not left in its file`() {
    assertTrue(runner().run("echo one", dir, id).ran)
    val stopAt = System.currentTimeMillis() + 300
    runner().run("sleep 30", dir, id) { System.currentTimeMillis() > stopAt }
    assertEquals(emptyList<String>(), runFiles())
  }

  @Test
  fun `a process that is told to stop and is not seen to end is said to be still there, until it is gone`() {
    var told: Process? = null
    val stubborn = SetupRunner(runDir = { runDir }, killWaitMs = 200, kill = { told = it })
    val stopAt = System.currentTimeMillis() + 200
    val result = stubborn.run("sleep 30", dir, id) { System.currentTimeMillis() > stopAt }
    assertFalse(result.ok)
    assertFalse(result.exited)
    assertFalse(result.gone!!.isDone)
    told!!.descendants().forEach { it.destroyForcibly() }
    told!!.destroyForcibly()
    result.gone!!.get(10, java.util.concurrent.TimeUnit.SECONDS)
    // A process that ended, by itself or when told to, says so.
    val ended = runner().run("echo one", dir, id)
    assertTrue(ended.exited && ended.gone == null)
    val stopped = runner().run("sleep 30", dir, id) { true }
    assertTrue(stopped.exited && stopped.gone == null)
  }

  @Test
  fun `the words of the process of a setup command hold no command, only j3's guard`() {
    val run = j3.ui.panel.guardedSetup("/w/repo", "1:41", "/home/run/abc")
    assertEquals(listOf("/bin/sh", "-p", "-c", j3.ui.panel.RUN_GUARD), run.argv)
    assertEquals(mapOf(j3.ui.panel.RUN_FOLDER_ENV to "/w/repo", j3.ui.panel.RUN_INODE_ENV to "1:41", j3.ui.panel.RUN_FILE_ENV to "/home/run/abc", j3.ui.panel.RUN_SHELL_ENV to "/bin/sh", j3.ui.panel.RUN_KEPT_COUNT_ENV to "0"), run.env)
    assertEquals("Setup: make deps — not run: the worktree folder was replaced", setupNotRun("make deps", SetupResult(false, 0, j3.ui.panel.RUN_GONE, ran = false)))
    // Another reason is said as it is, and not as a folder that was replaced.
    assertEquals("Setup: make deps — not run: the command could not be handed over", setupNotRun("make deps", SetupResult(false, 0, SETUP_NOT_HANDED, ran = false)))
    assertEquals("Setup: make deps — not run: the worktree folder could not be checked", setupNotRun("make deps", SetupResult(false, 0, SETUP_NOT_CHECKED, ran = false)))
  }

  @Test
  fun `a script that succeeds`() {
    val result = runner().run("echo one; echo two", dir, id)
    assertTrue(result.ok)
    assertEquals("one\ntwo", result.tail)
  }

  @Test
  fun `a script that fails keeps its last lines`() {
    val result = runner().run("seq 1 30; exit 3", dir, id)
    assertFalse(result.ok)
    assertEquals((11..30).joinToString("\n"), result.tail)
  }

  @Test
  fun `a script that hangs is stopped`() {
    val started = System.currentTimeMillis()
    val result = runner(timeoutSeconds = 1).run("echo before; sleep 30", dir, id)
    assertTrue(System.currentTimeMillis() - started < 6_000)
    assertFalse(result.ok)
    assertEquals("before\nStopped after 1 s.", result.tail)
  }

  @Test
  fun `the script runs in the given folder`() {
    assertEquals(dir, runner().run("pwd -P", dir, id).tail)
  }

  @Test
  fun `the environment is asked when a script runs`() {
    var asked = 0
    val runner = runner(environment = { asked++; mapOf("J3_SETUP_TEST" to "run-$asked") })
    assertEquals(0, asked)
    assertEquals("run-1", runner.run("echo ${'$'}J3_SETUP_TEST", dir, id).tail)
    assertEquals("run-2", runner.run("echo ${'$'}J3_SETUP_TEST", dir, id).tail)
    assertEquals(2, asked)
  }

  @Test
  fun `the script gets the environment it is given`() {
    val result = runner(environment = { mapOf("J3_SETUP_TEST" to "from-j3") }).run("echo ${'$'}J3_SETUP_TEST", dir, id)
    assertEquals("from-j3", result.tail)
  }

  @Test
  fun `a script is stopped when asked to`() {
    val started = System.currentTimeMillis()
    val stopAt = started + 300
    val result = runner().run("echo before; sleep 30", dir, id) { System.currentTimeMillis() > stopAt }
    assertTrue(System.currentTimeMillis() - started < 5_000)
    assertFalse(result.ok)
    assertEquals("before\nStopped.", result.tail)
  }

  @Test
  fun `one endless line does not grow without limit`() {
    val result = runner().run("head -c 300000 /dev/zero | tr '\\0' 'x'", dir, id)
    assertTrue(result.tail.length < 5_000, "tail is ${result.tail.length} characters")
  }

  @Test
  fun `errors are part of the output`() {
    val result = runner().run("echo oops 1>&2; exit 1", dir, id)
    assertFalse(result.ok)
    assertEquals("oops", result.tail)
  }

  @Test
  fun `a trace and its prompt in the environment of a setup command run nothing and are not in what it said`() {
    val marker = Path.of(dir).resolveSibling("traced-" + Path.of(dir).fileName)
    val hostile = mapOf("SHELLOPTS" to "xtrace", "PS4" to "\$(/usr/bin/touch $marker)+ ")
    val result = runner(environment = { hostile }).run("echo j3-said", dir, id)
    assertFalse(Files.exists(marker), "the prompt of the trace was run")
    assertEquals(Triple(true, "j3-said", true), Triple(result.ok, result.tail, result.ran))
  }

  @Test
  fun `a worktree whose name ends in a line break runs nothing, and the reason says so`() {
    val odd = Files.createDirectory(Path.of(dir).resolve("odd\n")).toRealPath()
    val result = runner().run("touch setup-ran", odd.toString(), j3.ui.panel.folderIdentity(odd))
    assertEquals(SetupResult(false, 0, j3.ui.panel.RUN_FOLDER_NAME, ran = false), result)
    assertFalse(Files.exists(odd.resolve("setup-ran")))
    assertEquals(emptyList<String>(), runFiles())
    assertEquals("Setup: make deps — not run: The name of the folder ends in a line break, so j3 cannot check it; nothing was run", setupNotRun("make deps", result))
  }
}
