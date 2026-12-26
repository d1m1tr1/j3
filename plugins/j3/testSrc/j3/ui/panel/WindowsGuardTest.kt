package j3.ui.panel

import j3.worktrees.SetupRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** The guard of a command of the user on Windows: how it is started, then what it does there. */
class WindowsGuardTest {
  private val java = Path.of("/j 3/jbr/bin/java.exe")
  private val jar = Path.of("/j 3/lib/j3-bridge.jar")

  @Test
  fun `the guard is j3's own Java, and the command is neither in its words nor in its environment`() {
    val run = windowsGuard("C:/w/shop", "1:2:3", "C:/h/run/abc", emptyMap(), java, jar)
    assertEquals(listOf(jar.toString(), "j3.run.Guard"), run.argv.takeLast(2))
    assertEquals(java.toString(), run.argv.first())
    assertEquals(run.argv, windowsGuard("C:/other", "4:5:6", "C:/h/run/xyz", emptyMap(), java, jar).argv)
    assertEquals(mapOf(RUN_FOLDER_ENV to "C:/w/shop", RUN_INODE_ENV to "1:2:3", RUN_FILE_ENV to "C:/h/run/abc", RUN_KEPT_COUNT_ENV to "0"), run.env, "an empty option of Java would be said in the terminal")
  }

  @Test
  fun `the options of Java are put aside for the command, in any letters, and nobody else says what is given back`() {
    val run = windowsGuard("C:/w", "1:2:3", "C:/f", mapOf("Java_Tool_Options" to "-javaagent:x.jar", "JDK_JAVA_OPTIONS" to "", "J3_KEPT_7" to "PATH=C:/bad", "Path" to "C:\\bin"), java, jar)
    assertEquals("1", run.env[RUN_KEPT_COUNT_ENV])
    assertEquals("Java_Tool_Options=-javaagent:x.jar", run.env["J3_KEPT_1"])
    assertEquals("", run.env["Java_Tool_Options"])
    val whole = setupEnvironment(mapOf("java_tool_options" to "x", "Path" to "C:\\bin", "J3_KEPT_7" to "y"), run.env)
    assertEquals(setOf("Path", RUN_KEPT_COUNT_ENV, "J3_KEPT_1", RUN_FOLDER_ENV, RUN_INODE_ENV, RUN_FILE_ENV), whole.keys)
    assertFalse("Path" in run.env || "J3_KEPT_7" in run.env, run.env.keys.toString())
  }

  @Test
  fun `a setup command gets one PATH, that of the user`() {
    val both = windowsEnvironment(mapOf("Path" to "C:\\app", "A" to "1"), mapOf("PATH" to "C:\\login", "B" to "2"))
    assertEquals(mapOf("A" to "1", "PATH" to "C:\\login", "B" to "2"), both)
  }

  @Test
  fun `what Windows would run in another way is refused before anything is written`() {
    assertEquals(RUN_SHARE, guardCannotCheck("//server/share/shop", windows = true))
    assertEquals(RUN_SHARE, guardCannotCheck("\\\\server\\share", windows = true))
    assertNull(guardCannotCheck("C:/work/shop", windows = true))
    assertNull(guardCannotCheck("//a", windows = false))
    assertEquals(RUN_LINES, commandCannotRun("cd web\nnpm test", windows = true))
    assertEquals(RUN_LINES, commandCannotRun("a\rb", windows = true))
    assertNull(commandCannotRun("npm test && npm run build\r\n", windows = true))
    assertEquals(RUN_LONG, commandCannotRun("x".repeat(8_100), windows = true))
    assertNull(commandCannotRun("cd web\nnpm test" + "x".repeat(9_000), windows = false))
    // A worktree says the reason, not that its folder was replaced.
    for (why in listOf(RUN_SHARE, RUN_LINES, RUN_LONG)) assertEquals("Setup: x — not run: $why", j3.worktrees.setupNotRun("x", j3.worktrees.SetupResult(false, 0, why, ran = false)))
  }

  @Test
  fun `settings of the terminal that would reach the guard refuse the command`() {
    assertFalse(settingsReachGuard(setOf("PATH", "MY_JAVA_OPTIONS", "JAVA_HOME")))
    for (name in listOf("JAVA_TOOL_OPTIONS", "_java_options", "JDK_JAVA_OPTIONS", "J3_RUN_INODE", "j3_kept_n")) assertTrue(settingsReachGuard(setOf("PATH", name)), name)
  }

  private fun start(folder: Path, identity: String, file: Path, startedIn: Path, more: Map<String, String> = emptyMap()): Pair<Int, String> {
    val run = guardedRun(null, folder.toString(), identity, file.toString(), more)
    val builder = ProcessBuilder(run.argv).directory(startedIn.toFile()).redirectErrorStream(true)
    builder.environment().putAll(more)
    builder.environment().putAll(run.env)
    val process = builder.start()
    process.outputStream.close()
    val printed = process.inputStream.readAllBytes().decodeToString()
    assertTrue(process.waitFor(30, TimeUnit.SECONDS))
    return process.exitValue() to printed.trim()
  }

