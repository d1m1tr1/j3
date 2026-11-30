package j3.ui.panel

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit

/** The guard a command of a card is started with: it runs in the folder that was looked at, or not at all. */
class RunGuardTest {
  /** Starts [run] as the terminal does, in [startedIn], where the platform put the process. The exit code and what it printed. */
  private fun start(run: GuardedRun, startedIn: Path, more: Map<String, String> = emptyMap()): Pair<Int, String> {
    val builder = ProcessBuilder(run.argv).directory(startedIn.toFile()).redirectErrorStream(true)
    builder.environment().putAll(run.env)
    builder.environment().putAll(more)
    val process = builder.start()
    val printed = process.inputStream.readAllBytes().decodeToString()
    assertTrue(process.waitFor(20, TimeUnit.SECONDS))
    return process.exitValue() to printed
  }

  @Test
  fun `the command is not among the words the process is started with, nor in its environment`() {
    val run = guardedRun("/bin/zsh", "/w/repo", "41", "/home/run/abc")
    assertEquals(listOf("/bin/zsh", "-l", "-c"), run.argv.take(3))
    assertEquals(4, run.argv.size)
    // The guard is j3's own words: the same for every command. Where to go and what to read is in the environment.
    assertEquals(guardedRun("/bin/zsh", "/other", "42", "/home/run/xyz").argv, run.argv)
    assertEquals(mapOf(RUN_FOLDER_ENV to "/w/repo", RUN_INODE_ENV to "41", RUN_FILE_ENV to "/home/run/abc", RUN_SHELL_ENV to "/bin/zsh"), run.env)
    // A shell that is not known, or that is more than a path, is not started.
    assertEquals("/bin/sh", guardedRun(null, "/w", "1", "/f").argv[0])
    assertEquals("/bin/sh", guardedRun("zsh -x", "/w", "1", "/f").env[RUN_SHELL_ENV])
    // The guard is given to a shell in single quotes, by a shell that may be any: it holds none, and no backslash.
    assertFalse(RUN_GUARD.contains('\'') || RUN_GUARD.contains('\\'))
  }

