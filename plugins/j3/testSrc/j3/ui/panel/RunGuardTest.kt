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
    val run = guardedRun("/bin/zsh", "/w/repo", "41", "/home/run/abc", emptyMap())
    // First the program that takes away what no shell may see, then the login shell of the user.
    assertEquals("/usr/bin/env", run.argv.first())
    assertEquals(listOf("/bin/zsh", "-l", "-c"), run.argv.dropLast(1).takeLast(3))
    // Its options end with `--`: nothing after that is read as one. With nothing put aside, the count alone follows.
    assertEquals((GUARD_NEVER_RESTORED + GUARD_PUT_ASIDE).flatMap { listOf("-u", it) } + listOf("--", "J3_KEPT_N=0"), run.argv.drop(1).dropLast(4))
    // After the login shell, whose files may have set them again, they are taken out once more, and the guard's shell is started so that it takes no option, no start-up file and no function from its environment.
    assertTrue(run.argv.last().startsWith("exec /usr/bin/env -u SHELLOPTS -u BASHOPTS -u PS4 -u ENV -u BASH_ENV -u CDPATH -u IFS /bin/sh -p -c '"), run.argv.last())
    // The guard is j3's own words: the same for every command. Where to go and what to read is in the environment.
    assertEquals(guardedRun("/bin/zsh", "/other", "42", "/home/run/xyz", emptyMap()).argv, run.argv)
    assertEquals(mapOf(RUN_FOLDER_ENV to "/w/repo", RUN_INODE_ENV to "41", RUN_FILE_ENV to "/home/run/abc", RUN_SHELL_ENV to "/bin/zsh"), run.env)
    // A shell that is not known, or that is more than a path, is not started.
    assertEquals("/bin/sh", guardedRun(null, "/w", "1", "/f", emptyMap()).env[RUN_SHELL_ENV])
    // Nor one whose path the program before it would read as a variable.
    assertEquals("/bin/sh", guardedRun("/opt/a=b/zsh", "/w", "1", "/f", emptyMap()).env[RUN_SHELL_ENV])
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

  @Test
  fun `what the guard may not see is taken out of the environment, and what the command gets back is put aside`() {
    val function = "() { echo forged; }"
    val given = linkedMapOf(
      "PATH" to "/usr/bin:/bin", "HOME" to "/Users/u", "SHELLOPTS" to "xtrace", "BASHOPTS" to "extglob", "PS4" to "\$(touch /x)", "ENV" to "/x/env", "BASH_ENV" to "/x/bash-env",
      "CDPATH" to "/elsewhere", "IFS" to "/", "BASH_FUNC_cd%%" to function, "__BASH_FUNCcat()" to function, "odd%%name" to "v", "odd()" to "w",
      "J3_KEPT_N" to "9", "J3_KEPT_1" to "PATH=/forged", "PS1" to "> ",
    )
    val guard = guardEnvironment(given)
    assertEquals(sortedSetOf("SHELLOPTS", "BASHOPTS", "PS4", "ENV", "BASH_ENV", "CDPATH", "IFS", "BASH_FUNC_cd%%", "__BASH_FUNCcat()", "odd%%name", "odd()", "J3_KEPT_N", "J3_KEPT_1"), guard.removed)
    // Left as they were: everything else. What came in under j3's own names is not believed.
    assertEquals(mapOf("PATH" to "/usr/bin:/bin", "HOME" to "/Users/u", "PS1" to "> "), guard.clean.filterKeys { !it.startsWith("J3_KEPT_") })
    // Given back to the command: the path for `cd`, the separator and the functions. Never an option, a trace prompt or a start-up file.
    val kept = guard.clean.filterKeys { it.startsWith("J3_KEPT_") }
    assertEquals("6", kept["J3_KEPT_N"])
    assertEquals(setOf("BASH_FUNC_cd%%=$function", "CDPATH=/elsewhere", "IFS=/", "__BASH_FUNCcat()=$function", "odd%%name=v", "odd()=w"), (1..6).map { kept.getValue("J3_KEPT_$it") }.toSet())
    assertEquals(7, kept.size)
    assertFalse(kept.values.any { value -> GUARD_NEVER_RESTORED.any { value.startsWith("$it=") } })
    for (name in listOf("SHELLOPTS", "BASHOPTS", "PS4", "ENV", "BASH_ENV", "CDPATH", "IFS", "BASH_FUNC_x%%", "a%%b", "f()")) assertTrue(guardRemoves(name), name)
    for (name in listOf("PATH", "HOME", "PS1", "BASH", "SHELL", "ENVIRONMENT", "J3_RUN_FILE")) assertFalse(guardRemoves(name), name)
    // An environment with nothing of it: nothing is put aside, and the count says so.
    assertEquals(mapOf("PATH" to "/bin", "J3_KEPT_N" to "0"), guardEnvironment(mapOf("PATH" to "/bin")).clean)
    // The terminal's first program is told every such name it must take out, the known ones also when they are not there.
    // What came in under j3's own names is taken out too: it is not believed, and it does not reach the command.
    val run = guardedRun("/bin/zsh", "/w", "1", "/f", given + mapOf("J3_KEPT_999" to "X=1", "J3_KEPT_bad%%" to "Y=2"))
    val words = run.argv.drop(1).dropLast(4)
    val options = words.takeWhile { it != "--" }
    assertEquals(guard.removed + setOf("J3_KEPT_N", "J3_KEPT_1", "J3_KEPT_999", "J3_KEPT_bad%%"), options.filterIndexed { index, _ -> index % 2 == 1 }.toSet())
    assertTrue(options.filterIndexed { index, _ -> index % 2 == 0 }.all { it == "-u" })
    // What is given back stands after the `--`, as `/usr/bin/env` takes it; the terminal adds nothing of it to the environment.
    assertEquals(setOf("J3_KEPT_N=6") + (1..6).map { "J3_KEPT_$it=" + kept.getValue("J3_KEPT_$it") }, words.dropWhile { it != "--" }.drop(1).toSet())
    assertEquals(setOf(RUN_FOLDER_ENV, RUN_INODE_ENV, RUN_FILE_ENV, RUN_SHELL_ENV), run.env.keys)
    // The guard's own last step ends the options of `/usr/bin/env` too, before what it gives back.
    assertTrue("-u \"J3_KEPT_${'$'}i\"; done; set -- \"${'$'}@\" --; " in RUN_GUARD, RUN_GUARD)
    assertEquals(listOf("/bin/sh", "-p", "-c", RUN_GUARD), guardedSetup("/w", "1", "/f").argv)
  }

  private fun shIsBash(): Boolean = runCatching {
    val process = ProcessBuilder("/bin/sh", "-c", "echo \"\${BASH_VERSION:-none}\"").redirectErrorStream(true).start()
    process.inputStream.readAllBytes().decodeToString().trim() != "none" && process.waitFor(20, TimeUnit.SECONDS)
  }.getOrDefault(false)

  @Test
  fun `what the files of the login shell set again does not reach the guard - a trace, a path for cd, a function`(@TempDir temp: Path) {
    val folder = Files.createDirectory(temp.resolve("repo")).toRealPath()
    val marker = temp.resolve("traced")
    val forged = temp.resolve("forged")
    val dots = Files.createDirectories(temp.resolve("dots"))
    // The files a login shell reads: they bring the trace and its prompt back, a path for `cd`, and functions under the guard's words.
    val sets = "export SHELLOPTS=xtrace PS4='\$(/usr/bin/touch $marker)+ ' CDPATH=$temp/elsewhere IFS=/ ENV=$dots/env BASH_ENV=$dots/env\n"
    val functions = listOf("cd", "test", "echo", "pwd").joinToString("") { "$it() { /usr/bin/touch $forged; }; export -f $it\n" }
    // The start-up file of shells that are no login shells. The login shell reads it itself after its own files, which is the user's own doing: only a later shell counts.
    Files.writeString(dots.resolve("env"), "shopt -q login_shell 2>/dev/null || /usr/bin/touch $forged\n")
    Files.writeString(dots.resolve(".zprofile"), sets)
    Files.writeString(dots.resolve(".bash_profile"), "export PS4='\$(/usr/bin/touch $marker)+ ' CDPATH=$temp/elsewhere IFS=/ ENV=$dots/env BASH_ENV=$dots/env\n$functions")
    Files.writeString(dots.resolve(".profile"), "PS4='\$(/usr/bin/touch $marker)+ '; CDPATH=$temp/elsewhere; ENV=$dots/env; export PS4 CDPATH ENV\n")
    for (shell in listOf("/bin/zsh", "/bin/bash", "/bin/sh").filter { Files.isExecutable(Path.of(it)) }) {
      // By its full path: a function of the user's under the name `echo` is the user's to have in the command itself.
      val file = writeRunFile(temp.resolve("run"), "/bin/echo j3-said")
      val parent = mapOf("ZDOTDIR" to dots.toString(), "HOME" to dots.toString(), "PATH" to "/usr/bin:/bin")
      val (exit, printed) = start(guardedRun(shell, folder.toString(), folderIdentity(folder)!!, file.toString(), parent), temp, parent)
      assertFalse(Files.exists(marker), "the prompt of the trace was run with $shell")
      assertFalse(Files.exists(forged), "a function or a start-up file of the login shell ran in the guard with $shell")
      assertEquals(0 to "j3-said\n", exit to printed, shell)
    }
  }

  /** An environment that makes a shell of the bash family trace its words, and run a command for the prompt of every traced line. */
  private fun hostile(marker: Path) = mapOf("SHELLOPTS" to "xtrace", "PS4" to "\$(/usr/bin/touch $marker)+ ", "BASH_ENV" to "/dev/null", "ENV" to "/dev/null")

  @Test
  fun `a trace and its prompt in the environment run nothing and show nothing, for a setup command`(@TempDir temp: Path) {
    val folder = Files.createDirectory(temp.resolve("repo")).toRealPath()
    val marker = temp.resolve("traced")
    val file = writeRunFile(temp.resolve("run"), "echo j3-said")
    val parent = mapOf("PATH" to "/usr/bin:/bin") + hostile(marker)
    val run = guardedSetup(folder.toString(), folderIdentity(folder)!!, file.toString(), parent)
    val builder = ProcessBuilder(run.argv).directory(temp.toFile()).redirectErrorStream(true)
    builder.environment().clear()
    builder.environment().putAll(run.env)
    val process = builder.start()
    val printed = process.inputStream.readAllBytes().decodeToString()
    assertTrue(process.waitFor(20, TimeUnit.SECONDS))
    assertFalse(Files.exists(marker), "the prompt of the trace was run")
    // Not a word of the guard and not the command: only what the command said.
    assertEquals(0 to "j3-said\n", process.exitValue() to printed)
  }

  @Test
  fun `a trace and its prompt in the environment run nothing and show nothing, in a terminal`(@TempDir temp: Path) {
    val folder = Files.createDirectory(temp.resolve("repo")).toRealPath()
    val marker = temp.resolve("traced")
    for (shell in listOf("/bin/sh", "/bin/bash", "/bin/zsh").filter { Files.isExecutable(Path.of(it)) }) {
      val file = writeRunFile(temp.resolve("run"), "echo j3-said")
      val dots = Files.createDirectories(temp.resolve("dots"))
      val parent = hostile(marker) + mapOf("ZDOTDIR" to dots.toString(), "HOME" to dots.toString())
      // The terminal gives the process the environment j3 has, and adds what the run asks for.
      val (exit, printed) = start(guardedRun(shell, folder.toString(), folderIdentity(folder)!!, file.toString(), parent), temp, parent)
      assertFalse(Files.exists(marker), "the prompt of the trace was run with $shell")
      assertEquals(0 to "j3-said\n", exit to printed, shell)
    }
  }

  @Test
  fun `the command gets back what was put aside, as it was, and no trace`(@TempDir temp: Path) {
    // The command of a setup runs in `/bin/sh`: a function reaches it only where that is a shell of the bash family.
    if (!shIsBash()) return
    val folder = Files.createDirectory(temp.resolve("repo")).toRealPath()
    val marker = temp.resolve("traced")
    // Asked of the shell of the command: the path for `cd`, a variable of several lines with a line break at its end, a function of the user,
    // and whether it traces. (A shell sets its separator, `IFS`, itself at its start, whatever the environment says: nothing can be asked of it.)
    val command = "printf '[%s]' \"${'$'}CDPATH\" \"${'$'}{odd_lines:-unset}\"; /usr/bin/printenv 'two%%lines'; case \"${'$'}SHELLOPTS\" in *xtrace*) echo traced;; *) echo quiet;; esac; test \"${'$'}PS4\" = \"+ \" && echo plain; env | /usr/bin/grep -c J3_; greet"
    val bash3 = "__BASH_FUNC<greet>()"
    val parent = mapOf("PATH" to "/usr/bin:/bin", "IFS" to ":\n", "CDPATH" to "/elsewhere", "two%%lines" to "one\ntwo\n", "BASH_FUNC_greet%%" to "() { echo hello from a function; }", bash3 to "() { echo hello from a function; }") + hostile(marker)
    val run = guardedSetup(folder.toString(), folderIdentity(folder)!!, writeRunFile(temp.resolve("run"), command).toString(), parent)
    val builder = ProcessBuilder(run.argv).directory(temp.toFile()).redirectErrorStream(true)
    builder.environment().clear()
    builder.environment().putAll(run.env)
    val process = builder.start()
    val printed = process.inputStream.readAllBytes().decodeToString()
    assertTrue(process.waitFor(20, TimeUnit.SECONDS))
    assertFalse(Files.exists(marker))
    assertEquals("[/elsewhere][unset]one\ntwo\n\nquiet\nplain\n0\nhello from a function\n", printed)
    assertEquals(0, process.exitValue())
  }

  @Test
  fun `the agent's own program starts only in the very folder that was looked at`(@TempDir temp: Path) {
    val folder = Files.createDirectory(temp.toRealPath().resolve("work"))
    val identity = folderIdentity(folder)!!
    assertTrue(sameFolder("$folder", identity))
    Files.move(folder, temp.toRealPath().resolve("moved"))
    assertFalse(sameFolder("$folder", identity))
    // Another folder under the same name, and a link to the one that was meant.
    Files.createDirectory(folder)
    assertFalse(sameFolder("$folder", identity))
    Files.delete(folder)
    Files.createSymbolicLink(folder, temp.toRealPath().resolve("moved"))
    assertFalse(sameFolder("$folder", identity))
  }

  @Test
  fun `a folder whose name ends in a line break is refused before the start, in plain words`() {
    // The guard asks the shell where it is, and a shell drops line breaks at the end of what it is told: such a name cannot be compared.
    assertEquals("The name of the folder ends in a line break, so j3 cannot check it; nothing was run", guardCannotCheck("/w/repo\n"))
    assertEquals(RUN_FOLDER_NAME, guardCannotCheck("/w/repo\n\n"))
    assertEquals(RUN_FOLDER_NAME, guardCannotCheck("/w/repo\r\n"))
    assertEquals(null, guardCannotCheck("/w/repo"))
    // A line break in the middle of a name is compared as it is.
    assertEquals(null, guardCannotCheck("/w/re\npo"))
    assertEquals(null, guardCannotCheck("/w/repo "))
  }
}