  private fun real(path: Path) = path.toRealPath()

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `on Windows the command runs in the folder that was looked at, as it is written, and its file is gone`(@TempDir temp: Path) {
    val folder = real(Files.createDirectory(temp.resolve("a shop & b")))
    fun said(command: String, more: Map<String, String> = emptyMap()): Pair<Int, String> {
      val file = writeRunFile(temp.resolve("run"), command)
      return start(folder, folderIdentity(folder)!!, file, temp, more).also { assertFalse(Files.exists(file)) }
    }
    assertEquals(0 to folder.toString(), said("cd"))
    assertEquals(7 to "one", said("echo one&& exit 7"))
    assertEquals(0 to "\"a b\" c", said("echo \"a b\" c"))
    assertEquals(0 to "\"a\" \"b\"", said("echo \"a\" \"b\""))
    // Java says in a line of its own that the option is there, and that it is empty.
    assertEquals(listOf("Picked up JAVA_TOOL_OPTIONS:", "-Da=b"), said("echo %JAVA_TOOL_OPTIONS%", mapOf("JAVA_TOOL_OPTIONS" to "-Da=b")).second.lines().map { it.trim() })
    assertEquals(0 to "%J3_RUN_FILE% %J3_KEPT_N%", said("echo %J3_RUN_FILE% %J3_KEPT_N%"))
    assertEquals(1, said("no-such-program-of-j3").first)
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `on Windows a folder that went, another one in its place, or a junction runs nothing`(@TempDir temp: Path) {
    val folder = real(Files.createDirectory(temp.resolve("repo")))
    val identity = folderIdentity(folder)!!
    val file = writeRunFile(temp.resolve("run"), "echo x> marker")
    val was = Files.move(folder, temp.resolve("was"))
    assertEquals(RUN_GONE_EXIT to RUN_GONE, start(folder, identity, file, temp))
    Files.createDirectory(folder)
    assertNotEquals(identity, folderIdentity(folder))
    assertEquals(RUN_GONE_EXIT to RUN_GONE, start(folder, identity, file, temp))
    Files.delete(folder)
    assertEquals(0, ProcessBuilder("cmd", "/d", "/c", "mklink", "/J", "$folder", "$was").redirectErrorStream(true).start().also { it.inputStream.readAllBytes() }.waitFor())
    assertEquals(RUN_GONE_EXIT to RUN_GONE, start(folder, identity, file, temp))
    Files.delete(folder)
    assertTrue(Files.exists(file), "the file says that the command did not run")
    assertFalse(Files.exists(was.resolve("marker")) || Files.exists(temp.resolve("marker")))
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `on Windows a folder made again at once under the same name is another one`(@TempDir temp: Path) {
    val folder = Files.createDirectory(temp.resolve("repo"))
    val id = j3.actions.folderId(folder.toString())!!
    assertEquals(id, j3.actions.folderId(folder.toString()))
    // Windows gives a folder that is made again within some seconds the time of the one before.
    Files.delete(folder)
    Files.createDirectory(folder)
    assertNotEquals(id, j3.actions.folderId(folder.toString()))
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `on Windows old files behind a junction are not swept, and no command is written there`(@TempDir temp: Path) {
    val other = Files.createDirectory(temp.resolve("other"))
    val kept = Files.writeString(other.resolve("mine.txt"), "x")
    val run = temp.resolve("run")
    assertEquals(0, ProcessBuilder("cmd", "/d", "/c", "mklink", "/J", "$run", "$other").redirectErrorStream(true).start().also { it.inputStream.readAllBytes() }.waitFor())
    sweepRunFiles(run, System.currentTimeMillis() + 2 * RUN_FILE_KEPT_MS)
    assertTrue(Files.exists(kept))
    org.junit.jupiter.api.assertThrows<java.io.IOException> { writeRunFile(run, "echo x") }
    Files.delete(run)
    // The folder itself is swept.
    val left = writeRunFile(run, "echo x")
    sweepRunFiles(run, System.currentTimeMillis() + 2 * RUN_FILE_KEPT_MS)
    assertFalse(Files.exists(left))
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `on Windows a command whose file is gone runs nothing`(@TempDir temp: Path) {
    val folder = real(Files.createDirectory(temp.resolve("repo")))
    assertEquals(RUN_UNREAD_EXIT, start(folder, folderIdentity(folder)!!, temp.resolve("none"), temp).first)
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `on Windows a setup command runs in the new worktree, and says how it ended`(@TempDir temp: Path) {
    val folder = real(Files.createDirectory(temp.resolve("tree")))
    val runner = SetupRunner(runDir = { temp.resolve("run") })
    val good = runner.run("echo made> made.txt && echo done", folder.toString(), folderIdentity(folder))
    assertTrue(good.ok && good.ran, good.tail)
    assertEquals("done", good.tail.trim())
    assertTrue(Files.exists(folder.resolve("made.txt")))
    val bad = runner.run("exit 3", folder.toString(), folderIdentity(folder))
    assertTrue(!bad.ok && bad.ran, bad.tail)
    assertFalse(runner.run("echo x", folder.toString(), "1:2:3").ran)
  }
}