  @Test
  fun `the command runs in the folder that was looked at, and its file is gone before it runs`(@TempDir temp: Path) {
    val folder = Files.createDirectory(temp.resolve("repo")).toRealPath()
    val file = writeRunFile(temp.resolve("run"), "test ! -e \"$temp/run\"/* && pwd -P > here.txt; echo j3-marker; exit 7")
    assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
    assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file.parent)))
    val run = guardedRun("/bin/sh", folder.toString(), folderIdentity(folder)!!, file.toString())
    assertFalse(run.argv.any { "j3-marker" in it } || run.env.values.any { "j3-marker" in it })
    // The platform starts the process wherever it likes: the guard goes to the folder itself.
    val (exit, printed) = start(run, temp)
    assertEquals(7 to "j3-marker", exit to printed.trim())
    assertEquals(folder.toString(), Files.readString(folder.resolve("here.txt")).trim())
    // Which folder it is: its disk and its number there.
    assertTrue(Regex("\\d+:\\d+").matches(folderIdentity(folder)!!), folderIdentity(folder))
    assertFalse(Files.exists(file))
    assertFalse(nothingRan(exit, Files.exists(file), folderProven = true))
  }

  @Test
  fun `a folder that went before the start runs nothing`(@TempDir temp: Path) {
    val folder = Files.createDirectory(temp.resolve("repo")).toRealPath()
    val file = writeRunFile(temp.resolve("run"), "touch marker; touch \"$temp/marker\"")
    val run = guardedRun("/bin/sh", folder.toString(), folderIdentity(folder)!!, file.toString())
    Files.delete(folder)
    // The platform starts the process in the folder above, which is there.
    val (exit, printed) = start(run, temp)
    assertEquals(RUN_GONE_EXIT to RUN_GONE, exit to printed.trim())
    assertFalse(Files.exists(temp.resolve("marker")))
    // The file is left: by it j3 knows that the command was not run.
    assertTrue(Files.exists(file))
    assertTrue(nothingRan(exit, fileLeft = true, folderProven = false))
  }

  @Test
  fun `a link put in the place of the folder runs nothing`(@TempDir temp: Path) {
    val folder = Files.createDirectory(temp.resolve("repo")).toRealPath()
    val other = Files.createDirectory(temp.resolve("other"))
    val file = writeRunFile(temp.resolve("run"), "touch marker")
    val run = guardedRun("/bin/sh", folder.toString(), folderIdentity(folder)!!, file.toString())
    Files.delete(folder)
    Files.createSymbolicLink(folder, other)
    val (exit, _) = start(run, temp)
    assertEquals(RUN_GONE_EXIT, exit)
    assertFalse(Files.exists(other.resolve("marker")) || Files.exists(temp.resolve("marker")))
  }

  @Test
  fun `another folder moved into the place of the folder runs nothing`(@TempDir temp: Path) {
    val folder = Files.createDirectory(temp.resolve("repo")).toRealPath()
    val file = writeRunFile(temp.resolve("run"), "touch marker")
    val run = guardedRun("/bin/sh", folder.toString(), folderIdentity(folder)!!, file.toString())
    Files.move(folder, temp.resolve("was"))
    Files.createDirectory(folder)
    val (exit, _) = start(run, temp)
    assertEquals(RUN_GONE_EXIT, exit)
    assertFalse(Files.exists(folder.resolve("marker")) || Files.exists(temp.resolve("was/marker")))
    assertTrue(Files.exists(file))
  }

  @Test
  fun `a program of the folder that was put in the place does not answer for the guard, and the command has the user's path`(@TempDir temp: Path) {
    val folder = Files.createDirectory(temp.resolve("repo")).toRealPath()
    val file = writeRunFile(temp.resolve("run"), "touch marker")
    val run = guardedSetup(folder.toString(), folderIdentity(folder)!!, file.toString())
    Files.move(folder, temp.resolve("was"))
    Files.createDirectories(folder.resolve("bin"))
    // The new folder brings a `stat` of its own that says what the guard wants to hear, and the path of the user begins in the folder.
    for (name in listOf("stat", "cat", "rm")) {
      val forged = folder.resolve("bin").resolve(name)
      Files.writeString(forged, "#!/bin/sh\ntouch \"$temp/forged-ran\"\necho \"${'$'}$RUN_INODE_ENV\"\n")
      Files.setPosixFilePermissions(forged, PosixFilePermissions.fromString("rwxr-xr-x"))
    }
    val (exit, _) = start(run, temp, mapOf("PATH" to "./bin:bin:/usr/bin:/bin"))
    assertEquals(RUN_GONE_EXIT, exit)
    assertFalse(Files.exists(temp.resolve("forged-ran")))
    assertFalse(Files.exists(folder.resolve("marker")) || Files.exists(temp.resolve("was/marker")))
    assertTrue(Files.exists(file))
    // Nor does a function that the environment brings into the shell of the guard, under the name of a program or of a word of the shell.
    val forgedWords = listOf("stat", "cat", "rm", "pwd", "echo").associate { "BASH_FUNC_$it%%" to "() { /usr/bin/touch \"$temp/forged-ran\"; /usr/bin/printf \"%s\\n\" \"${'$'}$RUN_INODE_ENV\"; }" } +
                      mapOf("BASH_FUNC_cd%%" to "() { /usr/bin/touch \"$temp/forged-ran\"; }", "BASH_FUNC_[%%" to "() { return 0; }")
    val (byFunction, _) = start(run, temp, forgedWords)
    assertEquals(RUN_GONE_EXIT, byFunction)
    assertFalse(Files.exists(temp.resolve("forged-ran")))
    assertFalse(Files.exists(folder.resolve("marker")) || Files.exists(temp.resolve("was/marker")))
    // The command itself runs with the path the user has.
    val here = Files.createDirectory(temp.resolve("here")).toRealPath()
    val said = start(guardedSetup(here.toString(), folderIdentity(here)!!, writeRunFile(temp.resolve("run"), "echo \"${'$'}PATH\"").toString()), temp, mapOf("PATH" to "/opt/own/bin:/usr/bin:/bin"))
    assertEquals(0 to "/opt/own/bin:/usr/bin:/bin", said.first to said.second.trim())
  }

  @Test
  fun `the start-up files of the shell that runs the command do not take it elsewhere`(@TempDir temp: Path) {
    if (!Files.isExecutable(Path.of("/bin/zsh"))) return
    val folder = Files.createDirectory(temp.resolve("repo")).toRealPath()
    val elsewhere = Files.createDirectory(temp.resolve("elsewhere"))
    val dots = Files.createDirectory(temp.resolve("dots"))
    Files.writeString(dots.resolve(".zshenv"), "cd \"$elsewhere\"\n")
    val file = writeRunFile(temp.resolve("run"), "touch marker")
    val run = guardedRun("/bin/zsh", folder.toString(), folderIdentity(folder)!!, file.toString())
    val (exit, _) = start(run, temp, mapOf("ZDOTDIR" to dots.toString()))
    assertEquals(0, exit)
    assertTrue(Files.exists(folder.resolve("marker")))
    assertFalse(Files.exists(elsewhere.resolve("marker")))
  }

  @Test
  fun `the command is not in the environment of what it runs`(@TempDir temp: Path) {
    val folder = Files.createDirectory(temp.resolve("repo")).toRealPath()
    val file = writeRunFile(temp.resolve("run"), "env > env.txt # j3-marker")
    val run = guardedRun("/bin/sh", folder.toString(), folderIdentity(folder)!!, file.toString())
    // A variable of the guard's own name that the user exports stays exported when the guard sets it.
    val (exit, _) = start(run, temp, mapOf("c" to "exported", "s" to "exported"))
    assertEquals(0, exit)
    val env = Files.readString(folder.resolve("env.txt"))
    assertFalse("j3-marker" in env || "J3_RUN" in env)
  }

  @Test
  fun `a command whose file is gone runs nothing`(@TempDir temp: Path) {
    val folder = Files.createDirectory(temp.resolve("repo")).toRealPath()
    val file = writeRunFile(temp.resolve("run"), "touch marker")
    val run = guardedRun("/bin/sh", folder.toString(), folderIdentity(folder)!!, file.toString())
    Files.delete(file)
    val (exit, _) = start(run, temp)
    assertEquals(RUN_UNREAD_EXIT, exit)
    assertFalse(Files.exists(folder.resolve("marker")))
  }

  @Test
  fun `what came of a run, and the files of runs that never started`(@TempDir temp: Path) {
    // The guard's own exit with the file left: nothing ran. The same for a terminal that was closed with the folder gone.
    assertTrue(nothingRan(RUN_GONE_EXIT, fileLeft = true, folderProven = true))
    assertTrue(nothingRan(null, fileLeft = true, folderProven = false))
    // A terminal the user closed before its process came: nothing ran, but the folder is there. An end nobody knows.
    assertFalse(nothingRan(null, fileLeft = true, folderProven = true))
    // The command's own exit 97: its file was taken, so it ran.
    assertFalse(nothingRan(RUN_GONE_EXIT, fileLeft = false, folderProven = true))
    assertFalse(nothingRan(0, fileLeft = false, folderProven = false))
    assertTrue(saysNothingRan(RUN_GONE_EXIT, RUN_GONE))
    assertFalse(saysNothingRan(RUN_GONE_EXIT, "its own words") || saysNothingRan(null, RUN_GONE))
    val dir = temp.resolve("run")
    val old = writeRunFile(dir, "echo old")
    val fresh = writeRunFile(dir, "echo fresh")
    Files.setLastModifiedTime(old, java.nio.file.attribute.FileTime.fromMillis(1_000))
    sweepRunFiles(dir, now = 1_000 + RUN_FILE_KEPT_MS + 1)
    assertEquals(listOf(fresh), Files.list(dir).use { it.toList() })
    // A folder that is not there is nothing to sweep.
    sweepRunFiles(temp.resolve("none"), now = 0)
  }

  @Test
  fun `a terminal that is closed says that its command stops, and that it ended only when the process is gone`() {
    val said = ArrayList<String>()
    fun ending() = RunEnding({ said += "stopping" }) { exit, text -> said += "ended $exit '$text'" }
    // Closed while the process runs: the card stops. The process ends: the card has ended, with what the process said.
    ending().apply { closed(); closed(); assertEquals(listOf("stopping"), said); gone(143, ""); gone(0, "late") }
    assertEquals(listOf("stopping", "ended 143 ''"), said)
    // The process ended by itself: no stopping. The terminal is closed afterwards: nothing more.
    said.clear()
    ending().apply { gone(0, "done"); closed() }
    assertEquals(listOf("ended 0 'done'"), said)
    // No process ever came, and that is known only after the close.
    said.clear()
    ending().apply { closed(); gone(null, "") }
    assertEquals(listOf("stopping", "ended null ''"), said)
  }

  @Test
  fun `the file of a command is taken once, at the close or at the end, and says whether the guard had left it`(@TempDir temp: Path) {
    // The terminal is closed before its process came: the file goes then, and the end of the run still knows that it was there.
    val file = writeRunFile(temp.resolve("run"), "touch marker")
    val closed = RunFileOnce(file)
    assertTrue(closed.take())
    assertFalse(Files.exists(file))
    assertTrue(closed.take())
    // The guard took it before the command: nothing is left to take, however often it is asked.
    val ran = writeRunFile(temp.resolve("run"), "echo j3")
    Files.delete(ran)
    val after = RunFileOnce(ran)
    assertFalse(after.take())
    assertFalse(after.take())
    // A start that was given up before a file was written leaves none.
    assertFalse(RunFileOnce(null).take())
    // A folder of commands in which nothing is left after each of them.
    assertEquals(0L, Files.list(temp.resolve("run")).use { it.count() })
  }

  @Test
  fun `a terminal had no process only when none is known at the timer and none when it is asked again`() {
    assertTrue(processNeverCame(atTimer = false, askedAgain = false))
    // One that arrived between the two looks is waited for.
    assertFalse(processNeverCame(atTimer = false, askedAgain = true))
    assertFalse(processNeverCame(atTimer = true, askedAgain = true))
    assertFalse(processNeverCame(atTimer = true, askedAgain = false))
  }
}
